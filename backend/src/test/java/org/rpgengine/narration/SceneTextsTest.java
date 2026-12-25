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
import org.rpgengine.narration.SceneTexts.Fact;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pure proof of which authored facts an answer is compared with (P22.6-C, ADR 0082). */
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

    /** The facts whose first text has one of these words, in the order they were read. */
    private static List<Fact> of(List<Fact> facts, String... words) {
        return facts.stream().filter(fact -> List.of(words).stream().anyMatch(fact.texts().getFirst()::contains)).toList();
    }

    /** The bundled fantasy fixture under another ID with one keeper who has these facts; its overlay translates {@code stone}. */
    @SuppressWarnings("unchecked")
    private static CompiledPack pack(String id, List<Map<String, Object>> facts) throws Exception {
        var files = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(SceneTextsTest.class.getResource("/packs/fantasy-exploration").toURI())).files());
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("id", id);
        var listed = new ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "npcs.json", "category", "npcs"));
        manifest.put("files", listed);
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(Map.of("id", "keeper", "kind",
                "npc", "data", Map.of("name", "Keeper", "role", "Fixture role", "location", "grove", "facts", facts))))));
        var italian = (Map<String, Object>) JSON.readValue(files.get("locales/it.json"), Map.class);
        var entries = new ArrayList<>((List<Object>) italian.get("entries"));
        entries.add(Map.of("id", "keeper", "field", "/facts/stone/text", "text", "La chiave è sotto la pietra."));
        italian.put("entries", entries);
        files.put("locales/it.json", JSON.writeValueAsBytes(italian));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
