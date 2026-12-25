package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.rpgengine.commands.TypedCommand.Promise;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.knowledge.KnowledgeChange;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Real PostgreSQL proof that people remember what they were part of or saw and nothing else, and that the narrator is told who was
 * there (P22.6-B, ADR 0081). The warden stands at the trailhead with the hidden lurker. The hermit, who dies two hours into the
 * story, stands in the grove with the sexton and with the miller, who goes to the ridge at one o'clock.
 */
@SpringBootTest
class EpisodesInPlayTest extends NarrationCampaign {
    private static final String BELL = "The silver bell rang twice.";
    private static final String ASKED = "Do you remember the silver bell?";
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    EpisodesInPlayTest() { }

    /** Put the miller and the sexton beside the hermit, and let the hermit die. */
    @Override
    @SuppressWarnings("unchecked")
    void adjust(Map<String, byte[]> files) {
        var npcs = definitions(files, "npcs.json");
        npcs.add(Map.of("id", "miller", "kind", "npc", "data", Map.of("name", "Miller", "role", "Grinds the corn", "location", "grove",
                "schedule", List.of(Map.of("from", "00:00", "location", "grove"), Map.of("from", "01:00", "location", "ridge")))));
        npcs.add(Map.of("id", "sexton", "kind", "npc", "data", Map.of("name", "Sexton", "role", "Rings the bell", "location", "grove")));
        var recluse = (Map<String, Object>) npcs.stream().filter(npc -> npc.get("id").equals("hermit")).findFirst().orElseThrow()
                .get("data");
        recluse.put("facts", List.of(Map.of("id", "died", "text", "The hermit does not wake up.", "visibility", "secret")));
        recluse.put("life", Map.of("changes", List.of(Map.of("id", "dies", "to", "dead", "when",
                Map.of("ge", List.of(Map.of("worldTime", "hours"), 2)), "fact", "died"))));
        put(files, "npcs.json", npcs);
    }

    /** Whom the player deals with remembers it, whoever stands there saw it, and whoever is elsewhere knows nothing of it. */
    @Test
    void whoWasThereRemembers() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning."));
        execute(new TypedCommand.Speak(world.warden(), "Is the gate open?"));
        execute(new TypedCommand.TransferItem(kit(), world.warden(), 1));
        execute(new TypedCommand.UseAbility("focus", List.of(world.warden())));
        assertEquals(List.of("TARGET TALK noticed pinned trailhead", "TARGET TALK noticed trailhead", "TARGET GIFT noticed pinned trailhead",
                "TARGET DEED noticed trailhead"), memories(world.warden()));
        assertEquals(List.of("WITNESS TALK trailhead", "WITNESS TALK trailhead", "WITNESS GIFT trailhead", "WITNESS DEED trailhead"),
                memories(world.lurker()));
        assertEquals(List.of(), memories(hermit));

