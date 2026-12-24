package org.rpgengine.progression;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.rpgengine.characters.CharacterRuleCatalog;
import org.rpgengine.combat.EncounterOutcome;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;

/**
 * Prose-free, immutable projection of what a pinned pack closure declares about advancement (P13.6-A): each pack's growth
 * profile, the challenge every encounter template settles, the item lots its hostile participants leave behind and what each
 * quest ending is worth. It is derived only from a sealed, recompiled {@link CampaignPackSnapshot} and decides nothing:
 * {@link ChallengeRewards}, {@link EncounterLoot} and {@link Advancement} hold the rules that use it.
 *
 * <p>A pack opts in with one {@code progression} definition. A closure without any has exactly {@link #NONE}, except that
 * hostile participants may carry lots in a pack that declares no profile, because items need no experience.
 *
 * <p>Identities are canonical, like every other stored reference: root definitions keep their local ID and dependency
 * definitions are {@code pack#id}. A challenge ID is qualified the same way, so two packs that both name a {@code camp}
 * challenge never share one reward. A lot ID stays local, because its claim is already keyed by the frozen encounter.
 *
 * @param growth growth profiles by declaring pack ID
 * @param challenges declared reward sources by canonical encounter template ID; a template without a reward is absent
 * @param holdings lots that hostile participants carry, in authored order, by canonical encounter template ID; a template
 *        without any is absent
 * @param quests worth of quest endings, reached through {@link #quest}; an ending worth nothing is absent
 */
