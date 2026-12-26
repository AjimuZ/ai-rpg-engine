package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.PackCompiler;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What the player's character still has to learn from a topic of conversation (P22.5-A, ADR 0077) or finds out by an activity
 * (P22.12-C, ADR 0101). A fact is one claim for the
 * whole campaign, whoever tells it, found by the pack fact it states (V44). A fact is never told twice:
 * one the character already knows, one that is common knowledge and one the world corrected are left out. So is one about what
 * became of somebody, as long as it has not happened (P22.6-A).
 *
 * <p>A rumor (P22.5-B, ADR 0078) is told by somebody who only heard it, so the character only hears it too. Whoever knows the same
 * fact and tells it turns that hearsay into knowledge.
 */
final class Lessons {
    /** What some people have heard and the player has not: hearsay about a fact of the pinned pack that the world did not correct. */
    private static final String HEARSAY = " from knowledge_belief b join knowledge_claim c on c.campaign_id = b.campaign_id and c.id = "
            + "b.claim_id where b.campaign_id = ? and b.holder_actor_id = any(?) and b.superseded_revision is null and b.stance = "
            + "'RUMORED' and c.superseded_revision is null and c.disclosure = 'HOLDERS' and c.fact_ref = any(cast(? as text[])) "
            + "and not exists(select 1 from knowledge_belief p where p.campaign_id = b.campaign_id and p.claim_id = b.claim_id "
            + "and p.holder_actor_id = ? and p.superseded_revision is null)";

    /** Static reader only. */
    private Lessons() { }

    /**
     * One fact about to be learned.
     *
     * @param factRef the pack fact ({@link KnowledgeRefs#fact})
     * @param claimId the stored claim, because somebody else learned it, or null when nobody did
     * @param subjectRef typed reference of the place or person it is about
     * @param statement the fact as it is told
     * @param locale language of the statement
     * @param hearsay whether the person only heard it, so the player only hears it too
     * @param replaces what the player held about it until now, which knowing it replaces, or null
     */
    record Lesson(String factRef, UUID claimId, String subjectRef, String statement, String locale, boolean hearsay,
            KnowledgeChange.Supersession replaces) {
        /** Require every part except the stored claim and the replaced belief. */
        Lesson {
            Objects.requireNonNull(factRef, "factRef");
            KnowledgeRefs.require(subjectRef, "subjectRef");
            Objects.requireNonNull(statement, "statement");
            Objects.requireNonNull(locale, "locale");
            if (hearsay && (claimId == null || replaces != null)) {
                throw new IllegalArgumentException("a rumor is stored before it is told, and only to somebody who has not heard it");
            }
        }
    }

    /**
     * One fact as the campaign holds it.
     *
     * @param claimId its claim
     * @param known whether there is nothing new to tell about it
     * @param belief what the player holds about it without knowing it, such as a rumor, or null
     */
    record Held(UUID claimId, boolean known, KnowledgeChange.Supersession belief) { }

    /** @return the language the campaign is told in, {@code en} or {@code it} */
    static String locale(JdbcTemplate jdbc, UUID campaign) {
        return Objects.requireNonNull(jdbc.queryForObject("select coalesce(p.narrative_locale, w.source_locale) from campaign c "
                + "join adventure_workspace w on w.id = c.adventure_id left join presentation_campaign_settings p on "
                + "p.campaign_id = c.id where c.id = ?", String.class, campaign));
    }

    /**
     * Read which facts the campaign holds, and which of them cannot be told to the player any more.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param facts facts of the pinned pack
     * @return the facts by {@link TopicRules.Fact#ref()}; one nobody was told is absent
     */
    static Map<String, Held> held(JdbcTemplate jdbc, UUID campaign, UUID player, Collection<TopicRules.Fact> facts) {
        var held = new HashMap<String, Held>();
        if (!facts.isEmpty()) {
            jdbc.query("select c.fact_ref, c.id, c.superseded_revision is not null or c.truth <> 'TRUE' or c.disclosure = 'COMMON' or "
                    + "coalesce(b.stance = 'KNOWS', false), b.id, b.row_version from knowledge_claim c left join knowledge_belief b "
                    + "on b.campaign_id = c.campaign_id and b.claim_id = c.id and b.holder_actor_id = ? and b.superseded_revision is "
                    + "null where c.campaign_id = ? "
                    + "and c.fact_ref = any(cast(? as text[]))", row -> {
                        UUID belief = row.getObject(4, UUID.class);
                        held.put(row.getString(1), new Held(row.getObject(2, UUID.class), row.getBoolean(3),
                                belief == null ? null : new KnowledgeChange.Supersession(belief, row.getLong(5))));
                    }, player, campaign, facts.stream().map(TopicRules.Fact::ref).distinct().toArray(String[]::new));
        }
        return held;
    }

