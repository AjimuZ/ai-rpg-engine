package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The memories of one narration (P22.3, ADR 0074): chooses which earlier things the player's words and the people involved call
 * back, and words them as background facts. Pure functions; {@link RecallReader} has already limited every candidate to what
 * the player may know.
 *
 * <p><b>What a clue is worth.</b> A clue is a word of the player, in its stemmed form, or a person involved now. It counts by
 * how rare it is among the earlier scenes: the logarithm of all searched scenes over the scenes that have it. A clue that more
 * than one scene in {@value #COMMON} has is worth nothing, so a companion who is always there calls nothing back and somebody met
 * once does. A memory is relevant when all its clues came together on at most one occasion for every {@value #RARE} scenes, so the
 * words of a habitual phrase, each of them rather rare, call nothing back. An occasion is one conversation, not one line of it:
 * otherwise a matter discussed for six lines would pass for a habit. Scenes worth less than half of the best match are dropped;
 * promises and facts are few and stay.
 *
 * <p><b>Order.</b> The best match, of equal ones the oldest; then the best match of the other sort, a record beside a scene or a
 * scene beside a record; then the first thing the people call for by themselves (where somebody named was last seen, a broken
 * promise, the last meeting); then the origin; then the rest. The origin is the oldest relevant scene with a person who is a clue
 * worth something, or else the oldest scene of all: a question asked again matches its first asking better than what it asks
 * about, which must not be lost for that. At most {@value #MAX_MEMORIES} are told. Scenes within {@value #NEAR} commits of a
 * scene already taken are the same scene.
 *
 * <p><b>Numbers.</b> A digit in a fact is a digit the prose may state. The days and the quoted words are told as they are, and the
 * block says in words, never with a count, that more was found.
 */
final class Recall {
    /** Most memories told in one narration. */
    static final int MAX_MEMORIES = 4;
    /** Rendered size of the whole block: 800 tokens at the estimator's two bytes a token. */
    static final int MAX_BYTES = 1_600;
    /** The latest commits, the narrated one included, that are not recalled: the narrator's conversation still has them. */
    static final int FRESH = 10;
    /** Scenes this many commits apart or closer are one scene. */
    static final int NEAR = 3;
    /** Most commits one occasion spans: somebody who is there at every step is a new occasion after each of these stretches. */
    static final int OCCASION = 10;
    /** A clue that more than one scene in this many has says nothing about any of them. */
    static final int COMMON = 2;
    /** There may be one occasion with all the clues of a memory for every this many scenes. */
    static final int RARE = 16;
    /** Longest quotation of what the player said, and of what was told, for the best scene. */
    static final int MAX_SAID = 160;
    static final int MAX_TOLD = 400;
    /** The same two limits for every other scene, and for the best one when the longer form does not fit. */
    static final int SHORT_SAID = 80;
    static final int SHORT_TOLD = 140;
    /** Most people a scene names as having been there. */
    static final int MAX_THERE = 3;
    /** Start of a clue that is a person's identity; a stemmed word never contains a colon. */
    static final String PERSON = "person:";
    /** Identity of the fact that says more was found. */
    static final String MORE = "recall.more";
    /** Absorbs the rounding of the logarithms when a worth is exactly at the limit. */
    private static final double ROUNDING = 1e-9;
    /** Small words of names, English and Italian, that name nobody although they may start a sentence with a capital. */
    private static final Set<String> SMALL = Set.of("the", "and", "for", "from", "with", "gli", "uno", "una", "del", "dello", "della",
            "dell", "dei", "degli", "delle", "dal", "dallo", "dalla", "dall", "dai", "dagli", "dalle", "con", "per");
    private static final Pattern NOT_A_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?…][\"”»’')]?)\\s+");
    /**
     * Words that greet, thank or ask and never say what about. They are rare in prose, so rarity alone would trust them most. Every
     * learned name is a statement with "called" ("si chiama"), so that word would call them all back.
     */
    private static final Set<String> EMPTY_EN = Set.of("good", "hello", "hi", "hey", "morning", "evening", "thanks", "thank",
            "please", "welcome", "sorry", "yes", "remember", "remembered", "recall", "forget", "forgot", "forgotten", "say",
            "says", "said", "tell", "told", "know", "knew", "think", "thought", "ask", "asked", "talk", "talked", "speak",
            "spoke", "spoken", "see", "saw", "seen", "hear", "heard", "want", "wanted", "happen", "happened", "become",
            "became", "call", "called", "name", "names", "named");
    private static final Set<String> EMPTY_IT = Set.of("buon", "buona", "buongiorno", "buonasera", "buonanotte", "giorno", "sera",
            "ciao", "salve", "grazie", "prego", "favore", "scusa", "scusi", "ricordi", "ricorda", "ricordo", "ricordate",
            "ricordare", "dimentica", "dimenticato", "detto", "dice", "dici", "dire", "dimmi", "dirmi", "sai", "sapere",
            "sapevi", "penso", "pensi", "pensa", "pensare", "chiedo", "chiedi", "chiesto", "chiedere", "parlo", "parli",
            "parla", "parlato", "parlare", "vedi", "vede", "visto", "vedere", "sentito", "sentire", "voglio", "vuoi",
            "vorrei", "succede", "successo", "accaduto", "diventato",
            "chiama", "chiami", "chiamano", "chiamato", "chiamata", "chiamare", "nome", "nomi");

    /** Pure functions only. */
    private Recall() {
    }

    /** What a memory is. */
    enum Kind {
        /** An earlier operation: what the player said and what was told. */
        SCENE,
        /** A commitment the player is party to. */
        PROMISE,
        /** A statement the player holds or everybody knows. */
        FACT,
        /** Where a person was last seen. */
        SIGHTING
    }

    /**
     * Something that could be recalled.
     *
     * @param kind what it is
     * @param key its identity among its kind
     * @param revision commit it comes from
     * @param clues the player's words and the people involved now that it has
     */
    record Candidate(Kind kind, String key, long revision, Set<String> clues) {
        /** Freeze the clues. */
        Candidate {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(key, "key");
            clues = Set.copyOf(clues);
        }
    }

    /**
     * One earlier scene with something to quote.
     *
     * @param revision commit it comes from
     * @param clues the clues it has, possibly none; the reader still adds to them while it searches
     */
    record Found(long revision, Set<String> clues) {
    }

    /**
     * What each clue is worth; see the class description.
     *
     * @param having every earlier scene that has any clue, in the order of the campaign
     * @param counts earlier scenes that have the clue
     * @param scenes earlier scenes searched, at least {@value #RARE} so that a short campaign can recall too
     */
    record Worth(List<Found> having, Map<String, Integer> counts, int scenes) {
        /**
         * Count the clues of every searched scene.
         *
         * @param searched every scene, in any order; most have no clue
         */
        static Worth over(Collection<Found> searched) {
            var counts = new HashMap<String, Integer>();
            searched.forEach(found -> found.clues().forEach(clue -> counts.merge(clue, 1, Integer::sum)));
            return new Worth(searched.stream().filter(found -> !found.clues().isEmpty())
                    .sorted(Comparator.comparingLong(Found::revision)).toList(), counts, Math.max(RARE, searched.size()));
        }

        /** @return the worth of some clues together, zero without any telling one */
        double of(Set<String> clues) {
            double worth = 0;
            // In a fixed order, because adding the same logarithms in another order can round to another sum.
            for (String clue : clues.stream().sorted().toList()) {
                int count = Math.max(1, counts.getOrDefault(clue, 0));
                worth += (long) count * COMMON > scenes ? 0 : Math.log((double) scenes / count);
            }
            return worth;
        }

        /** @return whether the clues that are worth something are seldom found together; false without any */
        boolean rare(Set<String> clues) {
            var telling = clues.stream().filter(clue -> of(Set.of(clue)) > 0).collect(Collectors.toSet());
            return !telling.isEmpty() && Math.max(1, occasions(telling)) * RARE <= scenes;
        }

        /** Conversations, not lines, in which the clues came together; see {@link #NEAR} and {@link #OCCASION}. */
        private long occasions(Set<String> together) {
            long occasions = 0;
            long first = 0;
            long last = 0;
            for (Found scene : having) {
                if (scene.clues().containsAll(together)) {
                    if (occasions == 0 || scene.revision() - last > NEAR || scene.revision() - first >= OCCASION) {
                        occasions++;
                        first = scene.revision();
                    }
                    last = scene.revision();
                }
            }
            return occasions;
        }

        /** @return whether one of the clues is a person and worth something */
        boolean personal(Set<String> clues) {
            return clues.stream().anyMatch(clue -> clue.startsWith(PERSON) && of(Set.of(clue)) > 0);
        }
    }

    /**
     * Put the candidates in the order they are told.
     *
     * @param matches candidates found by their clues, in any order
     * @param called candidates the people call for by themselves, the most important first
     * @param worth what the clues are worth
     * @return every relevant memory once; the caller tells the first {@value #MAX_MEMORIES}
     */
    static List<Candidate> order(List<Candidate> matches, List<Candidate> called, Worth worth) {
        var relevant = matches.stream().filter(match -> worth.rare(match.clues()))
                .sorted(Comparator.comparingDouble((Candidate match) -> -worth.of(match.clues()))
                        .thenComparingLong(Candidate::revision).thenComparing(Candidate::kind)
                        .thenComparing(Candidate::key)).toList();
        double least = relevant.isEmpty() ? 0 : worth.of(relevant.getFirst().clues()) / 2 - ROUNDING;
        var strong = relevant.stream().filter(match -> match.kind() != Kind.SCENE || worth.of(match.clues()) >= least).toList();
        var wanted = new ArrayList<Candidate>(strong.stream().limit(1).toList());
        strong.stream().filter(match -> (match.kind() == Kind.SCENE) != (strong.getFirst().kind() == Kind.SCENE)).findFirst()
                .ifPresent(wanted::add);
        called.stream().limit(1).forEach(wanted::add);
        oldestScene(relevant.stream().filter(match -> worth.personal(match.clues())).toList())
                .or(() -> oldestScene(strong)).ifPresent(wanted::add);
        wanted.addAll(called);
        wanted.addAll(strong);
        var ordered = new ArrayList<Candidate>();
        for (Candidate next : wanted) {
            if (ordered.stream().noneMatch(taken -> same(taken, next))) {
                ordered.add(next);
            }
        }
        return List.copyOf(ordered);
    }

    /** The scene that comes first in the campaign. */
    private static Optional<Candidate> oldestScene(List<Candidate> candidates) {
        return candidates.stream().filter(candidate -> candidate.kind() == Kind.SCENE)
                .min(Comparator.comparingLong(Candidate::revision));
    }

    /** The same record, or two moments of one scene. */
    private static boolean same(Candidate one, Candidate other) {
        return one.kind() == other.kind() && (one.key().equals(other.key())
                || one.kind() == Kind.SCENE && Math.abs(one.revision() - other.revision()) <= NEAR);
    }

    /**
     * Find the known people the player's words name. A whole name counts in any case. One part of a longer name counts when it is
     * written with its capital and no other known person has it, so "Captain" alone names nobody among two captains. An article or
     * a preposition never does, so a sentence that starts with "The" does not name the Ferryman.
     *
     * @param words what the player said
     * @param known names of the people the player knows
     * @return who is named, in the order of {@code known}
     */
    static Set<UUID> named(String words, Map<UUID, String> known) {
        var said = tokens(words);
        var folded = said.stream().map(Recall::fold).toList();
        var owners = new HashMap<String, Set<UUID>>();
        known.forEach((person, name) -> tokens(name).forEach(part ->
                owners.computeIfAbsent(fold(part), key -> new HashSet<>()).add(person)));
        var named = new LinkedHashSet<UUID>();
        known.forEach((person, name) -> {
            var parts = tokens(name);
            boolean whole = !parts.isEmpty()
                    && Collections.indexOfSubList(folded, parts.stream().map(Recall::fold).toList()) >= 0;
            if (whole || parts.stream().anyMatch(part -> part.length() > 2 && !SMALL.contains(fold(part))
                    && Character.isUpperCase(part.codePointAt(0)) && owners.get(fold(part)).size() == 1
                    && said.contains(part))) {
                named.add(person);
            }
        });
        return named;
    }

    /**
     * Leave out the words that only greet, thank or ask.
     *
     * @param words what the player said
     * @param locale language of the campaign
     * @return the other words in order, possibly none
     */
    static String topic(String words, SupportedLocale locale) {
        var empty = locale == SupportedLocale.IT ? EMPTY_IT : EMPTY_EN;
        return tokens(words).stream().filter(word -> !empty.contains(fold(word))).collect(Collectors.joining(" "));
    }

    /** @return the words of a text without punctuation, in order */
    private static List<String> tokens(String text) {
        return NOT_A_WORD.splitAsStream(text).filter(word -> !word.isEmpty()).toList();
    }

    /** @return the word in lower case */
    private static String fold(String word) {
        return word.toLowerCase(Locale.ROOT);
    }

    /**
     * One sentence of an earlier scene.
     *
     * @param speaker name of the character who says it, or null for the narrator's prose and for the player's own words
     * @param text the sentence as one line
     * @param words the player's present words it shares
     */
    record Sentence(String speaker, String text, Set<String> words) {
    }

    /**
     * Cut a text into sentences.
     *
     * @param text one line, or null
     * @return its sentences in order, none for a missing text
     */
    static List<String> sentences(String text) {
        return text == null ? List.of() : SENTENCE_END.splitAsStream(text).filter(part -> !part.isBlank()).toList();
    }

    /** A memory ready to be worded. */
    sealed interface Memory permits Scene, Promise, Fact, Sighting {
    }

    /**
     * An earlier scene.
     *
     * @param day world day
     * @param listener whom the player spoke to, or null when the player did not speak
     * @param there names of others who are present now and were there then, as they remember it themselves (P22.6-B)
     * @param said what the player said, by sentence
     * @param told what was told, by sentence; empty when the scene has no narration
     * @param toldIn language of what was told, or null without it
     */
    record Scene(long day, String listener, List<String> there, List<Sentence> said, List<Sentence> told, SupportedLocale toldIn)
            implements Memory {
    }

    /**
     * A commitment of the player.
     *
     * @param day world day it was made
     * @param kind what was made
     * @param debtor name of who owes it
     * @param creditor name of who it is owed to
     * @param terms its exact wording
     * @param status how it stands
     * @param endedDay world day it ended, or null while it is open
     */
    record Promise(long day, CommitmentKind kind, String debtor, String creditor, Text terms, CommitmentStatus status,
            Long endedDay) implements Memory {
    }

    /**
     * Something the player holds.
     *
     * @param stance how firmly, or null for common knowledge
     * @param statement its wording
     */
    record Fact(Stance stance, Text statement) implements Memory {
    }

    /**
     * Where a person was last seen.
     *
     * @param person name
     * @param place public name of the place
     * @param day world day
     * @param reported whether somebody told the player instead of the player seeing it
     * @param absentDay world day the player looked there again in vain, or null
     */
    record Sighting(String person, Text place, long day, boolean reported, Long absentDay) implements Memory {
    }

    /**
     * Word the block.
     *
     * @param locale language of the narration
     * @param player name of the player's character
     * @param memories what to tell, the most important first
     * @param more whether more relevant memories were found than {@code memories} has
     * @param worth what the clues are worth, which decides where a quotation starts
     * @return the facts, identities starting with {@code recall.}, within {@value #MAX_BYTES} bytes
     */
    static List<PublicFact> facts(SupportedLocale locale, String player, List<Memory> memories, boolean more, Worth worth) {
        boolean it = locale == SupportedLocale.IT;
        var rest = new PublicFact(MORE, it ? "Esistono altri ricordi collegati che non compaiono qui."
                : "There are other related memories that are not listed here.");
        String name = SceneCard.shorten(player, SceneCard.MAX_LABEL);
        // The closing remark keeps its room, because whether it is needed is known only at the end.
        int left = MAX_BYTES - SceneCard.cost(rest.id(), rest.text());
        boolean quoted = false;
        boolean dropped = more;
        var facts = new ArrayList<PublicFact>();
        for (Memory memory : memories) {
            String id = "recall." + (facts.size() + 1);
            // The longer form belongs to the first scene with a narration; one that has only the player's words costs little.
            boolean longer = memory instanceof Scene && !quoted;
            String text = longer ? word(memory, locale, name, worth, true) : null;
            if (text == null || SceneCard.cost(id, text) > left) {
                text = word(memory, locale, name, worth, false);
            }
            if (SceneCard.cost(id, text) > left) {
                dropped = true;
                continue;
            }
            quoted |= memory instanceof Scene scene && !scene.told().isEmpty();
            left -= SceneCard.cost(id, text);
            facts.add(new PublicFact(id, text));
        }
        if (dropped && !facts.isEmpty()) {
            facts.add(rest);
        }
        return List.copyOf(facts);
    }

    /** One memory as one line. */
    private static String word(Memory memory, SupportedLocale locale, String player, Worth worth, boolean full) {
        boolean it = locale == SupportedLocale.IT;
        return switch (memory) {
            case Scene scene -> scene(scene, locale, player, worth, full);
            case Promise promise -> promise(promise, locale);
            case Fact fact -> held(fact.stance(), player, it) + SceneCard.foreign(fact.statement(), locale) + ": \""
                    + SceneCard.shorten(fact.statement().value(), SceneCard.MAX_TERMS) + "\".";
            case Sighting seen -> {
                String person = SceneCard.shorten(seen.person(), SceneCard.MAX_LABEL);
                String place = SceneCard.shorten(seen.place().value(), SceneCard.MAX_LABEL)
                        + SceneCard.foreign(seen.place(), locale);
                String where = seen.reported()
                        ? it ? "Ultimo luogo riferito a " + player + " per " + person
                                : "Last place where " + player + " was told " + person + " was"
                        : it ? "Ultimo luogo in cui " + player + " ha visto " + person
                                : "Last place where " + player + " saw " + person;
                yield where + ": " + place + (it ? ", giorno " : ", day ") + seen.day() + "."
                        + (seen.absentDay() == null ? "" : it
                                ? " Il giorno " + seen.absentDay() + " " + person + " non era in quel luogo."
                                : " On day " + seen.absentDay() + " " + person + " was not there.");
            }
        };
    }

    /** What the player said, who else was there and what was told then, quoted around the sentences that share most. */
    private static String scene(Scene scene, SupportedLocale locale, String player, Worth worth, boolean full) {
        boolean it = locale == SupportedLocale.IT;
        var line = new StringBuilder(it ? "Ricordo del giorno " : "Memory of day ").append(scene.day()).append('.');
        if (!scene.said().isEmpty() && scene.listener() != null) {
            line.append(' ').append(player).append(it ? " a " : " to ")
                    .append(SceneCard.shorten(scene.listener(), SceneCard.MAX_LABEL)).append(": \"")
                    .append(quote(scene.said(), worth, full ? MAX_SAID : SHORT_SAID)).append("\".");
        }
        if (!scene.there().isEmpty()) {
            line.append(it ? " Tra i presenti di allora: " : " Among those present then: ").append(scene.there().stream()
                    .limit(MAX_THERE).map(name -> SceneCard.shorten(name, SceneCard.MAX_LABEL)).collect(Collectors.joining(", ")))
                    .append('.');
        }
        if (!scene.told().isEmpty()) {
            String told = quote(scene.told(), worth, full ? MAX_TOLD : SHORT_TOLD);
            line.append(it ? " Racconto di allora" : " As told then")
                    .append(SceneCard.foreign(new Text(told, scene.toldIn()), locale)).append(": \"").append(told).append("\".");
        }
        return line.toString();
    }

    /** One commitment with its exact wording and how it ended. */
    private static String promise(Promise promise, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        String debtor = SceneCard.shorten(promise.debtor(), SceneCard.MAX_LABEL);
        String creditor = SceneCard.shorten(promise.creditor(), SceneCard.MAX_LABEL);
        String made = switch (promise.kind()) {
            case PROMISE -> it ? "promessa di " + debtor + " a " + creditor : "promise of " + debtor + " to " + creditor;
            case OBLIGATION -> it ? "obbligo di " + debtor + " verso " + creditor
                    : "obligation of " + debtor + " to " + creditor;
            case AGREEMENT -> it ? "accordo tra " + debtor + " e " + creditor
                    : "agreement between " + debtor + " and " + creditor;
        };
        String end = switch (promise.status()) {
            case OPEN -> it ? "Esito: ancora in sospeso." : "Outcome: still open.";
            case FULFILLED -> it ? "Esito, giorno " + promise.endedDay() + ": parola mantenuta."
                    : "Outcome, day " + promise.endedDay() + ": kept.";
            case BROKEN -> it ? "Esito, giorno " + promise.endedDay() + ": parola non mantenuta."
                    : "Outcome, day " + promise.endedDay() + ": broken.";
            case RELEASED -> it ? "Esito, giorno " + promise.endedDay() + ": impegno sciolto."
                    : "Outcome, day " + promise.endedDay() + ": released.";
        };
        return (it ? "Ricordo del giorno " : "Memory of day ") + promise.day() + ": " + made
                + SceneCard.foreign(promise.terms(), locale) + ": \""
                + SceneCard.shorten(promise.terms().value(), SceneCard.MAX_TERMS) + "\". " + end;
    }

    /** How the player holds a statement; only what is known is told as known. */
    private static String held(Stance stance, String player, boolean it) {
        if (stance == null) {
            return it ? "Risaputo" : "Common knowledge";
        }
        return switch (stance) {
            case KNOWS -> it ? player + " sa" : player + " knows";
            case BELIEVES -> it ? player + " crede, e può sbagliare" : player + " believes, and may be wrong";
            case RUMORED -> it ? "Voce giunta a " + player : "Rumor that reached " + player;
            case SUSPECTS -> it ? player + " sospetta" : player + " suspects";
            case DOUBTS -> it ? player + " dubita" : player + " doubts";
        };
    }

    /**
     * Quote whole sentences in their order: the one that shares most first, then those after it and those before it while they
     * fit. One sentence that is too long alone is cut at a word and marked.
     *
     * @param sentences at least one sentence
     * @param worth what the shared words are worth
     * @param max most characters of the result
     * @return the quotation; a character's own words follow its name
     */
    static String quote(List<Sentence> sentences, Worth worth, int max) {
        int from = 0;
        for (int index = 1; index < sentences.size(); index++) {
            if (worth.of(sentences.get(index).words()) > worth.of(sentences.get(from).words()) + ROUNDING) {
                from = index;
            }
        }
        int to = from + 1;
        while (to < sentences.size() && joined(sentences.subList(from, to + 1)).length() <= max) {
            to++;
        }
        while (from > 0 && joined(sentences.subList(from - 1, to)).length() <= max) {
            from--;
        }
        return SceneCard.shorten(joined(sentences.subList(from, to)), max);
    }

    /** Join sentences, giving each run of one character's words its name and its own quotation marks. */
    private static String joined(List<Sentence> sentences) {
        var runs = new ArrayList<String>();
        for (int start = 0; start < sentences.size(); ) {
            String speaker = sentences.get(start).speaker();
            int end = start + 1;
            while (end < sentences.size() && Objects.equals(sentences.get(end).speaker(), speaker)) {
                end++;
            }
            String run = sentences.subList(start, end).stream().map(Sentence::text).collect(Collectors.joining(" "));
            runs.add(speaker == null ? run : speaker + ": “" + run + "”");
            start = end;
        }
        return String.join(" ", runs);
    }
}
