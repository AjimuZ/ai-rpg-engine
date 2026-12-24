package org.rpgengine.inference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** An offer never suggests an effort that it does not list, and a backend may leave its efforts out. */
class ModelOfferTest {
    @Test
    void aBackendThatNamesNoEffortsStillOffersItsModel() {
        var offer = new ModelOffer("model-a", List.of(), null);
        assertThat(offer.efforts()).isEmpty();
        assertThat(offer.defaultEffort()).isNull();
        assertThat(new ModelOffer("model-a", List.of("low"), null).defaultEffort()).isNull();
    }

    @Test
    void aDefaultThatIsNotListedAndABlankModelAreRefused() {
        assertThatThrownBy(() -> new ModelOffer("model-a", List.of("low"), "high")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelOffer("model-a", List.of(), "low")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelOffer(" ", List.of(), null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theEffortsAreCopiedInOrder() {
        List<String> efforts = new ArrayList<>(List.of("none", "high", "low"));
        var offer = new ModelOffer("model-a", efforts, "high");
        efforts.clear();
        assertThat(offer.efforts()).containsExactly("none", "high", "low");
    }
}
