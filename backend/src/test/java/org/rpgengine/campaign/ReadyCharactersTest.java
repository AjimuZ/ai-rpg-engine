package org.rpgengine.campaign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.ReadyCharacters.Name;
import org.rpgengine.campaign.ReadyCharacters.ReadyCharacter;
import org.rpgengine.campaign.ReadyCharacters.Value;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackStaging;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The list of ready-made characters (P22.1-B, ADR 0072): authored order, names in the language asked for with an honest
 * fallback, and exactly the values creation stores for the same choice. Pure; no database.
 */
class ReadyCharactersTest {
    /** Construct a stateless fixture. */
    ReadyCharactersTest() {
    }

    /** The fantasy sample is English only, so an Italian reader gets English names that say so. */
    @Test
    void listsTheBundledCharacterWithItsValues() throws Exception {
        var pack = compile(files("/sample-adventure"));
        assertEquals(List.of(new ReadyCharacter("scout", new Name("Scout", "en", false),
                List.of(new Value("awareness", new Name("Awareness", "en", false), 2),
                        new Value("might", new Name("Might", "en", false), 2)),
                List.of(new Value("fieldwork", new Name("Trailcraft", "en", false), 1),
                        new Value("bladework", new Name("Bladework", "en", false), 2)))),
                ReadyCharacters.of(CampaignPackSnapshot.local(pack), SupportedLocale.EN));
        var italian = ReadyCharacters.of(CampaignPackSnapshot.local(pack), SupportedLocale.IT).getFirst();
        assertEquals(new Name("Scout", "en", true), italian.name());
        assertEquals(new Name("Awareness", "en", true), italian.attributes().getFirst().name());
    }

    /** A translated pack answers in Italian: archetype, attributes and skills. */
    @Test
    void namesFollowTheLanguageAskedFor() throws Exception {
        var snapshot = CampaignPackSnapshot.local(compile(files("/sample-adventure-2")));
        var courier = ReadyCharacters.of(snapshot, SupportedLocale.IT).getFirst();
        assertEquals("courier", courier.archetypeId());
        assertEquals(List.of("Riflessi", "Tecnica"), courier.attributes().stream().map(value -> value.name().text()).toList());
        assertEquals(List.of("Intrusione in rete", "Tiro"), courier.skills().stream().map(value -> value.name().text()).toList());
        assertEquals(List.of(1, 2), courier.skills().stream().map(Value::value).toList());
        for (var name : List.of(courier.name(), courier.attributes().getFirst().name(), courier.skills().getFirst().name())) {
            assertEquals("it", name.locale(), name.text());
            assertEquals(false, name.fallback(), name.text());
        }
    }

    /** What is listed is what creation stores, for every archetype of every bundled and fixture pack. */
    @Test
    void theListedValuesAreTheOnesCreationStores() throws Exception {
        for (String folder : List.of("/sample-adventure", "/sample-adventure-2", "/packs/fantasy-exploration",
                "/packs/science-fiction-salvage")) {
            var pack = compile(files(folder));
            var listed = ReadyCharacters.of(CampaignPackSnapshot.local(pack), SupportedLocale.EN);
            assertEquals(1, listed.size(), folder);
            for (var character : listed) {
                var stored = CharacterCreation.resolve(pack,
                        new CharacterChoices("Player", character.archetypeId(), Map.of(), Map.of(), null, null));
                assertEquals(stored.attributes(), values(character.attributes()), folder);
                assertEquals(stored.skills(), values(character.skills()), folder);
            }
        }
    }

    /** Authored order survives, an omitted value shows its minimum, and a profile without archetypes lists none. */
    @Test
    void keepsAuthoredOrderAndShowsOmittedValues() throws Exception {
        var files = files("/sample-adventure");
        String creation = new String(files.get("creation.json"), StandardCharsets.UTF_8);
        int from = creation.indexOf("\"archetypes\":[") + "\"archetypes\":[".length();
        int to = creation.indexOf("}}],", from) + 2;
        files.put("creation.json", (creation.substring(0, from) + "{\"id\":\"watcher\",\"name\":\"Watcher\",\"attributes\":"
                + "{\"awareness\":3},\"skills\":{}}," + creation.substring(from)).getBytes(StandardCharsets.UTF_8));
        var both = ReadyCharacters.of(CampaignPackSnapshot.local(compile(files)), SupportedLocale.EN);
        assertEquals(List.of("watcher", "scout"), both.stream().map(ReadyCharacter::archetypeId).toList());
        assertEquals(Map.of("awareness", 3, "might", 0), values(both.getFirst().attributes()));
        assertEquals(Map.of("fieldwork", 0, "bladework", 0), values(both.getFirst().skills()));

        files.put("creation.json", (creation.substring(0, from) + creation.substring(to)).getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of(), ReadyCharacters.of(CampaignPackSnapshot.local(compile(files)), SupportedLocale.EN));
    }

