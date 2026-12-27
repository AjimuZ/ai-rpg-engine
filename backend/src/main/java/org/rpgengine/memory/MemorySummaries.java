package org.rpgengine.memory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import org.rpgengine.inference.contract.ChapterContext;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.world.Romances;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Source-linked continuity summaries, their bounded background jobs, freshness and explicit
 * invalidation (P09.3, docs/08 section 8, docs/21 section 10, ADR 0005).
 *
 * <p><b>What a summary is.</b> A derived, lossy retrieval aid for exactly one audience
 * ({@code public} or {@code privileged}; character audiences have no history yet). It records the
 * exact set of event sequences it covers, every knowledge record supplied to it with that record's
 * row version, the entities it names, the revision, generation, locale and glossary revisions it was
 * assembled under, and the digest of its context. It never becomes canonical state and never
 * replaces structured current state during context assembly.
 *
 * <p><b>Freshness</b> ({@link #freshness}, {@link #usableWithin}) is computed, never stored:
 * <ul>
 *   <li>{@code STALE} when the campaign's recovery generation changed (restore), the campaign is behind the summary's
 *       source revision or event high-water mark (rolled back without a generation change, P09.5), or a later
 *       {@code memory_invalidation} names one of its events, sources or entities, or the whole campaign: what it tells is no
 *       longer what happened. A stale summary is never assembled into a context.</li>
 *   <li>{@code BEHIND} when it is otherwise valid but newer public events exist; its coverage stays
 *       precise and the assembler adds the recent events beside it.</li>
 *   <li>{@code CURRENT} otherwise.</li>
 * </ul>
 * <b>Play that goes on makes no summary stale</b> (P22.13-B, ADR 0105): a summary tells what happened, and a promise kept later does not
 * change that it was made. Records it was given that changed since ({@link Freshness#moved}) only silence its notes about them. A summary
 * written before the story changed its language stays usable too, labelled with its own language, as earlier narration is.
 *
 * <p><b>Jobs</b> are bounded: one unfinished job per campaign and audience (database index), at
 * most {@link MemorySettings#maxPending()} unfinished jobs installation-wide (checked under an
 * advisory lock), at most 32 events per job, {@link MemorySettings#maxAttempts()} fenced attempts,
 * and a finite claim window. <b>Pressure</b> decides when one is due (P22.13-B, {@link #due}): when
 * {@link MemorySettings#pressure()} events are told by no summary, while a renewed session still has room for them, or from half
 * of that on when a scene ends. A stretch between two summaries, left by a correction, is due at once. At most
 * {@value #MAX_PER_TURN} jobs start between two events of a campaign and
 * {@link MemorySettings#dailyAttempts()} attempts in 24 hours. After a failed job the audience rests for an hour. A stretch whose text
 * failed {@value #FAILURES} times is left out for good, and one the runtime failed on as often is left out for a day.
 * A failed job never invalidates a committed action and never blocks a command;
 * context assembly then uses the recent-event window and the operational checkpoint.
 *
 * <p><b>Chapters and books</b> (P22.13-C, ADR 0106) are kept in the same way ({@link Kind}), for the public audience only. A chapter
 * retells consecutive summaries and a book consecutive chapters ({@link Chapters}). Its events, sources and entities are those of its
 * parts together, so a correction that makes a part stale makes the chapter and the book stale that tell it, and no other. They share the
 * jobs and ceilings of the summaries, and are asked for only when no summary is due.
 *
 * <p><b>The player decides</b> (P22.13-D, ADR 0107): texts are asked for and written only in a campaign whose story memory is turned on
 * ({@link StoryMemory}), and in none when {@link MemorySettings#summariesEnabled()} is false. What is written already is used either way.
 *
 * <p><b>Ordering.</b> Recording a summary and writing an invalidation take the same per-campaign
 * advisory transaction lock, so invalidation sequences become visible in order per campaign and a
 * summary's invalidation high-water mark never skips a concurrent invalidation.
 */
@Service
public class MemorySummaries {
    /** Most events one summary job covers; equal to the contract bound. */
    public static final int MAX_RANGE = 32;
    /** Most invalidation references per call. */
    public static final int MAX_INVALIDATION_REFS = 64;
    /** Most jobs of one audience that start between two events of a campaign. */
    static final int MAX_PER_TURN = 2;
    /** Failed jobs after which a stretch of events is left out of the summaries. */
    static final int FAILURES = 2;
    /** How long an audience rests after a failed job. */
    static final Duration REST = Duration.ofHours(1);
    /** The time {@link MemorySettings#dailyAttempts()} counts over. */
    static final Duration DAY = Duration.ofDays(1);
    /** Events that end a scene whoever they are about; the player's character walking to another place does too. */
    private static final Set<String> SCENE_ENDS = Set.of("ENCOUNTER_SETTLED", "QUEST_COMPLETED", "QUEST_FAILED", "ENDING_REACHED");
    /** Events that end a chapter. */
    private static final String[] CHAPTER_ENDS = {"QUEST_COMPLETED", "QUEST_FAILED", "ENDING_REACHED"};
    /**
     * Condition on a summary {@code m} joined with its campaign {@code c}: it is not stale. It says in one query for all summaries what
     * {@link #evaluate} explains for one, and the two must agree.
     */
    private static final String NOT_STALE = "m.campaign_generation = c.recovery_generation and m.source_revision <= c.state_revision and "
            + "m.event_high_water <= c.event_sequence and not exists(select 1 from memory_invalidation i where i.campaign_id = "
            + "m.campaign_id and i.sequence > m.invalidation_high_water and (cardinality(i.refs) = 0 or i.refs && (array(select 'event:' "
            + "|| e from unnest(m.covered_events) e) || array(select s ->> 'ref' from jsonb_array_elements(m.sources) s) || array(select "
            + "x #>> '{}' from jsonb_array_elements(m.entity_refs) x))))";
    /**
     * Condition on a summary {@code m}: everything it tells may be told now. While the player has romance turned off, a text written from
     * an event of one is neither told nor retold, and it needs no other in its place: it is there again when they turn it on (ADR 0108).
     */
    private static final String MAY_BE_TOLD = "not exists(select 1 from campaign_event e where e.campaign_id = m.campaign_id and "
            + "e.sequence = any(m.covered_events) and not " + Romances.MAY_BE_TOLD + ")";
    /**
     * The stretches of a campaign that need no text of a kind now, as {@code told(low, high)}: those a usable one tells and those that
     * failed too often. A refused text counts for good. A runtime that failed counts for {@link #DAY}: the stretch may be what it fails
     * on, so later ones go first, but it may as well be the runtime. A job that nothing answered, that never ended or whose sources moved
     * says nothing about its stretch. Arguments: {@link #told}.
     */
    private static final String TOLD = "with told as (select m.covered_from as low, m.covered_to as high from memory_summary m join "
            + "campaign c on c.id = m.campaign_id where m.campaign_id = ? and m.audience = ? and m.kind = ? and " + NOT_STALE
            + " union all select j.range_from, max(j.range_to) from memory_summary_job j join campaign c on c.id = j.campaign_id and "
            + "c.recovery_generation = j.campaign_generation where j.campaign_id = ? and j.audience = ? and j.kind = ? and j.status = "
            + "'FAILED' and j.failure_code not in ('RUNTIME_UNAVAILABLE', 'LEASE_EXPIRED', 'EXPIRED', 'STALE_SOURCE', "
            + "'GENERATION_RETIRED') and (j.failure_code <> 'RUNTIME_FAILED' or j.updated_at > ?) group by j.range_from having count(*) "
            + ">= ?) ";
    /**
     * Cancels the jobs {@code j} that wait in a campaign whose story memory is off. One whose last attempt nothing answered keeps saying
     * so, because {@link #attempts(UUID)} does not count that attempt. Argument: the time.
     */
    private static final String TURNED_OFF = "update memory_summary_job j set status = 'CANCELLED', failure_code = case when "
            + "j.failure_code = 'RUNTIME_UNAVAILABLE' then j.failure_code else 'TURNED_OFF' end, updated_at = ?, row_version = "
            + "j.row_version + 1 where j.status = 'QUEUED' and not exists(select 1 from campaign_story_memory s where s.campaign_id = "
            + "j.campaign_id and s.enabled)";
    /** The columns of a {@link Told}, of a summary {@code m}. */
    private static final String TEXT = "m.id, m.kind, m.covered_from, m.covered_to, m.locale, m.source_revision, m.body::text";
    private static final Set<String> AUDIENCES = Set.of("public", "privileged");
    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern REASON = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final MemorySettings settings;
    private final Clock clock;

    /** Spring constructor: {@code engine.memory.*} and the system UTC clock. */
    @Autowired
    public MemorySummaries(JdbcTemplate jdbc, PlatformTransactionManager manager, Environment environment) {
        this(jdbc, manager, MemorySettings.from(environment), Clock.systemUTC());
    }

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param settings validated memory settings
     * @param clock lease, window and backoff time source
     */
    public MemorySummaries(JdbcTemplate jdbc, PlatformTransactionManager manager, MemorySettings settings, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        this.transactions.setTimeout(15);
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** @return the validated settings */
    public MemorySettings settings() {
        return settings;
    }

    /**
     * Request a continuity summary of the oldest public events no summary of the audience tells, when one is due and no ceiling is
     * reached. When none is due, a chapter or a book of the public audience may be. Never waits for inference and never writes canonical
     * state.
     *
     * @param campaign campaign identity
     * @param audience {@link Audience#PUBLIC} or {@link Audience#PRIVILEGED}
     * @return what happened, with the new job when one was requested; see {@link Request.Outcome}
     * @throws IllegalArgumentException for a character audience or an unknown campaign
     */
    public Request request(UUID campaign, Audience audience) {
        Objects.requireNonNull(campaign, "campaign");
        String wire = audienceWire(audience);
        if (!settings.summariesEnabled()) {
            return new Request(Request.Outcome.DISABLED, Kind.CONTINUITY, null, 0, 0);
        }
        Instant now = clock.instant();
        return Objects.requireNonNull(transactions.execute(status -> {
            // One installation-wide lock makes the pending-count bound exact.
            lockJobs();
            var rows = jdbc.query("select c.adventure_id, c.recovery_generation, (select actor_id from campaign_creation "
                    + "where campaign_id = c.id), exists(select 1 from campaign_story_memory s where s.campaign_id = c.id and s.enabled) "
                    + "from campaign c where c.id = ?", (row, index) -> new Object[] {row.getObject(1, UUID.class), row.getLong(2),
                            row.getObject(3, UUID.class), row.getBoolean(4)}, campaign);
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("unknown campaign");
            }
            if (!(boolean) rows.getFirst()[3]) {
                return new Request(Request.Outcome.DISABLED, Kind.CONTINUITY, null, 0, 0);
            }
            UUID adventure = (UUID) rows.getFirst()[0];
            long generation = (long) rows.getFirst()[1];
            UUID player = (UUID) rows.getFirst()[2];
            var pending = jdbc.query("select kind, id, range_from, range_to from memory_summary_job where campaign_id = ? "
                    + "and audience = ? and status in ('QUEUED', 'RUNNING')", (row, index) -> new Request(Request.Outcome.PENDING,
                            Kind.valueOf(row.getString(1)), row.getObject(2, UUID.class), row.getLong(3), row.getLong(4)),
                    campaign, wire);
            if (!pending.isEmpty()) {
                return pending.getFirst();
            }
            Gap gap = gap(campaign, wire, now);
            // One event more than a summary may tell shows whether the last command goes on beyond it.
            var untold = jdbc.query("select e.sequence, e.operation_id, e.event_type, e.payload ->> 'actorId' from campaign_event e "
                    + "where e.campaign_id = ? and e.visibility = 'PUBLIC' and " + Romances.MAY_BE_TOLD + " and e.sequence > ? and "
                    + "e.sequence < ? order by e.sequence limit ?",
                    (row, index) -> new Untold(row.getLong(1), row.getObject(2, UUID.class), endsScene(row.getString(3),
                            row.getString(4), player)), campaign, gap.after(), gap.before(), MAX_RANGE + 1);
            int due = untold.isEmpty() ? 0 : due(untold, gap.closed(), settings.pressure());
            Kind kind = Kind.CONTINUITY;
            long from = untold.isEmpty() ? 0 : untold.getFirst().sequence();
            long to = untold.isEmpty() ? 0 : untold.get(due == 0 ? untold.size() - 1 : due - 1).sequence();
            if (due == 0) {
                // A stretch between two summaries is always due, so every part a chapter could have is told by now.
                List<Chapters.Part> parts = List.of();
                for (Kind longer : wire.equals("public") ? List.of(Kind.CHAPTER, Kind.BOOK) : List.<Kind>of()) {
                    if (parts.isEmpty()) {
                        kind = longer;
                        parts = retold(campaign, wire, longer, now);
                    }
                }
                if (parts.isEmpty()) {
                    return new Request(untold.isEmpty() ? Request.Outcome.UP_TO_DATE : Request.Outcome.NOT_DUE, Kind.CONTINUITY, null,
                            from, to);
                }
                from = parts.getFirst().from();
                to = parts.getLast().to();
            }
            // A job that expired was cut off, as when the game was closed, and a chapter can lose a part to a correction before it is
            // written: neither is a reason to wait.
            boolean resting = jdbc.query("select status = 'FAILED' and failure_code not in ('EXPIRED', 'LEASE_EXPIRED') and (kind = "
                    + "'CONTINUITY' or failure_code <> 'STALE_SOURCE') and updated_at > ? from memory_summary_job where campaign_id = ? "
                    + "and campaign_generation = ? and audience = ? order by created_at desc, id limit 1", (row, index) ->
                            row.getBoolean(1), Timestamp.from(now.minus(REST)), campaign, generation, wire).stream()
                    .anyMatch(rests -> rests);
            if (resting) {
                return new Request(Request.Outcome.RESTING, kind, null, from, to);
            }
            Integer started = jdbc.queryForObject("select count(*) from memory_summary_job where campaign_id = ? and campaign_generation "
                    + "= ? and audience = ? and attempt_count > 0 and created_at > (select created_at from campaign_event where "
                    + "campaign_id = ? order by sequence desc limit 1)", Integer.class, campaign, generation, wire, campaign);
            if (started != null && started >= MAX_PER_TURN) {
                return new Request(Request.Outcome.TURN_LIMIT, kind, null, from, to);
            }
            int left = settings.dailyAttempts() - attempts(campaign, now, true);
            if (left <= 0) {
                return new Request(Request.Outcome.DAILY_LIMIT, kind, null, from, to);
            }
            Integer unfinished = jdbc.queryForObject("select count(*) from memory_summary_job where status in "
                    + "('QUEUED', 'RUNNING')", Integer.class);
            if (unfinished != null && unfinished >= settings.maxPending()) {
                return new Request(Request.Outcome.THROTTLED, kind, null, from, to);
            }
            UUID id = UUID.randomUUID();
            jdbc.update("insert into memory_summary_job (id, adventure_id, campaign_id, campaign_generation, audience, kind, "
                    + "range_from, range_to, status, max_attempts, due_at, expires_at, created_at, updated_at) values "
                    + "(?, ?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, ?)", id, adventure, campaign, generation, wire, kind.name(), from,
                    to, Math.min(settings.maxAttempts(), left), Timestamp.from(now), Timestamp.from(now.plus(settings.timeToLive())),
                    Timestamp.from(now), Timestamp.from(now));
            return new Request(Request.Outcome.REQUESTED, kind, id, from, to);
        }));
    }

    /**
     * How many of the oldest untold events the next summary tells. A command is told whole, unless it goes on beyond what a summary may
     * tell and fewer events than half of the pressure come before it: a summary of those alone would be worth little.
     *
     * @param untold the oldest events no summary tells, in order, at least one and at most {@link #MAX_RANGE} + 1
     * @param closed whether a later stretch is already told, so that no event can join these
     * @param pressure number of untold events that need a summary, 1 to {@link #MAX_RANGE}
     * @return up to the end of the last scene when that is at least half of {@code pressure}; otherwise, under pressure, up to the last
     *         command that fits; a closed stretch that fits is told whole; 0 when nothing is due yet
     */
    static int due(List<Untold> untold, boolean closed, int pressure) {
        if (closed && untold.size() <= MAX_RANGE) {
            return untold.size();
        }
        int most = Math.min(untold.size(), MAX_RANGE);
        int least = (pressure + 1) / 2;
        int commands = 0;
        int scenes = 0;
        boolean ends = false;
        for (int taken = 1; taken <= most; taken++) {
            Untold last = untold.get(taken - 1);
            ends |= last.scene();
            if (taken < untold.size() && last.operation() != null && last.operation().equals(untold.get(taken).operation())) {
                continue;
            }
            commands = taken;
            if (ends) {
                scenes = taken;
                ends = false;
            }
        }
        if (scenes >= least) {
            return scenes;
        }
        if (most < pressure) {
            return 0;
        }
        return commands >= least ? commands : most;
    }

    /** @return whether an event ends a scene; {@code actor} is whom it is about, {@code player} the player's character */
    private static boolean endsScene(String type, String actor, UUID player) {
        return SCENE_ENDS.contains(type) || "ACTOR_MOVED".equals(type) && player != null && player.toString().equals(actor);
    }

    /** @return the first stretch of a campaign that no summary of the audience tells; open at its end when nothing later is told */
    private Gap gap(UUID campaign, String audience, Instant now) {
        return jdbc.query(TOLD + "select reached, low from (select low, coalesce(max(high) over (order by low, high rows between "
                + "unbounded preceding and 1 preceding), 0) as reached from told) edges where low > reached + 1 and exists(select 1 "
                + "from campaign_event e where e.campaign_id = ? and e.visibility = 'PUBLIC' and " + Romances.MAY_BE_TOLD
                + " and e.sequence > reached and e.sequence < low) order by low limit 1", (row, index) -> new Gap(row.getLong(1),
                        row.getLong(2)),
                told(campaign, audience, Kind.CONTINUITY, now, campaign)).stream().findFirst().orElseGet(() -> new Gap(
                        Objects.requireNonNull(jdbc.queryForObject(TOLD + "select coalesce(max(high), 0) from told", Long.class,
                                told(campaign, audience, Kind.CONTINUITY, now))), Long.MAX_VALUE));
    }

    /** @return the arguments of {@link #TOLD}, then those of the query that goes on after it */
    private static Object[] told(UUID campaign, String audience, Kind kind, Instant now, Object... more) {
        var arguments = new ArrayList<Object>(List.of(campaign, audience, kind.name(), campaign, audience, kind.name(),
                Timestamp.from(now.minus(DAY)), FAILURES));
        arguments.addAll(List.of(more));
        return arguments.toArray();
    }

    /** @return the parts the next chapter or book of a campaign retells, in order; empty when none is due */
    private List<Chapters.Part> retold(UUID campaign, String audience, Kind kind, Instant now) {
        var parts = jdbc.query("select m.id, m.covered_from, m.covered_to, exists(select 1 from campaign_event e where e.campaign_id = "
                + "m.campaign_id and e.visibility = 'PUBLIC' and e.sequence between m.covered_from and m.covered_to and e.event_type = "
                + "any(cast(? as text[]))) from memory_summary m join campaign c on c.id = m.campaign_id where m.campaign_id = ? and "
                + "m.audience = ? and m.kind = ? and " + NOT_STALE + " and " + MAY_BE_TOLD + " order by m.covered_from, m.covered_to desc, "
                + "m.created_at desc, m.id",
                (row, index) -> new Chapters.Part(row.getObject(1, UUID.class), row.getLong(2), row.getLong(3),
                        kind == Kind.CHAPTER && row.getBoolean(4)), CHAPTER_ENDS, campaign, audience, kind.part().name());
        var told = jdbc.query(TOLD + "select low, high from told", (row, index) -> new Chapters.Span(row.getLong(1), row.getLong(2)),
                told(campaign, audience, kind, now));
        return Chapters.next(parts, told, kind.least(), kind.most());
    }

    /**
     * Read what a claimed chapter or book retells.
     *
     * @param lease lease of a job that is not about a summary
     * @return its parts in order, or empty when they are no longer what was asked for, because one of them went stale meanwhile
     */
    List<Told> parts(Lease lease) {
        return Objects.requireNonNull(transactions.execute(status -> {
            Instant now = clock.instant();
            var parts = gap(lease.campaignId(), lease.audience(), now).closed() ? List.<Chapters.Part>of()
                    : retold(lease.campaignId(), lease.audience(), lease.kind(), now);
            if (parts.isEmpty() || parts.getFirst().from() != lease.rangeFrom() || parts.getLast().to() != lease.rangeTo()) {
                return List.<Told>of();
            }
            return jdbc.query("select " + TEXT + " from memory_summary m where m.id = any(?) order by m.covered_from", (row, index) ->
                    text(row), (Object) parts.stream().map(Chapters.Part::id).toArray(UUID[]::new));
        }));
    }

    /** Read a row of {@link #TEXT}. */
    private static Told text(ResultSet row) throws SQLException {
        return new Told(row.getObject(1, UUID.class), Kind.valueOf(row.getString(2)), row.getLong(3), row.getLong(4), row.getString(5),
                row.getLong(6), JSON.readTree(row.getString(7)));
    }

    /**
     * @param campaign campaign identity
     * @return attempts the campaign has made in the last 24 hours, of the {@link MemorySettings#dailyAttempts()} it may make
     */
    int attempts(UUID campaign) {
        return attempts(campaign, clock.instant(), false);
    }

    /**
     * @param promised whether an unfinished job counts with all it may still use
     * @return attempts of a campaign in the last 24 hours. Of an attempt only the outcome of a job's last one is known: when nothing
     *         answered that one, it is not counted
     */
    private int attempts(UUID campaign, Instant now, boolean promised) {
        return Objects.requireNonNull(jdbc.queryForObject("select coalesce(sum(case when ? and status in ('QUEUED', 'RUNNING') then "
                + "max_attempts when failure_code = 'RUNTIME_UNAVAILABLE' then attempt_count - 1 else attempt_count end), 0) from "
                + "memory_summary_job where campaign_id = ? and created_at > ?", Integer.class, promised, campaign,
                Timestamp.from(now.minus(DAY))));
    }

    /** Take the lock under which jobs are asked for, until the caller's transaction ends. */
    void lockJobs() {
        jdbc.queryForObject("select 1 from (select pg_advisory_xact_lock(hashtextextended('memory_summary_job', 0))) l", Integer.class);
    }

    /** Cancel what waits in a campaign whose story memory the caller's transaction has turned off, under {@link #lockJobs}. */
    void cancelWaiting(UUID campaign) {
        jdbc.update(TURNED_OFF + " and j.campaign_id = ?", Timestamp.from(clock.instant()), campaign);
    }

    /**
     * Retire what can no longer run: queued jobs past their window fail {@code EXPIRED}, queued jobs
     * of a retired recovery generation are {@code CANCELLED} ({@code GENERATION_RETIRED}), queued
     * jobs whose range ends beyond the campaign's newest event are {@code CANCELLED}
     * ({@code RANGE_UNAVAILABLE}, P09.5: the events were rolled back), queued jobs of a campaign whose story memory is off are
     * {@code CANCELLED} ({@code TURNED_OFF}: a copy of a playthrough, or a job that ran while it was turned off), and a running job whose
     * lease expired is queued again with a fresh fence when attempts and window remain, otherwise failed
     * {@code LEASE_EXPIRED}. Re-running a summary attempt is always safe: it writes only derived
     * rows, idempotently per job. Runs whether or not summaries are enabled, so startup
     * reconciliation leaves no job of a retired history waiting for a later re-enable.
     *
     * @return number of jobs changed
     */
    public int recover() {
        Timestamp now = Timestamp.from(clock.instant());
        return Objects.requireNonNull(transactions.execute(status -> {
            int changed = jdbc.update("update memory_summary_job set status = 'FAILED', failure_code = 'EXPIRED', "
                    + "updated_at = ?, row_version = row_version + 1 where status = 'QUEUED' and expires_at <= ?", now, now);
            changed += jdbc.update("update memory_summary_job j set status = 'CANCELLED', failure_code = "
                    + "'GENERATION_RETIRED', updated_at = ?, row_version = j.row_version + 1 from campaign c where "
                    + "c.id = j.campaign_id and j.status = 'QUEUED' and j.campaign_generation <> c.recovery_generation", now);
            changed += jdbc.update("update memory_summary_job j set status = 'CANCELLED', failure_code = "
                    + "'RANGE_UNAVAILABLE', updated_at = ?, row_version = j.row_version + 1 from campaign c where "
                    + "c.id = j.campaign_id and j.status = 'QUEUED' and j.range_to > c.event_sequence", now);
            changed += jdbc.update(TURNED_OFF, now);
            changed += jdbc.update("update memory_summary_job set status = case when attempt_count < max_attempts and "
                    + "expires_at > ? then 'QUEUED' else 'FAILED' end, failure_code = 'LEASE_EXPIRED', lease_holder = null, "
                    + "lease_expires_at = null, fence = fence + 1, due_at = case when attempt_count < max_attempts and "
                    + "expires_at > ? then ? else due_at end, updated_at = ?, row_version = row_version + 1 "
                    + "where status = 'RUNNING' and lease_expires_at <= ?", now, now, now, now, now);
            return changed;
        }));
    }

    /**
     * Claim the next due job of a current generation, in a campaign whose story memory is on.
     *
     * @param holder worker identity
     * @return the fenced lease, or empty when summaries are off or nothing is due
     */
    public Optional<Lease> claim(UUID holder) {
        Objects.requireNonNull(holder, "holder");
        if (!settings.summariesEnabled()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return transactions.execute(status -> jdbc.query("update memory_summary_job j set status = 'RUNNING', "
                + "attempt_count = attempt_count + 1, fence = fence + 1, lease_holder = ?, lease_expires_at = ?, "
                + "updated_at = ?, row_version = row_version + 1 where id = (select q.id from memory_summary_job q "
                + "join campaign c on c.id = q.campaign_id and c.recovery_generation = q.campaign_generation "
                + "join campaign_story_memory s on s.campaign_id = q.campaign_id and s.enabled "
                + "where q.status = 'QUEUED' and q.due_at <= ? and q.expires_at > ? order by q.due_at, q.id "
                + "limit 1 for update of q skip locked) returning id, adventure_id, campaign_id, campaign_generation, "
                + "audience, kind, range_from, range_to, attempt_count, fence", (row, index) -> new Lease(
                        row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getObject(3, UUID.class),
                        row.getLong(4), row.getString(5), Kind.valueOf(row.getString(6)), row.getLong(7), row.getLong(8), row.getInt(9),
                        row.getLong(10), holder), holder, Timestamp.from(now.plus(settings.lease())), Timestamp.from(now),
                Timestamp.from(now), Timestamp.from(now)).stream().findFirst());
    }

    /**
     * Release a lease after a failed attempt. A retryable failure queues the job again after a
     * linear backoff (30 seconds per attempt) when attempts and window remain; otherwise the job
     * fails for good. The fence steps, so the released worker can never record a result.
     *
     * @param lease the attempt's lease
     * @param code fixed failure code
     * @param retryable whether another attempt may succeed
     * @return true when the job was queued again
     * @throws IllegalStateException when the lease is no longer held
     */
    public boolean fail(Lease lease, String code, boolean retryable) {
        Objects.requireNonNull(lease, "lease");
        if (code == null || !REASON.matcher(code).matches()) {
            throw new IllegalArgumentException("failure code must be a fixed identifier");
        }
        Instant now = clock.instant();
        Instant next = now.plus(Duration.ofSeconds(30L * lease.attempt()));
        return Objects.requireNonNull(transactions.execute(status -> {
            var rows = jdbc.query("select attempt_count < max_attempts and expires_at > ? from memory_summary_job "
                    + "where id = ? and status = 'RUNNING' and lease_holder = ? and fence = ? for update",
                    (row, index) -> row.getBoolean(1), Timestamp.from(next), lease.jobId(), lease.holder(), lease.fence());
            if (rows.isEmpty()) {
                throw new IllegalStateException("summary job lease lost");
            }
            boolean again = retryable && rows.getFirst();
            jdbc.update("update memory_summary_job set status = ?, failure_code = ?, lease_holder = null, "
                    + "lease_expires_at = null, fence = fence + 1, due_at = case when ? then ? else due_at end, "
                    + "updated_at = ?, row_version = row_version + 1 where id = ?", again ? "QUEUED" : "FAILED", code,
                    again, Timestamp.from(next), Timestamp.from(now), lease.jobId());
            return again;
        }));
    }

    /**
     * Store an accepted summary and complete its job, unless its sources changed meanwhile.
     *
     * <p>Under the campaign's memory lock, this rechecks the lease and fence, the recovery generation,
     * the locale and glossary revisions, that no supplied knowledge record changed after the
     * assembled revision, and that no invalidation written after assembly names the summary's
     * events, sources or entities. A failed recheck writes nothing and reports STALE; the caller
     * releases the attempt as retryable so the next attempt reads the new sources.
     *
     * @param lease the attempt's lease
     * @param recording the validated summary and the provenance of its context
     * @return RECORDED with the summary, or STALE with the first changed component
     * @throws IllegalStateException when the lease is no longer held
     */
    public Recorded record(Lease lease, Recording recording) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(recording, "recording");
        Instant now = clock.instant();
        return Objects.requireNonNull(transactions.execute(status -> {
            var changed = changed(lease, recording.provenance(), now);
            if (changed.isPresent()) {
                return new Recorded(null, changed.get());
            }
            var versions = sourceVersions(lease.campaignId(), recording.sourceRefs(), recording.revision());
            for (String ref : recording.sourceRefs()) {
                if (!versions.containsKey(ref)) {
                    return new Recorded(null, "source:" + ref);
                }
            }
            var refs = new ArrayList<String>();
            recording.coveredEvents().forEach(sequence -> refs.add("event:" + sequence));
            refs.addAll(recording.sourceRefs());
            refs.addAll(recording.entityRefs());
            var invalidated = invalidated(lease.campaignId(), recording.invalidationMark(), refs);
            if (invalidated.isPresent()) {
                return new Recorded(null, invalidated.get());
            }
            var sources = new java.util.LinkedHashMap<String, Long>();
            recording.sourceRefs().forEach(ref -> sources.put(ref, versions.get(ref)));
            return new Recorded(store(lease, recording.coveredEvents(), sources, recording.entityRefs(), recording.bodyJson(),
                    recording.provenance(), now), null);
        }));
    }

    /**
     * Store an accepted chapter or book and complete its job, unless a part or the campaign's language changed meanwhile. It takes over
     * the events, sources and entities of its parts, so whatever makes one of them stale later makes it stale too.
     *
     * @param lease the attempt's lease
     * @param retelling the validated text and what it was written from
     * @return RECORDED with the text, or STALE with the first changed component
     * @throws IllegalStateException when the lease is no longer held
     */
    Recorded record(Lease lease, Retelling retelling) {
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(retelling, "retelling");
        Instant now = clock.instant();
        return Objects.requireNonNull(transactions.execute(status -> {
            var changed = changed(lease, retelling.provenance(), now);
            if (changed.isPresent()) {
                return new Recorded(null, changed.get());
            }
            var covered = new TreeSet<>(retelling.milestones());
            var sources = new TreeMap<String, Long>();
            var entities = new TreeSet<String>();
            int parts = jdbc.query("select m.covered_events, m.sources::text, m.entity_refs::text from memory_summary m join campaign c "
                    + "on c.id = m.campaign_id where m.campaign_id = ? and m.id = any(?) and " + NOT_STALE, (row, index) -> {
                        covered.addAll(List.of((Long[]) row.getArray(1).getArray()));
                        JSON.readTree(row.getString(2)).forEach(source -> sources.merge(source.path("ref").asString(),
                                source.path("version").asLong(), Long::max));
                        JSON.readTree(row.getString(3)).forEach(entity -> entities.add(entity.asString()));
                        return index;
                    }, lease.campaignId(), retelling.parts().toArray(new UUID[0])).size();
            if (parts != retelling.parts().size()) {
                return new Recorded(null, "parts");
            }
            // A turning point can lie in a stretch that was left out of the summaries, so no part vouches for it.
            var invalidated = invalidated(lease.campaignId(), retelling.provenance().invalidationMark(), retelling.milestones().stream()
                    .map(sequence -> "event:" + sequence).toList());
            if (invalidated.isPresent()) {
                return new Recorded(null, invalidated.get());
            }
            return new Recorded(store(lease, List.copyOf(covered), sources, entities, retelling.bodyJson(), retelling.provenance(), now),
                    null);
        }));
    }

    /**
     * Take the campaign's memory lock and check that an attempt may still record what it wrote.
     *
     * @return the first of generation, locale and glossary that changed since its context was read
     * @throws IllegalStateException when the lease is no longer held
     */
    private Optional<String> changed(Lease lease, Provenance written, Instant now) {
        lockCampaign(lease.campaignId());
        Integer held = jdbc.queryForObject("select count(*) from memory_summary_job where id = ? and status = "
                + "'RUNNING' and lease_holder = ? and fence = ? and lease_expires_at > ?", Integer.class, lease.jobId(),
                lease.holder(), lease.fence(), Timestamp.from(now));
        if (held == null || held != 1) {
            throw new IllegalStateException("summary job lease lost");
        }
        var tokens = jdbc.query("select c.recovery_generation, coalesce(p.narrative_locale, w.source_locale), "
                + "coalesce(p.locale_revision, 0), coalesce(p.glossary_revision, 0) from campaign c join "
                + "adventure_workspace w on w.id = c.adventure_id left join presentation_campaign_settings p on "
                + "p.campaign_id = c.id where c.id = ?", (row, index) -> new Object[] {row.getLong(1),
                        row.getString(2), row.getLong(3), row.getLong(4)}, lease.campaignId()).getFirst();
        if ((long) tokens[0] != lease.generation() || (long) tokens[0] != written.generation()) {
            return Optional.of("generation");
        }
        if (!tokens[1].equals(written.locale()) || (long) tokens[2] != written.localeRevision()) {
            return Optional.of("locale");
        }
        return (long) tokens[3] == written.glossaryRevision() ? Optional.empty() : Optional.of("glossary");
    }

    /** @return the first invalidation after a mark that names one of some references or the whole campaign */
    private Optional<String> invalidated(UUID campaign, long mark, List<String> refs) {
        return jdbc.queryForList("select reason from memory_invalidation where campaign_id = ? and sequence > ? and (cardinality(refs) = 0 "
                + "or refs && cast(? as text[])) order by sequence limit 1", String.class, campaign, mark, refs.toArray(new String[0]))
                .stream().findFirst().map(reason -> "invalidated:" + reason);
    }

    /** Insert a checked text of the lease's kind and complete its job; returns its identity. */
    private UUID store(Lease lease, List<Long> covered, Map<String, Long> versions, Collection<String> entities, String bodyJson,
            Provenance written, Instant now) {
        long highWater = jdbc.queryForObject("select coalesce(max(sequence), 0) from memory_invalidation where "
                + "campaign_id = ?", Long.class, lease.campaignId());
        long eventHighWater = jdbc.queryForObject("select coalesce(max(sequence), 0) from campaign_event where "
                + "campaign_id = ? and state_revision <= ?", Long.class, lease.campaignId(), written.revision());
        var sources = new ArrayList<Map<String, Object>>();
        versions.forEach((ref, version) -> {
            var entry = new java.util.LinkedHashMap<String, Object>();
            entry.put("ref", ref);
            entry.put("version", version);
            sources.add(entry);
        });
        UUID id = UUID.randomUUID();
        jdbc.update("insert into memory_summary (id, campaign_id, job_id, campaign_generation, audience, kind, "
                + "covered_from, covered_to, covered_events, source_revision, event_high_water, locale, locale_revision, "
                + "glossary_revision, invalidation_high_water, context_digest, template_hash, sources, entity_refs, "
                + "body, body_digest, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, cast(? as bigint[]), ?, ?, "
                + "?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), cast(? as jsonb), ?, ?)", id,
                lease.campaignId(), lease.jobId(), lease.generation(), lease.audience(), lease.kind().name(), covered.getFirst(),
                covered.getLast(), covered.toArray(new Long[0]), written.revision(), eventHighWater,
                written.locale(), written.localeRevision(), written.glossaryRevision(), highWater,
                written.contextDigest(), written.templateHash(), JSON.writeValueAsString(sources),
                JSON.writeValueAsString(entities), bodyJson, ContextEnvelope.sha256(bodyJson), Timestamp.from(now));
        jdbc.update("update memory_summary_job set status = 'COMPLETED', summary_id = ?, failure_code = null, "
                + "lease_holder = null, lease_expires_at = null, updated_at = ?, row_version = row_version + 1 "
                + "where id = ?", id, Timestamp.from(now), lease.jobId());
        return id;
    }

    /**
     * Mark derived summaries stale, for example after an administrative correction. Call it inside
     * the correcting canonical transaction so the invalidation commits with the correction.
     *
     * @param campaign campaign identity
     * @param reason fixed code such as {@code CORRECTION}
     * @param refs references whose summaries become stale ({@code event:<sequence>},
     *        {@code actor:}, {@code location:}, {@code claim:}, {@code belief:},
     *        {@code commitment:}); empty invalidates every earlier summary of the campaign
     * @return the invalidation sequence
     * @throws IllegalArgumentException for a malformed reason or reference, more than
     *         {@value #MAX_INVALIDATION_REFS} references or an unknown campaign
     */
    public long invalidate(UUID campaign, String reason, List<String> refs) {
        Objects.requireNonNull(campaign, "campaign");
        if (reason == null || !REASON.matcher(reason).matches()) {
            throw new IllegalArgumentException("invalidation reason must be a fixed identifier");
        }
        var distinct = List.copyOf(new LinkedHashSet<>(refs));
        if (distinct.size() > MAX_INVALIDATION_REFS || distinct.stream().anyMatch(ref -> !REFERENCE.matcher(ref).matches())) {
            throw new IllegalArgumentException("at most " + MAX_INVALIDATION_REFS + " stable references");
        }
        Instant now = clock.instant();
        return Objects.requireNonNull(transactions.execute(status -> {
            lockCampaign(campaign);
            var revision = jdbc.queryForList("select state_revision from campaign where id = ?", Long.class, campaign);
            if (revision.isEmpty()) {
                throw new IllegalArgumentException("unknown campaign");
            }
            return jdbc.queryForObject("insert into memory_invalidation (campaign_id, reason, refs, state_revision, "
                    + "created_at) values (?, ?, cast(? as text[]), ?, ?) returning sequence", Long.class, campaign, reason,
                    distinct.toArray(new String[0]), revision.getFirst(), Timestamp.from(now));
        }));
    }

    /**
     * @param summary summary identity
     * @return its freshness now
     * @throws IllegalArgumentException for an unknown summary
     */
    public Freshness freshness(UUID summary) {
        Objects.requireNonNull(summary, "summary");
        return Objects.requireNonNull(transactions.execute(status -> evaluate(jdbc, summary)));
    }

    /**
     * The summary of an audience that tells the newest events, is not stale and may be told ({@link #MAY_BE_TOLD}), read through the
     * caller's connection so the context assembler can use it inside its own snapshot.
     *
     * @param jdbc storage, inside the caller's transaction
     * @param campaign campaign identity
     * @param audience {@code public} or {@code privileged}
     * @return the usable summary with its freshness, or empty
     */
    public static Optional<Usable> usableWithin(JdbcTemplate jdbc, UUID campaign, String audience) {
        return jdbc.query("select m.id from memory_summary m join campaign c on c.id = m.campaign_id where m.campaign_id = ? and "
                + "m.audience = ? and m.kind = 'CONTINUITY' and " + NOT_STALE + " and " + MAY_BE_TOLD + " order by m.covered_to desc, "
                + "m.created_at desc, m.id limit 1",
                (row, index) -> row.getObject(1, UUID.class), campaign, audience).stream().findFirst().map(id -> {
                    Freshness freshness = evaluate(jdbc, id);
                    return jdbc.query("select covered_from, covered_to, covered_events, locale, source_revision, "
                            + "body::text, entity_refs::text from memory_summary where id = ?", (row, index) -> {
                                var covered = new ArrayList<Long>();
                                for (Long sequence : (Long[]) row.getArray(3).getArray()) {
                                    covered.add(sequence);
                                }
                                var entities = new ArrayList<String>();
                                JSON.readTree(row.getString(7)).forEach(node -> entities.add(node.asString()));
                                return new Usable(id, row.getLong(1), row.getLong(2), List.copyOf(covered), row.getString(4),
                                        row.getLong(5), JSON.readTree(row.getString(6)), List.copyOf(entities), freshness);
                            }, id).getFirst();
                });
    }

    /**
     * What tells the story before the summary {@link #usableWithin} gives: every usable book, the chapters no book tells and the newest
     * chapter in any case, and the summaries no chapter tells. One that only lies between the first and the last event of a longer text,
     * which was written without it, is told by none. Read through the caller's connection.
     *
     * @param jdbc storage, inside the caller's transaction
     * @param campaign campaign identity
     * @param audience {@code public} or {@code privileged}
     * @return the texts, oldest first
     */
    static List<Told> storyWithin(JdbcTemplate jdbc, UUID campaign, String audience) {
        return jdbc.query("with usable as (select m.*, case m.kind when 'BOOK' then 3 when 'CHAPTER' then 2 else 1 end as level from "
                + "memory_summary m join campaign c on c.id = m.campaign_id where m.campaign_id = ? and m.audience = ? and " + NOT_STALE
                + " and " + MAY_BE_TOLD + "), newest as (select distinct on (kind) id, kind from usable order by kind, covered_to desc, "
                + "created_at desc, id) "
                + "select " + TEXT + " from usable m where m.id in (select id from newest where kind = 'CHAPTER') or m.id not in (select "
                + "id from newest where kind = 'CONTINUITY') and not exists(select 1 from usable a where a.level > m.level and "
                + "a.covered_from <= m.covered_from and a.covered_to >= m.covered_to and a.covered_events @> m.covered_events) order by "
                + "m.covered_from, m.covered_to desc, m.id",
                (row, index) -> text(row), campaign, audience);
    }

    /** Freshness of one stored summary; see the class description. */
    static Freshness evaluate(JdbcTemplate jdbc, UUID summary) {
        var rows = jdbc.query("select m.campaign_id, m.campaign_generation <> c.recovery_generation, m.covered_to, m.source_revision > "
                + "c.state_revision or m.event_high_water > c.event_sequence from memory_summary m join campaign c on c.id = "
                + "m.campaign_id where m.id = ?", (row, index) -> new Object[] {row.getObject(1, UUID.class), row.getBoolean(2),
                        row.getLong(3), row.getBoolean(4)}, summary);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("unknown summary");
        }
        Object[] row = rows.getFirst();
        var reasons = new ArrayList<String>();
        if ((boolean) row[1]) {
            reasons.add("generation");
        }
        // P09.5: the campaign no longer has the revision or the events the summary was built from
        // (state rolled back without a generation change), so its covered events and sources may
        // be gone or describe another history.
        if ((boolean) row[3]) {
            reasons.add("rolled-back");
        }
        // A supplied record whose row version moved (or that vanished) was superseded, determined or resolved since. The summary still
        // tells what happened; only what it noted about that record is out of date.
        List<String> moved = jdbc.queryForList("select s ->> 'ref' from memory_summary m cross join jsonb_array_elements(m.sources) s "
                + "where m.id = ? and (s ->> 'version')::bigint is distinct from (case split_part(s ->> 'ref', ':', 1) "
                + "when 'belief' then (select b.row_version from knowledge_belief b where b.campaign_id = m.campaign_id "
                + "and b.id = split_part(s ->> 'ref', ':', 2)::uuid) when 'claim' then (select k.row_version from "
                + "knowledge_claim k where k.campaign_id = m.campaign_id and k.id = split_part(s ->> 'ref', ':', 2)::uuid) "
                + "when 'commitment' then (select a.row_version from actor_commitment a where a.campaign_id = m.campaign_id "
                + "and a.id = split_part(s ->> 'ref', ':', 2)::uuid) end) order by 1", String.class, summary);
        jdbc.queryForList("select distinct i.reason from memory_summary m join memory_invalidation i on i.campaign_id = "
                + "m.campaign_id and i.sequence > m.invalidation_high_water where m.id = ? and (cardinality(i.refs) = 0 "
                + "or i.refs && (array(select 'event:' || e from unnest(m.covered_events) e) || array(select s ->> 'ref' "
                + "from jsonb_array_elements(m.sources) s) || array(select x #>> '{}' from jsonb_array_elements(m.entity_refs) x))) "
                + "order by 1", String.class, summary).forEach(reason -> reasons.add("invalidated:" + reason));
        int uncovered = jdbc.queryForObject("select count(*) from (select 1 from campaign_event where campaign_id = ? and "
                + "visibility = 'PUBLIC' and sequence > ? limit 1000) newer", Integer.class, row[0], row[2]);
        Freshness.Status status = !reasons.isEmpty() ? Freshness.Status.STALE
                : uncovered > 0 ? Freshness.Status.BEHIND : Freshness.Status.CURRENT;
        return new Freshness(status, List.copyOf(reasons), List.copyOf(moved), uncovered);
    }

    /**
     * Current row versions of the supplied knowledge records that did not change after the
     * assembled revision; a missing key means the record changed (or does not exist).
     */
    private Map<String, Long> sourceVersions(UUID campaign, List<String> refs, long revision) {
        var byKind = new HashMap<String, List<UUID>>();
        for (String ref : refs) {
            int colon = ref.indexOf(':');
            byKind.computeIfAbsent(ref.substring(0, colon), kind -> new ArrayList<>())
                    .add(UUID.fromString(ref.substring(colon + 1)));
        }
        var versions = new HashMap<String, Long>();
        // Each changing write records the revision it happened at, so "unchanged after the assembled
        // revision" is exact even though the summary was assembled in an earlier snapshot.
        query(versions, "belief", "select id, row_version from knowledge_belief where campaign_id = ? and id = any(?) "
                + "and coalesce(superseded_revision, 0) <= ?", campaign, byKind.get("belief"), revision);
        query(versions, "claim", "select id, row_version from knowledge_claim where campaign_id = ? and id = any(?) "
                + "and coalesce(superseded_revision, 0) <= ? and coalesce(truth_revision, 0) <= ?", campaign,
                byKind.get("claim"), revision, revision);
        query(versions, "commitment", "select id, row_version from actor_commitment where campaign_id = ? and "
                + "id = any(?) and coalesce(resolved_revision, 0) <= ?", campaign, byKind.get("commitment"), revision);
        return versions;
    }

    /** Run one version query for a kind when it has identities. */
    private void query(Map<String, Long> versions, String kind, String sql, UUID campaign, List<UUID> ids,
            Object... revisions) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        var args = new ArrayList<Object>(List.of(campaign, ids.toArray(new UUID[0])));
        args.addAll(List.of(revisions));
        jdbc.query(sql, row -> {
            versions.put(kind + ":" + row.getObject(1, UUID.class), row.getLong(2));
        }, args.toArray());
    }

    /** Serialize summary recording and invalidation per campaign without touching the campaign row. */
    private void lockCampaign(UUID campaign) {
        jdbc.queryForObject("select 1 from (select pg_advisory_xact_lock(hashtextextended('memory:' || cast(? as text), 0))) l",
                Integer.class, campaign);
    }

    /** @return the stored audience name of a supported summary audience */
    static String audienceWire(Audience audience) {
        Objects.requireNonNull(audience, "audience");
        String wire = audience.wire();
        if (!AUDIENCES.contains(wire)) {
            throw new IllegalArgumentException("summaries exist for the public and privileged audiences only");
        }
        return wire;
    }

    /** What a stored text tells. Each kind but the first is written from texts of the one before it. */
    public enum Kind {
        /** Public events. */
        CONTINUITY(null, 0, 0),
        /** Three to six summaries: it closes when a quest or the story ended in the last of them, or when it is full. */
        CHAPTER(CONTINUITY, 3, 6),
        /** Ten chapters; fewer, but not fewer than five where there is a choice, between two books that exist. */
        BOOK(CHAPTER, 5, ChapterContext.MAX_PARTS);

        private final Kind part;
        private final int least;
        private final int most;

        Kind(Kind part, int least, int most) {
            this.part = part;
            this.least = least;
            this.most = most;
        }

        /** @return the kind it is written from; null for {@link #CONTINUITY} */
        Kind part() {
            return part;
        }

        /** @return fewest parts of one that closes early */
        int least() {
            return least;
        }

        /** @return most parts */
        int most() {
            return most;
        }
    }

    /**
     * Result of {@link #request}.
     *
     * @param outcome what happened
     * @param kind what is due, waits or was refused; {@link Kind#CONTINUITY} when nothing is
     * @param jobId new or pending job; null otherwise
     * @param rangeFrom first untold event sequence considered (0 when none)
     * @param rangeTo last event sequence of the text that is due or was refused, otherwise the last considered (0 when none)
     */
    public record Request(Outcome outcome, Kind kind, UUID jobId, long rangeFrom, long rangeTo) {
        /** Request outcomes; only {@link #REQUESTED} writes. */
        public enum Outcome {
            /** The installation or the player does not have the story told in summaries. */
            DISABLED,
            /** The audience has an unfinished job. */
            PENDING,
            /** Every public event is told, or is left out after it failed too often, and no chapter or book is due. */
            UP_TO_DATE,
            /** The untold events are still few and end no scene, and no chapter or book is due. */
            NOT_DUE,
            /** The audience's newest job failed less than an hour ago, and not because it was cut off. */
            RESTING,
            /** The campaign has had its jobs since its newest event. */
            TURN_LIMIT,
            /** The campaign has used the attempts of the last 24 hours. */
            DAILY_LIMIT,
            /** The installation has as many unfinished jobs as it may have. */
            THROTTLED,
            /** A new job waits. */
            REQUESTED
        }
    }

    /**
     * A public event no summary tells.
     *
     * @param sequence its sequence
     * @param operation the command it belongs to, or null
     * @param scene whether it ends a scene
     */
    record Untold(long sequence, UUID operation, boolean scene) {
    }

    /**
     * A stretch of a campaign's events that no summary tells.
     *
     * @param after the last told sequence before it, 0 at the beginning
     * @param before the first told sequence after it, {@link Long#MAX_VALUE} when there is none
     */
    private record Gap(long after, long before) {
        /** @return whether a later stretch is told already, so that no new event can join this one */
        boolean closed() {
            return before != Long.MAX_VALUE;
        }
    }

    /**
     * A claimed attempt.
     *
     * @param jobId job identity
     * @param adventureId owning adventure
     * @param campaignId owning campaign
     * @param generation recovery generation the job belongs to
     * @param audience {@code public} or {@code privileged}
     * @param kind what is to be written
     * @param rangeFrom first requested event sequence
     * @param rangeTo last requested event sequence
     * @param attempt attempt number, from 1
     * @param fence fence of this attempt
     * @param holder worker identity
     */
    public record Lease(UUID jobId, UUID adventureId, UUID campaignId, long generation, String audience, Kind kind, long rangeFrom,
            long rangeTo, int attempt, long fence, UUID holder) {
    }

    /**
     * Where a text comes from.
     *
     * @param contextDigest digest of the contract context
     * @param templateHash contract template hash (prompt provenance)
     * @param generation recovery generation of the context
     * @param revision state revision of the context
     * @param locale output locale tag
     * @param localeRevision locale revision of the context
     * @param glossaryRevision glossary revision of the context
     * @param invalidationMark newest invalidation sequence read before the context
     */
    record Provenance(String contextDigest, String templateHash, long generation, long revision, String locale, long localeRevision,
            long glossaryRevision, long invalidationMark) {
        Provenance {
            Objects.requireNonNull(contextDigest, "contextDigest");
            Objects.requireNonNull(templateHash, "templateHash");
            Objects.requireNonNull(locale, "locale");
        }
    }

    /**
     * A validated chapter or book with what it was written from.
     *
     * @param parts the summaries or chapters it retells, at least one
     * @param milestones sequences of the turning points it was given
     * @param bodyJson stored body: title, text, line and the references of the parts
     * @param provenance where it comes from
     */
    record Retelling(List<UUID> parts, List<Long> milestones, String bodyJson, Provenance provenance) {
        /** @throws IllegalArgumentException without parts */
        Retelling {
            parts = List.copyOf(parts);
            milestones = List.copyOf(milestones);
            Objects.requireNonNull(bodyJson, "bodyJson");
            Objects.requireNonNull(provenance, "provenance");
            if (parts.isEmpty()) {
                throw new IllegalArgumentException("a chapter retells at least one part");
            }
        }
    }

    /**
     * A stored text that is not stale.
     *
     * @param id its identity
     * @param kind summary, chapter or book
     * @param from first event sequence it tells
     * @param to last event sequence it tells
     * @param locale language of the text
     * @param sourceRevision revision of its sources
     * @param body stored body
     */
    record Told(UUID id, Kind kind, long from, long to, String locale, long sourceRevision, JsonNode body) {
    }

    /**
     * A validated summary with the provenance of the context it was produced from.
     *
     * @param coveredEvents covered event sequences, increasing, 1..{@value #MAX_RANGE}
     * @param sourceRefs every knowledge record supplied ({@code belief:}, {@code claim:} or
     *        {@code commitment:} references)
     * @param entityRefs entity references the summary names
     * @param bodyJson stored body: summary, obligations, entities and uncertainties
     * @param contextDigest digest of the contract context
     * @param templateHash contract template hash (prompt provenance)
     * @param generation recovery generation of the assembled context
     * @param revision state revision of the assembled context
     * @param locale output locale tag
     * @param localeRevision locale revision of the assembled context
     * @param glossaryRevision glossary revision of the assembled context
     * @param invalidationMark newest invalidation sequence read before assembly
     */
    public record Recording(List<Long> coveredEvents, List<String> sourceRefs, List<String> entityRefs, String bodyJson,
            String contextDigest, String templateHash, long generation, long revision, String locale,
            long localeRevision, long glossaryRevision, long invalidationMark) {
        /** @throws IllegalArgumentException for an empty, unordered or oversized coverage or a malformed source */
        public Recording {
            coveredEvents = List.copyOf(coveredEvents);
            sourceRefs = List.copyOf(sourceRefs);
            entityRefs = List.copyOf(entityRefs);
            if (coveredEvents.isEmpty() || coveredEvents.size() > MAX_RANGE) {
                throw new IllegalArgumentException("a summary covers 1.." + MAX_RANGE + " events");
            }
            for (int index = 1; index < coveredEvents.size(); index++) {
                if (coveredEvents.get(index) <= coveredEvents.get(index - 1)) {
                    throw new IllegalArgumentException("covered events must increase");
                }
            }
            for (String ref : sourceRefs) {
                if (!ref.matches("(belief|claim|commitment):[0-9a-f-]{36}")) {
                    throw new IllegalArgumentException("summary sources are belief, claim or commitment references");
                }
            }
            Objects.requireNonNull(bodyJson, "bodyJson");
            Objects.requireNonNull(locale, "locale");
        }

        /** @return where the summary comes from */
        Provenance provenance() {
            return new Provenance(contextDigest, templateHash, generation, revision, locale, localeRevision, glossaryRevision,
                    invalidationMark);
        }
    }

    /**
     * Result of {@link #record}.
     *
     * @param summaryId stored summary, null when stale
     * @param stale first changed component, null when recorded
     */
    public record Recorded(UUID summaryId, String stale) {
    }

    /**
     * Freshness of a summary now.
     *
     * @param status CURRENT, BEHIND or STALE
     * @param reasons why it is stale ({@code generation}, {@code rolled-back}, {@code invalidated:<reason>}); empty unless stale
     * @param moved references of supplied records that changed since, whose notes no longer hold; they do not make it stale
     * @param uncoveredEvents newer public events, counted up to 1,000
     */
    public record Freshness(Status status, List<String> reasons, List<String> moved, int uncoveredEvents) {
        /** Freshness statuses. */
        public enum Status {
            CURRENT, BEHIND, STALE
        }
    }

    /**
     * A summary the assembler may use.
     *
     * @param id summary identity
     * @param coveredFrom first covered event sequence
     * @param coveredTo last covered event sequence
     * @param coveredEvents exact covered sequences
     * @param locale language of the text
     * @param sourceRevision revision of its sources
     * @param body stored body
     * @param entityRefs entities it names
     * @param freshness CURRENT or BEHIND
     */
    public record Usable(UUID id, long coveredFrom, long coveredTo, List<Long> coveredEvents, String locale,
            long sourceRevision, JsonNode body, List<String> entityRefs, Freshness freshness) {
    }
}
