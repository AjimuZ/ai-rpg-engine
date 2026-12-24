package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Read side of the exploration commands {@code MOVE}, {@code WAIT}, {@code SPEAK} and {@code USE_ABILITY}: what the player
 * of one campaign could do now, and whether one such command would be admitted. Like {@link EncounterOffers} it asks the
 * command's own gates — the eligibility of {@link CommandSemantics} and the rules of {@link CommandRules} — rather than a
 * copy of them, so a listed destination or person is one that a submission on the same committed state admits.
 *
 * <p>A destination or person the gates refuse is never named: a blocked route, a secret location and a concealed actor stay
 * unconfirmed, as they do in a refusal. An ability the player has learned is listed even when it cannot be used now, with
 * the reason, because the player already knows it.
 *
 * <p>Nothing here writes, locks, draws or journals. Both methods run in the caller's transaction, which has already
 * authorized the campaign's scope, and describe the revision that transaction sees.
 */
public final class ExplorationOptions {
    /** Most learned abilities listed; a larger set lists the first ones by ID. */
    public static final int MAX_ABILITIES = 64;

    /** Static read helper with no state. */
    private ExplorationOptions() { }

    /**
     * A reachable location.
     *
     * @param destinationId canonical location ID
     * @param travelSeconds in-world seconds the move takes; zero for an instantaneous link
     */
    public record Destination(String destinationId, long travelSeconds) { }

    /**
     * An actor the player perceives, or the player itself.
     *
     * @param actorId actor identity
     * @param name display name
     */
    public record Person(UUID actorId, String name) { }

    /**
     * One declared, non-zero cost of an ability.
     *
     * @param resourceKey resource key of the ability's own pack
     * @param amount units charged
     */
    public record Cost(String resourceKey, int amount) { }

    /**
     * A learned ability.
     *
     * @param abilityId canonical ability ID
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets of a {@code multiple} ability
     * @param costs costs by resource key order
     * @param blocked why it cannot be used now whoever is present, or null when it can: the refusal of a use on the player
     *        alone, so a missing target never blocks it
     */
    public record Ability(String abilityId, String targetPolicy, int maxTargets, List<Cost> costs,
            OperationAdmissionFailure.Kind blocked) {
        /** Freeze the costs. */
        public Ability {
            costs = List.copyOf(costs);
        }
    }

    /**
     * What the player could do.
     *
     * @param self the acting player
     * @param location the player's current location ID, or null when the save records none
     * @param destinations locations one move reaches, by ID
     * @param people co-present actors the player perceives, by identity; empty when they cannot be decided safely
     * @param abilities learned abilities the pinned content still defines, by ID, at most {@link #MAX_ABILITIES}
     * @param maxWaitSeconds longest legal wait, or 0 when the world clock has reached its end
     */
    public record Options(Person self, String location, List<Destination> destinations, List<Person> people,
            List<Ability> abilities, long maxWaitSeconds) {
        /** Freeze the lists. */
        public Options {
            destinations = List.copyOf(destinations);
            people = List.copyOf(people);
            abilities = List.copyOf(abilities);
        }
    }

    /**
     * Result of {@link #read}; exactly one component is present.
     *
     * @param options what the player could do
     * @param unavailable why nothing can be offered: the player may not act in exploration now, or the pinned content that
     *        names places and abilities is unavailable
     */
    public record Reading(Options options, OperationAdmissionFailure.Kind unavailable) {
        /** Require exactly one component. */
        public Reading {
            if ((options == null) == (unavailable == null)) {
                throw new IllegalArgumentException("a reading holds either options or the reason there are none");
            }
        }
    }

