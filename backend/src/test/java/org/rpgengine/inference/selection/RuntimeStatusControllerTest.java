package org.rpgengine.inference.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.MemoryTaskLedger;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The body of the runtime status route over a scripted adapter, an in-memory record and a real scheduler. */
class RuntimeStatusControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");

    private final JsonMapper json = JsonMapper.builder().build();
    private final MemoryRuntimeSelectionStore store = new MemoryRuntimeSelectionStore();
    private final MemoryTaskLedger ledger = new MemoryTaskLedger();

    /** A port whose merged state differs from the state of its one runtime, as when a local backend serves too. */
    private static final class Port extends UnavailableTaskPort {
        private final RuntimeStatus state;
        private final RuntimeDetails details;

        Port(RuntimeStatus state, RuntimeDetails details) {
            this.state = state;
            this.details = details;
        }

        @Override
        public RuntimeStatus status() {
            return new RuntimeStatus("routed", RuntimeStatus.State.READY, null, 7, 7);
        }

        @Override
        public Optional<RuntimeStatus> statusOf(String backend) {
            return state.runtime().equals(backend) ? Optional.of(state) : Optional.empty();
        }

        @Override
        public Optional<RuntimeDetails> detailsOf(String backend) {
            return state.runtime().equals(backend) ? Optional.ofNullable(details) : Optional.empty();
        }
    }

    private static SelectedRuntime claude(String billing) {
        return new SelectedRuntime(new MockEnvironment().withProperty(SelectedRuntime.PROPERTY, "claude")
                .withProperty("engine.inference.claude.auth-mode", billing));
    }

    private static SelectedRuntime codex() {
        return new SelectedRuntime(new MockEnvironment().withProperty("engine.inference.codex.transport", "unix"));
    }

    private RuntimeStatusController controller(SelectedRuntime runtime, UnavailableTaskPort port, RuntimeSelectionStore record) {
        InferenceScheduler scheduler = new InferenceScheduler(new ScopedSessions(port, 4), port, ledger,
                SchedulerSettings.defaults(), Clock.fixed(NOW, ZoneOffset.UTC), () -> 0.5);
        scheduler.recover();
        return new RuntimeStatusController(runtime, port, scheduler, record);
    }

    private static MockHttpServletRequest admitted() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, UUID.randomUUID());
        return request;
    }

    private JsonNode body(RuntimeStatusController controller) {
        ResponseEntity<?> answer = controller.status(admitted());
        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        return json.readTree(json.writeValueAsString(answer.getBody()));
    }

    @Test
    void theSelectedRuntimeIsReportedWithItsAccountStateItsBackoffAndTheLastChange() {
        ledger.saveSuspension(new TaskLedger.Suspension(NOW.plusSeconds(600), "account-usage-limit", 1), NOW);
        store.save(new RuntimeSelectionStore.Selection("claude", "2.1.323", "subscription", NOW),
                new RuntimeSelectionStore.Change("codex", "0.164.0", "claude", "2.1.323", "subscription", NOW));
        Port port = new Port(new RuntimeStatus("claude", RuntimeStatus.State.UNAVAILABLE, "account-usage-limit", 2, 1),
                new RuntimeDetails("2.1.323", "signed-in", NOW.plusSeconds(7200), NOW.plusSeconds(660), null));
        assertThat(body(controller(claude("subscription"), port, store))).isEqualTo(json.readTree("""
                {"runtime":"claude","version":"2.1.323","billing":"subscription","experimental":true,
                 "state":"unavailable","reason":"account-usage-limit","signIn":"signed-in",
                 "loginExpiresAt":"2026-12-25T12:00:00Z","unavailableUntil":"2026-12-25T10:11:00Z",
                 "estimatedCostUsd":null,"queued":2,"active":1,
                 "suspension":{"code":"account-usage-limit","until":"2026-12-25T10:10:00Z"},
                 "lastChange":{"from":{"runtime":"codex","version":"0.164.0"},
                               "to":{"runtime":"claude","version":"2.1.323"},
                               "billing":"subscription","at":"2026-12-25T10:00:00Z"}}"""));
    }

    @Test
    void aKeyShowsTheEstimateAsExactText() {
        Port port = new Port(new RuntimeStatus("claude", RuntimeStatus.State.READY, null, 0, 0),
                new RuntimeDetails("2.1.323", "api-key", null, null, 12_500L));
        JsonNode body = body(controller(claude("api-key"), port, store));
        assertThat(body.get("estimatedCostUsd").stringValue()).isEqualTo("0.012500");
        assertThat(body.get("billing").stringValue()).isEqualTo("api-key");
        assertThat(body.get("state").stringValue()).isEqualTo("ready");
        for (String empty : new String[] {"reason", "loginExpiresAt", "unavailableUntil", "suspension", "lastChange"}) {
            assertThat(body.get(empty).isNull()).as(empty).isTrue();
        }
    }

    @Test
    void aRuntimeThatReportsOnlyItsVersionLeavesTheRestUnknown() {
        store.save(new RuntimeSelectionStore.Selection("codex", "0.164.0", "subscription", NOW),
                new RuntimeSelectionStore.Change(null, null, "codex", "0.164.0", "subscription", NOW));
        Port port = new Port(new RuntimeStatus("codex", RuntimeStatus.State.STARTING, "connecting", 0, 0),
                RuntimeDetails.ofVersion("0.164.0"));
        JsonNode body = body(controller(codex(), port, store));
        assertThat(body.get("runtime").stringValue()).isEqualTo("codex");
        assertThat(body.get("experimental").booleanValue()).isFalse();
        assertThat(body.get("state").stringValue()).isEqualTo("starting");
        assertThat(body.get("reason").stringValue()).isEqualTo("connecting");
        assertThat(body.get("signIn").isNull()).isTrue();
        assertThat(body.get("lastChange").get("from").isNull()).as("nothing was recorded before").isTrue();
    }

    @Test
    void anEngineWithoutARuntimeSaysSoWithTheSameMembers() {
        SelectedRuntime none = new SelectedRuntime(new MockEnvironment());
        assertThat(body(controller(none, new UnavailableTaskPort(), store))).isEqualTo(json.readTree("""
                {"runtime":"none","version":null,"billing":null,"experimental":false,"state":"disabled",
                 "reason":"runtime-not-configured","signIn":null,"loginExpiresAt":null,"unavailableUntil":null,
                 "estimatedCostUsd":null,"queued":0,"active":0,"suspension":null,"lastChange":null}"""));
    }

    @Test
    void aMissingOwnerAndAnUnreadableRecordAreRefusedWithAFixedCode() {
        RuntimeSelectionStore broken = mock(RuntimeSelectionStore.class);
        when(broken.lastChange()).thenThrow(new DataAccessResourceFailureException("private words"));
        RuntimeStatusController controller = controller(codex(), new UnavailableTaskPort(), broken);
        ResponseEntity<?> foreign = controller.status(new MockHttpServletRequest());
        assertThat(foreign.getStatusCode().value()).isEqualTo(403);
        assertThat(json.writeValueAsString(foreign.getBody())).isEqualTo("{\"code\":\"LOCAL_ADMISSION_DENIED\"}");
        ResponseEntity<?> failed = controller.status(admitted());
        assertThat(failed.getStatusCode().value()).isEqualTo(503);
        assertThat(json.writeValueAsString(failed.getBody())).isEqualTo("{\"code\":\"RUNTIME_STATUS_UNAVAILABLE\"}");
    }
}
