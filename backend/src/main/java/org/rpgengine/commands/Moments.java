package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.NpcSchedule;
import org.rpgengine.world.Relationships;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Authored moments (P22.11, ADR 0097): short scenes that begin by themselves when the place, the hour, the people and a condition are
 * right, and that may ask the player for a choice. The author writes what the player reads, the choices and what comes of each. At most one
 * begins with a command and at most one is open at a time.
 *
 * <p>An open moment waits for a bounded number of commands. When the player does something else for that long, leaves, or the
 * circumstances go, it passes: a moment that can still be offered comes back on a later day, and after the last offer the default way out
 * holds, which has words but never an effect.
 *
 * <p>A moment that only tells can be an ending (ADR 0098): it closes a route of the story with an epilogue. A route ends once, and the
 * campaign goes on.
 *
 * <p>Three public events are the only record: {@code MOMENT_BEGAN}, {@code MOMENT_ENDED} and {@code ENDING_REACHED}. What a command needs
 * is read from them, so a retried command finds the same moment. This class selects and reads; {@link CommandRules} decides whether a
 * choice is open and {@link LocalActionResolver} what comes of it.
 */
final class Moments {
    /** ID that stands for the default way out wherever a choice is named. */
    static final String OTHERWISE = PackCompiler.OTHERWISE;

    /** Static rules and reads only. */
    private Moments() { }

    /**
     * One thing the player can decide.
     *
     * @param id identifier local to the moment, never {@link #OTHERWISE}
     * @param text what the player chooses, by language
     * @param outcome what follows, by language
     * @param when condition over what the player did and has, or null
     * @param items units it uses up by canonical item ID, in that order
     * @param contract what it costs and what comes of it, for the character alone, in the vocabulary of its pack
     */
    record Choice(String id, Map<String, TopicRules.Wording> text, Map<String, TopicRules.Wording> outcome, QuestPredicate when,
            Map<String, Integer> items, CommandRuleCatalog.Ability contract) {
        /** Require the words and a contract that aims at nobody else, and freeze the parts. */
        Choice {
            Objects.requireNonNull(id, "id");
            text = Map.copyOf(text);
            outcome = Map.copyOf(outcome);
            items = Collections.unmodifiableMap(new TreeMap<>(items));
            if (id.equals(OTHERWISE) || text.isEmpty() || outcome.isEmpty() || !contract.targetPolicy().equals("self")) {
                throw new IllegalArgumentException("a choice is out of bounds");
            }
        }
    }

    /**
     * What makes a moment an ending.
     *
     * @param route canonical ID of the route it closes; every ending of one route shares it, and only one of them ever comes
     * @param epilogue what the player reads after the opening, by language
     */
    record Ending(String route, Map<String, TopicRules.Wording> epilogue) {
        /** Require the route and the words, and freeze them. */
        Ending {
            Objects.requireNonNull(route, "route");
            epilogue = Map.copyOf(epilogue);
            if (epilogue.isEmpty()) {
                throw new IllegalArgumentException("an ending has no epilogue");
            }
        }
    }

