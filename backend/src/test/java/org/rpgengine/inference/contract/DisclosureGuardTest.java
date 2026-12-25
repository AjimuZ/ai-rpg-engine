package org.rpgengine.inference.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A guard keeps what the player does not know and lets the player's own words through. */
class DisclosureGuardTest {
    private static final String KEY = "The warden hides a key.";
    private static final String FORD = "The ford is mined.";

    /** Words the player typed leave the guard, whatever their case and spacing; the other phrases stay and still match. */
    @Test
    void whatThePlayerWroteIsNoLeak() {
        var guard = new DisclosureGuard(List.of(KEY, FORD)).without("I tell her: the  WARDEN\nhides a key. Then I leave.");
        assertThat(guard.markers()).containsExactly(FORD);
        assertThat(guard.leaks("Beware, the ford is  mined.")).isTrue();
        assertThat(guard.leaks("Yes, the warden hides a key.")).isFalse();
    }

    /** Part of a phrase does not let the whole phrase through. */
    @Test
    void aFragmentLetsNothingThrough() {
        var guard = new DisclosureGuard(List.of(KEY, FORD));
        assertThat(guard.without("Where is the key?")).isEqualTo(guard);
        assertThat(guard.without(KEY + " " + FORD)).isEqualTo(DisclosureGuard.none());
        assertThatThrownBy(() -> guard.without(null)).isInstanceOf(NullPointerException.class);
    }
}
