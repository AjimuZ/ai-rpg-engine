package org.rpgengine.narration;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.rpgengine.inference.contract.DisclosureGuard;

/**
 * What a person must not tell the player's character, because it has not learned it (P22.6-C, ADR 0082). Pure.
 *
 * <p>Every phrase is held twice: as it is written, and with the labels in the place of the names the player does not know, because that
 * is how the person's card is given. The punctuation around a phrase does not count, so a sentence is found inside a longer one too.
 */
final class Withheld {
    /** Shortest phrase that counts; a shorter one is an ordinary expression. */
    static final int MIN = 12;
    private static final Pattern EDGES = Pattern.compile("^[\\p{P}\\s]+|[\\p{P}\\s]+$");

    /** Every phrase by its folded form, the most important first. */
    private final Map<String, String> phrases = new LinkedHashMap<>();

    /**
     * @param words texts the player's character has not learned, the most important first
     * @param labelled puts the labels in the place of the names the player does not know
     */
    Withheld(Collection<String> words, UnaryOperator<String> labelled) {
        for (String text : words) {
            String line = SceneCard.line(text);
            if (line != null) {
                hold(line);
                hold(labelled.apply(line));
            }
        }
    }

    /** Hold one form of a phrase; of one that is too long to guard, the first whole words. */
    private void hold(String line) {
        String phrase = bare(line);
        if (phrase.length() > DisclosureGuard.MAX_MARKER) {
            int end = phrase.lastIndexOf(' ', DisclosureGuard.MAX_MARKER);
            phrase = bare(phrase.substring(0, end < MIN ? DisclosureGuard.MAX_MARKER : end));
        }
        if (phrase.length() >= MIN) {
            phrases.putIfAbsent(fold(phrase), phrase);
        }
    }

    /**
     * @param texts texts, each in one line
     * @return whether one of them has one of the phrases, whatever its case
     */
    boolean in(Collection<String> texts) {
        var folded = texts.stream().map(Withheld::fold).toList();
        return phrases.keySet().stream().anyMatch(phrase -> folded.stream().anyMatch(text -> text.contains(phrase)));
    }

    /**
     * Guard as many phrases as one task may have. What the player has read already has nothing to withhold, and the contract refuses a
     * context that holds one of its own guarded phrases.
     *
     * @param shown texts of the context that the player has read or may read, each in one line
     * @return the guard of the answer
     */
    DisclosureGuard guard(Collection<String> shown) {
        var folded = shown.stream().map(Withheld::fold).toList();
        return new DisclosureGuard(phrases.entrySet().stream()
                .filter(phrase -> folded.stream().noneMatch(text -> text.contains(phrase.getKey())))
                .limit(DisclosureGuard.MAX_MARKERS).map(Map.Entry::getValue).toList());
    }

    private static String bare(String line) {
        return EDGES.matcher(line).replaceAll("");
    }

    /** Case folding identical to the guard's; the text is one line already. */
    private static String fold(String line) {
        return line.toLowerCase(Locale.ROOT).strip();
    }

    /**
     * What the player calls the people whose name they do not know.
     *
     * @param names the label of each name
     * @param found finds any of the names written whole, or null when there is none
     */
    record Labels(Map<String, String> names, Pattern found) {
        /**
         * @param names the label of each name; of names that begin alike the longest is found
         * @return the labels of these names
         */
        static Labels of(Map<String, String> names) {
            var longest = names.keySet().stream().sorted((one, other) -> other.length() - one.length()).map(Pattern::quote).toList();
            return new Labels(Map.copyOf(names), longest.isEmpty() ? null
                    : Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + String.join("|", longest) + ")(?![\\p{L}\\p{N}])"));
        }

        /**
         * @param text any text
         * @return the text with the labels in the place of the names that are written whole
         */
        String in(String text) {
            return found == null ? text : found.matcher(text).replaceAll(match -> Matcher.quoteReplacement(names.get(match.group())));
        }

        /**
         * @param texts any texts
         * @return the same texts with the labels
         */
        List<String> in(List<String> texts) {
            return texts.stream().map(this::in).toList();
        }
    }
}
