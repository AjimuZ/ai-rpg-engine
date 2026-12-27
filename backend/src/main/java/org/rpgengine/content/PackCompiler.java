package org.rpgengine.content;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.rpgengine.inventory.InventoryModel;
import org.rpgengine.inventory.MerchantRules;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.rules.CheckRules;
import org.rpgengine.rules.CombatProfile;
import org.rpgengine.rules.CreativeBounds;
import org.rpgengine.rules.TierBody;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.rules.ZoneGraph;
import org.rpgengine.world.FactionClockRules;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.RomanceRules;

/**
 * Semantic validation of a {@link ParsedPack}: stable IDs, dependency resolution, cross-references,
 * creation profiles, item rarity/appearance identities, skills, abilities, conditions, quests and
 * initial world definitions (P04.2), derived statistics, equipment slots, hands and stacking
 * conditions (P10.1), plus bounded expressions/effects, relation cycles, engine and
 * ruleset compatibility, module support, hash conflicts and the generation policy (P04.3), and the
 * combat profile rule and encounter templates with their zone graphs, rosters, objectives and
 * opening-action policy (P11.1), and the progression profile with the experience that encounters and
 * quests declare and the items a hostile participant leaves behind (P13.6-A), and the terms and stock of
 * an NPC that trades (P17.1-D.1), and the moments an author writes, which are the kind {@code anchor} (P22.11, ADR 0097).
 *
 * <p>Boundaries: this stage reads only the immutable parser output, a caller-supplied
 * {@link DependencyCatalog} and the {@link EngineContract}; it performs no I/O. A kind without a
 * schema here fails closed with UNSUPPORTED_KIND instead of being accepted unchecked. Path/archive protections and
 * registration are P04.4. Decisions are recorded in ADR 0017.
 *
 * <p>Failure behavior: the first violation throws a {@link PackException} with file, line and
 * pointer. Non-blocking findings are returned as {@link PackWarning}s, never as guarantees.
 * Success never admits content; it returns a {@link CompiledPack}.
 */
public final class PackCompiler {
    /**
     * Most item units one quest outcome may reward. An ending settles in a single canonical commit, which
     * bounds the rows, ledger entries and events it can write; the quest engine budgets against the same number.
     */
    public static final int MAX_QUEST_REWARD_UNITS = 32;
    /** Bound of the player's standing with a faction in either direction (P15.2-A); the derived value is clamped to it. */
    public static final int MAX_REPUTATION = 100;
    /** Largest change to one faction's standing one quest outcome may make, in either direction (P15.2-A). */
    public static final int MAX_REPUTATION_DELTA = 25;
    /** Most factions one quest outcome may change (P15.2-A). */
    public static final int MAX_REPUTATION_CHANGES = 8;
    private static final Map<String, String> CATEGORY_KINDS = Map.ofEntries(
            Map.entry("locations", "location"), Map.entry("factions", "faction"), Map.entry("creation", "creation"),
            Map.entry("npcs", "npc"), Map.entry("items", "item"), Map.entry("skills", "skill"),
            Map.entry("abilities", "ability"), Map.entry("conditions", "condition"),
            Map.entry("progression", "progression"), Map.entry("encounters", "encounter"),
            Map.entry("quests", "quest"), Map.entry("rules", "rule"), Map.entry("anchors", "anchor"));
    private static final Set<String> LOCATION = Set.of("location");
    private static final Set<String> FACTION = Set.of("faction");
    private static final Set<String> CONDITION = Set.of("condition");
    private static final Set<String> SKILL = Set.of("skill");
    private static final Set<String> ABILITY = Set.of("ability");
    private static final Set<String> ITEM = Set.of("item");
    /** Magnitudes of a challenge or of a quest's own milestone (docs/12 section 9). */
    private static final Set<String> MAGNITUDES = Set.of("minor", "standard", "major");
    /** Verdicts a challenge may be earned by; a defeat or a surrender of the player never earns one. */
    private static final Set<String> EARNING = Set.of("victory", "hostileSurrender", "objective", "agreement", "escape",
            "stalemate");
    /** Every verdict of a fight, which a bond, a deed (P22.7-A) or a condition (P22.8) may name; a defeat or a surrender counts here too. */
    static final Set<String> VERDICTS = Set.of("victory", "hostileSurrender", "objective", "agreement", "escape", "stalemate",
            "defeat", "playerSurrender");
    /** Most deeds one ending is marked with, and most marks of one fight. */
    private static final int MAX_DEEDS = 4;
    /** Longest name of a stage of a bond (P22.7-B), and most items and tags of one taste. */
    public static final int STAGE_NAME_MAX = 60;
    private static final int TASTE_MAX = 16;
    /** What the taste of a gift is to a cause that names one. */
    private static final Set<String> GIFT_TASTES = Set.of(RelationshipRules.Taste.LOVED.token(), RelationshipRules.Taste.LIKED.token(),
            RelationshipRules.Taste.DISLIKED.token(), RelationshipRules.NEUTRAL);
    /** A challenge or lot ID: it ends a settlement key, so it holds no colon and the key reads back in one way. */
    private static final Pattern KEY_ID = Pattern.compile("[a-z][a-z0-9._-]{0,63}");
    /** What {@link #KEY_ID} expects, as an author reads it. */
    private static final String KEY_ID_TEXT = "Expected a lowercase identifier of at most 64 characters without a colon";
    /** Shape of one {@link #EARNING} word; the vocabulary itself is checked after the shape. */
    static final Pattern EARNING_WORD = Pattern.compile("[a-z][a-zA-Z]{0,31}");
    private static final Set<String> VISIBILITY = Set.of("public", "secret");
    private static final Set<String> ITEM_TYPES = Set.of("weapon", "armor", "tool", "consumable", "treasure", "key", "misc");
    private static final Set<String> TARGET_POLICIES = Set.of("self", "single", "multiple", "area");
    private static final Set<String> EFFECT_TYPES = Set.of("damage", "heal", "move", "applyCondition",
            "removeCondition", "modifyResource", "reveal", "createItem", "conditional");
    /** Kinds a generation constraint may name: every kind of a known content category. */
    private static final Set<String> ALL_KINDS = Set.copyOf(CATEGORY_KINDS.values());
    private static final int LIST_MAX = 64;
    /** Most entries of one NPC's daily schedule (P15.1-A): one per in-world hour. */
    static final int NPC_SCHEDULE_MAX = 24;
    /** Most places where one NPC meets the player (P22.10-D). */
    static final int NPC_MEETINGS_MAX = 4;
    /** Most report routes one witness NPC may declare (P15.1-A). */
    static final int NPC_REPORTS_MAX = 8;
    /**
     * Most NPCs one campaign can start with, dependencies included. The player can come to know the whereabouts of each, and each
     * can witness the player, and one view of the world holds both kinds of sighting within {@link KnowledgeView#MAX_ROWS}.
     */
    public static final int CAMPAIGN_NPCS_MAX = KnowledgeView.MAX_ROWS / 2;
    /** Longest NPC name a campaign stores; a longer one is cut there. */
    public static final int NPC_NAME_MAX = 120;
    /** Longest description of how an NPC speaks, trait, value, fear, limit or boundary (P22.4). */
    public static final int CARD_TEXT_MAX = 200;
    /** Most words or phrases an NPC never uses, and the longest text that lists them. */
    static final int AVOID_MAX = 5;
    public static final int AVOID_TEXT_MAX = 120;
    /** Most sample lines of a voice, and the longest one. */
    static final int VOICE_LINES_MAX = 3;
    public static final int VOICE_LINE_MAX = 140;
    /** Most entries of each part of a persona, and most boundaries. */
    static final int PERSONA_MAX = 3;
    static final int BOUNDARIES_MAX = 5;
    /** Most things one NPC can be asked about, the longest question, and most facts one answer tells (P22.5-A). */
    public static final int TOPICS_MAX = 12;
    public static final int TOPIC_ASK_MAX = 140;
    public static final int TOPIC_FACTS_MAX = 4;
    /** Ways a discovery that a quest needs can be made at least, and most discoveries the quests of one pack ask for (P22.12-C). */
    public static final int DISCOVERY_WAYS = 3;
    static final int DISCOVERIES_MAX = 64;
    /** Longest fact somebody can tell; it is a sentence or two that the player keeps. */
    public static final int FACT_TEXT_MAX = 500;
    /** Most people who have one rumor first, and most rumors of one pack (P22.5-B). */
    public static final int RUMOR_FROM_MAX = 4;
    public static final int RUMORS_MAX = 32;
    /** Most changes one NPC's life can take in a campaign (P22.6-A). */
    public static final int LIFE_CHANGES_MAX = 8;
    /** Authored spellings of a life status. */
    private static final Set<String> LIFE_STATUSES = java.util.Arrays.stream(LifeStatus.values()).map(LifeStatus::token)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    /** Authored spellings of whether a rumor is so. */
    private static final Set<String> RUMOR_TRUTHS = Set.of("true", "false", "unknown");
    /** Kinds of definition that declare facts. */
    private static final Set<String> FACT_OWNERS = Set.of("location", "npc");
    /** Italian forms of address: informal, formal, and the old or regional formal one. */
    private static final Set<String> ADDRESSES = Set.of("tu", "lei", "voi");
    /** Optional module that lets NPC definitions declare relationship rules and companions (P15.1-B). */
    public static final String RELATIONSHIPS_MODULE = "relationships";
    /** Optional module that lets a pack declare one creative-abilities profile, a {@code ruleType: creative} rule (P15.4-B). */
    public static final String CREATIVE_MODULE = "creativeAbilities";
    /** Optional module that lets the relationship rules of an adult NPC say how they answer a romance (P22.7-D, ADR 0091). */
    public static final String ROMANCE_MODULE = "romance";
    /** Authored spellings of the steps of a romance. */
    private static final Set<String> ROMANCE_STEPS = java.util.Arrays.stream(RomanceRules.Step.values()).map(RomanceRules.Step::token)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    /** Operation kinds a creative profile may permit, by wire name (P15.4-B). */
    private static final Set<String> CREATIVE_KINDS = Set.of("damage", "heal", "apply", "remove");
    /** Authored spellings of the relationship triggers, from {@link RelationshipRules.Trigger}. */
    private static final Set<String> RELATIONSHIP_TRIGGERS = java.util.Arrays.stream(RelationshipRules.Trigger.values())
            .map(RelationshipRules.Trigger::token).collect(java.util.stream.Collectors.toUnmodifiableSet());
    /** Authored spellings of where a faction clock's time ticks are counted from (P15.2-B). */
    private static final Set<String> CLOCK_ORIGINS = java.util.Arrays.stream(FactionClockRules.Origin.values())
            .map(FactionClockRules.Origin::token).collect(java.util.stream.Collectors.toUnmodifiableSet());
    /** Rule type that declares activities, and the list that holds them (P22.10-C). */
    private static final String ACTIVITIES = "activities";
    /** Most activities of one rule, and the longest name and description of one. */
    static final int ACTIVITIES_MAX = 32;
    public static final int ACTIVITY_NAME_MAX = 80;
    public static final int ACTIVITY_TEXT_MAX = 400;
    /** Most kinds of item one activity uses up, most units of one, and most times a limit allows. */
    static final int ACTIVITY_ITEMS_MAX = 4;
    static final int ACTIVITY_UNITS_MAX = 999;
    static final int ACTIVITY_TIMES_MAX = 99;
    /**
     * Longest outcome of an attempt and reason of a circumstance, and most circumstances of one attempt (P22.12-A). The narrator is told
     * the outcome together with the name and the description of the activity, and all of it has to fit one public fact.
     */
    public static final int ATTEMPT_OUTCOME_MAX = 300;
    public static final int ATTEMPT_WHY_MAX = 80;
    static final int ATTEMPT_MODIFIERS_MAX = 4;
    /** Authored spellings of how hard an attempt is. */
    private static final Set<String> DIFFICULTIES = java.util.Arrays.stream(CheckRules.Difficulty.values())
            .map(CheckRules.Difficulty::token).collect(java.util.stream.Collectors.toUnmodifiableSet());
    /** Most contests of one NPC, ways to try and things it wants in one, and days until a lost one can be tried again (P22.12-B). */
    static final int NPC_CONTESTS_MAX = 4;
    static final int CONTEST_APPROACHES_MAX = 6;
    static final int CONTEST_WANTS_MAX = 3;
    static final int CONTEST_AGAIN_MAX = 30;
    /**
     * Longest texts of a contest: what is at stake, how the NPC faces the player, one way to try or thing to offer, and how it ends. The
     * narrator is told the first, a step, why it offends and the end in one public fact.
     */
    public static final int CONTEST_NAME_MAX = 80;
    public static final int CONTEST_OPENING_MAX = 400;
    public static final int CONTEST_STEP_MAX = 160;
    public static final int CONTEST_OUTCOME_MAX = 300;
    /**
     * Most ways a lost fight goes on, and the longest texts of one: what the player reads before the fight and what is told after a loss
     * (P22.12-D). Both have to fit one public fact of the narrator together with what the engine adds.
     */
    static final int DEFEATS_MAX = 4;
    public static final int DEFEAT_STAKES_MAX = 300;
    public static final int DEFEAT_OUTCOME_MAX = 400;
    /** Most Health a character can be left with at least, the highest a fighting statistic has. */
    static final int DEFEAT_HEALTH_MAX = 999;
    /** Most days a debt after a lost fight can be paid in, which is the longest time a promise may set (P22.12-D2). */
    static final int DEBT_DAYS_MAX = 30;
    /** ID that stands for the default way out of a moment wherever a choice is named (P22.11). */
    public static final String OTHERWISE = "otherwise";
    /** Most moments of one pack, and the longest texts of one: its name, what opens it, a choice, and what follows from one. */
    static final int MOMENTS_MAX = 64;
    public static final int MOMENT_NAME_MAX = 80;
    public static final int MOMENT_OPENING_MAX = 600;
    public static final int MOMENT_CHOICE_MAX = 120;
    public static final int MOMENT_OUTCOME_MAX = 400;
    /** Longest word of an author to the narrator about how a moment is told. */
    public static final int MOMENT_BRIEF_MAX = 400;
    /** Longest epilogue of an ending, and the route of an ending that names none (P22.11-C). */
    public static final int MOMENT_EPILOGUE_MAX = 800;
    public static final String MAIN_ROUTE = "main";
    /** Most people a moment waits for, most choices it offers, and the highest priority. */
    static final int MOMENT_CAST_MAX = 4;
    public static final int MOMENT_CHOICES_MAX = 4;
    static final int MOMENT_PRIORITY_MAX = 100;
    /** Most times a moment can begin, which is also what an author who says nothing gets. */
    public static final int MOMENT_OFFERS_MAX = 3;
    /** Most commands the player has for a choice, and how many when the author says nothing. */
    static final int MOMENT_EXCHANGES_MAX = 12;
    public static final int MOMENT_EXCHANGES = 4;
    /** Most units the effects of one command create, over every branch and recipient. */
    public static final int CREATED_UNITS_MAX = 64;
    /** What can come of an activity: the effects that work outside a fight and are aimed at nobody else. */
    private static final Set<String> ACTIVITY_EFFECTS = Set.of("heal", "modifyResource", "createItem", "conditional");
    /** A time of day on the 24-hour clock, {@code HH:MM}. */
    private static final java.util.regex.Pattern DAY_TIME = java.util.regex.Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");
    /** When a pack may tell of a dated event. */
    private static final Set<String> ANNOUNCED = Set.of("before", "then", "never");
    /** Last day of the world clock on which something can happen. */
    private static final int LAST_DAY = (int) (WorldClock.END_SECONDS / WorldClock.DAY);
    /** What {@link #DAY_TIME} expects, as an author reads it. */
    private static final String DAY_TIME_TEXT = "Expected a time of day HH:MM from 00:00 to 23:59";
    /** Hands available when a pack's equipment rule does not say otherwise (docs/10 section 3). */
    static final int DEFAULT_HANDS = 2;
    /** Most hands a pack may declare; larger values would make hand occupancy uninformative. */
    static final int MAX_HANDS = 4;
    /** Most units one {@code createItem} node may create per recipient (P10.2). */
    static final int MAX_CREATED_QUANTITY = 99;
    /** Cap on stacks of a stacking condition; bounds how far one condition can move an attribute. */
    static final int MAX_CONDITION_STACKS = 10;
    private static final int VALUE_MAX = 1_000_000;
    /** Effect nodes per ability or condition tick list, nested conditional nodes included (docs/09 section 7). */
    static final int EFFECT_NODES = 20;
    /** Nesting levels of conditional effects; deeper trees are hard to explain and cost more to resolve. */
    static final int EFFECT_DEPTH = 4;

    private final DependencyCatalog catalog;
    private final EngineContract contract;

    /**
     * Create a compiler for an explicit engine contract.
     *
     * @param catalog trusted catalog of installed dependency packs
     * @param contract engine, ruleset and module versions packs are checked against
     */
    public PackCompiler(DependencyCatalog catalog, EngineContract contract) {
        this.catalog = java.util.Objects.requireNonNull(catalog, "catalog");
        this.contract = java.util.Objects.requireNonNull(contract, "contract");
    }

    /** Create a compiler for this engine build using the given trusted catalog of installed dependency packs. */
    public PackCompiler(DependencyCatalog catalog) {
        this(catalog, EngineContract.current());
    }

    /** Create a compiler with no installed dependencies. */
    public PackCompiler() {
        this(DependencyCatalog.none());
    }

    /** Validate a parsed pack; throws a located PackException on the first blocking problem. */
    public CompiledPack compile(ParsedPack pack) {
        return new Run(pack).execute();
    }

    /**
     * Content category holding a kind, e.g. {@code npc -> npcs}; used by the generation gate to find
     * the policy of an authored definition. Unknown kinds map to themselves and so stay disabled.
     */
    static String categoryOf(String kind) {
        for (var entry : CATEGORY_KINDS.entrySet()) {
            if (entry.getValue().equals(kind)) {
                return entry.getKey();
            }
        }
        return kind;
    }

    /** Per-compilation mutable state; never shared, so the compiler itself stays stateless. */
    private final class Run implements Expressions.Context {
        private final ParsedPack pack;
        private final PackDocument manifestDocument;
        private final Map<String, Definition> byId = new LinkedHashMap<>();
        /** Exports of resolved dependencies keyed by declared pack ID (definition ID to kind). */
        private final Map<String, Map<String, String>> external = new HashMap<>();
        /** Attribute ID to {min, max}; filled from "attributes" rule definitions. */
        private final Map<String, int[]> attributes = new HashMap<>();
        /** Resource ID to its maximum; filled from "resources" rule definitions. */
        private final Map<String, Integer> resources = new HashMap<>();
        private final Set<String> rarityTiers = new HashSet<>();
        /** Rest policy IDs, unique within the pack. */
        private final Set<String> restPolicies = new HashSet<>();
        /** Derived statistic IDs; they share no namespace with attributes so a formula atom is never ambiguous. */
        private final Set<String> derivedStats = new HashSet<>();
        /** The pack's resolved combat profile (P11.1), or null until its "combat" rule is validated. */
        private CombatProfile combatProfile;
        /** Whether a "calendar" rule was already validated; a pack declares at most one (P22.10). */
        private boolean calendarDeclared;
        /** Whether a "creative" rule was already validated; a pack declares at most one (P15.4-B). */
        private boolean creativeDeclared;
        /** Whether the pack declares a progression definition anywhere; experience is refused without one (P13.6-A). */
        private boolean progressionDeclared;
        /** Whether the progression definition was already validated; a pack declares at most one (P13.6-A). */
        private boolean progressionValidated;
        /** Challenge ID to its declared magnitude and policy; encounters that share a challenge must agree (P13.6-A). */
        private final Map<String, List<Object>> challenges = new HashMap<>();
        /** Challenges that quest endings name, resolved once every encounter was read (P13.6-A). */
        private final List<ChallengeUse> challengeUses = new ArrayList<>();
        /** Equipment slot ID to {capacity, accepted tags}; filled from the "equipment" rule definition. */
        private final Map<String, EquipmentSlot> equipmentSlots = new HashMap<>();
        /** Simultaneous hands this pack's actors have; used to check two-handed items and loadouts. */
        private int handCapacity = DEFAULT_HANDS;
        /** NPCs with a merchant block so far; bounded by {@link MerchantRules#MAX_MERCHANTS} (P17.1-D.1). */
        private int merchants;
        /** NPCs so far by the location a campaign starts them at, to warn about a place too crowded to perceive. */
        private final Map<String, Integer> npcsAt = new HashMap<>();
        /** Rumors declared so far, for the bound of the pack. */
        private int rumors;
        /** Moments declared so far, for the bound of the pack. */
        private int moments;
        /** Appearance identities must be unique across items so artwork binds to exactly one item. */
        private final Set<String> appearances = new HashSet<>();
        /** "Requires" relations whose cycles would make content unsatisfiable or loop forever. */
        private final DependencyGraph abilityGraph = new DependencyGraph();
        private final DependencyGraph conditionGraph = new DependencyGraph();
        private final DependencyGraph questGraph = new DependencyGraph();
        private final List<PackWarning> warnings = new ArrayList<>();
        /** Effect nodes counted so far in the current ability effect list or condition tick list. */
        private int effectNodes;
        /** Units that the effects read since the last reset create, over every branch. */
        private int createdUnits;
        /** Effect types the current list may use. */
        private Set<String> effectTypes = EFFECT_TYPES;
        /** Activity IDs, unique within the pack (P22.10-C). */
        private final Set<String> activityIds = new HashSet<>();
        /** Ways to learn facts, what the quests want to have found out, and what else reads that a fact is known (P22.12-C). */
        private final List<Way> ways = new ArrayList<>();
        private final List<FactUse> discoveries = new ArrayList<>();
        private final List<FactUse> factUses = new ArrayList<>();

        /** Deeds that the endings of this pack's quests and fights show, and the relationship causes that name one (P22.7-A). */
        private final Set<String> deeds = new HashSet<>();
        private final List<DeedUse> deedUses = new ArrayList<>();

        /** What a relationship cause is about: a quest, a fight, a moment or a deed, empty for none, and the ending, {@code *} for any. */
        private record Target(String about, String how) {
        }

        /** One relationship cause that names a deed, kept with its position for the diagnostic. */
        private record DeedUse(Fields at, String deed) {
        }

        /** One quest ending's reference to a challenge, kept with its position for the diagnostic. */
        private record ChallengeUse(Fields at, String challenge) {
        }

        /**
         * One way to learn facts of this pack (P22.12-C): a topic, an activity or a change of a life. A fact is named {@code owner/fact}
         * here.
         *
         * @param facts everything that is learned with it, all at once
         * @param by the person who tells it or the activity that finds it, so that two topics of one person are one way; null for what
         *        only somebody who is there sees, which nobody can count on
         * @param when its validated condition as the author wrote it, or null
         * @param lasting whether no dice can take it away for good; whether they can close its condition is another question
         */
        private record Way(Set<String> facts, String by, Object when, boolean lasting) {
        }

        /** Something that reads whether a fact is known, kept with its position for the diagnostic. */
        private record FactUse(SourceLocation at, String fact, boolean required) {
        }

        /** Capture the immutable input. */
        Run(ParsedPack pack) {
            this.pack = pack;
            this.manifestDocument = pack.documents().get(rootName());
        }

        /** Root manifest path: exactly one of the two names is present in the parsed documents. */
        private String rootName() {
            return pack.documents().containsKey("adventure.yaml") ? "adventure.yaml" : "adventure.json";
        }

        /** Run all passes in dependency order. */
        CompiledPack execute() {
            compatibility();
            resolveDependencies();
            List<Definition> all = collect();
            // Known before any definition is validated: files may list quests and encounters before the profile.
            progressionDeclared = all.stream().anyMatch(definition -> definition.kind().equals("progression"));
            // Rules first: they define the attribute/resource/rarity vocabularies others reference.
            // Derived statistics read attributes and rest policies read resources, so both follow the other
            // rules whatever the file order; a creative profile and the activities read the combat profile, so they come last (P15.4-B).
            for (int pass = 0; pass <= 2; pass++) {
                for (Definition definition : all) {
                    if (definition.kind().equals("rule") && rulePass(definition) == pass) {
                        validate(definition);
                    }
                }
            }
            for (Definition definition : all) {
                if (!definition.kind().equals("rule")) {
                    validate(definition);
                }
            }
            for (ChallengeUse use : challengeUses) {
                if (!challenges.containsKey(use.challenge())) {
                    throw use.at().fail("REFERENCE_UNKNOWN", "challenge", "No encounter of this pack declares the challenge '"
                            + use.challenge() + "'");
                }
            }
            entrypoint();
            // Graphs are complete only after every definition was read, so cycles are checked last.
            abilityGraph.rejectCycles("ability prerequisite");
            conditionGraph.rejectCycles("condition application");
            questGraph.rejectCycles("quest requirement");
            GenerationPolicy policy = generationPolicy();
            reachability();
            cast();
            deedsShown();
            discoverable();
            return new CompiledPack(pack, all, byId, policy, PackLocalization.compile(pack, byId),
                    PackPresentation.compile(pack, byId), warnings);
        }

