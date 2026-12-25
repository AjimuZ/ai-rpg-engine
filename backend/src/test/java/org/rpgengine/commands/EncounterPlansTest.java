package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.combat.EncounterOption.Placement;
import org.rpgengine.commands.EncounterPlans.Outcome;
import org.rpgengine.commands.EncounterPlans.Plan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real PostgreSQL acceptance of stored encounter plans (P13.2-C.3, V41): every outcome round-trips, a plan can be entered
 * only by its own campaign at the revision and generation it was made for, a row never changes, and the table refuses the
 * contradictions the record refuses.
 */
@SpringBootTest
class EncounterPlansTest {
    private static final String SNAPSHOT = "a".repeat(64);
    private static final String DEFINITION = "b".repeat(64);
    @Autowired private JdbcTemplate jdbc;
    private UUID adventure;
    private UUID content;
    private UUID campaign;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    EncounterPlansTest() { }

    /** Two campaigns' worth of the smallest rows a plan is compared with; nothing here plays. */
    @BeforeEach
    void prepare() {
        clear();
        UUID owner = UUID.randomUUID();
        adventure = UUID.randomUUID();
        content = UUID.randomUUID();
        jdbc.update("insert into identity_owner_profile (id, display_name, created_at, updated_at) "
                + "values (?, 'Owner', now(), now())", owner);
        jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                + "values (?, ?, 'Adventure', 'neutral', 'en', now(), now())", adventure, owner);
        jdbc.update("insert into content_revision (id, adventure_id, pack_id, pack_version, content_hash, schema_version, "
                + "ruleset_id, ruleset_version, ruleset_hash, source_locale, admitted_at) values (?, ?, 'pack', '1', ?, 1, "
                + "'core', '1', ?, 'en', now())", content, adventure, "c".repeat(64), "d".repeat(64));
        campaign = campaign();
    }

    /** Remove disposable rows; plans refuse deletion, so they are truncated. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate encounter_plan, campaign, content_revision, adventure_workspace, identity_owner_profile cascade");
    }

    /** Each outcome is stored and read back equal, and a job without a plan has none. */
    @Test
    void everyOutcomeRoundTrips() {
        var proposed = proposed(0, 3);
        var authored = new Plan(UUID.randomUUID(), campaign, 0, 3, UUID.randomUUID(), SNAPSHOT, EncounterDifficulty.HARD,
                Outcome.AUTHORED, "PROVIDER_UNAVAILABLE", "runtime-unavailable", UUID.randomUUID(), "patrol", null, 8, DEFINITION);
        var none = new Plan(UUID.randomUUID(), campaign, 0, 3, UUID.randomUUID(), null, EncounterDifficulty.GENTLE, Outcome.NONE,
                "PROPOSAL_INVALID", "unreachable-objective", null, null, null, null, null);
        for (Plan plan : List.of(proposed, authored, none)) {
            EncounterPlans.insert(jdbc, plan);
            assertEquals(Optional.of(plan), EncounterPlans.ofJob(jdbc, campaign, plan.job()));
        }
        assertEquals(Optional.empty(), EncounterPlans.ofJob(jdbc, campaign, UUID.randomUUID()));
        assertEquals(Optional.empty(), EncounterPlans.ofJob(jdbc, UUID.randomUUID(), proposed.job()));
        assertThrows(DataAccessException.class, () -> EncounterPlans.insert(jdbc, new Plan(UUID.randomUUID(), campaign, 0, 3,
                none.job(), null, EncounterDifficulty.GENTLE, Outcome.NONE, "INTERRUPTED", "cancelled", null, null, null, null,
                null)), "one job makes one plan");
    }

    /** A plan is entered only by its campaign, at the revision and generation it was made for, and only when it has a fight. */
    @Test
    void aPlanIsEnterableOnlyWhereItWasMade() {
        var plan = proposed(0, 0);
        EncounterPlans.insert(jdbc, plan);
        assertEquals(Optional.of(plan), EncounterPlans.enterable(jdbc, campaign, plan.id()));
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign(), plan.id()), "another campaign");
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign, UUID.randomUUID()), "an unknown plan");
        var none = new Plan(UUID.randomUUID(), campaign, 0, 0, UUID.randomUUID(), SNAPSHOT, EncounterDifficulty.STANDARD,
                Outcome.NONE, "PROPOSAL_INVALID", "no-fitting-roster", null, null, null, null, null);
        EncounterPlans.insert(jdbc, none);
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign, none.id()), "no fight to enter");

        jdbc.update("update campaign set state_revision = state_revision + 1, row_version = row_version + 1 where id = ?",
                campaign);
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign, plan.id()), "a commit came after it");
        var next = proposed(0, 1);
        EncounterPlans.insert(jdbc, next);
        assertEquals(Optional.of(next), EncounterPlans.enterable(jdbc, campaign, next.id()));
        jdbc.update("update campaign set recovery_generation = recovery_generation + 1, row_version = row_version + 1 "
                + "where id = ?", campaign);
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign, next.id()), "a restore came after it");
    }

    /** A stored plan is neither changed nor deleted. */
    @Test
    void aStoredPlanNeverChanges() {
        var plan = proposed(0, 0);
        EncounterPlans.insert(jdbc, plan);
        assertThrows(DataAccessException.class, () -> jdbc.update("update encounter_plan set threat_cost = 1"));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from encounter_plan"));
        assertEquals(Optional.of(plan), EncounterPlans.ofJob(jdbc, campaign, plan.job()));
    }

    /**
     * A fight without one of its parts, a reason beside a used composition and an unknown code are refused by the record and,
     * for a writer that bypasses it, by the table. A placement of another shape is refused when it is read.
     */
    @Test
    void contradictionsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new Plan(UUID.randomUUID(), campaign, 0, 0, UUID.randomUUID(),
                SNAPSHOT, EncounterDifficulty.STANDARD, Outcome.AUTHORED, "INTERRUPTED", "cancelled", null, "patrol", null, 8,
                DEFINITION), "a fight without an identity");
        assertThrows(IllegalArgumentException.class, () -> new Plan(UUID.randomUUID(), campaign, 0, 0, UUID.randomUUID(),
                SNAPSHOT, EncounterDifficulty.STANDARD, Outcome.PROPOSED, "INTERRUPTED", "cancelled", UUID.randomUUID(), "patrol",
                List.of(new Placement("wolf", "ridge")), 8, DEFINITION), "a used composition with a reason against it");
        assertThrows(IllegalArgumentException.class, () -> new Plan(UUID.randomUUID(), campaign, 0, 0, UUID.randomUUID(), null,
                EncounterDifficulty.STANDARD, Outcome.NONE, "PROPOSAL_INVALID", "Free text!", null, null, null, null, null),
                "a detail that is not a code");

        String columns = "insert into encounter_plan (id, campaign_id, campaign_generation, source_revision, job_id, "
                + "snapshot_hash, difficulty, outcome, cause, detail, encounter_id, template_id, placements, threat_cost, "
                + "definition_hash, created_at) values (gen_random_uuid(), gen_random_uuid(), 0, 0, gen_random_uuid(), ";
        for (String values : List.of(
                "repeat('a', 64), 'standard', 'NONE', 'INTERRUPTED', 'cancelled', gen_random_uuid(), null, null, null, null",
                "repeat('a', 64), 'standard', 'AUTHORED', null, null, gen_random_uuid(), 'patrol', null, 8, repeat('b', 64)",
                "null, 'standard', 'AUTHORED', 'INTERRUPTED', 'cancelled', gen_random_uuid(), 'patrol', null, 8, repeat('b', 64)",
                "repeat('a', 64), 'standard', 'PROPOSED', null, null, gen_random_uuid(), 'patrol', null, 8, repeat('b', 64)",
                "repeat('a', 64), 'easy', 'NONE', 'INTERRUPTED', 'cancelled', null, null, null, null, null",
                "repeat('a', 64), 'standard', 'NONE', 'INTERRUPTED', 'Not a code', null, null, null, null, null")) {
            assertThrows(DataAccessException.class, () -> jdbc.update(columns + values + ", now())"), values);
        }

        UUID job = UUID.randomUUID();
        jdbc.update("insert into encounter_plan (id, campaign_id, campaign_generation, source_revision, job_id, snapshot_hash, "
                + "difficulty, outcome, encounter_id, template_id, placements, threat_cost, definition_hash, created_at) values "
                + "(gen_random_uuid(), ?, 0, 0, ?, ?, 'standard', 'PROPOSED', gen_random_uuid(), 'patrol', "
                + "'[{\"participantId\":\"wolf\",\"zone\":\"ridge\",\"boss\":true}]', 8, ?, now())", campaign, job, SNAPSHOT,
                DEFINITION);
        var unreadable = assertThrows(IllegalStateException.class, () -> EncounterPlans.ofJob(jdbc, campaign, job));
        assertTrue(!unreadable.getMessage().contains("wolf"), "the refusal does not quote the row");
    }

    private Plan proposed(long generation, long revision) {
        return new Plan(UUID.randomUUID(), campaign, generation, revision, UUID.randomUUID(), SNAPSHOT,
                EncounterDifficulty.STANDARD, Outcome.PROPOSED, null, null, UUID.randomUUID(), "ambush",
                List.of(new Placement("raider", "ridge"), new Placement("scout", "camp")), 12, DEFINITION);
    }

    private UUID campaign() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into campaign (id, adventure_id, content_revision_id, title, seed_identity, mode, state_revision, "
                + "game_turn, world_time_seconds, event_sequence, created_at, updated_at) values (?, ?, ?, 'Campaign', 'seed', "
                + "'EXPLORATION', 0, 0, 0, 0, now(), now())", id, adventure, content);
        return id;
    }
}
