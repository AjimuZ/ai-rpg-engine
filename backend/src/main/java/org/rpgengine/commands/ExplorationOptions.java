package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestStore;
import org.rpgengine.rules.ContestRules;
import org.rpgengine.rules.RestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.Relationships;
import org.rpgengine.world.RomanceRules;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Read side of the exploration commands: moving, waiting, resting, speaking, promising something and ending a promise, arranging a
 * meeting, winning a person over, using an ability or an item, wearing and giving items, taking up or setting aside a quest, asking for
 * or ending a romance, and deciding in an open moment. It says what the player of one campaign could do now, and whether one such command
 * would be admitted. Like {@link EncounterOffers} it asks the command's own gates — the eligibility of {@link CommandSemantics} and the
 * rules of {@link CommandRules} — rather than a copy of them, so a listed destination or person is one that a submission on the same
 * committed state admits. {@code TRADE_ITEMS}, {@code LEARN_DRAFT} and {@code ENGAGE} are not listed here.
 *
 * <p>A destination, person, rest or quest the gates refuse is never named: a blocked route, a secret location, a concealed
 * actor and an undiscovered quest stay unconfirmed, as they do in a refusal. An ability the player has learned and an item the
 * player holds are listed even when they cannot be used now, with the reason, because the player already knows them. So is an
 * activity of this place that the player may do at another hour or once they can pay for it (P22.10-C). A place where somebody could be
 * met is listed even when that person would say no, because only asking tells (P22.10-D). A way to win a person over whose condition does
 * not hold is left out, and one that no dice could bring off is listed with that reason (P22.12-B). Of an open moment a choice whose
 * condition does not hold is left out, and one the player cannot pay for is listed with that reason (P22.11-B).
 *
 * <p>Nothing here writes, locks, draws or journals. Both methods run in the caller's transaction, which has already
 * authorized the campaign's scope, and describe the revision that transaction sees.
 */
public final class ExplorationOptions {
    /** Most learned abilities listed; a larger set lists the first ones by ID. */
    public static final int MAX_ABILITIES = 64;
    /** Most item stacks listed; a larger inventory lists the first ones by definition ID. */
    public static final int MAX_ITEMS = 256;
    /** Most quests listed; a longer list holds the first ones by ID. */
    public static final int MAX_QUESTS = 64;
    /** Most rests listed; a longer list holds the first ones by ID. */
    public static final int MAX_RESTS = 64;
    /** Most activities listed; a longer list holds the first ones by ID. */
    public static final int MAX_ACTIVITIES = 64;
    /** Most topics listed; a longer list holds the first ones by person and then in the author's order. */
    public static final int MAX_TOPICS = 64;
    /** Most open promises listed; a longer list holds the ones made first. */
    public static final int MAX_PROMISES = 64;
    /** Most places for a meeting listed; a longer list holds the first ones by person and then in the author's order. */
    public static final int MAX_MEETINGS = 64;
    /** Most contests listed; a longer list holds the first ones by person and then in the author's order. */
    public static final int MAX_CONTESTS = 32;
    /** Words of the probe that asks the gate about a promise; they are never said. */
    private static final String PROBE = "?";

    /** Static read helper with no state. */
    private ExplorationOptions() { }

    /**
     * A reachable location.
     *
     * @param destinationId canonical location ID
     * @param travelSeconds in-world seconds the move takes; zero for an instantaneous link
     */
    public record Destination(String destinationId, long travelSeconds) { }

    /**
     * An actor the player perceives, or the player itself.
     *
     * @param actorId actor identity
     * @param name display name
     */
    public record Person(UUID actorId, String name) { }

    /**
     * Something the player can ask a listed person about, and would learn from (P22.5-A).
     *
     * @param actorId the person
     * @param topicId topic ID local to that person's definition
     * @param ask the question the author wrote
     * @param locale language of the question, which is the pack's own where a translation is missing
     * @param deepens whether it is a scene that begins a new stage of the bond with the person, which happens once (P22.7-C)
     */
    public record Topic(UUID actorId, String topicId, String ask, String locale, boolean deepens) { }

    /**
     * That a listed person can be promised something now (P22.5-C). A promise on the character's word is always among it.
     *
     * @param actorId the person
     * @param comingBack whether coming back to them can be promised
     * @param quests listed quests whose completion can be promised, by ID
     * @param maxSeconds longest time the promise may set, or 0 when it can have none
     */
    public record Pledge(UUID actorId, boolean comingBack, List<String> quests, long maxSeconds) {
        /** Freeze the quests. */
        public Pledge {
            quests = List.copyOf(quests);
        }
    }

    /**
     * An open promise between the player and a listed person, which the two can end by agreement now (P22.5-C), or a debt the player
     * can pay now (P22.12-D2).
     *
     * @param commitmentId the promise
     * @param actorId the other person
     * @param owed whether the player owes it; otherwise the person does
     * @param words the exact words
     * @param locale their language
     * @param keepable whether the player can say now that it is kept, or pay it when it is a debt
     * @param debt whether it is a debt, which is paid and which nobody lets the player off
     */
    public record OpenPromise(UUID commitmentId, UUID actorId, boolean owed, String words, String locale, boolean keepable, boolean debt) {
    }

    /**
     * One part of one day a meeting can be proposed for (P22.10-D).
     *
     * @param day day of the campaign it begins on, from 1
     * @param partOfDay the part of the day to name in the command
     * @param name what the adventure calls that part
     * @param weekday what it calls the day, or null when its days have no names
     * @param startSeconds world time it begins at
     * @param endSeconds world time it ends at
     */
    public record Slot(long day, String partOfDay, Words name, Words weekday, long startSeconds, long endSeconds) { }