        /**
         * Check the pack's own version, engine range, ruleset, policy profile and modules against the
         * engine contract, and reject an already installed ID/version whose bytes differ.
         *
         * <p>The manifest schema already guaranteed the field types, so casts here cannot fail.
         */
        @SuppressWarnings("unchecked")
        private void compatibility() {
            var values = pack.manifest().values();
            String version = (String) values.get("version");
            version("/version", version);
            String engine = (String) values.get("engineCompatibility");
            if (!range("/engineCompatibility", engine).contains(Versions.version(contract.engineVersion()))) {
                throw new PackException("INCOMPATIBLE_ENGINE", manifestDocument.location("/engineCompatibility"),
                        "Pack requires engine " + engine + "; this engine is " + contract.engineVersion()
                                + " (pack contract " + EngineContract.PACK_CONTRACT + ")");
            }
            var ruleset = (Map<String, Object>) values.get("ruleset");
            if (!contract.rulesetId().equals(ruleset.get("id"))) {
                throw new PackException("INCOMPATIBLE_RULESET", manifestDocument.location("/ruleset/id"),
                        "Ruleset '" + ruleset.get("id") + "' is not provided; this engine provides '"
                                + contract.rulesetId() + "'");
            }
            String rulesetRange = (String) ruleset.get("version");
            if (!range("/ruleset/version", rulesetRange).contains(Versions.version(contract.rulesetVersion()))) {
                throw new PackException("INCOMPATIBLE_RULESET", manifestDocument.location("/ruleset/version"),
                        "Pack requires ruleset " + rulesetRange + "; this engine provides " + contract.rulesetVersion());
            }
            if (!contract.policyProfiles().contains((String) ruleset.get("policyProfile"))) {
                throw new PackException("INCOMPATIBLE_RULESET", manifestDocument.location("/ruleset/policyProfile"),
                        "Policy profile must be one of " + new TreeSet<>(contract.policyProfiles()));
            }
            var modules = (List<Map<String, Object>>) values.getOrDefault("modules", List.of());
            for (int index = 0; index < modules.size(); index++) {
                String module = (String) modules.get(index).get("id");
                if (!contract.modules().contains(module)) {
                    throw new PackException("UNSUPPORTED_MODULE", manifestDocument.location("/modules/" + index + "/id"),
                            "Module '" + module + "' is not supported by engine " + contract.engineVersion()
                                    + " (pack contract " + EngineContract.PACK_CONTRACT + ")");
                }
                // Every module reads its rules from definitions (NPCs, a creative rule); a configuration file would be ignored.
                if (Set.of(RELATIONSHIPS_MODULE, CREATIVE_MODULE, ROMANCE_MODULE).contains(module)
                        && modules.get(index).containsKey("configuration")) {
                    throw new PackException("CONSTRAINT_CONFLICT",
                            manifestDocument.location("/modules/" + index + "/configuration"),
                            "The '" + module + "' module takes no configuration file");
                }
            }
            // One ID and version must always mean the same bytes; changed content needs a new release.
            var installed = catalog.installedHash(pack.manifest().id(), version);
            if (installed.isPresent() && !installed.get().equals(pack.contentHash())) {
                throw new PackException("HASH_CONFLICT", manifestDocument.location("/version"),
                        "Pack " + pack.manifest().id() + " " + version + " is installed with hash " + installed.get()
                                + " but these files hash to " + pack.contentHash() + "; publish a new version");
            }
        }

        /** Parse an exact SemVer manifest value; malformed text is a located VERSION_SYNTAX error. */
        private Versions.Version version(String pointer, String text) {
            try {
                return Versions.version(text);
            } catch (IllegalArgumentException exception) {
                throw new PackException("VERSION_SYNTAX", manifestDocument.location(pointer), exception.getMessage());
            }
        }

        /** Parse a manifest version range; malformed text is a located VERSION_SYNTAX error. */
        private Versions.Range range(String pointer, String text) {
            try {
                return Versions.range(text);
            } catch (IllegalArgumentException exception) {
                throw new PackException("VERSION_SYNTAX", manifestDocument.location(pointer), exception.getMessage());
            }
        }

        /** Resolve every declared dependency through the catalog; duplicates, self-reference and misses fail. */
        @SuppressWarnings("unchecked")
        private void resolveDependencies() {
            var values = pack.manifest().values();
            var dependencies = (List<Map<String, Object>>) values.getOrDefault("dependencies", List.of());
            for (int index = 0; index < dependencies.size(); index++) {
                var dependency = dependencies.get(index);
                String pointer = "/dependencies/" + index;
                String id = (String) dependency.get("id");
                if (id.equals(pack.manifest().id()) || external.containsKey(id)) {
                    throw new PackException("DEPENDENCY", manifestDocument.location(pointer + "/id"),
                            "A pack cannot depend on itself or declare a dependency twice");
                }
                // Dependencies pin one exact release; a range would let resolved content drift.
                String version = (String) dependency.get("version");
                version(pointer + "/version", version);
                String hash = (String) dependency.get("hash");
                var exports = catalog.exports(id, version, hash);
                var installed = catalog.installedHash(id, version);
                if (exports.isEmpty() && installed.isPresent() && !installed.get().equals(hash)) {
                    throw new PackException("HASH_CONFLICT", manifestDocument.location(pointer + "/hash"),
                            "Dependency " + id + " " + version + " is installed with hash " + installed.get()
                                    + " but this manifest pins " + hash);
                }
                if (exports.isEmpty()) {
                    throw new PackException("DEPENDENCY", manifestDocument.location(pointer),
                            "No installed pack matches this id, version and hash");
                }
                external.put(id, Map.copyOf(exports.get()));
            }
        }

        /** Gather definitions from categorized files; enforce category/kind agreement and unique IDs. */
        @SuppressWarnings("unchecked")
        private List<Definition> collect() {
            List<Definition> all = new ArrayList<>();
            for (var file : pack.manifest().files()) {
                String expected = CATEGORY_KINDS.get(file.category());
                if (expected == null) {
                    continue;
                }
                PackDocument document = pack.documents().get(file.path());
                var list = (List<Map<String, Object>>) ((Map<String, Object>) document.value()).get("definitions");
                for (int index = 0; index < list.size(); index++) {
                    String pointer = "/definitions/" + index;
                    var entry = list.get(index);
                    String id = (String) entry.get("id");
                    String kind = (String) entry.get("kind");
                    if (!kind.equals(expected)) {
                        throw new PackException("KIND_MISMATCH", document.location(pointer + "/kind"),
                                "Category " + file.category() + " only holds kind " + expected);
                    }
                    if (byId.containsKey(id)) {
                        throw new PackException("DUPLICATE_ID", document.location(pointer + "/id"),
                                "ID already defined in " + byId.get(id).file() + " " + byId.get(id).pointer());
                    }
                    var definition = new Definition(id, kind, file.path(), pointer, (Map<String, Object>) entry.get("data"));
                    byId.put(id, definition);
                    all.add(definition);
                }
            }
            return all;
        }

        /** Resolve a local ID or an {@code external-pack#id} reference to a definition of an allowed kind. */
        @Override
        public void resolve(PackDocument document, String pointer, String ref, Set<String> kinds) {
            int hash = ref.indexOf('#');
            String kind;
            if (hash >= 0) {
                var exports = external.get(ref.substring(0, hash));
                if (exports == null) {
                    throw new PackException("REFERENCE_UNKNOWN", document.location(pointer),
                            "Pack '" + ref.substring(0, hash) + "' is not a declared dependency");
                }
                kind = exports.get(ref.substring(hash + 1));
            } else {
                var local = byId.get(ref);
                kind = local == null ? null : local.kind();
            }
            if (kind == null) {
                throw new PackException("REFERENCE_UNKNOWN", document.location(pointer), "Unknown definition '" + ref + "'");
            }
            if (!kinds.contains(kind)) {
                throw new PackException("REFERENCE_KIND", document.location(pointer),
                        "'" + ref + "' is a " + kind + "; expected " + new TreeSet<>(kinds));
            }
        }

        /** Range of a rule-defined attribute, or null. */
        @Override
        public int[] attributeRange(String id) {
            return attributes.get(id);
        }

        /** Maximum of a rule-defined resource, or null. */
        @Override
        public Integer resourceMax(String id) {
            return resources.get(id);
        }

        /**
         * Maximum rank of a resolved skill: the local maxRank (default 2), or the global rank cap 10
         * for external skills whose data is not visible here. Out-of-range local values fail in skill().
         */
        @Override
        public int skillMax(String ref) {
            Definition skill = byId.get(ref);
            if (skill == null) {
                return 10;
            }
            return skill.data().get("maxRank") instanceof Number n ? n.intValue() : 2;
        }

        /**
         * Objective IDs of a local quest read from raw data, so quests may refer to each other in any
         * file order; malformed objectives are rejected when that quest itself is validated.
         */
        @Override
        public Set<String> objectives(String questRef) {
            Definition quest = byId.get(questRef);
            if (quest == null) {
                return null;
            }
            Set<String> ids = new HashSet<>();
            if (quest.data().get("objectives") instanceof List<?> list) {
                for (Object objective : list) {
                    if (objective instanceof Map<?, ?> map && map.get("id") instanceof String id) {
                        ids.add(id);
                    }
                }
            }
            return ids;
        }

        /**
         * Outcome IDs of a local quest read from raw data (P15.2-B clock causes), or null when the quest is not local;
         * malformed outcomes are rejected when that quest itself is validated.
         */
        private Set<String> outcomes(String questRef) {
            Definition quest = byId.get(questRef);
            if (quest == null || !"quest".equals(quest.kind())) {
                return null;
            }
            Set<String> ids = new HashSet<>();
            if (quest.data().get("outcomes") instanceof List<?> list) {
                for (Object outcome : list) {
                    if (outcome instanceof Map<?, ?> map && map.get("id") instanceof String id) {
                        ids.add(id);
                    }
                }
            }
            return ids;
        }

        /**
         * Clock targets of a local faction read from raw data (P15.2-B), so quests and other factions may name its
         * clocks in any file order. A malformed target is clamped into the legal range here and rejected when the faction
         * itself is validated, so it can never widen a proven interval.
         */
        @Override
        public Map<String, Integer> clocks(String factionRef) {
            Definition faction = byId.get(factionRef);
            if (faction == null || !"faction".equals(faction.kind())) {
                return null;
            }
            Map<String, Integer> targets = new HashMap<>();
            if (faction.data().get("clocks") instanceof List<?> list) {
                for (Object clock : list) {
                    if (clock instanceof Map<?, ?> map && map.get("id") instanceof String id) {
                        int segments = map.get("segments") instanceof Number number ? number.intValue() : 1;
                        targets.put(id, Math.max(1, Math.min(FactionClockRules.MAX_SEGMENTS, segments)));
                    }
                }
            }
            return targets;
        }

        /** Raw data of a local definition (P22.8), or null. */
        @Override
        public Map<?, ?> data(String ref) {
            Definition definition = byId.get(ref);
            return definition == null ? null : definition.data();
        }

        /** Check the manifest entrypoint's location and creation profile references. */
        private void entrypoint() {
            var entry = new Fields(manifestDocument, "/entrypoint", pack.manifest().values().get("entrypoint"), this);
            entry.text("situation", true);
            entry.ref("location", LOCATION, true);
            entry.ref("creationProfile", Set.of("creation"), true);
            entry.close();
        }

        /**
         * The pass a rule definition is validated in: 0 for the vocabularies, 1 for the rules that read them, 2 for a creative
         * profile and for the activities, which read the combat profile of pass 1.
         */
        private static int rulePass(Definition definition) {
            Object type = definition.data().get("ruleType");
            return "creative".equals(type) || ACTIVITIES.equals(type) ? 2 : Set.of("derivedStats", "rest", "combat").contains(type) ? 1 : 0;
        }

        /** Dispatch one definition to its kind-specific validator. */
        private void validate(Definition definition) {
            PackDocument document = pack.documents().get(definition.file());
            var f = new Fields(document, definition.pointer() + "/data", definition.data(), this);
            switch (definition.kind()) {
                case "rule" -> rule(f);
                case "location" -> location(f, definition);
                case "faction" -> faction(f, definition);
                case "npc" -> npc(f, definition);
                case "item" -> item(f);
                case "skill" -> skill(f);
                case "ability" -> ability(f, definition);
                case "condition" -> condition(f, definition);
                case "creation" -> creation(f);
                case "quest" -> quest(f, definition);
                case "encounter" -> encounter(f);
                case "progression" -> progression(f);
                case "anchor" -> moment(f);
                default -> throw new PackException("UNSUPPORTED_KIND", document.location(definition.pointer() + "/kind"),
                        "Kind " + definition.kind() + " has no semantic schema in this pack contract revision");
            }
            f.close();
        }

        /** Register the rule vocabularies; unknown rule types fail closed rather than being ignored. */
        private void rule(Fields f) {
            String type = f.choice("ruleType", Set.of("attributes", "resources", "rarityTiers",
                    "derivedStats", "equipment", "rest", "combat", "creative", CampaignCalendar.RULE_TYPE, ACTIVITIES), null);
            switch (type) {
                case "attributes" -> {
                    for (Fields a : f.objects("attributes", 1, 16)) {
                        String id = a.id("id", true);
                        a.text("name", true);
                        int min = a.integer("min", 0, 100, 0);
                        int max = a.integer("max", 0, 100, null);
                        if (max < min) {
                            throw a.fail("max", "Maximum must not be below minimum");
                        }
                        a.close();
                        if (attributes.putIfAbsent(id, new int[] {min, max}) != null) {
                            throw a.fail("DUPLICATE", "id", "Attribute ID already defined");
                        }
                    }
                }
                case "resources" -> {
                    for (Fields r : f.objects("resources", 1, 16)) {
                        String id = r.id("id", true);
                        r.text("name", true);
                        int max = r.integer("max", 1, VALUE_MAX, null);
                        r.close();
                        if (resources.putIfAbsent(id, max) != null) {
                            throw r.fail("DUPLICATE", "id", "Resource ID already defined");
                        }
                    }
                }
                case "derivedStats" -> derivedStats(f);
                case "equipment" -> equipment(f);
                case "rest" -> rest(f);
                case "combat" -> combat(f);
                case "creative" -> creative(f);
                case CampaignCalendar.RULE_TYPE -> calendar(f);
                case ACTIVITIES -> activities(f);
                default -> {
                    for (Fields t : f.objects("tiers", 1, 16)) {
                        String id = t.id("id", true);
                        t.text("name", true);
                        // Accessible presentation token (docs/23); never a mechanical value.
                        t.id("token", true);
                        t.close();
                        if (!rarityTiers.add(id)) {
                            throw t.fail("DUPLICATE", "id", "Rarity tier ID already defined");
                        }
                    }
                }
            }
        }

        /**
         * The pack's combat profile around the AI RPG Skirmish default (P11.1, docs/11 section 17, ADR 0028).
         * {@code scheduler} and {@code space} may only name the one kernel this engine provides; a different
         * scheduler or spatial model is an engine extension, never pack data. {@code roles} maps the four ruleset
         * roles to attributes of this pack, {@code health} (and optionally {@code focus}) to its resources, and
         * {@code values} may override any provisional parameter inside its documented bound. The resolved profile
         * must also satisfy the cross-parameter invariants (costs fit the action points, and so on), reported as
         * {@code CONSTRAINT_CONFLICT}. A pack has at most one combat rule.
         */
        private void combat(Fields f) {
            if (combatProfile != null) {
                throw f.fail("DUPLICATE", "ruleType", "A pack may define one combat rule");
            }
            f.choice("scheduler", Set.of(CombatProfile.SCHEDULER), CombatProfile.SCHEDULER);
            f.choice("space", Set.of(CombatProfile.SPACE), CombatProfile.SPACE);
            Fields roleFields = f.object("roles", true);
            var roles = new LinkedHashMap<String, String>();
            for (String role : CombatProfile.ROLES) {
                String attribute = roleFields.id(role, true);
                if (!attributes.containsKey(attribute)) {
                    throw roleFields.fail("REFERENCE_UNKNOWN", role, "Unknown attribute '" + attribute
                            + "'; defined attributes: " + new TreeSet<>(attributes.keySet()));
                }
                // A character at the attribute's maximum must still be able to enter and roll initiative.
                int[] range = attributes.get(attribute);
                if (!CombatProfile.roleInRange(range[0]) || !CombatProfile.roleInRange(range[1])) {
                    throw roleFields.fail("CONSTRAINT_CONFLICT", role, "Attribute '" + attribute + "' ranges "
                            + range[0] + ".." + range[1] + "; a combat role supports " + CombatProfile.ROLE_MIN + ".."
                            + CombatProfile.ROLE_MAX);
                }
                roles.put(role, attribute);
            }
            roleFields.close();
            String health = combatResource(f, "health", true);
            String focus = combatResource(f, "focus", false);
            if (health.equals(focus)) {
                throw f.fail("DUPLICATE", "focus", "Health and Focus must be different resources");
            }
            var overrides = new LinkedHashMap<String, Integer>();
            Fields values = f.object("values", false);
            if (values != null) {
                CombatProfile.PARAMETERS.forEach((name, bound) -> {
                    if (values.has(name)) {
                        overrides.put(name, values.integer(name, bound.min(), bound.max(), null));
                    }
                });
                values.close();
            }
            try {
                combatProfile = CombatProfile.resolve(pack.manifest().id(), roles, health, focus, overrides);
            } catch (IllegalArgumentException conflict) {
                throw f.fail("CONSTRAINT_CONFLICT", "values", conflict.getMessage());
            }
        }

        /**
         * The pack's creative-abilities profile (P15.4-B, docs/10 section 9): the bounds a player's draft must fit and the rates
         * its derived cost uses. It exists only for a pack that enables the {@code creativeAbilities} module (MODULE_DISABLED
         * otherwise), at most once (DUPLICATE), and needs the pack's combat rule, whose fights it is used in. Every bound lies
         * inside a frozen combat ability's; {@code effects} name this pack's conditions with a combat block, which entry
         * freezes into each fight of the pack; {@code actionPoints} fits one activation; a Focus rate needs the combat rule's
         * Focus resource; and the {@code power} tier's joint rules ({@link CreativeBounds#violation}) hold, each reported as
         * CONSTRAINT_CONFLICT. Both rates are required, so even a zero-cost profile states its cost.
         */
        private void creative(Fields f) {
            if (!moduleEnabled(CREATIVE_MODULE)) {
                throw f.fail("MODULE_DISABLED", "ruleType",
                        "A creative profile needs the pack to enable the '" + CREATIVE_MODULE + "' module");
            }
            if (creativeDeclared) {
                throw f.fail("DUPLICATE", "ruleType", "A pack may define one creative rule");
            }
            creativeDeclared = true;
            if (combatProfile == null) {
                throw f.fail("CONSTRAINT_CONFLICT", null, "A creative profile needs the pack's combat rule (ruleType combat)");
            }
            var power = CreativeBounds.Power.valueOf(f.choice("power", Set.of("standard", "high"), "standard")
                    .toUpperCase(java.util.Locale.ROOT));
            f.integer("maxOperations", 1, CombatProfile.ABILITY_OPERATIONS_MAX, null);
            f.integer("maxTargets", 1, CombatProfile.PARTICIPANTS_MAX + 1, null);
            f.integer("maxRange", 0, combatProfile.value("maxRangeEdges"), 0);
            f.integer("maxDice", 0, CombatProfile.ABILITY_DICE_MAX, null);
            f.integer("maxFlat", 0, CombatProfile.ATTACK_FLAT_MAX, 0);
            List<String> kinds = f.ids("kinds", CREATIVE_KINDS.size());
            for (int index = 0; index < kinds.size(); index++) {
                if (!CREATIVE_KINDS.contains(kinds.get(index))) {
                    throw new PackException("SCHEMA", f.document().location(f.at("kinds") + "/" + index),
                            "Expected one of " + new TreeSet<>(CREATIVE_KINDS));
                }
            }
            if (kinds.isEmpty()) {
                throw f.fail("kinds", "A creative profile permits at least one operation kind");
            }
            List<String> effects = f.refs("effects", CONDITION, LIST_MAX);
            for (int index = 0; index < effects.size(); index++) {
                Definition condition = byId.get(effects.get(index));
                if (condition == null || !(condition.data().get("combat") instanceof Map<?, ?>)) {
                    throw new PackException("CONSTRAINT_CONFLICT", f.document().location(f.at("effects") + "/" + index),
                            "Condition '" + effects.get(index) + "' must be defined in this pack with a combat block");
                }
            }
            f.integer("maxEffectCount", 0, CombatProfile.EFFECT_COUNT_MAX, 0);
            boolean persistent = f.bool("persistentEffects", false);
            int budget = f.integer("complexityBudget", 1, CreativeBounds.COMPLEXITY_MAX, null);
            f.integer("actionPoints", 1, combatProfile.actionPoints(), null);
            int focusRate = f.integer("focusPerComplexity", 0, CombatProfile.FOCUS_COST_MAX, null);
            int cooldownRate = f.integer("cooldownPerComplexity", 0, CombatProfile.ABILITY_COOLDOWN_MAX, null);
            if (focusRate > 0 && combatProfile.focus() == null) {
                throw f.fail("CONSTRAINT_CONFLICT", "focusPerComplexity",
                        "A profile that charges Focus needs the combat rule's focus resource");
            }
            f.refs("prerequisites", ABILITY, LIST_MAX);
            String conflict = CreativeBounds.violation(power, budget, focusRate, cooldownRate, persistent);
            if (conflict != null) {
                throw f.fail("CONSTRAINT_CONFLICT", "complexityBudget", conflict);
            }
        }

        /**
         * The pack's advancement profile (P13.6-A, docs/12 section 9): how much each gained level raises Health and Focus, what
         * an unlock costs and which of the pack's abilities can be unlocked. Skills and attributes keep the maxima they declare
         * themselves. A pack declares at most one (DUPLICATE); it needs the pack's combat rule, which names the Health and
         * Focus resources a level raises, and it unlocks only abilities of its own pack (CONSTRAINT_CONFLICT).
         */
        private void progression(Fields f) {
            if (progressionValidated) {
                throw f.fail("DUPLICATE", null, "A pack may define one progression profile");
            }
            progressionValidated = true;
            if (combatProfile == null) {
                throw f.fail("CONSTRAINT_CONFLICT", null, "A progression profile needs the pack's combat rule (ruleType combat)");
            }
            if (f.has("maxLevel")) {
                f.integer("maxLevel", 2, 100, null);
            }
            f.integer("healthPerLevel", 0, 10, 2);
            f.integer("focusPerLevel", 0, 10, 1);
            f.integer("abilityCost", 1, 20, 1);
            List<String> abilities = f.refs("abilities", ABILITY, LIST_MAX);
            for (int index = 0; index < abilities.size(); index++) {
                // Another pack's ability has no prerequisites visible at import, so its price could not be explained.
                if (!byId.containsKey(abilities.get(index))) {
                    throw new PackException("CONSTRAINT_CONFLICT", f.document().location(f.at("abilities") + "/" + index),
                            "Ability '" + abilities.get(index) + "' must be defined in this pack");
                }
            }
        }

        /** Refuse a declared experience award in a pack without a progression definition, where nothing could receive it. */
        private void requireProgression(Fields f) {
            if (!progressionDeclared) {
                throw f.fail("CONSTRAINT_CONFLICT", null, "Experience needs the pack's progression definition");
            }
        }

        /**
         * An encounter's {@code reward} (P13.6-A, docs/12 section 8): the challenge it settles, its magnitude and the outcomes
         * that earn it, {@code earnedBy}, where an absent or empty list means the engine's default policy. Encounters that name
         * the same challenge are one challenge, paid once, so they must declare the same reward.
         */
        private void reward(Fields reward) {
            requireProgression(reward);
            String challenge = reward.matching("challenge", KEY_ID, true, KEY_ID_TEXT);
            String magnitude = reward.choice("magnitude", MAGNITUDES, null);
            List<String> earnedBy = reward.matchingAll("earnedBy", EARNING_WORD, EARNING.size(),
                    "Expected an outcome that earns the challenge");
            if (!EARNING.containsAll(earnedBy)) {
                throw reward.fail("earnedBy", "Unsupported value; expected some of " + new TreeSet<>(EARNING));
            }
            reward.close();
            List<Object> declared = List.of(magnitude, new TreeSet<>(earnedBy));
            List<Object> earlier = challenges.putIfAbsent(challenge, declared);
            if (earlier != null && !earlier.equals(declared)) {
                throw reward.fail("CONSTRAINT_CONFLICT", "challenge", "Encounters that share a challenge must declare the same reward");
            }
        }

