package org.rpgengine.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.SocialFacts;

/**
 * P11.1 pack contract: the {@code combat} rule and {@code encounter} definitions, with the declared social and scene
 * actions of P11.2 and the attacks and item combat data of P11.3. Each case breaks one fact of the
 * valid fixture, so a diagnostic cannot be explained by a second defect. Supported customization (parameter values
 * inside their bounds) compiles; a different scheduler or spatial model, an unknown parameter or an incoherent
 * encounter is a located error.
 */
class CombatPackTest {
    /** Construct a stateless fixture. */
    CombatPackTest() {
    }

    /** Both the default and the customized fixture compile, and encounter names are localizable public text. */
    @Test
    void acceptsTheFixtures() throws Exception {
        var compiled = compile(EncounterPack.files());
        assertTrue(compiled.definitions().stream().anyMatch(definition -> definition.kind().equals("encounter")));
        compile(EncounterPack.tuned());
        // Rule order does not matter: the combat rule is checked after the attributes and resources it maps.
        var files = text(EncounterPack.files());
        String rules = files.get("rules.json");
        String combat = EncounterPack.COMBAT_RULE;
        files.put("rules.json", rules.replace("," + combat, "").replace("\"definitions\":[",
                "\"definitions\":[" + combat + ","));
        compile(bytes(files));
    }

    /** Only the one kernel can be named; other schedulers and spaces are engine extensions. */
    @Test
    void refusesAnotherKernel() {
        rejects("SCHEMA", "rules.json", "\"scheduler\":\"initiative-rounds\"", "\"scheduler\":\"realtime\"", true);
        rejects("SCHEMA", "rules.json", "\"space\":\"zones\"", "\"space\":\"grid\"", true);
        var unknown = rejects("SCHEMA", "rules.json", "\"guardBase\":11", "\"guardBase\":11,\"reactionDepth\":2", true);
        assertTrue(unknown.location().pointer().endsWith("/values/reactionDepth"), unknown.location().pointer());
    }

    /** Parameters stay in their bounds and satisfy the cross-parameter invariants. */
    @Test
    void refusesOutOfBoundParameters() {
        rejects("SCHEMA", "rules.json", "\"actionPoints\":4", "\"actionPoints\":7", true);
        rejects("SCHEMA", "rules.json", "\"roundSeconds\":6", "\"roundSeconds\":0", true);
        var conflict = rejects("CONSTRAINT_CONFLICT", "rules.json", "\"strikeCost\":3", "\"strikeCost\":5", true);
        assertTrue(conflict.getMessage().contains("strikeCost"), conflict.getMessage());
    }

    /** The role mapping names attributes, Health and Focus name resources, and a pack has one combat rule. */
    @Test
    void refusesBrokenMappings() {
        rejects("REFERENCE_UNKNOWN", "rules.json", "\"insight\":\"awareness\",\"resolve\":\"might\"},\"health\":\"vigor\"}}",
                "\"insight\":\"wits\",\"resolve\":\"might\"},\"health\":\"vigor\"}}", false);
        rejects("SCHEMA", "rules.json", "\"finesse\":\"awareness\",\"insight\"", "\"insight\"", false);
        rejects("REFERENCE_UNKNOWN", "rules.json", "\"health\":\"vigor\"}}", "\"health\":\"blood\"}}", false);
        rejects("DUPLICATE", "rules.json", "\"health\":\"vigor\"}}", "\"health\":\"vigor\",\"focus\":\"vigor\"}}", false);
        rejects("DUPLICATE", "rules.json", EncounterPack.COMBAT_RULE,
                EncounterPack.COMBAT_RULE + "," + EncounterPack.COMBAT_RULE.replace("rules.combat", "rules.combat2"), false);
    }

    /**
     * A role may only map an attribute whose whole declared range fits the supported role range, so a character at
     * the attribute's maximum can still enter and roll initiative; an attribute no role maps keeps its own range.
     */
    @Test
    void refusesARoleAttributeBeyondTheSupportedRange() throws Exception {
        var beyond = assertThrows(PackException.class, () -> compile(withNerve(7, "\"resolve\":\"nerve\"")));
        assertEquals("CONSTRAINT_CONFLICT", beyond.code(), beyond.getMessage());
        assertTrue(beyond.location().pointer().endsWith("/roles/resolve"), beyond.location().pointer());
        compile(withNerve(6, "\"resolve\":\"nerve\""));
        compile(withNerve(20, "\"resolve\":\"might\""));
    }

    /** An encounter needs its pack's combat rule. */
    @Test
    void refusesEncountersWithoutAProfile() throws Exception {
        var files = text(EncounterPack.files());
        files.put("rules.json", files.get("rules.json").replace("," + EncounterPack.COMBAT_RULE, ""));
        var error = assertThrows(PackException.class, () -> compile(bytes(files)));
        assertEquals("CONSTRAINT_CONFLICT", error.code(), error.getMessage());
    }

