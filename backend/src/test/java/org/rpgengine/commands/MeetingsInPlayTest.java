package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.ExplorationOptions.Meeting;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Real PostgreSQL proof that somebody comes to a meeting at the agreed time and goes home afterwards, that being there keeps the
 * promise, and that a missed one is explained (P22.10-D, ADR 0096). The story starts at midnight of day 1; the grove is half an hour
 * from the trailhead and the way back takes no time. The warden meets the player in the grove by day, and at the trailhead in the
 * evening once the player has seen the grove. The hermit agrees to come to the trailhead, but leaves for good after two hours. The
 * ranger of the grove also comes to the trailhead, and travels along after the first talk or the first kept meeting.
 */
@SpringBootTest
class MeetingsInPlayTest extends NarrationCampaign {
    private static final String MORNING = "Meeting: Lantern Grove, day 1, morning, from 05:00 to 12:00.";
    private static final String AT_THE_TRAILHEAD = "Meeting: Mosslight Trailhead, day 1, morning, from 05:00 to 12:00.";
    private static final long FIVE = 18_000;
    private static final long NOON = 43_200;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    MeetingsInPlayTest() { }

    /** Give the warden and the hermit a routine and places to meet the player. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                npc("warden", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead", "schedule", home("trailhead"),
                        "meetings", List.of(Map.of("place", "grove", "partsOfDay", List.of("morning", "afternoon")),
                                Map.of("place", "trailhead", "partsOfDay", List.of("evening"), "when", Map.of("visited", "grove"))))),
                npc("lurker", Map.of("name", "Lurker", "role", "Hidden watcher", "location", "trailhead", "knowledge", "secret",
                        "schedule", home("trailhead"), "meetings", List.of(Map.of("place", "grove")))),
                npc("hermit", Map.of("name", "Hermit", "role", "Recluse", "location", "grove", "schedule", home("grove"),
                        "meetings", List.of(Map.of("place", "trailhead")),
                        "facts", List.of(Map.of("id", "left", "text", "The hut is empty.", "visibility", "secret")),
                        "life", Map.of("changes", List.of(Map.of("id", "leaves", "to", "away", "fact", "left", "when",
                                Map.of("ge", List.of(Map.of("worldTime", "hours"), 2))))))),
                npc("ranger", Map.of("name", "Ranger", "role", "Scout", "location", "grove", "schedule", home("grove"),
                        "meetings", List.of(Map.of("place", "trailhead")), "relationship", Map.of(
                                "dimensions", List.of(Map.of("id", "trust", "min", 0, "max", 10)),
                                "causes", List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta", 4),
                                        Map.of("on", "promise-kept", "dimension", "trust", "delta", 4)),
                                "companion", Map.of("dimension", "trust", "atLeast", 3))))));
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    private static Map<String, Object> npc(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    private static List<Map<String, Object>> home(String place) {
        return List.of(Map.of("from", "00:00", "location", place));
    }

    /** Whoever waits at the place meets the person when the time begins; the person stays while it lasts and then goes home. */
    @Test
    void waitingThereKeepsIt() {
        assertEquals(List.of("Warden agrees to meet Player: \"" + MORNING + "\""), told(meet(world.warden(), "grove", 1, "morning")));
        assertEquals(List.of("YOU_OWE Warden " + MORNING + " 18000 43200 meeting"), promises());
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(14_400));
        assertEquals("trailhead", place(world.warden()), "it is not time yet");
        assertEquals("Player and Warden meet as agreed: \"" + MORNING + "\"", told(new TypedCommand.Wait(3_600)).getLast());
        assertEquals(List.of("FULFILLED"), ended());
        assertEquals("grove", place(world.warden()));
        assertEquals(List.of(), promises());
        execute(new TypedCommand.Speak(world.warden(), "Good morning."));
        execute(new TypedCommand.Wait(14_400));
        assertEquals("grove", place(world.warden()), "a kept meeting lasts as long as it was agreed");
        execute(new TypedCommand.Wait(14_400));
        assertEquals("trailhead", place(world.warden()));
    }

    /** The person is there first, also for a player who comes later but in time. */
    @Test
    void arrivingInTimeKeepsIt() {
        execute(meet(world.warden(), "grove", 1, "morning"));
        execute(new TypedCommand.Wait(14_400));
        execute(new TypedCommand.Wait(3_600));
        assertEquals("grove", place(world.warden()));
        assertEquals("Player and Warden meet as agreed: \"" + MORNING + "\"", told(new TypedCommand.Move("grove")).getLast());
        assertEquals(List.of("FULFILLED"), ended());
    }

    /** The last moment is still in time. After it the promise is broken, the narration says why, and the person has gone home. */
    @Test
    void aMissedMeetingIsExplained() {
        execute(meet(world.warden(), "grove", 1, "morning"));
        for (int wait = 0; wait < 3; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(1, promises().size());
        assertEquals("grove", place(world.warden()));
        assertEquals("The time is over and Player has not come to the meeting with Warden: \"" + MORNING + "\"",
                told(new TypedCommand.Wait(600)).getLast());
        assertEquals(List.of("BROKEN"), ended());
        assertEquals("trailhead", place(world.warden()));
        assertEquals(1, told(new TypedCommand.Wait(600)).size(), "it is told once");
    }

    /** Somebody who has left cannot come, and nobody is to blame. */
    @Test
    void whoeverCannotComeReleasesThePlayer() {
        execute(new TypedCommand.Move("grove"));
        execute(meet(hermit, "trailhead", 1, "morning"));
        execute(new TypedCommand.Wait(14_400));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals("Hermit does not come to the meeting with Player, and the promise ends without blame: \"Meeting: Mosslight Trailhead, "
                + "day 1, morning, from 05:00 to 12:00.\"", told(new TypedCommand.Wait(3_600)).getLast());
        assertEquals(List.of("RELEASED"), ended());
        assertNull(place(hermit));
    }

    /** Whoever travels along because the meeting was kept has come to it, and does not go home when it is over. */
    @Test
    void whoeverJoinsAtTheMeetingIsThere() {
        UUID ranger = ranger();
        execute(new TypedCommand.Move("grove"));
        execute(meet(ranger, "trailhead", 1, "morning"));
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Wait(14_400));
        assertEquals("grove", place(ranger));
        assertEquals("Player and Ranger meet as agreed: \"" + AT_THE_TRAILHEAD + "\"", told(new TypedCommand.Wait(3_600)).getLast());
        assertEquals("trailhead", place(ranger));
        execute(new TypedCommand.Wait(14_400));
        execute(new TypedCommand.Wait(14_400));
        assertEquals("trailhead", place(ranger), "a companion has no routine to go back to");
    }

    /** Two who travel together before the time comes do not miss each other, wherever they are. */
    @Test
    void whoeverTravelsAlongMissesNothing() {
        UUID ranger = ranger();
        execute(new TypedCommand.Move("grove"));
        execute(meet(ranger, "trailhead", 1, "morning"));
        execute(new TypedCommand.Speak(ranger, "Walk with me."));
        for (int wait = 0; wait < 2; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals("grove", place(ranger), "nobody is expected where the player is not");
        assertEquals("Ranger already travels with Player, and the promise ends without blame: \"" + AT_THE_TRAILHEAD + "\"",
                told(new TypedCommand.Wait(14_400)).getLast());
        assertEquals(List.of("RELEASED"), ended());
        assertEquals("grove", place(ranger));
    }

    /** A no is said and changes nothing: no time passes, no promise is made, and the same question can be answered otherwise later. */
    @Test
    void aNoCanBecomeAYes() {
        var evening = meet(world.warden(), "trailhead", 1, "evening");
        String terms = "\"Meeting: Mosslight Trailhead, day 1, evening, from 18:00 to 22:00.\"";
        assertEquals(List.of("Warden does not agree to meet Player: " + terms), told(evening));
        assertEquals(List.of(), promises());
        assertEquals(0L, jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class, world.campaign()));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals("Warden agrees to meet Player: " + terms, told(evening).getLast());
        assertEquals(1, promises().size());
    }

    /** What is not offered is refused in one way, whatever the reason; only who is not perceived is told apart. */
    @Test
    void whatIsNotOfferedIsRefused() {
        for (var ask : List.of(meet(world.warden(), "tower", 1, "morning"), meet(world.warden(), "cellar", 1, "morning"),
                meet(world.warden(), "grove", 1, "evening"), meet(world.warden(), "grove", 8, "morning"),
                meet(world.warden(), "grove", 1, "dusk"))) {
            refused(OperationAdmissionFailure.Kind.MEETING_UNAVAILABLE, ask);
        }
        for (UUID person : List.of(hermit, world.lurker(), world.player(), UUID.randomUUID())) {
            refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, meet(person, "grove", 1, "morning"));
        }
        execute(meet(world.warden(), "grove", 1, "morning"));
        refused(OperationAdmissionFailure.Kind.MEETING_UNAVAILABLE, meet(world.warden(), "grove", 2, "morning"));
        execute(new TypedCommand.Wait(14_400));
        execute(new TypedCommand.ReleasePromise(only()));
        execute(new TypedCommand.Wait(3_600));
        refused(OperationAdmissionFailure.Kind.MEETING_UNAVAILABLE, meet(world.warden(), "grove", 1, "morning"));
    }

    /** Both can agree not to meet; then nobody goes there. Saying that it is kept does not keep it. */
    @Test
    void anArrangedMeetingCanBeCalledOff() {
        execute(meet(world.warden(), "grove", 1, "morning"));
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.KeepPromise(only()));
        assertEquals(List.of("Warden lets Player off this promise: \"" + MORNING + "\""), told(new TypedCommand.ReleasePromise(only())));
        execute(new TypedCommand.Wait(14_400));
        execute(new TypedCommand.Wait(3_600));
        assertEquals("trailhead", place(world.warden()));
        assertEquals(List.of("RELEASED"), ended());
    }

    /** The page is offered the places of the people here with their next times, and shows an arranged meeting among what is coming. */
    @Test
    void thePageIsOfferedPlacesAndTimes() {
        var offered = options().meetings();
        assertEquals(List.of("grove", "trailhead"), offered.stream().map(Meeting::locationId).toList());
        assertEquals(List.of(world.warden()), offered.stream().map(Meeting::actorId).distinct().toList(), "the lurker is not seen");
        assertEquals("Lantern Grove", offered.getFirst().place().text());
        assertEquals(List.of("1 morning 18000 43200", "1 afternoon 43200 64800", "2 morning 104400 129600"), offered.getFirst().slots()
                .stream().limit(3).map(slot -> slot.day() + " " + slot.partOfDay() + " " + slot.startSeconds() + " " + slot.endSeconds())
                .toList());
        assertEquals(List.of(14, 7), offered.stream().map(meeting -> meeting.slots().size()).toList());
        assertNull(offered.getFirst().slots().getFirst().weekday());

        execute(meet(world.warden(), "grove", 1, "morning"));
        assertEquals(List.of(), options().meetings(), "one meeting with each person");
        var deadline = panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).coming().deadlines().getFirst();
        assertEquals(List.of(MORNING, FIVE, NOON), List.of(deadline.terms(), deadline.starts().seconds(), deadline.clock().seconds()));
        assertEquals("[" + MORNING + " true false]", options().promises().stream().map(open -> open.words() + " " + open.owed() + " "
                + open.keepable()).toList().toString());
    }

    /** What was agreed is never rewritten, and a copy of the playthrough still has the beginning, the end and the place. */
    @Test
    void theAgreementStays() {
        execute(meet(world.warden(), "grove", 1, "morning"));
        UUID meeting = only();
        assertThrows(DataAccessException.class, () -> jdbc.update("update actor_commitment set from_world_time = 1 where id = ?",
                meeting));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID player = jdbc.queryForObject("select debtor_actor_id from actor_commitment where campaign_id = ?", UUID.class, copy);
        assertEquals(new Meetings.Arranged("grove", FIVE, NOON, true), Promises.open(jdbc, copy, player).getFirst().meeting());
    }

    private static TypedCommand meet(UUID person, String place, long day, String part) {
        return new TypedCommand.ArrangeMeeting(person, place, day, part);
    }

    /** What the player could do now, read as the page reads it. */
    private ExplorationOptions.Options options() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options();
    }

    /** Commit a command and read what the narrator is told about it. */
    private List<String> told(TypedCommand command) {
        return narrated(execute(command)).events().stream().map(PublicFact::text).toList();
    }

    /** The command must be refused before anything is written. */
    private void refused(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        long before = revision();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> service.execute(world.owner(), world.adventure(),
                world.campaign(), new OperationAdmissionService.Command(UUID.randomUUID().toString(), before, command.type(),
                        command.payload())));
        assertEquals(kind, failure.kind(), command.toString());
        assertEquals(before, revision());
    }

    /** The scout, who stands in the grove. */
    private UUID ranger() {
        return jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'ranger'", UUID.class, world.campaign());
    }

    /** Where somebody is, or null for whoever is in no place. */
    private String place(UUID actor) {
        return jdbc.queryForObject("select location_id from actor where campaign_id = ? and id = ?", String.class, world.campaign(), actor);
    }

    /** The one open promise. */
    private UUID only() {
        return jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = 'OPEN'", UUID.class,
                world.campaign());
    }

    /** How the ended promises ended, in the order of their ends. */
    private List<String> ended() {
        return jdbc.queryForList("select status from actor_commitment where campaign_id = ? and status <> 'OPEN' order by "
                + "resolved_event_sequence", String.class, world.campaign());
    }

    /** The open promises on the page: who owes, the other person, the words, both times and what keeps it. */
    private List<String> promises() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().promises().stream()
                .map(promise -> promise.direction() + " " + promise.creditor() + " " + promise.terms() + " " + promise.fromWorldTime() + " "
                        + promise.dueWorldTime() + " " + promise.keptBy()).toList();
    }
}
