package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where and when a pack lets somebody meet the player (P22.10-D, ADR 0096). */
class MeetingPackTest {
    private static final String SCHEDULE = "\"schedule\":[{\"from\":\"00:00\",\"location\":\"harbor\"}],";
    private static final String MARKET = "{\"place\":\"market\",\"partsOfDay\":[\"evening\",\"night\"],\"when\":{\"visited\":\"market\"}}";

    /** Construct the stateless fixture. */
    MeetingPackTest() { }

    /** The reference pack whose keeper has these fields; the world file and the rules can be changed too. */
    private static CompiledPack compile(String fields, String market, String rules) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        String npcs = files.get("npcs.json");
        assertTrue(npcs.contains("\"location\":\"harbor\","), "mutation target missing");
        files.put("npcs.json", npcs.replace("\"location\":\"harbor\",", fields + "\"location\":\"harbor\","));
        String world = files.get("world.json");
        assertTrue(world.contains("\"name\":\"Market\","), "mutation target missing");
        files.put("world.json", world.replace("\"name\":\"Market\",", "\"name\":\"Market\"," + market));
        String declared = files.get("rules.json");
        files.put("rules.json", declared.substring(0, declared.lastIndexOf("]}")) + rules + "]}");
        var bytes = new LinkedHashMap<String, byte[]>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackCompiler().compile(new PackParser().parse(bytes));
    }

    private static CompiledPack compile(String meetings) {
        return compile(SCHEDULE + "\"meetings\":[" + meetings + "],", "", "");
    }

    private static String refused(String meetings) {
        return assertThrows(PackException.class, () -> compile(meetings), meetings).code();
    }

    /** A place is enough; the hours and the condition are optional. */
    @Test
    void acceptsMeetings() {
        assertNotNull(compile("{\"place\":\"market\"}"));
        assertNotNull(compile(MARKET + ",{\"place\":\"harbor\",\"partsOfDay\":[\"morning\"]}"));
        String days = MARKET.replace("\"when\"", "\"weekdays\":[\"market-day\"],\"when\"");
        assertEquals("REFERENCE_UNKNOWN", refused(days), "without a week there is no day to name");
        assertNotNull(compile(SCHEDULE + "\"meetings\":[" + days + "],", "", ",{\"id\":\"rules.calendar\",\"kind\":\"rule\",\"data\":{"
                + "\"ruleType\":\"calendar\",\"weekdays\":[{\"id\":\"toil\",\"name\":\"Toil\"},{\"id\":\"market-day\","
                + "\"name\":\"Market Day\"}]}}"));
    }

    /** One to four places, each once, and nothing the engine would not look at. */
    @Test
    void refusesMeetingsThatDoNotHold() {
        assertEquals("SCHEMA", refused(""));
        assertEquals("SCHEMA", refused(String.join(",", List.of(MARKET, MARKET, MARKET, MARKET, MARKET))));
        assertEquals("DUPLICATE", refused(MARKET + ",{\"place\":\"market\"}"));
        assertEquals("SCHEMA", refused("{\"partsOfDay\":[\"evening\"]}"));
        assertEquals("SCHEMA", refused(MARKET.replace("\"when\"", "\"minutes\":60,\"when\"")));
        assertEquals("REFERENCE_UNKNOWN", refused(MARKET.replace("{\"place\":\"market\"", "{\"place\":\"lagoon\"")));
        assertEquals("REFERENCE_KIND", refused(MARKET.replace("{\"place\":\"market\"", "{\"place\":\"rope\"")));
        assertEquals("REFERENCE_UNKNOWN", refused(MARKET.replace("night", "dusk")));
        assertEquals("REFERENCE_UNKNOWN", refused(MARKET.replace("{\"visited\":\"market\"}", "{\"visited\":\"lagoon\"}")));
    }

    /** Whoever has no schedule has nothing to come back to, and a proposal would name a secret place. */
    @Test
    void refusesWhoeverCannotComeBackAndSecretPlaces() {
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile("\"meetings\":[" + MARKET + "],", "", ""))
                .code());
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(SCHEDULE + "\"meetings\":[" + MARKET + "],",
                "\"knowledge\":\"secret\",", "")).code());
    }
}
