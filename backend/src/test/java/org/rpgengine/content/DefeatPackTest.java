package org.rpgengine.content;

import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.inventory.InventoryModel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a pack lets the story go on after a lost fight (P22.12-D, ADR 0102). The fight is {@code close-rush} at the trailhead of the
 * encounter fixture, whose warden travels along from some trust on. Beside the grove there are a secret cellar and a pit that nobody can
 * leave, and beside its clerk a spy nobody may know of.
 */
class DefeatPackTest {
    private static final String CARRIED = "{\"id\":\"carried\",\"by\":\"warden\",\"stakes\":\"The warden brings you out.\","
            + "\"outcome\":\"You wake up in the grove.\",\"to\":\"grove\",\"minutes\":90,\"health\":3}";
    private static final String ROBBED = "{\"id\":\"robbed\",\"when\":{\"visited\":\"grove\"},\"stakes\":\"They empty your pockets.\","
            + "\"outcome\":\"Nobody looks back.\",\"takes\":[{\"item\":\"coin\",\"quantity\":20},{\"item\":\"kit\"}]}";
    /** The least a way can say. */
    private static final String LEFT = "{\"id\":\"left\",\"stakes\":\"They leave you there.\",\"outcome\":\"You get up alone.\"}";
    private static final String SPARED = "{\"id\":\"spared\",\"stakes\":\"They want coins.\",\"outcome\":\"You give your word.\","
            + "\"owes\":{\"to\":\"warden\",\"item\":\"coin\",\"quantity\":15,\"days\":10}}";
    private static final String WAYS = CARRIED + "," + ROBBED + "," + SPARED + "," + LEFT;

    /** Construct the stateless fixture. */
    DefeatPackTest() { }

    /**
     * Compile the fixture with these ways.
     *
     * @param ways the ways, separated by commas
     * @param overlay entries of an Italian overlay, or null for none
     */
    private static CompiledPack compile(String ways, String overlay) {
        try {
            var files = new TreeMap<>(EncounterPack.files());
            replace(files, "encounters.json", "\"name\":\"Close Rush\",", "\"name\":\"Close Rush\",\"defeats\":[" + ways + "],");
            replace(files, "npcs.json", "\"role\":\"Trail keeper\",", "\"role\":\"Trail keeper\",\"relationship\":{\"dimensions\":["
                    + "{\"id\":\"trust\",\"min\":0,\"max\":5}],\"causes\":[{\"on\":\"spoken-to\",\"dimension\":\"trust\",\"delta\":1}],"
                    + "\"companion\":{\"dimension\":\"trust\",\"atLeast\":3}},");
            replace(files, "npcs.json", "\"definitions\":[", "\"definitions\":[{\"id\":\"clerk\",\"kind\":\"npc\",\"data\":{"
                    + "\"name\":\"Clerk\",\"role\":\"Counts coins\",\"location\":\"grove\"}},{\"id\":\"spy\",\"kind\":\"npc\",\"data\":{"
                    + "\"name\":\"Spy\",\"role\":\"Listens\",\"location\":\"grove\",\"knowledge\":\"secret\"}},");
            replace(files, "locations.json", "\"definitions\": [", "\"definitions\": [" + place("cellar", "\"knowledge\":\"secret\",", true)
                    + "," + place("pit", "", false) + "," + place("shed", "", false).replace(",\"accessible\":false", "") + ","
                    + place("burrow", "", true).replace("\"to\":\"trailhead\"", "\"to\":\"cellar\"") + ",");
            String manifest = new String(files.get("adventure.json"), StandardCharsets.UTF_8);
            manifest = manifest.replace("\"modules\":[]", "\"modules\":[{\"id\":\"relationships\"}]");
            assertTrue(manifest.contains("relationships"), "mutation target missing");
            if (overlay != null) {
                files.put("it.json", ("{\"schemaVersion\":1,\"entries\":[" + overlay + "]}").getBytes(StandardCharsets.UTF_8));
                manifest = manifest.replace("\"files\":[", "\"localizations\":{\"it\":[\"it.json\"]},\"files\":[{\"path\":\"it.json\","
                        + "\"category\":\"localization\"},");
            }
            files.put("adventure.json", manifest.getBytes(StandardCharsets.UTF_8));
            return new PackCompiler().compile(new PackParser().parse(files));
        } catch (URISyntaxException failure) {
            throw new AssertionError(failure);
        }
    }

    private static String place(String id, String more, boolean open) {
        return "{\"id\":\"" + id + "\",\"kind\":\"location\",\"data\":{\"name\":\"The " + id + "\",\"description\":\"Dark.\"," + more
                + "\"links\":[{\"to\":\"trailhead\",\"accessible\":" + open + "}]}}";
    }

