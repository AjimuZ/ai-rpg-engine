package org.rpgengine.commands;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.knowledge.KnowledgeChange;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Real PostgreSQL proof of what the narrator is told about the scene (P22.2, ADR 0073), over a campaign of a sealed pack: the
 * place, the people the player perceives, what is open between them and the quests under way enter as background facts, and
 * everybody perceived may speak. A concealed person, a hidden quest, goals, authored secrets, promises between others and
 * people only reported here never enter. Wording and budget are proven by {@code SceneCardTest}.
 */
@SpringBootTest
class NarrationSceneTest extends NarrationCampaign {
    /** Text no narration may ever receive: a goal, authored facts, a persona, a hidden quest and all about the concealed lurker. */
    private static final List<String> SECRETS = List.of("Sell the lantern key", "moved the boundary stones", "Shadow the player",
            "Follow the player to the tower", "Lurker", "Hidden watcher", "Crouches behind the shelter",
            "Whispers through the teeth", "Losing the keys in the dark", "Will not name who passed before");

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    NarrationSceneTest() { }

    /** The whole card of one ordinary moment, and nothing the player may not know. */
    @Test
    void tellsThePlaceThePeopleAndWhatIsOpenBetweenThem() {
        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals("active", jdbc.queryForObject("select status from quest_state where campaign_id = ? and quest_id = 'shadow'",
                String.class, world.campaign()), "the hidden quest is under way, so its absence below is a decision");
        jdbc.update("insert into actor_condition (campaign_id, actor_id, condition_id, stacks, remaining_rounds, "
                + "applied_revision, updated_revision) values (?, ?, 'chilled', 1, 3, 0, 0)", world.campaign(), world.player());
        promise(world.warden(), world.player(), "I will show you the ford before dusk.");
        promise(world.player(), hermit, "I will bring salt to the grove.");
        promise(world.lurker(), world.player(), "I will not follow you.");
        promise(world.warden(), world.lurker(), "I will leave the gate open.");
        var context = narrated(execute(new TypedCommand.Speak(world.warden(), "Good evening")));
        assertEquals(List.of("scene.place|Place: Mosslight Trailhead.",
                "scene.place.about|About the place: A footpath leaves a public shelter beneath bright leaves.",
                "scene.time|World time: day 1, night.", "scene.person.1|Present: Warden, Trail keeper.",
                "scene.person.1.voice|Voice of Warden: Slow and careful. Never says: never mind. Talks like this: “Mind the "
                        + "step.”",
                "scene.person.1.about|About Warden: Keeps a brass lantern by the gate.",
                "scene.promise.1|Open promise of Warden to Player: \"I will show you the ford before dusk.\".",
                "scene.quest.1|Quest under way: Find the Waystone.", "scene.conditions|Conditions of Player: Chilled."),
                facts(context));
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), context.speakers());
        assertNothingSecret(context);
        String all = context.toString();
        for (String absent : List.of("salt to the grove", "not follow you", "leave the gate open", "Hermit")) {
            assertFalse(all.contains(absent), absent);
        }
    }

    /** Whoever the player perceives may speak without being addressed, and the scene follows the player. */
    @Test
    void whoeverIsPresentMaySpeakWhereverThePlayerIs() {
        promise(world.warden(), world.player(), "I will show you the ford before dusk.");
        promise(world.player(), hermit, "I will bring salt to the grove.");
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")),
                narrated(execute(new TypedCommand.Wait(60))).speakers());
        var grove = narrated(execute(new TypedCommand.Move("grove")));
        assertEquals(List.of(new KnownActor(hermit, "Hermit")), grove.speakers());
        assertEquals(List.of("scene.place|Place: Lantern Grove.",
                "scene.place.about|About the place: Pale flowers surround a weathered waystone.",
                "scene.time|World time: day 1, night.", "scene.person.1|Present: Hermit, Recluse.",
                "scene.promise.1|Open promise of Player to Hermit: \"I will bring salt to the grove.\"."), facts(grove));
        assertNothingSecret(grove);
    }

    /** A concealed person enters by name once it is revealed; what the pack keeps secret about it stays out. */
    @Test
    void aConcealedPersonEntersByNameOnlyAfterItsReveal() {
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "actor:" + world.lurker(), KnowledgeChange.Predicate.EXISTS, null,
                null, null, null, null, KnowledgeChange.Disclosure.COMMON, KnowledgeChange.Truth.TRUE, null, 0));
        var context = narrated(execute(new TypedCommand.Wait(60)));
        assertEquals(List.of(new KnownActor(world.lurker(), "Lurker"), new KnownActor(world.warden(), "Warden")),
                context.speakers());
        assertEquals("scene.person.1|Present: Lurker.", facts(context).get(3));
        for (String secret : SECRETS) {
            assertEquals(secret.equals("Lurker"), context.toString().contains(secret), secret);
        }
    }

    /** Somebody only reported to be here is not present and does not speak. */
    @Test
    void aReportIsNotPresence() {
        var operation = execute(new TypedCommand.Wait(60));
        jdbc.update("insert into actor_sighting (campaign_id, observer_actor_id, subject_actor_id, location_id, acquisition, "
                + "informant_actor_id, observed_revision, observed_world_time, observed_event_sequence) select campaign_id, "
                + "observer_actor_id, ?, location_id, 'TOLD', subject_actor_id, observed_revision, observed_world_time, "
                + "observed_event_sequence from actor_sighting where campaign_id = ? and observer_actor_id = ? and "
                + "subject_actor_id = ?", hermit, world.campaign(), world.player(), world.warden());
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), narrated(operation).speakers());
    }

    /** The scene is the present one, so an action narrated after a later one has its own events and no scene. */
    @Test
    void anEarlierActionIsNarratedWithoutTheLaterScene() {
        var spoken = execute(new TypedCommand.Speak(world.warden(), "Good evening"));
        execute(new TypedCommand.Move("grove"));
        var context = narrated(spoken);
        assertEquals(List.of(), context.facts());
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), context.speakers());
        assertEquals(1, context.events().size());
    }

    /** An Italian campaign is told the scene in Italian, and which texts the pack has only in English. */
    @Test
    void anItalianCampaignIsToldInItalian() {
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = locale_revision + 1, "
                + "updated_at = now(), row_version = row_version + 1 where campaign_id = ?", world.campaign());
        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals(List.of("scene.place|Luogo: Inizio del sentiero di Mosslight.",
                "scene.place.about|Descrizione del luogo: Un sentiero parte da un riparo pubblico sotto un fogliame luminoso.",
                "scene.time|Tempo del mondo: giorno 1, notte.",
                "scene.person.1|Presente: Warden, Trail keeper (testo in inglese).",
                "scene.person.1.voice|Voce di Warden (testo in inglese): Slow and careful. Dà del voi.",
                "scene.person.1.about|Descrizione di Warden (testo in inglese): Keeps a brass lantern by the gate.",
                "scene.quest.1|Missione in corso: Trova la pietra segnavia."),
                facts(narrated(execute(new TypedCommand.Wait(60)))));
    }

    private static void assertNothingSecret(NarrationContext context) {
        for (String secret : SECRETS) {
            assertFalse(context.toString().contains(secret), secret);
        }
    }
}
