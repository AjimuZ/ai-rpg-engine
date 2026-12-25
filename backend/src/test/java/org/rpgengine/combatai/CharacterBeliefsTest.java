package org.rpgengine.combatai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TacticContext;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.presentation.SupportedLocale;

/** Which of a character's beliefs become statements for its task (P12.3-B.2); {@code AssistedCombatCommandsTest} reads stored ones. */
class CharacterBeliefsTest {
    /** Only what the character holds true, in the narrative language and within the bounds of a fact, the latest learned first. */
    @Test
    void onlyHeldStatementsInTheNarrativeLanguageAreUsed() {
        var beliefs = new ArrayList<KnowledgeView.HeldBelief>();
        beliefs.add(belief(Stance.KNOWS, "The gate is shut.", "en", 1));
        beliefs.add(belief(Stance.BELIEVES, "The toll was paid.", "en", 3));
        for (Stance unsure : new Stance[] {Stance.RUMORED, Stance.SUSPECTS, Stance.DOUBTS}) {
            beliefs.add(belief(unsure, "Unsure.", "en", 4));
        }
        beliefs.add(belief(Stance.KNOWS, "Il cancello è chiuso.", "it", 5));
        beliefs.add(belief(Stance.KNOWS, null, null, 6));
        beliefs.add(belief(Stance.KNOWS, "x".repeat(PublicFact.MAX_TEXT + 1), "en", 7));
        assertThat(CharacterBeliefs.statements(beliefs, SupportedLocale.EN)).extracting(PublicFact::text)
                .containsExactly("The toll was paid.", "The gate is shut.");
        assertThat(CharacterBeliefs.statements(beliefs, SupportedLocale.IT)).extracting(PublicFact::text)
                .containsExactly("Il cancello è chiuso.");
        assertThat(CharacterBeliefs.statements(beliefs, SupportedLocale.EN).getFirst().id())
                .isEqualTo("belief." + beliefs.get(1).claim().claimId());
    }

    @Test
    void theLatestLearnedBeliefsFillTheTask() {
        var beliefs = IntStream.rangeClosed(1, TacticContext.MAX_BELIEFS + 4)
                .mapToObj(revision -> belief(Stance.KNOWS, "Fact " + revision, "en", revision)).toList();
        assertThat(CharacterBeliefs.statements(beliefs, SupportedLocale.EN)).hasSize(TacticContext.MAX_BELIEFS)
                .extracting(PublicFact::text).startsWith("Fact 20", "Fact 19").endsWith("Fact 5");
    }

    private static KnowledgeView.HeldBelief belief(Stance stance, String statement, String locale, long revision) {
        return new KnowledgeView.HeldBelief(UUID.randomUUID(), new KnowledgeView.ClaimContent(UUID.randomUUID(), "location:gate",
                KnowledgeChange.Predicate.STATEMENT, null, null, null, statement, locale), stance,
                KnowledgeChange.Acquisition.OBSERVED, null, null, revision, 60);
    }
}