    private static void replace(Map<String, byte[]> files, String name, String from, String to) {
        String text = new String(files.get(name), StandardCharsets.UTF_8);
        assertTrue(text.contains(from), "mutation target missing in " + name + ": " + from);
        files.put(name, text.replace(from, to).getBytes(StandardCharsets.UTF_8));
    }

    /** The code this change of the ways is refused with; the text to change must be there. */
    private static String refused(String from, String to) {
        assertTrue(WAYS.contains(from), from);
        return assertThrows(PackException.class, () -> compile(WAYS.replace(from, to), null), to).code();
    }

    private static String alone(String ways) {
        return assertThrows(PackException.class, () -> compile(ways, null), ways).code();
    }

    /** What is at stake and what comes of it are enough; the rest is optional. */
    @Test
    void acceptsWays() {
        assertNotNull(compile(LEFT, null));
        assertNotNull(compile(WAYS, null));
        assertNotNull(compile(WAYS.replace("\"by\":\"warden\",", "\"by\":\"warden\",\"when\":{\"visited\":\"grove\"},"), null));
        assertNotNull(compile(IntStream.range(1, PackCompiler.DEFEATS_MAX).mapToObj(index -> ROBBED.replace("robbed", "robbed-" + index))
                .collect(Collectors.joining(",")) + "," + LEFT, null));
    }