    /**
     * One moment.
     *
     * @param name what it is called, by language
     * @param opening what the player reads when it begins, by language
     * @param with canonical IDs of the people who have to be there
     * @param place canonical ID of the only place where it happens, or null
     * @param tag tag a place needs for it, or null; never beside {@code place}
     * @param hours when it can happen
     * @param when condition over what the player did and has, or null
     * @param priority which of several goes first; the higher one does
     * @param offers how often it can begin when the player does not choose
     * @param exchanges how many commands the player has for the choice
     * @param otherwise what the default way out says, by language; empty when it is silent
     * @param choices what the player can decide, in the author's order; none for a moment that only tells
     * @param ending what it closes, or null for a moment that is no ending; never beside choices
     */
    record Moment(Map<String, TopicRules.Wording> name, Map<String, TopicRules.Wording> opening, Set<String> with, String place,
            String tag, Activities.Hours hours, QuestPredicate when, int priority, int offers, int exchanges,
            Map<String, TopicRules.Wording> otherwise, List<Choice> choices, Ending ending) {
        /** A moment that is no ending, the shape used before P22.11-C. */
        Moment(Map<String, TopicRules.Wording> name, Map<String, TopicRules.Wording> opening, Set<String> with, String place, String tag,
                Activities.Hours hours, QuestPredicate when, int priority, int offers, int exchanges,
                Map<String, TopicRules.Wording> otherwise, List<Choice> choices) {
            this(name, opening, with, place, tag, hours, when, priority, offers, exchanges, otherwise, choices, null);
        }

        /** Require the words and bounds of at least one, and freeze the parts. */
        Moment {
            name = Map.copyOf(name);
            opening = Map.copyOf(opening);
            with = Set.copyOf(with);
            Objects.requireNonNull(hours, "hours");
            otherwise = Map.copyOf(otherwise);
            choices = List.copyOf(choices);
            if (name.isEmpty() || opening.isEmpty() || place != null && tag != null || offers < 1 || exchanges < 1
                    || ending != null && !choices.isEmpty()) {
                throw new IllegalArgumentException("a moment is out of bounds");
            }
        }

        /** @return whether the player is asked for a choice; otherwise it is over as soon as it is told */
        boolean asks() {
            return !choices.isEmpty();
        }

        /** @return the choice with that identifier, or null */
        Choice choice(String id) {
            return choices.stream().filter(choice -> choice.id().equals(id)).findFirst().orElse(null);
        }

        /** @return its own condition and those of its choices; some may be null */
        Stream<QuestPredicate> conditions() {
            return Stream.concat(Stream.of(this).map(Moment::when), choices.stream().map(Choice::when));
        }
    }

    /**
     * What became of a moment so far.
     *
     * @param offers how often it began
     * @param day day of the campaign it last began or ended on
     * @param over whether it never begins again
     */
    record Past(int offers, long day, boolean over) { }

    /**
     * The moment that waits for a choice.
     *
     * @param id canonical ID
     * @param place canonical ID of the place where it began
     * @param offer which offer this is, from 1
     * @param turn the turn it began with, later by one for each command since then that takes none of the player's time for the choice
     */
    record Open(String id, String place, int offer, long turn) { }

    /**
     * A meeting somebody agreed to and may have to be at.
     *
     * @param commitment the promise it is
     * @param place canonical ID of the place
     * @param from world time it begins at
     * @param until last moment of it
     */
    record Appointment(UUID commitment, String place, long from, long until) { }

    /**
     * Somebody a moment may wait for, as a command finds them.
     *
     * @param id the actor
     * @param status status before the command
     * @param location place before the command, or null
     * @param schedule the daily routine, or null without one
     * @param along whether the person travels with the player
     * @param meetings meetings that have not passed, in the order they begin; of two that touch the last one counts
     */
    record Person(UUID id, LifeStatus status, String location, NpcSchedule schedule, boolean along, List<Appointment> meetings) {
        /** Require the identity and freeze the list. */
        Person {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(status, "status");
            meetings = List.copyOf(meetings);
        }

        /**
         * Where the commit will leave this person, by the same rules as {@link org.rpgengine.world.NpcWorld}: a companion goes with the
         * player, somebody with a routine is at a meeting or where the routine says, and everybody else stays.
         *
         * @param from where the player was before the command, or null
         * @param to where the command leaves the player
         * @param now world time after the command
         * @param ended how promises ended with this very command
         * @return canonical ID of the place, or null for somebody who is nowhere
         */
        String place(String from, String to, long now, Map<UUID, CommitmentStatus> ended) {
            if (!status.placed()) {
                return null;
            }
            if (along) {
                return schedule != null && met(ended) || location != null && location.equals(from) ? to : location;
            }
            return status != LifeStatus.ACTIVE || schedule == null ? location : awaited(now, ended);
        }

