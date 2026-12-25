package org.rpgengine.inference.claude;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.TaskResult.Status;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Request builders and answer validators of protocol 1 (docs/33 section 4.1), and the reading of the client's events
 * (docs/33 sections 7 and 9). It reads only the members named there, and it returns fixed codes, never received text,
 * apart from the structured output of a completed task.
 */
final class ClaudeProtocol {
    static final int VERSION = 1;
    /** The only client version whose signals were recorded, so the only one this adapter accepts. */
    static final String CLIENT_VERSION = "2.1.323";
    static final String STATUS = "status";
    static final String EVENT = "event";
    static final String EXIT = "exit";
    static final String DONE = "done";
    static final String REFUSED = "refused";
    /** The client's own tool that carries a structured answer; the profile offers no other. */
    static final String OUTPUT_TOOL = "StructuredOutput";
    /** Final output bound (UTF-8 bytes). */
    static final int MAX_OUTPUT_BYTES = 65_536;
    /** Events of unknown type that one task may contain. */
    static final int MAX_UNKNOWN_EVENTS = 64;
    /** Added to the reported end of a usage limit, against clocks that differ. */
    static final Duration LIMIT_MARGIN = Duration.ofSeconds(60);
    /** Hold after a usage limit without a usable end. */
    static final Duration UNKNOWN_LIMIT = Duration.ofMinutes(15);
    /** Longest hold a reported end can cause; the longest limit window is a week. */
    static final Duration LONGEST_LIMIT = Duration.ofDays(8);
    static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final Pattern PAIR = Pattern.compile("claude-[a-z0-9.-]{1,58}@(?:low|medium|high|xhigh|max)");
    private static final Pattern REASON = Pattern.compile("[a-z][a-z-]{0,79}");
    private static final BigDecimal MOST_DOLLARS = BigDecimal.valueOf(1_000_000);

    private ClaudeProtocol() {
    }

    // ---------------------------------------------------------------- requests

    /** @return the line that asks for the runtime's {@link RuntimeFacts} */
    static byte[] statusRequest() {
        return line(header(STATUS));
    }

    /** @return the line that deletes every stored conversation */
    static byte[] purgeRequest() {
        return line(header("purge"));
    }

    /** @return the line that deletes one stored conversation */
    static byte[] retireRequest(UUID conversation) {
        return line(header("retire").put("session", conversation.toString()));
    }

    /**
     * @param task identity of the task
     * @param conversation the client's conversation
     * @param stored true to continue it, false to begin it
     * @param settings model and effort, already found among the runtime's pairs
     * @param schemaBytes size of the schema that follows this line
     * @param promptBytes size of the prompt that follows the schema
     * @return the line that starts one task
     */
    static byte[] runRequest(UUID task, UUID conversation, boolean stored, EffectiveSettings settings, int schemaBytes,
            int promptBytes) {
        return line(header("run").put("task", task.toString())
                .put("session", (stored ? "resume:" : "new:") + conversation).put("model", settings.model())
                .put("effort", settings.effort()).put("schemaBytes", schemaBytes).put("promptBytes", promptBytes));
    }

    private static ObjectNode header(String operation) {
        return JSON.createObjectNode().put("v", VERSION).put("op", operation);
    }

    private static byte[] line(ObjectNode header) {
        byte[] text = JSON.writeValueAsBytes(header);
        byte[] line = Arrays.copyOf(text, text.length + 1);
        line[text.length] = '\n';
        return line;
    }

    // ---------------------------------------------------------------- answers

    /**
     * What the runtime says about itself.
     *
     * @param authMode sign-in mode it was started in
     * @param signIn one of {@link RuntimeDetails#SIGN_IN_STATES}
     * @param loginExpiresAt end of the stored sign-in, or null when unknown
     * @param busy whether a client process may still be running
     * @param pairs the qualified model and effort pairs, in the runtime's order
     */
    record RuntimeFacts(String authMode, String signIn, Instant loginExpiresAt, boolean busy,
            Set<EffectiveSettings> pairs) {
        /** @return whether the sign-in is the same one as in {@code other} */
        boolean sameSignIn(RuntimeFacts other) {
            return signIn.equals(other.signIn) && Objects.equals(loginExpiresAt, other.loginExpiresAt);
        }
    }

