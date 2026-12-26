package org.rpgengine.guide;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldClock;

/**
 * What the in-game help can say about one playthrough, and which of it answers a question (P15.3-B). Pure and deterministic.
 *
 * <p><b>Only what the player already sees.</b> The single source is {@link PlayPanels.Panels}, which leaves out undiscovered and
 * secret quests, internal events and hidden truth. A discovery is worded with the stance the character holds, so a rumor is never
 * presented as a fact. Identities are synthetic and stable within one reply, because a definition's qualified ID is not a valid
 * reference.
 *
 * <p><b>Matching</b> compares words, not meaning: accents and case are folded, short and common words are dropped, and two words
 * are equal when they share at least {@value #STEM} letters and neither goes on for more than {@value #ENDING} more, so an
 * Italian plural finds its singular. It may find nothing, and never guesses.
 */
public final class GuideKnowledge {
    /** Longest entry text; a longer one is cut at a word. It is also the longest fact an inference task accepts. */
    static final int MAX_TEXT = 1000;
    /** Most entries a question returns. */
    public static final int MAX_MATCHES = 5;
    /** Beginning of a discovery's identity. */
    private static final String DISCOVERY = "discovery:";
    /** Quests the player can still do something about. */
    private static final Set<String> OPEN = Set.of("active", "available");
    /** Shortest word that can say what a question is about. */
    private static final int SHORTEST = 3;
    /** Shortest shared beginning of two forms of one word. */
    static final int STEM = 5;
    /** Longest ending after the shared beginning. */
    static final int ENDING = 3;
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");

    /** Static entry points only. */
    private GuideKnowledge() { }

    /** Where an entry comes from. */
    public enum Kind {
        /** A built-in topic about how the game works. */
        TOPIC,
        /** Something the player's own panels show. */
        KNOWLEDGE;

        /** @return the lowercase name used in replies */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One thing the help can show.
     *
     * @param id stable reference: {@code topic:<id>}, or a kind of knowledge and its number or stored identity
     * @param kind where it comes from
     * @param title short name, or for a discovery the stance the character holds
     * @param text the statement, at most {@link #MAX_TEXT} characters
     * @param keywords further words that find it; never shown
     * @param definition content definition whose public name the title shows, or null; never shown
     */
    public record Entry(String id, Kind kind, String title, String text, List<String> keywords, String definition) {
        /** Freeze the keywords and require the parts. */
        public Entry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(text, "text");
            keywords = List.copyOf(keywords);
        }

        /** @return title and text as one statement, within {@link #MAX_TEXT}, for a reader that sees no separate title */
        public String statement() {
            return cut(title + ": " + text);
        }

        /** @return how to name the entry as a source: its title, or all of it for a discovery, whose title is only a stance */
        public String label() {
            return id.startsWith(DISCOVERY) ? statement() : title;
        }
    }