        // Waiting, travelling and what the player does to themselves leave nothing.
        execute(new TypedCommand.UseAbility("steady", List.of()));
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(), memories(hermit));
        assertEquals(4, memories(world.warden()).size());
    }

    /** The promise is remembered instead of the words that made it. Its end reaches the other person, and no bystander sees it. */
    @Test
    void theEndOfAPromiseReachesOnlyTheOther() {
        execute(new TypedCommand.Speak(world.warden(), "I will be quick.", null, new Promise(Kept.WORD, null, 600L)));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("TARGET PROMISE_MADE noticed pinned trailhead", "TOLD PROMISE_BROKEN pinned -"), memories(world.warden()));
        assertEquals(List.of(), memories(person("miller")));
        assertEquals(List.of("WITNESS PROMISE_MADE trailhead"), memories(world.lurker()));
    }

    /** A death stays with who is still there when it happens. Who had gone by then knows nothing, and the dead remember nothing. */
    @Test
    void whoSeesADeathKeepsIt() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Speak(hermit, "Good evening."));
        execute(new TypedCommand.Wait(7_200));
        assertEquals("ridge", jdbc.queryForObject("select location_id from actor where id = ?", String.class, person("miller")));
        assertEquals(List.of("WITNESS TALK noticed grove"), memories(person("miller")));
        assertEquals(List.of("WITNESS TALK noticed grove", "WITNESS DIED noticed pinned grove"), memories(person("sexton")));
        assertEquals(List.of("TARGET TALK noticed pinned grove"), memories(hermit));
    }

    /** A recalled scene says who of the people here now was there; somebody who was not is not named, so they cannot speak of it. */
    @Test
    void theNarratorIsToldWhoWasThere() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Speak(hermit, BELL));
        pass(12);
        String said = "recall.1|Memory of day 1. Player to Hermit: \"" + BELL + "\".";
        assertEquals(List.of(said + " Among those present then: Miller, Sexton."), recalled(new TypedCommand.Speak(person("miller"), ASKED)));
        assertEquals(List.of(said + " Among those present then: Miller, Sexton."), recalled(new TypedCommand.Speak(hermit, ASKED)));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of(said), recalled(new TypedCommand.Speak(world.warden(), ASKED)));
    }

    /** Somebody hidden saw it too, and remembers it; the narrator is not told, also once the player knows of them. */
    @Test
    void somebodyHiddenThenIsNotNamedLater() {
        execute(new TypedCommand.Speak(world.warden(), BELL));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "actor:" + world.lurker(), KnowledgeChange.Predicate.EXISTS, null, null,
                null, null, null, KnowledgeChange.Disclosure.COMMON, KnowledgeChange.Truth.TRUE, null, 0));
        execute(new TypedCommand.Speak(world.lurker(), "How long have you been here?"));
        pass(12);
        assertEquals(List.of("WITNESS TALK trailhead", "TARGET TALK noticed pinned trailhead"), memories(world.lurker()));
        var told = recalled(new TypedCommand.Speak(world.warden(), ASKED));
        assertEquals(List.of("recall.1|Memory of day 1. Player to Warden: \"" + BELL + "\"."), told);
        assertFalse(told.toString().contains("Lurker"), told.toString());
    }

    /** What is not told to the player is remembered by nobody, and a memory is neither invented nor rewritten. */
    @Test
    void theDatabaseKeepsMemoriesHonest() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning."));
        long spoken = sequence("SPEECH_DELIVERED");
        promise(world.warden(), hermit, "I will bring the wood.");
        long hidden = sequence("test-narration");
        assertDoesNotThrow(() -> remember(hermit, spoken, 0));
        for (var forged : List.<Executable>of(() -> remember(hermit, hidden, 0),
                () -> remember(world.player(), spoken, 0), () -> remember(person("miller"), spoken, 1),
                () -> jdbc.update("update actor_episode set role = 'TARGET' where actor_id = ?", hermit),
                () -> jdbc.update("delete from actor_episode where actor_id = ?", hermit))) {
            assertThrows(DataAccessException.class, forged);
        }
    }

    /** A copy of the playthrough has new people, who remember the same. */
    @Test
    void aRestoredCopyKeepsTheMemories() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning."));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID warden = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'warden'", UUID.class, copy);
        assertEquals(memories(world.warden()), memories(warden));
        assertEquals(1, memories(warden).size());
    }

    /** Store a memory of an event as if it belonged to a revision that many commits later. */
    private void remember(UUID person, long sequence, int later) {
        jdbc.update("insert into actor_episode (campaign_id, actor_id, event_sequence, role, kind, noticed, pinned, episode_revision, "
                + "episode_world_time) select campaign_id, ?, sequence, 'WITNESS', 'TALK', false, false, state_revision + ?, "
                + "world_time_seconds from campaign_event where campaign_id = ? and sequence = ?", person, later, world.campaign(),
                sequence);
    }

    /** Sequence of the last event of a type. */
    private long sequence(String type) {
        return jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ? and event_type = ?", Long.class,
                world.campaign(), type);
    }

    /** What one person remembers, in the order it happened: role, kind, whether the player noticed them, whether it is pinned, place. */
    private List<String> memories(UUID person) {
        return jdbc.queryForList("select role || ' ' || kind || case when noticed then ' noticed' else '' end || case when pinned then "
                + "' pinned' else '' end || ' ' || coalesce(location_id, '-') from actor_episode where actor_id = ? order by "
                + "event_sequence", String.class, person);
    }

    /** Commit a command and read the memories the narrator is given. */
    private List<String> recalled(TypedCommand command) {
        return facts(narrated(execute(command))).stream().filter(fact -> fact.startsWith("recall.")).toList();
    }

    /** Let that many commits go by, a minute each. */
    private void pass(int commits) {
        for (int commit = 0; commit < commits; commit++) {
            execute(new TypedCommand.Wait(60));
        }
    }

    private UUID kit() {
        return jdbc.queryForObject("select id from item_instance where actor_id = ? and definition_id = 'kit'", UUID.class,
                world.player());
    }

    private UUID person(String definition) {
        return jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = ?", UUID.class, world.campaign(),
                definition);
    }
}
