package org.rpgengine.campaign;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackStaging;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.LifeStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Pure resolution of the NPCs a campaign starts with: identity, order, language, stored name and the closure limit. */
class NpcPlacementTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Framework-created fixture; tests use explicit pack bytes and no database. */
    NpcPlacementTest() { }

    /** A pack without NPCs places nobody, as every campaign did before. */
    @Test
    void aPackWithoutNpcsPlacesNobody() throws Exception {
        assertEquals(List.of(), NpcPlacement.resolve(CampaignPackSnapshot.local(pack("test:empty", List.of())),
                SupportedLocale.EN));
    }

    /**
     * Definitions of every pack are placed under canonical IDs, in ID order. A secret NPC is placed too: who may see it is
     * decided by the perception rules. The Italian campaign gets the translated name where the pack has one.
     */
    @Test
    void placesTheWholeClosureInTheCampaignLanguage() throws Exception {
        var root = pack("test:root", List.of(npc("warden", "Warden", "trailhead", null), npc("lurker", "Lurker", "grove", "secret")));
        var dependency = pack("test:dep", List.of(npc("warden", "Other warden", "grove", null)));
        var snapshot = new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", dependency));
        assertEquals(List.of(new NpcPlacement.Placed("lurker", "Lurker", null, "grove", LifeStatus.ACTIVE),
                new NpcPlacement.Placed("test:dep#warden", "Other warden", null, "test:dep#grove", LifeStatus.ACTIVE),
                new NpcPlacement.Placed("warden", "Warden", null, "trailhead", LifeStatus.ACTIVE)),
                NpcPlacement.resolve(snapshot, SupportedLocale.EN));
        assertEquals(List.of("Lurker", "Guardiana", "Guardiana"), NpcPlacement.resolve(snapshot, SupportedLocale.IT).stream()
                .map(NpcPlacement.Placed::name).toList());
    }

    /**
     * Somebody with a routine starts where it puts them when the campaign begins, which a calendar decides (P22.10); a captive stays where
     * it is held. Two packs that both name the days start no campaign.
     */
    @Test
    void placesPeopleWhereTheyAreAtTheHourTheCampaignBegins() throws Exception {
        var routine = List.of(Map.of("from", "00:00", "location", "trailhead"), Map.of("from", "17:00", "location", "grove"));
        var warden = with(npc("warden", "Warden", "trailhead", null), "schedule", routine);
        var held = with(with(npc("held", "Held", "trailhead", null), "schedule", routine), "life", Map.of("starts", "captive"));
        assertEquals(List.of("held trailhead", "warden trailhead"), starts(CampaignPackSnapshot.local(pack("test:root",
                List.of(warden, held)))));
        assertEquals(List.of("held trailhead", "warden grove"), starts(CampaignPackSnapshot.local(pack("test:root", List.of(warden, held),
                "18:00"))));
        assertEquals(64_800, NpcPlacement.calendar(CampaignPackSnapshot.local(pack("test:root", List.of(), "18:00"))).start());
        var root = pack("test:root", List.of(), "18:00");
        var both = new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", pack("test:dep", List.of(), "06:00")));
        assertEquals(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED, assertThrows(CampaignCreationFailure.class,
                () -> NpcPlacement.resolve(both, SupportedLocale.EN)).kind());
        var one = new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", pack("test:dep", List.of())));
        assertEquals(64_800, NpcPlacement.calendar(one).start());
    }

    /** Where everybody starts. */
    private static List<String> starts(CampaignPackSnapshot snapshot) {
        return NpcPlacement.resolve(snapshot, SupportedLocale.EN).stream().map(placed -> placed.definitionId() + " " + placed.locationId())
                .toList();
    }

    /** The definition with one more field of its data. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> with(Map<String, Object> npc, String field, Object value) {
        var data = new LinkedHashMap<>((Map<String, Object>) npc.get("data"));
        data.put(field, value);
        return Map.of("id", npc.get("id"), "kind", "npc", "data", data);
    }

    /** The label the player uses until it learns the name follows the campaign's language like the name does. */
    @Test
    void placesTheLabelOfANameToBeLearned() throws Exception {
        var data = new LinkedHashMap<String, Object>(Map.of("name", "Warden", "knownAs", " Woman\tat the gate ", "role", "Keeper",
                "location", "trailhead"));
        var snapshot = CampaignPackSnapshot.local(pack("test:root", List.of(Map.of("id", "warden", "kind", "npc", "data", data))));
        assertEquals(List.of(new NpcPlacement.Placed("warden", "Warden", "Woman at the gate", "trailhead", LifeStatus.ACTIVE)),
                NpcPlacement.resolve(snapshot, SupportedLocale.EN));
        assertEquals(List.of(new NpcPlacement.Placed("warden", "Guardiana", "Donna al cancello", "trailhead", LifeStatus.ACTIVE)),
                NpcPlacement.resolve(snapshot, SupportedLocale.IT));
    }

    /** A captive starts where it is held, or at its own place when the pack names no other; somebody away or dead is nowhere. */
    @Test
    void placesNobodyWhoIsAwayOrDead() throws Exception {
        var npcs = new ArrayList<Map<String, Object>>();
        Map.of("a-held", Map.of("starts", "captive", "at", "grove"), "b-jailed", Map.of("starts", "captive"),
                "c-gone", Map.of("starts", "away"), "d-dead", Map.of("starts", "dead"),
                "e-usual", Map.of("changes", List.of(Map.of("id", "dies", "to", "dead", "when", Map.of("visited", "grove"),
                        "fact", "died")))).forEach((id, life) -> {
                            var data = new LinkedHashMap<String, Object>(Map.of("name", id, "role", "Keeper", "location", "trailhead",
                                    "facts", List.of(Map.of("id", "died", "text", "The end.", "visibility", "secret"))));
                            data.put("life", life);
                            npcs.add(Map.of("id", id, "kind", "npc", "data", data));
                        });
        assertEquals(List.of("a-held grove CAPTIVE", "b-jailed trailhead CAPTIVE", "c-gone null AWAY", "d-dead null DEAD",
                "e-usual trailhead ACTIVE"), NpcPlacement.resolve(CampaignPackSnapshot.local(pack("test:root", npcs)),
                SupportedLocale.EN).stream().map(placed -> placed.definitionId() + " " + placed.locationId() + " " + placed.life())
                .toList());
    }

    /**
     * A merchant starts with its stock and then its money, each split into the stacks its item allows, and nobody else owns
     * anything (P17.1-D.2).
     */
    @Test
    void aMerchantStartsWithItsGoodsAndItsMoney() throws Exception {
        var placed = NpcPlacement.resolve(CampaignPackSnapshot.local(shop(ArmoryPack.shopFiles(), "\"purse\":60",
                "\"purse\":1500")), SupportedLocale.EN);
        assertEquals(List.of("peddler", "warden"), placed.stream().map(NpcPlacement.Placed::definitionId).toList());
        assertEquals(List.of("potion 3/5", "shield 1/1", "arrows 20/20", "arrows 20/20", "coin 999/999", "coin 501/999"),
                placed.getFirst().goods().stream()
                        .map(stack -> stack.definitionId() + " " + stack.quantity() + "/" + stack.maximumStack()).toList());
        assertEquals(List.of(), placed.getLast().goods());
        var broke = NpcPlacement.resolve(CampaignPackSnapshot.local(shop(ArmoryPack.shopFiles(), "\"purse\":60",
                "\"purse\":0")), SupportedLocale.EN);
        assertTrue(broke.getFirst().goods().stream().noneMatch(stack -> stack.definitionId().equals("coin")));
    }

    /**
     * Items of a dependency keep the dependency's canonical ID, and what its compiler could not see is checked here: an item
     * without a value, money that stacks too little and a line of too many stacks refuse the whole campaign.
     */
    @Test
    void aMerchantTradesOnlyWhatTheWholeClosureCanPrice() throws Exception {
        var good = NpcPlacement.resolve(joined("\"currency\":\"sample:armory#coin\",\"purse\":60,\"stock\":["
                + "{\"item\":\"sample:armory#arrows\",\"quantity\":40},{\"item\":\"arrows\",\"quantity\":1}]"), SupportedLocale.EN);
        assertEquals(List.of("sample:armory#arrows 20", "sample:armory#arrows 20", "arrows 1", "sample:armory#coin 60"),
                good.stream().flatMap(placed -> placed.goods().stream())
                        .map(stack -> stack.definitionId() + " " + stack.quantity()).toList());
        for (String refused : List.of(
                "\"currency\":\"coin\",\"stock\":[{\"item\":\"sample:armory#relic\",\"quantity\":1}]",
                "\"currency\":\"sample:armory#lamp-oil\",\"stock\":[{\"item\":\"potion\",\"quantity\":1}]",
                "\"currency\":\"coin\",\"stock\":[{\"item\":\"sample:armory#shield\",\"quantity\":9}]")) {
            var snapshot = joined(refused);
            assertEquals(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED, assertThrows(CampaignCreationFailure.class,
                    () -> NpcPlacement.resolve(snapshot, SupportedLocale.EN), refused).kind());
        }
    }

    /** More NPCs than one campaign holds are refused as a whole, so no campaign starts with some of them missing. */
    @Test
    void refusesAClosureWithTooManyNpcs() throws Exception {
        var root = pack("test:root", IntStream.range(0, NpcPlacement.MAX_NPCS)
                .mapToObj(index -> npc("npc" + index, "Npc " + index, "grove", null)).toList());
        assertEquals(NpcPlacement.MAX_NPCS, NpcPlacement.resolve(CampaignPackSnapshot.local(root), SupportedLocale.EN).size());
        var dependency = pack("test:dep", List.of(npc("warden", "Warden", "grove", null)));
        var snapshot = new CampaignPackSnapshot(root, Map.of("test:root", root, "test:dep", dependency));
        assertEquals(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED, assertThrows(CampaignCreationFailure.class,
                () -> NpcPlacement.resolve(snapshot, SupportedLocale.EN)).kind());
    }

    /** An actor stores 256 characters of an ID, one less than the longest pack ID, the separator and the longest NPC ID. */
    @Test
    void refusesAnIdAnActorCannotStore() throws Exception {
        String longest = "n".repeat(128);
        for (int packId : List.of(127, 128)) {
            var dependency = pack("test:" + "d".repeat(packId - 5), List.of(npc(longest, "Warden", "grove", null)));
            var root = pack("test:root", List.of());
            var snapshot = new CampaignPackSnapshot(root, Map.of("test:root", root, "test:" + "d".repeat(packId - 5), dependency));
            if (packId == 127) {
                assertEquals(256, NpcPlacement.resolve(snapshot, SupportedLocale.EN).getFirst().definitionId().length());
            } else {
                assertThrows(CampaignCreationFailure.class, () -> NpcPlacement.resolve(snapshot, SupportedLocale.EN));
            }
        }
    }

    /** A name fits the stored limit, loses only its end, and is never cut inside a character. */
    @Test
    void cutsANameThatIsTooLong() {
        String longest = "n".repeat(NpcPlacement.MAX_NAME);
        assertEquals("Mara", NpcPlacement.name("  Mara ", "npc"));
        assertEquals(longest, NpcPlacement.name(longest, "npc"));
        assertEquals("n".repeat(NpcPlacement.MAX_NAME - 1) + "…", NpcPlacement.name(longest + "n", "npc"));
        String emoji = "n".repeat(NpcPlacement.MAX_NAME - 2) + "\uD83D\uDE00" + "nn";
        assertEquals("n".repeat(NpcPlacement.MAX_NAME - 2) + "…", NpcPlacement.name(emoji, "npc"));
    }

    /** A stored name is one line of printable text, because storage and the narrator's contracts refuse control characters. */
    @Test
    void storesANameWithoutControlCharacters() {
        assertEquals("Old Mara", NpcPlacement.name("Old\tMara", "npc"));
        assertEquals("Old Mara", NpcPlacement.name("\u0000Old \r\n\u0085 Mara\u0007", "npc"));
        assertEquals("npc", NpcPlacement.name("\u0000\u0001", "npc"));
    }

    /** The merchant fixture with one textual change of its NPC file, compiled as a pack of its own. */
    private static CompiledPack shop(Map<String, byte[]> files, String from, String to) {
        String npcs = new String(files.get("npcs.json"), StandardCharsets.UTF_8);
        assertTrue(npcs.contains(from), "the merchant fixture changed: " + from);
        files.put("npcs.json", npcs.replace(from, to).getBytes(StandardCharsets.UTF_8));
        return new PackCompiler().compile(new PackParser().parse(files));
    }

    /** The merchant fixture with this merchant block, beside the armory fixture as a dependency it takes items from. */
    private static CampaignPackSnapshot joined(String block) throws Exception {
        var files = ArmoryPack.shopFiles();
        String npcs = new String(files.get("npcs.json"), StandardCharsets.UTF_8);
        int start = npcs.indexOf("\"merchant\":{") + "\"merchant\":{".length();
        files.put("npcs.json", (npcs.substring(0, start) + block + npcs.substring(npcs.indexOf('}', npcs.indexOf(']', start))))
                .getBytes(StandardCharsets.UTF_8));
        @SuppressWarnings("unchecked")
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        String hash = "a".repeat(64);
        manifest.put("dependencies", List.of(Map.of("id", "sample:armory", "version", "1.0.0", "hash", hash)));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        var armory = new PackCompiler().compile(new PackParser().parse(ArmoryPack.files()));
        var kinds = new HashMap<String, String>();
        armory.definitions().forEach(definition -> kinds.put(definition.id(), definition.kind()));
        var root = new PackCompiler((pack, version, declared) -> pack.equals("sample:armory") ? Optional.of(kinds)
                : Optional.empty()).compile(new PackParser().parse(files));
        return new CampaignPackSnapshot(root, Map.of("sample:armory-shop", root, "sample:armory", armory));
    }

    /** One authored NPC, optionally concealed. */
    private static Map<String, Object> npc(String id, String name, String location, String knowledge) {
        var data = new LinkedHashMap<String, Object>(Map.of("name", name, "role", "Fixture role", "location", location));
        if (knowledge != null) {
            data.put("knowledge", knowledge);
        }
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    /** The bundled fantasy fixture under another ID with these NPCs; its Italian overlay names every {@code warden}. */
    private static CompiledPack pack(String id, List<Map<String, Object>> npcs) throws Exception {
        return pack(id, npcs, null);
    }

    /** The same with a calendar that begins the campaign at an hour, unless it is null. */
    @SuppressWarnings("unchecked")
    private static CompiledPack pack(String id, List<Map<String, Object>> npcs, String begins) throws Exception {
        var files = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(NpcPlacementTest.class.getResource("/packs/fantasy-exploration").toURI())).files());
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("id", id);
        if (begins != null) {
            var rules = (Map<String, Object>) JSON.readValue(files.get("rules.json"), Map.class);
            var definitions = new ArrayList<>((List<Object>) rules.get("definitions"));
            definitions.add(Map.of("id", "rules.calendar", "kind", "rule", "data", Map.of("ruleType", "calendar", "start",
                    Map.of("time", begins))));
            files.put("rules.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", definitions)));
        }
        if (!npcs.isEmpty()) {
            var listed = new ArrayList<>((List<Object>) manifest.get("files"));
            listed.add(Map.of("path", "npcs.json", "category", "npcs"));
            manifest.put("files", listed);
            files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", npcs)));
        }
        if (npcs.stream().anyMatch(npc -> npc.get("id").equals("warden"))) {
            var italian = (Map<String, Object>) JSON.readValue(files.get("locales/it.json"), Map.class);
            var entries = new ArrayList<>((List<Object>) italian.get("entries"));
            entries.add(Map.of("id", "warden", "field", "/name", "text", "Guardiana"));
            if (npcs.stream().anyMatch(npc -> ((Map<String, Object>) npc.get("data")).containsKey("knownAs"))) {
                entries.add(Map.of("id", "warden", "field", "/knownAs", "text", "Donna al cancello"));
            }
            italian.put("entries", entries);
            files.put("locales/it.json", JSON.writeValueAsBytes(italian));
        }
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
