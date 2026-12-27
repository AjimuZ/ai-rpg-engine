package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inventory.ItemPlan;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.AdvancementChange;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.quests.QuestChanges;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of experience in play (P13.6-C, docs/12 sections 8 and 9, QA-15) on campaigns created from the
 * sealed growth fixture. A settled fight and an ended quest pay each challenge source once through the real commit, whatever
 * the order; a crossed threshold leaves its points pending and raises pool maxima without a refill; a lost response replays
 * its receipt and pays nothing; and content that declares no progression behaves as it did before. Since P13.6-D the player
 * spends the pending points on one choice at a time, through the same commit and under the same replay and revision rules.
 */
@SpringBootTest
class AdvancementCommandsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    AdvancementCommandsTest() { }

    /** Create a campaign at the trailhead from the pack that declares progression. */
    @BeforeEach
    void prepare() throws Exception {
        start(EncounterPack.progression());
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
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
     * Winning a fight pays its standard challenge once: one settlement under the challenge key, twenty experience, one public
     * event after the settlement's own and a receipt block. A retry of the lost response writes nothing, and winning the same
     * template again pays nothing and says nothing about experience.
     */
    @Test
    void aWonFightPaysItsChallengeOnce() {
        begin("close-rush");
        setLocalHealth("dummy", 1);
        var struck = execute(new TypedCommand.Strike("sword", "dummy"));
        assertFalse(struck.receipt().containsKey("advancement"), "a decided fight pays only when it is settled");
        assertEquals(Advancement.Standing.START, standing());
        UUID encounter = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        long vigor = maximum("vigor");

        var envelope = envelope(new TypedCommand.SettleEncounter(encounter));
        var settled = executions.execute(owner, adventure, campaign, envelope);
        assertEquals(OperationStatus.COMMITTED, settled.operation().status());
        revision = settled.operation().committedRevision();
        assertEquals(advancement(20, 20, 1, 1, 0, 0), settled.receipt().get("advancement"));
        assertEquals(List.of("ENCOUNTER_SETTLED", "EXPERIENCE_GAINED"), eventsOf(settled));
        assertEquals(JSON.readTree("{\"actorId\":\"" + player + "\",\"amount\":20,\"total\":20}"), latest("EXPERIENCE_GAINED"));
        assertEquals(new Advancement.Standing(20, 1, 0, 0), standing());
        assertEquals(vigor, maximum("vigor"), "no level, no growth");
        assertEquals(Map.of("challenge:ring-fight", JSON.readTree("{\"challengeSourceId\":\"ring-fight\",\"items\":[],"
                + "\"origin\":{\"encounterId\":\"" + encounter + "\",\"kind\":\"encounter\",\"outcome\":\"VICTORY\"},\"xp\":20}")),
                settlements());

        var before = world();
        var again = executions.execute(owner, adventure, campaign, envelope);
        assertTrue(again.replayed());
        assertEquals(settled.receipt(), again.receipt());
        assertEquals(before, world(), "the retry pays nothing");

        var second = win();
        assertFalse(second.receipt().containsKey("advancement"));
        assertEquals(List.of("ENCOUNTER_SETTLED"), eventsOf(second));
        assertEquals(1, settlements().size());
        assertEquals(20, standing().xp());
    }

    /**
     * The worked example of docs/20: at 90 experience a standard challenge reaches 110 and level two. One training point and
     * one attribute point wait to be spent, Health and Focus maxima rise by two and one, and no current value moves.
     */
    @Test
    void aLevelLeavesItsPointsPendingAndIsNoRefill() {
        force("experience = 90");
        long vigor = maximum("vigor");
        long grit = maximum("grit");
        var build = ProgressionStore.read(jdbc, campaign, player).orElseThrow().build();
        begin("close-rush");
        setLocalHealth("dummy", 1);
        execute(new TypedCommand.Strike("sword", "dummy"));
        long health = current("vigor");
        long focus = current("grit");
        var settled = execute(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));

        assertEquals(advancement(20, 110, 1, 2, 1, 1), settled.receipt().get("advancement"));
        assertEquals(List.of("ENCOUNTER_SETTLED", "EXPERIENCE_GAINED", "LEVEL_GAINED"), eventsOf(settled));
        assertEquals(JSON.readTree("{\"actorId\":\"" + player + "\",\"level\":2,\"trainingPoints\":1,\"attributePoints\":1,"
                + "\"gains\":[{\"level\":2,\"trainingPoints\":1,\"attributePoints\":1}]}"), latest("LEVEL_GAINED"));
        assertEquals(new Advancement.Standing(110, 2, 1, 1), standing());
        assertEquals(vigor + 2, maximum("vigor"));
        assertEquals(grit + 1, maximum("grit"));
        assertEquals(health, current("vigor"), "a level is not a refill");
        assertEquals(focus, current("grit"));
        assertEquals(build, ProgressionStore.read(jdbc, campaign, player).orElseThrow().build(), "nothing is spent for the player");
    }

    /** Later thresholds count from the standing already reached: an odd level grants no attribute point, an even one does. */
    @Test
    void laterLevelsAddOnlyTheirOwnPoints() {
        force("experience = 290, level = 2, training_points = 1, attribute_points = 1");
        long vigor = maximum("vigor");
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Move("grove"));
        assertEquals(new Advancement.Standing(325, 3, 2, 1), standing());
        force("experience = 599");
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        give("greatsword", 1, 1);
        execute(new TypedCommand.Wait(5));
        assertEquals(new Advancement.Standing(629, 4, 3, 2), standing());
        assertEquals(vigor + 4, maximum("vigor"), "two levels in two awards");
    }

    /** A surrender does not earn the challenge and leaves it open; the same challenge is paid when a later fight earns it. */
    @Test
    void anUnearnedChallengeStaysOpen() {
        begin("parley-ground");
        execute(new TypedCommand.AnswerOffer(offerOf(execute(new TypedCommand.Interact("lay-down-arms", "captain"))), "accept"));
        var lost = execute(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));
        assertFalse(lost.receipt().containsKey("advancement"));
        assertTrue(settlements().isEmpty());
        assertEquals(Advancement.Standing.START, standing());

        begin("parley-ground");
        execute(new TypedCommand.AnswerOffer(offerOf(execute(new TypedCommand.Interact("demand-surrender", "captain"))), "accept"));
        execute(new TypedCommand.AnswerOffer(offerOf(execute(new TypedCommand.Interact("demand-surrender", "squire"))), "accept"));
        var won = execute(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));
        assertEquals(advancement(10, 10, 1, 1, 0, 0), won.receipt().get("advancement"));
        assertEquals("HOSTILE_SURRENDER", settlements().get("challenge:parley").path("origin").path("outcome").asString());
    }

    /**
     * A quest's milestone shares the settlement of its items: one row under the quest's key, the units created once and the
     * experience after them. Coming back later pays neither again.
     */
    @Test
    void anEndedQuestPaysItsMilestoneWithItsItems() {
        execute(new TypedCommand.AcceptQuest("survey"));
        var moved = execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("ACTOR_MOVED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "ITEM_CREATED", "EXPERIENCE_GAINED"),
                eventsOf(moved));
        assertEquals("quest:survey:outcome", latest("QUEST_COMPLETED").path("sourceKey").asString());
        assertEquals(advancement(35, 35, 1, 1, 0, 0), moved.receipt().get("advancement"));
        assertEquals(Map.of("quest:survey:outcome", JSON.readTree("{\"questId\":\"survey\",\"outcomeId\":\"surveyed\","
                + "\"items\":[{\"definitionId\":\"coin\",\"quantity\":10}],\"xp\":35}")), settlements());
        assertEquals(10, quantity("coin"));
        assertEquals(1, jdbc.queryForObject("select count(*) from item_creation", Integer.class));
        assertEquals(35, standing().xp());

        assertFalse(execute(new TypedCommand.Wait(5)).receipt().containsKey("advancement"));
        assertEquals(1, settlements().size());
        assertEquals(35, standing().xp());
    }

    /** A fight and a quest that name one challenge pay it once: here the fight comes first and the quest adds its milestone. */
    @Test
    void aSharedChallengeIsPaidByTheFightThatComesFirst() {
        win();
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        give("greatsword", 1, 1);
        var returned = execute(new TypedCommand.Wait(5));
        assertEquals(advancement(10, 30, 1, 1, 0, 0), returned.receipt().get("advancement"));
        assertEquals(Set.of("challenge:ring-fight", "quest:ring-errand:outcome"), settlements().keySet());
        assertEquals("encounter", settlements().get("challenge:ring-fight").path("origin").path("kind").asString());
        assertEquals("[]", settlements().get("quest:ring-errand:outcome").path("items").toString());
    }

    /** The other order: the quest pays its milestone and the challenge in one award, and the fight then pays nothing. */
    @Test
    void aSharedChallengeIsPaidByTheQuestThatComesFirst() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        give("greatsword", 1, 1);
        var returned = execute(new TypedCommand.Wait(5));
        assertEquals(advancement(30, 30, 1, 1, 0, 0), returned.receipt().get("advancement"));
        assertEquals(1, eventsOf(returned).stream().filter("EXPERIENCE_GAINED"::equals).count(), "one award for one commit");
        assertEquals("quest", settlements().get("challenge:ring-fight").path("origin").path("kind").asString());

        assertFalse(win().receipt().containsKey("advancement"));
        assertEquals(30, standing().xp());
        assertEquals(2, settlements().size());
    }

    /** A total at its bound absorbs the excess: the fight still settles, and a later ending still commits. */
    @Test
    void aFullTotalNeverBlocksASettlement() {
        long nearly = Advancement.MAX_XP - 10;
        int level = Advancement.Profile.DEFAULT.levelFor(nearly);
        force("experience = " + nearly + ", level = " + level);
        assertEquals(advancement(10, Advancement.MAX_XP, level, level, 0, 0), win().receipt().get("advancement"));
        execute(new TypedCommand.AcceptQuest("survey"));
        assertFalse(execute(new TypedCommand.Move("grove")).receipt().containsKey("advancement"));
        assertEquals(new Advancement.Standing(Advancement.MAX_XP, level, 0, 0), standing());
        assertEquals(2, settlements().size(), "the ending is still settled once");
    }

    /** A pool the command changes and the level raises takes one version step in one commit. */
    @Test
    void aPoolCanChangeAndGrowInOneCommit() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        force("experience = 90");
        jdbc.update("update actor_resource set current_value = 3, row_version = row_version + 1 where actor_id = ? "
                + "and resource_key = 'vigor'", player);
        long maximum = maximum("vigor");
        long version = version("vigor");
        give("greatsword", 1, 1);
        UUID potion = give("potion", 1, 5);
        var drunk = execute(new TypedCommand.UseItem(potion, List.of()));
        assertEquals(advancement(30, 120, 1, 2, 1, 1), drunk.receipt().get("advancement"));
        assertEquals(List.of(Map.of("resourceKey", "vigor", "before", 3L, "after", 7L)), drunk.receipt().get("resources"));
        assertEquals(7L, current("vigor"));
        assertEquals(maximum + 2, maximum("vigor"));
        assertEquals(version + 1, version("vigor"));
    }

    /**
     * A quest whose facts are complete can end with the command that enters a fight. The entry commits, the level is reached
     * once and the new fight already uses the raised maximum.
     */
    @Test
    void anEntryCanCarryTheAwardOfAQuest() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        force("experience = 90");
        give("greatsword", 1, 1);
        long maximum = maximum("vigor");
        var entered = execute(new TypedCommand.Engage("close-rush", null));
        assertEquals(List.of("ENCOUNTER_STARTED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "EXPERIENCE_GAINED",
                "LEVEL_GAINED"), eventsOf(entered));
        assertEquals(new Advancement.Standing(120, 2, 1, 1), standing());
        assertEquals(maximum + 2, EncounterWriter.state(jdbc, campaign).orElseThrow().player().healthMax());
    }

    /**
     * The settlement of a fight looks at the quests too (P22.8), so it can end one. The commit still carries one award: the
     * challenge both name is paid once, by the fight, and the quest adds its milestone.
     */
    @Test
    void aSettlementCanCarryTheAwardOfAQuest() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        begin("close-rush");
        setLocalHealth("dummy", 1);
        execute(new TypedCommand.Strike("sword", "dummy"));
        give("greatsword", 1, 1);
        var settled = execute(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));
        assertEquals(List.of("ENCOUNTER_SETTLED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "EXPERIENCE_GAINED"),
                eventsOf(settled));
        assertEquals(advancement(30, 30, 1, 1, 0, 0), settled.receipt().get("advancement"));
        assertEquals(Set.of("challenge:ring-fight", "quest:ring-errand:outcome"), settlements().keySet());
        assertEquals("encounter", settlements().get("challenge:ring-fight").path("origin").path("kind").asString());
        assertEquals(30, standing().xp());
    }

    /** Content without a growth profile pays no experience and writes no settlement, record or receipt block. */
    @Test
    void contentWithoutProgressionIsUnchanged() throws Exception {
        start(EncounterPack.tactics());
        String record = jdbc.queryForObject("select to_jsonb(c)::text from character_state c", String.class);
        assertFalse(win().receipt().containsKey("advancement"));
        assertTrue(settlements().isEmpty());
        assertEquals(record, jdbc.queryForObject("select to_jsonb(c)::text from character_state c", String.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from campaign_event where event_type in ('EXPERIENCE_GAINED', "
                + "'LEVEL_GAINED')", Integer.class));
    }

    /** A legacy save whose pinned content cannot be loaded still settles its fight; it only earns nothing. */
    @Test
    void aSettlementWithoutPinnedContentStillReturnsToTheStory() {
        begin("close-rush");
        setLocalHealth("dummy", 1);
        execute(new TypedCommand.Strike("sword", "dummy"));
        var command = new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id());
        var snapshot = CommandExecutionService.snapshot(jdbc, campaign, player, Set.of(player), null, UUID.randomUUID(), command);
        var resolution = LocalActionResolver.resolve(command, snapshot, null, (ordinal, sides) -> {
            throw new AssertionError("a settlement draws nothing");
        });
        assertEquals(CampaignMode.EXPLORATION, resolution.world().mode());
        assertNull(resolution.advancement());
        assertTrue(resolution.rewards().isEmpty());
    }

    /** The commit refuses an award to somebody else, a raised pool the player does not own and any change of the build. */
    @Test
    void aForgedAdvancementIsNotAttributable() {
        var after = new Advancement.Standing(20, 1, 0, 0);
        UUID vigor = jdbc.queryForObject("select id from actor_resource where actor_id = ? and resource_key = 'vigor'", UUID.class, player);
        assertDoesNotThrow(() -> attribute(new AdvancementChange(player, 0, after, null, null, null,
                List.of(new AdvancementChange.Maximum(vigor, 0, 99)))));
        for (var forged : List.of(new AdvancementChange(UUID.randomUUID(), 0, after, null, null, null, List.of()),
                new AdvancementChange(player, 0, after, null, null, null,
                        List.of(new AdvancementChange.Maximum(UUID.randomUUID(), 0, 99))),
                new AdvancementChange(player, 0, after, Map.of("might", 6), null, null, List.of()),
                new AdvancementChange(player, 0, after, null, Map.of("bladework", 5), null, List.of()),
                new AdvancementChange(player, 0, after, null, null, "riposte", List.of()))) {
            assertThrows(IllegalStateException.class, () -> attribute(forged), forged.toString());
        }
    }

    /**
     * Unlocking an ability spends the training point and nothing else: one event, one row learned at this commit's revision.
     * The ability can be used at once, and the next fight freezes its reaction.
     */
    @Test
    void anUnlockedAbilityIsLearnedUsedAndFrozen() {
        force("experience = 110, level = 2, training_points = 1, attribute_points = 1");
        rejects(OperationAdmissionFailure.Kind.ABILITY_UNAVAILABLE, new TypedCommand.UseAbility("riposte", List.of()));
        long vigor = maximum("vigor");
        var learned = execute(new TypedCommand.AdvanceCharacter("ability", "riposte"));
        assertEquals(bought(110, 2, 0, 1, "ABILITY", "riposte", 0, 1), learned.receipt().get("advancement"));
        assertEquals(List.of("CHARACTER_ADVANCED"), eventsOf(learned));
        assertEquals(JSON.readTree("{\"actorId\":\"" + player + "\",\"kind\":\"ABILITY\",\"id\":\"riposte\",\"from\":0,\"to\":1,"
                + "\"trainingCost\":1,\"attributeCost\":0}"), latest("CHARACTER_ADVANCED"));
        assertEquals(new Advancement.Standing(110, 2, 0, 1), standing());
        assertEquals(vigor, maximum("vigor"));
        assertEquals(List.of(revision), jdbc.queryForList("select acquired_revision from learned_ability where campaign_id = ? "
                + "and actor_id = ? and definition_id = 'riposte' and rank = 1", Long.class, campaign, player));

        jdbc.update("update actor_resource set current_value = 3, row_version = row_version + 1 where actor_id = ? "
                + "and resource_key = 'vigor'", player);
        execute(new TypedCommand.UseAbility("riposte", List.of()));
        assertEquals(4, current("vigor"));
        begin("close-rush");
        assertTrue(EncounterWriter.state(jdbc, campaign).orElseThrow().player().sheet().reactions().stream()
                .anyMatch(reaction -> reaction.id().equals("riposte")));
    }

    /** A point spent while a moment waits takes none of the commands the player has for the choice (P22.11). */
    @Test
    void aPurchaseUsesUpNothingOfAMoment() throws Exception {
        var files = new LinkedHashMap<>(EncounterPack.progression());
        var bridge = Map.of("name", "The Bridge", "opening", "The planks creak.", "offers", 1, "exchanges", 2, "choices",
                List.of(Map.of("id", "cross", "text", "Cross it", "outcome", "It holds.")));
        files.put("moments.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions",
                List.of(Map.of("id", "bridge", "kind", "anchor", "data", bridge)))));
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        start(files);
        force("experience = 110, level = 2, training_points = 1, attribute_points = 1");
        assertEquals(List.of("TIME_PASSED", "MOMENT_BEGAN"), eventsOf(execute(new TypedCommand.Wait(5))));
        execute(new TypedCommand.AdvanceCharacter("attribute", "might"));
        execute(new TypedCommand.AdvanceCharacter("ability", "riposte"));
        assertEquals(List.of("TIME_PASSED"), eventsOf(execute(new TypedCommand.Wait(5))), "the first of the two commands");
        assertEquals(List.of("TIME_PASSED", "MOMENT_ENDED"), eventsOf(execute(new TypedCommand.Wait(5))));
    }

    /** An attribute point raises the stored value by one, and the next fight freezes the roles and Resistance that follow. */
    @Test
    void aRaisedAttributeReachesTheNextFight() {
        force("experience = 110, level = 2, training_points = 1, attribute_points = 1");
        var before = build();
        var raised = execute(new TypedCommand.AdvanceCharacter("attribute", "might"));
        assertEquals(bought(110, 2, 1, 0, "ATTRIBUTE", "might", 2, 3), raised.receipt().get("advancement"));
        assertEquals(new Advancement.Standing(110, 2, 1, 0), standing());
        assertEquals(new Advancement.Build(with(before.attributes(), "might", 3), before.skills(), before.abilities()), build());
        begin("close-rush");
        var sheet = EncounterWriter.state(jdbc, campaign).orElseThrow().player().sheet();
        assertEquals(3, sheet.roles().get("force"));
        assertEquals(13, sheet.resistance(), "ten plus the raised attribute");
        assertEquals(2, sheet.roles().get("finesse"), "the other attribute keeps its value");
    }

    /** A rank costs its new value, and holding it opens the ability that needs it. */
    @Test
    void aRankCostsItsNewValueAndOpensItsPrerequisite() {
        force("experience = 110, level = 2, training_points = 1");
        rejects(OperationAdmissionFailure.Kind.ADVANCEMENT_UNAVAILABLE, new TypedCommand.AdvanceCharacter("skill", "bladework"));
        rejects(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.AdvanceCharacter("ability", "master-riposte"));
        force("experience = 600, level = 4, training_points = 3");
        var trained = execute(new TypedCommand.AdvanceCharacter("skill", "bladework"));
        assertEquals(bought(600, 4, 0, 0, "SKILL", "bladework", 2, 3), trained.receipt().get("advancement"));
        assertEquals(3, build().skills().get("bladework"));
        assertEquals(1, build().skills().get("fieldwork"));
        force("training_points = 1");
        execute(new TypedCommand.AdvanceCharacter("ability", "master-riposte"));
        assertTrue(build().abilities().contains("master-riposte"));
    }

    /** No points, a limit, an unknown or unoffered choice, a second unlock and a pack without progression change nothing. */
    @Test
    void aChoiceThatCannotBeBoughtChangesNothing() throws Exception {
        var unavailable = OperationAdmissionFailure.Kind.ADVANCEMENT_UNAVAILABLE;
        rejects(unavailable, new TypedCommand.AdvanceCharacter("attribute", "might"));
        rejects(unavailable, new TypedCommand.AdvanceCharacter("ability", "riposte"));
        force("experience = 600, level = 4, training_points = 3, attribute_points = 2, "
                + "attributes = jsonb_set(attributes, '{might}', '4')");
        for (var choice : List.of(new TypedCommand.AdvanceCharacter("attribute", "might"),
                new TypedCommand.AdvanceCharacter("attribute", "charm"), new TypedCommand.AdvanceCharacter("skill", "might"),
                new TypedCommand.AdvanceCharacter("skill", "riposte"), new TypedCommand.AdvanceCharacter("ability", "chain-riposte"),
                new TypedCommand.AdvanceCharacter("ability", "steady"))) {
            rejects(unavailable, choice);
        }
        execute(new TypedCommand.AdvanceCharacter("ability", "riposte"));
        rejects(unavailable, new TypedCommand.AdvanceCharacter("ability", "riposte"));
        begin("close-rush");
        rejects(OperationAdmissionFailure.Kind.MODE_ILLEGAL, new TypedCommand.AdvanceCharacter("attribute", "awareness"));

        start(EncounterPack.tactics());
        force("experience = 600, level = 4, training_points = 3, attribute_points = 2");
        rejects(unavailable, new TypedCommand.AdvanceCharacter("attribute", "might"));
    }

    /** A lost answer replays and spends once; a second choice sent for the same revision is stale and spends nothing. */
    @Test
    void aLostAnswerSpendsOnceAndAStaleChoiceSpendsNothing() {
        force("experience = 600, level = 4, training_points = 3, attribute_points = 2");
        var chosen = envelope(new TypedCommand.AdvanceCharacter("attribute", "might"));
        var late = envelope(new TypedCommand.AdvanceCharacter("attribute", "awareness"));
        var first = executions.execute(owner, adventure, campaign, chosen);
        assertEquals(OperationStatus.COMMITTED, first.operation().status());
        var before = world();
        var again = executions.execute(owner, adventure, campaign, chosen);
        assertTrue(again.replayed());
        assertEquals(first.receipt(), again.receipt());
        var stale = assertThrows(OperationAdmissionFailure.class, () -> executions.execute(owner, adventure, campaign, late));
        assertEquals(OperationAdmissionFailure.Kind.STALE_REVISION, stale.kind());
        assertEquals(before, world());
        assertEquals(new Advancement.Standing(600, 4, 3, 1), standing());
    }

    /**
     * Points wait through other commands. A purchase runs no quest step, so a quest that is already complete ends with the
     * next command, and each commit carries one advancement change.
     */
    @Test
    void pointsWaitAndAPurchaseLeavesQuestsToTheNextCommand() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        force("experience = 110, level = 2, training_points = 1, attribute_points = 1");
        execute(new TypedCommand.Wait(5));
        execute(new TypedCommand.Move("grove"));
        assertEquals(new Advancement.Standing(110, 2, 1, 1), standing());
        give("greatsword", 1, 1);
        assertEquals(List.of("CHARACTER_ADVANCED"), eventsOf(execute(new TypedCommand.AdvanceCharacter("attribute", "awareness"))));
        assertTrue(settlements().isEmpty());
        assertEquals(List.of("TIME_PASSED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "EXPERIENCE_GAINED"),
                eventsOf(execute(new TypedCommand.Wait(5))));
        assertEquals(new Advancement.Standing(140, 2, 1, 0), standing());
    }

    /** The commit accepts a purchase only as the one step its command names, and that command earns nothing. */
    @Test
    void aPurchaseIsExactlyTheStepItsCommandNames() {
        force("experience = 110, level = 2, training_points = 1, attribute_points = 1");
        var build = build();
        var raise = new TypedCommand.AdvanceCharacter("attribute", "might");
        var paid = new Advancement.Standing(110, 2, 1, 0);
        var step = with(build.attributes(), "might", 3);
        assertDoesNotThrow(() -> attribute(new AdvancementChange(player, 0, paid, step, null, null, List.of()), raise));
        for (var forged : List.of(
                new AdvancementChange(player, 0, paid, with(build.attributes(), "might", 4), null, null, List.of()),
                new AdvancementChange(player, 0, paid, with(step, "awareness", 3), null, null, List.of()),
                new AdvancementChange(player, 0, paid, null, with(build.skills(), "bladework", 3), null, List.of()),
                new AdvancementChange(player, 0, paid, null, null, "riposte", List.of()),
                new AdvancementChange(player, 0, paid, null, null, null, List.of()),
                new AdvancementChange(player, 0, new Advancement.Standing(110, 2, 1, 2), step, null, null, List.of()),
                new AdvancementChange(player, 0, new Advancement.Standing(200, 2, 1, 0), step, null, null, List.of()),
                new AdvancementChange(UUID.randomUUID(), 0, paid, step, null, null, List.of()))) {
            assertThrows(IllegalStateException.class, () -> attribute(forged, raise), forged.toString());
        }
    }

    /** The receipt copies only the named advancement members, and only from receipts the local resolver wrote. */
    @Test
    void theReceiptProjectsAnAllowlist() {
        String block = "\"advancement\":{\"gained\":0,\"experience\":110,\"fromLevel\":2,\"level\":2,\"trainingPoints\":0,"
                + "\"attributePoints\":1,\"changes\":[{\"kind\":\"SKILL\",\"id\":\"fieldwork\",\"from\":1,\"to\":2,\"secret\":true}],"
                + "\"rowVersion\":7}";
        var view = CommandReceipts.project("{\"details\":{\"resolver\":\"local-v1\"," + block + "}}");
        assertEquals(Map.of("gained", 0L, "experience", 110L, "fromLevel", 2, "level", 2, "trainingPoints", 0,
                "attributePoints", 1, "changes", List.of(Map.of("kind", "SKILL", "id", "fieldwork", "from", 1, "to", 2))),
                view.get("advancement"));
        assertFalse(CommandReceipts.project("{\"details\":{" + block + "}}").containsKey("advancement"));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Register a pack and create a campaign from it through production code. */
    private void start(Map<String, byte[]> files) throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Growth", "growth", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    /** Win {@code close-rush} and settle it. */
    private CommandExecutionService.Execution win() {
        begin("close-rush");
        setLocalHealth("dummy", 1);
        execute(new TypedCommand.Strike("sword", "dummy"));
        return execute(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));
    }

    private void begin(String template) {
        execute(new TypedCommand.Engage(template, null));
        execute(new TypedCommand.RollInitiative());
        assertTrue(EncounterWriter.state(jdbc, campaign).orElseThrow().playerDecision());
    }

    private CommandExecutionService.Execution execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, envelope(command));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
        return execution;
    }

    private OperationAdmissionService.Command envelope(TypedCommand command) {
        return new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, command.type(), command.payload());
    }

    /** Submit a command that must be refused with this category and change nothing. */
    private void rejects(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        var before = world();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> executions.execute(owner, adventure, campaign,
                envelope(command)), command.toString());
        assertEquals(kind, failure.kind(), command.toString());
        assertEquals(before, world(), "a refusal writes nothing: " + command);
    }

    /** Run the commit's attribution check on a plan without a typed command that carries only this change. */
    private void attribute(AdvancementChange change) {
        attribute(change, null);
    }

    /** Run the commit's attribution check on a plan that carries only this change for this command, or for none. */
    private void attribute(AdvancementChange change, TypedCommand command) {
        var intent = command == null ? null : new CommandIntent(owner, UUID.randomUUID().toString(), 0, command);
        var context = new ResolvedCommit.Context(adventure, campaign, UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), 0, 2,
                new MutationLeaseService.Token(UUID.randomUUID(), 1));
        var event = new ResolvedCommit.Event(player, null, EventVisibility.PUBLIC,
                new CampaignEvent.Body("EXPERIENCE_GAINED", 1, 1, "{}"));
        CommandRules.requireAttributed(jdbc, campaign, Set.of(player), new ResolvedCommit(context,
                new ResolvedCommit.WorldChange(true, 0, CampaignMode.EXPLORATION, null), List.of(), List.of(event), List.of(),
                "{}", false, ResolvedCommit.Preparation.NONE, intent, List.of(), List.of(), ItemPlan.NONE, QuestChanges.NONE,
                List.of(), null, null, null, List.of(), change));
    }

    /** The receipt block of an award. */
    private static Map<String, Object> advancement(long gained, long experience, int fromLevel, int level, int training,
            int attributes) {
        return Map.of("gained", gained, "experience", experience, "fromLevel", fromLevel, "level", level, "trainingPoints",
                training, "attributePoints", attributes, "changes", List.of());
    }

    /** The receipt block of a purchase: nothing gained, the level unchanged and one part of the build a step higher. */
    private static Map<String, Object> bought(long experience, int level, int training, int attributes, String kind, String id,
            int from, int to) {
        var block = new LinkedHashMap<>(advancement(0, experience, level, level, training, attributes));
        block.put("changes", List.of(Map.of("kind", kind, "id", id, "from", from, "to", to)));
        return block;
    }

    /** The same values with one of them replaced. */
    private static Map<String, Integer> with(Map<String, Integer> values, String key, int value) {
        var changed = new LinkedHashMap<>(values);
        changed.put(key, value);
        return changed;
    }

    /** The identity of the offer a receipt lists as waiting for an answer. */
    private static String offerOf(CommandExecutionService.Execution execution) {
        var combat = (Map<?, ?>) execution.receipt().get("combat");
        return (String) ((Map<?, ?>) ((Map<?, ?>) combat.get("options")).get("offer")).get("offerId");
    }

    private Advancement.Standing standing() {
        return ProgressionStore.read(jdbc, campaign, player).orElseThrow().standing();
    }

    private Advancement.Build build() {
        return ProgressionStore.read(jdbc, campaign, player).orElseThrow().build();
    }

    /** Set columns of the advancement record directly, with the version step its trigger requires. */
    private void force(String assignments) {
        jdbc.update("update character_state set " + assignments + ", row_version = row_version + 1 where campaign_id = ? "
                + "and actor_id = ?", campaign, player);
    }

    /** Every reward settled for the player, by source key. */
    private Map<String, JsonNode> settlements() {
        var settled = new LinkedHashMap<String, JsonNode>();
        jdbc.query("select source_key, rewards::text from reward_settlement where campaign_id = ? and recipient_key = ? "
                + "order by source_key", row -> {
                    settled.put(row.getString(1), JSON.readTree(row.getString(2)));
                }, campaign, player.toString());
        return settled;
    }

    /** The event types one committed operation wrote, in order. */
    private List<String> eventsOf(CommandExecutionService.Execution execution) {
        return jdbc.queryForList("select event_type from campaign_event where campaign_id = ? and sequence between ? and ? "
                + "order by sequence", String.class, campaign, execution.receipt().get("firstEventSequence"),
                execution.receipt().get("lastEventSequence"));
    }

    /** The payload of the latest event of a type. */
    private JsonNode latest(String type) {
        return JSON.readTree(jdbc.queryForObject("select payload::text from campaign_event where campaign_id = ? "
                + "and event_type = ? order by sequence desc limit 1", String.class, campaign, type));
    }

    /** Insert a stack held by the player, outside any command (a test-only way to stock the inventory). */
    private UUID give(String definition, int quantity, int maxStack) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into item_instance (id, campaign_id, actor_id, definition_id, quantity, maximum_stack, "
                + "acquired_revision) values (?, ?, ?, ?, ?, ?, 0)", id, campaign, player, definition, quantity, maxStack);
        return id;
    }

    private int quantity(String definition) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where campaign_id = ? "
                + "and actor_id = ? and definition_id = ?", Integer.class, campaign, player, definition);
    }

    private long maximum(String resource) {
        return pool("maximum_value", resource);
    }

    private long current(String resource) {
        return pool("current_value", resource);
    }

    private long version(String resource) {
        return pool("row_version", resource);
    }

    private long pool(String column, String resource) {
        return jdbc.queryForObject("select " + column + " from actor_resource where actor_id = ? and resource_key = ?",
                Long.class, player, resource);
    }

    private void setLocalHealth(String participant, int value) {
        jdbc.update("update encounter_participant set health_current = ?, status = ?, row_version = row_version + 1 "
                + "where participant_id = ? and encounter_id = (select id from encounter where campaign_id = ? "
                + "and phase not in ('SETTLED', 'NARRATIVE_RESUME'))", value, value == 0 ? "DEFEATED" : "ACTIVE", participant, campaign);
    }

    /** Every table a command can touch, for exact before/after comparison. */
    private Map<String, List<String>> world() {
        var tables = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "actor_resource", "actor_condition", "campaign_event", "operation_journal",
                "operation_random_draw", "canonical_outbox", "encounter", "encounter_participant", "item_instance",
                "character_state", "learned_ability", "reward_settlement", "item_creation", "quest_state")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }
}
