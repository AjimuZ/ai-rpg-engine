package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.SocialFacts;
import org.rpgengine.rules.CheckRules;
import org.rpgengine.rules.ContestRules;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Winning a person over, step by step (P22.12-B, ADR 0100). The author says what is at stake, which ways there are to try, what gives
 * offence and what the person wants; {@link ContestRules} holds the arithmetic and {@link Attempts} the figures of one step.
 *
 * <p>The public event of every step is its only record. A contest therefore stays where it is until somebody comes back to it.
 * {@link #open} is the only place that works out what can be tried: the list of actions shows it, the gate admits it and the resolver
 * uses it.
 */
final class Contests {
    /** Static reads only. */
    private Contests() {
    }

    /**
     * What a person can be won over for.
     *
     * @param npc canonical ID of the person's definition
     * @param id identifier local to the person
     * @param name what is at stake, by language
     * @param opening how the person faces the player, by language
     * @param when what has to be true, or null when it can always be tried
     * @param approaches ways to try, in the author's order
     * @param wants what the person wants, in the author's order
     * @param success what is told when it is won, by language
     * @param failure what is told when it is lost, by language
     * @param prize what happens when it is won, for the character alone and free of costs; it may be nothing
     * @param setback what happens when it is lost, likewise
     * @param againAfterDays calendar days until a lost one can be tried again
     */
    record Contest(String npc, String id, Map<String, TopicRules.Wording> name, Map<String, TopicRules.Wording> opening,
            QuestPredicate when, List<Approach> approaches, List<Want> wants, Map<String, TopicRules.Wording> success,
            Map<String, TopicRules.Wording> failure, CommandRuleCatalog.Ability prize, CommandRuleCatalog.Ability setback,
            int againAfterDays) {
        /** Require everything but the condition, and freeze the parts. */
        Contest {
            Objects.requireNonNull(npc, "npc");
            Objects.requireNonNull(id, "id");
            name = Map.copyOf(name);
            opening = Map.copyOf(opening);
            approaches = List.copyOf(approaches);
            wants = List.copyOf(wants);
            success = Map.copyOf(success);
            failure = Map.copyOf(failure);
            Objects.requireNonNull(prize, "prize");
            Objects.requireNonNull(setback, "setback");
            if (approaches.isEmpty() || againAfterDays < 1) {
                throw new IllegalArgumentException("a contest is out of bounds");
            }
        }

        /** @return the identity that events and conditions use, which no other contest of the campaign has */
        String key() {
            return key(npc, id);
        }

        /**
         * @param npc canonical ID of a person's definition
         * @param id identifier local to that person
         * @return the identity of that contest
         */
        static String key(String npc, String id) {
            return SocialFacts.ContestOver.key(npc, id);
        }

        /** @return every condition it reads */
        Stream<QuestPredicate> conditions() {
            return Stream.of(Stream.ofNullable(when), approaches.stream().flatMap(Approach::conditions), wants.stream().map(Want::known))
                    .flatMap(part -> part);
        }
    }

    /**
     * One way to try.
     *
     * @param id identifier local to the contest, which a want does not share
     * @param text what the character says or does, by language
     * @param attribute unqualified attribute key in the vocabulary of the pack
     * @param skill canonical skill ID, or null when no skill helps
     * @param difficulty how hard it is
     * @param circumstances what can help or hinder, in the author's order
     * @param when what has to be true, or null when it can always be tried
     * @param offence why it can offend, or null when it does not
     */
    record Approach(String id, Map<String, TopicRules.Wording> text, String attribute, String skill, CheckRules.Difficulty difficulty,
            List<Attempts.Circumstance> circumstances, QuestPredicate when, Offence offence) implements Attempts.Rolled {
        /** Require what is rolled, and freeze the parts. */
        Approach {
            Objects.requireNonNull(id, "id");
            text = Map.copyOf(text);
            Objects.requireNonNull(attribute, "attribute");
            Objects.requireNonNull(difficulty, "difficulty");
            circumstances = List.copyOf(circumstances);
        }

        private Stream<QuestPredicate> conditions() {
            return Stream.of(Stream.ofNullable(when), circumstances.stream().map(Attempts.Circumstance::when),
                    offence == null ? Stream.<QuestPredicate>empty() : Stream.ofNullable(offence.when())).flatMap(part -> part);
        }
    }

    /**
     * Why a way of trying strains the person also when it succeeds.
     *
     * @param why what the player reads about it, by language
     * @param when when it does, or null when it always does
     */
    record Offence(Map<String, TopicRules.Wording> why, QuestPredicate when) {
        /** Require the reason. */
        Offence {
            why = Map.copyOf(why);
        }
    }

    /**
     * Something the person wants.
     *
     * @param id identifier local to the contest
     * @param text what the character offers, by language
     * @param known whether the player knows the fact about the person that tells of it
     */
    record Want(String id, Map<String, TopicRules.Wording> text, QuestPredicate known) {
        /** Require everything. */
        Want {
            Objects.requireNonNull(id, "id");
            text = Map.copyOf(text);
            Objects.requireNonNull(known, "known");
        }
    }

    /**
     * One step the player can take now.
     *
     * @param id the approach or the want, by its ID in the contest
     * @param text what the character says, does or offers, by language
     * @param approach what is rolled, or null for a want
     * @param odds the figures it is rolled with, or null for a want
     * @param offence why it offends now, or null when it does not
     */
    record Option(String id, Map<String, TopicRules.Wording> text, Approach approach, Attempts.Odds odds, Offence offence) {
        /** Require figures exactly for an approach. */
        Option {
            Objects.requireNonNull(id, "id");
            if ((approach == null) != (odds == null) || approach == null && offence != null) {
                throw new IllegalArgumentException("a step is rolled or it is not");
            }
        }

        /** @return whether no dice could bring it off */
        boolean hopeless() {
            return odds != null && odds.figures().hopeless();
        }

        /** @return what the arithmetic needs of it; only for an approach */
        ContestRules.Approach rolled() {
            return new ContestRules.Approach(odds.figures(), offence != null);
        }
    }

    /**
     * A contest as the player finds it.
     *
     * @param contest its rules
     * @param round how often it was begun, this time included
     * @param standing how far it has come
     * @param options what can be tried now: first the approaches, then the wants, each in the author's order; never empty
     */
    record Open(Contest contest, int round, ContestRules.Standing standing, List<Option> options) {
        /** Require a contest that is not decided. */
        Open {
            Objects.requireNonNull(contest, "contest");
            options = List.copyOf(options);
            if (round < 1 || standing.result() != ContestRules.Result.OPEN || options.isEmpty()) {
                throw new IllegalArgumentException("a contest is not open");
            }
        }

        /**
         * @param step an approach or a want
         * @return what the player can do with it, or null when it is not offered now
         */
        Option option(String step) {
            return options.stream().filter(option -> option.id().equals(step)).findFirst().orElse(null);
        }

        /** @return the chance to win with the best choice at every step, as things are now */
        int percent() {
            return ContestRules.percent(standing, (int) options.stream().filter(option -> option.odds() == null).count(),
                    options.stream().filter(option -> option.odds() != null).map(Option::rolled).toList());
        }
    }

    /**
     * Read the validated contests of one NPC.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the NPC
     * @param npc local definition ID of the NPC, which owns the texts and the facts
     * @param declared its {@code contests} list
     * @return the contests in the author's order
     */
    static List<Contest> compile(CampaignPackSnapshot snapshot, CompiledPack pack, String npc, List<Map<?, ?>> declared) {
        var texts = pack.localization();
        var contests = new ArrayList<Contest>();
        for (Map<?, ?> contest : declared) {
            String id = (String) contest.get("id");
            String at = "/contests/" + id;
            var approaches = new ArrayList<Approach>();
            for (Map<?, ?> approach : Activities.entries(contest.get("approaches"))) {
                String field = at + "/approaches/" + approach.get("id");
                approaches.add(new Approach((String) approach.get("id"), TopicRules.wordings(texts, npc, field + "/text"),
                        (String) approach.get("attribute"), Attempts.skill(snapshot, pack, approach),
                        CheckRules.Difficulty.of((String) approach.get("difficulty")),
                        Attempts.circumstances(snapshot, pack, npc, field, approach), condition(snapshot, pack, approach),
                        approach.get("offends") instanceof Map<?, ?> offence
                                ? new Offence(TopicRules.wordings(texts, npc, field + "/offends/why"), condition(snapshot, pack, offence))
                                : null));
            }
            var wants = new ArrayList<Want>();
            for (Map<?, ?> want : Activities.entries(contest.get("wants"))) {
                wants.add(new Want((String) want.get("id"), TopicRules.wordings(texts, npc, at + "/wants/" + want.get("id") + "/text"),
                        QuestPredicate.compile(Map.of("knows", Map.of("of", npc, "fact", want.get("fact"))), snapshot, pack)));
            }
            contests.add(new Contest(snapshot.resolve(pack, npc, "npc").id(), id, TopicRules.wordings(texts, npc, at + "/name"),
                    TopicRules.wordings(texts, npc, at + "/opening"), condition(snapshot, pack, contest), approaches, wants,
                    TopicRules.wordings(texts, npc, at + "/success"), TopicRules.wordings(texts, npc, at + "/failure"),
                    Attempts.free(snapshot, pack, contest.get("effects")), Attempts.free(snapshot, pack, contest.get("setback")),
                    contest.get("againAfterDays") instanceof Number days ? days.intValue() : 1));
        }
        return List.copyOf(contests);
    }

    private static QuestPredicate condition(CampaignPackSnapshot snapshot, CompiledPack pack, Map<?, ?> owner) {
        return owner.get("when") == null ? null : QuestPredicate.compile(owner.get("when"), snapshot, pack);
    }

    /**
     * What a command names.
     *
     * @param contests contests of the person, or null for somebody who has none
     * @param id identifier local to the person
     * @return the contest, or null when it is none of theirs
     */
    static Contest named(List<Contest> contests, String id) {
        return contests == null ? null : contests.stream().filter(contest -> contest.id().equals(id)).findFirst().orElse(null);
    }

    /**
     * Work out from committed rows how a contest stands and what the player can try now. The caller has made sure that the person is
     * there and free, and that the attributes of the contest belong to the player's own vocabulary.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param contest the contest
     * @param catalog the campaign's pinned rules
     * @param now world time
     * @return the open contest, or null when it is won, was lost too recently, waits for its condition or offers nothing to try
     */
    static Open open(JdbcTemplate jdbc, UUID campaign, UUID player, Contest contest, CommandRuleCatalog catalog, long now) {
        var steps = steps(jdbc, campaign, player, contest);
        var last = steps.isEmpty() ? null : steps.getFirst();
        boolean fresh = last == null || last.result() == ContestRules.Result.LOST;
        if (last != null && (last.result() == ContestRules.Result.WON
                || fresh && WorldClock.read(now).day() < last.day() + contest.againAfterDays())) {
            return null;
        }
        var facts = QuestFacts.read(jdbc, campaign, player, catalog.quests(), catalog.conditions(), catalog.relationships());
        var sheet = Attempts.sheet(jdbc, campaign, player, catalog);
        if (sheet == null || contest.when() != null && !contest.when().test(facts)) {
            return null;
        }
        var met = new HashSet<String>();
        if (!fresh) {
            steps.stream().filter(step -> step.round() == last.round()).forEach(step -> met.add(step.id()));
        }
        var options = new ArrayList<Option>();
        for (Approach approach : contest.approaches()) {
            var odds = approach.when() == null || approach.when().test(facts) ? Attempts.odds(sheet, facts, approach) : null;
            if (odds != null) {
                var offence = approach.offence();
                options.add(new Option(approach.id(), approach.text(), approach, odds,
                        offence != null && (offence.when() == null || offence.when().test(facts)) ? offence : null));
            }
        }
        contest.wants().stream().filter(want -> !met.contains(want.id()) && want.known().test(facts))
                .forEach(want -> options.add(new Option(want.id(), want.text(), null, null, null)));
        return options.isEmpty() ? null : new Open(contest, last == null ? 1 : fresh ? last.round() + 1 : last.round(),
                fresh ? ContestRules.Standing.START : last.standing(), options);
    }

    /** One recorded step: which, in which round, how the contest stood after it and on which day of the campaign. */
    private record Recorded(String id, int round, ContestRules.Standing standing, long day) {
        private ContestRules.Result result() {
            return standing.result();
        }
    }

    /** The steps of the last round, the latest first, possibly with some of the round before. */
    private static List<Recorded> steps(JdbcTemplate jdbc, UUID campaign, UUID player, Contest contest) {
        return jdbc.query("select payload ->> 'stepId', (payload ->> 'round')::int, (payload ->> 'goal')::int, "
                + "(payload ->> 'pressure')::int, (payload ->> 'day')::bigint from campaign_event where campaign_id = ? and actor_id = ? "
                + "and event_type = 'CONTEST_STEP' and payload ->> 'contestId' = ? order by sequence desc limit ?",
                (row, index) -> new Recorded(row.getString(1), row.getInt(2), new ContestRules.Standing(row.getInt(3), row.getInt(4)),
                        row.getLong(5)), campaign, player, contest.key(), ContestRules.MAX_STEPS);
    }
}