public record ProgressionRules(Map<String, Growth> growth, Map<String, ChallengeRewards.Source> challenges,
        Map<String, List<EncounterLoot.Holding>> holdings, Map<String, QuestReward> quests) {
    /** Rules of a closure that declares nothing. */
    public static final ProgressionRules NONE = new ProgressionRules(Map.of(), Map.of(), Map.of(), Map.of());

    /** Freeze every index and the lots of each template. */
    public ProgressionRules {
        growth = Map.copyOf(growth);
        challenges = Map.copyOf(challenges);
        var lots = new HashMap<String, List<EncounterLoot.Holding>>();
        holdings.forEach((template, carried) -> lots.put(template, List.copyOf(carried)));
        holdings = Map.copyOf(lots);
        quests = Map.copyOf(quests);
    }

    /**
     * One pack's growth profile, for actors whose creation profile belongs to that pack.
     *
     * @param profile maximum level, gains per level and the cost of an unlock
     * @param health resource whose maximum a level raises, a key of the pack's own vocabulary
     * @param focus resource likewise, or null when the pack's combat rule names no Focus
     * @param skills canonical IDs of the pack's own skills, the only ones whose rank can be bought
     * @param abilities canonical IDs of the abilities the profile lists as unlockable
     */
    public record Growth(Advancement.Profile profile, String health, String focus, Set<String> skills,
            Set<String> abilities) {
        /** Require the profile and the Health resource, and freeze the sets. */
        public Growth {
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(health, "health");
            skills = Set.copyOf(skills);
            abilities = Set.copyOf(abilities);
        }
    }

    /**
     * What one quest ending is worth besides its items.
     *
     * @param milestone experience of the quest itself, or null for none
     * @param challenge the challenge it shares with a fight, paid by whichever ends first, or null for none
     */
    public record QuestReward(ChallengeRewards.Magnitude milestone, ChallengeRewards.Source challenge) {
        /** Require that the ending is worth something. */
        public QuestReward {
            if (milestone == null && challenge == null) {
                throw new IllegalArgumentException("a quest reward names a milestone, a challenge or both");
            }
        }
    }

    /**
     * Project an already compiled closure. The compiler validated every reference and bound, so a failure here means the
     * content and the engine disagree, and it propagates.
     *
     * @param snapshot privileged compiled closure; it is not retained
     * @return the detached rules
     * @throws IllegalArgumentException if a compiled shape is not understood
     */
    public static ProgressionRules from(CampaignPackSnapshot snapshot) {
        var growth = new HashMap<String, Growth>();
        var challenges = new HashMap<String, ChallengeRewards.Source>();
        var holdings = new HashMap<String, List<EncounterLoot.Holding>>();
        var quests = new HashMap<String, QuestReward>();
        for (CompiledPack pack : snapshot.packs().values()) {
            String packId = pack.parsed().manifest().id();
            String prefix = pack == snapshot.root() ? "" : packId + "#";
            Map<String, Object> combat = Map.of();
            Map<String, Object> declared = null;
            var skills = new HashSet<String>();
            // Sources of this pack by authored challenge ID, which its quests name.
            var sources = new HashMap<String, ChallengeRewards.Source>();
            for (Definition definition : pack.definitions()) {
                var data = definition.data();
                switch (definition.kind()) {
                    case "rule" -> {
                        if ("combat".equals(data.get("ruleType"))) {
                            combat = data;
                        }
                    }
                    case "progression" -> declared = data;
                    case "skill" -> skills.add(prefix + definition.id());
                    case "encounter" -> {
                        if (data.get("reward") instanceof Map<?, ?> reward) {
                            var source = source(prefix, reward);
                            sources.put((String) reward.get("challenge"), source);
                            challenges.put(prefix + definition.id(), source);
                        }
                        var carried = carried(snapshot, pack, data);
                        if (!carried.isEmpty()) {
                            holdings.put(prefix + definition.id(), carried);
                        }
                    }
                    default -> { }
                }
            }
            if (declared != null) {
                growth.put(packId, growth(snapshot, pack, declared, combat, skills));
            }
            // Quests come second, because the encounter that declares a shared challenge may be in a later file.
            for (Definition definition : pack.definitions()) {
                if (definition.kind().equals("quest")) {
                    endings(prefix + definition.id(), definition.data(), sources, quests);
                }
            }
        }
        return new ProgressionRules(growth, challenges, holdings, quests);
    }

    /**
     * @param questId canonical quest ID
     * @param outcomeId the outcome it ended with
     * @return what that ending is worth, or null when it is worth no experience
     */
    public QuestReward quest(String questId, String outcomeId) {
        return quests.get(ending(questId, outcomeId));
    }

    /**
     * The purchase rules of an actor. They offer only the pack's own skills and the abilities its profile lists, so an
     * ability that a pack keeps secret or leaves out of its profile is never offered.
     *
     * @param pack ID of the pack that declares the actor's creation profile, or null for an actor without one
     * @param catalog the character rules of the same closure
     * @return the rules, or null when that pack declares no progression
     */
    public Advancement.Rules rules(String pack, CharacterRuleCatalog catalog) {
        Growth declared = pack == null ? null : growth.get(pack);
        if (declared == null) {
            return null;
        }
        var skills = new HashMap<>(catalog.skills());
        skills.keySet().retainAll(declared.skills());
        var abilities = new HashMap<>(catalog.abilities());
        abilities.keySet().retainAll(declared.abilities());
        return new Advancement.Rules(declared.profile(), catalog.vocabularies().get(pack).attributes(), skills, abilities);
    }

    /** Read one validated progression definition; absent numbers take the compiler's defaults. */
    private static Growth growth(CampaignPackSnapshot snapshot, CompiledPack pack, Map<String, Object> data,
            Map<String, Object> combat, Set<String> skills) {
        var defaults = Advancement.Profile.DEFAULT;
        var profile = new Advancement.Profile(data.get("maxLevel") instanceof Number maximum ? maximum.intValue() : null,
                number(data.get("healthPerLevel"), defaults.healthPerLevel()),
                number(data.get("focusPerLevel"), defaults.focusPerLevel()),
                number(data.get("abilityCost"), defaults.abilityCost()));
        var abilities = new HashSet<String>();
        if (data.get("abilities") instanceof List<?> declared) {
            declared.forEach(ability -> abilities.add(snapshot.resolve(pack, (String) ability, "ability").id()));
        }
        return new Growth(profile, (String) combat.get("health"), (String) combat.get("focus"), skills, abilities);
    }

    /** Read one validated encounter reward; an absent or empty {@code earnedBy} means the default policy. */
    private static ChallengeRewards.Source source(String prefix, Map<?, ?> reward) {
        var earnedBy = EnumSet.noneOf(EncounterOutcome.Kind.class);
        if (reward.get("earnedBy") instanceof List<?> declared) {
            declared.forEach(word -> earnedBy.add(verdict((String) word)));
        }
        return new ChallengeRewards.Source(prefix + reward.get("challenge"), magnitude(reward.get("magnitude")),
                earnedBy.isEmpty() ? ChallengeRewards.DEFAULT_POLICY : earnedBy, List.of());
    }

    /** Read the lots an encounter's participants carry, in authored order. */
    private static List<EncounterLoot.Holding> carried(CampaignPackSnapshot snapshot, CompiledPack pack,
            Map<String, Object> data) {
        var lots = new ArrayList<EncounterLoot.Holding>();
        for (Map<?, ?> participant : objects(data.get("participants"))) {
            for (Map<?, ?> lot : objects(participant.get("carries"))) {
                lots.add(new EncounterLoot.Holding((String) lot.get("id"), (String) participant.get("id"),
                        snapshot.resolve(pack, (String) lot.get("item"), "item").id(), number(lot.get("quantity"), 1),
                        Boolean.TRUE.equals(lot.get("equipped"))));
            }
        }
        return lots;
    }

    /** Record what each ending of one validated quest is worth. */
    private static void endings(String questId, Map<String, Object> data, Map<String, ChallengeRewards.Source> sources,
            Map<String, QuestReward> quests) {
        for (Map<?, ?> outcome : objects(data.get("outcomes"))) {
            if (!(outcome.get("settlement") instanceof Map<?, ?> settlement)) {
                continue;
            }
            var milestone = settlement.get("xp") == null ? null : magnitude(settlement.get("xp"));
            ChallengeRewards.Source challenge = null;
            if (settlement.get("challenge") instanceof String shared) {
                challenge = sources.get(shared);
                if (challenge == null) {
                    throw new IllegalArgumentException("a quest names a challenge no encounter of its pack declares");
                }
            }
            if (milestone != null || challenge != null) {
                quests.put(ending(questId, (String) outcome.get("id")), new QuestReward(milestone, challenge));
            }
        }
    }

    /** Index key of a quest ending; the separator cannot occur in an ID. */
    private static String ending(String questId, String outcomeId) {
        return questId + "\u0000" + outcomeId;
    }

    /** The verdict an authored {@code earnedBy} word names; the words are the pack contract, not the enum's names. */
    private static EncounterOutcome.Kind verdict(String word) {
        return switch (word) {
            case "victory" -> EncounterOutcome.Kind.VICTORY;
            case "hostileSurrender" -> EncounterOutcome.Kind.HOSTILE_SURRENDER;
            case "objective" -> EncounterOutcome.Kind.OBJECTIVE;
            case "agreement" -> EncounterOutcome.Kind.AGREEMENT;
            case "escape" -> EncounterOutcome.Kind.ESCAPE;
            case "stalemate" -> EncounterOutcome.Kind.STALEMATE;
            default -> throw new IllegalArgumentException("unknown outcome in an encounter reward");
        };
    }

    private static ChallengeRewards.Magnitude magnitude(Object word) {
        return ChallengeRewards.Magnitude.valueOf(((String) word).toUpperCase(Locale.ROOT));
    }

    private static int number(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    /** Object elements of an optional validated list; absent lists are empty. */
    private static List<Map<?, ?>> objects(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().<Map<?, ?>>map(element -> (Map<?, ?>) element).toList();
    }
}