        /**
         * What the ways a fight can end say about the player (P22.7-A, ADR 0083): up to {@value #MAX_DEEDS} entries, each a deed and the
         * verdicts it is seen in. A verdict can show several deeds.
         */
        private void deeds(Fields f) {
            Set<String> named = new HashSet<>();
            for (Fields mark : f.objects("deeds", 0, MAX_DEEDS)) {
                String deed = mark.id("deed", true);
                if (!named.add(deed)) {
                    throw mark.fail("DUPLICATE", "deed", "One entry per deed");
                }
                deeds.add(deed);
                List<String> verdicts = mark.matchingAll("verdicts", EARNING_WORD, VERDICTS.size(), "Expected a verdict of a fight");
                if (verdicts.isEmpty() || !VERDICTS.containsAll(verdicts)) {
                    throw mark.fail("verdicts", "Unsupported value; expected some of " + new TreeSet<>(VERDICTS));
                }
                mark.close();
            }
        }

        /**
         * How the story goes on after this fight is lost (P22.12-D, ADR 0102): 1..{@value #DEFEATS_MAX} ways, of which the first that
         * holds when the fight begins counts. Each says what is at stake, which the player reads before the fight, and what is told after
         * a loss. It may bring the character to another place, let time pass, leave them with some Health, take things from them and leave
         * them owing something ({@link #owes}). Exactly the last way always holds, so a loss is never without one and no way is out of
         * reach. A place has to be one the player may know of and can leave again.
         *
         * @param here the place of the fight
         */
        private void defeats(Fields f, String here) {
            if (!f.has("defeats")) {
                return;
            }
            var ids = new HashSet<String>();
            boolean always = false;
            for (Fields way : f.objects("defeats", 1, DEFEATS_MAX)) {
                if (always) {
                    throw way.fail("CONSTRAINT_CONFLICT", null, "The way before this one always holds, so this one is never reached");
                }
                if (!ids.add(way.id("id", true))) {
                    throw way.fail("DUPLICATE", "id", "Defeat ID already defined in this encounter");
                }
                atMost(way, "stakes", way.text("stakes", true), DEFEAT_STAKES_MAX);
                atMost(way, "outcome", way.text("outcome", true), DEFEAT_OUTCOME_MAX);
                String person = way.ref("by", Set.of("npc"), false);
                if (person != null && !travels(person)) {
                    throw way.fail("CONSTRAINT_CONFLICT", "by", "Only an NPC of this pack with a companion rule can carry the player out");
                }
                // An empty field is an absent one, as for every optional part; an empty condition is refused below.
                always = person == null && !way.has("when") && way.value("owes", false) == null;
                when(way);
                String to = way.ref("to", LOCATION, false);
                if (to != null) {
                    refuge(way, to, here);
                }
                way.integer("minutes", 0, WorldClock.MAX_MINUTES, 0);
                way.integer("health", 0, DEFEAT_HEALTH_MAX, 0);
                var taken = new HashSet<String>();
                for (Fields loss : way.objects("takes", 0, ACTIVITY_ITEMS_MAX)) {
                    String thing = loss.ref("item", ITEM, true);
                    if (!taken.add(thing)) {
                        throw loss.fail("DUPLICATE", "item", "An item that is taken is named once");
                    }
                    int most = spendable(thing);
                    if (loss.integer("quantity", 1, ACTIVITY_UNITS_MAX, 1) > most) {
                        throw loss.fail("RANGE", "quantity", "A loss takes at most " + InventoryModel.MAX_SPENT_STACKS
                                + " stacks of an item, which are " + most + " units of this one");
                    }
                    loss.close();
                }
                owes(way);
                way.close();
            }
            if (!always) {
                throw f.fail("CONSTRAINT_CONFLICT", "defeats", "The last way has neither 'when' nor 'by' nor 'owes', so that one always "
                        + "holds");
            }
        }

        /**
         * What the character owes after a lost fight (P22.12-D2, ADR 0103): some units of one item, to a person of this pack whom the
         * player may know of, within some days. It has to fit one payment. A way that leaves a debt does not always hold, because the
         * person can be gone and because one person is never owed the same thing twice.
         */
        private void owes(Fields way) {
            Fields debt = way.object("owes", false);
            if (debt == null) {
                return;
            }
            Definition creditor = byId.get(debt.ref("to", Set.of("npc"), true));
            if (creditor == null) {
                throw debt.fail("to", "A debt may only be owed to people defined in this pack");
            }
            if ("secret".equals(creditor.data().get("knowledge"))) {
                throw debt.fail("CONSTRAINT_CONFLICT", "to", "The player would be told of a secret person");
            }
            int most = spendable(debt.ref("item", ITEM, true));
            if (debt.integer("quantity", 1, ACTIVITY_UNITS_MAX, 1) > most) {
                throw debt.fail("RANGE", "quantity", "A debt is paid with at most " + InventoryModel.MAX_SPENT_STACKS
                        + " stacks of an item, which are " + most + " units of this one");
            }
            debt.integer("days", 1, DEBT_DAYS_MAX, null);
            debt.close();
        }

        /** Whether an NPC of this pack can travel along; the relationship itself is checked with the NPC. */
        private boolean travels(String person) {
            var npc = byId.get(person);
            return npc != null && npc.data().get("relationship") instanceof Map<?, ?> bond && bond.get("companion") instanceof Map<?, ?>;
        }

        /** Require a place a beaten character can come to: another one than the fight's, no secret, and with a way out. */
        private void refuge(Fields way, String to, String here) {
            var place = byId.get(to);
            if (place == null) {
                throw way.fail("to", "A defeat may only lead to a location defined in this pack");
            }
            if (to.equals(here)) {
                throw way.fail("CONSTRAINT_CONFLICT", "to", "The character is there already; leave 'to' out");
            }
            if ("secret".equals(place.data().get("knowledge"))) {
                throw way.fail("CONSTRAINT_CONFLICT", "to", "The player would be told of a secret location");
            }
            // The location itself is checked elsewhere, so its links are still what the author wrote.
            if (!(place.data().get("links") instanceof List<?> links) || links.stream().noneMatch(this::leads)) {
                throw way.fail("CONSTRAINT_CONFLICT", "to", "Location '" + to + "' has no link with \"accessible\": true to a place the "
                        + "player may know, so nobody could leave it");
            }
        }

        /** Whether the player can take a link, by the rule of play: it is marked accessible and leads to no secret place of this pack. */
        private boolean leads(Object link) {
            return link instanceof Map<?, ?> road && Boolean.TRUE.equals(road.get("accessible")) && !(road.get("to") instanceof String next
                    && byId.get(next) != null && "secret".equals(byId.get(next).data().get("knowledge")));
        }

        /**
         * The fields a weapon and a template attack share (P11.3, docs/11 sections 8-9), every value bounded here so a
         * frozen attack never depends on an unchecked number: the ruleset role added to the score, the damage dice with
         * their attribute contribution ({@code none} for no attribute, the attack's own when omitted) and flat modifier,
         * penetration, range up to the profile's {@code maxRangeEdges} (0 is melee), the defense it is compared against
         * and whether it permits a strong hit. Closes the object.
         */
        private Blow attack(Fields attack) {
            var roles = new HashSet<>(CombatProfile.ROLES);
            String attribute = attack.choice("attribute", roles, null);
            Fields damage = attack.object("damage", true);
            int count = damage.integer("count", 1, CombatProfile.ATTACK_DICE_MAX, 1);
            int sides = damage.integer("sides", 2, CombatProfile.ATTACK_SIDES_MAX, null);
            var contributions = new HashSet<>(roles);
            contributions.add("none");
            String contribution = attribute;
            if (damage.has("attribute")) {
                contribution = damage.choice("attribute", contributions, null);
            }
            int flat = damage.integer("flat", CombatProfile.ATTACK_FLAT_MIN, CombatProfile.ATTACK_FLAT_MAX, 0);
            damage.close();
            attack.integer("penetration", 0, CombatProfile.ATTACK_PENETRATION_MAX, 0);
            attack.integer("range", 0, combatProfile.value("maxRangeEdges"), 0);
            attack.choice("defense", Set.of("guard", "resistance"), "guard");
            attack.bool("strongHit", true);
            // Effects a hit applies (P11.4): after any hit by default, or only after it took Health.
            for (Fields effect : attack.objects("onHit", 0, CombatProfile.ON_HIT_MAX)) {
                combatCondition(effect, "condition");
                effect.choice("phase", Set.of("postHit", "postDamage"), "postHit");
                effect.choice("to", Set.of("target", "self"), "target");
                effect.close();
            }
            attack.close();
            return new Blow(attribute, contribution, count * (sides + 1) + 2 * flat);
        }

        /**
         * What an attack does by itself, for the comparison with a threat tier (P22.16-C).
         *
         * @param attribute role added to the attack score
         * @param contribution role added to the damage, or {@code none}
         * @param twiceAverage twice the average of its dice and its flat modifier
         */
        private record Blow(String attribute, String contribution, int twiceAverage) { }

        /**
         * Warn about an opponent that does not fit the tier it is declared as (P22.16-C, ADR 0110). It is not an error: the author may
         * want exactly that fight, and packs sealed before the comparison existed must still load.
         *
         * @param participant hostile participant
         * @param tier declared threat tier
         * @param level declared level
         * @param body its statistics and the best of its attacks
         */
        private void tier(Fields participant, String tier, int level, TierBody body) {
            var expected = TierBody.of(tier, level);
            var strays = body.strays(expected);
            int lean = body.lean(expected);
            if (strays.isEmpty() && lean == 0) {
                return;
            }
            var told = strays.isEmpty() ? List.of(TierBody.Statistic.values()) : strays;
            String compared = told.stream().map(statistic -> statistic.name().toLowerCase(java.util.Locale.ROOT) + " "
                    + body.shown(statistic) + " for about " + expected.shown(statistic))
                    .collect(java.util.stream.Collectors.joining(", "));
            warnings.add(new PackWarning("OPPONENT_OFF_TIER", participant.document().location(participant.at("stats")),
                    "'" + participant.id("id", true) + "' does not fit a '" + tier + "' opponent of level " + level + ": " + compared
                            + (lean == 0 ? "" : ". Taken together it is " + (lean > 0 ? "harder" : "easier") + " than that")
                            + ". The difficulty of a prepared fight counts the tier, not the statistics"));
        }

        /**
         * A condition a combat rule applies or removes: one of this pack, with a combat form. Another pack's condition cannot
         * be proved to have one when this pack is imported, and the fight must never meet an effect without a definition.
         */
        private void combatCondition(Fields f, String key) {
            String reference = f.ref(key, CONDITION, true);
            Definition condition = byId.get(reference);
            if (condition == null || !(condition.data().get("combat") instanceof Map<?, ?>)) {
                throw f.fail("CONSTRAINT_CONFLICT", key, "Condition '" + reference
                        + "' must be defined in this pack with a combat block");
            }
        }

        /**
         * A condition's {@code combat} block (P11.4, docs/11 section 11): stacking, a declared clock, bounded modifiers,
         * what it prevents and fixed-amount ticks at a declared phase. The closed grammar cannot apply another effect, so
         * effect processing cannot cycle.
         */
        private void conditionCombat(Fields combat) {
            combat.id("stackingKey", false);
            String stacking = combat.choice("stacking", Set.of("replace", "refresh", "strongest", "independent", "additive"),
                    "strongest");
            boolean several = stacking.equals("independent") || stacking.equals("additive");
            if (combat.has("cap") && !several) {
                throw combat.fail("CONSTRAINT_CONFLICT", "cap", "Only independent or additive stacking has a cap");
            }
            combat.integer("cap", 1, CombatProfile.EFFECT_CAP_MAX, 3);
            Fields duration = combat.object("duration", true);
            String clock = duration.choice("clock", Set.of("instant", "nextActivation", "activations", "roundEnds",
                    "worldSeconds", "persistent"), null);
            boolean counted = clock.equals("activations") || clock.equals("roundEnds") || clock.equals("worldSeconds");
            if (counted) {
                duration.integer("count", 0, CombatProfile.EFFECT_COUNT_MAX, null);
            }
            if (clock.equals("nextActivation")) {
                duration.choice("actor", Set.of("target", "source"), "target");
            }
            duration.close();
            combat.integer("priority", -CombatProfile.PRIORITY_MAX, CombatProfile.PRIORITY_MAX, 0);
            combat.integer("guard", -CombatProfile.EFFECT_MODIFIER_MAX, CombatProfile.EFFECT_MODIFIER_MAX, 0);
            combat.integer("resistance", -CombatProfile.EFFECT_MODIFIER_MAX, CombatProfile.EFFECT_MODIFIER_MAX, 0);
            combat.integer("attack", -CombatProfile.EFFECT_MODIFIER_MAX, CombatProfile.EFFECT_MODIFIER_MAX, 0);
            combat.integer("absorption", 0, CombatProfile.EFFECT_AMOUNT_MAX, 0);
            var prevented = new HashSet<String>();
            for (String name : combat.ids("prevents", 4)) {
                if (!Set.of("movement", "actions", "reactions", "resources").contains(name) || !prevented.add(name)) {
                    throw combat.fail("prevents", "A condition prevents movement, actions, reactions or resources, each once");
                }
            }
            for (Fields tick : combat.objects("ticks", 0, CombatProfile.EFFECT_TICKS_MAX)) {
                tick.choice("phase", Set.of("roundOpen", "activationStart", "actionDeclared", "preRoll", "postHit",
                        "postDamage", "activationEnd", "roundEnd"), null);
                if (tick.has("damage") == tick.has("heal")) {
                    throw tick.fail("damage", "A tick either deals damage or heals");
                }
                if (tick.has("damage")) {
                    tick.integer("damage", 1, CombatProfile.EFFECT_AMOUNT_MAX, null);
                } else {
                    tick.integer("heal", 1, CombatProfile.EFFECT_AMOUNT_MAX, null);
                }
                tick.close();
            }
            combat.choice("sourceDefeated", Set.of("persist", "end"), "persist");
            combat.close();
        }

        /**
         * A reaction's fields (P11.4, docs/11 section 10): its trigger, priority, Focus cost, target constraints and one
         * effect. Reaction depth is the kernel's, so nothing here can make one reaction provoke another. An impossible
         * combination, such as a Guard bonus after the blow landed, is {@code CONSTRAINT_CONFLICT}. Closes the object.
         *
         * @param attacks the frozen attacks a counter may name, or null when a reaction cannot name one
         */
        private void reaction(Fields reaction, Set<String> attacks) {
            String trigger = reaction.choice("trigger", Set.of("attacked", "hit", "damaged", "leavesZone"), null);
            reaction.integer("priority", -CombatProfile.PRIORITY_MAX, CombatProfile.PRIORITY_MAX, 0);
            int focus = reaction.integer("focus", 0, CombatProfile.FOCUS_COST_MAX, 0);
            if (focus > 0 && combatProfile.focus() == null) {
                throw reaction.fail("CONSTRAINT_CONFLICT", "focus", "A Focus cost needs the combat rule's focus resource");
            }
            String protects = reaction.choice("protects", Set.of("self", "ally"), "self");
            String answers = reaction.choice("attacks", Set.of("any", "melee", "ranged"), "any");
            Fields effect = reaction.object("effect", true);
            String type = effect.choice("type", Set.of("guard", "absorb", "counter", "apply"), null);
            switch (type) {
                case "guard" -> effect.integer("amount", 1, combatProfile.value("situationalGuardCap"),
                        combatProfile.value("guardBonus"));
                case "absorb" -> effect.integer("amount", 1, CombatProfile.EFFECT_AMOUNT_MAX, null);
                case "counter" -> {
                    if (effect.has("attack")) {
                        String named = effect.id("attack", true);
                        if (attacks == null || !attacks.contains(named)) {
                            throw effect.fail("REFERENCE_UNKNOWN", "attack", "A counter names one of the participant's own attacks");
                        }
                    }
                }
                default -> {
                    combatCondition(effect, "condition");
                    effect.choice("to", Set.of("self", "attacker"), "self");
                }
            }
            effect.close();
            boolean timed = type.equals("guard") && !trigger.equals("attacked")
                    || type.equals("counter") && trigger.equals("attacked")
                    || type.equals("absorb") && !trigger.equals("attacked") && !trigger.equals("hit")
                    || trigger.equals("leavesZone") && (!protects.equals("self") || !answers.equals("any"));
            if (timed) {
                throw reaction.fail("CONSTRAINT_CONFLICT", "trigger", "This effect cannot answer the trigger '" + trigger + "'");
            }
            reaction.close();
        }

        /** A predeclared reaction policy: the mode and the value its predicate reads. Absent means first eligible. */
        private void policy(Fields policy) {
            if (policy == null) {
                return;
            }
            switch (policy.choice("mode", Set.of("off", "first", "healthAtMost", "focusAtLeast"), null)) {
                case "healthAtMost" -> policy.integer("value", 1, 100, null);
                case "focusAtLeast" -> {
                    if (combatProfile.focus() == null) {
                        throw policy.fail("CONSTRAINT_CONFLICT", "mode", "A Focus predicate needs the combat rule's focus resource");
                    }
                    policy.integer("value", 1, CombatProfile.FOCUS_COST_MAX, null);
                }
                default -> { }
            }
            policy.close();
        }

        /**
         * An ability's {@code combat} block (P11.4, docs/11 section 7): either a predeclared reaction or an active form
         * with its costs, cooldown, targets and operations. A normal ability costs at least one point; a free one needs an
         * explicit once-per-activation or once-per-encounter limit, and no operation restores availability.
         */
        private void abilityCombat(Fields combat) {
            if (combatProfile == null) {
                throw combat.fail("CONSTRAINT_CONFLICT", null, "An ability's combat form needs the pack's combat rule");
            }
            Fields reaction = combat.object("reaction", false);
            if (reaction != null) {
                reaction(reaction, null);
                combat.close();
                return;
            }
            int cost = combat.integer("cost", 0, combatProfile.actionPoints(), null);
            String limit = combat.choice("limit", Set.of("none", "activation", "encounter"), "none");
            if (cost == 0 && limit.equals("none")) {
                throw combat.fail("CONSTRAINT_CONFLICT", "cost", "A free ability needs a once-per-activation or once-per-encounter limit");
            }
            combat.integer("cooldownRounds", 0, CombatProfile.ABILITY_COOLDOWN_MAX, 0);
            int focus = combat.integer("focus", 0, CombatProfile.FOCUS_COST_MAX, 0);
            if (focus > 0 && combatProfile.focus() == null) {
                throw combat.fail("CONSTRAINT_CONFLICT", "focus", "A Focus cost needs the combat rule's focus resource");
            }
            String target = combat.choice("target", Set.of("self", "ally", "hostile"), "self");
            if (combat.has("maxTargets") && target.equals("self")) {
                throw combat.fail("CONSTRAINT_CONFLICT", "maxTargets", "A self ability names no target");
            }
            combat.integer("maxTargets", 1, CombatProfile.PARTICIPANTS_MAX + 1, 1);
            combat.integer("range", 0, combatProfile.value("maxRangeEdges"), 0);
            int dice = 0;
            for (Fields operation : combat.objects("operations", 1, CombatProfile.ABILITY_OPERATIONS_MAX)) {
                String type = operation.choice("type", Set.of("damage", "heal", "apply", "remove"), null);
                if (type.equals("damage") || type.equals("heal")) {
                    Fields declared = operation.object("dice", false);
                    if (declared != null) {
                        dice += declared.integer("count", 1, CombatProfile.ATTACK_DICE_MAX, 1);
                        declared.integer("sides", 2, CombatProfile.ATTACK_SIDES_MAX, null);
                        declared.close();
                    }
                    if (operation.has("attribute")) {
                        operation.choice("attribute", new HashSet<>(CombatProfile.ROLES), null);
                    }
                    operation.integer("flat", CombatProfile.ATTACK_FLAT_MIN, CombatProfile.ATTACK_FLAT_MAX, 0);
                    if (type.equals("damage")) {
                        operation.integer("penetration", 0, CombatProfile.ATTACK_PENETRATION_MAX, 0);
                    }
                } else {
                    combatCondition(operation, "condition");
                }
                operation.choice("to", Set.of("target", "self"), "target");
                operation.close();
            }
            if (dice > CombatProfile.ABILITY_DICE_MAX) {
                throw combat.fail("LIMIT", "operations", "An ability may draw at most " + CombatProfile.ABILITY_DICE_MAX + " dice");
            }
            combat.close();
        }

        /**
         * An item's {@code combat} object (P11.3, docs/11 sections 4 and 9): what it adds while worn, so only an
         * equippable item may have one and the pack must declare a combat rule. Guard and armor are bounded by the
         * profile's caps, an optional weapon attack may train a skill and consume units of another item per attempt.
         */
        private void itemCombat(Fields combat, String slot) {
            if (combatProfile == null) {
                throw combat.fail("CONSTRAINT_CONFLICT", null, "Item combat data needs the pack's combat rule (ruleType combat)");
            }
            if (slot == null) {
                throw combat.fail("CONSTRAINT_CONFLICT", null, "Only an equippable item can have combat data");
            }
            combat.integer("guard", 0, combatProfile.value("equipmentGuardCap"), 0);
            combat.integer("armor", 0, combatProfile.value("armorMax"), 0);
            Fields attack = combat.object("attack", false);
            if (attack != null) {
                attack.ref("skill", SKILL, false);
                attack.ref("ammunition", ITEM, false);
                attack(attack);
            }
            combat.close();
        }

        /** A resource key of this pack named by the combat rule; null when optional and absent. */
        private String combatResource(Fields f, String key, boolean required) {
            String resource = f.id(key, required);
            if (resource != null && !resources.containsKey(resource)) {
                throw f.fail("REFERENCE_UNKNOWN", key, "Unknown resource '" + resource + "'; defined resources: "
                        + new TreeSet<>(resources.keySet()));
            }
            return resource;
        }

