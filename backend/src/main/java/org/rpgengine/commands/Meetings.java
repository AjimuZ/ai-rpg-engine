package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Where and when somebody can agree to meet the player (P22.10-D, ADR 0096). The author names the places, the hours and what has to be
 * true for a yes; the player proposes one part of one day. A yes is an open promise of the player ({@link Promises}) to be at that place
 * while that part of the day lasts, and the person is there for as long ({@link org.rpgengine.world.NpcWorld}).
 *
 * <p>The words of a meeting are the engine's own, in the language of the campaign, so whoever reads the promise later knows where and
 * when it was.
 */
final class Meetings {
    /** How many days ahead a meeting can be, in world days. */
    static final int DAYS = 7;
    /** Most moments one place offers at a time; the next ones come first. */
    static final int MAX_SLOTS = 28;
    /** Most meetings the player's character has ahead, and one with each person. */
    static final int MAX_OPEN = 3;
    /** Longest name of a place the terms repeat; they have to fit where any promise does. */
    private static final int MAX_NAME = 200;

    /** Static rules only. */
    private Meetings() { }

    /**
     * One place where a person meets the player.
     *
     * @param location canonical ID of a place that is no secret
     * @param name what it is called, by language
     * @param hours the parts of the day and the days it can be, in the calendar of the pack that declares the person
     * @param when what has to be true for a yes, or null when the person always agrees
     */
    record Place(String location, Map<String, TopicRules.Wording> name, Activities.Hours hours, QuestPredicate when) {
        /** Require everything but the condition. */
        Place {
            Objects.requireNonNull(location, "location");
            name = Map.copyOf(name);
            Objects.requireNonNull(hours, "hours");
        }

        /**
         * @param locale {@code en} or {@code it}
         * @return what the terms and the list of actions call the place: one line of at most {@value #MAX_NAME} characters
         */
        TopicRules.Wording label(String locale) {
            var wording = name.get(locale);
            return new TopicRules.Wording(line(wording.text()), wording.locale());
        }
    }

    /** @return a name as it can stand in the terms of a promise: one line of at most {@value #MAX_NAME} characters */
    static String line(String name) {
        String line = name.strip().replaceAll("\\s+", " ");
        return line.codePointCount(0, line.length()) > MAX_NAME ? line.substring(0, line.offsetByCodePoints(0, MAX_NAME)) : line;
    }

    /**
     * One part of one day.
     *
     * @param day day of the campaign it begins on, from 1
     * @param part the part of the day
     * @param weekday the day of the week it begins on, or null without a week
     * @param from world time it begins at
     * @param until world time it ends at; whoever arrives in that very moment is still in time
     */
    record Slot(long day, WorldCalendar.Part part, WorldCalendar.Weekday weekday, long from, long until) { }

    /**
     * An arranged meeting, as a command finds it.
     *
     * @param place canonical ID of the place
     * @param from world time it begins at
     * @param until world time it ends at
     * @param free whether the person can go where they want
     */
    record Arranged(String place, long from, long until, boolean free) {
        /** Require a place and a span of time. */
        Arranged {
            Objects.requireNonNull(place, "place");
            if (from >= until) {
                throw new IllegalArgumentException("a meeting lasts some time");
            }
        }

        /**
         * Whether the player's character was at the place while the meeting lasted. Whoever stays there the whole time is there at every
         * moment of it; whoever arrives is there from the end of the way.
         *
         * @param before place before the command, or null
         * @param start world time before the command
         * @param after place after the command, or null
         * @param end world time after the command
         */
        boolean attended(String before, long start, String after, long end) {
            return place.equals(after) && end >= from && (place.equals(before) ? start : end) <= until;
        }
    }

    /**
     * What the player proposes and what the person says to it.
     *
     * @param person canonical ID of the person's definition
     * @param place where
     * @param slot when
     * @param accepted whether the person agrees
     */
    record Proposal(String person, Place place, Slot slot, boolean accepted) {
        /** Require everything. */
        Proposal {
            Objects.requireNonNull(person, "person");
            Objects.requireNonNull(place, "place");
            Objects.requireNonNull(slot, "slot");
        }

        /**
         * @param locale {@code en} or {@code it}
         * @return the place and the time in one line of that language
         */
        String terms(String locale) {
            String name = place.label(locale).text();
            String day = slot.day() + (slot.weekday() == null ? "" : " (" + slot.weekday().name().in(locale).text() + ")");
            var from = WorldClock.read(slot.from());
            var until = WorldClock.read(slot.until());
            return String.format(Locale.ROOT, locale.equals("it") ? "Incontro: %s, giorno %s, %s, dalle %02d:%02d alle %02d:%02d."
                    : "Meeting: %s, day %s, %s, from %02d:%02d to %02d:%02d.", name, day, slot.part().name().in(locale).text(), from.hour(),
                    from.minute(), until.hour(), until.minute());
        }
    }