    /** Zone references, edges and the connected space are checked with located diagnostics. */
    @Test
    void refusesIncoherentZones() {
        rejects("REFERENCE_UNKNOWN", "encounters.json", "{\"from\":\"entry\",\"to\":\"yard\"}",
                "{\"from\":\"entry\",\"to\":\"barn\"}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "{\"from\":\"entry\",\"to\":\"yard\"}",
                "{\"from\":\"entry\",\"to\":\"entry\"}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "{\"from\":\"entry\",\"to\":\"yard\"}",
                "{\"from\":\"yard\",\"to\":\"escape-route\"}", false);
        var island = rejects("CONSTRAINT_CONFLICT", "encounters.json", "{\"id\":\"stones\",\"name\":\"Stones\"}",
                "{\"id\":\"stones\",\"name\":\"Stones\"},{\"id\":\"cave\",\"name\":\"Cave\"}", false);
        assertTrue(island.getMessage().contains("cave"), island.getMessage());
        rejects("DUPLICATE", "encounters.json", "{\"id\":\"yard\",\"name\":\"Yard\"", "{\"id\":\"entry\",\"name\":\"Yard\"",
                false);
        rejects("SCHEMA", "encounters.json", "\"cover\":\"partial\"", "\"cover\":\"walls\"", false);
        rejects("REFERENCE_UNKNOWN", "encounters.json", "\"playerZone\":\"entry\"", "\"playerZone\":\"porch\"", false);
    }

    /** Escape and objective zones must be reachable along unblocked edges and differ from the start. */
    @Test
    void refusesInfeasibleEscapeAndObjectives() {
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "\"escapeZones\":[\"escape-route\"]", "\"escapeZones\":[\"entry\"]",
                false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json",
                "{\"from\":\"entry\",\"to\":\"escape-route\",\"difficult\":true},{\"from\":\"yard\",\"to\":\"escape-route\"}",
                "{\"from\":\"entry\",\"to\":\"escape-route\",\"blocked\":true},{\"from\":\"yard\",\"to\":\"escape-route\","
                        + "\"blocked\":true}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "\"playerZone\":\"entry\",\"escapeZones\":[\"escape-route\"],",
                "\"playerZone\":\"entry\",", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "{\"id\":\"reach-stones\",\"kind\":\"reachZone\",\"zone\":\"stones\"}",
                "{\"id\":\"reach-stones\",\"kind\":\"reachZone\",\"zone\":\"clearing\"}", false);
        rejects("SCHEMA", "encounters.json", "{\"id\":\"hold\",\"kind\":\"survive\",\"rounds\":3}",
                "{\"id\":\"hold\",\"kind\":\"survive\",\"rounds\":31}", false);
        rejects("SCHEMA", "encounters.json", "{\"id\":\"hold\",\"kind\":\"survive\",\"rounds\":3}",
                "{\"id\":\"hold\",\"kind\":\"survive\",\"rounds\":3,\"zone\":\"gate\"}", false);
        rejects("REFERENCE_UNKNOWN", "encounters.json", "\"kind\":\"protect\",\"participant\":\"keeper\"",
                "\"kind\":\"protect\",\"participant\":\"smuggler\"", false);
        rejects("DUPLICATE", "encounters.json", "{\"id\":\"slip-away\"", "{\"id\":\"drive-off\"", false);
    }

    /** Participants: bounded statistics, a reserved player ID, at least one hostile and a bounded hostile count. */
    @Test
    void refusesBrokenRosters() {
        rejects("SCHEMA", "encounters.json", "\"stats\":{\"health\":14,", "\"stats\":{\"health\":0,", false);
        rejects("SCHEMA", "encounters.json", "\"armor\":1,", "\"armor\":5,", false);
        rejects("SCHEMA", "encounters.json", "\"force\":1,\"finesse\":1", "\"force\":7,\"finesse\":1", false);
        rejects("SCHEMA", "encounters.json", "{\"id\":\"raider\",", "{\"id\":\"player\",", false);
        rejects("REFERENCE_KIND", "encounters.json", "\"npc\":\"warden\"", "\"npc\":\"kit\"", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "\"side\":\"hostile\",\"zone\":\"stones\"",
                "\"side\":\"ally\",\"zone\":\"stones\"", false);
        String wolf = "{\"id\":\"wolf\",\"name\":\"Wolf\",\"side\":\"hostile\",\"zone\":\"stones\",\"threat\":\"minor\","
                + "\"stats\":{\"health\":9,\"guard\":11,\"resistance\":9,\"force\":2,\"finesse\":2}}";
        // The grove party is the player and the hound: four hostiles fit, a fifth does not.
        String five = wolf + "," + wolf.replace("wolf", "wolf2") + "," + wolf.replace("wolf", "wolf3") + ","
                + wolf.replace("wolf", "wolf4");
        var pack = rejects("CONSTRAINT_CONFLICT", "encounters.json", wolf, five + "," + wolf.replace("wolf", "wolf5"), false);
        assertTrue(pack.getMessage().contains("party size"), pack.getMessage());
        rejects("SCHEMA", "encounters.json", "\"cover\":\"partial\",\"capacity\":4",
                "\"cover\":\"partial\",\"capacity\":0", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "{\"id\":\"gate\",\"name\":\"Gate\"}",
                "{\"id\":\"gate\",\"name\":\"Gate\",\"capacity\":1}", false);
        rejects("SCHEMA", "encounters.json", "\"opening\":\"first\"", "\"opening\":\"ambush\"", false);
        // P11.5: the disengagement policy at the round cap is a closed choice; nothing else can follow the cap.
        rejects("SCHEMA", "encounters.json", "\"opening\":\"first\"", "\"opening\":\"first\",\"disengagement\":\"retreat\"", false);
        rejects("SCHEMA", "encounters.json", "\"opening\":\"first\"", "\"opening\":\"first\",\"disengagement\":\"defeat\"", false);
    }

    /**
     * Declared social and scene actions (P11.2): a closed kind and intent vocabulary, a recipient policy, a cost of at
     * least one point that fits one activation, and for a scene action a declared zone and a passage that joins two
     * zones by a declared edge.
     */
    @Test
    void refusesBrokenActions() throws Exception {
        rejects("SCHEMA", "encounters.json", "\"intent\":\"intimidate\"}", "\"intent\":\"intimidate\",\"cost\":0}", false);
        rejects("SCHEMA", "encounters.json", "\"intent\":\"intimidate\"}", "\"intent\":\"intimidate\",\"cost\":4}", false);
        rejects("SCHEMA", "encounters.json", "\"kind\":\"social\",\"intent\":\"intimidate\"",
                "\"kind\":\"magic\",\"intent\":\"intimidate\"", false);
        rejects("SCHEMA", "encounters.json", "\"intent\":\"intimidate\"", "\"intent\":\"charm\"", false);
        rejects("SCHEMA", "encounters.json", "\"kind\":\"social\",\"intent\":\"intimidate\"}", "\"kind\":\"social\"}", false);
        rejects("SCHEMA", "encounters.json", "\"recipients\":\"ally\"", "\"recipients\":\"enemy\"", false);
        rejects("REFERENCE_UNKNOWN", "encounters.json", "\"kind\":\"scene\",\"zone\":\"yard\"",
                "\"kind\":\"scene\",\"zone\":\"barn\"", false);
        var unjoined = rejects("REFERENCE_UNKNOWN", "encounters.json", "\"passage\":{\"from\":\"booth\",\"to\":\"gate\"",
                "\"passage\":{\"from\":\"booth\",\"to\":\"booth\"", false);
        assertTrue(unjoined.location().pointer().endsWith("/passage"), unjoined.location().pointer());
        rejects("SCHEMA", "encounters.json", "\"to\":\"gate\",\"blocked\":false}", "\"to\":\"gate\"}", false);
        rejects("SCHEMA", "encounters.json", "\"kind\":\"scene\",\"zone\":\"gate\",",
                "\"kind\":\"scene\",\"zone\":\"gate\",\"intent\":\"negotiate\",", false);
        rejects("SCHEMA", "encounters.json", "\"zone\":\"gate\",\"passage\":{\"from\":\"booth\",\"to\":\"gate\",\"blocked\":false}",
                "\"zone\":\"gate\"", false);
        rejects("DUPLICATE", "encounters.json", "{\"id\":\"ask-keeper\"", "{\"id\":\"demand-passage\"", false);
        // A customized profile with four action points admits a four-point action.
        var files = text(EncounterPack.tuned());
        files.put("encounters.json", files.get("encounters.json").replace("\"cost\":2}", "\"cost\":4}"));
        assertTrue(files.get("encounters.json").contains("\"cost\":4"));
        compile(bytes(files));
    }

    /**
     * A negotiation's check and terms are closed and bounded: only a negotiation addressing hostiles proposes terms, a
     * counteroffer answers them and differs from them, accepting fits one activation but may be free, and a check names a role
     * and a real skill. A pack declaring them all compiles, and its terms are localizable public text.
     */
    @Test
    void refusesBrokenNegotiations() throws Exception {
        String plain = "\"intent\":\"negotiate\"}";
        String terms = "\"terms\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"truce\"}";
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"charm\"}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"difficulty\":41}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"difficulty\":-1}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"dice\":3}}", false);
        rejects("REFERENCE_UNKNOWN", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"skill\":\"charm\"}}", false);
        rejects("REFERENCE_KIND", "encounters.json", plain, "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"skill\":\"sword\"}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"id\":\"pass\",\"kind\":\"truce\"}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"name\":\"Pass\",\"kind\":\"truce\"}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"peace\"}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"truce\",\"cost\":4}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"truce\",\"cost\":-1}}", false);
        rejects("SCHEMA", "encounters.json", plain, "\"intent\":\"negotiate\",\"terms\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"truce\",\"gold\":5}}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", "\"intent\":\"intimidate\"}", "\"intent\":\"intimidate\"," + terms + "}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", plain, "\"intent\":\"negotiate\",\"recipients\":\"any\"," + terms + "}", false);
        rejects("CONSTRAINT_CONFLICT", "encounters.json", plain, "\"intent\":\"negotiate\",\"counteroffer\":{\"id\":\"pass\",\"name\":\"Pass\",\"kind\":\"truce\"}}", false);
        rejects("DUPLICATE", "encounters.json", plain, "\"intent\":\"negotiate\"," + terms + ",\"counteroffer\":{\"id\":\"pass\",\"name\":\"Toll\",\"kind\":\"truce\"}}", false);
        rejects("SCHEMA", "encounters.json", "\"kind\":\"scene\",\"zone\":\"gate\",", "\"kind\":\"scene\",\"zone\":\"gate\",\"check\":{\"attribute\":\"insight\"},", false);
        rejects("SCHEMA", "encounters.json", "\"kind\":\"scene\",\"zone\":\"gate\",", "\"kind\":\"scene\",\"zone\":\"gate\"," + terms + ",", false);

        var files = text(EncounterPack.files());
        files.put("encounters.json", files.get("encounters.json").replace("\n", "").replaceAll(" {2,}", "").replace(plain,
                "\"intent\":\"negotiate\",\"check\":{\"attribute\":\"insight\",\"skill\":\"bladework\",\"difficulty\":40}," + terms
                        + ",\"counteroffer\":{\"id\":\"toll\",\"name\":\"Toll\",\"description\":\"Pay.\",\"kind\":\"playerSurrenders\",\"cost\":3}}"));
        var localization = compile(bytes(files)).localization();
        assertEquals("Pass", localization.resolve("toll-parley", "/actions/demand-passage/terms/name", "en").text());
        assertEquals("Toll", localization.resolve("toll-parley", "/actions/demand-passage/counteroffer/name", "en").text());
        assertEquals("Pay.", localization.resolve("toll-parley", "/actions/demand-passage/counteroffer/description", "en").text());
        assertTrue(EncounterPack.rules(EncounterPack.tactics()).templates().get("parley-ground").actions().stream()
                .anyMatch(action -> action.counteroffer() != null), "and the fixture's reach the projected template");
    }

