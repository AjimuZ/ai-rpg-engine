package org.rpgengine.commands;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.combat.CombatAbility;
import org.rpgengine.combat.CombatReaction;
import org.rpgengine.combat.TacticalIntent;
import org.rpgengine.content.PackTextParser;
import org.rpgengine.creative.AbilityDraft;
import org.rpgengine.creative.DraftPreview;
import org.rpgengine.progression.Advancement;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RomanceRules;

/**
 * Closed vocabulary of player intentions, never effects or generic field writes.
 * Exploration currently admits movement, waiting, addressed speech, use of a learned
 * ability and, since P10.2, using, equipping, unequipping, giving and trading item instances the
 * player holds. Since P10.3 the player can also accept, suspend and resume a quest by its stable
 * identity; every other quest transition is derived by the engine from committed facts. Since P10.4 the
 * player can also rest under a pack-declared rest policy; its duration, interruption and recovery are
 * rule data, never part of the intention. Since P11.1 the player can enter an authored encounter, optionally
 * declaring the attack that opens it. Since P11.2 the {@link Tactical} intentions are registered for encounter mode:
 * roll initiative, move to an adjacent zone, end the activation, one bounded speech-only utterance and a declared
 * social or scene action; since P11.3 also strike, the Guard action and using an item; since P11.4 also using a frozen
 * ability and changing a predeclared reaction policy; since P11.5 also answering the offer on the table, readying or
 * stowing one held item, assessing one participant, withdrawing toward an escape zone and settling a decided fight, which
 * returns the campaign to exploration; since P15.4-B also using a creative draft, the one explicit operation that executes
 * one, and, in exploration, learning a draft as a versioned recipe ({@link LearnDraft}). Since P13.6-D the player can spend
 * points on one advancement choice in exploration ({@link AdvanceCharacter}), and since P13.6-E take one lot that a defeated
 * opponent left at the player's location ({@link ClaimLoot}), and since P17.1-D.3 buy from a merchant and sell to one at its
 * fixed prices ({@link Shopping}). Since P22.5-C speech can also be a
 * {@link Promise}, and the player can say that a promise is kept ({@link KeepPromise}) or end it by agreement
 * ({@link ReleasePromise}). Since P22.7-D the player can ask somebody for the next step of a romance ({@link AskRomance}) and step
 * back from it ({@link EndRomance}), and since P22.10-C spend time on something the adventure offers at a place
 * ({@link DoActivity}), and since P22.10-D propose a meeting to somebody ({@link ArrangeMeeting}), and since P22.11 choose in a moment
 * that waits for it ({@link ChooseMoment}), and since P22.12-B take a step in a contest with somebody ({@link ContestStep}). Unknown
 * types fail closed.
 * Structural decoding here
 * is followed by current-state rule validation in {@link CommandRules}; resolution
 * remains backend-owned (P07.4). Every value is immutable and can reproduce its exact
 * version-1 hash input.
 */
