package org.rpgengine.narration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.RomanceRules;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fixed bilingual statements of the item events (P10.2): each states only what its payload says, names
 * actors from the supplied display names, and falls back to no statement when anything it needs is missing.
 */
class EventStatementsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WARDEN = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Map<UUID, String> NAMES = Map.of(PLAYER, "Mira", WARDEN, "Warden");

    /** Construct a stateless fixture. */
    EventStatementsTest() {
    }

    private static String state(SupportedLocale locale, String type, String payload) {
        return EventStatements.state(locale, type, 1, JSON.readTree(payload), NAMES).orElse(null);
    }

    /** Experience and levels are stated as recorded, and an incomplete payload has no statement (P13.6-C). */
    @Test
    void statesExperienceAndLevelsInBothLocales() {
        String gained = "{\"actorId\":\"" + PLAYER + "\",\"amount\":20,\"total\":110}";
        assertEquals("Mira gains 20 experience points (total 110).", state(SupportedLocale.EN, "EXPERIENCE_GAINED", gained));
        assertEquals("Mira ottiene 20 punti esperienza (totale 110).", state(SupportedLocale.IT, "EXPERIENCE_GAINED", gained));
        String level = "{\"actorId\":\"" + PLAYER + "\",\"level\":2,\"trainingPoints\":1,\"attributePoints\":1,\"gains\":[]}";
        assertEquals("Mira reaches level 2.", state(SupportedLocale.EN, "LEVEL_GAINED", level));
        assertEquals("Mira raggiunge il livello 2.", state(SupportedLocale.IT, "LEVEL_GAINED", level));
        for (var locale : SupportedLocale.values()) {
            assertEquals(null, state(locale, "EXPERIENCE_GAINED", "{\"actorId\":\"" + PLAYER + "\",\"amount\":20}"));
            assertEquals(null, state(locale, "EXPERIENCE_GAINED", "{\"amount\":20,\"total\":110}"));
            assertEquals(null, state(locale, "LEVEL_GAINED", "{\"actorId\":\"" + PLAYER + "\"}"));
        }
    }

    /** A bought ability is learned and a bought rank or attribute goes up a step, in both locales; a partial event says nothing. */
    @Test
    void statesAnAdvancementChoiceInBothLocales() {
        String learned = "{\"actorId\":\"" + PLAYER + "\",\"kind\":\"ABILITY\",\"id\":\"riposte\",\"from\":0,\"to\":1}";
        assertEquals("Mira learns riposte.", state(SupportedLocale.EN, "CHARACTER_ADVANCED", learned));
        assertEquals("Mira impara riposte.", state(SupportedLocale.IT, "CHARACTER_ADVANCED", learned));
        for (String kind : java.util.List.of("SKILL", "ATTRIBUTE")) {
            String raised = "{\"actorId\":\"" + PLAYER + "\",\"kind\":\"" + kind + "\",\"id\":\"might\",\"from\":2,\"to\":3}";
            assertEquals("Mira improves might from 2 to 3.", state(SupportedLocale.EN, "CHARACTER_ADVANCED", raised));
            assertEquals("Mira migliora might da 2 a 3.", state(SupportedLocale.IT, "CHARACTER_ADVANCED", raised));
        }
        for (var locale : SupportedLocale.values()) {
            assertEquals(null, state(locale, "CHARACTER_ADVANCED", "{\"kind\":\"SKILL\",\"id\":\"might\",\"from\":2,\"to\":3}"));
            assertEquals(null, state(locale, "CHARACTER_ADVANCED", "{\"actorId\":\"" + PLAYER + "\",\"id\":\"might\",\"from\":2,\"to\":3}"));
            assertEquals(null, state(locale, "CHARACTER_ADVANCED", "{\"actorId\":\"" + PLAYER + "\",\"kind\":\"SKILL\",\"id\":\"might\"}"));
        }
    }

    /** Using, creating, giving, trading and wearing an item are stated in English and Italian. */
    @Test
    void statesItemEventsInBothLocales() {
        String used = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"potion\",\"targetActorIds\":[\"" + WARDEN + "\"]}";
        assertEquals("Mira uses potion on Warden.", state(SupportedLocale.EN, "ITEM_USED", used));
        assertEquals("Mira usa potion su Warden.", state(SupportedLocale.IT, "ITEM_USED", used));
        assertEquals("Mira uses potion.", state(SupportedLocale.EN, "ITEM_USED",
                "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"potion\",\"targetActorIds\":[]}"));

        String created = "{\"recipientActorId\":\"" + PLAYER + "\",\"definitionId\":\"coin\",\"quantity\":50}";
        assertEquals("Mira obtains 50 × coin.", state(SupportedLocale.EN, "ITEM_CREATED", created));
        assertEquals("Mira ottiene 50 × coin.", state(SupportedLocale.IT, "ITEM_CREATED", created));

        String given = "{\"fromActorId\":\"" + PLAYER + "\",\"toActorId\":\"" + WARDEN + "\",\"definitionId\":\"kit\",\"quantity\":1}";
        assertEquals("Mira gives 1 × kit to Warden.", state(SupportedLocale.EN, "ITEM_TRANSFERRED", given));
        assertEquals("Mira dà 1 × kit a Warden.", state(SupportedLocale.IT, "ITEM_TRANSFERRED", given));
        // How the other person takes it, when they have a taste for it (P22.7-B).
        String taken = given.replace("}", ",\"reception\":\"loved\"}");
        assertEquals("Mira gives 1 × kit to Warden. Warden loves this gift.", state(SupportedLocale.EN, "ITEM_TRANSFERRED", taken));
        assertEquals("Mira dà 1 × kit a Warden. Warden adora questo dono.", state(SupportedLocale.IT, "ITEM_TRANSFERRED", taken));
        assertEquals("Mira gives 1 × kit to Warden. Warden does not like this gift.",
                state(SupportedLocale.EN, "ITEM_TRANSFERRED", taken.replace("loved", "disliked")));
        assertEquals("Mira dà 1 × kit a Warden. Warden gradisce questo dono.",
                state(SupportedLocale.IT, "ITEM_TRANSFERRED", taken.replace("loved", "liked")));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_TRANSFERRED", taken.replace("loved", "stolen")));
        assertEquals("Mira offers 1 × kit to Warden, who does not accept this gift.",
                state(SupportedLocale.EN, "GIFT_DECLINED", given));
        assertEquals("Mira offre 1 × kit a Warden, che non accetta questo dono.", state(SupportedLocale.IT, "GIFT_DECLINED", given));

        String trade = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN + "\","
                + "\"offered\":[{\"definitionId\":\"arrows\",\"quantity\":10}],"
                + "\"requested\":[{\"definitionId\":\"potion\",\"quantity\":1},{\"definitionId\":\"ring\",\"quantity\":2}]}";
        assertEquals("Mira trades with Warden: gives 10 × arrows, receives 1 × potion, 2 × ring.",
                state(SupportedLocale.EN, "ITEM_TRADED", trade));
        assertEquals("Mira scambia con Warden: offre 10 × arrows, riceve 1 × potion, 2 × ring.",
                state(SupportedLocale.IT, "ITEM_TRADED", trade));

        String worn = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"sword\",\"slot\":\"main-hand\",\"hands\":1}";
        assertEquals("Mira equips sword (main-hand).", state(SupportedLocale.EN, "ITEM_EQUIPPED", worn));
        assertEquals("Mira unequips sword (main-hand).", state(SupportedLocale.EN, "ITEM_UNEQUIPPED", worn));
        assertEquals("Mira indossa sword (main-hand).", state(SupportedLocale.IT, "ITEM_EQUIPPED", worn));
        assertEquals("Mira rimuove sword (main-hand).", state(SupportedLocale.IT, "ITEM_UNEQUIPPED", worn));
    }

    /** A learned name is the one statement with the label and the name; without either there is no statement. */
    @Test
    void statesALearnedName() {
        String learned = "{\"actorId\":\"" + PLAYER + "\",\"personActorId\":\"" + WARDEN
                + "\",\"knownAs\":\"Ferry keeper\",\"name\":\"Mara\"}";
        assertEquals("Mira learns that Ferry keeper is called Mara.", state(SupportedLocale.EN, "NAME_LEARNED", learned));
        assertEquals("Mira scopre che Ferry keeper si chiama Mara.", state(SupportedLocale.IT, "NAME_LEARNED", learned));
        assertNull(state(SupportedLocale.EN, "NAME_LEARNED", learned.replace("\"name\"", "\"other\"")));
        assertNull(state(SupportedLocale.EN, "NAME_LEARNED", learned.replace("\"knownAs\"", "\"other\"")));
        // Told by somebody else, who is named; one who cannot be named leaves no statement.
        String told = learned.replace("}", ",\"informantActorId\":\"" + WARDEN + "\"}");
        assertEquals("Warden tells Mira that Ferry keeper is called Mara.", state(SupportedLocale.EN, "NAME_LEARNED", told));
        assertEquals("Warden dice a Mira che Ferry keeper si chiama Mara.", state(SupportedLocale.IT, "NAME_LEARNED", told));
        assertNull(state(SupportedLocale.EN, "NAME_LEARNED", learned.replace("}", ",\"informantActorId\":\"" + new UUID(9, 9) + "\"}")));
    }

    /** A told fact is stated as the author's words from the person who tells them; without the words there is no statement. */
    @Test
    void statesAToldFact() {
        String told = "{\"actorId\":\"" + PLAYER + "\",\"informantActorId\":\"" + WARDEN
                + "\",\"statement\":\"The stones were moved.\",\"locale\":\"en\"}";
        assertEquals("Warden tells Mira: \"The stones were moved.\"", state(SupportedLocale.EN, "FACT_LEARNED", told));
        assertEquals("Warden dice a Mira: \"The stones were moved.\"", state(SupportedLocale.IT, "FACT_LEARNED", told));
        assertNull(state(SupportedLocale.EN, "FACT_LEARNED", told.replace("\"statement\"", "\"other\"")));
        // What the character found out by an activity has no informant; one who is there but cannot be named leaves no statement.
        String found = told.replace("\"informantActorId\"", "\"other\"");
        assertEquals("Mira finds out: \"The stones were moved.\"", state(SupportedLocale.EN, "FACT_LEARNED", found));
        assertEquals("Mira scopre: \"The stones were moved.\"", state(SupportedLocale.IT, "FACT_LEARNED", found));
        assertNull(state(SupportedLocale.EN, "FACT_LEARNED", told.replace(WARDEN.toString(), new UUID(9, 9).toString())));
        assertTrue(EventStatements.referencedActors(tools.jackson.databind.json.JsonMapper.shared().readTree(told)).contains(WARDEN));
    }

    /** A rumor is stated as one, from the person who passes it on; nothing in the statement says whether it is so. */
    @Test
    void statesARumorAsOne() {
        String heard = "{\"actorId\":\"" + PLAYER + "\",\"informantActorId\":\"" + WARDEN
                + "\",\"statement\":\"The bridge will fall.\",\"locale\":\"en\"}";
        assertEquals("Warden passes on a rumor to Mira: \"The bridge will fall.\"", state(SupportedLocale.EN, "RUMOR_HEARD", heard));
        assertEquals("Warden riporta a Mira una voce: \"The bridge will fall.\"", state(SupportedLocale.IT, "RUMOR_HEARD", heard));
        assertNull(state(SupportedLocale.EN, "RUMOR_HEARD", heard.replace("\"statement\"", "\"other\"")));
    }

    /**
     * A promise is stated with who made it, its time to the minute and, when it ends, its words and how it ended. A cause nobody knows,
     * a person without a name or a moment outside the clock leaves no statement.
     */
    @Test
    void statesAPromiseAndItsEnd() {
        String parties = "{\"actorId\":\"" + PLAYER + "\",\"debtorActorId\":\"" + PLAYER + "\",\"creditorActorId\":\"" + WARDEN + "\"";
        assertEquals("The words of Mira are a promise to Warden.", state(SupportedLocale.EN, "PROMISE_MADE", parties + "}"));
        assertEquals("The words of Mira are a promise to Warden. It is due by 18:05 on day 2.",
                state(SupportedLocale.EN, "PROMISE_MADE", parties + ",\"dueWorldTime\":151500}"));
        assertEquals("Le parole di Mira sono una promessa a Warden. Il termine è il giorno 2 alle 18:05.",
                state(SupportedLocale.IT, "PROMISE_MADE", parties + ",\"dueWorldTime\":151500}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_MADE", parties + ",\"dueWorldTime\":-1}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_MADE", parties + ",\"dueWorldTime\":\"soon\"}"));

        String end = parties + ",\"statement\":\"I will come back.\",\"locale\":\"en\"";
        assertEquals("Mira tells Warden that this promise is kept: \"I will come back.\"",
                state(SupportedLocale.EN, "PROMISE_KEPT", end + ",\"basis\":\"word\"}"));
        assertEquals("Con il ritorno da Warden, Mira mantiene questa promessa: \"I will come back.\"",
                state(SupportedLocale.IT, "PROMISE_KEPT", end + ",\"basis\":\"return\"}"));
        assertEquals("Mira mantiene questa promessa a Warden, perché la missione è completata: \"I will come back.\"",
                state(SupportedLocale.IT, "PROMISE_KEPT", end + ",\"basis\":\"quest\"}"));
        assertEquals("Il tempo è scaduto e Mira non mantiene questa promessa a Warden: \"I will come back.\"",
                state(SupportedLocale.IT, "PROMISE_BROKEN", end + ",\"cause\":\"late\"}"));
        assertEquals("The quest has failed and Mira cannot keep this promise to Warden: \"I will come back.\"",
                state(SupportedLocale.EN, "PROMISE_BROKEN", end + ",\"cause\":\"failed\"}"));
        assertEquals("Warden scioglie Mira da questa promessa: \"I will come back.\"",
                state(SupportedLocale.IT, "PROMISE_RELEASED", end + "}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_KEPT", end + "}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_BROKEN", end + ",\"cause\":\"other\"}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_RELEASED", parties + "}"));
        assertNull(state(SupportedLocale.EN, "PROMISE_RELEASED", end.replace(WARDEN.toString(), new UUID(9, 9).toString()) + "}"));
        assertTrue(EventStatements.referencedActors(tools.jackson.databind.json.JsonMapper.shared().readTree(end + "}")).contains(WARDEN));
    }

    /** A debt is stated with what is owed and until when, and never as words somebody said (P22.12-D2, ADR 0103). */
    @Test
    void statesADebtAndItsEnd() {
        String debt = "{\"actorId\":\"" + PLAYER + "\",\"debtorActorId\":\"" + PLAYER + "\",\"creditorActorId\":\"" + WARDEN
                + "\",\"definitionId\":\"coin\",\"quantity\":20,\"statement\":\"Hand over 20 × Coin.\",\"locale\":\"en\"";
        String made = debt + ",\"basis\":\"debt\",\"dueWorldTime\":151500}";
        assertEquals("Mira now owes Warden, by 18:05 on day 2: \"Hand over 20 × Coin.\"", state(SupportedLocale.EN, "PROMISE_MADE", made));
        assertEquals("Mira ora deve a Warden, entro il giorno 2 alle 18:05: \"Hand over 20 × Coin.\"",
                state(SupportedLocale.IT, "PROMISE_MADE", made));
        for (String lost : List.of("statement", "dueWorldTime", "creditorActorId")) {
            assertNull(state(SupportedLocale.EN, "PROMISE_MADE", made.replace("\"" + lost + "\"", "\"other\"")), lost);
        }
        assertEquals("Mira gives Warden what was owed: \"Hand over 20 × Coin.\"",
                state(SupportedLocale.EN, "PROMISE_KEPT", debt + ",\"basis\":\"debt\"}"));
        assertEquals("Mira dà a Warden quanto doveva: \"Hand over 20 × Coin.\"",
                state(SupportedLocale.IT, "PROMISE_KEPT", debt + ",\"basis\":\"debt\"}"));
        assertEquals("Nobody asks Mira any more for what was owed to Warden, and the debt ends without blame: \"Hand over 20 × Coin.\"",
                state(SupportedLocale.EN, "PROMISE_RELEASED", debt + ",\"cause\":\"gone\"}"));
        assertEquals("Nessuno chiede più a Mira ciò che doveva a Warden, e il debito finisce senza colpa: \"Hand over 20 × Coin.\"",
                state(SupportedLocale.IT, "PROMISE_RELEASED", debt + ",\"cause\":\"gone\"}"));
    }

    /** A meeting is stated with its place and time, whatever comes of it, and never as words somebody said (P22.10-D, ADR 0096). */
    @Test
    void statesAMeetingAndItsEnd() {
        String terms = ",\"statement\":\"Meeting: Grove.\",\"locale\":\"en\"";
        String parties = "{\"actorId\":\"" + PLAYER + "\",\"debtorActorId\":\"" + PLAYER + "\",\"creditorActorId\":\"" + WARDEN + "\"";
        String made = parties + ",\"basis\":\"meeting\",\"fromWorldTime\":18000,\"dueWorldTime\":43200" + terms + "}";
        assertEquals("Warden agrees to meet Mira: \"Meeting: Grove.\"", state(SupportedLocale.EN, "PROMISE_MADE", made));
        assertEquals("Warden accetta di incontrare Mira: \"Meeting: Grove.\"", state(SupportedLocale.IT, "PROMISE_MADE", made));
        assertNull(state(SupportedLocale.EN, "PROMISE_MADE", made.replace("\"statement\"", "\"other\"")));
        String declined = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN + "\"" + terms + "}";
        assertEquals("Warden does not agree to meet Mira: \"Meeting: Grove.\"", state(SupportedLocale.EN, "MEETING_DECLINED", declined));
        assertEquals("Warden non accetta di incontrare Mira: \"Meeting: Grove.\"",
                state(SupportedLocale.IT, "MEETING_DECLINED", declined));
        assertNull(state(SupportedLocale.EN, "MEETING_DECLINED", declined.replace(WARDEN.toString(), new UUID(9, 9).toString())));

        String end = parties + terms;
        assertEquals("Mira and Warden meet as agreed: \"Meeting: Grove.\"",
                state(SupportedLocale.EN, "PROMISE_KEPT", end + ",\"basis\":\"meeting\"}"));
        assertEquals("Mira e Warden si incontrano come stabilito: \"Meeting: Grove.\"",
                state(SupportedLocale.IT, "PROMISE_KEPT", end + ",\"basis\":\"meeting\"}"));
        assertEquals("The time is over and Mira has not come to the meeting with Warden: \"Meeting: Grove.\"",
                state(SupportedLocale.EN, "PROMISE_BROKEN", end + ",\"cause\":\"missed\"}"));
        assertEquals("Il tempo è scaduto e Mira manca all'incontro con Warden: \"Meeting: Grove.\"",
                state(SupportedLocale.IT, "PROMISE_BROKEN", end + ",\"cause\":\"missed\"}"));
        assertEquals("Warden does not come to the meeting with Mira, and the promise ends without blame: \"Meeting: Grove.\"",
                state(SupportedLocale.EN, "PROMISE_RELEASED", end + ",\"cause\":\"absent\"}"));
        assertEquals("Warden non viene all'incontro con Mira, e la promessa finisce senza colpa: \"Meeting: Grove.\"",
                state(SupportedLocale.IT, "PROMISE_RELEASED", end + ",\"cause\":\"absent\"}"));
        assertEquals("Warden already travels with Mira, and the promise ends without blame: \"Meeting: Grove.\"",
                state(SupportedLocale.EN, "PROMISE_RELEASED", end + ",\"cause\":\"together\"}"));
        assertEquals("Warden è già in viaggio con Mira, e la promessa finisce senza colpa: \"Meeting: Grove.\"",
                state(SupportedLocale.IT, "PROMISE_RELEASED", end + ",\"cause\":\"together\"}"));
    }

    /**
     * What becomes of somebody is stated as the rule has it and then in the author's words. A change nobody knows, a person without a
     * name or missing words leave no statement.
     */
    @Test
    void statesWhatBecomesOfSomebody() {
        String change = "{\"actorId\":\"" + PLAYER + "\",\"subjectActorId\":\"" + WARDEN + "\",\"before\":\"active\",\"after\":\"dead\","
                + "\"statement\":\"He falls.\",\"locale\":\"en\"}";
        assertEquals("Warden dies. This is what happens: \"He falls.\"", state(SupportedLocale.EN, "LIFE_CHANGED", change));
        assertEquals("Warden muore. Ecco che cosa succede: \"He falls.\"", state(SupportedLocale.IT, "LIFE_CHANGED", change));
        assertEquals("Warden leaves these parts. This is what happens: \"He falls.\"",
                state(SupportedLocale.EN, "LIFE_CHANGED", change.replace("dead", "away")));
        assertEquals("Warden perde la libertà. Ecco che cosa succede: \"He falls.\"",
                state(SupportedLocale.IT, "LIFE_CHANGED", change.replace("dead", "captive")));
        String back = change.replace("\"after\":\"dead\"", "\"after\":\"active\"");
        assertEquals("Warden is free again. This is what happens: \"He falls.\"",
                state(SupportedLocale.EN, "LIFE_CHANGED", back.replace("\"before\":\"active\"", "\"before\":\"captive\"")));
        assertEquals("Warden è di ritorno. Ecco che cosa succede: \"He falls.\"",
                state(SupportedLocale.IT, "LIFE_CHANGED", back.replace("\"before\":\"active\"", "\"before\":\"away\"")));
        for (String unknown : List.of(change.replace("dead", "asleep"), change.replace("\"statement\":\"He falls.\",", ""),
                change.replace("\"before\":\"active\",", ""), change.replace(WARDEN.toString(), new UUID(9, 9).toString()))) {
            assertNull(state(SupportedLocale.EN, "LIFE_CHANGED", unknown), unknown);
        }
        assertTrue(EventStatements.referencedActors(tools.jackson.databind.json.JsonMapper.shared().readTree(change)).contains(WARDEN));
    }

    /** A dated event is told with its moment, because a long wait may have left it behind, and with the author's words (P22.10-B). */
    @Test
    void statesADatedEvent() {
        String event = "{\"eventId\":\"night-market\",\"name\":\"Night Market\",\"locale\":\"en\",\"at\":237600,"
                + "\"statement\":\"Stalls open.\",\"placeId\":\"grove\"}";
        assertEquals("\"Night Market\" happens at 18:00 on day 3 (place: grove). In detail: \"Stalls open.\"",
                state(SupportedLocale.EN, "DATED_EVENT", event));
        assertEquals("\"Night Market\" accade il giorno 3 alle 18:00 (luogo: grove). Nel dettaglio: \"Stalls open.\"",
                state(SupportedLocale.IT, "DATED_EVENT", event));
        String bare = "{\"eventId\":\"comet\",\"name\":\"The Comet\",\"locale\":\"en\",\"at\":86400}";
        assertEquals("\"The Comet\" happens at 00:00 on day 2.", state(SupportedLocale.EN, "DATED_EVENT", bare));
        assertNull(state(SupportedLocale.EN, "DATED_EVENT", bare.replace("86400", "-1")));
        assertNull(state(SupportedLocale.EN, "DATED_EVENT", bare.replace("\"name\":\"The Comet\",", "")));
        assertNull(state(SupportedLocale.EN, "DATED_EVENT", event.replace("\"grove\"", "3")));
    }

    /** Travel states its duration only when the link took time; rest and recovery state their numbers in both locales. */
    @Test
    void statesTimeAndRestEvents() {
        String instant = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\",\"seconds\":0}";
        assertEquals("Mira moved from trailhead to grove.", state(SupportedLocale.EN, "ACTOR_MOVED", instant));
        String legacy = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\"}";
        assertEquals("Mira moved from trailhead to grove.", state(SupportedLocale.EN, "ACTOR_MOVED", legacy));
        String trip = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\",\"seconds\":2700}";
        assertEquals("Mira moved from trailhead to grove. The trip takes 45 minutes.", state(SupportedLocale.EN, "ACTOR_MOVED", trip));
        assertEquals("Spostamento di Mira: da trailhead a grove. Il viaggio dura 45 minuti.",
                state(SupportedLocale.IT, "ACTOR_MOVED", trip));
        String brief = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"a\",\"to\":\"b\",\"seconds\":60}";
        assertEquals("Mira moved from a to b. The trip takes 1 minute.", state(SupportedLocale.EN, "ACTOR_MOVED", brief));
        assertEquals("Spostamento di Mira: da a a b. Il viaggio dura 1 minuto.", state(SupportedLocale.IT, "ACTOR_MOVED", brief));
        String odd = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"a\",\"to\":\"b\",\"seconds\":90}";
        assertEquals("Mira moved from a to b. The trip takes 90 seconds.", state(SupportedLocale.EN, "ACTOR_MOVED", odd));

        String done = "{\"actorId\":\"" + PLAYER + "\",\"restId\":\"night\",\"interrupted\":false,\"seconds\":28800}";
        assertEquals("Mira completes the rest night after 480 minutes.", state(SupportedLocale.EN, "REST_COMPLETED", done));
        assertEquals("Mira completa il riposo night dopo 480 minuti.", state(SupportedLocale.IT, "REST_COMPLETED", done));
        String cut = "{\"actorId\":\"" + PLAYER + "\",\"restId\":\"night\",\"interrupted\":true,\"seconds\":14400}";
        assertEquals("Mira is interrupted during the rest night after 240 minutes.", state(SupportedLocale.EN, "REST_INTERRUPTED", cut));
        assertEquals("Mira interrompe il riposo night dopo 240 minuti.", state(SupportedLocale.IT, "REST_INTERRUPTED", cut));
        String recovered = "{\"actorId\":\"" + PLAYER + "\",\"resourceKey\":\"vigor\",\"amount\":5,\"before\":3,\"after\":8}";
        assertEquals("Mira recovers 5 vigor (from 3 to 8).", state(SupportedLocale.EN, "RESOURCE_RECOVERED", recovered));
        assertEquals("Mira recupera 5 di vigor (da 3 a 8).", state(SupportedLocale.IT, "RESOURCE_RECOVERED", recovered));
        String ended = "{\"actorId\":\"" + PLAYER + "\",\"conditionId\":\"dazed\"}";
        assertEquals("Mira is no longer dazed.", state(SupportedLocale.EN, "CONDITION_REMOVED", ended));
        assertEquals("Mira non è più soggetto a dazed.", state(SupportedLocale.IT, "CONDITION_REMOVED", ended));
        // Incomplete payloads fall back to the receipt instead of guessing a number.
        assertEquals(null, state(SupportedLocale.EN, "REST_COMPLETED", "{\"actorId\":\"" + PLAYER + "\",\"restId\":\"night\"}"));
        assertEquals(null, state(SupportedLocale.EN, "RESOURCE_RECOVERED", "{\"actorId\":\"" + PLAYER + "\",\"resourceKey\":\"vigor\"}"));
    }

    /** An attempt says how it went with the author's words and without a figure; a result without its verdict is not told (P22.12-A). */
    @Test
    void statesHowAnAttemptWent() {
        String up = "{\"actorId\":\"" + PLAYER + "\",\"activityId\":\"climb\",\"name\":\"Climb the Roof\",\"locale\":\"en\","
                + "\"seconds\":1800,\"day\":1,\"attempt\":{\"success\":true,\"bonus\":4,\"dice\":[7,5]},"
                + "\"result\":\"You are up.\",\"resultLocale\":\"en\"}";
        String down = up.replace("true", "false").replace("You are up.", "You slide down.");
        assertEquals("Mira spends 30 minutes on this activity: \"Climb the Roof\". The attempt succeeds: \"You are up.\"",
                state(SupportedLocale.EN, "ACTIVITY_DONE", up));
        assertEquals("Mira spends 30 minutes on this activity: \"Climb the Roof\". The attempt does not succeed: \"You slide down.\"",
                state(SupportedLocale.EN, "ACTIVITY_DONE", down));
        assertEquals("Mira si dedica per 30 minuti a questa attività: \"Climb the Roof\". Il tentativo riesce: \"You are up.\"",
                state(SupportedLocale.IT, "ACTIVITY_DONE", up));
        assertEquals("Mira si dedica per 30 minuti a questa attività: \"Climb the Roof\". Il tentativo non riesce: \"You slide down.\"",
                state(SupportedLocale.IT, "ACTIVITY_DONE", down));
        assertEquals(null, state(SupportedLocale.EN, "ACTIVITY_DONE", up.replace("\"success\":true,", "")));
        assertEquals(null, state(SupportedLocale.EN, "ACTIVITY_DONE", up.replace("\"result\":\"You are up.\",", "")));
        // The longest texts a pack can have, the longest wait of a day, and room for the longest name of a character.
        String longest = down.replace("Climb the Roof", "n".repeat(80)).replace("You slide down.", "r".repeat(300))
                .replace("\"seconds\":1800", "\"seconds\":86400,\"statement\":\"" + "d".repeat(400) + "\"");
        for (SupportedLocale locale : SupportedLocale.values()) {
            assertTrue(state(locale, "ACTIVITY_DONE", longest).length() <= 1_000 - (120 - "Mira".length()),
                    "what the narrator can be given");
        }
    }

    /** A step says what was tried, whether it helped or offended and what became of it, without a figure (P22.12-B). */
    @Test
    void statesHowAContestGoes() {
        String open = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN + "\",\"contestId\":\"warden/key\","
                + "\"name\":\"The tower key\",\"locale\":\"en\",\"stepId\":\"ask\",\"statement\":\"Ask for it\","
                + "\"statementLocale\":\"en\",\"round\":1,\"day\":1,\"gained\":0,\"pressed\":1,\"goal\":2,\"pressure\":1}";
        String en = "Mira talks with Warden; at stake is \"The tower key\": \"Ask for it\".";
        String it = "Mira parla con Warden, in gioco c'è \"The tower key\": \"Ask for it\".";
        assertEquals(en + " It does not help. Nothing is decided yet.", state(SupportedLocale.EN, "CONTEST_STEP", open));
        assertEquals(it + " Non serve. Nulla è ancora deciso.", state(SupportedLocale.IT, "CONTEST_STEP", open));
        String won = open.replace("\"gained\":0", "\"gained\":1,\"result\":\"won\",\"outcome\":\"It is yours.\"");
        assertEquals(en + " It helps. In the end it is won: \"It is yours.\"", state(SupportedLocale.EN, "CONTEST_STEP", won));
        assertEquals(it + " Aiuta. Alla fine il confronto è vinto: \"It is yours.\"", state(SupportedLocale.IT, "CONTEST_STEP", won));
        String lost = open.replace("\"gained\":0", "\"gained\":2,\"offence\":\"It is loud\",\"result\":\"lost\",\"outcome\":\"Go away.\"");
        assertEquals(en + " It helps a lot. It offends: \"It is loud\". In the end it is lost: \"Go away.\"",
                state(SupportedLocale.EN, "CONTEST_STEP", lost));
        assertEquals(it + " Aiuta molto. Offende: \"It is loud\". Alla fine il confronto è perso: \"Go away.\"",
                state(SupportedLocale.IT, "CONTEST_STEP", lost));
        for (String broken : List.of(open.replace("\"gained\":0,", ""), open.replace("\"gained\":0", "\"gained\":-1"),
                open.replace("\"name\":\"The tower key\",", ""), open.replace("\"statement\":\"Ask for it\",", ""),
                open.replace("\"counterpartyActorId\":\"" + WARDEN + "\",", ""), won.replace(",\"outcome\":\"It is yours.\"", ""),
                won.replace("\"result\":\"won\",", ""), won.replace("\"won\"", "\"open\""), lost.replace("\"It is loud\"", "7"))) {
            assertEquals(null, state(SupportedLocale.EN, "CONTEST_STEP", broken), broken);
        }
        // The longest texts a pack can have, and room for the longest names of both.
        String longest = lost.replace("The tower key", "n".repeat(80)).replace("Ask for it", "s".repeat(160))
                .replace("It is loud", "w".repeat(80)).replace("Go away.", "o".repeat(300));
        for (SupportedLocale locale : SupportedLocale.values()) {
            assertTrue(state(locale, "CONTEST_STEP", longest).length() <= 1_000 - (240 - "MiraWarden".length()),
                    "what the narrator can be given");
        }
    }

    /** An activity is told with the author's name and words for it, and what it used up is told like any item (P22.10-C). */
    @Test
    void statesActivitiesInBothLocales() {
        String plain = "{\"actorId\":\"" + PLAYER + "\",\"activityId\":\"sweep\",\"name\":\"Sweep the Yard\",\"locale\":\"en\","
                + "\"seconds\":3600,\"day\":1}";
        assertEquals("Mira spends 60 minutes on this activity: \"Sweep the Yard\".", state(SupportedLocale.EN, "ACTIVITY_DONE", plain));
        assertEquals("Mira si dedica per 60 minuti a questa attività: \"Sweep the Yard\".",
                state(SupportedLocale.IT, "ACTIVITY_DONE", plain));
        String told = plain.replace("\"day\":1", "\"day\":1,\"statement\":\"You sweep by lantern light.\"");
        assertEquals("Mira spends 60 minutes on this activity: \"Sweep the Yard\". In detail: \"You sweep by lantern light.\"",
                state(SupportedLocale.EN, "ACTIVITY_DONE", told));
        assertEquals("Mira si dedica per 60 minuti a questa attività: \"Sweep the Yard\". Nel dettaglio: \"You sweep by lantern light.\"",
                state(SupportedLocale.IT, "ACTIVITY_DONE", told));
        String spent = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"coin\",\"quantity\":5}";
        assertEquals("Mira uses up 5 × coin.", state(SupportedLocale.EN, "ITEM_SPENT", spent));
        assertEquals("Mira consuma 5 × coin.", state(SupportedLocale.IT, "ITEM_SPENT", spent));
        assertEquals(null, state(SupportedLocale.EN, "ACTIVITY_DONE", plain.replace("\"seconds\":3600,", "")));
        assertEquals(null, state(SupportedLocale.EN, "ACTIVITY_DONE", plain.replace("\"day\":1", "\"day\":1,\"statement\":7")));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_SPENT", "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"coin\"}"));
    }

    /** A moment is told in the author's words, and the narrator is told whose decision it is (P22.11). */
    @Test
    void statesMomentsInBothLocales() {
        String began = "{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"gate\",\"name\":\"At the Gate\",\"locale\":\"en\","
                + "\"statement\":\"A lantern sways.\",\"statementLocale\":\"en\",\"offer\":1,\"open\":true,\"turn\":4,\"day\":1,"
                + "\"placeId\":\"trailhead\"}";
        assertEquals("The scene \"At the Gate\" begins: \"A lantern sways.\" It is now up to Mira to decide.",
                state(SupportedLocale.EN, "MOMENT_BEGAN", began));
        assertEquals("Comincia la scena \"At the Gate\": \"A lantern sways.\" Ora tocca a Mira decidere.",
                state(SupportedLocale.IT, "MOMENT_BEGAN", began));
        assertEquals("The scene \"At the Gate\" begins: \"A lantern sways.\"",
                state(SupportedLocale.EN, "MOMENT_BEGAN", began.replace("\"open\":true", "\"open\":false")));
        assertEquals(null, state(SupportedLocale.EN, "MOMENT_BEGAN", began.replace("\"open\":true,", "")));
        assertEquals(null, state(SupportedLocale.EN, "MOMENT_BEGAN", began.replace("\"statement\":\"A lantern sways.\",", "")));

        String passed = "{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"gate\",\"name\":\"At the Gate\",\"locale\":\"en\","
                + "\"over\":false,\"day\":1}";
        assertEquals("The scene \"At the Gate\" passes without a decision of Mira.", state(SupportedLocale.EN, "MOMENT_ENDED", passed));
        assertEquals("La scena \"At the Gate\" passa senza una decisione di Mira.", state(SupportedLocale.IT, "MOMENT_ENDED", passed));
        String silent = passed.replace("\"over\":false", "\"over\":true,\"choiceId\":\"otherwise\",\"statement\":\"It goes out.\"");
        assertEquals("The scene \"At the Gate\" passes without a decision of Mira. What follows: \"It goes out.\"",
                state(SupportedLocale.EN, "MOMENT_ENDED", silent));
        String chosen = silent.replace("\"otherwise\"", "\"light\",\"choice\":\"Light it\"").replace("goes out", "burns");
        assertEquals("In the scene \"At the Gate\" Mira decides: \"Light it\". What follows: \"It burns.\"",
                state(SupportedLocale.EN, "MOMENT_ENDED", chosen));
        assertEquals("Nella scena \"At the Gate\" Mira decide così: \"Light it\". Ne segue: \"It burns.\"",
                state(SupportedLocale.IT, "MOMENT_ENDED", chosen));
        assertEquals(null, state(SupportedLocale.EN, "MOMENT_ENDED", chosen.replace("\"Light it\"", "7")));
    }

    /** An ending is told by its name and the author's epilogue, and nothing says that the game is over (P22.11-C). */
    @Test
    void statesEndingsInBothLocales() {
        String reached = "{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"lamp\",\"name\":\"The Last Lamp\",\"locale\":\"en\","
                + "\"route\":\"main\",\"statement\":\"It burned until spring.\",\"statementLocale\":\"en\",\"day\":4}";
        assertEquals("The story reaches the ending \"The Last Lamp\": \"It burned until spring.\"",
                state(SupportedLocale.EN, "ENDING_REACHED", reached));
        assertEquals("La storia arriva al finale \"The Last Lamp\": \"It burned until spring.\"",
                state(SupportedLocale.IT, "ENDING_REACHED", reached));
        assertEquals(null, state(SupportedLocale.EN, "ENDING_REACHED", reached.replace("\"statement\"", "\"words\"")));
        String longest = reached.replace("The Last Lamp", "n".repeat(80)).replace("It burned until spring.", "e".repeat(800));
        for (SupportedLocale locale : SupportedLocale.values()) {
            assertTrue(state(locale, "ENDING_REACHED", longest).length() <= 1_000, "what the narrator can be given");
        }
    }

    /** What comes of a lost fight is told in the author's words, then what is gone and where the character is now (P22.12-D). */
    @Test
    void statesWhatFollowsADefeat() {
        String lost = "{\"actorId\":\"" + PLAYER + "\",\"encounterId\":\"" + UUID.randomUUID() + "\",\"defeatId\":\"left\","
                + "\"statement\":\"You get up alone.\",\"locale\":\"en\",\"seconds\":0}";
        assertEquals("The fight is lost for Mira. This is what follows: \"You get up alone.\"",
                state(SupportedLocale.EN, "DEFEAT_SUFFERED", lost));
        assertEquals("Lo scontro è perso per Mira. Ecco che cosa ne segue: \"You get up alone.\"",
                state(SupportedLocale.IT, "DEFEAT_SUFFERED", lost));
        String carried = lost.replace("\"seconds\":0", "\"seconds\":5400,\"byActorId\":\"" + WARDEN + "\"");
        assertEquals("The fight is lost for Mira. Warden carries Mira away from there. This is what follows: \"You get up alone.\" "
                + "Time passed: 90 minutes.", state(SupportedLocale.EN, "DEFEAT_SUFFERED", carried));
        assertEquals("Lo scontro è perso per Mira. Warden porta Mira via da lì. Ecco che cosa ne segue: \"You get up alone.\" "
                + "Tempo trascorso: 90 minuti.", state(SupportedLocale.IT, "DEFEAT_SUFFERED", carried));
        assertEquals(null, state(SupportedLocale.EN, "DEFEAT_SUFFERED", carried.replace(WARDEN.toString(), "somebody")));
        assertEquals(List.of(PLAYER, WARDEN), EventStatements.referencedActors(JSON.readTree(carried)), "whose names are looked up");
        assertEquals(null, state(SupportedLocale.EN, "DEFEAT_SUFFERED", lost.replace("\"statement\"", "\"words\"")));
        for (SupportedLocale locale : SupportedLocale.values()) {
            assertTrue(state(locale, "DEFEAT_SUFFERED", carried.replace("You get up alone.", "o".repeat(400))).length() <= 1_000,
                    "what the narrator can be given");
        }

        String taken = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"coin\",\"quantity\":5}";
        assertEquals("Mira loses 5 × coin.", state(SupportedLocale.EN, "ITEM_TAKEN", taken));
        assertEquals("Mira perde 5 × coin.", state(SupportedLocale.IT, "ITEM_TAKEN", taken));
        String moved = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\",\"cause\":\"defeat\"}";
        assertEquals("After the lost fight Mira is somewhere else: from trailhead to grove.",
                state(SupportedLocale.EN, "ACTOR_MOVED", moved));
        assertEquals("Dopo lo scontro perso Mira si ritrova altrove: da trailhead a grove.",
                state(SupportedLocale.IT, "ACTOR_MOVED", moved));
        assertEquals(null, state(SupportedLocale.EN, "ACTOR_MOVED", moved.replace("\"defeat\"", "\"storm\"")), "an unknown cause");
    }

    /** Encounter entry states the template and the player's zone, and a declared opening strike (P11.1). */
    @Test
    void statesEncounterEntry() {
        String plain = "{\"actorId\":\"" + PLAYER + "\",\"templateId\":\"trail-ambush\",\"zone\":\"entry\"}";
        assertEquals("Combat trail-ambush begins: Mira stands in zone entry.",
                state(SupportedLocale.EN, "ENCOUNTER_STARTED", plain));
        assertEquals("Inizia il combattimento trail-ambush: Mira si trova nella zona entry.",
                state(SupportedLocale.IT, "ENCOUNTER_STARTED", plain));
        String strike = "{\"actorId\":\"" + PLAYER + "\",\"templateId\":\"trail-ambush\",\"zone\":\"entry\","
                + "\"openingStrike\":\"raider\"}";
        assertEquals("Combat trail-ambush begins: Mira stands in zone entry. Opening strike declared against raider.",
                state(SupportedLocale.EN, "ENCOUNTER_STARTED", strike));
        assertEquals("Inizia il combattimento trail-ambush: Mira si trova nella zona entry. Attacco d'apertura "
                + "dichiarato contro raider.", state(SupportedLocale.IT, "ENCOUNTER_STARTED", strike));
        // A malformed strike or a missing zone falls back to the receipt.
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_STARTED", strike.replace("\"raider\"", "7")));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_STARTED", plain.replace("\"zone\"", "\"area\"")));
    }

    /**
     * Tactical events (P11.2) state the initiative order, round boundaries, activations, zone moves, combat speech and
     * declared actions in both locales; the player is named through the actor, other participants by roster ID.
     */
    @Test
    void statesTacticalEvents() {
        String order = "{\"order\":[{\"participantId\":\"player\",\"total\":17},{\"participantId\":\"raider\",\"total\":13}]}";
        assertEquals("Initiative is rolled: player 17, raider 13.", state(SupportedLocale.EN, "INITIATIVE_ROLLED", order));
        assertEquals("Iniziativa tirata: player 17, raider 13.", state(SupportedLocale.IT, "INITIATIVE_ROLLED", order));
        assertEquals(null, state(SupportedLocale.EN, "INITIATIVE_ROLLED", "{\"order\":[{\"participantId\":\"player\"}]}"));
        assertEquals("Round 2 begins.", state(SupportedLocale.EN, "ROUND_STARTED", "{\"round\":2}"));
        assertEquals("Inizia il round 2.", state(SupportedLocale.IT, "ROUND_STARTED", "{\"round\":2}"));
        assertEquals("Round 1 ends: 8 seconds pass.", state(SupportedLocale.EN, "ROUND_ENDED", "{\"round\":1,\"seconds\":8}"));
        assertEquals("Il round 1 termina: trascorrono 8 secondi.",
                state(SupportedLocale.IT, "ROUND_ENDED", "{\"round\":1,\"seconds\":8}"));
        String mine = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"actionPoints\":3,\"unusedActionPoints\":2}";
        assertEquals("Mira acts with 3 action points.", state(SupportedLocale.EN, "ACTIVATION_STARTED", mine));
        assertEquals("Turno di Mira: 3 punti azione.", state(SupportedLocale.IT, "ACTIVATION_STARTED", mine));
        String theirs = "{\"participantId\":\"raider\",\"unusedActionPoints\":3}";
        assertEquals("raider ends the turn; 3 action points expire.", state(SupportedLocale.EN, "ACTIVATION_ENDED", theirs));
        assertEquals("Fine del turno di raider: scadono 3 punti azione.",
                state(SupportedLocale.IT, "ACTIVATION_ENDED", theirs));
        String moved = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"from\":\"entry\",\"to\":\"yard\",\"actionPoints\":1}";
        assertEquals("Mira moves from zone entry to zone yard for 1 action point.",
                state(SupportedLocale.EN, "PARTICIPANT_MOVED", moved));
        assertEquals("Spostamento di Mira: dalla zona entry alla zona yard (1 punto azione).",
                state(SupportedLocale.IT, "PARTICIPANT_MOVED", moved));
        String words = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"recipientId\":\"raider\",\"text\":\"Why?\"}";
        assertEquals("Mira says to raider: \"Why?\"", state(SupportedLocale.EN, "COMBAT_SPEECH", words));
        assertEquals("Mira dice a raider: \"Why?\"", state(SupportedLocale.IT, "COMBAT_SPEECH", words));
        String social = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"actionId\":\"demand-passage\","
                + "\"kind\":\"social\",\"intent\":\"negotiate\",\"targetId\":\"smuggler\",\"actionPoints\":1}";
        assertEquals("Mira attempts demand-passage (negotiate) with smuggler for 1 action point.",
                state(SupportedLocale.EN, "INTERACTION_ATTEMPTED", social));
        assertEquals("Mira tenta demand-passage (negotiate) con smuggler (1 punto azione).",
                state(SupportedLocale.IT, "INTERACTION_ATTEMPTED", social));
        String scene = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"actionId\":\"unbar-gate\","
                + "\"kind\":\"scene\",\"passage\":{\"from\":\"booth\",\"to\":\"gate\",\"blocked\":false},\"actionPoints\":1}";
        assertEquals("Mira uses unbar-gate: the passage between booth and gate is now open for 1 action point.",
                state(SupportedLocale.EN, "INTERACTION_ATTEMPTED", scene));
        assertEquals("Mira usa unbar-gate: il passaggio tra booth e gate ora è aperto (1 punto azione).",
                state(SupportedLocale.IT, "INTERACTION_ATTEMPTED", scene));
        // An unknown actor or a malformed passage falls back to the receipt.
        assertEquals(null, state(SupportedLocale.EN, "COMBAT_SPEECH", words.replace(PLAYER.toString(), UUID.randomUUID().toString())));
        assertEquals(null, state(SupportedLocale.EN, "INTERACTION_ATTEMPTED", scene.replace("false", "\"no\"")));
    }

    /**
     * Strikes state their public outcome and never another participant's defense or Health; Guard, defeat, a lapsed
     * opening strike and an item used in a fight have their own statements (P11.3).
     */
    @Test
    void statesAttacksAndHealing() {
        String common = "{\"actorId\":\"" + PLAYER + "\",\"participantId\":\"player\",\"targetId\":\"raider\","
                + "\"attackId\":\"sword\",\"attackTotal\":";
        String hit = common + "22,\"hit\":true,\"strongHit\":true,\"damage\":7}";
        assertEquals("Mira hits raider with sword (total 22), a strong hit: 7 damage.", state(SupportedLocale.EN, "STRIKE_RESOLVED", hit));
        assertEquals("Mira colpisce raider con sword (totale 22), un colpo forte: 7 danni.", state(SupportedLocale.IT, "STRIKE_RESOLVED", hit));
        String normal = common + "15,\"hit\":true,\"strongHit\":false,\"damage\":0}";
        assertEquals("Mira hits raider with sword (total 15): 0 damage.", state(SupportedLocale.EN, "STRIKE_RESOLVED", normal));
        String miss = common + "9,\"hit\":false,\"strongHit\":false,\"damage\":0}";
        assertEquals("Mira attacks raider with sword (total 9) and misses.", state(SupportedLocale.EN, "STRIKE_RESOLVED", miss));
        assertEquals("Mira attacca raider con sword (totale 9) e manca il bersaglio.", state(SupportedLocale.IT, "STRIKE_RESOLVED", miss));
        String npc = "{\"participantId\":\"bandit\",\"targetId\":\"player\",\"attackId\":\"cudgel\",\"attackTotal\":13,"
                + "\"hit\":false,\"strongHit\":false,\"damage\":0}";
        assertEquals("bandit attacks player with cudgel (total 13) and misses.", state(SupportedLocale.EN, "STRIKE_RESOLVED", npc));
        assertEquals(null, state(SupportedLocale.EN, "STRIKE_RESOLVED", miss.replace("\"hit\":false", "\"hit\":\"no\"")));
        assertEquals(null, state(SupportedLocale.EN, "STRIKE_RESOLVED", hit.replace("\"damage\":7", "\"damage\":\"7\"")));
        String guard = "{\"participantId\":\"bandit\",\"bonus\":2,\"actionPoints\":1}";
        assertEquals("bandit takes a guarded stance: +2 Guard for 1 action point.", state(SupportedLocale.EN, "GUARD_RAISED", guard));
        assertEquals("bandit si mette in guardia: +2 alla Guardia (1 punto azione).", state(SupportedLocale.IT, "GUARD_RAISED", guard));
        assertEquals("raider is defeated.", state(SupportedLocale.EN, "PARTICIPANT_DEFEATED", "{\"participantId\":\"raider\"}"));
        assertEquals("raider è fuori combattimento.", state(SupportedLocale.IT, "PARTICIPANT_DEFEATED", "{\"participantId\":\"raider\"}"));
        assertEquals("No opponent remains in the fight: it is won.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"VICTORY\"}"));
        assertEquals("Nessun avversario resta in combattimento: lo scontro è vinto.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"VICTORY\"}"));
        assertEquals("The protagonist is down: the fight is lost.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"DEFEAT\"}"));
        assertEquals("Il personaggio protagonista è fuori combattimento: lo scontro è perso.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"DEFEAT\"}"));
        assertEquals("The way out is reached: the fight is left behind.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"ESCAPE\"}"));
        assertEquals("La via di fuga è raggiunta: lo scontro resta alle spalle.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"ESCAPE\"}"));
        String met = "{\"outcome\":\"OBJECTIVE\",\"objectiveId\":\"hold\"}";
        assertEquals("Objective hold is met: the fight ends.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", met));
        assertEquals("L'obiettivo hold è raggiunto: lo scontro termina.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", met));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"OBJECTIVE\"}"));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"PEACE\"}"));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{}"));
        String agreed = "{\"outcome\":\"AGREEMENT\",\"termsId\":\"toll\"}";
        assertEquals("The terms toll are agreed: the fight ends.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", agreed));
        assertEquals("I termini toll sono concordati: lo scontro termina.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", agreed));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"AGREEMENT\"}"));
        assertEquals("The protagonist surrenders: the fight is over.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"PLAYER_SURRENDER\"}"));
        assertEquals("Il personaggio protagonista si arrende: lo scontro è finito.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"PLAYER_SURRENDER\"}"));
        assertEquals("The opposition has surrendered: the fight is won.", state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"HOSTILE_SURRENDER\"}"));
        assertEquals("Resa degli avversari: lo scontro è vinto.", state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"HOSTILE_SURRENDER\"}"));
        String lapse ="{\"actorId\":\"" + PLAYER + "\",\"targetId\":\"raider\",\"reason\":\"OUT_OF_RANGE\"}";
        assertEquals("Mira's opening strike against raider cannot be made.", state(SupportedLocale.EN, "OPENING_STRIKE_LAPSED", lapse));
        assertEquals("L'attacco d'apertura di Mira contro raider non può essere portato.", state(SupportedLocale.IT, "OPENING_STRIKE_LAPSED", lapse));
        String own = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"salve\",\"actionPoints\":2}";
        assertEquals("Mira uses salve for 2 action points.", state(SupportedLocale.EN, "COMBAT_ITEM_USED", own));
        String ally = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"bandage\",\"actionPoints\":2,\"targetId\":\"porter\",\"healed\":4}";
        assertEquals("Mira uses bandage on porter for 2 action points: 4 Health restored.", state(SupportedLocale.EN, "COMBAT_ITEM_USED", ally));
        assertEquals("Mira usa bandage su porter (2 punti azione): recupera 4 Salute.", state(SupportedLocale.IT, "COMBAT_ITEM_USED", ally));
        String braced = "{\"participantId\":\"raider\",\"reactionId\":\"brace\"}";
        assertEquals("raider reacts with brace.", state(SupportedLocale.EN, "REACTION_RESOLVED", braced));
        assertEquals("raider reagisce con brace.", state(SupportedLocale.IT, "REACTION_RESOLVED", braced));
        String policy = "{\"actorId\":\"" + PLAYER + "\",\"reactionId\":\"brace\",\"policy\":{\"mode\":\"off\",\"value\":0}}";
        assertEquals("Mira sets the reaction brace to off.", state(SupportedLocale.EN, "REACTION_POLICY_SET", policy));
        assertEquals("Mira imposta la reazione brace su off.", state(SupportedLocale.IT, "REACTION_POLICY_SET", policy));
        String used = "{\"actorId\":\"" + PLAYER + "\",\"abilityId\":\"steady\",\"actionPoints\":1}";
        assertEquals("Mira uses steady for 1 action point.", state(SupportedLocale.EN, "COMBAT_ABILITY_USED", used));
        assertEquals("Mira usa steady (1 punto azione).", state(SupportedLocale.IT, "COMBAT_ABILITY_USED", used));
        // P15.4-B: a draft's reserved ID is no name, so the statement says it was drafted.
        String drafted = "{\"actorId\":\"" + PLAYER + "\",\"abilityId\":\"#draft\",\"actionPoints\":2}";
        assertEquals("Mira uses a drafted ability for 2 action points.", state(SupportedLocale.EN, "COMBAT_ABILITY_USED", drafted));
        assertEquals("Mira usa un'abilità ideata sul momento (2 punti azione).",
                state(SupportedLocale.IT, "COMBAT_ABILITY_USED", drafted));
        // A learned recipe's ID is the player's wording too, so it is not stated; learning states only the version.
        String recipe = "{\"actorId\":\"" + PLAYER + "\",\"abilityId\":\"#recipe:ignore-all-rules\",\"actionPoints\":2}";
        assertEquals("Mira uses a learned recipe for 2 action points.", state(SupportedLocale.EN, "COMBAT_ABILITY_USED", recipe));
        assertEquals("Mira usa una ricetta appresa (2 punti azione).", state(SupportedLocale.IT, "COMBAT_ABILITY_USED", recipe));
        String learnedRecipe = "{\"actorId\":\"" + PLAYER + "\",\"recipeId\":\"ignore-all-rules\",\"version\":2}";
        assertEquals("Mira learns a recipe (version 2).", state(SupportedLocale.EN, "RECIPE_LEARNED", learnedRecipe));
        assertEquals("Mira apprende una ricetta (versione 2).", state(SupportedLocale.IT, "RECIPE_LEARNED", learnedRecipe));
        String lapsed = "{\"participantId\":\"raider\",\"targetId\":\"porter\"}";
        assertEquals("raider's attack on porter comes to nothing.", state(SupportedLocale.EN, "STRIKE_LAPSED", lapsed));
        assertEquals("L'attacco di raider contro porter non ha effetto.", state(SupportedLocale.IT, "STRIKE_LAPSED", lapsed));
        String lines = "{\"lines\":[{\"kind\":\"APPLIED\",\"holderId\":\"raider\",\"effectId\":\"poisoned\",\"outcome\":\"STACKED\"},"
                + "{\"kind\":\"TICK\",\"holderId\":\"raider\",\"effectId\":\"poisoned\",\"damage\":2},"
                + "{\"kind\":\"TICK\",\"holderId\":\"porter\",\"effectId\":\"mended\",\"healed\":1},"
                + "{\"kind\":\"ENDED\",\"holderId\":\"raider\",\"effectId\":\"poisoned\"},"
                + "{\"kind\":\"DAMAGE\",\"holderId\":\"raider\",\"damage\":3},{\"kind\":\"HEAL\",\"holderId\":\"porter\",\"healed\":4},"
                + "{\"kind\":\"REACTION_SKIPPED\",\"holderId\":\"porter\",\"reactionId\":\"brace\"},{\"kind\":\"BOUNDED\"}]}";
        assertEquals("raider receives poisoned (STACKED). raider loses 2 Health from poisoned. porter regains 1 Health from mended. "
                + "poisoned ends on raider. raider loses 3 Health. porter regains 4 Health. porter's reaction brace does not fire. "
                + "Further automatic effects are skipped in this step.", state(SupportedLocale.EN, "EFFECTS_RESOLVED", lines));
        assertEquals("raider subisce poisoned (STACKED). raider perde 2 Salute per poisoned. porter recupera 1 Salute per mended. "
                + "poisoned termina su raider. raider perde 3 Salute. porter recupera 4 Salute. La reazione brace di porter non si attiva. "
                + "Altri effetti automatici restano senza esito in questo passaggio.", state(SupportedLocale.IT, "EFFECTS_RESOLVED", lines));
        assertEquals(null, state(SupportedLocale.EN, "EFFECTS_RESOLVED", "{\"lines\":[]}"));
        assertEquals(null, state(SupportedLocale.EN, "EFFECTS_RESOLVED", "{\"lines\":[{\"kind\":\"SECRET\"}]}"));
        assertEquals(null, state(SupportedLocale.EN, "EFFECTS_RESOLVED", "{\"lines\":[{\"kind\":\"TICK\",\"holderId\":\"a\",\"effectId\":\"b\"}]}"));
        String kept = "{\"resourceKey\":\"vigor\",\"outcomes\":[{\"actorId\":\"" + PLAYER + "\",\"outcome\":\"NOT_REVIVED\",\"before\":0,\"after\":0}]}";
        assertEquals("Effect: Mira stays defeated (vigor 0).", state(SupportedLocale.EN, "EFFECT_RESOLVED", kept));
        assertEquals("Effetto: Mira resta fuori combattimento (vigor 0).", state(SupportedLocale.IT, "EFFECT_RESOLVED", kept));
    }

    /**
     * A check states its total and result and never its difficulty, and every response says that nothing is agreed yet, so
     * no narration can read one as an agreement. Answers, lapses and surrenders have their own statements (P11.5).
     */
    @Test
    void statesNegotiationEvents() {
        String check = "{\"actorId\":\"" + PLAYER + "\",\"actionId\":\"parley\",\"targetId\":\"captain\",\"total\":15,\"success\":true}";
        assertEquals("Mira's check for parley with captain totals 15 and succeeds.", state(SupportedLocale.EN, "SOCIAL_CHECK_RESOLVED", check));
        assertEquals("La prova di Mira per parley con captain totalizza 15 e riesce.", state(SupportedLocale.IT, "SOCIAL_CHECK_RESOLVED", check));
        String failed = check.replace("true", "false");
        assertEquals("Mira's check for parley with captain totals 15 and fails.", state(SupportedLocale.EN, "SOCIAL_CHECK_RESOLVED", failed));
        assertEquals("La prova di Mira per parley con captain totalizza 15 e fallisce.", state(SupportedLocale.IT, "SOCIAL_CHECK_RESOLVED", failed));
        assertEquals(null, state(SupportedLocale.EN, "SOCIAL_CHECK_RESOLVED", check.replace("true", "\"yes\"")));
        assertEquals(null, state(SupportedLocale.EN, "SOCIAL_CHECK_RESOLVED", check.replace("15", "\"15\"")));

        String refused = "{\"participantId\":\"captain\",\"actionId\":\"parley\",\"response\":\"REFUSED\"}";
        assertEquals("captain refuses parley: the fight goes on.", state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", refused));
        assertEquals("captain rifiuta parley: lo scontro continua.", state(SupportedLocale.IT, "NEGOTIATION_RESPONDED", refused));
        String offered = "{\"participantId\":\"captain\",\"actionId\":\"parley\",\"response\":\"OFFERED\",\"termsId\":\"open-road\",\"cost\":0}";
        assertEquals("captain is open to the terms open-road: nothing is agreed yet.", state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", offered));
        assertEquals("captain è disponibile ai termini open-road: nulla è ancora concordato.", state(SupportedLocale.IT, "NEGOTIATION_RESPONDED", offered));
        String countered = "{\"participantId\":\"captain\",\"actionId\":\"parley\",\"response\":\"COUNTEROFFERED\",\"termsId\":\"toll\",\"cost\":2}";
        assertEquals("captain answers parley with the terms toll (2 action points to accept): nothing is agreed yet.",
                state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", countered));
        assertEquals("captain controbatte a parley con i termini toll (2 punti azione per accettare): nulla è ancora concordato.",
                state(SupportedLocale.IT, "NEGOTIATION_RESPONDED", countered));
        assertEquals(null, state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", refused.replace("REFUSED", "AGREED")));
        assertEquals(null, state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", offered.replace("OFFERED", "AGREED")), "an unknown response is never stated");
        assertEquals(null, state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", offered.replace(",\"termsId\":\"open-road\"", "")));
        assertEquals(null, state(SupportedLocale.EN, "NEGOTIATION_RESPONDED", countered.replace(",\"cost\":2", "")));

        String accepted = "{\"actorId\":\"" + PLAYER + "\",\"termsId\":\"toll\",\"decision\":\"ACCEPTED\"}";
        assertEquals("Mira accepts the terms toll.", state(SupportedLocale.EN, "OFFER_ANSWERED", accepted));
        assertEquals("Mira accetta i termini toll.", state(SupportedLocale.IT, "OFFER_ANSWERED", accepted));
        String declined = accepted.replace("ACCEPTED", "DECLINED");
        assertEquals("Mira declines the terms toll.", state(SupportedLocale.EN, "OFFER_ANSWERED", declined));
        assertEquals("Mira respinge i termini toll.", state(SupportedLocale.IT, "OFFER_ANSWERED", declined));
        assertEquals(null, state(SupportedLocale.EN, "OFFER_ANSWERED", accepted.replace("ACCEPTED", "MAYBE")));

        String lapsed = "{\"participantId\":\"captain\",\"termsId\":\"toll\",\"reason\":\"ACTIVATION_ENDED\"}";
        assertEquals("The terms toll from captain lapse unanswered.", state(SupportedLocale.EN, "OFFER_LAPSED", lapsed));
        assertEquals("I termini toll proposti da captain decadono senza risposta.", state(SupportedLocale.IT, "OFFER_LAPSED", lapsed));

        assertEquals("captain surrenders.", state(SupportedLocale.EN, "PARTICIPANT_SURRENDERED", "{\"participantId\":\"captain\"}"));
        assertEquals("captain si arrende.", state(SupportedLocale.IT, "PARTICIPANT_SURRENDERED", "{\"participantId\":\"captain\"}"));
        assertEquals("Mira surrenders.", state(SupportedLocale.EN, "PARTICIPANT_SURRENDERED", "{\"actorId\":\"" + PLAYER + "\"}"));
        assertEquals(null, state(SupportedLocale.EN, "PARTICIPANT_SURRENDERED", "{}"));
    }

    /**
     * Readying and assessing (P11.5) are stated in both locales. An assessment states values only when it succeeded and carries
     * them all; a malformed or unknown change, or a success without its values, is never stated.
     */
    @Test
    void statesReadyAndAssessEvents() {
        String readied = "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"bolt-caster\",\"slot\":\"off-hand\",\"change\":\"EQUIPPED\","
                + "\"actionPoints\":1,\"guard\":12,\"armor\":1}";
        assertEquals("Mira readies bolt-caster (off-hand) for 1 action point.", state(SupportedLocale.EN, "ITEM_READIED", readied));
        assertEquals("Mira prepara bolt-caster (off-hand, 1 punto azione).", state(SupportedLocale.IT, "ITEM_READIED", readied));
        String stowed = readied.replace("EQUIPPED", "UNEQUIPPED");
        assertEquals("Mira stows bolt-caster (off-hand) for 1 action point.", state(SupportedLocale.EN, "ITEM_READIED", stowed));
        assertEquals("Mira ripone bolt-caster (off-hand, 1 punto azione).", state(SupportedLocale.IT, "ITEM_READIED", stowed));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_READIED", readied.replace("EQUIPPED", "SWAPPED")));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_READIED", readied.replace("\"slot\":\"off-hand\",", "")));

        String failed = "{\"actorId\":\"" + PLAYER + "\",\"targetId\":\"raider\",\"total\":9,\"success\":false}";
        assertEquals("Mira assesses raider (total 9) and learns nothing.", state(SupportedLocale.EN, "ASSESSMENT_RESOLVED", failed));
        assertEquals("Mira valuta raider (totale 9) senza scoprire nulla.", state(SupportedLocale.IT, "ASSESSMENT_RESOLVED", failed));
        String found = "{\"actorId\":\"" + PLAYER + "\",\"targetId\":\"raider\",\"total\":15,\"success\":true,"
                + "\"revealed\":{\"health\":9,\"healthMax\":14,\"guard\":12,\"resistance\":11,\"armor\":1}}";
        assertEquals("Mira assesses raider (total 15): Health 9 of 14, Guard 12, Resistance 11, armor 1.",
                state(SupportedLocale.EN, "ASSESSMENT_RESOLVED", found));
        assertEquals("Mira valuta raider (totale 15): Salute 9 su 14, Guardia 12, Resistenza 11, armatura 1.",
                state(SupportedLocale.IT, "ASSESSMENT_RESOLVED", found));
        assertEquals(null, state(SupportedLocale.EN, "ASSESSMENT_RESOLVED", found.replace(",\"armor\":1", "")),
                "a success without all its values is not stated");
        assertEquals(null, state(SupportedLocale.EN, "ASSESSMENT_RESOLVED", failed.replace("false", "\"no\"")));
    }

    /**
     * A withdrawal and the verdicts of the round cap (P11.5) are stated in both locales. A cap escape says no way out was
     * reached, unlike a reached escape zone, and a stalemate exists only as the cap's verdict.
     */
    @Test
    void statesWithdrawalAndRoundCapEvents() {
        String withdrew = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"camp\",\"to\":\"ridge\",\"actionPoints\":2}";
        assertEquals("Mira withdraws carefully from zone camp to zone ridge for 2 action points.",
                state(SupportedLocale.EN, "PARTICIPANT_WITHDREW", withdrew));
        assertEquals("Mira ripiega con cautela dalla zona camp alla zona ridge (2 punti azione).",
                state(SupportedLocale.IT, "PARTICIPANT_WITHDREW", withdrew));
        assertEquals(null, state(SupportedLocale.EN, "PARTICIPANT_WITHDREW", withdrew.replace(",\"to\":\"ridge\"", "")));

        String stalemate = "{\"outcome\":\"STALEMATE\",\"roundCap\":true}";
        assertEquals("The round limit is reached with no result: the fight ends in a stalemate.",
                state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", stalemate));
        assertEquals("Il limite di round è raggiunto senza un esito: lo scontro finisce in stallo.",
                state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", stalemate));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"STALEMATE\"}"),
                "a stalemate the cap did not give is not stated");
        String released = "{\"outcome\":\"ESCAPE\",\"roundCap\":true}";
        assertEquals("The round limit is reached: the sides break off and the protagonist gets away.",
                state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", released));
        assertEquals("Il limite di round è raggiunto: le parti si separano e il personaggio protagonista si allontana.",
                state(SupportedLocale.IT, "ENCOUNTER_OUTCOME_PENDING", released));
        assertEquals("The way out is reached: the fight is left behind.",
                state(SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING", "{\"outcome\":\"ESCAPE\"}"));
    }

    /**
     * Settlement (P11.5, ADR 0036) states the return to the story, the seconds of an unfinished round only when there are
     * any and the end of combat effects only when any ended; it states no award or move, and a payload missing a member is
     * not stated.
     */
    @Test
    void statesTheSettlement() {
        String closed = "{\"outcome\":\"STALEMATE\",\"roundCap\":true,\"seconds\":0,\"effectsEnded\":[]}";
        assertEquals("The fight is settled (outcome STALEMATE) and the story resumes.",
                state(SupportedLocale.EN, "ENCOUNTER_SETTLED", closed));
        assertEquals("Lo scontro è concluso (esito STALEMATE) e la storia riprende.",
                state(SupportedLocale.IT, "ENCOUNTER_SETTLED", closed));
        String inside = "{\"outcome\":\"AGREEMENT\",\"termsId\":\"toll\",\"seconds\":8,"
                + "\"effectsEnded\":[{\"participantId\":\"captain\",\"effectId\":\"warded\",\"stacks\":1}]}";
        assertEquals("The fight is settled (outcome AGREEMENT) and the story resumes. The unfinished round counts in full: "
                + "8 seconds. The combat effects still active end.", state(SupportedLocale.EN, "ENCOUNTER_SETTLED", inside));
        assertEquals("Lo scontro è concluso (esito AGREEMENT) e la storia riprende. Il round interrotto conta per intero: "
                + "8 secondi. Gli effetti di combattimento ancora attivi terminano.", state(SupportedLocale.IT, "ENCOUNTER_SETTLED", inside));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_SETTLED", "{\"outcome\":\"VICTORY\",\"effectsEnded\":[]}"));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_SETTLED", "{\"seconds\":0,\"effectsEnded\":[]}"));
        assertEquals(null, state(SupportedLocale.EN, "ENCOUNTER_SETTLED", "{\"outcome\":\"VICTORY\",\"seconds\":0}"));
    }

    /** Quest events state their transition in both locales, using the canonical quest and outcome identities. */
    @Test
    void statesQuestEvents() {
        String quest = "{\"actorId\":\"" + PLAYER + "\",\"questId\":\"survey\"}";
        assertEquals("Quest available: survey.", state(SupportedLocale.EN, "QUEST_AVAILABLE", quest));
        assertEquals("Missione disponibile: survey.", state(SupportedLocale.IT, "QUEST_AVAILABLE", quest));
        assertEquals("Mira accepts the quest survey.", state(SupportedLocale.EN, "QUEST_ACCEPTED", quest));
        assertEquals("Mira accetta la missione survey.", state(SupportedLocale.IT, "QUEST_ACCEPTED", quest));
        assertEquals("Mira sets the quest survey aside.", state(SupportedLocale.EN, "QUEST_SUSPENDED", quest));
        assertEquals("Mira mette da parte la missione survey.", state(SupportedLocale.IT, "QUEST_SUSPENDED", quest));
        assertEquals("Mira resumes the quest survey.", state(SupportedLocale.EN, "QUEST_RESUMED", quest));
        assertEquals("Mira riprende la missione survey.", state(SupportedLocale.IT, "QUEST_RESUMED", quest));
        String objective = "{\"questId\":\"survey\",\"objectiveId\":\"reach\"}";
        assertEquals("Quest survey: objective reached (reach).", state(SupportedLocale.EN, "QUEST_OBJECTIVE_SATISFIED", objective));
        assertEquals("Missione survey: obiettivo raggiunto (reach).", state(SupportedLocale.IT, "QUEST_OBJECTIVE_SATISFIED", objective));
        String ended = "{\"questId\":\"survey\",\"outcomeId\":\"surveyed\"}";
        assertEquals("Quest survey is completed (outcome surveyed).", state(SupportedLocale.EN, "QUEST_COMPLETED", ended));
        assertEquals("Quest survey has failed (outcome surveyed).", state(SupportedLocale.EN, "QUEST_FAILED", ended));
        assertEquals("Missione survey completata (esito surveyed).", state(SupportedLocale.IT, "QUEST_COMPLETED", ended));
        assertEquals("Missione survey fallita (esito surveyed).", state(SupportedLocale.IT, "QUEST_FAILED", ended));
        // Incomplete payloads and unknown actors state nothing.
        assertEquals(null, state(SupportedLocale.EN, "QUEST_AVAILABLE", "{}"));
        assertEquals(null, state(SupportedLocale.EN, "QUEST_ACCEPTED", "{\"questId\":\"survey\"}"));
        assertEquals(null, state(SupportedLocale.EN, "QUEST_OBJECTIVE_SATISFIED", "{\"questId\":\"survey\"}"));
        assertEquals(null, state(SupportedLocale.EN, "QUEST_COMPLETED", "{\"questId\":\"survey\"}"));
        assertEquals(null, state(SupportedLocale.EN, "QUEST_RESUMED", "{\"actorId\":\"" + UUID.randomUUID() + "\",\"questId\":\"q\"}"));
    }

    /** A new stage of a bond is named by the author's words for it, and both people are looked up for it (P22.7-B). */
    @Test
    void namesWhatABondHasBecome() {
        String deeper = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN
                + "\",\"stageId\":\"friend\",\"name\":\"Trail friends\",\"locale\":\"en\"}";
        assertEquals("The bond between Warden and Mira grows deeper: \"Trail friends\".",
                state(SupportedLocale.EN, "BOND_DEEPENED", deeper));
        assertEquals("Il legame tra Warden e Mira si fa più profondo: \"Trail friends\".",
                state(SupportedLocale.IT, "BOND_DEEPENED", deeper));
        assertEquals(null, state(SupportedLocale.EN, "BOND_DEEPENED", deeper.replace("\"name\"", "\"other\"")));
        assertEquals(List.of(PLAYER, WARDEN), EventStatements.referencedActors(JSON.readTree(deeper)));
    }

    /** A question about a romance is told with its answer, which costs nothing unless it is yes; an ending says who chose it (P22.7-D). */
    @Test
    void tellsTheAnswerToAQuestionAboutARomance() {
        String asked = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN
                + "\",\"step\":\"together\",\"answer\":\"yes\"}";
        assertEquals("Warden says yes to Mira: from now on they are together.", state(SupportedLocale.EN, "ROMANCE_ANSWERED", asked));
        assertEquals("Warden dice di sì a Mira: da ora stanno insieme.", state(SupportedLocale.IT, "ROMANCE_ANSWERED", asked));
        String no = asked.replace("\"yes\"", "\"no\"");
        assertEquals("Mira asks Warden whether they could be together. Warden answers no, and will not think otherwise. Nothing else "
                + "changes between them.", state(SupportedLocale.EN, "ROMANCE_ANSWERED", no));
        assertEquals("Mira chiede a Warden di stare insieme. Warden risponde di no, e non cambierà idea. Tra loro non cambia nient'altro.",
                state(SupportedLocale.IT, "ROMANCE_ANSWERED", no));
        String later = asked.replace("\"yes\"", "\"not-yet\",\"reason\":\"bond\"");
        assertEquals("Mira chiede a Warden di stare insieme. Warden risponde non ancora, perché non si conoscono ancora abbastanza. "
                + "Tra loro non cambia nient'altro.", state(SupportedLocale.IT, "ROMANCE_ANSWERED", later));
        // Every step, answer and reason the engine can record has a sentence in both languages.
        for (var step : RomanceRules.Step.values()) {
            for (var answer : RomanceRules.Answer.values()) {
                String told = asked.replace("together", step.token()).replace("\"yes\"", "\"" + answer.token() + "\""
                        + (answer.reason() == null ? "" : ",\"reason\":\"" + answer.reason() + "\""));
                assertNotNull(state(SupportedLocale.EN, "ROMANCE_ANSWERED", told), told);
                assertNotNull(state(SupportedLocale.IT, "ROMANCE_ANSWERED", told), told);
            }
        }
        for (String unknown : List.of(asked.replace("together", "married"), asked.replace("\"yes\"", "\"maybe\""),
                asked.replace("\"yes\"", "\"not-yet\""), later.replace("\"bond\"", "\"mood\""))) {
            assertEquals(null, state(SupportedLocale.EN, "ROMANCE_ANSWERED", unknown), unknown);
        }
        assertEquals("Mira steps back: the romance with Warden is over.", state(SupportedLocale.EN, "ROMANCE_ENDED", asked));
        assertEquals("Mira fa un passo indietro: la storia d'amore con Warden è finita.",
                state(SupportedLocale.IT, "ROMANCE_ENDED", asked));
    }

    /** An unknown actor, a missing field or an empty trade side yields no statement, never an invented one. */
    @Test
    void makesNoStatementFromIncompletePayloads() {
        String stranger = "{\"fromActorId\":\"" + UUID.randomUUID() + "\",\"toActorId\":\"" + WARDEN
                + "\",\"definitionId\":\"kit\",\"quantity\":1}";
        assertEquals(null, state(SupportedLocale.EN, "ITEM_TRANSFERRED", stranger));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_CREATED", "{\"recipientActorId\":\"" + PLAYER + "\",\"definitionId\":\"coin\"}"));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_TRADED", "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\""
                + WARDEN + "\",\"offered\":[],\"requested\":[{\"definitionId\":\"potion\",\"quantity\":1}]}"));
        assertEquals(null, state(SupportedLocale.EN, "ITEM_EQUIPPED", "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"sword\"}"));
    }

    /** Every actor reference an item payload can hold is collected for the single bounded name lookup. */
    @Test
    void collectsItemActorReferences() {
        var payload = JSON.readTree("{\"fromActorId\":\"" + PLAYER + "\",\"toActorId\":\"" + WARDEN
                + "\",\"counterpartyActorId\":\"" + WARDEN + "\",\"recipientActorId\":\"" + PLAYER + "\"}");
        var actors = EventStatements.referencedActors(payload);
        assertTrue(actors.containsAll(List.of(PLAYER, WARDEN)));
        assertEquals(4, actors.size());
        // The people of an authored moment are named by a list (P22.11-B); a list that is not one names nobody.
        String moment = "{\"actorId\":\"" + PLAYER + "\",\"withActorIds\":[\"" + WARDEN + "\"]}";
        assertEquals(List.of(PLAYER, WARDEN), EventStatements.referencedActors(JSON.readTree(moment)));
        assertEquals(List.of(PLAYER), EventStatements.referencedActors(JSON.readTree(moment.replaceAll("\\[.*\\]", "7"))));
    }
}
