package org.rpgengine.inference.contract;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.TacticCandidates;

/**
 * The disclosure guard of one participant's task in a fight, read from the encounter (P12.3-B.2).
 *
 * <p>Markers of the state come first: the roster ID of every participant the acting one cannot perceive and the campaign actor
 * of every other participant. The caller's own phrases follow until the guard is full, so a campaign with many secrets can
 * never push the state's markers out or make the guard impossible to build.
 */
final class CombatGuards {
    /**
     * Fixed words of the combat contracts' contexts: field names and closed values. A roster ID such as {@code guard} that is
     * part of one of them occurs in every request.
     */
    static final String VOCABULARY = Stream.of(Stream.of("round actor participantId zone actionPoints health healthMax focus "
                    + "focusMax guarding observed relation opponent ally status candidates candidateActionId kind cost attackId "
                    + "targets destinations zoneId beliefs reasonCodes id text speaker name relationToPlayer heard outcome "
                    + "glossary termId rendering avoid properName term true false null"),
            Arrays.stream(TacticCandidates.Kind.values()).map(TacticCandidates.Kind::wire),
            Arrays.stream(EncounterState.Status.values()).map(Enum::name),
            TacticContract.TACTIC_REASONS.stream()).flatMap(words -> words).collect(Collectors.joining(" "));

    /** Static helpers only. */
    private CombatGuards() {
    }

    /**
     * Build the guard of one participant.
     *
     * <p>Two kinds of roster ID are not markers although the participant cannot perceive their owner, because each would match
     * ordinary requests instead of a leak: one shorter than {@link DisclosureGuard#MIN_MARKER}, and one contained in what the
     * request holds anyway, such as {@code raider} beside a visible {@code raider-2}, or {@code guard}. Neither is rendered:
     * the menu and the observations list only perceived participants.
     *
     * @param state the encounter the task's context was read from
     * @param self the acting or speaking participant
     * @param open further identities and names the request legitimately holds
     * @param secrets the caller's own phrases, the most important first; those beyond {@link DisclosureGuard#MAX_MARKERS} in
     *        total are left out
     * @return the guard
     * @throws IllegalArgumentException for a caller's phrase outside the marker bounds
     */
    static DisclosureGuard of(EncounterState state, EncounterState.Combatant self, List<String> open, List<String> secrets) {
        var visible = new ArrayList<String>(open);
        visible.add(VOCABULARY);
        visible.add(self.id());
        visible.addAll(state.space().zones().keySet());
        self.sheet().attacks().forEach(attack -> visible.add(attack.id()));
        state.participants().stream().filter(other -> TacticCandidates.perceives(state.space(), self, other))
                .forEach(other -> visible.add(other.id()));
        String shown = TextChecks.fold(String.join("\n", visible));
        // Folded marker text to marker, so a phrase the state already guards is listed once.
        var markers = new LinkedHashMap<String, String>();
        for (var other : state.participants()) {
            if (other.id().equals(self.id())) {
                continue;
            }
            String id = TextChecks.fold(other.id());
            if (!TacticCandidates.perceives(state.space(), self, other) && id.length() >= DisclosureGuard.MIN_MARKER
                    && !shown.contains(id)) {
                markers.putIfAbsent(id, other.id());
            }
            if (other.actorId() != null) {
                markers.putIfAbsent(TextChecks.fold(other.actorId().toString()), other.actorId().toString());
            }
        }
        for (String secret : secrets) {
            if (markers.size() == DisclosureGuard.MAX_MARKERS) {
                break;
            }
            markers.putIfAbsent(TextChecks.fold(secret), secret);
        }
        return new DisclosureGuard(List.copyOf(markers.values()));
    }

    /**
     * Leave out the beliefs a guard would refuse, so one belief that names something hidden costs that belief and not the task.
     *
     * @param beliefs the character's beliefs, the most useful first
     * @param guard the guard of the same task
     * @param max most beliefs to keep
     * @return the first {@code max} beliefs without a marker, in the same order
     */
    static List<PublicFact> clean(List<PublicFact> beliefs, DisclosureGuard guard, int max) {
        return beliefs.stream().filter(belief -> !guard.leaks(belief.text())).limit(max).toList();
    }
}
