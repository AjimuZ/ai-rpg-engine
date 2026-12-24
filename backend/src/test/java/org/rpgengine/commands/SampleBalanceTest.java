package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.CombatAbility;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackStaging;
import org.rpgengine.rules.RestRules;

/**
 * The balance both bundled samples declare in pack data (P22.1, docs/37 section 13): a Health pool of 12, one recovery ability
 * that also works in a fight, a rest at a place on the other side, and combat roles shared by both attributes. No database.
 */
class SampleBalanceTest {
    /** Construct a stateless fixture. */
    SampleBalanceTest() {
    }

    /** The fantasy sample: Catch Breath heals two in a fight, and the far bank offers a rest. */
    @Test
    void theFordSampleDeclaresItsPoolRecoveryAndRest() throws Exception {
        var pack = compile("/sample-adventure");
        verify(pack, "vigor", "steady", "far-bank", "dry-path-fire",
                Map.of("force", "might", "finesse", "awareness", "insight", "awareness", "resolve", "might"));
    }

    /**
     * The cyberpunk sample and its test copy declare the same with their own vocabulary. Its roles no longer leave Tech out of
     * the attack, Guard and initiative values, and the rest has an Italian name.
     */
    @Test
    void theAlleySampleDeclaresTheSameWithItsOwnVocabulary() throws Exception {
        for (String folder : List.of("/sample-adventure-2", "/packs/cyberpunk-neon-alley")) {
            var pack = compile(folder);
            verify(pack, "integrity", "stim-patch", "data-dock", "rack-nap",
                    Map.of("force", "reflex", "finesse", "tech", "insight", "reflex", "resolve", "tech"));
            var name = pack.localization().resolve("rules.rest", "/policies/rack-nap/name", "it");
            assertEquals(List.of("Un sonnellino tra i rack", "it", false), List.of(name.text(), name.locale(), name.fallback()),
                    folder);
        }
    }

    /** The bundled second sample and its test copy keep the same rules, so a test of one speaks for the other. */
    @Test
    void theTestCopyKeepsTheBundledRules() throws Exception {
        var bundled = files("/sample-adventure-2");
        var copy = files("/packs/cyberpunk-neon-alley");
        for (String file : List.of("rules.json", "abilities.json", "locations.json", "locales/it.json")) {
            assertArrayEquals(bundled.get(file), copy.get(file), file);
        }
    }

    /** One pool of 12, one self heal of 2 for one point every third round, and one tagged place whose rest restores 6 of it. */
    private static void verify(CompiledPack pack, String health, String ability, String place, String rest,
            Map<String, String> roles) {
        var catalog = CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(pack));
        String id = pack.parsed().manifest().id();
        var resources = (List<?>) pack.byId().get("rules.resources").data().get("resources");
        assertEquals(List.of(health, "12"), List.of(((Map<?, ?>) resources.getFirst()).get("id"),
                String.valueOf(((Map<?, ?>) resources.getFirst()).get("max"))));
        assertEquals(1, resources.size());
        var profile = catalog.combat().profiles().get(id);
        assertEquals(health, profile.health());
        assertEquals(roles, profile.roles());
        var heal = new CombatAbility.Operation(CombatAbility.Kind.HEAL, 0, 0, null, 2, 0, null, false);
        assertEquals(Map.of(ability, new CombatAbility(ability, 1, CombatAbility.Limit.NONE, 2, 0,
                CombatAbility.Targets.SELF, 1, 0, List.of(heal))), catalog.combat().abilities());
        assertEquals(Map.of(rest, new RestRules.Policy(id, 240, "shelter", 0, Map.of(health, 6), List.of())), catalog.rests());
        assertEquals(List.of(place), catalog.locations().entrySet().stream()
                .filter(location -> location.getValue().tags().contains("shelter")).map(Map.Entry::getKey).toList());
    }

    /** Compile one pack folder of the test classpath. */
    private static CompiledPack compile(String folder) throws Exception {
        return new PackCompiler().compile(new PackParser().parse(files(folder)));
    }

    /** Read one pack folder through the staging every import uses. */
    private static Map<String, byte[]> files(String folder) throws Exception {
        return new PackStaging(PackStaging.Limits.standard())
                .directory(Path.of(SampleBalanceTest.class.getResource(folder).toURI())).files();
    }
}
