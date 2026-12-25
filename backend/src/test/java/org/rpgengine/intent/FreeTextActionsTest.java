package org.rpgengine.intent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.intent.FreeTextActions.Command;
import org.rpgengine.intent.FreeTextActions.Reading;
import org.rpgengine.intent.FreeTextActions.Request;
import org.rpgengine.intent.FreeTextActions.View;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What becomes of typed words, over PostgreSQL and the real scheduler with a scripted runtime (P08.8-E): a proposal, a question or a
 * reason, judged on the campaign as it is; and no interpretation changes, stores or logs anything. Without the scheduler's timer
 * every step runs on the test's thread.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class FreeTextActionsTest {
    private static final String WORDS = "I walk to the grove.";
    @Autowired private IntentContextAssembler assembler;
    @Autowired private ActionReader reader;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private TaskLedger ledger;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private final Hand clock = new Hand();
    private RulePackFixture fixture;
    private RulePackFixture.World world;
    private IntentTaskPort port;
    private FreeTextActions actions;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    FreeTextActionsTest() { }

    /** Build the campaign of {@link RulePackFixture} and an interpreter with nothing scripted. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        UUID owner = UUID.randomUUID();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", owner);
        fixture = new RulePackFixture(registry, creation, entities, manager);
        world = fixture.create(owner);
        port = new IntentTaskPort();
        actions = actions(IntentSettings.defaults(), port);
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** A proposal is the command the ordinary route takes. It changes nothing by itself, and is out of date once it was used. */
    @Test
    void aProposalWaitsForTheConfirmation() {
        String before = canonical();
        port.then(FreeTextActionsTest::walk);
        var request = request(0, WORDS, null);
        var proposed = interpret(request);
        assertEquals(new View(request.requestId(), world.campaign(), 0, "proposed", null,
                new Command("MOVE", Map.of("destinationId", "grove")), null, "en"), proposed);
        assertEquals(proposed, read(request));
        assertEquals(before, canonical(), "an interpretation changes no revision, time, event, operation or random draw");
        assertEquals("interpreter|INTERACTIVE|COMPLETED", jdbc.queryForObject("select role || '|' || work_class || '|' || status "
                + "from inference_task", String.class));

        executions.execute(world.owner(), world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), proposed.baseRevision(), proposed.command().commandType(), proposed.command().payload()));
        assertEquals("grove", jdbc.queryForObject("select location_id from actor where id = ?", String.class, world.player()));
        assertEnd("stale", null, read(request));
    }

    /** Every kind of command comes back under the identities the command route knows. */
    @Test
    void everyKindOfActionCanBeProposed() {
        port.then(asked -> asked.proposes("WAIT", Map.of("waitSeconds", 600)))
                .then(asked -> asked.proposes("SPEAK", Map.of("recipientActorId", world.warden().toString(), "speechText", "Hello.")))
                .then(asked -> asked.proposes("USE_ABILITY", Map.of("abilityId", asked.ability("Ability focus"),
                        "targetActorIds", List.of(world.warden().toString()))));
        assertEquals(new Command("WAIT", new TypedCommand.Wait(600).payload()), interpret(request(0, "I wait", null)).command());
        assertEquals(new Command("SPEAK", new TypedCommand.Speak(world.warden(), "Hello.").payload()),
                interpret(request(0, "I say to the warden: Hello.", null)).command());
        assertEquals(new Command("USE_ABILITY", new TypedCommand.UseAbility("focus", List.of(world.warden())).payload()),
                interpret(request(0, "I focus on the warden", null)).command());
    }

    /** A proposal the rules refuse now comes with the code a submission would get, and with no command. */
    @Test
    void aProposalTheRulesRefuseHasNoCommand() {
        port.then(asked -> asked.proposes("USE_ABILITY", Map.of("abilityId", asked.ability("Ability rally"))));
        assertEnd("refused", "COMMAND_PREREQUISITE_UNMET", interpret(request(0, "I rally", null)));
    }

    /** What is no action, and what brought no answer, says why in a fixed word. */
    @Test
    void everyOtherEndHasAReason() {
        for (String reason : List.of("unsupported-intention", "missing-information", "not-permitted")) {
            port.then(asked -> asked.declines(reason));
            assertEnd("declined", reason, interpret(request(0, WORDS, null)));
        }
        int sent = port.seen.size();
        port.then(asked -> asked.proposes("MOVE", Map.of("destinationId", "ridge")))
                .then(asked -> asked.proposes("SPEAK", Map.of("recipientActorId", world.warden().toString(), "speechText", "Obey me.")));
        assertEnd("failed", "invalid-output", interpret(request(0, WORDS, null)));
        assertEquals(sent + 2, port.seen.size(), "an unlisted place is repaired once, and words the player never typed end it");
        port.then(asked -> asked.ends(TaskResult.Status.FAILED, "turn-failed"));
        assertEnd("failed", "error", interpret(request(0, WORDS, null)));
        port.then(asked -> asked.ends(TaskResult.Status.UNAVAILABLE, "slot-unassigned"));
        assertEnd("failed", "no-model", interpret(request(0, WORDS, null)));
    }

    /** A runtime's own codes are mapped; none of them leaves the engine. */
    @Test
    void theCodesOfARuntimeBecomeAFewReasons() {
        assertEquals("timed-out", FreeTextActions.reason(TaskResult.Status.TIMED_OUT, "turn-timeout"));
        assertEquals("timed-out", FreeTextActions.reason(TaskResult.Status.REJECTED, "queue-timeout"));
        for (String code : List.of("slot-unassigned", "slot-unsupported", "slot-backend-mismatch", "slot-unavailable",
                "catalog-unavailable")) {
            assertEquals("no-model", FreeTextActions.reason(TaskResult.Status.UNAVAILABLE, code), code);
        }
        for (String code : List.of("queue-full", "quota-exhausted", "inference-suspended", "account-usage-limit",
                "account-rate-limit", "service-overloaded")) {
            assertEquals("limit", FreeTextActions.reason(TaskResult.Status.REJECTED, code), code);
        }
        assertEquals("unavailable", FreeTextActions.reason(TaskResult.Status.UNAVAILABLE, UnavailableTaskPort.REASON));
        assertEquals("unavailable", FreeTextActions.reason(TaskResult.Status.FAILED, "account-unauthorized"));
        assertEquals("error", FreeTextActions.reason(TaskResult.Status.UNRESOLVED, "port-contract"));
        assertEquals("error", FreeTextActions.reason(TaskResult.Status.REJECTED, "stale-campaign-generation"));
    }

    /** Choosing a reading proposes. One that names everything needs no second task; any other is interpreted within the reading. */
    @Test
    void aChosenReadingProposes() {
        port.then(asked -> asked.asks("What do you do?", List.of(IntentTaskPort.reading("go", "Walk there", "MOVE", "d1"),
                IntentTaskPort.reading("help", "Help the warden", "USE_ABILITY", asked.ability("Ability focus"),
                        world.warden().toString()),
                IntentTaskPort.reading("talk", "Speak to the warden", "SPEAK", world.warden().toString()),
                IntentTaskPort.reading("aid", "Help somebody", "USE_ABILITY", asked.ability("Ability focus")))));
        String words = "I turn to the warden: Hello.";
        var first = request(0, words, null);
        var asked = interpret(first);
        assertEquals("clarification", asked.status());
        assertNull(asked.command());
        assertEquals("What do you do?", asked.clarification().question());
        assertEquals(List.of("go", "help", "talk", "aid"), asked.clarification().readings().stream()
                .map(FreeTextActions.Choice::readingId).toList());

        assertEquals(new Command("MOVE", Map.of("destinationId", "grove")),
                interpret(request(0, words, new Reading(first.requestId(), "go"))).command());
        assertEquals(new Command("USE_ABILITY", new TypedCommand.UseAbility("focus", List.of(world.warden())).payload()),
                interpret(request(0, words, new Reading(first.requestId(), "help"))).command());
        assertEquals(1, port.seen.size(), "both readings were complete");

        port.then(narrowed -> narrowed.proposes("SPEAK", Map.of("recipientActorId", world.warden().toString(), "speechText", "Hello.")));
        assertEquals("SPEAK", interpret(request(0, words, new Reading(first.requestId(), "talk"))).command().commandType());
        assertEquals("[\"SPEAK\"]", port.seen.getLast().context().path("allowedIntentKinds").toString());
        assertTrue(port.seen.getLast().context().path("facts").toString().contains("The player chose: Speak to the warden"));
        port.then(narrowed -> narrowed.declines("missing-information"));
        assertEnd("declined", "missing-information", interpret(request(0, words, new Reading(first.requestId(), "aid"))));
        assertEquals(3, port.seen.size(), "an ability without its target is not complete");
    }

    /** A reading belongs to its question, its words and its state. */
    @Test
    void anotherReadingIsRefused() {
        port.then(FreeTextActionsTest::ask);
        var first = request(0, WORDS, null);
        interpret(first);
        refused("COMMAND_INTERPRETATION_UNKNOWN", request(0, WORDS, new Reading(UUID.randomUUID(), "go")));
        refused("COMMAND_INVALID", request(0, WORDS, new Reading(first.requestId(), "other")));
        refused("COMMAND_INVALID", request(0, "I stay", new Reading(first.requestId(), "go")));
        execute(0, new TypedCommand.Wait(60));
        refused("COMMAND_STALE_REVISION", request(1, WORDS, new Reading(first.requestId(), "go")));
        assertEnd("stale", null, read(first));
        assertEquals(1, port.seen.size());
    }

    /** After two answered questions a third one is not asked. */
    @Test
    void questionsDoNotGoOnForever() {
        Reading reading = null;
        for (int question = 0; question < FreeTextActions.MAX_QUESTIONS; question++) {
            port.then(FreeTextActionsTest::ask);
            var request = request(0, WORDS, reading);
            assertEquals("clarification", interpret(request).status());
            reading = new Reading(request.requestId(), "stay");
        }
        port.then(FreeTextActionsTest::ask);
        assertEnd("declined", "missing-information", interpret(request(0, WORDS, reading)));
    }

    /** Unusable words and an older revision ask nothing. */
    @Test
    void unusableRequestsAskNothing() {
        for (String words : List.of("", "  ", "\u0007", "x".repeat(4001))) {
            refused("COMMAND_INVALID", request(0, words, null));
        }
        refused("COMMAND_STALE_REVISION", request(1, WORDS, null));
        assertEquals(0, port.seen.size());
        assertEquals(0, jdbc.queryForObject("select count(*) from inference_task", Integer.class));
    }

    /** An equal request replays, another one under its identity is refused, and neither tells a stranger anything. */
    @Test
    void anIdentityBelongsToOneRequest() throws Exception {
        port.then(FreeTextActionsTest::walk);
        var request = request(0, WORDS, null);
        assertEquals(interpret(request), interpret(request));
        assertEquals(1, port.seen.size());
        refused("COMMAND_REQUEST_CONFLICT", new Request(request.requestId(), 0, "I stay", null));

        var foreign = fixture.create();
        for (var scope : List.of(new UUID[] {foreign.owner(), world.adventure()}, new UUID[] {world.owner(), foreign.adventure()})) {
            assertThrows(PlayPanels.ScopeUnavailable.class, () -> actions.interpret(scope[0], scope[1], world.campaign(), request));
            assertThrows(PlayPanels.ScopeUnavailable.class,
                    () -> actions.read(scope[0], scope[1], world.campaign(), request.requestId()));
            assertThrows(PlayPanels.ScopeUnavailable.class,
                    () -> actions.cancel(scope[0], scope[1], world.campaign(), UUID.randomUUID()));
        }
        unknown(actions, new Request(UUID.randomUUID(), 0, WORDS, null));
    }

    /** A stop, by the player or by newer words, wins over an answer that comes late. */
    @Test
    void aStopWinsOverALateAnswer() {
        port.waits().waits();
        var first = request(0, WORDS, null);
        var second = request(0, "I walk on.", null);
        assertEnd("pending", null, interpret(first));
        assertEquals("pending", interpret(second).status());
        assertEnd("cancelled", null, read(first));
        assertEquals(List.of(port.seen.getFirst().request().taskId()), port.cancelled);
        port.open.getFirst().complete(walk(port.seen.getFirst()));
        assertEnd("cancelled", null, read(first));

        assertEquals("I walk on.", port.seen.get(1).context().path("playerText").asString());
        assertEnd("cancelled", null, cancel(second));
        port.open.get(1).complete(walk(port.seen.get(1)));
        assertEnd("cancelled", null, read(second));
        assertEnd("cancelled", null, cancel(second));

        port.then(FreeTextActionsTest::walk);
        var third = request(0, WORDS, null);
        interpret(third);
        assertEquals("proposed", cancel(third).status(), "one that has ended stays as it is");
    }

    /** An unfinished interpretation of an older state ends, and its task with it. */
    @Test
    void anAnswerToAnOlderStateIsStale() {
        port.waits();
        var request = request(0, WORDS, null);
        interpret(request);
        execute(0, new TypedCommand.Wait(60));
        assertEnd("stale", null, read(request));
        assertEquals(1, port.cancelled.size());
        port.open.getFirst().complete(walk(port.seen.getFirst()));
        assertEnd("stale", null, read(request));

        port.then(FreeTextActionsTest::walk);
        var spoken = request(1, WORDS, null);
        assertEquals("proposed", interpret(spoken).status());
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = locale_revision + 1, "
                + "row_version = row_version + 1 where campaign_id = ?", world.campaign());
        assertEnd("stale", null, read(spoken));
    }

    /** One without an outcome is given up, and a finished one is forgotten. */
    @Test
    void nothingIsHeldForLong() {
        port.waits();
        var late = request(0, WORDS, null);
        interpret(late);
        clock.pass(IntentSettings.defaults().budget().plus(FreeTextActions.WAIT_MARGIN));
        assertEquals("pending", read(late).status());
        clock.pass(Duration.ofSeconds(1));
        assertEnd("failed", "timed-out", read(late));
        assertEquals(1, port.cancelled.size());
        clock.pass(IntentSettings.defaults().retention().minusSeconds(1));
        assertEnd("failed", "timed-out", read(late));
        clock.pass(Duration.ofSeconds(1));
        unknown(actions, late);
    }

    /** A full memory gives up its oldest finished interpretation, and never an unfinished one of another campaign. */
    @Test
    void theMemoryIsBounded() {
        UUID other = creation.create(world.owner(), world.adventure(), new CampaignCreationService.Request(UUID.randomUUID(),
                world.revision(), "Other", SupportedLocale.EN,
                new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null))).campaignId();
        var defaults = IntentSettings.defaults();
        var small = actions(new IntentSettings(true, InferenceSlot.LIGHT, defaults.budget(), defaults.retention(), 1), port);
        port.then(FreeTextActionsTest::walk).waits();
        var finished = request(0, WORDS, null);
        small.interpret(world.owner(), world.adventure(), world.campaign(), finished);
        var waiting = request(0, WORDS, null);
        assertEquals("pending", small.interpret(world.owner(), world.adventure(), other, waiting).status());
        unknown(small, finished);
        var refused = assertThrows(FreeTextActions.Refused.class,
                () -> small.interpret(world.owner(), world.adventure(), world.campaign(), request(0, WORDS, null)));
        assertEquals("COMMAND_ADMISSION_LIMIT", refused.code());
        assertEquals("pending", small.read(world.owner(), world.adventure(), other, waiting.requestId()).status());
        assertEquals(2, port.seen.size());
    }

    /** Switched off, or without a runtime, a request says so and can be repeated later under the same identity. */
    @Test
    void withoutARuntimeTheReplySaysWhy() {
        var defaults = IntentSettings.defaults();
        var off = actions(new IntentSettings(false, InferenceSlot.LIGHT, defaults.budget(), defaults.retention(), 64), port);
        var missing = actions(defaults, new UnavailableTaskPort());
        for (var expected : Map.of("disabled", off, "unavailable", missing).entrySet()) {
            var request = request(0, WORDS, null);
            assertEquals(expected.getKey(), expected.getValue().capability());
            assertEnd("failed", expected.getKey(), expected.getValue().interpret(world.owner(), world.adventure(), world.campaign(),
                    request));
            unknown(expected.getValue(), request);
        }
        assertEquals("enabled", actions.capability());
        assertEquals(0, port.seen.size());
    }

    /** The words reach the runtime and nothing else: no table and no log line has them. */
    @Test
    void theWordsAreNeitherStoredNorLogged(CapturedOutput output) {
        port.then(asked -> asked.declines("unsupported-intention"));
        interpret(request(0, "I juggle a zanzibar kingfisher.", null));
        assertTrue(port.seen.getFirst().request().instructions().contains("zanzibar"));
        for (String table : jdbc.queryForList("select table_name from information_schema.tables where table_schema = "
                + "current_schema() and table_type = 'BASE TABLE'", String.class)) {
            assertEquals(0, jdbc.queryForObject("select count(*) from \"" + table + "\" t where to_jsonb(t)::text ilike "
                    + "'%zanzibar%'", Integer.class), table);
        }
        assertFalse(output.getAll().contains("zanzibar"));
        assertFalse(new FreeTextActions.Refused("COMMAND_INVALID").toString().contains("zanzibar"));
    }

    // --- helpers -------------------------------------------------------------------------------------------

    /** The service over the real ledger, with a scripted runtime behind a real scheduler and a chosen readiness. */
    private FreeTextActions actions(IntentSettings settings, NarrationTaskPort readiness) {
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        return new FreeTextActions(catalogs, reader, assembler, readiness, new ContractRunner(scheduler, Clock.systemUTC()),
                settings, clock);
    }

    private static TaskResult walk(IntentTaskPort.Seen asked) {
        return asked.proposes("MOVE", Map.of("destinationId", "d1"));
    }

    /** A question with one complete reading and one that never is. */
    private static TaskResult ask(IntentTaskPort.Seen asked) {
        return asked.asks("Do you go or stay?", asked.context().path("allowedIntentKinds").size() == 1
                ? List.of(IntentTaskPort.reading("stay", "Wait a moment", "WAIT"), IntentTaskPort.reading("long", "Wait long", "WAIT"))
                : List.of(IntentTaskPort.reading("go", "Walk there", "MOVE", "d1"),
                        IntentTaskPort.reading("stay", "Wait here", "WAIT")));
    }

    private static Request request(long revision, String text, Reading reading) {
        return new Request(UUID.randomUUID(), revision, text, reading);
    }

    private View interpret(Request request) {
        return actions.interpret(world.owner(), world.adventure(), world.campaign(), request);
    }

    private View read(Request request) {
        return actions.read(world.owner(), world.adventure(), world.campaign(), request.requestId());
    }

    private View cancel(Request request) {
        return actions.cancel(world.owner(), world.adventure(), world.campaign(), request.requestId());
    }

    /** Require this status and reason, and nothing the player could confirm or answer. */
    private static void assertEnd(String status, String reason, View view) {
        assertEquals(status, view.status());
        assertEquals(reason, view.reason());
        assertNull(view.command());
        assertNull(view.clarification());
    }

    private void refused(String code, Request request) {
        assertEquals(code, assertThrows(FreeTextActions.Refused.class, () -> interpret(request)).code());
    }

    private void unknown(FreeTextActions service, Request request) {
        assertEquals("COMMAND_INTERPRETATION_UNKNOWN", assertThrows(FreeTextActions.Refused.class,
                () -> service.read(world.owner(), world.adventure(), world.campaign(), request.requestId())).code());
    }

    private void execute(long revision, TypedCommand command) {
        executions.execute(world.owner(), world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
    }

    /** The campaign and how much canonical history it has. */
    private String canonical() {
        return jdbc.queryForObject("select c::text || '|' || (select count(*) from campaign_event) || '|' || (select count(*) from "
                + "operation_journal) || '|' || (select count(*) from operation_random_draw) from campaign c where id = ?",
                String.class, world.campaign());
    }

    /** A clock the test moves. */
    private static final class Hand extends Clock {
        private Instant now = Instant.parse("2026-12-25T12:00:00Z");

        void pass(Duration time) {
            now = now.plus(time);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
