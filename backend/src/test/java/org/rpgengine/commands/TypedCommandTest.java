package org.rpgengine.commands;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.world.RomanceRules;

import static org.junit.jupiter.api.Assertions.*;

/** Pure rejection corpus for the closed intention vocabulary and immutable hash evidence. */
class TypedCommandTest {
    /** Construct the stateless contract fixture. */
    TypedCommandTest() { }

    /** All supported intentions round-trip without changing the existing canonical identity. */
    @Test
    void supportedIntentionsRoundTripAndPreserveExactText() {
        for (TypedCommand command : List.of(new TypedCommand.Move("harbor:door"), new TypedCommand.Wait(86_400),
                new TypedCommand.Speak(UUID.randomUUID(), "  È qui? 😀\n"), new TypedCommand.UseAbility("steady", List.of()),
                new TypedCommand.Speak(UUID.randomUUID(), "Who moved the stones?", "stones"),
                new TypedCommand.Speak(UUID.randomUUID(), "You have my word.", null, new TypedCommand.Promise(Kept.WORD, null, null)),
                new TypedCommand.Speak(UUID.randomUUID(), "I will be back.", null, new TypedCommand.Promise(Kept.RETURN, null, 60L)),
                new TypedCommand.Speak(UUID.randomUUID(), "I will find it.", null,
                        new TypedCommand.Promise(Kept.QUEST, "dep#survey", 2_592_000L)),
                new TypedCommand.KeepPromise(UUID.randomUUID()), new TypedCommand.ReleasePromise(UUID.randomUUID()),
                new TypedCommand.AskRomance(UUID.randomUUID(), RomanceRules.Step.COURTING), new TypedCommand.EndRomance(UUID.randomUUID()),
                new TypedCommand.UseAbility("dep#mend", List.of(UUID.randomUUID(), UUID.randomUUID())),
                new TypedCommand.UseItem(UUID.randomUUID(), List.of()),
                new TypedCommand.UseItem(UUID.randomUUID(), List.of(UUID.randomUUID(), UUID.randomUUID())),
                new TypedCommand.EquipItem(UUID.randomUUID()), new TypedCommand.UnequipItem(UUID.randomUUID()),
                new TypedCommand.TransferItem(UUID.randomUUID(), UUID.randomUUID(), 9999),
                new TypedCommand.TradeItems(UUID.randomUUID(),
                        List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 2),
                                new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1)),
                        List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 5))),
                new TypedCommand.BuyItems(UUID.randomUUID(), List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 3),
                        new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1))),
                new TypedCommand.SellItems(UUID.randomUUID(), List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 9999))),
                new TypedCommand.AcceptQuest("survey"), new TypedCommand.SuspendQuest("dep#survey"),
                new TypedCommand.ResumeQuest("quest.main:1"), new TypedCommand.Rest("night"),
                new TypedCommand.DoActivity("sweep"), new TypedCommand.DoActivity("dep#sweep"),
                new TypedCommand.ChooseMoment("gate", "light"), new TypedCommand.ChooseMoment("dep#gate", "light"),
                new TypedCommand.ContestStep(UUID.randomUUID(), "toll", "ask"),
                new TypedCommand.Engage("trail-ambush", null), new TypedCommand.Engage("dep#ambush", "raider"),
                new TypedCommand.Engage("dep#ambush", null, UUID.randomUUID()))) {
            byte[] canonical = CommandCanonicalForm.encode(command.type(), 3, command.payload(), 32_768);
            assertEquals(command, TypedCommand.decode(canonical));
            assertThrows(UnsupportedOperationException.class, () -> command.payload().put("patch", "bad"));
            var intent = CommandIntent.from(UUID.randomUUID(),
                    new OperationAdmissionService.Command("request", 3, command.type(), command.payload()));
            assertEquals(CommandCanonicalForm.sha256(canonical), intent.payloadHash());
        }
    }

    /**
     * The equivalent-attempt payload ignores target order, which cannot change resolution, while the
     * hashed payload keeps it; other intentions use their exact payload (P07.5 reroll policy).
     */
    @Test
    void attemptPayloadNormalizesOnlyOrderInsensitiveFields() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID second = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        var forward = new TypedCommand.UseAbility("mend", List.of(first, second));
        var reversed = new TypedCommand.UseAbility("mend", List.of(second, first));
        assertNotEquals(forward.payload(), reversed.payload());
        assertEquals(forward.attemptPayload(), reversed.attemptPayload());
        assertEquals(List.of(first.toString(), second.toString()), reversed.attemptPayload().get("targetActorIds"));
        assertNotEquals(forward.attemptPayload(), new TypedCommand.UseAbility("mend", List.of(first)).attemptPayload());
        for (TypedCommand command : List.of(new TypedCommand.Move("door"), new TypedCommand.Wait(5),
                new TypedCommand.Speak(first, " Exact  text "))) {
            assertEquals(command.payload(), command.attemptPayload());
        }
    }

    /**
     * A promise is a closed member of the speech: what keeps it, the quest exactly when that is one, and a time of a minute to thirty
     * days. It is never null, never beside a topic, and its words are short enough to be repeated whole when it ends.
     */
    @Test
    void decodesAPromiseExactly() {
        String person = UUID.randomUUID().toString();
        for (Object promise : List.of("word", Map.of(), Map.of("kept", "WORD"), Map.of("kept", "gift"), Map.of("kept", 1),
                Map.of("kept", "meeting"), Map.of("kept", "debt"),
                Map.of("kept", "word", "questId", "survey"), Map.of("kept", "return", "questId", "survey"), Map.of("kept", "quest"),
                Map.of("kept", "quest", "questId", " "), Map.of("kept", "quest", "questId", "q".repeat(257)),
                Map.of("kept", "word", "dueInSeconds", 59), Map.of("kept", "word", "dueInSeconds", 2_592_001),
                Map.of("kept", "word", "dueInSeconds", "60"), Map.of("kept", "word", "dueInSeconds", new BigDecimal("60.0")),
                Map.of("kept", "word", "dueInSeconds", new java.math.BigInteger("9223372036854775808")),
                Map.of("kept", "word", "status", "FULFILLED"), Map.of("kept", "word", "creditorActorId", person))) {
            assertInvalid("SPEAK", Map.of("recipientActorId", person, "text", "You have my word.", "promise", promise));
        }
        var absent = new java.util.HashMap<String, Object>(Map.of("recipientActorId", person, "text", "You have my word."));
        absent.put("promise", null);
        assertInvalid("SPEAK", absent);
        assertInvalid("SPEAK", Map.of("recipientActorId", person, "text", "Word.", "topicId", "stones", "promise", Map.of("kept", "word")));
        assertInvalid("SPEAK", Map.of("recipientActorId", person, "text", "x".repeat(501), "promise", Map.of("kept", "word")));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Promise(null, null, null));
        for (String type : List.of("KEEP_PROMISE", "RELEASE_PROMISE")) {
            assertTrue(TypedCommand.registered(type), type);
            assertInvalid(type, Map.of());
            assertInvalid(type, Map.of("commitmentId", "none"));
            assertInvalid(type, Map.of("commitmentId", person, "status", "FULFILLED"));
        }
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.KeepPromise(null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ReleasePromise(null));
    }

    /** A question about a romance names the person and one known step, and an ending the person alone (P22.7-D). */
    @Test
    void rejectsMalformedRomance() {
        String person = UUID.randomUUID().toString();
        assertTrue(TypedCommand.registered("ASK_ROMANCE") && TypedCommand.registered("END_ROMANCE"));
        assertInvalid("ASK_ROMANCE", Map.of("personActorId", person));
        assertInvalid("ASK_ROMANCE", Map.of("personActorId", "none", "step", "courting"));
        for (String step : List.of("", "COURTING", "married", "ended")) {
            assertInvalid("ASK_ROMANCE", Map.of("personActorId", person, "step", step));
        }
        assertInvalid("ASK_ROMANCE", Map.of("personActorId", person, "step", "courting", "answer", "yes"));
        assertInvalid("END_ROMANCE", Map.of());
        assertInvalid("END_ROMANCE", Map.of("personActorId", person, "step", "courting"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.AskRomance(null, RomanceRules.Step.COURTING));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.EndRomance(null));
    }

    /** Effect, batch, administrative and not-yet-supported action types cannot masquerade as player intentions. */
    @ParameterizedTest
    @ValueSource(strings = {"PATCH", "SET_FIELD", "UPDATE", "BATCH", "ADMIN_CORRECTION", "DROP_ITEM", "BUY_ITEM",
            "CRAFT_ITEM", "ATTACK", "FREE_TEXT", "UNKNOWN"})
    void rejectsUnregisteredCommands(String type) {
        assertInvalid(type, Map.of());
    }

    /** Extra keys at any level, effect deltas and type coercion all fail instead of applying a valid subset. */
    @Test
    void rejectsPatchesAndMalformedPayloads() {
        for (Map<String, Object> payload : List.<Map<String, Object>>of(Map.of(), Map.of("destinationId", 1),
                Map.of("destinationId", "door", "patch", Map.of("resources", Map.of("hp", 100))),
                Map.of("destinationId", Map.of("set", "door")), Map.of("destinationId", "door", "delta", -1),
                Map.of("destinationId", "door", "actorId", UUID.randomUUID().toString()),
                Map.of("destinationId", " "), Map.of("destinationId", "x".repeat(257)))) {
            assertInvalid("MOVE", payload);
        }
        for (Object seconds : List.of(-1, 0, 86_401, "1", new BigDecimal("1.0"), Long.MAX_VALUE,
                new java.math.BigInteger("9223372036854775808"))) {
            assertInvalid("WAIT", Map.of("seconds", seconds));
        }
        assertInvalid("WAIT", Map.of("seconds", 1, "cost", -5));
        for (Object recipient : List.of("no-uuid", UUID.randomUUID().toString().toUpperCase(), 1)) {
            assertInvalid("SPEAK", Map.of("recipientActorId", recipient, "text", "hello"));
        }
        assertInvalid("SPEAK", Map.of("recipientActorId", UUID.randomUUID().toString(), "text", " "));
        assertInvalid("SPEAK", Map.of("recipientActorId", UUID.randomUUID().toString(), "text", "x".repeat(4001)));
        // A topic is an extra member or no member at all: never null, never empty, and it needs words.
        String asked = UUID.randomUUID().toString();
        var unnamed = new java.util.HashMap<String, Object>(Map.of("recipientActorId", asked, "text", "hello"));
        unnamed.put("topicId", null);
        assertInvalid("SPEAK", unnamed);
        assertInvalid("SPEAK", Map.of("recipientActorId", asked, "text", "hello", "topicId", " "));
        assertInvalid("SPEAK", Map.of("recipientActorId", asked, "text", "hello", "topicId", "t".repeat(129)));
        assertInvalid("SPEAK", Map.of("recipientActorId", asked, "topicId", "stones"));
        assertEquals(Map.of("recipientActorId", asked, "text", "hello"),
                new TypedCommand.Speak(UUID.fromString(asked), "hello").payload());
        // Ability use names a pinned ability and targets only: no costs, magnitudes, rolls or actor overrides.
        String target = UUID.randomUUID().toString();
        for (Map<String, Object> payload : List.<Map<String, Object>>of(Map.of("abilityId", "steady"),
                Map.of("targetActorIds", List.of()), Map.of("abilityId", " ", "targetActorIds", List.of()),
                Map.of("abilityId", "x".repeat(257), "targetActorIds", List.of()),
                Map.of("abilityId", 1, "targetActorIds", List.of()),
                Map.of("abilityId", "steady", "targetActorIds", target),
                Map.of("abilityId", "steady", "targetActorIds", List.of(target, target)),
                Map.of("abilityId", "steady", "targetActorIds", List.of(target.toUpperCase())),
                Map.of("abilityId", "steady", "targetActorIds", List.of(1)),
                Map.of("abilityId", "steady", "targetActorIds", java.util.Collections.nCopies(9, target)),
                Map.of("abilityId", "steady", "targetActorIds", java.util.stream.Stream.generate(
                        () -> UUID.randomUUID().toString()).limit(9).toList()),
                Map.of("abilityId", "steady", "targetActorIds", List.of(), "costs", Map.of("vigor", -1)),
                Map.of("abilityId", "steady", "targetActorIds", List.of(), "actorId", target),
                Map.of("abilityId", "steady", "targetActorIds", List.of(), "roll", 20),
                Map.of("abilityId", "steady", "targetActorIds", List.of(Map.of("id", target))))) {
            assertInvalid("USE_ABILITY", payload);
        }
    }

    /**
     * Item intentions name instances, recipients and unit counts only: no prices, values, slots, targets
     * of a patch, nested overrides, fractional or textual numbers, duplicated instances or empty trades.
     */
    @Test
    void rejectsMalformedItemPayloads() {
        String item = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        String actor = UUID.randomUUID().toString();
        for (Map<String, Object> payload : List.<Map<String, Object>>of(Map.of(), Map.of("itemInstanceId", item),
                Map.of("itemInstanceId", item, "targetActorIds", List.of(), "cost", 1),
                Map.of("itemInstanceId", "not-a-uuid", "targetActorIds", List.of()),
                Map.of("itemInstanceId", item.toUpperCase(), "targetActorIds", List.of()),
                Map.of("itemInstanceId", item, "targetActorIds", List.of(actor, actor)),
                Map.of("itemInstanceId", item, "targetActorIds", actor))) {
            assertInvalid("USE_ITEM", payload);
        }
        for (String type : List.of("EQUIP_ITEM", "UNEQUIP_ITEM")) {
            assertInvalid(type, Map.of());
            assertInvalid(type, Map.of("itemInstanceId", 7));
            assertInvalid(type, Map.of("itemInstanceId", item, "slot", "main-hand"));
        }
        for (Object quantity : List.of(0, -1, 10_000, "2", new BigDecimal("2.0"), true)) {
            assertInvalid("TRANSFER_ITEM", Map.of("itemInstanceId", item, "recipientActorId", actor, "quantity", quantity));
        }
        assertInvalid("TRANSFER_ITEM", Map.of("itemInstanceId", item, "recipientActorId", actor));
        assertInvalid("TRANSFER_ITEM", Map.of("itemInstanceId", item, "recipientActorId", actor, "quantity", 1, "price", 3));
        Map<String, Object> line = Map.of("itemInstanceId", item, "quantity", 1);
        Map<String, Object> otherLine = Map.of("itemInstanceId", other, "quantity", 1);
        for (Map<String, Object> payload : List.<Map<String, Object>>of(
                Map.of("counterpartyActorId", actor, "offered", List.of(line)),
                Map.of("counterpartyActorId", actor, "offered", List.of(), "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", List.of(line), "requested", List.of()),
                Map.of("counterpartyActorId", actor, "offered", List.of(line), "requested", List.of(line)),
                Map.of("counterpartyActorId", actor, "offered", List.of(line, line), "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", List.of(line), "requested", List.of(otherLine), "currency", 5),
                Map.of("counterpartyActorId", actor, "offered", List.of(Map.of("itemInstanceId", item, "quantity", 1, "price", 2)),
                        "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", List.of(Map.of("itemInstanceId", item)), "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", "all", "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", java.util.Collections.nCopies(9, line), "requested", List.of(otherLine)),
                Map.of("counterpartyActorId", actor, "offered", java.util.stream.Stream.generate(
                        () -> Map.<String, Object>of("itemInstanceId", UUID.randomUUID().toString(), "quantity", 1)).limit(9).toList(),
                        "requested", List.of(otherLine)))) {
            assertInvalid("TRADE_ITEMS", payload);
        }
        for (String type : List.of("BUY_ITEMS", "SELL_ITEMS")) {
            assertTrue(TypedCommand.registered(type));
            for (Map<String, Object> payload : List.<Map<String, Object>>of(
                    Map.of("merchantActorId", actor), Map.of("lines", List.of(line)),
                    Map.of("merchantActorId", actor, "lines", List.of()),
                    Map.of("merchantActorId", actor, "lines", List.of(line, line)),
                    Map.of("merchantActorId", "peddler", "lines", List.of(line)),
                    Map.of("merchantActorId", actor, "lines", List.of(line), "price", 5),
                    Map.of("merchantActorId", actor, "lines", List.of(Map.of("itemInstanceId", item, "quantity", 1, "unitPrice", 2))),
                    Map.of("merchantActorId", actor, "lines", List.of(Map.of("itemInstanceId", item, "quantity", 0))),
                    Map.of("merchantActorId", actor, "lines", java.util.stream.Stream.generate(
                            () -> Map.<String, Object>of("itemInstanceId", UUID.randomUUID().toString(), "quantity", 1)).limit(9).toList()))) {
                assertInvalid(type, payload);
            }
        }
        // Order of lines is part of the hashed intention and is kept as submitted.
        var trade = new TypedCommand.TradeItems(UUID.randomUUID(), List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1),
                new TypedCommand.TradeItems.Line(UUID.randomUUID(), 2)), List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1)));
        assertEquals(trade, TypedCommand.decode(CommandCanonicalForm.encode(trade.type(), 0, trade.payload(), 32_768)));
        assertThrows(UnsupportedOperationException.class, () -> trade.offered().add(trade.requested().getFirst()));
        // The equivalent-attempt identity of an item use ignores target order, as for abilities.
        UUID instance = UUID.randomUUID();
        UUID first = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID second = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        assertEquals(new TypedCommand.UseItem(instance, List.of(first, second)).attemptPayload(),
                new TypedCommand.UseItem(instance, List.of(second, first)).attemptPayload());
    }

    /**
     * Quest intentions name one stable quest identity and nothing else: no status, outcome, objective or
     * reward can be supplied, and blank, oversized or non-text identities fail like any malformed payload.
     */
    @Test
    void rejectsMalformedQuestPayloads() {
        for (String type : List.of("ACCEPT_QUEST", "SUSPEND_QUEST", "RESUME_QUEST")) {
            assertInvalid(type, Map.of());
            assertInvalid(type, Map.of("questId", 7));
            assertInvalid(type, Map.of("questId", ""));
            assertInvalid(type, Map.of("questId", "   "));
            assertInvalid(type, Map.of("questId", "x".repeat(257)));
            assertInvalid(type, Map.of("questId", "survey", "status", "completed"));
            assertInvalid(type, Map.of("questId", "survey", "outcomeId", "won"));
            assertInvalid(type, Map.of("quest", "survey"));
            assertTrue(TypedCommand.registered(type));
        }
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.AcceptQuest(null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.SuspendQuest("\ud800"));
        assertEquals("ACCEPT_QUEST", new TypedCommand.AcceptQuest("survey").type());
        assertEquals(Map.of("questId", "survey"), new TypedCommand.ResumeQuest("survey").payload());
    }

    /** An activity is named and nothing else: how long it takes, what it uses up and what comes of it are rules of the pack (P22.10-C). */
    @Test
    void rejectsMalformedActivityPayloads() {
        assertTrue(TypedCommand.registered("DO_ACTIVITY"));
        assertInvalid("DO_ACTIVITY", Map.of());
        assertInvalid("DO_ACTIVITY", Map.of("activityId", 7));
        assertInvalid("DO_ACTIVITY", Map.of("activityId", " "));
        assertInvalid("DO_ACTIVITY", Map.of("activityId", "x".repeat(257)));
        assertInvalid("DO_ACTIVITY", Map.of("activityId", "sweep", "minutes", 5));
        assertInvalid("DO_ACTIVITY", Map.of("activity", "sweep"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.DoActivity(null));
        assertEquals("DO_ACTIVITY", new TypedCommand.DoActivity("sweep").type());
        assertEquals(Map.of("activityId", "sweep"), new TypedCommand.DoActivity("sweep").payload());
    }

    /** A choice is a moment and one of its choices; what it costs and what comes of it are pack rules (P22.11). */
    @Test
    void rejectsMalformedChoicePayloads() {
        assertTrue(TypedCommand.registered("CHOOSE_MOMENT"));
        var valid = Map.<String, Object>of("momentId", "gate", "choiceId", "light");
        for (String field : valid.keySet()) {
            for (Object wrong : List.of(7, " ", "x".repeat(257), List.of("light"))) {
                var payload = new java.util.HashMap<>(valid);
                payload.put(field, wrong);
                assertInvalid("CHOOSE_MOMENT", payload);
            }
            var payload = new java.util.HashMap<>(valid);
            payload.remove(field);
            assertInvalid("CHOOSE_MOMENT", payload);
        }
        assertInvalid("CHOOSE_MOMENT", Map.of("momentId", "gate", "choiceId", "light", "effects", List.of()));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ChooseMoment("gate", null));
        assertEquals("CHOOSE_MOMENT", new TypedCommand.ChooseMoment("gate", "light").type());
        assertEquals(valid, new TypedCommand.ChooseMoment("gate", "light").payload());
    }

    /** A step names the person, one of their contests and one way to try; how it goes is not the player's to say (P22.12-B). */
    @Test
    void rejectsMalformedContestPayloads() {
        String person = "00000000-0000-0000-0000-00000000000b";
        assertTrue(TypedCommand.registered("CONTEST_STEP"));
        var valid = Map.<String, Object>of("personActorId", person, "contestId", "toll", "stepId", "ask");
        var step = new TypedCommand.ContestStep(UUID.fromString(person), "toll", "ask");
        assertEquals(step, TypedCommand.decode(CommandCanonicalForm.encode("CONTEST_STEP", 0, valid, 32_768)));
        assertEquals("CONTEST_STEP", step.type());
        assertEquals(valid, step.payload());
        for (String field : valid.keySet()) {
            for (Object wrong : List.of(7, " ", "x".repeat(257), List.of("ask"))) {
                var payload = new java.util.HashMap<>(valid);
                payload.put(field, wrong);
                assertInvalid("CONTEST_STEP", payload);
            }
            var payload = new java.util.HashMap<>(valid);
            payload.remove(field);
            assertInvalid("CONTEST_STEP", payload);
        }
        for (var extra : Map.<String, Object>of("dice", List.of(10, 10), "result", "won", "goal", 4).entrySet()) {
            var payload = new java.util.HashMap<>(valid);
            payload.put(extra.getKey(), extra.getValue());
            assertInvalid("CONTEST_STEP", payload);
        }
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ContestStep(null, "toll", "ask"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ContestStep(UUID.fromString(person), "toll", null));
    }

    /** A meeting is whom, where and which part of which day; when that is and what the person says are not the player's (P22.10-D). */
    @Test
    void rejectsMalformedMeetingPayloads() {
        String person = "00000000-0000-0000-0000-00000000000b";
        var valid = Map.<String, Object>of("personActorId", person, "locationId", "grove", "day", 3, "partOfDay", "evening");
        var ask = new TypedCommand.ArrangeMeeting(UUID.fromString(person), "grove", 3, "evening");
        assertTrue(TypedCommand.registered("ARRANGE_MEETING"));
        assertEquals(ask, TypedCommand.decode(CommandCanonicalForm.encode("ARRANGE_MEETING", 0, valid, 32_768)));
        assertEquals("ARRANGE_MEETING", ask.type());
        assertEquals(Map.of("personActorId", person, "locationId", "grove", "day", 3L, "partOfDay", "evening"), ask.payload());
        for (String missing : valid.keySet()) {
            var payload = new java.util.HashMap<>(valid);
            payload.remove(missing);
            assertInvalid("ARRANGE_MEETING", payload);
        }
        var wrongs = Map.<String, Object>of("personActorId", "warden", "locationId", " ", "partOfDay", 7, "accepted", true);
        for (var wrong : wrongs.entrySet()) {
            var payload = new java.util.HashMap<>(valid);
            payload.put(wrong.getKey(), wrong.getValue());
            assertInvalid("ARRANGE_MEETING", payload);
        }
        for (Object day : List.of(0, -1, "3", new BigDecimal("1.5"), Long.MAX_VALUE)) {
            var payload = new java.util.HashMap<>(valid);
            payload.put("day", day);
            assertInvalid("ARRANGE_MEETING", payload);
        }
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ArrangeMeeting(null, "grove", 3, "evening"));
        // Nobody can say that a meeting keeps a promise.
        assertInvalid("SPEAK", Map.of("recipientActorId", person, "text", "I will.", "promise", Map.of("kept", "meeting")));
    }

    /**
     * A rest names one stable policy and nothing else: duration, recovery, interruption and condition removal
     * are pack rules, so none of them can be supplied, and blank, oversized or non-text identities fail.
     */
    @Test
    void rejectsMalformedRestPayloads() {
        assertTrue(TypedCommand.registered("REST"));
        assertInvalid("REST", Map.of());
        assertInvalid("REST", Map.of("restId", 7));
        assertInvalid("REST", Map.of("restId", ""));
        assertInvalid("REST", Map.of("restId", "x".repeat(257)));
        assertInvalid("REST", Map.of("restId", "night", "seconds", 3600));
        assertInvalid("REST", Map.of("restId", "night", "restores", Map.of("vigor", 99)));
        assertInvalid("REST", Map.of("rest", "night"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Rest(null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Rest("\ud800"));
        assertEquals("REST", new TypedCommand.Rest("night").type());
        assertEquals(Map.of("restId", "night"), new TypedCommand.Rest("night").payload());
    }

    /** Direct record callers cannot bypass the wire validation of bounds or Unicode scalar text. */
    @Test
    void recordConstructorsEnforceContracts() {
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Wait(0));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Move("\ud800"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Speak(null, "hello"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Speak(UUID.randomUUID(), "\udc00"));
        UUID target = UUID.randomUUID();
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.UseAbility("steady", null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.UseAbility("steady", List.of(target, target)));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.UseAbility("\ud800", List.of()));
        var targets = new java.util.ArrayList<UUID>(List.of(target));
        var use = new TypedCommand.UseAbility("steady", targets);
        targets.add(UUID.randomUUID());
        // A caller mutating its list after construction cannot change the frozen intention.
        assertEquals(List.of(target), use.targetActorIds());
        assertThrows(UnsupportedOperationException.class, () -> use.targetActorIds().add(target));
    }

    /** Decode bounded canonical input and require only the sanitized semantic category. */
    /** Encounter entry names a template and optionally the opening strike's target, nothing else (P11.1). */
    @Test
    void rejectsMalformedEngagePayloads() {
        assertTrue(TypedCommand.registered("ENGAGE"));
        assertInvalid("ENGAGE", Map.of());
        assertInvalid("ENGAGE", Map.of("encounterId", 7));
        assertInvalid("ENGAGE", Map.of("encounterId", ""));
        assertInvalid("ENGAGE", Map.of("encounterId", "x".repeat(257)));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "openingStrike", ""));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "openingStrike", "x".repeat(129)));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "openingStrike", List.of("raider")));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "zone", "yard"));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "openingStrike", "raider", "damage", 8));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "profile", Map.of("actionPoints", 9)));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Engage(null, null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Engage("ambush", " "));
        assertEquals("ENGAGE", new TypedCommand.Engage("ambush", null).type());
        assertEquals(Map.of("encounterId", "ambush"), new TypedCommand.Engage("ambush", null).payload());
        assertEquals(Map.of("encounterId", "ambush", "openingStrike", "raider"),
                new TypedCommand.Engage("ambush", "raider").payload());
    }

    /** A prepared fight is named by its identity alone, never beside an opening strike or with any of its content (P13.2-C.5). */
    @Test
    void aPreparedFightIsNamedByIdentityAlone() {
        String plan = "00000000-0000-4000-8000-0000000000f1";
        assertEquals(Map.of("encounterId", "ambush", "planId", plan),
                new TypedCommand.Engage("ambush", null, UUID.fromString(plan)).payload());
        assertInvalid("ENGAGE", Map.of("planId", plan));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "planId", "not-a-plan"));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "planId", plan.toUpperCase(java.util.Locale.ROOT)));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "planId", 7));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "planId", plan, "openingStrike", "raider"));
        assertInvalid("ENGAGE", Map.of("encounterId", "ambush", "planId", plan, "placements", List.of()));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Engage("ambush", "raider", UUID.fromString(plan)));
        // An earlier entry keeps its canonical bytes, so a stored payload hash still matches a retry.
        assertEquals(new TypedCommand.Engage("ambush", "raider"), new TypedCommand.Engage("ambush", "raider", null));
    }

    /**
     * Tactical intentions (P11.2) carry only the player's choice: nothing for the initiative roll and the end of an
     * activation, a zone, a recipient with at most 500 characters of speech, a declared action with an optional target.
     */
    @Test
    void decodesTacticalIntentionsExactly() {
        for (String type : List.of("ROLL_INITIATIVE", "MOVE_ZONE", "END_ACTIVATION", "COMBAT_SPEAK", "INTERACT", "STRIKE",
                "GUARD", "COMBAT_USE_ITEM", "COMBAT_USE_ABILITY", "SET_REACTION_POLICY", "ANSWER_OFFER")) {
            assertTrue(TypedCommand.registered(type), type);
        }
        assertEquals(new TypedCommand.RollInitiative(), decode("ROLL_INITIATIVE", Map.of()));
        assertEquals(new TypedCommand.EndActivation(), decode("END_ACTIVATION", Map.of()));
        assertEquals(new TypedCommand.MoveZone("yard"), decode("MOVE_ZONE", Map.of("zoneId", "yard")));
        assertEquals(new TypedCommand.CombatSpeak("raider", "Stop."), decode("COMBAT_SPEAK",
                Map.of("recipientId", "raider", "text", "Stop.")));
        assertEquals(new TypedCommand.Interact("taunt", "raider"), decode("INTERACT",
                Map.of("actionId", "taunt", "targetId", "raider")));
        assertEquals(new TypedCommand.Interact("seal-route", null), decode("INTERACT", Map.of("actionId", "seal-route")));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Interact("taunt", "raider"),
                new TypedCommand.Interact("taunt", "raider").intent());
        assertInvalid("ROLL_INITIATIVE", Map.of("dice", List.of(10, 10)));
        assertInvalid("END_ACTIVATION", Map.of("actionPoints", 3));
        assertInvalid("MOVE_ZONE", Map.of());
        assertInvalid("MOVE_ZONE", Map.of("zoneId", ""));
        assertInvalid("MOVE_ZONE", Map.of("zoneId", "x".repeat(129)));
        assertInvalid("MOVE_ZONE", Map.of("zoneId", "yard", "cost", 0));
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "raider"));
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "raider", "text", " "));
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "raider", "text", "x".repeat(501)));
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "raider", "text", "Yield.", "effect", "surrender"));
        // PostgreSQL cannot store U+0000: refused here, for every text field, instead of failing at the commit.
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "raider", "text", "Stop\u0000now"));
        assertInvalid("COMBAT_SPEAK", Map.of("recipientId", "rai\u0000der", "text", "Stop."));
        assertInvalid("MOVE_ZONE", Map.of("zoneId", "ya\u0000rd"));
        assertInvalid("INTERACT", Map.of("actionId", "\u0000"));
        assertInvalid("INTERACT", Map.of("targetId", "raider"));
        assertInvalid("INTERACT", Map.of("actionId", "taunt", "targetId", ""));
        assertInvalid("INTERACT", Map.of("actionId", "taunt", "outcome", "accepted"));
        // P11.3: a strike names only an attack and a target, Guard nothing, an item use its instance and maybe a target.
        assertEquals(new TypedCommand.Strike("sword", "raider"), decode("STRIKE", Map.of("attackId", "sword", "targetId", "raider")));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Strike("sword", "raider"),
                new TypedCommand.Strike("sword", "raider").intent());
        assertEquals(new TypedCommand.Guard(), decode("GUARD", Map.of()));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Guard(), new TypedCommand.Guard().intent());
        UUID instance = UUID.randomUUID();
        assertEquals(new TypedCommand.CombatUseItem(instance, null),
                decode("COMBAT_USE_ITEM", Map.of("itemInstanceId", instance.toString())));
        assertEquals(new TypedCommand.CombatUseItem(instance, "porter"),
                decode("COMBAT_USE_ITEM", Map.of("itemInstanceId", instance.toString(), "targetId", "porter")));
        assertEquals(new org.rpgengine.combat.TacticalIntent.UseItem("porter"),
                new TypedCommand.CombatUseItem(instance, "porter").intent());
        assertEquals(Map.of("itemInstanceId", instance.toString()), new TypedCommand.CombatUseItem(instance, null).payload());
        assertInvalid("STRIKE", Map.of("attackId", "sword"));
        assertInvalid("STRIKE", Map.of("targetId", "raider"));
        assertInvalid("STRIKE", Map.of("attackId", "sword", "targetId", ""));
        assertInvalid("STRIKE", Map.of("attackId", "sword", "targetId", "x".repeat(129)));
        assertInvalid("STRIKE", Map.of("attackId", "sword", "targetId", "raider", "damage", 99));
        assertInvalid("GUARD", Map.of("bonus", 2));
        assertEquals(new TypedCommand.CombatUseAbility("steady", List.of()),
                decode("COMBAT_USE_ABILITY", Map.of("abilityId", "steady", "targetIds", List.of())));
        assertEquals(new TypedCommand.CombatUseAbility("volley", List.of("a", "b")),
                decode("COMBAT_USE_ABILITY", Map.of("abilityId", "volley", "targetIds", List.of("a", "b"))));
        assertInvalid("COMBAT_USE_ABILITY", Map.of("abilityId", "steady"));
        assertInvalid("COMBAT_USE_ABILITY", Map.of("abilityId", "steady", "targetIds", "a"));
        assertInvalid("COMBAT_USE_ABILITY", Map.of("abilityId", "steady", "targetIds", List.of("a", "a")));
        assertInvalid("COMBAT_USE_ABILITY", Map.of("abilityId", "steady", "targetIds", List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j")));
        assertInvalid("COMBAT_USE_ABILITY", Map.of("abilityId", "steady", "targetIds", List.of(), "cost", 0));
        assertEquals(new TypedCommand.SetReactionPolicy("brace", "off", 0),
                decode("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "off")));
        assertEquals(new TypedCommand.SetReactionPolicy("brace", "healthAtMost", 50),
                decode("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "healthAtMost", "value", 50)));
        assertEquals(Map.of("reactionId", "brace", "mode", "focusAtLeast", "value", 2),
                new TypedCommand.SetReactionPolicy("brace", "focusAtLeast", 2).payload());
        assertInvalid("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "always"));
        assertInvalid("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "healthAtMost"));
        assertInvalid("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "healthAtMost", "value", 101));
        assertInvalid("SET_REACTION_POLICY", Map.of("reactionId", "brace", "mode", "off", "value", 1));
        assertInvalid("SET_REACTION_POLICY", Map.of("reactionId", "brace"));
        // P11.5: only the two exact decisions exist, because guessing what another one meant would bind the player.
        assertEquals(new TypedCommand.AnswerOffer("offer-7", "accept"), decode("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", "accept")));
        assertEquals(new TypedCommand.AnswerOffer("offer-7", "decline"), decode("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", "decline")));
        assertEquals(Map.of("offerId", "offer-7", "decision", "accept"), new TypedCommand.AnswerOffer("offer-7", "accept").payload());
        assertEquals(new org.rpgengine.combat.TacticalIntent.AnswerOffer("offer-7", true), new TypedCommand.AnswerOffer("offer-7", "accept").intent());
        assertEquals(new org.rpgengine.combat.TacticalIntent.AnswerOffer("offer-7", false), new TypedCommand.AnswerOffer("offer-7", "decline").intent());
        assertInvalid("ANSWER_OFFER", Map.of());
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "offer-7"));
        assertInvalid("ANSWER_OFFER", Map.of("decision", "accept"));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", "yes"));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", "ACCEPT"));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", 1));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "", "decision", "accept"));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "x".repeat(65), "decision", "accept"));
        assertInvalid("ANSWER_OFFER", Map.of("offerId", "offer-7", "decision", "accept", "termsId", "toll"));
        assertInvalid("COMBAT_USE_ITEM", Map.of());
        assertInvalid("COMBAT_USE_ITEM", Map.of("itemInstanceId", "not-a-uuid"));
        assertInvalid("COMBAT_USE_ITEM", Map.of("itemInstanceId", instance.toString(), "targetId", ""));
        assertInvalid("COMBAT_USE_ITEM", Map.of("itemInstanceId", instance.toString(), "healed", 8));
        // P11.5: readying names the instance and says which change it means; nothing toggles. Assessing names a target.
        for (String type : List.of("READY_ITEM", "ASSESS")) {
            assertTrue(TypedCommand.registered(type), type);
        }
        assertEquals(new TypedCommand.ReadyItem(instance, "equip"),
                decode("READY_ITEM", Map.of("itemInstanceId", instance.toString(), "change", "equip")));
        assertEquals(new TypedCommand.ReadyItem(instance, "unequip"),
                decode("READY_ITEM", Map.of("itemInstanceId", instance.toString(), "change", "unequip")));
        assertEquals(Map.of("itemInstanceId", instance.toString(), "change", "equip"), new TypedCommand.ReadyItem(instance, "equip").payload());
        assertEquals(new org.rpgengine.combat.TacticalIntent.Ready(true), new TypedCommand.ReadyItem(instance, "equip").intent());
        assertEquals(new org.rpgengine.combat.TacticalIntent.Ready(false), new TypedCommand.ReadyItem(instance, "unequip").intent());
        assertInvalid("READY_ITEM", Map.of("itemInstanceId", instance.toString()));
        assertInvalid("READY_ITEM", Map.of("change", "equip"));
        assertInvalid("READY_ITEM", Map.of("itemInstanceId", instance.toString(), "change", "toggle"));
        assertInvalid("READY_ITEM", Map.of("itemInstanceId", instance.toString(), "change", "EQUIP"));
        assertInvalid("READY_ITEM", Map.of("itemInstanceId", "not-a-uuid", "change", "equip"));
        assertInvalid("READY_ITEM", Map.of("itemInstanceId", instance.toString(), "change", "equip", "slot", "off-hand"));
        assertEquals(new TypedCommand.Assess("raider"), decode("ASSESS", Map.of("targetId", "raider")));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Assess("raider"), new TypedCommand.Assess("raider").intent());
        assertEquals(Map.of("targetId", "raider"), new TypedCommand.Assess("raider").payload());
        assertInvalid("ASSESS", Map.of());
        assertInvalid("ASSESS", Map.of("targetId", ""));
        assertInvalid("ASSESS", Map.of("targetId", "x".repeat(129)));
        assertInvalid("ASSESS", Map.of("targetId", "raider", "reveal", "health"));
        // P11.5: a withdrawal names its destination alone; its price and the reactions it suppresses are rule data.
        assertTrue(TypedCommand.registered("WITHDRAW"));
        assertEquals(new TypedCommand.Withdraw("yard"), decode("WITHDRAW", Map.of("zoneId", "yard")));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Withdraw("yard"), new TypedCommand.Withdraw("yard").intent());
        assertEquals(Map.of("zoneId", "yard"), new TypedCommand.Withdraw("yard").payload());
        assertInvalid("WITHDRAW", Map.of());
        assertInvalid("WITHDRAW", Map.of("zoneId", ""));
        assertInvalid("WITHDRAW", Map.of("zoneId", "x".repeat(129)));
        assertInvalid("WITHDRAW", Map.of("zoneId", "yard", "escape", true));
        // P11.5 (ADR 0036): a settlement names the encounter alone, as canonical UUID text; the outcome is never part of it.
        var encounter = java.util.UUID.fromString("0f8c5e2a-3b1d-4c7e-9a6f-2d4b8e1c7a90");
        assertTrue(TypedCommand.registered("SETTLE_ENCOUNTER"));
        assertEquals(new TypedCommand.SettleEncounter(encounter), decode("SETTLE_ENCOUNTER", Map.of("encounterId", encounter.toString())));
        assertEquals(new org.rpgengine.combat.TacticalIntent.Settle(encounter.toString()),
                new TypedCommand.SettleEncounter(encounter).intent());
        assertEquals(Map.of("encounterId", encounter.toString()), new TypedCommand.SettleEncounter(encounter).payload());
        assertTrue(new TypedCommand.SettleEncounter(encounter) instanceof TypedCommand.Tactical, "legal only in encounter mode");
        assertInvalid("SETTLE_ENCOUNTER", Map.of());
        assertInvalid("SETTLE_ENCOUNTER", Map.of("encounterId", "0F8C5E2A-3B1D-4C7E-9A6F-2D4B8E1C7A90"));
        assertInvalid("SETTLE_ENCOUNTER", Map.of("encounterId", "trail-ambush"));
        assertInvalid("SETTLE_ENCOUNTER", Map.of("encounterId", encounter.toString(), "outcome", "VICTORY"));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.SettleEncounter(null));
        assertEquals(500, decodeSpeech("x".repeat(500)).text().length());
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.MoveZone(null));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.Interact("taunt", " "));
        assertEquals(Map.of(), new TypedCommand.EndActivation().payload());
        assertEquals(Map.of("actionId", "seal-route"), new TypedCommand.Interact("seal-route", null).payload());
    }

    /**
     * An advancement choice (P13.6-D) names its kind and ID alone: a cost, a value or points in the payload are refused, the
     * kinds are exact, and it is an exploration intention.
     */
    @Test
    void decodesAnAdvancementChoiceExactly() {
        assertTrue(TypedCommand.registered("ADVANCE_CHARACTER"));
        TypedCommand unlock = new TypedCommand.AdvanceCharacter("ability", "riposte");
        assertEquals(unlock, decode("ADVANCE_CHARACTER", Map.of("kind", "ability", "id", "riposte")));
        assertEquals(Map.of("kind", "ability", "id", "riposte"), unlock.payload());
        assertFalse(unlock instanceof TypedCommand.Tactical, "legal only outside a fight");
        assertEquals(new org.rpgengine.progression.Advancement.Unlock("riposte"),
                new TypedCommand.AdvanceCharacter("ability", "riposte").purchase());
        assertEquals(new org.rpgengine.progression.Advancement.SkillRank("other:pack#bladework"),
                new TypedCommand.AdvanceCharacter("skill", "other:pack#bladework").purchase());
        assertEquals(new org.rpgengine.progression.Advancement.AttributeIncrease("might"),
                new TypedCommand.AdvanceCharacter("attribute", "might").purchase());
        assertInvalid("ADVANCE_CHARACTER", Map.of());
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "ability"));
        assertInvalid("ADVANCE_CHARACTER", Map.of("id", "riposte"));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "level", "id", "riposte"));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "SKILL", "id", "bladework"));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "skill", "id", ""));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "skill", "id", "x".repeat(257)));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "attribute", "id", 3));
        assertInvalid("ADVANCE_CHARACTER", Map.of("kind", "attribute", "id", "might", "amount", 2));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.AdvanceCharacter(null, "might"));
    }

    /**
     * A loot claim (P13.6-E) names the fight and the lot alone: an item, a quantity or a recipient in the payload is refused,
     * and it is an exploration intention.
     */
    @Test
    void decodesALootClaimExactly() {
        UUID fight = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        assertTrue(TypedCommand.registered("CLAIM_LOOT"));
        TypedCommand claim = new TypedCommand.ClaimLoot(fight, "raider-purse");
        assertEquals(claim, decode("CLAIM_LOOT", Map.of("encounterId", fight.toString(), "lotId", "raider-purse")));
        assertEquals(Map.of("encounterId", fight.toString(), "lotId", "raider-purse"), claim.payload());
        assertFalse(claim instanceof TypedCommand.Tactical, "legal only outside a fight");
        assertInvalid("CLAIM_LOOT", Map.of());
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", fight.toString()));
        assertInvalid("CLAIM_LOOT", Map.of("lotId", "raider-purse"));
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", "the-ambush", "lotId", "raider-purse"));
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", fight.toString(), "lotId", ""));
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", fight.toString(), "lotId", "x".repeat(65)));
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", fight.toString(), "lotId", 3));
        assertInvalid("CLAIM_LOOT", Map.of("encounterId", fight.toString(), "lotId", "raider-purse", "quantity", 2));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.ClaimLoot(null, "raider-purse"));
    }

    /**
     * A draft use (P15.4-B) carries the draft as written and its targets, never a cost, cooldown or limit: the exact draft and
     * step field sets decode, an absent attribute or effect is omitted rather than null, the wire spellings are exact, and the
     * structural bounds (steps, numbers, label, targets) fail as an invalid command before any rule runs.
     */
    @Test
    void decodesADraftUseExactly() {
        assertTrue(TypedCommand.registered("COMBAT_USE_DRAFT"));
        var hit = new org.rpgengine.creative.AbilityDraft.Step(org.rpgengine.combat.CombatAbility.Kind.DAMAGE, 1, 4, "force", 1,
                0, null, false);
        var wind = new org.rpgengine.creative.AbilityDraft.Step(org.rpgengine.combat.CombatAbility.Kind.APPLY, 0, 0, null, 0, 0,
                "winded", false);
        var draft = new org.rpgengine.creative.AbilityDraft("Gust", org.rpgengine.combat.CombatAbility.Targets.HOSTILE, 1, 0,
                List.of(hit, wind));
        var command = new TypedCommand.CombatUseDraft(draft, List.of("adder"));
        Map<String, Object> hitWire = Map.of("kind", "damage", "diceCount", 1, "diceSides", 4, "attribute", "force", "flat", 1,
                "penetration", 0, "toSelf", false);
        Map<String, Object> windWire = Map.of("kind", "apply", "diceCount", 0, "diceSides", 0, "flat", 0, "penetration", 0,
                "toSelf", false, "effectId", "winded");
        Map<String, Object> draftWire = Map.of("label", "Gust", "targets", "hostile", "maxTargets", 1, "range", 0,
                "steps", List.of(hitWire, windWire));
        assertEquals(Map.of("draft", draftWire, "targetIds", List.of("adder")), command.payload());
        assertEquals(command, decode("COMBAT_USE_DRAFT", Map.of("draft", draftWire, "targetIds", List.of("adder"))));
        assertEquals(command, TypedCommand.decode(CommandCanonicalForm.encode(command.type(), 3, command.payload(), 32_768)));
        assertEquals(new org.rpgengine.combat.TacticalIntent.UseDraft(List.of("adder")), command.intent());
        assertTrue(command instanceof TypedCommand.Tactical, "legal only in encounter mode");

        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", draftWire));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", draftWire, "targetIds", List.of("adder", "adder")));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", draftWire, "targetIds", List.of(), "focus", 0));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "cost", 1), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "cooldownRounds", 0), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "label", " "), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "label", "x".repeat(81)), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "targets", "HOSTILE"), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "range", 1000), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of()), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps",
                List.of(hitWire, hitWire, hitWire, hitWire, hitWire)), "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of(with(hitWire, "kind", "teleport"))),
                "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of(with(hitWire, "flat", -1000))),
                "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of(with(hitWire, "toSelf", "no"))),
                "targetIds", List.of()));
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of(with(hitWire, "focus", 0))),
                "targetIds", List.of()));
        var bare = new java.util.HashMap<>(hitWire);
        bare.remove("penetration");
        assertInvalid("COMBAT_USE_DRAFT", Map.of("draft", with(draftWire, "steps", List.of(bare)), "targetIds", List.of()));
        assertThrows(OperationAdmissionFailure.class, () -> new TypedCommand.CombatUseDraft(new org.rpgengine.creative.AbilityDraft(
                "Gust", org.rpgengine.combat.CombatAbility.Targets.HOSTILE, Integer.MIN_VALUE, 0, List.of(hit)), List.of()));
    }

    /**
     * Learning a draft (P15.4-B) carries the recipe ID and the draft as written, never a version or cost: the exact field set
     * decodes, the recipe ID has the stored form, the draft has the bounds of a draft use, and it is an exploration intention.
     */
    @Test
    void decodesALearningExactly() {
        assertTrue(TypedCommand.registered("LEARN_DRAFT"));
        var hit = new org.rpgengine.creative.AbilityDraft.Step(org.rpgengine.combat.CombatAbility.Kind.DAMAGE, 1, 4, null, 0, 0,
                null, false);
        var draft = new org.rpgengine.creative.AbilityDraft("Jab", org.rpgengine.combat.CombatAbility.Targets.HOSTILE, 1, 0,
                List.of(hit));
        var command = new TypedCommand.LearnDraft("quick-jab", draft);
        Map<String, Object> hitWire = Map.of("kind", "damage", "diceCount", 1, "diceSides", 4, "flat", 0, "penetration", 0,
                "toSelf", false);
        Map<String, Object> draftWire = Map.of("label", "Jab", "targets", "hostile", "maxTargets", 1, "range", 0,
                "steps", List.of(hitWire));
        assertEquals(Map.of("recipeId", "quick-jab", "draft", draftWire), command.payload());
        assertEquals(command, decode("LEARN_DRAFT", Map.of("recipeId", "quick-jab", "draft", draftWire)));
        assertEquals(command, TypedCommand.decode(CommandCanonicalForm.encode(command.type(), 3, command.payload(), 32_768)));
        TypedCommand typed = command;
        assertTrue(!(typed instanceof TypedCommand.Tactical), "legal only in exploration mode");
        // The stored wire form reads back as the same draft.
        assertEquals(draft, LearnedRecipes.read(tools.jackson.databind.json.JsonMapper.builder().build()
                .writeValueAsString(LearnedRecipes.wire(draft))));

        assertInvalid("LEARN_DRAFT", Map.of("draft", draftWire));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "quick-jab", "draft", draftWire, "version", 2));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "Quick", "draft", draftWire));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "9-jab", "draft", draftWire));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "#draft", "draft", draftWire));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "j".repeat(33), "draft", draftWire));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "quick-jab", "draft", with(draftWire, "focus", 0)));
        assertInvalid("LEARN_DRAFT", Map.of("recipeId", "quick-jab", "draft", with(draftWire, "steps", List.of())));
    }

    /** @return a copy of a wire object with one member set */
    private static Map<String, Object> with(Map<String, Object> object, String key, Object value) {
        var copy = new java.util.HashMap<>(object);
        copy.put(key, value);
        return copy;
    }

    private static TypedCommand decode(String type, Map<String, Object> payload) {
        return TypedCommand.decode(CommandCanonicalForm.encode(type, 0, payload, 32_768));
    }

    private static TypedCommand.CombatSpeak decodeSpeech(String text) {
        return (TypedCommand.CombatSpeak) decode("COMBAT_SPEAK", Map.of("recipientId", "raider", "text", text));
    }

    private static void assertInvalid(String type, Map<String, Object> payload) {
        var failure = assertThrows(OperationAdmissionFailure.class,
                () -> TypedCommand.decode(CommandCanonicalForm.encode(type, 0, payload, 32_768)));
        assertEquals(OperationAdmissionFailure.Kind.INVALID_COMMAND, failure.kind());
        assertFalse(failure.getMessage().contains(payload.toString()));
    }
}
