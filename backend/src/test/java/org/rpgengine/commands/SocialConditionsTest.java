package org.rpgengine.commands;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.commands.TypedCommand.Promise;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.narration.CharacterReplyAssembler;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Conditions over the social world on real PostgreSQL (P22.8, ADR 0086). Every condition is what one hidden-until-then quest waits for, so
 * the quests that become available with a command are the conditions that came true with it. The suite proves when each of them does: at
 * once for what the command itself says or settles, with the next command for what its commit works out afterwards, and never for what did
 * not happen.
 */
@SpringBootTest
class SocialConditionsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, Object> TRUST = Map.of("bond", Map.of("npc", "warden", "dimension", "trust"));
    /** Quests by the condition they wait for. Those that begin with {@code no-} wait for something no case brings about. */
    private static final Map<String, Map<String, Object>> QUESTS = Map.ofEntries(
            Map.entry("met-warden", Map.of("met", "warden")), Map.entry("met-ranger", Map.of("met", "ranger")),
            Map.entry("spoken", Map.of("spokenWith", "warden")), Map.entry("no-talk", Map.of("spokenWith", "ranger")),
            Map.entry("along", Map.of("companion", "warden")),
            Map.entry("trusted", Map.of("ge", List.of(TRUST, 5))), Map.entry("no-trust", Map.of("lt", List.of(TRUST, 0))),
            Map.entry("known", Map.of("bondStage", Map.of("npc", "warden", "id", "known"))),
            Map.entry("rumored", Map.of("heard", Map.of("of", "trailhead", "fact", "bridge"))),
            Map.entry("told", Map.of("knows", Map.of("of", "warden", "fact", "owed"))),
            Map.entry("told-heard", Map.of("heard", Map.of("of", "warden", "fact", "owed"))),
            Map.entry("no-fact", Map.of("heard", Map.of("of", "ranger", "fact", "left"))),
            Map.entry("promised", promise("open")), Map.entry("kept", promise("kept")), Map.entry("broken", promise("broken")),
            Map.entry("released", promise("released")),
            Map.entry("fought", Map.of("encounterEnded", Map.of("encounter", "trail-ambush"))),
            Map.entry("fled", Map.of("encounterEnded", Map.of("encounter", "trail-ambush", "verdicts", List.of("escape", "stalemate")))),
            Map.entry("no-victory", Map.of("encounterEnded", Map.of("encounter", "trail-ambush", "verdicts", List.of("victory")))));
    @Autowired private CommandExecutionService execution;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private CharacterReplyAssembler replies;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID warden;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    SocialConditionsTest() { }

    /** Create the campaign at the trailhead, where the warden stands and the ambush can happen. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Conditions", "conditions", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(social(EncounterPack.tactics()))))).revisionId();
        campaign = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content, "Campaign",
                SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null))).campaignId();
        warden = CreatedNpcs.id(jdbc, campaign, "warden");
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /**
     * Words count with the command that says them: whom they are for, what they teach and the stage they begin. What the commit makes of
     * them counts from the next command: the bond, and who comes along because of it. Whom the player sees on arrival counts then too.
     */
    @Test
    void whatIsSaidCountsAtOnce() {
        assertEquals(List.of(), opened(new TypedCommand.Wait(60)));
        assertEquals(List.of("met-warden"), opened(new TypedCommand.Wait(60)));
        refused(new TypedCommand.Speak(warden, "What will you do about it?", "plan"));

        assertEquals(List.of("spoken"), opened(new TypedCommand.Speak(warden, "Good morning")));
        // The quest is in the player's journal and not in the warden's ears: he still answers for himself, and hears the words only.
        assertEquals(1, replies.assemble(latest()).orElseThrow().heard().size());
        assertEquals(List.of("trusted"), opened(new TypedCommand.Wait(60)));

        assertEquals(List.of("rumored"), opened(new TypedCommand.Speak(warden, "Have you heard anything?", "news")));
        assertEquals(List.of("along", "told", "told-heard"), opened(new TypedCommand.Speak(warden, "Whom do you still owe?", "debt")));
        assertEquals(List.of("known"), opened(new TypedCommand.Speak(warden, "Have you always walked this road?", "road")));
        // A question can wait for such a condition like a quest does.
        assertEquals(List.of(), opened(new TypedCommand.Speak(warden, "What will you do about it?", "plan")));

        assertEquals(List.of(), opened(new TypedCommand.Move("grove")));
        assertEquals(List.of("met-ranger"), opened(new TypedCommand.Wait(60)));
        assertEquals(List.of(), opened(new TypedCommand.Wait(60)));
        assertEquals(List.of("along", "known", "met-ranger", "met-warden", "rumored", "spoken", "told", "told-heard", "trusted"),
                everything());
    }

    /** A promise is open as soon as it is made, and how it ends counts from the next command. */
    @Test
    void aPromiseCountsByHowItEnds() {
        run(new TypedCommand.Wait(60));
        assertEquals(List.of("met-warden", "promised", "spoken"), opened(promising(new Promise(Kept.RETURN, null, null))));
        assertEquals(List.of("trusted"), opened(new TypedCommand.Move("grove")));
        assertEquals(List.of("met-ranger"), opened(new TypedCommand.Move("trailhead")));
        assertEquals(List.of(), opened(new TypedCommand.Speak(warden, "Here I am.")));
        assertEquals(List.of("along", "kept"), opened(new TypedCommand.Wait(60)));

        assertEquals(List.of(), opened(promising(new Promise(Kept.WORD, null, 60L))));
        assertEquals(List.of(), opened(new TypedCommand.Wait(120)));
        assertEquals(List.of("broken"), opened(new TypedCommand.Wait(60)));

        run(promising(new Promise(Kept.WORD, null, null)));
        assertEquals(List.of(), opened(new TypedCommand.ReleasePromise(open())));
        assertEquals(List.of("released"), opened(new TypedCommand.Wait(60)));
    }

    /** Only saying that a promise is kept opens nothing, because the engine did not see it (ADR 0079). */
    @Test
    void aWordIsNotAKeptPromise() {
        run(promising(new Promise(Kept.WORD, null, null)));
        run(new TypedCommand.KeepPromise(open()));
        run(new TypedCommand.Wait(60));
        assertEquals(List.of("met-warden", "promised", "spoken", "trusted"), everything());
    }

    /**
     * No step of a fight that goes on opens anything. Its settlement does, by the verdict, and it changes a life that waited for it: the
     * ranger hears of the ambush far away and leaves.
     */
    @Test
    void aFightCountsWhenItIsSettled() {
        run(new TypedCommand.Wait(60));
        assertEquals(List.of("met-warden"), opened(new TypedCommand.Engage("trail-ambush", null)));
        assertEquals(List.of(), opened(new TypedCommand.RollInitiative()));
        assertEquals(List.of(), opened(new TypedCommand.MoveZone("escape-route")));
        var fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        assertEquals(List.of("fled", "fought"), opened(new TypedCommand.SettleEncounter(fight)));
        assertEquals("EXPLORATION", jdbc.queryForObject("select mode from campaign where id = ?", String.class, campaign));
        assertEquals("AWAY", jdbc.queryForObject("select life_status from actor where id = ?", String.class,
                CreatedNpcs.id(jdbc, campaign, "ranger")));
        assertEquals(List.of("ENCOUNTER_SETTLED PUBLIC", "LIFE_CHANGED INTERNAL"), jdbc.queryForList("select event_type || ' ' || "
                + "visibility from campaign_event where campaign_id = ? and state_revision = ? and event_type in ('ENCOUNTER_SETTLED', "
                + "'LIFE_CHANGED') order by sequence", String.class, campaign, revision()));
        assertEquals(List.of(), opened(new TypedCommand.Wait(60)));
        assertEquals(List.of("fled", "fought", "met-warden"), everything());
    }

    /** A fight lets an open moment pass, none begins while it lasts, and its settlement can bring one (P22.11). */
    @Test
    void aFightLeavesNoRoomForMoments() {
        run(promising(new Promise(Kept.WORD, null, null)));
        assertEquals(List.of(), moments(new TypedCommand.ReleasePromise(open())));
        assertEquals(List.of("MOMENT_BEGAN warning"), moments(new TypedCommand.Wait(60)));
        assertEquals(List.of("MOMENT_ENDED warning"), moments(new TypedCommand.Engage("trail-ambush", null)));
        assertEquals(List.of(), moments(new TypedCommand.RollInitiative()));
        assertEquals(List.of(), moments(new TypedCommand.MoveZone("escape-route")));
        var fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        assertEquals(List.of("MOMENT_BEGAN aftermath"), moments(new TypedCommand.SettleEncounter(fight)));
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static Map<String, Object> promise(String status) {
        return Map.of("promise", Map.of("to", "warden", "status", status));
    }

    /**
     * The encounter pack with one quest for each condition. The warden trusts whoever speaks with them, by 5 of 20 the first time in a day,
     * and travels along from 8; the ranger in the grove leaves after an escape from the ambush.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, byte[]> social(Map<String, byte[]> files) {
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(
                npc("warden", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead",
                        "facts", List.of(fact("owed", "The warden owes the miller a winter's work."),
                                fact("plan", "The warden will work for the miller.")),
                        "topics", List.of(Map.of("id", "road", "ask", "Have you always walked this road?", "deepens", "known"),
                                Map.of("id", "news", "ask", "Have you heard anything?", "rumors", true),
                                Map.of("id", "debt", "ask", "Whom do you still owe?", "reveals", List.of(Map.of("fact", "owed"))),
                                Map.of("id", "plan", "ask", "What will you do about it?", "when", QUESTS.get("told"), "reveals",
                                        List.of(Map.of("fact", "plan")))),
                        "relationship", Map.of("dimensions", List.of(Map.of("id", "trust", "min", -20, "max", 20)),
                                "causes", List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta", 5)),
                                "companion", Map.of("dimension", "trust", "atLeast", 8),
                                "stages", Map.of("dimension", "trust", "steps",
                                        List.of(Map.of("id", "known", "name", "Familiar faces", "atLeast", 3)))))),
                npc("ranger", Map.of("name", "Ranger", "role", "Keeper of the grove", "location", "grove",
                        "facts", List.of(fact("left", "The ranger left when the ambush was over.")),
                        "life", Map.of("changes", List.of(Map.of("id", "leaves", "to", "away", "when", QUESTS.get("fled"), "fact",
                                "left")))))))));
        // One moment waits for a promise nobody has to keep any more, the other for the escape; both only matter to one case.
        files.put("moments.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(
                Map.of("id", "warning", "kind", "anchor", "data", Map.of("name", "A Warning", "opening", "Somebody whistles.", "when",
                        promise("released"), "choices", List.of(Map.of("id", "hide", "text", "Hide", "outcome", "Nobody comes.")))),
                Map.of("id", "aftermath", "kind", "anchor", "data", Map.of("name", "Quiet Again", "opening", "The road is empty.", "when",
                        QUESTS.get("fled")))))));
        var places = (Map<String, Object>) JSON.readValue(files.get("locations.json"), Map.class);
        var trailhead = ((List<Map<String, Object>>) places.get("definitions")).stream()
                .filter(place -> place.get("id").equals("trailhead")).findFirst().orElseThrow();
        ((Map<String, Object>) trailhead.get("data")).put("facts", List.of(Map.of("id", "bridge", "text", "The old bridge will not last.",
                "visibility", "secret", "rumor", Map.of("truth", "false", "from", List.of("warden")))));
        files.put("locations.json", JSON.writeValueAsBytes(places));
        var quests = (Map<String, Object>) JSON.readValue(files.get("quests.json"), Map.class);
        var listed = new ArrayList<>((List<Object>) quests.get("definitions"));
        QUESTS.forEach((id, when) -> listed.add(Map.of("id", id, "kind", "quest", "data", Map.of("name", "Quest " + id, "summary",
                "Waits for its condition.", "initialStatus", "undiscovered", "availableWhen", when, "objectives", List.of(Map.of("id",
                        "wait", "description", "Wait for years.", "when", Map.of("ge", List.of(Map.of("worldTime", "days"), 900)))),
                "outcomes", List.of(Map.of("id", "waited", "kind", "success", "when", Map.of("objective", Map.of("quest", id, "id",
                        "wait"))))))));
        quests.put("definitions", listed);
        files.put("quests.json", JSON.writeValueAsBytes(quests));
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        var paths = new ArrayList<Object>((List<Object>) manifest.get("files"));
        paths.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", paths);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return files;
    }

    private static Map<String, Object> npc(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    /** Words to the warden that are a promise. */
    private TypedCommand promising(Promise promise) {
        return new TypedCommand.Speak(warden, "You have my word.", null, promise);
    }

    /** The one open promise. */
    private UUID open() {
        return jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = 'OPEN'", UUID.class, campaign);
    }

    /** Commit one command and name the quests that became available with it. */
    private List<String> opened(TypedCommand command) {
        run(command);
        return jdbc.queryForList("select payload ->> 'questId' from campaign_event where campaign_id = ? and state_revision = ? and "
                + "event_type = 'QUEST_AVAILABLE' order by 1", String.class, campaign, revision());
    }

    /** Commit one command and name the moments that began and ended with it. */
    private List<String> moments(TypedCommand command) {
        run(command);
        return jdbc.queryForList("select event_type || ' ' || (payload ->> 'momentId') from campaign_event where campaign_id = ? and "
                + "state_revision = ? and event_type in ('MOMENT_BEGAN', 'MOMENT_ENDED') order by sequence", String.class, campaign,
                revision());
    }

    /** Every quest that became available so far. */
    private List<String> everything() {
        return jdbc.queryForList("select payload ->> 'questId' from campaign_event where campaign_id = ? and event_type = "
                + "'QUEST_AVAILABLE' order by 1", String.class, campaign);
    }

    private void run(TypedCommand command) {
        var result = execution.execute(owner, adventure, campaign, envelope(command));
        assertEquals(OperationStatus.COMMITTED, result.operation().status(), command.toString());
    }

    /** A question whose condition does not hold is refused like one that does not exist. */
    private void refused(TypedCommand command) {
        assertEquals(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, assertThrows(OperationAdmissionFailure.class,
                () -> execution.execute(owner, adventure, campaign, envelope(command))).kind());
    }

    private OperationAdmissionService.Command envelope(TypedCommand command) {
        return new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), command.type(), command.payload());
    }

    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
    }

    /** The narration of the latest commit, asked for the first time. */
    private NarrationPort.Request latest() {
        UUID operation = jdbc.queryForObject("select operation_id from campaign_event where campaign_id = ? order by sequence desc limit 1",
                UUID.class, campaign);
        return new NarrationPort.Request(adventure, campaign, operation, revision(), 1, UUID.randomUUID(), 0);
    }
}
