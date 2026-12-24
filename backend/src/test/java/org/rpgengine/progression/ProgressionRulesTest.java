package org.rpgengine.progression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.rpgengine.characters.CharacterRuleCatalog;
import org.rpgengine.combat.EncounterOutcome;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.progression.ChallengeRewards.Magnitude;
import org.rpgengine.progression.ChallengeRewards.Source;
import org.rpgengine.progression.EncounterLoot.Holding;

/**
 * Projection of a pinned closure's progression declarations (P13.6-A): growth profiles, reward sources, carried lots and
 * quest experience, with the canonical identities that settlement keys and stored references use.
 */
class ProgressionRulesTest {
    private static final Source RING_FIGHT = new Source("ring-fight", Magnitude.STANDARD);

    /** Construct a stateless fixture. */
    ProgressionRulesTest() {
    }

    /** Every declaration of the fixture is read, and absent numbers and policies take the engine's defaults. */
    @Test
    void projectsWhatThePackDeclares() throws Exception {
        var rules = ProgressionRules.from(CampaignPackSnapshot.local(compile(EncounterPack.progression())));
        assertEquals(Map.of("sample:armory-growth", new ProgressionRules.Growth(Advancement.Profile.DEFAULT, "vigor", "grit",
                Set.of("fieldwork", "bladework"), Set.of("riposte", "master-riposte"))), rules.growth());
        assertEquals(Map.of("close-rush", RING_FIGHT,
                "parley-ground", new Source("parley", Magnitude.MINOR),
                "ridge-retreat", new Source("ridge", Magnitude.MINOR, EnumSet.of(EncounterOutcome.Kind.ESCAPE), List.of())),
                rules.challenges());
        assertEquals(Map.of("close-rush", List.of(new Holding("dummy-purse", "dummy", "coin", 7, false),
                new Holding("dummy-blade", "dummy", "greatsword", 1, true))), rules.holdings());
        assertEquals(new ProgressionRules.QuestReward(Magnitude.MAJOR, null), rules.quest("survey", "surveyed"));
        assertEquals(new ProgressionRules.QuestReward(Magnitude.MINOR, RING_FIGHT), rules.quest("ring-errand", "returned"));
        assertNull(rules.quest("survey", "returned"));
    }

    /** A dependency's templates, challenges, items, skills and quests carry its pack ID; its lot IDs stay local. */
    @Test
    void qualifiesWhatADependencyDeclares() throws Exception {
        var root = compile(EncounterPack.files());
        var dependency = compile(EncounterPack.progression());
        String pack = "sample:armory-growth";
        var rules = ProgressionRules.from(new CampaignPackSnapshot(root, Map.of("sample:armory", root, pack, dependency)));
        assertEquals(Set.of(pack), rules.growth().keySet());
        assertEquals(Set.of(pack + "#fieldwork", pack + "#bladework"), rules.growth().get(pack).skills());
        assertEquals(Set.of(pack + "#riposte", pack + "#master-riposte"), rules.growth().get(pack).abilities());
        assertNull(rules.challenges().get("close-rush"));
        assertEquals("challenge:" + pack + "#ring-fight", rules.challenges().get(pack + "#close-rush").key());
        assertEquals(List.of(new Holding("dummy-purse", "dummy", pack + "#coin", 7, false),
                new Holding("dummy-blade", "dummy", pack + "#greatsword", 1, true)), rules.holdings().get(pack + "#close-rush"));
        assertNull(rules.quest("ring-errand", "returned"));
        assertEquals(rules.challenges().get(pack + "#close-rush"), rules.quest(pack + "#ring-errand", "returned").challenge());
    }

    /** A closure that declares none of this projects to the empty rules, and its actors have no purchase rules. */
    @Test
    void aPackWithoutDeclarationsHasNoProgression() throws Exception {
        var snapshot = CampaignPackSnapshot.local(compile(EncounterPack.files()));
        var rules = ProgressionRules.from(snapshot);
        assertEquals(ProgressionRules.NONE, rules);
        assertNull(rules.rules("sample:armory", CharacterRuleCatalog.from(snapshot)));
    }

    /** Purchases are offered only for the pack's skills and the abilities its profile lists, never for the others. */
    @Test
    void purchaseRulesOfferOnlyWhatTheProfileLists() throws Exception {
        var snapshot = CampaignPackSnapshot.local(compile(EncounterPack.progression()));
        var catalog = CharacterRuleCatalog.from(snapshot);
        var rules = ProgressionRules.from(snapshot);
        var offered = rules.rules("sample:armory-growth", catalog);
        assertNotNull(offered);
        assertEquals(Advancement.Profile.DEFAULT, offered.profile());
        assertEquals(Set.of("awareness", "might", "resolve"), offered.attributes().keySet());
        assertEquals(Set.of("fieldwork", "bladework"), offered.skills().keySet());
        assertEquals(Set.of("riposte", "master-riposte"), offered.abilities().keySet());
        assertNull(rules.rules(null, catalog));
        assertNull(rules.rules("sample:other", catalog));
    }

    private static CompiledPack compile(Map<String, byte[]> files) {
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
