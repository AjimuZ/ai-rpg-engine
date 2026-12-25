package org.rpgengine.narration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.narration.PersonalMemory.Candidate;
import org.rpgengine.narration.PersonalMemory.Memory;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Episodes.Role;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of which of their own memories a person answers with and how these are worded (P22.6-C, ADR 0082). Whose memories are
 * read is proven on a real campaign by {@code CharacterReplyInPlayTest}.
 */
class PersonalMemoryTest {
    /** The first meeting is never crowded out; of the other pinned memories the newest are told. */
    @Test
    void theFirstMeetingIsAlwaysRemembered() {
        var pinned = IntStream.rangeClosed(1, 9).mapToObj(revision -> memory(revision, true, false, false, 0, 0)).toList();
        assertEquals(List.of(1L, 9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L), revisions(PersonalMemory.choose(pinned)));
        var many = new ArrayList<>(pinned);
        IntStream.rangeClosed(10, 20).forEach(revision -> many.add(memory(revision, false, true, true, 0, 1)));
        assertEquals(List.of(1L, 9L, 8L, 7L, 6L, 5L, 20L, 19L, 18L, 17L), revisions(PersonalMemory.choose(many)));
        assertEquals(List.of(), PersonalMemory.choose(List.of()));
    }

    /** What was just said counts most, then the place and the people, then how long ago it was. */
    @Test
    void wordsCountMoreThanThePlaceAndThePlaceMoreThanAge() {
        assertEquals(List.of(1L, 3L, 4L, 5L), revisions(PersonalMemory.choose(List.of(
                memory(1, false, false, false, 60, 2.5),
                memory(2, false, false, false, 1, 0),
                memory(3, false, true, true, 30, 0),
                memory(4, false, true, false, 30, 0),
                memory(5, false, false, false, 0, 0)))));
        // Without a shared word nothing is divided by nothing, and the newest of equal ones comes first.
        assertEquals(List.of(3L, 2L, 1L), revisions(PersonalMemory.choose(List.of(memory(1, false, false, false, 2, 0),
                memory(2, false, false, false, 2, 0), memory(3, false, false, false, 2, 0)))));
    }

    /** Memories are told in the order they happened, with the place, how the person comes to them and what they said then. */
    @Test
    void wordsAMemoryInTheLanguageOfTheAnswer() {
        var memories = List.of(
                new Memory(9, 3, null, Role.TOLD, false, "The time is over.", null, null),
                new Memory(4, 1, new Text("Old mill", SupportedLocale.EN), Role.TARGET, true, "Aria says to Mara: \"Good evening.\"",
                        "Close the door.", SupportedLocale.EN),
                new Memory(6, 2, null, Role.WITNESS, false, "Aria waits.", null, null));
        assertEquals(List.of(
                "memory.1|Memory of day 1 (Old mill): Aria says to Mara: \"Good evening.\" Mara: “Close the door.”",
                "memory.2|Memory of day 2: Aria waits. Mara stood by. Aria did not notice, and does not know.",
                "memory.3|Memory of day 3: The time is over. Mara was elsewhere and learned of it."),
                told(PersonalMemory.facts(memories, "Mara", "Aria", false, false, SupportedLocale.EN)));
        var italian = told(PersonalMemory.facts(memories, "Mara", "Aria", true, false, SupportedLocale.IT));
        assertEquals("memory.2|Ricordo del giorno 2: Aria waits. Mara era sul posto. Aria non lo ha notato e non lo sa.",
                italian.get(1));
        assertEquals("memory.more|Mara ha con Aria altri ricordi che non compaiono qui.", italian.getLast());
        assertTrue(italian.getFirst().startsWith("memory.1|Ricordo del giorno 1 (Old mill" + SceneCard.foreign(
                new Text("Old mill", SupportedLocale.EN), SupportedLocale.IT) + "): "), italian.getFirst());
    }

    /** That there was no earlier meeting is said only when nothing else tells of one and nothing was left out. */
    @Test
    void saysWhetherThereIsAnythingElse() {
        assertEquals(List.of("memory.none|Before these words Mara has no memory of Aria."),
                told(PersonalMemory.facts(List.of(), "Mara", "Aria", false, false, SupportedLocale.EN)));
        assertEquals(List.of(), PersonalMemory.facts(List.of(), "Mara", "Aria", false, true, SupportedLocale.EN));
        assertEquals(List.of("memory.more|Mara has other memories of Aria that are not listed here."),
                told(PersonalMemory.facts(List.of(), "Mara", "Aria", true, false, SupportedLocale.EN)));
    }

    /** What does not fit is left out, the least important first, and the person knows that there is more. */
    @Test
    void staysWithinItsSize() {
        var endless = "é".repeat(400);
        var memories = IntStream.rangeClosed(1, 10).mapToObj(revision -> new Memory(revision, 1, null, Role.TARGET, true, endless,
                "è".repeat(200), SupportedLocale.EN)).toList();
        var facts = PersonalMemory.facts(memories, "Mara", "Aria", false, false, SupportedLocale.EN);
        assertEquals("memory.more", facts.getLast().id());
        assertTrue(facts.size() > 1 && facts.size() < 11, told(facts).toString());
        assertTrue(facts.stream().mapToInt(fact -> (fact.id() + fact.text()).getBytes(StandardCharsets.UTF_8).length).sum()
                <= PersonalMemory.MAX_BYTES);
    }

    private static Candidate memory(long revision, boolean pinned, boolean here, boolean with, long days, double worth) {
        return new Candidate(new UUID(0, revision), revision, pinned, here, with, days, worth);
    }

    private static List<Long> revisions(List<Candidate> chosen) {
        return chosen.stream().map(Candidate::revision).toList();
    }

    private static List<String> told(List<PublicFact> facts) {
        return facts.stream().map(fact -> fact.id() + "|" + fact.text()).toList();
    }
}