        /**
         * Encounter template (P11.1, docs/09 section 4, docs/11 sections 3-5 and 13): the location where the player
         * can engage, a zone graph, the starting zones, participants with explicit statistics, objectives and the
         * opening-action policy. Every mechanical value is bounded here, so the frozen encounter never depends on
         * an unchecked number; structural feasibility (a connected space, reachable escape and objective zones,
         * zone capacity, at least one hostile, at most party size plus two hostiles) is a
         * {@code CONSTRAINT_CONFLICT}. The pack must declare a combat rule, whose profile bounds armor and
         * the rounds of a survival objective. A hostile participant may carry item lots it leaves behind when it is
         * defeated, and the encounter may name the challenge it settles (P13.6-A). It may also say how the story goes on when the
         * player loses (P22.12-D).
         */
        private void encounter(Fields f) {
            if (combatProfile == null) {
                throw f.fail("CONSTRAINT_CONFLICT", null, "An encounter needs the pack's combat rule (ruleType combat)");
            }
            f.text("name", true);
            f.text("description", false);
            String here = f.ref("location", LOCATION, true);
            var zones = new LinkedHashMap<String, ZoneGraph.Zone>();
            for (Fields zone : f.objects("zones", 1, ZoneGraph.MAX_ZONES)) {
                String id = zone.id("id", true);
                zone.text("name", true);
                var tags = zone.ids("tags", 8);
                var cover = ZoneGraph.Cover.valueOf(zone.choice("cover", Set.of("none", "partial", "full"), "none")
                        .toUpperCase(java.util.Locale.ROOT));
                boolean obscured = zone.choice("visibility", Set.of("clear", "obscured"), "clear").equals("obscured");
                int capacity = zone.integer("capacity", 1, ZoneGraph.MAX_CAPACITY, 0);
                zone.close();
                if (zones.putIfAbsent(id, new ZoneGraph.Zone(id, new HashSet<>(tags), cover, obscured, capacity)) != null) {
                    throw zone.fail("DUPLICATE", "id", "Zone ID already defined in this encounter");
                }
            }
            var edges = new ArrayList<ZoneGraph.Edge>();
            for (Fields edge : f.objects("edges", 0, ZoneGraph.MAX_EDGES)) {
                String from = zoneRef(edge, "from", zones);
                String to = zoneRef(edge, "to", zones);
                if (from.equals(to)) {
                    throw edge.fail("CONSTRAINT_CONFLICT", "to", "An edge must join two different zones");
                }
                boolean difficult = edge.bool("difficult", false);
                boolean blocked = edge.bool("blocked", false);
                boolean both = edge.bool("bidirectional", true);
                edge.close();
                edges.add(new ZoneGraph.Edge(from, to, difficult, blocked));
                if (both) {
                    edges.add(new ZoneGraph.Edge(to, from, difficult, blocked));
                }
            }
            ZoneGraph graph;
            try {
                graph = new ZoneGraph(zones, edges);
            } catch (IllegalArgumentException conflict) {
                throw f.fail("CONSTRAINT_CONFLICT", "edges", conflict.getMessage());
            }
            String playerZone = zoneRef(f, "playerZone", zones);
            var reachable = graph.reachable(playerZone);
            List<String> escapes = f.ids("escapeZones", ZoneGraph.MAX_ZONES);
            for (String escape : escapes) {
                if (!zones.containsKey(escape)) {
                    throw f.fail("REFERENCE_UNKNOWN", "escapeZones", "Unknown zone '" + escape + "'; declared zones: "
                            + new TreeSet<>(zones.keySet()));
                }
                if (escape.equals(playerZone) || !reachable.contains(escape)) {
                    throw f.fail("CONSTRAINT_CONFLICT", "escapeZones", "Escape zone '" + escape
                            + "' must differ from the player zone and be reachable from it along unblocked edges");
                }
            }
            var occupancy = new HashMap<String, Integer>(Map.of(playerZone, 1));
            var participants = new HashMap<String, String>();
            var lots = new HashSet<String>();
            int hostiles = 0;
            for (Fields participant : f.objects("participants", 1, 8)) {
                String id = participant.id("id", true);
                if (id.equals("player")) {
                    throw participant.fail("id", "Participant ID 'player' is reserved for the protagonist");
                }
                participant.text("name", true);
                String side = participant.choice("side", Set.of("ally", "hostile"), null);
                String zone = zoneRef(participant, "zone", zones);
                participant.ref("npc", Set.of("npc"), false);
                String tier = participant.choice("threat", Set.copyOf(TierBody.TIERS), "standard");
                int level = participant.integer("level", 1, TierBody.LEVEL_MAX, 1);
                Fields stats = participant.object("stats", true);
                int health = stats.integer("health", 1, 999, null);
                stats.integer("focus", 0, 999, 0);
                int guard = stats.integer("guard", 0, 40, null);
                stats.integer("resistance", 0, 40, null);
                int armor = stats.integer("armor", 0, combatProfile.value("armorMax"), 0);
                var roles = new HashMap<String, Integer>(Map.of("none", 0));
                for (String role : CombatProfile.ROLES) {
                    roles.put(role, stats.integer(role, CombatProfile.ROLE_MIN, CombatProfile.ROLE_MAX, 0));
                }
                stats.close();
                // Declared attacks (P11.3): explicit like the statistics, a participant without any passes its turns.
                var attacks = new HashSet<String>();
                int bonus = 0;
                int damage = 0;
                for (Fields attack : participant.objects("attacks", 0, CombatProfile.ATTACKS_MAX)) {
                    if (!attacks.add(attack.id("id", true))) {
                        throw attack.fail("DUPLICATE", "id", "Attack ID already defined for this participant");
                    }
                    int skill = attack.integer("skill", 0, CombatProfile.ATTACK_SKILL_MAX, 0);
                    Blow blow = attack(attack);
                    bonus = Math.max(bonus, skill + roles.get(blow.attribute()));
                    damage = Math.max(damage, blow.twiceAverage() + 2 * roles.get(blow.contribution()));
                }
                // Reactions and entry conditions (P11.4): Brace is every participant's, first by default.
                policy(participant.object("brace", false));
                var reactions = new HashSet<String>();
                // The ID of the default reaction, which any participant has without declaring it.
                reactions.add("brace");
                for (Fields reaction : participant.objects("reactions", 0, CombatProfile.REACTIONS_MAX)) {
                    if (!reactions.add(reaction.id("id", true))) {
                        throw reaction.fail("DUPLICATE", "id", "Reaction ID already defined for this participant");
                    }
                    policy(reaction.object("policy", false));
                    reaction(reaction, attacks);
                }
                for (String condition : participant.refs("conditions", CONDITION, CombatProfile.EFFECTS_ACTIVE_MAX)) {
                    Definition defined = byId.get(condition);
                    if (defined == null || !(defined.data().get("combat") instanceof Map<?, ?>)) {
                        throw participant.fail("CONSTRAINT_CONFLICT", "conditions", "Condition '" + condition
                                + "' must be defined in this pack with a combat block");
                    }
                }
                // Item lots a defeated hostile leaves (P13.6-A). A lot ID ends its claim's settlement key, so it is unique
                // in the whole encounter, not only for its participant.
                for (Fields lot : participant.objects("carries", 0, 8)) {
                    if (side.equals("ally")) {
                        throw lot.fail("CONSTRAINT_CONFLICT", null, "Only a hostile participant leaves items behind");
                    }
                    if (!lots.add(lot.matching("id", KEY_ID, true, KEY_ID_TEXT))) {
                        throw lot.fail("DUPLICATE", "id", "Lot ID already defined in this encounter");
                    }
                    lot.ref("item", ITEM, true);
                    lot.integer("quantity", 1, MAX_QUEST_REWARD_UNITS, 1);
                    lot.bool("equipped", false);
                    lot.close();
                }
                participant.close();
                if (participants.putIfAbsent(id, side) != null) {
                    throw participant.fail("DUPLICATE", "id", "Participant ID already defined in this encounter");
                }
                if (side.equals("hostile")) {
                    hostiles++;
                    tier(participant, tier, level, new TierBody(health, guard, armor, bonus, damage));
                }
                int capacity = zones.get(zone).capacity();
                if (occupancy.merge(zone, 1, Integer::sum) > capacity && capacity > 0) {
                    throw participant.fail("CONSTRAINT_CONFLICT", "zone", "Zone '" + zone + "' holds at most "
                            + capacity + " occupants at the start");
                }
            }
            Fields reward = f.object("reward", false);
            if (reward != null) {
                reward(reward);
            }
            deeds(f);
            defeats(f, here);
            int party = 1 + participants.size() - hostiles;
            if (hostiles == 0) {
                throw f.fail("CONSTRAINT_CONFLICT", "participants", "An encounter needs at least one hostile participant");
            }
            if (hostiles > party + 2) {
                throw f.fail("CONSTRAINT_CONFLICT", "participants", hostiles + " hostile participants exceed the party size "
                        + party + " plus 2");
            }
            if (zones.get(playerZone).capacity() > 0 && occupancy.get(playerZone) > zones.get(playerZone).capacity()) {
                throw f.fail("CONSTRAINT_CONFLICT", "playerZone", "Zone '" + playerZone + "' holds at most "
                        + zones.get(playerZone).capacity() + " occupants at the start");
            }
            var objectives = new HashSet<String>();
            for (Fields objective : f.objects("objectives", 1, 8)) {
                String id = objective.id("id", true);
                objective.text("name", false);
                switch (objective.choice("kind", Set.of("defeatHostiles", "escape", "reachZone", "survive", "protect"), null)) {
                    case "escape" -> {
                        if (escapes.isEmpty()) {
                            throw objective.fail("CONSTRAINT_CONFLICT", "kind", "An escape objective needs escapeZones");
                        }
                    }
                    case "reachZone" -> {
                        String zone = zoneRef(objective, "zone", zones);
                        if (zone.equals(playerZone) || !reachable.contains(zone)) {
                            throw objective.fail("CONSTRAINT_CONFLICT", "zone", "Objective zone '" + zone
                                    + "' must differ from the player zone and be reachable from it along unblocked edges");
                        }
                    }
                    case "survive" -> objective.integer("rounds", 1, combatProfile.roundCap(), null);
                    case "protect" -> {
                        String ally = objective.id("participant", true);
                        if (!"ally".equals(participants.get(ally))) {
                            throw objective.fail("REFERENCE_UNKNOWN", "participant", "'" + ally
                                    + "' is not an allied participant of this encounter");
                        }
                    }
                    default -> { }
                }
                objective.close();
                if (!objectives.add(id)) {
                    throw objective.fail("DUPLICATE", "id", "Objective ID already defined in this encounter");
                }
            }
            f.choice("opening", Set.of("initiative", "first", "forbidden"), "initiative");
            // What an undecided fight becomes at the round cap (P11.5, docs/11 section 13): never a harm to anybody.
            f.choice("disengagement", Set.of("stalemate", "escape"), "stalemate");
            // Declared social and scene actions (P11.2, docs/11 section 7.1): words change a fight only through these.
            var actions = new HashSet<String>();
            for (Fields action : f.objects("actions", 0, 8)) {
                String id = action.id("id", true);
                action.text("name", true);
                action.text("description", false);
                String kind = action.choice("kind", Set.of("social", "scene"), null);
                // A normal action costs at least one point and fits one activation (docs/11 section 7).
                action.integer("cost", 1, combatProfile.actionPoints(), combatProfile.value("interactCost"));
                if (kind.equals("social")) {
                    String intent = action.choice("intent", Set.of("persuade", "intimidate", "negotiate", "distract", "request"), null);
                    String recipients = action.choice("recipients", Set.of("hostile", "ally", "any"), "hostile");
                    // A declared check and negotiation terms (P11.5): an agreement exists only through these.
                    Fields check = action.object("check", false);
                    if (check != null) {
                        check.choice("attribute", new HashSet<>(CombatProfile.ROLES), null);
                        check.ref("skill", SKILL, false);
                        if (check.has("difficulty")) {
                            check.integer("difficulty", 0, CombatProfile.CHECK_DIFFICULTY_MAX, null);
                        }
                        check.close();
                    }
                    String terms = terms(action, "terms");
                    String counteroffer = terms(action, "counteroffer");
                    if (terms != null && !(intent.equals("negotiate") && recipients.equals("hostile"))) {
                        throw action.fail("CONSTRAINT_CONFLICT", "terms", "Only a negotiation addressing hostiles proposes terms");
                    }
                    if (counteroffer != null && terms == null) {
                        throw action.fail("CONSTRAINT_CONFLICT", "counteroffer", "A counteroffer answers proposed terms");
                    }
                    if (counteroffer != null && counteroffer.equals(terms)) {
                        throw action.fail("DUPLICATE", "counteroffer", "A counteroffer differs from the proposed terms");
                    }
                } else {
                    if (action.has("zone")) {
                        zoneRef(action, "zone", zones);
                    }
                    Fields passage = action.object("passage", true);
                    String from = zoneRef(passage, "from", zones);
                    String to = zoneRef(passage, "to", zones);
                    if (!passage.has("blocked")) {
                        throw passage.fail("blocked", "A passage states whether the action blocks or opens it");
                    }
                    passage.bool("blocked", false);
                    passage.close();
                    if (edges.stream().noneMatch(edge -> edge.from().equals(from) && edge.to().equals(to)
                            || edge.from().equals(to) && edge.to().equals(from))) {
                        throw action.fail("REFERENCE_UNKNOWN", "passage", "No declared edge joins zones '" + from
                                + "' and '" + to + "'");
                    }
                }
                action.close();
                if (!actions.add(id)) {
                    throw action.fail("DUPLICATE", "id", "Action ID already defined in this encounter");
                }
            }
        }

        /**
         * Optional declared terms of a negotiation: a closed kind, public text and what accepting costs, which fits one
         * activation like any action but may be zero, because accepting can be a decision alone.
         *
         * @return the terms ID, or null when the action declares none
         */
        private String terms(Fields action, String key) {
            Fields terms = action.object(key, false);
            if (terms == null) {
                return null;
            }
            String id = terms.id("id", true);
            terms.text("name", true);
            terms.text("description", false);
            terms.choice("kind", Set.of("truce", "recipientSurrenders", "playerSurrenders"), null);
            terms.integer("cost", 0, combatProfile.actionPoints(), 0);
            terms.close();
            return id;
        }

        /** A required zone reference of an encounter; an undeclared zone is REFERENCE_UNKNOWN listing the zones. */
        private static String zoneRef(Fields f, String key, Map<String, ZoneGraph.Zone> zones) {
            String zone = f.id(key, true);
            if (!zones.containsKey(zone)) {
                throw f.fail("REFERENCE_UNKNOWN", key, "Unknown zone '" + zone + "'; declared zones: "
                        + new TreeSet<>(zones.keySet()));
            }
            return zone;
        }

        /**
         * Rest policies (docs/10 section 8): how long a rest takes, where it may be taken (a location
         * tag), how likely an interruption is, which resources it restores and which conditions it
         * removes. Every policy must change something, and a resource is restored at most once, so a
         * rest can never be an empty action that only passes time.
         */
        private void rest(Fields f) {
            for (Fields policy : f.objects("policies", 1, 16)) {
                String id = policy.id("id", true);
                policy.text("name", true);
                policy.integer("minutes", 1, WorldClock.MAX_MINUTES, null);
                policy.id("locationTag", false);
                policy.integer("interruptionChancePercent", 0, 99, 0);
                Set<String> restored = new HashSet<>();
                for (Fields restores : policy.objects("restores", 0, 8)) {
                    String resource = restores.id("resource", true);
                    if (!resources.containsKey(resource)) {
                        throw restores.fail("REFERENCE_UNKNOWN", "resource", "Unknown resource '" + resource
                                + "'; defined resources: " + new TreeSet<>(resources.keySet()));
                    }
                    if (!restored.add(resource)) {
                        throw restores.fail("DUPLICATE", "resource", "Duplicate restoration of one resource");
                    }
                    restores.integer("amount", 1, VALUE_MAX, null);
                    restores.close();
                }
                List<String> removed = policy.refs("removesConditions", CONDITION, 8);
                if (restored.isEmpty() && removed.isEmpty()) {
                    throw policy.fail("restores", "A rest policy must restore a resource or remove a condition");
                }
                policy.close();
                if (!restPolicies.add(id)) {
                    throw policy.fail("DUPLICATE", "id", "Rest policy ID already defined");
                }
            }
        }

        /**
         * What the player can spend time on (P22.10-C, ADR 0095): where and when it can begin, how long it lasts, what it costs and uses
         * up, what comes of it and how often it can be done. An activity that changes nothing is legal: the time it takes is what it
         * costs, and a condition can count it. With a check it may fail (P22.12-A), and it may find something out (P22.12-C).
         */
        private void activities(Fields f) {
            for (Fields activity : f.objects(ACTIVITIES, 1, ACTIVITIES_MAX)) {
                String id = activity.id("id", true);
                if (!activityIds.add(id)) {
                    throw activity.fail("DUPLICATE", "id", "Activity ID already defined");
                }
                atMost(activity, "name", activity.text("name", true), ACTIVITY_NAME_MAX);
                atMost(activity, "description", activity.text("description", false), ACTIVITY_TEXT_MAX);
                activity.integer("minutes", 1, WorldClock.MAX_MINUTES, null);
                circumstances(activity);
                deal(activity);
                boolean attempt = check(activity);
                Fields limit = activity.object("limit", false);
                boolean once = false;
                if (limit != null) {
                    limit.integer("times", 1, ACTIVITY_TIMES_MAX, null);
                    once = limit.choice("every", Set.of("day", "campaign"), null).equals("campaign");
                    limit.close();
                }
                reveals(activity, id, !once || !attempt);
                activity.close();
            }
        }

        /**
         * What the character finds out by an activity (P22.12-C, ADR 0101): 0..{@value #TOPIC_FACTS_MAX} facts of this pack's places and
         * NPCs. With a check they are found only when it succeeds.
         *
         * @param lasting whether it can be tried again until it succeeds
         */
        private void reveals(Fields activity, String id, boolean lasting) {
            Set<String> found = new HashSet<>();
            for (Fields reveal : activity.objects("reveals", 0, TOPIC_FACTS_MAX)) {
                String fact = knowable(reveal, null);
                if (!found.add(fact)) {
                    throw reveal.fail("DUPLICATE", "fact", "An activity reveals a fact once");
                }
                reveal.close();
            }
            ways.add(new Way(found, "activity:" + id, activity.has("when") ? activity.value("when", true) : null, lasting));
        }

        /**
         * How an activity can fail (P22.12-A, ADR 0099): the attribute and the skill that count, how hard it is, what helps or hinders,
         * and what is told and what happens either way. The effects of the activity itself come only with a success.
         *
         * @return whether it can fail; an author may leave the key empty, which is no check
         */
        private boolean check(Fields activity) {
            Fields check = activity.object("check", false);
            if (check == null) {
                return false;
            }
            rolled(check);
            atMost(check, "success", check.text("success", true), ATTEMPT_OUTCOME_MAX);
            atMost(check, "failure", check.text("failure", true), ATTEMPT_OUTCOME_MAX);
            program(check, "setback");
            check.close();
            return true;
        }

        /** What is rolled: the attribute and the skill that count, how hard it is, and what helps or hinders. */
        private void rolled(Fields f) {
            String attribute = f.id("attribute", true);
            if (!attributes.containsKey(attribute)) {
                throw f.fail("REFERENCE_UNKNOWN", "attribute", "Unknown attribute '" + attribute + "'");
            }
            f.ref("skill", SKILL, false);
            f.choice("difficulty", DIFFICULTIES, null);
            Set<String> known = new HashSet<>();
            for (Fields modifier : f.objects("modifiers", 0, ATTEMPT_MODIFIERS_MAX)) {
                if (!known.add(modifier.id("id", true))) {
                    throw modifier.fail("DUPLICATE", "id", "Modifier ID already defined here");
                }
                modifier.value("when", true);
                when(modifier);
                if (modifier.integer("amount", -CheckRules.CIRCUMSTANCE_CAP, CheckRules.CIRCUMSTANCE_CAP, null) == 0) {
                    throw modifier.fail("RANGE", "amount", "A modifier helps or hinders; zero does neither");
                }
                atMost(modifier, "why", modifier.text("why", true), ATTEMPT_WHY_MAX);
                modifier.close();
            }
        }

        /** Where and when an activity or a moment is possible: a place or a tag of places, parts of the day, weekdays, a condition. */
        private void circumstances(Fields f) {
            if (f.ref("place", LOCATION, false) != null && f.has("locationTag")) {
                throw f.fail("CONSTRAINT_CONFLICT", "locationTag", "Name either one place or a tag of its places");
            }
            f.id("locationTag", false);
            named(f, "partsOfDay", partsOfDay(), WorldCalendar.MAX_PARTS);
            named(f, "weekdays", weekdays(), WorldCalendar.MAX_WEEKDAYS);
            when(f);
        }

        /** An optional condition over what the player did and has. */
        private void when(Fields f) {
            if (f.has("when")) {
                Expressions.analyze(f.document(), f.at("when"), f.value("when", true), Expressions.Scope.WORLD, Expressions.Type.BOOLEAN,
                        this);
            }
        }

        /**
         * What an activity or a choice costs and uses up, and what comes of it for the character alone.
         *
         * @return whether it asks for a resource or an item, so that somebody may be unable to afford it
         */
        private boolean deal(Fields f) {
            boolean costly = costs(f, 1);
            Set<String> used = new HashSet<>();
            for (Fields item : f.objects("items", 0, ACTIVITY_ITEMS_MAX)) {
                String thing = item.ref("item", ITEM, true);
                if (!used.add(thing)) {
                    throw item.fail("DUPLICATE", "item", "An item that is used up is named once");
                }
                int most = spendable(thing);
                if (item.integer("quantity", 1, ACTIVITY_UNITS_MAX, 1) > most) {
                    throw item.fail("RANGE", "quantity", "One command takes at most " + InventoryModel.MAX_SPENT_STACKS
                            + " stacks of an item, which are " + most + " units of this one");
                }
                item.close();
            }
            program(f, "effects");
            return costly || !used.isEmpty();
        }

        /** An optional list of effects that work outside a fight and concern the character alone, within what one command may create. */
        private void program(Fields f, String key) {
            effectNodes = 0;
            createdUnits = 0;
            effectTypes = ACTIVITY_EFFECTS;
            effects(f, key, 0, null, 1, null);
            effectTypes = EFFECT_TYPES;
            if (createdUnits > CREATED_UNITS_MAX) {
                throw f.fail("RANGE", key, "One command creates at most " + CREATED_UNITS_MAX
                        + " units, counting every branch; these effects name " + createdUnits);
            }
        }

        /**
         * A moment (P22.11, ADR 0097): what the player reads when it begins, who has to be there, where, when and under which condition,
         * and up to {@value #MOMENT_CHOICES_MAX} choices. A brief tells the narrator how to tell it, and the player never reads it. One
         * choice at least has neither a condition nor a price, so a player who is asked can always answer. Without choices it only tells
         * something, and then it is over at once: it has no offers and no way out. Such a moment can be an ending (ADR 0098), with an
         * epilogue and the route it closes.
         */
        private void moment(Fields f) {
            if (++moments > MOMENTS_MAX) {
                throw f.fail("LIMIT", null, "A pack declares at most " + MOMENTS_MAX + " moments");
            }
            atMost(f, "name", f.text("name", true), MOMENT_NAME_MAX);
            atMost(f, "opening", f.text("opening", true), MOMENT_OPENING_MAX);
            atMost(f, "brief", f.text("brief", false), MOMENT_BRIEF_MAX);
            for (String person : f.refs("with", Set.of("npc"), MOMENT_CAST_MAX)) {
                Definition npc = byId.get(person);
                if (npc == null) {
                    throw f.fail("with", "A moment may only wait for people defined in this pack");
                }
                if ("secret".equals(npc.data().get("knowledge"))) {
                    throw f.fail("CONSTRAINT_CONFLICT", "with", "The player would be told of a secret person");
                }
            }
            circumstances(f);
            f.integer("priority", 0, MOMENT_PRIORITY_MAX, 0);
            Fields ending = f.object("ending", false);
            if (ending != null) {
                ending.id("route", false);
                atMost(ending, "epilogue", ending.text("epilogue", true), MOMENT_EPILOGUE_MAX);
                ending.close();
            }
            var ids = new HashSet<String>();
            boolean open = false;
            for (Fields choice : f.objects("choices", 0, MOMENT_CHOICES_MAX)) {
                String id = choice.id("id", true);
                if (id.equals(OTHERWISE)) {
                    throw choice.fail("CONSTRAINT_CONFLICT", "id", "'" + OTHERWISE + "' stands for the default way out");
                }
                if (!ids.add(id)) {
                    throw choice.fail("DUPLICATE", "id", "Duplicate choice ID");
                }
                atMost(choice, "text", choice.text("text", true), MOMENT_CHOICE_MAX);
                atMost(choice, "outcome", choice.text("outcome", true), MOMENT_OUTCOME_MAX);
                when(choice);
                boolean costly = deal(choice);
                open |= !costly && !choice.has("when");
                choice.close();
            }
            if (ids.isEmpty()) {
                for (String key : List.of("offers", "exchanges", OTHERWISE)) {
                    if (f.has(key)) {
                        throw f.fail("CONSTRAINT_CONFLICT", key, "A moment without choices is over when it is told");
                    }
                }
                return;
            }
            if (ending != null) {
                throw f.fail("CONSTRAINT_CONFLICT", "ending", "An ending only tells; let it wait for the choice of another moment");
            }
            if (!open) {
                throw f.fail("CONSTRAINT_CONFLICT", "choices", "One choice at least needs no condition, cost or item");
            }
            f.integer("offers", 1, MOMENT_OFFERS_MAX, MOMENT_OFFERS_MAX);
            f.integer("exchanges", 1, MOMENT_EXCHANGES_MAX, MOMENT_EXCHANGES);
            atMost(f, OTHERWISE, f.text(OTHERWISE, false), MOMENT_OUTCOME_MAX);
        }

        /** Most units of an item one command can use up; an item of a dependency has no local stack size to count with. */
        private int spendable(String reference) {
            var definition = byId.get(reference);
            if (definition == null) {
                return ACTIVITY_UNITS_MAX;
            }
            // The item itself is validated later, so its stack is still what the author wrote.
            int stack = definition.data().get("maxStack") instanceof Number declared ? declared.intValue() : 1;
            return Math.min(ACTIVITY_UNITS_MAX, InventoryModel.MAX_SPENT_STACKS * Math.min(ACTIVITY_UNITS_MAX, stack));
        }

        /** Read a list of names of the calendar; an absent or empty one names none. */
        private static void named(Fields f, String key, Set<String> known, int max) {
            for (String id : f.ids(key, max)) {
                if (!known.contains(id)) {
                    throw f.fail("REFERENCE_UNKNOWN", key, known.isEmpty() ? "This pack's calendar names no " + key
                            : "Unknown entry '" + id + "'; the calendar's " + key + ": " + new TreeSet<>(known));
                }
            }
        }

