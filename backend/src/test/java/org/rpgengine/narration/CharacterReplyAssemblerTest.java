package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.rpgengine.inference.contract.CharacterStance;
import org.rpgengine.narration.CommittedOperation.Event;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pure proof of when an operation is a line to one person, and of how that person can meet it (P22.6-C, ADR 0082). What the person is
 * given is proven on a real campaign by {@code CharacterReplyInPlayTest}.
 */
class CharacterReplyAssemblerTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PLAYER = new UUID(0, 1);
    private static final UUID MARA = new UUID(0, 2);
    private static final UUID TULLO = new UUID(0, 3);
    private static final Event SPOKEN = event("SPEECH_DELIVERED", Map.of("speakerActorId", PLAYER, "recipientActorId", MARA));

    /** The person answers their own line and what they themselves tell or are promised in it. */
    @Test
    void aLineAndWhatItDoesBetweenTheTwo() {
        for (var event : List.of(
                event("NAME_LEARNED", Map.of("actorId", PLAYER, "personActorId", MARA)),
                event("NAME_LEARNED", Map.of("actorId", PLAYER, "personActorId", TULLO, "informantActorId", MARA)),
                event("FACT_LEARNED", Map.of("actorId", PLAYER, "informantActorId", MARA)),
                event("RUMOR_HEARD", Map.of("actorId", PLAYER, "informantActorId", MARA)),
                event("BOND_DEEPENED", Map.of("actorId", PLAYER, "counterpartyActorId", MARA)),
                event("PROMISE_MADE", Map.of("debtorActorId", PLAYER, "creditorActorId", MARA)),
                event("PROMISE_BROKEN", Map.of("debtorActorId", MARA, "creditorActorId", PLAYER)))) {
            assertEquals(MARA, addressed(SPOKEN, event), event.type());
        }
        assertEquals(MARA, addressed(SPOKEN));
    }

    /** Anything else that happens, and anything that concerns somebody else, is told by the narrator. */
    @Test
    void anythingElseBelongsToTheNarrator() {
        for (var event : List.of(
                event("QUEST_ACCEPTED", Map.of("actorId", PLAYER)),
                event("LIFE_CHANGED", Map.of("subjectActorId", MARA)),
                event("NAME_LEARNED", Map.of("actorId", PLAYER, "personActorId", TULLO)),
                event("NAME_LEARNED", Map.of("actorId", PLAYER, "personActorId", MARA, "informantActorId", TULLO)),
                event("FACT_LEARNED", Map.of("actorId", PLAYER, "informantActorId", TULLO)),
                event("BOND_DEEPENED", Map.of("actorId", PLAYER, "counterpartyActorId", TULLO)),
                event("PROMISE_BROKEN", Map.of("debtorActorId", PLAYER, "creditorActorId", TULLO)),
                event("PROMISE_KEPT", Map.of("debtorActorId", TULLO, "creditorActorId", MARA)),
                event("SPEECH_DELIVERED", Map.of("speakerActorId", PLAYER, "recipientActorId", TULLO)))) {
            assertNull(addressed(SPOKEN, event), event.type());
        }
        assertNull(addressed(event("SPEECH_DELIVERED", Map.of("speakerActorId", MARA, "recipientActorId", PLAYER))));
        assertNull(addressed(event("SPEECH_DELIVERED", Map.of("speakerActorId", PLAYER, "recipientActorId", PLAYER))));
        assertNull(addressed(event("TIME_PASSED", Map.of("actorId", PLAYER))));
    }

    /** The bond and the last deed add up, and either can cancel the other. */
    @ParameterizedTest
    @CsvSource({"1,0,WARM PLAIN", "0,1,WARM PLAIN", "1,1,WARM PLAIN", "0,0,PLAIN GUARDED", "1,-1,PLAIN GUARDED", "-1,1,PLAIN GUARDED",
            "-1,0,COLD GUARDED", "0,-1,COLD GUARDED", "-1,-1,COLD GUARDED"})
    void theBondAndTheLastDeedDecideTheStances(int leaning, int deed, String expected) {
        var names = new ArrayList<>(List.of(expected.split(" ")));
        assertEquals(names, CharacterReplyAssembler.stances(leaning, deed, false).stream().map(CharacterStance::name).toList());
        names.add("REFUSING");
        assertEquals(names, CharacterReplyAssembler.stances(leaning, deed, true).stream().map(CharacterStance::name).toList());
    }

    private static UUID addressed(Event... events) {
        return CharacterReplyAssembler.addressed(List.of(events), PLAYER);
    }

    private static Event event(String type, Map<String, UUID> people) {
        var payload = JSON.createObjectNode();
        people.forEach((field, person) -> payload.put(field, person.toString()));
        return new Event(1, type, 1, payload);
    }
}
