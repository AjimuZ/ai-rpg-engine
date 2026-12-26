package org.rpgengine.content;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.rpgengine.rules.WorldCalendar;

/**
 * Compile optional EN/IT overlays into a separate immutable text catalog, never definition patches.
 * Inputs are validated local definitions and parser documents; failures are source-located
 * PackExceptions. No I/O, rendering or authorization occurs here. Consumers must authorize the
 * source owner and field before lookup: possession of a translation is never visibility evidence.
 */
public final class PackLocalization {
    private static final List<String> LOCALES = List.of("en", "it");
    /** The name or the description of a dated event (P22.10). */
    private static final Pattern EVENT = Pattern.compile("/events/[^/]+/(name|description)");
    /** The name or the description of an activity (P22.10-C). */
    private static final Pattern ACTIVITY = Pattern.compile("/activities/[^/]+/(name|description)");
    /** How an attempt went, or the reason of a circumstance (P22.12-A). */
    private static final Pattern ATTEMPT = Pattern.compile("/activities/[^/]+/check/(success|failure|modifiers/[^/]+/why)");
    /** Fields of the names of a calendar, which are shown beside the time (P22.10). */
    private static final Pattern CALENDAR = Pattern.compile("/(?:partsOfDay|weekdays|months)/[^/]+/name");
    private final String sourceLocale;
    private final List<String> sourceFiles;
    private final Map<Key, SourceText> sources;
    private final Map<String, Map<Key, String>> overlays;
    private final Map<Key, Glossary> glossary;
    private final Map<Key, String> quotes;

    /** Snapshot already validated inputs; maps and nested policy values cannot be changed by callers. */
    private PackLocalization(String sourceLocale, List<String> sourceFiles, Map<Key, SourceText> sources,
            Map<String, Map<Key, String>> overlays, Map<Key, Glossary> glossary, Map<Key, String> quotes) {
        this.sourceLocale = sourceLocale;
        this.sourceFiles = List.copyOf(sourceFiles);
        this.sources = Map.copyOf(sources);
        Map<String, Map<Key, String>> copy = new TreeMap<>();
        overlays.forEach((locale, entries) -> copy.put(locale, Map.copyOf(entries)));
        this.overlays = Map.copyOf(copy);
        this.glossary = Map.copyOf(glossary);
        this.quotes = Map.copyOf(quotes);
    }

    /** Build a catalog from source definitions and declared files; throw located errors on any invalid text policy. */
    static PackLocalization compile(ParsedPack pack, Map<String, Definition> definitions) {
        return new Builder(pack, definitions).compile();
    }

    /** Return immutable glossary bindings; these carry source-owner scope and are not a public projection. */
    public Map<Key, Glossary> glossary() {
        return glossary;
    }

    /**
     * The definition that declares a rest policy. Policy IDs are unique in one pack, so a policy names its text without the
     * rule definition it was written in.
     *
     * @param policy local rest policy ID
     * @return the key of the policy's name, or empty for an unknown policy
     */
    public Optional<Key> restName(String policy) {
        String field = "/policies/" + policy + "/name";
        return sources.keySet().stream().filter(key -> key.field().equals(field)).findFirst();
    }

    /**
     * Resolve an already authorized text key in exact en/it, otherwise the declared source language.
     * Verbatim quotes retain source locale even when repeated in an overlay. Unknown keys throw an
     * explicit MISSING_TEXT diagnostic; unsupported locale arguments throw IllegalArgumentException.
     */
    public ResolvedText resolve(String id, String field, String locale) {
        if (!LOCALES.contains(locale)) {
            throw new IllegalArgumentException("Selected pack locale must be en or it");
        }
        Key key = new Key(id, field);
        SourceText source = sources.get(key);
        if (source == null) {
            throw new PackException("MISSING_TEXT", new SourceLocation("<text-catalog>", 1, 1, field),
                    "No source text for " + id + " " + field);
        }
        String policy = quotes.getOrDefault(key, "none");
        String translated = overlays.getOrDefault(locale, Map.of()).get(key);
        boolean useSource = translated == null || policy.equals("verbatim");
        String actualLocale = useSource ? sourceLocale : locale;
        return new ResolvedText(useSource ? source.text() : translated, actualLocale,
                !locale.equals(actualLocale), source.owner(), source.visibility(), source.kind(), policy);
    }