    /** A rank above the real cap of a dependency's skill compiles but cannot be created, so only that archetype is left out. */
    @Test
    void leavesOutAnArchetypeThatCreationRefuses() throws Exception {
        var mechanics = files("/packs/fantasy-exploration");
        replace(mechanics, "adventure.json", "sample:fantasy-exploration", "test:mechanics");
        replace(mechanics, "skills.json", "\"maxRank\": 3", "\"maxRank\": 1");
        var dependency = compile(mechanics);
        var files = files("/packs/fantasy-exploration");
        replace(files, "adventure.json", "\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"dependencies\": [{\"id\": "
                + "\"test:mechanics\", \"version\": \"1.0.0\", \"hash\": \"" + "a".repeat(64) + "\"}],");
        replace(files, "creation.json", "\"fieldwork\"", "\"test:mechanics#fieldwork\"");
        replace(files, "creation.json", "\"skillBudget\": 1", "\"skillBudget\": 5");
        replace(files, "creation.json", "\"archetypes\": [", "\"archetypes\": [{\"id\": \"expert\", \"name\": \"Expert\", "
                + "\"attributes\": {}, \"skills\": {\"test:mechanics#fieldwork\": 2}},");
        var root = new PackCompiler((id, version, hash) -> Optional.of(Map.of("fieldwork", "skill")))
                .compile(new PackParser().parse(files));
        var snapshot = new CampaignPackSnapshot(root,
                Map.of("sample:fantasy-exploration", root, "test:mechanics", dependency));
        assertThrows(IllegalArgumentException.class, () -> CharacterCreation.resolve(snapshot,
                new CharacterChoices("Player", "expert", Map.of(), Map.of(), null, null)));
        var listed = ReadyCharacters.of(snapshot, SupportedLocale.EN);
        assertEquals(List.of("surveyor"), listed.stream().map(ReadyCharacter::archetypeId).toList());
        assertEquals(Map.of("test:mechanics#fieldwork", 1), values(listed.getFirst().skills()));
    }

    /** Content that can create no character at all is a broken guarantee, never an input error or an empty list. */
    @Test
    void contentThatCannotCreateACharacterIsReportedAsBroken() throws Exception {
        var files = files("/packs/fantasy-exploration");
        String item = "{\"item\":\"kit\",\"quantity\":1}";
        files.put("creation.json", new String(files.get("creation.json"), StandardCharsets.UTF_8).replaceFirst(
                "(?s)\\\"startingItems\\\"\\s*:\\s*\\[.*?\\]", "\"startingItems\":[" + item + "," + item + "]")
                .getBytes(StandardCharsets.UTF_8));
        var snapshot = CampaignPackSnapshot.local(compile(files));
        assertThrows(IllegalStateException.class, () -> ReadyCharacters.of(snapshot, SupportedLocale.EN));
    }

    /** @return the listed values by canonical ID */
    private static Map<String, Integer> values(List<Value> values) {
        return values.stream().collect(Collectors.toMap(Value::id, Value::value));
    }

    /** Replace a text that one file must contain, so a changed fixture cannot turn a case into another one. */
    private static void replace(Map<String, byte[]> files, String path, String from, String to) {
        String text = new String(files.get(path), StandardCharsets.UTF_8);
        assertTrue(text.contains(from), path + " lacks " + from);
        files.put(path, text.replace(from, to).getBytes(StandardCharsets.UTF_8));
    }

    /** Stage one pack folder of the test classpath as a mutable file index. */
    private static Map<String, byte[]> files(String folder) throws Exception {
        return new TreeMap<>(new PackStaging(PackStaging.Limits.standard())
                .directory(Path.of(ReadyCharactersTest.class.getResource(folder).toURI())).files());
    }

    /** Parse and compile exact bytes. */
    private static CompiledPack compile(Map<String, byte[]> files) {
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
