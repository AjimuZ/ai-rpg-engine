package org.rpgengine.panels;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestPack;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sentences of events with the public names of things (P22.9): places, items, quests with their objectives, conditions, and everything
 * the template of a fight names. What has no public name keeps its identity, and the stored event is never changed. No database.
 */
class EventWordingTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WARDEN = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Map<UUID, String> NAMES = Map.of(PLAYER, "Mira", WARDEN, "Warden");
    private static final String FIGHT = "11111111-1111-1111-1111-111111111111";
    private static PanelContent quests;
    private static PanelContent fights;

    /** Construct a stateless fixture. */
    EventWordingTest() { }

    /** Compile both packs once. */
    @BeforeAll
    static void compile() throws Exception {
        quests = content(QuestPack.files());
        fights = content(EncounterPack.tactics());
    }

    /** A place, an item and a quest are called what the pack calls them, in the language of the campaign. */
    @Test
    void thingsHaveTheirNames() {
        String moved = "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\",\"seconds\":0}";
        assertEquals("Mira moved from Mosslight Trailhead to Lantern Grove.", state(quests, SupportedLocale.EN, "ACTOR_MOVED", moved));
        assertEquals("Spostamento di Mira: da Inizio del sentiero di Mosslight a Boschetto delle lanterne.",
                state(quests, SupportedLocale.IT, "ACTOR_MOVED", moved));
        assertEquals("Mira obtains 2 × Lamp Oil.", state(quests, SupportedLocale.EN, "ITEM_CREATED",
                "{\"recipientActorId\":\"" + PLAYER + "\",\"definitionId\":\"lamp-oil\",\"quantity\":2}"));
        assertEquals("Mira trades with Warden: gives 1 × Shield, receives 20 × Coin.", state(quests, SupportedLocale.EN, "ITEM_TRADED",
                "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + WARDEN + "\",\"offered\":[{\"definitionId\":\"shield\","
                        + "\"quantity\":1}],\"requested\":[{\"definitionId\":\"coin\",\"quantity\":20}]}"));
        assertEquals("Mira uses up 2 × Lamp Oil.", state(quests, SupportedLocale.EN, "ITEM_SPENT",
                "{\"actorId\":\"" + PLAYER + "\",\"definitionId\":\"lamp-oil\",\"quantity\":2}"));
        assertEquals("Mira accepts the quest Find the Waystone.", state(quests, SupportedLocale.EN, "QUEST_ACCEPTED",
                "{\"actorId\":\"" + PLAYER + "\",\"questId\":\"survey\"}"));
    }

    /** The place of a dated event is called what the pack calls it (P22.10-B). */
    @Test
    void aDatedEventNamesItsPlace() {
        String event = "{\"eventId\":\"feast\",\"name\":\"Lantern Feast\",\"locale\":\"en\",\"at\":64800,\"placeId\":\"grove\"}";
        assertEquals("\"Lantern Feast\" happens at 18:00 on day 1 (place: Lantern Grove).",
                state(quests, SupportedLocale.EN, "DATED_EVENT", event));
        assertEquals("\"Lantern Feast\" accade il giorno 1 alle 18:00 (luogo: Boschetto delle lanterne).",
                state(quests, SupportedLocale.IT, "DATED_EVENT", event));
        assertEquals("\"Lantern Feast\" happens at 18:00 on day 1 (place: grove).", state(null, SupportedLocale.EN, "DATED_EVENT", event));
    }

    /** An objective's own full stop does not end the sentence it is put in, and an outcome without a description keeps its identity. */
    @Test
    void authoredTextFitsTheSentence() {
        assertEquals("Quest Find the Waystone: objective reached (Reach the grove).", state(quests, SupportedLocale.EN,
                "QUEST_OBJECTIVE_SATISFIED", "{\"questId\":\"survey\",\"objectiveId\":\"reach\"}"));
        assertEquals("Quest Find the Waystone is completed (outcome surveyed).", state(quests, SupportedLocale.EN, "QUEST_COMPLETED",
                "{\"questId\":\"survey\",\"outcomeId\":\"surveyed\"}"));
    }

    /** What the player spent points on is named too: an attribute by the rules, a skill and an ability by their definition. */
    @Test
    void anAdvancementNamesWhatWasChosen() {
        String chosen = "{\"actorId\":\"" + PLAYER + "\",\"kind\":\"%s\",\"id\":\"%s\",\"from\":%d,\"to\":%d}";
        assertEquals("Mira improves Might from 2 to 3.", state(quests, SupportedLocale.EN, "CHARACTER_ADVANCED",
                chosen.formatted("ATTRIBUTE", "might", 2, 3)));
        assertEquals("Mira improves Bladework from 1 to 2.", state(quests, SupportedLocale.EN, "CHARACTER_ADVANCED",
                chosen.formatted("SKILL", "bladework", 1, 2)));
        assertEquals("Mira learns Catch Breath.", state(quests, SupportedLocale.EN, "CHARACTER_ADVANCED",
                chosen.formatted("ABILITY", "steady", 0, 1)));
        assertEquals("Mira learns old-trick.", state(quests, SupportedLocale.EN, "CHARACTER_ADVANCED",
                chosen.formatted("ABILITY", "old-trick", 0, 1)));
    }

    /** A secret quest is not named by the event that ends it, nor is anything the pack does not know. */
    @Test
    void whatHasNoPublicNameKeepsItsIdentity() {
        assertEquals("Quest shadow is completed (outcome found).", state(quests, SupportedLocale.EN, "QUEST_COMPLETED",
                "{\"questId\":\"shadow\",\"outcomeId\":\"found\"}"));
        assertEquals("Mira moved from trailhead-of-old to test:dep#grove.", state(quests, SupportedLocale.EN, "ACTOR_MOVED",
                "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead-of-old\",\"to\":\"test:dep#grove\"}"));
        assertEquals("Mira moved from trailhead to grove.", state(null, SupportedLocale.EN, "ACTOR_MOVED",
                "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\"}"));
    }

    /** In a fight the zones, the opponents, the terms and the end have names; "from" and "to" are zones there, not places. */
    @Test
    void aFightIsToldWithItsNames() {
        assertEquals("Combat Parley Ground begins: Mira stands in zone Road.", state(fights, SupportedLocale.EN, "ENCOUNTER_STARTED",
                "{\"actorId\":\"" + PLAYER + "\",\"encounterId\":\"" + FIGHT + "\",\"templateId\":\"parley-ground\",\"zone\":\"road\"}"));
        assertEquals("Initiative is rolled: Mira 14, Captain 9.", state(fights, SupportedLocale.EN, "INITIATIVE_ROLLED",
                "{\"encounterId\":\"" + FIGHT + "\",\"order\":[{\"participantId\":\"player\",\"total\":14},"
                        + "{\"participantId\":\"captain\",\"total\":9}]}"));
        assertEquals("The terms An open road are agreed: the fight ends.", state(fights, SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING",
                "{\"encounterId\":\"" + FIGHT + "\",\"outcome\":\"AGREEMENT\",\"termsId\":\"open-road\"}"));
        assertEquals("The terms Pay the toll are agreed: the fight ends.", state(fights, SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING",
                "{\"encounterId\":\"" + FIGHT + "\",\"outcome\":\"AGREEMENT\",\"termsId\":\"toll\"}"));
        String settled = "{\"encounterId\":\"" + FIGHT + "\",\"outcome\":\"AGREEMENT\",\"seconds\":0,\"effectsEnded\":[]}";
        assertEquals("The fight is settled (outcome agreement) and the story resumes.", state(fights, SupportedLocale.EN,
                "ENCOUNTER_SETTLED", settled));
        assertEquals("Lo scontro è concluso (esito accordo) e la storia riprende.", state(fights, SupportedLocale.IT,
                "ENCOUNTER_SETTLED", settled));
    }

    /** The verdict decides which sentence is told, so it is put into words only where it is part of one. */
    @Test
    void theVerdictStillChoosesTheSentence() {
        assertEquals("No opponent remains in the fight: it is won.", state(fights, SupportedLocale.EN, "ENCOUNTER_OUTCOME_PENDING",
                "{\"encounterId\":\"" + FIGHT + "\",\"outcome\":\"VICTORY\"}"));
    }

    /** Names that make a sentence too long leave the sentence with identities instead of none. */
    @Test
    void namesThatAreTooLongAreLeftOut() throws Exception {
        var files = QuestPack.files();
        for (String file : new String[] {"locations.json", "locales/en.json"}) {
            files.put(file, new String(files.get(file), StandardCharsets.UTF_8)
                    .replace("Lantern Grove", "Lantern Grove ".repeat(100).strip()).getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("Mira moved from trailhead to grove.", state(content(files), SupportedLocale.EN, "ACTOR_MOVED",
                "{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\"}"));
    }

    /** The payload that is read is not the one that is changed. */
    @Test
    void theStoredEventIsUntouched() {
        JsonNode payload = JSON.readTree("{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\"}");
        var before = payload.deepCopy();
        new EventWording(SupportedLocale.EN, quests, "Mira", Map.of()).state("ACTOR_MOVED", 1, payload, NAMES);
        assertEquals(before, payload);
    }

    private static String state(PanelContent content, SupportedLocale locale, String type, String payload) {
        return new EventWording(locale, content, "Mira", Map.of(FIGHT, "parley-ground")).state(type, 1, JSON.readTree(payload), NAMES)
                .orElse(null);
    }

    private static PanelContent content(Map<String, byte[]> files) {
        return PanelContent.from(CampaignPackSnapshot.local(new PackCompiler().compile(new PackParser().parse(files))));
    }
}
