package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One committed operation as whoever tells it needs it: its public events and the campaign around it, read inside one snapshot.
 *
 * @param revision pinned content revision
 * @param contentHash hash of that content
 * @param stateRevision the campaign's current revision, which is later than the operation's when the player has acted again
 * @param worldSeconds world time at the current revision
 * @param locale language of the narration
 * @param localeRevision campaign locale revision
 * @param glossaryRevision campaign glossary revision
 * @param player the player's character
 * @param events the operation's {@code PUBLIC} events, 1..{@value NarrationContext#MAX_EVENTS}, in sequence order
 * @param romance whether what is told of it may hold something of a romance: the player allows one now, or an event is a step of one
 */
record CommittedOperation(UUID revision, String contentHash, long stateRevision, long worldSeconds, SupportedLocale locale,
        long localeRevision, long glossaryRevision, UUID player, List<Event> events, boolean romance) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Freeze the events. */
    CommittedOperation {
        events = List.copyOf(events);
    }

    /** One stored public event. */
    record Event(long sequence, String type, int version, JsonNode payload) {
        /** @return the identity a narration cites */
        String id() {
            return "event." + sequence;
        }
    }

    /**
     * What a read found.
     *
     * @param operation the operation, or null
     * @param code the fixed reason it cannot be told, exactly when there is no operation: {@code stale-scope},
     *        {@code context-unavailable}, {@code no-public-events} or {@code too-many-events}
     */
    record Reading(CommittedOperation operation, String code) {
    }

    /**
     * Read the operation of a request.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param request committed operation references
     * @return the operation or why it cannot be told
     */
    static Reading read(JdbcTemplate jdbc, NarrationPort.Request request) {
        UUID campaign = request.campaignId();
        var heads = jdbc.query("select c.recovery_generation, r.content_hash, c.content_revision_id, c.state_revision, "
                        + "c.world_time_seconds from campaign c join content_revision r "
                        + "on r.id = c.content_revision_id and r.adventure_id = c.adventure_id "
                        + "where c.id = ? and c.adventure_id = ?",
                (row, index) -> new Head(row.getLong(1), row.getString(2), row.getObject(3, UUID.class), row.getLong(4),
                        row.getLong(5)), campaign, request.adventureId());
        if (heads.isEmpty() || heads.getFirst().generation() != request.campaignGeneration()) {
            return new Reading(null, "stale-scope");
        }
        Head head = heads.getFirst();
        var committed = jdbc.query("select committed_revision from operation_journal where id = ? and campaign_id = ?",
                (row, index) -> row.getObject(1, Long.class), request.operationId(), campaign);
        if (committed.isEmpty() || committed.getFirst() == null || committed.getFirst() != request.committedRevision()) {
            return new Reading(null, "stale-scope");
        }
        var settings = jdbc.query("select narrative_locale, locale_revision, glossary_revision "
                        + "from presentation_campaign_settings where campaign_id = ?",
                (row, index) -> new Object[] {row.getString(1), row.getLong(2), row.getLong(3)}, campaign);
        var players = jdbc.query("select cc.actor_id from campaign_creation cc where cc.campaign_id = ?",
                (row, index) -> row.getObject(1, UUID.class), campaign);
        if (settings.isEmpty() || players.isEmpty()) {
            return new Reading(null, "context-unavailable");
        }
        var events = jdbc.query("select sequence, event_type, event_version, payload::text from campaign_event "
                        + "where campaign_id = ? and operation_id = ? and visibility = 'PUBLIC' order by sequence limit ?",
                (row, index) -> new Event(row.getLong(1), row.getString(2), row.getInt(3), JSON.readTree(row.getString(4))),
                campaign, request.operationId(), NarrationContext.MAX_EVENTS + 1);
        if (events.isEmpty()) {
            return new Reading(null, "no-public-events");
        }
        if (events.size() > NarrationContext.MAX_EVENTS) {
            return new Reading(null, "too-many-events");
        }
        boolean romance = Romances.settings(jdbc, campaign).on()
                || events.stream().anyMatch(event -> event.type().equals(Romances.ANSWERED) || event.type().equals(Romances.ENDED));
        return new Reading(new CommittedOperation(head.revision(), head.contentHash(), head.stateRevision(), head.worldSeconds(),
                SupportedLocale.fromTag((String) settings.getFirst()[0]), (long) settings.getFirst()[1],
                (long) settings.getFirst()[2], players.getFirst(), events, romance), null);
    }

    /** @return the player and everybody the events name, the player first */
    Set<UUID> people() {
        var people = new LinkedHashSet<UUID>();
        people.add(player);
        events.forEach(event -> people.addAll(EventStatements.referencedActors(event.payload())));
        return people;
    }

    /**
     * State the events.
     *
     * @param events events of this operation
     * @param names what the audience calls the people they name
     * @return one fact for each event, or null when one of them cannot be stated faithfully
     */
    List<PublicFact> statements(List<Event> events, Map<UUID, String> names) {
        var facts = new ArrayList<PublicFact>();
        for (Event event : events) {
            var text = EventStatements.state(locale, event.type(), event.version(), event.payload(), names);
            if (text.isEmpty()) {
                return null;
            }
            facts.add(new PublicFact(event.id(), text.get()));
        }
        return List.copyOf(facts);
    }

    /** @return what the player's character says in the operation, or an empty text */
    String said() {
        var said = new ArrayList<String>();
        for (Event event : events) {
            if (event.type().equals("SPEECH_DELIVERED")
                    && player.toString().equals(event.payload().path("speakerActorId").asString())) {
                said.add(event.payload().path("text").asString());
            }
        }
        return String.join(" ", said);
    }

    /**
     * Bind one task to the operation.
     *
     * @param request the request that names it
     * @param task identity of the task, unique for each live call
     * @param policy hash of the audience policy the context was built under
     * @return the binding, under a policy of its own when a romance may be told ({@link Romances#policy})
     */
    TaskBinding binding(NarrationPort.Request request, UUID task, String policy) {
        return new TaskBinding(task, request.adventureId(), request.campaignId(), request.campaignGeneration(),
                request.committedRevision(), locale, localeRevision, glossaryRevision, contentHash,
                Romances.policy(policy, romance));
    }

    /** The campaign as the snapshot sees it. */
    private record Head(long generation, String contentHash, UUID revision, long stateRevision, long worldSeconds) {
    }
}
