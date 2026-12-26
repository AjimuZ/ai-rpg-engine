package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.characters.CharacterRuleCatalog;
import org.rpgengine.combat.CombatRules;
import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;
import org.rpgengine.content.MerchantTerms;
import org.rpgengine.creative.CreativeProfile;
import org.rpgengine.inventory.MerchantRules;
import org.rpgengine.progression.ProgressionRules;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.SocialFacts;
import org.rpgengine.rules.RestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.FactionClockRules;
import org.rpgengine.world.NpcRules;
import org.rpgengine.world.NpcSchedule;
import org.rpgengine.world.RelationshipRules;

/**
 * Compact immutable projection of the pinned rule facts that command validation and local
 * resolution consult: location links with their travel minutes and tags, location disclosure, rest policies,
 * combat profiles and encounter templates (P11.1), actor-definition disclosure and
 * declaring packs, NPC schedules, witness flags and report routes (P15.1-A), NPC relationship rules (P15.1-B),
 * faction clocks (P15.2-B), and ability contracts
 * including their compiled effect programs. It is
 * derived only from a sealed, recompiled {@link CampaignPackSnapshot}. The only authored prose it retains is the questions
 * and answers of conversation topics ({@link TopicRules}), the rumors ({@link Rumors}), what becomes of people
 * ({@link Lives}), the names and descriptions of activities ({@link Activities}), the names of the public places where somebody meets
 * the player ({@link Meetings}) and the texts of contests ({@link Contests}), defeats ({@link Defeats}) and moments ({@link Moments}),
 * which are bounded and which a resolver or the list of actions reads one at a time; no other secret text, display name or
 * localization is held, so caching it costs little memory and cannot leak content. Effect programs hold only types, targets,
 * resource keys and bounded expressions ({@link EffectProgram}). Every identity is canonical: root definitions keep their local
 * ID and dependency definitions use {@code pack#id}, exactly as campaign creation stores
 * actor locations, skills and learned abilities. Pinned content never changes for a
 * campaign, so a catalog stays valid for the whole life of its content revision.
 *
 * <p>Resource keys are the one unqualified vocabulary: campaign creation stores the
 * resource IDs declared by the creation profile's own pack, and an ability's costs name
 * resources of the ability's declaring pack. {@link #resourceVocabularies} and
 * {@link Ability#pack()} record those packs so the rule gate never charges a cost against
 * a same-named resource that belongs to an independent pack's vocabulary.
 *
 * @param revisionId sealed root content revision this catalog was compiled from
 * @param locations location rules keyed by canonical location ID
 * @param actorDefinitions disclosure of actor-origin definitions keyed by canonical ID
 * @param resourceVocabularies declaring pack ID of each creation profile, keyed by canonical profile ID
 * @param actorPacks declaring pack ID of every NPC and creation-profile origin, keyed by canonical ID;
 *        an actor's resource keys belong to this pack's vocabulary (P07.4 effect targets)
 * @param abilities ability contracts keyed by canonical ability ID
 * @param items trade valuation and use contract of every item definition, keyed by canonical item ID (P10.2)
 * @param characters the character rule projection of the same closure: stack bounds, equipment facts
 *        and the equipment vocabularies the equip and unequip commands check against (P10.1)
 * @param quests the prose-free quest rules of the closure: discovery and objective predicates, outcomes and
 *        item rewards (P10.3)
 * @param rests rest policies keyed by canonical ID: duration, location tag, interruption chance, restored
 *        resources and removed conditions (P10.4)
 * @param combat resolved combat profile of each pack and the encounter templates of the closure (P11.1)
 * @param npcs world rules of every NPC definition that declares any (schedule, witness, reports), keyed by
 *        canonical ID with canonical location and recipient IDs (P15.1-A); NPCs without rules are absent
 * @param relationships relationship rules of every NPC definition that declares them, keyed by canonical ID
 *        (P15.1-B); only a pack that enables the {@code relationships} module can declare them, so the map is empty
 *        for every closure that does not
 * @param clocks faction clocks of every faction definition that declares them, with canonical faction and quest IDs
 *        (P15.2-B); {@link FactionClockRules#NONE} when no faction of the closure declares one
 * @param creative the creative-abilities profile of each pack that declares one, keyed by pack ID, with canonical effect and
 *        prerequisite IDs (P15.4-B); only a pack that enables the {@code creativeAbilities} module can declare one, so the
 *        map is empty for every closure that does not
 * @param progression growth profiles, reward sources of encounters and quest endings, and the lots hostile participants
 *        carry (P13.6-A); {@link ProgressionRules#NONE} when the closure declares none of them
 * @param topics what every NPC definition that declares topics can be asked about, keyed by canonical ID (P22.5-A)
 * @param rumors facts that somebody may only have heard, with who has them first (P22.5-B)
 * @param lives what can become of every NPC definition that says so, keyed by canonical ID (P22.6-A)
 * @param merchants the prices of every NPC definition that trades, keyed by canonical ID (P17.1-D.3); a merchant whose items the
 *        closure cannot price is absent and trades nothing, although no campaign can be created with one
 * @param calendar what the closure calls the moments of the clock and what it writes on a date (P22.10)
 * @param activities what the player can spend time on, keyed by canonical ID (P22.10-C)
 * @param meetings where and when every NPC definition that says so meets the player, keyed by canonical ID (P22.10-D)
 * @param moments the scenes that begin by themselves, keyed by canonical ID (P22.11)
 * @param contests what every NPC definition that says so can be won over for, in the author's order, keyed by canonical ID (P22.12-B)
 * @param defeats how the story goes on after a lost fight, in the author's order, for every encounter that says so, keyed by canonical ID
 *        (P22.12-D)
 */
record CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
        Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
        Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
        Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
        Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
        ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
        Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants, WorldCalendar calendar,
        Map<String, Activities.Activity> activities, Map<String, List<Meetings.Place>> meetings,
        Map<String, Moments.Moment> moments, Map<String, List<Contests.Contest>> contests,
        Map<String, List<Defeats.Way>> defeats) {
    /** Catalog in which no encounter says what a loss brings, the shape used before P22.12-D. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants, WorldCalendar calendar,
            Map<String, Activities.Activity> activities, Map<String, List<Meetings.Place>> meetings,
            Map<String, Moments.Moment> moments, Map<String, List<Contests.Contest>> contests) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, merchants,
                calendar, activities, meetings, moments, contests, Map.of());
    }

    /** Catalog without contests, the shape used before P22.12-B. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants, WorldCalendar calendar,
            Map<String, Activities.Activity> activities, Map<String, List<Meetings.Place>> meetings,
            Map<String, Moments.Moment> moments) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, merchants,
                calendar, activities, meetings, moments, Map.of());
    }

    /** Catalog without moments, the shape used before P22.11. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants, WorldCalendar calendar,
            Map<String, Activities.Activity> activities, Map<String, List<Meetings.Place>> meetings) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, merchants,
                calendar, activities, meetings, Map.of());
    }

    /** Catalog without activities and meetings, the shape used before P22.10-C. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants, WorldCalendar calendar) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, merchants,
                calendar, Map.of(), Map.of());
    }

    /** Catalog without a calendar, the shape used before P22.10-B. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives, Map<String, MerchantRules> merchants) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, merchants,
                WorldCalendar.STANDARD);
    }

    /** Catalog in which nobody trades, the shape used before P17.1-D.3. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors,
            Map<String, Lives.Rules> lives) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, lives, Map.of());
    }

    /** Catalog in which nobody's life changes, the shape used before P22.6. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression, Map<String, TopicRules> topics, List<Rumors.Rumor> rumors) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, topics, rumors, Map.of());
    }

    /** Catalog without conversation topics or rumors, the shape used before P22.5. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative,
            ProgressionRules progression) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, progression, Map.of(), List.of());
    }

    /** Catalog without progression rules, the shape used before P13.6-A. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks, Map<String, CreativeProfile> creative) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, creative, ProgressionRules.NONE);
    }

    /** Catalog without creative profiles, the shape used before P15.4-B. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships, FactionClockRules clocks) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, clocks, Map.of());
    }

    /** Freeze every index; null parts are construction bugs and fail immediately. */
    CommandRuleCatalog {
        Objects.requireNonNull(revisionId, "revisionId");
        Objects.requireNonNull(quests, "quests");
        Objects.requireNonNull(combat, "combat");
        rests = Map.copyOf(rests);
        items = Map.copyOf(items);
        Objects.requireNonNull(characters, "characters");
        locations = Map.copyOf(locations);
        actorDefinitions = Map.copyOf(actorDefinitions);
        resourceVocabularies = Map.copyOf(resourceVocabularies);
        actorPacks = Map.copyOf(actorPacks);
        abilities = Map.copyOf(abilities);
        npcs = Map.copyOf(npcs);
        relationships = Map.copyOf(relationships);
        Objects.requireNonNull(clocks, "clocks");
        creative = Map.copyOf(creative);
        Objects.requireNonNull(progression, "progression");
        topics = Map.copyOf(topics);
        rumors = List.copyOf(rumors);
        lives = Map.copyOf(lives);
        merchants = Map.copyOf(merchants);
        Objects.requireNonNull(calendar, "calendar");
        activities = Map.copyOf(activities);
        meetings = Map.copyOf(meetings);
        moments = Map.copyOf(moments);
        contests = Map.copyOf(contests);
        defeats = Map.copyOf(defeats);
    }

    /**
     * Whether anything in this content depends on what the player did: a quest, a moment, or a condition of a topic, a rumor, an
     * activity, a meeting, a contest, a way on after a defeat or a change of a life. Only then are visited places recorded and quest
     * facts read.
     *
     * @return true when deeds matter
     */
    boolean remembersDeeds() {
        return !quests.quests().isEmpty() || !lives.isEmpty() || !moments.isEmpty()
                || rumors.stream().anyMatch(rumor -> rumor.when() != null)
                || topics.values().stream().flatMap(asked -> asked.topics().stream()).anyMatch(topic -> topic.when() != null)
                || activities.values().stream().anyMatch(activity -> activity.conditions().findAny().isPresent())
                || meetings.values().stream().flatMap(List::stream).anyMatch(place -> place.when() != null)
                || contests.values().stream().flatMap(List::stream).anyMatch(contest -> contest.conditions().findAny().isPresent())
                || defeats.values().stream().flatMap(List::stream).anyMatch(way -> way.when() != null);
    }

    /** @return what the conditions of this content ask of the social world (P22.8) */
    SocialFacts.Needs conditions() {
        return SocialFacts.Needs.of(Stream.of(quests.conditions(),
                topics.values().stream().flatMap(asked -> asked.topics().stream()).map(TopicRules.Topic::when),
                rumors.stream().map(Rumors.Rumor::when), activities.values().stream().flatMap(Activities.Activity::conditions),
                meetings.values().stream().flatMap(List::stream).map(Meetings.Place::when),
                moments.values().stream().flatMap(Moments.Moment::conditions),
                contests.values().stream().flatMap(List::stream).flatMap(Contests.Contest::conditions),
                defeats.values().stream().flatMap(List::stream).map(Defeats.Way::when),
                lives.values().stream().flatMap(life -> life.changes().stream()).map(Lives.Change::when))
                .flatMap(part -> part).filter(Objects::nonNull));
    }

    /** Catalog without faction clocks, the shape used before P15.2-B. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs,
            Map<String, RelationshipRules> relationships) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, relationships, FactionClockRules.NONE);
    }

    /** Catalog without relationship rules, the shape used before P15.1-B. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat, Map<String, NpcRules> npcs) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, npcs, Map.of());
    }

    /** Catalog without NPC world rules, the shape used before P15.1-A. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests, CombatRules combat) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, combat, Map.of());
    }

    /** Catalog without combat rules, the shape used before P11.1. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests,
            Map<String, RestRules.Policy> rests) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, rests, CombatRules.NONE);
    }

    /** Catalog without rest policies, the shape used before P10.4. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters, QuestRules quests) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                quests, Map.of());
    }

    /** Catalog without quest rules, the shape used before P10.3. */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities,
            Map<String, ItemRule> items, CharacterRuleCatalog characters) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, items, characters,
                QuestRules.NONE);
    }

    /** Catalog without item rules, the shape used before P10.2 (tests that exercise only movement and abilities). */
    CommandRuleCatalog(UUID revisionId, Map<String, Location> locations, Map<String, Boolean> actorDefinitions,
            Map<String, String> resourceVocabularies, Map<String, String> actorPacks, Map<String, Ability> abilities) {
        this(revisionId, locations, actorDefinitions, resourceVocabularies, actorPacks, abilities, Map.of(),
                new CharacterRuleCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()));
    }

    /**
     * Project an already compiled closure. The compiler has validated every reference, so
     * resolution here cannot discover new errors; if it does, the argument error propagates
     * and the caller treats the content as unavailable rather than guessing a rule.
     *
     * @param revisionId root revision identity used as the cache key and recheck token
     * @param snapshot privileged compiled closure; it is not retained
     * @return detached rule facts for every pack in the closure
     */
    static CommandRuleCatalog from(UUID revisionId, CampaignPackSnapshot snapshot) {
        var locations = new HashMap<String, Location>();
        var actors = new HashMap<String, Boolean>();
        var vocabularies = new HashMap<String, String>();
        var origins = new HashMap<String, String>();
        var abilities = new HashMap<String, Ability>();
        var items = new HashMap<String, ItemRule>();
        var rests = new HashMap<String, RestRules.Policy>();
        var npcs = new HashMap<String, NpcRules>();
        var relationships = new HashMap<String, RelationshipRules>();
        var deeds = deeds(snapshot);
        var clocks = new HashMap<FactionClockRules.Key, FactionClockRules.Clock>();
        var creative = new HashMap<String, CreativeProfile>();
        var topics = new HashMap<String, TopicRules>();
        var rumors = new ArrayList<Rumors.Rumor>();
        var lives = new HashMap<String, Lives.Rules>();
        var merchants = new HashMap<String, MerchantRules>();
        var activities = new HashMap<String, Activities.Activity>();
        var meetings = new HashMap<String, List<Meetings.Place>>();
        var moments = new HashMap<String, Moments.Moment>();
        var contests = new HashMap<String, List<Contests.Contest>>();
        var defeats = new HashMap<String, List<Defeats.Way>>();
        for (CompiledPack pack : snapshot.packs().values()) {
            String packId = pack.parsed().manifest().id();
            for (Definition definition : pack.definitions()) {
                String id = pack == snapshot.root() ? definition.id() : packId + "#" + definition.id();
                var data = definition.data();
                boolean place = definition.kind().equals("location");
                if (place || definition.kind().equals("npc")) {
                    rumors.addAll(Rumors.compile(snapshot, pack, definition.id(), place, objects(data.get("facts"))));
                }
                switch (definition.kind()) {
                    case "location" -> {
                        // Only links the author marked accessible are traversable; a blocked
                        // link is a known route that the player cannot currently use.
                        var reachable = new LinkedHashSet<String>();
                        var minutes = new HashMap<String, Integer>();
                        for (Map<?, ?> link : objects(data.get("links"))) {
                            if (Boolean.TRUE.equals(link.get("accessible"))) {
                                String destination = snapshot.resolve(pack, (String) link.get("to"), "location").id();
                                reachable.add(destination);
                                minutes.put(destination, number(link.get("minutes"), 0));
                            }
                        }
                        var tags = new LinkedHashSet<String>();
                        if (data.get("tags") instanceof List<?> declared) {
                            declared.forEach(tag -> tags.add((String) tag));
                        }
                        locations.put(id, new Location(disclosed(data), reachable, minutes, tags));
                    }
                    case "rule" -> {
                        if ("rest".equals(data.get("ruleType"))) {
                            for (Map<?, ?> policy : objects(data.get("policies"))) {
                                String policyId = pack == snapshot.root() ? (String) policy.get("id")
                                        : packId + "#" + policy.get("id");
                                rests.put(policyId, rest(snapshot, pack, policy));
                            }
                        }
                        if ("activities".equals(data.get("ruleType"))) {
                            Activities.compile(snapshot, pack, definition.id(), objects(data.get("activities")))
                                    .forEach((local, activity) -> activities.put(pack == snapshot.root() ? local
                                            : packId + "#" + local, activity));
                        }
                        if ("creative".equals(data.get("ruleType"))) {
                            creative.put(packId, creative(snapshot, pack, id, data));
                        }
                    }
                    case "npc" -> {
                        actors.put(id, disclosed(data));
                        origins.put(id, packId);
                        NpcRules world = npc(snapshot, pack, data);
                        if (world.active()) {
                            npcs.put(id, world);
                        }
                        if (data.get("relationship") instanceof Map<?, ?> declared) {
                            relationships.put(id, RelationshipRules.of(declared,
                                    local -> pack == snapshot.root() ? local : packId + "#" + local, deeds,
                                    Bonds.tastes(snapshot, pack, declared.get("tastes"))).romantic(data));
                        }
                        var asked = objects(data.get("topics"));
                        if (!asked.isEmpty()) {
                            topics.put(id, TopicRules.compile(snapshot, pack, definition.id(), asked));
                        }
                        var life = Lives.compile(snapshot, pack, definition.id(), data);
                        if (life != null) {
                            lives.put(id, life);
                        }
                        var places = Meetings.compile(snapshot, pack, objects(data.get("meetings")));
                        if (!places.isEmpty()) {
                            meetings.put(id, places);
                        }
                        var contested = Contests.compile(snapshot, pack, definition.id(), objects(data.get("contests")));
                        if (!contested.isEmpty()) {
                            contests.put(id, contested);
                        }
                        try {
                            MerchantTerms.of(snapshot, pack, definition).ifPresent(terms -> merchants.put(id, terms.rules()));
                        } catch (IllegalArgumentException untradable) {
                            // Creation refuses such a closure (CREATION_CONTENT_UNSUPPORTED); the other rules stay usable.
                        }
                    }
                    // A creation profile is the player's own origin and is never concealed; its
                    // declaring pack supplied the player's resource keys at campaign creation.
                    case "creation" -> {
                        actors.put(id, true);
                        vocabularies.put(id, packId);
                        origins.put(id, packId);
                    }
                    case "ability" -> abilities.put(id, ability(snapshot, pack, data));
                    case "item" -> items.put(id, item(snapshot, pack, data));
                    case "anchor" -> moments.put(id, Moments.compile(snapshot, pack, definition));
                    case "encounter" -> {
                        var ways = Defeats.compile(snapshot, pack, definition.id(), objects(data.get("defeats")));
                        if (!ways.isEmpty()) {
                            defeats.put(id, ways);
                        }
                    }
                    case "faction" -> {
                        for (Map<?, ?> clock : objects(data.get("clocks"))) {
                            var rule = clock(snapshot, pack, id, clock);
                            clocks.put(rule.key(), rule);
                        }
                    }
                    default -> { }
                }
            }
        }
        var calendar = CampaignCalendar.of(snapshot);
        return new CommandRuleCatalog(revisionId, locations, actors, vocabularies, origins, abilities, items,
                CharacterRuleCatalog.from(snapshot), QuestRules.from(snapshot), rests, CombatRules.from(snapshot), npcs,
                relationships, new FactionClockRules(clocks, calendar.start()), creative, ProgressionRules.from(snapshot), topics,
                rumors, lives, merchants, calendar, activities, meetings, moments, contests, defeats);
    }

    /**
     * Read which endings of quests and fights the authors of a closure marked with a deed (P22.7-A). A deed is a word shared by all its
     * packs, so somebody of one pack can judge what happens in another.
     */
    private static Map<String, Set<String>> deeds(CampaignPackSnapshot snapshot) {
        var deeds = new HashMap<String, Set<String>>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (Definition definition : pack.definitions()) {
                String id = pack == snapshot.root() ? definition.id() : pack.parsed().manifest().id() + "#" + definition.id();
                if (definition.kind().equals("quest")) {
                    for (Map<?, ?> outcome : objects(definition.data().get("outcomes"))) {
                        if (outcome.get("deeds") instanceof List<?> marked) {
                            marked.forEach(deed -> deeds.computeIfAbsent((String) deed, key -> new HashSet<>()).add(
                                    RelationshipRules.ending(RelationshipRules.Trigger.QUEST_ENDED, id, (String) outcome.get("id"))));
                        }
                    }
                } else if (definition.kind().equals("encounter")) {
                    for (Map<?, ?> marked : objects(definition.data().get("deeds"))) {
                        ((List<?>) marked.get("verdicts")).forEach(word -> deeds.computeIfAbsent((String) marked.get("deed"),
                                key -> new HashSet<>()).add(RelationshipRules.ending(RelationshipRules.Trigger.ENCOUNTER_ENDED, id,
                                        RelationshipRules.verdict((String) word))));
                    }
                }
            }
        }
        return deeds;
    }

    /**
     * Read one validated creative rule (P15.4-B) with the compiler's defaults filled in: power {@code standard}, range, flat
     * part and effect count 0, no persistent effects, no effects and no prerequisites. Effect and prerequisite references are
     * canonicalized like every other reference, so they match the frozen effects of a fight and the learned-ability rows.
     */
    private static CreativeProfile creative(CampaignPackSnapshot snapshot, CompiledPack pack, String id, Map<?, ?> data) {
        var kinds = java.util.EnumSet.noneOf(org.rpgengine.combat.CombatAbility.Kind.class);
        if (data.get("kinds") instanceof List<?> declared) {
            declared.forEach(kind -> kinds.add(org.rpgengine.combat.CombatAbility.Kind.valueOf(
                    ((String) kind).toUpperCase(java.util.Locale.ROOT))));
        }
        var effects = new LinkedHashSet<String>();
        if (data.get("effects") instanceof List<?> declared) {
            declared.forEach(effect -> effects.add(snapshot.resolve(pack, (String) effect, "condition").id()));
        }
        var prerequisites = new LinkedHashSet<String>();
        if (data.get("prerequisites") instanceof List<?> declared) {
            declared.forEach(ability -> prerequisites.add(snapshot.resolve(pack, (String) ability, "ability").id()));
        }
        var power = org.rpgengine.rules.CreativeBounds.Power.valueOf(
                (data.get("power") instanceof String declared ? declared : "standard").toUpperCase(java.util.Locale.ROOT));
        return new CreativeProfile(id, power, number(data.get("maxOperations"), 0), number(data.get("maxTargets"), 0),
                number(data.get("maxRange"), 0), number(data.get("maxDice"), 0), number(data.get("maxFlat"), 0), kinds, effects,
                number(data.get("maxEffectCount"), 0), Boolean.TRUE.equals(data.get("persistentEffects")),
                number(data.get("complexityBudget"), 0), number(data.get("actionPoints"), 0),
                number(data.get("focusPerComplexity"), 0), number(data.get("cooldownPerComplexity"), 0), prerequisites);
    }

    /**
     * Read one validated faction clock (P15.2-B). The faction ID is the declaring definition's canonical ID, quest causes
     * are canonicalized like every other reference, and a clock cause keeps the named faction's canonical ID with the
     * clock identifier local to it. The compiler has already checked bounds, references and that at most one cause
     * matches any one fact.
     */
    private static FactionClockRules.Clock clock(CampaignPackSnapshot snapshot, CompiledPack pack, String faction,
            Map<?, ?> clock) {
        FactionClockRules.Tick tick = null;
        if (clock.get("every") instanceof Map<?, ?> every) {
            // A tick may be longer than one command's step (up to a week), so it is not an authored duration.
            tick = new FactionClockRules.Tick(number(every.get("minutes"), 0) * WorldClock.MINUTE,
                    FactionClockRules.Origin.of(every.get("from") instanceof String from ? from : "start"));
        }
        var causes = new ArrayList<FactionClockRules.Cause>();
        for (Map<?, ?> cause : objects(clock.get("causes"))) {
            int segments = number(cause.get("segments"), 1);
            if (cause.get("quest") instanceof String quest) {
                causes.add(new FactionClockRules.QuestEnded(snapshot.resolve(pack, quest, "quest").id(),
                        (String) cause.get("outcome"), segments));
            } else {
                var named = (Map<?, ?>) cause.get("clock");
                causes.add(new FactionClockRules.ClockCompleted(new FactionClockRules.Key(
                        snapshot.resolve(pack, (String) named.get("faction"), "faction").id(), (String) named.get("id")),
                        segments));
            }
        }
        return new FactionClockRules.Clock(new FactionClockRules.Key(faction, (String) clock.get("id")),
                number(clock.get("segments"), 1), tick, causes);
    }

    /**
     * Read one NPC's validated world rules (P15.1-A): its schedule's start minutes and canonical locations, the
     * witness flag and its report routes with canonical recipient IDs. The compiler has already checked order,
     * bounds and the midnight entry, so the value constructors only repeat structural checks.
     */
    private static NpcRules npc(CampaignPackSnapshot snapshot, CompiledPack pack, Map<String, Object> data) {
        NpcSchedule schedule = NpcSchedule.declared(data.get("schedule"),
                location -> snapshot.resolve(pack, location, "location").id());
        var reports = new ArrayList<NpcRules.Report>();
        for (Map<?, ?> report : objects(data.get("reports"))) {
            reports.add(new NpcRules.Report(snapshot.resolve(pack, (String) report.get("to"), "npc").id(),
                    number(report.get("minutes"), 0)));
        }
        return new NpcRules(schedule, Boolean.TRUE.equals(data.get("witness")), reports);
    }

    /**
     * Read one validated rest policy. Condition references are canonicalized like every other
     * cross-reference; resource keys stay unqualified because they belong to the declaring pack.
     */
    private static RestRules.Policy rest(CampaignPackSnapshot snapshot, CompiledPack pack, Map<?, ?> policy) {
        var restores = new HashMap<String, Integer>();
        for (Map<?, ?> restored : objects(policy.get("restores"))) {
            restores.put((String) restored.get("resource"), number(restored.get("amount"), 0));
        }
        var removes = new ArrayList<String>();
        if (policy.get("removesConditions") instanceof List<?> conditions) {
            for (Object condition : conditions) {
                removes.add(snapshot.resolve(pack, (String) condition, "condition").id());
            }
        }
        return new RestRules.Policy(pack.parsed().manifest().id(), number(policy.get("minutes"), 1),
                (String) policy.get("locationTag"), number(policy.get("interruptionChancePercent"), 0), restores,
                removes);
    }

    /**
     * Read an item's trade valuation and optional use contract. The use contract is held as an
     * {@link Ability} without prerequisites or costs, so item use and ability use share one effect
     * resolver; it is declared by the item's own pack, which owns the unqualified resource keys.
     */
    private static ItemRule item(CampaignPackSnapshot snapshot, CompiledPack pack, Map<String, Object> data) {
        int value = number(data.get("value"), 0);
        Use use = null;
        if (data.get("use") instanceof Map<?, ?> declared) {
            var target = declared.get("target") instanceof Map<?, ?> targeting ? targeting : Map.of();
            String policy = target.get("policy") instanceof String text ? text : "self";
            var contract = new Ability(pack.parsed().manifest().id(), List.of(), Set.of(), Map.of(), policy,
                    number(target.get("maxTargets"), 1), EffectProgram.compile(declared.get("effects"), snapshot, pack, null));
            use = new Use(contract, !Boolean.FALSE.equals(declared.get("consumes")));
        }
        return new ItemRule(value == 0 ? null : value, use);
    }

    /** Canonicalize one ability contract's prerequisites, costs, target policy and effect program. */
    private static Ability ability(CampaignPackSnapshot snapshot, CompiledPack pack, Map<String, Object> data) {
        var skills = new ArrayList<SkillNeed>();
        var required = new LinkedHashSet<String>();
        if (data.get("prerequisites") instanceof Map<?, ?> prerequisites) {
            for (Map<?, ?> need : objects(prerequisites.get("skills"))) {
                skills.add(new SkillNeed(snapshot.resolve(pack, (String) need.get("skill"), "skill").id(),
                        number(need.get("rank"), 1)));
            }
            if (prerequisites.get("abilities") instanceof List<?> references) {
                for (Object reference : references) {
                    required.add(snapshot.resolve(pack, (String) reference, "ability").id());
                }
            }
        }
        var costs = new HashMap<String, Integer>();
        for (Map<?, ?> cost : objects(data.get("costs"))) {
            costs.put((String) cost.get("resource"), number(cost.get("amount"), 0));
        }
        var target = data.get("target") instanceof Map<?, ?> value ? value : Map.of();
        return new Ability(pack.parsed().manifest().id(), skills, required, costs, (String) target.get("policy"),
                number(target.get("maxTargets"), 1), EffectProgram.compile(data.get("effects"), snapshot, pack, null));
    }

    /** Pack default for omitted knowledge visibility is public, matching the compiler's default. */
    private static boolean disclosed(Map<String, Object> data) {
        return !"secret".equals(data.get("knowledge"));
    }

    /** Return the object elements of an optional validated list; absent lists are empty. */
    private static List<Map<?, ?>> objects(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().<Map<?, ?>>map(element -> (Map<?, ?>) element).toList();
    }

    /** Read a validated bounded integer, or the compiler's documented default when omitted. */
    private static int number(Object value, int fallback) {
        return value == null ? fallback : ((Number) value).intValue();
    }

    /**
     * Location rule facts.
     *
     * @param disclosed false when the author marked the location's knowledge as secret
     * @param accessibleLinks canonical destinations reachable by one ordinary move
     * @param travelMinutes minutes a move to each accessible destination takes; a missing entry is zero
     * @param tags location tags, which rest policies and later rules may require
     */
    record Location(boolean disclosed, Set<String> accessibleLinks, Map<String, Integer> travelMinutes,
            Set<String> tags) {
        /** Freeze the link and tag collections. */
        Location {
            accessibleLinks = Set.copyOf(accessibleLinks);
            travelMinutes = Map.copyOf(travelMinutes);
            tags = Set.copyOf(tags);
        }

        /** Location with instantaneous links and no tags, the shape used before P10.4. */
        Location(boolean disclosed, Set<String> accessibleLinks) {
            this(disclosed, accessibleLinks, Map.of(), Set.of());
        }

        /** @return seconds a move to the destination takes; zero for an instantaneous or unknown link */
        long travelSeconds(String destination) {
            return WorldClock.seconds(travelMinutes.getOrDefault(destination, 0));
        }
    }

    /**
     * Ability contract facts needed for validation and local resolution.
     *
     * @param pack declaring pack ID, which owns the vocabulary of the cost resource keys
     * @param skills minimum ranks of canonical skills
     * @param abilities canonical abilities that must also be learned
     * @param costs non-negative amount per unqualified resource key of {@code pack}, charged to the acting player
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets declared upper bound for multiple-target abilities
     * @param effects compiled effect program in authored order (at least one node in valid content)
     */
    record Ability(String pack, List<SkillNeed> skills, Set<String> abilities, Map<String, Integer> costs,
            String targetPolicy, int maxTargets, List<EffectProgram.Effect> effects) {
        /** Freeze nested collections; the pack and policy are always present in compiled content. */
        Ability {
            Objects.requireNonNull(pack, "pack");
            skills = List.copyOf(skills);
            abilities = Set.copyOf(abilities);
            costs = Map.copyOf(costs);
            Objects.requireNonNull(targetPolicy, "targetPolicy");
            effects = List.copyOf(effects);
        }
    }

    /**
     * Item facts the command rules need beyond the character catalog.
     *
     * @param value trade valuation units, or null when the item is unpriced and cannot be traded
     * @param use use contract, or null when the item cannot be used
     */
    record ItemRule(Integer value, Use use) { }

    /**
     * What happens when an item is used.
     *
     * @param contract targeting policy and effect program, with the item's pack as the vocabulary owner
     * @param consumes whether one unit is used up by the action
     */
    record Use(Ability contract, boolean consumes) {
        /** Require the contract. */
        Use { Objects.requireNonNull(contract, "contract"); }
    }

    /**
     * One skill prerequisite.
     *
     * @param skill canonical skill ID as stored in {@code character_state.skills}
     * @param rank minimum rank, 1..10
     */
    record SkillNeed(String skill, int rank) { }
}