    /**
     * A place where a listed person can be asked to meet the player (P22.10-D). Whether they agree is not said.
     *
     * @param actorId the person
     * @param locationId canonical ID of the place
     * @param place its name
     * @param slots when, the next moment first; never empty
     */
    public record Meeting(UUID actorId, String locationId, Words place, List<Slot> slots) {
        /** Freeze the moments. */
        public Meeting {
            slots = List.copyOf(slots);
        }
    }

    /**
     * One thing the player can do now to win a person over (P22.12-B).
     *
     * @param stepId identifier to name in the command, local to the contest
     * @param text what the character says, does or offers
     * @param attempt what it would be rolled with, or null for something the person wants, which always helps
     * @param offends why it strains the person whether it helps or not, or null when it does not
     * @param blocked why it cannot be done now, or null when it can: {@code PREREQUISITE_UNMET} when no dice could bring it off
     */
    public record ContestStep(String stepId, Words text, Attempt attempt, Words offends, OperationAdmissionFailure.Kind blocked) { }

    /**
     * What the player can win a listed person over for, and how far it has come (P22.12-B).
     *
     * @param actorId the person
     * @param contestId identifier to name in the command, local to the person
     * @param name what is at stake
     * @param opening how the person faces the player
     * @param goal how far the player has come, below {@code goalMax}
     * @param goalMax how far it takes to win
     * @param pressure how strained the person is, below {@code pressureMax}
     * @param pressureMax how much strain loses it
     * @param percent how many contests out of a hundred are won from here with the best step every time, as things are now
     * @param steps what can be tried now: first what is rolled, then what the person wants, each in the author's order; never empty
     */
    public record Contest(UUID actorId, String contestId, Words name, Words opening, int goal, int goalMax, int pressure, int pressureMax,
            int percent, List<ContestStep> steps) {
        /** Freeze the steps. */
        public Contest {
            steps = List.copyOf(steps);
        }
    }

    /**
     * An amount of one resource: what an ability charges, or what a rest restores.
     *
     * @param resourceKey resource key of the pack that declares the ability or the rest
     * @param amount units, at least one
     */
    public record Cost(String resourceKey, int amount) { }

    /**
     * A learned ability.
     *
     * @param abilityId canonical ability ID
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets one use of a {@code multiple} ability is admitted with
     * @param costs costs by resource key order
     * @param blocked why it cannot be used now whoever is present, or null when it can: the refusal of a use on the player
     *        alone, so a missing target never blocks it
     */
    public record Ability(String abilityId, String targetPolicy, int maxTargets, List<Cost> costs,
            OperationAdmissionFailure.Kind blocked) {
        /** Freeze the costs. */
        public Ability {
            costs = List.copyOf(costs);
        }
    }

    /**
     * The use contract of an item.
     *
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets a {@code multiple} use is admitted with
     * @param consumes whether one unit is used up
     * @param blocked why it cannot be used now whoever is present, or null; decided like {@link Ability#blocked}
     */
    public record Use(String targetPolicy, int maxTargets, boolean consumes, OperationAdmissionFailure.Kind blocked) { }

    /**
     * That an item can be worn. The change it allows is the opposite of its present state: a worn item is taken off, another
     * one is put on.
     *
     * @param blocked why that change is refused now, such as a full slot, or null
     */
    public record Wear(OperationAdmissionFailure.Kind blocked) { }

    /**
     * One stack the player holds.
     *
     * @param itemInstanceId stack identity
     * @param definitionId canonical item ID
     * @param quantity units held
     * @param worn whether it is worn
     * @param use its use, or null for an item without one
     * @param wear its wearing, or null for an item that no slot takes
     * @param giveable whether all of it could be given to a listed person now
     */
    public record Item(UUID itemInstanceId, String definitionId, int quantity, boolean worn, Use use, Wear wear,
            boolean giveable) { }

    /**
     * A rest the player can take here and now.
     *
     * @param restId canonical policy ID
     * @param seconds in-world seconds of an uninterrupted rest
     * @param interruptionPercent chance, 0..99, that it is interrupted, which halves its length and what it restores
     * @param restores units an uninterrupted rest restores at most, by resource key order; empty for one that only ends conditions
     */
    public record Rest(String restId, long seconds, int interruptionPercent, List<Cost> restores) {
        /** Freeze the restored amounts. */
        public Rest {
            restores = List.copyOf(restores);
        }
    }

    /**
     * Words of the author and their language, which is the pack's own where a translation is missing.
     *
     * @param text the words
     * @param locale their language
     */
    public record Words(String text, String locale) { }

    /**
     * Units of one item.
     *
     * @param definitionId canonical item ID
     * @param quantity units, at least one
     */
    public record Units(String definitionId, int quantity) { }

    /**
     * How often an activity can be done.
     *
     * @param times how often in all
     * @param every {@code day} or {@code campaign}
     * @param left times left for now, 0 when it was done as often as it can be
     */
    public record Limit(int times, String every, int left) { }

    /**
     * Something that helps or hinders an attempt now.
     *
     * @param why what the player reads about it
     * @param amount what it adds, negative when it hinders
     */
    public record Circumstance(Words why, int amount) { }

    /**
     * What an attempt would be rolled with now (P22.12-A): two ten-sided dice and the bonus against the score.
     *
     * @param attributeKey attribute that counts, a key of the player's own attributes
     * @param attribute its value now
     * @param skillId canonical ID of the skill that counts, or null
     * @param rank its rank, zero without a skill or untrained
     * @param circumstances what helps or hinders now
     * @param difficulty how hard it is, as the pack spells it
     * @param score the total it has to reach
     * @param bonus what is added to the dice, with the circumstances held within their cap
     * @param percent how many attempts out of a hundred succeed; at 100 it takes no roll to succeed
     */
    public record Attempt(String attributeKey, int attribute, String skillId, int rank, List<Circumstance> circumstances,
            String difficulty, int score, int bonus, int percent) {
        /** Freeze the circumstances. */
        public Attempt {
            circumstances = List.copyOf(circumstances);
        }
    }