    /**
     * @param body a {@code status} line's object
     * @return its facts
     * @throws SupervisorException {@code unsupported-runtime-version} for another protocol or client, before anything else
     *         is read; {@code status-invalid} for any other shape
     */
    static RuntimeFacts parseStatus(JsonNode body) throws SupervisorException {
        if (!body.path("v").isInt() || body.path("v").intValue() != VERSION
                || !CLIENT_VERSION.equals(text(body, "client"))) {
            throw new SupervisorException("unsupported-runtime-version");
        }
        String authMode = text(body, "authMode");
        String signIn = text(body, "signIn");
        JsonNode busy = body.path("busy");
        JsonNode listed = body.path("pairs");
        if (authMode == null || signIn == null || !busy.isBoolean() || !listed.isArray()) {
            throw new SupervisorException("status-invalid");
        }
        Set<EffectiveSettings> pairs = new LinkedHashSet<>();
        for (JsonNode pair : listed) {
            if (!pair.isString() || !PAIR.matcher(pair.stringValue()).matches()) {
                throw new SupervisorException("status-invalid");
            }
            pairs.add(EffectiveSettings.parse(pair.stringValue()));
        }
        return new RuntimeFacts(authMode, RuntimeDetails.SIGN_IN_STATES.contains(signIn) ? signIn : "unknown",
                instant(text(body, "loginExpiresAt")), busy.booleanValue(), Collections.unmodifiableSet(pairs));
    }

    private static Instant instant(String text) {
        try {
            return text == null ? null : Instant.parse(text);
        } catch (DateTimeException unreadable) {
            // Shown to the owner only, so an unreadable time is an unknown one.
            return null;
        }
    }

    /**
     * The closing line of a task: its client process has ended.
     *
     * @param code exit status, or null when a signal ended it or it never started
     * @param reason what stopped it, or null when it ended by itself
     */
    record Exit(Integer code, String reason) {
    }

    /**
     * @param body an {@code exit} line's object
     * @return its members
     * @throws SupervisorException {@code frame-invalid} for another shape
     */
    static Exit parseExit(JsonNode body) throws SupervisorException {
        JsonNode code = body.path("code");
        JsonNode reason = body.path("reason");
        if (!(code.isNull() || code.isInt()) || !(reason.isNull()
                || reason.isString() && REASON.matcher(reason.stringValue()).matches())) {
            throw new SupervisorException("frame-invalid");
        }
        return new Exit(code.isNull() ? null : code.intValue(), reason.isNull() ? null : reason.stringValue());
    }

    /**
     * @param body a {@code refused} line's object
     * @return the fixed code of a refused operation: {@code runtime-busy}, {@code unsupported-runtime-version},
     *         {@code transcripts-left} or {@code request-refused}
     */
    static String refusal(JsonNode body) {
        String reason = text(body, "reason");
        return switch (reason == null ? "" : reason) {
            case "busy" -> "runtime-busy";
            case "version" -> "unsupported-runtime-version";
            case "left" -> "transcripts-left";
            default -> "request-refused";
        };
    }

    private static String text(JsonNode object, String member) {
        JsonNode value = object.path(member);
        return value.isString() ? value.stringValue() : null;
    }

    // ---------------------------------------------------------------- one task

    /**
     * Keeps every later task from starting.
     *
     * @param code readiness reason meanwhile
     * @param until when it ends by itself, or null when it does not
     * @param endsWithSignIn whether a changed sign-in ends it; when false and without an end, only a restart does
     */
    record Hold(String code, Instant until, boolean endsWithSignIn) {
        static final Hold BILLING = new Hold("billing-action-required", null, false);
        static final Hold ACCOUNT = new Hold("account-action-required", null, false);
        static final Hold SIGN_IN = new Hold("account-action-required", null, true);
        static final Hold GUARD = new Hold("runtime-guard-refused", null, false);
    }

