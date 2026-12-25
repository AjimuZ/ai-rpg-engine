package org.rpgengine.inference.hosted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.ModelAllowlist;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SlotAssignment;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.TaskResult.Status;
import org.springframework.mock.env.MockEnvironment;

/**
 * The hosted adapter against a scripted gateway, never a provider: what is sent and what is not, conversations, every
 * refusal and error mapped to a fixed code, the pause a provider asks for, readiness, the owner's checks, cancellation,
 * deadlines and admission.
 */
class HostedTaskAdapterTest {
    private static final String CHAT = OpenAiChatProtocol.BACKEND;
    private static final String MESSAGES = AnthropicMessagesProtocol.BACKEND;
    private static final String SCHEMA = "{\"type\":\"object\"}";
    private static final String SECRET = "private provider diagnostic";

    private final Map<InferenceSlot, SlotAssignment> assigned = new EnumMap<>(InferenceSlot.class);
    private final List<HostedTaskAdapter> started = new ArrayList<>();
    private final List<GatewayStatusClient> clients = new ArrayList<>();
    private ModelAllowlist allowlist = ModelAllowlist.empty();
    private ScriptedGateway gateway;
    private HostedTaskAdapter adapter;

    @BeforeEach
    void setUp() throws Exception {
        gateway = new ScriptedGateway("model-a", "model-b");
        assigned.put(InferenceSlot.STANDARD, SlotAssignment.of(CHAT, new EffectiveSettings("model-a", "low")));
        assigned.put(InferenceSlot.DELIBERATE, SlotAssignment.of(CHAT, new EffectiveSettings("model-b", "default")));
        adapter = started(settings(gateway.url()), new OpenAiChatProtocol(false));
    }

    @AfterEach
    void tearDown() {
        started.forEach(HostedTaskAdapter::stop);
        clients.forEach(GatewayStatusClient::close);
        gateway.close();
    }

    private static MockEnvironment settings(String url) {
        return new MockEnvironment().withProperty(HostedSettings.GATEWAY_URL, url)
                .withProperty(HostedSettings.PREFIX + "reconnect-initial", "50ms")
                .withProperty(HostedSettings.PREFIX + "reconnect-max", "100ms");
    }

    private HostedTaskAdapter started(MockEnvironment environment, HostedProtocol protocol) throws Exception {
        var settings = HostedSettings.from(environment);
        var destinations = new GatewayStatusClient(settings);
        clients.add(destinations);
        var profiles = new ProfileResolver(slot -> Optional.ofNullable(assigned.get(slot)), allowlist, Optional.empty());
        var created = new HostedTaskAdapter(settings, protocol, profiles, destinations);
        created.start();
        started.add(created);
        until(() -> created.status().state() != RuntimeStatus.State.STARTING);
        return created;
    }

    private static void until(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static TaskRequest request(UUID session, InferenceSlot slot, String instructions, int seconds) {
        return new TaskRequest(UUID.randomUUID(), session, slot, instructions, SCHEMA, Duration.ofSeconds(seconds));
    }

    private static TaskResult await(TaskHandle handle) throws Exception {
        return handle.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private TaskResult run(UUID session, InferenceSlot slot, String instructions) throws Exception {
        return await(adapter.submit(request(session, slot, instructions, 5)));
    }

    private TaskResult run() throws Exception {
        return run(UUID.randomUUID(), InferenceSlot.STANDARD, "task");
    }

    @Test
    void anErrorInTheEngineItselfStillEndsTheRunningTask() throws Exception {
        var settings = HostedSettings.from(settings(gateway.url()));
        var destinations = new GatewayStatusClient(settings);
        clients.add(destinations);
        var broken = new HostedTaskAdapter(settings, new OpenAiChatProtocol(false), new ProfileResolver(slot -> {
            throw new IllegalStateException("storage");
        }, ModelAllowlist.empty(), Optional.empty()), destinations);
        started.add(broken);
        broken.start();
        until(() -> broken.status().state() == RuntimeStatus.State.READY);
        TaskResult result = await(broken.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, "task", 5)));
        assertThat(result.status()).isEqualTo(Status.UNRESOLVED);
        assertThat(result.errorCode()).isEqualTo("adapter-failure");
        until(() -> broken.status().state() == RuntimeStatus.State.UNAVAILABLE);
    }

