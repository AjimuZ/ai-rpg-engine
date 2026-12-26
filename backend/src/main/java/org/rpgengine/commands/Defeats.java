package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.inventory.InventoryModel;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * How the story goes on after a lost fight (P22.12-D, ADR 0102). The author of an encounter lists ways, and the first that holds when
 * the fight begins is the one that counts. The player reads what is at stake before the fight, the event that starts it names the way
 * and what it can take, and the settlement reads both back from there: nothing that happens meanwhile can make a loss worse than what
 * was shown.
 *
 * <p>A way never fails. It takes only what the character still has, passes only the time the clock still has, and has no dice, so
 * settling a lost fight stays as certain as settling a won one. It can also leave the character owing something (P22.12-D2, ADR 0103),
 * and holds only while that is possible.
 */
final class Defeats {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Static reads only. */
    private Defeats() {
    }

    /**
     * One way a lost fight goes on.
     *
     * @param id identifier local to the encounter
     * @param when what has to be true when the fight begins, or null when nothing has to be
     * @param stakes what the player is told before the fight, by language
     * @param outcome what is told after a loss, by language
     * @param to canonical location where the character comes to, or null for the place of the fight
     * @param place the public name of that location, by language; empty without one
     * @param seconds world time that passes until then
     * @param health Health the character has at least by then; zero leaves it as the fight did
     * @param losses what may be taken from the character, in the author's order
     * @param by canonical ID of who carries the character out, or null; such a way holds only for a companion who is there
     * @param owes what the character owes from then on, or null; such a way holds only while that person can be promised it
     */
    record Way(String id, QuestPredicate when, Map<String, TopicRules.Wording> stakes, Map<String, TopicRules.Wording> outcome,
            String to, Map<String, TopicRules.Wording> place, long seconds, int health, List<Loss> losses, String by, Owed owes) {
        /** Require the texts, and freeze the parts. */
        Way {
            Objects.requireNonNull(id, "id");
            stakes = Map.copyOf(stakes);
            outcome = Map.copyOf(outcome);
            place = Map.copyOf(place);
            losses = List.copyOf(losses);
            if (seconds < 0 || health < 0 || (to == null) != place.isEmpty()) {
                throw new IllegalArgumentException("a way on after a defeat is out of bounds");
            }
        }
    }

    /**
     * The way one fight goes on if it is lost, as it is needed when the fight begins and when it is settled.
     *
     * @param way the way that counts
     * @param by who carries the character out, or null
     * @param creditor who is owed something, or null when nothing is or it cannot be promised any more
     * @param risks units that can be taken at most, by canonical item ID: what the character held and did not wear when the fight began;
     *        without what they did not have
     */
    record Counted(Way way, UUID by, UUID creditor, Map<String, Integer> risks) {
        /** Require the way, and freeze the risks. */
        Counted {
            Objects.requireNonNull(way, "way");
            risks = Map.copyOf(risks);
        }
    }

    /**
     * Something that may be taken.
     *
     * @param item canonical item ID
     * @param name its public name, by language
     * @param most units that are taken at most; whoever has fewer loses what they have
     */
    record Loss(String item, Map<String, TopicRules.Wording> name, int most) {
        /** Require an item and at least one unit. */
        Loss {
            Objects.requireNonNull(item, "item");
            name = Map.copyOf(name);
            if (most < 1) {
                throw new IllegalArgumentException("nothing is taken");
            }
        }
    }

    /**
     * What the character owes after a loss (P22.12-D2).
     *
     * @param to canonical ID of the person it is owed to
     * @param item canonical item ID
     * @param name its public name, by language
     * @param quantity units
     * @param seconds world time to pay it in
     */
    record Owed(String to, String item, Map<String, TopicRules.Wording> name, int quantity, long seconds) {
        /** Require a person, an item, at least one unit and some time. */
        Owed {
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(item, "item");
            name = Map.copyOf(name);
            if (quantity < 1 || seconds < 1) {
                throw new IllegalArgumentException("nothing is owed, or no time is left to pay it");
            }
        }

        /** What the promise is about, by which one person is never owed the same thing twice. */
        String subject() {
            return Promises.item(item);
        }

        /**
         * @param locale {@code en} or {@code it}
         * @return what has to be done, in one line of that language that fits the terms of a promise
         */
        String terms(String locale) {
            return (locale.equals("it") ? "Consegnare " : "Hand over ") + quantity + " × "
                    + Meetings.line(name.get(locale).text()) + ".";
        }
    }

