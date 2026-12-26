package org.rpgengine.rules;

import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

import org.rpgengine.characters.ArmoryPack;

/**
 * Test fixture: the armory pack of P10.2 with the world clock of P10.4 added in memory, so travel durations,
 * rest policies and a clock-driven quest can be exercised on a real campaign without changing the bundled
 * fixture whose hash other suites pin.
 *
 * <p>Locations: {@code trailhead} (tag {@code shelter}) links to {@code grove} in 45 minutes, to {@code camp}
 * (tag {@code wild}) in 120 minutes and to {@code far-pass} in a full day (1,440 minutes, the longest
 * legal link); the way back takes 30, 120 and 1,440 minutes. Rest policies: {@code catch-breath} (10 minutes,
 * anywhere, restores 2 vigor), {@code night} (8 hours, only where a {@code shelter} tag is present, restores
 * 8 vigor and ends {@code dazed} and {@code rattled}), {@code uneasy} (8 hours, a 99% chance of interruption,
 * restores 8 vigor and ends {@code dazed}) and {@code remedy} (1 hour, ends {@code steadfast} only). Quest
 * {@code vigil} is available from the start and completes once eight whole hours of world time have passed
 * after it was accepted, paying three coins.
 */
public final class ClockPack {
    private static final String LOCATIONS = """
            {"schemaVersion":1,"definitions":[
            {"id":"trailhead","kind":"location","data":{"name":"Mosslight Trailhead","description":"A footpath.",
              "tags":["shelter"],"links":[{"to":"grove","accessible":true,"minutes":45},
              {"to":"camp","accessible":true,"minutes":120},{"to":"far-pass","accessible":true,"minutes":1440}]}},
            {"id":"grove","kind":"location","data":{"name":"Lantern Grove","description":"Pale flowers.",
              "links":[{"to":"trailhead","accessible":true,"minutes":30}]}},
            {"id":"camp","kind":"location","data":{"name":"Windy Camp","description":"An open clearing.",
              "tags":["wild"],"links":[{"to":"trailhead","accessible":true,"minutes":120}]}},
            {"id":"far-pass","kind":"location","data":{"name":"Far Pass","description":"A day away.",
              "links":[{"to":"trailhead","accessible":true,"minutes":1440}]}}]}""";

    private static final String REST_RULE = """
            {"id":"rules.rest","kind":"rule","data":{"ruleType":"rest","policies":[
              {"id":"catch-breath","name":"Catch breath","minutes":10,"restores":[{"resource":"vigor","amount":2}]},
              {"id":"night","name":"Night's rest","minutes":480,"locationTag":"shelter",
                "restores":[{"resource":"vigor","amount":8}],"removesConditions":["dazed","rattled"]},
              {"id":"uneasy","name":"Uneasy camp","minutes":480,"interruptionChancePercent":99,
                "restores":[{"resource":"vigor","amount":8}],"removesConditions":["dazed"]},
              {"id":"remedy","name":"Remedy","minutes":60,"removesConditions":["steadfast"]}]}}""";

    private static final String QUESTS = """
            {"schemaVersion":1,"definitions":[
            {"id":"vigil","kind":"quest","data":{"name":"Keep Watch","summary":"Let the night pass.",
              "initialStatus":"available",
              "objectives":[{"id":"dawn","description":"Let eight hours pass.",
                "when":{"ge":[{"worldTime":"hours"},8]}}],
              "outcomes":[{"id":"morning","kind":"success","when":{"objective":{"quest":"vigil","id":"dawn"}},
                "settlement":{"rewards":[{"item":"coin","quantity":3}]}}]}}]}""";

    /** Starts at 18:00. The bell rings at 20:00, the tide is low from 23:00 and nobody says so, the comet is seen at 01:00 of day 2. */
    private static final String CALENDAR_RULE = """
            {"id":"rules.calendar","kind":"rule","data":{"ruleType":"calendar","start":{"time":"18:00"},"events":[
              {"id":"bell","name":"The Old Bell","description":"The old bell rings once.","day":1,"time":"20:00","place":"grove"},
              {"id":"tide","name":"Low Tide","day":1,"time":"23:00","announce":"never"},
              {"id":"comet","name":"The Comet","day":2,"time":"01:00","announce":"then"}]}}""";

    private static final String TIDE_QUEST = """
            {"id":"walk","kind":"quest","data":{"name":"Walk the Sands","summary":"Cross while the water is low.",
              "initialStatus":"undiscovered","availableWhen":{"happened":"tide"},
              "objectives":[{"id":"cross","description":"Reach the far pass.","when":{"visited":"far-pass"}}],
              "outcomes":[{"id":"crossed","kind":"success","when":{"objective":{"quest":"walk","id":"cross"}}}]}}""";