    /**
     * Return deterministic privileged import metadata: sorted keys/counts, never private text or hints.
     * Coverage includes only catalog leaves; source-only Markdown files are explicitly listed.
     */
    public Map<String, Object> report() {
        List<Map<String, Object>> coverage = new ArrayList<>();
        for (String locale : LOCALES) {
            List<Map<String, String>> fallbacks = new ArrayList<>();
            for (Key key : new TreeMap<>(sources).keySet()) {
                if (resolve(key.id(), key.field(), locale).fallback()) {
                    fallbacks.add(ordered(Map.of("id", key.id(), "field", key.field())));
                }
            }
            coverage.add(ordered(Map.of("locale", locale, "total", sources.size(), "overlaid",
                    overlays.getOrDefault(locale, Map.of()).size(), "sourceFallbacks", List.copyOf(fallbacks))));
        }
        return ordered(Map.of("sourceLocale", sourceLocale, "coverage", List.copyOf(coverage), "sourceFiles", sourceFiles));
    }

    /**
     * Snapshot non-null report fields in lexical order, returning an immutable map with stable iteration.
     * Values supplied here are already immutable; unlike Map.copyOf, this preserves order across JVMs.
     */
    private static <T> Map<String, T> ordered(Map<String, T> values) {
        return java.util.Collections.unmodifiableSortedMap(new TreeMap<>(values));
    }

    /** Stable source definition/resource identity and allowlisted field path; sorting is locale-independent. */
    public record Key(String id, String field) implements Comparable<Key> {
        /** Require non-null identity components; syntax and existence are validated during compilation. */
        public Key {
            java.util.Objects.requireNonNull(id, "id");
            java.util.Objects.requireNonNull(field, "field");
        }

        /** Order keys by identity then field, returning the ordinary lexical comparison without failures. */
        @Override
        public int compareTo(Key other) {
            int result = id.compareTo(other.id);
            return result == 0 ? field.compareTo(other.field) : result;
        }
    }

    /** Text with authoritative audience/owner provenance; it is internal content, never an authorization token. */
    private record SourceText(String text, String owner, String visibility, String kind) {
    }

    /** Source-bound terminology metadata; hint maps contain only supported locale keys. */
    public record Glossary(String kind, Map<String, String> grammar, Map<String, String> pronunciation) {
        /** Freeze hint maps so successful compilation cannot later acquire unvalidated policy values. */
        public Glossary {
            grammar = Map.copyOf(grammar);
            pronunciation = Map.copyOf(pronunciation);
        }
    }

    /** Resolved text plus actual language, fallback flag, source audience and protected-quote policy. */
    public record ResolvedText(String text, String locale, boolean fallback, String owner,
            String visibility, String kind, String quotePolicy) {
    }

    /** Per-compilation collector; all mutable maps are discarded after the immutable result is built. */
    private static final class Builder {
        private final ParsedPack pack;
        private final Map<String, Definition> definitions;
        private final PackDocument manifest;
        private final Map<Key, SourceText> sources = new TreeMap<>();
        private final Map<String, Map<Key, String>> overlays = new TreeMap<>();
        private final Map<Key, Glossary> glossary = new TreeMap<>();
        private final Map<Key, String> quotes = new TreeMap<>();

        /** Capture immutable parser/compiler input; subsequent operations report failures at these source documents. */
        Builder(ParsedPack pack, Map<String, Definition> definitions) {
            this.pack = pack;
            this.definitions = definitions;
            this.manifest = pack.documents().get(pack.documents().containsKey("adventure.json")
                    ? "adventure.json" : "adventure.yaml");
        }

        /** Collect source leaves before resolving policies/overlays; reject unreferenced text files as well as bad entries. */
        @SuppressWarnings("unchecked")
        PackLocalization compile() {
            String locale = (String) pack.manifest().values().get("contentLocale");
            if (!LOCALES.contains(locale)) {
                throw new PackException("UNSUPPORTED_LOCALE", manifest.location("/contentLocale"),
                        "Pack source locale must be en or it");
            }
            add("$pack", "", pack.manifest().values(), "$pack", "public", "manifest", "title", "summary");
            add("$pack", "/entrypoint", (Map<String, Object>) pack.manifest().values().get("entrypoint"),
                    "$pack", "public", "manifest", "situation");
            definitions.values().forEach(this::definition);
            String resources = (String) pack.manifest().values().get("textResources");
            if (resources != null) {
                resources(pack.documents().get(resources));
            }
            Map<String, List<String>> declarations = (Map<String, List<String>>) pack.manifest().values()
                    .getOrDefault("localizations", Map.of());
            Set<String> used = new java.util.HashSet<>();
            if (resources != null) {
                used.add(resources);
            }
            for (String selected : LOCALES) {
                for (String path : declarations.getOrDefault(selected, List.of())) {
                    String pointer = "/localizations/" + selected;
                    if (!used.add(path) || !category(path, "localization")) {
                        throw new PackException("FILE_REFERENCE", manifest.location(pointer),
                                "Overlay must name a unique listed localization file");
                    }
                    overlay(pack.documents().get(path), selected);
                }
            }
            for (var file : pack.manifest().files()) {
                if (Set.of("localization", "textResources").contains(file.category()) && !used.contains(file.path())) {
                    throw new PackException("FILE_REFERENCE", manifest.location("/files"),
                            "Text file is not bound by the manifest: " + file.path());
                }
            }
            return new PackLocalization(locale, pack.prose().keySet().stream().sorted().toList(),
                    sources, overlays, glossary, quotes);
        }

