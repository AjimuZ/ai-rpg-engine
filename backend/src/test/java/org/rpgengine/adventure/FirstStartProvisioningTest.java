package org.rpgengine.adventure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.assets.ManagedAssets;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignProjectionService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.OperationAdmissionFailure;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.memory.ResumeCards;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.ProgressionStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of first-start provisioning (P14.1-A.1, ADR 0046, ADR 0055, ADR 0071): the configured owner,
 * one workspace per bundled sample and their sealed adventures are created once and never again; an owner who
 * already has adventures gets no sample; a database of another owner refuses provisioning; a campaign created
 * from the provisioned fantasy revision enters the bundled encounter at its starting location through production
 * code; and the second sample opens in Italian.
 * Provisioning is disabled by default in tests, so each case calls it directly.
 */
@SpringBootTest
class FirstStartProvisioningTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000146");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private FirstStartProvisioning provisioning;
    @Autowired private CampaignCreationService creation;
    @Autowired private CommandExecutionService executions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private InstalledPackService packs;
    @Autowired private CampaignProjectionService projections;
    @Autowired private ResumeCards resumeCards;
    @Autowired private PlayPanels playPanels;
    @Autowired private ManagedAssets assets;
    @Autowired private KnowledgeView knowledge;
    @Autowired private PackRegistry registry;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    FirstStartProvisioningTest() { }

    /** Start every case from an empty database. */
    @BeforeEach
    void prepare() {
        clear();
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, "
                + "campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, "
                + "ai_job_attempt, ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /**
     * The first call creates the owner and both bundled samples (ADR 0055), each in its own workspace; a restart (here
     * two more calls) creates nothing and finds the same rows.
     */
    @Test
    void provisioningCreatesOneOwnerAndBothSamplesAndRepeatsAsNothing() {
        UUID fantasy = FirstStartProvisioning.sampleWorkspace(OWNER);
        UUID city = FirstStartProvisioning.sampleWorkspace(OWNER, 1);
        var first = provisioning.provision(OWNER);
        assertEquals(new FirstStartProvisioning.Result(true, List.of(new FirstStartProvisioning.Sample(fantasy, true, true),
                new FirstStartProvisioning.Sample(city, true, true)), fantasy), first);
        assertEquals(fantasy, first.workspaceId());
        var unchanged = new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, false),
                new FirstStartProvisioning.Sample(city, false, false)), fantasy);
        assertEquals(unchanged, provisioning.provision(OWNER));
        assertEquals(unchanged, provisioning.provision(OWNER));
        assertEquals(List.of(OWNER), jdbc.queryForList("select id from identity_owner_profile", UUID.class));
        assertEquals(Set.of(fantasy, city), Set.copyOf(
                jdbc.queryForList("select id from adventure_workspace where owner_id = ?", UUID.class, OWNER)));
        assertEquals(List.of(Map.of("adventure_id", city, "pack_id", "sample:cyberpunk-neon-alley", "pack_version", "1.1.0"),
                Map.of("adventure_id", fantasy, "pack_id", "sample:lantern-ford", "pack_version", "1.4.0")),
                jdbc.queryForList("select adventure_id, pack_id, pack_version from content_revision order by pack_id"));
        assertEquals(2, jdbc.queryForObject("select count(*) from content_revision_report", Integer.class),
                "both revisions are sealed");
        // The labels come from each bundled manifest (P15.5-A): its title and its first content theme.
        assertEquals(List.of(Map.of("title", "Lantern Ford", "genre", "travel"), Map.of("title", "Neon Alley", "genre", "city")),
                jdbc.queryForList("select title, genre from adventure_workspace order by title"));
    }

    /**
     * A fresh start interrupted after the workspace step (both workspaces are inserted in one transaction) is
     * repaired: the next start seals each empty workspace once, and the one after creates nothing.
     */
    @Test
    void emptySampleWorkspacesOfAFreshStartAreCompletedOnTheNextStart() {
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        UUID fantasy = FirstStartProvisioning.sampleWorkspace(OWNER);
        UUID city = FirstStartProvisioning.sampleWorkspace(OWNER, 1);
        for (UUID workspace : List.of(fantasy, city)) {
            jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                    + "values (?, ?, 'Sample', 'adventure', 'en', now(), now())", workspace, OWNER);
        }
        assertEquals(new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, true),
                new FirstStartProvisioning.Sample(city, false, true)), fantasy), provisioning.provision(OWNER));
        assertEquals(2, jdbc.queryForObject("select count(*) from content_revision", Integer.class));
        provisioning.provision(OWNER);
        assertEquals(2, jdbc.queryForObject("select count(*) from content_revision", Integer.class));
    }

    /**
     * The second sample ships in Italian too (ADR 0055): its pack is listed with its own metadata, and a playthrough
     * created from it in Italian opens at the tram stop with the reviewed Italian opening text and no fallback, while
     * the fantasy sample's workspace lists only its own pack.
     */
    @Test
    void theSecondSampleIsListedAndOpensInItalian() {
        provisioning.provision(OWNER);
        UUID city = FirstStartProvisioning.sampleWorkspace(OWNER, 1);
        var listing = packs.list(OWNER, city, null, 50);
        assertEquals(1, listing.packs().size());
        var pack = listing.packs().getFirst();
        assertEquals(List.of("sample:cyberpunk-neon-alley", "Neon Alley", "en", "MIT"),
                List.of(pack.packId(), pack.title(), pack.sourceLocale(), pack.license()));
        assertEquals(List.of("sample:lantern-ford"), packs.list(OWNER, FirstStartProvisioning.sampleWorkspace(OWNER), null, 50)
                .packs().stream().map(InstalledPackService.Pack::packId).toList());
        var created = creation.create(OWNER, city, new CampaignCreationService.Request(UUID.randomUUID(),
                pack.contentRevisionId(), "Turno di notte", SupportedLocale.IT,
                new CharacterChoices("Giocatore", null, Map.of(), Map.of(), null, null)));
        var state = projections.read(OWNER, city, created.campaignId());
        assertEquals(List.of("Scendi dal tram alla fermata del Vicolo al neon dopo mezzanotte. Un esattore armato blocca "
                + "la corsia verso il molo dati: puoi affrontarlo, oppure cercare un'altra strada.", "it", false),
                List.of(state.startingSituation().text(), state.startingSituation().locale(), state.startingSituation().fallback()));
        assertEquals("tram-stop", resumeCards.read(OWNER, city, created.campaignId()).location().id());
        var place = playPanels.read(OWNER, city, created.campaignId(), null, 20).character().location();
        assertEquals(List.of("Fermata del tram", "it", false), List.of(place.name().text(), place.name().locale(),
                place.name().fallback()));
        // Its own mood policy and tracks (P17.2-D) are delivered for this playthrough, addressed by the sealed hashes.
        var music = assets.music(OWNER, city, created.campaignId()).orElseThrow();
        assertEquals("tension", music.moods().get("offered"));
        assertEquals(List.of("alley-rain", "alley-wires"), music.tracks().stream().map(t -> t.track().id()).toList());
        assertTrue(music.tracks().stream().allMatch(t -> t.sha256().matches("[0-9a-f]{64}") && t.mediaType().equals("audio/wav")));
        // The playthrough belongs to the second sample's workspace only: the first does not hold it.
        assertThrows(CampaignProjectionService.ScopeUnavailable.class, () -> projections.read(OWNER,
                FirstStartProvisioning.sampleWorkspace(OWNER), created.campaignId()));
    }

    /** The labels follow whatever manifest is bundled; without a usable theme the genre is the neutral label. */
    @Test
    void workspaceLabelsAreReadFromTheManifest() {
        assertEquals(new FirstStartProvisioning.Labels("Other Place", "mystery"), FirstStartProvisioning.labels(
                "{\"title\":\" Other Place \",\"contentGuidance\":{\"themes\":[\"mystery\",\"travel\"]}}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(new FirstStartProvisioning.Labels("Other Place", "adventure"),
                FirstStartProvisioning.labels("{\"title\":\"Other Place\",\"contentGuidance\":{\"themes\":[]}}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(new FirstStartProvisioning.Labels("Other Place", "adventure"), FirstStartProvisioning.labels(
                ("{\"title\":\"Other Place\",\"contentGuidance\":{\"themes\":[\"" + "x".repeat(81) + "\"]}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalStateException.class, () -> FirstStartProvisioning.labels("{\"title\":\" \"}".getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * An installation whose start was interrupted under an image with one sample keeps what it has: its empty fantasy
     * workspace is completed once, and the second sample is not added, because the owner already has a workspace.
     */
    @Test
    void anEmptySampleWorkspaceIsCompletedOnTheNextStart() {
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                + "values (?, ?, 'Lantern Ford', 'fantasy', 'en', now(), now())",
                FirstStartProvisioning.sampleWorkspace(OWNER), OWNER);
        UUID fantasy = FirstStartProvisioning.sampleWorkspace(OWNER);
        assertEquals(new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, true)),
                fantasy), provisioning.provision(OWNER));
        assertEquals(1, jdbc.queryForObject("select count(*) from content_revision", Integer.class));
        assertEquals(new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, false)),
                fantasy), provisioning.provision(OWNER));
        assertEquals(1, jdbc.queryForObject("select count(*) from adventure_workspace", Integer.class));
    }

    /**
     * A later image adds its newer sample beside the one an installation holds (ADR 0071): once, only to that sample's own
     * workspace, and without moving the campaign that pins the earlier revision.
     */
    @Test
    void aNewerSampleIsAddedBesideTheEarlierOne() throws Exception {
        UUID fantasy = FirstStartProvisioning.sampleWorkspace(OWNER);
        UUID earlier = installed("0.9.0");
        UUID campaign = creation.create(OWNER, fantasy, new CampaignCreationService.Request(UUID.randomUUID(), earlier,
                "Old watch", SupportedLocale.EN, new CharacterChoices("Player", "scout", Map.of(), Map.of(), null, null)))
                .campaignId();
        assertEquals(new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, true)),
                fantasy), provisioning.provision(OWNER));
        assertEquals(List.of("0.9.0", "1.4.0"), jdbc.queryForList("select pack_version from content_revision where "
                + "adventure_id = ? order by pack_version", String.class, fantasy));
        assertEquals(new FirstStartProvisioning.Result(false, List.of(new FirstStartProvisioning.Sample(fantasy, false, false)),
                fantasy), provisioning.provision(OWNER));
        assertEquals(2, jdbc.queryForObject("select count(*) from content_revision", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from adventure_workspace", Integer.class));
        assertEquals(earlier, jdbc.queryForObject("select content_revision_id from campaign where id = ?", UUID.class, campaign));
        send(campaign, 0, new TypedCommand.Wait(60));
    }

    /** An earlier image started on a newer installation adds nothing, and neither does the same version with other bytes. */
    @Test
    void anEqualOrLowerSampleIsNeverAdded() throws Exception {
        for (String version : List.of("9.0.0", "1.4.0")) {
            clear();
            UUID held = installed(version);
            var result = provisioning.provision(OWNER);
            assertEquals(List.of(new FirstStartProvisioning.Sample(FirstStartProvisioning.sampleWorkspace(OWNER), false, false)),
                    result.samples(), version);
            assertEquals(List.of(held), jdbc.queryForList("select id from content_revision", UUID.class), version);
        }
    }

    /**
     * An installation provisioned by another image: the owner and the first sample's workspace, holding the bundled pack under
     * the given version and with another summary.
     *
     * @return the sealed revision
     */
    private UUID installed(String version) throws Exception {
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        UUID fantasy = FirstStartProvisioning.sampleWorkspace(OWNER);
        jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                + "values (?, ?, 'Lantern Ford', 'travel', 'en', now(), now())", fantasy, OWNER);
        var files = FirstStartProvisioning.sampleFiles(FirstStartProvisioning.SAMPLE_ROOTS.getFirst());
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("version", version);
        manifest.put("summary", "The sample of another image.");
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return registry.register(fantasy, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
    }

    /** An owner who already has an adventure is never given the sample, on any start. */
    @Test
    void anOwnerWithAdventuresGetsNoSample() {
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                + "values (?, ?, 'Mine', 'mystery', 'en', now(), now())", UUID.randomUUID(), OWNER);
        var result = provisioning.provision(OWNER);
        assertEquals(new FirstStartProvisioning.Result(false, List.of(), FirstStartProvisioning.sampleWorkspace(OWNER)), result);
        assertNull(provisioning.provision(OWNER).workspaceId());
        assertEquals(1, jdbc.queryForObject("select count(*) from adventure_workspace", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from content_revision", Integer.class));
    }

    /** A database that belongs to another owner refuses a second owner and writes nothing. */
    @Test
    void aDatabaseOfAnotherOwnerRefusesProvisioning() {
        UUID previous = UUID.fromString("00000000-0000-4000-8000-000000000999");
        provisioning.provision(previous);
        var failure = assertThrows(IllegalStateException.class, () -> provisioning.provision(OWNER));
        assertTrue(failure.getMessage().contains("another owner"), failure.getMessage());
        assertEquals(List.of(previous), jdbc.queryForList("select id from identity_owner_profile", UUID.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from adventure_workspace", Integer.class));
    }

    /**
     * The installed-pack read (P14.1-C) finds the provisioned sample's sealed revision with its author metadata, and
     * the creation screen's choices (a name with default allocations, no archetype) create a playthrough from it
     * whose state, resume card and panels (the live campaign view's reads) answer at the camp, unpaused.
     */
    @Test
    void theProvisionedRevisionIsListedAndAcceptsDefaultChoices() {
        var provisioned = provisioning.provision(OWNER);
        var listing = packs.list(OWNER, provisioned.workspaceId(), null, 50);
        assertEquals(1, listing.packs().size());
        assertNull(listing.nextAfter());
        var pack = listing.packs().getFirst();
        assertEquals(jdbc.queryForObject("select id from content_revision where adventure_id = ?", UUID.class,
                provisioned.workspaceId()), pack.contentRevisionId());
        assertEquals(List.of("sample:lantern-ford", "1.4.0", "Lantern Ford", "en", "MIT"),
                List.of(pack.packId(), pack.packVersion(), pack.title(), pack.sourceLocale(), pack.license()));
        assertEquals(List.of("Project contributors"), pack.authors());
        assertThrows(AdventureLibraryService.ScopeUnavailable.class,
                () -> packs.list(OWNER, UUID.randomUUID(), null, 50));
        var created = creation.create(OWNER, provisioned.workspaceId(), new CampaignCreationService.Request(
                UUID.randomUUID(), pack.contentRevisionId(), "Lantern watch", SupportedLocale.EN,
                new CharacterChoices("Player", null, Map.of(), Map.of(), null, null)));
        assertEquals(pack.contentRevisionId(), jdbc.queryForObject(
                "select content_revision_id from campaign where id = ?", UUID.class, created.campaignId()));

        // The three reads the live campaign view makes before following the stream all answer for this playthrough.
        var state = projections.read(OWNER, provisioned.workspaceId(), created.campaignId());
        assertEquals("Lantern watch", state.campaign().title());
        assertEquals(List.of("You reach the camp beside the ford at dusk. A raider waits by the crossing; you can face "
                + "them, or look for another way to the far bank.", "en", false), List.of(state.startingSituation().text(),
                state.startingSituation().locale(), state.startingSituation().fallback()));
        var card = resumeCards.read(OWNER, provisioned.workspaceId(), created.campaignId());
        assertEquals(List.of("ford-camp", "Ford Camp"), List.of(card.location().id(), card.location().name()));
        assertEquals(List.of("AVAILABLE", false), List.of(card.dependencies().status(), card.dependencies().mutationPaused()));
        assertNull(card.encounter());
        var panels = playPanels.read(OWNER, provisioned.workspaceId(), created.campaignId(), null, 20);
        assertEquals("Player", panels.character().name());
        assertEquals(created.campaignId(), panels.scope().campaignId());
    }

    /**
     * The bundled adventure is playable as provisioned: a campaign created from its revision starts at the camp,
     * where the ford ambush is offered, and entering it commits and switches the campaign to encounter mode.
     */
    @Test
    void theProvisionedAdventureReachesItsEncounterInPlay() {
        var provisioned = provisioning.provision(OWNER);
        UUID revision = jdbc.queryForObject("select id from content_revision where adventure_id = ?", UUID.class,
                provisioned.workspaceId());
        var created = creation.create(OWNER, provisioned.workspaceId(), new CampaignCreationService.Request(
                UUID.randomUUID(), revision, "First watch", SupportedLocale.EN,
                new CharacterChoices("Player", "scout", Map.of(), Map.of(), null, null)));
        var engage = new TypedCommand.Engage("ford-ambush", null);
        var execution = executions.execute(OWNER, provisioned.workspaceId(), created.campaignId(),
                new OperationAdmissionService.Command(UUID.randomUUID().toString(), 0, engage.type(), engage.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status());
        assertEquals("ENCOUNTER", jdbc.queryForObject("select mode from campaign where id = ?", String.class,
                created.campaignId()));
        assertEquals("ford-camp", jdbc.queryForObject("select location_id from encounter", String.class));
    }

    /**
     * Both samples have people to meet (P15.7-B). The ferry keeper can be spoken to as the first action, is on the resume card by
     * name from then on, and passes on to the reed cutter where the player is; the reed cutter comes to the camp at 06:00 of the
     * next day, eleven and a half hours after the start at dusk (P22.10-E), and nobody has told the player his name (P22.4-B). The
     * peddler, who is at the camp too, has not been spoken to either.
     */
    @Test
    void thePeopleOfTheFirstSampleCanBeMet() {
        var provisioned = provisioning.provision(OWNER);
        UUID campaign = creation.create(OWNER, provisioned.workspaceId(), new CampaignCreationService.Request(
                UUID.randomUUID(), jdbc.queryForObject("select id from content_revision where adventure_id = ?", UUID.class,
                provisioned.workspaceId()), "Evening at the ford", SupportedLocale.EN,
                new CharacterChoices("Player", "scout", Map.of(), Map.of(), null, null))).campaignId();
        UUID keeper = CreatedNpcs.id(jdbc, campaign, "ferry-keeper");
        UUID cutter = CreatedNpcs.id(jdbc, campaign, "reed-cutter");
        assertEquals(List.of("ford-camp", "far-bank"), List.of(place(campaign, keeper), place(campaign, cutter)));

        long revision = send(campaign, 0, new TypedCommand.Speak(keeper, "Is the ferry running?")).operation()
                .committedRevision();
        assertEquals(List.of(new ResumeCards.PresentActor(keeper, "Mara"),
                new ResumeCards.PresentActor(CreatedNpcs.id(jdbc, campaign, "odd-peddler"), "Peddler with the handcart")),
                resumeCards.read(OWNER, provisioned.workspaceId(), campaign).presentActors());
        assertEquals(List.of(), knowledge.forActor(campaign, cutter).lastKnown());

        revision = send(campaign, revision, new TypedCommand.Wait(4 * 3600)).operation().committedRevision();
        var told = knowledge.forActor(campaign, cutter).lastKnown();
        assertEquals(1, told.size());
        assertEquals(List.of("ford-camp", KnowledgeChange.Acquisition.TOLD, keeper),
                List.of(told.getFirst().locationId(), told.getFirst().acquisition(), told.getFirst().informantId()));
        revision = send(campaign, revision, new TypedCommand.Wait(4 * 3600)).operation().committedRevision();
        assertEquals("far-bank", place(campaign, cutter), "it is half past two in the night");
        send(campaign, revision, new TypedCommand.Wait(7 * 1800));
        assertEquals("ford-camp", place(campaign, cutter), "the reed cutter is at the camp from 06:00");
        assertEquals(Set.of("Mara", "Man with the reed knife", "Peddler with the handcart"),
                resumeCards.read(OWNER, provisioned.workspaceId(), campaign).presentActors().stream().map(ResumeCards.PresentActor::name).collect(Collectors.toSet()));
    }

    /**
     * The peddler of the first sample trades with a new playthrough (P13.6-H): a tea costs four of the twenty marks the player
     * starts with, the sword is bought back at half its value, and only what the peddler holds changes hands.
     */
    @Test
    void theFirstSampleHasAShop() {
        UUID campaign = playthrough(provisioning.provision(OWNER).workspaceId(), "Tea by the ford");
        UUID player = player(campaign);
        UUID peddler = CreatedNpcs.id(jdbc, campaign, "odd-peddler");
        assertEquals(List.of(20, 60, 6, 1), List.of(held(campaign, player, "ford-mark"), held(campaign, peddler, "ford-mark"),
                held(campaign, peddler, "ember-tea"), held(campaign, peddler, "cloak")));

        var bought = send(campaign, 0, new TypedCommand.BuyItems(peddler,
                List.of(new TypedCommand.TradeItems.Line(item(campaign, peddler, "ember-tea"), 1))));
        assertEquals(List.of(16, 64, 1), List.of(held(campaign, player, "ford-mark"), held(campaign, peddler, "ford-mark"),
                held(campaign, player, "ember-tea")));
        UUID sword = item(campaign, player, "sword");
        var bared = send(campaign, bought.operation().committedRevision(), new TypedCommand.UnequipItem(sword));
        send(campaign, bared.operation().committedRevision(),
                new TypedCommand.SellItems(peddler, List.of(new TypedCommand.TradeItems.Line(sword, 1))));
        assertEquals(List.of(31, 49, 1), List.of(held(campaign, player, "ford-mark"), held(campaign, peddler, "ford-mark"),
                held(campaign, peddler, "sword")));
    }

    /**
     * The first sample begins at dusk and has an evening to look forward to (P22.10-E). The rope can be mended once the player knows of
     * it. The reed cutter comes to the camp for somebody who has asked about his work, and being there keeps the meeting. The night of
     * the lanterns is told once, however long the player waited for it, and one lantern can then be set on the water.
     */
    @Test
    void theFirstSampleHasAnEveningToLookForwardTo() {
        UUID campaign = playthrough(provisioning.provision(OWNER).workspaceId(), "Lanterns on the water");
        UUID player = player(campaign);
        UUID keeper = CreatedNpcs.id(jdbc, campaign, "ferry-keeper");
        UUID cutter = CreatedNpcs.id(jdbc, campaign, "reed-cutter");
        var start = panels(campaign);
        assertEquals(66_600, start.clock().seconds(), "half past six in the evening");
        assertEquals(List.of("Dusk", "Rope Day"), List.of(start.calendar().part().text(), start.calendar().weekday().text()));
        assertEquals(List.of("floating-lanterns ford-camp 151200"), start.coming().events().stream()
                .map(event -> event.eventId() + " " + event.place().id() + " " + event.clock().seconds()).toList());

        var mend = new TypedCommand.DoActivity("mend-rope");
        var lantern = new TypedCommand.DoActivity("float-lantern");
        assertEquals(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE, refusal(campaign, 0, mend), "nobody told of the rope");
        assertEquals(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE, refusal(campaign, 0, lantern), "not this evening");
        long vigor = start.resources().getFirst().current();
        long revision = after(send(campaign, 0, new TypedCommand.Speak(keeper, "Is there another way across?", "other-way")));
        revision = after(send(campaign, revision, mend));
        assertEquals(73_800, panels(campaign).clock().seconds(), "two hours of work");
        assertEquals(vigor - 2, panels(campaign).resources().getFirst().current());
        assertEquals(23, held(campaign, player, "ford-mark"));
        assertEquals(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED, refusal(campaign, revision, mend), "once a day");

        revision = after(send(campaign, revision, new TypedCommand.Move("far-bank")));
        var meet = new TypedCommand.ArrangeMeeting(cutter, "ford-camp", 2, "dusk");
        revision = after(send(campaign, revision, meet));
        assertEquals(List.of(), promises(campaign), "he says no to somebody who never asked about his work");
        revision = after(send(campaign, revision, new TypedCommand.Speak(cutter, "Have you always cut reeds here?", "trade")));
        revision = after(send(campaign, revision, meet));
        assertEquals(List.of("OPEN Meeting: Ford Camp, day 2 (Lantern Day), Dusk, from 18:00 to 21:00."), promises(campaign));

        revision = after(send(campaign, revision, new TypedCommand.Move("ford-camp")));
        for (int wait = 0; wait < 5; wait++) {
            revision = after(send(campaign, revision, new TypedCommand.Wait(4 * 3600)));
        }
        assertEquals(0, told(campaign), "it is half past four in the afternoon");
        assertEquals("far-bank", place(campaign, cutter));
        revision = after(send(campaign, revision, new TypedCommand.Wait(3 * 1800)));
        assertEquals(1, told(campaign));
        assertEquals("ford-camp", place(campaign, cutter));
        assertEquals(List.of("FULFILLED Meeting: Ford Camp, day 2 (Lantern Day), Dusk, from 18:00 to 21:00."), promises(campaign));
        assertNull(panels(campaign).coming(), "nothing else is written in the calendar");

        revision = after(send(campaign, revision, lantern));
        assertEquals(22, held(campaign, player, "ford-mark"));
        assertEquals(vigor, panels(campaign).resources().getFirst().current());
        assertEquals(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED, refusal(campaign, revision, lantern), "one lantern is enough");
        send(campaign, revision, new TypedCommand.Speak(keeper, "Why do people set lanterns on the water?", "lanterns"));
        assertEquals(1, told(campaign), "the night of the lanterns is told once");
    }

    /**
     * The first sample can be played to an ending without a fight (P22.11-D). The ferry keeper trims the lamp on the first night for
     * somebody who has spoken with her, and asks who should mind it as soon as the night of the lanterns has begun. Whoever takes the lamp
     * comes to the ending at the ford with the answer itself, and can still ask her how it is done; the other ending is then out of reach.
     */
    @Test
    void theFirstSampleCanBePlayedToAnEnding() {
        UUID campaign = playthrough(provisioning.provision(OWNER).workspaceId(), "Who minds the lamp");
        UUID keeper = CreatedNpcs.id(jdbc, campaign, "ferry-keeper");
        long revision = untilTheOffer(campaign, keeper);
        assertEquals(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, refusal(campaign, revision,
                new TypedCommand.Speak(keeper, "How do you trim the wick?", "wick")), "the lamp is not the player's to mind");
        revision = after(send(campaign, revision, new TypedCommand.ChooseMoment("lamp-offer", "take")));
        var ended = List.of("MOMENT_BEGAN evening-lamp", "MOMENT_BEGAN lamp-offer", "MOMENT_ENDED lamp-offer", "MOMENT_BEGAN light-kept",
                "ENDING_REACHED light-kept");
        assertEquals(ended, moments(campaign));
        revision = after(send(campaign, revision, new TypedCommand.Speak(keeper, "How do you trim the wick?", "wick")));
        send(campaign, revision, new TypedCommand.Move("far-bank"));
        assertEquals(ended, moments(campaign), "the route of the ford has ended");
    }

    /** Whoever pays for the oil instead has four marks less, and comes to the other ending on the far bank (P22.11-D). */
    @Test
    void theFirstSampleHasAnotherEndingOnTheOtherBank() {
        UUID campaign = playthrough(provisioning.provision(OWNER).workspaceId(), "Oil for the lamp");
        long revision = untilTheOffer(campaign, CreatedNpcs.id(jdbc, campaign, "ferry-keeper"));
        revision = after(send(campaign, revision, new TypedCommand.ChooseMoment("lamp-offer", "oil")));
        assertEquals(16, held(campaign, player(campaign), "ford-mark"));
        assertEquals("MOMENT_ENDED lamp-offer", moments(campaign).getLast(), "nothing more happens at the camp");
        send(campaign, revision, new TypedCommand.Move("far-bank"));
        assertEquals(List.of("MOMENT_BEGAN evening-lamp", "MOMENT_BEGAN lamp-offer", "MOMENT_ENDED lamp-offer", "MOMENT_BEGAN other-bank",
                "ENDING_REACHED other-bank"), moments(campaign));
    }

    /**
     * The first sample alone reaches level two (P13.6-H): the agreement at the ford, the crossing and the night beside the lantern
     * pay 35 experience each. The raider still stands after an agreement, so it leaves nothing. The point of the new level buys
     * the ability the sample offers, which works at once.
     */
    @Test
    void theFirstSampleReachesTheSecondLevel() {
        var fight = parley(provisioning.provision(OWNER).workspaceId());
        UUID campaign = fight.campaign();
        UUID player = player(campaign);
        var offered = send(campaign, fight.revision(), new TypedCommand.Interact("offer-passage", "raider"));
        var offer = (Map<?, ?>) ((Map<?, ?>) combat(offered).get("options")).get("offer");
        var accepted = send(campaign, offered.operation().committedRevision(),
                new TypedCommand.AnswerOffer((String) offer.get("offerId"), "accept"));
        var last = send(campaign, accepted.operation().committedRevision(),
                new TypedCommand.SettleEncounter(EncounterWriter.state(jdbc, campaign).orElseThrow().id()));
        assertEquals(new Advancement.Standing(35, 1, 0, 0), standing(campaign, player));
        assertEquals(List.of(), panels(campaign).loot(), "the raider still stands");

        last = send(campaign, last.operation().committedRevision(), new TypedCommand.AcceptQuest("crossing"));
        last = send(campaign, last.operation().committedRevision(), new TypedCommand.AcceptQuest("camp-watch"));
        last = send(campaign, last.operation().committedRevision(), new TypedCommand.Move("far-bank"));
        assertEquals(new Advancement.Standing(70, 1, 0, 0), standing(campaign, player));
        last = send(campaign, last.operation().committedRevision(), new TypedCommand.Wait(4 * 3600));
        assertEquals(70, standing(campaign, player).xp(), "four hours are not eight");
        last = send(campaign, last.operation().committedRevision(), new TypedCommand.Wait(4 * 3600));
        assertEquals(new Advancement.Standing(105, 2, 1, 1), standing(campaign, player));

        last = send(campaign, last.operation().committedRevision(), new TypedCommand.AdvanceCharacter("ability", "second-wind"));
        assertEquals(new Advancement.Standing(105, 2, 0, 1), standing(campaign, player));
        var before = panels(campaign).resources().getFirst();
        assertEquals(14, before.maximum(), "a level raises the pool of 12 by two");
        send(campaign, last.operation().committedRevision(), new TypedCommand.UseAbility("second-wind", List.of()));
        assertEquals(Math.min(before.maximum(), before.current() + 3), panels(campaign).resources().getFirst().current());
    }

    /** The people of the second sample are described in Italian, and the technician takes a break at the stop at 04:00. */
    @Test
    void thePeopleOfTheSecondSampleCanBeMetInItalian() {
        provisioning.provision(OWNER);
        UUID city = FirstStartProvisioning.sampleWorkspace(OWNER, 1);
        UUID campaign = creation.create(OWNER, city, new CampaignCreationService.Request(UUID.randomUUID(),
                jdbc.queryForObject("select id from content_revision where adventure_id = ?", UUID.class, city),
                "Turno di notte", SupportedLocale.IT, new CharacterChoices("Giocatore", null, Map.of(), Map.of(), null, null)))
                .campaignId();
        assertEquals(List.of("tram-stop", "data-dock"), List.of(place(campaign, CreatedNpcs.id(jdbc, campaign, "tram-clerk")),
                place(campaign, CreatedNpcs.id(jdbc, campaign, "dock-technician"))));
        var wait = new TypedCommand.Wait(4 * 3600);
        assertEquals(OperationStatus.COMMITTED, executions.execute(OWNER, city, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), 0, wait.type(), wait.payload())).operation().status());
        assertEquals(Set.of("Impiegata della biglietteria", "Tecnico del molo"), resumeCards.read(OWNER, city, campaign).presentActors().stream()
                .map(ResumeCards.PresentActor::name).collect(Collectors.toSet()));
    }

    /**
     * The bundled ford ambush ends by agreement (P14.1-D, ADR 0048): from the engagement and the initiative roll, the
     * player offers the sample's declared passage, which has no check and so always puts its free terms on the table.
     * Only the explicit answer makes the truce, the lost response of the acceptance replays the same receipt, and the
     * settlement returns the campaign to exploration at the camp and replays its own receipt too. Dice decide only what
     * the raider does before the player's first decision, so a fight the raider ended there is started again.
     */
    @Test
    void theProvisionedEncounterEndsInANegotiatedSettlement() {
        var provisioned = provisioning.provision(OWNER);
        var fight = parley(provisioned.workspaceId());
        UUID campaign = fight.campaign();
        long revision = fight.revision();

        var offered = send(campaign, revision, new TypedCommand.Interact("offer-passage", "raider"));
        revision = offered.operation().committedRevision();
        var offer = (Map<?, ?>) ((Map<?, ?>) combat(offered).get("options")).get("offer");
        assertEquals("OFFERED", offer.get("response"));
        assertEquals("raider", offer.get("recipientId"));
        assertEquals(Map.of("termsId", "shared-crossing", "kind", "truce", "cost", 0), offer.get("terms"));
        assertEquals(true, offer.get("canAccept"));
        assertEquals("AWAITING_ACTION", combat(offered).get("phase"), "a response binds nobody");

        var answer = new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, "ANSWER_OFFER",
                new TypedCommand.AnswerOffer((String) offer.get("offerId"), "accept").payload());
        var accepted = executions.execute(OWNER, provisioned.workspaceId(), campaign, answer);
        assertEquals(OperationStatus.COMMITTED, accepted.operation().status());
        revision = accepted.operation().committedRevision();
        assertEquals("OUTCOME_PENDING", combat(accepted).get("phase"));
        var outcome = (Map<?, ?>) combat(accepted).get("outcome");
        assertEquals("AGREEMENT", outcome.get("outcome"));
        assertEquals("shared-crossing", outcome.get("termsId"));
        var lost = executions.execute(OWNER, provisioned.workspaceId(), campaign, answer);
        assertTrue(lost.replayed(), "the lost response of the acceptance is retried with the same identity");
        assertEquals(accepted.receipt(), lost.receipt());

        UUID encounter = EncounterWriter.state(jdbc, campaign).orElseThrow().id();
        var settle = new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, "SETTLE_ENCOUNTER",
                new TypedCommand.SettleEncounter(encounter).payload());
        var settled = executions.execute(OWNER, provisioned.workspaceId(), campaign, settle);
        assertEquals(OperationStatus.COMMITTED, settled.operation().status());
        assertEquals("AGREEMENT", ((Map<?, ?>) combat(settled).get("outcome")).get("outcome"));
        assertEquals("EXPLORATION", jdbc.queryForObject("select mode from campaign where id = ?", String.class, campaign));
        assertEquals("ford-camp", resumeCards.read(OWNER, provisioned.workspaceId(), campaign).location().id());
        var again = executions.execute(OWNER, provisioned.workspaceId(), campaign, settle);
        assertTrue(again.replayed(), "the lost response of the settlement is retried with the same identity");
        assertEquals(settled.receipt(), again.receipt());
        assertEquals(1, jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? "
                + "and event_type = 'ENCOUNTER_SETTLED'", Integer.class, campaign));
        assertEquals(1, jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? "
                + "and event_type = 'OFFER_ANSWERED'", Integer.class, campaign));
        // An agreement earns the challenge the sample declares, once however often its settlement is asked for (P13.6-H).
        assertEquals(List.of("challenge:ford-ambush"), jdbc.queryForList("select source_key from reward_settlement "
                + "where campaign_id = ?", String.class, campaign));
        assertEquals(new Advancement.Standing(35, 1, 0, 0), standing(campaign, player(campaign)));
    }

    /** Speak with the ferry keeper on the first evening and wait at the camp until the lanterns are on the water at 18:00 of day 2. */
    private long untilTheOffer(UUID campaign, UUID keeper) {
        long revision = after(send(campaign, 0, new TypedCommand.Speak(keeper, "Good evening.")));
        assertEquals(List.of(), moments(campaign), "she trims the lamp at night");
        revision = after(send(campaign, revision, new TypedCommand.Wait(4 * 3600)));
        assertEquals(List.of("MOMENT_BEGAN evening-lamp"), moments(campaign));
        for (int wait = 0; wait < 4; wait++) {
            revision = after(send(campaign, revision, new TypedCommand.Wait(4 * 3600)));
        }
        assertEquals(List.of("MOMENT_BEGAN evening-lamp"), moments(campaign), "it is half past two in the afternoon");
        revision = after(send(campaign, revision, new TypedCommand.Wait(7 * 1800)));
        assertEquals(List.of("MOMENT_BEGAN evening-lamp", "MOMENT_BEGAN lamp-offer"), moments(campaign));
        return revision;
    }

    /** @return the events of authored moments and endings in their order, each with its moment */
    private List<String> moments(UUID campaign) {
        return jdbc.queryForList("select event_type || ' ' || (payload ->> 'momentId') from campaign_event where campaign_id = ? "
                + "and event_type in ('MOMENT_BEGAN', 'MOMENT_ENDED', 'ENDING_REACHED') order by sequence", String.class, campaign);
    }

    /** A playthrough that stands at the player's first decision of the ford ambush. */
    private record Parley(UUID campaign, long revision) { }

    /** Enter the ford ambush, again when the raider ends the fight before the player can decide anything. */
    private Parley parley(UUID workspace) {
        for (int attempt = 0; attempt < 5; attempt++) {
            UUID campaign = playthrough(workspace, "Parley " + attempt);
            var engaged = send(campaign, 0, new TypedCommand.Engage("ford-ambush", null));
            var rolled = send(campaign, engaged.operation().committedRevision(), new TypedCommand.RollInitiative());
            if ("AWAITING_ACTION".equals(combat(rolled).get("phase"))) {
                return new Parley(campaign, rolled.operation().committedRevision());
            }
        }
        throw new AssertionError("the raider ended five fights before the player's first decision");
    }

    /** A new playthrough of the only revision of a workspace with the ready-made scout. */
    private UUID playthrough(UUID workspace, String title) {
        return creation.create(OWNER, workspace, new CampaignCreationService.Request(UUID.randomUUID(),
                jdbc.queryForObject("select id from content_revision where adventure_id = ?", UUID.class, workspace), title,
                SupportedLocale.EN, new CharacterChoices("Player", "scout", Map.of(), Map.of(), null, null))).campaignId();
    }

    private PlayPanels.Panels panels(UUID campaign) {
        return playPanels.read(OWNER, FirstStartProvisioning.sampleWorkspace(OWNER), campaign, null, 20);
    }

    private UUID player(UUID campaign) {
        return panels(campaign).character().actorId();
    }

    private Advancement.Standing standing(UUID campaign, UUID player) {
        return ProgressionStore.read(jdbc, campaign, player).orElseThrow().standing();
    }

    private UUID item(UUID campaign, UUID holder, String definition) {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ? and definition_id = ? "
                + "order by id limit 1", UUID.class, campaign, holder, definition);
    }

    private int held(UUID campaign, UUID holder, String definition) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where campaign_id = ? and actor_id = ? "
                + "and definition_id = ?", Integer.class, campaign, holder, definition);
    }

    /** @return where an actor really is */
    private String place(UUID campaign, UUID actor) {
        return jdbc.queryForObject("select location_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                actor);
    }

    private CommandExecutionService.Execution send(UUID campaign, long revision, TypedCommand command) {
        var execution = executions.execute(OWNER, FirstStartProvisioning.sampleWorkspace(OWNER), campaign,
                new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        return execution;
    }

    /** @return the revision a committed command left behind */
    private static long after(CommandExecutionService.Execution execution) {
        return execution.operation().committedRevision();
    }

    /** @return why a command is refused before anything is written */
    private OperationAdmissionFailure.Kind refusal(UUID campaign, long revision, TypedCommand command) {
        return assertThrows(OperationAdmissionFailure.class, () -> send(campaign, revision, command), command.toString()).kind();
    }

    /** @return status and words of every promise, the oldest first */
    private List<String> promises(UUID campaign) {
        return jdbc.queryForList("select status || ' ' || terms from actor_commitment where campaign_id = ? order by "
                + "made_event_sequence", String.class, campaign);
    }

    /** @return how many dated events the player was told of */
    private int told(UUID campaign) {
        return jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and event_type = 'DATED_EVENT'",
                Integer.class, campaign);
    }

    private static Map<?, ?> combat(CommandExecutionService.Execution execution) {
        return (Map<?, ?>) execution.receipt().get("combat");
    }
}