    @Test
    void eachTaskIsOneCallThroughTheGatewayWithTheSettingsOfItsSlot() throws Exception {
        gateway.answers("{\"a\":1}").answers("{\"b\":2}");
        TaskResult standard = run(UUID.randomUUID(), InferenceSlot.STANDARD, "first");
        TaskResult deliberate = run(UUID.randomUUID(), InferenceSlot.DELIBERATE, "second");

        assertThat(standard.status()).isEqualTo(Status.COMPLETED);
        assertThat(standard.output()).isEqualTo("{\"a\":1}");
        assertThat(standard.provenance()).isEqualTo(
                new TaskResult.Provenance(CHAT, OpenAiChatProtocol.VERSION, "model-a", "low"));
        assertThat(deliberate.provenance().model()).isEqualTo("model-b");
        assertThat(gateway.tasks()).extracting(ScriptedGateway.Seen::target)
                .containsOnly("/upstream/openai-compatible/v1/chat/completions").hasSize(2);
        assertThat(gateway.tasks().get(0).body().path("max_completion_tokens").intValue()).isEqualTo(16_384);
        assertThat(gateway.tasks().get(1).body().path("max_completion_tokens").intValue()).isEqualTo(32_768);
        // A paid call never waits for a second one: the list was read once, at start.
        assertThat(gateway.listTargets()).containsExactly("/upstream/openai-compatible/v1/models");
    }

    @Test
    void aSessionKeepsItsConversationUntilItIsRetiredOrTooLong() throws Exception {
        gateway.answers("one!").answers("two!").answers("other!").answers("again!");
        UUID session = UUID.randomUUID();
        assertThat(run(session, InferenceSlot.STANDARD, "one").freshSession()).isTrue();
        assertThat(run(session, InferenceSlot.STANDARD, "two").freshSession()).isFalse();
        assertThat(gateway.lastMessages()).containsExactly("one", "one!", "two");
        assertThat(run(UUID.randomUUID(), InferenceSlot.STANDARD, "other").freshSession()).isTrue();
        assertThat(gateway.lastMessages()).containsExactly("other");
        adapter.retireSession(session);
        assertThat(run(session, InferenceSlot.STANDARD, "again").freshSession()).isTrue();
        assertThat(gateway.lastMessages()).containsExactly("again");

        adapter = started(settings(gateway.url()).withProperty(HostedSettings.PREFIX + "max-conversation-bytes", "65536"),
                new OpenAiChatProtocol(false));
        String large = "x".repeat(40_000);
        gateway.answers("reply").answers("reply");
        run(session, InferenceSlot.STANDARD, large);
        assertThat(run(session, InferenceSlot.STANDARD, large).freshSession()).isTrue();
        assertThat(gateway.lastMessages()).containsExactly(large);
    }

    @Test
    void aFailedTaskLeavesNothingInTheConversation() throws Exception {
        gateway.fails(500, null).answers("reply");
        UUID session = UUID.randomUUID();
        assertThat(run(session, InferenceSlot.STANDARD, "failed").status()).isEqualTo(Status.FAILED);
        assertThat(run(session, InferenceSlot.STANDARD, "next").freshSession()).isTrue();
        assertThat(gateway.lastMessages()).containsExactly("next");
    }