        /** Determine one file's explicit category without following paths or accepting external resources. */
        private boolean category(String path, String category) {
            return pack.manifest().files().stream().anyMatch(file -> file.path().equals(path)
                    && file.category().equals(category));
        }

        /** Enumerate approved source leaves explicitly; mechanical strings, facts without IDs and visibility are excluded. */
        @SuppressWarnings("unchecked")
        private void definition(Definition definition) {
            var data = definition.data();
            if (definition.kind().equals("anchor")) {
                // A moment is read when it happens (P22.11), so like a fact nothing of it is public text of the pack, not even its name.
                add(definition.id(), "", data, definition.id(), "secret", "anchor", "name", "opening", "brief", PackCompiler.OTHERWISE);
                for (var choice : (List<Map<String, Object>>) data.getOrDefault("choices", List.of())) {
                    add(definition.id(), "/choices/" + choice.get("id"), choice, definition.id(), "secret", "anchor", "text", "outcome");
                }
                if (data.get("ending") instanceof Map<?, ?> ending) {
                    add(definition.id(), "/ending", (Map<String, Object>) ending, definition.id(), "secret", "anchor", "epilogue");
                }
                return;
            }
            String visibility = (String) data.getOrDefault("knowledge", data.getOrDefault("visibility", "public"));
            add(definition.id(), "", data, definition.id(), visibility, definition.kind(), "name", "description", "summary");
            if (definition.kind().equals("npc")) {
                add(definition.id(), "", data, definition.id(), visibility, "npc", "role", "knownAs");
                // Only the voice of a character card is player text; its persona and boundaries stay out of the catalog (P22.4).
                if (data.get("voice") instanceof Map<?, ?> declared) {
                    var voice = (Map<String, Object>) declared;
                    add(definition.id(), "/voice", voice, definition.id(), visibility, "npc", "manner", "avoid");
                    for (var line : entries(voice, "lines")) {
                        add(definition.id(), "/voice/lines/" + line.get("id"), line, definition.id(), visibility, "npc", "text");
                    }
                }
                for (var topic : (List<Map<String, Object>>) data.getOrDefault("topics", List.of())) {
                    add(definition.id(), "/topics/" + topic.get("id"), topic, definition.id(), visibility, "npc", "ask");
                }
                // What an NPC can be won over for is read when the player can try it (P22.12-B): nothing of it is public text of the pack.
                for (var contest : entries(data, "contests")) {
                    String prefix = "/contests/" + contest.get("id");
                    add(definition.id(), prefix, contest, definition.id(), "secret", "npc", "name", "opening", "success", "failure");
                    for (var approach : entries(contest, "approaches")) {
                        String at = prefix + "/approaches/" + approach.get("id");
                        add(definition.id(), at, approach, definition.id(), "secret", "npc", "text");
                        for (var modifier : entries(approach, "modifiers")) {
                            add(definition.id(), at + "/modifiers/" + modifier.get("id"), modifier, definition.id(), "secret", "npc",
                                    "why");
                        }
                        if (approach.get("offends") instanceof Map<?, ?> offence) {
                            add(definition.id(), at + "/offends", (Map<String, Object>) offence, definition.id(), "secret", "npc", "why");
                        }
                    }
                    for (var want : entries(contest, "wants")) {
                        add(definition.id(), prefix + "/wants/" + want.get("id"), want, definition.id(), "secret", "npc", "text");
                    }
                }
                // What a bond can become is read when it does (P22.7-B), so like a fact it is no public text of the pack.
                if (data.get("relationship") instanceof Map<?, ?> bond && bond.get("stages") instanceof Map<?, ?> stages) {
                    for (var stage : (List<Map<String, Object>>) stages.get("steps")) {
                        add(definition.id(), "/relationship/stages/" + stage.get("id"), stage, definition.id(), "secret", "npc", "name");
                    }
                }
            }
            // A fact somebody can tell needs a translation, but it is never public text: the player reads it once it was told
            // (P22.5-A), whatever its own visibility is. A fact without an ID has no stable key and no translation.
            if (Set.of("npc", "location").contains(definition.kind())) {
                for (var fact : (List<Map<String, Object>>) data.getOrDefault("facts", List.of())) {
                    if (fact.get("id") != null) {
                        add(definition.id(), "/facts/" + fact.get("id"), fact, definition.id(), "secret", definition.kind(), "text");
                    }
                }
            }
            if (definition.kind().equals("item") && data.get("appearance") instanceof Map<?, ?> appearance) {
                add(definition.id(), "/appearance", (Map<String, Object>) appearance,
                        definition.id(), visibility, "item", "summary");
            }
            List<String> groups = switch (definition.kind()) {
                case "rule" -> List.of("attributes", "resources", "tiers", "policies", "partsOfDay", "weekdays", "months", "activities");
                case "creation" -> List.of("archetypes");
                case "quest" -> List.of("objectives", "outcomes");
                // Encounter zone, participant, objective and declared action names are public text like quest
                // objectives (P11.1, P11.2).
                case "encounter" -> List.of("zones", "participants", "objectives", "actions");
                default -> List.of();
            };
            for (String group : groups) {
                for (Map<String, Object> child : (List<Map<String, Object>>) data.getOrDefault(group, List.of())) {
                    // Nested stable IDs survive reordering; numeric array offsets are never overlay keys.
                    add(definition.id(), "/" + group + "/" + child.get("id"), child,
                            definition.id(), visibility, definition.kind(), "name", "description");
                }
            }
            // What helps or hinders an attempt is public like its activity; how it went is read when it went so (P22.12-A).
            if (definition.kind().equals("rule")) {
                for (var activity : (List<Map<String, Object>>) data.getOrDefault("activities", List.of())) {
                    if (activity.get("check") instanceof Map<?, ?> declared) {
                        var check = (Map<String, Object>) declared;
                        String prefix = "/activities/" + activity.get("id") + "/check";
                        add(definition.id(), prefix, check, definition.id(), "secret", "rule", "success", "failure");
                        for (var modifier : entries(check, "modifiers")) {
                            add(definition.id(), prefix + "/modifiers/" + modifier.get("id"), modifier, definition.id(), visibility, "rule",
                                    "why");
                        }
                    }
                }
            }
            // What is announced beforehand is public. Anything else is read when it happens, or never, so like a fact it is no public text.
            if (CampaignCalendar.declares(definition)) {
                for (var event : (List<Map<String, Object>>) data.getOrDefault("events", List.of())) {
                    String audience = event.getOrDefault("announce", "before").equals("before") ? visibility : "secret";
                    add(definition.id(), "/events/" + event.get("id"), event, definition.id(), audience, "rule", "name", "description");
                }
            }
            // A negotiation's terms are public text too: the player must read what they would accept (P11.5).
            if (definition.kind().equals("encounter")) {
                for (Map<String, Object> action : (List<Map<String, Object>>) data.getOrDefault("actions", List.of())) {
                    for (String terms : List.of("terms", "counteroffer")) {
                        if (action.get(terms) instanceof Map<?, ?> declared) {
                            add(definition.id(), "/actions/" + action.get("id") + "/" + terms, (Map<String, Object>) declared,
                                    definition.id(), visibility, definition.kind(), "name", "description");
                        }
                    }
                }
                // What a loss puts at stake is read before the fight, what comes of it once it is lost (P22.12-D).
                for (var way : entries(data, "defeats")) {
                    String at = "/defeats/" + way.get("id");
                    add(definition.id(), at, way, definition.id(), visibility, definition.kind(), "stakes");
                    add(definition.id(), at, way, definition.id(), "secret", definition.kind(), "outcome");
                }
            }
        }

