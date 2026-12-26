package org.rpgengine.narration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackStaging;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.narration.SceneTexts.Fact;
import org.rpgengine.narration.SceneTexts.Staged;
import org.rpgengine.presentation.SupportedLocale;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pure proof of which authored facts an answer is compared with (P22.6-C, ADR 0082), and of what the narrator learns of a moment. */
class SceneTextsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Every fact of the whole closure is there under the reference a claim about it stores, in both languages and whatever visibility it
     * declares; one that nobody can tell has no reference.
     */
    @Test
    void readsTheFactsOfTheWholeClosureInBothLanguages() throws Exception {
        var root = pack("test:root", List.of(Map.of("id", "stone", "text", "The key is under the stone.", "visibility", "secret"),
                Map.of("text", "The keeper hates the rain.")));
        var dependency = pack("test:dep", List.of(Map.of("id", "stone", "text", "The stone is hollow.")));
        var facts = SceneTexts.facts(new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", dependency)));
        assertEquals(List.of(new Fact("keeper/stone", List.of("The key is under the stone.", "La chiave è sotto la pietra.")),
                new Fact(null, List.of("The keeper hates the rain."))), of(facts, "key", "rain"));
        assertEquals(List.of(new Fact("test:dep#keeper/stone", List.of("The stone is hollow.", "La chiave è sotto la pietra."))),
                of(facts, "hollow"));
    }

    /**
     * Every moment of the closure is there under its canonical ID, with the choices that depend on nothing, in the author's order, and the
     * brief. Neither what would follow nor a choice with a condition is among it (P22.11-B, ADR 0097).
     */
    @Test
    void readsWhatTheNarratorMayKnowOfAMoment() throws Exception {
        var gate = Map.<String, Object>of("name", "At the Gate", "opening", "A lantern sways.", "brief", "The wind\nis loud.", "choices",
                List.of(Map.of("id", "refuse", "text", "Walk on", "outcome", "It sways."), Map.of("id", "carry", "text", "Carry it",
                        "outcome", "It is heavy.", "when", Map.of("visited", "grove")), Map.of("id", "light", "text", "Light it",
                                "outcome", "It burns.")));
        var root = pack("test:root", List.of(), Map.of("gate", gate), Map.of("/choices/light/text", "Accendila", "/brief",
                "Il vento è forte."));
        var dependency = pack("test:dep", List.of(), Map.of("gate", Map.of("name", "An Owl", "opening", "An owl calls.")), Map.of());
        assertEquals(Map.of("gate", new Staged(List.of(
                Map.of(SupportedLocale.EN, en("Walk on"), SupportedLocale.IT, en("Walk on")),
                Map.of(SupportedLocale.EN, en("Light it"), SupportedLocale.IT, new Text("Accendila", SupportedLocale.IT))),
                Map.of(SupportedLocale.EN, en("The wind is loud."), SupportedLocale.IT, new Text("Il vento è forte.", SupportedLocale.IT))),
                "test:dep#gate", new Staged(List.of(), Map.of())),
                SceneTexts.staged(new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", dependency))));
    }

    private static Text en(String value) {
        return new Text(value, SupportedLocale.EN);
    }

    /** The facts whose first text has one of these words, in the order they were read. */
    private static List<Fact> of(List<Fact> facts, String... words) {
        return facts.stream().filter(fact -> List.of(words).stream().anyMatch(fact.texts().getFirst()::contains)).toList();
    }

    /** The bundled fantasy fixture under another ID with one keeper who has these facts; its overlay translates {@code stone}. */
    private static CompiledPack pack(String id, List<Map<String, Object>> facts) throws Exception {
        return pack(id, facts, Map.of(), Map.of());
    }

    /**
     * The same fixture with authored moments.
     *
     * @param facts facts of the keeper; with none the overlay translates nothing of theirs
     * @param moments data of each moment by its ID
     * @param words Italian texts of the moment {@code gate} by field
     */
    @SuppressWarnings("unchecked")
    private static CompiledPack pack(String id, List<Map<String, Object>> facts, Map<String, Map<String, Object>> moments,
            Map<String, String> words) throws Exception {
        var files = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(SceneTextsTest.class.getResource("/packs/fantasy-exploration").toURI())).files());
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("id", id);
        var listed = new ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "npcs.json", "category", "npcs"));
        if (!moments.isEmpty()) {
            listed.add(Map.of("path", "moments.json", "category", "anchors"));
            files.put("moments.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", moments.entrySet().stream()
                    .map(moment -> Map.of("id", moment.getKey(), "kind", "anchor", "data", moment.getValue())).toList())));
        }
        manifest.put("files", listed);
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(Map.of("id", "keeper", "kind",
                "npc", "data", Map.of("name", "Keeper", "role", "Fixture role", "location", "grove", "facts", facts))))));
        var italian = (Map<String, Object>) JSON.readValue(files.get("locales/it.json"), Map.class);
        var entries = new ArrayList<>((List<Object>) italian.get("entries"));
        if (!facts.isEmpty()) {
            entries.add(Map.of("id", "keeper", "field", "/facts/stone/text", "text", "La chiave è sotto la pietra."));
        }
        words.forEach((field, text) -> entries.add(Map.of("id", "gate", "field", field, "text", text)));
        italian.put("entries", entries);
        files.put("locales/it.json", JSON.writeValueAsBytes(italian));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
