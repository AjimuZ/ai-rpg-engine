package org.rpgengine.inference.selection;

import java.sql.Timestamp;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL {@link RuntimeSelectionStore} over {@code inference_runtime_selection} (one row) and the append-only
 * {@code inference_runtime_change} (V40).
 */
@Component
public class JdbcRuntimeSelectionStore implements RuntimeSelectionStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    /**
     * @param jdbc storage; a missing bean fails startup
     * @param manager transaction manager of the same data source
     */
    public JdbcRuntimeSelectionStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transaction = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
    }

    @Override
    public Optional<Selection> current() {
        return jdbc.query("select runtime, runtime_version, billing_mode, selected_at from inference_runtime_selection",
                (row, index) -> new Selection(row.getString("runtime"), row.getString("runtime_version"),
                        row.getString("billing_mode"), row.getTimestamp("selected_at").toInstant()))
                .stream().findFirst();
    }

    @Override
    public void save(Selection next, Change change) {
        transaction.executeWithoutResult(status -> {
            jdbc.update("insert into inference_runtime_selection (id, runtime, runtime_version, billing_mode, "
                    + "selected_at) values (1, ?, ?, ?, ?) on conflict (id) do update set runtime = excluded.runtime, "
                    + "runtime_version = excluded.runtime_version, billing_mode = excluded.billing_mode, "
                    + "selected_at = excluded.selected_at, row_version = inference_runtime_selection.row_version + 1",
                    next.runtime(), next.version(), next.billing(), Timestamp.from(next.at()));
            if (change != null) {
                jdbc.update("insert into inference_runtime_change (id, previous_runtime, previous_version, runtime, "
                        + "runtime_version, billing_mode, changed_at) values (?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID(),
                        change.fromRuntime(), change.fromVersion(), change.toRuntime(), change.toVersion(),
                        change.billing(), Timestamp.from(change.at()));
            }
        });
    }

    @Override
    public Optional<Change> lastChange() {
        return jdbc.query("select previous_runtime, previous_version, runtime, runtime_version, billing_mode, changed_at "
                + "from inference_runtime_change order by changed_at desc limit 1",
                (row, index) -> new Change(row.getString("previous_runtime"), row.getString("previous_version"),
                        row.getString("runtime"), row.getString("runtime_version"), row.getString("billing_mode"),
                        row.getTimestamp("changed_at").toInstant()))
                .stream().findFirst();
    }
}
