package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The activities a pack declares and the condition that counts them (P22.10-C, ADR 0095). */
class ActivityPackTest {
    private static final String NETS = "{\"id\":\"sort-nets\",\"name\":\"Sort the Nets\",\"description\":\"You sort nets by lamplight.\","
            + "\"minutes\":90,\"place\":\"harbor\",\"partsOfDay\":[\"evening\"],\"costs\":[{\"resource\":\"stamina\",\"amount\":2}],"
            + "\"items\":[{\"item\":\"rope\"}],\"effects\":[{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":2}],"
            + "\"limit\":{\"times\":1,\"every\":\"day\"}}";
    private static final String WALK = "{\"id\":\"walk\",\"name\":\"Walk the Pier\",\"minutes\":1}";
    /** An attempt that uses everything a check can have. */
    private static final String SAIL = "{\"id\":\"sail\",\"name\":\"Sail the Bay\",\"minutes\":60,\"check\":{\"attribute\":\"might\","
            + "\"skill\":\"sailing\",\"difficulty\":\"difficult\",\"modifiers\":[{\"id\":\"calm\",\"when\":{\"visited\":\"harbor\"},"
            + "\"amount\":2,\"why\":\"You know the bay\"}],\"success\":\"You reach the island.\",\"failure\":\"The wind turns you back.\","
            + "\"setback\":[{\"type\":\"modifyResource\",\"resource\":\"stamina\",\"amount\":-1}]}}";

    /** Construct the stateless fixture. */
    ActivityPackTest() { }

    /** The reference pack with these activities and, when they are given, other rules, a condition of a quest and an Italian overlay. */
    private static CompiledPack compile(String activities, String rules, String condition, String overlay) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        String declared = files.get("rules.json");
        files.put("rules.json", declared.substring(0, declared.lastIndexOf("]}")) + (rules == null ? "" : "," + rules)
                + ",{\"id\":\"rules.activities\",\"kind\":\"rule\",\"data\":{\"ruleType\":\"activities\",\"activities\":[" + activities
                + "]}}]}");
        String added = "";
        if (condition != null) {
            added += "{\"path\":\"quests.json\",\"category\":\"quests\"},";
            files.put("quests.json", PackCompilerTest.envelope("""
                    {"id":"ferry","kind":"quest","data":{"name":"Ferry","summary":"Cross the bay.","issuer":"keeper",
                    "availableWhen":%s,"objectives":[{"id":"rope","description":"Get rope.","when":{"possesses":{"item":"rope"}}}],
                    "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"ferry","id":"rope"}}}]}}"""
                    .formatted(condition)));
        }
        String manifest = files.get("adventure.json");
        if (overlay != null) {
            added += "{\"path\":\"it.json\",\"category\":\"localization\"},";
            files.put("it.json", "{\"schemaVersion\":1,\"entries\":[" + overlay + "]}");
            manifest = manifest.replace("\"modules\":[]", "\"modules\":[],\"localizations\":{\"it\":[\"it.json\"]}");
        }
        files.put("adventure.json", manifest.replace("{\"path\":\"generation.json\"", added + "{\"path\":\"generation.json\""));
        var bytes = new LinkedHashMap<String, byte[]>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackCompiler().compile(new PackParser().parse(bytes));
    }

    /** The code this change of the nets is refused with; the text to change must be there. */
    private static String refused(String from, String to) {
        assertTrue(NETS.contains(from), from);
        return assertThrows(PackException.class, () -> compile(NETS.replace(from, to), null, null, null), to).code();
    }

    private static String translated(String field, String text) {
        return "{\"id\":\"rules.activities\",\"field\":\"/activities/sort-nets/" + field + "\",\"text\":\"" + text + "\"}";
    }

    /** A name and a duration are enough; everything else is optional, and both texts can be translated. */
    @Test
    void acceptsActivities() {
        assertNotNull(compile(WALK, null, null, null));
        var pack = compile(NETS + "," + WALK, null, null,
                translated("name", "Riordina le reti") + "," + translated("description", "Alla luce."));
        for (var text : Map.of("name", "Riordina le reti", "description", "Alla luce.").entrySet()) {
            var words = pack.localization().resolve("rules.activities", "/activities/sort-nets/" + text.getKey(), "it");
            assertEquals(List.of(text.getValue(), "it", "public"), List.of(words.text(), words.locale(), words.visibility()));
        }
        assertTrue(pack.localization().resolve("rules.activities", "/activities/walk/name", "it").fallback());
        assertNotNull(compile(NETS.replace("\"place\":\"harbor\"", "\"locationTag\":\"quay\""), null, null, null));
    }

    /** An activity stays within its bounds and says each thing once. */
    @Test
    void refusesActivitiesThatDoNotHold() {
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile("", null, null, null)).code());
        assertEquals("SCHEMA", refused("\"minutes\":90,", ""));
        assertEquals("SCHEMA", refused("\"minutes\":90", "\"minutes\":0"));
        assertEquals("SCHEMA", refused("\"minutes\":90", "\"minutes\":1441"));
        assertEquals("SCHEMA", refused("\"name\":\"Sort the Nets\",", ""));
        assertEquals("SCHEMA", refused("Sort the Nets", "n".repeat(PackCompiler.ACTIVITY_NAME_MAX + 1)));
        assertEquals("SCHEMA", refused("You sort nets by lamplight.", "n".repeat(PackCompiler.ACTIVITY_TEXT_MAX + 1)));
        assertEquals("SCHEMA", refused("\"amount\":2", "\"amount\":0"));
        assertEquals("SCHEMA", refused("{\"item\":\"rope\"}", "{\"item\":\"rope\",\"quantity\":0}"));
        assertEquals("SCHEMA", refused("\"times\":1", "\"times\":0"));
        assertEquals("SCHEMA", refused("\"times\":1", "\"times\":" + (PackCompiler.ACTIVITY_TIMES_MAX + 1)));
        assertEquals("SCHEMA", refused("\"every\":\"day\"", "\"every\":\"week\""));
        assertEquals("SCHEMA", refused("\"minutes\":90", "\"minutes\":90,\"danger\":1"));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"place\":\"harbor\"", "\"place\":\"harbor\",\"locationTag\":\"quay\""));
        assertEquals("DUPLICATE", refused("{\"item\":\"rope\"}", "{\"item\":\"rope\"},{\"item\":\"rope\"}"));
        assertEquals("DUPLICATE", assertThrows(PackException.class, () -> compile(NETS + "," + NETS, null, null, null)).code());
        for (var field : Map.of("name", PackCompiler.ACTIVITY_NAME_MAX, "description", PackCompiler.ACTIVITY_TEXT_MAX).entrySet()) {
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(NETS, null, null, translated(field.getKey(),
                    "n".repeat(field.getValue() + 1))), field.getKey()).code());
        }
    }

    /** What comes of it is what works outside a fight and concerns the character alone. */
    @Test
    void refusesEffectsOfAFight() {
        String made = "{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":2}";
        assertEquals("SCHEMA", refused(made, "{\"type\":\"damage\",\"amount\":1}"));
        assertEquals("SCHEMA", refused(made, "{\"type\":\"applyCondition\",\"condition\":\"dazed\"}"));
    }

    /** What no command could take, make or heal is refused here, and not only when the player tries it. */
    @Test
    void refusesWhatNoCommandCanDo() {
        String taken = "{\"item\":\"rope\",\"quantity\":%d}";
        assertNotNull(compile(NETS.replace("{\"item\":\"rope\"}", taken.formatted(48)), null, null, null), "sixteen stacks of three");
        assertEquals("RANGE", refused("{\"item\":\"rope\"}", taken.formatted(49)));
        String made = "{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":2}";
        String many = made.replace(":2", ":" + PackCompiler.CREATED_UNITS_MAX);
        assertNotNull(compile(NETS.replace(made, many), null, null, null));
        assertEquals("RANGE", refused(made, made.replace(":2", ":" + (PackCompiler.CREATED_UNITS_MAX + 1))));
        assertEquals("RANGE", refused(made, many + "," + made), "all effects together");
        assertEquals("CONSTRAINT_CONFLICT", refused(made, "{\"type\":\"heal\",\"amount\":1}"));
    }

    /** Places, things, resources, hours and days are those of the pack; without a week there is no day to name. */
    @Test
    void refusesWhatThePackDoesNotHave() {
        assertEquals("REFERENCE_UNKNOWN", refused("\"harbor\"", "\"lagoon\""));
        assertEquals("REFERENCE_UNKNOWN", refused("{\"item\":\"rope\"}", "{\"item\":\"net\"}"));
        assertEquals("REFERENCE_UNKNOWN", refused("\"stamina\"", "\"mana\""));
        assertEquals("REFERENCE_UNKNOWN", refused("\"evening\"", "\"dusk\""));
        String days = NETS.replace("\"minutes\":90", "\"minutes\":90,\"weekdays\":[\"toil\"]");
        assertEquals("REFERENCE_UNKNOWN", assertThrows(PackException.class, () -> compile(days, null, null, null)).code());
        assertNotNull(compile(days, "{\"id\":\"rules.calendar\",\"kind\":\"rule\",\"data\":{\"ruleType\":\"calendar\",\"weekdays\":["
                + "{\"id\":\"toil\",\"name\":\"Toil\"},{\"id\":\"rest-day\",\"name\":\"Rest Day\"}]}}", null, null));
    }

    /** The code this change of the attempt is refused with; the text to change must be there. */
    private static String denied(String from, String to) {
        assertTrue(SAIL.contains(from), from);
        return assertThrows(PackException.class, () -> compile(SAIL.replace(from, to), null, null, null), to).code();
    }

    /** An attribute, a difficulty and both outcomes are enough. How it went is read when it went so, and a reason with its activity. */
    @Test
    void acceptsChecks() {
        assertNotNull(compile("{\"id\":\"sail\",\"name\":\"Sail the Bay\",\"minutes\":60,\"check\":{\"modifiers\":null,"
                + "\"attribute\":\"might\","
                + "\"difficulty\":\"routine\",\"success\":\"Done.\",\"failure\":\"Not done.\"}}", null, null, null));
        var italian = new LinkedHashMap<String, String>();
        italian.put("check/success", "Arrivi all’isola.");
        italian.put("check/failure", "Il vento ti riporta indietro.");
        italian.put("check/modifiers/calm/why", "Conosci la baia");
        var pack = compile(SAIL, null, null, String.join(",", italian.entrySet().stream()
                .map(text -> translated(text.getKey(), text.getValue()).replace("sort-nets", "sail")).toList()));
        for (var text : italian.entrySet()) {
            var words = pack.localization().resolve("rules.activities", "/activities/sail/" + text.getKey(), "it");
            assertEquals(List.of(text.getValue(), "it", text.getKey().endsWith("why") ? "public" : "secret"),
                    List.of(words.text(), words.locale(), words.visibility()));
        }
        for (var field : Map.of("check/success", PackCompiler.ATTEMPT_OUTCOME_MAX, "check/failure", PackCompiler.ATTEMPT_OUTCOME_MAX,
                "check/modifiers/calm/why", PackCompiler.ATTEMPT_WHY_MAX).entrySet()) {
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(SAIL, null, null, translated(field.getKey(),
                    "n".repeat(field.getValue() + 1)).replace("sort-nets", "sail")), field.getKey()).code());
        }
    }

    /** A check stays within its bounds, names what the pack has and says each thing once. */
    @Test
    void refusesChecksThatDoNotHold() {
        assertEquals("SCHEMA", denied("\"attribute\":\"might\",", ""));
        assertEquals("REFERENCE_UNKNOWN", denied("\"attribute\":\"might\"", "\"attribute\":\"luck\""));
        assertEquals("REFERENCE_UNKNOWN", denied("\"skill\":\"sailing\"", "\"skill\":\"rowing\""));
        assertEquals("SCHEMA", denied("\"difficulty\":\"difficult\",", ""));
        assertEquals("SCHEMA", denied("\"difficulty\":\"difficult\"", "\"difficulty\":\"easy\""));
        assertEquals("SCHEMA", denied("\"difficulty\":\"difficult\"", "\"difficulty\":16"));
        assertEquals("SCHEMA", denied("\"success\":\"You reach the island.\",", ""));
        assertEquals("SCHEMA", denied("\"failure\":\"The wind turns you back.\",", ""));
        assertEquals("SCHEMA", denied("You reach the island.", "n".repeat(PackCompiler.ATTEMPT_OUTCOME_MAX + 1)));
        assertEquals("SCHEMA", denied("You know the bay", "n".repeat(PackCompiler.ATTEMPT_WHY_MAX + 1)));
        assertEquals("SCHEMA", denied("\"difficulty\":\"difficult\"", "\"difficulty\":\"difficult\",\"critical\":20"));
        assertEquals("RANGE", denied("\"amount\":2", "\"amount\":0"));
        assertEquals("SCHEMA", denied("\"amount\":2", "\"amount\":4"));
        assertEquals("SCHEMA", denied("\"when\":{\"visited\":\"harbor\"},", ""));
        assertEquals("REFERENCE_UNKNOWN", denied("{\"visited\":\"harbor\"}", "{\"visited\":\"lagoon\"}"));
        String calm = SAIL.substring(SAIL.indexOf("{\"id\":\"calm\""), SAIL.indexOf("],\"success\""));
        assertEquals("DUPLICATE", denied(calm, calm + "," + calm));
        assertEquals("SCHEMA", denied(calm, String.join(",", java.util.stream.IntStream.range(0, 5)
                .mapToObj(index -> calm.replace("calm", "calm-" + index)).toList())));
    }

    /** What happens after a failure has the same bounds as what comes of an activity. */
    @Test
    void refusesSetbacksNoCommandCanDo() {
        String lost = "{\"type\":\"modifyResource\",\"resource\":\"stamina\",\"amount\":-1}";
        assertEquals("SCHEMA", denied(lost, "{\"type\":\"damage\",\"amount\":1}"));
        assertEquals("REFERENCE_UNKNOWN", denied("\"resource\":\"stamina\"", "\"resource\":\"mana\""));
        String made = "{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":%d}";
        assertNotNull(compile(SAIL.replace(lost, made.formatted(PackCompiler.CREATED_UNITS_MAX)), null, null, null));
        assertEquals("RANGE", denied(lost, made.formatted(PackCompiler.CREATED_UNITS_MAX + 1)));
    }

    /** A condition can ask whether an attempt was ever brought off; an activity that cannot fail has no success to ask for. */
    @Test
    void conditionsKnowASuccess() {
        assertNotNull(compile(SAIL + "," + WALK, null, "{\"succeeded\":\"sail\"}", null));
        assertEquals("REFERENCE_UNKNOWN", assertThrows(PackException.class, () -> compile(SAIL + "," + WALK, null,
                "{\"succeeded\":\"walk\"}", null)).code());
        assertEquals("REFERENCE_UNKNOWN", assertThrows(PackException.class, () -> compile(SAIL, null,
                "{\"succeeded\":\"row\"}", null)).code());
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(SAIL, null, "{\"succeeded\":1}", null)).code());
    }

    /** A condition counts an activity of the pack, wherever the rule stands in it; an activity can wait for another one. */
    @Test
    void conditionsCountActivities() {
        assertNotNull(compile(NETS, null, "{\"ge\":[{\"timesDone\":\"sort-nets\"},3]}", null));
        String later = WALK.replace("\"minutes\":1", "\"minutes\":1,\"when\":{\"ge\":[{\"timesDone\":\"sort-nets\"},1]}");
        assertNotNull(compile(later + "," + NETS, null, null, null));
        assertEquals("REFERENCE_UNKNOWN", assertThrows(PackException.class, () -> compile(NETS, null,
                "{\"ge\":[{\"timesDone\":\"mend-nets\"},3]}", null)).code());
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(NETS, null, "{\"timesDone\":\"sort-nets\"}", null)).code());
    }
}
