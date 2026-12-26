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

/** What a pack lets the player win a person over for, and the conditions and bonds that read how it ended (P22.12-B, ADR 0100). */
class ContestPackTest {
    private static final String FACTS = "\"facts\":["
            + "{\"id\":\"mooring\",\"text\":\"The mooring is rotten.\",\"visibility\":\"secret\"},"
            + "{\"id\":\"ghost\",\"text\":\"The keeper is a ghost.\",\"visibility\":\"secret\",\"rumor\":{\"truth\":\"false\","
            + "\"from\":[\"keeper\"]}}],";
    private static final String REASON = "{\"id\":\"reason\",\"text\":\"Explain the errand\",\"attribute\":\"might\",\"skill\":\"sailing\","
            + "\"difficulty\":\"demanding\",\"modifiers\":[{\"id\":\"stalls\",\"when\":{\"visited\":\"market\"},\"amount\":1,"
            + "\"why\":\"You know the stalls\"}]}";
    private static final String SHOUT = "{\"id\":\"shout\",\"text\":\"Raise your voice\",\"attribute\":\"might\","
            + "\"difficulty\":\"routine\",\"when\":{\"visited\":\"market\"},"
            + "\"offends\":{\"why\":\"The keeper hates noise\",\"when\":{\"visited\":\"harbor\"}}}";
    private static final String WANTS = "{\"id\":\"rope\",\"text\":\"Offer a new mooring\",\"fact\":\"mooring\"}";
    private static final String TOLL = "{\"id\":\"toll\",\"name\":\"The harbor toll\",\"opening\":\"The keeper holds out a hand.\","
            + "\"when\":{\"visited\":\"market\"},\"approaches\":[" + REASON + "," + SHOUT + "],\"wants\":[" + WANTS + "],"
            + "\"success\":\"The keeper waves you through.\",\"failure\":\"The keeper turns away.\","
            + "\"effects\":[{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":1}],"
            + "\"setback\":[{\"type\":\"modifyResource\",\"resource\":\"stamina\",\"amount\":-1}],\"againAfterDays\":3}";
    /** The least a contest can say. */
    private static final String BARE = "{\"id\":\"bare\",\"name\":\"N\",\"opening\":\"O\","
            + "\"approaches\":[{\"id\":\"ask\",\"text\":\"T\","
            + "\"attribute\":\"might\",\"difficulty\":\"routine\"}],\"success\":\"S\",\"failure\":\"F\"}";

    /** Construct the stateless fixture. */
    ContestPackTest() { }

    /**
     * The reference pack whose keeper can be won over.
     *
     * @param contests the contests, separated by commas
     * @param more further fields of the keeper, each with a comma after it
     * @param condition condition a quest waits for, or null for no quest
     * @param overlay entries of an Italian overlay, or null for none
     */
    private static CompiledPack compile(String contests, String more, String condition, String overlay) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        String npcs = files.get("npcs.json");
        assertTrue(npcs.contains("\"location\":\"harbor\","), "mutation target missing");
        files.put("npcs.json", npcs.replace("\"location\":\"harbor\",", FACTS + more + "\"contests\":[" + contests
                + "],\"location\":\"harbor\","));
        String modules = more.contains("relationship") ? "\"modules\":[{\"id\":\"relationships\"}]" : "\"modules\":[]";
        String manifest = files.get("adventure.json");
        String added = "";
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
            modules += ",\"localizations\":{\"it\":[\"it.json\"]}";
        }
        files.put("adventure.json", manifest.replace("\"modules\":[]", modules)
                .replace("{\"path\":\"generation.json\"", added + "{\"path\":\"generation.json\""));
        var bytes = new LinkedHashMap<String, byte[]>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackCompiler().compile(new PackParser().parse(bytes));
    }

    private static CompiledPack compile(String contests) {
        return compile(contests, "", null, null);
    }

    /** The code this change of the toll is refused with; the text to change must be there. */
    private static String refused(String from, String to) {
        assertTrue(TOLL.contains(from), from);
        return assertThrows(PackException.class, () -> compile(TOLL.replace(from, to)), to).code();
    }

    /** The code a quest with this condition is refused with. */
    private static String asked(String condition) {
        return assertThrows(PackException.class, () -> compile(TOLL, "", condition, null), condition).code();
    }

    private static String translated(String field, String text) {
        return "{\"id\":\"keeper\",\"field\":\"/contests/toll/" + field + "\",\"text\":\"" + text + "\"}";
    }

    /** What is at stake, one way to try and both endings are enough; the rest is optional. */
    @Test
    void acceptsContests() {
        assertNotNull(compile(BARE));
        assertNotNull(compile(TOLL + "," + BARE));
        assertNotNull(compile(TOLL.replace("\"effects\":[{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":1}],", "")
                .replace("\"wants\":[" + WANTS + "],", "\"wants\":[],")));
        assertNotNull(compile(TOLL.replace(",\"when\":{\"visited\":\"harbor\"}}", "}")), "an offence can be meant whatever happens");
        assertNotNull(compile(IntStream.range(0, PackCompiler.NPC_CONTESTS_MAX).mapToObj(index -> BARE.replace("bare", "bare-" + index))
                .collect(Collectors.joining(","))));
    }

    /** What a contest says is read only when the player can try it, so no text of it is public; each has a translation and its limit. */
    @Test
    void translatesTheTextsWithinTheirLimits() {
        var italian = new LinkedHashMap<String, String>();
        italian.put("name", "Il pedaggio del porto");
        italian.put("opening", "Chi custodisce il porto tende la mano.");
        italian.put("approaches/reason/text", "Spiega la commissione");
        italian.put("approaches/reason/modifiers/stalls/why", "Conosci le bancarelle");
        italian.put("approaches/shout/offends/why", "Chi custodisce il porto odia il rumore");
        italian.put("wants/rope/text", "Offri un nuovo ormeggio");
        italian.put("success", "Puoi passare.");
        italian.put("failure", "Non puoi passare.");
        var pack = compile(TOLL, "", null, italian.entrySet().stream().map(text -> translated(text.getKey(), text.getValue()))
                .collect(Collectors.joining(",")));
        for (var text : italian.entrySet()) {
            var words = pack.localization().resolve("keeper", "/contests/toll/" + text.getKey(), "it");
            assertEquals(List.of(text.getValue(), "it", "secret"), List.of(words.text(), words.locale(), words.visibility()),
                    text.getKey());
        }
        var limits = Map.of("name", PackCompiler.CONTEST_NAME_MAX, "opening", PackCompiler.CONTEST_OPENING_MAX, "approaches/shout/text",
                PackCompiler.CONTEST_STEP_MAX, "wants/rope/text", PackCompiler.CONTEST_STEP_MAX, "approaches/shout/offends/why",
                PackCompiler.ATTEMPT_WHY_MAX, "approaches/reason/modifiers/stalls/why", PackCompiler.ATTEMPT_WHY_MAX, "success",
                PackCompiler.CONTEST_OUTCOME_MAX, "failure", PackCompiler.CONTEST_OUTCOME_MAX);
        limits.forEach((field, limit) -> {
            assertNotNull(compile(TOLL, "", null, translated(field, "n".repeat(limit))), field);
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(TOLL, "", null, translated(field,
                    "n".repeat(limit + 1))), field).code());
        });
    }

    /** A contest stays within its bounds, names what the pack has and says each thing once. */
    @Test
    void refusesContestsThatDoNotHold() {
        for (String needed : List.of("\"name\":\"The harbor toll\",", "\"opening\":\"The keeper holds out a hand.\",",
                "\"success\":\"The keeper waves you through.\",", "\"failure\":\"The keeper turns away.\",",
                "\"text\":\"Explain the errand\",", "\"attribute\":\"might\",", "\"why\":\"The keeper hates noise\",",
                ",\"fact\":\"mooring\"")) {
            assertEquals("SCHEMA", refused(needed, ""), needed);
        }
        for (var text : Map.of("The harbor toll", PackCompiler.CONTEST_NAME_MAX, "The keeper holds out a hand.",
                PackCompiler.CONTEST_OPENING_MAX, "Explain the errand", PackCompiler.CONTEST_STEP_MAX, "Offer a new mooring",
                PackCompiler.CONTEST_STEP_MAX, "The keeper hates noise", PackCompiler.ATTEMPT_WHY_MAX, "The keeper turns away.",
                PackCompiler.CONTEST_OUTCOME_MAX).entrySet()) {
            assertEquals("SCHEMA", refused(text.getKey(), "n".repeat(text.getValue() + 1)), text.getKey());
        }
        assertEquals("REFERENCE_UNKNOWN", refused("\"attribute\":\"might\"", "\"attribute\":\"luck\""));
        assertEquals("REFERENCE_UNKNOWN", refused("\"skill\":\"sailing\"", "\"skill\":\"rowing\""));
        assertEquals("REFERENCE_UNKNOWN", refused("{\"visited\":\"harbor\"}", "{\"visited\":\"lagoon\"}"));
        assertEquals("REFERENCE_UNKNOWN", refused("\"fact\":\"mooring\"", "\"fact\":\"tide\""));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"fact\":\"mooring\"", "\"fact\":\"ghost\""), "nobody can know a false rumor");
        assertEquals("DUPLICATE", refused("\"id\":\"shout\"", "\"id\":\"reason\""));
        assertEquals("DUPLICATE", refused("\"id\":\"rope\"", "\"id\":\"reason\""), "a command names both alike");
        assertEquals("DUPLICATE", refused(WANTS, WANTS + "," + WANTS.replace("\"id\":\"rope\"", "\"id\":\"tar\"")));
        assertEquals("DUPLICATE", assertThrows(PackException.class, () -> compile(TOLL + "," + TOLL)).code());
        assertEquals("SCHEMA", refused("\"againAfterDays\":3", "\"againAfterDays\":3,\"rounds\":9"));
        for (String days : List.of("0", "31")) {
            assertEquals("SCHEMA", refused("\"againAfterDays\":3", "\"againAfterDays\":" + days), days);
        }
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile("")).code());
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(IntStream.rangeClosed(0, PackCompiler.NPC_CONTESTS_MAX)
                .mapToObj(index -> BARE.replace("bare", "bare-" + index)).collect(Collectors.joining(",")))).code());
        assertEquals("SCHEMA", refused(SHOUT, IntStream.range(0, PackCompiler.CONTEST_APPROACHES_MAX).mapToObj(index ->
                SHOUT.replace("\"id\":\"shout\"", "\"id\":\"shout-" + index + "\"")).collect(Collectors.joining(","))));
    }

    /** One way is always possible and never offends, so nobody is stuck in front of a person or can only lose. */
    @Test
    void oneWayIsAlwaysOpen() {
        assertEquals("CONSTRAINT_CONFLICT", refused("\"approaches\":[" + REASON + ",", "\"approaches\":["));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"skill\":\"sailing\",", "\"skill\":\"sailing\",\"when\":{\"visited\":\"market\"},"));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"skill\":\"sailing\",", "\"skill\":\"sailing\",\"offends\":{\"why\":\"Because\"},"));
        assertNotNull(compile(TOLL.replace("," + SHOUT, "")));
    }

    /** What happens at either end has the same bounds as what comes of an activity. */
    @Test
    void refusesEndsNoCommandCanDo() {
        String made = "{\"type\":\"createItem\",\"item\":\"rope\",\"quantity\":1}";
        String lost = "{\"type\":\"modifyResource\",\"resource\":\"stamina\",\"amount\":-1}";
        for (String effect : List.of(made, lost)) {
            assertEquals("SCHEMA", refused(effect, "{\"type\":\"damage\",\"amount\":1}"));
        }
        assertEquals("REFERENCE_UNKNOWN", refused("\"resource\":\"stamina\"", "\"resource\":\"mana\""));
        assertEquals("RANGE", refused(made, made.replace(":1}", ":" + (PackCompiler.CREATED_UNITS_MAX + 1) + "}")));
    }

    /** Conditions ask how a contest of somebody in this pack ended, and an approach can ask it too. */
    @Test
    void conditionsAskHowItEnded() {
        assertNotNull(compile(TOLL, "", "{\"contest\":{\"npc\":\"keeper\",\"id\":\"toll\",\"result\":\"won\"}}", null));
        assertNotNull(compile(TOLL, "", "{\"not\":{\"contest\":{\"npc\":\"keeper\",\"id\":\"toll\",\"result\":\"lost\"}}}", null));
        assertNotNull(compile(BARE + "," + TOLL.replace("{\"visited\":\"harbor\"}",
                "{\"contest\":{\"npc\":\"keeper\",\"id\":\"bare\",\"result\":\"lost\"}}")));
        assertEquals("REFERENCE_UNKNOWN", asked("{\"contest\":{\"npc\":\"keeper\",\"id\":\"tax\",\"result\":\"won\"}}"));
        assertEquals("REFERENCE_UNKNOWN", asked("{\"contest\":{\"npc\":\"captain\",\"id\":\"toll\",\"result\":\"won\"}}"));
        assertEquals("REFERENCE_KIND", asked("{\"contest\":{\"npc\":\"harbor\",\"id\":\"toll\",\"result\":\"won\"}}"));
        assertEquals("SCHEMA", asked("{\"contest\":{\"npc\":\"keeper\",\"id\":\"toll\",\"result\":\"open\"}}"));
        assertEquals("SCHEMA", asked("{\"contest\":{\"npc\":\"keeper\",\"id\":\"toll\"}}"));
        assertEquals("SCHEMA", asked("{\"contest\":\"toll\"}"));
    }

    /** How it ended can change the bond with the very person: with one result, or with any. */
    @Test
    void bondsFollowTheEnd() {
        for (String result : List.of("", "\"result\":\"won\",", "\"result\":\"lost\",")) {
            assertNotNull(compile(TOLL, bond("\"contest\":\"toll\"," + result), null, null), result);
        }
        String any = bond("\"contest\":\"toll\",");
        String both = any.replace("\"delta\":2}]", "\"delta\":2},{\"on\":\"contest-ended\",\"contest\":\"toll\",\"result\":\"won\","
                + "\"dimension\":\"trust\",\"delta\":1}]");
        assertTrue(both.length() > any.length());
        assertEquals("DUPLICATE", assertThrows(PackException.class, () -> compile(TOLL, both, null, null)).code());
        var bad = Map.of("\"contest\":\"tax\",", "REFERENCE_UNKNOWN", "", "SCHEMA", "\"contest\":\"toll\",\"result\":\"open\",", "SCHEMA",
                "\"contest\":\"toll\",\"choice\":\"won\",", "SCHEMA");
        bad.forEach((cause, code) -> assertEquals(code, assertThrows(PackException.class, () -> compile(TOLL, bond(cause), null, null),
                cause).code(), cause));
    }

    /** The texts are read before the name is learned, so a name in them is pointed out. */
    @Test
    void warnsWhenAContestGivesTheNameAway() {
        String label = "\"knownAs\":\"Figure at the pier\",";
        assertEquals(List.of(), warnings(compile(TOLL, label, null, null)), "the word alone is not the name");
        assertEquals(List.of("NAME_GIVEN_AWAY"), warnings(compile(TOLL.replace("The keeper hates noise", "Keeper hates noise"), label,
                null, null)));
    }

    private static List<String> warnings(CompiledPack pack) {
        return pack.warnings().stream().map(PackWarning::code).filter("NAME_GIVEN_AWAY"::equals).toList();
    }

    /** A bond of the keeper with one cause that names this. */
    private static String bond(String about) {
        return "\"relationship\":{\"dimensions\":[{\"id\":\"trust\",\"min\":-5,\"max\":5}],\"causes\":[{\"on\":\"contest-ended\"," + about
                + "\"dimension\":\"trust\",\"delta\":2}]},";
    }
}
