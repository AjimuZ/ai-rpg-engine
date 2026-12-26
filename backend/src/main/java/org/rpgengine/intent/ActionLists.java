package org.rpgengine.intent;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.commands.OperationAdmissionFailure;
import org.rpgengine.memory.PackGlossaries;
import org.springframework.stereotype.Service;

/**
 * The public list of what the player can do now (P08.8-B): {@link ExplorationOptions} with display names in the campaign's
 * language. It adds no rule of its own, so it lists exactly what the admission rules answered.
 *
 * <p>A name is shown only when the pinned pack's text is public ({@link PackGlossaries#name}); otherwise the option has a
 * null name and the page falls back to its identifier. That covers every definition of a dependency pack.
 */
@Service
public class ActionLists {
    private final CommandRuleCatalogs catalogs;
    private final ActionReader reader;
    private final PackGlossaries names;

    /**
     * @param catalogs pinned rule catalogs
     * @param reader snapshot of the options
     * @param names public display names of the pinned pack
     */
    public ActionLists(CommandRuleCatalogs catalogs, ActionReader reader, PackGlossaries names) {
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.names = Objects.requireNonNull(names, "names");
    }

    /** The state the listing describes. */
    public record Scope(UUID adventureId, UUID campaignId, UUID contentRevisionId, long stateRevision) { }

    /** An actor by identity and the name the player sees. */
    public record Person(UUID actorId, String name) { }

    /**
     * Something a listed person can be asked about (P22.5-A).
     *
     * @param actorId the person
     * @param topicId topic to name in the speech command
     * @param ask the question in the campaign's language, or in the pack's own where a translation is missing
     * @param deepens whether it is a scene that begins a new stage of the bond with the person (P22.7-C)
     */
    public record Topic(UUID actorId, String topicId, PackGlossaries.LocalizedName ask, boolean deepens) { }

    /**
     * That a listed person can be promised something now, on the character's word at least (P22.5-C).
     *
     * @param actorId the person
     * @param comingBack whether coming back to them can be promised
     * @param quests listed quests whose completion can be promised, by ID
     * @param maxSeconds longest time the promise may set in in-world seconds, or 0 when it can have none
     */
    public record Pledge(UUID actorId, boolean comingBack, List<String> quests, long maxSeconds) { }

    /**
     * An open promise with a listed person, which the two can end by agreement now (P22.5-C), or a debt the player can pay now
     * (P22.12-D2).
     *
     * @param commitmentId the promise, as the panels name it
     * @param actorId the other person
     * @param owed whether the player owes it; otherwise the person does
     * @param words the exact words
     * @param locale their language tag
     * @param keepable whether the player can say now that it is kept, or pay it when it is a debt
     * @param debt whether it is a debt, which is paid and which nobody lets the player off
     */
    public record Promise(UUID commitmentId, UUID actorId, boolean owed, String words, String locale, boolean keepable, boolean debt) { }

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
    public record Slot(long day, String partOfDay, PackGlossaries.LocalizedName name, PackGlossaries.LocalizedName weekday,
            long startSeconds, long endSeconds) { }

    /**
     * A place where a listed person can be asked to meet the player (P22.10-D); whether they agree is only told when they are asked.
     *
     * @param actorId the person
     * @param locationId canonical location ID
     * @param place its name
     * @param slots when, the next moment first; never empty
     */
    public record Meeting(UUID actorId, String locationId, PackGlossaries.LocalizedName place, List<Slot> slots) { }

    /**
     * One thing the player can do now to win a person over (P22.12-B).
     *
     * @param stepId identifier to name in the command, local to the contest
     * @param text what the character says, does or offers
     * @param attempt what it would be rolled with, or null for something the person wants, which always helps. A step is rolled also at
     *        100, because a success far above the score counts twice
     * @param offends why it strains the person whether it helps or not, or null when it does not
     * @param blocked the {@code COMMAND_*} code it would be refused with now, or null
     */
    public record ContestStep(String stepId, PackGlossaries.LocalizedName text, Attempt attempt, PackGlossaries.LocalizedName offends,
            String blocked) { }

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
     * @param steps what can be tried now; never empty
     */
    public record Contest(UUID actorId, String contestId, PackGlossaries.LocalizedName name, PackGlossaries.LocalizedName opening,
            int goal, int goalMax, int pressure, int pressureMax, int percent, List<ContestStep> steps) { }

