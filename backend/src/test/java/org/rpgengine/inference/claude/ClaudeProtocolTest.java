package org.rpgengine.inference.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.SelectedRuntime.Billing;
import org.rpgengine.inference.TaskResult.Status;
import org.rpgengine.inference.claude.ClaudeProtocol.Exit;
import org.rpgengine.inference.claude.ClaudeProtocol.Hold;
import org.rpgengine.inference.claude.ClaudeProtocol.Outcome;
import org.rpgengine.inference.claude.ClaudeProtocol.TurnTracker;

/**
 * Request lines, status parsing and one case for each row of the signal tables in docs/33 sections 4.1 and 9. The rows
 * marked there as recorded use the members that the probe asserted; the others are documented but were never observed.
 */
class ClaudeProtocolTest {
    private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");
    private static final EffectiveSettings PAIR = new EffectiveSettings(ScriptedClaudeRuntime.MODEL, "high");
    private static final String INIT = ScriptedClaudeRuntime.init(ScriptedClaudeRuntime.MODEL, "none");
    private static final String KEY_INIT = ScriptedClaudeRuntime.init(ScriptedClaudeRuntime.MODEL, "ANTHROPIC_API_KEY");
    private static final Exit CLEAN = new Exit(0, null);
    private static final Exit ERROR = new Exit(1, null);

    private static TurnTracker tracker(Billing billing, String... events) {
        TurnTracker turn = new TurnTracker(PAIR, billing);
        for (String event : events) {
            turn.accept(ClaudeProtocol.JSON.readTree(event));
        }
        return turn;
    }

    private static Outcome settle(Exit exit, String... events) {
        return tracker(Billing.SUBSCRIPTION, events).settle(exit, null, NOW);
    }

    /** A plan's task that opened normally and then failed as {@code error}, {@code terminal} and {@code status} say. */
    private static Outcome error(String error, String terminal, int status) {
        return settle(ERROR, INIT, ScriptedClaudeRuntime.errorMessage(error), ScriptedClaudeRuntime.failed(terminal, status));
    }

    private static Outcome keyError(String error, String terminal, int status) {
        return tracker(Billing.API_KEY, KEY_INIT, ScriptedClaudeRuntime.errorMessage(error),
                ScriptedClaudeRuntime.failed(terminal, status)).settle(ERROR, null, NOW);
    }

    private static void failed(Outcome outcome, String code, Hold hold) {
        assertThat(outcome).as(code).isEqualTo(new Outcome(Status.FAILED, null, code, true, hold, false));
    }

    // ---------------------------------------------------------------- lines

    @Test
    void requestLinesHoldExactlyTheMembersOfTheProtocol() {
        UUID task = UUID.fromString("0a4f3a6e-5a3c-4a55-9c5d-0d8a7f1e2b30");
        UUID conversation = UUID.fromString("7c1d2e3f-0a1b-4c2d-8e3f-4a5b6c7d8e9f");
        assertThat(text(ClaudeProtocol.statusRequest())).isEqualTo("{\"v\":1,\"op\":\"status\"}\n");
        assertThat(text(ClaudeProtocol.purgeRequest())).isEqualTo("{\"v\":1,\"op\":\"purge\"}\n");
        assertThat(text(ClaudeProtocol.retireRequest(conversation)))
                .isEqualTo("{\"v\":1,\"op\":\"retire\",\"session\":\"" + conversation + "\"}\n");
        assertThat(text(ClaudeProtocol.runRequest(task, conversation, false, PAIR, 17, 2_000)))
                .isEqualTo("{\"v\":1,\"op\":\"run\",\"task\":\"" + task + "\",\"session\":\"new:" + conversation
                        + "\",\"model\":\"claude-sonnet-5-5\",\"effort\":\"high\",\"schemaBytes\":17,\"promptBytes\":2000}\n");
        assertThat(text(ClaudeProtocol.runRequest(task, conversation, true, PAIR, 17, 2_000)))
                .contains("\"session\":\"resume:" + conversation + "\"");
    }

    private static String text(byte[] line) {
        return new String(line, StandardCharsets.UTF_8);
    }

    private static ClaudeProtocol.RuntimeFacts status(String members) throws SupervisorException {
        return ClaudeProtocol.parseStatus(ClaudeProtocol.JSON.readTree("{" + members + "}"));
    }

