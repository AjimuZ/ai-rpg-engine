package org.rpgengine.commands;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.knowledge.KnownNames;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Read side of encounter entry (P13.2-B, ADR 0042): the authored encounters the player of one campaign could start now with a
 * plain {@code ENGAGE}. It applies the command's own gates — the exploration mode, decision and player binding of
 * {@link CommandSemantics} and the {@code ENGAGE} rule of {@link CommandRules} — rather than a copy of them, so the list names
 * exactly the templates the same committed state would admit and never one a submission would refuse with
 * {@code ENCOUNTER_UNAVAILABLE}. A template at another location, of another vocabulary, for a defeated player, during a fight or
 * under a paused campaign is therefore never confirmed to exist.
 *
 * <p>The result is a full template for the caller to project; what a player may see of it is the caller's decision (the
 * combat projection exposes only the facts docs/11 section 3 lets entry reveal). Nothing here writes, locks or draws.
 */
public final class EncounterOffers {
    /** Static read helper with no state. */
    private EncounterOffers() { }

    /**
     * List the encounters the campaign's player may start now.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which has already authorized the campaign's scope
     * @param campaign campaign identity
     * @param content the campaign's pinned catalog, loaded before the caller's transaction by
     *        {@link CommandRuleCatalogs#pinned}
     * @return admissible templates in template ID order; empty when nothing may be started
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static List<EncounterTemplate> offered(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        UUID player = CommandSemantics.explorer(jdbc, campaign);
        return player == null ? List.of() : CommandRules.engageable(jdbc, campaign, player, content);
    }

    /**
     * What losing a fight would bring, as the player may know it before it begins (P22.12-D, ADR 0102). The way that counts is the one an
     * {@code ENGAGE} at the same committed state would name, by the same rule.
     *
     * @param text the author's words on what is at stake
     * @param place public name of the place the character would come to, or null when they would stay
     * @param seconds world time that would pass until then
     * @param risks what could be taken, by what the character holds now, in the author's order
     * @param debt what the character would owe from then on (P22.12-D2), or null
     */
    public record Stakes(ExplorationOptions.Words text, ExplorationOptions.Words place, long seconds, List<Risk> risks, Debt debt) {
        /** Stakes without a debt, the shape used before P22.12-D2. */
        public Stakes(ExplorationOptions.Words text, ExplorationOptions.Words place, long seconds, List<Risk> risks) {
            this(text, place, seconds, risks, null);
        }

        /** Freeze the risks. */
        public Stakes {
            Objects.requireNonNull(text, "text");
            risks = List.copyOf(risks);
        }
    }

    /**
     * Something that could be taken.
     *
     * @param name public name of the item
     * @param quantity units that would be taken if the fight were lost with what the character holds now
     */
    public record Risk(ExplorationOptions.Words name, int quantity) { }

    /**
     * Something that would be owed.
     *
     * @param person what the player calls whoever it would be owed to
     * @param name public name of the item
     * @param quantity units
     * @param seconds world time to pay it in, counted from the end of the loss
     */
    public record Debt(String person, ExplorationOptions.Words name, int quantity, long seconds) { }

    /**
     * Say what losing each offered fight would bring.
     *
     * @param jdbc JDBC access joined to the caller's transaction, the one {@link #offered} read in
     * @param campaign campaign identity
     * @param content the campaign's pinned catalog
     * @param offered what {@link #offered} returned
     * @return the stakes by template ID; a fight whose author says nothing of a defeat is missing
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Map<String, Stakes> stakes(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content,
            List<EncounterTemplate> offered) {
        var stakes = new HashMap<String, Stakes>();
        if (content.catalog() == null || offered.stream().noneMatch(fight -> content.catalog().defeats().containsKey(fight.id()))) {
            return stakes;
        }
        UUID player = Objects.requireNonNull(CommandSemantics.explorer(jdbc, campaign));
        String locale = Lessons.locale(jdbc, campaign);
        for (EncounterTemplate fight : offered) {
            var counted = Defeats.now(jdbc, campaign, player, fight.id(), content.catalog());
            if (counted != null) {
                var way = counted.way();
                stakes.put(fight.id(), new Stakes(words(way.stakes(), locale), way.to() == null ? null : words(way.place(), locale),
                        way.seconds(), way.losses().stream().filter(loss -> counted.risks().containsKey(loss.item()))
                                .map(loss -> new Risk(words(loss.name(), locale), counted.risks().get(loss.item()))).toList(),
                        counted.creditor() == null ? null : new Debt(KnownNames.of(jdbc, campaign, player, List.of(counted.creditor()))
                                .get(counted.creditor()), words(way.owes().name(), locale), way.owes().quantity(), way.owes().seconds())));
            }
        }
        return stakes;
    }

    private static ExplorationOptions.Words words(Map<String, TopicRules.Wording> told, String locale) {
        var words = told.get(locale);
        return new ExplorationOptions.Words(words.text(), words.locale());
    }
}