        /** Read an optional list inside a definition. The author may leave its key empty, which the compiler takes for no entries. */
        @SuppressWarnings("unchecked")
        private static List<Map<String, Object>> entries(Map<String, Object> data, String key) {
            return data.get(key) instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
        }

        /** Register existing allowlisted strings only; callers cannot manufacture new fields via an overlay. */
        private void add(String id, String prefix, Map<String, Object> data, String owner,
                String visibility, String kind, String... fields) {
            for (String field : fields) {
                if (data.get(field) instanceof String text) {
                    sources.put(new Key(id, prefix + "/" + field), new SourceText(text, owner, visibility, kind));
                }
            }
        }

        /** Wrap an object with the existing closed, bounded semantic reader; no references are resolved implicitly. */
        private Fields fields(PackDocument document) {
            Fields fields = new Fields(document, "", document.value(), null);
            fields.integer("schemaVersion", 1, 1, null);
            return fields;
        }

        /** Read source-owned dialogue/tutorial/quote texts and policies, rejecting duplicate or missing identities. */
        private void resources(PackDocument document) {
            Fields root = fields(document);
            Set<String> ids = new java.util.HashSet<>(definitions.keySet());
            for (Fields entry : root.objects("texts", 0, 10000)) {
                String id = entry.id("id", true);
                if (!ids.add(id)) {
                    throw entry.fail("DUPLICATE", "id", "Text ID collides with another local identity");
                }
                String owner = entry.id("owner", true);
                Definition definition = definitions.get(owner);
                if (definition == null) {
                    throw entry.fail("REFERENCE_UNKNOWN", "owner", "Text owner must be a local definition");
                }
                String visibility = entry.choice("visibility", Set.of("public", "secret"), null);
                if ("secret".equals(definition.data().getOrDefault("knowledge", definition.data().get("visibility")))
                        && visibility.equals("public")) {
                    throw entry.fail("VISIBILITY", "visibility", "Text cannot expose a secret owner");
                }
                String kind = entry.choice("kind", Set.of("dialogue", "tutorial", "quote"), null);
                String text = entry.text("text", true);
                sources.put(new Key(id, "/text"), new SourceText(text, owner, visibility, kind));
                entry.close();
            }
            for (Fields entry : root.objects("glossary", 0, 10000)) {
                Key key = target(entry);
                String kind = entry.choice("kind", Set.of("properName", "term"), null);
                Glossary value = new Glossary(kind, hints(entry.object("grammar", false)),
                        hints(entry.object("pronunciation", false)));
                if (glossary.putIfAbsent(key, value) != null) {
                    throw entry.fail("DUPLICATE", "id", "Duplicate glossary target");
                }
                entry.close();
            }
            for (Fields entry : root.objects("quotes", 0, 10000)) {
                Key key = target(entry);
                String policy = entry.choice("policy", Set.of("verbatim", "translate"), null);
                if (quotes.putIfAbsent(key, policy) != null) {
                    throw entry.fail("DUPLICATE", "id", "Duplicate quote target");
                }
                if (policy.equals("translate") && glossary.containsKey(key)
                        && glossary.get(key).kind().equals("properName")) {
                    throw entry.fail("TEXT_POLICY", "policy", "Proper names cannot require translation");
                }
                entry.close();
            }
            // A quote is uninterpretable without an explicit preservation/translation policy.
            for (var entry : sources.entrySet()) {
                if (entry.getValue().kind().equals("quote") && !quotes.containsKey(entry.getKey())) {
                    throw root.fail("TEXT_POLICY", "quotes", "Every source quote needs an explicit policy");
                }
            }
            root.close();
        }

