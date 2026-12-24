package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.rpgengine.characters.ArmoryPack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code merchant} block of an NPC (P17.1-D.1). Each case breaks one fact of a valid pack, so a diagnostic cannot be
 * explained by a second defect, and names the member the author has to change.
 */
class MerchantPackTest {
    private static final String BLOCK = "\"currency\":\"coin\",\"purse\":60,\"sellPercent\":120,\"buyPercent\":50,"
            + "\"stock\":[{\"item\":\"potion\",\"quantity\":3},{\"item\":\"shield\",\"quantity\":1},{\"item\":\"arrows\",\"quantity\":40}]";
    private static final String SHOP = "/definitions/1/data/merchant";

    /** The fixture pack with this merchant block on its second NPC. */
    private static Map<String, byte[]> files(String block) throws Exception {
        var files = ArmoryPack.shopFiles();
        String npcs = new String(files.get("npcs.json"), StandardCharsets.UTF_8);
        assertTrue(npcs.contains(BLOCK), "the fixture's merchant block changed");
        files.put("npcs.json", npcs.replace(BLOCK, block).getBytes(StandardCharsets.UTF_8));
        return files;
    }

    private static CompiledPack compile(Map<String, byte[]> files) {
        return new PackCompiler().compile(new PackParser().parse(files));
    }

    private static List<String> warnings(CompiledPack pack) {
        return pack.warnings().stream().map(PackWarning::code).toList();
    }

    /** Require this code at this member after one textual change of the valid block. */
    private static void rejects(String code, String member, String from, String to) throws Exception {
        assertTrue(BLOCK.contains(from), "mutation target missing: " + from);
        var files = files(BLOCK.replace(from, to));
        var error = assertThrows(PackException.class, () -> compile(files), to);
        assertEquals(code, error.code(), error.getMessage());
        assertEquals(SHOP + member, error.location().pointer(), error.getMessage());
    }

    @Test
    void aCompleteBlockAndItsDefaultsCompile() throws Exception {
        var compiled = compile(ArmoryPack.shopFiles());
        assertTrue(compiled.byId().get("peddler").data().get("merchant") instanceof Map<?, ?>);
        assertTrue(warnings(compiled).stream().noneMatch("MERCHANT_WITHOUT_PURSE"::equals));
        var sparse = compile(files("\"currency\":\"coin\",\"stock\":[{\"item\":\"potion\",\"quantity\":1}]"));
        assertEquals(1, warnings(sparse).stream().filter("MERCHANT_WITHOUT_PURSE"::equals).count(),
                "it buys at the default half price and has no money yet");
        assertTrue(warnings(compile(files("\"currency\":\"coin\",\"buyPercent\":0,\"stock\":[{\"item\":\"potion\",\"quantity\":1}]")))
                .stream().noneMatch("MERCHANT_WITHOUT_PURSE"::equals), "it buys nothing, so it needs no money");
    }

    @Test
    void theCurrencyIsAPricedItemThatStacks() throws Exception {
        rejects("SCHEMA", "/currency", "\"currency\":\"coin\",", "");
        rejects("REFERENCE_UNKNOWN", "/currency", "\"currency\":\"coin\"", "\"currency\":\"ghost\"");
        rejects("REFERENCE_KIND", "/currency", "\"currency\":\"coin\"", "\"currency\":\"steady\"");
        rejects("CONSTRAINT_CONFLICT", "/currency", "\"currency\":\"coin\"", "\"currency\":\"relic\"");
        rejects("CONSTRAINT_CONFLICT", "/currency", "\"currency\":\"coin\"", "\"currency\":\"lamp-oil\"");
    }