    @Test
    void refusalsOfTheResolverSendNothing() throws Exception {
        assertThat(run(UUID.randomUUID(), InferenceSlot.LIGHT, "x").errorCode()).isEqualTo("slot-unassigned");
        assigned.put(InferenceSlot.LIGHT, SlotAssignment.of("codex", new EffectiveSettings("model-a", "low")));
        assertThat(run(UUID.randomUUID(), InferenceSlot.LIGHT, "x").errorCode()).isEqualTo("slot-backend-mismatch");
        var noSchema = new TaskRequest(UUID.randomUUID(), UUID.randomUUID(), InferenceSlot.STANDARD, "x", "[]",
                Duration.ofSeconds(5));
        assertThat(await(adapter.submit(noSchema)).errorCode()).isEqualTo("invalid-output-schema");

        allowlist = ModelAllowlist.of(Map.of(CHAT, List.of(new EffectiveSettings("model-b", "low"))));
        adapter = started(settings(gateway.url()), new OpenAiChatProtocol(false));
        assertThat(run().errorCode()).isEqualTo("slot-unsupported");
        assertThat(gateway.tasks()).isEmpty();
    }

    @Test
    void aNameTheListLacksIsStillSentAndAnApprovedListedAlternativeWinsOverIt() throws Exception {
        EffectiveSettings alias = new EffectiveSettings("model-latest", "low");
        assigned.put(InferenceSlot.STANDARD, SlotAssignment.of(CHAT, alias));
        gateway.answers("ok").answers("ok");
        TaskResult unlisted = run();
        assertThat(unlisted.status()).isEqualTo(Status.COMPLETED);
        assertThat(unlisted.provenance().model()).isEqualTo("model-latest");
        assertThat(unlisted.provenance().degradedFrom()).isNull();

        assigned.put(InferenceSlot.STANDARD, new SlotAssignment(CHAT, alias, List.of(new EffectiveSettings("model-b", "low"))));
        TaskResult replaced = run();
        assertThat(replaced.provenance().model()).isEqualTo("model-b");
        assertThat(replaced.provenance().degradedFrom()).isEqualTo(alias);
    }