    /**
     * Word everything the player's panels show, in the order a player would look for it: place and time, what is coming, standing, quests,
     * discoveries, promises, then resources, conditions, abilities, items and what was left behind.
     *
     * @param help the wording
     * @param panels the player's panels
     * @param locale language of the wording; names and statements keep the language they are written in
     * @return the entries; empty names are replaced by the stable identifier, as the panels do
     */
    public static List<Entry> facts(GuideHelp help, PlayPanels.Panels panels, SupportedLocale locale) {
        var facts = new ArrayList<Entry>();
        if (panels.character() != null && panels.character().location() != null) {
            var place = panels.character().location();
            facts.add(entry(help, locale, "place:here", "place", help.label(locale, "place.title"),
                    help.label(locale, "place.text", "name", name(place.name(), place.id())),
                    definition(place.name(), place.id())));
        }
        var clock = panels.clock();
        facts.add(entry(help, locale, "clock:now", "clock", help.label(locale, "clock.title"),
                help.label(locale, "clock.text", "day", clock.day(), "time", time(clock.hour(), clock.minute()))
                        + (panels.calendar() == null ? "" : " " + panels.calendar().words() + "."), null));
        if (panels.coming() != null) {
            // The deadlines are told with the promises they belong to.
            int coming = 0;
            for (var event : panels.coming().events()) {
                facts.add(entry(help, locale, "coming:" + ++coming, "coming", event.name().text(),
                        help.label(locale, "coming.text", "day", event.clock().day(), "time", time(event.clock().hour(),
                                event.clock().minute())) + " " + event.calendar().words() + "."
                                + (event.place() == null ? "" : " " + help.label(locale, "coming.place", "name",
                                        name(event.place().name(), event.place().id()))), null));
            }
        }
        if (panels.advancement() != null) {
            var growth = panels.advancement();
            facts.add(entry(help, locale, "growth:now", "growth", help.label(locale, "growth.title"),
                    help.label(locale, "growth.text", "level", growth.level(), "experience", growth.experience(), "training",
                            growth.trainingPoints(), "attribute", growth.attributePoints()), null));
        }
        int number = 0;
        for (var quest : panels.quests()) {
            facts.add(entry(help, locale, "quest:" + ++number, "quest", name(quest.name(), quest.id()),
                    quest(help, locale, quest), definition(quest.name(), quest.id())));
        }
        for (var discovery : panels.knowledge().discoveries()) {
            facts.add(new Entry(DISCOVERY + discovery.claimId(), Kind.KNOWLEDGE,
                    help.label(locale, "stance." + discovery.stance()), cut(discovery.statement()), List.of(), null));
        }
        for (var promise : panels.knowledge().promises()) {
            facts.add(entry(help, locale, "promise:" + promise.commitmentId(), "promise",
                    promiseTitle(help, locale, promise), promiseText(help, locale, promise), null));
        }
        number = 0;
        for (var resource : panels.resources()) {
            facts.add(entry(help, locale, "resource:" + ++number, "resource", name(resource.name(), resource.key()),
                    help.label(locale, "resource.text", "current", resource.current(), "maximum", resource.maximum()),
                    definition(resource.name(), resource.key())));
        }
        number = 0;
        for (var condition : panels.conditions()) {
            facts.add(entry(help, locale, "condition:" + ++number, "condition", name(condition.name(), condition.id()),
                    help.label(locale, "condition.text", "stacks", condition.stacks(), "rounds", condition.remainingRounds()),
                    definition(condition.name(), condition.id())));
        }
        number = 0;
        for (var ability : panels.abilities()) {
            facts.add(entry(help, locale, "ability:" + ++number, "ability", name(ability.name(), ability.id()),
                    help.label(locale, "ability.text", "rank", ability.rank()), definition(ability.name(), ability.id())));
        }
        number = 0;
        for (var item : panels.inventory()) {
            facts.add(entry(help, locale, "item:" + ++number, "item", name(item.name(), item.definitionId()),
                    help.label(locale, item.wornIn() == null ? "item.text" : "item.worn", "quantity", item.quantity()),
                    definition(item.name(), item.definitionId())));
        }
        number = 0;
        for (var lot : panels.loot() == null ? List.<PlayPanels.Lot>of() : panels.loot()) {
            facts.add(entry(help, locale, "loot:" + ++number, "loot", name(lot.name(), lot.definitionId()),
                    lot.holder() == null ? help.label(locale, "loot.left", "quantity", lot.quantity())
                            : help.label(locale, "loot.text", "holder", lot.holder().text(), "quantity", lot.quantity()),
                    definition(lot.name(), lot.definitionId())));
        }
        return List.copyOf(facts);
    }

    /**
     * Find the entries a question is about. Each distinct question word counts three when an entry's title or keywords have it
     * and one when only its text does. The order is by total, then topics before knowledge, then as given.
     *
     * @param help the words that say nothing about a subject
     * @param question the player's question, in any supported language
     * @param entries the candidates
     * @param limit most entries to return
     * @return the entries with at least one word in common; empty when nothing matches
     */
    public static List<Entry> match(GuideHelp help, String question, List<Entry> entries, int limit) {
        var asked = new LinkedHashSet<>(fold(question));
        asked.removeIf(word -> word.length() < SHORTEST || help.stopWords().contains(word));
        record Scored(Entry entry, int score) { }
        var found = new ArrayList<Scored>();
        for (Entry entry : entries) {
            var names = new HashSet<>(fold(entry.title()));
            entry.keywords().forEach(keyword -> names.addAll(fold(keyword)));
            var text = new HashSet<>(fold(entry.text()));
            int score = 0;
            for (String word : asked) {
                score += contains(names, word) ? 3 : contains(text, word) ? 1 : 0;
            }
            if (score > 0) {
                found.add(new Scored(entry, score));
            }
        }
        // The sort is stable, so equal entries keep the order they were given in.
        found.sort(Comparator.comparingInt((Scored scored) -> -scored.score()).thenComparing(scored -> scored.entry().kind()));
        return found.stream().limit(limit).map(Scored::entry).toList();
    }

    /**
     * Choose what a written answer may rest on: the matches, then the place, the time, the open quests, every topic, the
     * discoveries and the promises, each once. Topics come early because a question may be about one without sharing a word
     * with it, which {@link #match} cannot see.
     *
     * @param matches the entries the question matched, best first
     * @param topics the built-in topics
     * @param facts what {@link #facts} returned for the same panels
     * @param panels the player's panels
     * @param limit most entries to return
     * @return the chosen entries, the most relevant first
     */
    static List<Entry> select(List<Entry> matches, List<Entry> topics, List<Entry> facts, PlayPanels.Panels panels, int limit) {
        var open = new HashSet<String>();
        for (int index = 0; index < panels.quests().size(); index++) {
            if (OPEN.contains(panels.quests().get(index).status())) {
                open.add("quest:" + (index + 1));
            }
        }
        var chosen = new LinkedHashMap<String, Entry>();
        matches.forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        facts.stream().filter(entry -> entry.id().equals("place:here") || entry.id().equals("clock:now"))
                .forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        facts.stream().filter(entry -> open.contains(entry.id())).forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        topics.forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        // The panels list the newest discovery and promise first.
        facts.stream().filter(entry -> entry.id().startsWith(DISCOVERY)).forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        facts.stream().filter(entry -> entry.id().startsWith("promise:")).forEach(entry -> chosen.putIfAbsent(entry.id(), entry));
        return chosen.values().stream().limit(limit).toList();
    }