    /**
     * Read which people have a rumor for the player.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param people people of the campaign
     * @param catalog pinned rules
     * @return those who heard something the player has neither heard nor learned
     */
    static Set<UUID> gossips(JdbcTemplate jdbc, UUID campaign, UUID player, Collection<UUID> people, CommandRuleCatalog catalog) {
        return catalog.rumors().isEmpty() || people.isEmpty() ? Set.of() : new HashSet<>(jdbc.queryForList(
                "select distinct b.holder_actor_id" + HEARSAY, UUID.class, campaign, people.toArray(new UUID[0]), refs(catalog),
                player));
    }

    /** The rumors one person tells now, the latest heard first; the others follow when the player asks again. */
    private static List<Lesson> rumors(JdbcTemplate jdbc, UUID campaign, UUID player, UUID teller, CommandRuleCatalog catalog) {
        String locale = locale(jdbc, campaign);
        return jdbc.query("select c.fact_ref, c.id" + HEARSAY + " order by b.learned_world_time desc, c.fact_ref limit ?",
                (row, index) -> {
                    String ref = row.getString(1);
                    var fact = catalog.rumors().stream().map(Rumors.Rumor::fact)
                            .filter(known -> known.ref().equals(ref)).findFirst().orElseThrow();
                    var text = fact.text().get(locale);
                    return new Lesson(ref, row.getObject(2, UUID.class), subject(jdbc, campaign, fact, catalog), text.text(),
                            text.locale(), true, null);
                }, campaign, new UUID[] {teller}, refs(catalog), player, PackCompiler.TOPIC_FACTS_MAX);
    }

    private static String[] refs(CommandRuleCatalog catalog) {
        return catalog.rumors().stream().map(rumor -> rumor.fact().ref()).toArray(String[]::new);
    }

    /**
     * Read what one topic teaches the player now.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param teller the person asked
     * @param topic a topic of that person the rule gate admitted
     * @param catalog pinned rules, which say who is no secret
     * @return the new facts in the author's order, or the person's latest rumors; empty when the character has nothing to learn
     */
    static List<Lesson> of(JdbcTemplate jdbc, UUID campaign, UUID player, UUID teller, TopicRules.Topic topic,
            CommandRuleCatalog catalog) {
        if (topic.rumors()) {
            return rumors(jdbc, campaign, player, teller, catalog);
        }
        return known(jdbc, campaign, player, topic.facts(), catalog);
    }

    /**
     * Read which of some facts the player would learn as known now.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param facts facts of the pinned pack, in the author's order
     * @param catalog pinned rules, which say who is no secret
     * @return the new ones in that order; one that has not happened yet is left out
     */
    static List<Lesson> known(JdbcTemplate jdbc, UUID campaign, UUID player, List<TopicRules.Fact> facts, CommandRuleCatalog catalog) {
        if (facts.isEmpty()) {
            return List.of();
        }
        String locale = locale(jdbc, campaign);
        var held = held(jdbc, campaign, player, facts);
        var pending = Lives.pending(jdbc, campaign, catalog);
        var lessons = new ArrayList<Lesson>();
        for (TopicRules.Fact fact : facts) {
            if (pending.contains(fact.ref())) {
                continue;
            }
            var stored = held.get(fact.ref());
            if (stored == null || !stored.known()) {
                var text = fact.text().get(locale);
                lessons.add(new Lesson(fact.ref(), stored == null ? null : stored.claimId(),
                        subject(jdbc, campaign, fact, catalog), text.text(), text.locale(), false,
                        stored == null ? null : stored.belief()));
            }
        }
        return List.copyOf(lessons);
    }

    /**
     * The person a fact is about, as an actor of the campaign, so that a memory of the fact is found when that person is there.
     * A concealed person stays a definition, which no reader turns into a name.
     */
    static String subject(JdbcTemplate jdbc, UUID campaign, TopicRules.Fact fact, CommandRuleCatalog catalog) {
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
