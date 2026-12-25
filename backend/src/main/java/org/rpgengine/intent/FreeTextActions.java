package org.rpgengine.intent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.commands.OperationAdmissionFailure;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.ContractCall;
import org.rpgengine.inference.contract.ContractOutcome;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.IntentContract;
import org.rpgengine.inference.contract.IntentProposal;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.intent.IntentContextAssembler.Assembly;
import org.rpgengine.intent.IntentContextAssembler.Narrowed;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * Interprets a player's typed words as one proposed action (P08.8-E, docs/07 section 4).
 *
 * <p><b>An interpretation changes nothing.</b> It submits, journals, commits and draws nothing and takes no world time. It returns
 * one command the player can confirm, a question, or the reason there is neither. A confirmed command goes through the ordinary
 * command route, where every rule runs again under the campaign's lock.
 *
 * <p><b>Each reply is judged on the state now.</b> A proposal or a question of another revision, language or terminology is
 * {@link Status#STALE}, and a proposal the rules refuse is {@link Status#REFUSED} with the code a submission would get.
 *
 * <p><b>Held in memory only.</b> The player may never send these words, so they are written to no table and no log, and a restart
 * forgets them. A finished interpretation is dropped by the first request after its retention time. The words go to the runtime of
 * the configured slot, and the scheduler records only that a task ran.
 *
 * <p>One monitor guards the interpretations. Nothing blocks, reads the database or asks a runtime while holding it.
 */
@Service
public class FreeTextActions {
    /** Most questions in a row before the player is told that something is missing. */
    static final int MAX_QUESTIONS = 2;
    /** How long to wait beyond the task's own budget before giving up on its outcome. */
    static final Duration WAIT_MARGIN = Duration.ofSeconds(10);
    /** Public code of an interpretation this process does not hold. */
    static final String UNKNOWN = "COMMAND_INTERPRETATION_UNKNOWN";
    private static final String ENABLED = "enabled";
    private static final String DISABLED = "disabled";
    private static final String UNAVAILABLE = "unavailable";
    /** Codes of a runtime or an account that takes no more work now. */
    private static final Set<String> LIMITS = Set.of(InferenceScheduler.QUEUE_FULL, InferenceScheduler.QUOTA_EXHAUSTED,
            InferenceScheduler.SUSPENDED, "account-usage-limit", "account-rate-limit", "service-overloaded");

    private final CommandRuleCatalogs catalogs;
    private final ActionReader reader;
    private final IntentContextAssembler assembler;
    private final NarrationTaskPort port;
    private final ContractRunner runner;
    private final IntentSettings settings;
    private final Clock clock;
    private final IntentContract contract = new IntentContract();
    /** Every interpretation held, the oldest first; also the monitor. */
    private final Map<Key, Entry> entries = new LinkedHashMap<>();

    /**
     * Production wiring over the fair scheduler.
     *
     * @param catalogs pinned rule catalogs
     * @param reader snapshots of the options
     * @param assembler builder of the public context
     * @param port asked for its readiness only; tasks go through the scheduler
     * @param scheduler the installation's fair scheduler
     * @param environment source of {@code engine.intent.*}
     * @throws IllegalArgumentException for an invalid setting, failing startup
     */
    @Autowired
    public FreeTextActions(CommandRuleCatalogs catalogs, ActionReader reader, IntentContextAssembler assembler,
            NarrationTaskPort port, InferenceScheduler scheduler, Environment environment) {
        this(catalogs, reader, assembler, port, new ContractRunner(scheduler, Clock.systemUTC()), IntentSettings.from(environment),
                Clock.systemUTC());
    }

    /** Explicit runner, settings and clock, for suites that put a scripted port behind a real scheduler. */
    FreeTextActions(CommandRuleCatalogs catalogs, ActionReader reader, IntentContextAssembler assembler, NarrationTaskPort port,
            ContractRunner runner, IntentSettings settings, Clock clock) {
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.port = Objects.requireNonNull(port, "port");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Where an interpretation stands. */
    public enum Status {
        /** The runtime has not answered yet. */
        PENDING,
        /** One command is ready to be confirmed. */
        PROPOSED,
        /** The words can mean several things, and the player is asked which. */
        CLARIFICATION,
        /** The words are no action that is possible here. */
        DECLINED,
        /** The rules refuse the proposed command now. */
        REFUSED,
        /** No usable answer came. */
        FAILED,
        /** The player, or a newer request of the same campaign, stopped it. */
        CANCELLED,
        /** The campaign moved on, so the answer no longer fits. */
        STALE;

        /** @return the lowercase name used in replies */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The reading of an earlier question the player chose. */
    public record Reading(UUID interpretationId, String readingId) { }

    /**
     * One request to interpret words.
     *
     * @param requestId identity chosen by the caller, unique per campaign; an equal request replays
     * @param expectedRevision committed revision the player sees
     * @param text the player's words
     * @param reading the chosen answer to an earlier question about the same words, or null
     */
    public record Request(UUID requestId, long expectedRevision, String text, Reading reading) {
        /** Require the identity and the words. */
        public Request {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(text, "text");
        }
    }

    /** A proposed command as the command route takes it. */
    public record Command(String commandType, Map<String, Object> payload) { }

    /** One reading the player can choose; choosing it proposes and never acts. */
    public record Choice(String readingId, String label) { }

    /** A question in the campaign's language, with two to four readings. */
    public record Question(String question, List<Choice> readings) { }

    /**
     * An interpretation as the player sees it now.
     *
     * @param requestId its identity
     * @param campaignId campaign it belongs to
     * @param baseRevision committed revision it was made for
     * @param status {@link Status#wire()}
     * @param reason why there is nothing to confirm, or null: {@code unsupported-intention}, {@code missing-information} or
     *        {@code not-permitted} when declined; a {@code COMMAND_*} code when refused; {@code invalid-output}, {@code timed-out},
     *        {@code no-model}, {@code limit}, {@code disabled}, {@code unavailable} or {@code error} when failed
     * @param command the command, or null unless proposed
     * @param clarification the question, or null unless one is asked
     * @param locale language tag of the question
     */
    public record View(UUID requestId, UUID campaignId, long baseRevision, String status, String reason, Command command,
            Question clarification, String locale) { }

    /** A request that asked nothing, or an interpretation that is not held. It never repeats the player's words. */
    public static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        /** @param code stable public code */
        Refused(String code) {
            super(code, null, false, false);
            this.code = code;
        }

        /** @return the stable public {@code COMMAND_*} code */
        public String code() {
            return code;
        }
    }

    /** Identity of an interpretation. */
    private record Key(UUID campaign, UUID request) { }

    /** How an interpretation stands or ended, with what only its status has. */
    private record Outcome(Status status, String reason, TypedCommand command, String question, Map<String, Narrowed> readings) {
        static Outcome of(Status status, String reason) {
            return new Outcome(status, reason, null, null, Map.of());
        }

        static Outcome failed(String reason) {
            return of(Status.FAILED, reason);
        }

        static Outcome proposed(TypedCommand command) {
            return new Outcome(Status.PROPOSED, null, command, null, Map.of());
        }

        /** Whether it can still lead to a command, and so depends on the state it was made for. */
        boolean open() {
            return status == Status.PENDING || status == Status.PROPOSED || status == Status.CLARIFICATION;
        }
    }

    /** One held interpretation; the mutable part is read and written under the monitor only. */
    private static final class Entry {
        private final Key key;
        private final Request request;
        private final ActionReader.Head head;
        /** Questions answered before this request, in a row. */
        private final int answered;
        private final Instant started;
        private Outcome outcome = Outcome.of(Status.PENDING, null);
        private ContractCall<IntentProposal> call;
        private Instant settled;

        Entry(UUID campaign, Request request, ActionReader.Head head, int answered, Instant started) {
            this.key = new Key(campaign, request.requestId());
            this.request = request;
            this.head = head;
            this.answered = answered;
            this.started = started;
        }

        /** End a pending interpretation once; every later outcome is ignored, so a stop always wins over a late answer. */
        boolean settle(Outcome end, Instant now) {
            if (outcome.status() != Status.PENDING) {
                return false;
            }
            outcome = end;
            settled = now;
            return true;
        }
    }

    /**
     * Whether words can be interpreted now, as the list of actions reports it.
     *
     * @return {@code enabled}, {@code disabled} by the owner, or {@code unavailable} because no runtime takes work
     */
    public String capability() {
        if (!settings.enabled()) {
            return DISABLED;
        }
        return switch (port.status().state()) {
            case STARTING, READY -> ENABLED;
            case DISABLED, UNAVAILABLE, STOPPING, STOPPED -> UNAVAILABLE;
        };
    }

    /**
     * Interpret words, or return what an equal request got. A new request stops an unfinished one of the same campaign. Returns
     * without waiting for the runtime; {@link #read} tells how it went. Must be called outside a transaction.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param request what to interpret
     * @return where the interpretation stands
     * @throws Refused when nothing was asked: other content under the same identity, unusable words, an older revision, a state in
     *         which the player cannot act, an unknown question or reading, or too many unfinished interpretations
     * @throws org.rpgengine.panels.PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public View interpret(UUID owner, UUID adventure, UUID campaign, Request request) {
        // Content loads in a transaction of its own; the pinned revision never changes, so it matches every snapshot.
        var content = catalogs.pinned(owner, adventure, campaign);
        Entry held = find(new Key(campaign, request.requestId()));
        if (held != null) {
            return replayed(owner, adventure, content, held, request);
        }
        var scene = reader.scene(owner, adventure, campaign, content);
        String words = words(request.text());
        var reading = scene.snapshot().reading();
        if (reading.unavailable() != null) {
            throw new Refused(reading.unavailable().code());
        }
        var head = scene.snapshot().head();
        if (head.stateRevision() != request.expectedRevision()) {
            throw new Refused(OperationAdmissionFailure.Kind.STALE_REVISION.code());
        }
        Entry asked = request.reading() == null ? null : asked(campaign, request, head);
        Narrowed chosen = asked == null ? null : outcome(asked).readings().get(request.reading().readingId());
        var entry = new Entry(campaign, request, head, asked == null ? 0 : asked.answered + 1, clock.instant());
        TypedCommand complete = chosen == null ? null : complete(chosen, reading.options());
        if (complete != null) {
            // The reading names everything the command needs, so no second task is spent on it.
            return settled(owner, adventure, content, entry, Outcome.proposed(complete));
        }
        String capability = capability();
        if (!capability.equals(ENABLED)) {
            // Not held, so the same request can succeed once a runtime is there.
            entry.settle(Outcome.failed(capability), clock.instant());
            return view(owner, adventure, content, entry);
        }
        Assembly assembly;
        try {
            assembly = assembler.assemble(adventure, campaign, scene, words, chosen);
        } catch (IllegalArgumentException | IllegalStateException unusable) {
            // Content the contract cannot carry, or knowledge beyond its bound: a task without its guard is no option.
            return settled(owner, adventure, content, entry, Outcome.failed("error"));
        }
        if (!(assembly instanceof Assembly.Ready ready)) {
            return settled(owner, adventure, content, entry, Outcome.of(Status.DECLINED, "not-permitted"));
        }
        held = admit(entry);
        if (held != null) {
            return replayed(owner, adventure, content, held, request);
        }
        start(entry, ready);
        return view(owner, adventure, content, entry);
    }

    /**
     * Read where an interpretation stands.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param requestId identity of the request
     * @return its state, judged on the campaign as it is now
     * @throws Refused with {@code COMMAND_INTERPRETATION_UNKNOWN} when it was never requested, has expired or was forgotten
     * @throws org.rpgengine.panels.PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public View read(UUID owner, UUID adventure, UUID campaign, UUID requestId) {
        var content = catalogs.pinned(owner, adventure, campaign);
        return view(owner, adventure, content, known(owner, adventure, campaign, content, requestId));
    }

    /**
     * Stop an interpretation. There is nothing to undo; one that has ended stays as it is. Parameters and failures are those of
     * {@link #read}.
     *
     * @return its state after the stop
     */
    public View cancel(UUID owner, UUID adventure, UUID campaign, UUID requestId) {
        var content = catalogs.pinned(owner, adventure, campaign);
        Entry entry = known(owner, adventure, campaign, content, requestId);
        // Nothing stops before the scope is authorized.
        reader.judge(owner, adventure, campaign, content, null);
        stop(entry, Outcome.of(Status.CANCELLED, null));
        return view(owner, adventure, content, entry);
    }

    /** The held interpretation; the scope is checked before its absence is told. */
    private Entry known(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content content, UUID requestId) {
        Entry entry = find(new Key(campaign, requestId));
        if (entry == null) {
            reader.judge(owner, adventure, campaign, content, null);
            throw new Refused(UNKNOWN);
        }
        return entry;
    }

    /** Check the words with the rule of spoken words, and write them as the contract carries them. */
    private static String words(String text) {
        try {
            // Whoever is addressed plays no part in the rule.
            new TypedCommand.Speak(new UUID(0, 0), text);
        } catch (OperationAdmissionFailure unusable) {
            throw new Refused(unusable.kind().code());
        }
        String words = IntentContextAssembler.words(text);
        if (words.isBlank()) {
            throw new Refused(OperationAdmissionFailure.Kind.INVALID_COMMAND.code());
        }
        return words;
    }

    /** The question a request answers: held, about the same words, offering that reading, and still current. */
    private Entry asked(UUID campaign, Request request, ActionReader.Head head) {
        Entry asked = find(new Key(campaign, request.reading().interpretationId()));
        if (asked == null) {
            throw new Refused(UNKNOWN);
        }
        if (!outcome(asked).readings().containsKey(request.reading().readingId()) || !asked.request.text().equals(request.text())) {
            throw new Refused(OperationAdmissionFailure.Kind.INVALID_COMMAND.code());
        }
        if (!asked.head.equals(head)) {
            throw new Refused(OperationAdmissionFailure.Kind.STALE_REVISION.code());
        }
        return asked;
    }

    /**
     * The command a reading already names in full, or null when something is left to interpret. A wait has no duration to refer to
     * and speech needs the player's own words, so neither is ever complete.
     */
    private static TypedCommand complete(Narrowed chosen, ExplorationOptions.Options options) {
        return switch (chosen.kind()) {
            case MOVE -> chosen.destinationIds().size() == 1
                    ? new TypedCommand.Move(chosen.destinationIds().iterator().next()) : null;
            case USE_ABILITY -> chosen.abilityIds().size() != 1 ? null : options.abilities().stream()
                    .filter(ability -> chosen.abilityIds().contains(ability.abilityId())).findFirst()
                    .map(ability -> use(ability, chosen.actorIds())).orElse(null);
            case WAIT, SPEAK -> null;
        };
    }

    /** Use an ability on these people when its policy accepts exactly them, or null. */
    private static TypedCommand use(ExplorationOptions.Ability ability, Set<UUID> people) {
        boolean self = ability.targetPolicy().equals("self");
        int most = ability.targetPolicy().equals("single") ? 1 : ability.maxTargets();
        return !self && (people.isEmpty() || people.size() > most) ? null
                : new TypedCommand.UseAbility(ability.abilityId(), self ? List.of() : people.stream().sorted().toList());
    }

    /** Ask the runtime, and store how it went whenever it answers. */
    private void start(Entry entry, Assembly.Ready ready) {
        ContractCall<IntentProposal> call;
        try {
            call = runner.start(contract, ready.context(), settings.slot(), settings.budget());
        } catch (RuntimeException unusable) {
            // An oversized request, or a scheduler that could not record it: nothing was sent.
            stop(entry, Outcome.failed("error"));
            return;
        }
        boolean ended;
        synchronized (entries) {
            entry.call = call;
            ended = entry.outcome.status() != Status.PENDING;
        }
        if (ended) {
            // Stopped between its admission and its start.
            call.cancel();
        }
        // Runs on the scheduler's thread: it only maps the outcome.
        call.outcome().whenComplete((outcome, impossible) -> {
            Outcome end = end(entry, ready, outcome);
            synchronized (entries) {
                entry.settle(end, clock.instant());
            }
        });
    }

    /** What the player gets for a terminal outcome of the contract. */
    private static Outcome end(Entry entry, Assembly.Ready ready, ContractOutcome<IntentProposal> outcome) {
        try {
            return switch (outcome) {
                case ContractOutcome.Accepted<IntentProposal> accepted -> switch (accepted.value()) {
                    case IntentProposal.Proposed proposed -> Outcome.proposed(ready.aliases().restore(proposed.command()));
                    case IntentProposal.Clarification question -> entry.answered >= MAX_QUESTIONS
                            ? Outcome.of(Status.DECLINED, "missing-information") : question(ready, question);
                    case IntentProposal.CannotComplete none -> Outcome.of(Status.DECLINED, none.reasonCode());
                };
                case ContractOutcome.Rejected<IntentProposal> rejected -> Outcome.failed("invalid-output");
                case ContractOutcome.NotCompleted<IntentProposal> missing -> Outcome.failed(reason(missing.status(),
                        missing.errorCode()));
                // The context held a withheld phrase. That is an error like any other: saying so would confirm the phrase.
                case ContractOutcome.Refused<IntentProposal> refused -> Outcome.failed("error");
            };
        } catch (RuntimeException unexpected) {
            return Outcome.failed("error");
        }
    }

    /** The public reason of a task that did not complete; a runtime's own code never leaves the engine. */
    static String reason(TaskResult.Status status, String code) {
        if (status == TaskResult.Status.TIMED_OUT || code.equals(InferenceScheduler.QUEUE_TIMEOUT)) {
            return "timed-out";
        }
        if (code.startsWith("slot-") || code.equals("catalog-unavailable")) {
            return "no-model";
        }
        if (LIMITS.contains(code)) {
            return "limit";
        }
        return status == TaskResult.Status.UNAVAILABLE || code.equals("account-unauthorized") ? UNAVAILABLE : "error";
    }

    /** Keep a question with what each of its readings leaves open, under the canonical identities. */
    private static Outcome question(Assembly.Ready ready, IntentProposal.Clarification clarification) {
        var people = new HashMap<String, UUID>();
        Stream.concat(ready.context().recipients().stream(), ready.context().abilities().stream()
                .flatMap(ability -> ability.targets().stream())).forEach(actor -> people.put(actor.actorId().toString(), actor.actorId()));
        var readings = new LinkedHashMap<String, Narrowed>();
        for (var reading : clarification.interpretations()) {
            var places = new HashSet<String>();
            var abilities = new HashSet<String>();
            var actors = new HashSet<UUID>();
            for (String reference : reading.referenceIds()) {
                if (ready.aliases().destinations().containsKey(reference)) {
                    places.add(ready.aliases().destinations().get(reference));
                } else if (ready.aliases().abilities().containsKey(reference)) {
                    abilities.add(ready.aliases().abilities().get(reference));
                } else if (people.containsKey(reference)) {
                    actors.add(people.get(reference));
                }
            }
            readings.put(reading.interpretationId(), new Narrowed(reading.intentKind(), places, abilities, actors,
                    clarification.question(), reading.label()));
        }
        return new Outcome(Status.CLARIFICATION, null, null, clarification.question(), Collections.unmodifiableMap(readings));
    }

    /** Hold an interpretation that ended without a task. */
    private View settled(UUID owner, UUID adventure, CommandRuleCatalogs.Content content, Entry entry, Outcome outcome) {
        entry.settle(outcome, clock.instant());
        Entry held = admit(entry);
        return held == null ? view(owner, adventure, content, entry) : replayed(owner, adventure, content, held, entry.request);
    }

    /** Answer a repeated request; the view authorizes the scope before a difference is told. */
    private View replayed(UUID owner, UUID adventure, CommandRuleCatalogs.Content content, Entry held, Request request) {
        View view = view(owner, adventure, content, held);
        if (!held.request.equals(request)) {
            throw new Refused(OperationAdmissionFailure.Kind.REQUEST_CONFLICT.code());
        }
        return view;
    }

    /**
     * Hold a new interpretation, stopping an unfinished one of the same campaign and giving up the oldest finished one when full.
     *
     * @return null, or the interpretation an equal identity already has
     * @throws Refused when every place is taken by an unfinished one
     */
    private Entry admit(Entry entry) {
        var stopped = new ArrayList<ContractCall<IntentProposal>>();
        Entry held;
        boolean full = false;
        synchronized (entries) {
            sweep(stopped);
            held = entries.get(entry.key);
            if (held == null) {
                for (Entry other : entries.values()) {
                    if (other.key.campaign().equals(entry.key.campaign())) {
                        end(other, Outcome.of(Status.CANCELLED, null), stopped);
                    }
                }
                if (entries.size() >= settings.capacity()) {
                    var oldest = entries.values().stream().filter(other -> other.settled != null).findFirst();
                    oldest.ifPresent(other -> entries.remove(other.key));
                    full = oldest.isEmpty();
                }
                if (!full) {
                    entries.put(entry.key, entry);
                }
            }
        }
        stopped.forEach(ContractCall::cancel);
        if (full) {
            throw new Refused(OperationAdmissionFailure.Kind.ADMISSION_LIMIT.code());
        }
        return held;
    }

    /** The held interpretation of an identity, or null. */
    private Entry find(Key key) {
        var stopped = new ArrayList<ContractCall<IntentProposal>>();
        Entry entry;
        synchronized (entries) {
            sweep(stopped);
            entry = entries.get(key);
        }
        stopped.forEach(ContractCall::cancel);
        return entry;
    }

    private Outcome outcome(Entry entry) {
        synchronized (entries) {
            return entry.outcome;
        }
    }

    /** End an interpretation and cancel its task. */
    private void stop(Entry entry, Outcome outcome) {
        var stopped = new ArrayList<ContractCall<IntentProposal>>();
        synchronized (entries) {
            end(entry, outcome, stopped);
        }
        stopped.forEach(ContractCall::cancel);
    }

    /** Under the monitor: give up on overdue interpretations and drop the expired ones. */
    private void sweep(List<ContractCall<IntentProposal>> stopped) {
        Instant now = clock.instant();
        for (Entry entry : entries.values()) {
            if (entry.started.plus(settings.budget()).plus(WAIT_MARGIN).isBefore(now)) {
                end(entry, Outcome.failed("timed-out"), stopped);
            }
        }
        entries.values().removeIf(entry -> entry.settled != null && !entry.settled.plus(settings.retention()).isAfter(now));
    }

    /** Under the monitor: end a pending interpretation; its task is cancelled by the caller, outside the monitor. */
    private void end(Entry entry, Outcome outcome, List<ContractCall<IntentProposal>> stopped) {
        if (entry.settle(outcome, clock.instant()) && entry.call != null) {
            stopped.add(entry.call);
        }
    }

    /** Authorize the scope and describe an interpretation on the state it finds. */
    private View view(UUID owner, UUID adventure, CommandRuleCatalogs.Content content, Entry entry) {
        Outcome outcome = outcome(entry);
        var verdict = reader.judge(owner, adventure, entry.key.campaign(), content, outcome.command());
        if (outcome.open() && !verdict.head().equals(entry.head)) {
            outcome = Outcome.of(Status.STALE, null);
            stop(entry, outcome);
        } else if (verdict.refusal() != null) {
            outcome = Outcome.of(Status.REFUSED, verdict.refusal().code());
        }
        var command = outcome.command() == null ? null : new Command(outcome.command().type(), outcome.command().payload());
        var question = outcome.question() == null ? null : new Question(outcome.question(), outcome.readings().entrySet().stream()
                .map(reading -> new Choice(reading.getKey(), reading.getValue().answer())).toList());
        return new View(entry.request.requestId(), entry.key.campaign(), entry.head.stateRevision(), outcome.status().wire(),
                outcome.reason(), command, question, entry.head.locale().tag());
    }
}