        /**
         * The pack's calendar (P22.10, ADR 0094): the parts of a day, the days of a week, the months, when a playthrough begins, and what
         * happens on a date. It only names the moments of the one world clock. What it leaves out keeps the engine's own reading, and
         * {@code start} may only name a day the calendar has. A pack has at most one, and an empty one is refused because it would say
         * nothing.
         */
        private void calendar(Fields f) {
            if (calendarDeclared) {
                throw f.fail("DUPLICATE", "ruleType", "A pack may define one calendar");
            }
            calendarDeclared = true;
            int previous = -1;
            var parts = new HashSet<String>();
            // An absent list keeps the engine's parts of the day; one part alone would not divide a day.
            for (Fields part : f.has("partsOfDay") ? f.objects("partsOfDay", 2, WorldCalendar.MAX_PARTS) : List.<Fields>of()) {
                parts.add(named(part, parts));
                int from = CampaignCalendar.minute(part.matching("from", DAY_TIME, true, DAY_TIME_TEXT));
                if (from <= previous) {
                    throw part.fail("CONSTRAINT_CONFLICT", "from", "Parts of the day begin in strictly increasing order");
                }
                previous = from;
                part.close();
            }
            var weekdays = new HashSet<String>();
            for (Fields day : f.has("weekdays") ? f.objects("weekdays", 2, WorldCalendar.MAX_WEEKDAYS) : List.<Fields>of()) {
                weekdays.add(named(day, weekdays));
                day.close();
            }
            var months = new LinkedHashMap<String, Integer>();
            for (Fields month : f.has("months") ? f.objects("months", 1, WorldCalendar.MAX_MONTHS) : List.<Fields>of()) {
                String id = named(month, months.keySet());
                months.put(id, month.integer("days", 1, WorldCalendar.MAX_MONTH_DAYS, null));
                month.close();
            }
            Fields start = f.object("start", false);
            long begins = 0;
            if (start != null) {
                if (f.value("start", true) instanceof Map<?, ?> named && named.isEmpty()) {
                    throw f.fail("start", "A start must name a time, a weekday, a month, a day or a year");
                }
                begins = CampaignCalendar.moment(1, start.matching("time", DAY_TIME, false, DAY_TIME_TEXT));
                known(start, "weekday", weekdays, "weekdays");
                String month = known(start, "month", months.keySet(), "months");
                if (months.isEmpty() && (start.has("day") || start.has("year"))) {
                    throw start.fail("CONSTRAINT_CONFLICT", start.has("day") ? "day" : "year", "A date needs the calendar's months");
                }
                start.integer("day", 1, months.isEmpty() ? 1 : month == null ? months.values().iterator().next() : months.get(month), 1);
                if (start.has("year")) {
                    start.integer("year", 0, WorldCalendar.MAX_YEAR, null);
                }
                start.close();
            } else if (parts.isEmpty() && weekdays.isEmpty() && months.isEmpty() && !f.has("events")) {
                throw f.fail("start", "A calendar must name a start, parts of the day, weekdays, months or events");
            }
            calendarEvents(f, begins);
        }

        /**
         * What happens once on a fixed day of the campaign. An event the player is told of may only name a public place; one that is never
         * told is there for conditions alone.
         */
        private void calendarEvents(Fields f, long begins) {
            var events = new HashSet<String>();
            for (Fields event : f.has("events") ? f.objects("events", 1, WorldCalendar.MAX_EVENTS) : List.<Fields>of()) {
                String id = event.id("id", true);
                if (!events.add(id)) {
                    throw event.fail("DUPLICATE", "id", "The calendar already has '" + id + "'");
                }
                atMost(event, "name", event.text("name", true), WorldCalendar.EVENT_NAME_MAX);
                atMost(event, "description", event.text("description", false), WorldCalendar.EVENT_TEXT_MAX);
                int day = event.integer("day", 1, LAST_DAY, null);
                if (CampaignCalendar.moment(day, event.matching("time", DAY_TIME, false, DAY_TIME_TEXT)) <= begins) {
                    throw event.fail("CONSTRAINT_CONFLICT", "day", "A dated event happens after the playthrough begins");
                }
                String announced = event.choice("announce", ANNOUNCED, "before");
                String place = event.ref("place", LOCATION, false);
                // A place of another pack is checked when the campaign reads the calendar, which then leaves a secret one out.
                Definition named = place == null ? null : byId.get(place);
                if (named != null && !announced.equals("never") && "secret".equals(named.data().get("knowledge"))) {
                    throw event.fail("CONSTRAINT_CONFLICT", "place", "The player would be told of a secret location");
                }
                event.close();
            }
        }

        /** Read the identity and the short name of one entry of a calendar; an identity not yet known names one entry of its list. */
        private String named(Fields entry, Set<String> known) {
            String id = entry.id("id", true);
            if (known.contains(id)) {
                throw entry.fail("DUPLICATE", "id", "The calendar already has '" + id + "'");
            }
            if (entry.text("name", true).length() > WorldCalendar.NAME_MAX) {
                throw entry.fail("name", "Expected at most " + WorldCalendar.NAME_MAX + " characters");
            }
            return id;
        }

        /** Read an optional entry of a calendar's list by identity. */
        private static String known(Fields f, String key, Set<String> ids, String list) {
            String id = f.id(key, false);
            if (id != null && !ids.contains(id)) {
                throw f.fail("REFERENCE_UNKNOWN", key, "Unknown entry '" + id + "'; the calendar's " + list + ": " + new TreeSet<>(ids));
            }
            return id;
        }

        /** Parts of the day of this pack's calendar read from raw data (P22.10), or the engine's own when it names none. */
        @Override
        public Set<String> partsOfDay() {
            var declared = calendarIds("partsOfDay");
            return declared.isEmpty() ? WorldCalendar.STANDARD.parts().stream().map(WorldCalendar.Part::id)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet()) : declared;
        }

        /** Days of the week of this pack's calendar read from raw data (P22.10). */
        @Override
        public Set<String> weekdays() {
            return calendarIds("weekdays");
        }

        /** Dated events of this pack's calendar read from raw data (P22.10). */
        @Override
        public Set<String> datedEvents() {
            return calendarIds("events");
        }

        /** Activities of this pack read from raw data (P22.10-C). */
        @Override
        public Set<String> activities() {
            return activityIds(activity -> true);
        }

        /** Activities of this pack with a check, read from raw data (P22.12-A). */
        @Override
        public Set<String> attempts() {
            return activityIds(activity -> activity.get("check") instanceof Map<?, ?>);
        }

        /** Keep what a condition asks to be known, for {@link #discoverable}. */
        @Override
        public void asksFor(String owner, String fact, SourceLocation at) {
            factUses.add(new FactUse(at, owner + "/" + fact, false));
        }

        /** Identities of the activities of this pack that are like this. */
        private Set<String> activityIds(java.util.function.Predicate<Map<?, ?>> which) {
            return ids(rule -> rule.kind().equals("rule") && ACTIVITIES.equals(rule.data().get("ruleType")), ACTIVITIES, which);
        }

        /** How a moment of this pack can end, read from raw data (P22.11). */
        @Override
        public Set<String> choices(String momentRef) {
            Definition moment = byId.get(momentRef);
            if (moment == null) {
                return null;
            }
            Set<String> ids = ids(moment::equals, "choices");
            if (!ids.isEmpty()) {
                ids.add(OTHERWISE);
            }
            return ids;
        }

        /** Identities of one list of the pack's calendar. */
        private Set<String> calendarIds(String list) {
            return ids(CampaignCalendar::declares, list);
        }

        /** Identities of one list of some definitions, every entry of it. */
        private Set<String> ids(java.util.function.Predicate<Definition> holders, String list) {
            return ids(holders, list, entry -> true);
        }

        /**
         * Identities of the entries of one list that are like this, over some definitions; a malformed entry is read as missing here and
         * reported where it is declared.
         */
        private Set<String> ids(java.util.function.Predicate<Definition> holders, String list,
                java.util.function.Predicate<Map<?, ?>> which) {
            var ids = new HashSet<String>();
            byId.values().stream().filter(holders).forEach(holder -> {
                if (holder.data().get(list) instanceof List<?> entries) {
                    for (Object entry : entries) {
                        if (entry instanceof Map<?, ?> map && map.get("id") instanceof String id && which.test(map)) {
                            ids.add(id);
                        }
                    }
                }
            });
            return ids;
        }

        /**
         * Derived statistics: pure functions of attribute values and skill ranks (docs/10 section 1).
         * A formula may read neither dice nor current resource values, so a derived value is
         * reproducible from the stored base values and never depends on a draw or on spent
         * resources. Its proven interval must lie inside the declared bounds, so a consumer can
         * rely on the range without clamping; use {@code clamp} in the formula to narrow it.
         */
        private void derivedStats(Fields f) {
            for (Fields stat : f.objects("stats", 1, 16)) {
                String id = stat.id("id", true);
                stat.text("name", true);
                int min = stat.integer("min", -VALUE_MAX, VALUE_MAX, 0);
                int max = stat.integer("max", -VALUE_MAX, VALUE_MAX, null);
                if (max < min) {
                    throw stat.fail("max", "Maximum must not be below minimum");
                }
                if (attributes.containsKey(id) || resources.containsKey(id)) {
                    throw stat.fail("DUPLICATE", "id", "Derived statistic ID is already an attribute or resource");
                }
                Object formula = stat.value("formula", true);
                if (readsAtom(formula, "dice") || readsAtom(formula, "resource")) {
                    throw stat.fail("formula", "A derived statistic may read only attributes and skills");
                }
                var result = Expressions.analyze(stat.document(), stat.at("formula"), formula, Expressions.Scope.ACTOR,
                        Expressions.Type.NUMBER, this);
                if (result.min() < min || result.max() > max) {
                    throw stat.fail("RANGE", "formula", "Formula may range " + result.min() + ".." + result.max()
                            + "; declared " + min + ".." + max);
                }
                stat.close();
                if (!derivedStats.add(id)) {
                    throw stat.fail("DUPLICATE", "id", "Derived statistic ID already defined");
                }
            }
        }

        /** Whether any node of an expression tree is the named atom; the tree is already size-bounded. */
        private static boolean readsAtom(Object node, String atom) {
            if (node instanceof Map<?, ?> map) {
                return map.entrySet().stream().anyMatch(entry -> atom.equals(entry.getKey()) || readsAtom(entry.getValue(), atom));
            }
            return node instanceof List<?> list && list.stream().anyMatch(child -> readsAtom(child, atom));
        }

        /**
         * Equipment vocabulary: the hands an actor has and the named slots with a capacity and
         * optional compatibility tags. Only one equipment rule may exist per pack, because two
         * would have to be merged by an unstated precedence.
         */
        private void equipment(Fields f) {
            if (!equipmentSlots.isEmpty()) {
                throw f.fail("DUPLICATE", "slots", "A pack may define one equipment rule");
            }
            handCapacity = f.integer("hands", 1, MAX_HANDS, DEFAULT_HANDS);
            for (Fields slot : f.objects("slots", 1, 16)) {
                String id = slot.id("id", true);
                slot.text("name", true);
                int capacity = slot.integer("capacity", 1, 8, 1);
                var accepts = Set.copyOf(slot.ids("accepts", 16));
                slot.close();
                if (equipmentSlots.putIfAbsent(id, new EquipmentSlot(capacity, accepts)) != null) {
                    throw slot.fail("DUPLICATE", "id", "Equipment slot ID already defined");
                }
            }
        }

        /** Slot and hand usage of the items a creation profile equips at the start. */
        private static final class StartingLoadout {
            private final Map<String, Integer> slotUse = new HashMap<>();
            private int hands;
            private final List<String> items = new ArrayList<>();
        }

        /**
         * Check that one starting item can be worn together with those already equipped by the same
         * profile. Only local definitions are comparable here; an external item is rechecked against the
         * pinned closure when the campaign is created. The diagnostic lists every item involved so the
         * author sees the conflict, not just the last item read (docs/09 section 10).
         */
        private void startingEquipment(Fields loadout, String reference, StartingLoadout worn) {
            Definition definition = byId.get(reference);
            if (definition == null) {
                return;
            }
            // Equippable items never stack (checked on the item), so the stack-limit check above already
            // limits an equipped grant to quantity 1.
            String slot = (String) definition.data().get("slot");
            if (slot == null) {
                throw loadout.fail("equipped", "Item '" + reference + "' has no equipment slot");
            }
            var slotRule = equipmentSlots.get(slot);
            if (slotRule == null) {
                // The item definition itself reports the unknown slot; this is only its starting use.
                return;
            }
            worn.items.add(reference);
            int hands = definition.data().get("hands") instanceof Number number ? number.intValue() : 0;
            if (worn.slotUse.merge(slot, 1, Integer::sum) > slotRule.capacity()) {
                throw loadout.fail("CONSTRAINT_CONFLICT", "equipped", "Starting loadout overfills slot '" + slot
                        + "'; equipped items: " + worn.items);
            }
            worn.hands += hands;
            if (worn.hands > handCapacity) {
                throw loadout.fail("CONSTRAINT_CONFLICT", "equipped", "Starting loadout needs " + worn.hands
                        + " hands; the pack's actors have " + handCapacity + "; equipped items: " + worn.items);
            }
        }

        /** Compiled facts of one equipment slot: how many items fit and which item tags it accepts (empty: any). */
        private record EquipmentSlot(int capacity, Set<String> accepts) {
        }

        /**
         * Read the facts shared by world definitions. A fact with an {@code id}, unique in its definition, can be told by a topic
         * (P22.5-A) and is therefore short; one without an ID only describes the world to the author's tools.
         *
         * <p>A fact with an ID may carry a {@code rumor} (P22.5-B, ADR 0078): who has heard it first, 1..{@value #RUMOR_FROM_MAX}
         * NPCs, an optional condition that starts it, and whether it is so. It travels along the report routes of those who heard it.
         */
        private void facts(Fields f) {
            Set<String> ids = new HashSet<>();
            for (Fields fact : f.objects("facts", 0, 50)) {
                String id = fact.id("id", false);
                String text = fact.text("text", true);
                if (id != null) {
                    if (!ids.add(id)) {
                        throw fact.fail("DUPLICATE", "id", "Duplicate fact ID");
                    }
                    atMost(fact, "text", text, FACT_TEXT_MAX);
                }
                rumor(fact, id);
                fact.choice("visibility", VISIBILITY, "public");
                fact.close();
            }
        }

        /** Validate the optional rumor of one fact. */
        private void rumor(Fields fact, String id) {
            Fields rumor = fact.object("rumor", false);
            if (rumor == null) {
                return;
            }
            if (id == null) {
                throw fact.fail("CONSTRAINT_CONFLICT", "rumor", "Only a fact with an ID can be a rumor");
            }
            if (++rumors > RUMORS_MAX) {
                throw fact.fail("LIMIT", "rumor", "A pack declares at most " + RUMORS_MAX + " rumors");
            }
            rumor.choice("truth", RUMOR_TRUTHS, "unknown");
            if (rumor.refs("from", Set.of("npc"), RUMOR_FROM_MAX).isEmpty()) {
                throw rumor.fail("from", "A rumor starts with 1.." + RUMOR_FROM_MAX + " NPCs");
            }
            if (rumor.has("when")) {
                Expressions.analyze(rumor.document(), rumor.at("when"), rumor.value("when", true), Expressions.Scope.WORLD,
                        Expressions.Type.BOOLEAN, this);
            }
            rumor.close();
        }

        /**
         * Validate what an NPC can be asked about (P22.5-A, ADR 0077): 0..{@value #TOPICS_MAX} topics with unique IDs, each with the
         * question the player asks, an optional condition over the player's quests, visits, belongings, standing and time, and
         * 1..{@value #TOPIC_FACTS_MAX} things it tells. A fact belongs to this NPC, or to the place or NPC of this pack that
         * {@code of} names; it is read from the raw definition, because that one may be compiled later.
         *
         * <p>A topic with {@code rumors: true} names no fact: the answer is what the NPC has heard by then (P22.5-B). A rumor can
         * also be told as known, by somebody who was there, but only when it is true.
         *
         * <p>Instead of a fact an entry may give a name (P22.5-B.2): {@code nameOf} is another public NPC of this pack with a
         * {@code knownAs} label. The NPC's own name needs no topic, because the first talk gives it.
         *
         * <p>A topic with {@code deepens} is the scene that begins a stage of the NPC's bond (P22.7-B, ADR 0084). It may tell nothing, and
         * every stage has exactly one, because a stage nobody can begin would end the bond there.
         *
         * @param stages the stages of the NPC's bond
         */
        private void topics(Fields f, Definition self, List<String> stages) {
            Set<String> ids = new HashSet<>();
            Set<String> begun = new HashSet<>();
            for (Fields topic : f.objects("topics", 0, TOPICS_MAX)) {
                if (!ids.add(topic.id("id", true))) {
                    throw topic.fail("DUPLICATE", "id", "Duplicate topic ID");
                }
                atMost(topic, "ask", topic.text("ask", true), TOPIC_ASK_MAX);
                if (topic.has("when")) {
                    Expressions.analyze(topic.document(), topic.at("when"), topic.value("when", true), Expressions.Scope.WORLD,
                            Expressions.Type.BOOLEAN, this);
                }
                boolean hearsay = topic.bool("rumors", false);
                if (hearsay && topic.has("reveals")) {
                    throw topic.fail("CONSTRAINT_CONFLICT", "reveals", "A topic tells either facts or rumors");
                }
                String stage = topic.id("deepens", false);
                if (stage != null) {
                    if (!stages.contains(stage)) {
                        throw topic.fail("REFERENCE_UNKNOWN", "deepens", "The relationship of this NPC has no stage '" + stage + "'");
                    }
                    if (hearsay) {
                        throw topic.fail("CONSTRAINT_CONFLICT", "deepens", "A scene of the bond passes on no rumors");
                    }
                    if (!begun.add(stage)) {
                        throw topic.fail("DUPLICATE", "deepens", "One topic begins a stage");
                    }
                }
                Set<String> told = new HashSet<>();
                Set<String> facts = new HashSet<>();
                for (Fields reveal : topic.objects("reveals", hearsay || stage != null ? 0 : 1, TOPIC_FACTS_MAX)) {
                    String person = reveal.ref("nameOf", Set.of("npc"), false);
                    if (person != null) {
                        Definition named = byId.get(person);
                        if (named == null) {
                            throw reveal.fail("nameOf", "A topic names people of this pack");
                        }
                        if (reveal.has("of") || reveal.has("fact")) {
                            throw reveal.fail("CONSTRAINT_CONFLICT", "nameOf", "An entry tells either a fact or a name");
                        }
                        if (named.id().equals(self.id()) || named.data().get("knownAs") == null
                                || "secret".equals(named.data().get("knowledge"))) {
                            throw reveal.fail("CONSTRAINT_CONFLICT", "nameOf", "Only the name of another public NPC with a 'knownAs' "
                                    + "label can be learned from this person");
                        }
                        if (!told.add("nameOf:" + named.id())) {
                            throw reveal.fail("DUPLICATE", "nameOf", "A topic gives a name once");
                        }
                        reveal.close();
                        continue;
                    }
                    String fact = knowable(reveal, self);
                    if (!told.add(fact)) {
                        throw reveal.fail("DUPLICATE", "fact", "A topic tells a fact once");
                    }
                    facts.add(fact);
                    reveal.close();
                }
                ways.add(new Way(facts, "person:" + self.id(), topic.has("when") ? topic.value("when", true) : null, true));
                topic.close();
            }
            for (String stage : stages) {
                if (!begun.contains(stage)) {
                    throw f.fail("CONSTRAINT_CONFLICT", "topics", "No topic begins the stage '" + stage + "' of the relationship");
                }
            }
        }

        /**
         * Read which fact of this pack is meant, one that somebody can come to know.
         *
         * @param f object with {@code fact} and {@code of}, the place or NPC that declares it
         * @param self the NPC that is meant without {@code of}, or null when it cannot be left out
         * @return the fact as {@code owner/fact}
         */
        private String knowable(Fields f, Definition self) {
            String of = f.ref("of", FACT_OWNERS, self == null);
            Definition owner = of == null ? self : byId.get(of);
            if (owner == null) {
                throw f.fail("of", "Only facts of this pack's own places and NPCs can be learned");
            }
            String fact = f.id("fact", true);
            Map<?, ?> declared = declaredFact(owner, fact);
            if (declared == null) {
                throw f.fail("REFERENCE_UNKNOWN", "fact", "'" + owner.id() + "' declares no fact '" + fact + "'");
            }
            if (declared.get("rumor") instanceof Map<?, ?> rumor && !"true".equals(rumor.get("truth"))) {
                throw f.fail("CONSTRAINT_CONFLICT", "fact", "Nobody can know '" + fact + "': as a rumor it is not marked true");
            }
            return owner.id() + "/" + fact;
        }

        /**
         * Whether a validated condition can hold for somebody who knows these facts and no others, read from its shape alone. Whatever it
         * asks besides knowledge can hold, and so can every {@code not}.
         */
        private static boolean possible(Object condition, Set<String> known) {
            var node = condition instanceof Map<?, ?> map ? map : Map.of();
            if (node.get("knows") instanceof Map<?, ?> fact) {
                return known.contains(fact.get("of") + "/" + fact.get("fact"));
            }
            if (node.get("all") instanceof List<?> parts) {
                return parts.stream().allMatch(part -> possible(part, known));
            }
            return !(node.get("any") instanceof List<?> choices) || choices.stream().anyMatch(choice -> possible(choice, known));
        }

        /** The facts that {@link #possible} looks for in a validated condition. */
        private static Set<String> asked(Object condition) {
            var node = condition instanceof Map<?, ?> map ? map : Map.of();
            if (node.get("knows") instanceof Map<?, ?> fact) {
                return Set.of(fact.get("of") + "/" + fact.get("fact"));
            }
            var asked = new HashSet<String>();
            for (String group : List.of("all", "any")) {
                if (node.get(group) instanceof List<?> parts) {
                    parts.forEach(part -> asked.addAll(asked(part)));
                }
            }
            return asked;
        }

        /** @return the raw fact with this ID of a definition, compiled or not, or null when it lists none */
        private static Map<?, ?> declaredFact(Definition owner, String fact) {
            return owner.data().get("facts") instanceof List<?> facts ? facts.stream()
                    .map(entry -> entry instanceof Map<?, ?> declared && fact.equals(declared.get("id")) ? declared : null)
                    .filter(Objects::nonNull).findFirst().orElse(null) : null;
        }

        /** Location: links to other locations, initial conditions and knowledge visibility. */
        private void location(Fields f, Definition self) {
            f.text("name", true);
            f.text("description", true);
            f.ids("tags", 32);
            f.choice("knowledge", VISIBILITY, "public");
            Set<String> targets = new HashSet<>();
            for (Fields link : f.objects("links", 0, LIST_MAX)) {
                String to = link.ref("to", LOCATION, true);
                if (to.equals(self.id()) || !targets.add(to)) {
                    throw link.fail("to", "A location cannot link to itself or repeat a link");
                }
                link.bool("accessible", true);
                // Travel time along this link; zero keeps the move instantaneous (docs/10 section 2).
                link.integer("minutes", 0, WorldClock.MAX_MINUTES, 0);
                link.close();
            }
            f.refs("conditions", CONDITION, 16);
            facts(f);
        }

        /** Faction: goals, relationships to other factions and, since P15.2-B, faction clocks. */
        private void faction(Fields f, Definition self) {
            f.text("name", true);
            f.text("description", true);
            f.texts("goals", 20);
            f.choice("knowledge", VISIBILITY, "public");
            Set<String> targets = new HashSet<>();
            for (Fields relation : f.objects("relationships", 0, LIST_MAX)) {
                String other = relation.ref("faction", FACTION, true);
                if (other.equals(self.id()) || !targets.add(other)) {
                    throw relation.fail("faction", "A faction cannot relate to itself or repeat a relationship");
                }
                relation.choice("stance", Set.of("allied", "neutral", "hostile"), null);
                relation.close();
            }
            clocks(f, self);
        }

