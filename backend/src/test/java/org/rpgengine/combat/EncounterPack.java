package org.rpgengine.combat;

import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test fixture: the armory pack of P10.2 with the P11.1 combat profile and three encounter templates added in
 * memory, so encounter entry can be exercised on a real campaign without changing the bundled fixture whose hash
 * other suites pin.
 *
 * <p>Combat rule: the default AI RPG Skirmish parameters, roles force and resolve on {@code might}, finesse and
 * insight on {@code awareness}, Health on {@code vigor}, no Focus. The surveyor archetype (awareness 2, might 2)
 * therefore freezes with Guard 12, Resistance 12 and initiative modifier 4, like the worked fight of docs/20.
 *
 * <p>Templates: {@code trail-ambush} at the trailhead (zones entry, yard and escape-route as in docs/20; one hostile
 * raider; defeat and escape objectives; default {@code initiative} opening), {@code toll-parley} at the trailhead
 * (opening {@code forbidden}; an allied keeper portraying the warden NPC and a hostile smuggler behind a blocked
 * edge; survive and protect objectives) and {@code grove-watch} in the grove (opening {@code first}; a hostile wolf,
 * an allied hound and a reach-zone objective). {@link #tuned()} is the same pack under another ID with a customized profile.
 *
 * <p>Negotiation (P11.5) is declared only by the {@code parley-ground} template of {@link #tactics()}, so every other frozen
 * definition keeps its earlier shape.
 *
 * <p>Declared actions (P11.2): {@code trail-ambush} lets the player taunt a hostile (social, intimidate, the default
 * Interact cost 1) and seal the yard's route to the escape zone from the yard (scene); {@code toll-parley} lets the
 * player demand passage from a hostile (social, negotiate), ask the allied keeper for cover (social, request, 2 AP)
 * and unbar the blocked gate from the gate zone (scene). {@code grove-watch} declares none, so its frozen definition
 * keeps the P11.1 shape.
 *
 * <p>Attacks (P11.3): the sword is a {@code 1d6 + force} blade trained by {@code bladework} and the cloak gives armor 1, so
 * the surveyor fights like the worked fight of docs/20. A {@code bolt-caster} (off hand, range 1, {@code 1d6 + finesse},
 * one unit of {@code arrows} per attempt), a {@code salve} (heals its user 3), a {@code bandage} (heals a single target 4),
 * a {@code storm-tonic} with more dice than a fight allows, a {@code gift-pouch} that creates a coin for its target and a
 * {@code flare} whose damage effect stays unsupported complete the kit. {@code yard-duel} is the worked fight: an
 * armed {@code bandit} with the statistics of docs/20, whose cudgel permits no strong hit, so no single blow can fell the
 * surveyor's full Health of 8 before its first decision. {@code close-brawl} (opening {@code initiative}) and
 * {@code close-rush} (opening {@code first}) put unarmed targets in the player's own zone: {@code dummy} is always struck
 * hard (Guard 0, 999 Health), {@code wall} can never be hit (Guard 40) and {@code porter} is an ally who can be healed.
 */
public final class EncounterPack {
    /** The default combat rule of the fixture. */
    public static final String COMBAT_RULE = """
            {"id":"rules.combat","kind":"rule","data":{"ruleType":"combat",
              "roles":{"force":"might","finesse":"awareness","insight":"awareness","resolve":"might"},"health":"vigor"}}""";

    /** A customized profile: more action points, shorter rounds, a dearer strike and a tighter round cap. */
    public static final String TUNED_RULE = """
            {"id":"rules.combat","kind":"rule","data":{"ruleType":"combat","scheduler":"initiative-rounds","space":"zones",
              "roles":{"force":"might","finesse":"awareness","insight":"awareness","resolve":"might"},"health":"vigor",
              "values":{"actionPoints":4,"roundSeconds":6,"strikeCost":3,"roundCap":12,"guardBase":11}}}""";

    /** The encounter templates. */
    public static final String ENCOUNTERS = """
            {"schemaVersion":1,"definitions":[
            {"id":"trail-ambush","kind":"encounter","data":{"name":"Trail Ambush","description":"A raider waits in the yard.",
              "location":"trailhead",
              "zones":[{"id":"entry","name":"Entry"},{"id":"yard","name":"Yard","cover":"partial","capacity":4},
                {"id":"escape-route","name":"Escape Route","tags":["exit"]}],
              "edges":[{"from":"entry","to":"yard"},{"from":"entry","to":"escape-route","difficult":true},
                {"from":"yard","to":"escape-route"}],
              "playerZone":"entry","escapeZones":["escape-route"],
              "participants":[{"id":"raider","name":"Raider","side":"hostile","zone":"yard","threat":"standard",
                "stats":{"health":14,"guard":12,"resistance":11,"armor":1,"force":1,"finesse":1,"insight":1,"resolve":1}}],
              "objectives":[{"id":"drive-off","name":"Drive off the raider","kind":"defeatHostiles"},
                {"id":"slip-away","name":"Slip away","kind":"escape"}],
              "actions":[{"id":"taunt","name":"Taunt","kind":"social","intent":"intimidate"},
                {"id":"seal-route","name":"Seal the route","kind":"scene","zone":"yard",
                "passage":{"from":"yard","to":"escape-route","blocked":true}}]}},
            {"id":"toll-parley","kind":"encounter","data":{"name":"Toll Parley","location":"trailhead","opening":"forbidden",
              "zones":[{"id":"gate","name":"Gate"},{"id":"booth","name":"Booth","visibility":"obscured"}],
              "edges":[{"from":"gate","to":"booth","blocked":true}],
              "playerZone":"gate",
              "participants":[{"id":"keeper","name":"Keeper","side":"ally","zone":"gate","npc":"warden",
                "stats":{"health":10,"guard":11,"resistance":10}},
                {"id":"smuggler","name":"Smuggler","side":"hostile","zone":"booth","threat":"minor",
                "stats":{"health":8,"guard":10,"resistance":9,"finesse":2}}],
              "objectives":[{"id":"hold","kind":"survive","rounds":3},{"id":"keep-keeper","kind":"protect","participant":"keeper"}],
              "actions":[{"id":"demand-passage","name":"Demand passage","kind":"social","intent":"negotiate"},
                {"id":"ask-keeper","name":"Ask the keeper for cover","kind":"social","intent":"request","recipients":"ally",
                "cost":2},
                {"id":"unbar-gate","name":"Unbar the gate","kind":"scene","zone":"gate",
                "passage":{"from":"booth","to":"gate","blocked":false}}]}},
            {"id":"grove-watch","kind":"encounter","data":{"name":"Grove Watch","location":"grove","opening":"first",
              "zones":[{"id":"clearing","name":"Clearing"},{"id":"stones","name":"Stones"}],
              "edges":[{"from":"clearing","to":"stones"}],"playerZone":"clearing",
              "participants":[{"id":"wolf","name":"Wolf","side":"hostile","zone":"stones","threat":"minor",
                "stats":{"health":9,"guard":11,"resistance":9,"force":2,"finesse":2}},
                {"id":"hound","name":"Hound","side":"ally","zone":"clearing","threat":"minor",
                "stats":{"health":7,"guard":11,"resistance":8,"finesse":2}}],
              "objectives":[{"id":"reach-stones","kind":"reachZone","zone":"stones"}]}},
            {"id":"yard-duel","kind":"encounter","data":{"name":"Yard Duel","location":"trailhead",
              "zones":[{"id":"entry","name":"Entry"},{"id":"yard","name":"Yard"},{"id":"escape-route","name":"Escape Route"}],
              "edges":[{"from":"entry","to":"yard"},{"from":"entry","to":"escape-route"},{"from":"yard","to":"escape-route"}],
              "playerZone":"entry","escapeZones":["escape-route"],
              "participants":[{"id":"bandit","name":"Bandit","side":"hostile","zone":"yard","threat":"standard",
                "stats":{"health":14,"guard":12,"resistance":11,"armor":1,"force":1,"finesse":1,"insight":1,"resolve":1},
                "attacks":[{"id":"cudgel","attribute":"force","skill":1,"strongHit":false,"damage":{"count":1,"sides":6}}]}],
              "objectives":[{"id":"drive-off","kind":"defeatHostiles"}]}},
            {"id":"close-brawl","kind":"encounter","data":{"name":"Close Brawl","location":"trailhead",
              "zones":[{"id":"ring","name":"Ring"},{"id":"gallery","name":"Gallery"}],
              "edges":[{"from":"ring","to":"gallery"}],"playerZone":"ring",
              "participants":[{"id":"dummy","name":"Dummy","side":"hostile","zone":"ring","brace":{"mode":"off"},
                "stats":{"health":999,"guard":0,"resistance":0}},
                {"id":"wall","name":"Wall","side":"hostile","zone":"ring","stats":{"health":20,"guard":40,"resistance":40}},
                {"id":"porter","name":"Porter","side":"ally","zone":"ring","stats":{"health":9,"guard":11,"resistance":8}},
                {"id":"lookout","name":"Lookout","side":"ally","zone":"gallery","stats":{"health":9,"guard":11,"resistance":8}}],
              "objectives":[{"id":"last","kind":"survive","rounds":3}]}},
            {"id":"close-rush","kind":"encounter","data":{"name":"Close Rush","location":"trailhead","opening":"first",
              "zones":[{"id":"ring","name":"Ring"}],"playerZone":"ring",
              "participants":[{"id":"dummy","name":"Dummy","side":"hostile","zone":"ring","brace":{"mode":"off"},
                "stats":{"health":999,"guard":0,"resistance":0}}],
              "objectives":[{"id":"last","kind":"survive","rounds":3}]}}]}""";

    /** Combat data of the fixture's armory items, added in memory by item ID. */
    private static final Map<String, String> ITEM_COMBAT = Map.of(
            "sword", """
                    "combat":{"attack":{"attribute":"force","skill":"bladework","damage":{"count":1,"sides":6}}},""",
            "cloak", """
                    "combat":{"armor":1},""");

    /** Items only the combat fixture needs. */
    private static final String COMBAT_ITEMS = """
            ,{"id":"bolt-caster","kind":"item","data":{"name":"Bolt Caster","description":"Throws bolts.","itemType":"tool",
              "slot":"off-hand","hands":1,"tags":["light"],"rarity":"ordinary",
              "combat":{"attack":{"attribute":"finesse","damage":{"count":1,"sides":6},"range":1,"ammunition":"arrows"}},
              "appearance":{"id":"caster.brass","summary":"A brass caster."}}},
            {"id":"salve","kind":"item","data":{"name":"Salve","description":"Closes wounds.","itemType":"consumable","maxStack":5,
              "rarity":"ordinary","use":{"target":{"policy":"self"},"effects":[{"type":"heal","amount":3,"target":"self"}]},
              "appearance":{"id":"salve.tin","summary":"A tin of salve."}}},
            {"id":"bandage","kind":"item","data":{"name":"Bandage","description":"Binds a wound.","itemType":"consumable","maxStack":5,
              "rarity":"ordinary","use":{"target":{"policy":"single"},"effects":[{"type":"heal","amount":4,"target":"target"}]},
              "appearance":{"id":"bandage.linen","summary":"A linen strip."}}},
            {"id":"storm-tonic","kind":"item","data":{"name":"Storm Tonic","description":"Too many dice.","itemType":"consumable",
              "maxStack":5,"rarity":"ordinary","use":{"target":{"policy":"self"},"effects":[
              {"type":"heal","target":"self","amount":{"add":[{"dice":{"count":20,"sides":2}},{"dice":{"count":20,"sides":2}}]}},
              {"type":"heal","target":"self","amount":{"add":[{"dice":{"count":20,"sides":2}},{"dice":{"count":5,"sides":2}}]}}]},"appearance":{"id":"tonic.storm","summary":"A humming flask."}}},
            {"id":"gift-pouch","kind":"item","data":{"name":"Gift Pouch","description":"Hands over a coin.","itemType":"consumable",
              "maxStack":5,"rarity":"ordinary","use":{"target":{"policy":"single"},
              "effects":[{"type":"createItem","item":"coin","target":"target"}]},
              "appearance":{"id":"pouch.gift","summary":"A small pouch."}}}""";

    /** Conditions with combat forms, added by {@link #tactics()}. */
    private static final String TACTIC_CONDITIONS = """
            ,{"id":"poisoned","kind":"condition","data":{"name":"Poisoned","description":"Venom works.","durationRounds":2,
              "combat":{"stacking":"additive","cap":3,"duration":{"clock":"roundEnds","count":2},
                "ticks":[{"phase":"roundEnd","damage":1}]}}},
            {"id":"warded","kind":"condition","data":{"name":"Warded","description":"Shielded.","durationRounds":1,
              "combat":{"absorption":3,"duration":{"clock":"persistent"}}}},
            {"id":"winded","kind":"condition","data":{"name":"Winded","description":"Short of breath.","durationRounds":1,
              "combat":{"attack":-2,"duration":{"clock":"nextActivation"}}}},
            {"id":"stunned","kind":"condition","data":{"name":"Stunned","description":"Cannot act.","durationRounds":1,
              "combat":{"prevents":["actions"],"duration":{"clock":"activations","count":1}}}},
            {"id":"searing","kind":"condition","data":{"name":"Searing","description":"Burns at every action.","durationRounds":1,
              "combat":{"duration":{"clock":"persistent"},"ticks":[{"phase":"actionDeclared","damage":99}]}}}""";

    /** Items only the P11.4 variant has: a blade whose hit poisons, so its effect exists only in that variant. */
    private static final String TACTIC_ITEMS = """
            ,{"id":"venom-blade","kind":"item","data":{"name":"Venom Blade","description":"Coated.","itemType":"weapon",
              "slot":"main-hand","hands":1,"tags":["weapon"],"rarity":"ordinary",
              "combat":{"attack":{"attribute":"force","damage":{"count":1,"sides":4},
                "onHit":[{"condition":"poisoned","phase":"postDamage"}]}},
              "appearance":{"id":"blade.venom","summary":"A green edge."}}}""";

    /** The encounters added by {@link #tactics()}. */
    private static final String TACTIC_ENCOUNTERS = """
            ,{"id":"venom-pit","kind":"encounter","data":{"name":"Venom Pit","location":"trailhead",
              "zones":[{"id":"pit","name":"Pit"},{"id":"ledge","name":"Ledge"}],"edges":[{"from":"pit","to":"ledge"}],
              "playerZone":"pit",
              "participants":[{"id":"adder","name":"Adder","side":"hostile","zone":"pit","brace":{"mode":"off"},
                "stats":{"health":999,"focus":2,"guard":0,"resistance":0,"force":6,"finesse":6,"insight":6},
                "attacks":[{"id":"fang","attribute":"force","skill":6,"strongHit":false,
                  "damage":{"count":1,"sides":2,"attribute":"none","flat":3},
                  "onHit":[{"condition":"poisoned","phase":"postDamage"}]}],
                "reactions":[{"id":"snap","trigger":"leavesZone","effect":{"type":"counter","attack":"fang"}}]}],
              "objectives":[{"id":"last","kind":"survive","rounds":3}]}},
            {"id":"clock-pit","kind":"encounter","data":{"name":"Clock Pit","location":"trailhead",
              "zones":[{"id":"pit","name":"Pit"}],"playerZone":"pit",
              "participants":[{"id":"idol","name":"Idol","side":"hostile","zone":"pit","brace":{"mode":"off"},
                "conditions":["poisoned","winded","stunned"],"stats":{"health":999,"guard":0,"resistance":0}},
                {"id":"reed","name":"Reed","side":"hostile","zone":"pit","brace":{"mode":"off"},
                "conditions":["poisoned"],"stats":{"health":1,"guard":0,"resistance":0}}],
              "objectives":[{"id":"last","kind":"survive","rounds":3}]}},
            {"id":"parley-ground","kind":"encounter","data":{"name":"Parley Ground","location":"trailhead",
              "zones":[{"id":"road","name":"Road"},{"id":"bridge","name":"Bridge"}],"edges":[{"from":"road","to":"bridge"}],
              "playerZone":"road",
              "participants":[{"id":"captain","name":"Captain","side":"hostile","zone":"road","brace":{"mode":"off"},
                "conditions":["warded"],"stats":{"health":999,"guard":0,"resistance":12,"insight":3}},
                {"id":"squire","name":"Squire","side":"hostile","zone":"road","brace":{"mode":"off"},
                "stats":{"health":999,"guard":0,"resistance":9}}],
              "objectives":[{"id":"last","kind":"survive","rounds":5}],
              "actions":[{"id":"hopeless-plea","name":"Hopeless plea","kind":"social","intent":"negotiate",
                "check":{"attribute":"insight","difficulty":40},
                "terms":{"id":"let-us-pass","name":"Let us pass","kind":"truce"}},
                {"id":"offer-peace","name":"Offer peace","kind":"social","intent":"negotiate",
                "terms":{"id":"open-road","name":"An open road","kind":"truce"}},
                {"id":"haggle","name":"Haggle","kind":"social","intent":"negotiate",
                "terms":{"id":"free-pass","name":"Free passage","kind":"truce"},
                "counteroffer":{"id":"toll","name":"Pay the toll","kind":"truce","cost":2}},
                {"id":"demand-surrender","name":"Demand surrender","kind":"social","intent":"negotiate",
                "terms":{"id":"yield","name":"Yield","kind":"recipientSurrenders"}},
                {"id":"lay-down-arms","name":"Lay down arms","kind":"social","intent":"negotiate",
                "terms":{"id":"captive","name":"Be taken captive","kind":"playerSurrenders"}},
                {"id":"sway","name":"Sway","kind":"social","intent":"persuade","recipients":"any",
                "check":{"attribute":"insight","skill":"bladework"}},
                {"id":"measured-offer","name":"Measured offer","kind":"social","intent":"negotiate","cost":2,
                "check":{"attribute":"insight","skill":"bladework","difficulty":14},
                "terms":{"id":"fair-terms","name":"Fair terms","kind":"truce"},
                "counteroffer":{"id":"small-toll","name":"A small toll","kind":"truce","cost":1}}]}},
            {"id":"ridge-retreat","kind":"encounter","data":{"name":"Ridge Retreat","location":"trailhead",
              "zones":[{"id":"camp","name":"Camp"},{"id":"ridge","name":"Ridge"},{"id":"gully","name":"Gully"},
                {"id":"pass","name":"Pass"}],
              "edges":[{"from":"camp","to":"ridge"},{"from":"camp","to":"gully"},{"from":"ridge","to":"pass"}],
              "playerZone":"camp","escapeZones":["pass"],
              "participants":[{"id":"sentry","name":"Sentry","side":"hostile","zone":"camp","brace":{"mode":"off"},
                "stats":{"health":999,"guard":0,"resistance":0},
                "attacks":[{"id":"jab","attribute":"force","strongHit":false,"damage":{"count":1,"sides":2,"attribute":"none"}}],
                "reactions":[{"id":"snap","trigger":"leavesZone","effect":{"type":"counter","attack":"jab"}}]}],
              "objectives":[{"id":"away","name":"Get away","kind":"escape"}]}},
            {"id":"stand-off","kind":"encounter","data":{"name":"Stand-off","location":"trailhead",
              "zones":[{"id":"bank","name":"Bank"},{"id":"ford","name":"Ford"}],"edges":[{"from":"bank","to":"ford"}],
              "playerZone":"bank",
              "participants":[{"id":"watcher","name":"Watcher","side":"hostile","zone":"ford","brace":{"mode":"off"},
                "stats":{"health":999,"guard":40,"resistance":40}}],
              "objectives":[{"id":"rout","kind":"defeatHostiles"}]}},
            {"id":"watch-post","kind":"encounter","data":{"name":"Watch Post","location":"trailhead","disengagement":"escape",
              "zones":[{"id":"bank","name":"Bank"},{"id":"ford","name":"Ford"}],"edges":[{"from":"bank","to":"ford"}],
              "playerZone":"bank",
              "participants":[{"id":"watcher","name":"Watcher","side":"hostile","zone":"ford","brace":{"mode":"off"},
                "stats":{"health":999,"guard":40,"resistance":40}}],
              "objectives":[{"id":"rout","kind":"defeatHostiles"}]}}""";

    /** The growth profile added by {@link #progression()}, with the defaults and two unlockable abilities. */
    private static final String GROWTH = """
            {"schemaVersion":1,"definitions":[{"id":"growth","kind":"progression","data":{"abilities":["riposte","master-riposte"]}}]}""";

    /** The quests of {@link #progression()}: one with a milestone of its own, one that shares the fight's challenge. */
    private static final String GROWTH_QUESTS = """
            {"schemaVersion":1,"definitions":[
            {"id":"ring-errand","kind":"quest","data":{"name":"Bring Back a Blade","summary":"Carry the blade of the ring.",
              "initialStatus":"available",
              "objectives":[{"id":"hold-blade","description":"Hold a greatsword.","when":{"possesses":{"item":"greatsword","quantity":1}}}],
              "outcomes":[{"id":"returned","kind":"success","when":{"objective":{"quest":"ring-errand","id":"hold-blade"}},
                "settlement":{"xp":"minor","challenge":"ring-fight"}}]}},
            {"id":"survey","kind":"quest","data":{"name":"Find the Waystone","summary":"Visit the grove.",
              "initialStatus":"available",
              "objectives":[{"id":"reach","description":"Reach the grove.","when":{"visited":"grove"}}],
              "outcomes":[{"id":"surveyed","kind":"success","when":{"objective":{"quest":"survey","id":"reach"}},
                "settlement":{"rewards":[{"item":"coin","quantity":10}],"xp":"major"}}]}}]}""";

    private EncounterPack() {
    }

    /**
     * Build the default variant: the armory pack with the combat rule and encounters above.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> files() throws URISyntaxException {
        return variant(COMBAT_RULE, null);
    }

    /**
     * Build the customized variant under the pack ID {@code sample:armory-tuned}.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> tuned() throws URISyntaxException {
        return variant(TUNED_RULE, "sample:armory-tuned");
    }

    /**
     * Compile a fixture variant in memory and project its combat rules.
     *
     * @param files a variant from {@link #files()} or {@link #tuned()}
     * @return the projected combat rules
     */
    public static CombatRules rules(Map<String, byte[]> files) {
        return CombatRules.from(CampaignPackSnapshot.local(new PackCompiler().compile(new PackParser().parse(files))));
    }

    /**
     * Build the P11.4 variant under the pack ID {@code sample:armory-tactics}: Focus on a {@code grit} resource (6 at most),
     * combat forms of its conditions and abilities, and {@code venom-pit}, a duel against an {@code adder} in the player's
     * own zone. Its fang scores at least 14, so it always hits a braced player, deals 3 or 4 past the cloak's armor and poisons;
     * its {@code snap} answers a player who leaves the pit with a counter at no cost, and the adder cannot be missed because its
     * Brace is off and its Guard 0. {@code clock-pit} has no attacks, so only clocks act: an {@code idol} enters holding poison,
     * {@code winded} and {@code stunned}, and a {@code reed} of 1 Health enters poisoned, so it falls to the first tick.
     * {@code parley-ground} has no attacks either, so only words act (P11.5): a {@code captain} holding {@code warded}, which
     * lasts whatever the initiative order, and a {@code squire} on the player's road. Its {@code hopeless-plea} can never meet difficulty 40, {@code offer-peace},
     * {@code haggle}, {@code demand-surrender} and {@code lay-down-arms} declare no check, so each has one certain response,
     * and {@code sway} and {@code measured-offer} add a skill and draw, for cases that follow recorded dice.
     * {@code ridge-retreat} (P11.5, Withdraw) puts a {@code sentry} in the player's camp whose {@code snap} answers anyone leaving
     * it with a weak {@code jab} counter; the ridge leads to the escape zone {@code pass}, the gully is a dead end.
     * {@code stand-off} and {@code watch-post} (P11.5, the round cap) set an unarmed, unbeatable {@code watcher} across a ford, so
     * nothing can end the fight before the cap; {@code watch-post} declares the {@code escape} disengagement policy and
     * {@code stand-off} keeps the default stalemate.
     *
     * <p>Conditions: {@code poisoned} (additive up to 3, one damage per stack at each round end, two round ends),
     * {@code warded} (absorption 3, persistent, strongest), {@code winded} (attack -2 until the holder's next activation),
     * {@code stunned} (prevents actions for one activation) and {@code searing} (99 damage whenever its holder declares an
     * action, so a player who enters the fight holding it falls at its first paid action; P11.5). Abilities: {@code steady} (1 point, 1 Focus, cooldown 2,
     * heals 2), {@code riposte} as a reaction (a counter on a hit) and {@code ward} (free, once per encounter). Item (P11.5):
     * a {@code venom-blade} whose damaging hit poisons, so it can be readied only in a fight that froze {@code poisoned}.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> tactics() throws URISyntaxException {
        var files = new TreeMap<>(variant(COMBAT_RULE.replace("\"health\":\"vigor\"", "\"health\":\"vigor\",\"focus\":\"grit\""),
                "sample:armory-tactics"));
        String rules = new String(files.get("rules.json"), StandardCharsets.UTF_8);
        files.put("rules.json", rules.replace("{\"id\":\"vigor\",\"name\":\"Vigor\",\"max\":8}",
                "{\"id\":\"vigor\",\"name\":\"Vigor\",\"max\":8},{\"id\":\"grit\",\"name\":\"Grit\",\"max\":6}")
                .getBytes(StandardCharsets.UTF_8));
        String conditions = new String(files.get("conditions.json"), StandardCharsets.UTF_8);
        int end = conditions.lastIndexOf("]}");
        files.put("conditions.json", (conditions.substring(0, end) + TACTIC_CONDITIONS + conditions.substring(end))
                .getBytes(StandardCharsets.UTF_8));
        String abilities = new String(files.get("abilities.json"), StandardCharsets.UTF_8);
        files.put("abilities.json", abilities
                .replace("{\"id\":\"steady\",\"kind\":\"ability\",\"data\":{", "{\"id\":\"steady\",\"kind\":\"ability\",\"data\":{"
                        + "\"combat\":{\"cost\":1,\"focus\":1,\"cooldownRounds\":2,\"operations\":[{\"type\":\"heal\",\"flat\":2,\"to\":\"self\"}]},")
                .replace("{\"id\":\"riposte\",\"kind\":\"ability\",\"data\":{", "{\"id\":\"riposte\",\"kind\":\"ability\",\"data\":{"
                        + "\"combat\":{\"reaction\":{\"trigger\":\"hit\",\"effect\":{\"type\":\"counter\"}}},")
                .replace("{\"id\":\"chain-riposte\",\"kind\":\"ability\",\"data\":{", "{\"id\":\"chain-riposte\",\"kind\":\"ability\",\"data\":{"
                        + "\"combat\":{\"cost\":0,\"limit\":\"encounter\",\"operations\":[{\"type\":\"apply\",\"condition\":\"warded\",\"to\":\"self\"}]},")
                .getBytes(StandardCharsets.UTF_8));
        String encounters = new String(files.get("encounters.json"), StandardCharsets.UTF_8);
        end = encounters.lastIndexOf("]}");
        files.put("encounters.json", (encounters.substring(0, end) + TACTIC_ENCOUNTERS + encounters.substring(end))
                .getBytes(StandardCharsets.UTF_8));
        String items = new String(files.get("items.json"), StandardCharsets.UTF_8);
        end = items.lastIndexOf("]}");
        files.put("items.json", (items.substring(0, end) + TACTIC_ITEMS + items.substring(end)).getBytes(StandardCharsets.UTF_8));
        return files;
    }

    /**
     * Build the P13.6 variant under the pack ID {@code sample:armory-growth}: {@link #tactics()} with a growth profile, so
     * experience can be declared. {@code close-rush} settles the standard challenge {@code ring-fight} and its {@code dummy}
     * carries seven coins and an equipped greatsword; {@code parley-ground} settles the minor challenge {@code parley}, and
     * {@code ridge-retreat} the minor challenge {@code ridge}, which only an escape earns.
     *
     * <p>Quests: {@code survey} pays ten coins and a major milestone on reaching the grove; {@code ring-errand} ends once the
     * player holds a greatsword, pays a minor milestone and names {@code ring-fight}, so the fight and the errand pay that
     * challenge once between them. Of the unlockable abilities a surveyor meets the prerequisites of {@code riposte} and
     * lacks one bladework rank for {@code master-riposte}; {@code chain-riposte} is not offered at all.
     *
     * @return file index ready for staging
     */
    public static Map<String, byte[]> progression() throws URISyntaxException {
        var files = new TreeMap<>(tactics());
        String encounters = new String(files.get("encounters.json"), StandardCharsets.UTF_8);
        encounters = insert(encounters, "\"id\":\"close-rush\"", "\"data\":{",
                "\"reward\":{\"challenge\":\"ring-fight\",\"magnitude\":\"standard\"},");
        encounters = insert(encounters, "\"id\":\"close-rush\"", "{\"id\":\"dummy\",",
                "\"carries\":[{\"id\":\"dummy-purse\",\"item\":\"coin\",\"quantity\":7},"
                        + "{\"id\":\"dummy-blade\",\"item\":\"greatsword\",\"equipped\":true}],");
        encounters = insert(encounters, "\"id\":\"parley-ground\"", "\"data\":{",
                "\"reward\":{\"challenge\":\"parley\",\"magnitude\":\"minor\"},");
        encounters = insert(encounters, "\"id\":\"ridge-retreat\"", "\"data\":{",
                "\"reward\":{\"challenge\":\"ridge\",\"magnitude\":\"minor\",\"earnedBy\":[\"escape\"]},");
        files.put("encounters.json", encounters.getBytes(StandardCharsets.UTF_8));
        files.put("quests.json", GROWTH_QUESTS.getBytes(StandardCharsets.UTF_8));
        files.put("progression.json", GROWTH.getBytes(StandardCharsets.UTF_8));
        var json = JsonMapper.builder().build();
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = json.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "progression.json", "category", "progression"));
        manifest.put("files", listed);
        manifest.put("id", "sample:armory-growth");
        files.put("adventure.json", json.writeValueAsBytes(manifest));
        return files;
    }

    /** Insert text after the first {@code mark} that follows {@code anchor}; a fixture that no longer has both fails. */
    private static String insert(String text, String anchor, String mark, String inserted) {
        int from = text.indexOf(anchor);
        int at = from < 0 ? -1 : text.indexOf(mark, from);
        if (at < 0) {
            throw new IllegalStateException("fixture text moved: " + anchor + " then " + mark);
        }
        return text.substring(0, at + mark.length()) + inserted + text.substring(at + mark.length());
    }

    /** Add a combat rule, the encounters file and its manifest entry; optionally rename the pack. */
    private static Map<String, byte[]> variant(String combatRule, String packId) throws URISyntaxException {
        var files = new TreeMap<>(ArmoryPack.files());
        String rules = new String(files.get("rules.json"), StandardCharsets.UTF_8);
        int end = rules.lastIndexOf("]}");
        files.put("rules.json", (rules.substring(0, end) + "," + combatRule + rules.substring(end))
                .getBytes(StandardCharsets.UTF_8));
        files.put("encounters.json", ENCOUNTERS.getBytes(StandardCharsets.UTF_8));
        String items = new String(files.get("items.json"), StandardCharsets.UTF_8);
        for (var combat : ITEM_COMBAT.entrySet()) {
            String head = "{\"id\":\"" + combat.getKey() + "\",\"kind\":\"item\",\"data\":{";
            items = items.replace(head, head + combat.getValue());
        }
        int last = items.lastIndexOf("]}");
        files.put("items.json", (items.substring(0, last) + COMBAT_ITEMS + items.substring(last))
                .getBytes(StandardCharsets.UTF_8));
        var json = JsonMapper.builder().build();
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = json.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "encounters.json", "category", "encounters"));
        manifest.put("files", listed);
        if (packId != null) {
            manifest.put("id", packId);
        }
        files.put("adventure.json", json.writeValueAsBytes(manifest));
        return files;
    }
}
