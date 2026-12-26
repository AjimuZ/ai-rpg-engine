package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an activity finds out, what a quest wants to have found out, and how many ways there must be to it (P22.12-C, ADR 0101). The keeper
 * of the harbor cut the nets; four people can tell, and an activity can show it.
 */
class DiscoveryPackTest {
    private static final String CULPRIT = "{\"of\":\"keeper\",\"fact\":\"culprit\"}";
    private static final String MOTIVE = "{\"of\":\"keeper\",\"fact\":\"motive\"}";
    private static final String KNOWS_MOTIVE = "{\"knows\":" + MOTIVE + "}";
    private static final String KNOWS_CULPRIT = "{\"knows\":" + CULPRIT + "}";
    private static final String CHECK = "\"check\":{\"attribute\":\"might\",\"difficulty\":\"demanding\",\"success\":\"You see it.\","
            + "\"failure\":\"You see nothing.\"},";
    private static final String ONCE = "\"limit\":{\"times\":1,\"every\":\"campaign\"},";

    /** Construct the stateless fixture. */
    DiscoveryPackTest() { }

    /**
     * The reference pack with an investigation.
     *
     * @param topics topics of the people anna, bruno, carla and dino, in that order; one without a text has nobody
     * @param activities the activities, separated by commas, or null for none
     * @param quest what the quest asks for besides its rope, with a comma before it, or empty
     * @param more further fields of the keeper, each with a comma after it
     */
    private static CompiledPack compile(List<String> topics, String activities, String quest, String more) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        var people = new ArrayList<String>();
        var names = List.of("anna", "bruno", "carla", "dino");
        for (int person = 0; person < topics.size(); person++) {
            people.add("{\"id\":\"" + names.get(person) + "\",\"kind\":\"npc\",\"data\":{\"name\":\"" + names.get(person)
                    + "\",\"role\":\"Docker\",\"location\":\"market\",\"topics\":[" + topics.get(person) + "]}}");
        }
        String keeper = files.get("npcs.json");
        assertTrue(keeper.contains("\"location\":\"harbor\","), "mutation target missing");
        keeper = keeper.replace("\"location\":\"harbor\",", "\"facts\":["
                + "{\"id\":\"culprit\",\"text\":\"The keeper cut the nets.\",\"visibility\":\"secret\"},"
                + "{\"id\":\"motive\",\"text\":\"The keeper wants the pier empty.\",\"visibility\":\"secret\"},"
                + "{\"id\":\"ghost\",\"text\":\"A ghost cut the nets.\",\"visibility\":\"secret\",\"rumor\":{\"truth\":\"false\","
                + "\"from\":[\"keeper\"]}}]," + more + "\"location\":\"harbor\",");
        files.put("npcs.json", people.isEmpty() ? keeper : keeper.substring(0, keeper.lastIndexOf("]}")) + ","
                + String.join(",", people) + "]}");
        if (activities != null) {
            String declared = files.get("rules.json");
            files.put("rules.json", declared.substring(0, declared.lastIndexOf("]}")) + ",{\"id\":\"rules.activities\",\"kind\":\"rule\","
                    + "\"data\":{\"ruleType\":\"activities\",\"activities\":[" + activities + "]}}]}");
        }
        files.put("quests.json", PackCompilerTest.envelope("""
                {"id":"nets","kind":"quest","data":{"name":"Nets","summary":"Somebody cut the nets.","issuer":"keeper",
                "objectives":[{"id":"rope","description":"Get rope.","when":{"possesses":{"item":"rope"}}}%s],
                "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"nets","id":"rope"}}}]}}""".formatted(quest)));
        files.put("adventure.json", files.get("adventure.json").replace("{\"path\":\"generation.json\"",
                "{\"path\":\"quests.json\",\"category\":\"quests\"},{\"path\":\"generation.json\""));
        var bytes = new LinkedHashMap<String, byte[]>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackCompiler().compile(new PackParser().parse(bytes));
    }

    private static CompiledPack compile(List<String> topics, String activities, String quest) {
        return compile(topics, activities, quest, "");
    }

    private static PackException refused(List<String> topics, String activities, String quest) {
        return assertThrows(PackException.class, () -> compile(topics, activities, quest));
    }

    /** A topic that tells this fact, under this condition or always. */
    private static String tells(String id, String fact, String when) {
        return "{\"id\":\"" + id + "\",\"ask\":\"Who was it?\"," + (when == null ? "" : "\"when\":" + when + ",") + "\"reveals\":[" + fact
                + "]}";
    }

    private static String tells(String fact) {
        return tells("nets", fact, null);
    }

    /** An activity that finds these facts, with these further fields, each with a comma after it. */
    private static String finds(String id, String more, String facts) {
        return "{\"id\":\"" + id + "\",\"name\":\"Look around\",\"minutes\":30," + more + "\"reveals\":[" + facts + "]}";
    }

    /** An objective of the quest that asks for this fact. */
    private static String asks(String fact, boolean optional) {
        return ",{\"id\":\"who\",\"description\":\"Who cut the nets?\"," + (optional ? "\"optional\":true," : "") + "\"discovery\":" + fact
                + "}";
    }

    private static String asks(String fact) {
        return asks(fact, false);
    }

    /** A needed discovery is found out from three people, or in as many ways as there are different activities. */
    @Test
    void threeDifferentWaysAreEnough() {
        assertNotNull(compile(List.of(tells(CULPRIT), tells(CULPRIT), tells(CULPRIT)), null, asks(CULPRIT)));
        assertNotNull(compile(List.of(tells(CULPRIT), tells(CULPRIT)), finds("search", CHECK, CULPRIT), asks(CULPRIT)));
        assertNotNull(compile(List.of(), finds("search", "", CULPRIT) + "," + finds("dive", "", CULPRIT) + ","
                + finds("watch", "", CULPRIT + "," + MOTIVE), asks(CULPRIT)));
        assertNotNull(compile(List.of(), finds("search", "", ""), ""), "an activity can find nothing");
    }

    /** With fewer the pack is refused where the quest asks, and the message names the ways there are. */
    @Test
    void fewerAreRefused() {
        var two = refused(List.of(tells(CULPRIT), tells(CULPRIT)), null, asks(CULPRIT));
        assertEquals("CONSTRAINT_CONFLICT", two.code());
        assertTrue(two.getMessage().contains("keeper/culprit") && two.getMessage().contains("person:anna")
                && two.getMessage().contains("person:bruno"), two.getMessage());
        // One person who can be asked in two ways is still one person.
        assertEquals("CONSTRAINT_CONFLICT", refused(List.of(tells(CULPRIT) + "," + tells("again", CULPRIT, null), tells(CULPRIT)), null,
                asks(CULPRIT)).code());
        assertEquals("CONSTRAINT_CONFLICT", refused(List.of(tells(MOTIVE), tells(MOTIVE), tells(MOTIVE)), null, asks(CULPRIT)).code());
    }

    /** What the quest does not need may have one way only, but it has one. */
    @Test
    void anOptionalOneNeedsOneWay() {
        assertNotNull(compile(List.of(tells(CULPRIT)), null, asks(CULPRIT, true)));
        assertEquals("CONSTRAINT_CONFLICT", refused(List.of(), null, asks(CULPRIT, true)).code());
    }

    /** A way that only somebody who already knows the answer can take leads nowhere, also when the circle has two steps. */
    @Test
    void aWayThatNeedsTheAnswerIsNone() {
        var plain = List.of(tells(CULPRIT), tells(CULPRIT));
        for (String circle : List.of(KNOWS_CULPRIT, "{\"all\":[{\"visited\":\"market\"}," + KNOWS_CULPRIT + "]}",
                "{\"any\":[" + KNOWS_CULPRIT + ",{\"all\":[" + KNOWS_CULPRIT + "," + KNOWS_MOTIVE + "]}]}")) {
            assertEquals("CONSTRAINT_CONFLICT", refused(with(plain, tells("nets", CULPRIT, circle)), null, asks(CULPRIT)).code(), circle);
        }
        for (String open : List.of("{\"not\":" + KNOWS_CULPRIT + "}", "{\"any\":[" + KNOWS_CULPRIT + ",{\"visited\":\"market\"}]}",
                "{\"visited\":\"market\"}")) {
            assertNotNull(compile(with(plain, tells("nets", CULPRIT, open)), null, asks(CULPRIT)), open);
        }
        // The motive opens the third way: it counts when somebody tells the motive first, and not when that takes the answer.
        var third = with(plain, tells("nets", CULPRIT, KNOWS_MOTIVE));
        assertNotNull(compile(with(third, tells(MOTIVE)), null, asks(CULPRIT)));
        assertEquals("CONSTRAINT_CONFLICT", refused(third, null, asks(CULPRIT)).code(), "nobody tells the motive");
        assertEquals("CONSTRAINT_CONFLICT", refused(with(third, tells("nets", MOTIVE, KNOWS_CULPRIT)), null, asks(CULPRIT)).code());
        // With a choice between the two, one of them has to come first.
        var choice = with(plain, tells("nets", CULPRIT, "{\"any\":[" + KNOWS_CULPRIT + "," + KNOWS_MOTIVE + "]}"));
        assertNotNull(compile(with(choice, tells(MOTIVE)), null, asks(CULPRIT)));
        assertEquals("CONSTRAINT_CONFLICT", refused(with(choice, tells("nets", MOTIVE, KNOWS_CULPRIT)), null, asks(CULPRIT)).code());
    }

    /** Whoever learns a fact together with the answer has the answer: what that fact opens is no further way, unless it is told alone. */
    @Test
    void whatIsTaughtWithTheAnswerOpensNoWay() {
        var after = List.of(tells("nets", CULPRIT, KNOWS_MOTIVE), tells("nets", CULPRIT, KNOWS_MOTIVE));
        String both = finds("search", "", CULPRIT + "," + MOTIVE);
        assertEquals("CONSTRAINT_CONFLICT", refused(after, both, asks(CULPRIT)).code());
        assertNotNull(compile(with(after, tells(MOTIVE)), both, asks(CULPRIT)));
        assertNotNull(compile(after, both + "," + finds("dive", "", MOTIVE), asks(CULPRIT)));
    }

    /** The dice may not close the last way: an attempt that can be made once in the whole campaign is not enough alone. */
    @Test
    void oneWayStaysOpenWhateverTheDiceSay() {
        String lost = finds("search", CHECK + ONCE, CULPRIT) + "," + finds("dive", CHECK + ONCE, CULPRIT);
        assertEquals("CONSTRAINT_CONFLICT", refused(List.of(), lost + "," + finds("watch", CHECK + ONCE, CULPRIT), asks(CULPRIT)).code());
        for (String lasting : List.of(CHECK, CHECK + "\"limit\":{\"times\":1,\"every\":\"day\"},", ONCE, "")) {
            assertNotNull(compile(List.of(), lost + "," + finds("watch", lasting, CULPRIT), asks(CULPRIT)), lasting);
        }
        assertNotNull(compile(List.of(tells(CULPRIT)), lost, asks(CULPRIT)), "a person can be asked again");
        assertEquals("CONSTRAINT_CONFLICT", refused(List.of(), finds("search", CHECK + ONCE, CULPRIT), asks(CULPRIT, true)).code());
        assertNotNull(compile(List.of(), finds("search", "\"check\":null," + ONCE, CULPRIT), asks(CULPRIT, true)), "no check");
        // Three people who all wait for what one roll can lose are no safe way either.
        var after = List.of(tells("nets", CULPRIT, KNOWS_MOTIVE), tells("nets", CULPRIT, KNOWS_MOTIVE), tells("nets", CULPRIT,
                KNOWS_MOTIVE));
        var lone = refused(after, finds("search", CHECK + ONCE, MOTIVE), asks(CULPRIT));
        assertEquals("CONSTRAINT_CONFLICT", lone.code());
        assertTrue(lone.getMessage().contains("lost by the dice"), lone.getMessage());
        assertNotNull(compile(after, finds("search", CHECK, MOTIVE), asks(CULPRIT)));
        assertNotNull(compile(with(after, tells(MOTIVE)), finds("search", CHECK + ONCE, MOTIVE), asks(CULPRIT)));
    }

    /** Both name a fact of this pack that somebody can know, and say it once and in one way. */
    @Test
    void refusesWhatCannotBeKnown() {
        var three = List.of(tells(CULPRIT), tells(CULPRIT), tells(CULPRIT));
        for (var bad : List.of(List.of("REFERENCE_UNKNOWN", "{\"of\":\"keeper\",\"fact\":\"weather\"}"),
                List.of("REFERENCE_UNKNOWN", "{\"of\":\"captain\",\"fact\":\"culprit\"}"),
                List.of("REFERENCE_KIND", "{\"of\":\"rope\",\"fact\":\"culprit\"}"),
                List.of("CONSTRAINT_CONFLICT", "{\"of\":\"keeper\",\"fact\":\"ghost\"}"),
                List.of("SCHEMA", "{\"fact\":\"culprit\"}"), List.of("SCHEMA", "{\"of\":\"keeper\"}"),
                List.of("SCHEMA", "{\"of\":\"keeper\",\"fact\":\"culprit\",\"text\":\"The keeper did it.\"}"))) {
            assertEquals(bad.getFirst(), refused(three, null, asks(bad.getLast())).code(), bad.getLast());
            assertEquals(bad.getFirst(), refused(three, finds("search", "", bad.getLast()), "").code(), bad.getLast());
        }
        assertEquals("DUPLICATE", refused(three, finds("search", "", CULPRIT + "," + CULPRIT), "").code());
        assertEquals("SCHEMA", refused(three, finds("search", "", IntStream.rangeClosed(0, PackCompiler.TOPIC_FACTS_MAX)
                .mapToObj(index -> CULPRIT).collect(Collectors.joining(","))), "").code());
        assertEquals("CONSTRAINT_CONFLICT", refused(three, null, asks(CULPRIT + ",\"when\":" + KNOWS_CULPRIT)).code());
        assertEquals("SCHEMA", refused(three, null, ",{\"id\":\"who\",\"description\":\"Who cut the nets?\"}").code());
    }

    /**
     * A condition or a want that reads a fact nothing teaches can never hold. The author is told once for each fact, at the first place
     * that asks for it.
     */
    @Test
    void warnsOfAFactNobodyTeaches() {
        String waits = ",{\"id\":\"why\",\"description\":\"Find the reason.\",\"when\":{\"all\":[" + KNOWS_MOTIVE + ",{\"not\":"
                + KNOWS_MOTIVE + "}]}}";
        assertEquals(1, untaught(compile(List.of(), null, waits)));
        assertEquals(2, untaught(compile(List.of(), null, waits + ",{\"id\":\"who\",\"description\":\"Find out.\",\"when\":" + KNOWS_CULPRIT
                + "}")));
        assertEquals(0, untaught(compile(List.of(tells(MOTIVE)), null, waits)));
        assertEquals(0, untaught(compile(List.of(), finds("search", "", MOTIVE), waits)));
        assertEquals(1, untaught(compile(List.of(tells("nets", MOTIVE, KNOWS_MOTIVE)), null, waits)), "only who knows it is told");

        String toll = "\"contests\":[{\"id\":\"toll\",\"name\":\"The toll\",\"opening\":\"A hand is held out.\",\"approaches\":[{\"id\":"
                + "\"ask\",\"text\":\"Ask\",\"attribute\":\"might\",\"difficulty\":\"routine\"}],\"wants\":[{\"id\":\"quiet\",\"text\":"
                + "\"Offer a quiet pier\",\"fact\":\"motive\"}],\"success\":\"Pass.\",\"failure\":\"Go.\"}],";
        assertEquals(1, untaught(compile(List.of(), null, "", toll)));
        assertEquals(0, untaught(compile(List.of(tells(MOTIVE)), null, "", toll)));
    }

    /** Whoever is there sees a change of life, but nobody can count on being there: it is no way to a discovery. */
    @Test
    void aChangeOfLifeIsNoWay() {
        String life = "\"life\":{\"changes\":[{\"id\":\"gone\",\"to\":\"away\",\"when\":{\"visited\":\"market\"},"
                + "\"fact\":\"motive\"}]},";
        assertEquals(0, untaught(compile(List.of(), null, ",{\"id\":\"why\",\"description\":\"Find the reason.\",\"when\":"
                + KNOWS_MOTIVE + "}", life)));
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(List.of(), null, asks(MOTIVE, true), life))
                .code());
        // What it teaches can still open a way to something else, unless the change itself waits for that.
        assertNotNull(compile(List.of(tells("nets", CULPRIT, KNOWS_MOTIVE)), null, asks(CULPRIT, true), life));
        var three = List.of(tells(CULPRIT), tells(CULPRIT), tells("nets", CULPRIT, KNOWS_MOTIVE));
        assertNotNull(compile(three, null, asks(CULPRIT), life));
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(three, null, asks(CULPRIT),
                life.replace("{\"visited\":\"market\"}", KNOWS_CULPRIT))).code());
    }

    private static long untaught(CompiledPack pack) {
        return pack.warnings().stream().map(PackWarning::code).filter("FACT_NOT_TAUGHT"::equals).count();
    }

    private static List<String> with(List<String> topics, String more) {
        var all = new ArrayList<>(topics);
        all.add(more);
        return all;
    }
}
