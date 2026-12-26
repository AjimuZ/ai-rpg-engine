package org.rpgengine.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.rpgengine.world.Episodes.Bond;
import org.rpgengine.world.Episodes.Kind;
import org.rpgengine.world.Episodes.Known;
import org.rpgengine.world.Episodes.Moment;
import org.rpgengine.world.Episodes.Role;
import org.rpgengine.world.Episodes.Row;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Who remembers what of one commit (P22.6-B, ADR 0081). The player is the first identity, Mara the second and Oswin the third. */
class EpisodesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PLAYER = id(1);
    private static final UUID MARA = id(2);
    private static final UUID OSWIN = id(3);
    private static final Known HERE = new Known(true, true);
    private static final Known ELSEWHERE = new Known(false, true);

    /** Construct the suite. */
    EpisodesTest() { }

    /** Every remembered event names its people, and only the end of a promise can pass unseen. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SPEECH_DELIVERED|{'speakerActorId':1,'recipientActorId':2}|TALK|1 2|true",
            "FACT_LEARNED|{'actorId':1,'informantActorId':2}|LESSON|2|true",
            "RUMOR_HEARD|{'actorId':1,'informantActorId':2}|LESSON|2|true",
            "ITEM_TRANSFERRED|{'fromActorId':1,'toActorId':2}|GIFT|1 2|true",
            "GIFT_DECLINED|{'fromActorId':1,'toActorId':2}|DECLINED|1 2|true",
            "BOND_DEEPENED|{'actorId':1,'counterpartyActorId':2}|DEEPENED|2|true",
            "ROMANCE_ANSWERED|{'actorId':1,'counterpartyActorId':2,'step':'courting','answer':'yes'}|ROMANCE|2|true",
            "ROMANCE_ANSWERED|{'actorId':1,'counterpartyActorId':2,'step':'courting','answer':'no'}|COURTED|2|true",
            "ROMANCE_ENDED|{'actorId':1,'counterpartyActorId':2,'step':'courting','present':true}|PARTED|2|true",
            "ROMANCE_ENDED|{'actorId':1,'counterpartyActorId':2,'step':'courting','present':false}|PARTED|2|false",
            "ITEM_TRADED|{'actorId':1,'counterpartyActorId':2}|TRADE|1 2|true",
            "ABILITY_USED|{'actorId':1,'targetActorIds':[2,3]}|DEED|2 3|true",
            "ITEM_USED|{'actorId':1,'targetActorIds':[1]}|DEED|1|true",
            "PROMISE_MADE|{'debtorActorId':1,'creditorActorId':2}|PROMISE_MADE|1 2|true",
            "PROMISE_MADE|{'debtorActorId':1,'creditorActorId':2,'basis':'debt'}|PROMISE_MADE|1 2|false",
            "PROMISE_KEPT|{'debtorActorId':1,'creditorActorId':2,'basis':'return'}|PROMISE_KEPT|1 2|true",
            "PROMISE_KEPT|{'debtorActorId':1,'creditorActorId':2,'basis':'quest'}|PROMISE_KEPT|1 2|false",
            "PROMISE_BROKEN|{'debtorActorId':1,'creditorActorId':2,'cause':'late'}|PROMISE_BROKEN|1 2|false",
            "PROMISE_BROKEN|{'debtorActorId':1,'creditorActorId':2,'cause':'missed'}|PROMISE_BROKEN|1 2|false",
            "MEETING_DECLINED|{'actorId':1,'counterpartyActorId':2}|TALK|2|true",
            "CONTEST_STEP|{'actorId':1,'counterpartyActorId':2,'gained':1}|TALK|2|true",
            "CONTEST_STEP|{'actorId':1,'counterpartyActorId':2,'gained':1,'result':'won'}|CONTEST|2|true",
            "CONTEST_STEP|{'actorId':1,'counterpartyActorId':2,'gained':0,'result':'lost'}|CONTEST|2|true",
            "PROMISE_RELEASED|{'debtorActorId':2,'creditorActorId':1}|PROMISE_RELEASED|1 2|true",
            "LIFE_CHANGED|{'subjectActorId':2,'before':'active','after':'dead'}|DIED|2|true",
            "LIFE_CHANGED|{'subjectActorId':2,'before':'active','after':'captive'}|TAKEN|2|true",
            "LIFE_CHANGED|{'subjectActorId':2,'before':'captive','after':'active'}|FREED|2|true",
            "LIFE_CHANGED|{'subjectActorId':2,'before':'active','after':'away'}|WENT_AWAY|2|true",
            "LIFE_CHANGED|{'subjectActorId':2,'before':'away','after':'active'}|CAME_BACK|2|true",
            "MOMENT_BEGAN|{'actorId':1,'open':false,'withActorIds':[2,3]}|SCENE|2 3|true",
            "MOMENT_ENDED|{'actorId':1,'over':true,'choiceId':'light','choice':'Light it','withActorIds':[2]}|CHOICE|2|true",
            "ENCOUNTER_SETTLED|{'outcome':'victory'}|FIGHT||true",
            "DEFEAT_SUFFERED|{'actorId':1,'byActorId':2,'seconds':0}|FIGHT|2|false"})
    void readsWhatThereIsToRemember(String type, String payload, Kind kind, String people, boolean open) {
        var named = people == null ? Set.<UUID>of() : Set.copyOf(List.of(people.split(" ")).stream()
                .map(person -> id(Integer.parseInt(person))).toList());
        assertEquals(new Moment(7, kind, named, open), read(type, payload));
    }

    /** Journeys, quests and the player's own things leave no memory in anybody. */
    @ParameterizedTest
    @ValueSource(strings = {"ACTOR_MOVED", "TIME_PASSED", "NAME_LEARNED", "QUEST_COMPLETED", "ITEM_EQUIPPED", "STRIKE_RESOLVED"})
    void leavesTheRestOut(String type) {
        assertNull(read(type, "{'actorId':2,'targetActorIds':[2]}"));
    }

    /** Whoever could not come to a meeting does not know who waited there, and a companion had nobody to wait for (P22.10-D). */
    @Test
    void whoIsAbsentRemembersNoMeeting() {
        assertNull(read("PROMISE_RELEASED", "{'debtorActorId':1,'creditorActorId':2,'cause':'together'}"));
        assertNull(read("PROMISE_RELEASED", "{'debtorActorId':1,'creditorActorId':2,'cause':'absent'}"));
        assertNull(read("PROMISE_RELEASED", "{'debtorActorId':1,'creditorActorId':2,'cause':'gone'}"), "nobody asked for the debt");
    }

    /** A moment that asks is remembered by what the player decides, and one that passes is no memory of anybody (P22.11-B). */
    @Test
    void aMomentWithoutADecisionIsNoMemory() {
        assertNull(read("MOMENT_BEGAN", "{'actorId':1,'open':true,'withActorIds':[2]}"));
        assertNull(read("MOMENT_BEGAN", "{'actorId':1,'withActorIds':[2]}"));
        assertNull(read("MOMENT_ENDED", "{'actorId':1,'over':false,'withActorIds':[2]}"));
        assertNull(read("MOMENT_ENDED", "{'actorId':1,'over':true,'choiceId':'otherwise','withActorIds':[2]}"));
    }

    /** How a lost fight went on is nobody's memory when nobody carried the character out (P22.12-D). */
    @Test
    void aDefeatWithoutHelpIsNoMemory() {
        assertNull(read("DEFEAT_SUFFERED", "{'actorId':1,'seconds':0}"));
    }

    /**
     * What came before a lost fight took the character away is remembered by who was there, and the rest by who is at the other place.
     * Whoever carried the character out was at the first and is at the second (P22.12-D).
     */
    @Test
    void everyPlaceRemembersItsOwn() {
        var left = new Episodes.Left("trailhead", List.of(MARA, OSWIN), Set.of(MARA));
        var moments = List.of(with(7, Kind.FIGHT), new Moment(8, Kind.FIGHT, Set.of(MARA), false), with(10, Kind.DIED, id(4)));
        assertEquals(List.of(new Row(MARA, 8, Role.TARGET, Kind.FIGHT, true, false),
                new Row(MARA, 7, Role.WITNESS, Kind.FIGHT, true, false),
                new Row(OSWIN, 7, Role.WITNESS, Kind.FIGHT, false, false), new Row(MARA, 10, Role.WITNESS, Kind.DIED, true, true),
                new Row(id(5), 10, Role.WITNESS, Kind.DIED, true, true)),
                Episodes.rows(moments, Map.of(MARA, HERE), List.of(MARA, id(5)), Set.of(MARA, id(5)), Map.of(), left, 9));
        assertEquals(Episodes.rows(moments, Map.of(MARA, HERE), List.of(MARA, id(5)), Set.of(MARA), Map.of()),
                Episodes.rows(moments, Map.of(MARA, HERE), List.of(MARA, id(5)), Set.of(MARA), Map.of(), null, 0));
    }

    /** A fight that brings two together is their first meeting, once, and what it makes of a bond stays with its own place. */
    @Test
    void aBondBelongsToThePlaceOfItsCause() {
        var left = new Episodes.Left("trailhead", List.of(MARA), Set.of(MARA));
        var stranger = Map.of(MARA, new Known(true, false));
        var moments = List.of(new Moment(8, Kind.FIGHT, Set.of(MARA), false), new Moment(10, Kind.SCENE, Set.of(MARA), true));
        assertEquals(List.of(new Row(MARA, 8, Role.TARGET, Kind.FIGHT, true, true), new Row(MARA, 10, Role.TARGET, Kind.LEFT, true, true)),
                Episodes.rows(moments, stranger, List.of(MARA), Set.of(MARA), Map.of(new Bond(MARA, 10), Kind.LEFT), left, 9));
        assertEquals(List.of(true, false), Episodes.rows(moments, stranger, List.of(MARA), Set.of(MARA), Map.of(), left, 9).stream()
                .map(Row::pinned).toList());
    }

    /** A payload that says nothing usable gives nothing to remember, and never refuses the commit. */
    @Test
    void toleratesAnUnreadablePayload() {
        assertEquals(new Moment(7, Kind.TALK, Set.of(), true), read("SPEECH_DELIVERED", "{'recipientActorId':'somebody'}"));
        assertEquals(new Moment(7, Kind.DEED, Set.of(), true), read("ABILITY_USED", "{'targetActorIds':'2'}"));
        assertNull(read("LIFE_CHANGED", "{'subjectActorId':2,'after':'asleep'}"));
        assertNull(read("LIFE_CHANGED", "{'subjectActorId':2}"));
    }

    /** Who is spoken to takes part, who stands by sees it, and somebody hidden sees it without being noticed. */
    @Test
    void whoStandsByRemembersToo() {
        assertEquals(List.of(new Row(MARA, 7, Role.TARGET, Kind.TALK, true, false), new Row(OSWIN, 7, Role.WITNESS, Kind.TALK, true, false),
                new Row(id(4), 7, Role.WITNESS, Kind.TALK, false, false)),
                Episodes.rows(List.of(with(7, Kind.TALK, MARA)), Map.of(MARA, HERE), List.of(MARA, OSWIN, id(4)), Set.of(MARA, OSWIN),
                        Map.of()));
    }

    /** What an event names but the world does not have alive remembers nothing, and what nobody alive took part in is no talk. */
    @Test
    void somebodyWhoIsNotAliveRemembersNothing() {
        var moments = List.of(with(7, Kind.TALK, MARA), with(8, Kind.DEED), with(9, Kind.DIED, MARA), with(10, Kind.FIGHT));
        assertEquals(List.of(new Row(OSWIN, 9, Role.WITNESS, Kind.DIED, true, true), new Row(OSWIN, 10, Role.WITNESS, Kind.FIGHT, true,
                false)), Episodes.rows(moments, Map.of(), List.of(OSWIN), Set.of(OSWIN), Map.of()));
    }

    /** Words that taught or promised something are remembered as that, once, by each in their own role. */
    @Test
    void plainWordsGiveWayToWhatTheyDid() {
        var moments = List.of(with(7, Kind.TALK, MARA), with(8, Kind.PROMISE_MADE, MARA));
        assertEquals(List.of(new Row(MARA, 8, Role.TARGET, Kind.PROMISE_MADE, true, true),
                new Row(OSWIN, 8, Role.WITNESS, Kind.PROMISE_MADE, true, false)),
                Episodes.rows(moments, Map.of(MARA, HERE), List.of(MARA, OSWIN), Set.of(MARA, OSWIN), Map.of()));
        // Oswin's own part, a promise broken by the time, does not hide what he overheard.
        assertEquals(List.of(new Row(MARA, 7, Role.TARGET, Kind.TALK, true, false),
                new Row(OSWIN, 8, Role.TARGET, Kind.PROMISE_BROKEN, true, true), new Row(OSWIN, 7, Role.WITNESS, Kind.TALK, true, false)),
                Episodes.rows(List.of(with(7, Kind.TALK, MARA), new Moment(8, Kind.PROMISE_BROKEN, Set.of(PLAYER, OSWIN), false)),
                        Map.of(MARA, HERE, OSWIN, HERE), List.of(MARA, OSWIN), Set.of(MARA, OSWIN), Map.of()));
    }

    /** The end of a promise reaches the other person wherever they are; who stands near the player does not see time run out. */
    @Test
    void theEndOfAPromiseReachesWhoIsElsewhere() {
        assertEquals(List.of(new Row(MARA, 7, Role.TOLD, Kind.PROMISE_BROKEN, false, true)),
                Episodes.rows(List.of(new Moment(7, Kind.PROMISE_BROKEN, Set.of(PLAYER, MARA), false)), Map.of(MARA, ELSEWHERE),
                        List.of(OSWIN), Set.of(OSWIN), Map.of()));
        // So does a debt a lost fight leaves (P22.12-D2), which nobody else notices.
        assertEquals(List.of(new Row(MARA, 7, Role.TOLD, Kind.PROMISE_MADE, false, true)),
                Episodes.rows(List.of(new Moment(7, Kind.PROMISE_MADE, Set.of(PLAYER, MARA), false)), Map.of(MARA, ELSEWHERE),
                        List.of(OSWIN), Set.of(OSWIN), Map.of()));
        // Somebody taken away in the same commit was there all the same.
        assertEquals(List.of(new Row(MARA, 7, Role.TARGET, Kind.TAKEN, true, true)),
                Episodes.rows(List.of(with(7, Kind.TAKEN, MARA)), Map.of(MARA, ELSEWHERE), List.of(), Set.of(), Map.of()));
    }

    /** The first thing that happens to a person stays; what they only saw before, or were told, is no meeting. */
    @Test
    void theFirstMeetingIsPinned() {
        var stranger = new Known(true, false);
        var moments = List.of(with(7, Kind.TRADE, MARA), with(8, Kind.LESSON, MARA));
        assertEquals(List.of(true, false), Episodes.rows(moments, Map.of(MARA, stranger), List.of(), Set.of(), Map.of()).stream()
                .map(Row::pinned).toList());
        assertEquals(List.of(false, false), Episodes.rows(moments, Map.of(MARA, HERE), List.of(), Set.of(), Map.of()).stream()
                .map(Row::pinned).toList());
        assertEquals(List.of(false), Episodes.rows(List.of(with(7, Kind.PROMISE_RELEASED, MARA)), Map.of(MARA, new Known(false, false)),
                List.of(), Set.of(), Map.of()).stream().map(Row::pinned).toList());
    }

    /**
     * What made somebody join or leave is remembered by them as that, and by others as what it was. It need not name them: a deed they saw
     * counts too, and the end of a quest reaches them elsewhere (P22.7-A).
     */
    @Test
    void joiningAndLeavingReplaceTheirCause() {
        var moments = List.of(with(7, Kind.GIFT, MARA));
        assertEquals(List.of(new Row(MARA, 7, Role.TARGET, Kind.JOINED, true, true), new Row(OSWIN, 7, Role.WITNESS, Kind.GIFT, true, false)),
                Episodes.rows(moments, Map.of(MARA, HERE), List.of(MARA, OSWIN), Set.of(MARA, OSWIN), Map.of(new Bond(MARA, 7),
                        Kind.JOINED)));
        // A gift stays with whoever it was given to (ADR 0081).
        assertEquals(List.of(new Row(MARA, 7, Role.TARGET, Kind.GIFT, true, true), new Row(OSWIN, 7, Role.TARGET, Kind.LEFT, true, true)),
                Episodes.rows(moments, Map.of(MARA, HERE, OSWIN, HERE), List.of(MARA, OSWIN), Set.of(MARA, OSWIN),
                        Map.of(new Bond(OSWIN, 7), Kind.LEFT)));
        assertEquals(List.of(new Row(OSWIN, 9, Role.TOLD, Kind.JOINED, false, true)), Episodes.rows(List.of(),
                Map.of(OSWIN, new Known(false, true)), List.of(MARA), Set.of(MARA), Map.of(new Bond(OSWIN, 9), Kind.JOINED)));
        // Somebody hidden makes up their mind without being noticed (P22.7-C).
        assertEquals(List.of(new Row(OSWIN, 9, Role.TARGET, Kind.JOINED, false, true)), Episodes.rows(List.of(), Map.of(OSWIN, HERE),
                List.of(MARA, OSWIN), Set.of(MARA), Map.of(new Bond(OSWIN, 9), Kind.JOINED)));
    }

    /** One commit writes a bounded number of rows, and whom something happened to never gives way to who only saw it. */
    @Test
    void oneCommitIsBounded() {
        var crowd = IntStream.range(10, 74).mapToObj(EpisodesTest::id).toList();
        var moments = new ArrayList<Moment>();
        for (int sequence = 1; sequence <= 5; sequence++) {
            moments.add(with(sequence, Kind.GIFT, MARA));
        }
        var rows = Episodes.rows(moments, Map.of(MARA, HERE), crowd, Set.copyOf(crowd), Map.of());
        assertEquals(Episodes.MAX_ROWS, rows.size());
        assertEquals(5, rows.stream().filter(row -> row.person().equals(MARA)).count());
    }

    private static Moment with(long sequence, Kind kind, UUID... people) {
        return new Moment(sequence, kind, Set.of(people), true);
    }

    /** Read an event whose payload names people by number and has single quotes. */
    private static Moment read(String type, String payload) {
        String named = payload.replaceAll("([:\\[,])(\\d)(?=[,}\\]])", "$1'00000000-0000-0000-0000-00000000000$2'");
        return Episodes.moment(7, type, JSON.readTree(named.replace('\'', '"')));
    }

    private static UUID id(int number) {
        return new UUID(0, number);
    }
}