    /**
     * A place one move reaches.
     *
     * @param destinationId canonical location ID
     * @param name public name, or null
     * @param travelSeconds in-world seconds the move takes; zero for an instantaneous link
     */
    public record Destination(String destinationId, PackGlossaries.LocalizedName name, long travelSeconds) { }

    /** An amount of one resource, which an ability charges or a rest restores. */
    public record Cost(String resourceKey, int amount) { }

    /**
     * A learned ability.
     *
     * @param abilityId canonical ability ID
     * @param name public name, or null
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets of a {@code multiple} ability
     * @param costs costs by resource key order
     * @param blocked the {@code COMMAND_*} code a use would be refused with now, or null
     */
    public record Ability(String abilityId, PackGlossaries.LocalizedName name, String targetPolicy, int maxTargets,
            List<Cost> costs, String blocked) { }

    /**
     * The use of an item.
     *
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets of a {@code multiple} use
     * @param consumes whether one unit is used up
     * @param blocked the {@code COMMAND_*} code a use would be refused with now, or null
     */
    public record Use(String targetPolicy, int maxTargets, boolean consumes, String blocked) { }

    /** That an item can be worn, with the code its next change would be refused with now, or null. */
    public record Wear(String blocked) { }

    /**
     * One stack the player holds.
     *
     * @param itemId stack identity
     * @param definitionId canonical item ID
     * @param name public name, or null
     * @param quantity units held
     * @param worn whether it is worn; the next change of a wearable item is the opposite
     * @param use its use, or null
     * @param wear its wearing, or null when nothing can wear it
     * @param giveable whether it can be given to a listed person now
     */
    public record Item(UUID itemId, String definitionId, PackGlossaries.LocalizedName name, int quantity, boolean worn,
            Use use, Wear wear, boolean giveable) { }

    /** A known quest and its next step: {@code accept}, {@code suspend} or {@code resume}. */
    public record Quest(String questId, PackGlossaries.LocalizedName name, String step) { }

    /**
     * What the player can ask or end with one person in matters of love (P22.7-D).
     *
     * @param actorId the person
     * @param name what the player calls them
     * @param standing {@code interested}, {@code courting}, {@code together}, {@code committed}, {@code ended} by the player or
     *        {@code left} by the person, as far as the player knows; null before anything happened
     * @param ask the step that can be asked for now, or null
     * @param endable whether the player can step back
     */
    public record Courtship(UUID actorId, String name, String standing, String ask, boolean endable) { }

    /**
     * Romance, which the player turns on for one campaign ({@link RomanceController}).
     *
     * @param on whether it is turned on
     * @param farthest the last step the player wants to be offered
     * @param reserved whether it is told with words and small gestures only
     * @param people with whom something can be asked or ended now
     */
    public record Romance(boolean on, String farthest, boolean reserved, List<Courtship> people) { }

    /**
     * A rest that can be taken here now.
     *
     * @param restId canonical policy ID
     * @param name public name, or null
     * @param seconds in-world seconds of an uninterrupted rest
     * @param interruptionPercent chance, 0..99, of an interruption, which halves the rest
     * @param restores units restored at most, by resource key order
     */
    public record Rest(String restId, PackGlossaries.LocalizedName name, long seconds, int interruptionPercent,
            List<Cost> restores) { }

    /** Units of one item; {@code name} is its public name, or null. */
    public record Units(String definitionId, PackGlossaries.LocalizedName name, int quantity) { }

    /** How often an activity can be done, {@code every} {@code day} or {@code campaign}, and how often it still can for now. */
    public record Limit(int times, String every, int left) { }

    /** Something that helps an attempt now, or hinders it with a negative {@code amount}; {@code why} is what the player reads. */
    public record Circumstance(PackGlossaries.LocalizedName why, int amount) { }

