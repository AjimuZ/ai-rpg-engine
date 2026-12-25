package org.rpgengine.knowledge;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.rpgengine.persistence.CanonicalValues;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a viewer calls the people of a campaign (P22.4-B, ADR 0076). A person whose pack declares a public label is called by it
 * until the viewer learns the name; everybody else is called by name. The rule is the SQL function {@code actor_name_for} (V43),
 * so a query that lists or sorts people uses the same one. Only privileged readers, such as the quest planner, read
 * {@code actor.display_name} themselves.
 *
 * <p>A name is learned as typed knowledge: a claim about the person with the property {@value #PROPERTY}, and the viewer's belief
 * or common disclosure.
 */
public final class KnownNames {
    /** Qualifier of the claim that states a person's name. */
    public static final String PROPERTY = "name";

    /** Static readers only. */
    private KnownNames() { }

    /**
     * Read what a viewer calls some people, in one query.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param viewer actor who knows or does not know the names; null knows only the public ones
     * @param people actors of the campaign
     * @return the names by identity; an unknown identity is absent
     */
    public static Map<UUID, String> of(JdbcTemplate jdbc, UUID campaign, UUID viewer, Collection<UUID> people) {
        Objects.requireNonNull(campaign, "campaign");
        var names = new HashMap<UUID, String>();
        if (!people.isEmpty()) {
            jdbc.query("select a.id, actor_name_for(?, a) from actor a where a.campaign_id = ? and a.id = any(?)", row -> {
                names.put(row.getObject(1, UUID.class), row.getString(2));
            }, viewer, campaign, new LinkedHashSet<>(people).toArray(new UUID[0]));
        }
        return names;
    }

    /**
     * What a viewer learns when a person says who they are.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param viewer actor who listens
     * @param person actor who speaks
     * @return the introduction, or empty when the viewer already knows the name
     */
    public static Optional<Introduction> introduction(JdbcTemplate jdbc, UUID campaign, UUID viewer, UUID person) {
        Objects.requireNonNull(viewer, "viewer");
        return jdbc.query("select a.display_name, a.known_as, coalesce(p.narrative_locale, w.source_locale) from actor a "
                + "join campaign c on c.id = a.campaign_id join adventure_workspace w on w.id = c.adventure_id left join "
                + "presentation_campaign_settings p on p.campaign_id = c.id where a.campaign_id = ? and a.id = ? and not "
                + "actor_name_known(?, a)", (row, index) -> new Introduction(person, row.getString(1), row.getString(2),
                        row.getString(3)), campaign, person, viewer).stream().findFirst();
    }

    /**
     * A name about to be learned.
     *
     * @param person who has it
     * @param name the name
     * @param knownAs the label the person had until now
     * @param locale language of the campaign, {@code en} or {@code it}
     */
    public record Introduction(UUID person, String name, String knownAs, String locale) {
        /** Reject a missing part. */
        public Introduction {
            Objects.requireNonNull(person, "person");
            CanonicalValues.requireText(name, "name", 120);
            CanonicalValues.requireText(knownAs, "knownAs", 120);
            Objects.requireNonNull(locale, "locale");
        }

        /** @return the sentence the viewer knows from now on, which joins the label to the name */
        public String statement() {
            return knownAs + (locale.equals("it") ? " si chiama " : " is called ") + name + ".";
        }
    }
}
