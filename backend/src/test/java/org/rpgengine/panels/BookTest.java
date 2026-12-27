package org.rpgengine.panels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.panels.Book.Section;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestPack;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of the in-game book (P22.9): every section fills itself from play; a secret place and a secret quest are
 * absent from the index, its count, a search and the pages until the character knows them; pages are parted by cursors; a long past is
 * read a bounded piece at a time; and reading changes nothing.
 *
 * <p>The pack of most tests has these places: {@code trailhead} and {@code grove} with a way both ways, and from the grove open ways to
 * the {@code mill}, ten minutes away, and to the secret {@code vault}, and a blocked one to the {@code tower}.
 */
@SpringBootTest
class BookTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PLACES = """
            {"schemaVersion":1,"definitions":[
            {"id":"trailhead","kind":"location","data":{"name":"Mosslight Trailhead","description":"A footpath leaves a shelter.",
              "links":[{"to":"grove","accessible":true}]}},
            {"id":"grove","kind":"location","data":{"name":"Lantern Grove","description":"Pale flowers surround a weathered waystone.",
              "links":[{"to":"trailhead","accessible":true},{"to":"mill","accessible":true,"minutes":10},{"to":"vault","accessible":true},
                {"to":"tower","accessible":false}]}},
            {"id":"mill","kind":"location","data":{"name":"Old Mill","description":"A wheel turns in a café-brown stream."}},
            {"id":"tower","kind":"location","data":{"name":"Broken Tower","description":"Stairs that end in the air."}},
            {"id":"vault","kind":"location","data":{"name":"Sentinel Vault","description":"Sentinel gold.","knowledge":"secret",
              "links":[{"to":"grove","accessible":true}]}}]}""";
    private static final List<String> TABLES = List.of("campaign", "campaign_event", "operation_journal", "canonical_outbox", "actor",
            "actor_resource", "item_instance", "quest_state", "quest_objective", "location_visit", "knowledge_claim", "knowledge_belief",
            "encounter", "encounter_participant", "narration_publication", "campaign_stream_message", "book_page_mark");
    @Autowired private Book book;
    @Autowired private BookController controller;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    BookTest() { }

    /** Create an owner with an adventure, and a campaign on the pack with a secret place and a secret quest. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Book", "book", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        var files = QuestPack.files();
        files.put("locations.json", PLACES.getBytes(StandardCharsets.UTF_8));
        play(files);
    }

    /** Remove disposable rows. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, "
                + "canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, "
                + "campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, "
                + "ai_job_attempt, ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /** The character knows where they are, where the open ways lead, and after a journey where they have been and how often. */
    @Test
    void placesFillTheBookAsTheCharacterTravels() {
        assertEquals(List.of("trailhead here", "grove reachable"), states(index(Section.PLACES, null)));
        assertEquals(List.of("Mosslight Trailhead", "Lantern Grove"), names(index(Section.PLACES, null)));
        var before = page(Section.PLACES, "grove");
        assertEquals("Pale flowers surround a weathered waystone.", before.text().text());
        assertEquals(0, before.place().visits());
        assertNull(before.place().first());
        assertEquals(List.of("trailhead 0"), ways(before), "the way that leads there, seen from where the character has been");
        assertEquals(List.of(), before.events());

        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Wait(30));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("grove here", "trailhead visited", "mill reachable"), states(index(Section.PLACES, null)),
                "the tower's way is blocked, so nobody has told of it, and the vault is a secret");
        var grove = page(Section.PLACES, "grove");
        assertEquals(2, grove.place().visits());
        assertEquals(0, grove.place().first().seconds());
        assertEquals(90, grove.place().last().seconds());
        assertEquals(List.of("trailhead 0", "mill 600"), ways(grove));
        // What happened there, and nothing that happened elsewhere.
        assertTrue(statements(grove).contains("Waiting: 60 seconds pass."), statements(grove).toString());
        assertFalse(statements(grove).contains("Waiting: 30 seconds pass."), statements(grove).toString());
        assertEquals("Player moved from Mosslight Trailhead to Lantern Grove.", grove.events().getFirst().statement());
        assertTrue(grove.events().stream().allMatch(event -> event.place().ref().equals("grove")));
        assertTrue(statements(page(Section.PLACES, "trailhead")).contains("Waiting: 30 seconds pass."));
    }

    /** The way to a secret place is never told, not even by a count; a rumor changes nothing, and being told it exists does. */
    @Test
    void aSecretPlaceStaysOutOfTheBookUntilItIsKnown() {
        execute(new TypedCommand.Move("grove"));
        String words = "Sentinel rumor about the vault.";
        UUID rumor = about("location:vault", "STATEMENT", words, "COMMON");
        for (Section section : Section.values()) {
            String all = JSON.writeValueAsString(index(section, null));
            // The rumor is told in its own words, and only as a statement (ADR 0089).
            String rest = section == Section.TALES ? all.replace(words, "") : all;
            assertFalse(rest.contains("vault") || rest.contains("Sentinel"), section + ": " + all);
        }
        assertEquals(List.of(words), names(index(Section.TALES, null)));
        assertNull(page(Section.TALES, rumor.toString()).tale().about(), "its page does not say that there is a place it means");
        assertEquals(3, index(Section.PLACES, null).total());
        for (String asked : List.of("vault", "sentinel", "gold")) {
            assertEquals(0, index(Section.PLACES, asked).total(), asked);
        }
        assertTrue(find(Section.PLACES, "vault").isEmpty());
        assertTrue(find(Section.PLACES, "no-such-place").isEmpty(), "and a secret place is as absent as one that does not exist");
        assertFalse(JSON.writeValueAsString(page(Section.PLACES, "grove")).contains("vault"));

        claim("EXISTS", null, "COMMON");
        assertEquals(List.of("grove here", "mill reachable", "vault reachable", "trailhead visited").stream().sorted().toList(),
                states(index(Section.PLACES, null)).stream().sorted().toList());
        var vault = page(Section.PLACES, "vault");
        assertNull(vault.entry().name(), "the name of a secret place is secret text, as everywhere on the page");
        assertNull(vault.text());
        execute(new TypedCommand.Move("vault"));
        assertEquals("vault here", states(index(Section.PLACES, null)).getFirst());
    }

    /** Somebody who was told about a public place without a known way to it can read that there is one. */
    @Test
    void aPlaceHeardOfIsInTheBook() {
        execute(new TypedCommand.Wait(60));
        assertTrue(find(Section.PLACES, "tower").isEmpty());
        UUID told = about("location:tower", "STATEMENT", "The tower lost its roof.", "HOLDERS");
        assertTrue(find(Section.PLACES, "tower").isEmpty(), "somebody else's knowledge is not the character's");
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "informant_actor_id, learned_revision, learned_world_time, learned_event_sequence) values (?, ?, ?, ?, "
                + "'RUMORED', 'TOLD', ?, ?, 60, ?)", UUID.randomUUID(), campaign, player, told, CreatedNpcs.id(jdbc, campaign, "warden"),
                revision, newest());
        var tower = page(Section.PLACES, "tower");
        assertEquals("heard", tower.entry().state());
        assertEquals("Broken Tower", tower.entry().name().text());
        assertEquals(List.of(), tower.place().ways());
    }

    /** Words are found whatever their case and accents, all of them, in the name or the description. */
    @Test
    void aSearchFindsWords() {
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("Old Mill"), names(index(Section.PLACES, "  MILL ")));
        assertEquals(List.of("Old Mill"), names(index(Section.PLACES, "cafe wheel")));
        assertEquals(List.of(), names(index(Section.PLACES, "cafe waystone")), "one entry must hold every word");
        assertEquals(3, index(Section.PLACES, "   ").total(), "a blank search lists everything");
        assertThrows(IllegalArgumentException.class, () -> index(Section.PLACES, "x".repeat(Book.MAX_QUERY + 1)));
    }

    /** What the character holds and what they gave away, with everything that happened to it. */
    @Test
    void thingsAreKeptAfterTheyAreGone() {
        assertEquals(List.of("cloak carried", "shield carried", "sword carried", "kit carried"), states(index(Section.THINGS, null)));
        execute(new TypedCommand.TransferItem(item("kit"), CreatedNpcs.id(jdbc, campaign, "warden"), 1));
        execute(new TypedCommand.UnequipItem(item("shield")));
        assertEquals(List.of("cloak carried", "shield carried", "sword carried", "kit past"), states(index(Section.THINGS, null)));
        var kit = page(Section.THINGS, "kit");
        assertEquals("Trail Kit", kit.entry().name().text());
        assertEquals("A pouch of tools.", kit.text().text());
        assertEquals(0, kit.thing().held());
        assertEquals("A green pouch.", kit.thing().appearance().text());
        assertEquals("Ordinary", kit.thing().rarityName().text());
        assertEquals(List.of("Player gives 1 × Trail Kit to Warden."), statements(kit));
        var shield = page(Section.THINGS, "shield");
        assertEquals(1, shield.thing().held());
        assertEquals(List.of("ITEM_UNEQUIPPED"), shield.events().stream().map(Book.Event::type).toList());
        assertTrue(find(Section.THINGS, "relic").isEmpty(), "a thing the pack has and the character never saw has no page");
    }

    /** A quest has a page when the panels list it: a secret one only once it has ended, and then without its secret text. */
    @Test
    void questsFollowTheRuleOfThePanels() {
        assertEquals(List.of("survey available", "supply available"), states(index(Section.QUESTS, null)));
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("gate available", "supply available", "survey completed"), states(index(Section.QUESTS, null)));
        assertEquals(0, index(Section.QUESTS, "shadow").total());
        assertEquals(0, index(Section.QUESTS, "purse").total());
        assertTrue(find(Section.QUESTS, "shadow").isEmpty());
        var survey = page(Section.QUESTS, "survey");
        assertEquals("Visit the grove.", survey.text().text());
        assertEquals("surveyed", survey.quest().outcome().id());
        assertEquals(List.of("QUEST_COMPLETED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_ACCEPTED"),
                survey.events().stream().map(Book.Event::type).toList(), "the newest first, and only this quest");
        assertEquals("Player accepts the quest Find the Waystone.", survey.events().getLast().statement());
        // Fifteen coins and a move make the secret quest's objective hold, which ends it.
        jdbc.update("update item_instance set quantity = 15, row_version = row_version + 1 where campaign_id = ? and "
                + "definition_id = 'coin'", campaign);
        execute(new TypedCommand.Move("trailhead"));
        var shadow = page(Section.QUESTS, "shadow");
        assertNull(shadow.entry().name());
        assertFalse(JSON.writeValueAsString(shadow).contains("Hidden Purse"));
        assertEquals(1, index(Section.QUESTS, "shadow").total(), "what the page shows of it can be searched for");
        assertEquals(0, index(Section.QUESTS, "purse").total());
    }

    /**
     * A faction is in the book once a quest has changed how it sees the character, in words only: neither the standing nor a clock of the
     * pack is a number the player can read (ADR 0089).
     */
    @Test
    void factionsAreToldInWords() throws Exception {
        assertEquals(0, index(Section.FACTIONS, null).total());
        play(QuestPack.withReputation());
        assertEquals(0, index(Section.FACTIONS, null).total(), "a faction the character has had nothing to do with is not listed");
        assertTrue(find(Section.FACTIONS, "wardens").isEmpty());
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("wardens friendly"), states(index(Section.FACTIONS, null)));
        var wardens = page(Section.FACTIONS, "wardens");
        assertEquals("Wardens", wardens.entry().name().text());
        assertEquals("Keepers of the trail.", wardens.text().text());
        assertEquals(List.of("survey better"), wardens.faction().changes().stream().map(change -> change.quest().ref() + " "
                + change.effect()).toList());
        assertFalse(JSON.writeValueAsString(wardens.faction()).contains("15"), "the page has no number of the standing");
        assertEquals(List.of("hostile", "wary", "neutral", "neutral", "friendly", "friendly", "trusted"), java.util.stream.IntStream.of(-50,
                -49, -9, 9, 10, 49, 50).mapToObj(Book::standing).toList());
    }

    /** What the character knows of a place stands on its page, and leads back to it. */
    @Test
    void aStatementLeadsToWhatItIsAbout() {
        // A claim has an event as its source, and a new campaign has none yet.
        execute(new TypedCommand.Wait(60));
        UUID told = about("location:grove", "STATEMENT", "The waystone hums at night.", "COMMON");
        var tale = page(Section.TALES, told.toString());
        assertEquals("common", tale.entry().state());
        assertNull(tale.entry().clock());
        assertNull(tale.tale().acquisition());
        assertEquals("places", tale.tale().about().section());
        assertEquals("grove", tale.tale().about().ref());
        assertEquals(List.of(told.toString()), page(Section.PLACES, "grove").place().tales().stream().map(Book.Entry::ref).toList());
        assertEquals(List.of("The waystone hums at night."), names(index(Section.TALES, "waystone")));
    }

    /** Whoever was fought has a page with the fight, and with what an assessment made known; an ally has none. */
    @Test
    void adversariesRememberTheFights() throws Exception {
        assertEquals(0, index(Section.ADVERSARIES, null).total());
        play(EncounterPack.tactics());
        assertEquals(0, index(Section.ADVERSARIES, null).total(), "a fight that is only offered is not a meeting");
        execute(new TypedCommand.Engage("close-brawl", null));
        execute(new TypedCommand.RollInitiative());
        execute(new TypedCommand.Assess("dummy"));
        assertEquals(List.of("close-brawl/dummy fighting", "close-brawl/wall fighting"), states(index(Section.ADVERSARIES, null)));
        for (int turn = 0; turn < 10 && jdbc.queryForObject("select count(*) from encounter where campaign_id = ? and phase = "
                + "'AWAITING_ACTION'", Integer.class, campaign) > 0; turn++) {
            execute(new TypedCommand.EndActivation());
        }
        execute(new TypedCommand.SettleEncounter(jdbc.queryForObject("select id from encounter where campaign_id = ?", UUID.class,
                campaign)));
        assertEquals(List.of("close-brawl/dummy standing", "close-brawl/wall standing"), states(index(Section.ADVERSARIES, null)));
        assertEquals(List.of("Dummy", "Wall"), names(index(Section.ADVERSARIES, "brawl")), "the name of the fight finds them too");
        var dummy = page(Section.ADVERSARIES, "close-brawl/dummy");
        assertEquals(1, dummy.meetings().size());
        var meeting = dummy.meetings().getFirst();
        assertEquals("Close Brawl", meeting.fight().name().text());
        assertEquals("trailhead", meeting.place().ref());
        assertEquals("OBJECTIVE", meeting.outcome());
        assertEquals("standing", meeting.fate());
        assertEquals(new Book.Insight(999, 0, 0, 0), meeting.known());
        assertNull(page(Section.ADVERSARIES, "close-brawl/wall").meetings().getFirst().known(), "nobody has assessed the wall");
        assertTrue(find(Section.ADVERSARIES, "close-brawl/porter").isEmpty());
        // The meeting leads to its turn in the chronicle, which tells it with names.
        var turn = page(Section.CHRONICLE, Long.toString(meeting.sequence()));
        assertEquals("Combat Close Brawl begins: Player stands in zone Ring.", turn.events().getFirst().statement());
        assertTrue(index(Section.CHRONICLE, "settled").events().getFirst().statement().contains("(outcome objective reached)"));
    }

    /** The chronicle finds words of its sentences and places, and a turn holds what one command brought about and the story of it. */
    @Test
    void theChronicleTellsTurnByTurn() {
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(60));
        var found = index(Section.CHRONICLE, "waystone completed");
        assertEquals(List.of("QUEST_COMPLETED"), found.events().stream().map(Book.Event::type).toList());
        assertNull(found.total());
        assertTrue(index(Section.CHRONICLE, "grove 60").events().getFirst().statement().startsWith("Waiting"),
                "the place where it happened is searched too");
        publish(jdbc.queryForObject("select operation_id from campaign_event where campaign_id = ? and event_type = 'ACTOR_MOVED'",
                UUID.class, campaign));
        var turn = page(Section.CHRONICLE, Long.toString(found.events().getFirst().sequence()));
        assertEquals("ACTOR_MOVED", turn.events().getFirst().type(), "the oldest first, as it is read");
        assertTrue(turn.events().stream().anyMatch(event -> event.type().equals("QUEST_COMPLETED")));
        assertTrue(turn.turn().complete());
        assertEquals("grove", turn.turn().place().ref());
        assertEquals(List.of(new Book.Passage(null, "The flowers turn toward you.", "en"),
                new Book.Passage("Warden", "Mind the stone.", "en")), turn.turn().passages());
        var earlier = page(Section.CHRONICLE, turn.turn().previous().toString());
        assertEquals(List.of("Player accepts the quest Find the Waystone."), statements(earlier));
        assertEquals("trailhead", earlier.turn().place().ref());
        assertNull(earlier.turn().previous());
        assertEquals(List.of("Waiting: 60 seconds pass."), statements(page(Section.CHRONICLE, turn.turn().next().toString())));
        assertTrue(find(Section.CHRONICLE, "999999").isEmpty());
        assertTrue(find(Section.CHRONICLE, "grove").isEmpty());
        for (long hidden : jdbc.queryForList("select sequence from campaign_event where campaign_id = ? and visibility = 'INTERNAL'",
                Long.class, campaign)) {
            assertTrue(find(Section.CHRONICLE, Long.toString(hidden)).isEmpty(), "an internal event leads nowhere");
        }
    }

    /** Parts follow each other without a gap or a repetition, in an index as in the past. */
    @Test
    void partsFollowEachOther() {
        var all = states(index(Section.THINGS, null));
        var parted = new ArrayList<String>();
        Long cursor = null;
        do {
            var part = book.index(owner, adventure, campaign, Section.THINGS, null, cursor, 3);
            assertEquals(all.size(), part.total());
            parted.addAll(states(part));
            cursor = part.next();
        } while (cursor != null);
        assertEquals(all, parted);
        assertEquals(List.of(), book.index(owner, adventure, campaign, Section.THINGS, null, 1000L, 3).entries());

        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(60));
        var whole = sequences(index(Section.CHRONICLE, null).events());
        assertEquals(whole, walk(null, 2));
        var here = sequences(page(Section.PLACES, "grove").events());
        var pieces = new ArrayList<Long>();
        do {
            var part = book.page(owner, adventure, campaign, Section.PLACES, "grove", cursor, 2).orElseThrow();
            pieces.addAll(sequences(part.events()));
            cursor = part.nextBefore();
        } while (cursor != null);
        assertEquals(here, pieces);
    }

    /**
     * Exit criterion of the book: a long past costs a part of it at a time. Five thousand events, the past of a campaign of far more than
     * 500 turns, are examined at most a thousand at a time, so a search that finds only the first one takes several short parts, each of
     * which says where to go on.
     */
    @Test
    void aLongPastIsReadInBoundedParts() {
        execute(new TypedCommand.Wait(7));
        var operation = jdbc.queryForObject("select operation_id from campaign_event where campaign_id = ? and event_type = 'TIME_PASSED'",
                UUID.class, campaign);
        long last = newest();
        jdbc.update("insert into campaign_event (id, campaign_id, sequence, operation_id, correlation_id, event_type, event_version, "
                + "state_revision, world_time_seconds, ruleset_hash, visibility, payload_schema_version, payload, created_at) select "
                + "gen_random_uuid(), ?, ? + n, ?, gen_random_uuid(), 'TIME_PASSED', 1, ?, 7, ?, 'PUBLIC', 1, '{\"seconds\":60}'::jsonb, "
                + "now() from generate_series(1, 5000) n", campaign, last, operation, revision, "b".repeat(64));
        assertTimeout(Duration.ofSeconds(20), () -> {
            var parts = new ArrayList<Integer>();
            Long cursor = null;
            Long before = null;
            do {
                var part = book.index(owner, adventure, campaign, Section.CHRONICLE, "Waiting: 7 seconds", cursor, 10);
                parts.add(part.events().size());
                cursor = part.next();
                if (cursor != null) {
                    assertEquals(Chronicle.MAX_SCAN, (before == null ? last + 5001 : before) - cursor, "one part examines no more");
                    before = cursor;
                }
            } while (cursor != null);
            assertEquals(1, parts.getLast());
            assertEquals(List.of(0, 0, 0, 0, 0, 1), parts);
            assertEquals(5001, walk(null, Book.MAX_PART).size());
            var place = page(Section.PLACES, "trailhead");
            assertEquals(Book.DEFAULT_PART, place.events().size());
            assertEquals(1, place.place().visits());
            var turn = page(Section.CHRONICLE, Long.toString(last + 1));
            assertEquals(Book.MAX_TURN, turn.events().size());
            assertFalse(turn.turn().complete(), "a turn that is too long says so");
        });
    }

    /** A reader sees only their own campaign, reading writes nothing, and wrong bounds are refused. */
    @Test
    void readingIsScopedAndChangesNothing() {
        execute(new TypedCommand.Move("grove"));
        var before = tables();
        for (Section section : Section.values()) {
            index(section, null);
        }
        page(Section.PLACES, "grove");
        page(Section.THINGS, "sword");
        page(Section.QUESTS, "supply");
        page(Section.CHRONICLE, Long.toString(index(Section.CHRONICLE, null).events().getFirst().sequence()));
        assertEquals(before, tables(), "reading the book wrote a row");
        assertThrows(PlayPanels.ScopeUnavailable.class,
                () -> book.index(UUID.randomUUID(), adventure, campaign, Section.PLACES, null, null, 10));
        assertThrows(PlayPanels.ScopeUnavailable.class,
                () -> book.page(owner, UUID.randomUUID(), campaign, Section.PLACES, "grove", null, 10));
        for (int limit : new int[] {0, Book.MAX_PART + 1}) {
            assertThrows(IllegalArgumentException.class, () -> book.index(owner, adventure, campaign, Section.PLACES, null, null, limit));
        }
        assertThrows(IllegalArgumentException.class, () -> book.index(owner, adventure, campaign, Section.PLACES, null, 0L, 10));
        assertThrows(IllegalArgumentException.class,
                () -> book.page(owner, adventure, campaign, Section.PLACES, "grove", -1L, 10));
    }

    /** A campaign without a player's character has a chronicle and otherwise an empty book. */
    @Test
    void aCampaignWithoutACharacterHasAnEmptyBook() {
        UUID legacy = UUID.randomUUID();
        jdbc.update("insert into campaign (id, adventure_id, content_revision_id, title, seed_identity, mode, created_at, "
                + "updated_at) select ?, adventure_id, content_revision_id, 'Legacy save', 'legacy-seed', 'EXPLORATION', now(), now() "
                + "from campaign where id = ?", legacy, campaign);
        campaign = legacy;
        for (Section section : List.of(Section.PLACES, Section.PEOPLE, Section.THINGS, Section.RECIPES, Section.QUESTS, Section.TALES,
                Section.FACTIONS, Section.ADVERSARIES, Section.ENDINGS)) {
            assertEquals(0, index(section, null).total(), section.wire());
        }
        assertEquals(List.of(), index(Section.CHRONICLE, null).events());
        assertTrue(find(Section.PLACES, "trailhead").isEmpty());
    }

    /** The routes answer with fixed codes; an unknown page says the same whatever it was asked for. */
    @Test
    void theRoutesAnswerWithFixedCodes() {
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, owner);
        String id = campaign.toString();
        String scope = adventure.toString();
        assertEquals(200, controller.index(request, id, "places", scope, null, null, "25").getStatusCode().value());
        var trailhead = controller.page(request, id, "places", scope, "trailhead", null, "25");
        assertEquals(200, trailhead.getStatusCode().value());
        assertEquals("places", ((Book.Page) trailhead.getBody()).section());
        for (String ref : List.of("vault", "no-such-place", "'; drop table campaign")) {
            var unknown = controller.page(request, id, "places", scope, ref, null, "25");
            assertEquals(404, unknown.getStatusCode().value());
            assertEquals(Map.of("code", "BOOK_PAGE_UNAVAILABLE"), unknown.getBody());
        }
        var foreign = controller.index(request, id, "places", UUID.randomUUID().toString(), null, null, "25");
        assertEquals(404, foreign.getStatusCode().value());
        assertEquals(Map.of("code", "CAMPAIGN_SCOPE_UNAVAILABLE"), foreign.getBody());
        for (var refused : List.of(controller.index(request, id, "people-of-the-north", scope, null, null, "25"),
                controller.index(request, "not-a-uuid", "places", scope, null, null, "25"),
                controller.index(request, id, "places", null, null, null, "25"),
                controller.index(request, id, "places", scope, null, "07", "25"),
                controller.index(request, id, "places", scope, null, "x", "25"),
                controller.index(request, id, "places", scope, null, null, "101"),
                controller.index(request, id, "places", scope, "x".repeat(101), null, "25"),
                controller.page(request, id, "places", scope, null, null, "25"),
                controller.page(request, id, "places", scope, " ", null, "25"),
                controller.page(request, id, "places", scope, "x".repeat(601), null, "25"))) {
            assertEquals(400, refused.getStatusCode().value());
            assertEquals(Map.of("code", "CAMPAIGN_READ_INPUT_INVALID"), refused.getBody());
        }
        assertEquals(403, controller.index(new MockHttpServletRequest(), id, "places", scope, null, null, "25").getStatusCode().value());

        // The turning points are read with the same admission and the same limits (P22.13-A).
        var turning = controller.turningPoints(request, id, scope, null, null, "25");
        assertEquals(200, turning.getStatusCode().value());
        assertEquals("chronicle", ((Book.Index) turning.getBody()).section());
        assertEquals(404, controller.turningPoints(request, id, UUID.randomUUID().toString(), null, null, "25").getStatusCode().value());
        for (var refused : List.of(controller.turningPoints(request, "not-a-uuid", scope, null, null, "25"),
                controller.turningPoints(request, id, null, null, null, "25"),
                controller.turningPoints(request, id, scope, null, "0", "25"),
                controller.turningPoints(request, id, scope, null, null, "101"),
                controller.turningPoints(request, id, scope, "x".repeat(101), null, "25"))) {
            assertEquals(400, refused.getStatusCode().value());
        }
        assertEquals(403, controller.turningPoints(new MockHttpServletRequest(), id, scope, null, null, "25").getStatusCode().value());
    }

    // --- helpers -------------------------------------------------------------------------------------------

    /** Register a pack and begin a campaign on it. */
    private void play(Map<String, byte[]> files) throws Exception {
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content, "Campaign",
                SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    private void execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
    }

    private Book.Index index(Section section, String query) {
        return book.index(owner, adventure, campaign, section, query, null, Book.MAX_PART);
    }

    private java.util.Optional<Book.Page> find(Section section, String ref) {
        return book.page(owner, adventure, campaign, section, ref, null, Book.DEFAULT_PART);
    }

    private Book.Page page(Section section, String ref) {
        return find(section, ref).orElseThrow(() -> new AssertionError(section + " " + ref));
    }

    /** Every sequence of the chronicle, read in parts. */
    private List<Long> walk(String query, int limit) {
        var found = new ArrayList<Long>();
        Long cursor = null;
        do {
            var part = book.index(owner, adventure, campaign, Section.CHRONICLE, query, cursor, limit);
            found.addAll(sequences(part.events()));
            cursor = part.next();
        } while (cursor != null);
        return found;
    }

    private static List<String> states(Book.Index index) {
        return index.entries().stream().map(entry -> entry.ref() + " " + entry.state()).toList();
    }

    private static List<String> names(Book.Index index) {
        return index.entries().stream().map(entry -> entry.name().text()).toList();
    }

    private static List<String> ways(Book.Page page) {
        return page.place().ways().stream().map(way -> way.place().ref() + " " + way.seconds()).toList();
    }

    private static List<String> statements(Book.Page page) {
        return page.events().stream().map(Book.Event::statement).toList();
    }

    private static List<Long> sequences(List<Book.Event> events) {
        return events.stream().map(Book.Event::sequence).toList();
    }

    private UUID item(String definition) {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ? and definition_id = ?", UUID.class,
                campaign, player, definition);
    }

    private long newest() {
        return jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ?", Long.class, campaign);
    }

    private void claim(String predicate, String statement, String disclosure) {
        about("location:vault", predicate, statement, disclosure);
    }

    /** Register a claim beside the newest event. */
    private UUID about(String subject, String predicate, String statement, String disclosure) {
        UUID id = UUID.randomUUID();
        long sequence = newest();
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, disclosure, truth, "
                + "established_revision, established_world_time, established_event_sequence, truth_revision, truth_event_sequence) "
                + "values (?, ?, ?, ?, ?, ?, ?, 'TRUE', ?, 60, ?, ?, ?)", id, campaign, subject, predicate, statement,
                statement == null ? null : "en", disclosure, revision, sequence, revision, sequence);
        return id;
    }

    /** Store a published story for one committed command, as the delivering job does. */
    private void publish(UUID operation) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("update presentation_job set status = 'RUNNING', attempt_count = 1, fence = 1, lease_holder = gen_random_uuid(), "
                    + "lease_expires_at = clock_timestamp() + interval '1 hour', row_version = row_version + 1 where operation_id = ?",
                    operation);
            assertEquals(1, jdbc.update("insert into narration_publication (campaign_id, operation_id, adventure_id, job_id, "
                    + "committed_revision, campaign_generation, passage_locale, locale_revision, glossary_revision, contract_version, "
                    + "template_hash, repaired, passages, suggestions, published_at) select campaign_id, operation_id, adventure_id, id, "
                    + "committed_revision, campaign_generation, 'en', 0, 0, 1, ?, false, ?::jsonb, '[]'::jsonb, now() from "
                    + "presentation_job where operation_id = ?", "c".repeat(64), JSON.writeValueAsString(List.of(
                            passage(null, "The flowers turn toward you."), passage("Warden", "Mind the stone."))), operation));
        });
    }

    private static Map<String, Object> passage(String speaker, String text) {
        var passage = new LinkedHashMap<String, Object>();
        passage.put("kind", speaker == null ? "NARRATION" : "DIALOGUE");
        passage.put("speakerActorId", null);
        passage.put("speakerName", speaker);
        passage.put("text", text);
        passage.put("references", List.of());
        return passage;
    }

    private Map<String, List<String>> tables() {
        var snapshot = new LinkedHashMap<String, List<String>>();
        for (String table : TABLES) {
            snapshot.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return snapshot;
    }
}
