package org.rpgengine.inference.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.rpgengine.inference.contract.ContractFixtures.binding;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.TacticCandidates;
import org.rpgengine.combat.TacticStates;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The guard of a task in a fight (P12.3-B.2): what the state hides is always guarded, however many secrets the caller has, and a
 * roster ID that every request holds anyway is not mistaken for a leak.
 */
class CombatGuardsTest {
    /** A campaign with more secrets than a guard holds keeps the markers of the state and drops the last secrets. */
    @Test
    void theStateComesBeforeTheSecrets() {
        var state = TacticStates.banditDecides();
        var secrets = IntStream.range(0, 300).mapToObj(index -> "withheld phrase " + index).toList();
        var markers = CombatGuards.of(state, state.participant("bandit"), List.of(), secrets).markers();
        assertThat(markers).hasSize(DisclosureGuard.MAX_MARKERS)
                .startsWith(TacticStates.PLAYER_ACTOR.toString(), TacticStates.HIDDEN, "withheld phrase 0")
                .doesNotContain("withheld phrase 254", "scout", "player", "bandit", TacticStates.BANDIT_ACTOR.toString());
        // The same guard serves a reply, whose secrets used to come first.
        assertThat(CombatReplyContext.of(binding(SupportedLocale.EN), state, "bandit", "Brakka", null,
                List.of(new PublicFact("event.1", "Something happens.")), List.of(), List.of(), secrets).guard().markers())
                .isEqualTo(markers);
        // A phrase the state already guards is listed once, whatever its case.
        assertThat(CombatGuards.of(state, state.participant("bandit"), List.of(), List.of("Warden-Sentinel")).markers())
                .containsExactly(TacticStates.PLAYER_ACTOR.toString(), TacticStates.HIDDEN);
    }

    /**
     * A hidden participant whose ID is a word of the contract, a zone, or part of a visible participant's ID would refuse every
     * request; its ID is left out and never rendered, and any other hidden ID stays a marker.
     */
    @Test
    void anIdThatEveryRequestHoldsIsNoMarker() {
        for (String common : List.of("guard", "strike", "actor", "ring", "sling", "scou", "bandi", "fog")) {
            var state = hiding(common);
            assertThat(CombatGuards.of(state, state.participant("bandit"), List.of(), List.of()).markers()).as(common)
                    .containsExactly(TacticStates.PLAYER_ACTOR.toString());
            var menu = TacticCandidates.menu(state);
            assertThat(menu.observed()).as(common).extracting(TacticCandidates.Observed::participantId)
                    .containsExactly("player", "scout");
            assertThat(new TacticContract().render(TacticContext.of(binding(SupportedLocale.EN), state, menu, List.of()), List.of())
                    .instructions()).as(common).contains("\"participantId\":\"bandit\"");
        }
        var state = hiding("scout-2");
        assertThat(CombatGuards.of(state, state.participant("bandit"), List.of(), List.of()).markers()).contains("scout-2");
        // The name the player sees is part of a reply's request.
        var captain = hiding("captain");
        assertThat(CombatGuards.of(captain, captain.participant("bandit"), List.of("Captain Brakka"), List.of()).markers())
                .containsExactly(TacticStates.PLAYER_ACTOR.toString());
    }

    /** Every field name both contexts render is part of the vocabulary, so a new field cannot be forgotten. */
    @Test
    void theVocabularyCoversBothContexts() {
        var state = TacticStates.banditDecides();
        var facts = List.of(new PublicFact("belief.1", "The bridge is watched."));
        var tactic = TacticContract.data(TacticContext.of(binding(SupportedLocale.EN), state, TacticCandidates.menu(state), facts));
        var reply = CombatReplyContract.data(CombatReplyContext.of(binding(SupportedLocale.EN), state, "bandit", "Brakka",
                new PublicFact("event.1", "Stand down."), List.of(new PublicFact("event.2", "Brakka refuses.")), facts,
                ContractFixtures.glossary(SupportedLocale.EN), List.of()));
        var names = new TreeSet<String>();
        names(tactic, names);
        names(reply, names);
        assertThat(names).contains("candidateActionId", "relationToPlayer", "termId");
        assertThat(Set.of(CombatGuards.VOCABULARY.split(" "))).containsAll(names).containsAll(TacticContract.TACTIC_REASONS);
    }

    /** A belief that names something guarded is dropped, the others keep their order and the bound. */
    @Test
    void aBeliefThatNamesSomethingHiddenIsDropped() {
        var guard = new DisclosureGuard(List.of(TacticStates.HIDDEN));
        var beliefs = List.of(new PublicFact("belief.1", "One."), new PublicFact("belief.2", "The WARDEN-sentinel hides."),
                new PublicFact("belief.3", "Two."), new PublicFact("belief.4", "Three."));
        assertThat(CombatGuards.clean(beliefs, guard, 2)).extracting(PublicFact::id).containsExactly("belief.1", "belief.3");
        assertThat(CombatGuards.clean(beliefs, DisclosureGuard.none(), 9)).isEqualTo(beliefs);

        var state = TacticStates.banditDecides();
        var menu = TacticCandidates.menu(state);
        var foreign = new TacticCandidates.Menu(menu.encounterId(), menu.rowVersion(), menu.round(), "nobody", null, menu.zone(),
                menu.actionPoints(), menu.health(), menu.healthMax(), menu.focus(), menu.focusMax(), menu.guarding(),
                menu.observed(), menu.candidates());
        assertThatThrownBy(() -> TacticContext.of(binding(SupportedLocale.EN), state, foreign, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("the menu belongs to another encounter");
    }

    /** The bandit's decision with the participant in the fog under another roster ID. */
    private static EncounterState hiding(String id) {
        var state = TacticStates.banditDecides();
        var roster = new ArrayList<EncounterState.Combatant>();
        for (var one : state.participants()) {
            roster.add(!one.id().equals(TacticStates.HIDDEN) ? one : new EncounterState.Combatant(id, one.ordinal(), one.actorId(),
                    one.side(), one.zone(), one.status(), one.finesse(), one.initiativeModifier(), one.initiative(), one.rank(),
                    one.reactions(), one.rowVersion(), one.health(), one.healthMax(), one.guarding(), one.sheet()));
        }
        return new EncounterState(state.id(), state.rowVersion(), state.phase(), state.round(), state.cursor(),
                state.actionPoints(), state.speechUsed(), state.passages(), state.profile(), state.frozenSpace(),
                state.escapeZones(), state.actions(), state.opening(), state.openingTarget(), state.openingStatus(), roster,
                state.ammunition(), state.effects(), state.effectsApplied());
    }

    /** Collect every field name of a rendered tree. */
    private static void names(Object node, Set<String> into) {
        if (node instanceof Map<?, ?> fields) {
            fields.forEach((name, value) -> {
                into.add((String) name);
                names(value, into);
            });
        } else if (node instanceof List<?> values) {
            values.forEach(value -> names(value, into));
        }
    }
}