    /**
     * Read the validated meetings of one NPC.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the NPC
     * @param declared its {@code meetings} list
     * @return the places in the author's order, without a secret one of another pack, which the pack's own check cannot see
     */
    static List<Place> compile(CampaignPackSnapshot snapshot, CompiledPack pack, List<Map<?, ?>> declared) {
        var places = new ArrayList<Place>();
        var calendar = declared.isEmpty() ? null : CampaignCalendar.own(pack);
        for (Map<?, ?> meeting : declared) {
            var at = snapshot.resolve(pack, (String) meeting.get("place"), "location");
            if (!"secret".equals(at.definition().data().get("knowledge"))) {
                places.add(new Place(at.id(), TopicRules.wordings(at.source().localization(), at.definition().id(), "/name"),
                        new Activities.Hours(calendar, Activities.words(meeting.get("partsOfDay")),
                                Activities.words(meeting.get("weekdays"))),
                        meeting.get("when") == null ? null : QuestPredicate.compile(meeting.get("when"), snapshot, pack)));
            }
        }
        return List.copyOf(places);
    }

    /**
     * The moments a meeting can be proposed for: every part of a day that has not begun yet, begins within {@value #DAYS} days and suits
     * the hours.
     *
     * @param hours when the person can be there
     * @param now world time
     * @return at most {@value #MAX_SLOTS} moments, the next one first
     */
    static List<Slot> slots(Activities.Hours hours, long now) {
        var slots = new ArrayList<Slot>();
        var parts = hours.calendar().parts();
        long today = WorldClock.read(now).day();
        for (long day = today; day <= today + DAYS; day++) {
            long midnight = (day - 1) * WorldClock.DAY;
            for (int index = 0; index < parts.size(); index++) {
                var part = parts.get(index);
                long from = midnight + part.from() * WorldClock.MINUTE;
                // The last part of a day lasts until the first one of the next day begins.
                long until = index + 1 < parts.size() ? midnight + parts.get(index + 1).from() * WorldClock.MINUTE
                        : midnight + WorldClock.DAY + parts.getFirst().from() * WorldClock.MINUTE;
                if (from <= now || from > now + DAYS * WorldClock.DAY || until > WorldClock.END_SECONDS || !hours.open(from)) {
                    continue;
                }
                slots.add(new Slot(day, part, hours.calendar().weekday(from), from, until));
                if (slots.size() == MAX_SLOTS) {
                    return slots;
                }
            }
        }
        return slots;
    }

    /**
     * What a proposal names.
     *
     * @param places places of the person, or null for somebody who meets nobody
     * @param ask the proposal
     * @return the place, or null when it is none of theirs
     */
    static Place place(List<Place> places, TypedCommand.ArrangeMeeting ask) {
        return places == null ? null : places.stream().filter(place -> place.location().equals(ask.locationId())).findFirst()
                .orElse(null);
    }

    /**
     * When a proposal is for.
     *
     * @param place one of the person's places
     * @param ask the proposal
     * @param now world time
     * @return the moment, or null when it is not offered now
     */
    static Slot slot(Place place, TypedCommand.ArrangeMeeting ask, long now) {
        return slots(place.hours(), now).stream().filter(slot -> slot.day() == ask.day() && slot.part().id().equals(ask.partOfDay()))
                .findFirst().orElse(null);
    }

    /**
     * Whether the character can agree on one more meeting: a meeting is a promise like the others, there is one with each person at a
     * time, and only a few in all.
     *
     * @param open open promises the player is party to
     * @param player the player's actor
     * @param person who would be met
     */
    static boolean room(List<Promises.Open> open, UUID player, UUID person) {
        var ahead = open.stream().filter(promise -> promise.meeting() != null && promise.debtor().equals(player)).toList();
        return ahead.size() < MAX_OPEN && ahead.stream().noneMatch(promise -> promise.creditor().equals(person))
                && Promises.room(open, player, person, null);
    }

    /**
     * Read what the person answers to a proposal the rule gate has accepted, under the same locks. The answer is the author's condition
     * and nothing else, so asking again changes nothing by itself.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param ask the proposal
     * @param catalog pinned rules
     * @param now world time
     * @return the proposal with its answer
     */
    static Proposal answer(JdbcTemplate jdbc, UUID campaign, UUID player, TypedCommand.ArrangeMeeting ask, CommandRuleCatalog catalog,
            long now) {
        String person = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                ask.personActorId());
        var place = Objects.requireNonNull(place(catalog.meetings().get(person), ask),
                "validated place is missing from the pinned catalog");
        return new Proposal(person, place, Objects.requireNonNull(slot(place, ask, now), "validated time is not offered"),
                place.when() == null || place.when().test(QuestFacts.read(jdbc, campaign, player, catalog.quests(), catalog.conditions(),
                        catalog.relationships())));
    }

    /**
     * The subject of the promise that a meeting is.
     *
     * @param location canonical ID of the place
     * @return its typed reference
     */
    static String subject(String location) {
        return KnowledgeRefs.location(location);
    }

    /** The place a stored meeting names. */
    static String location(String subjectRef) {
        return subjectRef.substring("location:".length());
    }
}