        /**
         * Validate a faction's optional {@code clocks} (P15.2-B): 0..{@value FactionClockRules#MAX_CLOCKS_PER_FACTION}
         * clocks with unique identifiers, each with 1..{@value FactionClockRules#MAX_SEGMENTS} segments, an optional
         * time tick {@code every: {minutes, from}} and 0..{@value FactionClockRules#MAX_CAUSES} causes. A cause names
         * exactly one quest of this pack (with an optional outcome of that quest) or one clock of a faction of this pack,
         * and adds 1..segments segments. Something must be able to advance every clock, a tick counted from the first
         * advance needs a cause, a clock cannot advance itself, and at most one cause may match any one quest ending or
         * clock completion, so each fact counts once.
         */
        private void clocks(Fields f, Definition self) {
            Set<String> ids = new HashSet<>();
            for (Fields clock : f.objects("clocks", 0, FactionClockRules.MAX_CLOCKS_PER_FACTION)) {
                String id = clock.id("id", true);
                if (!ids.add(id)) {
                    throw clock.fail("DUPLICATE", "id", "Duplicate clock ID");
                }
                int segments = clock.integer("segments", 1, FactionClockRules.MAX_SEGMENTS, null);
                Fields every = clock.object("every", false);
                boolean fromAdvance = false;
                if (every != null) {
                    every.integer("minutes", FactionClockRules.MIN_TICK_MINUTES, FactionClockRules.MAX_TICK_MINUTES, null);
                    fromAdvance = every.choice("from", CLOCK_ORIGINS, FactionClockRules.Origin.START.token())
                            .equals(FactionClockRules.Origin.ADVANCE.token());
                    every.close();
                }
                List<Fields> causes = clock.objects("causes", 0, FactionClockRules.MAX_CAUSES);
                if (every == null && causes.isEmpty()) {
                    throw clock.fail("CONSTRAINT_CONFLICT", "causes", "A clock needs a time tick ('every') or a cause");
                }
                if (fromAdvance && causes.isEmpty()) {
                    throw clock.fail("CONSTRAINT_CONFLICT", "every",
                            "A tick counted from the first advance needs a cause that advances the clock");
                }
                Map<String, Set<String>> endings = new HashMap<>();
                Set<String> sources = new HashSet<>();
                for (Fields cause : causes) {
                    boolean quest = cause.has("quest");
                    if (quest == cause.has("clock")) {
                        throw cause.fail("quest", "A cause names exactly one of 'quest' or 'clock'");
                    }
                    if (quest) {
                        String ref = cause.ref("quest", Set.of("quest"), true);
                        Set<String> outcomes = outcomes(ref);
                        if (outcomes == null) {
                            throw cause.fail("quest", "Clock causes may only name quests defined in this pack");
                        }
                        String outcome = cause.id("outcome", false);
                        if (outcome != null && !outcomes.contains(outcome)) {
                            throw cause.fail("REFERENCE_UNKNOWN", "outcome",
                                    "Quest '" + ref + "' has no outcome '" + outcome + "'");
                        }
                        // "*" stands for any ending; it cannot share a quest with another cause.
                        Set<String> named = endings.computeIfAbsent(ref, key -> new HashSet<>());
                        String spelled = outcome == null ? "*" : outcome;
                        if (named.contains("*") || (outcome == null && !named.isEmpty()) || !named.add(spelled)) {
                            throw cause.fail("DUPLICATE", "quest", "At most one cause may match an ending of a quest");
                        }
                    } else {
                        Fields target = cause.object("clock", true);
                        String faction = target.ref("faction", FACTION, true);
                        String other = target.id("id", true);
                        target.close();
                        Map<String, Integer> known = clocks(faction);
                        if (known == null) {
                            throw cause.fail("clock", "Clock causes may only name clocks of factions defined in this pack");
                        }
                        if (!known.containsKey(other)) {
                            throw cause.fail("REFERENCE_UNKNOWN", "clock",
                                    "Faction '" + faction + "' has no clock '" + other + "'");
                        }
                        if (faction.equals(self.id()) && other.equals(id)) {
                            throw cause.fail("CONSTRAINT_CONFLICT", "clock", "A clock cannot advance itself");
                        }
                        if (!sources.add(faction + "/" + other)) {
                            throw cause.fail("DUPLICATE", "clock", "At most one cause may name the same clock");
                        }
                    }
                    cause.integer("segments", 1, segments, 1);
                    cause.close();
                }
                clock.close();
            }
        }

        /**
         * Warn when no campaign can start from this pack because its own NPCs and those of its direct dependencies are more than
         * one campaign holds. It is not an error: a revision that is already sealed is compiled again whenever one of its
         * campaigns is loaded, and a campaign older than the cast rule must stay playable. Creation refuses such a pack.
         */
        private void cast() {
            long npcs = java.util.stream.Stream.concat(byId.values().stream().map(Definition::kind),
                    external.values().stream().flatMap(exports -> exports.values().stream())).filter("npc"::equals).count();
            if (npcs > CAMPAIGN_NPCS_MAX) {
                warnings.add(new PackWarning("TOO_MANY_NPCS", manifestDocument.location("/files"),
                        "This pack and its direct dependencies declare " + npcs + " NPCs. A campaign starts with at most "
                                + CAMPAIGN_NPCS_MAX + ", so none can be created from this pack"));
            }
        }

        /**
         * NPC: a name, initial location, optional faction, a profile of attributes, skills and abilities, and the
         * P15.1-A world rules: an optional daily {@code schedule} that decides where the NPC is at every
         * in-world time, an optional {@code witness} flag (the NPC remembers where it saw the player) and
         * optional {@code reports} routes through which a witness's sightings reach other NPCs after a delay
         * in in-world minutes. The schedule entry in force at 00:00 must be the NPC's {@code location}, so
         * that location stays where a campaign starts it. With the {@code relationships} module (P15.1-B) an NPC
         * may also declare {@code relationship} rules. Its optional character card is described at {@link #card}.
         *
         * <p>{@code knownAs} is what the player calls the NPC until it learns the name (P22.4-B, ADR 0076). Without it the name is
         * public from the start. {@code topics} is what the player can ask it about, described at {@link #topics}, {@code life}
         * what can become of it, described at {@link #life}, {@code meetings} where it agrees to meet the player, described at
         * {@link #meetings}, and {@code contests} what the player can win it over for, described at {@link #contests}.
         *
         * <p>Every campaign starts with one actor per NPC. Three situations compile with a warning: a name the campaign has to
         * cut, more NPCs starting at one location than a player there can perceive, and a public text of the NPC that gives away
         * the name it still hides.
         */
        private void npc(Fields f, Definition self) {
            if (f.text("name", true).strip().length() > NPC_NAME_MAX) {
                warnings.add(new PackWarning("LONG_NPC_NAME", f.document().location(f.at("name")),
                        "A campaign shows at most " + NPC_NAME_MAX + " characters of an NPC's name and cuts the rest"));
            }
            f.text("role", true);
            f.text("description", false);
            atMost(f, "knownAs", f.text("knownAs", false), NPC_NAME_MAX);
            f.texts("goals", 20);
            String location = f.ref("location", LOCATION, true);
            if (npcsAt.merge(location, 1, Integer::sum) == KnowledgeLedger.MAX_OBSERVED + 1) {
                warnings.add(new PackWarning("CROWDED_LOCATION", f.document().location(f.at("location")),
                        "More than " + KnowledgeLedger.MAX_OBSERVED + " NPCs start at '" + location
                                + "', and a player in a place that crowded perceives nobody"));
            }
            f.ref("faction", FACTION, false);
            f.choice("knowledge", VISIBILITY, "public");
            Fields profile = f.object("profile", false);
            if (profile != null) {
                attributeValues(profile, "attributes");
                skillRanks(profile, "skills");
                profile.refs("abilities", ABILITY, LIST_MAX);
                profile.close();
            }
            schedule(f, location);
            meetings(f);
            Set<String> contests = contests(f, self);
            boolean witness = f.bool("witness", false);
            Set<String> recipients = new HashSet<>();
            for (Fields report : f.objects("reports", 0, NPC_REPORTS_MAX)) {
                String to = report.ref("to", Set.of("npc"), true);
                if (to.equals(self.id()) || !recipients.add(to)) {
                    throw report.fail("CONSTRAINT_CONFLICT", "to", "An NPC reports to another NPC, at most once each");
                }
                report.integer("minutes", 0, WorldClock.MAX_MINUTES, 0);
                report.close();
            }
            if (!recipients.isEmpty() && !witness) {
                // Only a witness records sightings, so a route from anyone else would never carry anything.
                throw f.fail("CONSTRAINT_CONFLICT", "reports", "Only an NPC marked as a witness can report what it saw");
            }
            List<String> stages = relationship(f, contests);
            merchant(f);
            card(f);
            facts(f);
            topics(f, self, stages);
            life(f, self);
            nameGivenAway(f, self);
        }

        /**
         * Validate what can become of an NPC (P22.6-A, ADR 0080): the status it starts with, and 0..{@value #LIFE_CHANGES_MAX}
         * changes with unique IDs. Each has the new status, a condition over what the player did, and one of the NPC's own facts,
         * which says what happened and which nobody can tell before. {@code at} is where a captive is held, or where somebody comes
         * back to; an NPC with a schedule comes back to its routine instead.
         *
         * <p>What happened is true, so its fact cannot be a rumor that is not. Two changes cannot share a fact: hearing it would not
         * say which of them the player knows about.
         */
        private void life(Fields f, Definition self) {
            Fields life = f.object("life", false);
            if (life == null) {
                return;
            }
            LifeStatus starts = LifeStatus.of(life.choice("starts", LIFE_STATUSES, LifeStatus.ACTIVE.token()));
            if (life.ref("at", LOCATION, false) != null && starts != LifeStatus.CAPTIVE) {
                throw life.fail("CONSTRAINT_CONFLICT", "at", "Only an NPC that starts as a captive is held somewhere else");
            }
            List<Fields> changes = life.objects("changes", 0, LIFE_CHANGES_MAX);
            if (changes.isEmpty() && starts == LifeStatus.ACTIVE) {
                throw life.fail("CONSTRAINT_CONFLICT", "changes", "A life that starts as usual needs a change");
            }
            if (!changes.isEmpty() && starts == LifeStatus.DEAD) {
                throw life.fail("CONSTRAINT_CONFLICT", "changes", "Nothing changes for somebody who is dead from the start");
            }
            Set<String> ids = new HashSet<>();
            Set<String> told = new HashSet<>();
            for (Fields change : changes) {
                if (!ids.add(change.id("id", true))) {
                    throw change.fail("DUPLICATE", "id", "Duplicate change ID");
                }
                LifeStatus to = LifeStatus.of(change.choice("to", LIFE_STATUSES, null));
                Expressions.analyze(change.document(), change.at("when"), change.value("when", true), Expressions.Scope.WORLD,
                        Expressions.Type.BOOLEAN, this);
                if (change.ref("at", LOCATION, false) != null) {
                    if (!to.placed()) {
                        throw change.fail("CONSTRAINT_CONFLICT", "at", "Somebody away or dead is in no place");
                    }
                    if (to == LifeStatus.ACTIVE && f.has("schedule")) {
                        throw change.fail("CONSTRAINT_CONFLICT", "at", "This NPC comes back to its schedule");
                    }
                }
                String fact = change.id("fact", true);
                Map<?, ?> declared = declaredFact(self, fact);
                if (declared == null) {
                    throw change.fail("REFERENCE_UNKNOWN", "fact", "'" + self.id() + "' declares no fact '" + fact + "'");
                }
                if (declared.get("rumor") instanceof Map<?, ?> rumor && !"true".equals(rumor.get("truth"))) {
                    throw change.fail("CONSTRAINT_CONFLICT", "fact", "What happened is true, and as a rumor '" + fact
                            + "' is not marked true");
                }
                if (!told.add(fact)) {
                    throw change.fail("DUPLICATE", "fact", "Each change has its own fact");
                }
                ways.add(new Way(Set.of(self.id() + "/" + fact), null, change.value("when", true), true));
                change.close();
            }
            life.close();
        }

        /**
         * Warn when a public text of an NPC with a {@code knownAs} label contains its name, or a part of it written with a capital
         * that the label does not have. The voice counts whole, sample lines included, because the narrator reads it before the
         * name is learned, and so do the questions of its topics and the texts of its contests, which are listed before it. Other texts of
         * the pack can name the NPC too; only the author knows whom they mean.
         */
        private void nameGivenAway(Fields f, Definition self) {
            if (!(self.data().get("knownAs") instanceof String label)) {
                return;
            }
            List<String> shown = words(label);
            List<String> name = words((String) self.data().get("name"));
            var hidden = name.stream().filter(part -> part.length() > 2 && Character.isUpperCase(part.codePointAt(0))
                    && !shown.contains(part)).toList();
            boolean labelled = !name.isEmpty() && Collections.indexOfSubList(shown, name) >= 0;
            // Of a contest everything counts: what no player reads there is in lower case, which a name is not.
            for (String key : List.of("knownAs", "role", "description", "voice", "topics", "contests")) {
                // A topic also holds its condition and the IDs of its facts, which no player reads.
                Object shownText = key.equals("topics") && self.data().get(key) instanceof List<?> topics
                        ? topics.stream().map(topic -> ((Map<?, ?>) topic).get("ask")).toList() : self.data().get(key);
                if (key.equals("knownAs") ? labelled : words(String.valueOf(shownText)).stream().anyMatch(hidden::contains)) {
                    warnings.add(new PackWarning("NAME_GIVEN_AWAY", f.document().location(f.at(key)),
                            "This public text contains the name that 'knownAs' keeps from the player"));
                }
            }
        }

        /** @return the words of a text without punctuation */
        private static List<String> words(String text) {
            return java.util.Arrays.stream(text.split("[^\\p{L}\\p{M}\\p{N}]+")).filter(word -> !word.isEmpty()).toList();
        }

        /**
         * Validate the optional character card of an NPC (P22.4, ADR 0075), which keeps one person the same through a campaign:
         * <ul>
         *   <li>{@code voice}: how it speaks, with an optional comma-separated list of words it never uses, the Italian form of
         *       address and up to {@value #VOICE_LINES_MAX} sample lines. It is public, as anybody hears it;</li>
         *   <li>{@code persona}: traits, values, fears and what it never becomes, and {@code boundaries}: what it refuses. Both are
         *       private to the character, like its goals, and are not in the text catalog that public readers use;</li>
         *   <li>{@code adult}: false unless the author says otherwise. No other field makes a character an adult.</li>
         * </ul>
         */
        private void card(Fields f) {
            Fields voice = f.object("voice", false);
            if (voice != null) {
                atMost(voice, "manner", voice.text("manner", true), CARD_TEXT_MAX);
                String avoid = voice.text("avoid", false);
                atMost(voice, "avoid", avoid, AVOID_TEXT_MAX);
                if (avoid != null) {
                    String[] words = avoid.split(",", -1);
                    if (words.length > AVOID_MAX || java.util.Arrays.stream(words).anyMatch(String::isBlank)) {
                        throw voice.fail("avoid", "Expected 1.." + AVOID_MAX + " words or phrases separated by commas");
                    }
                }
                voice.choice("address", ADDRESSES, "");
                Set<String> ids = new HashSet<>();
                for (Fields line : voice.objects("lines", 0, VOICE_LINES_MAX)) {
                    if (!ids.add(line.id("id", true))) {
                        throw line.fail("DUPLICATE", "id", "Duplicate sample line ID");
                    }
                    atMost(line, "text", line.text("text", true), VOICE_LINE_MAX);
                    line.close();
                }
                voice.close();
            }
            Fields persona = f.object("persona", false);
            if (persona != null) {
                int entries = 0;
                for (String part : List.of("traits", "values", "fears", "never")) {
                    List<String> texts = persona.texts(part, PERSONA_MAX);
                    texts.forEach(text -> atMost(persona, part, text, CARD_TEXT_MAX));
                    entries += texts.size();
                }
                if (entries == 0) {
                    throw f.fail("persona", "A persona states at least one trait, value, fear or limit");
                }
                persona.close();
            }
            f.texts("boundaries", BOUNDARIES_MAX).forEach(text -> atMost(f, "boundaries", text, CARD_TEXT_MAX));
            f.bool("adult", false);
        }

        /** Reject a text longer than its own limit; absent text passes. */
        private static void atMost(Fields f, String key, String text, int max) {
            if (text != null && text.length() > max) {
                throw f.fail(key, "Expected at most " + max + " characters");
            }
        }

        /**
         * Validate an NPC's optional {@code merchant} block (P17.1-D.1): the item it takes as money, the money it starts with,
         * its two price percentages and its stock. Prices stay whole numbers and it never pays more than it asks. Every item
         * named must be priced, and one stock line opens at most {@link MerchantRules#MAX_LINE_STACKS} stacks.
         *
         * <p>The data of a dependency is not visible here, so the value and stack limit of its items stay unchecked.
         */
        private void merchant(Fields f) {
            Fields shop = f.object("merchant", false);
            if (shop == null) {
                return;
            }
            if (++merchants > MerchantRules.MAX_MERCHANTS) {
                throw f.fail("LIMIT", "merchant", "A pack declares at most " + MerchantRules.MAX_MERCHANTS + " merchants");
            }
            String currency = shop.ref("currency", ITEM, true);
            int coins = tradedStack(shop, "currency", currency);
            if (coins != 0 && coins < MerchantRules.MIN_CURRENCY_STACK) {
                throw shop.fail("CONSTRAINT_CONFLICT", "currency", "An item used as money must have a maxStack of at least "
                        + MerchantRules.MIN_CURRENCY_STACK);
            }
            int purse = shop.integer("purse", 0, VALUE_MAX, 0);
            if (coins != 0 && purse > (long) coins * MerchantRules.MAX_PAYMENT_STACKS) {
                throw shop.fail("RANGE", "purse", "A purse holds at most " + MerchantRules.MAX_PAYMENT_STACKS
                        + " stacks of its currency");
            }
            int sell = shop.integer("sellPercent", 1, MerchantRules.MAX_PERCENT, MerchantRules.DEFAULT_SELL_PERCENT);
            int buy = shop.integer("buyPercent", 0, MerchantRules.MAX_PERCENT, MerchantRules.DEFAULT_BUY_PERCENT);
            if (buy > sell) {
                // Otherwise buying an item and selling it back would print money.
                throw shop.fail("CONSTRAINT_CONFLICT", "buyPercent", "A merchant pays " + buy + " percent but asks only " + sell);
            }
            Set<String> listed = new HashSet<>();
            for (Fields line : shop.objects("stock", 1, MerchantRules.MAX_STOCK)) {
                String item = line.ref("item", ITEM, true);
                if (item.equals(currency)) {
                    throw line.fail("CONSTRAINT_CONFLICT", "item", "A merchant does not sell its own currency");
                }
                if (!listed.add(item)) {
                    throw line.fail("DUPLICATE", "item", "Item '" + item + "' is already in this merchant's stock");
                }
                int stack = tradedStack(line, "item", item);
                int quantity = line.integer("quantity", 1, MerchantRules.MAX_UNITS, null);
                if (stack != 0 && quantity > (long) stack * MerchantRules.MAX_LINE_STACKS) {
                    throw line.fail("RANGE", "quantity", "A stock line holds at most " + MerchantRules.MAX_LINE_STACKS
                            + " stacks of the item's maxStack " + stack);
                }
                line.close();
            }
            shop.close();
            if (buy > 0 && purse == 0) {
                warnings.add(new PackWarning("MERCHANT_WITHOUT_PURSE", shop.document().location(shop.at("purse")),
                        "This merchant buys items but starts without money, so it can pay only with what it earns first"));
            }
        }

        /**
         * Require a value on an item that is traded or used as money.
         *
         * @return the item's maxStack, or 0 for an item of a dependency, whose data is not visible here
         */
        private int tradedStack(Fields f, String key, String reference) {
            var definition = byId.get(reference);
            if (definition == null) {
                return 0;
            }
            if (!(definition.data().get("value") instanceof Number)) {
                throw f.fail("CONSTRAINT_CONFLICT", key, "Item '" + reference + "' has no value, so it cannot be traded");
            }
            return definition.data().get("maxStack") instanceof Number stack ? stack.intValue() : 1;
        }

        /**
         * Validate an NPC's optional {@code relationship} rules (P15.1-B): 1..{@value RelationshipRules#MAX_DIMENSIONS}
         * bounded dimensions, 1..{@value RelationshipRules#MAX_CAUSES} causes that each name a known trigger, its target and a
         * dimension once with a non-zero bounded delta and an optional limit, and an optional companion threshold above the dimension's
         * initial value. The field exists only for a pack that enables the {@code relationships} module; any other
         * pack gets a located MODULE_DISABLED error instead of rules that silently do nothing. {@code stages} and {@code tastes}
         * (P22.7-B) are described at {@link #stages} and {@link #tastes}, and {@code romance} (P22.7-D) at {@link #romance}.
         *
         * @param contests identifiers of what the NPC can be won over for, which a cause may name
         * @return the stages of the bond in their order, possibly none
         */
        private List<String> relationship(Fields f, Set<String> contests) {
            if (!f.has("relationship")) {
                return List.of();
            }
            if (!moduleEnabled(RELATIONSHIPS_MODULE)) {
                throw f.fail("MODULE_DISABLED", "relationship",
                        "Relationship rules need the pack to enable the '" + RELATIONSHIPS_MODULE + "' module");
            }
            Fields bond = f.object("relationship", true);
            int limit = RelationshipRules.VALUE_LIMIT;
            Map<String, int[]> dimensions = new HashMap<>();
            for (Fields dimension : bond.objects("dimensions", 1, RelationshipRules.MAX_DIMENSIONS)) {
                String id = dimension.id("id", true);
                int min = dimension.integer("min", -limit, limit, null);
                int max = dimension.integer("max", -limit, limit, null);
                int initial = dimension.integer("initial", -limit, limit, 0);
                if (min >= max || initial < min || initial > max) {
                    throw dimension.fail("CONSTRAINT_CONFLICT", "initial",
                            "A dimension needs min below max and an initial value between them");
                }
                if (dimensions.put(id, new int[] {min, max, initial}) != null) {
                    throw dimension.fail("DUPLICATE", "id", "Duplicate relationship dimension");
                }
                dimension.close();
            }
            Map<String, Set<String>> named = new HashMap<>();
            for (Fields cause : bond.objects("causes", 1, RelationshipRules.MAX_CAUSES)) {
                String on = cause.choice("on", RELATIONSHIP_TRIGGERS, null);
                String dimension = cause.id("dimension", true);
                if (!dimensions.containsKey(dimension)) {
                    throw cause.fail("REFERENCE_UNKNOWN", "dimension", "Unknown relationship dimension");
                }
                int delta = cause.integer("delta", -RelationshipRules.DELTA_LIMIT, RelationshipRules.DELTA_LIMIT, null);
                if (delta == 0) {
                    throw cause.fail("delta", "A cause must change the value: expected a non-zero delta");
                }
                if (cause.has("limit")) {
                    cause.integer("limit", 1, RelationshipRules.CAUSE_LIMIT, null);
                }
                Target target = target(cause, RelationshipRules.Trigger.of(on), contests);
                // "*" stands for any ending; it cannot share a quest or a fight with another cause of the dimension.
                Set<String> endings = named.computeIfAbsent(on + "|" + dimension + "|" + target.about(), key -> new HashSet<>());
                if (endings.contains("*") || target.how().equals("*") && !endings.isEmpty() || !endings.add(target.how())) {
                    throw cause.fail("DUPLICATE", "on", "One cause per trigger, target and dimension");
                }
                cause.close();
            }
            Fields companion = bond.object("companion", false);
            if (companion != null) {
                String dimension = companion.id("dimension", true);
                int[] range = dimensions.get(dimension);
                if (range == null) {
                    throw companion.fail("REFERENCE_UNKNOWN", "dimension", "Unknown relationship dimension");
                }
                int atLeast = companion.integer("atLeast", -limit, limit, null);
                // Above the initial value, so every companion joins through a recorded, caused change.
                if (atLeast <= range[2] || atLeast > range[1]) {
                    throw companion.fail("CONSTRAINT_CONFLICT", "atLeast",
                            "A companion threshold lies above the initial value and at most the maximum");
                }
                companion.close();
            }
            List<String> stages = stages(bond, dimensions);
            tastes(bond);
            romance(f, bond, dimensions, stages);
            bond.close();
            return stages;
        }