    /** What is at stake is public like the fight, what comes of it is not told before; each has a translation and its limit. */
    @Test
    void translatesTheTextsWithinTheirLimits() {
        var italian = new LinkedHashMap<String, String>();
        italian.put("robbed/stakes", "Ti svuotano le tasche.");
        italian.put("robbed/outcome", "Nessuno si volta indietro.");
        var pack = compile(WAYS, italian.entrySet().stream().map(text -> translated(text.getKey(), text.getValue()))
                .collect(Collectors.joining(",")));
        for (var text : italian.entrySet()) {
            var words = pack.localization().resolve("close-rush", "/defeats/" + text.getKey(), "it");
            assertEquals(List.of(text.getValue(), "it", text.getKey().endsWith("stakes") ? "public" : "secret"),
                    List.of(words.text(), words.locale(), words.visibility()), text.getKey());
        }
        var limits = Map.of("left/stakes", PackCompiler.DEFEAT_STAKES_MAX, "left/outcome", PackCompiler.DEFEAT_OUTCOME_MAX);
        limits.forEach((field, limit) -> {
            assertNotNull(compile(WAYS, translated(field, "n".repeat(limit))), field);
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(WAYS, translated(field, "n".repeat(limit + 1))),
                    field).code());
        });
        assertEquals("SCHEMA", refused("They leave you there.", "n".repeat(PackCompiler.DEFEAT_STAKES_MAX + 1)));
        assertEquals("SCHEMA", refused("You get up alone.", "n".repeat(PackCompiler.DEFEAT_OUTCOME_MAX + 1)));
    }

    private static String translated(String field, String text) {
        return "{\"id\":\"close-rush\",\"field\":\"/defeats/" + field + "\",\"text\":\"" + text + "\"}";
    }

    /** Exactly the last way always holds: a loss is never without one, and no way is written for nothing. */
    @Test
    void onlyTheLastWayAlwaysHolds() {
        assertEquals("CONSTRAINT_CONFLICT", alone(CARRIED));
        assertEquals("CONSTRAINT_CONFLICT", alone(ROBBED));
        assertEquals("CONSTRAINT_CONFLICT", alone(SPARED), "the person who is owed something can be gone");
        String nothing = SPARED.replaceAll("\"owes\":.*", "\"owes\":null}");
        assertNotNull(compile(nothing, null), "an empty debt is none");
        assertEquals("CONSTRAINT_CONFLICT", alone(nothing + "," + LEFT));
        assertEquals("CONSTRAINT_CONFLICT", alone(LEFT + "," + ROBBED));
        assertEquals("CONSTRAINT_CONFLICT", alone(LEFT + "," + LEFT.replace("\"left\"", "\"alone\"")));
        assertEquals("SCHEMA", alone(""));
        assertEquals("SCHEMA", alone(IntStream.rangeClosed(1, PackCompiler.DEFEATS_MAX).mapToObj(index -> ROBBED.replace("robbed",
                "robbed-" + index)).collect(Collectors.joining(",")) + "," + LEFT));
        assertEquals("DUPLICATE", refused("\"id\":\"robbed\"", "\"id\":\"carried\""));
    }

    /** The character can only come to a place the player may know, is not at already and can leave again. */
    @Test
    void refusesPlacesNobodyShouldWakeUpIn() {
        assertEquals("CONSTRAINT_CONFLICT", refused("\"to\":\"grove\"", "\"to\":\"trailhead\""));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"to\":\"grove\"", "\"to\":\"cellar\""));
        for (String closed : List.of("pit", "shed", "burrow")) {
            assertEquals("CONSTRAINT_CONFLICT", refused("\"to\":\"grove\"", "\"to\":\"" + closed + "\""), closed);
        }
        assertEquals("REFERENCE_UNKNOWN", refused("\"to\":\"grove\"", "\"to\":\"lagoon\""));
        assertEquals("REFERENCE_KIND", refused("\"to\":\"grove\"", "\"to\":\"warden\""));
    }

    /** Only somebody who can travel along carries the character out. */
    @Test
    void refusesWhoCannotCarryAnybody() {
        assertEquals("CONSTRAINT_CONFLICT", refused("\"by\":\"warden\"", "\"by\":\"clerk\""));
        assertEquals("REFERENCE_UNKNOWN", refused("\"by\":\"warden\"", "\"by\":\"captain\""));
        assertEquals("REFERENCE_KIND", refused("\"by\":\"warden\"", "\"by\":\"grove\""));
    }

    /** A debt names somebody the player may know, an item, no more than one payment can hold, and a time as long as a promise can run. */
    @Test
    void refusesDebtsNobodyCanPay() {
        assertNotNull(compile(SPARED.replace("\"quantity\":15,", "") + "," + LEFT, null));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"to\":\"warden\"", "\"to\":\"spy\""));
        assertEquals("REFERENCE_UNKNOWN", refused("\"to\":\"warden\"", "\"to\":\"captain\""));
        assertEquals("REFERENCE_KIND", refused("\"to\":\"warden\"", "\"to\":\"grove\""));
        assertEquals("REFERENCE_KIND", refused("\"to\":\"warden\",\"item\":\"coin\"", "\"to\":\"warden\",\"item\":\"clerk\""));
        for (String days : List.of("0", "31", "1.5", "\"10\"")) {
            assertEquals("SCHEMA", refused("\"days\":10", "\"days\":" + days), days);
        }
        for (String needed : List.of("\"to\":\"warden\",", ",\"days\":10")) {
            assertEquals("SCHEMA", refused(needed, ""), needed);
        }
        assertEquals("SCHEMA", refused("\"days\":10", "\"days\":10,\"interest\":2"));
        assertEquals("SCHEMA", refused("\"quantity\":15", "\"quantity\":0"));
        String kits = "\"item\":\"kit\",\"quantity\":";
        assertNotNull(compile(WAYS.replace("\"item\":\"coin\",\"quantity\":15", kits + InventoryModel.MAX_SPENT_STACKS), null));
        assertEquals("RANGE", refused("\"item\":\"coin\",\"quantity\":15", kits + (InventoryModel.MAX_SPENT_STACKS + 1)));
    }

    /** Texts are needed, numbers have bounds, and no more is taken than one settlement can take. */
    @Test
    void refusesWaysThatDoNotHold() {
        for (String needed : List.of("\"stakes\":\"They leave you there.\",", ",\"outcome\":\"You get up alone.\"", "\"id\":\"left\",")) {
            assertEquals("SCHEMA", refused(needed, ""), needed);
        }
        assertEquals("SCHEMA", refused("\"minutes\":90", "\"minutes\":1441"));
        assertEquals("SCHEMA", refused("\"minutes\":90", "\"minutes\":-1"));
        assertEquals("SCHEMA", refused("\"health\":3", "\"health\":1000"));
        assertEquals("SCHEMA", refused("\"health\":3", "\"health\":3,\"owes\":\"warden\""));
        assertEquals("SCHEMA", refused("\"quantity\":20", "\"quantity\":0"));
        assertEquals("REFERENCE_UNKNOWN", refused("\"item\":\"coin\"", "\"item\":\"pearl\""));
        assertEquals("REFERENCE_UNKNOWN", refused("{\"visited\":\"grove\"}", "{\"visited\":\"lagoon\"}"));
        assertEquals("DUPLICATE", refused("{\"item\":\"kit\"}", "{\"item\":\"coin\"}"));
        assertNotNull(compile(WAYS.replace("{\"item\":\"kit\"}", "{\"item\":\"kit\",\"quantity\":" + InventoryModel.MAX_SPENT_STACKS + "}"),
                null));
        assertEquals("RANGE", refused("{\"item\":\"kit\"}", "{\"item\":\"kit\",\"quantity\":" + (InventoryModel.MAX_SPENT_STACKS + 1)
                + "}"));
    }
}
