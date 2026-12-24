package org.rpgengine.progression;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.content.PackRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The V39 record on real PostgreSQL: a new character starts at level 1, a change is applied once on the version it was
 * planned on, and the table refuses a record that the advancement rules cannot produce.
 */
@SpringBootTest
class ProgressionStoreTest {
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture.World world;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    ProgressionStoreTest() { }

    /** Create one campaign through the production creation service. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        world = new RulePackFixture(registry, creation, entities, manager).create();
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    private ProgressionStore.Stored stored() {
        return ProgressionStore.read(jdbc, world.campaign(), world.player()).orElseThrow();
    }

    private void apply(long version, Advancement.Standing after, Map<String, Integer> attributes, Map<String, Integer> skills) {
        ProgressionStore.applyWithin(jdbc, world.campaign(),
                new AdvancementChange(world.player(), version, after, attributes, skills, null, List.of()));
    }

    /** Set columns directly with the required version step, as no engine code would. */
    private void force(String assignments) {
        jdbc.update("update character_state set " + assignments + ", row_version = row_version + 1 where campaign_id = ? "
                + "and actor_id = ?", world.campaign(), world.player());
    }

    /** Require that the table refuses the assignments and names the rule. */
    private void refused(String rule, String assignments) {
        var failure = assertThrows(DataAccessException.class, () -> force(assignments), assignments);
        assertTrue(failure.getMostSpecificCause().getMessage().contains(rule), assignments);
    }

    @Test
    void aNewCharacterStartsAtLevelOneWithItsCreatedBuild() {
        var stored = stored();
        assertEquals(Advancement.Standing.START, stored.standing());
        assertTrue(stored.build().skills().containsKey("fieldwork"));
        assertTrue(stored.build().abilities().containsAll(List.of("focus", "test:dep#mend")));
        assertTrue(ProgressionStore.settled(jdbc, world.campaign(), world.player().toString()).isEmpty());
        assertTrue(ProgressionStore.read(jdbc, world.campaign(), world.warden()).isEmpty(), "an NPC has no record");
        assertTrue(ProgressionStore.read(jdbc, UUID.randomUUID(), world.player()).isEmpty(), "another campaign");
    }

    @Test
    void anAwardIsAppliedOnceAndLeavesTheBuildAlone() {
        var before = stored();
        var after = new Advancement.Standing(110, 2, 1, 1);
        apply(before.rowVersion(), after, null, null);
        var now = stored();
        assertEquals(after, now.standing());
        assertEquals(before.build(), now.build());
        assertEquals(before.rowVersion() + 1, now.rowVersion());
        assertThrows(IllegalStateException.class, () -> apply(before.rowVersion(), after, null, null), "a stale plan");
        assertEquals(now, stored());
    }

    @Test
    void aPurchaseReplacesOnlyThePartItNames() {
        apply(stored().rowVersion(), new Advancement.Standing(300, 3, 2, 1), null, null);
        var before = stored();
        var ranks = new HashMap<>(before.build().skills());
        ranks.merge("fieldwork", 1, Integer::sum);
        apply(before.rowVersion(), new Advancement.Standing(300, 3, 0, 1), null, ranks);
        assertEquals(ranks, stored().build().skills());
        assertEquals(before.build().attributes(), stored().build().attributes());
        assertEquals(0, stored().standing().trainingPoints());
    }

    @Test
    void theTableRefusesARecordTheRulesCannotProduce() {
        refused("character_state_level_ck", "experience = 99, level = 2");
        refused("character_state_progress", "level = 0");
        refused("character_state_experience_ck", "experience = 1000000001");
        refused("character_state_training_ck", "experience = 100, level = 2, training_points = 2");
        refused("character_state_attribute_ck", "experience = 300, level = 3, attribute_points = 2");
        refused("character_state_training_ck", "training_points = -1");
        force("experience = 300, level = 3, training_points = 2, attribute_points = 1");
        refused("character_state_progress", "experience = 299, level = 2, training_points = 0, attribute_points = 0");
        refused("character_state_progress", "level = 2, training_points = 1");
        assertThrows(DataAccessException.class, () -> jdbc.update("update character_state set experience = 400 "
                + "where campaign_id = ? and actor_id = ?", world.campaign(), world.player()), "no version step");
        assertEquals(new Advancement.Standing(300, 3, 2, 1), stored().standing());
    }
}