        /**
         * How an NPC answers a romance (P22.7-D, ADR 0091). The block needs the {@code romance} module and an NPC declared {@code adult:
         * true}; age is never guessed from anything else. {@code never: true} stands alone and means not interested. Otherwise the steps
         * come in order from {@code interested} without a gap, and the first one that is missing is how far the NPC goes. Each asks for
         * at least as much as the one before, the first one for more than the initial value, optionally for a stage of the bond and, from
         * the second, for days since the step before. {@code endsBelow}, the initial value by default, is where the NPC steps back.
         */
        private void romance(Fields npc, Fields bond, Map<String, int[]> dimensions, List<String> stages) {
            Fields romance = bond.object("romance", false);
            if (romance == null) {
                return;
            }
            if (!moduleEnabled(ROMANCE_MODULE)) {
                throw bond.fail("MODULE_DISABLED", "romance", "A romance needs the pack to enable the '" + ROMANCE_MODULE + "' module");
            }
            if (!npc.bool("adult", false)) {
                throw bond.fail("CONSTRAINT_CONFLICT", "romance", "Only an NPC declared 'adult: true' can have romance rules");
            }
            if (romance.has("never")) {
                if (!romance.bool("never", false)) {
                    throw romance.fail("never", "Expected true; leave the field out for an NPC who can be interested");
                }
                romance.close();
                return;
            }
            String dimension = romance.id("dimension", true);
            int[] range = dimensions.get(dimension);
            if (range == null) {
                throw romance.fail("REFERENCE_UNKNOWN", "dimension", "Unknown relationship dimension");
            }
            romance.bool("exclusive", true);
            int first = 0;
            int before = range[2] + 1;
            var order = RomanceRules.Step.values();
            var steps = romance.objects("steps", 1, order.length);
            for (int index = 0; index < steps.size(); index++) {
                Fields step = steps.get(index);
                if (!order[index].token().equals(step.choice("step", ROMANCE_STEPS, null))) {
                    throw step.fail("CONSTRAINT_CONFLICT", "step", "Steps come in order without a gap; expected '" + order[index].token()
                            + "'");
                }
                int atLeast = step.integer("atLeast", -RelationshipRules.VALUE_LIMIT, RelationshipRules.VALUE_LIMIT, null);
                if (atLeast < before || atLeast > range[1]) {
                    throw step.fail("CONSTRAINT_CONFLICT", "atLeast",
                            "The first step lies above the initial value; no step asks for less than the one before or for more than "
                                    + "the maximum");
                }
                before = atLeast;
                if (index == 0) {
                    first = atLeast;
                }
                if (step.has("afterDays")) {
                    if (index == 0) {
                        throw step.fail("CONSTRAINT_CONFLICT", "afterDays", "The first step follows no other");
                    }
                    step.integer("afterDays", 0, RelationshipRules.MAX_STAGE_DAYS, null);
                }
                if (step.has("stage") && !stages.contains(step.id("stage", true))) {
                    throw step.fail("REFERENCE_UNKNOWN", "stage", "Unknown stage of the bond");
                }
                step.close();
            }
            int endsBelow = romance.integer("endsBelow", -RelationshipRules.VALUE_LIMIT, RelationshipRules.VALUE_LIMIT, range[2]);
            if (endsBelow < range[0] || endsBelow > first) {
                throw romance.fail("CONSTRAINT_CONFLICT", "endsBelow", "A romance ends from the minimum up to what its first step asks");
            }
            romance.close();
        }

        /**
         * What a bond can become (P22.7-B, ADR 0084): 1..{@value RelationshipRules#MAX_STAGES} stages over one dimension, in order, each
         * with a name, the value it asks for, which rises from above the initial value to at most the maximum, and optionally the days
         * since the stage before. The first stage waits for nothing, so it names no days.
         *
         * @return the identifiers of the stages, possibly none
         */
        private List<String> stages(Fields bond, Map<String, int[]> dimensions) {
            Fields stages = bond.object("stages", false);
            if (stages == null) {
                return List.of();
            }
            String dimension = stages.id("dimension", true);
            int[] range = dimensions.get(dimension);
            if (range == null) {
                throw stages.fail("REFERENCE_UNKNOWN", "dimension", "Unknown relationship dimension");
            }
            List<String> ids = new ArrayList<>();
            int before = range[2];
            for (Fields step : stages.objects("steps", 1, RelationshipRules.MAX_STAGES)) {
                String id = step.id("id", true);
                if (ids.contains(id)) {
                    throw step.fail("DUPLICATE", "id", "Duplicate stage ID");
                }
                atMost(step, "name", step.text("name", true), STAGE_NAME_MAX);
                int atLeast = step.integer("atLeast", -RelationshipRules.VALUE_LIMIT, RelationshipRules.VALUE_LIMIT, null);
                if (atLeast <= before || atLeast > range[1]) {
                    throw step.fail("CONSTRAINT_CONFLICT", "atLeast",
                            "Each stage asks for more than the one before, from above the initial value to at most the maximum");
                }
                before = atLeast;
                if (step.has("afterDays")) {
                    if (ids.isEmpty()) {
                        throw step.fail("CONSTRAINT_CONFLICT", "afterDays", "The first stage follows no other");
                    }
                    step.integer("afterDays", 0, RelationshipRules.MAX_STAGE_DAYS, null);
                }
                step.close();
                ids.add(id);
            }
            stages.close();
            return ids;
        }

        /**
         * How an NPC takes gifts (P22.7-B): up to {@value #TASTE_MAX} entries for each taste, each naming an item or an item tag. An item or
         * a tag has one taste.
         */
        private void tastes(Fields bond) {
            Fields tastes = bond.object("tastes", false);
            if (tastes == null) {
                return;
            }
            Set<String> named = new HashSet<>();
            for (var taste : RelationshipRules.Taste.values()) {
                for (Fields entry : tastes.objects(taste.token(), 0, TASTE_MAX)) {
                    if (entry.has("item") == entry.has("tag")) {
                        throw entry.fail("item", "A taste names exactly one of 'item' or 'tag'");
                    }
                    String what = entry.has("item") ? "item " + entry.ref("item", ITEM, true) : "tag " + entry.id("tag", true);
                    if (!named.add(what)) {
                        throw entry.fail("DUPLICATE", entry.has("item") ? "item" : "tag", "An item or a tag has one taste");
                    }
                    entry.close();
                }
            }
            tastes.close();
        }

        /**
         * Read what a relationship cause is about (P22.7-A): a quest of this pack with an optional outcome, a fight of this pack with an
         * optional verdict, a moment of this pack with an optional choice (P22.11), a contest of this very NPC with an optional result
         * (P22.12-B), or a deed, which quests and fights of any pack of the closure may show. A gift may name the taste it counts for
         * (P22.7-B). Anything else done to the NPC names nothing more, and the closing check of the cause then refuses these fields.
         */
        private Target target(Fields cause, RelationshipRules.Trigger on, Set<String> contests) {
            switch (on) {
                case QUEST_ENDED -> {
                    String quest = cause.ref("quest", Set.of("quest"), true);
                    Set<String> outcomes = outcomes(quest);
                    if (outcomes == null) {
                        throw cause.fail("quest", "Relationship causes may only name quests defined in this pack");
                    }
                    String outcome = cause.id("outcome", false);
                    if (outcome != null && !outcomes.contains(outcome)) {
                        throw cause.fail("REFERENCE_UNKNOWN", "outcome", "Quest '" + quest + "' has no outcome '" + outcome + "'");
                    }
                    return new Target(quest, outcome == null ? "*" : outcome);
                }
                case ENCOUNTER_ENDED -> {
                    String encounter = cause.ref("encounter", Set.of("encounter"), true);
                    if (!byId.containsKey(encounter)) {
                        throw cause.fail("encounter", "Relationship causes may only name encounters defined in this pack");
                    }
                    String verdict = cause.has("verdict") ? cause.matching("verdict", EARNING_WORD, true, "Expected a verdict of a fight")
                            : "*";
                    if (!verdict.equals("*") && !VERDICTS.contains(verdict)) {
                        throw cause.fail("verdict", "Unsupported value; expected one of " + new TreeSet<>(VERDICTS));
                    }
                    return new Target(encounter, verdict);
                }
                case MOMENT_CHOSEN -> {
                    String moment = cause.ref("moment", Set.of("anchor"), true);
                    Set<String> choices = choices(moment);
                    if (choices == null) {
                        throw cause.fail("moment", "Relationship causes may only name moments defined in this pack");
                    }
                    if (choices.isEmpty()) {
                        throw cause.fail("CONSTRAINT_CONFLICT", "moment", "Moment '" + moment + "' asks for no choice");
                    }
                    String choice = cause.id("choice", false);
                    if (choice != null && !choices.contains(choice)) {
                        throw cause.fail("REFERENCE_UNKNOWN", "choice", "Moment '" + moment + "' has no choice '" + choice
                                + "'; it can end with " + new TreeSet<>(choices));
                    }
                    return new Target(moment, choice == null ? "*" : choice);
                }
                case CONTEST_ENDED -> {
                    String contest = cause.id("contest", true);
                    if (!contests.contains(contest)) {
                        throw cause.fail("REFERENCE_UNKNOWN", "contest", "This NPC declares no contest '" + contest + "'");
                    }
                    return new Target(contest, cause.has("result") ? cause.choice("result", Expressions.CONTEST_RESULTS, null) : "*");
                }
                case DEED -> {
                    String deed = cause.id("deed", true);
                    deedUses.add(new DeedUse(cause, deed));
                    return new Target(deed, "");
                }
                case GIFT -> {
                    return new Target("", cause.has("taste") ? cause.choice("taste", GIFT_TASTES, null) : "*");
                }
                default -> {
                    return new Target("", "");
                }
            }
        }

        /** Warn about a deed that nothing of this pack shows: it is a slip of the pen, unless another pack shows it. */
        private void deedsShown() {
            for (DeedUse use : deedUses) {
                if (!deeds.contains(use.deed())) {
                    warnings.add(new PackWarning("DEED_NOT_SHOWN", use.at().document().location(use.at().at("deed")),
                            "No quest or encounter of this pack shows the deed '" + use.deed()
                                    + "', so only another pack used together with it can cause this"));
                }
            }
        }

        /** True when this pack's own manifest enables the module; a dependency's modules do not count. */
        @SuppressWarnings("unchecked")
        private boolean moduleEnabled(String module) {
            var modules = (List<Map<String, Object>>) pack.manifest().values().getOrDefault("modules", List.of());
            return modules.stream().anyMatch(entry -> module.equals(entry.get("id")));
        }

        /**
         * Validate an NPC's optional daily schedule: 1..{@value #NPC_SCHEDULE_MAX} entries with a start time
         * {@code HH:MM} in strictly increasing order and a location. An entry holds from its start until the
         * next one, and the last one wraps past midnight to the first, so every in-world time has exactly one.
         */
        private void schedule(Fields f, String location) {
            if (!f.has("schedule")) {
                return;
            }
            List<Fields> entries = f.objects("schedule", 1, NPC_SCHEDULE_MAX);
            int previous = -1;
            String atMidnight = null;
            String last = null;
            for (Fields entry : entries) {
                int minute = CampaignCalendar.minute(entry.matching("from", DAY_TIME, true, DAY_TIME_TEXT));
                if (minute <= previous) {
                    throw entry.fail("CONSTRAINT_CONFLICT", "from", "Schedule entries start in strictly increasing order");
                }
                previous = minute;
                last = entry.ref("location", LOCATION, true);
                if (minute == 0) {
                    atMidnight = last;
                }
                entry.close();
            }
            if (!(atMidnight == null ? last : atMidnight).equals(location)) {
                throw f.fail("CONSTRAINT_CONFLICT", "schedule",
                        "The schedule entry in force at 00:00 must place the NPC at its location");
            }
        }

        /**
         * Where and when an NPC agrees to meet the player (P22.10-D, ADR 0096): 1..{@value #NPC_MEETINGS_MAX} places, each once, with the
         * parts of the day, the days of the week and a condition. Only an NPC with a schedule can be moved to a meeting, because the
         * schedule is what it comes back to. A proposal names the place, so it cannot be a secret one.
         */
        private void meetings(Fields f) {
            if (!f.has("meetings")) {
                return;
            }
            if (!f.has("schedule")) {
                throw f.fail("CONSTRAINT_CONFLICT", "meetings", "Only an NPC with a schedule can keep a meeting and come back from it");
            }
            var places = new HashSet<String>();
            for (Fields meeting : f.objects("meetings", 1, NPC_MEETINGS_MAX)) {
                String place = meeting.ref("place", LOCATION, true);
                if (!places.add(place)) {
                    throw meeting.fail("DUPLICATE", "place", "An NPC names a place for meetings once");
                }
                // A place of another pack is checked when the rules are compiled, which then leaves a secret one out.
                Definition named = byId.get(place);
                if (named != null && "secret".equals(named.data().get("knowledge"))) {
                    throw meeting.fail("CONSTRAINT_CONFLICT", "place", "The player would be told of a secret location");
                }
                named(meeting, "partsOfDay", partsOfDay(), WorldCalendar.MAX_PARTS);
                named(meeting, "weekdays", weekdays(), WorldCalendar.MAX_WEEKDAYS);
                when(meeting);
                meeting.close();
            }
        }

        /**
         * What the player can win an NPC over for (P22.12-B, ADR 0100): 1..{@value #NPC_CONTESTS_MAX} contests. Each says what is at stake,
         * how the NPC faces the player, which ways there are to try, what each is rolled with and why it may offend, what the NPC wants,
         * and what is told and what happens when it is won or lost. One way is always possible and never offends, so that nobody is stuck
         * or can only lose. A want is something of a fact about this NPC, and it can be given once the player knows that fact.
         *
         * @return the identifiers of the contests, possibly none
         */
        private Set<String> contests(Fields f, Definition self) {
            var ids = new HashSet<String>();
            if (!f.has("contests")) {
                return ids;
            }
            for (Fields contest : f.objects("contests", 1, NPC_CONTESTS_MAX)) {
                if (!ids.add(contest.id("id", true))) {
                    throw contest.fail("DUPLICATE", "id", "Contest ID already defined for this NPC");
                }
                atMost(contest, "name", contest.text("name", true), CONTEST_NAME_MAX);
                atMost(contest, "opening", contest.text("opening", true), CONTEST_OPENING_MAX);
                when(contest);
                var steps = new HashSet<String>();
                boolean open = false;
                for (Fields approach : contest.objects("approaches", 1, CONTEST_APPROACHES_MAX)) {
                    contestStep(approach, steps);
                    rolled(approach);
                    when(approach);
                    Fields offends = approach.object("offends", false);
                    if (offends != null) {
                        atMost(offends, "why", offends.text("why", true), ATTEMPT_WHY_MAX);
                        when(offends);
                        offends.close();
                    }
                    open |= offends == null && !approach.has("when");
                    approach.close();
                }
                if (!open) {
                    throw contest.fail("CONSTRAINT_CONFLICT", "approaches", "At least one approach is always possible and never offends: "
                            + "it has neither 'when' nor 'offends'");
                }
                var wanted = new HashSet<String>();
                for (Fields want : contest.objects("wants", 0, CONTEST_WANTS_MAX)) {
                    contestStep(want, steps);
                    String fact = want.id("fact", true);
                    Map<?, ?> declared = declaredFact(self, fact);
                    if (declared == null) {
                        throw want.fail("REFERENCE_UNKNOWN", "fact", "'" + self.id() + "' declares no fact '" + fact + "'");
                    }
                    if (declared.get("rumor") instanceof Map<?, ?> rumor && !"true".equals(rumor.get("truth"))) {
                        throw want.fail("CONSTRAINT_CONFLICT", "fact", "Nobody can know '" + fact + "': as a rumor it is not marked true");
                    }
                    if (!wanted.add(fact)) {
                        throw want.fail("DUPLICATE", "fact", "Each want has its own fact");
                    }
                    asksFor(self.id(), fact, want.document().location(want.at("fact")));
                    want.close();
                }
                atMost(contest, "success", contest.text("success", true), CONTEST_OUTCOME_MAX);
                atMost(contest, "failure", contest.text("failure", true), CONTEST_OUTCOME_MAX);
                program(contest, "effects");
                program(contest, "setback");
                contest.integer("againAfterDays", 1, CONTEST_AGAIN_MAX, 1);
                contest.close();
            }
            return ids;
        }

        /** The identity and the words of an approach or a want, which a command names alike. */
        private static void contestStep(Fields step, Set<String> known) {
            if (!known.add(step.id("id", true))) {
                throw step.fail("DUPLICATE", "id", "The approaches and wants of a contest share their IDs");
            }
            atMost(step, "text", step.text("text", true), CONTEST_STEP_MAX);
        }

        /**
         * Item: type, stack and equipment policy, validated rarity tier, appearance identity and plain
         * integer properties. An item is equippable exactly when it names a {@code slot}, which must be
         * one the pack's equipment rule defines (docs/09 section 10); {@code hands} says how many of the
         * actor's hands it occupies while equipped and {@code tags} are matched against the slot's
         * accepted tags. Rarity is a tier reference only: it never reads the appearance.
         */
        private void item(Fields f) {
            f.text("name", true);
            f.text("description", true);
            f.choice("itemType", ITEM_TYPES, null);
            int maxStack = f.integer("maxStack", 1, 9999, 1);
            String slot = f.id("slot", false);
            int hands = f.integer("hands", 0, MAX_HANDS, 0);
            List<String> tags = f.ids("tags", 16);
            if (slot == null && hands > 0) {
                throw f.fail("hands", "An item that occupies hands must name the equipment slot it is carried in");
            }
            if (slot != null && maxStack != 1) {
                // An equipment assignment names one item instance, so a stack cannot be worn.
                throw f.fail("maxStack", "An equippable item must not stack");
            }
            if (slot != null) {
                EquipmentSlot definition = equipmentSlots.get(slot);
                if (definition == null) {
                    throw f.fail("REFERENCE_UNKNOWN", "slot", "Unknown equipment slot '" + slot
                            + "'; defined slots: " + new TreeSet<>(equipmentSlots.keySet()));
                }
                if (hands > handCapacity) {
                    throw f.fail("RANGE", "hands", "Item needs " + hands + " hands; the pack's actors have " + handCapacity);
                }
                if (!definition.accepts().isEmpty() && tags.stream().noneMatch(definition.accepts()::contains)) {
                    throw f.fail("CONSTRAINT_CONFLICT", "tags", "Slot '" + slot + "' accepts only items tagged "
                            + new TreeSet<>(definition.accepts()));
                }
            }
            String rarity = f.id("rarity", false);
            if (rarity == null && !rarityTiers.isEmpty()) {
                throw f.fail("rarity", "This pack defines rarity tiers, so every item needs one");
            }
            if (rarity != null && !rarityTiers.contains(rarity)) {
                throw f.fail("REFERENCE_UNKNOWN", "rarity", "Unknown rarity tier '" + rarity + "'");
            }
            // Properties are plain integers: formulas and effects must use the bounded expression
            // layer (P04.3), so prose or text cannot smuggle a mechanical bonus in here.
            f.intMap("properties", -VALUE_MAX, VALUE_MAX, 32);
            // Trade valuation (P10.2): explicit units, never derived from rarity, artwork or prose. An item
            // without a value cannot be priced, so the trade rule refuses it instead of guessing.
            f.integer("value", 1, VALUE_MAX, 0);
            Fields use = f.object("use", false);
            if (use != null) {
                useContract(use);
            }
            Fields combat = f.object("combat", false);
            if (combat != null) {
                itemCombat(combat, slot);
            }
            Fields appearance = f.object("appearance", true);
            String appearanceId = appearance.id("id", true);
            appearance.text("summary", true);
            appearance.close();
            if (!appearances.add(appearanceId)) {
                throw appearance.fail("DUPLICATE", "id", "Appearance identity already used by another item");
            }
            f.text("provenance", false);
        }

        /**
         * Item use contract (P10.2): whether one unit is consumed, who may be targeted and the effect
         * program that runs when the item is used. The grammar, bounds and node budget are exactly those
         * of an ability's effects, so a potion and an ability share one validated effect language.
         */
        private void useContract(Fields use) {
            use.bool("consumes", true);
            Fields target = use.object("target", false);
            if (target != null) {
                target.choice("policy", TARGET_POLICIES, null);
                target.integer("maxTargets", 1, 8, 1);
                target.close();
            }
            effectNodes = 0;
            effects(use, "effects", 1, null, 1, null);
            use.close();
        }

        /** Skill: optional governing attribute and a bounded maximum rank. */
        private void skill(Fields f) {
            f.text("name", true);
            f.text("description", true);
            String attribute = f.id("attribute", false);
            if (attribute != null && !attributes.containsKey(attribute)) {
                throw f.fail("REFERENCE_UNKNOWN", "attribute", "Unknown attribute '" + attribute + "'");
            }
            f.integer("maxRank", 1, 10, 2);
        }

        /**
         * Condition: identity, stacking policy, duration, bounded attribute modifiers and an optional
         * per-round tick effect list. Conditions applied by ticks become condition-graph edges, so a
         * condition can never (transitively) re-apply itself every round.
         */
        private void condition(Fields f, Definition self) {
            f.text("name", true);
            f.text("description", true);
            String stacking = f.choice("stacking", Set.of("none", "refresh", "stack"), "refresh");
            f.integer("durationRounds", 1, 10_000, 1);
            // Only a stacking condition can hold several stacks; the cap keeps modifier totals bounded.
            int maxStacks = f.integer("maxStacks", 1, MAX_CONDITION_STACKS, stacking.equals("stack") ? 3 : 1);
            if (!stacking.equals("stack") && maxStacks != 1) {
                throw f.fail("maxStacks", "Only a stacking condition may allow more than one stack");
            }
            Set<String> modified = new HashSet<>();
            for (Fields modifier : f.objects("modifiers", 0, 8)) {
                String attribute = modifier.id("attribute", true);
                if (!attributes.containsKey(attribute)) {
                    throw modifier.fail("REFERENCE_UNKNOWN", "attribute", "Unknown attribute '" + attribute + "'");
                }
                if (!modified.add(attribute)) {
                    throw modifier.fail("DUPLICATE", "attribute", "Attribute already modified by this condition");
                }
                // Attribute ranges are at most 0..100, so a larger modifier could only saturate.
                modifier.integer("amount", -100, 100, null);
                modifier.close();
            }
            conditionGraph.node(self.id());
            effectNodes = 0;
            effects(f, "tick", 0, null, 1, self.id());
            Fields combat = f.object("combat", false);
            if (combat != null) {
                conditionCombat(combat);
            }
        }

        /**
         * Ability: prerequisites (ability prerequisites become cycle-checked graph edges), costs,
         * target policy and a bounded effect tree of at most {@link #EFFECT_NODES} nodes.
         */
        private void ability(Fields f, Definition self) {
            abilityGraph.node(self.id());
            f.text("name", true);
            f.text("description", true);
            f.ids("tags", 32);
            Fields prerequisites = f.object("prerequisites", false);
            if (prerequisites != null) {
                Set<String> seenSkills = new HashSet<>();
                for (Fields need : prerequisites.objects("skills", 0, 16)) {
                    String skill = need.ref("skill", SKILL, true);
                    if (!seenSkills.add(skill)) {
                        throw need.fail("skill", "Duplicate skill prerequisite");
                    }
                    int rank = need.integer("rank", 1, 10, null);
                    Object max = byId.get(skill) == null ? null : byId.get(skill).data().get("maxRank");
                    if (max != null && rank > ((Number) max).intValue()) {
                        throw need.fail("rank", "Rank exceeds the skill's maxRank");
                    }
                    need.close();
                }
                List<String> required = prerequisites.refs("abilities", ABILITY, 16);
                for (int index = 0; index < required.size(); index++) {
                    if (required.get(index).equals(self.id())) {
                        throw prerequisites.fail("abilities", "An ability cannot require itself");
                    }
                    abilityGraph.edge(self.id(), required.get(index), prerequisites.document()
                            .location(PackDocument.child(prerequisites.at("abilities"), String.valueOf(index))));
                }
                prerequisites.close();
            }
            costs(f, 0);
            Fields target = f.object("target", true);
            target.choice("policy", TARGET_POLICIES, null);
            // Eight targets per normal action (docs/09 section 7).
            target.integer("maxTargets", 1, 8, 1);
            target.close();
            effectNodes = 0;
            effects(f, "effects", 1, null, 1, null);
            Fields combat = f.object("combat", false);
            if (combat != null) {
                abilityCombat(combat);
            }
        }

        /** Validate what a use costs the acting character, each resource once, and return whether it costs anything. */
        private boolean costs(Fields f, int least) {
            Set<String> costed = new HashSet<>();
            for (Fields cost : f.objects("costs", 0, 8)) {
                String resource = cost.id("resource", true);
                if (!resources.containsKey(resource)) {
                    throw cost.fail("REFERENCE_UNKNOWN", "resource", "Unknown resource '" + resource
                            + "'; defined resources: " + new TreeSet<>(resources.keySet()));
                }
                if (!costed.add(resource)) {
                    throw cost.fail("resource", "Duplicate cost for one resource");
                }
                cost.integer("amount", least, VALUE_MAX, null);
                cost.close();
            }
            return !costed.isEmpty();
        }

        /**
         * Validate an effect list.
         *
         * @param f object holding the list
         * @param key list field name
         * @param min minimum entries (the global node budget bounds the maximum)
         * @param parentTiming timing of the enclosing conditional, or null at the top level
         * @param depth conditional nesting level, 1 at the top level
         * @param owner condition whose ticks hold this list (for cycle edges), or null for abilities
         */
        private void effects(Fields f, String key, int min, String parentTiming, int depth, String owner) {
            for (Fields effect : f.objects(key, min, EFFECT_NODES)) {
                effect(effect, parentTiming, depth, owner);
            }
        }