        /**
         * Where the commit will leave this person if the command itself makes them join the player or part ways. Only a routine makes a
         * difference: whoever parts goes back to it, and whoever joins leaves it where they are.
         *
         * @param from where the player was before the command, or null
         * @param to where the command leaves the player
         * @param now world time after the command
         * @param ended how promises ended with this very command
         * @return canonical ID of the place, or null for somebody who is nowhere
         */
        String turned(String from, String to, long now, Map<UUID, CommitmentStatus> ended) {
            if (status != LifeStatus.ACTIVE || schedule == null) {
                return place(from, to, now, ended);
            }
            return along ? awaited(now, ended) : met(ended) ? to : location;
        }

        /** Whether a meeting with this person was kept by this very command, which brought them to the player. */
        private boolean met(Map<UUID, CommitmentStatus> ended) {
            return meetings.stream().anyMatch(meeting -> ended.get(meeting.commitment()) == CommitmentStatus.FULFILLED);
        }

        /** Where a meeting that holds, or else the routine, puts this person. */
        private String awaited(long now, Map<UUID, CommitmentStatus> ended) {
            return meetings.stream().filter(meeting -> meeting.from() <= now && now <= meeting.until())
                    .filter(meeting -> ended.getOrDefault(meeting.commitment(), CommitmentStatus.FULFILLED) == CommitmentStatus.FULFILLED)
                    .reduce((earlier, later) -> later).map(Appointment::place).orElseGet(() -> schedule.locationAt(now));
        }
    }

    /**
     * What a command has to know about the moments of a campaign.
     *
     * @param turn the turn this command ends
     * @param past what became of every moment that ever began, by canonical ID
     * @param open the moment that waits for a choice, or null
     * @param cast the people moments wait for, by canonical definition ID
     * @param closed canonical IDs of the routes that have come to their ending
     */
    record Stage(long turn, Map<String, Past> past, Open open, Map<String, Person> cast, Set<String> closed) {
        /** Content without moments, or a command that leaves them alone. */
        static final Stage NONE = new Stage(0, Map.of(), null, Map.of());

        /** A story without an ending so far. */
        Stage(long turn, Map<String, Past> past, Open open, Map<String, Person> cast) {
            this(turn, past, open, cast, Set.of());
        }

        /** Freeze the maps and the set. */
        Stage {
            past = Map.copyOf(past);
            cast = Map.copyOf(cast);
            closed = Set.copyOf(closed);
        }
    }

    /**
     * Read one validated moment.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares it
     * @param definition its definition
     * @return the moment
     */
    static Moment compile(CampaignPackSnapshot snapshot, CompiledPack pack, Definition definition) {
        var data = definition.data();
        String id = definition.id();
        var texts = pack.localization();
        var choices = new ArrayList<Choice>();
        for (Map<?, ?> choice : Activities.entries(data.get("choices"))) {
            String field = "/choices/" + choice.get("id");
            choices.add(new Choice((String) choice.get("id"), TopicRules.wordings(texts, id, field + "/text"),
                    TopicRules.wordings(texts, id, field + "/outcome"), Activities.condition(choice, snapshot, pack),
                    Activities.items(choice, snapshot, pack), Activities.contract(choice, snapshot, pack)));
        }
        var with = Activities.words(data.get("with")).stream().map(npc -> snapshot.resolve(pack, npc, "npc").id())
                .collect(Collectors.toSet());
        return new Moment(TopicRules.wordings(texts, id, "/name"), TopicRules.wordings(texts, id, "/opening"), with,
                data.get("place") instanceof String place ? snapshot.resolve(pack, place, "location").id() : null,
                (String) data.get("locationTag"), new Activities.Hours(CampaignCalendar.own(pack),
                        Activities.words(data.get("partsOfDay")), Activities.words(data.get("weekdays"))),
                Activities.condition(data, snapshot, pack), number(data.get("priority"), 0),
                number(data.get("offers"), choices.isEmpty() ? 1 : PackCompiler.MOMENT_OFFERS_MAX),
                number(data.get("exchanges"), PackCompiler.MOMENT_EXCHANGES),
                data.get(OTHERWISE) == null ? Map.of() : TopicRules.wordings(texts, id, "/" + OTHERWISE), choices,
                data.get("ending") instanceof Map<?, ?> ending ? new Ending(route(snapshot, pack, (String) ending.get("route")),
                        TopicRules.wordings(texts, id, "/ending/epilogue")) : null);
    }

