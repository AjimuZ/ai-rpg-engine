package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Acquisition;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.Book.Section;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL acceptance of the people, facts and rumors in the in-game book (P22.9-B, ADR 0089): a person has one page before and
 * after their name is known; where they are and what became of them is what the character saw or was told, never what is stored; and
 * somebody kept secret is nowhere until revealed.
 *
 * <p>The gate keeper Osric stands at the trailhead with the hidden lurker, the recluse Aldous lives in the grove and dies two hours into
 * the story, and the miller lives at the tower, where the character never goes. Osric can be asked about the last two.
 */
@SpringBootTest
class BookOfPeopleTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String DIED = "The recluse closed his eyes and did not wake up.";
    private static final String DEBT = "The miller owes the wardens three sacks.";
    @Autowired private Book book;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    BookOfPeopleTest() { }

    /** Give people labels, one of them a death, and one a debt somebody else tells of. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                npc("warden", Map.of("name", "Osric", "knownAs", "Gate keeper", "role", "Trail keeper", "description",
                        "Wears a grey coat.", "location", "trailhead", "topics", List.of(
                                topic("recluse", "How is the recluse?", "hermit", "died"), topic("sacks", "Who owes you?", "miller", "debt")))),
                npc("hermit", Map.of("name", "Aldous", "knownAs", "Old recluse", "role", "Recluse", "description", "Mends a net.",
                        "location", "grove", "facts", List.of(fact("died", DIED)), "life", Map.of("changes", List.of(Map.of("id", "dies",
                                "to", "dead", "when", Map.of("ge", List.of(Map.of("worldTime", "hours"), 2)), "fact", "died"))))),
                npc("miller", Map.of("name", "Miller", "role", "Grinds the corn", "description", "White to the elbows.",
                        "location", "tower", "facts", List.of(fact("debt", DEBT)))),
                npc("lurker", Map.of("name", "Lurker", "role", "Hidden watcher", "description", "Crouches behind the shelter.",
                        "location", "trailhead", "knowledge", "secret"))));
    }

    private static Map<String, Object> npc(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    private static Map<String, Object> topic(String id, String ask, String of, String fact) {
        return Map.of("id", id, "ask", ask, "reveals", List.of(Map.of("of", of, "fact", fact)));
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    /** The page is the same before and after the name is learned, and neither it nor its address gives the name away. */
    @Test
    void aPersonHasOnePageUnderEveryName() {
        assertEquals(List.of(), states(Section.PEOPLE), "nobody is known before the first look around");
        execute(new TypedCommand.Wait(60));
        String warden = world.warden().toString();
        assertEquals(List.of(warden + " here"), states(Section.PEOPLE));
        var before = page(Section.PEOPLE, warden);
        assertEquals("Gate keeper", before.entry().name().text());
        assertEquals("Wears a grey coat.", before.text().text());
        assertEquals("Trail keeper", before.person().role().text());
        assertEquals("trailhead", before.person().last().place().ref());
        assertTrue(before.person().last().seen());
        assertNull(before.person().last().informant());
        assertEquals("active", before.person().life());
        String shown = JSON.writeValueAsString(before) + JSON.writeValueAsString(index(Section.PEOPLE, null));
        assertFalse(shown.contains("Osric") || shown.contains("\"warden\""), shown);
        assertEquals(1, index(Section.PEOPLE, "grey coat").total());
        assertEquals(0, index(Section.PEOPLE, "osric").total(), "a search does not confirm a name either");

        execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        var after = page(Section.PEOPLE, warden);
        assertEquals("Osric", after.entry().name().text());
        assertEquals(1, index(Section.PEOPLE, "osric").total());
        assertTrue(after.events().stream().anyMatch(event -> event.type().equals("SPEECH_DELIVERED")), after.events().toString());
        assertNotNull(after.person().first());
        assertTrue(find(Section.CHRONICLE, Long.toString(after.person().first().sequence())).isPresent(), "the first meeting has its turn");
        assertEquals(List.of(warden), page(Section.PLACES, "trailhead").place().people().stream().map(Book.Entry::ref).toList());
    }

    /** Somebody kept secret is in no section, no count and no page. A rumor is told without saying whom it means; being told they exist is enough. */
    @Test
    void aSecretPersonIsNowhereUntilRevealed() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        UUID rumor = claim("actor:" + world.lurker(), Predicate.STATEMENT, "Somebody breathes behind the shelter.", Disclosure.HOLDERS);
        internal(new KnowledgeChange.Belief(UUID.randomUUID(), world.player(), rumor, Stance.RUMORED, Acquisition.TOLD, world.warden(), null,
                null, 0));
        for (Section section : Section.values()) {
            String all = JSON.writeValueAsString(index(section, null));
            assertFalse(all.contains("Lurker") || all.contains("watcher") || all.contains(world.lurker().toString()), section + ": " + all);
        }
        assertTrue(find(Section.PEOPLE, world.lurker().toString()).isEmpty());
        var tale = page(Section.TALES, rumor.toString());
        assertEquals("rumored", tale.entry().state());
        assertEquals("Somebody breathes behind the shelter.", tale.entry().name().text());
        assertEquals(world.warden().toString(), tale.tale().informant().ref());
        assertNull(tale.tale().about(), "the rumor means somebody the character does not know of");

        claim("actor:" + world.lurker(), Predicate.EXISTS, null, Disclosure.COMMON);
        var known = page(Section.PEOPLE, world.lurker().toString());
        assertEquals("heard", known.entry().state());
        assertNull(known.text(), "nobody has seen them");
        assertNull(known.person().role());
        assertNull(known.person().life());
        assertEquals(world.lurker().toString(), page(Section.TALES, rumor.toString()).tale().about().ref());
    }

    /** Somebody who died unseen is still where they were. Only the news changes the page, and it says who told it. */
    @Test
    void aPersonIsAsTheyWereSeenLast() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        String recluse = hermit.toString();
        execute(new TypedCommand.Wait(7_200));
        assertEquals("DEAD", jdbc.queryForObject("select life_status from actor where id = ?", String.class, hermit));
        var unaware = page(Section.PEOPLE, recluse);
        assertEquals("seen", unaware.entry().state());
        assertEquals("grove", unaware.person().last().place().ref());
        assertNull(unaware.person().last().missed());
        assertEquals("active", unaware.person().life());
        assertFalse(JSON.writeValueAsString(unaware).contains(DIED));
        assertEquals(List.of(), unaware.person().facts());

        execute(new TypedCommand.Speak(world.warden(), "How is the recluse?", "recluse"));
        var aware = page(Section.PEOPLE, recluse);
        assertEquals("dead", aware.person().life());
        assertEquals("grove", aware.person().last().place().ref());
        assertEquals(List.of(DIED), statements(aware.person().facts()));
        var news = page(Section.TALES, aware.person().facts().getFirst().ref());
        assertEquals("knows", news.entry().state());
        assertEquals("told", news.tale().acquisition());
        assertEquals(world.warden().toString(), news.tale().informant().ref());
        assertEquals("people", news.tale().about().section());
        assertEquals(recluse, news.tale().about().ref());
        assertEquals(1, news.events().size(), "the one time they learned of it");
        assertTrue(statements(page(Section.PEOPLE, world.warden().toString()).person().told()).contains(DIED));
        assertEquals(1, index(Section.TALES, "recluse eyes").total());
    }

    /** Somebody the character was only told about has a page with what was told, and nothing they could not know. */
    @Test
    void somebodyHeardOfHasNoFace() {
        execute(new TypedCommand.Wait(60));
        String miller = CreatedNpcs.id(jdbc, world.campaign(), "miller").toString();
        assertTrue(find(Section.PEOPLE, miller).isEmpty(), "a person of the pack nobody spoke of is as absent as a secret one");
        execute(new TypedCommand.Speak(world.warden(), "Who owes you?", "sacks"));
        var heard = page(Section.PEOPLE, miller);
        assertEquals("heard", heard.entry().state());
        assertEquals("Miller", heard.entry().name().text());
        assertNull(heard.text());
        assertNull(heard.person().role());
        assertNull(heard.person().last());
        assertNull(heard.person().life());
        assertNull(heard.person().first());
        assertEquals(List.of(DEBT), statements(heard.person().facts()));
        assertEquals(0, index(Section.PEOPLE, "elbows").total());
        assertEquals(List.of(world.warden() + " here", miller + " heard"), states(Section.PEOPLE), "the closest first");
    }

    /** Both parties know what they promised each other; what two others promised is not told. */
    @Test
    void promisesStandOnThePageOfThePerson() {
        execute(new TypedCommand.Wait(60));
        promise(world.player(), world.warden(), "I will bring the oil.");
        promise(world.warden(), world.player(), "I will open the gate at dawn.");
        promise(world.warden(), hermit, "I will keep your secret.");
        var vows = page(Section.PEOPLE, world.warden().toString()).person().vows();
        assertEquals(List.of("false open I will open the gate at dawn.", "true open I will bring the oil."), vows.stream()
                .map(vow -> vow.owed() + " " + vow.status() + " " + vow.terms().text()).toList(), "the latest first");
        assertTrue(vows.stream().allMatch(vow -> vow.kind().equals("PROMISE") && vow.ended() == null && vow.due() == null));
    }

    /** Record a claim of the world that is true. */
    private UUID claim(String subject, Predicate predicate, String statement, Disclosure disclosure) {
        UUID id = UUID.randomUUID();
        internal(new KnowledgeChange.Claim(id, subject, predicate, null, null, null, statement, statement == null ? null : "en", disclosure,
                Truth.TRUE, null, 0));
        return id;
    }

    private Book.Index index(Section section, String query) {
        return book.index(world.owner(), world.adventure(), world.campaign(), section, query, null, Book.MAX_PART);
    }

    private Optional<Book.Page> find(Section section, String ref) {
        return book.page(world.owner(), world.adventure(), world.campaign(), section, ref, null, Book.DEFAULT_PART);
    }

    private Book.Page page(Section section, String ref) {
        return find(section, ref).orElseThrow(() -> new AssertionError(section + " " + ref));
    }

    private List<String> states(Section section) {
        return index(section, null).entries().stream().map(entry -> entry.ref() + " " + entry.state()).toList();
    }

    private static List<String> statements(List<Book.Entry> tales) {
        return tales.stream().map(tale -> tale.name().text()).toList();
    }
}