    /**
     * Read the validated ways of one encounter.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the encounter
     * @param encounter local definition ID of the encounter, which owns the texts
     * @param declared its {@code defeats} list
     * @return the ways in the author's order; empty when it lists none
     */
    static List<Way> compile(CampaignPackSnapshot snapshot, CompiledPack pack, String encounter, List<Map<?, ?>> declared) {
        var ways = new ArrayList<Way>();
        for (Map<?, ?> way : declared) {
            String id = (String) way.get("id");
            String at = "/defeats/" + id;
            var to = way.get("to") instanceof String place ? snapshot.resolve(pack, place, "location") : null;
            var losses = new ArrayList<Loss>();
            for (Map<?, ?> loss : Activities.entries(way.get("takes"))) {
                var item = snapshot.resolve(pack, (String) loss.get("item"), "item");
                losses.add(new Loss(item.id(), name(item), number(loss.get("quantity"), 1)));
            }
            ways.add(new Way(id, condition(snapshot, pack, way), TopicRules.wordings(pack.localization(), encounter, at + "/stakes"),
                    TopicRules.wordings(pack.localization(), encounter, at + "/outcome"), to == null ? null : to.id(),
                    to == null ? Map.of() : name(to), 60L * number(way.get("minutes"), 0), number(way.get("health"), 0), losses,
                    way.get("by") instanceof String person ? snapshot.resolve(pack, person, "npc").id() : null,
                    way.get("owes") instanceof Map<?, ?> debt ? owed(snapshot, pack, debt) : null));
        }
        return List.copyOf(ways);
    }

    /** The compiler does not see the stacks of a dependency's item, so what is owed is cut here to what one payment can hold. */
    private static Owed owed(CampaignPackSnapshot snapshot, CompiledPack pack, Map<?, ?> debt) {
        var item = snapshot.resolve(pack, (String) debt.get("item"), "item");
        return new Owed(snapshot.resolve(pack, (String) debt.get("to"), "npc").id(), item.id(), name(item),
                payable(number(debt.get("quantity"), 1), number(item.definition().data().get("maxStack"), 1)),
                number(debt.get("days"), 1) * WorldClock.DAY);
    }

    /**
     * @param units what the author asks for
     * @param stack how many units one stack of the item holds
     * @return as many of them as one payment can take from the player's stacks
     */
    static int payable(int units, int stack) {
        return Math.min(units, InventoryModel.MAX_SPENT_STACKS * stack);
    }

    /** What has to be true: the author's condition and, when somebody carries the character out, that this person travels along. */
    private static QuestPredicate condition(CampaignPackSnapshot snapshot, CompiledPack pack, Map<?, ?> way) {
        var parts = new ArrayList<Object>();
        if (way.get("by") != null) {
            parts.add(Map.of("companion", way.get("by")));
        }
        if (way.get("when") != null) {
            parts.add(way.get("when"));
        }
        return parts.isEmpty() ? null : QuestPredicate.compile(parts.size() == 1 ? parts.getFirst() : Map.of("all", parts), snapshot, pack);
    }

    private static Map<String, TopicRules.Wording> name(CampaignPackSnapshot.Resolved named) {
        return TopicRules.wordings(named.source().localization(), named.definition().id(), "/name");
    }

    private static int number(Object value, int otherwise) {
        return value instanceof Number number ? number.intValue() : otherwise;
    }

    /**
     * The way that would count if the player began this fight now.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param encounter canonical ID of the encounter
     * @param catalog the campaign's pinned rules
     * @return the first way that holds, or null when the encounter lists none
     */
    static Counted now(JdbcTemplate jdbc, UUID campaign, UUID player, String encounter, CommandRuleCatalog catalog) {
        var ways = catalog.defeats().getOrDefault(encounter, List.of());
        if (ways.isEmpty()) {
            return null;
        }
        // Nothing is read for a first way that asks for nothing.
        var way = ways.getFirst().when() == null && ways.getFirst().owes() == null ? ways.getFirst() : first(ways, QuestFacts.read(jdbc,
                campaign, player, catalog.quests(), catalog.conditions(), catalog.relationships()), ready(jdbc, campaign, player, ways));
        return way == null ? null : new Counted(way, carrier(jdbc, campaign, way), creditor(jdbc, campaign, player, way),
                atRisk(jdbc, campaign, player, way));
    }

    /** The ways whose people are there for them: who carries the character out is with them, and who is owed something can be owed it. */
    private static Set<String> ready(JdbcTemplate jdbc, UUID campaign, UUID player, List<Way> ways) {
        var beside = beside(jdbc, campaign, player, ways);
        var ready = new HashSet<String>();
        for (Way way : ways) {
            if ((way.by() == null || beside.contains(way.by()))
                    && (way.owes() == null || creditor(jdbc, campaign, player, way) != null)) {
                ready.add(way.id());
            }
        }
        return ready;
    }