    /**
     * How one task ended.
     *
     * @param status terminal status
     * @param output structured output as JSON text, exactly for {@link Status#COMPLETED}
     * @param code fixed code, exactly for every other status
     * @param ran whether the client may have worked on the task, so that the result carries provenance
     * @param hold what the task revealed about the account, or null
     * @param pairRefused whether the account cannot use the model
     */
    record Outcome(Status status, String output, String code, boolean ran, Hold hold, boolean pairRefused) {
    }

    /**
     * Follows the events of one task and decides how it ended. Not thread-safe; owned by the dispatcher.
     *
     * <p>Isolation: the client's opening event must come before its first message and must show the requested model, the
     * one output tool, no server, plugin, skill or command, and the credential of the selected mode. A call of any other
     * tool, or a denied permission, breaks the profile. The caller asks {@link #violation} after each event and stops the
     * client on the first break, because the pinned profile makes all of these impossible.
     *
     * <p>The {@code subtype} of the client's result is never used: it is {@code success} for failures as well.
     */
    static final class TurnTracker {
        private static final String ISOLATION = "isolation-violation";
        private static final String PROTOCOL = "protocol-violation";
        private static final List<String> EXTENSIONS = List.of("mcp_servers", "plugins", "skills", "slash_commands");

        private final EffectiveSettings expected;
        private final SelectedRuntime.Billing billing;
        private boolean opened;
        private boolean conversationMissing;
        private String violation;
        private int unknown;
        private String messageError;
        private String retryError;
        private boolean limitRejected;
        private long limitEnd;
        private boolean overage;
        private JsonNode result;

        /**
         * @param expected the model and effort sent with the task
         * @param billing the installation's billing mode
         */
        TurnTracker(EffectiveSettings expected, SelectedRuntime.Billing billing) {
            this.expected = Objects.requireNonNull(expected, "expected");
            this.billing = Objects.requireNonNull(billing, "billing");
        }

        /** @return the fixed code of the first broken rule, or null while none is broken */
        String violation() {
            return violation;
        }

        /** Apply one event; nothing changes after the first violation. */
        void accept(JsonNode event) {
            if (violation != null) {
                return;
            }
            String type = text(event, "type");
            String subtype = text(event, "subtype");
            if ("permission_denied".equals(type) || "permission_denied".equals(subtype)) {
                violation = ISOLATION;
                return;
            }
            switch (type == null ? "" : type) {
                case "system" -> system(subtype == null ? "" : subtype, event);
                case "assistant" -> assistant(event);
                case "user" -> requireOpened();
                case "rate_limit_event" -> limit(event.path("rate_limit_info"));
                case "result" -> result(event);
                default -> unknownEvent();
            }
        }

        private void unknownEvent() {
            if (++unknown > MAX_UNKNOWN_EVENTS) {
                violation = PROTOCOL;
            }
        }

        private void requireOpened() {
            if (!opened) {
                violation = ISOLATION;
            }
        }

        private void system(String subtype, JsonNode event) {
            switch (subtype) {
                case "init" -> {
                    boolean intact = !opened && expected.model().equals(text(event, "model"))
                            && isOnly(event.path("tools"), OUTPUT_TOOL)
                            && EXTENSIONS.stream().allMatch(list -> event.path(list).isArray() && event.path(list).isEmpty())
                            && (billing == SelectedRuntime.Billing.API_KEY ? "ANTHROPIC_API_KEY" : "none")
                                    .equals(text(event, "apiKeySource"));
                    opened = true;
                    if (!intact) {
                        violation = ISOLATION;
                    }
                }
                case "api_retry" -> {
                    requireOpened();
                    retryError = text(event, "error");
                }
                default -> unknownEvent();
            }
        }

        private static boolean isOnly(JsonNode list, String entry) {
            return list.isArray() && list.size() == 1 && list.get(0).isString() && list.get(0).stringValue().equals(entry);
        }