    /**
     * What an attempt would be rolled with now (P22.12-A): two ten-sided dice and {@code bonus} have to reach {@code score}.
     *
     * @param attributeKey attribute that counts, a key of the character's own attributes
     * @param attribute its value now
     * @param skillId canonical ID of the skill that counts, or null
     * @param skill its public name, or null
     * @param rank its rank, zero without a skill or untrained
     * @param circumstances what helps or hinders now
     * @param difficulty {@code routine}, {@code demanding}, {@code difficult}, {@code severe} or {@code exceptional}
     * @param score the total it has to reach
     * @param bonus attribute, rank and circumstances together, the last within three in both directions
     * @param percent how many attempts out of a hundred succeed; at 100 it takes no roll to succeed
     */
    public record Attempt(String attributeKey, int attribute, String skillId, PackGlossaries.LocalizedName skill, int rank,
            List<Circumstance> circumstances, String difficulty, int score, int bonus, int percent) { }

    /**
     * Something the player can spend time on here (P22.10-C).
     *
     * @param activityId canonical activity ID
     * @param name what the author calls it
     * @param description what the character does, or null
     * @param seconds in-world seconds it lasts
     * @param costs resource costs by key order
     * @param items what it uses up
     * @param partsOfDay the parts of the day it can begin in, or none when it can always begin
     * @param weekdays the days it can begin on, or none when it can begin on every day
     * @param limit how often it can be done, or null without a limit
     * @param attempt what it would be rolled with, or null when it cannot fail
     * @param finds whether there is something new to find out by it, or null when it is not about finding anything out
     * @param blocked the {@code COMMAND_*} code it would be refused with now, or null
     */
    public record Activity(String activityId, PackGlossaries.LocalizedName name, PackGlossaries.LocalizedName description, long seconds,
            List<Cost> costs, List<Units> items, List<PackGlossaries.LocalizedName> partsOfDay,
            List<PackGlossaries.LocalizedName> weekdays, Limit limit, Attempt attempt, Boolean finds, String blocked) { }

    /**
     * One thing the player can decide in the open moment (P22.11-B).
     *
     * @param choiceId identifier to name in the command, local to the moment
     * @param text what the player chooses
     * @param costs resource costs by key order
     * @param items what it uses up
     * @param blocked the {@code COMMAND_*} code it would be refused with now, or null
     */
    public record Choice(String choiceId, PackGlossaries.LocalizedName text, List<Cost> costs, List<Units> items, String blocked) { }

    /**
     * The authored moment that waits for the player's decision (P22.11-B); what follows from a choice is only told when it is made.
     *
     * @param momentId canonical moment ID
     * @param name what it is called
     * @param opening what the player read when it began
     * @param left how many commands the player has for the decision, itself included; at least one
     * @param choices what the player can decide, in the author's order; never empty
     */
    public record Moment(String momentId, PackGlossaries.LocalizedName name, PackGlossaries.LocalizedName opening, int left,
            List<Choice> choices) { }

    /** The longest wait that is legal now, in in-world seconds. */
    public record Wait(long maxSeconds) { }

    /**
     * What the player can do.
     *
     * @param scope the state described
     * @param locale the campaign's language tag
     * @param available whether the player may act in exploration now
     * @param reason why not, as a {@code COMMAND_*} code; null when available
     * @param interpretation whether typed words can be interpreted: {@code enabled}, {@code disabled} by the owner, or
     *        {@code unavailable} because no runtime takes work
     * @param self the acting player, or null when not available
     * @param destinations reachable places
     * @param people perceived actors at the player's location
     * @param topics what those people can be asked about, only while the answer is new to the player
     * @param pledges what those people can be promised
     * @param promises open promises with those people that can be ended now
     * @param meetings where and when those people can be asked to meet the player
     * @param contests what those people can be won over for
     * @param abilities learned abilities
     * @param items held stacks
     * @param quests known quests the player can take up or set aside
     * @param rests rests that can be taken here
     * @param activities what the player can spend time on here
     * @param waiting the wait limit, or null when no time can pass or nothing is available; the wire calls it {@code wait}, a name
     *        that Java forbids for a record component
     * @param romance what the player allows and can ask, or null when nobody in the content can be interested or nothing is available
     * @param moment the moment that waits for a decision, or null when none does or nothing is available
     */
    public record Listing(Scope scope, String locale, boolean available, String reason, String interpretation, Person self,
            List<Destination> destinations, List<Person> people, List<Topic> topics, List<Pledge> pledges, List<Promise> promises,
            List<Meeting> meetings, List<Contest> contests, List<Ability> abilities, List<Item> items, List<Quest> quests,
            List<Rest> rests, List<Activity> activities, @JsonProperty("wait") Wait waiting, Romance romance, Moment moment) { }