    /** Which of the people who could carry the character out are where the character is. A companion can be elsewhere and still be one. */
    private static Set<String> beside(JdbcTemplate jdbc, UUID campaign, UUID player, List<Way> ways) {
        var people = ways.stream().map(Way::by).filter(Objects::nonNull).distinct().toArray(String[]::new);
        return people.length == 0 ? Set.of() : Set.copyOf(jdbc.queryForList("select distinct n.definition_id from actor n join actor p on "
                + "p.campaign_id = n.campaign_id and p.location_id = n.location_id where p.campaign_id = ? and p.id = ? and n.kind = 'NPC' "
                + "and n.definition_id = any(cast(? as text[]))", String.class, campaign, player, people));
    }

    private static UUID carrier(JdbcTemplate jdbc, UUID campaign, Way way) {
        return way.by() == null ? null : jdbc.queryForList("select id from actor where campaign_id = ? and definition_id = ? and "
                + "kind = 'NPC' order by id limit 1", UUID.class, campaign, way.by()).stream().findFirst().orElse(null);
    }

    /** Who would be owed something, or null when they are not free, the clock has no time left or they can be promised no more. */
    private static UUID creditor(JdbcTemplate jdbc, UUID campaign, UUID player, Way way) {
        if (way.owes() == null || Promises.longestTime(jdbc.queryForObject("select world_time_seconds from campaign where id = ?",
                Long.class, campaign)) == 0) {
            return null;
        }
        var person = jdbc.queryForList("select id from actor where campaign_id = ? and definition_id = ? and kind = 'NPC' and life_status "
                + "= 'ACTIVE' order by id limit 1", UUID.class, campaign, way.owes().to()).stream().findFirst().orElse(null);
        return person != null && Promises.room(Promises.open(jdbc, campaign, player), player, person, way.owes().subject()) ? person : null;
    }

    /**
     * @param ways the ways of one encounter, in the author's order
     * @param facts what is true now
     * @param ready IDs of the ways whose people are there for them
     * @return the first that holds, or null when none does, which the compiler excludes
     */
    static Way first(List<Way> ways, QuestPredicate.Facts facts, Set<String> ready) {
        return ways.stream().filter(way -> ready.contains(way.id()) && (way.when() == null || way.when().test(facts))).findFirst()
                .orElse(null);
    }

    /**
     * The way that was named when the active fight began.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param fight identity of the fight
     * @param encounter canonical ID of its encounter
     * @param catalog the campaign's pinned rules, or null when they cannot be read
     * @return the way, or null when the fight began without one or its content cannot be read, so that settling it is never refused
     */
    static Counted begun(JdbcTemplate jdbc, UUID campaign, UUID player, UUID fight, String encounter, CommandRuleCatalog catalog) {
        var ways = catalog == null ? List.<Way>of() : catalog.defeats().getOrDefault(encounter, List.of());
        if (ways.isEmpty()) {
            return null;
        }
        var started = jdbc.queryForList("select payload::text from campaign_event where campaign_id = ? and event_type = "
                + "'ENCOUNTER_STARTED' and payload ->> 'encounterId' = ? order by sequence limit 1", String.class, campaign,
                fight.toString());
        if (started.isEmpty()) {
            return null;
        }
        var entry = JSON.readTree(started.getFirst());
        String id = entry.path("defeatId").asString("");
        var risks = new HashMap<String, Integer>();
        entry.path("defeatRisks").forEach(risk -> risks.put(risk.path("definitionId").asString(""), risk.path("quantity").asInt(0)));
        return ways.stream().filter(way -> way.id().equals(id)).findFirst()
                .map(way -> new Counted(way, carrier(jdbc, campaign, way), creditor(jdbc, campaign, player, way), risks)).orElse(null);
    }

    /** What a loss would take from the character as things are, by item; worn things are never taken. */
    private static Map<String, Integer> atRisk(JdbcTemplate jdbc, UUID campaign, UUID player, Way way) {
        var risked = new HashMap<String, Integer>();
        for (Loss loss : way.losses()) {
            var held = jdbc.queryForList("select i.quantity from item_instance i where i.campaign_id = ? and i.actor_id = ? and "
                    + "i.definition_id = ? and not exists (select 1 from equipment_assignment e where e.campaign_id = i.campaign_id and "
                    + "e.item_instance_id = i.id) order by i.quantity desc, i.id limit ?", Integer.class, campaign, player, loss.item(),
                    InventoryModel.MAX_SPENT_STACKS);
            long units = held.stream().mapToLong(Integer::longValue).sum();
            if (units > 0) {
                risked.put(loss.item(), (int) Math.min(units, loss.most()));
            }
        }
        return risked;
    }
}