    @Test
    void aStatusIsReadStrictlyAfterItsVersion() throws Exception {
        String base = "\"v\":1,\"client\":\"2.1.323\",\"authMode\":\"subscription\",\"busy\":false,";
        ClaudeProtocol.RuntimeFacts facts = status(base + "\"signIn\":\"signed-in\",\"loginExpiresAt\":\"2027-01-01T00:00:00Z\","
                + "\"pairs\":[\"claude-sonnet-5-5@high\",\"claude-opus-5-5@max\"]");
        assertThat(facts.authMode()).isEqualTo("subscription");
        assertThat(facts.signIn()).isEqualTo("signed-in");
        assertThat(facts.loginExpiresAt()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        assertThat(facts.busy()).isFalse();
        assertThat(facts.pairs()).containsExactly(PAIR, new EffectiveSettings("claude-opus-5-5", "max"));
        ClaudeProtocol.RuntimeFacts vague = status(base + "\"signIn\":\"a-new-word\",\"loginExpiresAt\":null,\"pairs\":[]");
        assertThat(vague.signIn()).isEqualTo("unknown");
        assertThat(vague.loginExpiresAt()).isNull();

        for (String other : List.of("\"v\":2,\"client\":\"2.1.323\"", "\"v\":1,\"client\":\"2.1.324\"", "\"client\":\"2.1.323\"")) {
            assertThatThrownBy(() -> status(other)).as(other).hasMessage("unsupported-runtime-version");
        }
        for (String broken : List.of("\"signIn\":\"signed-in\"", "\"pairs\":[]", "\"signIn\":\"signed-in\",\"pairs\":[1]",
                "\"signIn\":\"signed-in\",\"pairs\":[\"other-model@high\"]",
                "\"signIn\":\"signed-in\",\"pairs\":[\"claude-sonnet-5-5@extreme\"]")) {
            assertThatThrownBy(() -> status(base + broken)).as(broken).hasMessage("status-invalid");
        }
    }

    @Test
    void aClosingLineHasACodeOrNoneAndAPlainReasonOrNone() throws Exception {
        assertThat(ClaudeProtocol.parseExit(ClaudeProtocol.JSON.readTree(
                "{\"code\":null,\"signal\":9,\"reason\":\"interrupted\",\"stderrBytes\":3}"))).isEqualTo(new Exit(null, "interrupted"));
        for (String broken : List.of("{}", "{\"code\":\"0\",\"reason\":null}", "{\"code\":0}",
                "{\"code\":0,\"reason\":\"Private words\"}")) {
            assertThatThrownBy(() -> ClaudeProtocol.parseExit(ClaudeProtocol.JSON.readTree(broken))).as(broken)
                    .hasMessage("frame-invalid");
        }
    }

    // ---------------------------------------------------------------- isolation

    @Test
    void anythingOutsideTheFixedProfileIsAnIsolationViolation() {
        List<String[]> cases = new ArrayList<>();
        cases.add(new String[] {ScriptedClaudeRuntime.init("claude-opus-5-5", "none")});
        cases.add(new String[] {KEY_INIT});
        cases.add(new String[] {INIT.replace("[\"StructuredOutput\"]", "[\"StructuredOutput\",\"Bash\"]")});
        cases.add(new String[] {INIT.replace("[\"StructuredOutput\"]", "[]")});
        for (String list : List.of("mcp_servers", "plugins", "skills", "slash_commands")) {
            cases.add(new String[] {INIT.replace("\"" + list + "\":[]", "\"" + list + "\":[\"x\"]")});
            cases.add(new String[] {INIT.replace("\"" + list + "\":[],", "").replace(",\"" + list + "\":[]", "")});
        }
        cases.add(new String[] {INIT, INIT});
        cases.add(new String[] {ScriptedClaudeRuntime.answer()});
        cases.add(new String[] {"{\"type\":\"user\"}"});
        cases.add(new String[] {ScriptedClaudeRuntime.completed("{}", "0")});
        cases.add(new String[] {INIT, ScriptedClaudeRuntime.answer().replace("StructuredOutput", "DeferredToolPlaceholder")});
        cases.add(new String[] {INIT, ScriptedClaudeRuntime.answer().replace("\"tool_use\"", "\"server_tool_use\"")});
        cases.add(new String[] {INIT, "{\"type\":\"permission_denied\"}"});
        cases.add(new String[] {INIT, "{\"type\":\"system\",\"subtype\":\"permission_denied\"}"});
        cases.add(new String[] {INIT, ScriptedClaudeRuntime.completed("{}", "0").replace("\"is_error\"",
                "\"permission_denials\":[{}],\"is_error\"")});
        for (String[] events : cases) {
            TurnTracker turn = tracker(Billing.SUBSCRIPTION, events);
            assertThat(turn.violation()).as(String.join(" ", events)).isEqualTo("isolation-violation");
            // A later success does not repair it, and neither does the way the client ended.
            turn.accept(ClaudeProtocol.JSON.readTree(ScriptedClaudeRuntime.completed("{}", "0")));
            failed(turn.settle(CLEAN, null, NOW), "isolation-violation", null);
            failed(turn.settle(new Exit(130, "interrupted"), "cancelled", NOW), "isolation-violation", null);
            failed(turn.settle(new Exit(null, "shutdown"), "shutdown", NOW), "isolation-violation", null);
        }
        assertThat(tracker(Billing.API_KEY, KEY_INIT).violation()).isNull();
        assertThat(tracker(Billing.API_KEY, INIT).violation()).isEqualTo("isolation-violation");
    }

    @Test
    void aFewUnknownEventsAreIgnoredAndManyAreNot() {
        TurnTracker turn = tracker(Billing.SUBSCRIPTION, "{\"type\":\"news\"}", INIT);
        for (int i = 1; i < ClaudeProtocol.MAX_UNKNOWN_EVENTS; i++) {
            turn.accept(ClaudeProtocol.JSON.readTree("{\"type\":\"system\",\"subtype\":\"news\"}"));
        }
        assertThat(turn.violation()).isNull();
        turn.accept(ClaudeProtocol.JSON.readTree("{}"));
        assertThat(turn.violation()).isEqualTo("protocol-violation");
        String completed = ScriptedClaudeRuntime.completed("{}", "0");
        assertThat(tracker(Billing.SUBSCRIPTION, INIT, completed, completed).violation()).isEqualTo("protocol-violation");
    }

    // ---------------------------------------------------------------- outcomes

    @Test
    void aCompletedTaskReturnsItsStructuredOutput() {
        String allowed = ScriptedClaudeRuntime.limit("allowed", 0, false);
        assertThat(settle(CLEAN, allowed, INIT, ScriptedClaudeRuntime.answer(),
                ScriptedClaudeRuntime.completed("{\"b\":1,\"a\":\"è\"}", "0.0123456")))
                .isEqualTo(new Outcome(Status.COMPLETED, "{\"b\":1,\"a\":\"è\"}", null, true, null, false));
        // An error word of an earlier attempt does not matter once the client completed.
        assertThat(settle(CLEAN, INIT, "{\"type\":\"system\",\"subtype\":\"api_retry\",\"error\":\"server_error\"}",
                ScriptedClaudeRuntime.completed("{}", "0")).status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void aCompletedTaskWithoutAUsableOutputFails() {
        failed(settle(CLEAN, INIT, ScriptedClaudeRuntime.completed("\"text\"", "0")), "invalid-proposal", null);
        failed(settle(CLEAN, INIT, ScriptedClaudeRuntime.completed("{}", "0").replace("\"structured_output\":{},", "")),
                "invalid-proposal", null);
        failed(settle(CLEAN, INIT, ScriptedClaudeRuntime.completed("{\"a\":\"" + "è".repeat(32_768) + "\"}", "0")),
                "response-too-large", null);
        failed(settle(ERROR, INIT, ScriptedClaudeRuntime.completed("{}", "0")), "unclassified", null);
    }

    @Test
    void aTaskBilledBeyondThePlanKeepsItsAnswerAndStopsEveryLaterOne() {
        String completed = ScriptedClaudeRuntime.completed("{}", "0");
        for (String overage : List.of(ScriptedClaudeRuntime.limit("rejected", 4_102_444_800L, true),
                "{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"allowed\",\"overageInUse\":true}}")) {
            assertThat(settle(CLEAN, INIT, completed, overage))
                    .isEqualTo(new Outcome(Status.COMPLETED, "{}", null, true, Hold.BILLING, false));
        }
        failed(settle(ERROR, INIT, ScriptedClaudeRuntime.limit("rejected", 0, true),
                ScriptedClaudeRuntime.errorMessage("rate_limit"), ScriptedClaudeRuntime.failed("api_error", 429)),
                "usageLimitExceeded", Hold.BILLING);
    }

    @Test
    void aPlansUsageLimitHoldsUntilItsReportedEndWithinBounds() {
        long in2Hours = NOW.plus(Duration.ofHours(2)).getEpochSecond();
        assertThat(limited(in2Hours)).isEqualTo(NOW.plus(Duration.ofHours(2)).plusSeconds(60));
        assertThat(limited(NOW.getEpochSecond())).as("already over").isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(limited(4_102_444_800L)).as("beyond every window").isEqualTo(NOW.plus(Duration.ofDays(8)));
        assertThat(limited(Long.MAX_VALUE)).isEqualTo(NOW.plus(Duration.ofDays(8)));
        // The error word alone, or the ending alone, is enough; then the end is unknown.
        Hold unknown = new Hold("account-usage-limit", NOW.plus(Duration.ofMinutes(15)), false);
        failed(error("rate_limit", "api_error", 429), "usageLimitExceeded", unknown);
        failed(settle(ERROR, INIT, ScriptedClaudeRuntime.failed("blocking_limit", 0)), "usageLimitExceeded", unknown);
        // A rejected limit beside a complete answer costs the answer nothing.
        Outcome completed = settle(CLEAN, INIT, ScriptedClaudeRuntime.limit("rejected", in2Hours, false),
                ScriptedClaudeRuntime.completed("{}", "0"));
        assertThat(completed.status()).isEqualTo(Status.COMPLETED);
        assertThat(completed.hold().code()).isEqualTo("account-usage-limit");
    }

    private static Instant limited(long resetsAt) {
        Outcome outcome = settle(ERROR, INIT, ScriptedClaudeRuntime.limit("rejected", resetsAt, false),
                ScriptedClaudeRuntime.errorMessage("rate_limit"), ScriptedClaudeRuntime.failed("api_error", 429));
        assertThat(outcome.code()).isEqualTo("usageLimitExceeded");
        assertThat(outcome.hold().code()).isEqualTo("account-usage-limit");
        return outcome.hold().until();
    }

    @Test
    void everyReportedErrorHasOneFixedCode() {
        failed(keyError("rate_limit", "api_error", 429), "rateLimitExceeded", null);
        for (String signIn : List.of("authentication_failed", "oauth_org_not_allowed")) {
            failed(error(signIn, "api_error", 401), "unauthorized", Hold.SIGN_IN);
        }
        for (String account : List.of("account_on_hold", "verification_required")) {
            failed(error(account, "api_error", 403), "unauthorized", Hold.ACCOUNT);
        }
        failed(error("billing_error", "api_error", 400), "billing-stop", Hold.BILLING);
        failed(error("invalid_request", "prompt_too_long", 400), "contextWindowExceeded", null);
        failed(error("server_error", "api_error", 529), "serverOverloaded", null);
        failed(error("overloaded", "api_error", 0), "serverOverloaded", null);
        failed(error("server_error", "api_error", 500), "internalServerError", null);
        failed(error("unknown", "api_error", 502), "internalServerError", null);
        failed(settle(ERROR, INIT, ScriptedClaudeRuntime.failed("aborted_streaming", 0)), "internalServerError", null);
        failed(error("invalid_request", "api_error", 400), "badRequest", null);
        failed(error("unknown", "api_error", 400), "badRequest", null);
        failed(error("max_output_tokens", "api_error", 0), "invalid-proposal", null);
        failed(error("a_new_word", "a_new_ending", 0), "unclassified", null);
        assertThat(error("model_not_found", "api_error", 404))
                .isEqualTo(new Outcome(Status.FAILED, null, "model-unavailable", true, null, true));
        // The word of a retry counts when no message carried one.
        failed(settle(ERROR, INIT, "{\"type\":\"system\",\"subtype\":\"api_retry\",\"error\":\"billing_error\"}",
                ScriptedClaudeRuntime.failed("api_error", 400)), "billing-stop", Hold.BILLING);
    }

    @Test
    void aConversationThatTheClientDoesNotFindFailsWithoutBreakingTheProfile() {
        failed(settle(ERROR, "{\"type\":\"result\",\"subtype\":\"error_during_execution\",\"is_error\":true,"
                + "\"errors\":[\"private client diagnostic\"]}"), "turn-rejected", null);
    }

    @Test
    void theRuntimesOwnReasonsDecideBeforeTheEvents() {
        String[] complete = {INIT, ScriptedClaudeRuntime.completed("{}", "0")};
        assertThat(settle(new Exit(66, "guard-login-in-api-key-mode")))
                .isEqualTo(new Outcome(Status.FAILED, null, "runtime-guard-refused", false, Hold.GUARD, false));
        assertThat(settle(new Exit(64, "refused-model")))
                .isEqualTo(new Outcome(Status.FAILED, null, "turn-rejected", false, null, false));
        assertThat(settle(new Exit(null, "not-started")))
                .isEqualTo(new Outcome(Status.UNAVAILABLE, null, "runtime-not-started", false, null, false));
        failed(settle(new Exit(null, "event-too-large"), complete), "response-too-large", null);
        failed(settle(new Exit(null, "turn-too-large"), complete), "response-too-large", null);
        failed(settle(new Exit(1, "output-invalid"), complete), "protocol-violation", null);
        failed(settle(new Exit(null, "shutdown"), complete), "runtime-stopped", null);
        failed(settle(new Exit(0, "a-new-reason"), complete), "unclassified", null);
        assertThat(settle(ERROR, INIT)).isEqualTo(new Outcome(Status.UNRESOLVED, null, "result-missing", true, null, false));
        assertThat(settle(ERROR)).extracting(Outcome::code).isEqualTo("result-missing");
    }

    @Test
    void aStopEndsAsRequestedUnlessTheTaskCompletedFirst() {
        Exit interrupted = new Exit(130, "interrupted");
        for (List<Object> stop : List.of(List.<Object>of("cancelled", Status.CANCELLED), List.<Object>of("timeout", Status.TIMED_OUT),
                List.<Object>of("shutdown", Status.CANCELLED))) {
            String why = (String) stop.get(0);
            assertThat(tracker(Billing.SUBSCRIPTION, INIT).settle(interrupted, why, NOW)).as(why)
                    .isEqualTo(new Outcome((Status) stop.get(1), null, why, true, null, false));
            assertThat(tracker(Billing.SUBSCRIPTION, INIT, ScriptedClaudeRuntime.failed("aborted_streaming", 0))
                    .settle(interrupted, why, NOW).code()).isEqualTo(why);
        }
        assertThat(tracker(Billing.SUBSCRIPTION, INIT, ScriptedClaudeRuntime.completed("{}", "0"))
                .settle(new Exit(0, "interrupted"), "cancelled", NOW).status()).isEqualTo(Status.COMPLETED);
        // What the limit events said still counts for the tasks that follow.
        assertThat(tracker(Billing.SUBSCRIPTION, INIT, ScriptedClaudeRuntime.limit("rejected", 0, true))
                .settle(interrupted, "cancelled", NOW).hold()).isEqualTo(Hold.BILLING);
        failed(settle(interrupted, INIT, ScriptedClaudeRuntime.failed("aborted_streaming", 0)), "interrupted", null);
    }

    @Test
    void theCostIsAnEstimateInMillionthsOfADollar() {
        assertThat(cost("0.0123456")).isEqualTo(12_346);
        assertThat(cost("3")).isEqualTo(3_000_000);
        assertThat(cost("1e300")).as("bounded").isEqualTo(1_000_000_000_000L);
        assertThat(cost("-1")).isZero();
        assertThat(cost("\"0.5\"")).isZero();
        assertThat(tracker(Billing.API_KEY, KEY_INIT).costMicroUsd()).isZero();
    }

    private static long cost(String value) {
        return tracker(Billing.API_KEY, KEY_INIT, ScriptedClaudeRuntime.completed("{}", value)).costMicroUsd();
    }
}
