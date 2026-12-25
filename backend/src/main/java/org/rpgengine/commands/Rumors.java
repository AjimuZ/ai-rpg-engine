package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.world.NpcRules;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What people have heard and pass on (P22.5-B, ADR 0078). A rumor is a fact of the pack that somebody may only have heard. It
 * starts with the people its author names, as soon as its condition holds, and then travels along the report routes the same people
 * already have ({@link NpcRules#reports}), arriving the route's minutes after the teller heard it. Unlike a sighting it goes on from
 * whoever heard it: everybody hears a rumor once, so it cannot go round in circles.
 *
 * <p>All that is stored is an ordinary claim and what the people of the world hold about it, which is hearsay for each of them. The
 * player hears a rumor only by asking ({@link Lessons}). No event tells that it travels, and whether it is true stays with the
 * claim, which no player-facing reader shows.
 *
 * <p>Nothing is evaluated on a read. The writes belong to the committing operation and roll back with it.
 */
final class Rumors {
    /** Most people one commit reaches; later arrivals stay due and follow with the next commit. */
    static final int MAX_DELIVERIES = 64;
    /** Most people-and-rumor pairs a campaign holds, so that a privileged reader of all beliefs stays within its bound. */
    static final int MAX_HEARD = 256;

    /** Static transaction participant only. */
    private Rumors() { }

    /**
     * One rumor of the pinned content.
     *
     * @param fact what is said
     * @param truth whether it is so; only the author and privileged readers know
     * @param from canonical definition IDs of the people who have it first
     * @param when condition over what the player did, or null when it is around from the first commit on
     */
    record Rumor(TopicRules.Fact fact, KnowledgeChange.Truth truth, List<String> from, QuestPredicate when) {
        /** Require the parts and freeze the list. */
        Rumor {
            Objects.requireNonNull(fact, "fact");
            Objects.requireNonNull(truth, "truth");
            from = List.copyOf(from);
        }
    }

    /** One rumor on its way: when it arrives, what it is, who tells it and who hears it. */
    private record Arrival(long time, String fact, UUID teller, UUID recipient) {
        private static final Comparator<Arrival> ORDER = Comparator.comparingLong(Arrival::time).thenComparing(Arrival::fact)
                .thenComparing(Arrival::teller).thenComparing(Arrival::recipient);
    }

    /**
     * Read the validated rumors among the facts of one place or NPC.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the definition
     * @param owner local definition ID
     * @param place whether the definition is a place
     * @param facts its {@code facts} list
     * @return the rumors in the author's order
     */
    static List<Rumor> compile(CampaignPackSnapshot snapshot, CompiledPack pack, String owner, boolean place,
            List<Map<?, ?>> facts) {
        var rumors = new ArrayList<Rumor>();
        for (Map<?, ?> fact : facts) {
            if (fact.get("rumor") instanceof Map<?, ?> rumor) {
                var truth = switch (rumor.get("truth") instanceof String text ? text : "unknown") {
                    case "true" -> KnowledgeChange.Truth.TRUE;
                    case "false" -> KnowledgeChange.Truth.FALSE;
                    default -> KnowledgeChange.Truth.UNDETERMINED;
                };
                rumors.add(new Rumor(TopicRules.fact(snapshot, pack, owner, place, (String) fact.get("id")), truth,
                        ((List<?>) rumor.get("from")).stream().map(person -> snapshot.resolve(pack, (String) person, "npc").id())
                                .toList(),
                        rumor.get("when") == null ? null : QuestPredicate.compile(rumor.get("when"), snapshot, pack)));
            }
        }
        return rumors;
    }

    /**
     * Start the rumors that are due and let every rumor travel up to the committed world time.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction, after the operation's own writes
     * @param campaign campaign whose row the caller has locked
     * @param player the player whose deeds the conditions read, or null when the operation has none; then no rumor with a
     *        condition starts
     * @param catalog pinned rules
     * @param at provenance of the committing operation; its first event is the source of everything heard
     * @return the query scopes written
     */
    static Set<String> advanceWithin(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog,
            KnowledgeLedger.Provenance at) {
        var scopes = new LinkedHashSet<String>();
        if (catalog.rumors().isEmpty()) {
            return scopes;
        }
        var rumors = new TreeMap<String, Rumor>();
        catalog.rumors().forEach(rumor -> rumors.put(rumor.fact().ref(), rumor));
        // Nobody has heard of what has not happened yet (P22.6-A).
        rumors.keySet().removeAll(Lives.pending(jdbc, campaign, catalog));
        var claims = new HashMap<String, UUID>();
        jdbc.query("select fact_ref, id, superseded_revision is null from knowledge_claim where campaign_id = ? and "
                + "fact_ref = any(cast(? as text[]))", row -> {
                    if (row.getBoolean(3)) {
                        claims.put(row.getString(1), row.getObject(2, UUID.class));
                    } else {
                        // The world corrected it, so nobody passes the old words on.
                        rumors.remove(row.getString(1));
                    }
                }, campaign, rumors.keySet().toArray(new String[0]));
        // Somebody away, held or dead neither hears nor tells anything; what they heard before stays with them.
        var people = new HashMap<String, UUID>();
        var origins = new HashMap<UUID, String>();
        var world = new HashSet<UUID>();
        jdbc.query("select id, definition_id, life_status = 'ACTIVE' from actor where campaign_id = ? and kind = 'NPC' and "
                + "definition_id is not null order by id", row -> {
                    world.add(row.getObject(1, UUID.class));
                    if (row.getBoolean(3) && people.putIfAbsent(row.getString(2), row.getObject(1, UUID.class)) == null) {
                        origins.put(row.getObject(1, UUID.class), row.getString(2));
                    }
                }, campaign);
        // Who has heard what, and when; the player is not among the people of the world.
        var heard = new HashMap<String, Map<UUID, Long>>();
        jdbc.query("select c.fact_ref, b.holder_actor_id, b.learned_world_time from knowledge_belief b join knowledge_claim c on "
                + "c.campaign_id = b.campaign_id and c.id = b.claim_id where b.campaign_id = ? and b.superseded_revision is null "
                + "and c.superseded_revision is null and c.fact_ref = any(cast(? as text[]))", row -> {
                    if (world.contains(row.getObject(2, UUID.class))) {
                        heard.computeIfAbsent(row.getString(1), fact -> new HashMap<>()).put(row.getObject(2, UUID.class),
                                row.getLong(3));
                    }
                }, campaign, rumors.keySet().toArray(new String[0]));
        int total = heard.values().stream().mapToInt(Map::size).sum();

        QuestPredicate.Facts deeds = null;
        for (var entry : rumors.entrySet()) {
            Rumor rumor = entry.getValue();
            var first = rumor.from().stream().map(people::get).filter(Objects::nonNull).toList();
            if (heard.containsKey(entry.getKey()) || first.isEmpty() || total + first.size() > MAX_HEARD) {
                continue;
            }
            if (rumor.when() != null) {
                if (player == null) {
                    continue;
                }
                deeds = deeds == null ? QuestFacts.read(jdbc, campaign, player, catalog.quests(), catalog.conditions(),
                        catalog.relationships()) : deeds;
                if (!rumor.when().test(deeds)) {
                    continue;
                }
            }
            var changes = new ArrayList<KnowledgeChange>();
            UUID claim = claims.get(entry.getKey());
            if (claim == null) {
                claim = UUID.randomUUID();
                claims.put(entry.getKey(), claim);
                var text = rumor.fact().text().get(Lessons.locale(jdbc, campaign));
                changes.add(new KnowledgeChange.Claim(claim, Lessons.subject(jdbc, campaign, rumor.fact(), catalog),
                        KnowledgeChange.Predicate.STATEMENT, null, null, null, text.text(), text.locale(),
                        KnowledgeChange.Disclosure.HOLDERS, rumor.truth(), null, 0, entry.getKey()));
            }
            var holders = heard.computeIfAbsent(entry.getKey(), fact -> new HashMap<>());
            for (UUID person : first) {
                // Nobody of this world told it to them, so there is no informant to name.
                changes.add(new KnowledgeChange.Belief(UUID.randomUUID(), person, claim,
                        KnowledgeChange.Stance.RUMORED, KnowledgeChange.Acquisition.INFERRED, null, null, null, 0));
                holders.put(person, at.worldTime());
                total++;
            }
            scopes.addAll(KnowledgeLedger.applyWithin(jdbc, campaign, at, changes));
        }

        var routes = new PriorityQueue<Arrival>(Arrival.ORDER);
        heard.forEach((fact, holders) -> holders.forEach((person, time) -> {
            if (origins.containsKey(person)) {
                leave(fact, person, time, catalog.npcs().get(origins.get(person)), people, routes);
            }
        }));
        int delivered = 0;
        while (!routes.isEmpty() && routes.peek().time() <= at.worldTime() && delivered < MAX_DELIVERIES && total < MAX_HEARD) {
            Arrival arrival = routes.poll();
            if (heard.get(arrival.fact()).putIfAbsent(arrival.recipient(), arrival.time()) != null) {
                continue;
            }
            // It was heard on arrival, also when a long wait commits hours later.
            var then = new KnowledgeLedger.Provenance(at.revision(), arrival.time(), at.firstSequence(), at.eventCount());
            scopes.addAll(KnowledgeLedger.applyWithin(jdbc, campaign, then, List.of(new KnowledgeChange.Belief(
                    UUID.randomUUID(), arrival.recipient(), claims.get(arrival.fact()),
                    KnowledgeChange.Stance.RUMORED, KnowledgeChange.Acquisition.TOLD, arrival.teller(), null, null, 0))));
            delivered++;
            total++;
            leave(arrival.fact(), arrival.recipient(), arrival.time(), catalog.npcs().get(origins.get(arrival.recipient())),
                    people, routes);
        }
        return scopes;
    }

    /** Send one rumor along every route of a person who heard it. */
    private static void leave(String fact, UUID teller, long time, NpcRules rules, Map<String, UUID> people,
            Collection<Arrival> routes) {
        if (rules != null) {
            for (NpcRules.Report route : rules.reports()) {
                UUID recipient = people.get(route.recipient());
                if (recipient != null) {
                    routes.add(new Arrival(time + route.delaySeconds(), fact, teller, recipient));
                }
            }
        }
    }
}