        private void assistant(JsonNode event) {
            requireOpened();
            for (JsonNode block : event.path("message").path("content")) {
                String type = text(block, "type");
                // Any other kind of call, such as one that a server runs, counts as a foreign tool too.
                if (type != null && type.endsWith("tool_use")
                        && !(type.equals("tool_use") && OUTPUT_TOOL.equals(text(block, "name")))) {
                    violation = ISOLATION;
                }
            }
            String error = text(event, "error");
            if (error != null) {
                messageError = error;
            }
        }

        private void limit(JsonNode info) {
            overage |= info.path("isUsingOverage").asBoolean(false) || info.path("overageInUse").asBoolean(false);
            if ("rejected".equals(text(info, "status"))) {
                limitRejected = true;
                JsonNode end = info.path("resetsAt");
                limitEnd = end.isIntegralNumber() && end.canConvertToLong() ? end.longValue() : 0;
            }
        }

        private void result(JsonNode event) {
            if (result != null) {
                violation = PROTOCOL;
                return;
            }
            result = event;
            if (!event.path("permission_denials").isEmpty()) {
                violation = ISOLATION;
            } else if (!opened) {
                // The client ends like this when it does not find the conversation to continue: nothing was sent.
                conversationMissing = event.path("is_error").asBoolean(false);
                if (!conversationMissing) {
                    violation = ISOLATION;
                }
            }
        }

        /** @return the client's own estimate of what the task cost, in millionths of a US dollar; 0 when it gave none */
        long costMicroUsd() {
            JsonNode cost = result == null ? null : result.path("total_cost_usd");
            if (cost == null || !cost.isNumber()) {
                return 0;
            }
            double dollars = cost.asDouble(0);
            if (!Double.isFinite(dollars) || dollars <= 0) {
                return 0;
            }
            return BigDecimal.valueOf(dollars).min(MOST_DOLLARS).movePointRight(6).setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();
        }

        /**
         * Decide the outcome after the closing line.
         *
         * @param exit the closing line
         * @param stopped why the adapter interrupted the task ({@code cancelled}, {@code timeout} or {@code shutdown}), or
         *        null when it did not. A task that completed all the same keeps its answer, which is paid for.
         * @param now the time from which a hold counts
         * @return the outcome
         */
        Outcome settle(Exit exit, String stopped, Instant now) {
            String reason = exit.reason();
            if (reason != null && !reason.equals("interrupted")) {
                return cut(reason, stopped, now);
            }
            if (violation != null) {
                return failed(violation, revealed(now));
            }
            if (result == null) {
                return stopped != null ? stopped(stopped, now)
                        : new Outcome(Status.UNRESOLVED, null, "result-missing", true, revealed(now), false);
            }
            if (!result.path("is_error").asBoolean(true) && "completed".equals(text(result, "terminal_reason"))
                    && Integer.valueOf(0).equals(exit.code())) {
                return completed(now);
            }
            if (stopped != null) {
                return stopped(stopped, now);
            }
            if (reason != null) {
                // Nobody here asked for an interruption, and the answer is not complete.
                return failed("interrupted", revealed(now));
            }
            return conversationMissing ? failed("turn-rejected", revealed(now)) : error(now);
        }

        /** The runtime ended the client, or never started it. */
        private Outcome cut(String reason, String stopped, Instant now) {
            if (reason.startsWith("guard-")) {
                return new Outcome(Status.FAILED, null, "runtime-guard-refused", false, Hold.GUARD, false);
            }
            if (reason.startsWith("refused-")) {
                return new Outcome(Status.FAILED, null, "turn-rejected", false, null, false);
            }
            if (reason.equals("not-started")) {
                return new Outcome(Status.UNAVAILABLE, null, "runtime-not-started", false, null, false);
            }
            if (violation != null) {
                return failed(violation, revealed(now));
            }
            return switch (reason) {
                case "event-too-large", "turn-too-large" -> failed("response-too-large", revealed(now));
                case "output-invalid" -> failed(PROTOCOL, revealed(now));
                case "shutdown", "peer-closed" -> stopped != null ? stopped(stopped, now)
                        : failed("runtime-stopped", revealed(now));
                default -> failed("unclassified", revealed(now));
            };
        }