    @Test
    void thePurseAndThePercentagesAreBounded() throws Exception {
        rejects("SCHEMA", "/purse", "\"purse\":60", "\"purse\":-1");
        rejects("SCHEMA", "/purse", "\"purse\":60", "\"purse\":1000001");
        rejects("RANGE", "/purse", "\"purse\":60", "\"purse\":31969");
        compile(files(BLOCK.replace("\"purse\":60", "\"purse\":31968")));
        rejects("SCHEMA", "/sellPercent", "\"sellPercent\":120", "\"sellPercent\":0");
        rejects("SCHEMA", "/sellPercent", "\"sellPercent\":120", "\"sellPercent\":1001");
        rejects("SCHEMA", "/buyPercent", "\"buyPercent\":50", "\"buyPercent\":-1");
        rejects("CONSTRAINT_CONFLICT", "/buyPercent", "\"buyPercent\":50", "\"buyPercent\":121");
        rejects("SCHEMA", "/price", "\"purse\":60", "\"purse\":60,\"price\":1");
    }

    @Test
    void aStockLineIsAPricedItemListedOnce() throws Exception {
        rejects("SCHEMA", "/stock", BLOCK.substring(BLOCK.indexOf("\"stock\"")), "\"stock\":[]");
        rejects("REFERENCE_UNKNOWN", "/stock/0/item", "\"item\":\"potion\"", "\"item\":\"ghost\"");
        rejects("CONSTRAINT_CONFLICT", "/stock/0/item", "\"item\":\"potion\"", "\"item\":\"relic\"");
        rejects("CONSTRAINT_CONFLICT", "/stock/0/item", "\"item\":\"potion\"", "\"item\":\"coin\"");
        rejects("DUPLICATE", "/stock/1/item", "\"item\":\"shield\"", "\"item\":\"potion\"");
        rejects("SCHEMA", "/stock/0/quantity", "\"quantity\":3", "\"quantity\":0");
        rejects("SCHEMA", "/stock/0/quantity", "\"quantity\":3", "\"quantity\":10000");
        rejects("RANGE", "/stock/0/quantity", "\"quantity\":3", "\"quantity\":41");
        compile(files(BLOCK.replace("\"quantity\":3", "\"quantity\":40")));
        rejects("RANGE", "/stock/1/quantity", "\"quantity\":1}", "\"quantity\":9}");
        rejects("SCHEMA", "/stock/0/price", "\"quantity\":3", "\"quantity\":3,\"price\":2");
    }

    @Test
    void aPackHasABoundedNumberOfMerchants() throws Exception {
        var files = ArmoryPack.shopFiles();
        String npcs = new String(files.get("npcs.json"), StandardCharsets.UTF_8);
        int start = npcs.indexOf("{\"id\":\"peddler\"");
        String peddler = npcs.substring(start, npcs.lastIndexOf("]}"));
        var many = new StringBuilder(npcs.substring(0, start));
        for (int index = 0; index < 17; index++) {
            many.append(index == 0 ? "" : ",").append(peddler.replace("\"id\":\"peddler\"", "\"id\":\"peddler-" + index + "\""));
        }
        files.put("npcs.json", many.append("]}").toString().getBytes(StandardCharsets.UTF_8));
        var error = assertThrows(PackException.class, () -> compile(files));
        assertEquals("LIMIT", error.code());
        assertEquals("/definitions/17/data/merchant", error.location().pointer());
    }

    /** An item of a dependency shows only its kind here; the campaign checks its value and stack when it is created. */
    @Test
    void theItemsOfADependencyAreAccepted() throws Exception {
        String hash = "a".repeat(64);
        var files = files("\"currency\":\"core:mint#token\",\"purse\":60,\"stock\":[{\"item\":\"core:mint#gem\",\"quantity\":9999}]");
        String manifest = new String(files.get("adventure.json"), StandardCharsets.UTF_8);
        String id = "\"id\":\"sample:armory-shop\"";
        assertTrue(manifest.contains(id) && !manifest.contains("\"dependencies\""), "the fixture's manifest changed");
        files.put("adventure.json", manifest.replace(id, id + ",\"dependencies\":[{\"id\":\"core:mint\","
                + "\"version\":\"1.0.0\",\"hash\":\"" + hash + "\"}]").getBytes(StandardCharsets.UTF_8));
        DependencyCatalog catalog = (pack, version, declared) -> pack.equals("core:mint") && declared.equals(hash)
                ? Optional.of(Map.of("token", "item", "gem", "item")) : Optional.empty();
        assertTrue(new PackCompiler(catalog).compile(new PackParser().parse(files)).byId().containsKey("peddler"));
    }
}