public sealed interface TypedCommand
        permits TypedCommand.Move, TypedCommand.Wait, TypedCommand.Speak, TypedCommand.UseAbility,
        TypedCommand.UseItem, TypedCommand.EquipItem, TypedCommand.UnequipItem, TypedCommand.TransferItem,
        TypedCommand.TradeItems, TypedCommand.BuyItems, TypedCommand.SellItems, TypedCommand.AcceptQuest, TypedCommand.SuspendQuest, TypedCommand.ResumeQuest,
        TypedCommand.Rest, TypedCommand.Engage, TypedCommand.RollInitiative, TypedCommand.MoveZone,
        TypedCommand.EndActivation, TypedCommand.CombatSpeak, TypedCommand.Interact, TypedCommand.Strike,
        TypedCommand.Guard, TypedCommand.CombatUseItem, TypedCommand.CombatUseAbility, TypedCommand.SetReactionPolicy,
        TypedCommand.AnswerOffer, TypedCommand.ReadyItem, TypedCommand.Assess, TypedCommand.Withdraw,
        TypedCommand.SettleEncounter, TypedCommand.CombatUseDraft, TypedCommand.LearnDraft,
        TypedCommand.AdvanceCharacter, TypedCommand.ClaimLoot, TypedCommand.KeepPromise, TypedCommand.ReleasePromise,
        TypedCommand.AskRomance, TypedCommand.EndRomance, TypedCommand.DoActivity, TypedCommand.ArrangeMeeting,
        TypedCommand.ChooseMoment, TypedCommand.ContestStep {
    /** @return registered, case-sensitive wire identifier */
    String type();

    /** @return immutable closed payload containing intentions only, never calculated effects */
    Map<String, Object> payload();

    /**
     * Normalized payload of the equivalent-attempt identity (P07.5): two intentions with equal
     * attempt payloads at the same base revision are the same deliberate attempt, so a new
     * request for one after the other was cancelled or failed reuses its draw stream instead of
     * re-rolling. Fields whose order or spelling cannot change the mechanical outcome must be
     * normalized here; by default the exact hashed payload is used.
     *
     * @return immutable payload used only to derive the attempt key, never for execution
     */
    default Map<String, Object> attemptPayload() {
        return payload();
    }

    /**
     * Decode the already bounded canonical snapshot, not the caller's mutable map.
     * Called for fresh admissions only: historical matching retries must replay before
     * today's registry or eligibility policy is consulted. All malformed payload shapes,
     * unknown fields (including nested patches) and unsupported types share a safe error.
     */
    static TypedCommand decode(byte[] canonical) {
        try {
            var root = (Map<?, ?>) new PackTextParser().parse("canonical-command.json", canonical).value();
            var payload = (Map<?, ?>) root.get("payload");
            return switch ((String) root.get("commandType")) {
                case "MOVE" -> {
                    fields(payload, "destinationId");
                    yield new Move(text(payload.get("destinationId"), 256));
                }
                case "WAIT" -> {
                    fields(payload, "seconds");
                    if (!(payload.get("seconds") instanceof BigInteger seconds)) {
                        throw invalid();
                    }
                    yield new Wait(seconds.longValueExact());
                }
                case "SPEAK" -> {
                    // The topic and the promise are optional, never both, and their members are absent rather than null, so words
                    // alone keep their old payload.
                    boolean asks = payload.containsKey("topicId");
                    boolean promises = payload.containsKey("promise");
                    if (asks) {
                        fields(payload, "recipientActorId", "text", "topicId");
                    } else if (promises) {
                        fields(payload, "recipientActorId", "text", "promise");
                    } else {
                        fields(payload, "recipientActorId", "text");
                    }
                    yield new Speak(CampaignCommandJson.uuid(payload.get("recipientActorId")),
                            text(payload.get("text"), 4000), asks ? text(payload.get("topicId"), 128) : null,
                            promises ? promise(payload.get("promise")) : null);
                }
                case "USE_ABILITY" -> {
                    fields(payload, "abilityId", "targetActorIds");
                    if (!(payload.get("targetActorIds") instanceof List<?> targets)
                            || targets.size() > UseAbility.MAX_TARGETS) {
                        throw invalid();
                    }
                    yield new UseAbility(text(payload.get("abilityId"), 256),
                            targets.stream().map(CampaignCommandJson::uuid).toList());
                }
                case "USE_ITEM" -> {
                    fields(payload, "itemInstanceId", "targetActorIds");
                    if (!(payload.get("targetActorIds") instanceof List<?> targets)
                            || targets.size() > UseAbility.MAX_TARGETS) {
                        throw invalid();
                    }
                    yield new UseItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")),
                            targets.stream().map(CampaignCommandJson::uuid).toList());
                }
                case "EQUIP_ITEM" -> {
                    fields(payload, "itemInstanceId");
                    yield new EquipItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")));
                }
                case "UNEQUIP_ITEM" -> {
                    fields(payload, "itemInstanceId");
                    yield new UnequipItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")));
                }
                case "TRANSFER_ITEM" -> {
                    fields(payload, "itemInstanceId", "recipientActorId", "quantity");
                    yield new TransferItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")),
                            CampaignCommandJson.uuid(payload.get("recipientActorId")), quantity(payload.get("quantity")));
                }
                case "TRADE_ITEMS" -> {
                    fields(payload, "counterpartyActorId", "offered", "requested");
                    yield new TradeItems(CampaignCommandJson.uuid(payload.get("counterpartyActorId")),
                            lines(payload.get("offered")), lines(payload.get("requested")));
                }
                case "BUY_ITEMS" -> {
                    fields(payload, "merchantActorId", "lines");
                    yield new BuyItems(CampaignCommandJson.uuid(payload.get("merchantActorId")), lines(payload.get("lines")));
                }
                case "SELL_ITEMS" -> {
                    fields(payload, "merchantActorId", "lines");
                    yield new SellItems(CampaignCommandJson.uuid(payload.get("merchantActorId")), lines(payload.get("lines")));
                }
                case "ACCEPT_QUEST" -> {
                    fields(payload, "questId");
                    yield new AcceptQuest(text(payload.get("questId"), 256));
                }
                case "SUSPEND_QUEST" -> {
                    fields(payload, "questId");
                    yield new SuspendQuest(text(payload.get("questId"), 256));
                }
                case "RESUME_QUEST" -> {
                    fields(payload, "questId");
                    yield new ResumeQuest(text(payload.get("questId"), 256));
                }
                case "REST" -> {
                    fields(payload, "restId");
                    yield new Rest(text(payload.get("restId"), 256));
                }
                case "ENGAGE" -> {
                    // The opening strike is optional: its key is either absent or names a participant. A prepared fight was
                    // admitted without one, so a plan and a strike never travel together.
                    if (payload.containsKey("planId")) {
                        fields(payload, "encounterId", "planId");
                        yield new Engage(text(payload.get("encounterId"), 256), null,
                                CampaignCommandJson.uuid(payload.get("planId")));
                    }
                    if (payload.containsKey("openingStrike")) {
                        fields(payload, "encounterId", "openingStrike");
                        yield new Engage(text(payload.get("encounterId"), 256), text(payload.get("openingStrike"), 128));
                    }
                    fields(payload, "encounterId");
                    yield new Engage(text(payload.get("encounterId"), 256), null);
                }
                case "ROLL_INITIATIVE" -> {
                    fields(payload);
                    yield new RollInitiative();
                }
                case "MOVE_ZONE" -> {
                    fields(payload, "zoneId");
                    yield new MoveZone(text(payload.get("zoneId"), 128));
                }
                case "END_ACTIVATION" -> {
                    fields(payload);
                    yield new EndActivation();
                }
                case "COMBAT_SPEAK" -> {
                    fields(payload, "recipientId", "text");
                    yield new CombatSpeak(text(payload.get("recipientId"), 128),
                            text(payload.get("text"), CombatSpeak.MAX_TEXT));
                }
                case "INTERACT" -> {
                    // The target is optional: a social action names one, a scene action none.
                    if (payload.containsKey("targetId")) {
                        fields(payload, "actionId", "targetId");
                        yield new Interact(text(payload.get("actionId"), 128), text(payload.get("targetId"), 128));
                    }
                    fields(payload, "actionId");
                    yield new Interact(text(payload.get("actionId"), 128), null);
                }
                case "STRIKE" -> {
                    fields(payload, "attackId", "targetId");
                    yield new Strike(text(payload.get("attackId"), 256), text(payload.get("targetId"), 128));
                }
                case "GUARD" -> {
                    fields(payload);
                    yield new Guard();
                }
                case "COMBAT_USE_ITEM" -> {
                    // The target is optional: an item used on oneself names none.
                    if (payload.containsKey("targetId")) {
                        fields(payload, "itemInstanceId", "targetId");
                        yield new CombatUseItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")),
                                text(payload.get("targetId"), 128));
                    }
                    fields(payload, "itemInstanceId");
                    yield new CombatUseItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")), null);
                }
                case "COMBAT_USE_ABILITY" -> {
                    fields(payload, "abilityId", "targetIds");
                    if (!(payload.get("targetIds") instanceof List<?> targets)
                            || targets.size() > CombatUseAbility.MAX_TARGETS) {
                        throw invalid();
                    }
                    yield new CombatUseAbility(text(payload.get("abilityId"), 256),
                            targets.stream().map(target -> text(target, 128)).toList());
                }
                case "SET_REACTION_POLICY" -> {
                    // The value is optional: only a predicate has one.
                    if (payload.containsKey("value")) {
                        fields(payload, "reactionId", "mode", "value");
                        yield new SetReactionPolicy(text(payload.get("reactionId"), 256), text(payload.get("mode"), 32),
                                quantity(payload.get("value")));
                    }
                    fields(payload, "reactionId", "mode");
                    yield new SetReactionPolicy(text(payload.get("reactionId"), 256), text(payload.get("mode"), 32), 0);
                }
                case "ANSWER_OFFER" -> {
                    fields(payload, "offerId", "decision");
                    yield new AnswerOffer(text(payload.get("offerId"), 64), text(payload.get("decision"), 16));
                }
                case "READY_ITEM" -> {
                    fields(payload, "itemInstanceId", "change");
                    yield new ReadyItem(CampaignCommandJson.uuid(payload.get("itemInstanceId")), text(payload.get("change"), 16));
                }
                case "ASSESS" -> {
                    fields(payload, "targetId");
                    yield new Assess(text(payload.get("targetId"), 128));
                }
                case "WITHDRAW" -> {
                    fields(payload, "zoneId");
                    yield new Withdraw(text(payload.get("zoneId"), 128));
                }
                case "SETTLE_ENCOUNTER" -> {
                    fields(payload, "encounterId");
                    yield new SettleEncounter(CampaignCommandJson.uuid(payload.get("encounterId")));
                }
                case "COMBAT_USE_DRAFT" -> {
                    fields(payload, "draft", "targetIds");
                    if (!(payload.get("targetIds") instanceof List<?> targets)
                            || targets.size() > CombatUseDraft.MAX_TARGETS) {
                        throw invalid();
                    }
                    yield new CombatUseDraft(draft(payload.get("draft")),
                            targets.stream().map(target -> text(target, 128)).toList());
                }
                case "LEARN_DRAFT" -> {
                    fields(payload, "recipeId", "draft");
                    yield new LearnDraft(text(payload.get("recipeId"), 32), draft(payload.get("draft")));
                }
                case "ADVANCE_CHARACTER" -> {
                    fields(payload, "kind", "id");
                    yield new AdvanceCharacter(text(payload.get("kind"), 16), text(payload.get("id"), 256));
                }
                case "CLAIM_LOOT" -> {
                    fields(payload, "encounterId", "lotId");
                    yield new ClaimLoot(CampaignCommandJson.uuid(payload.get("encounterId")), text(payload.get("lotId"), 64));
                }
                case "KEEP_PROMISE" -> {
                    fields(payload, "commitmentId");
                    yield new KeepPromise(CampaignCommandJson.uuid(payload.get("commitmentId")));
                }
                case "RELEASE_PROMISE" -> {
                    fields(payload, "commitmentId");
                    yield new ReleasePromise(CampaignCommandJson.uuid(payload.get("commitmentId")));
                }
                case "ASK_ROMANCE" -> {
                    fields(payload, "personActorId", "step");
                    yield new AskRomance(CampaignCommandJson.uuid(payload.get("personActorId")),
                            RomanceRules.Step.of(text(payload.get("step"), 16)));
                }
                case "END_ROMANCE" -> {
                    fields(payload, "personActorId");
                    yield new EndRomance(CampaignCommandJson.uuid(payload.get("personActorId")));
                }
                case "DO_ACTIVITY" -> {
                    fields(payload, "activityId");
                    yield new DoActivity(text(payload.get("activityId"), 256));
                }
                case "CHOOSE_MOMENT" -> {
                    fields(payload, "momentId", "choiceId");
                    yield new ChooseMoment(text(payload.get("momentId"), 256), text(payload.get("choiceId"), 256));
                }
                case "CONTEST_STEP" -> {
                    fields(payload, "personActorId", "contestId", "stepId");
                    yield new ContestStep(CampaignCommandJson.uuid(payload.get("personActorId")), text(payload.get("contestId"), 256),
                            text(payload.get("stepId"), 256));
                }
                case "ARRANGE_MEETING" -> {
                    fields(payload, "personActorId", "locationId", "day", "partOfDay");
                    if (!(payload.get("day") instanceof BigInteger day)) {
                        throw invalid();
                    }
                    yield new ArrangeMeeting(CampaignCommandJson.uuid(payload.get("personActorId")),
                            text(payload.get("locationId"), 256), day.longValueExact(), text(payload.get("partOfDay"), 256));
                }
                default -> throw invalid();
            };
        } catch (IllegalArgumentException | ArithmeticException failure) {
            // Never retain submitted text, parser locations or UUID diagnostics.
            throw invalid();
        }
    }

    /** Whether the journal type requires typed evidence at canonical commit. */
    static boolean registered(String type) {
        return Set.of("MOVE", "WAIT", "SPEAK", "USE_ABILITY", "USE_ITEM", "EQUIP_ITEM", "UNEQUIP_ITEM",
                "TRANSFER_ITEM", "TRADE_ITEMS", "BUY_ITEMS", "SELL_ITEMS", "ACCEPT_QUEST", "SUSPEND_QUEST", "RESUME_QUEST", "REST", "ENGAGE",
                "ROLL_INITIATIVE", "MOVE_ZONE", "END_ACTIVATION", "COMBAT_SPEAK", "INTERACT", "STRIKE", "GUARD",
                "COMBAT_USE_ITEM", "COMBAT_USE_ABILITY", "SET_REACTION_POLICY", "ANSWER_OFFER", "READY_ITEM", "ASSESS",
                "WITHDRAW", "SETTLE_ENCOUNTER", "COMBAT_USE_DRAFT", "LEARN_DRAFT", "ADVANCE_CHARACTER", "CLAIM_LOOT",
                "KEEP_PROMISE", "RELEASE_PROMISE", "ASK_ROMANCE", "END_ROMANCE", "DO_ACTIVITY",
                "ARRANGE_MEETING", "CHOOSE_MOMENT", "CONTEST_STEP").contains(type);
    }

    /**
     * Tactical intentions (P11.2): legal only in encounter mode, at the decision boundary {@code TacticalRules}
     * checks, and resolved by the combat scheduler from the frozen encounter rather than from pinned definitions. The
     * exceptions are the two item intentions, {@link CombatUseItem} and {@link ReadyItem}, whose items are pinned data, and
     * {@link CombatUseDraft}, whose creative profile is (P15.4-B).
     */
    sealed interface Tactical permits RollInitiative, MoveZone, EndActivation, CombatSpeak, Interact, Strike, Guard,
            CombatUseItem, CombatUseAbility, SetReactionPolicy, AnswerOffer, ReadyItem, Assess, Withdraw, SettleEncounter,
            CombatUseDraft {
        /** @return the combat-layer value of this intention */
        TacticalIntent intent();
    }

    /** Require an exact integer quantity of 1..9999 without coercion from decimals or text. */
    private static int quantity(Object value) {
        if (!(value instanceof BigInteger number) || number.signum() < 1 || number.compareTo(BigInteger.valueOf(9999)) > 0) {
            throw invalid();
        }
        return number.intValueExact();
    }

    /**
     * Decode a promise (P22.5-C): {@code kept} always, {@code questId} for a quest only, {@code dueInSeconds} when it has a time.
     * No field says that a promise is made to somebody else, kept or broken.
     */
    private static Promise promise(Object value) {
        if (!(value instanceof Map<?, ?> promise)) {
            throw invalid();
        }
        var kept = wire(Promise.Kept.values(), promise.get("kept"), Promise.Kept::wire);
        var names = new HashSet<String>(Set.of("kept"));
        if (kept == Promise.Kept.QUEST) {
            names.add("questId");
        }
        boolean timed = promise.containsKey("dueInSeconds");
        if (timed) {
            names.add("dueInSeconds");
        }
        fields(promise, names.toArray(String[]::new));
        if (timed && !(promise.get("dueInSeconds") instanceof BigInteger)) {
            throw invalid();
        }
        return new Promise(kept, kept == Promise.Kept.QUEST ? text(promise.get("questId"), 256) : null,
                timed ? ((BigInteger) promise.get("dueInSeconds")).longValueExact() : null);
    }

    /**
     * A deal with a merchant at the prices its pack fixes (P17.1-D.3, ADR 0088). The intention names instances and units and
     * nothing else: no price, total or currency field exists, so a request can neither state nor change a price.
     */
    sealed interface Shopping permits BuyItems, SellItems {
        /** @return the merchant the player deals with */
        UUID merchantActorId();

        /** @return 1..{@link TradeItems#MAX_LINES} lines of what is sold, each instance once */
        List<TradeItems.Line> lines();
    }

    /** Decode one side of a trade: a list of exact {@code {itemInstanceId, quantity}} objects. */
    private static List<TradeItems.Line> lines(Object value) {
        if (!(value instanceof List<?> list) || list.size() > TradeItems.MAX_LINES) {
            throw invalid();
        }
        return list.stream().map(entry -> {
            if (!(entry instanceof Map<?, ?> line)) {
                throw invalid();
            }
            fields(line, "itemInstanceId", "quantity");
            return new TradeItems.Line(CampaignCommandJson.uuid(line.get("itemInstanceId")), quantity(line.get("quantity")));
        }).toList();
    }

    /**
     * Decode a creative draft (P15.4-B): exactly {@code label}, {@code targets}, {@code maxTargets}, {@code range} and
     * 1..{@link CombatUseDraft#MAX_STEPS} {@code steps}. No cost, cooldown or limit field exists, so a draft cannot price
     * itself; whether it fits a profile is the rule gate's question, not the decoder's.
     */
    private static AbilityDraft draft(Object value) {
        if (!(value instanceof Map<?, ?> draft)) {
            throw invalid();
        }
        fields(draft, "label", "targets", "maxTargets", "range", "steps");
        if (!(draft.get("steps") instanceof List<?> steps) || steps.isEmpty() || steps.size() > CombatUseDraft.MAX_STEPS) {
            throw invalid();
        }
        return new AbilityDraft(text(draft.get("label"), DraftPreview.MAX_LABEL),
                wire(CombatAbility.Targets.values(), draft.get("targets"), CombatAbility.Targets::wire),
                small(draft.get("maxTargets")), small(draft.get("range")), steps.stream().map(TypedCommand::step).toList());
    }

    /**
     * Decode one draft step: {@code kind}, {@code diceCount}, {@code diceSides}, {@code flat}, {@code penetration} and
     * {@code toSelf} always, {@code attribute} and {@code effectId} only when they name something; any other key fails.
     */
    private static AbilityDraft.Step step(Object value) {
        if (!(value instanceof Map<?, ?> step)) {
            throw invalid();
        }
        var required = Set.of("kind", "diceCount", "diceSides", "flat", "penetration", "toSelf");
        var allowed = Set.of("kind", "diceCount", "diceSides", "flat", "penetration", "toSelf", "attribute", "effectId");
        if (!step.keySet().containsAll(required) || !allowed.containsAll(step.keySet())
                || !(step.get("toSelf") instanceof Boolean toSelf)) {
            throw invalid();
        }
        return new AbilityDraft.Step(wire(CombatAbility.Kind.values(), step.get("kind"), CombatAbility.Kind::wire),
                small(step.get("diceCount")), small(step.get("diceSides")),
                step.containsKey("attribute") ? text(step.get("attribute"), 32) : null, small(step.get("flat")),
                small(step.get("penetration")), step.containsKey("effectId") ? text(step.get("effectId"), 256) : null, toSelf);
    }

    /** The constant whose exact lowercase wire name the value is; any other spelling fails. */
    private static <E> E wire(E[] values, Object value, java.util.function.Function<E, String> name) {
        for (E candidate : values) {
            if (name.apply(candidate).equals(value)) {
                return candidate;
            }
        }
        throw invalid();
    }

    /**
     * Require an exact integer within {@code ±}{@link CombatUseDraft#NUMBER_LIMIT}. The preview checks the real bounds; this
     * one only keeps every later sum of a draft's numbers far from overflow.
     */
    private static int small(Object value) {
        if (!(value instanceof BigInteger number) || number.abs().compareTo(BigInteger.valueOf(CombatUseDraft.NUMBER_LIMIT)) > 0) {
            throw invalid();
        }
        return number.intValueExact();
    }

    /** Require the exact payload field set; missing, extra and effect-bearing keys all fail. */
    private static void fields(Map<?, ?> payload, String... names) {
        if (!Set.of(names).equals(payload.keySet())) {
            throw invalid();
        }
    }

    /** Require meaningful exact text without coercion, trimming or Unicode normalization. */
    private static String text(Object value, int limit) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > limit) {
            throw invalid();
        }
        // Record constructors also serve direct Java callers, independently of JSON decoding.
        for (int index = 0; index < text.length(); index++) {
            char ch = text.charAt(index);
            // U+0000 cannot be stored in a PostgreSQL text or jsonb value: refuse it here, not as a failed commit.
            if (ch == 0 || Character.isSurrogate(ch) && (!Character.isHighSurrogate(ch)
                    || ++index >= text.length() || !Character.isLowSurrogate(text.charAt(index)))) {
                throw invalid();
            }
        }
        return text;
    }

    /** Build the single sanitized payload/registration failure category. */
    private static OperationAdmissionFailure invalid() {
        return new OperationAdmissionFailure(OperationAdmissionFailure.Kind.INVALID_COMMAND);
    }

    /** Destination intent; reachability, content existence and duration belong to rule validation. */
    record Move(String destinationId) implements TypedCommand {
        /** Require a bounded stable content reference; no location change occurs here. */
        public Move { destinationId = text(destinationId, 256); }
        /** @return the fixed movement identifier */
        public String type() { return "MOVE"; }
        /** @return the single destination field */
        public Map<String, Object> payload() { return Map.of("destinationId", destinationId); }
    }

    /** Bounded requested wait, not an authoritative elapsed-time delta. */
    record Wait(long seconds) implements TypedCommand {
        /** Accept one second through one day as a structural bound; {@link CommandRules} enforces the tighter legal wait. */
        public Wait {
            if (seconds < 1 || seconds > 86_400) { throw invalid(); }
        }
        /** @return the fixed waiting identifier */
        public String type() { return "WAIT"; }
        /** @return an exact integer request, never a decimal or string coercion */
        public Map<String, Object> payload() { return Map.of("seconds", seconds); }
    }

    /**
     * Player-authored words to an existing actor; the words alone imply no promise and no social outcome. With a topic the player
     * also chooses what to ask about (P22.5-A). The words stay the player's: the pack decides what the topic teaches, never the
     * words. With a promise the player also binds the character to these words (P22.5-C).
     *
     * @param recipientActorId who hears the words
     * @param text the words
     * @param topicId a topic of that person, or null for words alone
     * @param promise what keeps the promise that the words are, or null for words that promise nothing
     */
    record Speak(UUID recipientActorId, String text, String topicId, Promise promise) implements TypedCommand {
        /**
         * Require a recipient, 1..4000 UTF-16 units of meaningful, scalar Unicode text, a bounded topic, if any, and at most
         * {@link Promises#MAX_WORDS} units for a promise, which asks nothing.
         */
        public Speak {
            if (recipientActorId == null || topicId != null && promise != null) { throw invalid(); }
            text = TypedCommand.text(text, promise == null ? 4000 : Promises.MAX_WORDS);
            topicId = topicId == null ? null : TypedCommand.text(topicId, 128);
        }
        /** Words, or a question about a topic. */
        public Speak(UUID recipientActorId, String text, String topicId) {
            this(recipientActorId, text, topicId, null);
        }
        /** Words alone. */
        public Speak(UUID recipientActorId, String text) {
            this(recipientActorId, text, null, null);
        }
        /** @return the fixed speech identifier */
        public String type() { return "SPEAK"; }
        /** @return exact submitted wording, canonical recipient identity, and the topic or the promise when one was chosen */
        public Map<String, Object> payload() {
            String recipient = recipientActorId.toString();
            return topicId != null ? Map.of("recipientActorId", recipient, "text", text, "topicId", topicId)
                    : promise != null ? Map.of("recipientActorId", recipient, "text", text, "promise", promise.payload())
                    : Map.of("recipientActorId", recipient, "text", text);
        }
    }

    /**
     * What makes spoken words a promise (P22.5-C, ADR 0079): what keeps it and, when there is one, the time it must be kept in.
     *
     * @param kept what keeps it
     * @param questId the quest to complete, for {@link Kept#QUEST} only
     * @param dueInSeconds world seconds from now, or null for a promise without a time
     */
    record Promise(Kept kept, String questId, Long dueInSeconds) {
        /** What keeps a promise. */
        public enum Kept {
            /** The character's word: only the player can say that it is kept. */
            WORD("word"),
            /** Speaking with that person again after having travelled. */
            RETURN("return"),
            /** Completing one quest. */
            QUEST("quest"),
            /** Being at the place while the meeting lasts (P22.10-D). A meeting is arranged with its own command and never said. */
            MEETING("meeting"),
            /** Handing over what a lost fight left the character owing (P22.12-D2). Nobody says a debt. */
            DEBT("debt");

            private final String wire;

            /** @param wire the lowercase spelling of payloads and events */
            Kept(String wire) {
                this.wire = wire;
            }

            /** @return the lowercase wire name */
            public String wire() {
                return wire;
            }
        }

        /** Require a quest exactly when one keeps the promise, and a time of one minute to thirty days, if any. */
        public Promise {
            if (kept == null || kept == Kept.MEETING || kept == Kept.DEBT || (kept == Kept.QUEST) != (questId != null)
                    || dueInSeconds != null && (dueInSeconds < Promises.MIN_DUE || dueInSeconds > Promises.MAX_DUE)) {
                throw invalid();
            }
            questId = questId == null ? null : TypedCommand.text(questId, 256);
        }

        /** @return the closed member of the speech, without the fields that say nothing */
        Map<String, Object> payload() {
            var fields = new HashMap<String, Object>(Map.of("kept", kept.wire()));
            if (questId != null) {
                fields.put("questId", questId);
            }
            if (dueInSeconds != null) {
                fields.put("dueInSeconds", dueInSeconds);
            }
            return Map.copyOf(fields);
        }
    }

    /**
     * The character tells the person that a promise to them is kept (P22.5-C), or hands over what they owe them (P22.12-D2). Only a
     * promise on the character's word and a debt need it: the engine sees by itself that the character came back or completed a quest.
     *
     * @param commitmentId the open promise
     */
    record KeepPromise(UUID commitmentId) implements TypedCommand {
        /** Require the promise. */
        public KeepPromise {
            if (commitmentId == null) { throw invalid(); }
        }
        /** @return the fixed identifier */
        public String type() { return "KEEP_PROMISE"; }
        /** @return the canonical promise identity */
        public Map<String, Object> payload() { return Map.of("commitmentId", commitmentId.toString()); }
    }

    /**
     * End an open promise by agreement, in person (P22.5-C): the character asks to be let off what they promised, or lets the
     * other person off.
     *
     * @param commitmentId the open promise
     */
    record ReleasePromise(UUID commitmentId) implements TypedCommand {
        /** Require the promise. */
        public ReleasePromise {
            if (commitmentId == null) { throw invalid(); }
        }
        /** @return the fixed identifier */
        public String type() { return "RELEASE_PROMISE"; }
        /** @return the canonical promise identity */
        public Map<String, Object> payload() { return Map.of("commitmentId", commitmentId.toString()); }
    }

    /**
     * Ask a person for the next step of a romance, face to face (P22.7-D, ADR 0091). It is a question with an answer, never a
     * statement that the step happens: the person's own rules answer it.
     *
     * @param personActorId who is asked
     * @param step the step the player saw offered, so an answer never belongs to another question
     */
    record AskRomance(UUID personActorId, RomanceRules.Step step) implements TypedCommand {
        /** Require the person and the step. */
        public AskRomance {
            if (personActorId == null || step == null) { throw invalid(); }
        }
        /** @return the fixed identifier */
        public String type() { return "ASK_ROMANCE"; }
        /** @return the canonical person identity and the spelling of the step */
        public Map<String, Object> payload() { return Map.of("personActorId", personActorId.toString(), "step", step.token()); }
    }

    /**
     * Step back from a romance (P22.7-D). It needs no agreement and no meeting, and nobody can refuse it.
     *
     * @param personActorId the other person
     */
    record EndRomance(UUID personActorId) implements TypedCommand {
        /** Require the person. */
        public EndRomance {
            if (personActorId == null) { throw invalid(); }
        }
        /** @return the fixed identifier */
        public String type() { return "END_ROMANCE"; }
        /** @return the canonical person identity */
        public Map<String, Object> payload() { return Map.of("personActorId", personActorId.toString()); }
    }

    /**
     * Request to use one learned ability on explicit targets. It names the pinned ability
     * and the actors the player intends to affect; costs, magnitudes, draws and outcomes are
     * never part of the intention. Ownership, prerequisites, target policy, perception and
     * affordable costs are checked against current state by {@link CommandRules}.
     */
    record UseAbility(String abilityId, List<UUID> targetActorIds) implements TypedCommand {
        /** Upper bound of explicit targets, matching the pack contract's per-action target cap. */
        static final int MAX_TARGETS = 8;

        /**
         * Require a bounded stable content reference and at most eight distinct target identities
         * in submitted order. Order is part of the hashed intention; duplicates fail because one
         * action cannot address the same actor twice. An empty list means "no explicit target".
         */
        public UseAbility {
            abilityId = text(abilityId, 256);
            if (targetActorIds == null || targetActorIds.size() > MAX_TARGETS) { throw invalid(); }
            var distinct = new HashSet<UUID>();
            for (UUID target : targetActorIds) {
                if (target == null || !distinct.add(target)) { throw invalid(); }
            }
            targetActorIds = List.copyOf(targetActorIds);
        }
        /** @return the fixed ability-use identifier */
        public String type() { return "USE_ABILITY"; }
        /** @return the ability reference and canonical target UUID texts in submitted order */
        public Map<String, Object> payload() {
            return Map.of("abilityId", abilityId,
                    "targetActorIds", targetActorIds.stream().map(UUID::toString).toList());
        }
        /**
         * Target order is hashed but does not change resolution: every effect amount is
         * evaluated once and applied to each target, so reordering targets must not open a
         * fresh draw stream. The attempt payload therefore lists targets sorted.
         *
         * @return the ability reference and target UUID texts in ascending text order
         */
        public Map<String, Object> attemptPayload() {
            return Map.of("abilityId", abilityId,
                    "targetActorIds", targetActorIds.stream().map(UUID::toString).sorted().toList());
        }
    }
    /**
     * Request to use one held item instance on explicit targets. Whether the item can be used, what
     * it does and whether a unit is consumed come from its pinned use contract, never from the
     * intention. Ownership, targets and the effect program are checked by {@link CommandRules}.
     */
    record UseItem(UUID itemInstanceId, List<UUID> targetActorIds) implements TypedCommand {
        /**
         * Require an instance and at most eight distinct target identities in submitted order; an
         * empty list means "no explicit target", as for abilities.
         */
        public UseItem {
            if (itemInstanceId == null || targetActorIds == null || targetActorIds.size() > UseAbility.MAX_TARGETS) {
                throw invalid();
            }
            var distinct = new HashSet<UUID>();
            for (UUID target : targetActorIds) {
                if (target == null || !distinct.add(target)) { throw invalid(); }
            }
            targetActorIds = List.copyOf(targetActorIds);
        }
        /** @return the fixed item-use identifier */
        public String type() { return "USE_ITEM"; }
        /** @return the instance identity and canonical target UUID texts in submitted order */
        public Map<String, Object> payload() {
            return Map.of("itemInstanceId", itemInstanceId.toString(),
                    "targetActorIds", targetActorIds.stream().map(UUID::toString).toList());
        }
        /** @return the instance and its targets in ascending text order, because target order cannot change the outcome */
        public Map<String, Object> attemptPayload() {
            return Map.of("itemInstanceId", itemInstanceId.toString(),
                    "targetActorIds", targetActorIds.stream().map(UUID::toString).sorted().toList());
        }
    }

    /** Request to wear one held item instance; slot, hands and tags come from its definition. */
    record EquipItem(UUID itemInstanceId) implements TypedCommand {
        /** Require an instance identity. */
        public EquipItem { if (itemInstanceId == null) { throw invalid(); } }
        /** @return the fixed equip identifier */
        public String type() { return "EQUIP_ITEM"; }
        /** @return the single instance field */
        public Map<String, Object> payload() { return Map.of("itemInstanceId", itemInstanceId.toString()); }
    }

    /** Request to take off one worn item instance; it stays in the inventory. */
    record UnequipItem(UUID itemInstanceId) implements TypedCommand {
        /** Require an instance identity. */
        public UnequipItem { if (itemInstanceId == null) { throw invalid(); } }
        /** @return the fixed unequip identifier */
        public String type() { return "UNEQUIP_ITEM"; }
        /** @return the single instance field */
        public Map<String, Object> payload() { return Map.of("itemInstanceId", itemInstanceId.toString()); }
    }

    /**
     * Gift of units of one held item instance to a co-present actor. The recipient does not pay and
     * is not asked; an exchange needs {@link TradeItems}.
     */
    record TransferItem(UUID itemInstanceId, UUID recipientActorId, int quantity) implements TypedCommand {
        /** Require both identities and 1..9999 units; the held quantity is a current-state rule. */
        public TransferItem {
            if (itemInstanceId == null || recipientActorId == null || quantity < 1 || quantity > 9999) {
                throw invalid();
            }
        }
        /** @return the fixed transfer identifier */
        public String type() { return "TRANSFER_ITEM"; }
        /** @return instance, recipient and exact unit count */
        public Map<String, Object> payload() {
            return Map.of("itemInstanceId", itemInstanceId.toString(), "recipientActorId", recipientActorId.toString(),
                    "quantity", quantity);
        }
    }

    /**
     * One atomic exchange between the player and a co-present actor: the units the player offers
     * against the units the player requests. The counterparty's acceptance is decided by rule
     * (the valuation balance of {@link CommandRules}), never by wording; a price rumor is not an offer.
     */
    record TradeItems(UUID counterpartyActorId, List<Line> offered, List<Line> requested) implements TypedCommand {
        /** Upper bound of lines per side. */
        static final int MAX_LINES = 8;

        /**
         * Units of one instance.
         *
         * @param itemInstanceId the instance
         * @param quantity units, 1..9999
         */
        public record Line(UUID itemInstanceId, int quantity) {
            /** Require an identity and a bounded unit count. */
            public Line {
                if (itemInstanceId == null || quantity < 1 || quantity > 9999) { throw invalid(); }
            }
            /** @return the canonical object form */
            Map<String, Object> payload() {
                return Map.of("itemInstanceId", itemInstanceId.toString(), "quantity", quantity);
            }
        }

        /**
         * Require a counterparty, one to eight lines per side and no instance named twice across
         * both sides, so one trade can neither pay with what it receives nor request the same stack twice.
         */
        public TradeItems {
            if (counterpartyActorId == null || offered == null || requested == null || offered.isEmpty()
                    || requested.isEmpty() || offered.size() > MAX_LINES || requested.size() > MAX_LINES) {
                throw invalid();
            }
            var distinct = new HashSet<UUID>();
            for (Line line : offered) {
                if (line == null || !distinct.add(line.itemInstanceId())) { throw invalid(); }
            }
            for (Line line : requested) {
                if (line == null || !distinct.add(line.itemInstanceId())) { throw invalid(); }
            }
            offered = List.copyOf(offered);
            requested = List.copyOf(requested);
        }
        /** @return the fixed trade identifier */
        public String type() { return "TRADE_ITEMS"; }
        /** @return counterparty and both ordered line lists */
        public Map<String, Object> payload() {
            return Map.of("counterpartyActorId", counterpartyActorId.toString(),
                    "offered", offered.stream().map(Line::payload).toList(),
                    "requested", requested.stream().map(Line::payload).toList());
        }
    }
    /**
     * Buy units the merchant holds. The player pays with the merchant's currency.
     *
     * @param merchantActorId co-present actor that trades
     * @param lines what the player takes, instances of the merchant
     */
    record BuyItems(UUID merchantActorId, List<TradeItems.Line> lines) implements TypedCommand, Shopping {
        /** Require the merchant and distinct bounded lines. */
        public BuyItems {
            lines = goods(merchantActorId, lines);
        }
        /** @return the fixed purchase identifier */
        public String type() { return "BUY_ITEMS"; }
        /** @return the merchant and the ordered lines */
        public Map<String, Object> payload() { return deal(this); }
    }

    /**
     * Sell units the player holds. The merchant pays with the money it holds.
     *
     * @param merchantActorId co-present actor that trades
     * @param lines what the player hands over, instances of the player
     */
    record SellItems(UUID merchantActorId, List<TradeItems.Line> lines) implements TypedCommand, Shopping {
        /** Require the merchant and distinct bounded lines. */
        public SellItems {
            lines = goods(merchantActorId, lines);
        }
        /** @return the fixed sale identifier */
        public String type() { return "SELL_ITEMS"; }
        /** @return the merchant and the ordered lines */
        public Map<String, Object> payload() { return deal(this); }
    }

    /** Require one to eight lines that name no instance twice, so a price is never counted from the same stack two times. */
    private static List<TradeItems.Line> goods(UUID merchant, List<TradeItems.Line> lines) {
        if (merchant == null || lines == null || lines.isEmpty() || lines.size() > TradeItems.MAX_LINES) {
            throw invalid();
        }
        var distinct = new HashSet<UUID>();
        for (var line : lines) {
            if (line == null || !distinct.add(line.itemInstanceId())) {
                throw invalid();
            }
        }
        return List.copyOf(lines);
    }

    /** The canonical object form of a deal. */
    private static Map<String, Object> deal(Shopping deal) {
        return Map.of("merchantActorId", deal.merchantActorId().toString(),
                "lines", deal.lines().stream().map(TradeItems.Line::payload).toList());
    }

    /**
     * Request to take on an available quest. Which quests exist and are available is a current-state
     * rule; a quest the player has not discovered answers exactly like one that does not exist.
     */
    record AcceptQuest(String questId) implements TypedCommand {
        /** Require a bounded stable quest identity. */
        public AcceptQuest { questId = text(questId, 256); }
        /** @return the fixed accept identifier */
        public String type() { return "ACCEPT_QUEST"; }
        /** @return the single quest field */
        public Map<String, Object> payload() { return Map.of("questId", questId); }
    }

    /** Request to set an active quest aside; nothing is tracked for it until it is resumed. */
    record SuspendQuest(String questId) implements TypedCommand {
        /** Require a bounded stable quest identity. */
        public SuspendQuest { questId = text(questId, 256); }
        /** @return the fixed suspend identifier */
        public String type() { return "SUSPEND_QUEST"; }
        /** @return the single quest field */
        public Map<String, Object> payload() { return Map.of("questId", questId); }
    }

    /** Request to return a suspended quest to active; its predicates are evaluated at once. */
    record ResumeQuest(String questId) implements TypedCommand {
        /** Require a bounded stable quest identity. */
        public ResumeQuest { questId = text(questId, 256); }
        /** @return the fixed resume identifier */
        public String type() { return "RESUME_QUEST"; }
        /** @return the single quest field */
        public Map<String, Object> payload() { return Map.of("questId", questId); }
    }

    /**
     * Request to rest under one pack-declared rest policy (P10.4). The intention names only the policy;
     * duration, interruption, restored resources and removed conditions come from the pinned rule.
     */
    record Rest(String restId) implements TypedCommand {
        /** Require a bounded stable policy identity. */
        public Rest { restId = text(restId, 256); }
        /** @return the fixed rest identifier */
        public String type() { return "REST"; }
        /** @return the single policy field */
        public Map<String, Object> payload() { return Map.of("restId", restId); }
    }

    /**
     * Request to spend time on one pack-declared activity (P22.10-C). The intention names only the activity; place, hours, duration,
     * cost, what it uses up and what comes of it are pinned rules.
     */
    record DoActivity(String activityId) implements TypedCommand {
        /** Require a bounded stable activity identity. */
        public DoActivity { activityId = text(activityId, 256); }
        /** @return the fixed identifier */
        public String type() { return "DO_ACTIVITY"; }
        /** @return the single activity field */
        public Map<String, Object> payload() { return Map.of("activityId", activityId); }
    }

    /**
     * Request to propose a meeting (P22.10-D). The intention names whom, where and which part of which day of the campaign; whether the
     * person meets anybody there, when that part of the day is and what they answer are pinned rules.
     *
     * @param personActorId who is asked
     * @param locationId canonical ID of the place
     * @param day day of the campaign the part of the day begins on, from 1
     * @param partOfDay the part of the day, by its ID in the calendar of the person's pack
     */
    record ArrangeMeeting(UUID personActorId, String locationId, long day, String partOfDay) implements TypedCommand {
        /** Require bounded identities and a day of the clock. */
        public ArrangeMeeting {
            locationId = text(locationId, 256);
            partOfDay = text(partOfDay, 256);
            if (personActorId == null || day < 1 || day > WorldClock.END_SECONDS / WorldClock.DAY + 1) {
                throw invalid();
            }
        }
        /** @return the fixed identifier */
        public String type() { return "ARRANGE_MEETING"; }
        /** @return the person, the place and the time */
        public Map<String, Object> payload() {
            return Map.of("personActorId", personActorId.toString(), "locationId", locationId, "day", day, "partOfDay", partOfDay);
        }
    }

    /**
     * Request to choose in the moment that waits for it (P22.11). The intention names only the moment and the choice; whether both are
     * open, what the choice costs and what comes of it are pinned rules. The default way out is nothing the player asks for.
     *
     * @param momentId canonical ID of the moment
     * @param choiceId the choice, by its ID within that moment
     */
    record ChooseMoment(String momentId, String choiceId) implements TypedCommand {
        /** Require bounded stable identities. */
        public ChooseMoment {
            momentId = text(momentId, 256);
            choiceId = text(choiceId, 256);
        }
        /** @return the fixed identifier */
        public String type() { return "CHOOSE_MOMENT"; }
        /** @return the moment and the choice */
        public Map<String, Object> payload() { return Map.of("momentId", momentId, "choiceId", choiceId); }
    }

    /**
     * Request to take one step in a contest with a person (P22.12-B). The intention names whom, which contest and which of its ways to try
     * or known wants; how the contest stands, whether the step is open, its figures and what comes of it are read from the campaign.
     *
     * @param personActorId who is to be won over
     * @param contestId the contest, by its ID within that person's definition
     * @param stepId the approach or the want, by its ID within that contest
     */
    record ContestStep(UUID personActorId, String contestId, String stepId) implements TypedCommand {
        /** Require bounded stable identities. */
        public ContestStep {
            if (personActorId == null) { throw invalid(); }
            contestId = text(contestId, 256);
            stepId = text(stepId, 256);
        }
        /** @return the fixed identifier */
        public String type() { return "CONTEST_STEP"; }
        /** @return the person, the contest and the step */
        public Map<String, Object> payload() {
            return Map.of("personActorId", personActorId.toString(), "contestId", contestId, "stepId", stepId);
        }
    }

    /**
     * Request to enter one authored encounter at the player's location (P11.1). The intention names only the
     * template and, when the entering action is itself an attack, the hostile participant it strikes. Roster,
     * zones, profile, objectives and the slot at which the opening strike resolves come from pinned rules;
     * entry itself resolves no attack.
     *
     * <p>Since P13.2-C.5 the intention can instead name a prepared fight of that template (ADR 0065). It carries the plan's
     * identity and nothing of its content: the roster, zones and definition come from the stored plan and the pinned template.
     *
     * @param encounterId canonical encounter template ID
     * @param openingStrike hostile participant ID of the opening attack, or null when entry carries none
     * @param planId prepared fight to enter, or null to enter the template as authored; never beside an opening strike
     */
    record Engage(String encounterId, String openingStrike, UUID planId) implements TypedCommand {
        /** Require a bounded template identity and, when present, a bounded participant identity; refuse a strike with a plan. */
        public Engage {
            encounterId = text(encounterId, 256);
            openingStrike = openingStrike == null ? null : text(openingStrike, 128);
            if (openingStrike != null && planId != null) {
                throw invalid();
            }
        }
        /** Entry of an encounter as authored, the shape used before prepared fights. */
        public Engage(String encounterId, String openingStrike) {
            this(encounterId, openingStrike, null);
        }
        /** @return the fixed entry identifier */
        public String type() { return "ENGAGE"; }
        /** @return the template field and, only when declared, the opening strike target or the prepared fight */
        public Map<String, Object> payload() {
            if (planId != null) {
                return Map.of("encounterId", encounterId, "planId", planId.toString());
            }
            return openingStrike == null ? Map.of("encounterId", encounterId)
                    : Map.of("encounterId", encounterId, "openingStrike", openingStrike);
        }
    }

    /** Roll initiative once and open round one of the encounter just entered (P11.2); no field to choose. */
    record RollInitiative() implements TypedCommand, Tactical {
        /** @return the fixed initiative identifier */
        public String type() { return "ROLL_INITIATIVE"; }
        /** @return the empty payload */
        public Map<String, Object> payload() { return Map.of(); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.RollInitiative(); }
    }

    /**
     * Move the acting player across one edge to an adjacent encounter zone (P11.2). The cost, the edge and the
     * capacity are rule data; the intention names only the destination.
     *
     * @param zoneId destination zone of the frozen encounter
     */
    record MoveZone(String zoneId) implements TypedCommand, Tactical {
        /** Require a bounded zone identity. */
        public MoveZone { zoneId = text(zoneId, 128); }
        /** @return the fixed zone-move identifier */
        public String type() { return "MOVE_ZONE"; }
        /** @return the single destination field */
        public Map<String, Object> payload() { return Map.of("zoneId", zoneId); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.MoveZone(zoneId); }
    }

    /** End the player's activation; unused action points expire (P11.2). */
    record EndActivation() implements TypedCommand, Tactical {
        /** @return the fixed end-of-activation identifier */
        public String type() { return "END_ACTIVATION"; }
        /** @return the empty payload */
        public Map<String, Object> payload() { return Map.of(); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.EndActivation(); }
    }

    /**
     * One bounded speech-only utterance to an encounter participant (P11.2, docs/11 section 7.1): no action points,
     * no mechanical benefit; the per-activation allowance is rule data.
     *
     * @param recipientId addressed participant ID
     * @param text the player's exact words, 1..{@link #MAX_TEXT} UTF-16 units
     */
    record CombatSpeak(String recipientId, String text) implements TypedCommand, Tactical {
        /** Longest utterance: brief speech, far shorter than exploration speech. */
        static final int MAX_TEXT = 500;

        /** Require a bounded recipient and bounded meaningful text. */
        public CombatSpeak {
            recipientId = TypedCommand.text(recipientId, 128);
            text = TypedCommand.text(text, MAX_TEXT);
        }
        /** @return the fixed combat-speech identifier */
        public String type() { return "COMBAT_SPEAK"; }
        /** @return recipient and exact words */
        public Map<String, Object> payload() { return Map.of("recipientId", recipientId, "text", text); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Speech(recipientId, text); }
    }

    /**
     * Attempt one declared social or scene action of the frozen encounter (P11.2). Its cost and effect are rule
     * data; the intention names the action and, for a social action, the participant addressed.
     *
     * @param actionId declared action ID
     * @param targetId addressed participant, or null for a scene action
     */
    record Interact(String actionId, String targetId) implements TypedCommand, Tactical {
        /** Require a bounded action identity and, when present, a bounded participant identity. */
        public Interact {
            actionId = text(actionId, 128);
            targetId = targetId == null ? null : text(targetId, 128);
        }
        /** @return the fixed interaction identifier */
        public String type() { return "INTERACT"; }
        /** @return the action and, only when declared, the target */
        public Map<String, Object> payload() {
            return targetId == null ? Map.of("actionId", actionId) : Map.of("actionId", actionId, "targetId", targetId);
        }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Interact(actionId, targetId); }
    }

    /**
     * Make one frozen attack against an encounter participant (P11.3). Cost, dice, damage and legality are rule data;
     * the intention names only the attack and its target.
     *
     * @param attackId frozen attack of the player: the canonical definition of a worn weapon
     * @param targetId participant attacked
     */
    record Strike(String attackId, String targetId) implements TypedCommand, Tactical {
        /** Require bounded identities. */
        public Strike {
            attackId = text(attackId, 256);
            targetId = text(targetId, 128);
        }
        /** @return the fixed strike identifier */
        public String type() { return "STRIKE"; }
        /** @return the attack and the target */
        public Map<String, Object> payload() { return Map.of("attackId", attackId, "targetId", targetId); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Strike(attackId, targetId); }
    }

    /** Take the Guard action until the start of the player's next activation (P11.3); no field to choose. */
    record Guard() implements TypedCommand, Tactical {
        /** @return the fixed Guard identifier */
        public String type() { return "GUARD"; }
        /** @return the empty payload */
        public Map<String, Object> payload() { return Map.of(); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Guard(); }
    }

    /**
     * Use one held item during the player's activation (P11.3). The pinned use contract decides the effects, like
     * {@link UseItem} in exploration; this intention also pays the action and can name an allied participant, who has no
     * campaign actor. It is the only tactical intention that reads the pinned catalog.
     *
     * @param itemInstanceId held instance
     * @param targetId participant the item is used on, or null for an item used on oneself
     */
    record CombatUseItem(UUID itemInstanceId, String targetId) implements TypedCommand, Tactical {
        /** Require the instance and, when present, a bounded participant identity. */
        public CombatUseItem {
            java.util.Objects.requireNonNull(itemInstanceId, "itemInstanceId");
            targetId = targetId == null ? null : text(targetId, 128);
        }
        /** @return the fixed combat item-use identifier */
        public String type() { return "COMBAT_USE_ITEM"; }
        /** @return the instance and, only when declared, the target */
        public Map<String, Object> payload() {
            return targetId == null ? Map.of("itemInstanceId", itemInstanceId.toString())
                    : Map.of("itemInstanceId", itemInstanceId.toString(), "targetId", targetId);
        }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.UseItem(targetId); }
    }

    /**
     * Use one frozen ability during the player's activation (P11.4). Costs, cooldown, targets and operations are the
     * frozen rule data of the encounter; this intention names only the ability and its targets.
     *
     * @param abilityId canonical ability ID
     * @param targetIds participants it is used on, distinct; empty for a self ability
     */
    record CombatUseAbility(String abilityId, List<String> targetIds) implements TypedCommand, Tactical {
        /** Most targets an intention can name: the whole roster. */
        static final int MAX_TARGETS = 9;

        /** Require a bounded ability identity and distinct, bounded targets. */
        public CombatUseAbility {
            abilityId = text(abilityId, 256);
            targetIds = targetIds.stream().map(target -> text(target, 128)).toList();
            if (targetIds.size() > MAX_TARGETS || new java.util.HashSet<>(targetIds).size() != targetIds.size()) {
                throw new IllegalArgumentException("targets are bounded and distinct");
            }
        }
        /** @return the fixed combat ability identifier */
        public String type() { return "COMBAT_USE_ABILITY"; }
        /** @return the ability and its targets */
        public Map<String, Object> payload() { return Map.of("abilityId", abilityId, "targetIds", targetIds); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.UseAbility(abilityId, targetIds); }
    }

    /**
     * Change one predeclared reaction policy (P11.4): a control command, free of cost, accepted before the first round and
     * at the player's own decision. A mode and value that do not fit together are an invalid command, like any malformed
     * field, because no rule state could make them meaningful.
     *
     * @param reactionId reaction ID, {@code brace} included
     * @param mode {@code off}, {@code first}, {@code healthAtMost} or {@code focusAtLeast}
     * @param value percent or points of a predicate; 0 otherwise
     */
    record SetReactionPolicy(String reactionId, String mode, int value) implements TypedCommand, Tactical {
        /** Require a bounded identity and a policy that fits its mode. */
        public SetReactionPolicy {
            reactionId = text(reactionId, 256);
            mode = text(mode, 32);
            policy(mode, value);
        }
        /** @return the fixed policy identifier */
        public String type() { return "SET_REACTION_POLICY"; }
        /** @return the reaction, the mode and, only for a predicate, its value */
        public Map<String, Object> payload() {
            return value == 0 ? Map.of("reactionId", reactionId, "mode", mode)
                    : Map.of("reactionId", reactionId, "mode", mode, "value", value);
        }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.SetReactionPolicy(reactionId, policy(mode, value)); }

        /** The policy of a mode and value. @throws IllegalArgumentException when they do not fit, which decodes as invalid */
        private static CombatReaction.Policy policy(String mode, int value) {
            var known = CombatReaction.Policy.Mode.find(mode);
            if (known == null) {
                throw new IllegalArgumentException("unknown reaction policy mode");
            }
            return new CombatReaction.Policy(known, value);
        }
    }

    /**
     * Answer the terms on the table (P11.5, docs/11 section 7.1): the only way an agreement or a surrender comes about. The
     * player names the offer it read, so an answer can never reach other terms than those; what the terms do is rule data.
     * A decision other than the two below is an invalid command, because guessing what it meant would bind the player.
     *
     * @param offerId identity of the offer answered
     * @param decision {@code accept} or {@code decline}
     */
    record AnswerOffer(String offerId, String decision) implements TypedCommand, Tactical {
        /** Require a bounded identity and one of the two decisions. */
        public AnswerOffer {
            offerId = text(offerId, 64);
            if (!"accept".equals(decision) && !"decline".equals(decision)) {
                throw new IllegalArgumentException("an offer is accepted or declined");
            }
        }
        /** @return the fixed answer identifier */
        public String type() { return "ANSWER_OFFER"; }
        /** @return the offer and the decision */
        public Map<String, Object> payload() { return Map.of("offerId", offerId, "decision", decision); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.AnswerOffer(offerId, "accept".equals(decision)); }
    }

    /**
     * Ready or stow one held item during the player's activation (P11.5, docs/11 section 7, ADR 0034): one change of one
     * equipment assignment for {@code readyCost}. The player says which change it means, because a toggle would read
     * the same request as opposite actions depending on state; any other value is an invalid command. Slot, hands, tags and
     * combat data come from the pinned definition, and a full slot is refused rather than emptied for the player.
     *
     * @param itemInstanceId held instance
     * @param change {@code equip} to put it on or {@code unequip} to take it off
     */
    record ReadyItem(UUID itemInstanceId, String change) implements TypedCommand, Tactical {
        /** Require the instance and one of the two changes. */
        public ReadyItem {
            java.util.Objects.requireNonNull(itemInstanceId, "itemInstanceId");
            if (!"equip".equals(change) && !"unequip".equals(change)) {
                throw new IllegalArgumentException("an item is equipped or unequipped");
            }
        }
        /** @return the fixed readying identifier */
        public String type() { return "READY_ITEM"; }
        /** @return the instance and the change */
        public Map<String, Object> payload() { return Map.of("itemInstanceId", itemInstanceId.toString(), "change", change); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Ready("equip".equals(change)); }
    }

    /**
     * Assess one participant during the player's activation (P11.5, docs/11 section 7): a recorded check for
     * {@code assessCost} that reveals the target's fighting values only on success. The intention names the target alone.
     *
     * @param targetId participant observed
     */
    record Assess(String targetId) implements TypedCommand, Tactical {
        /** Require a bounded participant identity. */
        public Assess { targetId = text(targetId, 128); }
        /** @return the fixed assessment identifier */
        public String type() { return "ASSESS"; }
        /** @return the single target field */
        public Map<String, Object> payload() { return Map.of("targetId", targetId); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Assess(targetId); }
    }

    /**
     * Withdraw across one edge toward an escape zone during the player's activation (P11.5, docs/11 section 7, ADR 0035).
     * The price, the edge, the escape zones and which reactions it suppresses are rule data; the intention names only the
     * destination, and reaching an escape zone is decided by the terminal predicates, never by this command.
     *
     * @param zoneId destination zone of the frozen encounter
     */
    record Withdraw(String zoneId) implements TypedCommand, Tactical {
        /** Require a bounded zone identity. */
        public Withdraw { zoneId = text(zoneId, 128); }
        /** @return the fixed withdrawal identifier */
        public String type() { return "WITHDRAW"; }
        /** @return the single destination field */
        public Map<String, Object> payload() { return Map.of("zoneId", zoneId); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Withdraw(zoneId); }
    }

    /**
     * Settle the fight that waits at its outcome and return to exploration (P11.5, docs/11 section 14, ADR 0036). It is the
     * one tactical intention accepted at {@code OUTCOME_PENDING}, and the only command that leaves encounter mode. The
     * intention names the encounter the player reviewed, so a stale request can never settle another fight; how the fight
     * ended is read from committed state, never from this command. A lost response is retried with the same request ID and
     * replays the receipt, because a second settlement cannot exist.
     *
     * @param encounterId identity of the encounter, as its receipts and outcome event state it
     */
    record SettleEncounter(UUID encounterId) implements TypedCommand, Tactical {
        /** Require the identity. */
        public SettleEncounter { if (encounterId == null) { throw invalid(); } }
        /** @return the fixed settlement identifier */
        public String type() { return "SETTLE_ENCOUNTER"; }
        /** @return the single encounter field */
        public Map<String, Object> payload() { return Map.of("encounterId", encounterId.toString()); }
        /** @return the combat-layer intention */
        public TacticalIntent intent() { return new TacticalIntent.Settle(encounterId.toString()); }
    }

    /**
     * Use a creative draft during the player's activation (P15.4-B, docs/10 section 9, docs/20 scenario 7): the one explicit
     * player operation that executes a draft. The intention is the draft as the player wrote it and the participants it is used
     * on. Its action points, Focus, cooldown and legality are never part of it: the rule gate previews the draft again against
     * the pinned creative profile and the current encounter state, and the scheduler resolves the candidate that preview
     * returns. Using a draft learns nothing; the draft exists only in this command, and {@link LearnDraft} is the separate
     * explicit operation that saves one.
     *
     * <p>The bounds here are structural only: at most {@link #MAX_STEPS} steps, numbers within {@code ±}{@link #NUMBER_LIMIT},
     * a label of at most {@link DraftPreview#MAX_LABEL} characters and distinct bounded targets.
     *
     * @param draft the proposal
     * @param targetIds participants it is used on, distinct; empty for a self draft
     */
    record CombatUseDraft(AbilityDraft draft, List<String> targetIds) implements TypedCommand, Tactical {
        /** Most targets an intention can name: the whole roster. */
        static final int MAX_TARGETS = CombatUseAbility.MAX_TARGETS;
        /** Most steps any draft can have: a frozen ability's operations; a profile may allow fewer. */
        static final int MAX_STEPS = CombatAbility.MAX_OPERATIONS;
        /** Largest magnitude of a draft number on the wire. */
        static final int NUMBER_LIMIT = 999;

        /** Require a structurally bounded draft and distinct, bounded targets. */
        public CombatUseDraft {
            requireStructural(draft);
            targetIds = targetIds.stream().map(target -> text(target, 128)).toList();
            if (targetIds.size() > MAX_TARGETS || new java.util.HashSet<>(targetIds).size() != targetIds.size()) {
                throw new IllegalArgumentException("targets are bounded and distinct");
            }
        }
        /** @return the fixed draft-use identifier */
        public String type() { return "COMBAT_USE_DRAFT"; }
        /** @return the draft in its wire form and the targets; an absent attribute or effect is omitted, never null */
        public Map<String, Object> payload() {
            return Map.of("draft", LearnedRecipes.wire(draft), "targetIds", targetIds);
        }
        /** @return the combat-layer intention, which carries the targets; the candidate comes from the preview */
        public TacticalIntent intent() { return new TacticalIntent.UseDraft(targetIds); }

        /**
         * Require the structural draft bounds shared by every draft command: a label, 1..{@link #MAX_STEPS} steps, numbers
         * within {@code ±}{@link #NUMBER_LIMIT} and bounded texts. Whether the draft fits a profile is the rule gate's question.
         *
         * @throws IllegalArgumentException for a draft outside these bounds
         */
        static void requireStructural(AbilityDraft draft) {
            java.util.Objects.requireNonNull(draft, "draft");
            text(draft.label(), DraftPreview.MAX_LABEL);
            if (draft.steps().isEmpty() || draft.steps().size() > MAX_STEPS || !bounded(draft.maxTargets())
                    || !bounded(draft.range())) {
                throw invalid();
            }
            for (AbilityDraft.Step step : draft.steps()) {
                if (!bounded(step.diceCount()) || !bounded(step.diceSides()) || !bounded(step.flat())
                        || !bounded(step.penetration())) {
                    throw invalid();
                }
                if (step.attribute() != null) {
                    text(step.attribute(), 32);
                }
                if (step.effectId() != null) {
                    text(step.effectId(), 256);
                }
            }
        }

        /** @return whether a draft number lies within the wire bound */
        private static boolean bounded(int value) {
            return value >= -NUMBER_LIMIT && value <= NUMBER_LIMIT;
        }
    }

    /**
     * Learn a creative draft as a versioned recipe (P15.4-B, docs/10 section 9): the explicit exploration operation behind
     * "optional save as a learned reusable ability". The intention is the player's recipe ID and the draft as written; no cost,
     * cooldown or version is part of it. The rule gate previews the draft again under the campaign lock against the creative
     * profile of the player's vocabulary pack, and the commit stores the next version with the derived costs and its
     * provenance. Learning executes nothing: the recipe becomes usable only as a frozen ability of a later fight's entry.
     *
     * @param recipeId the player's name for the recipe, {@code [a-z][a-z0-9-]{0,31}}; learning it again adds a version
     * @param draft the draft, under the bounds of {@link CombatUseDraft#requireStructural}
     */
    record LearnDraft(String recipeId, AbilityDraft draft) implements TypedCommand {
        /** Require a recipe ID of the stored form and a structurally bounded draft. */
        public LearnDraft {
            recipeId = text(recipeId, 32);
            if (!LearnedRecipes.ID.matcher(recipeId).matches()) {
                throw invalid();
            }
            CombatUseDraft.requireStructural(draft);
        }
        /** @return the fixed learning identifier */
        public String type() { return "LEARN_DRAFT"; }
        /** @return the recipe ID and the draft in its wire form */
        public Map<String, Object> payload() {
            return Map.of("recipeId", recipeId, "draft", LearnedRecipes.wire(draft));
        }
    }

    /**
     * Spend points on one advancement choice (P13.6-D, docs/12 section 9): the next rank of a skill, one more point of an
     * attribute, or one unlockable ability. The intention names the choice alone; its cost, the value it reaches and the
     * points that remain are the engine's, so no payload can state them. It is legal in exploration only, because a fight
     * keeps the values it froze at its entry.
     *
     * @param kind {@code skill}, {@code attribute} or {@code ability}
     * @param id canonical skill or ability ID, or the attribute's key
     */
    record AdvanceCharacter(String kind, String id) implements TypedCommand {
        /** Require a known kind and bounded text; whether the choice exists is a rule, not a shape. */
        public AdvanceCharacter {
            kind = text(kind, 16);
            id = text(id, 256);
            if (!Set.of("skill", "attribute", "ability").contains(kind)) {
                throw invalid();
            }
        }
        /** @return the fixed advancement identifier */
        public String type() { return "ADVANCE_CHARACTER"; }
        /** @return the kind and ID of the choice */
        public Map<String, Object> payload() { return Map.of("kind", kind, "id", id); }
        /** @return the same choice for the pure advancement rules */
        public Advancement.Purchase purchase() {
            return switch (kind) {
                case "skill" -> new Advancement.SkillRank(id);
                case "attribute" -> new Advancement.AttributeIncrease(id);
                default -> new Advancement.Unlock(id);
            };
        }
    }

    /**
     * Take one lot that a defeated opponent left (P13.6-E, docs/12 section 8). The intention names the fight and the lot; what
     * the lot holds, whether it is still there and who gets it are the engine's. A lot moves whole and once in a campaign. It is
     * legal in exploration only, at the location of the fight.
     *
     * @param encounterId the settled fight
     * @param lotId the lot ID the pack gives it
     */
    record ClaimLoot(UUID encounterId, String lotId) implements TypedCommand {
        /** Require the identity and bounded text; whether the lot is there is a rule, not a shape. */
        public ClaimLoot {
            if (encounterId == null) {
                throw invalid();
            }
            lotId = text(lotId, 64);
        }
        /** @return the fixed claim identifier */
        public String type() { return "CLAIM_LOOT"; }
        /** @return the fight and the lot */
        public Map<String, Object> payload() { return Map.of("encounterId", encounterId.toString(), "lotId", lotId); }
    }
}