    /**
     * Split text into comparable words: compatibility forms and accents removed, lower case, letters and digits only.
     *
     * @param text any text
     * @return the words in order; empty for text without letters or digits
     */
    static List<String> fold(String text) {
        String plain = MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);
        return SEPARATORS.splitAsStream(plain).filter(word -> !word.isEmpty()).toList();
    }

    /** Whether the words contain this one or another form of it. */
    private static boolean contains(Set<String> words, String word) {
        return words.contains(word) || words.stream().anyMatch(other -> sameStem(other, word));
    }

    /** Two forms of one word: a long enough shared beginning, and short endings after it. */
    private static boolean sameStem(String left, String right) {
        int shared = 0;
        int shorter = Math.min(left.length(), right.length());
        while (shared < shorter && left.charAt(shared) == right.charAt(shared)) {
            shared++;
        }
        return shared >= STEM && left.length() - shared <= ENDING && right.length() - shared <= ENDING;
    }

    /** Cut a text that is too long after its last whole word, or between two characters when it has no space. */
    static String cut(String text) {
        String whole = text.strip();
        if (whole.length() <= MAX_TEXT) {
            return whole;
        }
        int end = whole.lastIndexOf(' ', MAX_TEXT - 1);
        if (end <= 0) {
            end = MAX_TEXT - 1;
            if (Character.isHighSurrogate(whole.charAt(end - 1))) {
                end--;
            }
        }
        return whole.substring(0, end).stripTrailing() + "…";
    }

    /** An entry of the player's knowledge found by its kind's own words as well as by its title and text. */
    private static Entry entry(GuideHelp help, SupportedLocale locale, String id, String group, String title, String text,
            String definition) {
        return new Entry(id, Kind.KNOWLEDGE, cut(title), cut(text), List.of(help.label(locale, group + ".keywords")), definition);
    }

    /** The definition behind a public name. Without one the name may be secret text, so nothing may be looked up by it. */
    private static String definition(PlayPanels.Text name, String id) {
        return name == null ? null : id;
    }

    /** A quest's standing, summary, listed objectives and ending, as far as the panels show them. */
    private static String quest(GuideHelp help, SupportedLocale locale, PlayPanels.Quest quest) {
        var parts = new ArrayList<String>();
        parts.add(help.label(locale, "quest.text", "status", help.label(locale, "quest.status." + quest.status())));
        if (quest.summary() != null) {
            parts.add(quest.summary().text());
        }
        for (var objective : quest.objectives()) {
            if (objective.description() != null) {
                String state = objective.optional() ? objective.satisfied() ? "objective.optionalDone" : "objective.optionalOpen"
                        : objective.satisfied() ? "objective.done" : "objective.open";
                parts.add(help.label(locale, "quest.objective", "state", help.label(locale, state), "text",
                        objective.description().text()));
            }
        }
        if (quest.outcome() != null && quest.outcome().description() != null) {
            parts.add(help.label(locale, "quest.outcome", "text", quest.outcome().description().text()));
        }
        return String.join(" ", parts);
    }

    /** Who owes whom, as the title of a promise. */
    private static String promiseTitle(GuideHelp help, SupportedLocale locale, PlayPanels.Promise promise) {
        String someone = help.label(locale, "promise.someone");
        return help.label(locale, "promise." + promise.direction(), "kind", help.label(locale, "promise." + promise.kind()),
                "debtor", promise.debtor() == null ? someone : promise.debtor(),
                "creditor", promise.creditor() == null ? someone : promise.creditor());
    }

    /** What was promised, and until when. */
    private static String promiseText(GuideHelp help, SupportedLocale locale, PlayPanels.Promise promise) {
        if (promise.dueWorldTime() == null) {
            return promise.terms();
        }
        var due = WorldClock.read(promise.dueWorldTime());
        return promise.terms() + " " + help.label(locale, promise.overdue() ? "promise.overdue" : "promise.due", "day", due.day(),
                "time", time(due.hour(), due.minute()));
    }

    private static String name(PlayPanels.Text name, String id) {
        return name == null ? id : name.text();
    }

    /** A 24-hour reading, the same in every supported language. */
    private static String time(int hour, int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute);
    }
}
