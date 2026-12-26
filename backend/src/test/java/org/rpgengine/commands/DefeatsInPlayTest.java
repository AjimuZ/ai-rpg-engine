package org.rpgengine.commands;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.commands.EncounterOffers.Debt;
import org.rpgengine.commands.EncounterOffers.Risk;
import org.rpgengine.commands.EncounterOffers.Stakes;
import org.rpgengine.commands.ExplorationOptions.Words;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.BookMarks;
import org.rpgengine.panels.CombatPanels;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.rules.WorldClock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a lost fight goes on the way the player was shown before it, once, and that nothing makes fights more
 * frequent afterwards (P22.12-D, ADR 0102). Two fights stand at the trailhead and are lost alike: on the {@code road} the bandit accepts a
 * surrender, and the bite of the {@code ambush} always hits. The ranger carries the player out when they travel together. Otherwise the
 * player is robbed once the grove is known, and chased up the ridge before that. A third fight, the {@code toll} in the grove, leaves the
 * player owing the porter coins, who stands at the trailhead (P22.12-D2, ADR 0103).
 */
@SpringBootTest
class DefeatsInPlayTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CHASED = "They keep some coins and chase you up the ridge.";
    private static final String CHASED_AFTER = "You stop running where the path ends.";
    private static final String ROBBED = "They empty your pockets.";
    private static final String ROBBED_AFTER = "Nobody looks back at you.";
    private static final String CARRIED = "The ranger brings you out.";
    private static final String CARRIED_AFTER = "You wake up between pale flowers.";
    private static final String SPARED = "They want coins for the porter.";
    private static final String SPARED_AFTER = "You give your word, because they ask for it.";
    private static final String LEFT = "They leave you there.";
    private static final String TERMS = "Hand over 20 × Coin.";
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private Book book;
    @Autowired private BookMarks marks;
    @Autowired private CombatPanels combat;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    DefeatsInPlayTest() { }

    /** Write the fights, give the player coins and a badge, let the ranger travel along, and let two people judge a defeat. */
    @Override
    @SuppressWarnings("unchecked")
    void adjust(Map<String, byte[]> files) {
        var rules = definitions(files, "rules.json");
        rules.add(Map.of("id", "rules.equipment", "kind", "rule", "data", Map.of("ruleType", "equipment", "hands", 2, "slots",
                List.of(Map.of("id", "trinket", "name", "Trinket")))));
        rules.add(Map.of("id", "rules.combat", "kind", "rule", "data", Map.of("ruleType", "combat", "roles", Map.of("force", "awareness",
                "finesse", "awareness", "insight", "awareness", "resolve", "awareness"), "health", "vigor")));
        put(files, "rules.json", rules);
        var items = definitions(files, "items.json");
        items.add(item("coin", "Coin", Map.of("maxStack", 99)));
        items.add(item("badge", "Badge", Map.of("slot", "trinket")));
        put(files, "items.json", items);
        var creation = definitions(files, "creation.json");
        ((Map<String, Object>) creation.getFirst().get("data")).put("startingItems", List.of(Map.of("item", "kit", "quantity", 1),
                Map.of("item", "coin", "quantity", 30), Map.of("item", "badge", "quantity", 1)));
        put(files, "creation.json", creation);

        var people = definitions(files, "npcs.json");
        people.add(Map.of("id", "ranger", "kind", "npc", "data", Map.of("name", "Ranger", "role", "Scout", "location", "trailhead",
                "relationship", Map.of("dimensions", trust(), "causes", List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta",
                        4)), "companion", Map.of("dimension", "trust", "atLeast", 3)))));
        for (var person : people) {
            if (List.of("warden", "hermit").contains(person.get("id"))) {
                var data = new LinkedHashMap<>((Map<String, Object>) person.get("data"));
                data.put("relationship", Map.of("dimensions", trust(), "causes", List.of(Map.of("on", "deed", "deed", "beaten",
                        "dimension", "trust", "delta", 2))));
                person.put("data", data);
            }
        }
        people.add(Map.of("id", "porter", "kind", "npc", "data", Map.of("name", "Porter", "role", "Carries bags", "location", "trailhead",
                "relationship", Map.of("dimensions", trust(), "causes", List.of(Map.of("on", "promise-kept", "dimension", "trust", "delta",
                        1))),
                "facts", List.of(Map.of("id", "fell", "text", "The porter did not get away.", "visibility", "secret")), "life",
                Map.of("changes", List.of(Map.of("id", "falls", "to", "dead", "when", Map.of("encounterEnded", Map.of("encounter", "ambush",
                        "verdicts", List.of("defeat"))), "fact", "fell"))))));
        put(files, "npcs.json", people);

        var ways = List.<Map<String, Object>>of(
                Map.of("id", "carried", "by", "ranger", "stakes", CARRIED, "outcome", CARRIED_AFTER, "to", "grove", "minutes", 90,
                        "health", 3),
                Map.of("id", "robbed", "when", Map.of("visited", "grove"), "stakes", ROBBED, "outcome", ROBBED_AFTER, "takes",
                        List.of(Map.of("item", "coin", "quantity", 40), Map.of("item", "badge"))),
                Map.of("id", "chased", "stakes", CHASED, "outcome", CHASED_AFTER, "to", "ridge", "minutes", 30, "takes",
                        List.of(Map.of("item", "coin", "quantity", 5))));
        var bandit = Map.<String, Object>of("id", "bandit", "name", "Bandit", "side", "hostile", "zone", "road", "brace",
                Map.of("mode", "off"), "stats", Map.of("health", 999, "guard", 0, "resistance", 9));
        var toll = new LinkedHashMap<>(fight("toll", bandit, List.of(
                Map.of("id", "spared", "stakes", SPARED, "outcome", SPARED_AFTER, "owes", Map.of("to", "porter", "item", "coin",
                        "quantity", 20, "days", 2)),
                Map.of("id", "left", "stakes", LEFT, "outcome", "You get up alone."))));
        var there = new LinkedHashMap<>((Map<String, Object>) toll.get("data"));
        there.put("location", "grove");
        toll.put("data", there);
        put(files, "encounters.json", List.of(toll,
                fight("road", bandit, ways),
                fight("ambush", Map.of("id", "adder", "name", "Adder", "side", "hostile", "zone", "road", "brace", Map.of("mode", "off"),
                        "stats", Map.of("health", 999, "guard", 0, "resistance", 0, "force", 6, "finesse", 6, "insight", 6),
                        "attacks", List.of(Map.of("id", "fang", "attribute", "force", "skill", 6, "strongHit", false, "damage",
                                Map.of("count", 1, "sides", 2, "attribute", "none", "flat", 3)))), ways)));
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        var listed = new java.util.ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "encounters.json", "category", "encounters"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    private static List<Map<String, Object>> trust() {
        return List.of(Map.of("id", "trust", "min", 0, "max", 10));
    }

    private static Map<String, Object> item(String id, String name, Map<String, Object> more) {
        var data = new LinkedHashMap<String, Object>(more);
        data.putAll(Map.of("name", name, "description", "Small and shiny.", "itemType", "treasure", "rarity", "ordinary", "appearance",
                Map.of("id", id + ".brass", "summary", "Made of brass.")));
        return Map.of("id", id, "kind", "item", "data", data);
    }

    private static Map<String, Object> fight(String id, Map<String, Object> hostile, List<Map<String, Object>> ways) {
        return Map.of("id", id, "kind", "encounter", "data", Map.of("name", "The " + id, "location", "trailhead", "zones",
                List.of(Map.of("id", "road", "name", "Road")), "playerZone", "road", "participants", List.of(hostile),
                "objectives", List.of(Map.of("id", "last", "kind", "survive", "rounds", 5)), "actions", List.of(
                        Map.of("id", "give-up", "name", "Give up", "kind", "social", "intent", "negotiate", "terms",
                                Map.of("id", "mercy", "name", "Mercy", "kind", "playerSurrenders")),
                        Map.of("id", "demand", "name", "Demand surrender", "kind", "social", "intent", "negotiate", "terms",
                                Map.of("id", "yield", "name", "Yield", "kind", "recipientSurrenders"))),
                "deeds", List.of(Map.of("deed", "beaten", "verdicts", List.of("defeat"))), "defeats", ways));
    }

    /**
     * What is read before the fight is what happens after it: the words, the place, the time and what is taken. What comes of it is not
     * told before, and everything is told once in the order in which it happens.
     */
    @Test
    void whatIsShownIsWhatHappens() {
        assertEquals(new Stakes(words(CHASED), words("Place ridge"), 1_800, List.of(new Risk(words("Coin"), 5))), stakes("road"));
        assertEquals(stakes("road"), stakes("ambush"));
        String shown = JSON.writeValueAsString(offers());
        for (String secret : List.of(CHASED_AFTER, ROBBED_AFTER, CARRIED_AFTER, ROBBED, CARRIED)) {
            assertFalse(shown.contains(secret), secret);
        }

        long clock = clock();
        var lost = surrender("road");
        assertEquals("chased", latest("ENCOUNTER_STARTED").path("defeatId").asString());
        assertEquals("PLAYER_SURRENDER", latest("ENCOUNTER_SETTLED").path("outcome").asString());
        assertEquals(List.of("The fight is lost for Player. This is what follows: \"" + CHASED_AFTER + "\" Time passed: 30 minutes.",
                "Player loses 5 × coin.", "After the lost fight Player is somewhere else: from trailhead to ridge."),
                aftermath(lost));
        assertEquals(List.of("ridge", 25, 1, clock + latest("ENCOUNTER_SETTLED").path("seconds").asLong() + 1_800),
                List.of(place(world.player()), held("coin"), held("badge"), clock()));
        assertEquals("ridge", lost.receipt().get("destinationId"));
        assertEquals(List.of(Map.of("kind", "LOST", "definitionId", "coin", "quantity", 5L)), lost.receipt().get("items"));
        assertEquals("EXPLORATION", jdbc.queryForObject("select mode from campaign where id = ?", String.class, world.campaign()));
    }

    /**
     * What the player has done by then changes the way, and it is shown changed. Only what is there and not worn is at stake, and somebody
     * who has nothing left loses nothing more.
     */
    @Test
    void onlyWhatIsThereIsTaken() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of(new Risk(words("Coin"), 30), new Risk(words("Badge"), 1)), stakes("road").risks());
        execute(new TypedCommand.EquipItem(jdbc.queryForObject("select id from item_instance where actor_id = ? and definition_id = "
                + "'badge' order by id limit 1", UUID.class, world.player())));
        assertEquals(new Stakes(words(ROBBED), null, 0, List.of(new Risk(words("Coin"), 30))), stakes("road"));

        var lost = surrender("road");
        assertEquals(List.of("The fight is lost for Player. This is what follows: \"" + ROBBED_AFTER + "\"", "Player loses 30 × coin."),
                aftermath(lost));
        assertEquals(List.of("trailhead", 0, 1), List.of(place(world.player()), held("coin"), held("badge")));
        assertFalse(lost.receipt().containsKey("destinationId"));
        assertEquals(1, jdbc.queryForObject("select count(*) from equipment_assignment where campaign_id = ?", Integer.class,
                world.campaign()), "what is worn stays on");

        assertEquals(new Stakes(words(ROBBED), null, 0, List.of()), stakes("road"));
        assertEquals(1, aftermath(surrender("road")).size());
        assertEquals(List.of(0, 1), List.of(held("coin"), held("badge")));
    }

    /** What was worn when the fight began is not taken either when the player takes it off during the fight, because nobody was told so. */
    @Test
    void whatWasNotAtStakeIsNotTaken() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        UUID badge = jdbc.queryForObject("select id from item_instance where actor_id = ? and definition_id = 'badge'", UUID.class,
                world.player());
        execute(new TypedCommand.EquipItem(badge));
        begin("road");
        assertEquals(JSON.readTree("[{\"definitionId\":\"coin\",\"quantity\":30}]"), latest("ENCOUNTER_STARTED").path("defeatRisks"));
        execute(new TypedCommand.ReadyItem(badge, "unequip"));
        accept("give-up", "bandit");
        settle();
        assertEquals(List.of(0, 1), List.of(held("coin"), held("badge")));
        assertEquals(0, jdbc.queryForObject("select count(*) from equipment_assignment where campaign_id = ?", Integer.class,
                world.campaign()));
    }

    /**
     * Whoever travels along carries the player out, comes along and keeps it. Who stood by remembers the fight and judges it, and
     * nobody at the other place does.
     */
    @Test
    void aCompanionCarriesThePlayerOut() {
        UUID ranger = person("ranger");
        assertEquals(CHASED, stakes("ambush").text().text());
        execute(new TypedCommand.Speak(ranger, "Walk with me."));
        String walk = "update actor set location_id = ?, row_version = row_version + 1 where id = ?";
        jdbc.update(walk, "ridge", ranger);
        assertEquals(CHASED, stakes("ambush").text().text(), "a companion who is elsewhere carries nobody");
        jdbc.update(walk, "trailhead", ranger);
        assertEquals(new Stakes(words(CARRIED), words("Lantern Grove"), 5_400, List.of()), stakes("ambush"));

        begin("ambush");
        jdbc.update("update actor_resource set current_value = 1, row_version = row_version + 1 where actor_id = ? and resource_key = "
                + "'vigor'", world.player());
        execute(new TypedCommand.EndActivation());
        var lost = settle();
        assertEquals("DEFEAT", latest("ENCOUNTER_SETTLED").path("outcome").asString());
        assertEquals(List.of("The fight is lost for Player. Ranger carries Player away from there. This is what follows: \""
                + CARRIED_AFTER + "\" Time passed: 90 minutes.", "Player recovers 3 vigor (from 0 to 3).",
                "After the lost fight Player is somewhere else: from trailhead to grove."), aftermath(lost));
        assertEquals(List.of("grove", "grove", 30), List.of(place(world.player()), place(ranger), held("coin")));

        assertEquals(List.of("TARGET JOINED trailhead", "WITNESS FIGHT trailhead", "TARGET FIGHT trailhead"), memories(ranger));
        assertEquals(List.of("WITNESS TALK trailhead", "WITNESS FIGHT trailhead"), memories(world.warden()));
        assertEquals(List.of(), memories(hermit));
        assertEquals("DEAD", jdbc.queryForObject("select life_status from actor where id = ?", String.class, person("porter")));
        assertEquals(List.of("WITNESS TALK trailhead"), memories(person("porter")), "whoever dies of the fight does not remember it");
        assertEquals(List.of("ranger SPOKEN_TO", "warden DEED"), jdbc.queryForList("select a.definition_id || ' ' || r.cause from "
                + "relationship_change r join actor a on a.id = r.holder_actor_id where r.campaign_id = ? order by 1", String.class,
                world.campaign()));
    }

    /** A fight that ends in any other way takes nothing and brings the player nowhere. */
    @Test
    void anotherEndTakesNothing() {
        begin("road");
        accept("demand", "bandit");
        assertEquals(List.of(), aftermath(settle()));
        assertEquals("HOSTILE_SURRENDER", latest("ENCOUNTER_SETTLED").path("outcome").asString());
        assertEquals(List.of("trailhead", 30), List.of(place(world.player()), held("coin")));
    }

    /**
     * Losing brings no other fight: only the player begins one, and the same are offered afterwards as before, which is what the plan asks
     * so that a defeat does not lead to the next.
     */
    @Test
    void aDefeatBringsNoOtherFight() {
        var before = offers().stream().map(CombatPanels.Offer::templateId).toList();
        assertEquals(List.of("ambush", "road"), before);
        surrender("road");
        assertEquals(List.of(), offers(), "nobody follows to the ridge");
        for (int wait = 0; wait < 6; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Wait(14_400));
        assertEquals(before, offers().stream().map(CombatPanels.Offer::templateId).toList());
        assertEquals(1, jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and event_type = "
                + "'ENCOUNTER_STARTED'", Integer.class, world.campaign()));
    }

    /** A lost fight is settled also at the end of time: only what the clock still has passes. */
    @Test
    void noMoreTimePassesThanThereIs() {
        jdbc.execute("alter table campaign disable trigger campaign_world_time_step");
        try {
            jdbc.update("update campaign set world_time_seconds = ?, row_version = row_version + 1 where id = ?",
                    WorldClock.END_SECONDS - 600, world.campaign());
        } finally {
            jdbc.execute("alter table campaign enable trigger campaign_world_time_step");
        }
        surrender("road");
        assertEquals(List.of("ridge", WorldClock.END_SECONDS), List.of(place(world.player()), clock()));
        assertEquals(600, latest("ENCOUNTER_SETTLED").path("seconds").asLong() + latest("DEFEAT_SUFFERED").path("seconds").asLong());
    }

    /**
     * What the player owes after a loss is shown before the fight, is a promise like any other with its time, and ends when the units are
     * handed over in person. Asking does not end it. The person knows of it wherever they were, and nobody else does.
     */
    @Test
    void aLostFightLeavesADebtThatIsPaid() {
        UUID porter = person("porter");
        execute(new TypedCommand.Move("grove"));
        assertEquals(new Stakes(words(SPARED), null, 0, List.of(), new Debt("Porter", words("Coin"), 20, 2 * WorldClock.DAY)),
                stakes("toll"));
        assertEquals(List.of("person", "name", "quantity", "seconds"), List.copyOf(JSON.valueToTree(offers().getFirst()).path("defeat")
                .path("debt").propertyNames()));
        var lost = surrender("toll");
        long due = clock() + 2 * WorldClock.DAY;
        var by = WorldClock.read(due);
        assertEquals(List.of("The fight is lost for Player. This is what follows: \"" + SPARED_AFTER + "\"", String.format(Locale.ROOT,
                "Player now owes Porter, by %02d:%02d on day %d: \"%s\"", by.hour(), by.minute(), by.day(), TERMS)), aftermath(lost));
        assertEquals(List.of("definition:coin", due, "PARTIES"), jdbc.queryForObject("select subject_ref, due_world_time, disclosure from "
                + "actor_commitment where campaign_id = ?", (row, index) -> List.of(row.getString(1), row.getLong(2), row.getString(3)),
                world.campaign()));
        assertEquals(30, held("coin"), "owing takes nothing yet");
        assertEquals(List.of("TOLD PROMISE_MADE -"), memories(porter));
        assertEquals(List.of("WITNESS FIGHT grove"), memories(hermit));
        var shown = panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().promises();
        assertEquals(List.of("YOU_OWE Porter " + TERMS + " debt null"), shown.stream().map(promise -> promise.direction() + " "
                + promise.creditor() + " " + promise.terms() + " " + promise.keptBy() + " " + promise.questId()).toList());

        UUID debt = debt();
        refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, new TypedCommand.KeepPromise(debt));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of(new ExplorationOptions.OpenPromise(debt, porter, true, TERMS, "en", true, true)), payable());
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.ReleasePromise(debt));
        marks.opened(world.owner(), world.adventure(), world.campaign(), Book.Section.THINGS, "coin", jdbc.queryForObject(
                "select state_revision from campaign where id = ?", Long.class, world.campaign()));
        assertFalse(coins().fresh());
        var paid = execute(new TypedCommand.KeepPromise(debt));
        assertTrue(coins().fresh(), "coins changed hands");
        assertEquals("Player gives Porter what was owed: \"" + TERMS + "\"", narrated(paid).events().getLast().text());
        assertEquals(List.of(10, 20L), List.of(held("coin"), jdbc.queryForObject("select sum(quantity) from item_instance where "
                + "actor_id = ? and definition_id = 'coin'", Long.class, porter)));
        assertEquals("FULFILLED", jdbc.queryForObject("select status from actor_commitment where id = ?", String.class, debt));
        assertEquals("TARGET PROMISE_KEPT trailhead", memories(porter).getLast());
        assertEquals(1, jdbc.queryForObject("select count(*) from relationship_change where holder_actor_id = ? and cause = "
                + "'PROMISE_KEPT'", Integer.class, porter), "a paid debt counts like a kept promise");
        assertEquals(List.of("PROMISE_KEPT"), book.page(world.owner(), world.adventure(), world.campaign(), Book.Section.THINGS, "coin",
                null, 20).orElseThrow().events().stream().map(Book.Event::type).toList());
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.KeepPromise(debt));
    }

    private Book.Entry coins() {
        return book.index(world.owner(), world.adventure(), world.campaign(), Book.Section.THINGS, null, null, 100).entries().stream()
                .filter(entry -> entry.ref().equals("coin")).findFirst().orElseThrow();
    }

    /**
     * One person is never owed the same thing twice, so the next way counts while a debt is open. Somebody who holds too little cannot pay,
     * and a debt that is not paid in time is a broken promise.
     */
    @Test
    void anOpenDebtIsNotDoubledAndRunsOut() {
        execute(new TypedCommand.Move("grove"));
        surrender("toll");
        assertEquals(new Stakes(words(LEFT), null, 0, List.of()), stakes("toll"));
        assertNull(stakes("toll").debt());
        surrender("toll");
        UUID debt = debt();

        execute(new TypedCommand.Move("trailhead"));
        surrender("road");
        assertEquals(0, held("coin"));
        assertEquals(List.of(), payable());
        refused(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT, new TypedCommand.KeepPromise(debt));
        CommandExecutionService.Execution waited = null;
        while (jdbc.queryForObject("select status from actor_commitment where id = ?", String.class, debt).equals("OPEN")) {
            waited = run(world.campaign(), new TypedCommand.Wait(14_400));
        }
        assertEquals("The time is over and Player breaks this promise to Porter: \"" + TERMS + "\"",
                narrated(waited.operation()).events().getLast().text());
        execute(new TypedCommand.Move("grove"));
        assertEquals(SPARED, stakes("toll").text().text(), "there is room for a debt again");
    }

    /** Nobody is to blame for a debt to somebody who cannot take it any more, and nobody can be owed anything new either. */
    @Test
    void aDebtToTheDeadEndsWithoutBlame() {
        execute(new TypedCommand.Move("grove"));
        surrender("toll");
        UUID debt = debt();
        execute(new TypedCommand.Move("trailhead"));
        begin("ambush");
        String vigor = "update actor_resource set current_value = ?, row_version = row_version + 1 where actor_id = ? and resource_key = "
                + "'vigor'";
        jdbc.update(vigor, 1, world.player());
        execute(new TypedCommand.EndActivation());
        settle();
        assertEquals("DEAD", jdbc.queryForObject("select life_status from actor where id = ?", String.class, person("porter")));
        CommandExecutionService.Execution waited = null;
        while (jdbc.queryForObject("select status from actor_commitment where id = ?", String.class, debt).equals("OPEN")) {
            waited = run(world.campaign(), new TypedCommand.Wait(14_400));
        }
        assertEquals("RELEASED", jdbc.queryForObject("select status from actor_commitment where id = ?", String.class, debt));
        assertEquals("Nobody asks Player any more for what was owed to Porter, and the debt ends without blame: \"" + TERMS + "\"",
                narrated(waited.operation()).events().getLast().text());
        jdbc.update(vigor, 3, world.player());
        execute(new TypedCommand.Move("grove"));
        assertEquals(new Stakes(words(LEFT), null, 0, List.of()), stakes("toll"));
    }

    /** A copy of the playthrough owes the same to the copy of the person. */
    @Test
    void aCopyOwesTheSame() {
        execute(new TypedCommand.Move("grove"));
        surrender("toll");
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID debtor = jdbc.queryForObject("select debtor_actor_id from actor_commitment where campaign_id = ?", UUID.class, copy);
        var open = Promises.open(jdbc, copy, debtor);
        assertEquals(List.of(new Promises.Debt("coin", 20, true)), open.stream().map(Promises.Open::debt).toList());
        assertEquals("porter", jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class, copy,
                open.getFirst().creditor()));
    }

    /** A copy made in the middle of the fight ends it on the same way. */
    @Test
    void aCopyGoesOnTheSameWay() {
        begin("road");
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        run(copy, new TypedCommand.AnswerOffer(offer(run(copy, new TypedCommand.Interact("give-up", "bandit"))), "accept"));
        run(copy, new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, copy).orElseThrow().id()));
        assertEquals(List.of("ridge trailhead"), jdbc.queryForList("select b.location_id || ' ' || a.location_id from actor a join actor b "
                + "on b.definition_id is not distinct from a.definition_id and b.kind = a.kind where a.id = ? and b.campaign_id = ?",
                String.class, world.player(), copy));
        assertEquals(1, jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and event_type = "
                + "'DEFEAT_SUFFERED' and payload ->> 'defeatId' = 'chased'", Integer.class, copy));
    }

    private static Words words(String text) {
        return new Words(text, "en");
    }

    private List<CombatPanels.Offer> offers() {
        return combat.read(world.owner(), world.adventure(), world.campaign()).offers();
    }

    /** The debt that is open. */
    private UUID debt() {
        return jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = 'OPEN'", UUID.class,
                world.campaign());
    }

    /** What the player can end here, read as the page reads it. */
    private List<ExplorationOptions.OpenPromise> payable() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options()
                .promises();
    }

    /** The command must be refused before anything is written. */
    private void refused(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        long before = revision();
        assertEquals(kind, assertThrows(OperationAdmissionFailure.class, () -> service.execute(world.owner(), world.adventure(),
                world.campaign(), new OperationAdmissionService.Command(UUID.randomUUID().toString(), before, command.type(),
                        command.payload()))).kind());
        assertEquals(before, revision());
    }

    /** What losing this fight would bring now, as the page reads it. */
    private Stakes stakes(String fight) {
        return offers().stream().filter(offer -> offer.templateId().equals(fight)).findFirst().orElseThrow().defeat();
    }

    private void begin(String fight) {
        execute(new TypedCommand.Engage(fight, null));
        execute(new TypedCommand.RollInitiative());
        assertTrue(EncounterWriter.state(jdbc, world.campaign()).orElseThrow().playerDecision());
    }

    /** Begin a fight, give up and settle it. */
    private CommandExecutionService.Execution surrender(String fight) {
        begin(fight);
        accept("give-up", "bandit");
        return settle();
    }

    private void accept(String action, String target) {
        execute(new TypedCommand.AnswerOffer(offer(run(world.campaign(), new TypedCommand.Interact(action, target))), "accept"));
    }

    private CommandExecutionService.Execution settle() {
        return run(world.campaign(), new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, world.campaign()).orElseThrow().id()));
    }

    /** The identity of the terms on the table. */
    private static String offer(CommandExecutionService.Execution execution) {
        var options = (Map<?, ?>) ((Map<?, ?>) execution.receipt().get("combat")).get("options");
        return (String) ((Map<?, ?>) options.get("offer")).get("offerId");
    }

    /** Execute one intention in a playthrough at its current revision; it must commit. */
    private CommandExecutionService.Execution run(UUID campaign, TypedCommand command) {
        long at = jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
        var execution = service.execute(world.owner(), world.adventure(), campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), at, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        return execution;
    }

    /** What the narrator is told after the verdict of the fight. */
    private List<String> aftermath(CommandExecutionService.Execution settled) {
        var told = narrated(settled.operation()).events().stream().map(PublicFact::text).toList();
        return told.subList(1, told.size());
    }

    private JsonNode latest(String type) {
        return JSON.readTree(jdbc.queryForObject("select payload::text from campaign_event where campaign_id = ? and event_type = ? "
                + "order by sequence desc limit 1", String.class, world.campaign(), type));
    }

    private int held(String item) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where actor_id = ? and definition_id = ?",
                Integer.class, world.player(), item);
    }

    private String place(UUID actor) {
        return jdbc.queryForObject("select location_id from actor where id = ?", String.class, actor);
    }

    private long clock() {
        return jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class, world.campaign());
    }

    private UUID person(String definition) {
        return jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = ?", UUID.class, world.campaign(),
                definition);
    }

    /** What one person remembers, in the order it happened: role, kind and place. */
    private List<String> memories(UUID person) {
        return jdbc.queryForList("select role || ' ' || kind || ' ' || coalesce(location_id, '-') from actor_episode where actor_id = ? "
                + "order by event_sequence", String.class, person);
    }
}
