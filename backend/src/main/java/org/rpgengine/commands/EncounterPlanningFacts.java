package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.rpgengine.combat.CapabilitySnapshot;
import org.rpgengine.combat.CombatAbility;
import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.combat.EncounterGear;
import org.rpgengine.combat.EncounterOption;
import org.rpgengine.combat.FrozenEncounter;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.rules.CombatProfile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * What encounter planning reads from one committed state (P13.2-C.2, docs/12 section 2): the party's hashed capabilities, the
 * encounters the player could start now and the facts entry would freeze. It lives beside the commands because it uses their
 * own readers: the options are those of {@link EncounterOffers} and the player's facts are derived exactly as {@code ENGAGE}
 * derives them, so a plan is never made from a second opinion about the same state.
 *
 * <p>Reads only: it never writes, locks a row or draws. The result is a detached value; whether it still holds is decided by
 * reading again and comparing {@link CapabilitySnapshot#hash()}, which changes with every commit because the snapshot names
 * its revision.
 */
public final class EncounterPlanningFacts {
    /** Most encounters one planning task may choose from, the bound of the {@code encounter} task contract. */
    static final int MAX_OPTIONS = 8;
    /**
     * Level every hostile participant is costed at. The statistics of an authored template do not grow with the player, so a
     * higher level would only make the same fight look more expensive than it is.
     */
    static final int HOSTILE_LEVEL = CapabilitySnapshot.LEVEL_MIN;

    /** Static read helper with no state. */
    private EncounterPlanningFacts() { }

    /**
     * One consistent reading.
     *
     * @param player the campaign's player actor
     * @param revision committed campaign revision everything was read at
     * @param generation recovery generation of the campaign, which a restore raises
     * @param snapshot the party's capabilities; the player is the only actor
     * @param options encounters the player may start now, 1..{@value EncounterPlanningFacts#MAX_OPTIONS}, in template ID order
     * @param profile combat profile of the options' pack
     * @param entry the player's committed facts as entry freezes them
     * @param library the content's combat forms
     * @param available conditions a draft may apply or remove in this pack's fights
     * @param recipes the player's learned recipes as abilities
     */
    public record Facts(UUID player, long revision, long generation, CapabilitySnapshot snapshot,
            List<EncounterOption> options, CombatProfile profile, FrozenEncounter.PlayerFacts entry,
            FrozenEncounter.Library library, Set<String> available, List<CombatAbility> recipes) {
        /** Require every value and at least one option; copy the collections. */
        public Facts {
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(library, "library");
            options = List.copyOf(options);
            available = Set.copyOf(available);
            recipes = List.copyOf(recipes);
            if (options.isEmpty() || options.size() > MAX_OPTIONS) {
                throw new IllegalArgumentException("planning needs 1.." + MAX_OPTIONS + " encounters to choose from");
            }
        }
    }

    /**
     * Read what a plan for the campaign's player would start from.
     *
     * @param jdbc JDBC access joined to the caller's read-only {@code REPEATABLE READ} transaction, which has already
     *        authorized the campaign's scope; without one snapshot the parts could describe different revisions
     * @param campaign campaign identity
     * @param content the campaign's pinned catalog, loaded before that transaction by {@link CommandRuleCatalogs#pinned}
     * @param difficulty the difficulty the fight is planned for
     * @return the facts, or empty when the player can start no fight now: during a fight, paused, defeated or with no
     *         encounter at the current location
     * @throws IllegalStateException outside a transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Optional<Facts> read(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content,
            EncounterDifficulty difficulty) {
        Objects.requireNonNull(difficulty, "difficulty");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("planning facts are read in one snapshot");
        }
        var offered = EncounterOffers.offered(jdbc, campaign, content);
        if (offered.isEmpty()) {
            return Optional.empty();
        }
        // An offer exists only for a bound player and a usable catalog of the pinned revision.
        UUID player = CommandSemantics.explorer(jdbc, campaign);
        CommandRuleCatalog catalog = content.catalog();
        // No intention: nothing tactical and no loot is read. The operation identity seeds only new rows, and none is made.
        var state = CommandExecutionService.snapshot(jdbc, campaign, player, Set.of(player), catalog, campaign, null);
        // The entry gate admits only templates of the player's own vocabulary, so every option shares one pack.
        var facts = EntryFacts.of(state, catalog, offered.getFirst().pack());
        var library = catalog.combat().library();
        var pinned = jdbc.queryForObject("select c.state_revision, c.recovery_generation, r.content_hash from campaign c "
                + "join content_revision r on r.id = c.content_revision_id where c.id = ?",
                (row, index) -> new Pinned(row.getLong(1), row.getLong(2), row.getString(3)), campaign);
        var actor = CapabilitySnapshot.Actor.player(facts.player(), facts.profile(), level(state.growth().stored()),
                ammunition(state, facts, library.gear()));
        var snapshot = new CapabilitySnapshot(pinned.hash(), facts.profile().hash(), pinned.revision(), state.location(),
                catalog.locations().get(state.location()).tags(), difficulty, List.of(actor));
        return Optional.of(new Facts(player, pinned.revision(), pinned.generation(), snapshot,
                offered.stream().limit(MAX_OPTIONS).map(template -> new EncounterOption(template, HOSTILE_LEVEL)).toList(),
                facts.profile(), facts.player(), library, facts.available(), facts.recipes()));
    }

    /** The campaign row a reading is bound to. */
    private record Pinned(long revision, long generation, String hash) { }

    /**
     * The player's level for the threat heuristic: 1 when the content declares no advancement or the save holds no record. A
     * pack may allow more levels than the heuristic accepts; a level above its bound counts as the bound, so the plan errs
     * towards an easier fight.
     */
    private static int level(ProgressionStore.Stored stored) {
        return stored == null ? CapabilitySnapshot.LEVEL_MIN
                : Math.min(stored.standing().level(), CapabilitySnapshot.LEVEL_MAX);
    }

    /**
     * Units the player can spend for each worn weapon that uses ammunition, 0 when none is left. A worn stack is equipment
     * and not a supply, the rule a fight applies when it reads the stacks an attack may spend.
     */
    private static Map<String, Long> ammunition(LocalActionResolver.Snapshot state, EntryFacts facts,
            Map<String, EncounterGear> gear) {
        var units = new TreeMap<String, Long>();
        for (var attack : EncounterGear.worn(state.worn(), gear, state.skills(), facts.profile()).attacks()) {
            if (attack.ammunition() != null) {
                units.put(attack.ammunition(), state.stacks().stream()
                        .filter(stack -> stack.owner().equals(state.player())
                                && stack.definition().equals(attack.ammunition())
                                && !state.wornInstances().contains(stack.id()))
                        .mapToLong(stack -> stack.quantity()).sum());
            }
        }
        return units;
    }
}
