package org.rpgengine.intent;

import java.util.Map;

import org.rpgengine.commands.TypedCommand;

/**
 * The short names one interpretation uses for content definitions. A definition of a dependency pack has an identity such as
 * {@code pack#thing}, which is no valid contract reference, so every place is called {@code d1}, {@code d2} and so on and every
 * ability {@code a1}, {@code a2}. People keep their identity, which is a valid reference already.
 *
 * @param destinations canonical location IDs by alias
 * @param abilities canonical ability IDs by alias
 */
record IntentAliases(Map<String, String> destinations, Map<String, String> abilities) {
    /** Freeze the names. */
    IntentAliases {
        destinations = Map.copyOf(destinations);
        abilities = Map.copyOf(abilities);
    }

    /**
     * Put the canonical identities back into a proposal.
     *
     * @param proposed a command the contract accepted for the context these aliases belong to
     * @return the same command with canonical identities
     * @throws IllegalStateException for a command or an alias the contract cannot have accepted
     */
    TypedCommand restore(TypedCommand proposed) {
        return switch (proposed) {
            case TypedCommand.Move move -> new TypedCommand.Move(known(destinations, move.destinationId()));
            case TypedCommand.UseAbility use -> new TypedCommand.UseAbility(known(abilities, use.abilityId()), use.targetActorIds());
            case TypedCommand.Wait wait -> wait;
            case TypedCommand.Speak speak -> speak;
            default -> throw new IllegalStateException("not an interpretable command");
        };
    }

    private static String known(Map<String, String> names, String alias) {
        String id = names.get(alias);
        if (id == null) {
            throw new IllegalStateException("an alias of another context");
        }
        return id;
    }
}
