package org.rpgengine.content;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.SocialFacts;
import static org.junit.jupiter.api.Assertions.*;

/** Semantic validation tests: parse a small valid pack, then break one fact at a time. */
class PackCompilerTest {
    /** Construct an independent corpus; no application context or storage is needed. */
    PackCompilerTest() {
    }

    /** Files of the valid reference pack, as JSON text so single facts can be replaced by string edits. */
    static Map<String, String> sources() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("adventure.json", """
                {"schemaVersion":1,"id":"example:harbor","version":"1.0.0","title":"Harbor","summary":"A quiet harbor.",
                "authors":["Example Authors"],"license":"MIT","engineCompatibility":">=0.1.0 <1.0.0",
                "ruleset":{"id":"skirmish","version":">=1.0.0 <2.0.0","policyProfile":"standard"},
                "contentLocale":"en","narrativeMode":"emergent",
                "entrypoint":{"situation":"arrival","location":"harbor","creationProfile":"visitor"},
                "files":[{"path":"rules.json","category":"rules"},{"path":"world.json","category":"locations"},
                {"path":"conditions.json","category":"conditions"},{"path":"skills.json","category":"skills"},
                {"path":"abilities.json","category":"abilities"},{"path":"items.json","category":"items"},
                {"path":"creation.json","category":"creation"},{"path":"factions.json","category":"factions"},
                {"path":"npcs.json","category":"npcs"},{"path":"generation.json","category":"generationPolicy"}],
                "modules":[],"generationPolicy":"generation.json"__DEPENDENCIES__}""");
        files.put("rules.json", envelope("""
                {"id":"rules.attributes","kind":"rule","data":{"ruleType":"attributes","attributes":[{"id":"might","name":"Might","min":0,"max":5}]}},
                {"id":"rules.resources","kind":"rule","data":{"ruleType":"resources","resources":[{"id":"stamina","name":"Stamina","max":10}]}},
                {"id":"rules.rarity","kind":"rule","data":{"ruleType":"rarityTiers","tiers":[{"id":"common","name":"Common","token":"rarity-common"}]}}"""));
        files.put("world.json", envelope("""
                {"id":"harbor","kind":"location","data":{"name":"Harbor","description":"Docks.","links":[{"to":"market","accessible":true}]}},
                {"id":"market","kind":"location","data":{"name":"Market","description":"Stalls.","links":[{"to":"harbor","accessible":true}]}}"""));
        files.put("conditions.json", envelope("""
                {"id":"dazed","kind":"condition","data":{"name":"Dazed","description":"Unsteady."}}"""));
        files.put("skills.json", envelope("""
                {"id":"sailing","kind":"skill","data":{"name":"Sailing","description":"Boats.","attribute":"might","maxRank":3}}"""));
        files.put("abilities.json", envelope("""
                {"id":"shove","kind":"ability","data":{"name":"Shove","description":"Push.",
                "prerequisites":{"skills":[{"skill":"sailing","rank":1}]},"costs":[{"resource":"stamina","amount":2}],
                "target":{"policy":"single"},"effects":[{"type":"damage","amount":3},{"type":"applyCondition","condition":"dazed"}]}}"""));
        files.put("items.json", envelope("""
                {"id":"rope","kind":"item","data":{"name":"Rope","description":"Hemp.","itemType":"tool","maxStack":3,
                "rarity":"common","properties":{"length":10},"appearance":{"id":"rope.hemp","summary":"Coiled hemp rope"}}}"""));
        files.put("creation.json", envelope("""
                {"id":"visitor","kind":"creation","data":{"name":"Visitor","attributeBudget":3,"skillBudget":2,"attributes":["might"],
                "skills":["sailing"],"archetypes":[{"id":"sailor","name":"Sailor","attributes":{"might":2},"skills":{"sailing":2}}],
                "startingItems":[{"item":"rope","quantity":1}],"startingAbilities":["shove"]}}"""));
        files.put("factions.json", envelope("""
                {"id":"guild","kind":"faction","data":{"name":"Guild","description":"Dockers."}}"""));
        files.put("npcs.json", envelope("""
                {"id":"keeper","kind":"npc","data":{"name":"Keeper","role":"Harbormaster","location":"harbor","faction":"guild",
                "profile":{"attributes":{"might":1},"skills":{"sailing":1},"abilities":["shove"]}}}"""));
        files.put("generation.json", "{}");
        return files;
    }

    /** Wrap comma-separated definitions in the contract-1 envelope. */
    static String envelope(String definitions) {
        return "{\"schemaVersion\":1,\"definitions\":[" + definitions + "]}";
    }

    /** Parse the sources, applying one textual replacement to one file; the replacement must match. */
    private static ParsedPack parse(Map<String, String> files) {
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackParser().parse(bytes);
    }

    /** Edit one file and compile; fails the test when the edit target is absent so mutations stay honest. */
    private static CompiledPack compile(String file, String from, String to) {
        var files = sources();
        assertTrue(files.get(file).contains(from), "mutation target missing: " + from);
        files.put(file, files.get(file).replace(from, to));
        return new PackCompiler().compile(parse(files));
    }

    /** Assert the first blocking diagnostic code for one mutation. */
    private static void rejects(String code, String file, String from, String to) {
        var error = assertThrows(PackException.class, () -> compile(file, from, to));
        assertEquals(code, error.code(), error.getMessage());
    }

    /** The reference pack compiles and exposes definitions by ID in file order. */
    @Test
    void compilesValidPack() {
        var compiled = new PackCompiler().compile(parse(sources()));
        assertEquals(12, compiled.definitions().size());
        assertEquals("ability", compiled.byId().get("shove").kind());
        assertThrows(UnsupportedOperationException.class, () -> compiled.byId().clear());
    }

    /** IDs are unique across all files and categories must agree with kinds. */
    @Test
    void rejectsDuplicateIdsAndWrongCategory() {
        rejects("DUPLICATE_ID", "factions.json", "\"id\":\"guild\"", "\"id\":\"harbor\"");
        rejects("KIND_MISMATCH", "factions.json", "\"kind\":\"faction\"", "\"kind\":\"npc\"");
    }

    /** References must exist, have the expected kind, and external ones need a declared dependency. */
    @Test
    void rejectsBadReferences() {
        rejects("REFERENCE_UNKNOWN", "npcs.json", "\"location\":\"harbor\"", "\"location\":\"nowhere\"");
        rejects("REFERENCE_KIND", "npcs.json", "\"location\":\"harbor\"", "\"location\":\"guild\"");
        rejects("REFERENCE_UNKNOWN", "npcs.json", "\"location\":\"harbor\"", "\"location\":\"other:pack#dock\"");
        rejects("SCHEMA", "world.json", "\"links\":[{\"to\":\"market\",\"accessible\":true}]", "\"links\":[{\"to\":\"harbor\",\"accessible\":true}]");
    }

    /** Dependencies resolve only through the injected catalog, enabling pack#id references. */
    @Test
    void resolvesDependenciesThroughCatalog() {
        String hash = "a".repeat(64);
        var files = sources();
        files.put("adventure.json", files.get("adventure.json").replace("__DEPENDENCIES__",
                ",\"dependencies\":[{\"id\":\"core:town\",\"version\":\"1.0.0\",\"hash\":\"" + hash + "\"}]"));
        files.put("npcs.json", files.get("npcs.json").replace("\"location\":\"harbor\"", "\"location\":\"core:town#square\""));
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        files.forEach((path, text) -> bytes.put(path, text.getBytes(StandardCharsets.UTF_8)));
        var parsed = new PackParser().parse(bytes);
        var error = assertThrows(PackException.class, () -> new PackCompiler().compile(parsed));
        assertEquals("DEPENDENCY", error.code());
        DependencyCatalog catalog = (id, version, h) -> id.equals("core:town") && h.equals(hash)
                ? Optional.of(Map.of("square", "location", "elder", "npc")) : Optional.empty();
        assertNotNull(new PackCompiler(catalog).compile(parsed).byId().get("keeper"));
        files.put("npcs.json", files.get("npcs.json").replace("core:town#square", "core:town#elder"));
        files.forEach((path, text) -> bytes.put(path, text.getBytes(StandardCharsets.UTF_8)));
        var wrongKind = new PackParser().parse(bytes);
        assertEquals("REFERENCE_KIND", assertThrows(PackException.class, () -> new PackCompiler(catalog).compile(wrongKind)).code());
    }

    /** Rarity tiers come from rules and appearance identities cannot be shared between items. */
    @Test
    void validatesRarityAndAppearanceIdentity() {
        rejects("REFERENCE_UNKNOWN", "items.json", "\"rarity\":\"common\"", "\"rarity\":\"mythic\"");
        rejects("SCHEMA", "items.json", "\"rarity\":\"common\",", "");
        var files = sources();
        files.put("items.json", envelope("""
                {"id":"rope","kind":"item","data":{"name":"Rope","description":"Hemp.","itemType":"tool","rarity":"common","appearance":{"id":"a.one","summary":"One"}}},
                {"id":"cord","kind":"item","data":{"name":"Cord","description":"Thin.","itemType":"tool","rarity":"common","appearance":{"id":"a.one","summary":"Same"}}}"""));
        var error = assertThrows(PackException.class, () -> new PackCompiler().compile(parse(files)));
        assertEquals("DUPLICATE", error.code());
    }

    /** Creation budgets, vocabularies and starting stacks are enforced. */
    @Test
    void validatesCreationProfiles() {
        rejects("RANGE", "creation.json", "\"attributes\":{\"might\":2}", "\"attributes\":{\"might\":5}");
        rejects("RANGE", "creation.json", "\"skills\":{\"sailing\":2}", "\"skills\":{\"sailing\":3}");
        rejects("REFERENCE_UNKNOWN", "creation.json", "\"attributes\":[\"might\"]", "\"attributes\":[\"luck\"]");
        rejects("RANGE", "creation.json", "\"quantity\":1", "\"quantity\":4");
        rejects("REFERENCE_UNKNOWN", "adventure.json", "\"creationProfile\":\"visitor\"", "\"creationProfile\":\"ghost\"");
    }

    /** Ability costs, prerequisites and effects use known IDs and reject stray fields. */
    @Test
    void validatesSkillsAndAbilities() {
        rejects("REFERENCE_UNKNOWN", "abilities.json", "\"resource\":\"stamina\"", "\"resource\":\"mana\"");
        rejects("SCHEMA", "abilities.json", "\"rank\":1", "\"rank\":4");
        rejects("SCHEMA", "abilities.json", "{\"type\":\"damage\",\"amount\":3}", "{\"type\":\"damage\",\"amount\":3,\"bonus\":1}");
        rejects("SCHEMA", "abilities.json", "{\"type\":\"damage\",\"amount\":3}", "{\"type\":\"teleport\"}");
        rejects("REFERENCE_UNKNOWN", "skills.json", "\"attribute\":\"might\"", "\"attribute\":\"luck\"");
    }

    /** Unknown mechanical fields and unsupported kinds fail closed. */
    @Test
    void failsClosed() {
        rejects("SCHEMA", "world.json", "\"name\":\"Harbor\"", "\"name\":\"Harbor\",\"damageBonus\":5");
        // Narrative anchors have no semantic schema yet, so a well-formed anchor definition is refused, not ignored.
        // (Encounters had none either until P11.1; CombatPackTest covers their schema.)
        var files = sources();
        files.put("adventure.json", files.get("adventure.json").replace("\"conditions.json\",\"category\":\"conditions\"",
                "\"conditions.json\",\"category\":\"anchors\""));
        files.put("conditions.json", files.get("conditions.json").replace("\"kind\":\"condition\"", "\"kind\":\"anchor\""));
        assertEquals("UNSUPPORTED_KIND", failure(files));
    }

    /** The default damage effect of the reference ability, the target of effect mutations. */
    private static final String DAMAGE = "{\"type\":\"damage\",\"amount\":3}";

    /** Add one file and its manifest entry to the reference sources, for categories the base pack lacks. */
    private static Map<String, String> withFile(String path, String category, String text) {
        var files = sources();
        files.put("adventure.json", files.get("adventure.json").replace("{\"path\":\"generation.json\"",
                "{\"path\":\"" + path + "\",\"category\":\"" + category + "\"},{\"path\":\"generation.json\""));
        files.put(path, text);
        return files;
    }

    /** Compile a full source map with the default catalog and return the blocking diagnostic code. */
    private static String failure(Map<String, String> files) {
        return assertThrows(PackException.class, () -> new PackCompiler().compile(parse(files))).code();
    }

    /** Replace the damage amount with an expression and assert the analyzer's diagnostic code. */
    private static void rejectsAmount(String code, String expression) {
        rejects(code, "abilities.json", "\"amount\":3", "\"amount\":" + expression);
    }

    /** Effect amounts are typed, scoped, cost-bounded expressions with proven integer bounds. */
    @Test
    void boundsEffectExpressions() {
        assertNotNull(compile("abilities.json", "\"amount\":3", "\"amount\":{\"add\":[{\"attribute\":\"might\"},"
                + "{\"dice\":{\"count\":2,\"sides\":6}},{\"skill\":\"sailing\"}]}"));
        // A divisor proven positive is accepted; one whose range includes zero is not.
        assertNotNull(compile("abilities.json", "\"amount\":3", "\"amount\":{\"div\":[10,{\"add\":[{\"attribute\":\"might\"},1]}]}"));
        rejectsAmount("DIVISION_BY_ZERO", "{\"div\":[10,{\"attribute\":\"might\"}]}");
        rejectsAmount("OVERFLOW", "{\"mul\":[1000000,1000000]}");
        // Damage cannot be negative: stamina 0..10 subtracted from 0 can reach -10.
        rejectsAmount("RANGE", "{\"sub\":[0,{\"resource\":\"stamina\"}]}");
        rejectsAmount("RANGE", "{\"clamp\":[1,5,2]}");
        rejectsAmount("SCHEMA", "{\"ge\":[1,0]}");
        rejectsAmount("SCHEMA", "{\"visited\":\"harbor\"}");
        rejectsAmount("SCHEMA", "{\"pow\":[2,3]}");
        rejectsAmount("SCHEMA", "1.5");
        rejectsAmount("REFERENCE_UNKNOWN", "{\"attribute\":\"luck\"}");
        String die = "{\"dice\":{\"count\":20,\"sides\":6}}";
        rejectsAmount("COST", "{\"add\":[" + die + "," + die + "," + die + "]}");
        String deep = "1";
        for (int level = 0; level < Expressions.MAX_DEPTH + 1; level++) {
            deep = "{\"add\":[" + deep + ",1]}";
        }
        rejectsAmount("LIMIT", deep);
        // 3 x (1 + 8 x 9) + 1 = 220 nodes at depth 4: too many nodes without being too deep.
        String leaf = "{\"add\":[" + String.join(",", Collections.nCopies(8, "1")) + "]}";
        String mid = "{\"add\":[" + String.join(",", Collections.nCopies(8, leaf)) + "]}";
        rejectsAmount("LIMIT", "{\"add\":[" + mid + "," + mid + "," + mid + "]}");
    }

    /** Conditional effects branch on actor predicates, share timing and respect depth and node budgets. */
    @Test
    void boundsConditionalEffects() {
        String guarded = "{\"type\":\"conditional\",\"when\":{\"ge\":[{\"attribute\":\"might\"},2]},"
                + "\"then\":[{\"type\":\"damage\",\"amount\":2}],\"else\":[{\"type\":\"heal\",\"amount\":1,\"target\":\"self\"}]}";
        assertNotNull(compile("abilities.json", DAMAGE, guarded));
        rejects("SCHEMA", "abilities.json", DAMAGE, "{\"type\":\"conditional\",\"timing\":\"pre\",\"when\":true,"
                + "\"then\":[{\"type\":\"damage\",\"amount\":1,\"timing\":\"post\"}]}");
        rejects("SCHEMA", "abilities.json", DAMAGE, "{\"type\":\"conditional\",\"when\":3,\"then\":[" + DAMAGE + "]}");
        rejects("SCHEMA", "abilities.json", DAMAGE, "{\"type\":\"conditional\",\"when\":true,\"then\":[]}");
        assertNotNull(compile("abilities.json", DAMAGE, nestedConditionals(4)));
        rejects("LIMIT", "abilities.json", DAMAGE, nestedConditionals(5));
        rejects("LIMIT", "abilities.json", DAMAGE, "{\"type\":\"conditional\",\"when\":true,\"then\":["
                + String.join(",", Collections.nCopies(20, DAMAGE)) + "]}");
    }

    /** Wrap the damage effect in the given number of nested conditionals. */
    private static String nestedConditionals(int levels) {
        String effect = DAMAGE;
        for (int level = 0; level < levels; level++) {
            effect = "{\"type\":\"conditional\",\"when\":true,\"then\":[" + effect + "]}";
        }
        return effect;
    }

    /** Version ranges use the closed comparator grammar, including SemVer pre-release precedence. */
    @Test
    void parsesVersionRanges() {
        var range = Versions.range(">=1.0.0 <2.0.0");
        assertTrue(range.contains(Versions.version("1.9.9")));
        assertFalse(range.contains(Versions.version("2.0.0")));
        assertFalse(range.contains(Versions.version("1.0.0-rc.1")));
        assertTrue(Versions.version("1.0.0-alpha.10").compareTo(Versions.version("1.0.0-alpha.9")) > 0);
        assertTrue(Versions.range("1.2.3").contains(Versions.version("1.2.3+build.7")));
        assertThrows(IllegalArgumentException.class, () -> Versions.range("^1.0.0"));
        assertThrows(IllegalArgumentException.class, () -> Versions.range(">=1.0.0 || <0.5.0"));
        assertThrows(IllegalArgumentException.class, () -> Versions.range(""));
        assertThrows(IllegalArgumentException.class, () -> Versions.version("1.0"));
    }

    /** Engine, ruleset, policy profile and module requirements are checked against the engine contract. */
    @Test
    void checksVersionCompatibility() {
        rejects("VERSION_SYNTAX", "adventure.json", "\">=0.1.0 <1.0.0\"", "\"~0.1\"");
        rejects("INCOMPATIBLE_ENGINE", "adventure.json", "\">=0.1.0 <1.0.0\"", "\">=1.0.0 <2.0.0\"");
        rejects("INCOMPATIBLE_RULESET", "adventure.json", "\"id\":\"skirmish\"", "\"id\":\"duel\"");
        rejects("INCOMPATIBLE_RULESET", "adventure.json", "\">=1.0.0 <2.0.0\"", "\">=2.0.0\"");
        rejects("INCOMPATIBLE_RULESET", "adventure.json", "\"policyProfile\":\"standard\"", "\"policyProfile\":\"gritty\"");
        rejects("UNSUPPORTED_MODULE", "adventure.json", "\"modules\":[]", "\"modules\":[{\"id\":\"weather\"}]");
        var files = sources();
        files.put("adventure.json", files.get("adventure.json").replace("\"modules\":[]", "\"modules\":[{\"id\":\"weather\"}]"));
        var contract = new EngineContract("0.1.0", "skirmish", "1.0.0", Set.of("standard"), Set.of("weather"));
        assertNotNull(new PackCompiler(DependencyCatalog.none(), contract).compile(parse(files)));
    }

    /** One pack ID and version must always mean the same bytes, for the pack itself and its dependencies. */
    @Test
    void rejectsHashConflicts() {
        var parsed = parse(sources());
        assertEquals("HASH_CONFLICT", assertThrows(PackException.class,
                () -> new PackCompiler(installed("example:harbor", "0".repeat(64))).compile(parsed)).code());
        // Reinstalling identical bytes under the same version is not a conflict.
        assertNotNull(new PackCompiler(installed("example:harbor", parsed.contentHash())).compile(parsed));
        var files = sources();
        files.put("adventure.json", files.get("adventure.json").replace("__DEPENDENCIES__",
                ",\"dependencies\":[{\"id\":\"core:town\",\"version\":\"1.0.0\",\"hash\":\"" + "a".repeat(64) + "\"}]"));
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        files.forEach((path, text) -> bytes.put(path, text.getBytes(StandardCharsets.UTF_8)));
        var dependent = new PackParser().parse(bytes);
        var error = assertThrows(PackException.class, () -> new PackCompiler(installed("core:town", "b".repeat(64))).compile(dependent));
        assertEquals("HASH_CONFLICT", error.code());
        assertEquals("/dependencies/0/hash", error.location().pointer());
    }

    /** Catalog with no exports that reports one pack ID (any version) as installed with the given hash. */
    private static DependencyCatalog installed(String installedId, String hash) {
        return new DependencyCatalog() {
            @Override
            public Optional<Map<String, String>> exports(String packId, String version, String expected) {
                return Optional.empty();
            }

            @Override
            public Optional<String> installedHash(String packId, String version) {
                return packId.equals(installedId) ? Optional.of(hash) : Optional.empty();
            }
        };
    }

    /** Ability prerequisites and condition ticks may not form cycles; the diagnostic names the path. */
    @Test
    void rejectsDefinitionCycles() {
        var abilities = sources();
        abilities.put("abilities.json", envelope("""
                {"id":"shove","kind":"ability","data":{"name":"Shove","description":"Push.","prerequisites":{"abilities":["brace"]},
                "target":{"policy":"single"},"effects":[{"type":"damage","amount":3}]}},
                {"id":"brace","kind":"ability","data":{"name":"Brace","description":"Hold.","prerequisites":{"abilities":["shove"]},
                "target":{"policy":"self"},"effects":[{"type":"heal","amount":1,"target":"self"}]}}"""));
        var error = assertThrows(PackException.class, () -> new PackCompiler().compile(parse(abilities)));
        assertEquals("CYCLE", error.code());
        assertTrue(error.getMessage().contains("shove -> brace -> shove") || error.getMessage().contains("brace -> shove -> brace"),
                error.getMessage());
        var conditions = sources();
        conditions.put("conditions.json", envelope("""
                {"id":"dazed","kind":"condition","data":{"name":"Dazed","description":"Unsteady.",
                "tick":[{"type":"applyCondition","condition":"reeling","target":"self"}]}},
                {"id":"reeling","kind":"condition","data":{"name":"Reeling","description":"Spinning.",
                "tick":[{"type":"conditional","when":true,"then":[{"type":"applyCondition","condition":"dazed","target":"self"}]}]}}"""));
        assertEquals("CYCLE", failure(conditions));
        // A tick that only damages is fine, and modifiers name rule attributes once each.
        assertNotNull(compile("conditions.json", "\"description\":\"Unsteady.\"", "\"description\":\"Unsteady.\","
                + "\"stacking\":\"stack\",\"durationRounds\":3,\"modifiers\":[{\"attribute\":\"might\",\"amount\":-1}],"
                + "\"tick\":[{\"type\":\"damage\",\"amount\":1,\"target\":\"self\"}]"));
        rejects("REFERENCE_UNKNOWN", "conditions.json", "\"description\":\"Unsteady.\"",
                "\"description\":\"Unsteady.\",\"modifiers\":[{\"attribute\":\"luck\",\"amount\":1}]");
        rejects("DUPLICATE", "conditions.json", "\"description\":\"Unsteady.\"", "\"description\":\"Unsteady.\","
                + "\"modifiers\":[{\"attribute\":\"might\",\"amount\":1},{\"attribute\":\"might\",\"amount\":2}]");
    }

    /** One quest with a configurable availability predicate, its own objective and a success outcome. */
    private static String quest(String id, String availableWhen) {
        return """
                {"id":"%s","kind":"quest","data":{"name":"Ferry","summary":"Cross the bay.","issuer":"keeper",
                "availableWhen":%s,"objectives":[{"id":"rope","description":"Get rope.","when":{"possesses":{"item":"rope"}}}],
                "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"%s","id":"rope"}},
                "settlement":{"rewards":[{"item":"rope","quantity":2}],"consequences":["The ferry runs."]}}]}}"""
                .formatted(id, availableWhen, id);
    }

    /** Quests compile with world predicates; dependencies between quests may not be circular. */
    @Test
    void validatesQuests() {
        String ferry = quest("ferry", "{\"visited\":\"market\"}");
        var compiled = new PackCompiler().compile(parse(withFile("quests.json", "quests", envelope(ferry))));
        assertEquals("quest", compiled.byId().get("ferry").kind());
        String done = "{\"questStatus\":{\"quest\":\"%s\",\"status\":\"completed\"}}";
        // ferry waits on toll and toll waits on ferry: neither can ever become available.
        assertEquals("CYCLE", failure(withFile("quests.json", "quests", envelope(
                quest("ferry", done.formatted("toll")) + "," + quest("toll", done.formatted("ferry"))))));
        // Negated or alternative conditions are not unconditional requirements, so they add no edge.
        assertNotNull(new PackCompiler().compile(parse(withFile("quests.json", "quests", envelope(
                quest("ferry", done.formatted("toll")) + ","
                        + quest("toll", "{\"any\":[" + done.formatted("ferry") + ",{\"visited\":\"harbor\"}]}"))))));
        assertEquals("SCHEMA", failure(withFile("quests.json", "quests",
                envelope(ferry.replace("\"kind\":\"success\"", "\"kind\":\"failure\"")))));
        assertEquals("REFERENCE_UNKNOWN", failure(withFile("quests.json", "quests",
                envelope(ferry.replace("\"id\":\"rope\"}}", "\"id\":\"oar\"}}")))));
        assertEquals("SCHEMA", failure(withFile("quests.json", "quests", envelope(
                quest("ferry", "{\"ge\":[{\"dice\":{\"count\":1,\"sides\":6}},3]}")))));
        assertEquals("DUPLICATE", failure(withFile("quests.json", "quests", envelope(ferry.replace(
                "\"objectives\":[{\"id\":\"rope\",\"description\":\"Get rope.\",\"when\":{\"possesses\":{\"item\":\"rope\"}}}",
                "\"objectives\":[{\"id\":\"rope\",\"description\":\"A.\",\"when\":true},{\"id\":\"rope\",\"description\":\"B.\",\"when\":true}")))));
        assertEquals("REFERENCE_KIND", failure(withFile("quests.json", "quests",
                envelope(ferry.replace("\"issuer\":\"keeper\"", "\"issuer\":\"guild\"")))));
        // One ending settles in a single commit, so its rewards are bounded (P10.3): 32 units pass, 33 do not.
        assertNotNull(new PackCompiler().compile(parse(withFile("quests.json", "quests",
                envelope(ferry.replace("\"quantity\":2", "\"quantity\":32"))))));
        assertEquals("LIMIT", failure(withFile("quests.json", "quests",
                envelope(ferry.replace("\"quantity\":2", "\"quantity\":33")))));
        assertEquals("LIMIT", failure(withFile("quests.json", "quests", envelope(ferry.replace(
                "{\"item\":\"rope\",\"quantity\":2}", "{\"item\":\"rope\",\"quantity\":20},{\"item\":\"rope\",\"quantity\":13}")))));
    }

    /**
     * Outcomes may change faction reputation and predicates may read it (P15.2-A): the projection carries typed,
     * canonical changes, and every bound, duplicate, reference and type error is located.
     */
    @Test
    void validatesQuestReputation() {
        String ferry = quest("ferry", "{\"ge\":[{\"reputation\":\"guild\"},-5]}").replace("\"consequences\"",
                "\"reputation\":[{\"faction\":\"guild\",\"delta\":5},{\"faction\":\"fleet\",\"delta\":-25}],\"consequences\"");
        var files = withFile("quests.json", "quests", envelope(ferry));
        files.put("factions.json", envelope("""
                {"id":"guild","kind":"faction","data":{"name":"Guild","description":"Dockers."}},
                {"id":"fleet","kind":"faction","data":{"name":"Fleet","description":"Sailors."}}"""));
        var compiled = new PackCompiler().compile(parse(files));
        var rules = org.rpgengine.quests.QuestRules.from(CampaignPackSnapshot.local(compiled));
        var outcome = rules.quests().get("ferry").outcomes().getFirst();
        assertEquals(List.of(new org.rpgengine.quests.QuestRules.ReputationChange("guild", 5),
                new org.rpgengine.quests.QuestRules.ReputationChange("fleet", -25)), outcome.reputation());
        assertEquals(new org.rpgengine.quests.QuestPredicate.Operation("ge", List.of(
                new org.rpgengine.quests.QuestPredicate.Standing("guild"), new org.rpgengine.quests.QuestPredicate.Constant(-5))),
                rules.quests().get("ferry").availableWhen());
        // An outcome without the field changes nothing.
        assertEquals(List.of(), org.rpgengine.quests.QuestRules.from(CampaignPackSnapshot.local(new PackCompiler().compile(
                parse(withFile("quests.json", "quests", envelope(quest("ferry", "true"))))))).quests().get("ferry")
                .outcomes().getFirst().reputation());
        for (String bad : List.of("{\"faction\":\"guild\",\"delta\":0}", "{\"faction\":\"guild\",\"delta\":26}",
                "{\"faction\":\"guild\",\"delta\":-26}", "{\"faction\":\"guild\"}", "{\"faction\":\"guild\",\"delta\":1,\"x\":1}")) {
            assertEquals("SCHEMA", failure(withReputation(files, ferry, bad)), bad);
        }
        assertEquals("DUPLICATE", failure(withReputation(files, ferry,
                "{\"faction\":\"guild\",\"delta\":1},{\"faction\":\"guild\",\"delta\":2}")));
        assertEquals("REFERENCE_KIND", failure(withReputation(files, ferry, "{\"faction\":\"keeper\",\"delta\":1}")));
        assertEquals("REFERENCE_UNKNOWN", failure(withReputation(files, ferry, "{\"faction\":\"navy\",\"delta\":1}")));
        // The atom is a number in -100..100 that names a faction and is readable in world scope only.
        assertEquals("SCHEMA", failure(withFile("quests.json", "quests", envelope(quest("ferry", "{\"reputation\":\"guild\"}")))));
        assertEquals("REFERENCE_KIND", failure(withFile("quests.json", "quests", envelope(
                quest("ferry", "{\"ge\":[{\"reputation\":\"keeper\"},1]}")))));
        rejectsAmount("SCHEMA", "{\"reputation\":\"guild\"}");
    }

    /** Two valid guild clocks: an hourly strike clock and an unrest clock advanced by the ferry ending and the strike. */
    private static final String CLOCKS = """
            [{"id":"strike","segments":4,"every":{"minutes":60}},
            {"id":"unrest","segments":3,"every":{"minutes":120,"from":"advance"},
            "causes":[{"quest":"ferry","outcome":"done","segments":2},{"clock":{"faction":"guild","id":"strike"}}]}]""";

    /**
     * Factions may declare clocks and quests may read them (P15.2-B): the atom projects to a typed node over the
     * canonical faction, and every bound, origin, cause, duplicate and reference error is located.
     */
    @Test
    void validatesFactionClocks() {
        String reads = "{\"lt\":[{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}},4]}";
        var compiled = new PackCompiler().compile(parse(withClocks(CLOCKS, reads)));
        var rules = org.rpgengine.quests.QuestRules.from(CampaignPackSnapshot.local(compiled));
        assertEquals(new org.rpgengine.quests.QuestPredicate.Operation("lt", List.of(
                new org.rpgengine.quests.QuestPredicate.ClockValue("guild", "strike"),
                new org.rpgengine.quests.QuestPredicate.Constant(4))), rules.quests().get("ferry").availableWhen());

        var schema = List.of(
                CLOCKS.replace("\"segments\":4", "\"segments\":13"),
                CLOCKS.replace("\"minutes\":60", "\"minutes\":14"),
                CLOCKS.replace("\"minutes\":60", "\"minutes\":10081"),
                CLOCKS.replace("\"from\":\"advance\"", "\"from\":\"later\""),
                CLOCKS.replace("{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}}",
                        "{\"quest\":\"ferry\",\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}}"),
                CLOCKS.replace("{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}}", "{\"segments\":1}"),
                CLOCKS.replace("\"outcome\":\"done\",\"segments\":2", "\"outcome\":\"done\",\"segments\":4"),
                CLOCKS.replace("\"every\":{\"minutes\":60}", "\"every\":{\"minutes\":60},\"visibility\":\"public\""),
                CLOCKS.replace("[{\"id\":\"strike\"", "[{\"id\":\"a\",\"segments\":1,\"every\":{\"minutes\":60}},"
                        + "{\"id\":\"b\",\"segments\":1,\"every\":{\"minutes\":60}},"
                        + "{\"id\":\"c\",\"segments\":1,\"every\":{\"minutes\":60}},{\"id\":\"strike\""));
        for (String bad : schema) {
            assertEquals("SCHEMA", failure(withClocks(bad, reads)), bad);
        }
        assertEquals("CONSTRAINT_CONFLICT", failure(withClocks(CLOCKS.replace(",\"every\":{\"minutes\":60}", ""), reads)));
        assertEquals("CONSTRAINT_CONFLICT", failure(withClocks(CLOCKS.replace("\"every\":{\"minutes\":60}",
                "\"every\":{\"minutes\":60,\"from\":\"advance\"}"), reads)));
        assertEquals("CONSTRAINT_CONFLICT", failure(withClocks(CLOCKS.replace("\"id\":\"strike\"}}",
                "\"id\":\"unrest\"}}"), reads)));
        assertEquals("DUPLICATE", failure(withClocks(CLOCKS.replace("{\"id\":\"unrest\"", "{\"id\":\"strike\""), reads)));
        assertEquals("DUPLICATE", failure(withClocks(CLOCKS.replace("\"segments\":2}",
                "\"segments\":2},{\"quest\":\"ferry\"}"), reads)));
        assertEquals("DUPLICATE", failure(withClocks(CLOCKS.replace("\"id\":\"strike\"}}]",
                "\"id\":\"strike\"}},{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"},\"segments\":2}]"), reads)));
        assertEquals("REFERENCE_UNKNOWN", failure(withClocks(CLOCKS.replace("\"outcome\":\"done\"",
                "\"outcome\":\"lost\""), reads)));
        assertEquals("REFERENCE_UNKNOWN", failure(withClocks(CLOCKS.replace("\"quest\":\"ferry\"", "\"quest\":\"toll\""),
                reads)));
        assertEquals("REFERENCE_KIND", failure(withClocks(CLOCKS.replace("\"quest\":\"ferry\"", "\"quest\":\"keeper\""),
                reads)));
        assertEquals("REFERENCE_UNKNOWN", failure(withClocks(CLOCKS.replace("\"id\":\"strike\"}}",
                "\"id\":\"siege\"}}"), reads)));
        // The atom is a number in 0..target that names a clock of a local faction.
        assertEquals("SCHEMA", failure(withClocks(CLOCKS, "{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}}")));
        assertEquals("REFERENCE_UNKNOWN", failure(withClocks(CLOCKS, reads.replace("strike", "siege"))));
        assertEquals("REFERENCE_KIND", failure(withClocks(CLOCKS, reads.replace("guild", "keeper"))));
        rejectsAmount("SCHEMA", "{\"clock\":{\"faction\":\"guild\",\"id\":\"strike\"}}");
    }

    /** The reference pack with the guild's clocks set to {@code clocks} and a ferry quest available when {@code reads}. */
    private static Map<String, String> withClocks(String clocks, String reads) {
        var files = withFile("quests.json", "quests", envelope(quest("ferry", reads)));
        files.put("factions.json", envelope("{\"id\":\"guild\",\"kind\":\"faction\",\"data\":{\"name\":\"Guild\","
                + "\"description\":\"Dockers.\",\"clocks\":" + clocks + "}}"));
        return files;
    }

    /** The sources of {@code base} with the ferry quest's reputation list replaced by {@code changes}. */
    private static Map<String, String> withReputation(Map<String, String> base, String ferry, String changes) {
        var files = new LinkedHashMap<>(base);
        files.put("quests.json", envelope(ferry.replace(
                "{\"faction\":\"guild\",\"delta\":5},{\"faction\":\"fleet\",\"delta\":-25}", changes)));
        return files;
    }

    /** The reference pack plus a rest rule with the given policy objects (P10.4). */
    private static Map<String, String> withRest(String policies) {
        var files = sources();
        String rules = files.get("rules.json");
        int end = rules.lastIndexOf("]}");
        files.put("rules.json", rules.substring(0, end) + ",{\"id\":\"rules.rest\",\"kind\":\"rule\",\"data\":"
                + "{\"ruleType\":\"rest\",\"policies\":[" + policies + "]}}" + rules.substring(end));
        return files;
    }

    /** One valid rest policy with the given fields appended to its identity and name. */
    private static String policy(String id, String fields) {
        return "{\"id\":\"" + id + "\",\"name\":\"Rest\"," + fields + "}";
    }

    /**
     * NPC world rules (P15.1-A): a schedule is ordered, bounded and starts the NPC at its own location at 00:00
     * (by its 00:00 entry or by the last entry wrapping past midnight); only a witness reports, to another NPC,
     * once per recipient and within one day.
     */
    @Test
    void validatesNpcWorldRules() {
        String clerk = ",{\"id\":\"clerk\",\"kind\":\"npc\",\"data\":{\"name\":\"Clerk\",\"role\":\"Clerk\","
                + "\"location\":\"market\"}}";
        assertNotNull(new PackCompiler().compile(parse(withNpcRules("\"schedule\":[{\"from\":\"00:00\",\"location\":"
                + "\"harbor\"},{\"from\":\"08:00\",\"location\":\"market\"}],\"witness\":true,\"reports\":[{\"to\":"
                + "\"clerk\",\"minutes\":30}],", clerk))));
        assertNotNull(new PackCompiler().compile(parse(withNpcRules("\"schedule\":[{\"from\":\"08:00\",\"location\":"
                + "\"market\"},{\"from\":\"20:00\",\"location\":\"harbor\"}],", ""))));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules("\"schedule\":[{\"from\":\"08:00\",\"location\":"
                + "\"market\"}],", "")));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules("\"schedule\":[{\"from\":\"00:00\",\"location\":"
                + "\"harbor\"},{\"from\":\"00:00\",\"location\":\"market\"}],", "")));
        assertEquals("SCHEMA", failure(withNpcRules("\"schedule\":[{\"from\":\"24:00\",\"location\":\"harbor\"}],", "")));
        assertEquals("SCHEMA", failure(withNpcRules("\"schedule\":[],", "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules("\"schedule\":[{\"from\":\"00:00\",\"location\":"
                + "\"nowhere\"}],", "")));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules("\"reports\":[{\"to\":\"clerk\"}],", clerk)));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules("\"witness\":true,\"reports\":[{\"to\":\"keeper\"}],",
                "")));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules("\"witness\":true,\"reports\":[{\"to\":\"clerk\"},"
                + "{\"to\":\"clerk\",\"minutes\":5}],", clerk)));
        assertEquals("REFERENCE_KIND", failure(withNpcRules("\"witness\":true,\"reports\":[{\"to\":\"harbor\"}],", "")));
        assertEquals("SCHEMA", failure(withNpcRules("\"witness\":true,\"reports\":[{\"to\":\"clerk\",\"minutes\":1441}],",
                clerk)));
    }

    /**
     * Relationship rules (P15.1-B) exist only where the pack enables the {@code relationships} module: the same NPC
     * field is a located MODULE_DISABLED error without it. With the module, dimensions are bounded and ordered, causes
     * name a known trigger and dimension once with a non-zero delta, and a companion threshold lies above the initial
     * value; the module takes no configuration file.
     */
    @Test
    void validatesRelationshipRulesOnlyWithTheModule() {
        String valid = "\"relationship\":{\"dimensions\":[{\"id\":\"trust\",\"min\":-5,\"max\":5}],"
                + "\"causes\":[{\"on\":\"spoken-to\",\"dimension\":\"trust\",\"delta\":2},"
                + "{\"on\":\"promise-broken\",\"dimension\":\"trust\",\"delta\":-3}],"
                + "\"companion\":{\"dimension\":\"trust\",\"atLeast\":4}},";
        var disabled = assertThrows(PackException.class, () -> new PackCompiler().compile(parse(withNpcRules(valid, ""))));
        assertEquals("MODULE_DISABLED", disabled.code());
        assertEquals("/definitions/0/data/relationship", disabled.location().pointer());
        var compiled = new PackCompiler().compile(parse(withRelationships(valid)));
        assertNotNull(compiled.byId().get("keeper").data().get("relationship"));
        // Without the field, enabling the module changes nothing else a pack may declare.
        assertNotNull(new PackCompiler().compile(parse(withRelationships(""))));
        assertEquals("UNSUPPORTED_MODULE", assertThrows(PackException.class, () -> new PackCompiler(DependencyCatalog.none(),
                new EngineContract("0.1.0", "skirmish", "1.0.0", Set.of("standard"), Set.of()))
                .compile(parse(withRelationships(valid)))).code());
        String dimension = "{\"id\":\"trust\",\"min\":-5,\"max\":5}";
        String cause = "{\"on\":\"spoken-to\",\"dimension\":\"trust\",\"delta\":2}";
        assertEquals("CONSTRAINT_CONFLICT", failure(withRelationships(bond("{\"id\":\"trust\",\"min\":5,\"max\":5}",
                cause, null))));
        assertEquals("CONSTRAINT_CONFLICT", failure(withRelationships(bond("{\"id\":\"trust\",\"min\":0,\"max\":5,"
                + "\"initial\":6}", cause, null))));
        assertEquals("SCHEMA", failure(withRelationships(bond("{\"id\":\"trust\",\"min\":-101,\"max\":5}", cause, null))));
        assertEquals("DUPLICATE", failure(withRelationships(bond(dimension + "," + dimension, cause, null))));
        assertEquals("SCHEMA", failure(withRelationships(bond(dimension, "{\"on\":\"insulted\",\"dimension\":\"trust\","
                + "\"delta\":2}", null))));
        assertEquals("REFERENCE_UNKNOWN", failure(withRelationships(bond(dimension, "{\"on\":\"gift\",\"dimension\":"
                + "\"respect\",\"delta\":2}", null))));
        assertEquals("SCHEMA", failure(withRelationships(bond(dimension, "{\"on\":\"gift\",\"dimension\":\"trust\","
                + "\"delta\":0}", null))));
        assertEquals("SCHEMA", failure(withRelationships(bond(dimension, "{\"on\":\"gift\",\"dimension\":\"trust\","
                + "\"delta\":11}", null))));
        assertEquals("DUPLICATE", failure(withRelationships(bond(dimension, cause + "," + cause, null))));
        assertEquals("CONSTRAINT_CONFLICT", failure(withRelationships(bond(dimension, cause,
                "{\"dimension\":\"trust\",\"atLeast\":0}"))));
        assertEquals("CONSTRAINT_CONFLICT", failure(withRelationships(bond(dimension, cause,
                "{\"dimension\":\"trust\",\"atLeast\":6}"))));
        assertEquals("REFERENCE_UNKNOWN", failure(withRelationships(bond(dimension, cause,
                "{\"dimension\":\"respect\",\"atLeast\":3}"))));
        assertEquals("SCHEMA", failure(withRelationships(bond(dimension, cause, null).replace("\"causes\"",
                "\"mood\":1,\"causes\""))));
        var configured = withRelationships(valid);
        configured.put("adventure.json", configured.get("adventure.json").replace("{\"id\":\"relationships\"}",
                "{\"id\":\"relationships\",\"configuration\":\"rules.json\"}"));
        assertEquals("CONSTRAINT_CONFLICT", failure(configured));
    }

    /**
     * How somebody answers a romance needs the module and a declared adult (P22.7-D). The steps come in order without a gap, none asks for
     * less than the one before, and the author can say instead that the person is never interested.
     */
    @Test
    void validatesARomanceOnlyForADeclaredAdult() {
        String steps = "\"steps\":[{\"step\":\"interested\",\"atLeast\":1},{\"step\":\"courting\",\"atLeast\":3,\"afterDays\":2}]";
        String romance = "{\"dimension\":\"trust\",\"exclusive\":false,\"endsBelow\":-1," + steps + "}";
        for (String valid : List.of(romance, "{\"never\":true}", "{\"dimension\":\"trust\"," + steps + "}")) {
            assertNotNull(new PackCompiler().compile(parse(withRomance(valid, true))), valid);
            assertEquals("CONSTRAINT_CONFLICT", failure(withRomance(valid, false)), "nobody undeclared can be asked");
        }
        var off = withRomance(romance, true);
        off.put("adventure.json", off.get("adventure.json").replace(",{\"id\":\"romance\"}", ""));
        assertEquals("MODULE_DISABLED", failure(off));
        var configured = withRomance(romance, true);
        configured.put("adventure.json", configured.get("adventure.json").replace("{\"id\":\"romance\"}",
                "{\"id\":\"romance\",\"configuration\":\"rules.json\"}"));
        assertEquals("CONSTRAINT_CONFLICT", failure(configured));

        String first = "{\"step\":\"interested\",\"atLeast\":1}";
        for (String bad : List.of(romance.replace("\"interested\"", "\"together\""), romance.replace(first + ",", ""),
                romance.replace("\"atLeast\":1", "\"atLeast\":0"), romance.replace("\"atLeast\":1", "\"atLeast\":4"),
                romance.replace("\"atLeast\":3", "\"atLeast\":6"), romance.replace("\"atLeast\":1", "\"atLeast\":1,\"afterDays\":1"),
                romance.replace("\"endsBelow\":-1", "\"endsBelow\":2"), romance.replace("\"endsBelow\":-1", "\"endsBelow\":-6"))) {
            assertEquals("CONSTRAINT_CONFLICT", failure(withRomance(bad, true)), bad);
        }
        for (String bad : List.of(romance.replace("\"trust\"", "\"respect\""),
                romance.replace("\"afterDays\":2", "\"stage\":\"friend\""))) {
            assertEquals("REFERENCE_UNKNOWN", failure(withRomance(bad, true)), bad);
        }
        for (String bad : List.of("{\"never\":false}", "{\"never\":true," + steps + "}", "{\"dimension\":\"trust\",\"steps\":[]}",
                romance.replace("courting", "married"), romance.replace("\"afterDays\":2", "\"afterDays\":31"))) {
            assertEquals("SCHEMA", failure(withRomance(bad, true)), bad);
        }
    }

    /** The keeper, with trust from -5 to 5 and these romance rules, in a pack that enables both modules. */
    private static Map<String, String> withRomance(String romance, boolean adult) {
        var files = withRelationships((adult ? "\"adult\":true," : "") + bond("{\"id\":\"trust\",\"min\":-5,\"max\":5}",
                "{\"on\":\"spoken-to\",\"dimension\":\"trust\",\"delta\":2}", null).replace("\"causes\"",
                        "\"romance\":" + romance + ",\"causes\""));
        files.put("adventure.json", files.get("adventure.json").replace("{\"id\":\"relationships\"}",
                "{\"id\":\"relationships\"},{\"id\":\"romance\"}"));
        return files;
    }

    /**
     * A bond can also hang on how a quest of the pack ends, or on a deed that an ending shows (P22.7-A). A cause names what it is about
     * once, and only what its trigger takes; "any ending" shares a quest with no other cause of the same dimension.
     */
    @Test
    void validatesWhatEndingsAndDeedsCause() {
        String quest = "{\"on\":\"quest-ended\",\"quest\":\"ferry\",\"outcome\":\"done\",\"dimension\":\"trust\",\"delta\":3}";
        String deed = "{\"on\":\"deed\",\"deed\":\"care\",\"dimension\":\"trust\",\"delta\":2,\"limit\":6}";
        assertEquals(List.of(), new PackCompiler().compile(parse(withFerry(quest + "," + deed, "\"deeds\":[\"care\"],"))).warnings());
        String other = quest.replace(",\"outcome\":\"done\"", "").replace("\"trust\"", "\"awe\"");
        assertNotNull(new PackCompiler().compile(parse(withFerry(quest + "," + other, ""))));
        // Another pack may show the deed, so a word that nothing shows here is a warning.
        var warned = new PackCompiler().compile(parse(withFerry(deed, ""))).warnings();
        assertEquals(List.of("DEED_NOT_SHOWN"), warned.stream().map(PackWarning::code).toList());

        for (String bad : List.of(quest.replace("\"quest\":\"ferry\",", ""), quest.replace("quest-ended", "gift"),
                quest.replace("\"outcome\"", "\"verdict\""), deed.replace("\"deed\":\"care\",", ""), deed.replace("care", "Care"),
                deed.replace("\"limit\":6", "\"limit\":0"), deed.replace("\"limit\":6", "\"limit\":201"))) {
            assertEquals("SCHEMA", failure(withFerry(bad, "")), bad);
        }
        assertEquals("SCHEMA", failure(withFerry(quest, "\"deeds\":[\"a\",\"b\",\"c\",\"d\",\"e\"],")));
        assertEquals("DUPLICATE", failure(withFerry(quest, "\"deeds\":[\"care\",\"care\"],")));
        assertEquals("REFERENCE_UNKNOWN", failure(withFerry(quest.replace("done", "lost"), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withFerry(quest.replace("\"ferry\"", "\"toll\""), "")));
        assertEquals("REFERENCE_KIND", failure(withFerry(quest.replace("\"ferry\"", "\"keeper\""), "")));
        String any = quest.replace(",\"outcome\":\"done\"", "");
        for (String twice : List.of(quest + "," + quest, quest + "," + any, any + "," + quest, any + "," + any, deed + "," + deed)) {
            assertEquals("DUPLICATE", failure(withFerry(twice, "")), twice);
        }
    }

    /**
     * A bond becomes something more in stages (P22.7-B): each asks for more than the one before and begins with exactly one topic, which may
     * tell nothing. Its name is translated like other texts and is no public text of the pack.
     */
    @Test
    void validatesTheStagesOfABond() {
        String known = "{\"id\":\"known\",\"name\":\"Familiar faces\",\"atLeast\":2}";
        String friend = "{\"id\":\"friend\",\"name\":\"Friends\",\"atLeast\":5,\"afterDays\":30}";
        String steps = known + "," + friend;
        String scene = "{\"id\":\"tea\",\"ask\":\"Shall we have tea?\",\"deepens\":\"known\"}";
        String scenes = scene + "," + scene.replace("tea\"", "boat\"").replace("\"known\"", "\"friend\"");
        var compiled = new PackCompiler().compile(parse(withStages(steps, scenes)));
        assertEquals(List.of(), compiled.warnings());
        var name = compiled.localization().resolve("keeper", "/relationship/stages/friend/name", "en");
        assertEquals(List.of("Friends", "secret"), List.of(name.text(), name.visibility()));

        for (String bad : List.of(known.replace("\"name\":\"Familiar faces\",", ""), known.replace("Familiar faces",
                "f".repeat(PackCompiler.STAGE_NAME_MAX + 1)), known.replace("\"atLeast\":2", "\"atLeast\":\"2\""),
                known.replace("\"id\"", "\"kind\":\"love\",\"id\""), known + "," + friend.replace("30", "31"),
                known + "," + friend.replace("30", "-1"))) {
            assertEquals("SCHEMA", failure(withStages(bad, scenes)), bad);
        }
        assertEquals("SCHEMA", failure(withStages("", scenes)));
        assertEquals("DUPLICATE", failure(withStages(known + "," + friend.replace("friend", "known"), scenes)));
        // From above the initial value, rising, to at most the maximum; and the first stage follows no other.
        for (String bad : List.of(known.replace("\"atLeast\":2", "\"atLeast\":0"), friend + "," + known,
                known + "," + friend.replace("\"atLeast\":5", "\"atLeast\":6"), friend)) {
            assertEquals("CONSTRAINT_CONFLICT", failure(withStages(bad, scenes)), bad);
        }
        assertEquals("REFERENCE_UNKNOWN", failure(withStages(steps, scenes, "awe")));

        assertEquals("CONSTRAINT_CONFLICT", failure(withStages(steps, scene)), "nothing begins the second stage");
        assertEquals("DUPLICATE", failure(withStages(steps, scenes.replace("\"friend\"", "\"known\""))));
        assertEquals("REFERENCE_UNKNOWN", failure(withStages(steps, scenes.replace("\"friend\"", "\"family\""))));
        assertEquals("CONSTRAINT_CONFLICT", failure(withStages(steps, scenes.replace("\"deepens\":\"known\"",
                "\"deepens\":\"known\",\"rumors\":true"))));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules("\"topics\":[" + scene + "],", "")), "a bond without stages");
        assertEquals("SCHEMA", failure(withNpcRules("\"topics\":[" + scene.replace(",\"deepens\":\"known\"", "") + "],", "")));
    }

    /** The keeper with these stages of trust, which runs from -5 over 0 to 5, and these topics. */
    private static Map<String, String> withStages(String steps, String topics) {
        return withStages(steps, topics, "trust");
    }

    /** {@link #withStages(String, String)} over another dimension. */
    private static Map<String, String> withStages(String steps, String topics, String dimension) {
        return withRelationships(bond("{\"id\":\"trust\",\"min\":-5,\"max\":5}",
                "{\"on\":\"gift\",\"dimension\":\"trust\",\"delta\":1}", null).replace("\"causes\"", "\"stages\":{\"dimension\":\""
                + dimension + "\",\"steps\":[" + steps + "]},\"causes\"") + "\"topics\":[" + topics + "],");
    }

    /** A person has one taste for an item or a tag, and a cause can ask how a gift was taken (P22.7-B). */
    @Test
    void validatesTastesAndWhatAGiftCauses() {
        String tastes = "\"loved\":[{\"tag\":\"music\"}],\"liked\":[{\"tag\":\"food\"}],\"disliked\":[{\"item\":\"rope\"}],"
                + "\"refuses\":[{\"tag\":\"stolen\"}]";
        String gift = "{\"on\":\"gift\",\"dimension\":\"trust\",\"delta\":1}";
        String loved = gift.replace("\"gift\"", "\"gift\",\"taste\":\"loved\"");
        assertEquals(List.of(), new PackCompiler().compile(parse(withTastes(tastes, loved + ","
                + loved.replace("loved", "neutral")))).warnings());

        for (String bad : List.of("\"adored\":[]", "\"loved\":[{}]", "\"loved\":[{\"item\":\"rope\",\"tag\":\"music\"}]",
                "\"loved\":[{\"tag\":\"music\",\"because\":\"she sings\"}]", "\"loved\":[\"rope\"]",
                "\"loved\":[" + java.util.stream.IntStream.rangeClosed(0, 16).mapToObj(index -> "{\"tag\":\"t" + index + "\"}")
                        .collect(java.util.stream.Collectors.joining(",")) + "]")) {
            assertEquals("SCHEMA", failure(withTastes(bad, gift)), bad);
        }
        assertEquals("REFERENCE_UNKNOWN", failure(withTastes(tastes.replace("\"rope\"", "\"harp\""), gift)));
        assertEquals("REFERENCE_KIND", failure(withTastes(tastes.replace("\"rope\"", "\"harbor\""), gift)));
        assertEquals("DUPLICATE", failure(withTastes(tastes.replace("\"stolen\"", "\"music\""), gift)));

        assertEquals("SCHEMA", failure(withTastes(tastes, loved.replace("loved", "refuses"))), "what is refused is no gift");
        assertEquals("SCHEMA", failure(withTastes(tastes, loved.replace("\"on\":\"gift\"", "\"on\":\"trade\""))));
        // Any gift shares a dimension with no gift of one taste.
        for (String twice : List.of(gift + "," + loved, loved + "," + gift, loved + "," + loved)) {
            assertEquals("DUPLICATE", failure(withTastes(tastes, twice)), twice);
        }
    }

    /** The keeper with these tastes and relationship causes. */
    private static Map<String, String> withTastes(String tastes, String causes) {
        return withRelationships(bond("{\"id\":\"trust\",\"min\":-5,\"max\":5}", causes, null).replace("\"causes\"",
                "\"tastes\":{" + tastes + "},\"causes\""));
    }

    /** The keeper with these relationship causes, and the ferry quest with these fields in its one outcome. */
    private static Map<String, String> withFerry(String causes, String outcome) {
        var files = withRelationships(bond("{\"id\":\"trust\",\"min\":-5,\"max\":5},{\"id\":\"awe\",\"min\":0,\"max\":5}", causes, null));
        files.put("adventure.json", files.get("adventure.json").replace("{\"path\":\"generation.json\"",
                "{\"path\":\"quests.json\",\"category\":\"quests\"},{\"path\":\"generation.json\""));
        files.put("quests.json", envelope(quest("ferry", "{\"visited\":\"market\"}").replace("\"id\":\"done\",",
                "\"id\":\"done\"," + outcome)));
        return files;
    }

    /**
     * Conditions read the social world (P22.8, ADR 0086): each atom projects to the thing it names, and a name nobody declares, a wrong
     * kind and something that can never be so are refused here instead of never holding in a campaign.
     */
    @Test
    void validatesTheSocialAtoms() {
        var atoms = Map.<String, Set<SocialFacts.Fact>>of(
                "{\"met\":\"keeper\"}", Set.of(new SocialFacts.Met("keeper")),
                "{\"spokenWith\":\"clerk\"}", Set.of(new SocialFacts.SpokenWith("clerk")),
                "{\"companion\":\"keeper\"}", Set.of(new SocialFacts.Companion("keeper")),
                "{\"bondStage\":{\"npc\":\"keeper\",\"id\":\"friend\"}}", Set.of(new SocialFacts.Stage("keeper", "friend")),
                "{\"promise\":{\"to\":\"clerk\",\"status\":\"kept\"}}",
                Set.of(new SocialFacts.Promise("clerk", SocialFacts.PromiseState.KEPT)),
                "{\"knows\":{\"of\":\"keeper\",\"fact\":\"oil\"}}", Set.of(new SocialFacts.Learned("keeper/oil")),
                "{\"heard\":{\"of\":\"keeper\",\"fact\":\"ghost\"}}",
                Set.of(new SocialFacts.Heard("keeper/ghost"), new SocialFacts.Learned("keeper/ghost")));
        atoms.forEach((atom, facts) -> assertEquals(new QuestPredicate.Social(facts), when(atom), atom));
        String trust = "{\"bond\":{\"npc\":\"keeper\",\"dimension\":\"trust\"}}";
        String trusted = "{\"ge\":[" + trust + ",3]}";
        assertEquals(new QuestPredicate.Operation("ge", List.of(new QuestPredicate.BondValue(new SocialFacts.Bond("keeper", "trust")),
                new QuestPredicate.Constant(3))), when(trusted));

        var bad = new LinkedHashMap<String, List<String>>();
        bad.put("REFERENCE_UNKNOWN", List.of("{\"met\":\"nobody\"}", trusted.replace("trust\"", "awe\""),
                "{\"bondStage\":{\"npc\":\"keeper\",\"id\":\"partner\"}}", "{\"promise\":{\"to\":\"nobody\",\"status\":\"open\"}}",
                "{\"knows\":{\"of\":\"keeper\",\"fact\":\"wick\"}}", "{\"heard\":{\"of\":\"market\",\"fact\":\"oil\"}}",
                "{\"encounterEnded\":{\"encounter\":\"ambush\"}}"));
        bad.put("REFERENCE_KIND", List.of("{\"met\":\"harbor\"}", "{\"spokenWith\":\"guild\"}", "{\"companion\":\"harbor\"}",
                trusted.replace("keeper", "guild"), "{\"knows\":{\"of\":\"guild\",\"fact\":\"oil\"}}",
                "{\"encounterEnded\":{\"encounter\":\"keeper\"}}"));
        // The clerk has no bond at all, and what is false is nobody's knowledge.
        bad.put("CONSTRAINT_CONFLICT", List.of("{\"companion\":\"clerk\"}", trusted.replace("keeper", "clerk"),
                "{\"bondStage\":{\"npc\":\"clerk\",\"id\":\"friend\"}}", "{\"knows\":{\"of\":\"keeper\",\"fact\":\"ghost\"}}"));
        bad.put("SCHEMA", List.of("{\"met\":1}", "{\"met\":{\"npc\":\"keeper\"}}", trust, trusted.replace("{\"bond\"", "{\"met\""),
                "{\"ge\":[{\"bond\":{\"npc\":\"keeper\"}},3]}", trusted.replace("\"npc\"", "\"since\":1,\"npc\""),
                "{\"promise\":{\"to\":\"keeper\"}}", "{\"promise\":{\"to\":\"keeper\",\"status\":\"forgotten\"}}",
                "{\"knows\":{\"fact\":\"oil\"}}", "{\"heard\":\"oil\"}"));
        // The bounds of the dimension bound the number: trust can be nothing.
        bad.put("DIVISION_BY_ZERO", List.of("{\"gt\":[{\"div\":[10," + trust + "]},1]}"));
        bad.forEach((code, conditions) -> conditions.forEach(condition -> assertEquals(code, failure(withBond(condition)), condition)));
        rejectsAmount("SCHEMA", trust);

        var alone = withBond("{\"companion\":\"keeper\"}");
        String company = ",\"companion\":{\"dimension\":\"trust\",\"atLeast\":4}";
        assertTrue(alone.get("npcs.json").contains(company), "mutation target missing");
        alone.put("npcs.json", alone.get("npcs.json").replace(company, ""));
        assertEquals("CONSTRAINT_CONFLICT", failure(alone), "a bond without company");
    }

    /** What the ferry quest waits for, as the campaign reads it. */
    private static QuestPredicate when(String condition) {
        return QuestRules.from(CampaignPackSnapshot.local(new PackCompiler().compile(parse(withBond(condition))))).quests().get("ferry")
                .availableWhen();
    }

    /**
     * The ferry quest waits for this condition. The keeper can trust, befriend and accompany the player, knows about the oil and has heard
     * of a ghost that is none; the clerk is a person like others.
     */
    private static Map<String, String> withBond(String condition) {
        var files = withRelationships(bond("{\"id\":\"trust\",\"min\":-5,\"max\":5}", "{\"on\":\"gift\",\"dimension\":\"trust\",\"delta\":1}",
                "{\"dimension\":\"trust\",\"atLeast\":4}").replace("\"causes\"", "\"stages\":{\"dimension\":\"trust\",\"steps\":[{\"id\":\"friend\","
                + "\"name\":\"Friends\",\"atLeast\":2}]},\"causes\"") + "\"facts\":[{\"id\":\"oil\",\"text\":\"The oil is gone.\"},{\"id\":\"ghost\","
                + "\"text\":\"A ghost walks.\",\"rumor\":{\"truth\":\"false\",\"from\":[\"keeper\"]}}],\"topics\":[{\"id\":\"tea\",\"ask\":\"Tea?\","
                + "\"deepens\":\"friend\"}],");
        String npcs = files.get("npcs.json");
        int end = npcs.lastIndexOf("]}");
        files.put("npcs.json", npcs.substring(0, end) + ",{\"id\":\"clerk\",\"kind\":\"npc\",\"data\":{\"name\":\"Clerk\",\"role\":\"Clerk\","
                + "\"location\":\"market\"}}" + npcs.substring(end));
        files.put("adventure.json", files.get("adventure.json").replace("{\"path\":\"generation.json\"",
                "{\"path\":\"quests.json\",\"category\":\"quests\"},{\"path\":\"generation.json\""));
        files.put("quests.json", envelope(quest("ferry", condition)));
        return files;
    }

    /**
     * A character card is closed and bounded. Its voice is player text of the NPC's own visibility; its persona and boundaries
     * are in no text catalog.
     */
    @Test
    void validatesCharacterCards() {
        String voice = "\"voice\":{\"manner\":\"Slow.\",\"avoid\":\"okay, never mind\",\"address\":\"voi\",\"lines\":["
                + "{\"id\":\"greeting\",\"text\":\"Mind the step.\"}]},";
        String persona = "\"persona\":{\"traits\":[\"Patient.\"],\"never\":[\"Lies.\"]},\"boundaries\":[\"No names.\"],";
        var compiled = new PackCompiler().compile(parse(withNpcRules(voice + persona + "\"adult\":true,", "")));
        var texts = compiled.localization();
        assertEquals("Slow.", texts.resolve("keeper", "/voice/manner", "en").text());
        assertEquals("okay, never mind", texts.resolve("keeper", "/voice/avoid", "en").text());
        assertEquals("public", texts.resolve("keeper", "/voice/lines/greeting/text", "en").visibility());
        String report = texts.report().toString();
        assertTrue(report.contains("/voice/lines/greeting/text"));
        assertFalse(report.contains("persona") || report.contains("boundaries"));
        var hidden = new PackCompiler().compile(parse(withNpcRules(voice + "\"knowledge\":\"secret\",", "")));
        assertEquals("secret", hidden.localization().resolve("keeper", "/voice/manner", "en").visibility());

        for (String bad : List.of("\"voice\":{},", voice.replace("Slow.", "s".repeat(201)), voice.replace("\"voi\"", "\"thou\""),
                voice.replace("okay, never mind", "okay,, sir"),
                voice.replace("okay, never mind", "a, b, c, d, e, f"), voice.replace("okay, never mind", "y".repeat(121)),
                voice.replace("Mind the step.", "l".repeat(141)), voice.replace("\"manner\"", "\"mood\":1,\"manner\""),
                "\"persona\":{},", "\"persona\":{\"fears\":[]},", persona.replace("Patient.", "p".repeat(201)),
                persona.replace("\"traits\"", "\"secrets\""), persona.replace("\"Patient.\"", "\"a\",\"b\",\"c\",\"d\""),
                "\"boundaries\":[\"" + "b".repeat(201) + "\"],", "\"boundaries\":[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\"],",
                "\"adult\":\"yes\",", "\"publicFace\":\"Tall.\",")) {
            assertEquals("SCHEMA", failure(withNpcRules(bad, "")), bad);
        }
        String line = "{\"id\":\"greeting\",\"text\":\"Mind the step.\"}";
        assertEquals("DUPLICATE", failure(withNpcRules(voice.replace(line, line + "," + line), "")));
        assertEquals("SCHEMA", failure(withNpcRules(voice.replace(line, List.of("a", "b", "c", "d").stream()
                .map(id -> line.replace("greeting", id)).collect(java.util.stream.Collectors.joining(","))), "")));
    }

    /** Relationship field text with one dimension list, one cause list and an optional companion object. */
    private static String bond(String dimensions, String causes, String companion) {
        return "\"relationship\":{\"dimensions\":[" + dimensions + "],\"causes\":[" + causes + "]"
                + (companion == null ? "" : ",\"companion\":" + companion) + "},";
    }

    /**
     * A topic is a question with the facts its answer tells, of the NPC itself or of another place or NPC of the pack. The
     * question is public text; a fact is not, whatever its own visibility is, because the player reads it once it is told.
     */
    @Test
    void validatesTopicsAndTheFactsTheyTell() {
        String facts = "\"facts\":[{\"id\":\"oil\",\"text\":\"The oil is gone.\"},{\"text\":\"Only for the author.\"}],";
        String topic = "{\"id\":\"lamp\",\"ask\":\"Why is the lamp dark?\",\"when\":{\"visited\":\"market\"},"
                + "\"reveals\":[{\"fact\":\"oil\"}]}";
        String topics = "\"topics\":[" + topic + "],";
        var compiled = new PackCompiler().compile(parse(withNpcRules(facts + topics, "")));
        assertEquals(List.of(), compiled.warnings());
        var texts = compiled.localization();
        assertEquals("Why is the lamp dark?", texts.resolve("keeper", "/topics/lamp/ask", "en").text());
        assertEquals("public", texts.resolve("keeper", "/topics/lamp/ask", "en").visibility());
        assertEquals("The oil is gone.", texts.resolve("keeper", "/facts/oil/text", "en").text());
        assertEquals("secret", texts.resolve("keeper", "/facts/oil/text", "en").visibility());
        assertFalse(texts.report().toString().contains("Only for the author."));

        // Another NPC can tell it too, also one that is defined first.
        String gossip = ",{\"id\":\"gossip\",\"kind\":\"npc\",\"data\":{\"name\":\"Gossip\",\"role\":\"Neighbour\","
                + "\"location\":\"market\",\"topics\":[{\"id\":\"lamp\",\"ask\":\"And the lamp?\","
                + "\"reveals\":[{\"of\":\"keeper\",\"fact\":\"oil\"}]}]}}";
        assertNotNull(new PackCompiler().compile(parse(withNpcRules(facts, gossip))));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules("", gossip)));

        for (String bad : List.of(topics.replace("\"ask\"", "\"question\""), topics.replace("Why is", "W".repeat(140)),
                topics.replace("[{\"fact\":\"oil\"}]", "[]"), topics.replace("\"reveals\"", "\"once\":true,\"reveals\""),
                topics.replace("\"fact\":\"oil\"", "\"fact\":\"oil\",\"text\":\"No.\""),
                "\"topics\":[" + java.util.stream.IntStream.rangeClosed(0, PackCompiler.TOPICS_MAX)
                        .mapToObj(index -> topic.replace("\"lamp\"", "\"lamp" + index + "\""))
                        .collect(java.util.stream.Collectors.joining(",")) + "],")) {
            assertEquals("SCHEMA", failure(withNpcRules(facts + bad, "")), bad);
        }
        assertEquals("DUPLICATE", failure(withNpcRules(facts + topics.replace(topic, topic + "," + topic), "")));
        assertEquals("DUPLICATE", failure(withNpcRules(facts + topics.replace("{\"fact\":\"oil\"}",
                "{\"fact\":\"oil\"},{\"of\":\"keeper\",\"fact\":\"oil\"}"), "")));
        assertEquals("DUPLICATE", failure(withNpcRules(facts.replace("{\"text\"", "{\"id\":\"oil\",\"text\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts + topics.replace("\"oil\"", "\"wick\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts + topics.replace("\"market\"", "\"nowhere\""), "")));
        String limit = "o".repeat(PackCompiler.FACT_TEXT_MAX);
        assertNotNull(new PackCompiler().compile(parse(withNpcRules(facts.replace("The oil is gone.", limit), ""))));
        assertEquals("SCHEMA", failure(withNpcRules(facts.replace("The oil is gone.", limit + "o"), "")));
        assertNotNull(new PackCompiler().compile(parse(withNpcRules(facts.replace("Only for the author.", limit + "o"), ""))));
    }

    /**
     * A rumor is a fact with an ID, the people who have heard it first, whether it is so and what starts it. A topic passes on
     * rumors instead of telling facts, and only a true one can also be told as known.
     */
    @Test
    void validatesRumorsAndWhoCanTellThemAsKnown() {
        String rumor = "\"rumor\":{\"truth\":\"true\",\"from\":[\"keeper\"],\"when\":{\"visited\":\"market\"}}";
        String fact = "{\"id\":\"oil\",\"text\":\"The oil is gone.\"," + rumor + "}";
        String facts = "\"facts\":[" + fact + "],";
        String asked = "\"topics\":[{\"id\":\"news\",\"ask\":\"Any news?\",\"rumors\":true}],";
        String told = "\"topics\":[{\"id\":\"lamp\",\"ask\":\"Why?\",\"reveals\":[{\"fact\":\"oil\"}]}],";
        for (String good : List.of(facts + asked, facts + told, facts.replace("\"truth\":\"true\",", "") + asked,
                facts.replace("\"true\"", "\"false\"") + asked, facts + told.replace("\"reveals\"", "\"rumors\":false,\"reveals\""))) {
            assertEquals(List.of(), new PackCompiler().compile(parse(withNpcRules(good, ""))).warnings(), good);
        }

        for (String bad : List.of(facts.replace("\"true\"", "true"), facts.replace("\"true\"", "\"maybe\""),
                facts.replace("[\"keeper\"]", "[]"), facts.replace("\"from\":[\"keeper\"],", ""),
                facts.replace("\"from\"", "\"source\":\"keeper\",\"from\""), asked.replace("true", "false"),
                asked.replace("true", "\"yes\""))) {
            assertEquals("SCHEMA", failure(withNpcRules(bad, "")), bad);
        }
        assertEquals("DUPLICATE", failure(withNpcRules(facts.replace("\"keeper\"", "\"keeper\",\"keeper\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts.replace("\"keeper\"", "\"nobody\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts.replace("\"market\"", "\"nowhere\""), "")));
        // Without an ID nothing could find it again.
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(facts.replace("\"id\":\"oil\",", ""), "")));
        // What is false or open is nobody's knowledge.
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(facts.replace("\"true\"", "\"false\"") + told, "")));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(facts.replace("\"truth\":\"true\",", "") + told, "")));
        assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(facts + told.replace("\"reveals\"", "\"rumors\":true,\"reveals\""), "")));

        String many = java.util.stream.IntStream.range(0, PackCompiler.RUMORS_MAX)
                .mapToObj(index -> fact.replace("\"oil\"", "\"oil" + index + "\"")).collect(java.util.stream.Collectors.joining(","));
        assertNotNull(new PackCompiler().compile(parse(withNpcRules("\"facts\":[" + many + "],", ""))));
        assertEquals("LIMIT", failure(withNpcRules("\"facts\":[" + many + "," + fact + "],", "")));
    }

    /**
     * A life says how an NPC starts and what can become of it. Each change has a condition over what the player did and a fact of its
     * own that says what happened, so that somebody can be asked about it afterwards.
     */
    @Test
    void validatesWhatCanBecomeOfAnNpc() {
        String facts = "\"facts\":[{\"id\":\"taken\",\"text\":\"Riders took the keeper.\"},{\"id\":\"free\",\"text\":\"The keeper ran.\"}],";
        String taken = "{\"id\":\"taken\",\"to\":\"captive\",\"at\":\"market\",\"when\":{\"visited\":\"market\"},\"fact\":\"taken\"}";
        String free = "{\"id\":\"free\",\"to\":\"active\",\"when\":{\"visited\":\"harbor\"},\"fact\":\"free\"}";
        String life = "\"life\":{\"changes\":[" + taken + "," + free + "]},";
        for (String good : List.of(life, "\"life\":{\"starts\":\"dead\"},", "\"life\":{\"starts\":\"away\",\"changes\":[" + free + "]},",
                "\"life\":{\"starts\":\"captive\",\"at\":\"market\",\"changes\":[" + free + "]},")) {
            assertEquals(List.of(), new PackCompiler().compile(parse(withNpcRules(facts + good, ""))).warnings(), good);
        }

        for (String bad : List.of(life.replace("captive", "sleeping"), life.replace("\"to\":\"captive\",", ""),
                life.replace(",\"when\":{\"visited\":\"market\"}", ""), life.replace("\"fact\":\"taken\"", "\"text\":\"Gone.\""),
                life.replace("\"changes\"", "\"starts\":\"asleep\",\"changes\""), life.replace("\"life\":{", "\"life\":{\"ends\":1,"))) {
            assertEquals("SCHEMA", failure(withNpcRules(facts + bad, "")), bad);
        }
        assertEquals("SCHEMA", failure(withNpcRules(facts + "\"life\":{\"changes\":["
                + java.util.stream.IntStream.rangeClosed(0, PackCompiler.LIFE_CHANGES_MAX)
                        .mapToObj(index -> free.replace("\"id\":\"free\"", "\"id\":\"free" + index + "\""))
                        .collect(java.util.stream.Collectors.joining(",")) + "]},", "")));
        assertEquals("DUPLICATE", failure(withNpcRules(facts + life.replace("\"id\":\"free\"", "\"id\":\"taken\""), "")));
        assertEquals("DUPLICATE", failure(withNpcRules(facts + life.replace("\"fact\":\"free\"", "\"fact\":\"taken\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts + life.replace("\"fact\":\"free\"", "\"fact\":\"fled\""), "")));
        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(facts + life.replace("\"at\":\"market\"", "\"at\":\"cell\""), "")));

        String schedule = "\"schedule\":[{\"from\":\"00:00\",\"location\":\"harbor\"}],";
        assertEquals(List.of(), new PackCompiler().compile(parse(withNpcRules(facts + life + schedule, ""))).warnings());
        // Nobody is nowhere and somewhere, a routine decides where its owner comes back to, and nothing follows death.
        for (String conflict : List.of(life.replace("captive", "dead"), life.replace("captive", "away"),
                schedule + life.replace("\"to\":\"active\"", "\"to\":\"active\",\"at\":\"market\""), "\"life\":{},",
                "\"life\":{\"starts\":\"away\",\"at\":\"market\"},", life.replace("\"changes\"", "\"starts\":\"dead\",\"changes\""))) {
            assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(facts + conflict, "")), conflict);
        }
        // It happened, so nobody can only have heard something false about it.
        String rumor = facts.replace("the keeper.\"", "the keeper.\",\"rumor\":{\"truth\":\"true\",\"from\":[\"keeper\"]}");
        assertNotNull(new PackCompiler().compile(parse(withNpcRules(rumor + life, ""))));
        for (String doubtful : List.of(rumor.replace("\"true\"", "\"false\""), rumor.replace("\"truth\":\"true\",", ""))) {
            assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(doubtful + life, "")), doubtful);
        }
    }

    /** A topic can give the name of another public NPC with a label: not the NPC's own, a public one or that of somebody hidden. */
    @Test
    void validatesTheNamesATopicGives() {
        String who = "\"topics\":[{\"id\":\"who\",\"ask\":\"Who is that?\",\"reveals\":[{\"nameOf\":\"smith\"}]}],";
        String smith = ",{\"id\":\"smith\",\"kind\":\"npc\",\"data\":{\"name\":\"Berta\",\"knownAs\":\"Woman at the anvil\","
                + "\"role\":\"Smith\",\"location\":\"market\"}}";
        assertEquals(List.of(), new PackCompiler().compile(parse(withNpcRules(who, smith))).warnings());
        String both = "\"facts\":[{\"id\":\"oil\",\"text\":\"The oil is gone.\"}]," + who.replace("{\"nameOf\"", "{\"fact\":\"oil\"},{\"nameOf\"");
        assertNotNull(new PackCompiler().compile(parse(withNpcRules(both, smith))));

        assertEquals("REFERENCE_UNKNOWN", failure(withNpcRules(who, "")));
        assertEquals("REFERENCE_KIND", failure(withNpcRules(who.replace("smith", "market"), smith)));
        assertEquals("DUPLICATE", failure(withNpcRules(who.replace("}]}", "},{\"nameOf\":\"smith\"}]}"), smith)));
        for (var refused : Map.of(who.replace("smith", "keeper"), smith, who, smith.replace("\"knownAs\":\"Woman at the anvil\",", ""),
                "\"goals\":[]," + who, smith.replace("\"role\"", "\"knowledge\":\"secret\",\"role\""),
                who.replace("\"smith\"", "\"smith\",\"of\":\"market\""), smith).entrySet()) {
            assertEquals("CONSTRAINT_CONFLICT", failure(withNpcRules(refused.getKey(), refused.getValue())), refused.toString());
        }
    }

    /** The keeper with these fields, in a pack whose manifest enables the relationships module. */
    private static Map<String, String> withRelationships(String fields) {
        var files = withNpcRules(fields, "");
        assertTrue(files.get("adventure.json").contains("\"modules\":[]"), "mutation target missing");
        files.put("adventure.json", files.get("adventure.json").replace("\"modules\":[]",
                "\"modules\":[{\"id\":\"relationships\"}]"));
        return files;
    }

    /** Insert world-rule fields into the keeper's data and append further NPC definitions. */
    private static Map<String, String> withNpcRules(String fields, String definitions) {
        var files = sources();
        String npcs = files.get("npcs.json");
        assertTrue(npcs.contains("\"location\":\"harbor\","), "mutation target missing");
        npcs = npcs.replace("\"location\":\"harbor\",", fields + "\"location\":\"harbor\",");
        int end = npcs.lastIndexOf("]}");
        files.put("npcs.json", npcs.substring(0, end) + definitions + npcs.substring(end));
        return files;
    }

    /** Link durations are whole minutes within one day; zero keeps a link instantaneous. */
    @Test
    void validatesTravelDurations() {
        assertNotNull(compile("world.json", "\"links\":[{\"to\":\"market\",\"accessible\":true}]",
                "\"links\":[{\"to\":\"market\",\"accessible\":true,\"minutes\":1440}]"));
        assertNotNull(compile("world.json", "\"links\":[{\"to\":\"market\",\"accessible\":true}]",
                "\"links\":[{\"to\":\"market\",\"accessible\":true,\"minutes\":0}]"));
        for (String bad : List.of("1441", "-1", "1.5", "\"10\"")) {
            rejects("SCHEMA", "world.json", "\"links\":[{\"to\":\"market\",\"accessible\":true}]",
                    "\"links\":[{\"to\":\"market\",\"accessible\":true,\"minutes\":" + bad + "}]");
        }
    }

    /** Rest policies name known resources and conditions, change something, and stay within their bounds. */
    @Test
    void validatesRestPolicies() {
        var valid = policy("night", "\"minutes\":480,\"locationTag\":\"safe\",\"interruptionChancePercent\":20,"
                + "\"restores\":[{\"resource\":\"stamina\",\"amount\":10}],\"removesConditions\":[\"dazed\"]");
        assertNotNull(new PackCompiler().compile(parse(withRest(valid))));
        // A condition-only and a resource-only policy are both useful rests.
        assertNotNull(new PackCompiler().compile(parse(withRest(
                policy("tonic", "\"minutes\":1,\"removesConditions\":[\"dazed\"]") + ","
                + policy("nap", "\"minutes\":1440,\"restores\":[{\"resource\":\"stamina\",\"amount\":1}]")))));
        String restores = "\"restores\":[{\"resource\":\"stamina\",\"amount\":3}]";
        // A rest that changes nothing would only pass time, so it is not a rest.
        assertEquals("SCHEMA", failure(withRest(policy("idle", "\"minutes\":10"))));
        assertEquals("REFERENCE_UNKNOWN", failure(withRest(policy("x",
                "\"minutes\":10,\"restores\":[{\"resource\":\"mana\",\"amount\":3}]"))));
        assertEquals("REFERENCE_UNKNOWN", failure(withRest(policy("x", "\"minutes\":10,\"removesConditions\":[\"ghost\"]"))));
        assertEquals("REFERENCE_KIND", failure(withRest(policy("x", "\"minutes\":10,\"removesConditions\":[\"harbor\"]"))));
        assertEquals("DUPLICATE", failure(withRest(policy("x", "\"minutes\":10,\"restores\":[{\"resource\":\"stamina\","
                + "\"amount\":3},{\"resource\":\"stamina\",\"amount\":4}]"))));
        assertEquals("DUPLICATE", failure(withRest(policy("x", "\"minutes\":10," + restores) + "," + policy("x",
                "\"minutes\":10," + restores))));
        for (String bad : List.of("\"minutes\":0", "\"minutes\":1441", "\"minutes\":10,\"interruptionChancePercent\":100",
                "\"minutes\":10,\"interruptionChancePercent\":-1", "\"minutes\":10,\"unknown\":1", "\"minutes\":10,"
                + "\"restores\":[{\"resource\":\"stamina\",\"amount\":0}]")) {
            failure(withRest(policy("x", bad + (bad.contains("restores") ? "" : "," + restores))));
        }
        // The policy list is bounded and needs at least one policy.
        assertEquals("SCHEMA", failure(withRest("")));
    }

    /** The clock atom reads whole units in a world predicate only, and is bounded like every other number. */
    @Test
    void validatesTheClockAtom() {
        String late = "{\"ge\":[{\"worldTime\":\"hours\"},8]}";
        assertNotNull(new PackCompiler().compile(parse(withFile("quests.json", "quests", envelope(quest("ferry", late))))));
        for (String unit : List.of("seconds", "minutes", "days")) {
            assertNotNull(new PackCompiler().compile(parse(withFile("quests.json", "quests", envelope(
                    quest("ferry", late.replace("hours", unit)))))));
        }
        assertEquals("SCHEMA", failure(withFile("quests.json", "quests", envelope(quest("ferry", late.replace("hours", "weeks"))))));
        assertEquals("SCHEMA", failure(withFile("quests.json", "quests", envelope(quest("ferry", late.replace("\"hours\"", "3"))))));
        // An actor-scope formula cannot read the world clock.
        rejectsAmount("SCHEMA", "{\"worldTime\":\"hours\"}");
        // Seconds of a century fit the proven interval, so an arithmetic use stays inside the limits.
        assertNotNull(new PackCompiler().compile(parse(withFile("quests.json", "quests", envelope(quest("ferry",
                "{\"gt\":[{\"mul\":[{\"worldTime\":\"days\"},24]},100]}"))))));
    }

    /** Generation policy with one bounded and one catalog-only category plus fixed author constraints. */
    private static final String POLICY = """
            {"categories":{"npcs":{"mode":"bounded","maxNewPerScene":2,"maxNewPerCampaign":10,"tags":["sailor"],
            "templates":["keeper"],"ranges":{"might":{"min":0,"max":3}}},"items":{"mode":"catalogOnly"}},
            "constraints":{"required":["keeper"],"fixed":[{"entity":"keeper","fields":["role"]}],"excludedTags":["undead"]}}""";

    /** The policy file compiles into opt-in categories and constraints whose references are authored. */
    @Test
    void compilesGenerationPolicy() {
        var policy = compile("generation.json", "{}", POLICY).generationPolicy();
        assertEquals(GenerationPolicy.Mode.BOUNDED, policy.category("npcs").mode());
        assertEquals(new GenerationPolicy.Range(0, 3), policy.category("npcs").ranges().get("might"));
        assertEquals(GenerationPolicy.Mode.CATALOG_ONLY, policy.category("items").mode());
        assertEquals(GenerationPolicy.Mode.DISABLED, policy.category("locations").mode());
        assertEquals(Set.of("keeper"), policy.required());
        assertEquals(Map.of("keeper", Set.of("role")), policy.fixed());
        assertEquals(GenerationPolicy.EMPTY, new PackCompiler().compile(parse(sources())).generationPolicy());
        rejects("SCHEMA", "generation.json", "{}", "{\"categories\":{\"dragons\":{\"mode\":\"bounded\"}}}");
        rejects("SCHEMA", "generation.json", "{}", "{\"seed\":1}");
        rejects("REFERENCE_KIND", "generation.json", "{}", POLICY.replace("\"templates\":[\"keeper\"]", "\"templates\":[\"rope\"]"));
        rejects("RANGE", "generation.json", "{}", POLICY.replace("\"maxNewPerCampaign\":10", "\"maxNewPerCampaign\":1"));
        rejects("RANGE", "generation.json", "{}", POLICY.replace("\"min\":0,\"max\":3", "\"min\":3,\"max\":0"));
        rejects("REFERENCE_UNKNOWN", "generation.json", "{}", POLICY.replace("\"required\":[\"keeper\"]", "\"required\":[\"ghost\"]"));
        // A fixed field must be one the author wrote, which also catches misspelled field names.
        rejects("REFERENCE_UNKNOWN", "generation.json", "{}", POLICY.replace("\"fields\":[\"role\"]", "\"fields\":[\"rolle\"]"));
    }

    /** Excluded tags that the author also allows or requires are contradictions reported before play. */
    @Test
    void rejectsConstraintConflicts() {
        rejects("CONSTRAINT_CONFLICT", "generation.json", "{}", POLICY.replace("\"tags\":[\"sailor\"]", "\"tags\":[\"sailor\",\"undead\"]"));
        var files = sources();
        files.put("world.json", files.get("world.json").replace("\"description\":\"Docks.\"", "\"description\":\"Docks.\",\"tags\":[\"undead\"]"));
        files.put("generation.json", POLICY.replace("\"required\":[\"keeper\"]", "\"required\":[\"keeper\",\"harbor\"]"));
        assertEquals("CONSTRAINT_CONFLICT", failure(files));
    }

    /** The gate admits generated content only inside the policy and never over authored facts. */
    @Test
    void gatesGeneratedContent() {
        var gate = new GenerationGate(compile("generation.json", "{}", POLICY));
        assertTrue(gate.checkNew(new GenerationGate.NewEntity("npcs", "sailor.one", Set.of("sailor"), "keeper",
                Map.of("might", 2L), Set.of("harbor")), 1, 9).accepted());
        var rejected = gate.checkNew(new GenerationGate.NewEntity("npcs", "keeper", Set.of("undead", "pirate"), null,
                Map.of("might", 9L, "luck", 1L), Set.of("nowhere")), 2, 0);
        assertEquals(List.of("AUTHORED_ID", "BUDGET", "TAG", "EXCLUDED_TAG", "TEMPLATE", "RANGE", "RANGE", "REFERENCE_UNKNOWN"),
                codes(rejected));
        assertEquals(List.of("BUDGET"), codes(gate.checkNew(new GenerationGate.NewEntity("npcs", "sailor.two", Set.of(),
                "keeper", Map.of(), Set.of()), 0, 10)));
        assertEquals(List.of("GENERATION_CATALOG_ONLY"), codes(gate.checkNew(new GenerationGate.NewEntity("items", "oar",
                Set.of(), null, Map.of(), Set.of()), 0, 0)));
        assertEquals(List.of("GENERATION_DISABLED"), codes(gate.checkNew(new GenerationGate.NewEntity("locations", "cove",
                Set.of(), null, Map.of(), Set.of()), 0, 0)));
        // Gap filling may add an unwritten field but never a fixed or authored one.
        assertTrue(gate.checkFill("keeper", "description").accepted());
        assertEquals(List.of("FIXED_FIELD", "AUTHORED_VALUE"), codes(gate.checkFill("keeper", "role")));
        assertEquals(List.of("AUTHORED_VALUE"), codes(gate.checkFill("keeper", "name")));
        assertEquals(List.of("GENERATION_CATALOG_ONLY"), codes(gate.checkFill("rope", "weight")));
        assertEquals(List.of("REFERENCE_UNKNOWN"), codes(gate.checkFill("ghost", "name")));
        assertEquals(List.of("REQUIRED_ENTITY"), codes(gate.checkRetire("keeper")));
        assertTrue(gate.checkRetire("guild").accepted());
        assertEquals(List.of("REFERENCE_UNKNOWN"), codes(gate.checkRetire("ghost")));
    }

    /** Violation codes of a gate decision, in report order. */
    private static List<String> codes(GenerationGate.Decision decision) {
        return decision.violations().stream().map(GenerationGate.Violation::code).toList();
    }

    /** A location no link path reaches from the entrypoint is a located warning, not an error. */
    @Test
    void warnsAboutUnreachableLocations() {
        assertEquals(List.of(), new PackCompiler().compile(parse(sources())).warnings());
        var compiled = compile("world.json", "\"links\":[{\"to\":\"harbor\",\"accessible\":true}]}}",
                "\"links\":[{\"to\":\"harbor\",\"accessible\":true}]}},{\"id\":\"cove\",\"kind\":\"location\",\"data\":"
                        + "{\"name\":\"Cove\",\"description\":\"Quiet.\",\"links\":[{\"to\":\"harbor\",\"accessible\":true}]}}");
        assertEquals(1, compiled.warnings().size());
        var warning = compiled.warnings().getFirst();
        assertEquals("UNREACHABLE_LOCATION", warning.code());
        assertEquals("world.json", warning.location().file());
        assertTrue(warning.message().contains("cove"), warning.message());
    }

    /** A cast no campaign can hold is a warning and not an error, because sealed revisions are compiled again on every load. */
    @Test
    void warnsAboutACastNoCampaignCanHold() {
        assertFalse(codes(crowd(PackCompiler.CAMPAIGN_NPCS_MAX)).contains("TOO_MANY_NPCS"));
        assertTrue(codes(crowd(PackCompiler.CAMPAIGN_NPCS_MAX + 1)).contains("TOO_MANY_NPCS"));
    }

    /** One warning tells the author that a place starts too crowded to perceive anyone in it; the limit itself is quiet. */
    @Test
    void warnsAboutACrowdedLocation() {
        assertEquals(List.of(), crowd(KnowledgeLedger.MAX_OBSERVED).warnings());
        var crowded = crowd(KnowledgeLedger.MAX_OBSERVED + 5);
        assertEquals(List.of("CROWDED_LOCATION"), codes(crowded));
        assertTrue(crowded.warnings().getFirst().message().contains("harbor"), crowded.warnings().getFirst().message());
    }

    /** A name longer than a campaign stores compiles with one located warning, because the campaign cuts it. */
    @Test
    void warnsAboutANameThatWillBeCut() {
        String longest = "K".repeat(PackCompiler.NPC_NAME_MAX);
        assertEquals(List.of(), compile("npcs.json", "\"name\":\"Keeper\"", "\"name\":\"" + longest + "\"").warnings());
        var cut = compile("npcs.json", "\"name\":\"Keeper\"", "\"name\":\"" + longest + "K\"");
        assertEquals(List.of("LONG_NPC_NAME"), codes(cut));
        assertEquals("npcs.json", cut.warnings().getFirst().location().file());
    }

    /**
     * The label a player uses until it learns a name is one more public text, bounded like a name. A public text of the same NPC
     * that contains the name is a warning, one for each text; the name of an NPC without a label is public anyway.
     */
    @Test
    void warnsAboutAPublicTextThatGivesTheNameAway() {
        String label = "\"knownAs\":\"Woman at the pier\",";
        var quiet = new PackCompiler().compile(parse(withNpcRules(label, "")));
        assertEquals(List.of(), quiet.warnings());
        assertEquals("Woman at the pier", quiet.localization().resolve("keeper", "/knownAs", "en").text());
        assertEquals("public", quiet.localization().resolve("keeper", "/knownAs", "en").visibility());
        assertEquals("SCHEMA", failure(withNpcRules("\"knownAs\":\"\",", "")));
        assertEquals("SCHEMA", failure(withNpcRules("\"knownAs\":\"" + "k".repeat(PackCompiler.NPC_NAME_MAX + 1) + "\",", "")));

        String told = "\"voice\":{\"lines\":[{\"id\":\"greeting\",\"text\":\"Keeper, that is me.\"}]},";
        assertEquals(List.of(), codes(new PackCompiler().compile(parse(withNpcRules(told, "")))));
        assertEquals(List.of("NAME_GIVEN_AWAY"), codes(new PackCompiler().compile(parse(withNpcRules(label + told, "")))));
        String asked = "\"facts\":[{\"id\":\"oil\",\"text\":\"Keeper sold the oil.\"}],\"topics\":[{\"id\":\"lamp\","
                + "\"ask\":\"Is Keeper asleep?\",\"reveals\":[{\"fact\":\"oil\"}]}],";
        assertEquals(List.of("NAME_GIVEN_AWAY"), codes(new PackCompiler().compile(parse(withNpcRules(label + asked, "")))));
        // What the person tells is told after the name, so it can contain it.
        assertEquals(List.of(), codes(new PackCompiler().compile(parse(withNpcRules(label + asked.replace("Is Keeper asleep?",
                "Is anybody awake?"), "")))));
        var labelled = new PackCompiler().compile(parse(withNpcRules("\"knownAs\":\"Old Keeper\",", "")));
        assertEquals(List.of("NAME_GIVEN_AWAY"), codes(labelled));
        assertTrue(labelled.warnings().getFirst().location().pointer().endsWith("/knownAs"),
                labelled.warnings().getFirst().location().toString());
    }

    /** Codes of a pack's warnings, in the compiler's order. */
    private static List<String> codes(CompiledPack pack) {
        return pack.warnings().stream().map(PackWarning::code).toList();
    }

    /** The reference pack with exactly this many NPCs, all at the harbor. */
    private static CompiledPack crowd(int size) {
        var files = sources();
        files.put("npcs.json", envelope(java.util.stream.IntStream.range(0, size).mapToObj(index -> "{\"id\":\"npc" + index
                + "\",\"kind\":\"npc\",\"data\":{\"name\":\"Npc " + index + "\",\"role\":\"Docker\",\"location\":\"harbor\"}}")
                .collect(java.util.stream.Collectors.joining(","))));
        return new PackCompiler().compile(parse(files));
    }
}
