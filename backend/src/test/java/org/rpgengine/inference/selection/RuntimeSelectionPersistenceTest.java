package org.rpgengine.inference.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

/** PostgreSQL record of the narration runtime (V40): round trip, append-only changes and the guards of both tables. */
@SpringBootTest
class RuntimeSelectionPersistenceTest {
    private static final Instant AT = Instant.parse("2026-12-25T10:00:00Z");
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JdbcRuntimeSelectionStore store;
    @Autowired private TaskLedger ledger;
    @Autowired private InferenceScheduler scheduler;

    /** Construct the injected fixture; missing PostgreSQL fails application startup. */
    RuntimeSelectionPersistenceTest() {
    }

    /** Leave both tables and the scheduler state empty; the change rows refuse deletion, so they are truncated. */
    @BeforeEach
    @AfterEach
    void clear() {
        jdbc.execute("truncate inference_runtime_selection, inference_runtime_change");
        jdbc.update("delete from inference_scheduler_state");
    }

    private static RuntimeSelectionStore.Selection selection(String runtime, String version, String billing, Instant at) {
        return new RuntimeSelectionStore.Selection(runtime, version, billing, at);
    }

    private void start(String runtime, String version, Instant now) {
        MockEnvironment environment = new MockEnvironment().withProperty(SelectedRuntime.PROPERTY, runtime)
                .withProperty("engine.inference.codex.transport", runtime.equals("codex") ? "unix" : "disabled");
        new RuntimeSelectionRecorder(new SelectedRuntime(environment), new UnavailableTaskPort() {
            @Override
            public Optional<RuntimeDetails> detailsOf(String backend) {
                return Optional.of(RuntimeDetails.ofVersion(version));
            }
        }, scheduler, store, Clock.fixed(now, ZoneOffset.UTC)).start();
    }

    @Test
    void aRecordRoundTripsAndIsReplacedInItsOneRow() {
        assertThat(store.current()).isEmpty();
        assertThat(store.lastChange()).isEmpty();
        var first = selection("codex", "0.164.0", "subscription", AT);
        store.save(first, null);
        assertThat(store.current()).contains(first);
        assertThat(store.lastChange()).isEmpty();

        var second = selection("claude", "2.1.323", "api-key", AT.plusSeconds(60));
        var change = new RuntimeSelectionStore.Change("codex", "0.164.0", "claude", "2.1.323", "api-key",
                AT.plusSeconds(60));
        store.save(second, change);
        assertThat(store.current()).contains(second);
        assertThat(store.lastChange()).contains(change);
        assertThat(jdbc.queryForMap("select count(*) as rows, max(row_version) as version from inference_runtime_selection"))
                .containsEntry("rows", 1L).containsEntry("version", 1L);
    }

    @Test
    void aRefusedChangeKeepsTheEarlierRecord() {
        var first = selection("codex", "0.164.0", "subscription", AT);
        store.save(first, null);
        assertThatThrownBy(() -> store.save(selection("claude", "2.1.323", "subscription", AT),
                new RuntimeSelectionStore.Change("codex", "0.164.0", "other", "2.1.323", "subscription", AT)))
                .isInstanceOf(DataAccessException.class);
        assertThat(store.current()).contains(first);
        assertThat(store.lastChange()).isEmpty();
    }

    @Test
    void theTablesAcceptOnlyKnownRuntimesVersionsAndBilling() {
        for (var refused : new RuntimeSelectionStore.Selection[] {selection("local", "1.0.0", "subscription", AT),
                selection("codex", "private text", "subscription", AT), selection("codex", "0.164.0", "api-key", AT),
                selection("claude", "2.1.323", "other", AT)}) {
            assertThatThrownBy(() -> store.save(refused, null)).isInstanceOf(DataAccessException.class);
        }
        assertThat(store.current()).isEmpty();
    }

    @Test
    void aRecordedChangeCannotBeEditedOrDeleted() {
        store.save(selection("claude", "2.1.323", "subscription", AT),
                new RuntimeSelectionStore.Change(null, null, "claude", "2.1.323", "subscription", AT));
        assertThatThrownBy(() -> jdbc.update("update inference_runtime_change set runtime_version = '2.1.324'"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("delete from inference_runtime_change")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update inference_runtime_selection set runtime_version = '2.1.324'"))
                .as("the row version must step").isInstanceOf(DataAccessException.class);
        assertThat(store.lastChange().orElseThrow().fromRuntime()).isNull();
    }

    @Test
    void aSwitchAcrossStartsIsRecordedAndClearsTheStoredBackoff() {
        start("codex", "0.164.0", AT);
        ledger.saveSuspension(new TaskLedger.Suspension(AT.plusSeconds(600), "account-usage-limit", 2), AT);
        start("codex", "0.164.0", AT.plusSeconds(1));
        assertThat(ledger.suspension().code()).as("the same account").isEqualTo("account-usage-limit");

        start("claude", "2.1.323", AT.plusSeconds(2));
        assertThat(ledger.suspension()).isEqualTo(TaskLedger.Suspension.NONE);
        start("codex", "0.165.0", AT.plusSeconds(3));
        assertThat(store.lastChange()).contains(new RuntimeSelectionStore.Change("claude", "2.1.323", "codex",
                "0.165.0", "subscription", AT.plusSeconds(3)));
        assertThat(jdbc.queryForList("select runtime from inference_runtime_change order by changed_at", String.class))
                .containsExactly("claude", "codex");
        assertThat(store.current().orElseThrow().at()).isEqualTo(AT.plusSeconds(3));
    }
}
