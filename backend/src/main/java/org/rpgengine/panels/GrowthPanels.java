package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.AdvancementPreview;
import org.rpgengine.progression.ProgressionStore;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The parts of the player panels that exist only in content with progression or carried items (P13.6-F): what the player has
 * reached and can buy, and what a defeated opponent left at the player's location. Both are read inside the caller's snapshot
 * and decide nothing: {@link Advancement} prices and refuses each choice, and {@link ProgressionStore#openLots} finds the lots
 * exactly as the commands that spend and claim them do.
 */
final class GrowthPanels {
    /** Static entry points only. */
    private GrowthPanels() { }

    /**
     * What the player has reached and every choice of the growth profile, priced as it would be decided now.
     *
     * @param jdbc access to the campaign's rows, in the caller's snapshot
     * @param campaign the campaign
     * @param player the player's actor
     * @param origin the player's creation profile, or null for an actor without one
     * @param content the pinned content, or null when it cannot be loaded
     * @param locale narrative language of the names
     * @return the block, or null when the content declares no progression for this player
     * @throws org.springframework.dao.DataAccessException when storage is unavailable
     */
    static PlayPanels.Growth growth(JdbcTemplate jdbc, UUID campaign, UUID player, String origin, PanelContent content,
            SupportedLocale locale) {
        if (content == null || origin == null) {
            return null;
        }
        var rules = content.progression().rules(content.characters().profiles().get(origin), content.characters());
        var stored = rules == null ? null : ProgressionStore.read(jdbc, campaign, player).orElse(null);
        if (stored == null) {
            return null;
        }
        var standing = stored.standing();
        var build = stored.build();
        var choices = new ArrayList<PlayPanels.Choice>();
        for (var option : AdvancementPreview.options(rules, standing, build)) {
            var refusal = option.outcome().refusal();
            if (refusal == Advancement.Refusal.ALREADY_LEARNED) {
                // The abilities panel lists what is learned; there is nothing left to choose.
                continue;
            }
            var cost = Advancement.cost(rules, build, option.purchase());
            String why = refusal == null ? null : refusal.name();
            choices.add(switch (option.purchase()) {
                case Advancement.AttributeIncrease increase -> {
                    int value = build.attributes().get(increase.attribute());
                    yield new PlayPanels.Choice("attribute", increase.attribute(),
                            content.nested(locale, "attributes", increase.attribute()).orElse(null), value, value + 1,
                            cost.training(), cost.attributes(), why, List.of());
                }
                case Advancement.SkillRank rank -> {
                    int value = build.skills().getOrDefault(rank.skillId(), 0);
                    yield new PlayPanels.Choice("skill", rank.skillId(), content.name(locale, rank.skillId()).orElse(null),
                            value, value + 1, cost.training(), cost.attributes(), why, List.of());
                }
                case Advancement.Unlock unlock -> new PlayPanels.Choice("ability", unlock.abilityId(),
                        content.name(locale, unlock.abilityId()).orElse(null), 0, 1, cost.training(), cost.attributes(), why,
                        needs(rules, build, unlock.abilityId(), content, locale));
            });
        }
        Integer maximum = rules.profile().maxLevel();
        Long next = maximum != null && standing.level() >= maximum ? null : Advancement.threshold(standing.level() + 1);
        return new PlayPanels.Growth(standing.level(), maximum, standing.xp(), Advancement.threshold(standing.level()), next,
                standing.trainingPoints(), standing.attributePoints(), List.copyOf(choices));
    }

    /**
     * The lots the player could claim now.
     *
     * @param jdbc access to the campaign's rows, in the caller's snapshot
     * @param campaign the campaign
     * @param here the player's location, or null for none
     * @param exploring false during a fight, when a claim is refused and the list is therefore empty
     * @param content the pinned content, or null when it cannot be loaded
     * @param locale narrative language of the names
     * @return the open lots, newest fight first, or null when no opponent of the content carries anything
     * @throws org.springframework.dao.DataAccessException when storage is unavailable
     */
    static List<PlayPanels.Lot> loot(JdbcTemplate jdbc, UUID campaign, String here, boolean exploring, PanelContent content,
            SupportedLocale locale) {
        if (content == null || content.progression().holdings().isEmpty()) {
            return null;
        }
        if (!exploring) {
            return List.of();
        }
        var lots = new ArrayList<PlayPanels.Lot>();
        for (var open : ProgressionStore.openLots(jdbc, campaign, here, content.progression())) {
            var holding = open.lot().holding();
            // The command refuses an item the pinned catalog does not have, so the panel does not offer it.
            if (content.characters().items().containsKey(holding.definitionId())) {
                lots.add(new PlayPanels.Lot(open.loot().encounterId(), holding.lotId(),
                        content.text(locale, open.templateId(), "/participants/" + holding.participantId() + "/name").orElse(null),
                        holding.definitionId(), content.name(locale, holding.definitionId()).orElse(null), holding.quantity()));
            }
        }
        return List.copyOf(lots);
    }

    /** The prerequisites of an ability in identity order, skills first, each with whether the build meets it. */
    private static List<PlayPanels.Need> needs(Advancement.Rules rules, Advancement.Build build, String abilityId,
            PanelContent content, SupportedLocale locale) {
        var ability = rules.abilities().get(abilityId);
        var needs = new ArrayList<PlayPanels.Need>();
        new TreeMap<>(ability.skills()).forEach((skill, rank) -> needs.add(new PlayPanels.Need("skill", skill,
                content.name(locale, skill).orElse(null), rank, build.skills().getOrDefault(skill, 0) >= rank)));
        new TreeSet<>(ability.abilities()).forEach(required -> needs.add(new PlayPanels.Need("ability", required,
                content.name(locale, required).orElse(null), 1, build.abilities().contains(required))));
        return List.copyOf(needs);
    }
}