        /** Read optional locale-scoped grammatical/pronunciation hints; reject unsupported locales and unknown fields. */
        private Map<String, String> hints(Fields fields) {
            if (fields == null) {
                return Map.of();
            }
            Map<String, String> result = new TreeMap<>();
            for (String locale : LOCALES) {
                String text = fields.text(locale, false);
                if (text != null) {
                    result.put(locale, text);
                }
            }
            fields.close();
            return result;
        }

        /** Bind an entry to an existing approved text leaf; mechanical fields and dependency targets fail closed. */
        private Key target(Fields entry) {
            Key key = new Key(entry.text("id", true), entry.text("field", true));
            if (!sources.containsKey(key)) {
                throw entry.fail("TEXT_TARGET", "field", "Unknown local text identity or forbidden field");
            }
            return key;
        }

        /** Count named {token} slots without interpreting text; malformed/literal braces remain ordinary prose. */
        private Map<String, Integer> placeholders(String text) {
            Map<String, Integer> counts = new TreeMap<>();
            var matcher = java.util.regex.Pattern.compile("\\{[A-Za-z][A-Za-z0-9_.-]*\\}").matcher(text);
            while (matcher.find()) {
                counts.merge(matcher.group(), 1, Integer::sum);
            }
            return counts;
        }

        /** Longest text a field of a moment can hold in any language (P22.11). */
        private static int momentLimit(String field) {
            return switch (field) {
                case "/name" -> PackCompiler.MOMENT_NAME_MAX;
                case "/opening" -> PackCompiler.MOMENT_OPENING_MAX;
                case "/brief" -> PackCompiler.MOMENT_BRIEF_MAX;
                case "/ending/epilogue" -> PackCompiler.MOMENT_EPILOGUE_MAX;
                default -> field.endsWith("/text") ? PackCompiler.MOMENT_CHOICE_MAX : PackCompiler.MOMENT_OUTCOME_MAX;
            };
        }

