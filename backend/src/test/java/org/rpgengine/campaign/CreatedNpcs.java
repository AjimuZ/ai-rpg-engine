package org.rpgengine.campaign;

import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test access to the NPC actors that campaign creation places, one per NPC definition of the pinned packs. It is public
 * because suites of other packages need the same actors.
 */
public final class CreatedNpcs {
    /** Static access only. */
    private CreatedNpcs() { }

    /**
     * Find the actor creation made from one definition.
     *
     * @param jdbc access to the disposable test database
     * @param campaign campaign made by {@link CampaignCreationService}
     * @param definition canonical NPC definition ID
     * @return the actor's identity
     * @throws org.springframework.dao.IncorrectResultSizeDataAccessException when there is no such actor or more than one
     */
    public static UUID id(JdbcTemplate jdbc, UUID campaign, String definition) {
        return Objects.requireNonNull(jdbc.queryForObject("select id from actor where campaign_id = ? and kind = 'NPC' "
                + "and definition_id = ? and created_revision = 0", UUID.class, campaign, definition));
    }

    /**
     * Empty the stage of a campaign nothing was played in yet, merchants' goods included, for a suite whose subject is a cast
     * of its own.
     *
     * @param jdbc access to the disposable test database
     * @param campaign campaign made by {@link CampaignCreationService}, still at revision zero
     */
    public static void remove(JdbcTemplate jdbc, UUID campaign) {
        jdbc.update("delete from item_instance where campaign_id = ? and actor_id in "
                + "(select id from actor where campaign_id = ? and kind = 'NPC')", campaign, campaign);
        jdbc.update("delete from actor where campaign_id = ? and kind = 'NPC'", campaign);
    }
}
