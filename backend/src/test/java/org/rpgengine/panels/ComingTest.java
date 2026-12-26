package org.rpgengine.panels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestPack;

/**
 * What the panels say is coming (P22.10-B): the dated events everybody knows of and the promises whose time runs out, each with its
 * moment. No database.
 */
class ComingTest {
    private static final long DAY = 86_400;
    private static final String CALENDAR = """
            ,{"id":"rules.calendar","kind":"rule","data":{"ruleType":"calendar",
              "weekdays":[{"id":"toil","name":"Toil"},{"id":"market-day","name":"Market Day"}],"events":[
              {"id":"feast","name":"Lantern Feast","day":2,"time":"18:00","place":"grove"},
              {"id":"comet","name":"The Comet","day":2,"announce":"then"},{"id":"tide","name":"Low Tide","day":2,"announce":"never"},
              {"id":"fair-3","name":"Fair","day":3},{"id":"fair-4","name":"Fair","day":4},{"id":"fair-5","name":"Fair","day":5},
              {"id":"fair-6","name":"Fair","day":6},{"id":"fair-7","name":"Fair","day":7}]}}""";
    private static PanelContent dated;
    private static PanelContent plain;

    /** Construct a stateless fixture. */
    ComingTest() { }

    /** Compile the reference pack with and without a calendar. */
    @BeforeAll
    static void compile() throws Exception {
        var files = QuestPack.withItalianPlaces();
        plain = PanelContent.from(CampaignPackSnapshot.local(new PackCompiler().compile(new PackParser().parse(files))));
        String rules = new String(files.get("rules.json"), StandardCharsets.UTF_8);
        int end = rules.lastIndexOf("]}");
        files.put("rules.json", (rules.substring(0, end) + CALENDAR + rules.substring(end)).getBytes(StandardCharsets.UTF_8));
        dated = PanelContent.from(CampaignPackSnapshot.local(new PackCompiler().compile(new PackParser().parse(files))));
    }

    /** The next few events are listed with their place and moment in the reader's words; what is told only then, or never, is not. */
    @Test
    void announcesWhatEverybodyKnowsOf() {
        var coming = PlayPanels.Coming.of(dated, 0, List.of(), SupportedLocale.IT);
        assertEquals(List.of("feast", "fair-3", "fair-4", "fair-5", "fair-6"), ids(coming), "a bounded number, the next one first");
        var feast = coming.events().getFirst();
        assertEquals(new PlayPanels.Text("Lantern Feast", "en", true), feast.name());
        assertEquals("grove", feast.place().id());
        assertEquals("Boschetto delle lanterne", feast.place().name().text());
        assertEquals(new PlayPanels.Clock(DAY + 64_800, 2, 18, 0, 0), feast.clock());
        assertEquals("Market Day, sera", feast.calendar().words());
        assertNull(coming.events().get(1).place());
        assertEquals(List.of("fair-3", "fair-4", "fair-5", "fair-6", "fair-7"),
                ids(PlayPanels.Coming.of(dated, DAY + 64_800, List.of(), SupportedLocale.EN)), "what happens now is no longer coming");
        assertNull(PlayPanels.Coming.of(dated, 6 * DAY, List.of(), SupportedLocale.EN));
        assertNull(PlayPanels.Coming.of(plain, 0, List.of(), SupportedLocale.EN));
    }

    /** Only a promise the engine breaks has a deadline: it is the player's own, it has a time, and that time is not over. */
    @Test
    void listsThePromisesWhoseTimeRunsOut() {
        var promises = List.of(promise(5L, null, "a"), promise(null, "word", "b"), promise(9L, "word", "c"), promise(400L, "return", "d"),
                promise(10L, "word", "e"), promise(300L, "word", "f"), promise(500L, "word", "g"));
        var coming = PlayPanels.Coming.of(plain, 10, promises, SupportedLocale.EN);
        assertEquals(List.of("e", "f", "d"), coming.deadlines().stream().map(PlayPanels.Deadline::terms).toList());
        assertEquals(List.of(), coming.events());
        assertEquals(new PlayPanels.Clock(10, 1, 0, 0, 10), coming.deadlines().getFirst().clock());
        assertNull(coming.deadlines().getFirst().calendar(), "an adventure without a calendar has no words for it");
        assertEquals("Toil, night", PlayPanels.Coming.of(dated, 10, promises, SupportedLocale.EN).deadlines().getFirst().calendar()
                .words());
        assertEquals(List.of("e", "f", "d"), PlayPanels.Coming.of(null, 10, promises, SupportedLocale.EN).deadlines().stream()
                .map(PlayPanels.Deadline::terms).toList());
    }

    /** A meeting asks for the player when it begins, so it is sorted by that and says both moments; while it lasts it stays (P22.10-D). */
    @Test
    void countsAMeetingFromItsBeginning() {
        var promises = List.of(promise(300L, "word", "a"), promise(200L, 900L, "meeting", "b"), promise(100L, "word", "c"));
        var coming = PlayPanels.Coming.of(plain, 10, promises, SupportedLocale.EN).deadlines();
        assertEquals(List.of("c", "b", "a"), coming.stream().map(PlayPanels.Deadline::terms).toList());
        assertNull(coming.getFirst().starts());
        assertEquals(new PlayPanels.Clock(200, 1, 0, 3, 20), coming.get(1).starts());
        assertEquals(new PlayPanels.Clock(900, 1, 0, 15, 0), coming.get(1).clock());
        var begun = PlayPanels.Coming.of(plain, 250, promises, SupportedLocale.EN).deadlines();
        assertEquals(List.of("b", "a"), begun.stream().map(PlayPanels.Deadline::terms).toList());
        assertNull(PlayPanels.Coming.of(plain, 901, promises, SupportedLocale.EN));
        // The words are those of the beginning.
        var night = List.of(promise(DAY + 64_800, 2 * DAY + 18_000, "meeting", "d"));
        assertEquals("Market Day, evening", PlayPanels.Coming.of(dated, 10, night, SupportedLocale.EN).deadlines().getFirst().calendar()
                .words());
    }

    private static List<String> ids(PlayPanels.Coming coming) {
        return coming.events().stream().map(PlayPanels.Ahead::eventId).toList();
    }

    private static PlayPanels.Promise promise(Long due, String keptBy, String terms) {
        return promise(null, due, keptBy, terms);
    }

    private static PlayPanels.Promise promise(Long from, Long due, String keptBy, String terms) {
        return new PlayPanels.Promise(UUID.randomUUID(), "PROMISE", keptBy == null ? "OWED_TO_YOU" : "YOU_OWE", "Player", "Warden", terms,
                "en", from, due, false, 1, keptBy, null);
    }
}