    /** Template attacks are closed and bounded: dice, sides, range against the profile, unique IDs. */
    @Test
    void refusesBrokenTemplateAttacks() {
        String cudgel = "\"attacks\":[{\"id\":\"cudgel\",\"attribute\":\"force\",\"skill\":1,\"strongHit\":false,\"damage\":{\"count\":1,\"sides\":6}}]";
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"count\":1", "\"count\":5"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"sides\":6", "\"sides\":1"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"sides\":6", "\"sides\":21"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"sides\":6", "\"sides\":6,\"flat\":21"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"sides\":6", "\"sides\":6,\"flat\":-6"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"sides\":6", "\"sides\":6,\"attribute\":\"luck\""), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"attribute\":\"force\"", "\"attribute\":\"might\""), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"skill\":1", "\"skill\":11"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"skill\":1", "\"skill\":1,\"range\":3"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"skill\":1", "\"skill\":1,\"penetration\":11"), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"skill\":1", "\"skill\":1,\"defense\":\"luck\""), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace("\"skill\":1", "\"skill\":1,\"ammunition\":\"arrows\""), false);
        rejects("SCHEMA", "encounters.json", cudgel, cudgel.replace(",\"damage\":{\"count\":1,\"sides\":6}", ""), false);
        String twin = cudgel.replace("]", "," + cudgel.substring(cudgel.indexOf('{'), cudgel.lastIndexOf(']')) + "]");
        rejects("DUPLICATE", "encounters.json", cudgel, twin, false);
    }

    /**
     * The combat form of a condition is closed and bounded (P11.4): stacking modes and caps, a declared clock, modifiers,
     * prevention and ticks at a named phase.
     */
    @Test
    void refusesBrokenConditionCombat() throws Exception {
        var valid = compile(bytes(text(EncounterPack.tactics())));
        org.junit.jupiter.api.Assertions.assertNotNull(valid);
        String poison = "\"stacking\":\"additive\",\"cap\":3";
        String clock = "\"duration\":{\"clock\":\"roundEnds\",\"count\":2}";
        String tick = "\"ticks\":[{\"phase\":\"roundEnd\",\"damage\":1}]";
        tactics("SCHEMA", "conditions.json", poison, poison.replace("\"additive\"", "\"sum\""));
        tactics("SCHEMA", "conditions.json", poison, poison.replace("\"cap\":3", "\"cap\":9"));
        tactics("CONSTRAINT_CONFLICT", "conditions.json", poison, poison.replace("\"additive\"", "\"strongest\""));
        tactics("SCHEMA", "conditions.json", clock, clock.replace("\"roundEnds\"", "\"weeks\""));
        tactics("SCHEMA", "conditions.json", clock, clock.replace(",\"count\":2", ""));
        tactics("SCHEMA", "conditions.json", clock, clock.replace("\"count\":2", "\"count\":-1"));
        tactics("SCHEMA", "conditions.json", tick, tick.replace("\"phase\":\"roundEnd\"", "\"phase\":\"midRound\""));
        tactics("SCHEMA", "conditions.json", tick, tick.replace("\"damage\":1", "\"damage\":1,\"heal\":1"));
        tactics("SCHEMA", "conditions.json", tick, tick.replace("\"damage\":1", "\"damage\":100"));
        tactics("SCHEMA", "conditions.json", tick, tick.replace("\"damage\":1", "\"apply\":\"stunned\""));
        tactics("SCHEMA", "conditions.json", "\"attack\":-2", "\"attack\":-5");
        tactics("SCHEMA", "conditions.json", "\"prevents\":[\"actions\"]", "\"prevents\":[\"turns\"]");
        tactics("DUPLICATE", "conditions.json", "\"prevents\":[\"actions\"]", "\"prevents\":[\"actions\",\"actions\"]");
        tactics("SCHEMA", "conditions.json", "\"absorption\":3", "\"absorption\":3,\"bonus\":1");
    }

    /** A combat ability cannot be free without a limit, and a reaction's effect must fit its trigger (P11.4). */
    @Test
    void refusesBrokenAbilityAndReactionCombat() {
        String steady = "\"cost\":1,\"focus\":1,\"cooldownRounds\":2";
        tactics("CONSTRAINT_CONFLICT", "abilities.json", steady, steady.replace("\"cost\":1", "\"cost\":0"));
        tactics("SCHEMA", "abilities.json", steady, steady.replace("\"cost\":1", "\"cost\":4"));
        tactics("SCHEMA", "abilities.json", steady, steady.replace("\"cooldownRounds\":2", "\"cooldownRounds\":31"));
        tactics("CONSTRAINT_CONFLICT", "abilities.json", steady, steady + ",\"maxTargets\":2");
        tactics("SCHEMA", "abilities.json", "\"operations\":[{\"type\":\"heal\"", "\"operations\":[{\"type\":\"revive\"");
        tactics("CONSTRAINT_CONFLICT", "abilities.json", "\"condition\":\"warded\"", "\"condition\":\"dazed\"");
        tactics("REFERENCE_UNKNOWN", "abilities.json", "\"condition\":\"warded\"", "\"condition\":\"nowhere\"");
        String dice = "\"operations\":[{\"type\":\"heal\",\"flat\":2,\"to\":\"self\"}]";
        String many = "\"operations\":[" + "{\"type\":\"heal\",\"dice\":{\"count\":4,\"sides\":4}},".repeat(4)
                + "{\"type\":\"heal\",\"dice\":{\"count\":1,\"sides\":4}}]";
        tactics("SCHEMA", "abilities.json", dice, many);
        String counter = "\"trigger\":\"hit\",\"effect\":{\"type\":\"counter\"}";
        tactics("CONSTRAINT_CONFLICT", "abilities.json", counter, counter.replace("\"hit\"", "\"attacked\""));
        tactics("CONSTRAINT_CONFLICT", "abilities.json", counter, "\"trigger\":\"hit\",\"effect\":{\"type\":\"guard\"}");
        tactics("CONSTRAINT_CONFLICT", "abilities.json", counter, "\"trigger\":\"damaged\",\"effect\":{\"type\":\"absorb\",\"amount\":2}");
        tactics("CONSTRAINT_CONFLICT", "abilities.json", counter, counter.replace("\"hit\"", "\"leavesZone\"") + ",\"protects\":\"ally\"");
        tactics("SCHEMA", "abilities.json", counter, counter.replace("\"hit\"", "\"seen\""));
        tactics("REFERENCE_UNKNOWN", "abilities.json", "\"type\":\"counter\"", "\"type\":\"counter\",\"attack\":\"sword\"");
        tactics("SCHEMA", "abilities.json", counter, counter + ",\"priority\":11");

        String snap = "\"effect\":{\"type\":\"counter\",\"attack\":\"fang\"}";
        tactics("REFERENCE_UNKNOWN", "encounters.json", snap, snap.replace("\"fang\"", "\"tooth\""));
        tactics("DUPLICATE", "encounters.json", "{\"id\":\"snap\"", "{\"id\":\"brace\"");
        tactics("SCHEMA", "encounters.json", "\"zone\":\"pit\",\"brace\":{\"mode\":\"off\"}", "\"zone\":\"pit\",\"brace\":{\"mode\":\"sometimes\"}");
        tactics("SCHEMA", "encounters.json", "\"zone\":\"pit\",\"brace\":{\"mode\":\"off\"}",
                "\"zone\":\"pit\",\"brace\":{\"mode\":\"healthAtMost\",\"value\":101}");
        tactics("CONSTRAINT_CONFLICT", "encounters.json", "\"condition\":\"poisoned\"", "\"condition\":\"dazed\"");
        tactics("SCHEMA", "encounters.json", "\"phase\":\"postDamage\"", "\"phase\":\"preRoll\"");
    }

    /** A Focus cost or predicate needs the combat rule's Focus resource, which the default fixture does not name. */
    @Test
    void refusesFocusWithoutAFocusResource() throws Exception {
        var files = text(EncounterPack.tactics());
        files.put("rules.json", files.get("rules.json").replace(",\"focus\":\"grit\"", ""));
        assertEquals("CONSTRAINT_CONFLICT", org.junit.jupiter.api.Assertions.assertThrows(PackException.class,
                () -> compile(bytes(files))).code());

        // With the ability's own cost gone the pack compiles, so each case below is refused for the use it adds.
        files.put("abilities.json", files.get("abilities.json").replace("\"focus\":1,", ""));
        org.junit.jupiter.api.Assertions.assertNotNull(compile(bytes(files)));
        for (var use : Map.of("{\"id\":\"snap\",", "{\"id\":\"snap\",\"focus\":1,",
                "\"zone\":\"pit\",\"brace\":{\"mode\":\"off\"}", "\"zone\":\"pit\",\"brace\":{\"mode\":\"focusAtLeast\",\"value\":1}").entrySet()) {
            var changed = new TreeMap<>(files);
            changed.put("encounters.json", changed.get("encounters.json").replace(use.getKey(), use.getValue()));
            assertEquals("CONSTRAINT_CONFLICT", org.junit.jupiter.api.Assertions.assertThrows(PackException.class,
                    () -> compile(bytes(changed)), use.getValue()).code());
        }
    }

    /** Apply a replacement to the {@link EncounterPack#tactics()} variant and expect one code. */
    private static void tactics(String code, String file, String from, String to) {
        try {
            var files = text(EncounterPack.tactics());
            org.junit.jupiter.api.Assertions.assertTrue(files.get(file).contains(from), from);
            files.put(file, files.get(file).replace(from, to));
            var failure = org.junit.jupiter.api.Assertions.assertThrows(PackException.class, () -> compile(bytes(files)), to);
            assertEquals(code, failure.code(), failure.getMessage());
        } catch (java.net.URISyntaxException broken) {
            throw new IllegalStateException(broken);
        }
    }

    /** Item combat data needs an equippable item and a combat rule, and stays inside the profile's caps. */
    @Test
    void refusesBrokenItemCombat() throws Exception {
        rejects("SCHEMA", "items.json", "\"combat\":{\"armor\":1}", "\"combat\":{\"armor\":5}", false);
        rejects("SCHEMA", "items.json", "\"combat\":{\"armor\":1}", "\"combat\":{\"guard\":4}", false);
        rejects("SCHEMA", "items.json", "\"combat\":{\"armor\":1}", "\"combat\":{\"bonus\":1}", false);
        rejects("REFERENCE_UNKNOWN", "items.json", "\"skill\":\"bladework\"", "\"skill\":\"juggling\"", false);
        rejects("REFERENCE_KIND", "items.json", "\"ammunition\":\"arrows\"", "\"ammunition\":\"bladework\"", false);
        // A potion cannot be worn, so it has no combat data to add.
        rejects("CONSTRAINT_CONFLICT", "items.json", "{\"name\":\"Potion\"", "{\"combat\":{\"armor\":1},\"name\":\"Potion\"", false);
        var files = text(EncounterPack.files());
        files.put("rules.json", files.get("rules.json").replace("," + EncounterPack.COMBAT_RULE, ""));
        files.put("encounters.json", "{\"schemaVersion\":1,\"definitions\":[]}");
        var missing = assertThrows(PackException.class, () -> compile(bytes(files)));
        assertEquals("CONSTRAINT_CONFLICT", missing.code());
    }

    /** A growth profile, encounter rewards, carried lots and quest experience compile together (P13.6-A). */
    @Test
    void acceptsProgression() throws Exception {
        assertTrue(compile(EncounterPack.progression()).definitions().stream()
                .anyMatch(definition -> definition.kind().equals("progression")));
        // Items need no experience: a hostile may carry lots in a pack without a profile.
        var files = text(EncounterPack.files());
        files.put("encounters.json", files.get("encounters.json").replace("{\"id\":\"raider\",",
                "{\"id\":\"raider\",\"carries\":[{\"id\":\"purse\",\"item\":\"coin\"}],"));
        compile(bytes(files));
    }

    /** One bounded profile per pack, over the pack's own combat rule and abilities. */
    @Test
    void refusesBrokenProgressionProfiles() throws Exception {
        String profile = "\"data\":{\"abilities\":[\"riposte\",\"master-riposte\"]}";
        progression("DUPLICATE", "progression.json", "\"definitions\":[",
                "\"definitions\":[{\"id\":\"other\",\"kind\":\"progression\",\"data\":{}},");
        for (String field : java.util.List.of("\"maxLevel\":1", "\"maxLevel\":101", "\"healthPerLevel\":11",
                "\"focusPerLevel\":-1", "\"abilityCost\":0", "\"xpPerLevel\":5")) {
            progression("SCHEMA", "progression.json", profile, "\"data\":{" + field + "}");
        }
        progression("REFERENCE_UNKNOWN", "progression.json", "\"master-riposte\"", "\"flight\"");
        progression("REFERENCE_KIND", "progression.json", "\"master-riposte\"", "\"bladework\"");
        progression("DUPLICATE", "progression.json", "\"master-riposte\"", "\"riposte\"");
        // Without a combat rule nothing names Health; the encounters go too, because they need the rule themselves.
        var files = text(EncounterPack.progression());
        String rules = files.get("rules.json");
        int rule = rules.indexOf(",{\"id\":\"rules.combat\"");
        assertTrue(rule > 0, "mutation target missing");
        files.put("rules.json", rules.substring(0, rule) + "]}");
        files.put("encounters.json", "{\"schemaVersion\":1,\"definitions\":[]}");
        files.put("quests.json", "{\"schemaVersion\":1,\"definitions\":[]}");
        for (String file : java.util.List.of("items.json", "abilities.json", "conditions.json")) {
            files.put(file, new String(org.rpgengine.characters.ArmoryPack.files().get(file), StandardCharsets.UTF_8));
        }
        var missing = assertThrows(PackException.class, () -> compile(bytes(files)));
        assertEquals("CONSTRAINT_CONFLICT", missing.code(), missing.getMessage());
        assertEquals("progression.json", missing.location().file());
    }

    /** A reward names one challenge, a closed magnitude and outcomes that can earn it; a shared challenge agrees. */
    @Test
    void refusesBrokenRewardsAndLots() throws Exception {
        String reward = "\"challenge\":\"ring-fight\",\"magnitude\":\"standard\"";
        progression("SCHEMA", "encounters.json", "\"challenge\":\"ring-fight\"", "\"challenge\":\"ring:fight\"");
        progression("SCHEMA", "encounters.json", reward, "\"challenge\":\"ring-fight\"");
        progression("SCHEMA", "encounters.json", reward, "\"challenge\":\"ring-fight\",\"magnitude\":\"epic\"");
        progression("SCHEMA", "encounters.json", reward, reward + ",\"xp\":500");
        progression("SCHEMA", "encounters.json", "\"earnedBy\":[\"escape\"]", "\"earnedBy\":[\"defeat\"]");
        progression("DUPLICATE", "encounters.json", "\"earnedBy\":[\"escape\"]", "\"earnedBy\":[\"escape\",\"escape\"]");
        progression("CONSTRAINT_CONFLICT", "encounters.json", "\"challenge\":\"parley\"", "\"challenge\":\"ring-fight\"");
        progression("DUPLICATE", "encounters.json", "\"dummy-blade\"", "\"dummy-purse\"");
        progression("SCHEMA", "encounters.json", "\"dummy-blade\"", "\"dummy:blade\"");
        progression("SCHEMA", "encounters.json", "\"quantity\":7", "\"quantity\":33");
        progression("REFERENCE_UNKNOWN", "encounters.json", "\"item\":\"greatsword\"", "\"item\":\"crown\"");
        progression("CONSTRAINT_CONFLICT", "encounters.json", "{\"id\":\"porter\",",
                "{\"id\":\"porter\",\"carries\":[{\"id\":\"pack\",\"item\":\"coin\"}],");
        // A pack without a profile has nothing that could receive the experience.
        tactics("CONSTRAINT_CONFLICT", "encounters.json", "{\"name\":\"Close Rush\",",
                "{\"reward\":{" + reward + "},\"name\":\"Close Rush\",");
    }

    /** A quest ending may pay a milestone and share a declared challenge, which a failure never earns. */
    @Test
    void refusesBrokenQuestExperience() throws Exception {
        progression("SCHEMA", "quests.json", "\"xp\":\"major\"", "\"xp\":35");
        progression("REFERENCE_UNKNOWN", "quests.json", "\"challenge\":\"ring-fight\"", "\"challenge\":\"lost-camp\"");
        progression("CONSTRAINT_CONFLICT", "quests.json", "\"outcomes\":[{\"id\":\"returned\",\"kind\":\"success\"",
                "\"outcomes\":[{\"id\":\"lost\",\"kind\":\"failure\",\"when\":{\"visited\":\"grove\"},"
                        + "\"settlement\":{\"challenge\":\"ring-fight\"}},{\"id\":\"returned\",\"kind\":\"success\"");
        var files = text(org.rpgengine.quests.QuestPack.files());
        String consequences = "\"consequences\":[\"The waystone is known.\"]";
        assertTrue(files.get("quests.json").contains(consequences), "mutation target missing");
        files.put("quests.json", files.get("quests.json").replace(consequences, consequences + ",\"xp\":\"minor\""));
        assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(bytes(files))).code());
    }

    /** Apply a replacement to the {@link EncounterPack#progression()} variant and expect one code. */
    private static void progression(String code, String file, String from, String to) throws Exception {
        var files = text(EncounterPack.progression());
        assertTrue(files.get(file).contains(from), "mutation target missing: " + from);
        files.put(file, files.get(file).replace(from, to));
        var failure = assertThrows(PackException.class, () -> compile(bytes(files)), to);
        assertEquals(code, failure.code(), failure.getMessage());
    }

    /** The ways a fight can end show deeds, and a bond names the fight with a verdict, one with a deed, or both (P22.7-A). */
    @Test
    void readsWhatTheEndOfAFightSays() throws Exception {
        String mark = "\"deeds\":[{\"deed\":\"mercy\",\"verdicts\":[\"hostileSurrender\",\"playerSurrender\"]}],";
        String cause = "{\"on\":\"encounter-ended\",\"encounter\":\"toll-parley\",\"verdict\":\"defeat\",\"dimension\":\"trust\",\"delta\":-1}";
        String deed = "{\"on\":\"deed\",\"deed\":\"mercy\",\"dimension\":\"trust\",\"delta\":2}";
        assertTrue(compile(judged(mark, cause + "," + deed)).warnings().stream().noneMatch(warning -> warning.code().equals(
                "DEED_NOT_SHOWN")));
        assertEquals("SCHEMA", refused(judged(mark, cause.replace("defeat", "triumph"))));
        assertEquals("REFERENCE_KIND", refused(judged(mark, cause.replace("toll-parley", "warden"))));
        assertEquals("DUPLICATE", refused(judged(mark, cause + "," + cause.replace(",\"verdict\":\"defeat\"", ""))));
        assertEquals("SCHEMA", refused(judged(mark.replace("hostileSurrender", "kindness"), cause)));
        assertEquals("SCHEMA", refused(judged(mark.replace("\"hostileSurrender\",\"playerSurrender\"", ""), cause)));
        assertEquals("SCHEMA", refused(judged(mark.replace("]}],", "],\"text\":\"Kind.\"}],"), cause)));
        assertEquals("DUPLICATE", refused(judged(mark.replace("]}],", "]},{\"deed\":\"mercy\",\"verdicts\":[\"escape\"]}],"), cause)));
    }

    /** An opponent far from the tier and level it is declared as compiles with a warning; one that fits, and an ally, do not (P22.16-C). */
    @Test
    void warnsAboutAnOpponentThatDoesNotFitItsTier() throws Exception {
        String bandit = "\"zone\":\"yard\",\"threat\":\"standard\"";
        assertEquals(List.of(), offTier("bandit", bandit, bandit));
        var minor = offTier("bandit", bandit, "\"zone\":\"yard\",\"threat\":\"minor\"");
        assertEquals(1, minor.size());
        assertTrue(minor.getFirst().message().contains("health 14 for about 9"), minor.getFirst().message());
        assertTrue(minor.getFirst().message().contains("harder"), minor.getFirst().message());
        assertTrue(minor.getFirst().location().pointer().endsWith("/participants/0/stats"), minor.getFirst().location().pointer());
        var veteran = offTier("bandit", bandit, "\"zone\":\"yard\",\"threat\":\"standard\",\"level\":8");
        assertEquals(1, veteran.size());
        assertTrue(veteran.getFirst().message().contains("of level 8") && veteran.getFirst().message().contains("easier"),
                veteran.getFirst().message());
        // The wall cannot be hit and never strikes back; the ally beside it is not compared.
        assertTrue(offTier("wall", bandit, bandit).getFirst().message().contains("guard 40 for about 12, damage 0 for about 5.5"));
        assertEquals(List.of(), offTier("porter", bandit, bandit));
        rejects("SCHEMA", "encounters.json", bandit, bandit + ",\"level\":0", false);
        rejects("SCHEMA", "encounters.json", bandit, bandit + ",\"level\":21", false);
    }

    /** The warnings about one opponent after a textual change of every place that matches. */
    private static List<PackWarning> offTier(String opponent, String from, String to) throws Exception {
        var files = text(EncounterPack.files());
        assertTrue(files.get("encounters.json").contains(from), "mutation target missing: " + from);
        files.put("encounters.json", files.get("encounters.json").replace(from, to));
        return compile(bytes(files)).warnings().stream().filter(warning -> warning.code().equals("OPPONENT_OFF_TIER")
                && warning.message().startsWith("'" + opponent + "'")).toList();
    }

    /** A condition can ask how a fight ended, by one verdict or several; without any it asks whether it ended at all (P22.8). */
    @Test
    void readsHowAFightEndedInACondition() throws Exception {
        assertEquals(Set.of(new SocialFacts.Fight("toll-parley", null)), after("{\"encounter\":\"toll-parley\"}"));
        assertEquals(Set.of(new SocialFacts.Fight("toll-parley", "AGREEMENT"), new SocialFacts.Fight("toll-parley", "HOSTILE_SURRENDER")),
                after("{\"encounter\":\"toll-parley\",\"verdicts\":[\"agreement\",\"hostileSurrender\"]}"));
        for (String bad : List.of("{\"encounter\":\"toll-parley\",\"verdicts\":[]}", "{\"encounter\":\"toll-parley\",\"verdicts\":[\"triumph\"]}",
                "{\"encounter\":\"toll-parley\",\"verdict\":\"agreement\"}", "{\"verdicts\":[\"agreement\"]}", "\"toll-parley\"")) {
            assertEquals("SCHEMA", assertThrows(PackException.class, () -> after(bad), bad).code(), bad);
        }
        assertEquals("DUPLICATE", assertThrows(PackException.class, () -> after("{\"encounter\":\"toll-parley\",\"verdicts\":["
                + "\"escape\",\"escape\"]}")).code());
        assertEquals("REFERENCE_KIND", assertThrows(PackException.class, () -> after("{\"encounter\":\"warden\"}")).code());
    }

    /** What a quest that waits for the end of this fight asks for. */
    private static Set<SocialFacts.Fact> after(String fight) throws Exception {
        var files = text(EncounterPack.files());
        String first = "\"definitions\": [";
        assertTrue(files.get("quests.json").contains(first), "mutation target missing");
        files.put("quests.json", files.get("quests.json").replace(first, first + "{\"id\":\"after\",\"kind\":\"quest\",\"data\":{\"name\":"
                + "\"Afterwards\",\"summary\":\"Once it is over.\",\"initialStatus\":\"undiscovered\",\"availableWhen\":{\"encounterEnded\":" + fight
                + "},\"objectives\":[{\"id\":\"rest\",\"description\":\"Rest.\",\"when\":{\"visited\":\"grove\"}}],\"outcomes\":[{\"id\":\"rested\","
                + "\"kind\":\"success\",\"when\":{\"objective\":{\"quest\":\"after\",\"id\":\"rest\"}}}]}},"));
        var condition = QuestRules.from(CampaignPackSnapshot.local(compile(bytes(files)))).quests().get("after").availableWhen();
        return ((QuestPredicate.Social) condition).any();
    }

    /** The fixture with these marks on the toll fight and a warden whose trust these causes move. */
    private static Map<String, byte[]> judged(String mark, String causes) throws Exception {
        var files = text(EncounterPack.files());
        String fight = "{\"id\":\"toll-parley\",\"kind\":\"encounter\",\"data\":{";
        String warden = "{\"id\":\"warden\",\"kind\":\"npc\",\"data\":{";
        assertTrue(files.get("encounters.json").contains(fight) && files.get("npcs.json").contains(warden), "mutation target missing");
        files.put("encounters.json", files.get("encounters.json").replace(fight, fight + mark));
        files.put("npcs.json", files.get("npcs.json").replace(warden, warden + "\"relationship\":{\"dimensions\":[{\"id\":\"trust\","
                + "\"min\":-5,\"max\":5}],\"causes\":[" + causes + "]},"));
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = json.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", java.util.List.of(Map.of("id", "relationships")));
        files.put("adventure.json", json.writeValueAsString(manifest));
        return bytes(files);
    }

    /** The code of the diagnostic that refuses these files. */
    private static String refused(Map<String, byte[]> files) {
        return assertThrows(PackException.class, () -> compile(files)).code();
    }

    private static Map<String, byte[]> withNerve(int max, String resolveMapping) throws Exception {
        var files = text(EncounterPack.files());
        String resolve = "{\"id\":\"resolve\",\"name\":\"Resolve\",\"min\":0,\"max\":4}";
        String rules = files.get("rules.json");
        assertTrue(rules.contains(resolve) && rules.contains("\"resolve\":\"might\""), "mutation target missing");
        files.put("rules.json", rules.replace(resolve, resolve + ",{\"id\":\"nerve\",\"name\":\"Nerve\",\"min\":0,\"max\":"
                + max + "}").replace("\"resolve\":\"might\"", resolveMapping));
        return bytes(files);
    }

    /** Apply one textual mutation to a fixture variant and assert the first diagnostic code. */
    private static PackException rejects(String code, String file, String from, String to, boolean tuned) {
        try {
            var files = text(tuned ? EncounterPack.tuned() : EncounterPack.files());
            String compact = files.get(file).replace("\n", "").replaceAll(" {2,}", "");
            assertTrue(compact.contains(from.replace("\n", "").replaceAll(" {2,}", "")), "mutation target missing: " + from);
            files.put(file, compact.replace(from.replace("\n", "").replaceAll(" {2,}", ""),
                    to.replace("\n", "").replaceAll(" {2,}", "")));
            var error = assertThrows(PackException.class, () -> compile(bytes(files)));
            assertEquals(code, error.code(), error.getMessage());
            return error;
        } catch (java.net.URISyntaxException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Map<String, String> text(Map<String, byte[]> files) {
        var text = new TreeMap<String, String>();
        files.forEach((name, content) -> text.put(name, new String(content, StandardCharsets.UTF_8)));
        return text;
    }

    private static Map<String, byte[]> bytes(Map<String, String> files) {
        var bytes = new TreeMap<String, byte[]>();
        files.forEach((name, content) -> bytes.put(name, content.getBytes(StandardCharsets.UTF_8)));
        return bytes;
    }

    private static CompiledPack compile(Map<String, byte[]> files) {
        return new PackCompiler().compile(new PackParser().parse(files));
    }
}
