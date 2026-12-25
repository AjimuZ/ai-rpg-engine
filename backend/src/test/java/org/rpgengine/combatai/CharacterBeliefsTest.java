package org.rpgengine.combatai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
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

    /** A character voices what both hold true, common knowledge included, and nothing only one of them holds. */
    @Test
    void onlyWhatThePlayerHoldsTooIsVoiced() {
        var both = belief(Stance.KNOWS, "The gate is shut.", "en", 1);
        var secret = belief(Stance.KNOWS, "The captain is a spy.", "en", 2);
        var doubted = belief(Stance.BELIEVES, "The well is poisoned.", "en", 3);
        var common = new KnowledgeView.CommonClaim(belief(Stance.KNOWS, "The fair is tomorrow.", "en", 0).claim(), 4);
        var disputed = new KnowledgeView.CommonClaim(belief(Stance.KNOWS, "The mayor is honest.", "en", 0).claim(), 5);
        var speaker = audience(List.of(both, secret, doubted), List.of(common, disputed));
        var player = audience(List.of(again(both, Stance.BELIEVES), again(doubted, Stance.DOUBTS),
                new KnowledgeView.HeldBelief(UUID.randomUUID(), disputed.claim(), Stance.DOUBTS,
                        KnowledgeChange.Acquisition.OBSERVED, null, null, 6, 60),
                belief(Stance.KNOWS, "The key is in my boot.", "en", 7)), List.of(common));
        assertThat(CharacterBeliefs.shared(speaker, player, SupportedLocale.EN)).extracting(PublicFact::text)
                .containsExactly("The fair is tomorrow.", "The gate is shut.");
        assertThat(CharacterBeliefs.shared(speaker, player, SupportedLocale.IT)).isEmpty();
    }

    private static KnowledgeView.Audience audience(List<KnowledgeView.HeldBelief> beliefs, List<KnowledgeView.CommonClaim> common) {
        return new KnowledgeView.Audience(new UUID(0, 1), UUID.randomUUID(), 9, 60, null, beliefs, common, List.of(), List.of());
    }

    /** Another holder's belief about the same claim. */
    private static KnowledgeView.HeldBelief again(KnowledgeView.HeldBelief belief, Stance stance) {
        return new KnowledgeView.HeldBelief(UUID.randomUUID(), belief.claim(), stance, belief.acquisition(), null, null,
                belief.learnedRevision(), 60);
    }

    private static KnowledgeView.HeldBelief belief(Stance stance, String statement, String locale, long revision) {
        return new KnowledgeView.HeldBelief(UUID.randomUUID(), new KnowledgeView.ClaimContent(UUID.randomUUID(), "location:gate",
                KnowledgeChange.Predicate.STATEMENT, null, null, null, statement, locale), stance,
                KnowledgeChange.Acquisition.OBSERVED, null, null, revision, 60);
    }
}