    /**
     * Something the player can spend time on here (P22.10-C).
     *
     * @param activityId canonical activity ID
     * @param name what it is called
     * @param description what the character does, or null
     * @param seconds in-world seconds it lasts
     * @param costs resource costs by key order
     * @param items what it uses up, by item ID
     * @param partsOfDay names of the parts of the day it can begin in, or none when it can always begin
     * @param weekdays names of the days it can begin on, or none when it can begin on every day
     * @param limit how often it can be done, or null without a limit
     * @param attempt what it would be rolled with, or null when it cannot fail
     * @param finds whether there is something new to find out by it, or null when it is not about finding anything out (P22.12-C)
     * @param blocked why it cannot be done now, or null when it can: {@code ACTIVITY_CLOSED}, {@code PREREQUISITE_UNMET} when no dice
     *        could bring it off, or {@code RESOURCE_INSUFFICIENT}
     */
    public record Activity(String activityId, Words name, Words description, long seconds, List<Cost> costs, List<Units> items,
            List<Words> partsOfDay, List<Words> weekdays, Limit limit, Attempt attempt, Boolean finds,
            OperationAdmissionFailure.Kind blocked) {
        /** Freeze the lists. */
        public Activity {
            costs = List.copyOf(costs);
            items = List.copyOf(items);
            partsOfDay = List.copyOf(partsOfDay);
            weekdays = List.copyOf(weekdays);
        }
    }

    /**
     * One thing the player can decide in the open moment (P22.11-B).
     *
     * @param choiceId identifier local to the moment
     * @param text what the player chooses
     * @param costs resource costs by key order
     * @param items what it uses up, by item ID
     * @param blocked why it cannot be chosen now, or null when it can: {@code RESOURCE_INSUFFICIENT}
     */
    public record Choice(String choiceId, Words text, List<Cost> costs, List<Units> items, OperationAdmissionFailure.Kind blocked) {
        /** Freeze the lists. */
        public Choice {
            costs = List.copyOf(costs);
            items = List.copyOf(items);
        }
    }

    /**
     * The authored moment that waits for the player's decision (P22.11-B). What follows from a choice is only told when it is made.
     *
     * @param momentId canonical moment ID
     * @param name what it is called
     * @param opening what the player read when it began
     * @param left how many commands the player has for the decision, itself included; at least one
     * @param choices what the player can decide, in the author's order; never empty
     */
    public record Moment(String momentId, Words name, Words opening, int left, List<Choice> choices) {
        /** Freeze the choices. */
        public Moment {
            choices = List.copyOf(choices);
        }
    }

    /** What the player can do with a quest: exactly one step fits each status that has one. */
    public enum QuestStep {
        /** Take up an available quest. */
        ACCEPT("accept"),
        /** Set an active quest aside. */
        SUSPEND("suspend"),
        /** Take up a suspended quest again. */
        RESUME("resume");

        private final String wire;

        /** @param wire public spelling */
        QuestStep(String wire) {
            this.wire = wire;
        }

        /** @return the public spelling */
        public String wire() {
            return wire;
        }

        /** @return the command that takes this step */
        TypedCommand command(String quest) {
            return switch (this) {
                case ACCEPT -> new TypedCommand.AcceptQuest(quest);
                case SUSPEND -> new TypedCommand.SuspendQuest(quest);
                case RESUME -> new TypedCommand.ResumeQuest(quest);
            };
        }
    }

    /**
     * What the player can ask or end with one person in matters of love (P22.7-D). Somebody who has said no, or whose answer was "not
     * yet" today, is not asked again; a person with nothing to ask or to end is absent.
     *
     * @param actorId the person, who is elsewhere when only an ending is possible
     * @param name what the player calls them
     * @param standing what the two are or were to each other as far as the player knows, or null before anything happened
     * @param ask the step that can be asked for now, or null
     * @param endable whether the player can step back
     */
    public record Courtship(UUID actorId, String name, String standing, RomanceRules.Step ask, boolean endable) { }

    /**
     * Romance in a campaign whose content has somebody who can be interested.
     *
     * @param settings what the player allows
     * @param people with whom something can be asked or ended now; none while the player has it turned off
     */
    public record Romance(Romances.Settings settings, List<Courtship> people) {
        /** Freeze the people. */
        public Romance {
            people = List.copyOf(people);
        }
    }

    /** A known quest and the one step the player can take with it now. */
    public record Quest(String questId, QuestStep step) { }

