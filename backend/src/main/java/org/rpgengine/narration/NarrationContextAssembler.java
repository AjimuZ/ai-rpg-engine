package org.rpgengine.narration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import org.rpgengine.inference.contract.DisclosureGuard;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the public narration context of one committed operation from stored canonical data
 * (P08.5), in one read-only repeatable-read snapshot, so every part describes the same commit.
 * Since P22.2 it also states the scene around the player as background facts ({@link SceneCard}), and since P22.3 up to four
 * earlier things that the player's words or the people involved call back ({@link Recall}).
 *
 * <p>Audience rule (ADR 0007, docs/06 section 7): the context is assembled only from
 * <ul>
 *   <li>the operation's {@code PUBLIC} events, in sequence order, stated deterministically by
 *       {@link EventStatements} (never raw payloads; {@code INTERNAL} events such as effects on
 *       other actors' resources are never read);</li>
 *   <li>what the player calls the actors those public events reference, which it perceived when
 *       the action was validated: the name, or a public label until the name is learned
 *       ({@link KnownNames});</li>
 *   <li>the scene the player's character has around it ({@link SceneReader}): the place, the world
 *       time, the people it perceives, its open promises with them, its quests under way and its
 *       conditions, with public text of the pinned pack only ({@link SceneTexts});</li>
 *   <li>memories of the player's character ({@link RecallReader}): earlier scenes already shown to the player, its own promises,
 *       statements it holds or everybody knows, and where it last saw somebody;</li>
 *   <li>the campaign's presentation settings (locale, locale and glossary revisions), its pinned
 *       content hash and recovery generation.</li>
 * </ul>
 * Hidden canon, planning artifacts, receipts of other actors, goals and authored facts are never
 * read. The disclosure guard is therefore empty: a phrase the narrator never received cannot leak.
 *
 * <p>The scene is the campaign's current state, so it is told only while the narrated operation is
 * the latest commit. When the player has already acted again, the narration of the earlier action
 * has its events and the addressed characters, and no scene, because the scene of that moment is
 * no longer stored. Memories follow the same rule, because promises and beliefs are current state too. They are also extra: a
 * search that fails or takes too long leaves them out, and the narration goes on.
 *
 * <p>Who may speak (ADR 0073): the characters the player addressed, then everybody the player's
 * character perceives, up to {@value NarrationContext#MAX_SPEAKERS}. The player never does, and neither does somebody who dies or
 * goes away in the narrated commit.
 *
 * <p>The narration stops at a generic free-action decision: local actions resolve to "no pending
 * decision" (P07.4), so the next step is any registered intention and no action suggestion can
 * be offered. A context that cannot be built faithfully is reported as unnarratable with a fixed
 * code; the caller then presents the deterministic receipt.
 */
@Component
public class NarrationContextAssembler {
    /**
     * Version label of the public narration audience policy. Its hash is the session-scope policy
     * component (P08.3), so changing the assembly rules renews every narrator session.
     */
    static final String POLICY = "rpgengine.narration.public-policy.v10";
    /** Stable decision reference of the free-action decision. */
    static final String DECISION = "decision.next";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String POLICY_HASH = sha256(POLICY);
    private static final System.Logger LOG = System.getLogger(NarrationContextAssembler.class.getName());
    /** Longest one statement of the memory search may take. */
    private static final int MEMORY_STATEMENT_MILLIS = 1_000;

    private final JdbcTemplate jdbc;
    private final SceneTexts texts;
    private final SceneReader scenes;
    private final RecallReader memories;
    private final TransactionTemplate reader;

    /**
     * @param jdbc JDBC access joined to the read snapshot
     * @param texts public texts of pinned revisions
     * @param manager shared transaction manager
     */
    NarrationContextAssembler(JdbcTemplate jdbc, SceneTexts texts, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.texts = Objects.requireNonNull(texts, "texts");
        scenes = new SceneReader(jdbc);
        memories = new RecallReader(jdbc);
        reader = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reader.setReadOnly(true);
        reader.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reader.setTimeout(10);
    }

    /**
     * Assemble the narration context for one job attempt.
     *
     * @param request committed operation references
     * @return the context, or the fixed reason it cannot be narrated
     * @throws IllegalStateException if called inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures (a transient failure)
     */
    public Assembly assemble(NarrationPort.Request request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("narration context requires an independent snapshot");
        }
        // Texts load before the snapshot, because compiling a pack must not hold it open; the snapshot checks the revision.
        var revisions = jdbc.query("select content_revision_id from campaign where id = ? and adventure_id = ?",
                (row, index) -> row.getObject(1, UUID.class), request.campaignId(), request.adventureId());
        UUID revision = revisions.isEmpty() ? null : revisions.getFirst();
        SceneTexts.Content content = revision == null ? null : texts.load(request.adventureId(), revision).orElse(null);
        return reader.execute(status -> read(request, revision, content));
    }

    /** Read every part inside the snapshot; see the class description for what may be read. */
    private Assembly read(NarrationPort.Request request, UUID loaded, SceneTexts.Content content) {
        UUID campaign = request.campaignId();
        var heads = jdbc.query("select c.recovery_generation, r.content_hash, c.content_revision_id, c.state_revision, "
                        + "c.world_time_seconds from campaign c join content_revision r "
                        + "on r.id = c.content_revision_id and r.adventure_id = c.adventure_id "
                        + "where c.id = ? and c.adventure_id = ?",
                (row, index) -> new Head(row.getLong(1), row.getString(2), row.getObject(3, UUID.class), row.getLong(4),
                        row.getLong(5)), campaign, request.adventureId());
        if (heads.isEmpty() || heads.getFirst().generation() != request.campaignGeneration()) {
            return new Assembly.Unnarratable("stale-scope");
        }
        Head head = heads.getFirst();
        var committed = jdbc.query("select committed_revision from operation_journal where id = ? and campaign_id = ?",
                (row, index) -> row.getObject(1, Long.class), request.operationId(), campaign);
        if (committed.isEmpty() || committed.getFirst() == null || committed.getFirst() != request.committedRevision()) {
            return new Assembly.Unnarratable("stale-scope");
        }
        var settings = jdbc.query("select narrative_locale, locale_revision, glossary_revision "
                        + "from presentation_campaign_settings where campaign_id = ?",
                (row, index) -> new Object[] {row.getString(1), row.getLong(2), row.getLong(3)}, campaign);
        var players = jdbc.query("select cc.actor_id from campaign_creation cc where cc.campaign_id = ?",
                (row, index) -> row.getObject(1, UUID.class), campaign);
        if (settings.isEmpty() || players.isEmpty()) {
            return new Assembly.Unnarratable("context-unavailable");
        }
        SupportedLocale locale = SupportedLocale.fromTag((String) settings.getFirst()[0]);
        UUID player = players.getFirst();
        var events = jdbc.query("select sequence, event_type, event_version, payload::text from campaign_event "
                        + "where campaign_id = ? and operation_id = ? and visibility = 'PUBLIC' order by sequence limit ?",
                (row, index) -> new StoredEvent(row.getLong(1), row.getString(2), row.getInt(3),
                        JSON.readTree(row.getString(4))), campaign, request.operationId(), NarrationContext.MAX_EVENTS + 1);
        if (events.isEmpty()) {
            return new Assembly.Unnarratable("no-public-events");
        }
        if (events.size() > NarrationContext.MAX_EVENTS) {
            return new Assembly.Unnarratable("too-many-events");
        }
        var referenced = new LinkedHashSet<UUID>();
        referenced.add(player);
        events.forEach(event -> referenced.addAll(EventStatements.referencedActors(event.payload())));
        Map<UUID, String> names = KnownNames.of(jdbc, campaign, player, referenced);
        if (!names.containsKey(player)) {
            return new Assembly.Unnarratable("context-unavailable");
        }
        // Whoever dies or goes away in this very commit no longer answers (P22.6-A).
        var gone = new LinkedHashSet<UUID>();
        for (StoredEvent event : events) {
            String after = event.payload().path("after").asString("");
            if (event.type().equals("LIFE_CHANGED") && (after.equals("dead") || after.equals("away"))) {
                gone.addAll(EventStatements.referencedActors(event.payload()));
            }
        }
        var facts = new ArrayList<PublicFact>();
        var speakers = new ArrayList<KnownActor>();
        var said = new StringJoiner(" ");
        for (StoredEvent event : events) {
            var text = EventStatements.state(locale, event.type(), event.version(), event.payload(), names);
            if (text.isEmpty()) {
                return new Assembly.Unnarratable("unsupported-event");
            }
            facts.add(new PublicFact("event." + event.sequence(), text.get()));
            if (event.type().equals("SPEECH_DELIVERED")) {
                // The addressed character may answer in character; the player never speaks here.
                UUID recipient = UUID.fromString(event.payload().path("recipientActorId").asString());
                if (!recipient.equals(player) && !gone.contains(recipient)
                        && speakers.stream().noneMatch(s -> s.actorId().equals(recipient))) {
                    speakers.add(new KnownActor(recipient, names.get(recipient)));
                }
                if (player.toString().equals(event.payload().path("speakerActorId").asString())) {
                    said.add(event.payload().path("text").asString());
                }
            }
        }
        var background = new ArrayList<PublicFact>();
        if (head.stateRevision() == request.committedRevision()) {
            var moment = new SceneReader.Moment(campaign, player, names.get(player), head.stateRevision(),
                    head.worldSeconds(), locale);
            SceneTexts.Content pinned = head.revision().equals(loaded) ? content : null;
            var scene = scenes.read(moment, pinned, referenced);
            background.addAll(SceneCard.facts(scene));
            background.addAll(remembered(moment, said.toString(), referenced, scene, pinned));
            for (SceneCard.Person person : scene.people()) {
                if (speakers.size() < NarrationContext.MAX_SPEAKERS
                        && speakers.stream().noneMatch(s -> s.actorId().equals(person.actorId()))) {
                    speakers.add(new KnownActor(person.actorId(), person.name()));
                }
            }
        }
        boolean it = locale == SupportedLocale.IT;
        var binding = new TaskBinding(taskId(request), request.adventureId(), campaign, request.campaignGeneration(),
                request.committedRevision(), locale, (long) settings.getFirst()[1], (long) settings.getFirst()[2],
                head.contentHash(), POLICY_HASH);
        var context = new NarrationContext(binding, request.operationId(), player, facts, background, speakers, List.of(),
                new NarrationContext.PendingDecision(DECISION, it ? "Cosa fai adesso?" : "What do you do next?", List.of()),
                List.of(), List.of(), DisclosureGuard.none());
        return new Assembly.Ready(context);
    }

    /**
     * Search the memories behind a savepoint and with a limit on every statement. The search grows with the campaign and only adds
     * to the narration, so its failure must not take the events and the scene with it.
     */
    private List<PublicFact> remembered(SceneReader.Moment moment, String said, Set<UUID> involved, SceneCard.Scene scene,
            SceneTexts.Content content) {
        jdbc.execute("savepoint memories");
        try {
            jdbc.execute("set local statement_timeout = " + MEMORY_STATEMENT_MILLIS);
            return memories.read(moment, said, involved, scene, content);
        } catch (DataAccessException unavailable) {
            LOG.log(System.Logger.Level.WARNING, "narration without memories, their search failed: "
                    + unavailable.getClass().getName());
            return List.of();
        } finally {
            // Nothing was written; going back also ends the statement limit and leaves a failed transaction usable.
            jdbc.execute("rollback to savepoint memories");
        }
    }

    /**
     * Contract task identity of one job attempt: stable for that attempt, distinct across attempts
     * and rounds, so the binding's task identity is unique per live call (docs/21 section 14).
     */
    static UUID taskId(NarrationPort.Request request) {
        return UUID.nameUUIDFromBytes(("narration:" + request.jobId() + ":" + request.attempt())
                .getBytes(StandardCharsets.UTF_8));
    }

    /** @return lowercase SHA-256 hex of UTF-8 text */
    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", impossible);
        }
    }

    /** The campaign as the snapshot sees it. */
    private record Head(long generation, String contentHash, UUID revision, long stateRevision, long worldSeconds) {
    }

    /** One stored public event. */
    private record StoredEvent(long sequence, String type, int version, JsonNode payload) {
    }

    /** Result of {@link #assemble}. */
    public sealed interface Assembly permits Assembly.Ready, Assembly.Unnarratable {
        /**
         * A faithful public context.
         *
         * @param context narration context bound to the attempt
         */
        record Ready(NarrationContext context) implements Assembly {
        }

        /**
         * The operation cannot be narrated faithfully; the receipt is its presentation.
         *
         * @param code fixed reason: {@code stale-scope}, {@code context-unavailable},
         *        {@code no-public-events}, {@code too-many-events} or {@code unsupported-event}
         */
        record Unnarratable(String code) implements Assembly {
        }
    }
}