    /**
     * Sweeping takes an hour of the evening at the trailhead, costs vigor, pays three coins and can be done twice a day. Reading the stars
     * needs a wild place and uses up five coins, once in a campaign. Whistling is open to whoever swept twice, anywhere and at any time.
     */
    private static final String ACTIVITY_RULE = """
            {"id":"rules.activities","kind":"rule","data":{"ruleType":"activities","activities":[
              {"id":"sweep","name":"Sweep the Yard","description":"You sweep the yard by lantern light.","minutes":60,"place":"trailhead",
                "partsOfDay":["evening"],"costs":[{"resource":"vigor","amount":2}],
                "effects":[{"type":"createItem","item":"coin","quantity":3}],"limit":{"times":2,"every":"day"}},
              {"id":"read-stars","name":"Read the Stars","minutes":30,"locationTag":"wild","items":[{"item":"coin","quantity":5}],
                "limit":{"times":1,"every":"campaign"}},
              {"id":"whistle","name":"Whistle a Tune","minutes":10,"when":{"ge":[{"timesDone":"sweep"},2]}}]}}""";

    private static final String YARD_QUEST = """
            {"id":"yard","kind":"quest","data":{"name":"A Clean Yard","summary":"Keep the yard clean.",
              "initialStatus":"undiscovered","availableWhen":{"ge":[{"timesDone":"sweep"},1]},
              "objectives":[{"id":"clean","description":"Sweep the yard twice.","when":{"ge":[{"timesDone":"sweep"},2]}}],
              "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"yard","id":"clean"}}}]}}""";

    /**
     * Climbing is a demanding attempt that costs vigor, pays two coins and, when it fails, takes one more vigor; a swept yard helps and the
     * night hinders. The step is always brought off by the archetype of the fixture, and nobody lifts the stone.
     */
    private static final String ATTEMPT_RULE = """
            {"id":"rules.attempts","kind":"rule","data":{"ruleType":"activities","activities":[
              {"id":"climb","name":"Climb the Roof","minutes":30,"place":"trailhead","costs":[{"resource":"vigor","amount":1}],
                "effects":[{"type":"createItem","item":"coin","quantity":2}],
                "check":{"attribute":"might","skill":"bladework","difficulty":"demanding","modifiers":[
                    {"id":"swept","when":{"ge":[{"timesDone":"sweep"},1]},"amount":1,"why":"The yard is swept"},
                    {"id":"dark","when":{"partOfDay":"night"},"amount":-2,"why":"It is dark"}],
                  "success":"You stand on the roof.","failure":"You slide back into the yard.",
                  "setback":[{"type":"modifyResource","resource":"vigor","amount":-1}]}},
              {"id":"lift","name":"Lift the Stone","minutes":5,"place":"trailhead",
                "check":{"attribute":"might","difficulty":"exceptional","success":"It moves.","failure":"It does not move."}},
              {"id":"step","name":"Climb the Step","minutes":5,"place":"trailhead",
                "check":{"attribute":"might","skill":"bladework","difficulty":"routine","modifiers":[
                    {"id":"low","when":{"ge":[{"worldTime":"hours"},0]},"amount":2,"why":"It is a low step"}],
                  "success":"You are up.","failure":"You stumble."}}]}}""";

    private static final String STEP_QUEST = """
            {"id":"steps","kind":"quest","data":{"name":"Up the Step","summary":"Get up there.",
              "initialStatus":"undiscovered","availableWhen":{"succeeded":"step"},
              "objectives":[{"id":"up","description":"Climb the step.","when":{"succeeded":"step"}}],
              "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"steps","id":"up"}}}]}}""";

    private ClockPack() {
    }

    /**
     * Build the variant's files: the armory pack with the locations, rest rule and quest above.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> files() throws URISyntaxException {
        var files = new TreeMap<>(ArmoryPack.files());
        append(files, "rules.json", REST_RULE);
        files.put("locations.json", LOCATIONS.getBytes(StandardCharsets.UTF_8));
        files.put("quests.json", QUESTS.getBytes(StandardCharsets.UTF_8));
        return files;
    }

    /**
     * Build the variant with dated events (P22.10-B): a calendar that starts at 18:00 with one event of each way to be told, and the quest
     * {@code walk}, which nobody knows of until the one that is never told has happened.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> dated() throws URISyntaxException {
        var files = files();
        append(files, "rules.json", CALENDAR_RULE);
        append(files, "quests.json", TIDE_QUEST);
        return files;
    }

    /**
     * Build the variant with dated events and activities (P22.10-C): three activities, and the quest {@code yard}, which becomes known by
     * sweeping once and is completed by sweeping twice.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> busy() throws URISyntaxException {
        var files = dated();
        append(files, "rules.json", ACTIVITY_RULE);
        append(files, "quests.json", YARD_QUEST);
        return files;
    }

    /**
     * Build the variant with attempts (P22.12-A): three activities more that can fail, one of them never and one always, and the quest
     * {@code steps}, which becomes known by bringing off the certain one and is completed by the same success.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> daring() throws URISyntaxException {
        var files = busy();
        append(files, "rules.json", ATTEMPT_RULE);
        append(files, "quests.json", STEP_QUEST);
        return files;
    }

    /** Add a definition at the end of a file. */
    private static void append(Map<String, byte[]> files, String path, String definition) {
        String text = new String(files.get(path), StandardCharsets.UTF_8);
        int end = text.lastIndexOf("]}");
        files.put(path, (text.substring(0, end) + "," + definition + text.substring(end)).getBytes(StandardCharsets.UTF_8));
    }
}
