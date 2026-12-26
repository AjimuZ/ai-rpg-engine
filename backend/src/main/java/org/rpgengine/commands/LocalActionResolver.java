package org.rpgengine.commands;

import java.util.ArrayList;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.TreeMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.combat.CombatMath;
import org.rpgengine.combat.CombatScheduler;
import org.rpgengine.combat.CombatTactics;
import org.rpgengine.combat.EncounterOutcome;
import org.rpgengine.combat.EncounterPhase;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.FrozenEncounter;
import org.rpgengine.combat.TacticalPlan;
import org.rpgengine.inventory.InventoryModel;
import org.rpgengine.inventory.InventoryWriter;
import org.rpgengine.inventory.ItemPlan;
import org.rpgengine.inventory.MerchantRules;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.AdvancementChange;
import org.rpgengine.progression.AdvancementPreview;
import org.rpgengine.progression.ChallengeRewards;
import org.rpgengine.progression.EncounterLoot;
import org.rpgengine.progression.ProgressionRules;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.quests.QuestChanges;
import org.rpgengine.quests.QuestPlan;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.quests.QuestStore;
import org.rpgengine.quests.SocialFacts;
import org.rpgengine.rules.CanonicalJson;
import org.rpgengine.rules.CheckRules;
import org.rpgengine.rules.ContestRules;
import org.rpgengine.rules.DeterministicDraw;
import org.rpgengine.rules.RestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RelationshipRules;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Deterministic local calculation of one registered exploration intention (P07.4). Given
 * a detached snapshot read under the campaign lock, the pinned rule catalog and a source of
 * durable draws, it returns the complete trusted effect set for {@link ResolvedCommit}:
 * world counters, the resulting pending decision, resource deltas, actor placements,
 * ordered events with calculation inputs and draw ordinals, receipt details and the query
 * scopes the effects change. It performs no I/O of its own; only the supplied
 * {@link Draws} reaches storage, and only to reserve or replay draws.
 *
 * <p>Promises (P22.5-C): speech that promises opens a commitment, two commands end one, and after every exploration command the
 * open promises of the player's character are settled against the clock, the quests and who was spoken to. No word is read.
 *
 * <p>Items (P10.2): item commands edit an {@link InventoryModel} of the participants' stacks and
 * return the resulting {@link ItemPlan}; ability and item-use effects may create items, each with a
 * ledger source key {@code <operation>#<effect path>}. New instance identities derive from the
 * operation, so the same operation always proposes the same rows. Every item command takes no world
 * time and, like the other intentions, advances the game turn once.
 *
 * <p>Quests (P10.3): after the command's own effects, the pure {@link QuestPlan} runs over the facts the
 * effects produce (visited locations, the player's possessions in the working {@link InventoryModel}, quest
 * statuses and satisfied objectives) and its ordered steps become events, quest writes, reward settlements
 * and reward-sourced item creations in this same resolution. A quest ending grants its rewards through the
 * inventory model, so later predicates in the same commit already see them. The three quest commands are
 * only the player's request that starts the plan.
 *
 * <p>Determinism: the same intention, snapshot and draw values always give byte-identical
 * output. Draw ordinals are assigned in evaluation order starting at zero, one per die, so
 * a retry of the same operation replays the same reserved values. The calculation never
 * invents a value: an attribute or resource that an expression reads but the save lacks is
 * a resolver failure ({@link IllegalStateException}), never a silent zero.
 *
 * <p>Time (P10.4): every action advances the game turn once. World time advances only by the
 * duration the rules resolve, never by a query: {@code WAIT} adds exactly the requested seconds,
 * {@code MOVE} adds the authored duration of the link it follows, {@code REST} adds its policy's
 * duration (half of it when the recorded interruption draw interrupts it), and speech, abilities
 * and item commands take no world time because they declare no duration. The rule gate has proved
 * the step fits the bounded {@link WorldClock}; the step is at most one in-world day. Every action
 * resolves to "no pending decision" (null), which also clears the creation starting marker: the
 * player may submit any registered intention next.
 *
 * <p>Encounter entry (P11.1): {@code ENGAGE} freezes the pinned template, its pack's combat profile and the
 * player's committed facts into a {@link FrozenEncounter} whose identity derives from the operation, announces it
 * with one public {@code ENCOUNTER_STARTED} event and moves the campaign into encounter mode. The event also names how the story
 * goes on if the fight is lost (P22.12-D). Entry takes no world time, draws no die and changes no pool: a declared opening strike is
 * only recorded, to be resolved once at the slot the template's opening policy allows (P11.3). A prepared fight (P13.2-C.5,
 * ADR 0065) is entered the same way from the composition its plan names, under the identity the plan reserved, and only when the
 * frozen definition has the hash the plan was admitted with.
 *
 * <p>Tactical intentions (P11.2): the {@link TypedCommand.Tactical} commands are resolved by the pure
 * {@link CombatScheduler} over the {@link EncounterState} read under the campaign lock, never over pinned
 * definitions. Its plan becomes the commit's tactical progress, its notes become events (the player's own decisions
 * attributed to the player, scheduler bookkeeping to nobody), its round time becomes the elapsed world time and its
 * public summary becomes the receipt's {@code combat} block. The initiative roll draws two d10 per participant,
 * ordinals in roster order.
 *
 * <p>Attacks and healing (P11.3): the scheduler's plan also carries the change of the player's Health pool, which becomes
 * this commit's resource effect, and the ammunition its attacks spent, which becomes item consumptions. Its strikes draw
 * through the same recorded source; an attack's full calculation is an internal event. {@code COMBAT_USE_ITEM} is the one
 * tactical intention that reads the pinned catalog: its contract runs like any item use. A {@code heal} effect restores
 * the Health pool the pack's combat rule names, never above the maximum and never for a defeated participant.
 * A step of a fight skips the quest engine: possession facts it changes are evaluated when the fight is settled.
 *
 * <p>Reactions, effects and abilities (P11.4): {@code COMBAT_USE_ABILITY} and {@code SET_REACTION_POLICY} read only the
 * frozen encounter, like the other tactical intentions. The plan's change of the player's Focus pool becomes a resource
 * effect beside Health; a reaction or effect that moves the player's pools during another participant's action is part
 * of the same plan.
 *
 * <p>Social checks and negotiation (P11.5): {@code INTERACT} draws a declared check through the same recorded source, and
 * {@code ANSWER_OFFER} applies terms from the frozen encounter. Neither reads the pinned catalog. {@code ASSESS} draws its
 * check the same way from frozen values. {@code READY_ITEM} is the second tactical intention that reads the pinned catalog:
 * its equipment change becomes the commit's item effect, and the Guard, armor and attacks it leaves are computed once here
 * and stored with the encounter (ADR 0034).
 *
 * <p>Drafts (P15.4-B): {@code COMBAT_USE_DRAFT} is the third tactical intention that reads the pinned catalog. It previews the
 * draft again against the fight pack's creative profile and the effects the fight froze, and the scheduler resolves the
 * candidate like a frozen ability; the receipt's {@code draft} block lists the derived action points, Focus and cooldown.
 * Entry freezes the effects that profile permits, so a draft never needs the pack during the fight. The exploration command
 * {@code LEARN_DRAFT} previews a draft against the profile of the player's vocabulary pack and stores the next version of the
 * named recipe with the derived costs ({@link LearnedRecipes}); entry previews the latest version of each recipe again and
 * freezes every one that still fits as a frozen ability under {@code #recipe:<id>}, which {@code COMBAT_USE_ABILITY} uses.
 *
 * <p>Settlement (P11.5, ADR 0036): {@code SETTLE_ENCOUNTER} reads only the frozen encounter. Its plan ends the encounter at
 * {@code NARRATIVE_RESUME}, adds the unfinished round's seconds when there is one and moves the campaign back to exploration
 * with no pending decision; the fight itself changes no pool's value, item, location or exploration condition there. Since P22.8 the
 * quests, the lives and the promises are looked at in the same commit when the pinned catalog can be read, and by the next command
 * otherwise.
 *
 * <p>Experience (P13.6-C): when the player's pack declares progression, a settled fight pays the challenge its template names
 * and an ended quest pays its milestone and the challenge it shares with a fight, each source once ({@link ChallengeRewards}).
 * The sum of the whole commit is one {@link Advancement#award}, also when the settlement of a fight ends a quest: the plan
 * carries the new standing and the raised pool maxima, never a refill, and one event states the experience and one more the
 * level reached. Points stay pending until the player spends them. A pack without progression, a save without a character record
 * and a settlement without pinned content earn nothing.
 *
 * <p>Advancement (P13.6-D): {@code ADVANCE_CHARACTER} spends those points on one choice, decided again by the pure purchase
 * rules over the stored record. It takes no time, draws nothing, changes no pool and looks at nothing that waits for a condition:
 * a purchase changes no fact a condition reads, and one commit carries one advancement change, so the next command evaluates it.
 *
 * <p>The social world (P22.8, ADR 0086): conditions read it as committed before the command, and with what the command itself says and
 * settles: whom the player spoke with, what they learned, the promise made, the stage begun and the verdict of the fight. What the commit
 * works out afterwards (bond values, who travels along, who is seen on arrival, promises that end) counts from the next command.
 *
 * <p>Dated events (P22.10-B, ADR 0094): once the time of the command has passed and before anything that waits for a condition is looked
 * at, what the calendar wrote on a moment now reached is told, each event once in a campaign. What came due during a fight is told by the
 * command that settles it. Conditions do not wait for the telling: they read the clock.
 *
 * <p>Moments (P22.11, ADR 0097): a choice ends the moment that asked for it, then takes its costs and has its effects. After the time of
 * the command an open moment passes when the player did something else for long enough or its circumstances are gone. Both count for the
 * conditions of this command. At the very end at most one moment begins, never during a fight and never the one that just ended. When it is
 * an ending (ADR 0098), its epilogue follows at once and the campaign goes on.
 *
 * <p>Lives (P22.6-A): after the quests, the changes of a life whose condition now holds happen, each announced by one event
 * ({@link Lives}). The player learns one only by being there.
 *
 * <p>Rest (P10.4): the pinned policy restores its resources up to each pool's maximum and, when not
 * interrupted, ends the listed conditions the player has. An interruption is one recorded percentile
 * draw; it halves the time and the restoration and removes no condition ({@link RestRules}).
 */
final class LocalActionResolver {
    /** Receipt marker of this resolver; the player-safe projection trusts only receipts carrying it. */
    static final String RESOLVER = "local-v1";
    /** Version of every event type and payload schema written by this resolver. */
    static final int EVENT_VERSION = 1;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Most dated events one command tells; the others follow with the next one. A turn with too many events could not be narrated. */
    static final int MAX_DATED = 8;

    /** Events an award can add, which the quest engine leaves room for: the experience gained and the level reached. */
    private static final int AWARD_EVENTS = 2;
    /**
     * Events of the moments the quest engine leaves room for: one that passes because of a life that changed, one that begins, and the
     * ending it may be.
     */
    private static final int MOMENT_EVENTS = 3;

    /** Static calculation entry point only. */
    private LocalActionResolver() { }

    /**
     * Source of durable random draws for this operation.
     */
    @FunctionalInterface
    interface Draws {
        /**
         * Reserve or replay one draw.
         *
         * @param ordinal 0-based ordinal within the operation, below {@link DeterministicDraw#MAX_DRAWS}
         * @param sides number of faces, at least two
         * @return value in 1..sides; the same ordinal of the same operation always returns the same value
         */
        int value(int ordinal, int sides);
    }

    /**
     * One resource pool as read under the campaign lock.
     *
     * @param id pool identity
     * @param rowVersion storage version the commit must still observe
     * @param minimum inclusive lower bound
     * @param current current value
     * @param maximum inclusive upper bound
     */
    record Pool(UUID id, long rowVersion, long minimum, long current, long maximum) {
        /** Require an identity; bounds were enforced by the database. */
        Pool { Objects.requireNonNull(id, "id"); }
    }

    /**
     * What an award, a purchase or a claim needs to know about the player (P13.6-C).
     *
     * @param stored the player's advancement record, or null for a save without one
     * @param settled source keys of the challenges and quest endings already paid to the player
     * @param encounterTemplate canonical template of the fight a settlement ends, or null for any other intention
     * @param lots open lots at the player's location, read only for an intention that claims one (P13.6-E)
     */
    record Growth(ProgressionStore.Stored stored, Set<String> settled, String encounterTemplate,
            List<ProgressionStore.OpenLot> lots) {
        /** Nothing to award, buy or claim: the content declares no progression, or a tactical step settles nothing. */
        static final Growth NONE = new Growth(null, Set.of(), null, List.of());

        /** Freeze the settled keys and the lots. */
        Growth {
            settled = Set.copyOf(settled);
            lots = List.copyOf(lots);
        }
    }

    /**
     * Detached facts the calculation reads.
     *
     * @param player acting player
     * @param location player's current location, or null
     * @param playerRowVersion storage version of the player's actor row, for placements
     * @param attributes player's attribute values by unqualified key
     * @param skills player's skill ranks by canonical skill ID
     * @param pools resource pools of every participant, by actor then unqualified key
     * @param vocabularies declaring pack of each participant's origin, or no entry when unknown
     * @param operationId committing operation; seeds new item identities and ledger source keys
     * @param stacks every item stack held by a participant
     * @param stored stored quest rows with satisfied objectives, and the player's recorded visits (P10.3)
     * @param worldTimeSeconds the committed world clock before this command (P10.4)
     * @param conditions canonical IDs of the conditions currently active on the player (P10.4)
     * @param worn canonical item definitions the player wears, recorded by an encounter entry (P11.1)
     * @param encounter tactical state of the active encounter, read for tactical intentions only (P11.2), or null
     * @param learned canonical abilities the player has learned, recorded by an encounter entry (P11.4)
     * @param wornInstances item instances the player wears, read for readying in a fight (P11.5)
     * @param recipes the latest version of each recipe the player learned, read for learning and entry (P15.4-B)
     * @param introductions the names the player learns in this talk: the person's own first (P22.4-B), then those of others that the
     *        chosen topic gives (P22.5-B.2)
     * @param lessons the facts the chosen topic teaches the player (P22.5-A) or the activity can find out (P22.12-C), in the author's order
     * @param promises the player's open promises, and the language of a new one (P22.5-C)
     * @param people everybody whose life can still change (P22.6-A)
     * @param bond the stage this talk begins or how the person takes this gift (P22.7-B), or what becomes of a romance (P22.7-D)
     * @param society what conditions read of the social world (P22.8)
     * @param growth the advancement facts an award, a purchase or a claim needs (P13.6-C)
     * @param plan the prepared fight an entry names (P13.2-C.5), or null for every other intention
     * @param prices the prices of the merchant a purchase or a sale names (P17.1-D.3), or null for every other intention
     * @param announced identities of the dated events the campaign has already told (P22.10-B)
     * @param moments what became of the moments so far, which one waits for a choice and the people they need (P22.11)
     * @param attempt the figures of the activity this command attempts (P22.12-A), or null when nothing can fail
     * @param contest the contest this command takes a step in, with what can be tried (P22.12-B), or null for every other intention
     * @param defeat how the story goes on if the fight this command begins is lost, or was named when the fight it settles began
     *        (P22.12-D); null when the content says nothing and for every other intention
     */
    record Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
            Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
            UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
            Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
            Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, List<KnownNames.Introduction> introductions,
            List<Lessons.Lesson> lessons, Promises.Ledger promises, List<Lives.Person> people, Bonds.Turn bond, Society society,
            Growth growth, EncounterPlans.Plan plan, MerchantRules prices, Set<String> announced, Moments.Stage moments,
            Attempts.Odds attempt, Contests.Open contest, Defeats.Counted defeat) {
        /** @return the same facts with the prepared fight an entry names */
        Snapshot withPlan(EncounterPlans.Plan named) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, named, prices, announced, moments, attempt, contest,
                    defeat);
        }

        /** @return the same facts in a campaign that has already told these dated events */
        Snapshot withAnnounced(Set<String> events) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, plan, prices, events, moments, attempt, contest,
                    defeat);
        }

        /** @return the same facts in a campaign where the moments stand like this */
        Snapshot withMoments(Moments.Stage stage) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, plan, prices, announced, stage, attempt, contest,
                    defeat);
        }

        /** @return the same facts for a command that attempts something with these figures */
        Snapshot withAttempt(Attempts.Odds odds) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, plan, prices, announced, moments, odds, contest,
                    defeat);
        }

        /** @return the same facts for a command that takes a step in this contest */
        Snapshot withContest(Contests.Open open) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, plan, prices, announced, moments, attempt, open, defeat);
        }

        /** @return the same facts for a fight whose loss goes on like this */
        Snapshot withDefeat(Defeats.Counted counted) {
            return new Snapshot(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, growth, plan, prices, announced, moments, attempt, contest, counted);
        }

        /** Snapshot in which only the advancement facts are set beside the player's own, the shape used before P22.4. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, Growth growth) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, List.of(),
                    List.of(), Promises.Ledger.NONE, List.of(), Bonds.Turn.NONE, Society.NONE, growth, null, null, Set.of(),
                    Moments.Stage.NONE, null, null, null);
        }

        /** Snapshot without advancement facts and without a prepared fight, the shape used before P13.6-C and P13.2-C.5. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, List<KnownNames.Introduction> introductions,
                List<Lessons.Lesson> lessons, Promises.Ledger promises, List<Lives.Person> people, Bonds.Turn bond,
                Society society) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, society, Growth.NONE, null, null, Set.of(), Moments.Stage.NONE, null, null,
                    null);
        }

        /** Snapshot in which no condition reads the social world, the shape used before P22.8. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, List<KnownNames.Introduction> introductions,
                List<Lessons.Lesson> lessons, Promises.Ledger promises, List<Lives.Person> people, Bonds.Turn bond) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, bond, Society.NONE);
        }

        /** Snapshot in which no bond has a stage or a taste, the shape used before P22.7-B. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, List<KnownNames.Introduction> introductions,
                List<Lessons.Lesson> lessons, Promises.Ledger promises, List<Lives.Person> people) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, people, Bonds.Turn.NONE);
        }

        /** Snapshot in which nobody's life can change, the shape used before P22.6. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances, List<LearnedRecipes.Stored> recipes, List<KnownNames.Introduction> introductions,
                List<Lessons.Lesson> lessons, Promises.Ledger promises) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, recipes, introductions,
                    lessons, promises, List.of());
        }

        /** Snapshot without learned recipes, promises or anything a talk teaches, the shape used before P15.4-B. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned,
                Set<UUID> wornInstances) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, wornInstances, List.of(), List.of(),
                    List.of(), Promises.Ledger.NONE);
        }

        /** Snapshot without worn instance identities, the shape used before P11.5. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter, Set<String> learned) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, learned, Set.of());
        }

        /** Snapshot without learned abilities, the shape used before P11.4. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn, EncounterState encounter) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, encounter, Set.of());
        }

        /** Snapshot without tactical state, the shape used before P11.2. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions, List<String> worn) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, worn, null);
        }

        /** Snapshot without worn items, the shape used before P11.1. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored, long worldTimeSeconds,
                Set<String> conditions) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, worldTimeSeconds, conditions, List.of(), null);
        }

        /** Snapshot without clock and condition facts, the shape used before P10.4. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks, QuestStore.Stored stored) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    stored, 0, Set.of());
        }

        /** Snapshot without quest facts, the shape used before P10.3. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies,
                UUID operationId, List<InventoryModel.Stack> stacks) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, operationId, stacks,
                    QuestStore.Stored.NONE);
        }

        /** Snapshot without item facts, the shape used before P10.2. */
        Snapshot(UUID player, String location, long playerRowVersion, Map<String, Long> attributes,
                Map<String, Long> skills, Map<UUID, Map<String, Pool>> pools, Map<UUID, String> vocabularies) {
            this(player, location, playerRowVersion, attributes, skills, pools, vocabularies, new UUID(0, 0), List.of());
        }

        /** Freeze the maps; nested pool maps are copied too. */
        Snapshot {
            Objects.requireNonNull(player, "player");
            attributes = Map.copyOf(attributes);
            skills = Map.copyOf(skills);
            var frozen = new LinkedHashMap<UUID, Map<String, Pool>>();
            pools.forEach((actor, byKey) -> frozen.put(actor, Map.copyOf(byKey)));
            pools = Map.copyOf(frozen);
            vocabularies = Map.copyOf(vocabularies);
            Objects.requireNonNull(operationId, "operationId");
            stacks = List.copyOf(stacks);
            Objects.requireNonNull(stored, "stored");
            if (worldTimeSeconds < 0 || worldTimeSeconds > WorldClock.END_SECONDS) {
                throw new IllegalArgumentException("world time outside the bounded clock");
            }
            conditions = Set.copyOf(conditions);
            worn = List.copyOf(worn);
            learned = Set.copyOf(learned);
            wornInstances = Set.copyOf(wornInstances);
            recipes = List.copyOf(recipes);
            lessons = List.copyOf(lessons);
            Objects.requireNonNull(promises, "promises");
            people = List.copyOf(people);
            Objects.requireNonNull(bond, "bond");
            Objects.requireNonNull(society, "society");
            Objects.requireNonNull(growth, "growth");
            announced = Set.copyOf(announced);
            Objects.requireNonNull(moments, "moments");
        }
    }

    /**
     * What conditions read of the social world, and what this command is about (P22.8).
     *
     * @param facts the facts as committed before the command
     * @param spokenTo canonical definition of the person the command speaks to, or null
     * @param settled canonical template of the fight the command settles, or null
     */
    record Society(SocialFacts facts, String spokenTo, String settled) {
        /** No condition reads the social world. */
        static final Society NONE = new Society(SocialFacts.NONE, null, null);

        /** Require the facts. */
        Society { Objects.requireNonNull(facts, "facts"); }
    }

    /**
     * Whether what waits for a condition is looked at after a command: after everything except a step of a fight that goes on and a
     * purchase, which changes no fact a condition reads and may not share its commit with an award (P13.6-D).
     *
     * @param command the intention
     * @return true for entering and for settling a fight, and outside one for everything but a purchase
     */
    static boolean evaluates(TypedCommand command) {
        return !(command instanceof TypedCommand.Tactical || command instanceof TypedCommand.AdvanceCharacter)
                || command instanceof TypedCommand.SettleEncounter;
    }

    /**
     * Complete trusted effects of one intention.
     *
     * @param world turn/time change and the resulting mode and pending decision
     * @param resources net delta per changed pool, ordered by pool identity
     * @param placements actor location changes
     * @param events ordered events (at least one)
     * @param receiptDetails owner-safe receipt details JSON object
     * @param queryScopes sorted distinct query scopes whose truth the effects change
     * @param items item mutations, created and consumed units and equipment changes
     * @param rewards one-time reward settlements of the quests that ended (P10.3) and the challenges paid (P13.6-C) in this
     *        resolution
     * @param quests quest status, objective and visit writes (P10.3)
     * @param conditions conditions a rest ends (P10.4)
     * @param encounter the encounter an {@code ENGAGE} starts, or null (P11.1)
     * @param progress the tactical plan of a tactical intention, or null (P11.2)
     * @param recipe the recipe version a {@code LEARN_DRAFT} stores, or null (P15.4-B)
     * @param knowledge what the player comes to know, citing the events by index (P22.4-B)
     * @param lives what becomes of the people of the world, citing the events by index (P22.6-A)
     * @param advancement the experience the player earned and what it raised (P13.6-C), the one choice the player spent
     *        points on (P13.6-D), or null for neither
     */
    record Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
            List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
            List<String> queryScopes, ItemPlan items, List<ResolvedCommit.Reward> rewards, QuestChanges quests,
            List<ResolvedCommit.ConditionRemoval> conditions, ResolvedCommit.EncounterEntry encounter,
            TacticalPlan progress, LearnedRecipes.Learning recipe, List<KnowledgeChange> knowledge, List<Lives.Turn> lives,
            AdvancementChange advancement) {
        /** Resolution without a learned recipe, knowledge or an advancement change, the shape used before P15.4-B. */
        Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
                List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
                List<String> queryScopes, ItemPlan items, List<ResolvedCommit.Reward> rewards, QuestChanges quests,
                List<ResolvedCommit.ConditionRemoval> conditions, ResolvedCommit.EncounterEntry encounter,
                TacticalPlan progress) {
            this(world, resources, placements, events, receiptDetails, queryScopes, items, rewards, quests, conditions,
                    encounter, progress, null, List.of(), List.of(), null);
        }

        /** Resolution without tactical progress, the shape used before P11.2. */
        Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
                List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
                List<String> queryScopes, ItemPlan items, List<ResolvedCommit.Reward> rewards, QuestChanges quests,
                List<ResolvedCommit.ConditionRemoval> conditions, ResolvedCommit.EncounterEntry encounter) {
            this(world, resources, placements, events, receiptDetails, queryScopes, items, rewards, quests, conditions,
                    encounter, null);
        }

        /** Resolution without an encounter entry, the shape used before P11.1. */
        Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
                List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
                List<String> queryScopes, ItemPlan items, List<ResolvedCommit.Reward> rewards, QuestChanges quests,
                List<ResolvedCommit.ConditionRemoval> conditions) {
            this(world, resources, placements, events, receiptDetails, queryScopes, items, rewards, quests, conditions,
                    null);
        }

        /** Resolution without condition removals, the shape used before P10.4. */
        Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
                List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
                List<String> queryScopes, ItemPlan items, List<ResolvedCommit.Reward> rewards, QuestChanges quests) {
            this(world, resources, placements, events, receiptDetails, queryScopes, items, rewards, quests, List.of());
        }

        /** Resolution without quest effects, the shape used before P10.3. */
        Resolution(ResolvedCommit.WorldChange world, List<ResolvedCommit.ResourceChange> resources,
                List<ResolvedCommit.Placement> placements, List<ResolvedCommit.Event> events, String receiptDetails,
                List<String> queryScopes, ItemPlan items) {
            this(world, resources, placements, events, receiptDetails, queryScopes, items, List.of(),
                    QuestChanges.NONE);
        }
    }

    /**
     * Calculate the effects of an intention that already passed {@link CommandRules}.
     *
     * @param command validated intention
     * @param snapshot facts read under the lock that also validated the intention
     * @param catalog pinned rule facts; required for ability use, may be null otherwise
     * @param draws durable draw source bound to this operation
     * @return immutable effect set
     * @throws IllegalStateException if the snapshot contradicts the validated premises or an
     *         expression needs a value the save does not hold
     */
    static Resolution resolve(TypedCommand command, Snapshot snapshot, CommandRuleCatalog catalog, Draws draws) {
        return resolve(command, snapshot, catalog, draws, CombatTactics.FIXED);
    }

    /**
     * Calculate the effects of an intention that already passed {@link CommandRules}, with someone other than the scheduler's
     * fixed tactic deciding for non-player participants.
     *
     * @param command validated intention
     * @param snapshot facts read under the lock that also validated the intention
     * @param catalog pinned rule facts; required for ability use, may be null otherwise
     * @param draws durable draw source bound to this operation
     * @param tactics who decides the non-player activations a tactical intention runs through
     * @return immutable effect set
     * @throws IllegalStateException if the snapshot contradicts the validated premises or an
     *         expression needs a value the save does not hold
     */
    static Resolution resolve(TypedCommand command, Snapshot snapshot, CommandRuleCatalog catalog, Draws draws,
            CombatTactics tactics) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(draws, "draws");
        Objects.requireNonNull(tactics, "tactics");
        return new Run(snapshot, draws, tactics).resolve(command, catalog);
    }

    /** Single-use mutable calculation state; never shared between threads. */
    private static final class Run {
        private final Snapshot snapshot;
        private final Draws draws;
        private final CombatTactics tactics;
        private final Map<UUID, Map<String, Long>> values = new LinkedHashMap<>();
        private final List<ResolvedCommit.Event> events = new ArrayList<>();
        private final List<ResolvedCommit.Placement> placements = new ArrayList<>();
        private final ObjectNode details = JSON.createObjectNode();
        private final ArrayNode calculations = JSON.createArrayNode();
        private final ArrayNode itemLines = JSON.createArrayNode();
        private final List<ItemPlan.Creation> creations = new ArrayList<>();
        private final List<ItemPlan.Consumption> consumptions = new ArrayList<>();
        private final List<ItemPlan.EquipmentChange> equipment = new ArrayList<>();
        private final List<ResolvedCommit.Reward> rewards = new ArrayList<>();
        private final ArrayNode questLines = JSON.createArrayNode();
        private QuestChanges questChanges = QuestChanges.NONE;
        private final List<ResolvedCommit.ConditionRemoval> removals = new ArrayList<>();
        private long elapsed;
        /** Mode the commit leaves the campaign in: encounter after an entry or a tactical step, exploration otherwise. */
        private CampaignMode mode = CampaignMode.EXPLORATION;
        private ResolvedCommit.EncounterEntry encounter;
        private TacticalPlan progress;
        /** The recipe version a {@code LEARN_DRAFT} stores (P15.4-B); null otherwise. */
        private LearnedRecipes.Learning recipe;
        /** The experience this resolution awards (P13.6-C) or the choice it buys (P13.6-D); null while it does neither. */
        private AdvancementChange advancement;
        /** Settlements the endings of this resolution owe, by source key (P13.6-C). */
        private final Map<String, ChallengeRewards.Settlement> owed = new LinkedHashMap<>();
        /** What the fight and the quests of this resolution are worth together, awarded once at the end (P13.6-C). */
        private int earned;
        /** What the player comes to know (P22.4-B), and the promises made and ended (P22.5-C). */
        private final List<KnowledgeChange> knowledge = new ArrayList<>();
        /** What becomes of people because of this command (P22.6-A). */
        private final List<Lives.Turn> lives = new ArrayList<>();
        /** The promise this command itself ends, so it is not looked at again. */
        private UUID endedPromise;
        /** Canonical ID of who this lost fight leaves the player owing something, or null (P22.12-D2). */
        private String incurred;
        /** The moment that ended with this command (P22.11), how, or null when nothing was decided, and whether it is over for good. */
        private String endedMoment;
        private String endedChoice;
        private boolean momentOver;
        /** Whether this command is an attempt that succeeded (P22.12-A). */
        private boolean succeeded;
        /** How the contest of this command ended (P22.12-B); null while it is undecided. */
        private SocialFacts.ContestOver contestOver;
        /** Where a lost fight brought the character (P22.12-D); null when it left them where they were. */
        private String carriedTo;
        /** What conditions read once the quests of this command are settled; null while nothing in the content has a condition. */
        private QuestPredicate.Facts facts;
        private final InventoryModel inventory;
        private int nextOrdinal;
        private int nextInstance;
        /** The allied participant an item is used on in a fight, who has no campaign actor (P11.3); null otherwise. */
        private EncounterState.Combatant combatAlly;
        /** That ally's encounter-local Health as the item's effects change it. */
        private Integer allyHealth;

        /** Copy current pool values and item stacks into the running state. */
        Run(Snapshot snapshot, Draws draws, CombatTactics tactics) {
            this.snapshot = snapshot;
            this.draws = draws;
            this.tactics = tactics;
            // Deterministic identities: a retried resolution of this operation proposes the same rows.
            this.inventory = new InventoryModel(snapshot.stacks(), () -> UUID.nameUUIDFromBytes(
                    (snapshot.operationId() + "/instance/" + nextInstance++).getBytes(StandardCharsets.UTF_8)));
            snapshot.pools().forEach((actor, byKey) -> {
                var current = new TreeMap<String, Long>();
                byKey.forEach((key, pool) -> current.put(key, pool.current()));
                values.put(actor, current);
            });
        }

        /** Dispatch on the closed intention vocabulary, then assemble the effect set. */
        Resolution resolve(TypedCommand command, CommandRuleCatalog catalog) {
            details.put("resolver", RESOLVER);
            details.put("commandType", command.type());
            details.put("actorId", snapshot.player().toString());
            switch (command) {
                case TypedCommand.Move move -> {
                    if (snapshot.location() == null) {
                        throw new IllegalStateException("validated movement has no origin");
                    }
                    placements.add(new ResolvedCommit.Placement(snapshot.player(), snapshot.playerRowVersion(),
                            move.destinationId()));
                    // The authored duration of the link followed; the rule gate proved the link exists.
                    var origin = Objects.requireNonNull(catalog, "catalog").locations().get(snapshot.location());
                    if (origin == null) {
                        throw new IllegalStateException("validated movement origin is missing from the pinned catalog");
                    }
                    elapsed = origin.travelSeconds(move.destinationId());
                    var location = details.putObject("location");
                    location.put("from", snapshot.location());
                    location.put("to", move.destinationId());
                    location.put("seconds", elapsed);
                    event("ACTOR_MOVED", EventVisibility.PUBLIC, payload()
                            .put("actorId", snapshot.player().toString())
                            .put("from", snapshot.location()).put("to", move.destinationId())
                            .put("seconds", elapsed));
                }
                case TypedCommand.Wait wait -> {
                    elapsed = wait.seconds();
                    event("TIME_PASSED", EventVisibility.PUBLIC, payload().put("seconds", wait.seconds()));
                }
                case TypedCommand.Speak speech -> {
                    details.put("recipientActorId", speech.recipientActorId().toString());
                    event("SPEECH_DELIVERED", EventVisibility.PUBLIC, payload()
                            .put("speakerActorId", snapshot.player().toString())
                            .put("recipientActorId", speech.recipientActorId().toString())
                            .put("text", speech.text()));
                    snapshot.introductions().forEach(this::introduced);
                    if (speech.topicId() != null) {
                        details.put("topicId", speech.topicId());
                        snapshot.lessons().forEach(lesson -> told(lesson, speech.recipientActorId()));
                        deepened(speech.recipientActorId());
                    }
                    if (speech.promise() != null) {
                        promised(speech);
                    }
                }
                case TypedCommand.Rest rest -> rest(rest, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.DoActivity activity -> activity(activity, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.ChooseMoment chosen -> chosen(chosen, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.Engage engage -> engage(engage, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.Tactical tactical -> tactical(tactical, catalog);
                case TypedCommand.UseAbility use -> ability(use, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.UseItem use -> useItem(use, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.EquipItem equip -> wear(equip.itemInstanceId(), true,
                        Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.UnequipItem unequip -> wear(unequip.itemInstanceId(), false,
                        Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.TransferItem gift -> give(gift);
                case TypedCommand.TradeItems trade -> trade(trade, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.Shopping deal -> shop(deal, Objects.requireNonNull(catalog, "catalog"));
                // The quest commands only start the quest engine below; its step is the command's event.
                case TypedCommand.AcceptQuest accept -> details.put("questId", accept.questId());
                case TypedCommand.SuspendQuest suspend -> details.put("questId", suspend.questId());
                case TypedCommand.ResumeQuest resume -> details.put("questId", resume.questId());
                case TypedCommand.LearnDraft learn -> learn(learn, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.AdvanceCharacter advance -> advance(advance, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.ClaimLoot claim -> claim(claim, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.KeepPromise keep -> {
                    var promise = promise(keep.commitmentId());
                    endedPromise = promise.id();
                    if (promise.debt() == null) {
                        kept(promise, TypedCommand.Promise.Kept.WORD);
                    } else {
                        paid(promise);
                    }
                }
                case TypedCommand.ReleasePromise release -> {
                    var promise = promise(release.commitmentId());
                    endedPromise = promise.id();
                    ended(promise, KnowledgeChange.CommitmentStatus.RELEASED, "PROMISE_RELEASED", payload());
                }
                case TypedCommand.AskRomance ask -> answered(ask.personActorId());
                case TypedCommand.ArrangeMeeting ask -> arranged(ask.personActorId());
                case TypedCommand.ContestStep step -> contested(step, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.EndRomance end -> {
                    details.put("personActorId", end.personActorId().toString());
                    event("ROMANCE_ENDED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                            .put("counterpartyActorId", end.personActorId().toString())
                            .put("step", snapshot.bond().romance().step().token()).put("present", snapshot.bond().romance().together()));
                }
            }
            // What a fight changes is evaluated when it is settled (P22.8).
            if (evaluates(command)) {
                dated(catalog);
                passing(command, catalog);
                quests(command, catalog);
                // Somebody the moment needs may be gone since then.
                passing(command, catalog);
            }
            // One commit carries one award, for the fight it settles and the quests that end with it (P13.6-C).
            if (earned > 0) {
                experience(growth(catalog));
            }
            // Defence in depth: the rule gate bounded the step; the clock itself is bounded again at commit.
            elapsed = WorldClock.advance(snapshot.worldTimeSeconds(), elapsed) - snapshot.worldTimeSeconds();
            // Promises come last, because they wait for the quests and the time of this very command.
            if (evaluates(command)) {
                promises(command, catalog);
                begins(command, catalog);
            }
            details.put("elapsedSeconds", elapsed);
            details.put("turnAdvanced", true);
            details.putNull("pendingDecision");
            var resources = changes();
            var items = new ItemPlan(inventory.changes(), creations, consumptions, equipment);
            if (!itemLines.isEmpty()) {
                details.set("items", itemLines);
            }
            if (!questLines.isEmpty()) {
                details.set("quests", questLines);
            }
            var scopes = new TreeSet<String>();
            resources.forEach(change -> scopes.add(scope(owner(change.resourceId()))));
            placements.forEach(placement -> scopes.add(scope(placement.actorId())));
            removals.forEach(removal -> scopes.add(scope(removal.actorId())));
            scopes.addAll(InventoryWriter.scopes(items));
            if (advancement != null) {
                scopes.add(scope(snapshot.player()));
            }
            return new Resolution(new ResolvedCommit.WorldChange(true, elapsed, mode, null),
                    resources, List.copyOf(placements), List.copyOf(events), JSON.writeValueAsString(details),
                    List.copyOf(scopes), items, List.copyOf(rewards), questChanges, List.copyOf(removals), encounter,
                    progress, recipe, List.copyOf(knowledge), List.copyOf(lives), advancement);
        }

        /**
         * The person spoken to says who they are (P22.4-B, ADR 0076). The event announces the name, and the player knows it from
         * them: every later text then calls the person by name.
         */
        private void introduced(KnownNames.Introduction person) {
            var learned = payload().put("actorId", snapshot.player().toString()).put("personActorId", person.person().toString())
                    .put("knownAs", person.knownAs()).put("name", person.name());
            if (!person.informant().equals(person.person())) {
                learned.put("informantActorId", person.informant().toString());
            }
            event("NAME_LEARNED", EventVisibility.PUBLIC, learned);
            int source = events.size() - 1;
            UUID claim = UUID.nameUUIDFromBytes((snapshot.operationId() + "/name/" + person.person())
                    .getBytes(StandardCharsets.UTF_8));
            knowledge.add(new KnowledgeChange.Claim(claim, KnowledgeRefs.actor(person.person()),
                    KnowledgeChange.Predicate.PROPERTY, null, KnownNames.PROPERTY, JSON.writeValueAsString(person.name()),
                    person.statement(), person.locale(), KnowledgeChange.Disclosure.HOLDERS, KnowledgeChange.Truth.TRUE, null,
                    source));
            knowledge.add(new KnowledgeChange.Belief(UUID.nameUUIDFromBytes((snapshot.operationId() + "/name-known/" + person.person())
                    .getBytes(StandardCharsets.UTF_8)), snapshot.player(), claim, KnowledgeChange.Stance.KNOWS,
                    KnowledgeChange.Acquisition.TOLD, person.informant(), null, null, source));
        }

        /**
         * The person spoken to tells a fact of the chosen topic (P22.5-A, ADR 0077) or a rumor (P22.5-B, ADR 0078). The event carries
         * the words the author wrote, and the player knows them, or has heard them, from that person. The claim is written once in a
         * campaign; a second learner only adds a belief. What an activity finds out has no informant (P22.12-C).
         */
        private void told(Lessons.Lesson lesson, UUID informant) {
            var learned = payload().put("actorId", snapshot.player().toString());
            if (informant != null) {
                learned.put("informantActorId", informant.toString());
            }
            event(lesson.hearsay() ? "RUMOR_HEARD" : "FACT_LEARNED", EventVisibility.PUBLIC,
                    learned.put("statement", lesson.statement()).put("locale", lesson.locale()));
            int source = events.size() - 1;
            UUID claim = lesson.claimId();
            if (claim == null) {
                claim = UUID.nameUUIDFromBytes((snapshot.operationId() + "/fact/" + lesson.factRef()).getBytes(StandardCharsets.UTF_8));
                knowledge.add(new KnowledgeChange.Claim(claim, lesson.subjectRef(), KnowledgeChange.Predicate.STATEMENT,
                        null, null, null, lesson.statement(), lesson.locale(), KnowledgeChange.Disclosure.HOLDERS,
                        KnowledgeChange.Truth.TRUE, null, source, lesson.factRef()));
            }
            knowledge.add(new KnowledgeChange.Belief(UUID.nameUUIDFromBytes((snapshot.operationId() + "/told/" + lesson.factRef())
                    .getBytes(StandardCharsets.UTF_8)), snapshot.player(), claim,
                    lesson.hearsay() ? KnowledgeChange.Stance.RUMORED : KnowledgeChange.Stance.KNOWS,
                    informant == null ? KnowledgeChange.Acquisition.OBSERVED : KnowledgeChange.Acquisition.TOLD, informant, null,
                    lesson.replaces(), source));
        }

        /**
         * The person answers a question of the player's character (P22.7-D, ADR 0091). The event is the only record of a step. Neither the
         * question nor any answer counts as a talk, so asking moves no value of the bond.
         */
        private void answered(UUID person) {
            var romance = snapshot.bond().romance();
            details.put("personActorId", person.toString());
            var answer = payload().put("actorId", snapshot.player().toString()).put("counterpartyActorId", person.toString())
                    .put("step", romance.step().token()).put("answer", romance.answer().token());
            if (romance.answer().reason() != null) {
                answer.put("reason", romance.answer().reason());
            }
            event("ROMANCE_ANSWERED", EventVisibility.PUBLIC, answer);
        }

        /** The scene just played begins a stage of the bond (P22.7-B, ADR 0084). The event is its only record, and nothing takes it back. */
        private void deepened(UUID person) {
            var bond = snapshot.bond();
            if (bond.stageId() != null) {
                event("BOND_DEEPENED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                        .put("counterpartyActorId", person.toString()).put("stageId", bond.stageId()).put("name", bond.name())
                        .put("locale", bond.locale()));
            }
        }

        /**
         * The words just spoken are a promise (P22.5-C, ADR 0079). The event says so without repeating them, because the speech
         * event of the same command carries them; the commitment keeps them for as long as it is open.
         */
        private void promised(TypedCommand.Speak speech) {
            var promise = speech.promise();
            Long due = promise.dueInSeconds() == null ? null : snapshot.worldTimeSeconds() + promise.dueInSeconds();
            var made = parties(snapshot.player(), speech.recipientActorId()).put("basis", promise.kept().wire());
            if (due != null) {
                made.put("dueWorldTime", due);
            }
            event("PROMISE_MADE", EventVisibility.PUBLIC, made);
            knowledge.add(new KnowledgeChange.Commitment(UUID.nameUUIDFromBytes((snapshot.operationId() + "/promise")
                    .getBytes(StandardCharsets.UTF_8)), KnowledgeChange.CommitmentKind.PROMISE, snapshot.player(),
                    speech.recipientActorId(), Promises.subject(promise, speech.recipientActorId()), speech.text(),
                    snapshot.promises().locale(), true, KnowledgeChange.CommitmentDisclosure.PARTIES, due, events.size() - 1));
        }

        /**
         * A lost fight leaves the character owing what was shown before it (P22.12-D2, ADR 0103). It is a promise of theirs like any
         * other, with what has to be done for its words, and nobody has said them. Its time begins where the loss ends. Nothing is owed
         * when the clock has no time left to pay it in.
         */
        private void owed(Defeats.Counted counted) {
            long now = snapshot.worldTimeSeconds() + elapsed;
            var debt = counted.way().owes();
            if (debt == null || counted.creditor() == null || Promises.longestTime(now) == 0) {
                return;
            }
            long due = now + Math.min(debt.seconds(), Promises.longestTime(now));
            String locale = snapshot.promises().locale();
            String terms = debt.terms(locale);
            event("PROMISE_MADE", EventVisibility.PUBLIC, parties(snapshot.player(), counted.creditor())
                    .put("basis", TypedCommand.Promise.Kept.DEBT.wire()).put("definitionId", debt.item()).put("quantity", debt.quantity())
                    .put("dueWorldTime", due).put("statement", terms).put("locale", locale));
            knowledge.add(new KnowledgeChange.Commitment(UUID.nameUUIDFromBytes((snapshot.operationId() + "/promise")
                    .getBytes(StandardCharsets.UTF_8)), KnowledgeChange.CommitmentKind.PROMISE, snapshot.player(), counted.creditor(),
                    debt.subject(), terms, locale, false, KnowledgeChange.CommitmentDisclosure.PARTIES, due, events.size() - 1));
            incurred = debt.to();
        }

        /**
         * What the person says to the meeting the player proposes (P22.10-D, ADR 0096). A yes is a promise of the player's character with
         * the place, its beginning and its end; a no is only said, and changes nothing. Neither takes time.
         */
        private void arranged(UUID person) {
            var proposal = Objects.requireNonNull(snapshot.promises().proposal(), "proposal");
            String locale = snapshot.promises().locale();
            String terms = proposal.terms(locale);
            details.put("personActorId", person.toString());
            if (!proposal.accepted()) {
                event("MEETING_DECLINED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                        .put("counterpartyActorId", person.toString()).put("statement", terms).put("locale", locale));
                return;
            }
            long from = proposal.slot().from();
            long until = proposal.slot().until();
            event("PROMISE_MADE", EventVisibility.PUBLIC, parties(snapshot.player(), person)
                    .put("basis", TypedCommand.Promise.Kept.MEETING.wire()).put("fromWorldTime", from).put("dueWorldTime", until)
                    .put("statement", terms).put("locale", locale));
            knowledge.add(new KnowledgeChange.Commitment(UUID.nameUUIDFromBytes((snapshot.operationId() + "/promise")
                    .getBytes(StandardCharsets.UTF_8)), KnowledgeChange.CommitmentKind.PROMISE, snapshot.player(), person,
                    Meetings.subject(proposal.place().location()), terms, locale, false, KnowledgeChange.CommitmentDisclosure.PARTIES,
                    until, events.size() - 1, from));
        }

        /**
         * Settle a meeting. It is kept once the character was at the place while it lasted, and missed once it is over. When the character
         * comes and the person cannot, or when the time passes for two who travel together already, nobody is to blame and the promise
         * simply ends.
         */
        private void met(Promises.Open promise, TypedCommand command, long now) {
            var meeting = promise.meeting();
            if (meeting.attended(snapshot.location(), snapshot.worldTimeSeconds(), here(command), now)) {
                if (free(promise.creditor(), meeting.free())) {
                    kept(promise, TypedCommand.Promise.Kept.MEETING);
                } else {
                    ended(promise, KnowledgeChange.CommitmentStatus.RELEASED, "PROMISE_RELEASED", payload().put("cause", "absent"));
                }
            } else if (promise.late(now)) {
                if (snapshot.promises().along().contains(promise.creditor())) {
                    ended(promise, KnowledgeChange.CommitmentStatus.RELEASED, "PROMISE_RELEASED", payload().put("cause", "together"));
                } else {
                    broken(promise, "missed");
                }
            }
        }

        /** Whether somebody is alive, not away and nobody's captive after this command, which may just have changed it. */
        private boolean free(UUID person, boolean before) {
            return lives.stream().filter(turn -> turn.actorId().equals(person)).findFirst()
                    .map(turn -> turn.after() == org.rpgengine.world.LifeStatus.ACTIVE).orElse(before);
        }

        /** Where the command leaves the player's character, or null. */
        private String here(TypedCommand command) {
            return command instanceof TypedCommand.Move move ? move.destinationId() : carriedTo == null ? snapshot.location() : carriedTo;
        }

        /**
         * End the promises of the player's character that this command settles, in the order they were made. The time decides first:
         * what is kept too late is broken. Then a promise to come back is kept by speaking with that person after a journey, and
         * one to complete a quest ends with the quest. A promise on the character's word waits for the player to say so, a debt until it is
         * paid, and what somebody else owes is never settled here. A meeting looks at the whole time of the command ({@link #met}).
         */
        private void promises(TypedCommand command, CommandRuleCatalog catalog) {
            long now = snapshot.worldTimeSeconds() + elapsed;
            var quests = catalog == null ? Map.<String, QuestRules.Quest>of() : catalog.quests().quests();
            for (Promises.Open promise : snapshot.promises().open()) {
                if (!promise.debtor().equals(snapshot.player()) || promise.id().equals(endedPromise)) {
                    continue;
                }
                if (promise.meeting() != null) {
                    met(promise, command, now);
                    continue;
                }
                if (promise.late(now)) {
                    if (promise.debt() != null && !free(promise.creditor(), promise.debt().free())) {
                        // Nobody could take the money, so nobody is to blame (P22.12-D2).
                        ended(promise, KnowledgeChange.CommitmentStatus.RELEASED, "PROMISE_RELEASED", payload().put("cause", "gone"));
                    } else {
                        broken(promise, "late");
                    }
                    continue;
                }
                switch (promise.kept(quests)) {
                    case WORD, MEETING, DEBT -> { }
                    case RETURN -> {
                        if (promise.travelled() && command instanceof TypedCommand.Speak speech
                                && speech.recipientActorId().equals(promise.creditor())) {
                            kept(promise, TypedCommand.Promise.Kept.RETURN);
                        }
                    }
                    case QUEST -> {
                        var status = questStatus(promise.questId());
                        if (status == QuestStatus.COMPLETED) {
                            kept(promise, TypedCommand.Promise.Kept.QUEST);
                        } else if (status == QuestStatus.FAILED) {
                            broken(promise, "failed");
                        }
                    }
                }
            }
        }

        /** Status of a quest after this command, or null when it has never moved. */
        private QuestStatus questStatus(String questId) {
            for (var write : questChanges.states()) {
                if (write.questId().equals(questId)) {
                    return write.status();
                }
            }
            var stored = snapshot.stored().states().get(questId);
            return stored == null ? null : stored.status();
        }

        /** The open promise the rule gate accepted. */
        private Promises.Open promise(UUID commitment) {
            return snapshot.promises().open().stream().filter(open -> open.id().equals(commitment)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("validated promise is not open"));
        }

        /** A promise is kept, and the event says how: only the last basis is somebody's word. */
        private void kept(Promises.Open promise, TypedCommand.Promise.Kept basis) {
            ended(promise, KnowledgeChange.CommitmentStatus.FULFILLED, "PROMISE_KEPT", payload().put("basis", basis.wire()));
        }

        /** Hand over what a debt asks for, unworn units of the largest stacks first, and end it (P22.12-D2). */
        private void paid(Promises.Open promise) {
            var debt = promise.debt();
            inventory.pay(snapshot.player(), debt.item(), debt.quantity(), promise.creditor(), snapshot.wornInstances());
            // The units may come from several stacks, so the line names no instance.
            line("GIVEN", debt.item(), null, debt.quantity());
            ended(promise, KnowledgeChange.CommitmentStatus.FULFILLED, "PROMISE_KEPT", payload().put("basis",
                    TypedCommand.Promise.Kept.DEBT.wire()).put("definitionId", debt.item()).put("quantity", debt.quantity()));
        }

        /**
         * A promise can no longer be kept: its time is over ({@code late}), its quest failed ({@code failed}) or the character was not at
         * the meeting ({@code missed}).
         */
        private void broken(Promises.Open promise, String cause) {
            ended(promise, KnowledgeChange.CommitmentStatus.BROKEN, "PROMISE_BROKEN", payload().put("cause", cause));
        }

        /** Announce the end of a promise with its exact words and close the stored commitment. */
        private void ended(Promises.Open promise, KnowledgeChange.CommitmentStatus status, String type, ObjectNode how) {
            var end = parties(promise.debtor(), promise.creditor()).put("statement", promise.terms()).put("locale", promise.locale());
            end.setAll(how);
            event(type, EventVisibility.PUBLIC, end);
            knowledge.add(new KnowledgeChange.Resolution(promise.id(), promise.rowVersion(), status, events.size() - 1));
        }

        /** Payload that names the acting player and the two people of a promise. */
        private ObjectNode parties(UUID debtor, UUID creditor) {
            return payload().put("actorId", snapshot.player().toString()).put("debtorActorId", debtor.toString())
                    .put("creditorActorId", creditor.toString());
        }

        /**
         * Learn a draft as the next version of a recipe (P15.4-B, docs/10 section 9): preview it again with the same pure
         * function and the same rows the rule gate read, then announce the version and record the costs the engine derived.
         * Nothing is spent, moved or executed; the commit stores the row, citing the announcing event.
         */
        private void learn(TypedCommand.LearnDraft learn, CommandRuleCatalog catalog) {
            String pack = snapshot.vocabularies().get(snapshot.player());
            var profile = pack == null ? null : catalog.creative().get(pack);
            org.rpgengine.creative.DraftPreview.Ready ready;
            int version;
            try {
                ready = LearnedRecipes.learnable(profile, learn.draft(), catalog.combat().library().effects(),
                        snapshot.learned());
                version = LearnedRecipes.nextVersion(snapshot.recipes(), learn.recipeId());
            } catch (OperationAdmissionFailure refused) {
                throw new IllegalStateException("validated recipe can no longer be learned", refused);
            }
            var candidate = ready.candidate();
            String abilityId = LearnedRecipes.abilityId(learn.recipeId());
            recipe = new LearnedRecipes.Learning(snapshot.player(), learn.recipeId(), version, learn.draft(), pack,
                    profile.id(), ready.complexity(), candidate.cost(), candidate.focus(), candidate.cooldownRounds(),
                    events.size());
            // The label is the player's wording and stays out of the event, which narration reads.
            event("RECIPE_LEARNED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                    .put("recipeId", learn.recipeId()).put("version", version).put("abilityId", abilityId)
                    .put("actionPoints", candidate.cost()).put("focus", candidate.focus())
                    .put("cooldownRounds", candidate.cooldownRounds()));
            var line = details.putObject("recipe");
            line.put("recipeId", learn.recipeId());
            line.put("version", version);
            line.put("abilityId", abilityId);
            line.put("complexity", ready.complexity());
            line.put("actionPoints", candidate.cost());
            line.put("focus", candidate.focus());
            line.put("cooldownRounds", candidate.cooldownRounds());
        }

        /**
         * Resolve a tactical intention with the combat scheduler over the stored encounter state. The rule gate
         * accepted it on the same rows; a refusal here is a resolver failure. Events keep the scheduler's order; the
         * round time it reports is the elapsed world time and the campaign stays in encounter mode, except after a
         * settlement, which returns it to exploration with no pending decision, pays the challenge of the fight and lets a lost one go on
         * as its author wrote.
         */
        private void tactical(TypedCommand.Tactical tactical, CommandRuleCatalog catalog) {
            var state = snapshot.encounter();
            if (state == null) {
                throw new IllegalStateException("validated tactical intention has no encounter state");
            }
            progress = switch (tactical) {
                case TypedCommand.CombatUseItem use -> combatItem(use, state, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.ReadyItem ready -> readyItem(ready, state, Objects.requireNonNull(catalog, "catalog"));
                case TypedCommand.CombatUseDraft draft -> useDraft(draft, state, Objects.requireNonNull(catalog, "catalog"));
                default -> CombatScheduler.apply(state, tactical.intent(), draws::value, tactics);
            };
            // Only a settlement reaches NARRATIVE_RESUME, and it is the one way back to exploration (ADR 0036).
            mode = progress.last().phase() == EncounterPhase.NARRATIVE_RESUME ? CampaignMode.EXPLORATION
                    : CampaignMode.ENCOUNTER;
            elapsed = progress.elapsedSeconds();
            // The player's Health lives in its pool: the plan's net change becomes the commit's resource effect.
            String health = state.profile().health();
            var pool = pool(snapshot.player(), health);
            if (pool != null) {
                values.get(snapshot.player()).put(health, pool.current() + progress.playerHealthDelta());
            }
            // Likewise Focus (P11.4). A delta needs the pool: the gate read the same rows when it allowed the cost.
            if (progress.playerFocusDelta() != 0) {
                String focus = state.profile().focus();
                var focusPool = focus == null ? null : pool(snapshot.player(), focus);
                if (focusPool == null) {
                    throw new IllegalStateException("validated Focus cost has no pool");
                }
                values.get(snapshot.player()).put(focus, focusPool.current() + progress.playerFocusDelta());
            }
            for (var use : progress.ammunition()) {
                inventory.consume(use.instance(), use.quantity());
                consumptions.add(new ItemPlan.Consumption(use.definition(), use.quantity()));
                line("CONSUMED", use.definition(), use.instance(), use.quantity());
            }
            for (TacticalPlan.Note note : progress.notes()) {
                events.add(new ResolvedCommit.Event(note.byPlayer() ? snapshot.player() : null, null,
                        note.internal() ? EventVisibility.INTERNAL : EventVisibility.PUBLIC,
                        new CampaignEvent.Body(note.type(), EVENT_VERSION, EVENT_VERSION,
                                CanonicalJson.write(note.payload()))));
            }
            details.set("combat", JSON.readTree(CanonicalJson.write(progress.summary())));
            if (mode == CampaignMode.EXPLORATION) {
                fightReward(state, catalog);
                if (snapshot.defeat() != null && EncounterOutcome.decide(state).lost()) {
                    defeated(state, snapshot.defeat());
                    owed(snapshot.defeat());
                }
            }
        }

        /**
         * Let a lost fight go on the way that was named when it began (P22.12-D, ADR 0102). It has no dice and never fails: it takes only
         * what could be taken when the fight began and is still there and not worn, only raises Health, and passes only the time the
         * clock still takes in one step. Whatever happened at the place of the fight is announced before the character is somewhere
         * else, because who was there saw it.
         */
        private void defeated(EncounterState state, Defeats.Counted counted) {
            var way = counted.way();
            String player = snapshot.player().toString();
            long room = Math.min(WorldClock.MAX_STEP_SECONDS, WorldClock.END_SECONDS - snapshot.worldTimeSeconds()) - elapsed;
            long passed = Math.max(0, Math.min(way.seconds(), room));
            elapsed += passed;
            var words = way.outcome().get(snapshot.promises().locale());
            var suffered = payload().put("actorId", player).put("encounterId", state.id().toString()).put("defeatId", way.id())
                    .put("statement", words.text()).put("locale", words.locale()).put("seconds", passed);
            if (counted.by() != null) {
                suffered.put("byActorId", counted.by().toString());
            }
            event("DEFEAT_SUFFERED", EventVisibility.PUBLIC, suffered);
            for (Defeats.Loss loss : way.losses()) {
                int units = (int) Math.min(counted.risks().getOrDefault(loss.item(), 0), inventory.spendable(snapshot.player(),
                        loss.item(), snapshot.wornInstances()));
                if (units == 0) {
                    continue;
                }
                inventory.spend(snapshot.player(), loss.item(), units, snapshot.wornInstances());
                consumptions.add(new ItemPlan.Consumption(loss.item(), units));
                line("LOST", loss.item(), null, units);
                event("ITEM_TAKEN", EventVisibility.PUBLIC, payload().put("actorId", player).put("definitionId", loss.item())
                        .put("quantity", units));
            }
            String health = state.profile().health();
            var pool = pool(snapshot.player(), health);
            if (pool != null) {
                long before = value(snapshot.player(), health);
                long after = Math.max(before, Math.min(pool.maximum(), way.health()));
                if (after > before) {
                    values.get(snapshot.player()).put(health, after);
                    event("RESOURCE_RECOVERED", EventVisibility.PUBLIC, payload().put("actorId", player).put("resourceKey", health)
                            .put("amount", after - before).put("before", before).put("after", after));
                }
            }
            if (way.to() == null || way.to().equals(snapshot.location()) || snapshot.location() == null) {
                return;
            }
            carriedTo = way.to();
            placements.add(new ResolvedCommit.Placement(snapshot.player(), snapshot.playerRowVersion(), carriedTo));
            details.putObject("location").put("from", snapshot.location()).put("to", carriedTo).put("seconds", passed);
            event("ACTOR_MOVED", EventVisibility.PUBLIC, payload().put("actorId", player).put("from", snapshot.location())
                    .put("to", carriedTo).put("cause", "defeat"));
        }

        /**
         * Pay the challenge a settled fight's template names, unless the verdict does not earn it or it was already paid
         * (P13.6-C). The verdict is decided from the same stored state the scheduler settled, so both agree.
         */
        private void fightReward(EncounterState state, CommandRuleCatalog catalog) {
            var growth = growth(catalog);
            String template = snapshot.growth().encounterTemplate();
            var source = growth == null || template == null ? null : catalog.progression().challenges().get(template);
            if (source == null) {
                return;
            }
            var plan = ChallengeRewards.plan(snapshot.player().toString(), snapshot.growth().settled(),
                    List.of(new ChallengeRewards.Fight(state.id(), source, EncounterOutcome.decide(state))));
            plan.settlements().forEach(this::settle);
            earned += plan.xp();
        }

        /** The growth profile of the player's pack, or null when it declares none or the save has no character record. */
        private ProgressionRules.Growth growth(CommandRuleCatalog catalog) {
            String pack = snapshot.vocabularies().get(snapshot.player());
            return catalog == null || pack == null || snapshot.growth().stored() == null ? null
                    : catalog.progression().growth().get(pack);
        }

        /**
         * Award the experience this resolution earned, once: the total rises, every level it crosses leaves its points pending and
         * raises the Health and Focus maxima, and no current value changes. A total at its bound absorbs the excess instead of
         * failing, so a fight can always be left.
         */
        private void experience(ProgressionRules.Growth growth) {
            var stored = snapshot.growth().stored();
            var before = stored.standing();
            long gained = Math.min(earned, Advancement.MAX_XP - before.xp());
            if (gained <= 0) {
                return;
            }
            Pool health = pool(snapshot.player(), growth.health());
            Pool focus = growth.focus() == null ? null : pool(snapshot.player(), growth.focus());
            var award = Advancement.award(growth.profile(), before, gained, capacity(health), capacity(focus));
            var maxima = new ArrayList<AdvancementChange.Maximum>();
            raise(maxima, health, award.health());
            raise(maxima, focus, award.focus());
            var after = award.after();
            advancement = new AdvancementChange(snapshot.player(), stored.rowVersion(), after, null, null, null, maxima);
            event("EXPERIENCE_GAINED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                    .put("amount", gained).put("total", after.xp()));
            if (!award.gains().isEmpty()) {
                var reached = payload().put("actorId", snapshot.player().toString()).put("level", after.level())
                        .put("trainingPoints", after.trainingPoints()).put("attributePoints", after.attributePoints());
                var gains = reached.putArray("gains");
                award.gains().forEach(gain -> gains.addObject().put("level", gain.level())
                        .put("trainingPoints", gain.trainingPoints()).put("attributePoints", gain.attributePoints()));
                event("LEVEL_GAINED", EventVisibility.PUBLIC, reached);
            }
            // An award changes no part of the build, so its list of changes stays empty.
            summary(gained, before, after);
        }

        /**
         * Spend points on one choice (P13.6-D), decided again by the same rules over the record read under the same lock. The
         * change carries the whole map with one value a step higher, or the one ability learned, and never a pool.
         */
        private void advance(TypedCommand.AdvanceCharacter advance, CommandRuleCatalog catalog) {
            var stored = snapshot.growth().stored();
            var rules = catalog.progression().rules(snapshot.vocabularies().get(snapshot.player()), catalog.characters());
            var option = stored == null || rules == null ? null
                    : AdvancementPreview.option(rules, stored.standing(), stored.build(), advance.purchase());
            if (option == null || !option.available()) {
                throw new IllegalStateException("validated advancement choice can no longer be bought");
            }
            var outcome = option.outcome();
            var build = outcome.build();
            // A purchase raises one value by one step, so the preview lists exactly one difference.
            var change = option.changes().getFirst();
            advancement = new AdvancementChange(snapshot.player(), stored.rowVersion(), outcome.standing(),
                    change.kind() == AdvancementPreview.Kind.ATTRIBUTE ? build.attributes() : null,
                    change.kind() == AdvancementPreview.Kind.SKILL ? build.skills() : null,
                    change.kind() == AdvancementPreview.Kind.ABILITY ? change.key() : null, List.of());
            event("CHARACTER_ADVANCED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                    .put("kind", change.kind().name()).put("id", change.key()).put("from", change.from()).put("to", change.to())
                    .put("trainingCost", outcome.trainingCost()).put("attributeCost", outcome.attributeCost()));
            summary(0, stored.standing(), outcome.standing()).addObject().put("kind", change.kind().name())
                    .put("id", change.key()).put("from", change.from()).put("to", change.to());
        }

        /**
         * Take one lot whole (P13.6-E), from the lots read under the same lock. The opponent existed only in its template, so its
         * units enter the ledger here: one settlement under the lot's own key, one creation citing it and one public event. The
         * units join the inventory before the quest step, so an objective that asks for them can end in the same commit.
         */
        private void claim(TypedCommand.ClaimLoot claim, CommandRuleCatalog catalog) {
            String player = snapshot.player().toString();
            var open = snapshot.growth().lots().stream().filter(lot -> lot.is(claim.encounterId(), claim.lotId())).findFirst()
                    .orElse(null);
            if (open == null || !(open.loot().claim(claim.lotId(), player) instanceof EncounterLoot.Claimed taken)) {
                throw new IllegalStateException("validated lot can no longer be claimed");
            }
            var move = taken.transfer();
            var rule = catalog.characters().items().get(move.definitionId());
            if (rule == null) {
                throw new IllegalStateException("claimed item is missing from the pinned catalog");
            }
            inventory.deposit(snapshot.player(), move.definitionId(), rule.maxStack(), move.quantity());
            var body = payload().put("encounterId", claim.encounterId().toString()).put("lotId", claim.lotId())
                    .put("fromParticipantId", move.fromParticipantId()).put("unequipped", move.unequipped());
            body.putArray("items").addObject().put("definitionId", move.definitionId()).put("quantity", move.quantity());
            rewards.add(new ResolvedCommit.Reward(move.sourceKey(), move.recipientKey(), JSON.writeValueAsString(body)));
            creations.add(new ItemPlan.Creation(snapshot.player(), move.definitionId(), move.quantity(),
                    ItemPlan.SourceKind.REWARD, move.sourceKey(), events.size()));
            event("ITEM_CREATED", EventVisibility.PUBLIC, payload().put("actorId", player).put("recipientActorId", player)
                    .put("definitionId", move.definitionId()).put("quantity", move.quantity()).put("sourceKey", move.sourceKey()));
            line("CREATED", move.definitionId(), null, move.quantity());
        }

        /** Write the receipt's advancement block; the returned list takes the parts of the build a purchase changes. */
        private ArrayNode summary(long gained, Advancement.Standing before, Advancement.Standing after) {
            var line = details.putObject("advancement");
            line.put("gained", gained);
            line.put("experience", after.xp());
            line.put("fromLevel", before.level());
            line.put("level", after.level());
            line.put("trainingPoints", after.trainingPoints());
            line.put("attributePoints", after.attributePoints());
            return line.putArray("changes");
        }

        /** Only the maximum matters to an award, so it reads each pool as empty; an actor without the pool has none to raise. */
        private static Advancement.Pool capacity(Pool pool) {
            return new Advancement.Pool(0, pool == null ? 0 : Math.toIntExact(pool.maximum()));
        }

        /** Record the raised maximum of an existing pool; an unchanged one is not written. */
        private static void raise(List<AdvancementChange.Maximum> maxima, Pool pool, Advancement.Pool after) {
            if (pool != null && after.maximum() != pool.maximum()) {
                maxima.add(new AdvancementChange.Maximum(pool.id(), pool.rowVersion(), after.maximum()));
            }
        }

        /** Record one settlement as the planner formed it; the ledger refuses a second one for the same source. */
        private void settle(ChallengeRewards.Settlement due) {
            rewards.add(new ResolvedCommit.Reward(due.sourceKey(), due.recipientKey(), CanonicalJson.write(due.form())));
        }

        /**
         * Use an item in a fight: its contract runs exactly as in exploration (its events and the unit consumed come
         * first), with an allied target standing in for a campaign actor, then the scheduler pays the action and takes
         * over the Health values the effects left. A target naming the player is the player's own actor.
         */
        private TacticalPlan combatItem(TypedCommand.CombatUseItem use, EncounterState state, CommandRuleCatalog catalog) {
            boolean ally = use.targetId() != null && !use.targetId().equals(state.player().id());
            combatAlly = ally ? state.participant(use.targetId()) : null;
            allyHealth = ally ? combatAlly.health() : null;
            useItem(new TypedCommand.UseItem(use.itemInstanceId(), use.targetId() == null || ally ? List.of()
                    : List.of(snapshot.player())), catalog);
            var pool = pool(snapshot.player(), state.profile().health());
            if (pool == null) {
                throw new IllegalStateException("validated item use has no Health pool");
            }
            var stack = snapshot.stacks().stream().filter(held -> held.id().equals(use.itemInstanceId())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            int playerHealth = Math.toIntExact(value(snapshot.player(), state.profile().health()) - pool.minimum());
            var outcome = new CombatScheduler.ItemOutcome(stack.definition(), playerHealth, allyHealth,
                    ally ? allyHealth - combatAlly.health() : 0);
            return CombatScheduler.useItem(state, (org.rpgengine.combat.TacticalIntent.UseItem) use.intent(), outcome,
                    draws::value, nextOrdinal);
        }

        /**
         * Use a draft in a fight (P15.4-B, docs/10 section 9): preview it again with the same pure function and the same
         * rows the rule gate read, then let the scheduler resolve the candidate like a frozen ability. The receipt records the
         * derived costs, so the player sees what the engine charged rather than anything the draft proposed. Nothing is
         * learned or stored beyond the fight's own facts: the use under the reserved candidate ID, the pools and the effects.
         */
        private TacticalPlan useDraft(TypedCommand.CombatUseDraft use, EncounterState state, CommandRuleCatalog catalog) {
            org.rpgengine.combat.CombatAbility candidate;
            try {
                candidate = DraftUse.candidate(catalog, state, use.draft(), snapshot.learned());
            } catch (OperationAdmissionFailure refused) {
                throw new IllegalStateException("validated draft is no longer usable", refused);
            }
            var line = details.putObject("draft");
            line.put("abilityId", candidate.id());
            line.put("actionPoints", candidate.cost());
            line.put("focus", candidate.focus());
            line.put("cooldownRounds", candidate.cooldownRounds());
            return CombatScheduler.useDraft(state, (org.rpgengine.combat.TacticalIntent.UseDraft) use.intent(), candidate,
                    draws::value);
        }

        /**
         * Ready or stow an item in a fight (P11.5, ADR 0034). The rule gate proved the equipment rules on the same rows. The
         * player's new Guard, armor and attacks are computed here, once, from the pinned item data with the same arithmetic as
         * entry, and the scheduler takes them over with the action's cost. The assignment changes only when the scheduler
         * readied the item: a declared-action tick that fells the player first leaves the equipment as it was.
         */
        private TacticalPlan readyItem(TypedCommand.ReadyItem ready, EncounterState state, CommandRuleCatalog catalog) {
            var stack = inventory.find(ready.itemInstanceId())
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            var item = catalog.characters().items().get(stack.definition());
            if (item == null || item.gear().slot() == null) {
                throw new IllegalStateException("validated equipment is missing from the pinned catalog");
            }
            boolean equip = "equip".equals(ready.change());
            var worn = new ArrayList<>(snapshot.worn());
            var wornInstances = new java.util.HashSet<>(snapshot.wornInstances());
            if (equip) {
                worn.add(stack.definition());
                wornInstances.add(stack.id());
            } else if (!worn.remove(stack.definition()) || !wornInstances.remove(stack.id())) {
                throw new IllegalStateException("validated worn item is not worn");
            }
            var gear = org.rpgengine.combat.ReadiedGear.of(state.profile(), state.player().sheet(), worn,
                    catalog.combat().library().gear(), snapshot.skills());
            // The unworn stacks the new attacks can spend, in the identity order the stored state reads them in.
            var consumed = new TreeSet<String>();
            gear.attacks().forEach(attack -> {
                if (attack.ammunition() != null) {
                    consumed.add(attack.ammunition());
                }
            });
            var ammunition = snapshot.stacks().stream().filter(held -> held.owner().equals(snapshot.player())
                            && consumed.contains(held.definition()) && !wornInstances.contains(held.id()) && held.quantity() > 0)
                    .map(held -> new EncounterState.Ammunition(held.id(), held.definition(), held.quantity())).toList();
            var outcome = new CombatScheduler.ReadyOutcome(stack.id(), stack.definition(), item.gear().slot(), equip, gear,
                    ammunition);
            var plan = CombatScheduler.ready(state, (org.rpgengine.combat.TacticalIntent.Ready) ready.intent(), outcome,
                    draws::value);
            boolean readied = plan.participants().stream().anyMatch(update -> update.readied() != null);
            if (readied) {
                equipment.add(equip ? new ItemPlan.Equip(snapshot.player(), stack.id())
                        : new ItemPlan.Unequip(snapshot.player(), stack.id()));
                details.put("itemInstanceId", stack.id().toString());
                details.put("definitionId", stack.definition());
                line(equip ? "EQUIPPED" : "UNEQUIPPED", stack.definition(), stack.id(), 1);
            }
            return plan;
        }

        /**
         * Tell what the calendar wrote on the time that has passed (P22.10-B, ADR 0094), oldest first. The event is the only record that it
         * was told, so a command that cannot read the pinned catalog tells nothing and the next one catches up.
         */
        private void dated(CommandRuleCatalog catalog) {
            if (catalog == null) {
                return;
            }
            String locale = snapshot.promises().locale();
            catalog.calendar().due(snapshot.worldTimeSeconds() + elapsed, snapshot.announced()).stream().limit(MAX_DATED).forEach(due -> {
                WorldCalendar.Word name = due.name().in(locale);
                var happened = payload().put("eventId", due.id()).put("name", name.text()).put("locale", name.locale()).put("at", due.at());
                if (due.description() != null) {
                    var description = due.description().in(locale);
                    happened.put("statement", description.text()).put("statementLocale", description.locale());
                }
                if (due.place() != null) {
                    happened.put("placeId", due.place());
                }
                event("DATED_EVENT", EventVisibility.PUBLIC, happened);
            });
        }

        /**
         * Run the quest engine over the facts this command's effects produce, record its steps, and let the lives change that wait
         * for what is now true. Skipped when the command carries no pinned catalog or
         * when nothing in the content depends on what the player did. The player's current location, the destination of a move or of a
         * defeat and the recorded visits all count as visited; a move also records its origin, so a place the player
         * started in is not forgotten once they leave it.
         */
        private void quests(TypedCommand command, CommandRuleCatalog catalog) {
            if (catalog == null || !catalog.remembersDeeds()) {
                return;
            }
            var stored = snapshot.stored();
            var visited = new LinkedHashSet<String>(stored.visited());
            var newVisits = new ArrayList<QuestChanges.VisitWrite>();
            if (snapshot.location() != null) {
                visited.add(snapshot.location());
            }
            if (command instanceof TypedCommand.Move || carriedTo != null) {
                for (String place : new String[] {snapshot.location(), here(command)}) {
                    if (place != null && !stored.visited().contains(place)) {
                        newVisits.add(new QuestChanges.VisitWrite(snapshot.player(), place));
                    }
                }
                visited.add(here(command));
            }
            var said = snapshot.society().facts().with(said(command));
            // The activity this command does counts at once, and so does its success.
            var social = command instanceof TypedCommand.DoActivity activity ? said.did(activity.activityId()).with(succeeded
                    ? List.of(new SocialFacts.Succeeded(activity.activityId())) : List.of()) : said;
            var world = new QuestPlan.World() {
                // A moment can still pass after the quests and lives, and what begins last already knows how it ended.
                @Override public SocialFacts social() { return social.with(decided()); }

                @Override public boolean visited(String location) { return visited.contains(location); }

                @Override public long possessed(String item) { return inventory.total(snapshot.player(), item); }

                // The clock as it reads once this command's own duration has passed.
                @Override public long worldTime() { return snapshot.worldTimeSeconds() + elapsed; }

                // Faction clocks as committed before this command; its own clock changes are recorded at commit.
                @Override public long clock(String faction, String clock) { return stored.clock(faction, clock); }

                @Override
                public void grant(String item, int quantity) {
                    var rule = catalog.characters().items().get(item);
                    if (rule == null) {
                        throw new IllegalStateException("rewarded item is missing from the pinned catalog");
                    }
                    inventory.deposit(snapshot.player(), item, rule.maxStack(), quantity);
                }
            };
            QuestPlan.Request request = switch (command) {
                case TypedCommand.AcceptQuest accept -> new QuestPlan.Request(QuestPlan.Action.ACCEPT, accept.questId());
                case TypedCommand.SuspendQuest suspend -> new QuestPlan.Request(QuestPlan.Action.SUSPEND, suspend.questId());
                case TypedCommand.ResumeQuest resume -> new QuestPlan.Request(QuestPlan.Action.RESUME, resume.questId());
                default -> null;
            };
            var growth = growth(catalog);
            var result = QuestPlan.evaluate(catalog.quests(), stored.states(), world, request,
                    ResolvedCommit.MAX_EVENTS - events.size() - (growth == null ? 0 : AWARD_EVENTS)
                            - snapshot.promises().open().size() - Math.min(Lives.MAX_CHANGES, snapshot.people().size())
                            - (catalog.moments().isEmpty() ? 0 : MOMENT_EVENTS));
            // What the endings are worth is decided before they are announced, because a milestone shares the settlement
            // of the quest's items (P13.6-C). A challenge the settled fight of this command already paid is not paid again.
            var settled = new LinkedHashSet<>(snapshot.growth().settled());
            rewards.forEach(paid -> settled.add(paid.sourceKey()));
            var plan = growth == null ? null : ChallengeRewards.plan(snapshot.player().toString(), settled,
                    endings(result.steps(), catalog));
            if (plan != null) {
                plan.settlements().forEach(due -> owed.put(due.sourceKey(), due));
            }
            var indexes = new ArrayList<Integer>();
            for (QuestPlan.Step step : result.steps()) {
                indexes.add(events.size());
                announce(step);
            }
            questChanges = QuestChanges.of(result, indexes, newVisits);
            if (plan != null) {
                plan.settlements().stream().filter(due -> due.sourceKey().startsWith(ChallengeRewards.CHALLENGE_PREFIX))
                        .forEach(this::settle);
                earned += plan.xp();
            }
            var states = new LinkedHashMap<>(stored.states());
            states.putAll(result.after());
            facts = QuestPlan.facts(catalog.quests(), states, world);
            lives(command, facts);
        }

        /** The endings that are worth experience, in the order they happened; the quest engine creates their items itself. */
        private static List<ChallengeRewards.Claim> endings(List<QuestPlan.Step> steps, CommandRuleCatalog catalog) {
            var claims = new ArrayList<ChallengeRewards.Claim>();
            for (QuestPlan.Step step : steps) {
                if (step instanceof QuestPlan.Ended ended) {
                    var outcome = ended.outcome();
                    var worth = catalog.progression().quest(ended.questId(), outcome.id());
                    if (worth != null) {
                        claims.add(new ChallengeRewards.Quest(ended.questId(), outcome.id(),
                                outcome.kind().ends() == org.rpgengine.quests.QuestStatus.COMPLETED, worth.challenge(),
                                worth.milestone(), List.of()));
                    }
                }
            }
            return claims;
        }

        /** What this command itself says and settles between the player's character and the world (P22.8). */
        private List<SocialFacts.Fact> said(TypedCommand command) {
            var said = new ArrayList<SocialFacts.Fact>();
            String person = snapshot.society().spokenTo();
            if (command instanceof TypedCommand.Speak speech && person != null) {
                said.add(new SocialFacts.Met(person));
                said.add(new SocialFacts.SpokenWith(person));
                if (speech.promise() != null) {
                    said.add(new SocialFacts.Promise(person, SocialFacts.PromiseState.OPEN));
                }
                if (snapshot.bond().stageId() != null) {
                    said.add(new SocialFacts.Stage(person, snapshot.bond().stageId()));
                }
            }
            if (snapshot.promises().proposal() != null && snapshot.promises().proposal().accepted()) {
                said.add(new SocialFacts.Promise(snapshot.promises().proposal().person(), SocialFacts.PromiseState.OPEN));
            }
            if (incurred != null) {
                said.add(new SocialFacts.Promise(incurred, SocialFacts.PromiseState.OPEN));
            }
            if (contestOver != null) {
                said.add(contestOver);
            }
            // An attempt that failed found nothing out (P22.12-C).
            if (snapshot.attempt() == null || succeeded) {
                snapshot.lessons().forEach(lesson -> said.add(lesson.hearsay() ? new SocialFacts.Heard(lesson.factRef())
                        : new SocialFacts.Learned(lesson.factRef())));
            }
            if (progress != null && snapshot.society().settled() != null) {
                progress.notes().stream().filter(note -> note.type().equals("ENCOUNTER_SETTLED")).forEach(note -> said.addAll(
                        SocialFacts.Fight.settled(snapshot.society().settled(), (String) note.payload().get("outcome"))));
            }
            return said;
        }

        /**
         * Let the changes of a life happen that are now due (P22.6-A, ADR 0080), at most one for each person. The player sees one that
         * happens where the command leaves them, to somebody they can perceive, and then knows it in the author's words. Any other
         * change is an internal event: the player has to hear of it.
         */
        private void lives(TypedCommand command, QuestPredicate.Facts world) {
            String here = here(command);
            for (Lives.Person person : snapshot.people()) {
                var change = lives.size() == Lives.MAX_CHANGES ? null : person.next(world);
                if (change == null) {
                    continue;
                }
                String after = person.after(change);
                boolean seen = person.open() && here != null && here.equals(person.location() != null ? person.location() : after);
                var text = change.fact().text().get(snapshot.promises().locale());
                var payload = payload().put("subjectActorId", person.id().toString()).put("before", person.status().token())
                        .put("after", change.to().token()).put("statement", text.text()).put("locale", text.locale());
                event("LIFE_CHANGED", seen ? EventVisibility.PUBLIC : EventVisibility.INTERNAL, payload);
                int source = events.size() - 1;
                String fact = change.fact().ref();
                lives.add(new Lives.Turn(person.id(), person.rowVersion(), change.id(), person.status(), change.to(), after, fact,
                        source));
                if (seen) {
                    UUID claim = UUID.nameUUIDFromBytes((snapshot.operationId() + "/fact/" + fact).getBytes(StandardCharsets.UTF_8));
                    knowledge.add(new KnowledgeChange.Claim(claim, person.subjectRef(), KnowledgeChange.Predicate.STATEMENT,
                            null, null, null, text.text(), text.locale(), KnowledgeChange.Disclosure.HOLDERS,
                            KnowledgeChange.Truth.TRUE, null, source, fact));
                    knowledge.add(new KnowledgeChange.Belief(UUID.nameUUIDFromBytes((snapshot.operationId() + "/seen/" + fact)
                            .getBytes(StandardCharsets.UTF_8)), snapshot.player(), claim, KnowledgeChange.Stance.KNOWS,
                            KnowledgeChange.Acquisition.OBSERVED, null, null, null, source));
                }
            }
        }

        /**
         * Emit the event, receipt line and (for an ending) the reward settlement and reward-sourced item
         * creations of one quest step. Steps of a secret quest stay engine-internal until it ends.
         */
        private void announce(QuestPlan.Step step) {
            String player = snapshot.player().toString();
            var visibility = step.secret() && !(step instanceof QuestPlan.Ended) ? EventVisibility.INTERNAL
                    : EventVisibility.PUBLIC;
            var payload = payload().put("actorId", player).put("questId", step.questId());
            String kind;
            switch (step) {
                case QuestPlan.Discovered ignored -> {
                    kind = "DISCOVERED";
                    event("QUEST_AVAILABLE", visibility, payload);
                }
                case QuestPlan.Accepted accepted -> {
                    kind = "ACCEPTED";
                    payload.put("automatic", accepted.automatic());
                    event("QUEST_ACCEPTED", visibility, payload);
                }
                case QuestPlan.Suspended ignored -> {
                    kind = "SUSPENDED";
                    event("QUEST_SUSPENDED", visibility, payload);
                }
                case QuestPlan.Resumed ignored -> {
                    kind = "RESUMED";
                    event("QUEST_RESUMED", visibility, payload);
                }
                case QuestPlan.ObjectiveSatisfied satisfied -> {
                    kind = "OBJECTIVE";
                    payload.put("objectiveId", satisfied.objectiveId());
                    event("QUEST_OBJECTIVE_SATISFIED", visibility, payload);
                }
                case QuestPlan.Ended ended -> {
                    var outcome = ended.outcome();
                    boolean completed = outcome.kind().ends() == org.rpgengine.quests.QuestStatus.COMPLETED;
                    kind = completed ? "COMPLETED" : "FAILED";
                    String source = "quest:" + step.questId() + ":outcome";
                    int xp = owed.containsKey(source) ? owed.get(source).xp() : 0;
                    payload.put("outcomeId", outcome.id()).put("outcomeKind", outcome.kind().wire());
                    if (!outcome.rewards().isEmpty() || xp > 0) {
                        payload.put("sourceKey", source);
                    }
                    event(completed ? "QUEST_COMPLETED" : "QUEST_FAILED", visibility, payload);
                    settle(source, ended, xp);
                }
            }
            if (visibility == EventVisibility.PUBLIC) {
                var line = questLines.addObject().put("kind", kind).put("questId", step.questId());
                if (step instanceof QuestPlan.ObjectiveSatisfied satisfied) {
                    line.put("objectiveId", satisfied.objectiveId());
                }
                if (step instanceof QuestPlan.Ended ended) {
                    line.put("outcomeId", ended.outcome().id());
                }
            }
        }

        /**
         * Settle an ending's rewards once: one reward settlement for the player under the quest's source
         * key, and for each rewarded definition one ledger creation citing that settlement and one
         * announcing event. The units themselves were already deposited in the inventory model. The settlement
         * names the quest's own experience only when it has some, so an ending without any is recorded as before P13.6-C.
         */
        private void settle(String source, QuestPlan.Ended ended, int xp) {
            var granted = ended.outcome().rewards();
            if (granted.isEmpty() && xp == 0) {
                return;
            }
            var items = JSON.createArrayNode();
            for (QuestRules.Reward reward : granted) {
                items.addObject().put("definitionId", reward.item()).put("quantity", reward.quantity());
            }
            var body = payload().put("questId", ended.questId()).put("outcomeId", ended.outcome().id());
            body.set("items", items);
            if (xp > 0) {
                body.put("xp", xp);
            }
            rewards.add(new ResolvedCommit.Reward(source, snapshot.player().toString(),
                    JSON.writeValueAsString(body)));
            for (QuestRules.Reward reward : granted) {
                creations.add(new ItemPlan.Creation(snapshot.player(), reward.item(), reward.quantity(),
                        ItemPlan.SourceKind.REWARD, source, events.size()));
                event("ITEM_CREATED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                        .put("recipientActorId", snapshot.player().toString()).put("definitionId", reward.item())
                        .put("quantity", reward.quantity()).put("sourceKey", source));
                line("CREATED", reward.item(), null, reward.quantity());
            }
        }

        /**
         * Freeze and announce an encounter entry. The rule gate proved the template applies here, its profile is
         * the player's vocabulary, the player has the mapped attributes and a standing Health pool, and the opening
         * target is lawful; a contradiction is a resolver failure. The single public event lists the observable
         * roster (every participant is observable in P11.1; concealed participants need registered concealment).
         *
         * @throws OperationAdmissionFailure when a prepared fight no longer freezes to the definition it was admitted with
         */
        private void engage(TypedCommand.Engage engage, CommandRuleCatalog catalog) {
            var authored = catalog.combat().templates().get(engage.encounterId());
            if (authored == null) {
                throw new IllegalStateException("validated encounter is missing from the pinned catalog");
            }
            var plan = snapshot.plan();
            if ((plan == null) != (engage.planId() == null)) {
                throw new IllegalStateException("a prepared fight and the entry that names it belong together");
            }
            var template = plan == null ? authored : plan.fight(authored);
            // The same derivation encounter planning uses, so a prepared fight reads the player as entry does (P13.2-C.2).
            var facts = EntryFacts.of(snapshot, catalog, template.pack());
            // Deterministic identity: a retried resolution of this operation freezes the same encounter, and a prepared fight
            // keeps the identity its definition was hashed with.
            UUID id = plan != null ? plan.encounter()
                    : UUID.nameUUIDFromBytes((snapshot.operationId() + "/encounter").getBytes(StandardCharsets.UTF_8));
            var frozen = facts.freeze(id, template, engage.openingStrike(), catalog.combat().library());
            if (plan != null && !frozen.definitionHash().equals(plan.definitionHash())) {
                // Another engine version may freeze differently: refuse rather than start a fight nobody admitted.
                throw new OperationAdmissionFailure(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
            }
            mode = CampaignMode.ENCOUNTER;
            var announced = payload().put("actorId", snapshot.player().toString()).put("encounterId", id.toString())
                    .put("templateId", template.id()).put("location", template.location())
                    .put("zone", template.playerZone()).put("openingPolicy", template.opening().wire());
            if (engage.openingStrike() != null) {
                announced.put("openingStrike", engage.openingStrike());
            }
            if (snapshot.defeat() != null) {
                // The way the player was shown (P22.12-D), and what it can take: the settlement of a lost fight reads both back from here.
                announced.put("defeatId", snapshot.defeat().way().id());
                var risks = snapshot.defeat().risks();
                if (!risks.isEmpty()) {
                    var listed = announced.putArray("defeatRisks");
                    snapshot.defeat().way().losses().stream().filter(loss -> risks.containsKey(loss.item())).forEach(loss -> listed
                            .addObject().put("definitionId", loss.item()).put("quantity", risks.get(loss.item())));
                }
            }
            var roster = announced.putArray("participants");
            for (var participant : frozen.participants().subList(1, frozen.participants().size())) {
                roster.addObject().put("id", participant.id()).put("side", participant.side().wire())
                        .put("zone", participant.zone());
            }
            encounter = new ResolvedCommit.EncounterEntry(frozen, events.size());
            event("ENCOUNTER_STARTED", EventVisibility.PUBLIC, announced);
            var line = details.putObject("encounter");
            line.put("encounterId", id.toString());
            line.put("templateId", template.id());
            if (plan != null) {
                // Internal only: the receipt copies named members, and this is not one of them.
                line.put("planId", plan.id().toString());
            }
            line.put("phase", "ENTERING");
            line.put("zone", template.playerZone());
            line.put("profileHash", facts.profile().hash());
            line.put("definitionHash", frozen.definitionHash());
            line.put("openingPolicy", template.opening().wire());
            if (engage.openingStrike() == null) {
                line.putNull("openingStrike");
            } else {
                line.put("openingStrike", engage.openingStrike());
            }
        }

        /**
         * Rest under a pinned policy. One recorded percentile draw decides interruption when the policy can
         * be interrupted; then each restored pool rises by the policy amount (halved when interrupted) up to
         * its maximum, and an uninterrupted rest ends every listed condition the player has. One event
         * announces the rest, then one event per changed pool and per ended condition. The time the rest takes
         * becomes the command's elapsed world time.
         */
        private void rest(TypedCommand.Rest command, CommandRuleCatalog catalog) {
            var policy = catalog.rests().get(command.restId());
            if (policy == null) {
                throw new IllegalStateException("validated rest policy is missing from the pinned catalog");
            }
            boolean interrupted = false;
            var rest = details.putObject("rest");
            rest.put("restId", command.restId());
            var announced = payload().put("actorId", snapshot.player().toString()).put("restId", command.restId());
            if (policy.interruptible()) {
                int ordinal = nextOrdinal++;
                int draw = draws.value(ordinal, RestRules.INTERRUPTION_SIDES);
                if (draw < 1 || draw > RestRules.INTERRUPTION_SIDES) {
                    throw new IllegalStateException("draw outside its bound");
                }
                interrupted = RestRules.interrupted(policy, draw);
                rest.put("drawOrdinal", ordinal);
                announced.put("drawOrdinal", ordinal);
            }
            elapsed = RestRules.elapsedSeconds(policy, interrupted);
            rest.put("interrupted", interrupted);
            rest.put("seconds", elapsed);
            announced.put("interrupted", interrupted).put("seconds", elapsed);
            event(interrupted ? "REST_INTERRUPTED" : "REST_COMPLETED", EventVisibility.PUBLIC, announced);
            for (var restores : policy.restores().entrySet()) {
                Pool pool = pool(snapshot.player(), restores.getKey());
                if (pool == null) {
                    continue;
                }
                long before = value(snapshot.player(), restores.getKey());
                long added = RestRules.restored(restores.getValue(), interrupted, pool.maximum() - before);
                if (added == 0) {
                    continue;
                }
                values.get(snapshot.player()).put(restores.getKey(), before + added);
                event("RESOURCE_RECOVERED", EventVisibility.PUBLIC, payload()
                        .put("actorId", snapshot.player().toString()).put("resourceKey", restores.getKey())
                        .put("amount", added).put("before", before).put("after", before + added));
            }
            if (!interrupted) {
                var ended = rest.putArray("conditionsEnded");
                for (String condition : policy.removes()) {
                    if (snapshot.conditions().contains(condition)) {
                        removals.add(new ResolvedCommit.ConditionRemoval(snapshot.player(), condition));
                        ended.add(condition);
                        event("CONDITION_REMOVED", EventVisibility.PUBLIC, payload()
                                .put("actorId", snapshot.player().toString()).put("conditionId", condition));
                    }
                }
            }
        }

        /**
         * An activity (P22.10-C): it is told with the author's words, then what it costs and uses up, then what comes of it. The time it
         * takes becomes the command's elapsed world time, and the event keeps the day it began on, which a daily limit counts. With a
         * check it is an attempt (P22.12-A): the event already says how it went, and time, costs and items are gone either way. What it
         * finds out (P22.12-C) follows at once, unless it failed.
         */
        private void activity(TypedCommand.DoActivity command, CommandRuleCatalog catalog) {
            var activity = catalog.activities().get(command.activityId());
            if (activity == null) {
                throw new IllegalStateException("validated activity is missing from the pinned catalog");
            }
            elapsed = activity.seconds();
            details.put("activityId", command.activityId());
            String locale = snapshot.promises().locale();
            var name = activity.name().get(locale);
            var done = payload().put("actorId", snapshot.player().toString()).put("activityId", command.activityId())
                    .put("name", name.text()).put("locale", name.locale()).put("seconds", elapsed)
                    .put("day", WorldClock.read(snapshot.worldTimeSeconds()).day());
            if (!activity.description().isEmpty()) {
                var description = activity.description().get(locale);
                done.put("statement", description.text()).put("statementLocale", description.locale());
            }
            var check = activity.check();
            if (check != null) {
                var attempt = attempted(check);
                var words = (succeeded ? check.success() : check.failure()).get(locale);
                done.set("attempt", attempt);
                done.put("result", words.text()).put("resultLocale", words.locale());
                details.set("attempt", attempt.deepCopy());
            }
            event("ACTIVITY_DONE", EventVisibility.PUBLIC, done);
            boolean brought = check == null || succeeded;
            if (brought) {
                snapshot.lessons().forEach(lesson -> told(lesson, null));
            }
            carryOut(activity.contract(), activity.items(), brought ? activity.contract() : check.setback(), catalog);
        }

        /**
         * Decide an attempt with the figures the rule gate admitted. Two recorded dice decide it; one that every pair of dice would
         * bring off is not rolled.
         *
         * @return what counted, the dice and how it went
         */
        private ObjectNode attempted(Attempts.Check check) {
            var odds = snapshot.attempt();
            if (odds == null || odds.figures().hopeless()) {
                throw new IllegalStateException("validated attempt has no chance");
            }
            var figures = odds.figures();
            var cast = figures.certain() ? new Cast(List.of(), List.of()) : cast();
            succeeded = figures.certain() || cast.succeeds(figures);
            return attempt(check, figures, cast, succeeded);
        }

        /** The dice of one roll and their ordinals within the operation; both are empty when nothing was rolled. */
        private record Cast(List<Integer> dice, List<Integer> ordinals) {
            /** Whether these dice reach the difficulty; only for a roll. */
            private boolean succeeds(CheckRules.Figures figures) {
                return figures.succeeds(dice.getFirst(), dice.getLast());
            }
        }

        /** Draw the dice of one attempt. */
        private Cast cast() {
            var dice = new ArrayList<Integer>();
            var drawn = new ArrayList<Integer>();
            while (dice.size() < CheckRules.DICE) {
                dice.add(die(CheckRules.SIDES, drawn));
            }
            return new Cast(dice, drawn);
        }

        /** Record what counted in a roll, the dice and how it went. */
        private ObjectNode attempt(Attempts.Rolled rolled, CheckRules.Figures figures, Cast cast, boolean success) {
            var attempt = payload().put("success", success).put("difficulty", figures.difficulty().token())
                    .put("score", figures.difficulty().score()).put("attributeKey", rolled.attribute())
                    .put("attribute", figures.attribute()).put("skillId", rolled.skill()).put("rank", figures.rank())
                    .put("circumstances", figures.circumstances()).put("bonus", figures.bonus()).put("percent", figures.percent());
            attempt.set("dice", numbers(cast.dice()));
            attempt.set("drawOrdinals", numbers(cast.ordinals()));
            return attempt;
        }

        /**
         * One step in a contest with a person (P22.12-B). An approach is rolled also when it cannot fail, because a success far above its
         * score counts twice; giving the person what they want is not. The event says what was tried, how it went and how the contest
         * stands then, and it is the contest's only record. The step that decides it also tells how it ended, and has the effects of that
         * end. It takes no time.
         */
        private void contested(TypedCommand.ContestStep command, CommandRuleCatalog catalog) {
            var open = snapshot.contest();
            var option = open == null || !open.contest().id().equals(command.contestId()) ? null : open.option(command.stepId());
            if (option == null || option.hopeless()) {
                throw new IllegalStateException("validated step belongs to no open contest");
            }
            var contest = open.contest();
            String locale = snapshot.promises().locale();
            var name = contest.name().get(locale);
            var text = option.text().get(locale);
            var told = payload().put("actorId", snapshot.player().toString())
                    .put("counterpartyActorId", command.personActorId().toString()).put("contestId", contest.key())
                    .put("name", name.text()).put("locale", name.locale()).put("stepId", option.id())
                    .put("statement", text.text()).put("statementLocale", text.locale()).put("round", open.round())
                    .put("day", WorldClock.read(snapshot.worldTimeSeconds()).day());
            ContestRules.Step step;
            if (option.odds() == null) {
                step = ContestRules.known(open.standing());
            } else {
                var figures = option.odds().figures();
                var cast = cast();
                step = ContestRules.tried(open.standing(), option.rolled(), cast.dice().getFirst(), cast.dice().getLast());
                var attempt = attempt(option.approach(), figures, cast, cast.succeeds(figures));
                told.set("attempt", attempt);
                details.set("attempt", attempt.deepCopy());
                if (option.offence() != null) {
                    var why = option.offence().why().get(locale);
                    told.put("offence", why.text()).put("offenceLocale", why.locale());
                }
            }
            var after = step.after();
            told.put("gained", step.gained()).put("pressed", step.pressed()).put("goal", after.goal()).put("pressure", after.pressure());
            details.put("personActorId", command.personActorId().toString());
            var line = details.putObject("contest").put("gained", step.gained()).put("pressed", step.pressed())
                    .put("goal", after.goal()).put("goalMax", ContestRules.GOAL).put("pressure", after.pressure())
                    .put("pressureMax", ContestRules.PRESSURE);
            boolean won = after.result() == ContestRules.Result.WON;
            if (after.result() != ContestRules.Result.OPEN) {
                contestOver = new SocialFacts.ContestOver(contest.key(), after.result().token());
                var words = (won ? contest.success() : contest.failure()).get(locale);
                told.put("result", contestOver.result()).put("outcome", words.text()).put("outcomeLocale", words.locale());
                line.put("result", contestOver.result());
                if (!won) {
                    line.put("againAfterDays", contest.againAfterDays());
                }
            }
            event("CONTEST_STEP", EventVisibility.PUBLIC, told);
            if (contestOver != null) {
                runEffects(won ? contest.prize() : contest.setback(), List.of(), catalog);
            }
        }

        /**
         * Pay what an activity or a choice costs, use up its items, then let happen what comes of it.
         *
         * @param outcome the contract whose effects happen: the same one, or the setback of an attempt that failed
         */
        private void carryOut(CommandRuleCatalog.Ability contract, Map<String, Integer> items, CommandRuleCatalog.Ability outcome,
                CommandRuleCatalog catalog) {
            pay(contract);
            items.forEach((item, units) -> {
                inventory.spend(snapshot.player(), item, units, snapshot.wornInstances());
                consumptions.add(new ItemPlan.Consumption(item, units));
                line("CONSUMED", item, null, units);
                event("ITEM_SPENT", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString())
                        .put("definitionId", item).put("quantity", units));
            });
            runEffects(outcome, List.of(), catalog);
        }

        /**
         * The player decides in the open moment (P22.11). The event tells it in the author's words and is over with the moment; then the
         * choice costs what it costs and has its effects. A choice takes no time.
         */
        private void chosen(TypedCommand.ChooseMoment command, CommandRuleCatalog catalog) {
            var open = snapshot.moments().open();
            var moment = catalog.moments().get(command.momentId());
            var choice = moment == null ? null : moment.choice(command.choiceId());
            if (choice == null || open == null || !open.id().equals(command.momentId())) {
                throw new IllegalStateException("validated choice belongs to no open moment");
            }
            details.put("momentId", open.id()).put("choiceId", choice.id());
            momentOver = true;
            endedChoice = choice.id();
            String locale = snapshot.promises().locale();
            var outcome = choice.outcome().get(locale);
            endMoment(open.id(), moment, with(moment, payload().put("choice", choice.text().get(locale).text())
                    .put("statement", outcome.text()).put("statementLocale", outcome.locale()),
                    person -> Objects.equals(person.location(), snapshot.location())));
            carryOut(choice.contract(), choice.items(), choice.contract(), catalog);
        }

        /**
         * Let the open moment pass when the player had the author's number of commands, is somewhere else or in a fight, when its hours are
         * over or when somebody it needs is no longer there. While it can still be offered nothing is decided and nothing is said of a
         * decision; after the last offer the default way out holds.
         */
        private void passing(TypedCommand command, CommandRuleCatalog catalog) {
            var open = snapshot.moments().open();
            if (catalog == null || open == null || endedMoment != null) {
                return;
            }
            var moment = catalog.moments().get(open.id());
            long now = snapshot.worldTimeSeconds() + elapsed;
            if (mode == CampaignMode.EXPLORATION && snapshot.moments().turn() - open.turn() < moment.exchanges()
                    && open.place().equals(here(command)) && moment.hours().open(now)
                    && present(command, now, null).containsAll(moment.with())) {
                return;
            }
            momentOver = open.offer() >= moment.offers();
            var passed = payload();
            if (momentOver) {
                endedChoice = Moments.OTHERWISE;
                if (!moment.otherwise().isEmpty()) {
                    var words = moment.otherwise().get(snapshot.promises().locale());
                    passed.put("statement", words.text()).put("statementLocale", words.locale());
                }
            }
            endMoment(open.id(), moment, passed);
        }

        /** Announce that a moment ended, with what is known of how. The event is its only record. */
        private void endMoment(String id, Moments.Moment moment, ObjectNode how) {
            var name = moment.name().get(snapshot.promises().locale());
            endedMoment = id;
            how.put("actorId", snapshot.player().toString()).put("momentId", id).put("name", name.text()).put("locale", name.locale())
                    .put("over", momentOver).put("day", WorldClock.read(snapshot.worldTimeSeconds() + elapsed).day());
            if (endedChoice != null) {
                how.put("choiceId", endedChoice);
            }
            event("MOMENT_ENDED", EventVisibility.PUBLIC, how);
        }

        /** What the end of a moment makes so for the conditions of this very command; one that passes for now makes nothing so. */
        private List<SocialFacts.Fact> decided() {
            return momentOver ? List.of(new SocialFacts.MomentOver(endedMoment), new SocialFacts.Chose(endedMoment, endedChoice))
                    : List.of();
        }

        /**
         * Let one moment begin where the command leaves the player, when none is open ({@link Moments#next}). It comes last, after
         * everything it may depend on, and waits for the next command when this one has no room for its events. An ending tells its
         * epilogue right after the opening, and that event closes its route.
         */
        private void begins(TypedCommand command, CommandRuleCatalog catalog) {
            String here = here(command);
            if (catalog == null || catalog.moments().isEmpty() || here == null || mode != CampaignMode.EXPLORATION
                    || snapshot.moments().open() != null && endedMoment == null || events.size() >= ResolvedCommit.MAX_EVENTS) {
                return;
            }
            long now = snapshot.worldTimeSeconds() + elapsed;
            var stage = snapshot.moments();
            String id = Moments.next(catalog, stage, here, now, present(command, now, catalog), endedMoment, facts);
            if (id == null) {
                return;
            }
            var moment = catalog.moments().get(id);
            var ending = moment.ending();
            if (ending != null && events.size() + 2 > ResolvedCommit.MAX_EVENTS) {
                return;
            }
            String locale = snapshot.promises().locale();
            var name = moment.name().get(locale);
            var opening = moment.opening().get(locale);
            long day = WorldClock.read(now).day();
            var before = stage.past().get(id);
            event("MOMENT_BEGAN", EventVisibility.PUBLIC, with(moment, payload().put("actorId", snapshot.player().toString())
                    .put("momentId", id).put("name", name.text()).put("locale", name.locale()).put("statement", opening.text())
                    .put("statementLocale", opening.locale()).put("offer", before == null ? 1 : before.offers() + 1)
                    .put("open", moment.asks()).put("turn", stage.turn()).put("day", day).put("placeId", here), person -> true));
            if (ending != null) {
                var epilogue = ending.epilogue().get(locale);
                event("ENDING_REACHED", EventVisibility.PUBLIC, payload().put("actorId", snapshot.player().toString()).put("momentId", id)
                        .put("name", name.text()).put("locale", name.locale()).put("route", ending.route())
                        .put("statement", epilogue.text()).put("statementLocale", epilogue.locale()).put("day", day));
            }
        }

        /**
         * Name the people a moment is about, so that they remember it. A moment that passes names nobody: whoever it needed may be the
         * reason.
         *
         * @param there who of them is there. When a moment begins everybody is. A companion can have been sent home while it waited, and
         *        then the choice is made without them.
         */
        private ObjectNode with(Moments.Moment moment, ObjectNode told, Predicate<Moments.Person> there) {
            var people = told.putArray("withActorIds");
            moment.with().stream().map(snapshot.moments().cast()::get).filter(Objects::nonNull).filter(there)
                    .map(person -> person.id().toString()).sorted().forEach(people::add);
            return told;
        }

        /**
         * The people moments wait for who are where the command leaves the player. Somebody whose life just changed is not taken to be
         * there: the next command sees where that left them.
         *
         * @param catalog pinned rules when the people have to be there for certain, also if this command makes one of them join the player
         *        or part ways; null to take everybody as they were before it
         */
        private Set<String> present(TypedCommand command, long now, CommandRuleCatalog catalog) {
            String here = here(command);
            var ended = new LinkedHashMap<UUID, KnowledgeChange.CommitmentStatus>();
            for (var change : knowledge) {
                if (change instanceof KnowledgeChange.Resolution resolved) {
                    ended.put(resolved.commitmentId(), resolved.status());
                }
            }
            var present = new LinkedHashSet<String>();
            snapshot.moments().cast().forEach((definition, person) -> {
                if (here != null && lives.stream().noneMatch(turn -> turn.actorId().equals(person.id()))
                        && here.equals(person.place(snapshot.location(), here, now, ended))
                        && (catalog == null || !turning(person, catalog.relationships().get(definition))
                                || here.equals(person.turned(snapshot.location(), here, now, ended)))) {
                    present.add(definition);
                }
            });
            return present;
        }

        /**
         * Whether something in this command can make a person travel with the player, or end that. How much a bond moves is reckoned at
         * commit, so everything that moves it the right way counts.
         *
         * @param rules what the pinned content declares for that person, or null
         */
        private boolean turning(Moments.Person person, RelationshipRules rules) {
            if (rules == null || rules.companion() == null) {
                return false;
            }
            String id = person.id().toString();
            return events.stream().flatMap(event -> {
                var told = JSON.readTree(event.body().payload());
                return switch (event.body().eventType()) {
                    case "SPEECH_DELIVERED" -> toward(id, told.path("recipientActorId"),
                            rules.causesOf(RelationshipRules.Trigger.SPOKEN_TO));
                    case "ITEM_TRANSFERRED" -> toward(id, told.path("toActorId"), rules.given(told.path("reception").asString(null)));
                    case "ITEM_TRADED" -> toward(id, told.path("counterpartyActorId"),
                            rules.causesOf(RelationshipRules.Trigger.TRADE));
                    case "PROMISE_KEPT" -> toward(id, told.path("creditorActorId"),
                            rules.causesOf(RelationshipRules.Trigger.PROMISE_KEPT));
                    case "PROMISE_BROKEN" -> toward(id, told.path("creditorActorId"),
                            rules.causesOf(RelationshipRules.Trigger.PROMISE_BROKEN));
                    case "CONTEST_STEP" -> contestOver == null ? Stream.<RelationshipRules.Cause>empty()
                            : toward(id, told.path("counterpartyActorId"), rules.causesOf(RelationshipRules.Trigger.CONTEST_ENDED,
                                    SocialFacts.ContestOver.local(contestOver.contest()), contestOver.result()));
                    case "QUEST_COMPLETED", "QUEST_FAILED", "ENCOUNTER_SETTLED", "MOMENT_ENDED" -> rules.causes().stream()
                            .filter(cause -> cause.on().ends() && cause.on() != RelationshipRules.Trigger.CONTEST_ENDED);
                    default -> Stream.<RelationshipRules.Cause>empty();
                };
            }).anyMatch(cause -> cause.dimension().equals(rules.companion().dimension()) && cause.delta() > 0 != person.along());
        }

        /** The causes when what happened was done to that person, else none. */
        private static Stream<RelationshipRules.Cause> toward(String person, JsonNode to, List<RelationshipRules.Cause> causes) {
            return person.equals(to.asString("")) ? causes.stream() : Stream.empty();
        }

        /**
         * Ability use: announce, pay every nonzero cost exactly, then run top-level {@code pre}
         * nodes before {@code post} nodes, each group in authored order.
         */
        private void ability(TypedCommand.UseAbility use, CommandRuleCatalog catalog) {
            var ability = catalog.abilities().get(use.abilityId());
            if (ability == null) {
                throw new IllegalStateException("validated ability is missing from the pinned catalog");
            }
            details.put("abilityId", use.abilityId());
            var targets = details.putArray("targetActorIds");
            use.targetActorIds().forEach(target -> targets.add(target.toString()));
            var announced = payload().put("actorId", snapshot.player().toString()).put("abilityId", use.abilityId());
            announced.set("targetActorIds", targets.deepCopy());
            event("ABILITY_USED", EventVisibility.PUBLIC, announced);
            pay(ability);
            runEffects(ability, use.targetActorIds(), catalog);
        }

        /** Pay every nonzero cost of a contract exactly, in the order of its resource keys. */
        private void pay(CommandRuleCatalog.Ability ability) {
            for (var cost : new TreeMap<>(ability.costs()).entrySet()) {
                if (cost.getValue() == 0) {
                    continue;
                }
                // CommandRules proved affordability under the same lock; a mismatch is a defect.
                Pool pool = pool(snapshot.player(), cost.getKey());
                if (pool == null) {
                    throw new IllegalStateException("validated cost has no pool");
                }
                long before = value(snapshot.player(), cost.getKey());
                long after = before - cost.getValue();
                if (after < pool.minimum()) {
                    throw new IllegalStateException("validated cost is not payable");
                }
                values.get(snapshot.player()).put(cost.getKey(), after);
                event("RESOURCE_SPENT", EventVisibility.PUBLIC, payload()
                        .put("actorId", snapshot.player().toString()).put("resourceKey", cost.getKey())
                        .put("amount", cost.getValue()).put("before", before).put("after", after));
            }
        }

        /**
         * Item use: announce, use up one unit when the contract consumes, then run the contract's
         * effect program exactly like an ability's. The rule gate proved the instance is held, unworn
         * when consumed, and that the item declares a runnable use contract.
         */
        private void useItem(TypedCommand.UseItem use, CommandRuleCatalog catalog) {
            var stack = inventory.find(use.itemInstanceId())
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            var rule = catalog.items().get(stack.definition());
            if (rule == null || rule.use() == null) {
                throw new IllegalStateException("validated item has no use contract");
            }
            details.put("itemInstanceId", use.itemInstanceId().toString());
            details.put("definitionId", stack.definition());
            var targets = details.putArray("targetActorIds");
            use.targetActorIds().forEach(target -> targets.add(target.toString()));
            var announced = payload().put("actorId", snapshot.player().toString())
                    .put("itemInstanceId", use.itemInstanceId().toString()).put("definitionId", stack.definition())
                    .put("consumed", rule.use().consumes() ? 1 : 0);
            announced.set("targetActorIds", targets.deepCopy());
            event("ITEM_USED", EventVisibility.PUBLIC, announced);
            if (rule.use().consumes()) {
                inventory.consume(use.itemInstanceId(), 1);
                consumptions.add(new ItemPlan.Consumption(stack.definition(), 1));
                line("CONSUMED", stack.definition(), use.itemInstanceId(), 1);
            }
            runEffects(rule.use().contract(), use.targetActorIds(), catalog);
        }

        /** Run top-level {@code pre} nodes before {@code post} nodes, each group in authored order. */
        private void runEffects(CommandRuleCatalog.Ability contract, List<UUID> targets, CommandRuleCatalog catalog) {
            var ordered = new ArrayList<Integer>();
            for (String timing : List.of("pre", "post")) {
                for (int index = 0; index < contract.effects().size(); index++) {
                    if (contract.effects().get(index).timing().equals(timing)) {
                        ordered.add(index);
                    }
                }
            }
            for (int index : ordered) {
                effect(contract.effects().get(index), "effects/" + index, contract, targets, catalog);
            }
            details.set("calculations", calculations);
        }

        /** Put on or take off one held instance; the rule gate proved the constraints, commit re-proves them. */
        private void wear(UUID instance, boolean equip, CommandRuleCatalog catalog) {
            var stack = inventory.find(instance)
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            var item = catalog.characters().items().get(stack.definition());
            if (item == null) {
                throw new IllegalStateException("validated item is missing from the pinned catalog");
            }
            equipment.add(equip ? new ItemPlan.Equip(snapshot.player(), instance)
                    : new ItemPlan.Unequip(snapshot.player(), instance));
            details.put("itemInstanceId", instance.toString());
            details.put("definitionId", stack.definition());
            event(equip ? "ITEM_EQUIPPED" : "ITEM_UNEQUIPPED", EventVisibility.PUBLIC, payload()
                    .put("actorId", snapshot.player().toString()).put("itemInstanceId", instance.toString())
                    .put("definitionId", stack.definition()).put("slot", item.gear().slot())
                    .put("hands", item.gear().hands()));
            line(equip ? "EQUIPPED" : "UNEQUIPPED", stack.definition(), instance, 1);
        }

        /** Gift units of an instance to the recipient. */
        private void give(TypedCommand.TransferItem gift) {
            var taste = snapshot.bond().taste();
            if (taste == RelationshipRules.Taste.REFUSED) {
                declined(gift);
                return;
            }
            var stack = move(gift.itemInstanceId(), gift.quantity(), snapshot.player(), gift.recipientActorId());
            details.put("recipientActorId", gift.recipientActorId().toString());
            var given = payload().put("fromActorId", snapshot.player().toString())
                    .put("toActorId", gift.recipientActorId().toString()).put("itemInstanceId", stack.id().toString())
                    .put("definitionId", stack.definition()).put("quantity", gift.quantity());
            if (taste != null) {
                // The player sees how the person takes it, which is how a taste is learned (P22.7-B).
                given.put("reception", taste.token());
            }
            event("ITEM_TRANSFERRED", EventVisibility.PUBLIC, given);
            line("GIVEN", stack.definition(), stack.id(), gift.quantity());
        }

        /** The person does not take what the player offers: nothing changes hands, and both know it (P22.7-B). */
        private void declined(TypedCommand.TransferItem gift) {
            var stack = inventory.find(gift.itemInstanceId())
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            details.put("recipientActorId", gift.recipientActorId().toString());
            event("GIFT_DECLINED", EventVisibility.PUBLIC, payload().put("fromActorId", snapshot.player().toString())
                    .put("toActorId", gift.recipientActorId().toString()).put("definitionId", stack.definition())
                    .put("quantity", gift.quantity()));
            line("DECLINED", stack.definition(), stack.id(), gift.quantity());
        }

        /**
         * Exchange both sides in one event: offered units move to the counterparty first, requested
         * units to the player second, so every merge sees the stacks in the same order on every run.
         */
        private void trade(TypedCommand.TradeItems trade, CommandRuleCatalog catalog) {
            UUID counterparty = trade.counterpartyActorId();
            details.put("counterpartyActorId", counterparty.toString());
            var offered = JSON.createArrayNode();
            var requested = JSON.createArrayNode();
            long given = 0;
            long received = 0;
            for (var line : trade.offered()) {
                var stack = move(line.itemInstanceId(), line.quantity(), snapshot.player(), counterparty);
                given = Math.addExact(given, worth(catalog, stack.definition(), line.quantity()));
                offered.addObject().put("itemInstanceId", stack.id().toString()).put("definitionId", stack.definition())
                        .put("quantity", line.quantity());
                line("GIVEN", stack.definition(), stack.id(), line.quantity());
            }
            for (var line : trade.requested()) {
                var stack = move(line.itemInstanceId(), line.quantity(), counterparty, snapshot.player());
                received = Math.addExact(received, worth(catalog, stack.definition(), line.quantity()));
                requested.addObject().put("itemInstanceId", stack.id().toString()).put("definitionId", stack.definition())
                        .put("quantity", line.quantity());
                line("RECEIVED", stack.definition(), stack.id(), line.quantity());
            }
            if (given < received) {
                throw new IllegalStateException("validated trade is unbalanced");
            }
            var body = payload().put("actorId", snapshot.player().toString())
                    .put("counterpartyActorId", counterparty.toString());
            body.set("offered", offered);
            body.set("requested", requested);
            body.put("givenValue", given).put("receivedValue", received);
            event("ITEM_TRADED", EventVisibility.PUBLIC, body);
        }

        /**
         * A purchase or a sale (P17.1-D.3): the goods move first, then the money, so money never merges into what is sold. Both are
         * transfers, so the deal creates and destroys nothing. The event is the one of every trade, with the money as the other
         * side, and {@code shop} in the receipt tells the price.
         */
        private void shop(TypedCommand.Shopping deal, CommandRuleCatalog catalog) {
            MerchantRules rules = Objects.requireNonNull(snapshot.prices(), "prices");
            UUID merchant = deal.merchantActorId();
            boolean buys = deal instanceof TypedCommand.BuyItems;
            UUID seller = buys ? merchant : snapshot.player();
            UUID payer = buys ? snapshot.player() : merchant;
            var goods = JSON.createArrayNode();
            long worth = 0;
            long price = 0;
            for (var line : deal.lines()) {
                var stack = move(line.itemInstanceId(), line.quantity(), seller, payer);
                long value = worth(catalog, stack.definition(), 1);
                long unit = buys ? rules.asks(Math.toIntExact(value)) : rules.pays(Math.toIntExact(value));
                if (unit < 1) {
                    throw new IllegalStateException("validated goods have no price");
                }
                worth = Math.addExact(worth, Math.multiplyExact(value, line.quantity()));
                price = Math.addExact(price, Math.multiplyExact(unit, line.quantity()));
                goods.addObject().put("itemInstanceId", stack.id().toString()).put("definitionId", stack.definition())
                        .put("quantity", line.quantity());
                line(buys ? "RECEIVED" : "GIVEN", stack.definition(), stack.id(), line.quantity());
            }
            int coins = Math.toIntExact(price);
            inventory.pay(payer, rules.currency(), coins, seller);
            // The money may come from several stacks, so its line names no instance.
            line(buys ? "GIVEN" : "RECEIVED", rules.currency(), null, coins);
            var money = JSON.createArrayNode();
            money.addObject().put("definitionId", rules.currency()).put("quantity", coins);
            long paid = Math.multiplyExact((long) rules.currencyValue(), coins);
            details.put("counterpartyActorId", merchant.toString());
            details.putObject("shop").put("kind", buys ? "BUY" : "SELL").put("merchantActorId", merchant.toString())
                    .put("currencyId", rules.currency()).put("price", coins);
            var body = payload().put("actorId", snapshot.player().toString()).put("counterpartyActorId", merchant.toString());
            body.set("offered", buys ? money : goods);
            body.set("requested", buys ? goods : money);
            body.put("givenValue", buys ? paid : worth).put("receivedValue", buys ? worth : paid);
            event("ITEM_TRADED", EventVisibility.PUBLIC, body);
        }

        /** Declared value of units of a definition; the rule gate refused unpriced items. */
        private static long worth(CommandRuleCatalog catalog, String definition, int quantity) {
            var rule = catalog.items().get(definition);
            if (rule == null || rule.value() == null) {
                throw new IllegalStateException("validated trade item has no value");
            }
            return Math.multiplyExact((long) rule.value(), quantity);
        }

        /** Move units between two actors in the model, returning the source stack as it was before the move. */
        private InventoryModel.Stack move(UUID instance, int quantity, UUID from, UUID to) {
            var stack = inventory.find(instance)
                    .orElseThrow(() -> new IllegalStateException("validated item instance is missing"));
            if (!stack.owner().equals(from)) {
                throw new IllegalStateException("validated item instance changed owner");
            }
            inventory.transfer(instance, quantity, to);
            return stack;
        }

        /**
         * Record one item line of the player's receipt. A created line names no instance: the units
         * may have merged into an existing stack, so no single instance identifies them.
         */
        private void line(String kind, String definition, UUID instance, int quantity) {
            var line = itemLines.addObject().put("kind", kind).put("definitionId", definition);
            if (instance != null) {
                line.put("itemInstanceId", instance.toString());
            }
            line.put("quantity", quantity);
        }

        /** Execute one supported node; the rule gate already refused unsupported programs. */
        private void effect(EffectProgram.Effect effect, String path, CommandRuleCatalog.Ability ability,
                List<UUID> targets, CommandRuleCatalog catalog) {
            switch (effect) {
                case EffectProgram.Conditional branch -> {
                    var ordinals = new ArrayList<Integer>();
                    boolean holds = bool(branch.when(), ordinals);
                    calculation(path + "/when", "condition", JSON.getNodeFactory().booleanNode(holds), ordinals);
                    var chosen = holds ? branch.then() : branch.otherwise();
                    String label = holds ? "/then/" : "/else/";
                    for (int index = 0; index < chosen.size(); index++) {
                        effect(chosen.get(index), path + label + index, ability, targets, catalog);
                    }
                }
                case EffectProgram.ModifyResource change -> modify(change, path, ability, targets);
                case EffectProgram.Heal heal -> heal(heal, path, ability, targets, catalog);
                case EffectProgram.CreateItem create -> create(create, path, targets, catalog);
                case EffectProgram.Unsupported unsupported ->
                        throw new IllegalStateException("unsupported effect reached local resolution");
            }
        }

        /**
         * Create units for each affected actor. The units merge into the recipient's open stacks of the
         * item first, then open new stacks; each recipient gets one creation ledger entry citing this
         * operation and effect path as its source, and one announcing event. A recipient that is not
         * the player is announced as an engine-internal event, because another actor's inventory is
         * hidden information.
         */
        private void create(EffectProgram.CreateItem create, String path, List<UUID> targets,
                CommandRuleCatalog catalog) {
            var item = catalog.characters().items().get(create.item());
            if (item == null) {
                throw new IllegalStateException("created item is missing from the pinned catalog");
            }
            List<UUID> recipients = create.target().equals("self") || targets.isEmpty()
                    ? List.of(snapshot.player()) : targets;
            for (UUID recipient : recipients) {
                String source = snapshot.operationId() + "#" + path;
                creations.add(new ItemPlan.Creation(recipient, create.item(), create.quantity(),
                        ItemPlan.SourceKind.EFFECT, source, events.size()));
                inventory.deposit(recipient, create.item(), item.maxStack(), create.quantity());
                event("ITEM_CREATED", recipient.equals(snapshot.player()) ? EventVisibility.PUBLIC
                        : EventVisibility.INTERNAL, payload().put("actorId", snapshot.player().toString())
                        .put("recipientActorId", recipient.toString()).put("definitionId", create.item())
                        .put("quantity", create.quantity()).put("path", path).put("sourceKey", source));
                if (recipient.equals(snapshot.player())) {
                    line("CREATED", create.item(), null, create.quantity());
                }
            }
        }

        /**
         * Evaluate the amount once, then apply it to every affected actor in order. A value
         * outside the pool bounds is clamped (healing never exceeds the maximum, loss never
         * passes the minimum); an actor without a pool of that key in the ability's vocabulary
         * is recorded as explicitly unaffected instead of receiving an invented pool.
         */
        private void modify(EffectProgram.ModifyResource change, String path, CommandRuleCatalog.Ability ability,
                List<UUID> targets) {
            var ordinals = new ArrayList<Integer>();
            long amount = number(change.amount(), ordinals);
            calculation(path + "/amount", "amount", JSON.getNodeFactory().numberNode(amount), ordinals);
            // "self" is the actor; "target"/"targets" are the explicit targets, or the actor itself
            // for a self-policy ability that accepts none.
            List<UUID> affected = change.target().equals("self") || targets.isEmpty()
                    ? List.of(snapshot.player()) : targets;
            var payload = payload().put("actorId", snapshot.player().toString()).put("path", path)
                    .put("resourceKey", change.resource()).put("amount", amount);
            payload.set("drawOrdinals", numbers(ordinals));
            var outcomes = payload.putArray("outcomes");
            if (combatAlly != null && !change.target().equals("self")) {
                // A template ally has only encounter-local Health and Focus: only a heal reaches them (P11.3).
                outcomes.addObject().put("participantId", combatAlly.id()).put("outcome", "NO_RESOURCE");
                event("EFFECT_RESOLVED", EventVisibility.INTERNAL, payload);
                return;
            }
            boolean onlyPlayer = true;
            for (UUID actor : affected) {
                onlyPlayer &= actor.equals(snapshot.player());
                var outcome = outcomes.addObject().put("actorId", actor.toString());
                Pool pool = ability.pack().equals(snapshot.vocabularies().get(actor))
                        ? pool(actor, change.resource()) : null;
                if (pool == null) {
                    outcome.put("outcome", "NO_RESOURCE");
                    continue;
                }
                long before = value(actor, change.resource());
                long after = Math.max(pool.minimum(), Math.min(pool.maximum(), Math.addExact(before, amount)));
                values.get(actor).put(change.resource(), after);
                outcome.put("outcome", after - before == amount ? "APPLIED" : "CLAMPED");
                outcome.put("before", before).put("after", after).put("applied", after - before);
            }
            // Values of other actors' pools are hidden information; keep them engine-internal.
            event("EFFECT_RESOLVED", onlyPlayer ? EventVisibility.PUBLIC : EventVisibility.INTERNAL, payload);
        }

        /**
         * Restore Health (P11.3, docs/11 section 9): the amount is evaluated once, each affected participant regains at
         * most its missing Health, and a defeated one (at the pool's minimum) regains nothing and is recorded as
         * {@code NOT_REVIVED}. The Health pool is the one the ability's pack names in its combat rule; an actor of another
         * vocabulary is explicitly unaffected. An allied participant of a fight heals in its encounter-local Health.
         */
        private void heal(EffectProgram.Heal heal, String path, CommandRuleCatalog.Ability ability, List<UUID> targets,
                CommandRuleCatalog catalog) {
            var ordinals = new ArrayList<Integer>();
            long amount = number(heal.amount(), ordinals);
            calculation(path + "/amount", "amount", JSON.getNodeFactory().numberNode(amount), ordinals);
            String resource = catalog.combat().profiles().get(ability.pack()).health();
            var payload = payload().put("actorId", snapshot.player().toString()).put("path", path)
                    .put("resourceKey", resource).put("amount", amount);
            payload.set("drawOrdinals", numbers(ordinals));
            var outcomes = payload.putArray("outcomes");
            if (combatAlly != null && !heal.target().equals("self")) {
                long restored = CombatMath.healed(allyHealth, combatAlly.healthMax(), amount);
                outcomes.addObject().put("participantId", combatAlly.id()).put("outcome", restored == amount ? "APPLIED"
                        : "CLAMPED").put("before", allyHealth).put("after", allyHealth + restored).put("applied", restored);
                allyHealth = Math.toIntExact(allyHealth + restored);
                event("EFFECT_RESOLVED", EventVisibility.INTERNAL, payload);
                return;
            }
            List<UUID> affected = heal.target().equals("self") || targets.isEmpty() ? List.of(snapshot.player()) : targets;
            boolean onlyPlayer = true;
            for (UUID actor : affected) {
                onlyPlayer &= actor.equals(snapshot.player());
                var outcome = outcomes.addObject().put("actorId", actor.toString());
                Pool pool = ability.pack().equals(snapshot.vocabularies().get(actor)) ? pool(actor, resource) : null;
                if (pool == null) {
                    outcome.put("outcome", "NO_RESOURCE");
                    continue;
                }
                long before = value(actor, resource);
                long restored = CombatMath.healed(before - pool.minimum(), pool.maximum() - pool.minimum(), amount);
                values.get(actor).put(resource, before + restored);
                outcome.put("outcome", before == pool.minimum() ? "NOT_REVIVED" : restored == amount ? "APPLIED" : "CLAMPED");
                outcome.put("before", before).put("after", before + restored).put("applied", restored);
            }
            event("EFFECT_RESOLVED", onlyPlayer ? EventVisibility.PUBLIC : EventVisibility.INTERNAL, payload);
        }

        /** Evaluate a numeric expression with exact long arithmetic, recording consumed draw ordinals. */
        private long number(EffectProgram.Formula formula, List<Integer> ordinals) {
            return switch (formula) {
                case EffectProgram.Constant constant -> constant.value();
                case EffectProgram.Attribute attribute -> {
                    Long value = snapshot.attributes().get(attribute.id());
                    if (value == null) {
                        throw new IllegalStateException("expression reads an attribute the save does not hold");
                    }
                    yield value;
                }
                case EffectProgram.Resource resource -> {
                    if (pool(snapshot.player(), resource.id()) == null) {
                        throw new IllegalStateException("expression reads a resource the save does not hold");
                    }
                    yield value(snapshot.player(), resource.id());
                }
                case EffectProgram.Skill skill -> snapshot.skills().getOrDefault(skill.id(), 0L);
                case EffectProgram.Dice dice -> {
                    long sum = 0;
                    for (int die = 0; die < dice.count(); die++) {
                        sum += die(dice.sides(), ordinals);
                    }
                    yield sum;
                }
                case EffectProgram.Operation operation -> operate(operation, ordinals);
                case EffectProgram.Flag ignored -> throw new IllegalStateException("boolean used as a number");
            };
        }

        /** Draw one recorded die, and note the ordinal of its draw. */
        private int die(int sides, List<Integer> ordinals) {
            int ordinal = nextOrdinal++;
            if (ordinal >= DeterministicDraw.MAX_DRAWS) {
                throw new IllegalStateException("draw budget exceeded");
            }
            int value = draws.value(ordinal, sides);
            if (value < 1 || value > sides) {
                throw new IllegalStateException("draw outside its bound");
            }
            ordinals.add(ordinal);
            return value;
        }

        /** Apply a numeric operator; the compiler proved bounds and nonzero divisors, exact math rechecks overflow. */
        private long operate(EffectProgram.Operation operation, List<Integer> ordinals) {
            var operands = operation.operands();
            switch (operation.operator()) {
                case "add", "mul", "min", "max" -> {
                    long result = number(operands.getFirst(), ordinals);
                    for (int index = 1; index < operands.size(); index++) {
                        long next = number(operands.get(index), ordinals);
                        result = switch (operation.operator()) {
                            case "add" -> Math.addExact(result, next);
                            case "mul" -> Math.multiplyExact(result, next);
                            case "min" -> Math.min(result, next);
                            default -> Math.max(result, next);
                        };
                    }
                    return result;
                }
                case "sub" -> {
                    return Math.subtractExact(number(operands.get(0), ordinals), number(operands.get(1), ordinals));
                }
                case "div" -> {
                    long dividend = number(operands.get(0), ordinals);
                    long divisor = number(operands.get(1), ordinals);
                    if (divisor == 0) {
                        throw new IllegalStateException("division by zero");
                    }
                    // Java long division truncates toward zero, matching the compiler's interval analysis.
                    return dividend / divisor;
                }
                case "clamp" -> {
                    long subject = number(operands.get(0), ordinals);
                    long low = number(operands.get(1), ordinals);
                    long high = number(operands.get(2), ordinals);
                    return Math.min(Math.max(subject, low), high);
                }
                default -> throw new IllegalStateException("boolean operator used as a number");
            }
        }

        /**
         * Evaluate a boolean expression. {@code all}/{@code any} stop at the first deciding
         * operand, so dice in skipped operands reserve no draws; the order is fixed, so this
         * remains deterministic.
         */
        private boolean bool(EffectProgram.Formula formula, List<Integer> ordinals) {
            if (formula instanceof EffectProgram.Flag flag) {
                return flag.value();
            }
            if (!(formula instanceof EffectProgram.Operation operation)) {
                throw new IllegalStateException("number used as a boolean");
            }
            var operands = operation.operands();
            return switch (operation.operator()) {
                case "eq", "ne", "lt", "le", "gt", "ge" -> {
                    long left = number(operands.get(0), ordinals);
                    long right = number(operands.get(1), ordinals);
                    yield switch (operation.operator()) {
                        case "eq" -> left == right;
                        case "ne" -> left != right;
                        case "lt" -> left < right;
                        case "le" -> left <= right;
                        case "gt" -> left > right;
                        default -> left >= right;
                    };
                }
                case "all" -> {
                    for (var operand : operands) {
                        if (!bool(operand, ordinals)) {
                            yield false;
                        }
                    }
                    yield true;
                }
                case "any" -> {
                    for (var operand : operands) {
                        if (bool(operand, ordinals)) {
                            yield true;
                        }
                    }
                    yield false;
                }
                case "not" -> !bool(operands.getFirst(), ordinals);
                default -> throw new IllegalStateException("numeric operator used as a boolean");
            };
        }

        /** Append one calculation record: its path, kind, result and consumed draw ordinals. */
        private void calculation(String path, String kind, JsonNode value, List<Integer> ordinals) {
            var record = calculations.addObject().put("path", path).put("kind", kind);
            record.set("value", value);
            record.set("drawOrdinals", numbers(ordinals));
        }

        /** Net delta per changed pool in pool-identity order; unchanged pools are not written. */
        private List<ResolvedCommit.ResourceChange> changes() {
            var changed = new ArrayList<ResolvedCommit.ResourceChange>();
            var summary = JSON.createArrayNode();
            var pools = new ArrayList<Map.Entry<UUID, Pool>>();
            snapshot.pools().forEach((actor, byKey) -> byKey.values().forEach(pool -> pools.add(Map.entry(actor, pool))));
            pools.sort(Comparator.comparing(entry -> entry.getValue().id().toString()));
            for (var entry : pools) {
                Pool pool = entry.getValue();
                String key = keyOf(entry.getKey(), pool);
                long after = values.get(entry.getKey()).get(key);
                if (after != pool.current()) {
                    changed.add(new ResolvedCommit.ResourceChange(pool.id(), pool.rowVersion(), after - pool.current()));
                    summary.addObject().put("actorId", entry.getKey().toString()).put("resourceKey", key)
                            .put("before", pool.current()).put("after", after);
                }
            }
            details.set("changes", summary);
            return List.copyOf(changed);
        }

        /** Unqualified key of a pool within its actor's map. */
        private String keyOf(UUID actor, Pool pool) {
            for (var entry : snapshot.pools().get(actor).entrySet()) {
                if (entry.getValue().id().equals(pool.id())) {
                    return entry.getKey();
                }
            }
            throw new IllegalStateException("pool is not indexed by its actor");
        }

        /** Owner of a pool identity in the snapshot. */
        private UUID owner(UUID pool) {
            for (var entry : snapshot.pools().entrySet()) {
                for (Pool candidate : entry.getValue().values()) {
                    if (candidate.id().equals(pool)) {
                        return entry.getKey();
                    }
                }
            }
            throw new IllegalStateException("changed pool has no owner");
        }

        /** Snapshot pool of an actor by key, or null. */
        private Pool pool(UUID actor, String key) {
            var byKey = snapshot.pools().get(actor);
            return byKey == null ? null : byKey.get(key);
        }

        /** Running value of an existing pool. */
        private long value(UUID actor, String key) {
            return values.get(actor).get(key);
        }

        /** Append one event attributed to the acting player; commit assigns sequence and provenance. */
        private void event(String type, EventVisibility visibility, ObjectNode payload) {
            events.add(new ResolvedCommit.Event(snapshot.player(), null, visibility,
                    new CampaignEvent.Body(type, EVENT_VERSION, EVENT_VERSION, JSON.writeValueAsString(payload))));
        }

        /** Fresh event payload object. */
        private static ObjectNode payload() {
            return JSON.createObjectNode();
        }

        /** JSON array of whole numbers, such as dice or the ordinals of draws. */
        private static ArrayNode numbers(List<Integer> values) {
            var array = JSON.createArrayNode();
            values.forEach(array::add);
            return array;
        }

        /**
         * Query scope of one actor's state (location and resources). Plans that read an actor's
         * placement or pools record this scope, so a change invalidates them at commit
         * (docs/28 section 7).
         */
        private static String scope(UUID actor) {
            return "actor:" + actor;
        }
    }
}
