package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.knowledge.KnowledgeRefs;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What the player's character still has to learn from a topic of conversation (P22.5-A, ADR 0077). A fact is one claim for the
 * whole campaign, whoever tells it, because its identity is derived from the campaign and the fact. A fact is never told twice:
 * one the character already holds, one that is common knowledge and one the world corrected are left out.
 */
final class Lessons {
    /** Static reader only. */
    private Lessons() { }

    /**
     * One fact about to be learned.
     *
     * @param claimId identity of the fact in this campaign
     * @param registered whether the claim is stored already, because somebody else learned it
     * @param subjectRef typed reference of the place or person it is about
     * @param statement the fact as it is told
     * @param locale language of the statement
     */
    record Lesson(UUID claimId, boolean registered, String subjectRef, String statement, String locale) {
        /** Require every part. */
        Lesson {
            Objects.requireNonNull(claimId, "claimId");
            KnowledgeRefs.require(subjectRef, "subjectRef");
            Objects.requireNonNull(statement, "statement");
            Objects.requireNonNull(locale, "locale");
        }
    }

    /** @return the identity of one fact in one campaign */
    static UUID claim(UUID campaign, TopicRules.Fact fact) {
        return UUID.nameUUIDFromBytes((campaign + "/fact/" + fact.owner() + "/" + fact.id()).getBytes(StandardCharsets.UTF_8));
    }

    /** @return the language the campaign is told in, {@code en} or {@code it} */
    static String locale(JdbcTemplate jdbc, UUID campaign) {
        return Objects.requireNonNull(jdbc.queryForObject("select coalesce(p.narrative_locale, w.source_locale) from campaign c "
                + "join adventure_workspace w on w.id = c.adventure_id left join presentation_campaign_settings p on "
                + "p.campaign_id = c.id where c.id = ?", String.class, campaign));
    }

    /**
     * Read which facts are stored, and which of them cannot be told to the player any more.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param claims identities from {@link #claim}
     * @return true for a fact with nothing new, false for one only somebody else holds; a fact nobody holds is absent
     */
    static Map<UUID, Boolean> held(JdbcTemplate jdbc, UUID campaign, UUID player, Collection<UUID> claims) {
        var held = new HashMap<UUID, Boolean>();
        if (!claims.isEmpty()) {
            jdbc.query("select c.id, c.superseded_revision is not null or c.truth <> 'TRUE' or c.disclosure = 'COMMON' or "
                    + "exists(select 1 from knowledge_belief b where b.campaign_id = c.campaign_id and b.claim_id = c.id and "
                    + "b.holder_actor_id = ? and b.superseded_revision is null) from knowledge_claim c where c.campaign_id = ? "
                    + "and c.id = any(?)", row -> {
                        held.put(row.getObject(1, UUID.class), row.getBoolean(2));
                    }, player, campaign, claims.toArray(new UUID[0]));
        }
        return held;
    }

    /**
     * Read what one topic teaches the player now.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param topic a topic the rule gate admitted
     * @param catalog pinned rules, which say who is no secret
     * @return the new facts in the author's order; empty when the character knows them all
     */
    static List<Lesson> of(JdbcTemplate jdbc, UUID campaign, UUID player, TopicRules.Topic topic, CommandRuleCatalog catalog) {
        String locale = locale(jdbc, campaign);
        var held = held(jdbc, campaign, player, topic.facts().stream().map(fact -> claim(campaign, fact)).toList());
        var lessons = new ArrayList<Lesson>();
        for (TopicRules.Fact fact : topic.facts()) {
            UUID claim = claim(campaign, fact);
            if (!Boolean.TRUE.equals(held.get(claim))) {
                var text = fact.text().get(locale);
                lessons.add(new Lesson(claim, held.containsKey(claim), subject(jdbc, campaign, fact, catalog), text.text(),
                        text.locale()));
            }
        }
        return List.copyOf(lessons);
    }

    /**
     * The person a fact is about, as an actor of the campaign, so that a memory of the fact is found when that person is there.
     * A concealed person stays a definition, which no reader turns into a name.
     */
    private static String subject(JdbcTemplate jdbc, UUID campaign, TopicRules.Fact fact, CommandRuleCatalog catalog) {
        if (fact.place()) {
            return KnowledgeRefs.location(fact.owner());
        }
        var people = Boolean.TRUE.equals(catalog.actorDefinitions().get(fact.owner())) ? jdbc.queryForList(
                "select id from actor where campaign_id = ? and definition_id = ?", UUID.class, campaign, fact.owner())
                : List.<UUID>of();
        return people.size() == 1 ? KnowledgeRefs.actor(people.getFirst())
                : KnowledgeRefs.require("definition:" + fact.owner(), "subjectRef");
    }
}