        /** Longest text a field of a contest can hold in any language (P22.12-B). */
        private static int contestLimit(String field) {
            return switch (field.substring(field.lastIndexOf('/') + 1)) {
                case "name" -> PackCompiler.CONTEST_NAME_MAX;
                case "opening" -> PackCompiler.CONTEST_OPENING_MAX;
                case "text" -> PackCompiler.CONTEST_STEP_MAX;
                case "why" -> PackCompiler.ATTEMPT_WHY_MAX;
                default -> PackCompiler.CONTEST_OUTCOME_MAX;
            };
        }

        /** Compile one overlay, rejecting duplicate keys, policy changes and protected-text rewrites at their source. */
        private void overlay(PackDocument document, String locale) {
            Fields root = fields(document);
            Map<Key, String> entries = overlays.computeIfAbsent(locale, ignored -> new LinkedHashMap<>());
            for (Fields entry : root.objects("entries", 0, 10000)) {
                Key key = target(entry);
                String text = entry.text("text", true);
                // What a person is asked and tells is listed and stored whole, so a translation keeps the limit of its source (P22.5-A).
                var event = EVENT.matcher(key.field());
                var activity = ACTIVITY.matcher(key.field());
                var attempt = ATTEMPT.matcher(key.field());
                int limit = sources.get(key).kind().equals("anchor") ? momentLimit(key.field())
                        : event.matches() ? event.group(1).equals("name") ? WorldCalendar.EVENT_NAME_MAX : WorldCalendar.EVENT_TEXT_MAX
                        : activity.matches() ? activity.group(1).equals("name") ? PackCompiler.ACTIVITY_NAME_MAX
                                : PackCompiler.ACTIVITY_TEXT_MAX
                        : attempt.matches() ? attempt.group(1).endsWith("why") ? PackCompiler.ATTEMPT_WHY_MAX
                                : PackCompiler.ATTEMPT_OUTCOME_MAX
                        : key.field().startsWith("/contests/") ? contestLimit(key.field())
                        : key.field().startsWith("/defeats/") ? key.field().endsWith("/stakes") ? PackCompiler.DEFEAT_STAKES_MAX
                                : PackCompiler.DEFEAT_OUTCOME_MAX
                        : key.field().startsWith("/topics/") ? PackCompiler.TOPIC_ASK_MAX
                        : key.field().startsWith("/facts/") ? PackCompiler.FACT_TEXT_MAX
                        : key.field().startsWith("/relationship/") ? PackCompiler.STAGE_NAME_MAX
                        : CALENDAR.matcher(key.field()).matches() ? WorldCalendar.NAME_MAX : Integer.MAX_VALUE;
                if (text.length() > limit) {
                    throw entry.fail("text", "Expected at most " + limit + " characters");
                }
                // Named placeholders are data slots, not translatable words or executable templates.
                if (!placeholders(sources.get(key).text()).equals(placeholders(text))) {
                    throw entry.fail("TEXT_PLACEHOLDER", "text", "Named placeholder identities and counts must match source");
                }
                boolean protectedName = glossary.containsKey(key) && glossary.get(key).kind().equals("properName");
                if ((protectedName || "verbatim".equals(quotes.get(key))) && !sources.get(key).text().equals(text)) {
                    throw entry.fail("TEXT_POLICY", "text", "Protected source text must remain byte-for-byte identical");
                }
                if (entries.putIfAbsent(key, text) != null) {
                    throw entry.fail("DUPLICATE", "id", "Duplicate overlay target in this locale");
                }
                entry.close();
            }
            root.close();
        }
    }
}