    /** The canonical ID of a route, which belongs to its pack like a definition: only a dependency carries its namespace. */
    private static String route(CampaignPackSnapshot snapshot, CompiledPack pack, String declared) {
        String route = declared == null ? PackCompiler.MAIN_ROUTE : declared;
        return pack == snapshot.root() ? route : pack.parsed().manifest().id() + "#" + route;
    }

    /**
     * Choose the moment that begins now. The highest priority goes first, and of equals the one whose ID comes first, so the same facts
     * always give the same moment. An ending of a route that has come to one never begins.
     *
     * @param catalog pinned rules
     * @param stage what became of the moments so far
     * @param place canonical ID of the place where the command leaves the player
     * @param now world time after the command
     * @param present canonical definition IDs of the people who are there then
     * @param ended the moment that ended with this very command, or null; it does not begin again at once
     * @param facts what conditions read, the command included
     * @return its canonical ID, or null when nothing begins
     */
    static String next(CommandRuleCatalog catalog, Stage stage, String place, long now, Set<String> present, String ended,
            QuestPredicate.Facts facts) {
        long day = WorldClock.read(now).day();
        return catalog.moments().entrySet().stream().filter(entry -> !entry.getKey().equals(ended)).filter(entry -> {
            var moment = entry.getValue();
            var past = stage.past().get(entry.getKey());
            return (past == null || !past.over() && past.offers() < moment.offers() && past.day() < day)
                    && (moment.ending() == null || !stage.closed().contains(moment.ending().route()))
                    && Activities.there(moment.place(), moment.tag(), place, catalog.locations().get(place))
                    && moment.hours().open(now) && present.containsAll(moment.with())
                    && (moment.when() == null || moment.when().test(facts));
        }).min(Comparator.comparingInt((Map.Entry<String, Moment> entry) -> -entry.getValue().priority())
                .thenComparing(Map.Entry::getKey)).map(Map.Entry::getKey).orElse(null);
    }

    /**
     * Read what the next command has to know.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param catalog pinned rules
     * @param now world time before the command
     * @return the stage; nothing is read for content without moments
     */
    static Stage read(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog, long now) {
        if (catalog.moments().isEmpty()) {
            return Stage.NONE;
        }
        var past = new HashMap<String, Past>();
        var closed = new HashSet<String>();
        Open open = history(jdbc, campaign, player, catalog, past, closed);
        long turn = Objects.requireNonNull(jdbc.queryForObject("select game_turn from campaign where id = ?", Long.class, campaign)) + 1;
        return new Stage(turn, past, open, cast(jdbc, campaign, player, catalog, now), closed);
    }

    /**
     * Read which moment waits for a choice.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param catalog pinned rules
     * @return the open moment, or null
     */
    static Open open(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog) {
        return catalog.moments().isEmpty() ? null : history(jdbc, campaign, player, catalog, new HashMap<>(),
                new HashSet<>());
    }

