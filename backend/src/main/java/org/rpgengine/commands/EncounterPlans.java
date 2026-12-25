package org.rpgengine.commands;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.combat.EncounterOption;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.rules.CanonicalJson;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stored results of encounter preparation (P13.2-C.3, table {@code encounter_plan}): one immutable row per finished job, with
 * the fight {@code ENGAGE} may enter by the plan's identity or the fact that none suited the player.
 *
 * <p>A plan is a recipe and not a fight: a template, its placements and the hash of the definition it was admitted with. It is
 * worth something only at the campaign revision and recovery generation it was made for, so {@link #enterable} compares both,
 * and entry still freezes the encounter itself. No text a runtime wrote is ever part of a plan.
 */
public final class EncounterPlans {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DETAIL = Pattern.compile("[a-z][A-Za-z0-9-]{0,63}");
    private static final String COLUMNS = "p.id, p.campaign_id, p.campaign_generation, p.source_revision, p.job_id, "
            + "p.snapshot_hash, p.difficulty, p.outcome, p.cause, p.detail, p.encounter_id, p.template_id, "
            + "p.placements::text, p.threat_cost, p.definition_hash";

    /** Static entry points only. */
    private EncounterPlans() { }

    /** What one preparation ended with. */
    public enum Outcome {
        /** A composition the runtime proposed and admission accepted. */
        PROPOSED,
        /** An authored template, unchanged. */
        AUTHORED,
        /** No fight suited the player. */
        NONE
    }

    /**
     * One stored plan. The components a fight needs are present for {@link Outcome#PROPOSED} and {@link Outcome#AUTHORED} and
     * absent for {@link Outcome#NONE}.
     *
     * @param id plan identity, which a command names
     * @param campaign campaign the plan was made for
     * @param generation recovery generation it was made in
     * @param revision campaign revision it was made at
     * @param job preparation job that made it; each job makes at most one
     * @param snapshotHash hash of the capability snapshot it was budgeted against, or null when none was needed
     * @param difficulty difficulty it was planned for
     * @param outcome what the preparation ended with
     * @param cause why no composition of the runtime was used ({@code PROPOSAL_INVALID}, {@code PROVIDER_UNAVAILABLE} or
     *        {@code INTERRUPTED}), or null for {@link Outcome#PROPOSED}
     * @param detail fixed diagnostic code of that cause, or null for {@link Outcome#PROPOSED}; never shown to the player
     * @param encounter identity the fight will be stored under, or null
     * @param template canonical ID of the template to enter, or null
     * @param placements chosen opponents and their zones for {@link Outcome#PROPOSED}, otherwise null: the template is used
     *        unchanged
     * @param threatCost admitted threat cost of the opponents, or null; never shown to the player
     * @param definitionHash hash of the frozen definition admission accepted, or null
     */
    public record Plan(UUID id, UUID campaign, long generation, long revision, UUID job, String snapshotHash,
            EncounterDifficulty difficulty, Outcome outcome, String cause, String detail, UUID encounter, String template,
            List<EncounterOption.Placement> placements, Integer threatCost, String definitionHash) {
        private static final Set<String> CAUSES = Set.of("PROPOSAL_INVALID", "PROVIDER_UNAVAILABLE", "INTERRUPTED");

        /**
         * Check the shape the table enforces as well, so a wrong plan fails where it is made.
         *
         * @throws IllegalArgumentException for a fight without one of its parts, a missing fight with one, a reason beside a
         *         used composition or none without it, or a value out of its bound
         */
        public Plan {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(campaign, "campaign");
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(difficulty, "difficulty");
            Objects.requireNonNull(outcome, "outcome");
            placements = placements == null ? null : List.copyOf(placements);
            boolean fight = outcome != Outcome.NONE;
            boolean proposed = outcome == Outcome.PROPOSED;
            if (generation < 0 || revision < 0 || threatCost != null && threatCost < 0) {
                throw new IllegalArgumentException("a plan has no negative counter or cost");
            }
            if (fight != (encounter != null) || fight != (template != null) || fight != (threatCost != null)
                    || fight != (definitionHash != null) || fight && snapshotHash == null) {
                throw new IllegalArgumentException("exactly a plan with a fight has its identity, template, cost and hashes");
            }
            if (proposed != (placements != null) || proposed && placements.isEmpty()) {
                throw new IllegalArgumentException("exactly a proposed fight has placements");
            }
            if (proposed != (cause == null) || proposed != (detail == null)
                    || cause != null && !CAUSES.contains(cause) || detail != null && !DETAIL.matcher(detail).matches()) {
                throw new IllegalArgumentException("exactly a plan without a composition says why, with fixed codes");
            }
            if (snapshotHash != null && !HASH.matcher(snapshotHash).matches()
                    || definitionHash != null && !HASH.matcher(definitionHash).matches()) {
                throw new IllegalArgumentException("a plan hash is a lowercase SHA-256");
            }
        }

        /**
         * The fight this plan describes, composed again from its template.
         *
         * @param authored the template of the pinned content the plan names
         * @return the composed variant of a proposed fight, or the template itself for an authored one
         * @throws IllegalArgumentException for another template or a composition the template does not allow
         * @throws IllegalStateException for a plan without a fight
         */
        public EncounterTemplate fight(EncounterTemplate authored) {
            if (outcome == Outcome.NONE) {
                throw new IllegalStateException("this plan has no fight");
            }
            if (!authored.id().equals(template)) {
                throw new IllegalArgumentException("the plan names another template");
            }
            return placements == null ? authored
                    : new EncounterOption(authored, EncounterPlanningFacts.HOSTILE_LEVEL).compose(placements);
        }

        /** @return SHA-256 of every value of the plan in canonical form, the result digest its job records */
        public String digest() {
            var form = new LinkedHashMap<String, Object>();
            form.put("id", id.toString());
            form.put("campaign", campaign.toString());
            form.put("generation", generation);
            form.put("revision", revision);
            form.put("job", job.toString());
            form.put("snapshotHash", snapshotHash);
            form.put("difficulty", difficulty.wire());
            form.put("outcome", outcome.name());
            form.put("cause", cause);
            form.put("detail", detail);
            form.put("encounter", encounter == null ? null : encounter.toString());
            form.put("template", template);
            form.put("placements", placements == null ? null : placements.stream()
                    .map(placement -> List.of(placement.participantId(), placement.zone())).toList());
            form.put("threatCost", threatCost);
            form.put("definitionHash", definitionHash);
            return CanonicalJson.sha256(CanonicalJson.write(form));
        }
    }

    /**
     * Store one plan in the caller's transaction, which also ends its job.
     *
     * @param jdbc JDBC access joined to that transaction
     * @param plan the plan
     * @throws org.springframework.dao.DataAccessException for storage failures, including a second plan of one job
     */
    public static void insert(JdbcTemplate jdbc, Plan plan) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(plan, "plan");
        jdbc.update("insert into encounter_plan (id, campaign_id, campaign_generation, source_revision, job_id, snapshot_hash, "
                + "difficulty, outcome, cause, detail, encounter_id, template_id, placements, threat_cost, definition_hash, "
                + "created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, clock_timestamp())", plan.id(),
                plan.campaign(), plan.generation(), plan.revision(), plan.job(), plan.snapshotHash(), plan.difficulty().wire(),
                plan.outcome().name(), plan.cause(), plan.detail(), plan.encounter(), plan.template(),
                placements(plan.placements()), plan.threatCost(), plan.definitionHash());
    }

    /**
     * The plan one job made.
     *
     * @param jdbc JDBC access
     * @param campaign campaign the job belongs to
     * @param job job identity
     * @return the plan, or empty when the job has made none
     * @throws IllegalStateException for a stored plan that cannot be read
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Optional<Plan> ofJob(JdbcTemplate jdbc, UUID campaign, UUID job) {
        return jdbc.query("select " + COLUMNS + " from encounter_plan p where p.campaign_id = ? and p.job_id = ?",
                (row, index) -> plan(row), campaign, job).stream().findFirst();
    }

    /**
     * The plan a command may enter now: of this campaign, with a fight, made at the campaign's present revision and recovery
     * generation. A plan that fails one of these is simply absent, so the caller cannot tell a stale plan from one that never
     * existed or belongs to another campaign.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which reads or locks the campaign at one revision
     * @param campaign campaign the command is for
     * @param plan plan the command names
     * @return the plan, or empty
     * @throws IllegalStateException for a stored plan that cannot be read
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    static Optional<Plan> enterable(JdbcTemplate jdbc, UUID campaign, UUID plan) {
        return jdbc.query("select " + COLUMNS + " from encounter_plan p join campaign c on c.id = p.campaign_id "
                + "where p.id = ? and p.campaign_id = ? and p.outcome <> 'NONE' and p.source_revision = c.state_revision "
                + "and p.campaign_generation = c.recovery_generation", (row, index) -> plan(row), plan, campaign)
                .stream().findFirst();
    }

    private static Plan plan(ResultSet row) throws SQLException {
        try {
            return new Plan(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getLong(3), row.getLong(4),
                    row.getObject(5, UUID.class), row.getString(6), difficulty(row.getString(7)),
                    Outcome.valueOf(row.getString(8)), row.getString(9), row.getString(10), row.getObject(11, UUID.class),
                    row.getString(12), placements(row.getString(13)), row.getObject(14, Integer.class), row.getString(15));
        } catch (IllegalArgumentException | JacksonException unreadable) {
            // Fail closed without the stored text: a plan this engine cannot read is not entered.
            throw new IllegalStateException("stored encounter plan is unreadable: " + unreadable.getClass().getSimpleName());
        }
    }

    private static EncounterDifficulty difficulty(String wire) {
        for (EncounterDifficulty difficulty : EncounterDifficulty.values()) {
            if (difficulty.wire().equals(wire)) {
                return difficulty;
            }
        }
        throw new IllegalArgumentException("unknown difficulty");
    }

    /** @return the stored form, one object with exactly {@code participantId} and {@code zone} per opponent, or null */
    private static String placements(List<EncounterOption.Placement> placements) {
        if (placements == null) {
            return null;
        }
        var stored = JSON.createArrayNode();
        placements.forEach(placement -> stored.addObject().put("participantId", placement.participantId())
                .put("zone", placement.zone()));
        return JSON.writeValueAsString(stored);
    }

    /** Read the stored form strictly: any other shape is refused rather than repaired. */
    private static List<EncounterOption.Placement> placements(String stored) {
        if (stored == null) {
            return null;
        }
        var placements = new ArrayList<EncounterOption.Placement>();
        for (JsonNode placement : JSON.readTree(stored)) {
            JsonNode participant = placement.path("participantId");
            JsonNode zone = placement.path("zone");
            if (placement.size() != 2 || !participant.isString() || !zone.isString()) {
                throw new IllegalArgumentException("unknown placement form");
            }
            placements.add(new EncounterOption.Placement(participant.stringValue(), zone.stringValue()));
        }
        return placements;
    }
}
