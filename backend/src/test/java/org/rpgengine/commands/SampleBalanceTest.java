package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.CombatAbility;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackStaging;
import org.rpgengine.inventory.MerchantRules;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.ChallengeRewards;
import org.rpgengine.progression.EncounterLoot;
import org.rpgengine.progression.ProgressionRules;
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

    /** The opponents of both samples fit the threat tier they are declared as (P22.16-C). */
    @Test
    void theOpponentsFitTheirTier() throws Exception {
        for (String folder : List.of("/sample-adventure", "/sample-adventure-2")) {
            assertEquals(List.of(), compile(folder).warnings().stream()
                    .filter(warning -> warning.code().equals("OPPONENT_OFF_TIER")).toList(), folder);
        }
    }

    /**
     * The fantasy sample shows growth, loot and a shop (P13.6-H): the fight and both quests are worth 35 experience, together just
     * above the 100 of level two; the raider leaves its cudgel; and one resident sells tea and a cloak for the marks a new
     * character starts with.
     */
    @Test
    void theFordSampleDeclaresGrowthLootAndAShop() throws Exception {
        var catalog = CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(compile("/sample-adventure")));
        var progression = catalog.progression();
        assertEquals(Map.of("sample:lantern-ford", new ProgressionRules.Growth(Advancement.Profile.DEFAULT, "vigor", null,
                Set.of("fieldwork", "bladework"), Set.of("second-wind"))), progression.growth());
        var major = ChallengeRewards.Magnitude.MAJOR;
        assertEquals(Map.of("ford-ambush", new ChallengeRewards.Source("ford-ambush", major)), progression.challenges());
        assertEquals(Map.of("ford-ambush", List.of(new EncounterLoot.Holding("raider-cudgel", "raider", "cudgel", 1, true))),
                progression.holdings());
        assertEquals(new ProgressionRules.QuestReward(major, null), progression.quest("crossing", "crossed"));
        assertEquals(new ProgressionRules.QuestReward(major, null), progression.quest("camp-watch", "kept"));
        assertEquals(2, Advancement.Profile.DEFAULT.levelFor(3L * major.xp()));
        assertEquals(Map.of("odd-peddler", new MerchantRules("ford-mark", 1, 999, 120, 50)), catalog.merchants());
    }

    /**
     * The fantasy sample lives by its own days (P22.10-E): it begins at dusk, the lanterns go on the water on the next evening, each kind
     * of work has a limit and pays little, and the reed cutter meets whoever asked about his work.
     */
    @Test
    void theFordSampleDeclaresItsDaysItsWorkAndAMeeting() throws Exception {
        var catalog = CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(compile("/sample-adventure")));
        var calendar = catalog.calendar();
        assertEquals(66_600, calendar.start());
        assertEquals(List.of("dusk", "rope-day"), List.of(calendar.part(calendar.start()).id(), calendar.weekday(calendar.start()).id()));
        var lanterns = calendar.ahead(calendar.start()).getFirst();
        assertEquals(List.of("floating-lanterns", 151_200L, "ford-camp", "dusk", "lantern-day"), List.of(lanterns.id(), lanterns.at(),
                lanterns.place(), calendar.part(lanterns.at()).id(), calendar.weekday(lanterns.at()).id()));

        var daily = new Activities.Limit(1, Activities.Every.DAY);
        assertEquals(Map.of("mend-rope", daily, "pick-ember-leaves", daily, "float-lantern",
                new Activities.Limit(1, Activities.Every.CAMPAIGN)), catalog.activities().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, activity -> activity.getValue().limit())));
        assertEquals(Map.of("vigor", 2), catalog.activities().get("mend-rope").contract().costs());
        assertEquals(Map.of("vigor", 1), catalog.activities().get("pick-ember-leaves").contract().costs());
        var afloat = catalog.activities().get("float-lantern");
        assertEquals(Map.of("ford-mark", 1), afloat.items());
        assertFalse(afloat.hours().open(calendar.start()), "a lantern is set on the water on a Lantern Day");
        assertTrue(afloat.hours().open(lanterns.at()));

        assertEquals(Set.of("reed-cutter"), catalog.meetings().keySet());
        var meeting = catalog.meetings().get("reed-cutter").getFirst();
        assertEquals("ford-camp", meeting.location());
        assertEquals(List.of(2L, 3L, 4L, 5L, 6L, 7L, 8L), Meetings.slots(meeting.hours(), calendar.start()).stream()
                .map(Meetings.Slot::day).toList(), "every evening of the next week");
        assertNotNull(meeting.when());
    }

    /**
     * The fantasy sample asks one question and has two endings of one route (P22.11-D). Every way out of the question leads to one of them,
     * and only one answer costs anything.
     */
    @Test
    void theFordSampleDeclaresAQuestionAndTwoEndings() throws Exception {
        var moments = CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(compile("/sample-adventure"))).moments();
        assertEquals(Set.of("evening-lamp", "lamp-offer", "light-kept", "other-bank"), moments.keySet());
        var offer = moments.get("lamp-offer");
        assertEquals(List.of("take", "oil", "decline"), offer.choices().stream().map(Moments.Choice::id).toList());
        assertEquals(List.of(Map.of(), Map.of("ford-mark", 4), Map.of()), offer.choices().stream().map(Moments.Choice::items).toList());
        assertEquals(List.of(3, 5), List.of(offer.offers(), offer.exchanges()));
        assertEquals(Set.of("ferry-keeper"), offer.with());
        assertFalse(offer.otherwise().isEmpty());
        assertEquals(Set.of("light-kept", "other-bank"), moments.entrySet().stream().filter(moment -> moment.getValue().ending() != null)
                .map(Map.Entry::getKey).collect(Collectors.toSet()));
        assertEquals(List.of("ford", "ford"), List.of(moments.get("light-kept").ending().route(),
                moments.get("other-bank").ending().route()));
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