    /**
     * List the options of one owned campaign.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param interpretation interpretation capability to report
     * @return the listing, also when nothing is available
     * @throws org.rpgengine.panels.PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Listing read(UUID owner, UUID adventure, UUID campaign, String interpretation) {
        Objects.requireNonNull(interpretation, "interpretation");
        // Content and names load in transactions of their own; the pinned revision never changes, so both match the snapshot.
        var snapshot = reader.read(owner, adventure, campaign, catalogs.pinned(owner, adventure, campaign));
        var head = snapshot.head();
        var scope = new Scope(adventure, campaign, head.contentRevisionId(), head.stateRevision());
        String locale = head.locale().tag();
        var options = snapshot.reading().options();
        if (options == null) {
            return new Listing(scope, locale, false, snapshot.reading().unavailable().code(), interpretation, null, List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), null, null, null);
        }
        return new Listing(scope, locale, true, null, interpretation, person(options.self()),
                options.destinations().stream().map(place -> new Destination(place.destinationId(),
                        name(adventure, head, place.destinationId()), place.travelSeconds())).toList(),
                options.people().stream().map(ActionLists::person).toList(),
                options.topics().stream().map(topic -> new Topic(topic.actorId(), topic.topicId(), new PackGlossaries.LocalizedName(
                        topic.ask(), topic.locale(), !topic.locale().equals(locale)), topic.deepens())).toList(),
                options.pledges().stream().map(pledge -> new Pledge(pledge.actorId(), pledge.comingBack(), pledge.quests(),
                        pledge.maxSeconds())).toList(),
                options.promises().stream().map(open -> new Promise(open.commitmentId(), open.actorId(), open.owed(), open.words(),
                        open.locale(), open.keepable(), open.debt())).toList(),
                options.meetings().stream().map(meeting -> new Meeting(meeting.actorId(), meeting.locationId(),
                        words(meeting.place(), locale), meeting.slots().stream().map(slot -> new Slot(slot.day(), slot.partOfDay(),
                                words(slot.name(), locale), words(slot.weekday(), locale), slot.startSeconds(), slot.endSeconds()))
                                .toList())).toList(),
                options.contests().stream().map(contest -> new Contest(contest.actorId(), contest.contestId(),
                        words(contest.name(), locale), words(contest.opening(), locale), contest.goal(), contest.goalMax(),
                        contest.pressure(), contest.pressureMax(), contest.percent(), contest.steps().stream().map(step ->
                                new ContestStep(step.stepId(), words(step.text(), locale), attempt(adventure, head, step.attempt(), locale),
                                        words(step.offends(), locale), code(step.blocked()))).toList())).toList(),
                options.abilities().stream().map(ability -> new Ability(ability.abilityId(),
                        name(adventure, head, ability.abilityId()), ability.targetPolicy(), ability.maxTargets(),
                        costs(ability.costs()), code(ability.blocked()))).toList(),
                options.items().stream().map(item -> new Item(item.itemInstanceId(), item.definitionId(),
                        name(adventure, head, item.definitionId()), item.quantity(), item.worn(), use(item.use()),
                        item.wear() == null ? null : new Wear(code(item.wear().blocked())), item.giveable())).toList(),
                options.quests().stream().map(quest -> new Quest(quest.questId(), name(adventure, head, quest.questId()),
                        quest.step().wire())).toList(),
                options.rests().stream().map(rest -> new Rest(rest.restId(), names.restName(adventure,
                        head.contentRevisionId(), head.locale(), rest.restId()).orElse(null), rest.seconds(),
                        rest.interruptionPercent(), costs(rest.restores()))).toList(),
                options.activities().stream().map(activity -> new Activity(activity.activityId(), words(activity.name(), locale),
                        words(activity.description(), locale), activity.seconds(), costs(activity.costs()),
                        units(adventure, head, activity.items()),
                        activity.partsOfDay().stream().map(part -> words(part, locale)).toList(),
                        activity.weekdays().stream().map(day -> words(day, locale)).toList(),
                        activity.limit() == null ? null : new Limit(activity.limit().times(), activity.limit().every(),
                                activity.limit().left()), attempt(adventure, head, activity.attempt(), locale), activity.finds(),
                        code(activity.blocked()))).toList(),
                options.maxWaitSeconds() > 0 ? new Wait(options.maxWaitSeconds()) : null, romance(options.romance()),
                moment(adventure, head, options.moment(), locale));
    }

    /** Copy the open moment, or null without one. */
    private Moment moment(UUID adventure, ActionReader.Head head, ExplorationOptions.Moment moment, String locale) {
        return moment == null ? null : new Moment(moment.momentId(), words(moment.name(), locale), words(moment.opening(), locale),
                moment.left(), moment.choices().stream().map(choice -> new Choice(choice.choiceId(), words(choice.text(), locale),
                        costs(choice.costs()), units(adventure, head, choice.items()), code(choice.blocked()))).toList());
    }