    /**
     * What the player could do.
     *
     * @param self the acting player
     * @param location the player's current location ID, or null when the save records none
     * @param destinations locations one move reaches, by ID
     * @param people co-present actors the player perceives, by identity; empty when they cannot be decided safely
     * @param topics what those people can be asked about, in their order and the author's, at most {@link #MAX_TOPICS}
     * @param pledges what those people can be promised, in their order; somebody who can be promised nothing now is absent
     * @param promises open promises with those people, in the order they were made, at most {@link #MAX_PROMISES}
     * @param meetings where and when those people can be asked to meet the player, in their order and the author's, at most
     *        {@link #MAX_MEETINGS}
     * @param contests what those people can be won over for, in their order and the author's, at most {@link #MAX_CONTESTS}
     * @param abilities learned abilities the pinned content still defines, by ID, at most {@link #MAX_ABILITIES}
     * @param items held stacks the pinned content still defines, by definition ID, at most {@link #MAX_ITEMS}
     * @param quests known quests with their next step, by ID, at most {@link #MAX_QUESTS}
     * @param rests rests that can be taken here, by ID, at most {@link #MAX_RESTS}
     * @param activities what the player can spend time on here, by ID, at most {@link #MAX_ACTIVITIES}
     * @param maxWaitSeconds longest legal wait, or 0 when the world clock has reached its end; the wait rule's limit, shortened to what
     *        is left of the bounded clock
     * @param romance what the player allows and can ask, or null when nobody in the content can be interested
     * @param moment the moment that waits for a decision, or null when none does
     */
    public record Options(Person self, String location, List<Destination> destinations, List<Person> people,
            List<Topic> topics, List<Pledge> pledges, List<OpenPromise> promises, List<Meeting> meetings, List<Contest> contests,
            List<Ability> abilities, List<Item> items, List<Quest> quests, List<Rest> rests, List<Activity> activities,
            long maxWaitSeconds, Romance romance, Moment moment) {
        /** Freeze the lists. */
        public Options {
            destinations = List.copyOf(destinations);
            people = List.copyOf(people);
            topics = List.copyOf(topics);
            pledges = List.copyOf(pledges);
            promises = List.copyOf(promises);
            meetings = List.copyOf(meetings);
            contests = List.copyOf(contests);
            abilities = List.copyOf(abilities);
            items = List.copyOf(items);
            quests = List.copyOf(quests);
            rests = List.copyOf(rests);
            activities = List.copyOf(activities);
        }
    }

    /**
     * Result of {@link #read}; exactly one component is present.
     *
     * @param options what the player could do
     * @param unavailable why nothing can be offered: the player may not act in exploration now, or the pinned content that
     *        names places and abilities is unavailable
     */
    public record Reading(Options options, OperationAdmissionFailure.Kind unavailable) {
        /** Require exactly one component. */
        public Reading {
            if ((options == null) == (unavailable == null)) {
                throw new IllegalArgumentException("a reading holds either options or the reason there are none");
            }
        }
    }