    @Test
    void everyFailureEndsWithAFixedCodeAndSaysWhetherTheProviderMayHaveWorked() throws Exception {
        record Case(Runnable script, Status status, String code, boolean provenance) {
        }
        List<Case> cases = List.of(
                new Case(() -> gateway.refuses(429, "budget-exhausted-daily"), Status.UNAVAILABLE, "budget-exhausted-daily", false),
                new Case(() -> gateway.refuses(429, "budget-exhausted-monthly"), Status.UNAVAILABLE, "budget-exhausted-monthly",
                        false),
                new Case(() -> gateway.refuses(503, "budget-unavailable"), Status.UNAVAILABLE, "budget-unavailable", false),
                new Case(() -> gateway.refuses(503, "gateway-busy"), Status.UNAVAILABLE, "gateway-busy", false),
                new Case(() -> gateway.refuses(503, "key-unavailable"), Status.UNAVAILABLE, "key-missing", false),
                new Case(() -> gateway.refuses(403, "destination-not-allowed"), Status.UNAVAILABLE, "destination-not-configured",
                        false),
                new Case(() -> gateway.refuses(403, "path-not-allowed"), Status.UNAVAILABLE, "destination-protocol-mismatch",
                        false),
                new Case(() -> gateway.refuses(413, "request-too-large"), Status.FAILED, "turn-rejected", true),
                new Case(() -> gateway.refuses(502, "response-too-large"), Status.FAILED, "response-refused", true),
                new Case(() -> gateway.refuses(502, "response-refused"), Status.FAILED, "response-refused", true),
                new Case(() -> gateway.refuses(502, "redirect-cross-origin"), Status.FAILED, "response-refused", true),
                new Case(() -> gateway.refuses(504, "upstream-timeout"), Status.UNRESOLVED, "connection-lost", true),
                new Case(() -> gateway.refuses(502, "upstream-unreachable"), Status.UNRESOLVED, "connection-lost", true),
                new Case(() -> gateway.fails(401, null), Status.UNAVAILABLE, "key-rejected", false),
                new Case(() -> gateway.fails(403, null), Status.UNAVAILABLE, "key-rejected", false),
                new Case(() -> gateway.fails(402, null), Status.UNAVAILABLE, "provider-rate-limited", false),
                new Case(() -> gateway.fails(429, null), Status.UNAVAILABLE, "provider-rate-limited", false),
                new Case(() -> gateway.fails(404, null), Status.FAILED, "model-unknown", false),
                new Case(() -> gateway.fails(400, null), Status.FAILED, "turn-rejected", true),
                new Case(() -> gateway.fails(500, null), Status.FAILED, "provider-error", true),
                new Case(() -> gateway.fails(529, null), Status.FAILED, "provider-error", true),
                new Case(() -> gateway.replies(200, SECRET), Status.FAILED, "malformed-completion", true),
                new Case(() -> gateway.replies(200, "x".repeat(HostedTaskAdapter.MAX_RESPONSE_BYTES + 1)), Status.FAILED,
                        "response-refused", true),
                new Case(() -> gateway.dropsConnection(), Status.UNRESOLVED, "connection-lost", true));
        for (Case failure : cases) {
            failure.script().run();
            int before = gateway.tasks().size();
            TaskResult result = run();
            assertThat(result.status()).as(failure.code()).isEqualTo(failure.status());
            assertThat(result.errorCode()).isEqualTo(failure.code());
            assertThat(result.output()).isNull();
            assertThat(result.provenance() != null).as(failure.code()).isEqualTo(failure.provenance());
            assertThat(result.toString()).doesNotContain(SECRET);
            assertThat(gateway.tasks()).as("no retry after " + failure.code()).hasSize(before + 1);
        }
        assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.READY);
    }

    @Test
    void theProvidersRequestToWaitHoldsLaterTasksBackWithoutACall() throws Exception {
        gateway.fails(429, "2").answers("after the pause");
        assertThat(run().errorCode()).isEqualTo("provider-rate-limited");
        TaskResult held = run();
        assertThat(held.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(held.errorCode()).isEqualTo("provider-rate-limited");
        assertThat(gateway.tasks()).hasSize(1);
        assertThat(adapter.status().state()).as("only tasks wait").isEqualTo(RuntimeStatus.State.READY);
        Thread.sleep(2_100);
        assertThat(run().status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void theStatusSaysWhyTheBackendCannotBeUsedAndRecoversWhenItCan() throws Exception {
        String chat = ScriptedGateway.destination(CHAT, CHAT, "ready");
        record Case(Runnable change, String reason) {
        }
        List<Case> cases = List.of(
                new Case(() -> gateway.reports("{\"schema\":\"other/1\",\"destinations\":[]}"), "gateway-unreachable"),
                new Case(() -> gateway.configures(), "destination-not-configured"),
                new Case(() -> gateway.configures(ScriptedGateway.destination(CHAT, "openai-images", "ready")),
                        "destination-protocol-mismatch"),
                new Case(() -> gateway.configures(ScriptedGateway.destination(CHAT, CHAT, "missing")), "key-missing"),
                new Case(() -> {
                    // The list must fail before the key is back, or a reading in between would find the backend ready.
                    gateway.listFails(401);
                    gateway.configures(chat);
                }, "key-rejected"),
                new Case(() -> gateway.listFails(429), "provider-rate-limited"),
                new Case(() -> gateway.listFails(503), "provider-error"),
                new Case(() -> gateway.listAnswers(504, "{\"code\":\"upstream-timeout\"}"), "provider-unreachable"),
                new Case(() -> gateway.listAnswers(200, "{\"data\":[{\"name\":\"no id\"}]}"), "catalog-malformed"));
        cases.getFirst().change().run();
        adapter = started(settings(gateway.url()), new OpenAiChatProtocol(false));
        for (Case problem : cases) {
            problem.change().run();
            until(() -> problem.reason().equals(adapter.status().reasonCode()));
            assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.UNAVAILABLE);
            TaskResult refused = run();
            assertThat(refused.status()).isEqualTo(Status.UNAVAILABLE);
            assertThat(refused.errorCode()).isEqualTo(problem.reason());
        }
        gateway.lists("model-a");
        until(() -> adapter.status().state() == RuntimeStatus.State.READY);
        assertThat(adapter.status().reasonCode()).isNull();
        assertThat(gateway.tasks()).isEmpty();
    }

    @Test
    void aCompatibleServerWithoutAListIsUsableAndTheMessagesApiMustHaveOne() throws Exception {
        gateway.listFails(404);
        adapter = started(settings(gateway.url()), new OpenAiChatProtocol(true));
        assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.READY);
        assertThat(adapter.listsModel(CHAT, "model-a")).as("nobody knows").isEmpty();
        assertThat(adapter.availableModels(CHAT)).isEmpty();
        gateway.answers("ok");
        assertThat(run().status()).isEqualTo(Status.COMPLETED);
        assertThat(adapter.check(CHAT, new EffectiveSettings("anything", "low"), false)).contains(BackendCheck.ready());

        var messages = started(settings(gateway.url()), new AnthropicMessagesProtocol());
        assertThat(messages.status().runtime()).isEqualTo(MESSAGES);
        assertThat(messages.status().reasonCode()).isEqualTo("provider-error");
    }

    @Test
    void anUnreachableGatewayIsUnavailableWithNoProvenance() throws Exception {
        String url = gateway.url();
        gateway.close();
        adapter = started(settings(url), new OpenAiChatProtocol(false));
        assertThat(adapter.status().reasonCode()).isEqualTo("gateway-unreachable");
        TaskResult result = run();
        assertThat(result.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(result.provenance()).isNull();
        assertThat(adapter.check(CHAT, new EffectiveSettings("model-a", "low"), true))
                .contains(BackendCheck.unreachable("gateway-unreachable"));
    }

    @Test
    void aFreeCheckReadsTheListAgainAndSendsNoTask() {
        EffectiveSettings listed = new EffectiveSettings("model-a", "low");
        assertThat(adapter.check(CHAT, listed, false)).contains(BackendCheck.ready());
        assertThat(adapter.check(CHAT, new EffectiveSettings("model-z", "low"), false))
                .contains(BackendCheck.failed("model-not-listed"));
        assertThat(adapter.check(MESSAGES, listed, false)).as("another backend").isEmpty();
        gateway.lists("model-z");
        assertThat(adapter.check(CHAT, listed, false)).contains(BackendCheck.failed("model-not-listed"));
        gateway.listFails(401);
        assertThat(adapter.check(CHAT, listed, false)).contains(BackendCheck.failed("key-rejected"));
        gateway.configures();
        assertThat(adapter.check(CHAT, listed, false)).contains(BackendCheck.unreachable("destination-not-configured"));
        assertThat(gateway.tasks()).isEmpty();
        adapter.stop();
        assertThat(adapter.check(CHAT, listed, false)).contains(BackendCheck.unreachable("runtime-stopped"));
    }

    @Test
    void aCheckThatFindsTheBackendUsableEndsTheWaitForTheNextReading() throws Exception {
        gateway.configures(ScriptedGateway.destination(CHAT, CHAT, "missing"));
        adapter = started(settings(gateway.url()).withProperty(HostedSettings.PREFIX + "reconnect-initial", "4m")
                .withProperty(HostedSettings.PREFIX + "reconnect-max", "4m"), new OpenAiChatProtocol(false));
        assertThat(adapter.status().reasonCode()).isEqualTo("key-missing");
        gateway.configures(ScriptedGateway.destination(CHAT, CHAT, "ready"));
        assertThat(adapter.check(CHAT, new EffectiveSettings("model-a", "low"), false)).contains(BackendCheck.ready());
        until(() -> adapter.status().state() == RuntimeStatus.State.READY);
    }

    @Test
    void theMessagesListDecidesStructuredOutputEffortAndOffers() throws Exception {
        gateway.listAnswers(200, """
                {"data":[
                 {"id":"full","capabilities":{"structured_outputs":{"supported":true},"effort":{"supported":true,
                  "low":{"supported":true},"medium":{"supported":true},"high":{"supported":true},"max":{"supported":true},
                  "xhigh":null}}},
                 {"id":"plain","capabilities":{"structured_outputs":{"supported":true},"effort":{"supported":false,
                  "low":{"supported":false}}}},
                 {"id":"old","capabilities":{"structured_outputs":{"supported":false}}},
                 {"id":"silent","capabilities":null}],"has_more":false}""");
        var messages = started(settings(gateway.url()), new AnthropicMessagesProtocol());
        assertThat(gateway.listTargets()).last().isEqualTo("/upstream/anthropic-api/v1/models?limit=1000");
        assertThat(messages.availableModels(MESSAGES)).hasValue(List.of(
                new ModelOffer("full", List.of("low", "medium", "high", "max"), null), new ModelOffer("old", List.of(), null),
                new ModelOffer("plain", List.of("default"), "default"), new ModelOffer("silent", List.of(), null)));
        assertThat(messages.availableModels(CHAT)).isEmpty();
        Map<EffectiveSettings, BackendCheck> verdicts = Map.of(
                new EffectiveSettings("full", "max"), BackendCheck.ready(),
                new EffectiveSettings("full", "xhigh"), BackendCheck.failed("effort-not-supported"),
                new EffectiveSettings("full", "default"), BackendCheck.ready(),
                new EffectiveSettings("plain", "low"), BackendCheck.failed("effort-not-supported"),
                new EffectiveSettings("plain", "default"), BackendCheck.ready(),
                new EffectiveSettings("old", "low"), BackendCheck.failed("model-lacks-structured-output"),
                new EffectiveSettings("silent", "low"), BackendCheck.ready());
        verdicts.forEach((pair, verdict) -> assertThat(messages.check(MESSAGES, pair, false)).as(pair.toString())
                .contains(verdict));
        messages.stop();
        assertThat(messages.availableModels(MESSAGES)).as("not usable").isEmpty();
    }

    @Test
    void aLiveCheckIsOneCallWithoutGameContentAndLetsTheProviderJudgeTheName() {
        EffectiveSettings alias = new EffectiveSettings("model-latest", "high");
        gateway.answers("{\"ok\":true}");
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.ready());
        assertThat(gateway.tasks()).hasSize(1);
        assertThat(gateway.lastMessages()).containsExactly(HostedTaskAdapter.LIVE_CHECK_INSTRUCTIONS);
        assertThat(gateway.tasks().getLast().body().path("model").stringValue()).isEqualTo("model-latest");
        assertThat(gateway.tasks().getLast().body().path("reasoning_effort").stringValue()).isEqualTo("high");

        gateway.answers("{\"ok\":\"yes\"}").answers("not json").fails(404, null).fails(400, null).fails(401, null)
                .refuses(429, "budget-exhausted-daily").fails(429, "60").dropsConnection();
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.failed("live-reply-invalid"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.failed("live-reply-invalid"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.failed("model-unknown"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.failed("turn-rejected"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.failed("key-rejected"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.unreachable("budget-exhausted-daily"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.unreachable("provider-rate-limited"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.unreachable("connection-lost"));
        assertThat(gateway.tasks()).as("one call for each check").hasSize(9);

        gateway.configures(ScriptedGateway.destination(CHAT, CHAT, "missing"));
        assertThat(adapter.check(CHAT, alias, true)).contains(BackendCheck.unreachable("key-missing"));
        assertThat(gateway.tasks()).as("nothing to pay without a key").hasSize(9);
    }

    @Test
    void aDeadlineAbortsTheCallAndTheNextTaskRuns() throws Exception {
        gateway.holds().answers("next");
        TaskResult result = await(adapter.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, "slow", 1)));
        assertThat(result.status()).isEqualTo(Status.TIMED_OUT);
        assertThat(result.errorCode()).isEqualTo("timeout");
        assertThat(result.provenance()).as("the provider may still finish it").isNotNull();
        assertThat(run().status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void cancellationAbortsARunningCallAndEndsAQueuedOneWithoutSendingIt() throws Exception {
        gateway.holds();
        TaskHandle running = adapter.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, "running", 5));
        until(() -> gateway.tasks().size() == 1);
        TaskHandle queued = adapter.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, "queued", 5));
        assertThat(adapter.status().active()).isEqualTo(1);
        assertThat(adapter.status().queued()).isEqualTo(1);
        assertThat(queued.cancel()).isTrue();
        assertThat(await(queued).provenance()).isNull();
        assertThat(running.cancel()).isTrue();
        TaskResult stopped = await(running);
        assertThat(stopped.status()).isEqualTo(Status.CANCELLED);
        assertThat(stopped.errorCode()).isEqualTo("cancelled");
        assertThat(stopped.provenance()).isNotNull();
        assertThat(running.cancel()).isFalse();
        assertThat(gateway.tasks()).hasSize(1);
    }

    @Test
    void admissionIsBoundedUniqueAndClosedOutsideItsLifecycle() throws Exception {
        adapter = started(settings(gateway.url()).withProperty(HostedSettings.PREFIX + "queue-capacity", "1"),
                new OpenAiChatProtocol(false));
        gateway.holds();
        TaskHandle running = adapter.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, "running", 5));
        until(() -> gateway.tasks().size() == 1);
        TaskRequest waiting = request(UUID.randomUUID(), InferenceSlot.STANDARD, "waiting", 5);
        adapter.submit(waiting);
        assertThat(await(adapter.submit(waiting)).errorCode()).isEqualTo("duplicate-task");
        assertThat(run().errorCode()).isEqualTo("queue-full");
        adapter.stop();
        assertThat(await(running).status()).isEqualTo(Status.CANCELLED);
        assertThat(await(running).errorCode()).isEqualTo("shutdown");
        assertThat(adapter.isRunning()).isFalse();
        assertThat(run().errorCode()).isEqualTo("not-running");
    }

    @Test
    void invalidSettingsFailWithoutEchoingTheirValue() {
        for (String url : List.of("ftp://private-host:8080", "not a url private-host", "http://user:pw@private-host",
                "http://private-host/path", "http://private-host?query=1", "//private-host")) {
            assertThatThrownBy(() -> HostedSettings.from(new MockEnvironment().withProperty(HostedSettings.GATEWAY_URL, url)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining(HostedSettings.GATEWAY_URL)
                    .hasMessageNotContaining("private-host");
        }
        HostedSettings usual = HostedSettings.from(new MockEnvironment().withProperty(HostedSettings.GATEWAY_URL,
                "http://gateway:8080/"));
        assertThat(usual.uri(CHAT, "/v1/models")).hasToString("http://gateway:8080/upstream/openai-compatible/v1/models");
        assertThat(usual.statusUri()).hasToString("http://gateway:8080/status");
        assertThat(usual.genericDialect()).isFalse();
        for (var entry : Map.of("queue-capacity", "0", "max-sessions", "5000", "max-conversation-bytes", "1",
                "light-max-tokens", "255", "standard-max-tokens", "128001", "deliberate-max-tokens", "private-value",
                "openai-dialect", "private-value", "request-timeout", "2m", "catalog-interval", "0s").entrySet()) {
            var environment = new MockEnvironment().withProperty(HostedSettings.GATEWAY_URL, "http://gateway:8080")
                    .withProperty(HostedSettings.PREFIX + entry.getKey(), entry.getValue());
            assertThatThrownBy(() -> HostedSettings.from(environment)).as(entry.getKey())
                    .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("private-value");
        }
    }
}
