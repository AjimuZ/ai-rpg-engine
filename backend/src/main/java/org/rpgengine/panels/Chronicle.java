package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.EventStatements;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the public past of a campaign as sentences, for the journal of the panels (P10.5) and for the in-game book (P22.9).
 *
 * <p>Only {@code PUBLIC} events are read, worded by {@link EventWording} with what the player calls people and with the public names of
 * things. An event that cannot be worded faithfully is skipped, because a line without a sentence would only be noise, and so is one of a
 * romance while the player has turned romance off ({@link Romances#MAY_BE_TOLD}). One call examines
 * at most {@value #MAX_SCAN} stored events and names the cursor to go on from, so its time does not grow with the campaign.
 *
 * <p>It runs in the caller's snapshot, which has already authorized the campaign, and writes nothing.
 */
final class Chronicle {
    /** Most stored events one call examines while looking for sentences. */
    static final int MAX_SCAN = 1000;
    private static final int BATCH = 100;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    Chronicle(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * Whose past is told, and how.
     *
     * @param campaign authorized campaign
     * @param player the player's character, or null for a campaign without one
     * @param hero its name, or null
     * @param revision revision being shown; later events are not read
     * @param locale narrative language
     * @param content pinned content, or null when it cannot be loaded
     */
    record Teller(UUID campaign, UUID player, String hero, long revision, SupportedLocale locale, PanelContent content) { }

    /**
     * Which events are read.
     *
     * @param sql a condition on {@code campaign_event e} written in this package, never taken from a request
     * @param values its parameters
     */
    record Only(String sql, List<Object> values) {
        /** Every public event. */
        static final Only ALL = new Only("true", List.of());

        /** Freeze the parameters. */
        Only {
            values = List.copyOf(values);
        }
    }

    /**
     * One event in words.
     *
     * @param sequence position in the campaign
     * @param operation the command it belongs to
     * @param type stored type
     * @param revision revision of the commit
     * @param seconds world time
     * @param statement the sentence
     */
    record Line(long sequence, UUID operation, String type, long revision, long seconds, String statement) { }

    /**
     * Some of the past.
     *
     * @param lines the newest first
     * @param nextBefore exclusive cursor of the next older part, or null when nothing older is left; there can be one after no line at
     *        all, when the events examined had none
     */
    record Part(List<Line> lines, Long nextBefore) { }

    /**
     * Read one part, the newest events first.
     *
     * @param teller whose past
     * @param before exclusive cursor, or null for the newest
     * @param limit most lines
     * @param only which events are read
     * @param wanted which of their sentences are kept
     * @return the part
     */
    Part read(Teller teller, Long before, int limit, Only only, Predicate<Line> wanted) {
        var lines = new ArrayList<Line>();
        long cursor = before == null ? Long.MAX_VALUE : before;
        int examined = 0;
        boolean exhausted = false;
        while (lines.size() < limit && examined < MAX_SCAN && !exhausted) {
            int batch = Math.min(BATCH, MAX_SCAN - examined);
            var values = new ArrayList<Object>(List.of(teller.campaign(), teller.revision(), cursor));
            values.addAll(only.values());
            values.add(batch);
            var rows = jdbc.query("select e.sequence, e.operation_id, e.event_type, e.event_version, e.state_revision, "
                    + "e.world_time_seconds, e.payload::text from campaign_event e where e.campaign_id = ? and e.visibility = 'PUBLIC' "
                    + "and e.state_revision <= ? and e.sequence < ? and " + Romances.MAY_BE_TOLD + " and " + only.sql()
                    + " order by e.sequence desc limit ?",
                    (row, index) -> new Stored(row.getLong(1), row.getObject(2, UUID.class), row.getString(3), row.getInt(4),
                            row.getLong(5), row.getLong(6), JSON.readTree(row.getString(7))), values.toArray());
            exhausted = rows.size() < batch;
            var people = new LinkedHashSet<UUID>();
            rows.forEach(row -> people.addAll(EventStatements.referencedActors(row.payload())));
            var names = KnownNames.of(jdbc, teller.campaign(), teller.player(), people);
            var wording = new EventWording(teller.locale(), teller.content(), teller.hero(), fights(jdbc, teller.campaign(),
                    rows.stream().map(Stored::payload).toList()));
            for (Stored row : rows) {
                examined++;
                cursor = row.sequence();
                var line = wording.state(row.type(), row.version(), row.payload(), names).map(text -> new Line(row.sequence(),
                        row.operation(), row.type(), row.revision(), row.seconds(), text));
                if (line.isPresent() && wanted.test(line.get())) {
                    lines.add(line.get());
                    if (lines.size() == limit) {
                        break;
                    }
                }
            }
        }
        return new Part(List.copyOf(lines), (lines.size() == limit || !exhausted) && more(teller, cursor, only) ? cursor : null);
    }

    /** Whether any event of this kind is older than a cursor. */
    private boolean more(Teller teller, long cursor, Only only) {
        var values = new ArrayList<Object>(List.of(teller.campaign(), teller.revision(), cursor));
        values.addAll(only.values());
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from campaign_event e where e.campaign_id = ? and "
                + "e.visibility = 'PUBLIC' and e.state_revision <= ? and e.sequence < ? and " + Romances.MAY_BE_TOLD + " and "
                + only.sql() + ")", Boolean.class, values.toArray()));
    }

    /**
     * The templates of the fights some events refer to.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param campaign campaign of the events
     * @param payloads what the events hold
     * @return the templates by encounter identity
     */
    static Map<String, String> fights(JdbcTemplate jdbc, UUID campaign, List<JsonNode> payloads) {
        var referred = new LinkedHashSet<String>();
        payloads.forEach(payload -> {
            if (payload.path("encounterId").isString()) {
                referred.add(payload.path("encounterId").asString());
            }
        });
        var fights = new HashMap<String, String>();
        if (!referred.isEmpty()) {
            jdbc.query("select id::text, template_id from encounter where campaign_id = ? and id::text = any(cast(? as text[]))", row -> {
                fights.put(row.getString(1), row.getString(2));
            }, campaign, referred.toArray(new String[0]));
        }
        return fights;
    }

    /** A stored public event. */
    private record Stored(long sequence, UUID operation, String type, int version, long revision, long seconds, JsonNode payload) { }
}