    /** Copy what an attempt would be rolled with, or null for something that cannot fail. */
    private Attempt attempt(UUID adventure, ActionReader.Head head, ExplorationOptions.Attempt attempt, String locale) {
        return attempt == null ? null : new Attempt(attempt.attributeKey(), attempt.attribute(), attempt.skillId(),
                attempt.skillId() == null ? null : name(adventure, head, attempt.skillId()), attempt.rank(),
                attempt.circumstances().stream().map(counting -> new Circumstance(words(counting.why(), locale), counting.amount()))
                        .toList(), attempt.difficulty(), attempt.score(), attempt.bonus(), attempt.percent());
    }

    /** Copy what something uses up, each with the public name of the item. */
    private List<Units> units(UUID adventure, ActionReader.Head head, List<ExplorationOptions.Units> items) {
        return items.stream().map(item -> new Units(item.definitionId(), name(adventure, head, item.definitionId()), item.quantity()))
                .toList();
    }

    /** Copy what the player allows and can ask, or null without anybody who can be interested. */
    private static Romance romance(ExplorationOptions.Romance romance) {
        return romance == null ? null : new Romance(romance.settings().on(), romance.settings().farthest().token(),
                romance.settings().reserved(), romance.people().stream().map(person -> new Courtship(person.actorId(), person.name(),
                        person.standing(), person.ask() == null ? null : person.ask().token(), person.endable())).toList());
    }

    /** The public name in the campaign's language, or null. */
    private PackGlossaries.LocalizedName name(UUID adventure, ActionReader.Head head, String definition) {
        return names.name(adventure, head.contentRevisionId(), head.locale(), definition).orElse(null);
    }

    /** Copy an actor's identity and name. */
    private static Person person(ExplorationOptions.Person person) {
        return new Person(person.actorId(), person.name());
    }

    /** Words of the author for a reader of the campaign's language, or null without any. */
    private static PackGlossaries.LocalizedName words(ExplorationOptions.Words words, String locale) {
        return words == null ? null : new PackGlossaries.LocalizedName(words.text(), words.locale(), !words.locale().equals(locale));
    }

    /** Copy resource amounts. */
    private static List<Cost> costs(List<ExplorationOptions.Cost> costs) {
        return costs.stream().map(cost -> new Cost(cost.resourceKey(), cost.amount())).toList();
    }

    /** Copy an item's use, or null without one. */
    private static Use use(ExplorationOptions.Use use) {
        return use == null ? null : new Use(use.targetPolicy(), use.maxTargets(), use.consumes(), code(use.blocked()));
    }

    /** The public code of a refusal, or null without one. */
    private static String code(OperationAdmissionFailure.Kind refusal) {
        return refusal == null ? null : refusal.code();
    }
}
