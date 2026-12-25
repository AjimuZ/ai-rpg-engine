package org.rpgengine.guide;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.ContractCall;
import org.rpgengine.inference.contract.ContractOutcome;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.DisclosureGuard;
import org.rpgengine.inference.contract.GlossaryTerm;
import org.rpgengine.inference.contract.GuideContext;
import org.rpgengine.inference.contract.GuideContract;
import org.rpgengine.inference.contract.GuideFallback;
import org.rpgengine.inference.contract.GuideProposal;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.PackGlossaries;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Answers a player's question about the game or about what the character has discovered (P15.3-B, docs/10 section 10).
 *
 * <p>Every reply carries the matching entries of {@link GuideKnowledge}, found without inference. In {@link GuideSettings.Mode#AI}
 * the {@code guide} contract may add one written answer, built from the same entries and nothing else.
 *
 * <p><b>Asking changes nothing.</b> No campaign row, turn, world time or random draw changes, and the question is neither stored
 * nor logged. The scheduler records only that a task ran, without its text. In the AI mode the question and the selected entries
 * go to the configured provider.
 *
 * <p><b>A written answer is optional.</b> Whatever prevents one (no usable runtime, a save without a player, an invalid answer,
 * a guard that cannot be built, a campaign that changed meanwhile) gives {@link Outcome#HELP} with the same matches. The answer
 * is never replaced by an unchecked one.
 *
 * <p><b>One at a time.</b> A question holds one of the few places for browser changes while it waits, so a second question is
 * answered {@link Outcome#BUSY} instead of taking another place from saving an action.
 */
@Service
public class GuideService {
    /** Longest question, in UTF-16 units. */
    public static final int MAX_QUESTION = 300;
    /** Most glossary terms sent with a question. */
    static final int MAX_GLOSSARY = 64;
    /** How long to wait beyond the task's own budget before giving up on its outcome. */
    static final Duration WAIT_MARGIN = Duration.ofSeconds(10);
    /** Identity of the permission policy the context follows. */
    static final String POLICY_HASH = sha256("guide-policy-v1: built-in topics and the player's own panels; withheld phrases guarded");
    private static final String SUBJECT = GuideContext.subject("engine");
    private static final String QUESTION = "question";
    private static final String SENSES = "You know the help topics given to you and what the player's character has already "
            + "discovered. You know nothing else about this adventure.";

    private final PlayPanels panels;
    private final JdbcTemplate jdbc;
    private final ContextAssembler context;
    private final PackGlossaries glossaries;
    private final NarrationTaskPort port;
    private final ContractRunner runner;
    private final GuideSettings settings;
    private final GuideHelp help = GuideHelp.load();
    private final GuideContract contract = new GuideContract();
    private final Semaphore one = new Semaphore(1);

    /**
     * Production wiring over the fair scheduler.
     *
     * @param panels the player's own panels, the only source of campaign facts
     * @param jdbc shared JDBC access
     * @param context reader of the phrases an answer must not repeat
     * @param glossaries terminology of the pinned pack
     * @param port asked for its readiness only; tasks go through the scheduler
     * @param scheduler the installation's fair scheduler
     * @param environment source of {@code engine.guide.*}
     * @throws IllegalArgumentException for an invalid setting or an incomplete help document, failing startup
     */
    @Autowired
    public GuideService(PlayPanels panels, JdbcTemplate jdbc, ContextAssembler context, PackGlossaries glossaries,
            NarrationTaskPort port, InferenceScheduler scheduler, Environment environment) {
        this(panels, jdbc, context, glossaries, port, new ContractRunner(scheduler, Clock.systemUTC()),
                GuideSettings.from(environment));
    }

    /**
     * Explicit runner and settings, for suites that put a scripted port behind a real scheduler.
     *
     * @param runner contract runner over the fair scheduler
     * @param settings validated settings
     */
    public GuideService(PlayPanels panels, JdbcTemplate jdbc, ContextAssembler context, PackGlossaries glossaries,
            NarrationTaskPort port, ContractRunner runner, GuideSettings settings) {
        this.panels = Objects.requireNonNull(panels, "panels");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.context = Objects.requireNonNull(context, "context");
        this.glossaries = Objects.requireNonNull(glossaries, "glossaries");
        this.port = Objects.requireNonNull(port, "port");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** Whether a question can get a written answer. */
    public enum Answers {
        /** A written answer may be requested now. */
        ENABLED,
        /** The settings offer no written answer. */
        DISABLED,
        /** The settings offer one, but this save or the runtime cannot give it now. */
        UNAVAILABLE;

        /** @return the lowercase name used in replies */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What a question got. */
    public enum Outcome {
        /** A written answer, and the matching entries. */
        ANSWERED,
        /** The matching entries only. */
        HELP,
        /** The matching entries only, because another question is still being answered. */
        BUSY;

        /** @return the lowercase name used in replies */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Something an answer names.
     *
     * @param id identity of an entry, or of an action the player could take
     * @param label what to show for it
     */
    public record Source(String id, String label) { }

    /**
     * A validated written answer.
     *
     * @param text plain text
     * @param uncertain true when the answer says so, or when it rests on no entry
     * @param sources the entries it rests on
     * @param suggestions actions the player could take; naming one submits nothing
     */
    public record Answer(String text, boolean uncertain, List<Source> sources, List<Source> suggestions) {
        /** Freeze the lists. */
        public Answer {
            sources = List.copyOf(sources);
            suggestions = List.copyOf(suggestions);
        }
    }

    /**
     * The reply to one question.
     *
     * @param scope campaign and the revision the entries describe
     * @param outcome what the question got
     * @param answer the written answer, or null unless the outcome is {@link Outcome#ANSWERED}
     * @param matches the matching entries, topics first among equals
     */
    public record Reply(PlayPanels.Scope scope, Outcome outcome, Answer answer, List<GuideKnowledge.Entry> matches) { }

    /**
     * What the help section shows before any question.
     *
     * @param scope campaign and its revision
     * @param locale language of the topics: the campaign's narrative language, as in the panels
     * @param mode what the section offers
     * @param answers whether a written answer can be requested
     * @param topics the built-in topics, none when the mode is {@link GuideSettings.Mode#OFF}
     */
    public record View(PlayPanels.Scope scope, String locale, GuideSettings.Mode mode, Answers answers,
            List<GuideKnowledge.Entry> topics) { }

    /**
     * Read the help section of one owned campaign. Must be called outside a transaction.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @return topics and what may be asked
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public View view(UUID owner, UUID adventure, UUID campaign) {
        var shown = panels.read(owner, adventure, campaign, null, 1);
        var topics = settings.mode() == GuideSettings.Mode.OFF ? List.<GuideKnowledge.Entry>of()
                : help.topics(SupportedLocale.fromTag(shown.locale()));
        Answers answers = settings.mode() != GuideSettings.Mode.AI ? Answers.DISABLED
                : answerable(shown) ? Answers.ENABLED : Answers.UNAVAILABLE;
        return new View(shown.scope(), shown.locale(), settings.mode(), answers, topics);
    }

    /**
     * Answer one question. Must be called outside a transaction. In {@link GuideSettings.Mode#AI} it waits for at most the
     * configured budget plus {@link #WAIT_MARGIN}; otherwise it only reads.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param question the player's words, as {@link #question} accepts them
     * @return the matching entries, and a written answer when there is a valid one
     * @throws IllegalArgumentException for a question {@link #question} refuses
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope, or when the help is off
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Reply ask(UUID owner, UUID adventure, UUID campaign, String question) {
        String asked = question(question);
        if (settings.mode() == GuideSettings.Mode.OFF) {
            throw new PlayPanels.ScopeUnavailable();
        }
        var shown = panels.read(owner, adventure, campaign, null, 1);
        var locale = SupportedLocale.fromTag(shown.locale());
        var topics = help.topics(locale);
        var facts = GuideKnowledge.facts(help, shown, locale);
        var entries = new ArrayList<>(topics);
        entries.addAll(facts);
        var matches = GuideKnowledge.match(help, asked, entries, GuideKnowledge.MAX_MATCHES);
        if (settings.mode() != GuideSettings.Mode.AI || !answerable(shown)) {
            return new Reply(shown.scope(), Outcome.HELP, null, matches);
        }
        if (!one.tryAcquire()) {
            return new Reply(shown.scope(), Outcome.BUSY, null, matches);
        }
        try {
            Answer answer = answer(shown, locale, asked,
                    GuideKnowledge.select(matches, topics, facts, shown, GuideContext.MAX_KNOWLEDGE));
            return new Reply(shown.scope(), answer == null ? Outcome.HELP : Outcome.ANSWERED, answer, matches);
        } finally {
            one.release();
        }
    }

    /**
     * Check a question before anything reads it.
     *
     * @param text the player's words
     * @return the words without surrounding space
     * @throws IllegalArgumentException when they are missing, blank, longer than {@link #MAX_QUESTION}, or contain a control
     *         character or half of a surrogate pair; the message never quotes them
     */
    public static String question(String text) {
        String words = text == null ? "" : text.strip();
        if (words.isEmpty() || words.length() > MAX_QUESTION || words.codePoints().anyMatch(point ->
                Character.isISOControl(point) || Character.getType(point) == Character.SURROGATE)) {
            throw new IllegalArgumentException("a question is one line of 1 to " + MAX_QUESTION + " characters");
        }
        return words;
    }

    /** Whether this save has a character to answer for and the runtime accepts tasks or is about to. */
    private boolean answerable(PlayPanels.Panels shown) {
        var state = port.status().state();
        return shown.character() != null && (state == RuntimeStatus.State.READY || state == RuntimeStatus.State.STARTING);
    }

    /** Ask for one written answer from the selected entries; null when there is none to show. */
    private Answer answer(PlayPanels.Panels shown, SupportedLocale locale, String question,
            List<GuideKnowledge.Entry> knowledge) {
        UUID campaign = shown.scope().campaignId();
        var before = stamp(campaign);
        long revision = shown.scope().stateRevision();
        if (before.revision() != revision || before.locale() != locale) {
            // The campaign moved on between the two reads, so the entries describe an older state.
            return null;
        }
        var binding = new TaskBinding(UUID.randomUUID(), shown.scope().adventureId(), campaign, before.generation(), revision,
                locale, before.localeRevision(), before.glossaryRevision(), before.packHash(), POLICY_HASH);
        var actions = actions(shown, locale, before.exploring());
        ContractCall<GuideProposal> call;
        try {
            var input = new GuideContext(binding, SUBJECT, new GuideContext.Persona(help.label(locale, "guide.name"), SENSES),
                    new PublicFact(QUESTION, question),
                    knowledge.stream().map(entry -> new PublicFact(entry.id(), entry.statement())).toList(), actions,
                    glossary(shown.scope(), locale, knowledge),
                    new DisclosureGuard(context.withheldPhrases(campaign, shown.character().actorId())));
            call = runner.start(contract, input, settings.slot(), settings.budget());
        } catch (IllegalArgumentException | IllegalStateException unusable) {
            // Content the contract cannot carry, or knowledge beyond its bound: an answer without its guard is no option.
            return null;
        }
        var outcome = await(call, binding);
        if (!(outcome instanceof ContractOutcome.Accepted<GuideProposal>)) {
            return null;
        }
        var after = stamp(campaign);
        if (after.generation() != binding.campaignGeneration()
                || !binding.presentationCurrent(after.locale(), after.localeRevision(), after.glossaryRevision())) {
            return null;
        }
        return switch (GuideFallback.decide(outcome, after.revision())) {
            case GuideFallback.Decision.Shown given -> written(given.answer(), knowledge, actions);
            case GuideFallback.Decision.Silent silent -> null;
        };
    }

    /** Name what the validated identities stand for. The question itself is no source the player needs to see. */
    private static Answer written(GuideProposal.Answered given, List<GuideKnowledge.Entry> knowledge, List<PublicFact> actions) {
        var labels = new LinkedHashMap<String, String>();
        knowledge.forEach(entry -> labels.put(entry.id(), entry.label()));
        actions.forEach(action -> labels.put(action.id(), action.text()));
        var sources = given.references().stream().filter(id -> !id.equals(QUESTION))
                .map(id -> new Source(id, labels.get(id))).toList();
        var suggestions = given.suggestions().stream().map(id -> new Source(id, labels.get(id))).toList();
        return new Answer(given.answer(), given.uncertain() || sources.isEmpty(), sources, suggestions);
    }

    /** What the player can do now, from a fixed list. Each is the ordinary control of the page, never a command. */
    private List<PublicFact> actions(PlayPanels.Panels shown, SupportedLocale locale, boolean exploring) {
        var offered = new ArrayList<String>();
        if (shown.contentAvailable()) {
            // A playthrough without its content is paused, and then nothing can be said or fought.
            offered.addAll(exploring ? List.of("talk", "look-for-fights") : List.of("combat-panel"));
        }
        if (!shown.quests().isEmpty()) {
            offered.add("read-quests");
        }
        if (!shown.knowledge().discoveries().isEmpty() || !shown.knowledge().promises().isEmpty()) {
            offered.add("read-knowledge");
        }
        return offered.stream().map(name -> new PublicFact("action:" + name, help.label(locale, "action." + name))).toList();
    }

    /** Terminology of the definitions the entries name; without loadable content there is none. */
    private List<GlossaryTerm> glossary(PlayPanels.Scope scope, SupportedLocale locale, List<GuideKnowledge.Entry> knowledge) {
        var definitions = knowledge.stream().map(GuideKnowledge.Entry::definition).filter(Objects::nonNull).distinct().toList();
        return glossaries.bind(scope.adventureId(), scope.contentRevisionId(), locale, definitions)
                .orElse(Map.<String, List<GlossaryTerm>>of()).values().stream().flatMap(List::stream).limit(MAX_GLOSSARY)
                .toList();
    }

    /** Wait for the outcome; an expired or interrupted wait cancels the call and counts as not completed. */
    private ContractOutcome<GuideProposal> await(ContractCall<GuideProposal> call, TaskBinding binding) {
        try {
            return call.outcome().toCompletableFuture().get(settings.budget().plus(WAIT_MARGIN).toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            call.cancel();
        } catch (InterruptedException interrupted) {
            call.cancel();
            Thread.currentThread().interrupt();
        } catch (ExecutionException impossible) {
            // The outcome stage never completes exceptionally; treat a violation as a failed turn.
        }
        return new ContractOutcome.NotCompleted<>(TaskResult.Status.TIMED_OUT, "wait-expired", binding, List.of());
    }

    /** What decides whether an answer still belongs to the campaign, read in one statement. */
    private record Stamp(long revision, long generation, boolean exploring, String packHash, SupportedLocale locale,
            long localeRevision, long glossaryRevision) { }

    /** Read the campaign's current stamp; the caller has already authorized the scope. */
    private Stamp stamp(UUID campaign) {
        return jdbc.query("select c.state_revision, c.recovery_generation, c.mode = 'EXPLORATION', r.content_hash, "
                + "coalesce(p.narrative_locale, w.source_locale), coalesce(p.locale_revision, 0), "
                + "coalesce(p.glossary_revision, 0) from campaign c join content_revision r on r.id = c.content_revision_id "
                + "join adventure_workspace w on w.id = c.adventure_id left join presentation_campaign_settings p "
                + "on p.campaign_id = c.id where c.id = ?", (row, index) -> new Stamp(row.getLong(1), row.getLong(2),
                        row.getBoolean(3), row.getString(4), SupportedLocale.fromTag(row.getString(5)), row.getLong(6),
                        row.getLong(7)), campaign).stream().findFirst().orElseThrow(PlayPanels.ScopeUnavailable::new);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