    /**
     * List what the campaign's player could do now.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @param content the campaign's pinned catalog, loaded before the caller's transaction by
     *        {@link CommandRuleCatalogs#pinned}
     * @return the options, or why there are none
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Reading read(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        if (content.paused()) {
            return new Reading(null, OperationAdmissionFailure.Kind.DEPENDENCIES_MISSING);
        }
        var explorer = CommandSemantics.exploration(jdbc, campaign);
        if (explorer.refusal() != null) {
            return new Reading(null, explorer.refusal());
        }
        CommandRuleCatalog catalog;
        try {
            catalog = content.require(jdbc.queryForObject("select content_revision_id from campaign where id = ?",
                    UUID.class, campaign));
        } catch (OperationAdmissionFailure unusable) {
            // Speech and waiting may still be admitted without definitions, but nothing could be named safely.
            return new Reading(null, unusable.kind());
        }
        UUID player = explorer.player();
        var row = jdbc.queryForObject("select display_name, location_id from actor where campaign_id = ? and id = ?",
                (result, index) -> new String[] {result.getString(1), result.getString(2)}, campaign, player);
        String location = row[1];
        return new Reading(new Options(new Person(player, row[0]), location,
                destinations(jdbc, campaign, player, content, catalog, location), people(jdbc, campaign, player, content),
                abilities(jdbc, campaign, player, content, catalog), longestWait(jdbc, campaign)), null);
    }

    /**
     * Whether one exploration command would be admitted on the state the caller's transaction sees. It checks eligibility and
     * the command's rules, not the request identity, the expected revision or the campaign's lease, which belong to admission.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @param content the campaign's pinned catalog, as for {@link #read}
     * @param command a non-tactical command
     * @return the category admission would refuse it with, or empty when it would be admitted
     * @throws IllegalArgumentException for a tactical command, which belongs to a fight
     */
    public static Optional<OperationAdmissionFailure.Kind> refusal(JdbcTemplate jdbc, UUID campaign,
            CommandRuleCatalogs.Content content, TypedCommand command) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        if (Objects.requireNonNull(command, "command") instanceof TypedCommand.Tactical) {
            throw new IllegalArgumentException("a tactical command is not an exploration option");
        }
        if (content.paused()) {
            return Optional.of(OperationAdmissionFailure.Kind.DEPENDENCIES_MISSING);
        }
        var explorer = CommandSemantics.exploration(jdbc, campaign);
        return explorer.refusal() != null ? Optional.of(explorer.refusal())
                : gate(jdbc, campaign, explorer.player(), content, command);
    }

    /** Ask the admission rules themselves, for a player whose eligibility was already checked. */
    private static Optional<OperationAdmissionFailure.Kind> gate(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, TypedCommand command) {
        try {
            CommandRules.require(jdbc, campaign, player, command, content);
            return Optional.empty();
        } catch (OperationAdmissionFailure refused) {
            return Optional.of(refused.kind());
        }
    }

    /** Locations an authored link reaches and the move rule admits; a refused one is left out without a reason. */
    private static List<Destination> destinations(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, CommandRuleCatalog catalog, String location) {
        var origin = location == null ? null : catalog.locations().get(location);
        if (origin == null) {
            return List.of();
        }
        var reachable = new ArrayList<Destination>();
        for (String link : new TreeSet<>(origin.accessibleLinks())) {
            if (gate(jdbc, campaign, player, content, new TypedCommand.Move(link)).isEmpty()) {
                reachable.add(new Destination(link, origin.travelSeconds(link)));
            }
        }
        return reachable;
    }

    /** Names of the co-present actors the player perceives, by the rule that also decides who can be spoken to. */
    private static List<Person> people(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content) {
        var perceived = CommandRules.perceived(jdbc, campaign, player, content);
        if (perceived == null || perceived.actors().isEmpty()) {
            return List.of();
        }
        var names = new HashMap<UUID, String>();
        jdbc.query("select id, display_name from actor where campaign_id = ? and location_id = ?",
                row -> { names.put(row.getObject(1, UUID.class), row.getString(2)); }, campaign, perceived.location());
        return perceived.actors().stream().map(actor -> new Person(actor, names.get(actor))).toList();
    }

    /**
     * Learned abilities with their costs and, for one that cannot be used, the reason. The probe names the player as the only
     * target: the player always perceives itself, so what remains is the ability's own prerequisites, costs and effects.
     */
    private static List<Ability> abilities(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content, CommandRuleCatalog catalog) {
        // Byte order, so the list does not depend on the database's collation.
        var learned = jdbc.queryForList("select definition_id from learned_ability where campaign_id = ? and actor_id = ? "
                + "order by definition_id collate \"C\" limit ?", String.class, campaign, player, MAX_ABILITIES);
        var listed = new ArrayList<Ability>();
        for (String id : learned) {
            var ability = catalog.abilities().get(id);
            if (ability == null) {
                continue;
            }
            var costs = new ArrayList<Cost>();
            new TreeMap<>(ability.costs()).forEach((key, amount) -> {
                if (amount > 0) {
                    costs.add(new Cost(key, amount));
                }
            });
            List<UUID> probe = ability.targetPolicy().equals("self") ? List.of() : List.of(player);
            listed.add(new Ability(id, ability.targetPolicy(), ability.maxTargets(), costs,
                    gate(jdbc, campaign, player, content, new TypedCommand.UseAbility(id, probe)).orElse(null)));
        }
        return listed;
    }

    /** The wait rule's limit, shortened to what is left of the bounded world clock. */
    private static long longestWait(JdbcTemplate jdbc, UUID campaign) {
        long now = Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?",
                Long.class, campaign));
        return Math.max(0, Math.min(WorldClock.MAX_WAIT_SECONDS, WorldClock.END_SECONDS - now));
    }
}
