package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.combat.CombatAbility;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.combat.FrozenEncounter;
import org.rpgengine.rules.CombatProfile;

/**
 * What an encounter entry freezes about the player, derived from one snapshot and the pinned catalog (P13.2-C.2). Entry
 * ({@code ENGAGE}) and encounter planning both derive it here, so a prepared fight and an entered one never read the player
 * differently.
 *
 * <p>Pure: the same snapshot, catalog and pack always give the same facts.
 *
 * @param profile resolved combat profile of the template's pack
 * @param player the player's committed facts
 * @param available conditions the pack's creative profile lets a draft apply or remove, which a fight must freeze because it
 *        never reads the pack again (P15.4-B); empty without a creative profile
 * @param recipes the player's learned recipes as abilities, each previewed again against the pack's creative profile
 */
record EntryFacts(CombatProfile profile, FrozenEncounter.PlayerFacts player, Set<String> available,
        List<CombatAbility> recipes) {
    /** Require the profile and the player; copy the collections. */
    EntryFacts {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(player, "player");
        available = Set.copyOf(available);
        recipes = List.copyOf(recipes);
    }

    /**
     * Derive the facts for a fight of one pack.
     *
     * @param snapshot the player's detached committed facts
     * @param catalog the campaign's pinned rule facts
     * @param pack pack of the encounter template, which the entry gate proved is the player's vocabulary
     * @return the facts entry freezes with
     * @throws IllegalStateException when the player has no Health pool, which the entry gate excludes
     */
    static EntryFacts of(LocalActionResolver.Snapshot snapshot, CommandRuleCatalog catalog, String pack) {
        var profile = catalog.combat().profiles().get(pack);
        var pools = snapshot.pools().getOrDefault(snapshot.player(), Map.of());
        var health = pools.get(profile.health());
        if (health == null) {
            throw new IllegalStateException("validated entry has no Health pool");
        }
        var focus = profile.focus() == null ? null : pools.get(profile.focus());
        var player = new FrozenEncounter.PlayerFacts(snapshot.player(), snapshot.attributes(),
                new FrozenEncounter.Pool(health.current(), health.maximum()),
                focus == null ? null : new FrozenEncounter.Pool(focus.current(), focus.maximum()), snapshot.worn(),
                snapshot.conditions(), snapshot.skills(), snapshot.learned());
        var creative = catalog.creative().get(pack);
        return new EntryFacts(profile, player, creative == null ? Set.of() : creative.effects(), LearnedRecipes.frozen(
                creative, snapshot.recipes(), catalog.combat().library().effects(), snapshot.learned()));
    }

    /**
     * Freeze an encounter with these facts.
     *
     * @param id encounter identity
     * @param template validated template of the pack these facts were derived for
     * @param openingStrike hostile participant attacked by the entering action, or null
     * @param library the content's combat forms
     * @return the frozen encounter
     * @throws IllegalStateException when the facts cannot be frozen under the profile or the opening is not lawful, which the
     *         entry gate excludes
     */
    FrozenEncounter freeze(UUID id, EncounterTemplate template, String openingStrike, FrozenEncounter.Library library) {
        return FrozenEncounter.freeze(id, template, profile, player, openingStrike, library, available, recipes);
    }
}