        private Outcome completed(Instant now) {
            JsonNode output = result.path("structured_output");
            if (!output.isObject()) {
                return failed("invalid-proposal", revealed(now));
            }
            String text = JSON.writeValueAsString(output);
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_OUTPUT_BYTES) {
                return failed("response-too-large", revealed(now));
            }
            return new Outcome(Status.COMPLETED, text, null, true, revealed(now), false);
        }

        private Outcome stopped(String why, Instant now) {
            return new Outcome(why.equals("timeout") ? Status.TIMED_OUT : Status.CANCELLED, null, why, true, revealed(now),
                    false);
        }

        /** Map a reported failure; the client's error word decides before the way the task ended. */
        private Outcome error(Instant now) {
            String terminal = Objects.requireNonNullElse(text(result, "terminal_reason"), "");
            String error = Objects.requireNonNullElse(messageError != null ? messageError : retryError, "");
            JsonNode upstream = result.path("api_error_status");
            int status = upstream.isInt() ? upstream.intValue() : 0;
            if (terminal.equals("prompt_too_long")) {
                return failed("contextWindowExceeded", revealed(now));
            }
            return switch (error) {
                case "rate_limit" -> limited(now);
                case "authentication_failed", "oauth_org_not_allowed" -> failed("unauthorized", orBilling(Hold.SIGN_IN));
                case "account_on_hold", "verification_required" -> failed("unauthorized", orBilling(Hold.ACCOUNT));
                case "billing_error" -> failed("billing-stop", Hold.BILLING);
                case "model_not_found" -> new Outcome(Status.FAILED, null, "model-unavailable", true, revealed(now), true);
                case "max_output_tokens" -> failed("invalid-proposal", revealed(now));
                case "invalid_request" -> failed("badRequest", revealed(now));
                case "overloaded" -> failed("serverOverloaded", revealed(now));
                default -> {
                    if (limitRejected || terminal.equals("blocking_limit")) {
                        yield limited(now);
                    }
                    if (error.equals("unknown") && status == 400) {
                        yield failed("badRequest", revealed(now));
                    }
                    if (error.equals("server_error") || terminal.equals("api_error") || terminal.equals("aborted_streaming")) {
                        yield failed(status == 529 ? "serverOverloaded" : "internalServerError", revealed(now));
                    }
                    yield failed("unclassified", revealed(now));
                }
            };
        }

        /** A plan's limit has a known end and holds the adapter; a key's limit is left to the scheduler's back-off. */
        private Outcome limited(Instant now) {
            return billing == SelectedRuntime.Billing.SUBSCRIPTION ? failed("usageLimitExceeded", orBilling(usageLimit(now)))
                    : failed("rateLimitExceeded", revealed(now));
        }

        private static Outcome failed(String code, Hold hold) {
            return new Outcome(Status.FAILED, null, code, true, hold, false);
        }

        /** @return {@code hold}, unless the account is already billed beyond its plan, which only the owner can end */
        private Hold orBilling(Hold hold) {
            return overage ? Hold.BILLING : hold;
        }

        /** @return the hold that the limit events ask for, whatever became of the task */
        private Hold revealed(Instant now) {
            return orBilling(limitRejected && billing == SelectedRuntime.Billing.SUBSCRIPTION ? usageLimit(now) : null);
        }

        private Hold usageLimit(Instant now) {
            if (limitEnd <= now.getEpochSecond()) {
                return new Hold("account-usage-limit", now.plus(UNKNOWN_LIMIT), false);
            }
            Instant longest = now.plus(LONGEST_LIMIT);
            Instant until = limitEnd >= longest.getEpochSecond() ? longest
                    : Instant.ofEpochSecond(limitEnd).plus(LIMIT_MARGIN);
            return new Hold("account-usage-limit", until.isAfter(longest) ? longest : until, false);
        }
    }
}
