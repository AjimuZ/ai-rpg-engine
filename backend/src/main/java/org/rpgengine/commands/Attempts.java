package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.characters.CharacterRuleViolation;
import org.rpgengine.characters.CharacterService;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.CharacterSheet;
import org.rpgengine.rules.CheckRules;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * An activity that may fail (P22.12-A, ADR 0099). The author says which attribute and skill count, how hard it is, what helps or hinders,
 * and what is told and what happens either way. {@link CheckRules} holds the arithmetic.
 *
 * <p>{@link #read} is the only place that works out the figures of an attempt. The list of actions shows them and the resolver uses them,
 * so the player decides on the numbers that will count.
 */
final class Attempts {
    /** Static reads only. */
    private Attempts() {
    }

    /**
     * Something that helps or hinders.
     *
     * @param when when it counts
     * @param amount what it adds, negative when it hinders
     * @param why what the player reads about it, by language
     */
    record Circumstance(QuestPredicate when, int amount, Map<String, TopicRules.Wording> why) {
        /** Require every part, and an amount that changes something. */
        Circumstance {
            Objects.requireNonNull(when, "when");
            why = Map.copyOf(why);
            if (amount == 0 || Math.abs(amount) > CheckRules.CIRCUMSTANCE_CAP || why.isEmpty()) {
                throw new IllegalArgumentException("a circumstance is out of bounds");
            }
        }
    }

    /**
     * How an activity can fail.
     *
     * @param attribute unqualified attribute key in the vocabulary of the pack
     * @param skill canonical skill ID, or null when no skill helps
     * @param difficulty how hard it is
     * @param circumstances what can help or hinder, in the author's order
     * @param success what is told when it succeeds, by language
     * @param failure what is told when it does not, by language
     * @param setback what happens when it does not, free of costs and for the character alone; it may be nothing
     */
    record Check(String attribute, String skill, CheckRules.Difficulty difficulty, List<Circumstance> circumstances,
            Map<String, TopicRules.Wording> success, Map<String, TopicRules.Wording> failure, CommandRuleCatalog.Ability setback) {
        /** Require an attribute, a difficulty and both outcomes, and freeze the parts. */
        Check {
            Objects.requireNonNull(attribute, "attribute");
            Objects.requireNonNull(difficulty, "difficulty");
            circumstances = List.copyOf(circumstances);
            success = Map.copyOf(success);
            failure = Map.copyOf(failure);
            if (success.isEmpty() || failure.isEmpty() || !setback.targetPolicy().equals("self") || !setback.costs().isEmpty()) {
                throw new IllegalArgumentException("a check is out of bounds");
            }
        }

        /** @return every condition it reads */
        Stream<QuestPredicate> conditions() {
            return circumstances.stream().map(Circumstance::when);
        }
    }

    /**
     * The figures of one attempt now.
     *
     * @param figures what counts
     * @param counting the circumstances that hold; the others are nobody's business
     */
    record Odds(CheckRules.Figures figures, List<Circumstance> counting) {
        /** Require the figures and freeze the list. */
        Odds {
            Objects.requireNonNull(figures, "figures");
            counting = List.copyOf(counting);
        }
    }

    /**
     * Read the validated check of an activity.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the activity
     * @param rule local definition ID of the rule, which owns the texts
     * @param field field of the activity in that rule
     * @param declared its {@code check}, or null for an activity that cannot fail
     * @return the check, or null without one
     */
    static Check compile(CampaignPackSnapshot snapshot, CompiledPack pack, String rule, String field, Map<?, ?> declared) {
        if (declared == null) {
            return null;
        }
        String at = field + "/check";
        var circumstances = new ArrayList<Circumstance>();
        for (Map<?, ?> modifier : Activities.entries(declared.get("modifiers"))) {
            circumstances.add(new Circumstance(QuestPredicate.compile(modifier.get("when"), snapshot, pack),
                    ((Number) modifier.get("amount")).intValue(),
                    TopicRules.wordings(pack.localization(), rule, at + "/modifiers/" + modifier.get("id") + "/why")));
        }
        return new Check((String) declared.get("attribute"),
                declared.get("skill") instanceof String skill ? snapshot.resolve(pack, skill, "skill").id() : null,
                CheckRules.Difficulty.of((String) declared.get("difficulty")), circumstances,
                TopicRules.wordings(pack.localization(), rule, at + "/success"),
                TopicRules.wordings(pack.localization(), rule, at + "/failure"),
                Activities.contract(Map.of("effects", declared.get("setback") instanceof List<?> effects ? effects : List.of()),
                        snapshot, pack));
    }

    /**
     * Work out the figures of an attempt from committed rows: the attribute as active conditions leave it, the rank of the skill, and the
     * circumstances that hold.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param check the check, whose attribute belongs to the player's own vocabulary
     * @param catalog the campaign's pinned rules
     * @return the figures, or null for a character without that attribute
     */
    static Odds read(JdbcTemplate jdbc, UUID campaign, UUID player, Check check, CommandRuleCatalog catalog) {
        CharacterSheet sheet;
        try {
            sheet = new CharacterService(jdbc).sheet(campaign, player, catalog.characters());
        } catch (CharacterRuleViolation unknown) {
            return null;
        }
        Long attribute = sheet.attributes().get(check.attribute());
        if (attribute == null) {
            return null;
        }
        var counting = List.<Circumstance>of();
        if (!check.circumstances().isEmpty()) {
            var facts = QuestFacts.read(jdbc, campaign, player, catalog.quests(), catalog.conditions(), catalog.relationships());
            counting = check.circumstances().stream().filter(circumstance -> circumstance.when().test(facts)).toList();
        }
        long rank = check.skill() == null ? 0 : sheet.skills().getOrDefault(check.skill(), 0L);
        return new Odds(new CheckRules.Figures(Math.toIntExact(attribute), Math.toIntExact(rank),
                counting.stream().mapToInt(Circumstance::amount).sum(), check.difficulty()), counting);
    }
}