    /**
     * List what the campaign's player could do now.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @param content the campaign's pinned catalog, loaded before the caller's transaction by
     *        {@link CommandRuleCatalogs#pinned}
     * @return the options, or why there are none
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Reading read(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        if (content.paused()) {
            return new Reading(null, OperationAdmissionFailure.Kind.DEPENDENCIES_MISSING);
        }
        var explorer = CommandSemantics.exploration(jdbc, campaign);
        if (explorer.refusal() != null) {
            return new Reading(null, explorer.refusal());
        }
        CommandRuleCatalog catalog;
        try {
            catalog = content.require(jdbc.queryForObject("select content_revision_id from campaign where id = ?",
                    UUID.class, campaign));
        } catch (OperationAdmissionFailure unusable) {
            // Speech and waiting may still be admitted without definitions, but nothing could be named safely.
            return new Reading(null, unusable.kind());
        }
        UUID player = explorer.player();
        var row = jdbc.queryForObject("select display_name, location_id from actor where campaign_id = ? and id = ?",
                (result, index) -> new String[] {result.getString(1), result.getString(2)}, campaign, player);
        String location = row[1];
        var people = people(jdbc, campaign, player, content);
        var quests = quests(jdbc, campaign, player, content, catalog);
        var open = Promises.open(jdbc, campaign, player);
        long now = now(jdbc, campaign);
        return new Reading(new Options(new Person(player, row[0]), location,
                destinations(jdbc, campaign, player, content, catalog, location), people,
                topics(jdbc, campaign, player, catalog, people, now), pledges(jdbc, campaign, player, content, people, quests, open, now),
                promises(jdbc, campaign, player, content, people, open),
                meetings(jdbc, campaign, player, content, catalog, people, now),
                contests(jdbc, campaign, player, content, catalog, people, now), abilities(jdbc, campaign, player, content, catalog),
                items(jdbc, campaign, player, content, catalog, people), quests, rests(jdbc, campaign, player, content, catalog),
                activities(jdbc, campaign, player, content, catalog, location, now),
                Math.max(0, Math.min(WorldClock.MAX_WAIT_SECONDS, WorldClock.END_SECONDS - now)),
                romance(jdbc, campaign, player, content, catalog, people, now), moment(jdbc, campaign, player, content, catalog)), null);
    }

    /**
     * Whether one exploration command would be admitted on the state the caller's transaction sees. It checks eligibility and
     * the command's rules, not the request identity, the expected revision or the campaign's lease, which belong to admission.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @param content the campaign's pinned catalog, as for {@link #read}
     * @param command a non-tactical command
     * @return the category admission would refuse it with, or empty when it would be admitted
     * @throws IllegalArgumentException for a tactical command, which belongs to a fight
     */
    public static Optional<OperationAdmissionFailure.Kind> refusal(JdbcTemplate jdbc, UUID campaign,
            CommandRuleCatalogs.Content content, TypedCommand command) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        if (Objects.requireNonNull(command, "command") instanceof TypedCommand.Tactical) {
            throw new IllegalArgumentException("a tactical command is not an exploration option");
        }
        if (content.paused()) {
            return Optional.of(OperationAdmissionFailure.Kind.DEPENDENCIES_MISSING);
        }
        var explorer = CommandSemantics.exploration(jdbc, campaign);
        return explorer.refusal() != null ? Optional.of(explorer.refusal())
                : gate(jdbc, campaign, explorer.player(), content, command);
    }

    /** Ask the admission rules themselves, for a player whose eligibility was already checked. */
    private static Optional<OperationAdmissionFailure.Kind> gate(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, TypedCommand command) {
        try {
            CommandRules.require(jdbc, campaign, player, command, content);
            return Optional.empty();
        } catch (OperationAdmissionFailure refused) {
            return Optional.of(refused.kind());
        }
    }

    /** Locations an authored link reaches and the move rule admits; a refused one is left out without a reason. */
    private static List<Destination> destinations(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, CommandRuleCatalog catalog, String location) {
        var origin = location == null ? null : catalog.locations().get(location);
        if (origin == null) {
            return List.of();
        }
        var reachable = new ArrayList<Destination>();
        for (String link : new TreeSet<>(origin.accessibleLinks())) {
            if (gate(jdbc, campaign, player, content, new TypedCommand.Move(link)).isEmpty()) {
                reachable.add(new Destination(link, origin.travelSeconds(link)));
            }
        }
        return reachable;
    }

    /** What the player calls the co-present actors it perceives, by the rule that also decides who can be spoken to. */
    private static List<Person> people(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content) {
        var perceived = CommandRules.perceived(jdbc, campaign, player, content);
        if (perceived == null || perceived.actors().isEmpty()) {
            return List.of();
        }
        var names = KnownNames.of(jdbc, campaign, player, perceived.actors());
        return perceived.actors().stream().map(actor -> new Person(actor, names.get(actor))).toList();
    }

    /**
     * Topics of the listed people that are available and still teach something. The condition is the one the rule gate tests, read
     * once for all of them; a topic whose facts and names the player knows, or a question about rumors to somebody who heard nothing new, is
     * left out, although asking would be admitted. A scene that begins a stage of the bond is listed while it can be played (P22.7-B).
     */
    private static List<Topic> topics(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog,
            List<Person> people, long now) {
        if (catalog.topics().isEmpty() || people.isEmpty()) {
            return List.of();
        }
        var origins = origins(jdbc, campaign, people.stream().map(Person::actorId).toList());
        var facts = QuestFacts.read(jdbc, campaign, player, catalog.quests(), catalog.conditions(), catalog.relationships());
        var pending = Lives.pending(jdbc, campaign, catalog);
        record Asked(UUID person, TopicRules.Topic topic) { }
        var asked = new ArrayList<Asked>();
        for (Person person : people) {
            var rules = origins.containsKey(person.actorId()) ? catalog.topics().get(origins.get(person.actorId())) : null;
            if (rules != null) {
                rules.topics().stream().filter(topic -> topic.available(facts, pending) && (topic.deepens() == null
                        || Relationships.ready(jdbc, campaign, catalog.relationships().get(origins.get(person.actorId())),
                                person.actorId(), player, topic.deepens().id(), now)))
                        .forEach(topic -> asked.add(new Asked(person.actorId(), topic)));
            }
        }
        var held = Lessons.held(jdbc, campaign, player, asked.stream().flatMap(entry -> entry.topic().facts().stream()).toList());
        var gossips = asked.stream().anyMatch(entry -> entry.topic().rumors()) ? Lessons.gossips(jdbc, campaign, player,
                people.stream().map(Person::actorId).toList(), catalog) : java.util.Set.<UUID>of();
        var strangers = KnownNames.unknown(jdbc, campaign, player,
                asked.stream().flatMap(entry -> entry.topic().names().stream()).toList());
        String locale = Lessons.locale(jdbc, campaign);
        return asked.stream().filter(entry -> entry.topic().rumors() ? gossips.contains(entry.person())
                : entry.topic().deepens() != null || entry.topic().names().stream().anyMatch(strangers::contains)
                        || entry.topic().facts().stream()
                        .filter(fact -> !pending.contains(fact.ref())).map(fact -> held.get(fact.ref()))
                        .anyMatch(fact -> fact == null || !fact.known())).limit(MAX_TOPICS).map(entry -> {
                    var ask = entry.topic().ask().get(locale);
                    return new Topic(entry.person(), entry.topic().id(), ask.text(), ask.locale(), entry.topic().deepens() != null);
                }).toList();
    }

    /**
     * What the listed people can be promised. {@link Promises#room} is the gate's own condition, read once for all of them; the gate
     * itself answers for coming back, which also depends on whether the person travels along. A listed quest is one the player knows and
     * has not ended, which is what the gate asks of a promise about it.
     */
    private static List<Pledge> pledges(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            List<Person> people, List<Quest> quests, List<Promises.Open> open, long now) {
        var comingBack = new TypedCommand.Promise(TypedCommand.Promise.Kept.RETURN, null, null);
        return people.stream().map(Person::actorId).filter(person -> Promises.room(open, player, person, null))
                .map(person -> new Pledge(person, gate(jdbc, campaign, player, content,
                        new TypedCommand.Speak(person, PROBE, null, comingBack)).isEmpty(),
                        quests.stream().map(Quest::questId).filter(quest -> Promises.room(open, player, person, Promises.subject(
                                new TypedCommand.Promise(TypedCommand.Promise.Kept.QUEST, quest, null), person))).toList(),
                        Promises.longestTime(now))).toList();
    }

    /**
     * Open promises with the listed people that the gate lets them end, and debts it lets the player pay. One whose time is over is left
     * out until it is settled, and so is a debt while the player holds too little.
     */
    private static List<OpenPromise> promises(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, List<Person> people, List<Promises.Open> open) {
        var here = people.stream().map(Person::actorId).toList();
        return open.stream().filter(promise -> here.contains(promise.other(player))).limit(MAX_PROMISES)
                .filter(promise -> promise.debt() != null
                        || gate(jdbc, campaign, player, content, new TypedCommand.ReleasePromise(promise.id())).isEmpty())
                .map(promise -> new OpenPromise(promise.id(), promise.other(player), promise.debtor().equals(player),
                        promise.terms(), promise.locale(), gate(jdbc, campaign, player, content,
                                new TypedCommand.KeepPromise(promise.id())).isEmpty(), promise.debt() != null))
                .filter(promise -> promise.keepable() || !promise.debt()).toList();
    }

    /**
     * Where and when the listed people can be asked to meet the player. The gate answers for the first moment of a place; the others
     * differ from it only in the time, which {@link Meetings#slots} has already decided.
     */
    private static List<Meeting> meetings(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog, List<Person> people, long now) {
        var listed = new ArrayList<Meeting>();
        if (catalog.meetings().isEmpty() || people.isEmpty()) {
            return listed;
        }
        String locale = Lessons.locale(jdbc, campaign);
        var origins = origins(jdbc, campaign, people.stream().map(Person::actorId).toList());
        for (Person person : people) {
            var places = origins.containsKey(person.actorId()) ? catalog.meetings().get(origins.get(person.actorId())) : null;
            if (places == null) {
                continue;
            }
            for (Meetings.Place place : places) {
                var slots = Meetings.slots(place.hours(), now);
                if (listed.size() == MAX_MEETINGS || slots.isEmpty() || gate(jdbc, campaign, player, content,
                        new TypedCommand.ArrangeMeeting(person.actorId(), place.location(), slots.getFirst().day(),
                                slots.getFirst().part().id())).isPresent()) {
                    continue;
                }
                listed.add(new Meeting(person.actorId(), place.location(), words(place.label(locale)), slots.stream()
                        .map(slot -> new Slot(slot.day(), slot.part().id(), words(slot.part().name().in(locale)),
                                slot.weekday() == null ? null : words(slot.weekday().name().in(locale)), slot.from(), slot.until()))
                        .toList()));
            }
        }
        return listed;
    }

    /**
     * What the listed people can be won over for now, with the figures of every step. {@link Contests#open} decides what is offered and
     * the gate has the last word; a step that no dice could bring off is listed with that reason.
     */
    private static List<Contest> contests(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog, List<Person> people, long now) {
        var listed = new ArrayList<Contest>();
        if (catalog.contests().isEmpty() || people.isEmpty()) {
            return listed;
        }
        String locale = Lessons.locale(jdbc, campaign);
        var origins = origins(jdbc, campaign, people.stream().map(Person::actorId).toList());
        for (Person person : people) {
            var rules = origins.containsKey(person.actorId()) ? catalog.contests().get(origins.get(person.actorId())) : null;
            if (rules == null) {
                continue;
            }
            for (Contests.Contest rule : rules) {
                var open = listed.size() == MAX_CONTESTS ? null : Contests.open(jdbc, campaign, player, rule, catalog, now);
                if (open == null) {
                    continue;
                }
                // Every step of a contest gets the same answer, but for one that is beyond the character.
                var refusal = gate(jdbc, campaign, player, content, new TypedCommand.ContestStep(person.actorId(), rule.id(),
                        open.options().getFirst().id())).orElse(null);
                if (refusal != null && refusal != OperationAdmissionFailure.Kind.PREREQUISITE_UNMET) {
                    continue;
                }
                listed.add(new Contest(person.actorId(), rule.id(), words(rule.name().get(locale)), words(rule.opening().get(locale)),
                        open.standing().goal(), ContestRules.GOAL, open.standing().pressure(), ContestRules.PRESSURE, open.percent(),
                        open.options().stream().map(option -> new ContestStep(option.id(), words(option.text().get(locale)),
                                option.odds() == null ? null : attempt(option.approach(), option.odds(), locale),
                                option.offence() == null ? null : words(option.offence().why().get(locale)),
                                option.hopeless() ? OperationAdmissionFailure.Kind.PREREQUISITE_UNMET : null)).toList()));
            }
        }
        return listed;
    }

    /** The definitions people of a campaign were made from, by actor; whoever has none is absent. */
    private static Map<UUID, String> origins(JdbcTemplate jdbc, UUID campaign, Collection<UUID> people) {
        var origins = new HashMap<UUID, String>();
        jdbc.query("select id, definition_id from actor where campaign_id = ? and id = any(?) and definition_id is not null", row -> {
            origins.put(row.getObject(1, UUID.class), row.getString(2));
        }, campaign, people.toArray(UUID[]::new));
        return origins;
    }

    /**
     * Whom the player can ask for a step of a romance, among the listed people, and with whom they can end one, wherever that person is.
     * The gate answers both. Nothing is said about somebody the author wrote as not interested: until they are asked, the question is
     * offered like to anybody else.
     */
    private static Romance romance(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog, List<Person> people, long now) {
        if (!Romances.offered(catalog.relationships())) {
            return null;
        }
        var settings = Romances.settings(jdbc, campaign);
        if (!settings.on()) {
            return new Romance(settings, List.of());
        }
        var here = people.stream().map(Person::actorId).toList();
        var known = new java.util.LinkedHashSet<>(here);
        // Whoever once agreed to a step; the gate leaves out those with whom it is over.
        jdbc.query("select distinct payload ->> 'counterpartyActorId' from campaign_event where campaign_id = ? and event_type = "
                + "'ROMANCE_ANSWERED' and payload ->> 'answer' = 'yes' and payload ->> 'actorId' = ? order by 1", row -> {
                    known.add(UUID.fromString(row.getString(1)));
                }, campaign, player.toString());
        if (known.isEmpty()) {
            return new Romance(settings, List.of());
        }
        var origins = origins(jdbc, campaign, known);
        var names = KnownNames.of(jdbc, campaign, player, known);
        var listed = new ArrayList<Courtship>();
        for (UUID person : known) {
            var rules = origins.containsKey(person) ? catalog.relationships().get(origins.get(person)) : null;
            if (rules == null || rules.romance() == null) {
                continue;
            }
            var standing = Bonds.seen(jdbc, campaign, player, person, rules);
            var next = here.contains(person) ? standing.open(settings, now) : null;
            boolean asks = next != null && gate(jdbc, campaign, player, content, new TypedCommand.AskRomance(person, next)).isEmpty();
            boolean ends = gate(jdbc, campaign, player, content, new TypedCommand.EndRomance(person)).isEmpty();
            if (asks || ends) {
                listed.add(new Courtship(person, names.get(person), standing.token(), asks ? next : null, ends));
            }
        }
        return new Romance(settings, listed);
    }

    /**
     * Learned abilities with their costs and, for one that cannot be used, the reason. The probe names the player as the only
     * target: the player always perceives itself, so what remains is the ability's own prerequisites, costs and effects.
     */
    private static List<Ability> abilities(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, CommandRuleCatalog catalog) {
        // Byte order, so the list does not depend on the database's collation.
        var learned = jdbc.queryForList("select definition_id from learned_ability where campaign_id = ? and actor_id = ? "
                + "order by definition_id collate \"C\" limit ?", String.class, campaign, player, MAX_ABILITIES);
        var listed = new ArrayList<Ability>();
        for (String id : learned) {
            var ability = catalog.abilities().get(id);
            if (ability == null) {
                continue;
            }
            var costs = new ArrayList<Cost>();
            new TreeMap<>(ability.costs()).forEach((key, amount) -> {
                if (amount > 0) {
                    costs.add(new Cost(key, amount));
                }
            });
            listed.add(new Ability(id, ability.targetPolicy(), reach(ability), costs, gate(jdbc, campaign, player, content,
                    new TypedCommand.UseAbility(id, probe(ability.targetPolicy(), player))).orElse(null)));
        }
        return listed;
    }

    /**
     * Most explicit targets one use is admitted with: the authored limit, or fewer when the units created for each target would
     * exceed what one operation may create. At least one, so a use that creates too much for anybody is explained by its refusal.
     */
    static int reach(CommandRuleCatalog.Ability contract) {
        int created = EffectProgram.maxCreatedUnits(contract.effects());
        return created == 0 ? contract.maxTargets()
                : Math.min(contract.maxTargets(), Math.max(1, CommandRules.MAX_CREATED_UNITS / created));
    }

    /** Targets of a use that only the use itself can refuse: nobody for a use on oneself, else the player alone. */
    private static List<UUID> probe(String targetPolicy, UUID player) {
        return targetPolicy.equals("self") ? List.of() : List.of(player);
    }

    /**
     * Held stacks with what can be done with each. Every answer is the gate's own: the use on the player as for abilities, the
     * one change of wearing that fits the present state, and a gift of the whole stack to the first person listed. Everybody
     * listed is perceived, so a gift that one of them can receive can go to any of them.
     */
    private static List<Item> items(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog, List<Person> people) {
        record Held(UUID id, String definition, int quantity, boolean worn) { }
        var held = jdbc.query("select i.id, i.definition_id, i.quantity, exists(select 1 from equipment_assignment e "
                + "where e.campaign_id = i.campaign_id and e.item_instance_id = i.id) from item_instance i "
                + "where i.campaign_id = ? and i.actor_id = ? order by i.definition_id collate \"C\", i.id limit ?",
                (row, index) -> new Held(row.getObject(1, UUID.class), row.getString(2), row.getInt(3), row.getBoolean(4)),
                campaign, player, MAX_ITEMS);
        var listed = new ArrayList<Item>();
        for (Held stack : held) {
            var rule = catalog.items().get(stack.definition());
            var facts = catalog.characters().items().get(stack.definition());
            if (rule == null || facts == null) {
                continue;
            }
            Use use = null;
            if (rule.use() != null) {
                var contract = rule.use().contract();
                use = new Use(contract.targetPolicy(), reach(contract), rule.use().consumes(), gate(jdbc, campaign,
                        player, content, new TypedCommand.UseItem(stack.id(), probe(contract.targetPolicy(), player)))
                        .orElse(null));
            }
            Wear wear = facts.gear().slot() == null ? null : new Wear(gate(jdbc, campaign, player, content, stack.worn()
                    ? new TypedCommand.UnequipItem(stack.id()) : new TypedCommand.EquipItem(stack.id())).orElse(null));
            boolean giveable = !people.isEmpty() && gate(jdbc, campaign, player, content, new TypedCommand.TransferItem(
                    stack.id(), people.getFirst().actorId(), stack.quantity())).isEmpty();
            listed.add(new Item(stack.id(), stack.definition(), stack.quantity(), stack.worn(), use, wear, giveable));
        }
        return listed;
    }

    /**
     * Quests with a step the gate admits. The stored status only chooses which of the three commands to ask about; the gate
     * still refuses a secret quest, which is then left out like an undiscovered one.
     */
    private static List<Quest> quests(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog) {
        var states = QuestStore.read(jdbc, campaign, player).states();
        var listed = new ArrayList<Quest>();
        for (var quest : catalog.quests().quests().values()) {
            var stored = states.get(quest.id());
            QuestStep step = switch (stored == null ? quest.initial() : stored.status()) {
                case AVAILABLE -> QuestStep.ACCEPT;
                case ACTIVE -> QuestStep.SUSPEND;
                case SUSPENDED -> QuestStep.RESUME;
                case UNDISCOVERED, COMPLETED, FAILED -> null;
            };
            if (step == null || gate(jdbc, campaign, player, content, step.command(quest.id())).isPresent()) {
                continue;
            }
            listed.add(new Quest(quest.id(), step));
            if (listed.size() == MAX_QUESTS) {
                break;
            }
        }
        return listed;
    }

    /** Rest policies the gate admits here; one that needs another place or no longer fits the clock is left out. */
    private static List<Rest> rests(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog) {
        var listed = new ArrayList<Rest>();
        for (var entry : new TreeMap<>(catalog.rests()).entrySet()) {
            if (gate(jdbc, campaign, player, content, new TypedCommand.Rest(entry.getKey())).isPresent()) {
                continue;
            }
            var policy = entry.getValue();
            listed.add(new Rest(entry.getKey(), RestRules.elapsedSeconds(policy, false), policy.interruptionPercent(),
                    policy.restores().entrySet().stream().map(gain -> new Cost(gain.getKey(), gain.getValue())).toList()));
            if (listed.size() == MAX_RESTS) {
                break;
            }
        }
        return listed;
    }

    /**
     * Activities of this place the player is offered. One that begins at other hours, was done as often as it can be, is beyond the
     * character or asks for more than the player has is listed with that reason; one whose condition is not met, or that the engine
     * cannot carry out, is left out.
     */
    private static List<Activity> activities(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog, String location, long now) {
        var listed = new ArrayList<Activity>();
        if (location == null || catalog.activities().isEmpty()) {
            return listed;
        }
        String locale = Lessons.locale(jdbc, campaign);
        for (var entry : new TreeMap<>(catalog.activities()).entrySet()) {
            var activity = entry.getValue();
            if (!activity.at(location, catalog.locations().get(location))) {
                continue;
            }
            var refusal = gate(jdbc, campaign, player, content, new TypedCommand.DoActivity(entry.getKey())).orElse(null);
            if (refusal != null && refusal != OperationAdmissionFailure.Kind.ACTIVITY_CLOSED
                    && refusal != OperationAdmissionFailure.Kind.PREREQUISITE_UNMET
                    && refusal != OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT) {
                continue;
            }
            var limit = activity.limit();
            var check = activity.check();
            listed.add(new Activity(entry.getKey(), words(activity.name().get(locale)),
                    activity.description().isEmpty() ? null : words(activity.description().get(locale)), activity.seconds(),
                    costs(activity.contract()), units(activity.items()),
                    activity.hours().partNames().stream().map(name -> words(name.in(locale))).toList(),
                    activity.hours().weekdayNames().stream().map(name -> words(name.in(locale))).toList(),
                    limit == null ? null : new Limit(limit.times(), limit.every().token(),
                            Activities.left(jdbc, campaign, player, entry.getKey(), limit, now)),
                    check == null ? null : attempt(check, Attempts.read(jdbc, campaign, player, check, catalog), locale),
                    activity.reveals().isEmpty() ? null : !Lessons.known(jdbc, campaign, player, activity.reveals(), catalog).isEmpty(),
                    refusal));
            if (listed.size() == MAX_ACTIVITIES) {
                break;
            }
        }
        return listed;
    }

    /** What something would be rolled with; the caller left out what has no figures. */
    private static Attempt attempt(Attempts.Rolled check, Attempts.Odds odds, String locale) {
        var figures = odds.figures();
        return new Attempt(check.attribute(), figures.attribute(), check.skill(), figures.rank(), odds.counting().stream()
                .map(counting -> new Circumstance(words(counting.why().get(locale)), counting.amount())).toList(),
                figures.difficulty().token(), figures.difficulty().score(), figures.bonus(), figures.percent());
    }

    /**
     * The open moment with the choices the gate admits, and those the player only cannot pay for. Any other refusal leaves a choice out,
     * so the page does not hint at a condition.
     */
    private static Moment moment(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content,
            CommandRuleCatalog catalog) {
        var open = Moments.open(jdbc, campaign, player, catalog);
        if (open == null) {
            return null;
        }
        var moment = catalog.moments().get(open.id());
        String locale = Lessons.locale(jdbc, campaign);
        var choices = new ArrayList<Choice>();
        for (Moments.Choice choice : moment.choices()) {
            var refusal = gate(jdbc, campaign, player, content, new TypedCommand.ChooseMoment(open.id(), choice.id())).orElse(null);
            if (refusal == null || refusal == OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT) {
                choices.add(new Choice(choice.id(), words(choice.text().get(locale)), costs(choice.contract()), units(choice.items()),
                        refusal));
            }
        }
        long turn = Objects.requireNonNull(jdbc.queryForObject("select game_turn from campaign where id = ?", Long.class, campaign));
        return choices.isEmpty() ? null : new Moment(open.id(), words(moment.name().get(locale)), words(moment.opening().get(locale)),
                (int) Math.max(1, open.turn() + moment.exchanges() - turn), choices);
    }

    /** What an activity or a choice costs, by key order. */
    private static List<Cost> costs(CommandRuleCatalog.Ability contract) {
        return new TreeMap<>(contract.costs()).entrySet().stream().map(cost -> new Cost(cost.getKey(), cost.getValue())).toList();
    }

    /** What an activity or a choice uses up, in the order of the rule. */
    private static List<Units> units(Map<String, Integer> items) {
        return items.entrySet().stream().map(item -> new Units(item.getKey(), item.getValue())).toList();
    }

    private static Words words(TopicRules.Wording wording) {
        return new Words(wording.text(), wording.locale());
    }

    private static Words words(WorldCalendar.Word word) {
        return new Words(word.text(), word.locale());
    }

    /** The campaign's world time, on which the longest wait and the longest time of a promise depend. */
    private static long now(JdbcTemplate jdbc, UUID campaign) {
        return Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class,
                campaign));
    }
}
