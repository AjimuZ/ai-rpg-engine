package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The moments a pack declares, endings among them, the conditions that ask about them and the bonds they change (P22.11, ADR 0097 and
 * ADR 0098).
 */
class MomentPackTest {
    private static final String TAKE = "{\"id\":\"take\",\"text\":\"Take the rope.\",\"outcome\":\"The rope holds.\","
            + "\"when\":{\"visited\":\"market\"},\"costs\":[{\"resource\":\"stamina\",\"amount\":2}],"
            + "\"items\":[{\"item\":\"rope\"}],"
            + "\"effects\":[{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":2}]}";
    private static final String LEAVE = "{\"id\":\"leave\",\"text\":\"Step back.\",\"outcome\":\"The boat drifts off.\"}";
    private static final String DATA = "\"name\":\"A Boat Comes Loose\",\"opening\":\"A boat pulls at its last knot.\","
            + "\"brief\":\"The water is loud.\",\"with\":[\"keeper\"],"
            + "\"place\":\"harbor\",\"partsOfDay\":[\"evening\"],\"when\":{\"visited\":\"market\"},\"priority\":7,\"offers\":2,"
            + "\"exchanges\":3,\"otherwise\":\"The knot gives way.\",\"choices\":[" + TAKE + "," + LEAVE + "]";
    private static final String BOAT = moment("boat", DATA);
    private static final String GULL = moment("gull", "\"name\":\"A Gull\",\"opening\":\"A gull lands beside you.\"");
    private static final String LAMP = moment("lamp", "\"name\":\"The Last Lamp\",\"opening\":\"The lamp is lit.\",\"ending\":{\"route\":"
            + "\"harbor-lights\",\"epilogue\":\"It burned until spring.\"}");

    /** Construct the stateless fixture. */
    MomentPackTest() { }

    private static String moment(String id, String data) {
        return "{\"id\":\"" + id + "\",\"kind\":\"anchor\",\"data\":{" + data + "}}";
    }

    /**
     * The reference pack with these moments.
     *
     * @param moments the definitions, separated by commas
     * @param npcs what replaces the text {@code "location":"harbor",} of the keeper, or null to change nobody
     * @param condition condition a quest waits for, or null for no quest
     * @param overlay entries of an Italian overlay, or null for none
     */
    private static CompiledPack compile(String moments, String npcs, String condition, String overlay) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        String added = "{\"path\":\"moments.json\",\"category\":\"anchors\"},";
        files.put("moments.json", PackCompilerTest.envelope(moments));
        String manifest = files.get("adventure.json");
        if (npcs != null) {
            assertTrue(files.get("npcs.json").contains("\"location\":\"harbor\","), "mutation target missing");
            files.put("npcs.json", files.get("npcs.json").replace("\"location\":\"harbor\",", npcs + "\"location\":\"harbor\","));
            manifest = manifest.replace("\"modules\":[]", "\"modules\":[{\"id\":\"relationships\"}]");
        }
        if (condition != null) {
            added += "{\"path\":\"quests.json\",\"category\":\"quests\"},";
            files.put("quests.json", PackCompilerTest.envelope("""
                    {"id":"ferry","kind":"quest","data":{"name":"Ferry","summary":"Cross the bay.","issuer":"keeper",
                    "availableWhen":%s,"objectives":[{"id":"rope","description":"Get rope.","when":{"possesses":{"item":"rope"}}}],
                    "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"ferry","id":"rope"}}}]}}"""
                    .formatted(condition)));
        }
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

    private static CompiledPack compile(String moments) {
        return compile(moments, null, null, null);
    }

    /** The code this change of the boat is refused with; the text to change must be there. */
    private static String refused(String from, String to) {
        assertTrue(BOAT.contains(from), from);
        return assertThrows(PackException.class, () -> compile(BOAT.replace(from, to)), to).code();
    }

    /** The code a quest with this condition is refused with. */
    private static String asked(String condition) {
        return assertThrows(PackException.class, () -> compile(BOAT + "," + GULL, null, condition, null), condition).code();
    }

    private static String translated(String field, String text) {
        return "{\"id\":\"boat\",\"field\":\"" + field + "\",\"text\":\"" + text + "\"}";
    }

    /** A name and an opening are enough for a moment that only tells; one that asks can say much more. */
    @Test
    void acceptsMoments() {
        assertNotNull(compile(GULL));
        assertNotNull(compile(BOAT + "," + GULL));
        assertNotNull(compile(BOAT.replace("\"place\":\"harbor\"", "\"locationTag\":\"quay\"")));
        assertNotNull(compile(moment("bare", "\"name\":\"N\",\"opening\":\"O\",\"choices\":[" + LEAVE + "]")));
        assertNotNull(compile(GULL.replace("\"name\"", "\"brief\":\"It is not afraid.\",\"name\"")));
    }

    /** Every text can be translated within the bounds of its source, and none of them is public before the moment comes. */
    @Test
    void translatesEveryTextAndKeepsItBack() {
        var words = Map.of("/name", "Una barca si scioglie", "/opening", "Una barca tira l'ultimo nodo.", "/otherwise", "Il nodo cede.",
                "/brief", "L'acqua fa rumore.", "/choices/take/text", "Prendi la corda.", "/choices/take/outcome", "La corda tiene.");
        var pack = compile(BOAT, null, null, words.entrySet().stream().map(text -> translated(text.getKey(), text.getValue()))
                .collect(Collectors.joining(",")));
        words.forEach((field, text) -> {
            var found = pack.localization().resolve("boat", field, "it");
            assertEquals(List.of(text, "it", "secret"), List.of(found.text(), found.locale(), found.visibility()), field);
        });
        assertTrue(pack.localization().resolve("boat", "/choices/leave/text", "it").fallback());
        var most = Map.of("/name", PackCompiler.MOMENT_NAME_MAX, "/opening", PackCompiler.MOMENT_OPENING_MAX, "/otherwise",
                PackCompiler.MOMENT_OUTCOME_MAX, "/brief", PackCompiler.MOMENT_BRIEF_MAX, "/choices/take/text",
                PackCompiler.MOMENT_CHOICE_MAX, "/choices/take/outcome", PackCompiler.MOMENT_OUTCOME_MAX);
        most.forEach((field, max) -> {
            assertNotNull(compile(BOAT, null, null, translated(field, "n".repeat(max))), field);
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(BOAT, null, null, translated(field,
                    "n".repeat(max + 1))), field).code());
        });
    }

    /** A moment stays within its bounds and says each thing once. */
    @Test
    void refusesMomentsThatDoNotHold() {
        assertEquals("SCHEMA", refused("\"name\":\"A Boat Comes Loose\",", ""));
        assertEquals("SCHEMA", refused("\"opening\":\"A boat pulls at its last knot.\",", ""));
        assertEquals("SCHEMA", refused("A Boat Comes Loose", "n".repeat(PackCompiler.MOMENT_NAME_MAX + 1)));
        assertEquals("SCHEMA", refused("A boat pulls at its last knot.", "n".repeat(PackCompiler.MOMENT_OPENING_MAX + 1)));
        assertEquals("SCHEMA", refused("The knot gives way.", "n".repeat(PackCompiler.MOMENT_OUTCOME_MAX + 1)));
        assertEquals("SCHEMA", refused("The water is loud.", "n".repeat(PackCompiler.MOMENT_BRIEF_MAX + 1)));
        assertEquals("SCHEMA", refused("Take the rope.", "n".repeat(PackCompiler.MOMENT_CHOICE_MAX + 1)));
        assertEquals("SCHEMA", refused("The rope holds.", "n".repeat(PackCompiler.MOMENT_OUTCOME_MAX + 1)));
        assertEquals("SCHEMA", refused(",\"outcome\":\"The rope holds.\"", ""));
        assertEquals("SCHEMA", refused("\"priority\":7", "\"priority\":101"));
        assertEquals("SCHEMA", refused("\"offers\":2", "\"offers\":0"));
        assertEquals("SCHEMA", refused("\"offers\":2", "\"offers\":" + (PackCompiler.MOMENT_OFFERS_MAX + 1)));
        assertEquals("SCHEMA", refused("\"exchanges\":3", "\"exchanges\":0"));
        assertEquals("SCHEMA", refused("\"exchanges\":3", "\"exchanges\":" + (PackCompiler.MOMENT_EXCHANGES_MAX + 1)));
        assertEquals("SCHEMA", refused("\"priority\":7", "\"priority\":7,\"danger\":1"));
        assertEquals("SCHEMA", refused("\"text\":\"Step back.\"", "\"text\":\"Step back.\",\"reward\":1"));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"place\":\"harbor\"", "\"place\":\"harbor\",\"locationTag\":\"quay\""));
        assertEquals("DUPLICATE", refused("\"id\":\"leave\"", "\"id\":\"take\""));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"id\":\"take\"", "\"id\":\"" + PackCompiler.OTHERWISE + "\""));
        String many = IntStream.rangeClosed(0, PackCompiler.MOMENT_CHOICES_MAX).mapToObj(index -> LEAVE.replace("leave", "leave-" + index))
                .collect(Collectors.joining(","));
        assertEquals("SCHEMA", refused(LEAVE, many));
        assertEquals("LIMIT", assertThrows(PackException.class, () -> compile(IntStream.rangeClosed(0, PackCompiler.MOMENTS_MAX)
                .mapToObj(index -> GULL.replace("\"gull\"", "\"gull-" + index + "\"")).collect(Collectors.joining(",")))).code());
    }

    /** Whoever is asked can always answer: one choice needs nothing. What nobody is asked for has no offers and no way out. */
    @Test
    void aPlayerWhoIsAskedCanAnswer() {
        assertEquals("CONSTRAINT_CONFLICT", refused("," + LEAVE, ""));
        for (String price : List.of("\"when\":{\"visited\":\"market\"}", "\"costs\":[{\"resource\":\"stamina\",\"amount\":1}]",
                "\"items\":[{\"item\":\"rope\"}]")) {
            assertEquals("CONSTRAINT_CONFLICT", refused("\"id\":\"leave\"", "\"id\":\"leave\"," + price), price);
        }
        for (String field : List.of("\"offers\":1", "\"exchanges\":1", "\"otherwise\":\"It flies off.\"")) {
            String told = GULL.replace("\"name\"", field + ",\"name\"");
            assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(told), field).code());
        }
    }

    /** A moment that only tells can be an ending with an epilogue; its route has a name or is the main one (P22.11-C). */
    @Test
    void aMomentCanBeAnEnding() {
        assertNotNull(compile(LAMP));
        assertNotNull(compile(LAMP.replace("\"route\":\"harbor-lights\",", "")));
        assertNotNull(compile(LAMP + "," + LAMP.replace("\"id\":\"lamp\"", "\"id\":\"fog\"")), "a route can have several endings");
        assertNotNull(compile(BOAT + "," + LAMP.replace("\"name\"", "\"when\":{\"chose\":{\"moment\":\"boat\",\"choice\":\"take\"}},"
                + "\"name\"")));
        var bad = Map.of(",\"epilogue\":\"It burned until spring.\"", "", "It burned until spring.", "n".repeat(
                PackCompiler.MOMENT_EPILOGUE_MAX + 1), "harbor-lights", "Harbor Lights", "\"route\":", "\"final\":true,\"route\":");
        bad.forEach((from, to) -> {
            assertTrue(LAMP.contains(from), from);
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(LAMP.replace(from, to)), from).code());
        });
        assertEquals("CONSTRAINT_CONFLICT", refused("\"priority\":7", "\"priority\":7,\"ending\":{\"epilogue\":\"The end.\"}"),
                "whoever is asked decides first");
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(LAMP.replace("\"name\"",
                "\"offers\":2,\"name\""))).code());
        assertEquals("REFERENCE_UNKNOWN", assertThrows(PackException.class, () -> compile(LAMP, null,
                "{\"chose\":{\"moment\":\"lamp\",\"choice\":\"otherwise\"}}", null)).code());
        assertNotNull(compile(LAMP, null, "{\"momentOver\":\"lamp\"}", null));
    }

    /** The epilogue is translated within its bound, and it is as secret as the rest until it is told (P22.11-C). */
    @Test
    void translatesTheEpilogueAndKeepsItBack() {
        String entry = "{\"id\":\"lamp\",\"field\":\"/ending/epilogue\",\"text\":\"%s\"}";
        var found = compile(LAMP, null, null, entry.formatted("Rimase accesa fino a primavera.")).localization().resolve("lamp",
                "/ending/epilogue", "it");
        assertEquals(List.of("Rimase accesa fino a primavera.", "it", "secret"), List.of(found.text(), found.locale(),
                found.visibility()));
        assertNotNull(compile(LAMP, null, null, entry.formatted("n".repeat(PackCompiler.MOMENT_EPILOGUE_MAX))));
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(LAMP, null, null, entry.formatted("n".repeat(
                PackCompiler.MOMENT_EPILOGUE_MAX + 1)))).code());
    }

    /** Places, people, things and hours are those of the pack, and what comes of a choice works outside a fight. */
    @Test
    void refusesWhatThePackDoesNotHave() {
        assertEquals("REFERENCE_UNKNOWN", refused("\"place\":\"harbor\"", "\"place\":\"lagoon\""));
        assertEquals("REFERENCE_UNKNOWN", refused("[\"keeper\"]", "[\"nobody\"]"));
        assertEquals("REFERENCE_KIND", refused("[\"keeper\"]", "[\"harbor\"]"));
        assertEquals("REFERENCE_UNKNOWN", refused("\"evening\"", "\"dusk\""));
        assertEquals("REFERENCE_UNKNOWN", refused("\"stamina\"", "\"mana\""));
        String made = "{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":2}";
        assertEquals("SCHEMA", refused(made, "{\"type\":\"damage\",\"amount\":1}"));
        assertEquals("RANGE", refused(made, made.replace(":2", ":" + (PackCompiler.CREATED_UNITS_MAX + 1))));
        assertEquals("RANGE", refused("{\"item\":\"rope\"}", "{\"item\":\"rope\",\"quantity\":49}"));
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(BOAT, "\"knowledge\":\"secret\",", null,
                null)).code(), "the opening would tell of a secret person");
    }

    /** Conditions ask whether a moment is over and how it ended; a moment that only tells has no way it could have ended. */
    @Test
    void conditionsAskAboutMoments() {
        for (String condition : List.of("{\"momentOver\":\"boat\"}", "{\"momentOver\":\"gull\"}",
                "{\"chose\":{\"moment\":\"boat\",\"choice\":\"take\"}}",
                "{\"not\":{\"chose\":{\"moment\":\"boat\",\"choice\":\"otherwise\"}}}")) {
            assertNotNull(compile(BOAT + "," + GULL, null, condition, null), condition);
        }
        assertNotNull(compile(GULL.replace("\"name\"", "\"when\":{\"chose\":{\"moment\":\"boat\",\"choice\":\"leave\"}},\"name\"") + ","
                + BOAT), "wherever the other moment stands");
        assertEquals("REFERENCE_UNKNOWN", asked("{\"momentOver\":\"storm\"}"));
        assertEquals("REFERENCE_KIND", asked("{\"momentOver\":\"harbor\"}"));
        assertEquals("REFERENCE_UNKNOWN", asked("{\"chose\":{\"moment\":\"boat\",\"choice\":\"swim\"}}"));
        assertEquals("REFERENCE_UNKNOWN", asked("{\"chose\":{\"moment\":\"gull\",\"choice\":\"otherwise\"}}"));
        assertEquals("SCHEMA", asked("{\"chose\":{\"moment\":\"boat\"}}"));
        assertEquals("SCHEMA", asked("{\"chose\":\"boat\"}"));
        assertEquals("SCHEMA", asked("{\"chose\":{\"moment\":\"boat\",\"choice\":\"take\",\"day\":1}}"));
    }

    /** What the player chose can change a bond: one choice, the default way out, or any end of a moment that asked. */
    @Test
    void bondsFollowChoices() {
        for (String choice : List.of("", "\"choice\":\"take\",", "\"choice\":\"otherwise\",")) {
            assertNotNull(compile(BOAT + "," + GULL, bond("\"moment\":\"boat\"," + choice), null, null), choice);
        }
        var bad = Map.of("\"moment\":\"boat\",\"choice\":\"swim\",", "REFERENCE_UNKNOWN", "\"moment\":\"storm\",", "REFERENCE_UNKNOWN",
                "\"moment\":\"gull\",", "CONSTRAINT_CONFLICT", "\"moment\":\"boat\",\"outcome\":\"take\",", "SCHEMA",
                "\"choice\":\"take\",", "SCHEMA");
        bad.forEach((cause, code) -> assertEquals(code, assertThrows(PackException.class, () -> compile(BOAT + "," + GULL, bond(cause),
                null, null), cause).code(), cause));
    }

    /** A bond of the keeper with one cause that names this. */
    private static String bond(String about) {
        return "\"relationship\":{\"dimensions\":[{\"id\":\"trust\",\"min\":-5,\"max\":5}],\"causes\":[{\"on\":\"moment-chosen\"," + about
                + "\"dimension\":\"trust\",\"delta\":2}]},";
    }
}