        /**
         * Validate one effect node: its type, timing, expression-valued amount and the references the
         * type requires. A {@code conditional} node branches on an actor boolean expression; nested
         * nodes inherit and must agree with its timing, so a node cannot resolve before its own guard.
         *
         * @throws PackException LIMIT when the node budget or conditional depth is exceeded
         */
        private void effect(Fields e, String parentTiming, int depth, String owner) {
            if (++effectNodes > EFFECT_NODES) {
                throw e.fail("LIMIT", null, "More than " + EFFECT_NODES + " effect nodes in one list");
            }
            String type = e.choice("type", effectTypes, null);
            String timing = e.choice("timing", Set.of("pre", "post"), parentTiming == null ? "post" : parentTiming);
            if (parentTiming != null && !timing.equals(parentTiming)) {
                throw e.fail("timing", "A nested effect must use its conditional's timing '" + parentTiming + "'");
            }
            if (type.equals("conditional")) {
                if (depth > EFFECT_DEPTH) {
                    throw e.fail("LIMIT", null, "Conditional effects nest deeper than " + EFFECT_DEPTH + " levels");
                }
                Expressions.analyze(e.document(), e.at("when"), e.value("when", true), Expressions.Scope.ACTOR,
                        Expressions.Type.BOOLEAN, this);
                effects(e, "then", 1, timing, depth + 1, owner);
                effects(e, "else", 0, timing, depth + 1, owner);
                e.close();
                return;
            }
            e.choice("target", Set.of("self", "target", "targets"), "target");
            if (type.equals("heal") && effectTypes == ACTIVITY_EFFECTS && combatProfile == null) {
                throw e.fail("CONSTRAINT_CONFLICT", "type",
                        "Healing restores the Health that this pack's combat rule names, and it has none");
            }
            boolean amount = type.equals("damage") || type.equals("heal") || type.equals("modifyResource");
            if (amount) {
                // Amounts are expressions; their proven bounds must stay inside the value bound,
                // and only resource modification may be negative.
                var result = Expressions.analyze(e.document(), e.at("amount"), e.value("amount", true),
                        Expressions.Scope.ACTOR, Expressions.Type.NUMBER, this);
                long low = type.equals("modifyResource") ? -VALUE_MAX : 0;
                if (result.min() < low || result.max() > VALUE_MAX) {
                    throw e.fail("RANGE", "amount", "Amount may range " + result.min() + ".." + result.max()
                            + "; allowed " + low + ".." + VALUE_MAX);
                }
            }
            if (type.equals("applyCondition") || type.equals("removeCondition")) {
                String condition = e.ref("condition", CONDITION, true);
                if (owner != null && type.equals("applyCondition")) {
                    conditionGraph.edge(owner, condition, e.document().location(e.at("condition")));
                }
            }
            if (type.equals("modifyResource")) {
                String resource = e.id("resource", true);
                if (!resources.containsKey(resource)) {
                    throw e.fail("REFERENCE_UNKNOWN", "resource", "Unknown resource '" + resource + "'");
                }
            }
            if (type.equals("createItem")) {
                e.ref("item", ITEM, true);
                // Units created per recipient; the resolver splits them into stacks (docs/10 section 3).
                createdUnits += e.integer("quantity", 1, MAX_CREATED_QUANTITY, 1);
            }
            if (type.equals("move")) {
                e.ref("destination", LOCATION, true);
            }
            // Fields not consumed for this type (e.g. amount on move) are rejected as unknown.
            e.close();
        }

        /** Check attribute values against the rule-defined range; returns the sum above each minimum. */
        private int attributeValues(Fields f, String key) {
            int spent = 0;
            for (var entry : f.intMap(key, 0, 100, 16).entrySet()) {
                int[] range = attributes.get(entry.getKey());
                if (range == null) {
                    throw new PackException("REFERENCE_UNKNOWN", f.document().location(f.keyPointer(key, entry.getKey())),
                            "Unknown attribute '" + entry.getKey() + "'");
                }
                if (entry.getValue() < range[0] || entry.getValue() > range[1]) {
                    throw new PackException("RANGE", f.document().location(f.keyPointer(key, entry.getKey())),
                            "Value outside attribute range " + range[0] + ".." + range[1]);
                }
                spent += entry.getValue() - range[0];
            }
            return spent;
        }

        /** Check skill ranks against each skill's maxRank; returns the total ranks. */
        private int skillRanks(Fields f, String key) {
            int total = 0;
            for (var entry : f.intRefs(key, 0, 10, LIST_MAX, SKILL).entrySet()) {
                String pointer = f.keyPointer(key, entry.getKey());
                // Import sees only dependency export kinds. Campaign loading checks the actual
                // pinned cap; until then use the same global bound as other external skill refs.
                int max = skillMax(entry.getKey());
                if (entry.getValue() > max) {
                    throw new PackException("RANGE", f.document().location(pointer), "Rank exceeds the skill's maxRank " + max);
                }
                total += entry.getValue();
            }
            return total;
        }

        /** Creation profile: budgets, allowed skills, archetype presets and starting loadout. */
        private void creation(Fields f) {
            f.text("name", true);
            f.text("description", false);
            int attributeBudget = f.integer("attributeBudget", 0, 1000, null);
            int skillBudget = f.integer("skillBudget", 0, 1000, null);
            List<String> allowedAttributes = f.ids("attributes", 16);
            for (String attribute : allowedAttributes) {
                if (!attributes.containsKey(attribute)) {
                    throw f.fail("REFERENCE_UNKNOWN", "attributes", "Unknown attribute '" + attribute + "'");
                }
            }
            if (allowedAttributes.isEmpty()) {
                throw f.fail("attributes", "A creation profile needs at least one attribute");
            }
            List<String> allowedSkills = f.refs("skills", SKILL, LIST_MAX);
            f.texts("backgrounds", 32);
            f.texts("roles", 32);
            Set<String> archetypeIds = new HashSet<>();
            for (Fields archetype : f.objects("archetypes", 0, 32)) {
                if (!archetypeIds.add(archetype.id("id", true))) {
                    throw archetype.fail("DUPLICATE", "id", "Duplicate archetype ID");
                }
                archetype.text("name", true);
                // Archetypes are data presets that must fit the same budgets the player faces.
                for (String key : archetype.intMap("attributes", 0, 100, 16).keySet()) {
                    if (!allowedAttributes.contains(key)) {
                        throw new PackException("REFERENCE_UNKNOWN", archetype.document().location(archetype.keyPointer("attributes", key)),
                                "Attribute is not allowed by this creation profile");
                    }
                }
                if (attributeValues(archetype, "attributes") > attributeBudget) {
                    throw archetype.fail("RANGE", "attributes", "Archetype exceeds the attribute budget");
                }
                for (String key : archetype.intRefs("skills", 0, 10, LIST_MAX, SKILL).keySet()) {
                    if (!allowedSkills.contains(key)) {
                        throw new PackException("REFERENCE_UNKNOWN", archetype.document().location(archetype.keyPointer("skills", key)),
                                "Skill is not allowed by this creation profile");
                    }
                }
                if (skillRanks(archetype, "skills") > skillBudget) {
                    throw archetype.fail("RANGE", "skills", "Archetype exceeds the skill budget");
                }
                archetype.close();
            }
            var worn = new StartingLoadout();
            for (Fields loadout : f.objects("startingItems", 0, LIST_MAX)) {
                String item = loadout.ref("item", ITEM, true);
                int quantity = loadout.integer("quantity", 1, 9999, 1);
                var definition = byId.get(item);
                // External items carry no local stack policy here; only local definitions are comparable.
                if (definition != null && definition.data().get("maxStack") instanceof Number stack
                        && quantity > stack.intValue()) {
                    throw loadout.fail("RANGE", "quantity", "Quantity exceeds the item's maxStack " + stack);
                }
                if (loadout.bool("equipped", false)) {
                    startingEquipment(loadout, item, worn);
                }
                loadout.close();
            }
            f.refs("startingAbilities", ABILITY, LIST_MAX);
        }

        /**
         * Quest: identity, issuer, discovery state, world-scope availability, objectives and outcomes.
         * Every condition is a bounded WORLD boolean expression. References to other quests' status or
         * objectives become quest-graph edges, so no quest can (transitively) wait on itself;
         * references to the quest's own objectives are the normal way outcomes resolve and are kept
         * out of the graph. In a pack with a progression profile an outcome may settle experience
         * of its own ({@code xp}) and name the {@code challenge} it shares with a fight (P13.6-A);
         * a failure never earns a challenge.
         */
        private void quest(Fields f, Definition self) {
            questGraph.node(self.id());
            f.text("name", true);
            f.text("summary", true);
            f.choice("visibility", VISIBILITY, "public");
            f.choice("initialStatus", Set.of("undiscovered", "available"), "undiscovered");
            f.ref("issuer", Set.of("npc"), false);
            f.ref("faction", FACTION, false);
            f.ids("tags", 32);
            if (f.has("availableWhen")) {
                questCondition(f, "availableWhen", self);
            }
            Set<String> objectiveIds = new HashSet<>();
            for (Fields objective : f.objects("objectives", 1, 32)) {
                if (!objectiveIds.add(objective.id("id", true))) {
                    throw objective.fail("DUPLICATE", "id", "Duplicate objective ID");
                }
                objective.text("description", true);
                boolean optional = objective.bool("optional", false);
                Fields discovery = objective.object("discovery", false);
                if (discovery == null) {
                    questCondition(objective, "when", self);
                } else {
                    discovery(objective, discovery, !optional);
                }
                objective.close();
            }
            Set<String> outcomeIds = new HashSet<>();
            boolean success = false;
            for (Fields outcome : f.objects("outcomes", 1, 8)) {
                if (!outcomeIds.add(outcome.id("id", true))) {
                    throw outcome.fail("DUPLICATE", "id", "Duplicate outcome ID");
                }
                String kind = outcome.choice("kind", Set.of("success", "failure", "alternative"), null);
                success |= kind.equals("success");
                outcome.text("description", false);
                // What this ending says about the player, for those who see it (P22.7-A).
                deeds.addAll(outcome.ids("deeds", MAX_DEEDS));
                questCondition(outcome, "when", self);
                Fields settlement = outcome.object("settlement", false);
                if (settlement != null) {
                    int units = 0;
                    for (Fields reward : settlement.objects("rewards", 0, 8)) {
                        reward.ref("item", ITEM, true);
                        units += reward.integer("quantity", 1, 9999, 1);
                        reward.close();
                        // One outcome settles in a single commit, which bounds the units it can create (P10.3).
                        if (units > MAX_QUEST_REWARD_UNITS) {
                            throw settlement.fail("LIMIT", "rewards", "An outcome rewards at most "
                                    + MAX_QUEST_REWARD_UNITS + " units in total");
                        }
                    }
                    // Standing changes toward factions while this outcome is the quest's ending (P15.2-A).
                    Set<String> factions = new HashSet<>();
                    for (Fields change : settlement.objects("reputation", 0, MAX_REPUTATION_CHANGES)) {
                        if (!factions.add(change.ref("faction", FACTION, true))) {
                            throw change.fail("DUPLICATE", "faction", "An outcome changes each faction at most once");
                        }
                        if (change.integer("delta", -MAX_REPUTATION_DELTA, MAX_REPUTATION_DELTA, null) == 0) {
                            throw change.fail("delta", "A reputation change must not be zero");
                        }
                        change.close();
                    }
                    settlement.texts("consequences", 8);
                    if (settlement.has("xp")) {
                        requireProgression(settlement);
                        settlement.choice("xp", MAGNITUDES, null);
                    }
                    if (settlement.has("challenge")) {
                        requireProgression(settlement);
                        if (kind.equals("failure")) {
                            throw settlement.fail("CONSTRAINT_CONFLICT", "challenge", "A failed quest does not earn a challenge");
                        }
                        // The encounter that declares it may be in a later file, so the reference is resolved at the end.
                        challengeUses.add(new ChallengeUse(settlement, settlement.matching("challenge", KEY_ID, true, KEY_ID_TEXT)));
                    }
                    settlement.close();
                }
                outcome.close();
            }
            // A quest the player can never succeed at is an authoring error, not a design choice.
            if (!success) {
                throw f.fail("outcomes", "A quest needs at least one success outcome");
            }
        }

        /**
         * An objective that is met by finding something out (P22.12-C, ADR 0101): its description is the question, and a fact of this pack
         * is the answer. {@link #discoverable} checks the ways to it once every definition was read.
         */
        private void discovery(Fields objective, Fields discovery, boolean required) {
            if (objective.has("when")) {
                throw objective.fail("CONSTRAINT_CONFLICT", "when", "A discovery is met by learning its fact; it has no other condition");
            }
            if (discoveries.size() == DISCOVERIES_MAX) {
                throw objective.fail("LIMIT", "discovery", "A pack asks for at most " + DISCOVERIES_MAX + " discoveries");
            }
            discoveries.add(new FactUse(objective.document().location(objective.at("discovery")), knowable(discovery, null), required));
            discovery.close();
        }

        /**
         * Check that what has to be found out can be found out (P22.12-C, ADR 0101). A discovery that a quest needs has at least
         * {@value #DISCOVERY_WAYS} ways: a different person who tells it or a different activity that finds it for each. An optional one
         * has at least one. One of them stays open whatever the dice say, and so does everything that has to be known before it. A way that
         * can only be taken by who already knows the answer is none. Conditions on anything but knowledge are not looked at, so this is a
         * floor and no proof.
         *
         * <p>A condition or a want of a contest that reads a fact nothing teaches is only a warning.
         */
        private void discoverable() {
            var readers = new HashMap<String, List<Way>>();
            ways.forEach(way -> asked(way.when()).forEach(fact -> readers.computeIfAbsent(fact, key -> new ArrayList<>()).add(way)));
            for (FactUse use : discoveries) {
                var known = learnable(readers, use.fact(), false);
                var open = ways.stream().filter(way -> way.by() != null && way.facts().contains(use.fact())
                        && possible(way.when(), known)).toList();
                var by = new TreeSet<String>();
                open.forEach(way -> by.add(way.by()));
                int wanted = use.required() ? DISCOVERY_WAYS : 1;
                if (by.size() < wanted) {
                    throw new PackException("CONSTRAINT_CONFLICT", use.at(), (use.required() ? "A discovery the quest needs has at least "
                            + wanted + " ways" : "An optional discovery has at least one way") + " to it, each another person or activity; "
                            + "'" + use.fact() + "' has " + by);
                }
                var sure = learnable(readers, use.fact(), true);
                if (open.stream().noneMatch(way -> way.lasting() && possible(way.when(), sure))) {
                    throw new PackException("CONSTRAINT_CONFLICT", use.at(), "Every way to '" + use.fact()
                            + "' can be lost by the dice: one of them, and whatever has to be found out before it, needs no check or no "
                            + "limit for the whole campaign");
                }
            }
            var known = learnable(readers, null, false);
            for (FactUse use : factUses) {
                // One warning for each fact is enough to find every place that reads it.
                if (known.add(use.fact())) {
                    warnings.add(new PackWarning("FACT_NOT_TAUGHT", use.at(), "Nobody tells '" + use.fact()
                            + "' as known and no activity finds it, so this can never be so"));
                }
            }
        }

        /**
         * The facts that can come to be known by somebody who never learns one of them. What is taught together with that one is left out
         * too, unless there is another way to it.
         *
         * @param readers the ways whose condition looks for a fact, by that fact
         * @param but the fact that is never learned, or null for none
         * @param lasting whether only ways count that no dice can take away
         */
        private Set<String> learnable(Map<String, List<Way>> readers, String but, boolean lasting) {
            var known = new HashSet<String>();
            // Every way is looked at once, and again whenever a fact its condition looks for was learned.
            var left = new ArrayDeque<>(ways);
            while (!left.isEmpty()) {
                Way way = left.poll();
                if (but != null && way.facts().contains(but) || lasting && !way.lasting() || !possible(way.when(), known)) {
                    continue;
                }
                way.facts().stream().filter(known::add).forEach(fact -> left.addAll(readers.getOrDefault(fact, List.of())));
            }
            return known;
        }

        /** Analyze one quest condition and record its references to other quests as graph edges. */
        private void questCondition(Fields f, String key, Definition self) {
            var result = Expressions.analyze(f.document(), f.at(key), f.value(key, true), Expressions.Scope.WORLD,
                    Expressions.Type.BOOLEAN, this);
            for (var requirement : result.requirements()) {
                if (!requirement.quest().equals(self.id())) {
                    questGraph.edge(self.id(), requirement.quest(), f.document().location(requirement.pointer()));
                }
            }
        }

        /**
         * Compile the generation policy file (docs/09 sections 8 and 11) into a {@link GenerationPolicy}.
         *
         * <p>Categories are opt-in: an absent category stays disabled. Every listed template, required
         * entity and fixed entity must be an authored local definition, and every fixed field must be an
         * authored field, so constraints cannot silently point at nothing. An excluded tag that a
         * bounded category allows, or that a required entity carries, is a CONSTRAINT_CONFLICT: the
         * author's constraints must be satisfiable before any generator runs.
         *
         * @throws PackException SCHEMA, RANGE, REFERENCE_UNKNOWN, DUPLICATE or CONSTRAINT_CONFLICT
         */
        private GenerationPolicy generationPolicy() {
            String path = (String) pack.manifest().values().get("generationPolicy");
            PackDocument document = pack.documents().get(path);
            if (document == null) {
                throw new PackException("SCHEMA", manifestDocument.location("/generationPolicy"),
                        "The generation policy must be a structured JSON or YAML file");
            }
            Fields root = new Fields(document, "", document.value(), this);
            Map<String, GenerationPolicy.Category> categories = new HashMap<>();
            Fields listed = root.object("categories", false);
            if (listed != null) {
                // Sorted so the first reported problem does not depend on hash order.
                for (String name : new TreeSet<>(GenerationPolicy.CATEGORIES)) {
                    Fields category = listed.object(name, false);
                    if (category != null) {
                        categories.put(name, category(category, name));
                    }
                }
                listed.close();
            }
            Set<String> required = new HashSet<>();
            Map<String, Set<String>> fixed = new HashMap<>();
            Set<String> excluded = Set.of();
            Fields constraints = root.object("constraints", false);
            if (constraints != null) {
                List<String> requiredRefs = constraints.refs("required", ALL_KINDS, LIST_MAX);
                for (int index = 0; index < requiredRefs.size(); index++) {
                    local(constraints, PackDocument.child(constraints.at("required"), String.valueOf(index)),
                            requiredRefs.get(index));
                }
                required.addAll(requiredRefs);
                for (Fields entry : constraints.objects("fixed", 0, LIST_MAX)) {
                    String entity = entry.ref("entity", ALL_KINDS, true);
                    local(entry, entry.at("entity"), entity);
                    List<String> fields = entry.texts("fields", 32);
                    if (fields.isEmpty()) {
                        throw entry.fail("fields", "List at least one fixed field");
                    }
                    for (String field : fields) {
                        // Fixing protects an authored value; a name that is not authored is a typo.
                        if (!byId.get(entity).data().containsKey(field)) {
                            throw entry.fail("REFERENCE_UNKNOWN", "fields", "'" + entity + "' has no authored field '" + field + "'");
                        }
                    }
                    if (fixed.putIfAbsent(entity, Set.copyOf(fields)) != null) {
                        throw entry.fail("DUPLICATE", "entity", "Fixed fields of '" + entity + "' are already listed");
                    }
                    entry.close();
                }
                excluded = Set.copyOf(constraints.ids("excludedTags", LIST_MAX));
                constraints.close();
            }
            root.close();
            conflicts(document, categories, required, excluded);
            return new GenerationPolicy(categories, required, fixed, excluded);
        }

        /** Compile one category policy; only bounded categories carry budgets, tags, templates and ranges. */
        private GenerationPolicy.Category category(Fields f, String name) {
            String mode = f.choice("mode", Set.of("disabled", "catalogOnly", "bounded"), null);
            if (!mode.equals("bounded")) {
                f.close();
                return mode.equals("disabled") ? GenerationPolicy.Category.DISABLED
                        : new GenerationPolicy.Category(GenerationPolicy.Mode.CATALOG_ONLY, 0, 0, Set.of(), Set.of(), Map.of());
            }
            int perScene = f.integer("maxNewPerScene", 1, 8, null);
            int perCampaign = f.integer("maxNewPerCampaign", 1, 1000, null);
            if (perCampaign < perScene) {
                throw f.fail("RANGE", "maxNewPerCampaign", "Campaign budget must not be below the scene budget");
            }
            List<String> tags = f.ids("tags", 32);
            List<String> templates = f.refs("templates", Set.of(CATEGORY_KINDS.get(name)), LIST_MAX);
            Map<String, GenerationPolicy.Range> ranges = new HashMap<>();
            Object raw = f.value("ranges", false);
            if (raw != null) {
                if (!(raw instanceof Map<?, ?> map) || map.size() > 16) {
                    throw f.fail("ranges", "Expected object with at most 16 entries");
                }
                for (Object key : map.keySet()) {
                    String property = (String) key;
                    String pointer = f.keyPointer("ranges", property);
                    if (!Fields.ID.matcher(property).matches()) {
                        throw new PackException("SCHEMA", f.document().location(pointer), "Expected a lowercase stable identifier key");
                    }
                    Fields range = new Fields(f.document(), pointer, map.get(key), this);
                    int min = range.integer("min", -VALUE_MAX, VALUE_MAX, null);
                    int max = range.integer("max", -VALUE_MAX, VALUE_MAX, null);
                    if (max < min) {
                        throw range.fail("RANGE", "max", "Range maximum is below its minimum");
                    }
                    range.close();
                    ranges.put(property, new GenerationPolicy.Range(min, max));
                }
            }
            f.close();
            return new GenerationPolicy.Category(GenerationPolicy.Mode.BOUNDED, perScene, perCampaign,
                    Set.copyOf(tags), Set.copyOf(templates), ranges);
        }

        /** Constraints govern this pack's own content; dependency content is constrained by its own pack. */
        private void local(Fields f, String pointer, String ref) {
            if (ref.indexOf('#') >= 0) {
                throw new PackException("SCHEMA", f.document().location(pointer),
                        "Constraints may only name definitions of this pack");
            }
        }

        /** Reject excluded tags that a bounded category allows or a required entity carries. */
        private void conflicts(PackDocument document, Map<String, GenerationPolicy.Category> categories,
                Set<String> required, Set<String> excluded) {
            for (String name : new TreeSet<>(categories.keySet())) {
                for (String tag : new TreeSet<>(categories.get(name).tags())) {
                    if (excluded.contains(tag)) {
                        throw new PackException("CONSTRAINT_CONFLICT",
                                document.location("/categories/" + name + "/tags"),
                                "Tag '" + tag + "' is allowed for " + name + " but excluded by constraints");
                    }
                }
            }
            for (String entity : new TreeSet<>(required)) {
                if (byId.get(entity).data().get("tags") instanceof List<?> tags) {
                    for (Object tag : tags) {
                        if (excluded.contains(tag)) {
                            throw new PackException("CONSTRAINT_CONFLICT", document.location("/constraints/required"),
                                    "Required '" + entity + "' carries excluded tag '" + tag + "'");
                        }
                    }
                }
            }
        }

        /**
         * Warn about local locations that no authored link chain reaches from the entrypoint. This is a
         * heuristic, not a guarantee: move effects, unlocks and generated links are not modeled, so
         * locked links still count as paths and a warning never blocks compilation.
         */
        @SuppressWarnings("unchecked")
        private void reachability() {
            var entrypoint = (Map<String, Object>) pack.manifest().values().get("entrypoint");
            String start = (String) entrypoint.get("location");
            if (start.indexOf('#') >= 0) {
                return;
            }
            Set<String> reached = new HashSet<>(Set.of(start));
            Deque<String> queue = new ArrayDeque<>(List.of(start));
            while (!queue.isEmpty()) {
                if (byId.get(queue.poll()).data().get("links") instanceof List<?> links) {
                    for (Object link : links) {
                        // External targets are skipped: their links live in another pack.
                        if (((Map<String, Object>) link).get("to") instanceof String to && byId.containsKey(to)
                                && reached.add(to)) {
                            queue.add(to);
                        }
                    }
                }
            }
            for (Definition definition : byId.values()) {
                if (definition.kind().equals("location") && !reached.contains(definition.id())) {
                    warnings.add(new PackWarning("UNREACHABLE_LOCATION",
                            pack.documents().get(definition.file()).location(definition.pointer()),
                            "Location '" + definition.id() + "' is not linked from the entrypoint '" + start
                                    + "' (heuristic: move effects and unlocks are not modeled)"));
                }
            }
        }
    }
}
