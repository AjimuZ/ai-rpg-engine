package org.rpgengine.guide;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.rpgengine.presentation.SupportedLocale;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The reviewed built-in help: topics about how the game works, the words that a question may leave out, and the fixed wording
 * around what a character knows, each in every supported language (P15.3-B).
 *
 * <p>Loading fails with {@link IllegalArgumentException} naming the entry when the resource is malformed, an identity repeats, a
 * language lacks something another language has, or a text exceeds its bound. A topic is therefore never shown in the wrong
 * language or cut. A topic describes the interface: when a screen text it quotes changes, the topic changes with it.
 */
public final class GuideHelp {
    /** Classpath location of the bundled help. */
    static final String RESOURCE = "/guide-help/1/topics.json";
    /** Longest topic title. */
    static final int MAX_TITLE = 120;
    /** Longest topic text. */
    static final int MAX_TEXT = 1000;
    /** Identity of a topic; it follows {@code topic:} in an entry's identity. */
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,39}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z]+)}");
    /** Every label {@link GuideKnowledge} and {@link GuideService} use. A language with another set is refused. */
    static final Set<String> LABELS = Set.of("place.title", "place.text", "place.keywords", "clock.title", "clock.text",
            "clock.keywords", "coming.text", "coming.place", "coming.keywords", "growth.title", "growth.text",
            "growth.keywords", "resource.text", "resource.keywords",
            "condition.text", "condition.keywords", "ability.text", "ability.keywords", "item.text", "item.worn",
            "item.keywords", "loot.text", "loot.left", "loot.keywords", "quest.text", "quest.keywords", "quest.objective",
            "quest.outcome", "quest.status.available", "quest.status.active", "quest.status.suspended",
            "quest.status.completed", "quest.status.failed", "objective.open", "objective.done", "objective.optionalOpen",
            "objective.optionalDone", "stance.KNOWS", "stance.BELIEVES", "stance.RUMORED", "stance.SUSPECTS", "stance.DOUBTS",
            "stance.COMMON", "promise.PROMISE", "promise.OBLIGATION", "promise.AGREEMENT", "promise.YOU_OWE",
            "promise.OWED_TO_YOU", "promise.BETWEEN_OTHERS", "promise.due", "promise.overdue", "promise.someone",
            "promise.keywords", "guide.name", "action.talk", "action.look-for-fights", "action.combat-panel",
            "action.read-quests", "action.read-knowledge");

    private final Map<SupportedLocale, List<GuideKnowledge.Entry>> topics;
    private final Map<SupportedLocale, Map<String, String>> labels;
    private final Set<String> stopWords;

    private GuideHelp(Map<SupportedLocale, List<GuideKnowledge.Entry>> topics,
            Map<SupportedLocale, Map<String, String>> labels, Set<String> stopWords) {
        this.topics = Map.copyOf(topics);
        this.labels = Map.copyOf(labels);
        this.stopWords = Set.copyOf(stopWords);
    }

    /**
     * Load and validate the bundled help.
     *
     * @return the help
     * @throws IllegalArgumentException when the resource is missing or malformed
     */
    public static GuideHelp load() {
        try (InputStream in = GuideHelp.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalArgumentException("guide help resource is missing");
            }
            return parse(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Parse and validate a help document.
     *
     * @param json UTF-8 JSON
     * @return the help
     * @throws IllegalArgumentException when it is malformed or incomplete in any language
     */
    static GuideHelp parse(byte[] json) {
        Map<?, ?> root;
        try {
            root = object(JsonMapper.builder().build().readValue(json, Object.class), "document");
        } catch (JacksonException malformed) {
            throw new IllegalArgumentException("guide help is not valid JSON", malformed);
        }
        if (!Integer.valueOf(1).equals(root.get("schemaVersion"))) {
            throw new IllegalArgumentException("guide help has an unsupported schema version");
        }
        var topics = new EnumMap<SupportedLocale, List<GuideKnowledge.Entry>>(SupportedLocale.class);
        var labels = new EnumMap<SupportedLocale, Map<String, String>>(SupportedLocale.class);
        for (SupportedLocale locale : SupportedLocale.values()) {
            topics.put(locale, new ArrayList<>());
        }
        var ids = new HashSet<String>();
        for (Object item : list(root.get("topics"), "topics")) {
            Map<?, ?> topic = object(item, "topic");
            if (!(topic.get("id") instanceof String id) || !ID.matcher(id).matches() || !ids.add(id)) {
                throw new IllegalArgumentException("guide topic has a missing, malformed or repeated ID");
            }
            Map<?, ?> keywords = object(topic.get("keywords"), id);
            for (SupportedLocale locale : SupportedLocale.values()) {
                Map<?, ?> text = object(topic.get(locale.tag()), id);
                topics.get(locale).add(new GuideKnowledge.Entry("topic:" + id, GuideKnowledge.Kind.TOPIC,
                        text(text.get("title"), id, MAX_TITLE), text(text.get("text"), id, MAX_TEXT),
                        words(keywords.get(locale.tag()), id), null));
            }
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("guide help has no topic");
        }
        Map<?, ?> wording = object(root.get("labels"), "labels");
        Map<?, ?> stops = object(root.get("stopWords"), "stopWords");
        var stopWords = new HashSet<String>();
        for (SupportedLocale locale : SupportedLocale.values()) {
            var values = new HashMap<String, String>();
            object(wording.get(locale.tag()), "labels").forEach((key, value) ->
                    values.put(String.valueOf(key), text(value, String.valueOf(key), MAX_TEXT)));
            if (!values.keySet().equals(LABELS)) {
                throw new IllegalArgumentException("guide labels of " + locale.tag() + " are not the expected set");
            }
            labels.put(locale, Map.copyOf(values));
            words(stops.get(locale.tag()), "stopWords").forEach(word -> stopWords.addAll(GuideKnowledge.fold(word)));
        }
        for (String key : LABELS) {
            var expected = placeholders(labels.get(SupportedLocale.EN).get(key));
            for (SupportedLocale locale : SupportedLocale.values()) {
                if (!placeholders(labels.get(locale).get(key)).equals(expected)) {
                    throw new IllegalArgumentException("guide label " + key + " has different placeholders by language");
                }
            }
        }
        topics.replaceAll((locale, entries) -> List.copyOf(entries));
        return new GuideHelp(topics, labels, stopWords);
    }

    /**
     * @param locale language of the wording
     * @return the topics in reviewed order
     */
    public List<GuideKnowledge.Entry> topics(SupportedLocale locale) {
        return topics.get(locale);
    }

    /** @return folded words of all languages that say nothing about a question's subject */
    Set<String> stopWords() {
        return stopWords;
    }

    /**
     * Fill a label. Values are inserted once and never read as placeholders themselves.
     *
     * @param locale language of the wording
     * @param key one of {@link #LABELS}
     * @param values alternating placeholder names and values
     * @return the wording
     * @throws IllegalArgumentException for an unknown key or a placeholder without a value
     */
    String label(SupportedLocale locale, String key, Object... values) {
        String template = labels.get(locale).get(key);
        if (template == null) {
            throw new IllegalArgumentException("unknown guide label " + key);
        }
        var named = new HashMap<String, String>();
        for (int index = 0; index + 1 < values.length; index += 2) {
            named.put((String) values[index], String.valueOf(values[index + 1]));
        }
        return PLACEHOLDER.matcher(template).replaceAll(match -> {
            String value = named.get(match.group(1));
            if (value == null) {
                throw new IllegalArgumentException("guide label " + key + " lacks a value");
            }
            return Matcher.quoteReplacement(value);
        });
    }

    /** The placeholder names of a template, in alphabetical order. */
    private static Set<String> placeholders(String template) {
        var names = new TreeSet<String>();
        PLACEHOLDER.matcher(template).results().forEach(match -> names.add(match.group(1)));
        return names;
    }

    private static Map<?, ?> object(Object value, String entry) {
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        throw new IllegalArgumentException("guide help entry " + entry + " is incomplete");
    }

    private static List<?> list(Object value, String entry) {
        if (value instanceof List<?> items) {
            return items;
        }
        throw new IllegalArgumentException("guide help entry " + entry + " is incomplete");
    }

    private static List<String> words(Object value, String entry) {
        return list(value, entry).stream().map(word -> text(word, entry, MAX_TITLE)).toList();
    }

    private static String text(Object value, String entry, int max) {
        if (value instanceof String text && !text.isBlank() && text.length() <= max) {
            return text;
        }
        throw new IllegalArgumentException("guide help entry " + entry + " has a missing or oversized text");
    }
}