    /**
     * Follow the events in their order. A moment the pinned content does not have is passed over, as if it had never been, but a route
     * stays closed whatever became of its ending. Spending a point of growth is a turn in which nothing passes and nothing begins, so it
     * uses up nothing of the time for a choice.
     *
     * @return the open moment, or null; what became of each is added to {@code past}, and the routes that ended to {@code closed}
     */
    private static Open history(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog, Map<String, Past> past,
            Set<String> closed) {
        Open[] open = {null};
        jdbc.query("select event_type, payload ->> 'momentId', cast(payload ->> 'day' as bigint), "
                + "payload ->> 'placeId', cast(payload ->> 'offer' as integer), cast(payload ->> 'turn' as bigint), "
                + "payload ->> 'open' = 'true', payload ->> 'over' = 'true', payload ->> 'route' from campaign_event where campaign_id = ? "
                + "and actor_id = ? and event_type in ('MOMENT_BEGAN', 'MOMENT_ENDED', 'ENDING_REACHED', 'CHARACTER_ADVANCED') order by "
                + "sequence", row -> {
                    if (row.getString(1).equals("CHARACTER_ADVANCED")) {
                        if (open[0] != null) {
                            open[0] = new Open(open[0].id(), open[0].place(), open[0].offer(), open[0].turn() + 1);
                        }
                        return;
                    }
                    if (row.getString(1).equals("ENDING_REACHED")) {
                        closed.add(row.getString(9));
                        return;
                    }
                    String id = row.getString(2);
                    if (!catalog.moments().containsKey(id)) {
                        return;
                    }
                    long day = row.getLong(3);
                    if (row.getString(1).equals("MOMENT_BEGAN")) {
                        int offer = row.getInt(5);
                        boolean asks = row.getBoolean(7);
                        past.put(id, new Past(offer, day, !asks));
                        if (asks) {
                            open[0] = new Open(id, row.getString(4), offer, row.getLong(6));
                        }
                    } else {
                        var before = past.get(id);
                        past.put(id, new Past(before == null ? 1 : before.offers(), day, row.getBoolean(8)));
                        open[0] = null;
                    }
                }, campaign, player);
        return open[0];
    }

    /** Read the people the moments of this content wait for. Every definition has one actor in a campaign. */
    private static Map<String, Person> cast(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog, long now) {
        var named = catalog.moments().values().stream().flatMap(moment -> moment.with().stream()).collect(Collectors.toSet());
        if (named.isEmpty()) {
            return Map.of();
        }
        var meetings = new HashMap<UUID, List<Appointment>>();
        jdbc.query("select creditor_actor_id, id, substr(subject_ref, length('location:') + 1), from_world_time, due_world_time from "
                + "actor_commitment where campaign_id = ? and from_world_time is not null and due_world_time >= ? and status in ('OPEN', "
                + "'FULFILLED') order by from_world_time, made_event_sequence", row -> {
                    meetings.computeIfAbsent(row.getObject(1, UUID.class), person -> new ArrayList<>()).add(new Appointment(
                            row.getObject(2, UUID.class), row.getString(3), row.getLong(4), row.getLong(5)));
                }, campaign, now);
        record Row(UUID id, String definition, LifeStatus status, String location) { }
        var cast = new HashMap<String, Person>();
        for (Row row : jdbc.query("select distinct on (definition_id) id, definition_id, life_status, location_id from actor where "
                + "campaign_id = ? and kind = 'NPC' and definition_id = any(cast(? as text[])) order by definition_id, id",
                (found, index) -> new Row(found.getObject(1, UUID.class), found.getString(2), LifeStatus.valueOf(found.getString(3)),
                        found.getString(4)), campaign, named.toArray(new String[0]))) {
            var rules = catalog.npcs().get(row.definition());
            cast.put(row.definition(), new Person(row.id(), row.status(), row.location(), rules == null ? null : rules.schedule(),
                    Relationships.accompanies(jdbc, campaign, catalog.relationships().get(row.definition()), row.id(), player),
                    meetings.getOrDefault(row.id(), List.of())));
        }
        return cast;
    }

    /** A validated bounded integer, or what the author's silence means. */
    private static int number(Object value, int fallback) {
        return value == null ? fallback : ((Number) value).intValue();
    }
}
