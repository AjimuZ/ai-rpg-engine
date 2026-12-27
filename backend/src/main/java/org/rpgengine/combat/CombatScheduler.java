package org.rpgengine.combat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.rpgengine.rules.CombatProfile;

/**
 * The fixed initiative-round scheduler of the {@code skirmish-initiative-rounds/1} kernel (P11.2, docs/11 sections
 * 2, 6, 7 and 7.1). Pure: given an encounter state, a legal tactical intention and a source of recorded draws it
 * returns the complete {@link TacticalPlan}; the same inputs always give the same plan.
 *
 * <p><b>Initiative</b> is rolled once, at {@code ENTERING}: each participant in roster order draws two d10 (draw
 * ordinals {@code 2i} and {@code 2i+1}) and adds its frozen initiative modifier. Order is total descending, then
 * finesse descending, then participant ID ascending, and the totals and ranks are stored; nothing re-rolls them.
 *
 * <p><b>Rounds and activations</b>: opening a round increments it and refreshes each active participant's reaction
 * budget once. Activations run in rank order over active participants only (defeated, escaped and surrendered
 * participants are skipped). An activation start grants the profile's action points and resets the speech
 * allowance; its end expires unused points. After the last activation the round ends and adds
 * {@code roundSeconds} of world time. The scheduler then opens the next round, unless the fight is over. Since P11.5 the
 * end of round {@code roundCap} always ends it: the frozen disengagement policy makes an undecided fight a stalemate or an
 * escape ({@link EncounterOutcome}), so no fight waits at its round end and none runs past the cap.
 *
 * <p><b>Terminal predicates</b> (P11.5, docs/11 section 13): {@link EncounterOutcome#decide} is checked after each resolved
 * action, at each activation start and at each round end, and a verdict moves the encounter to {@code OUTCOME_PENDING} with
 * one public {@code ENCOUNTER_OUTCOME_PENDING} event, whether the blow came from the player, an opponent, a reaction or an
 * effect. Those are the only three places the state machine can leave from, so a fight decided at an activation's end passes
 * through the next start without granting points or firing start triggers, or through a round end without round-end ticks.
 * Inside a round the cursor stays set, which tells a stored outcome that the round did not complete and adds no time for it.
 *
 * <p><b>Decision boundaries</b>: the scheduler advances until the player's own activation waits for an action, so
 * an operation never stops at another participant's turn and the player never decides out of turn. Because the player
 * acts once per round, one operation crosses at most one round boundary.
 *
 * <p><b>Player actions</b> keep the activation open: a move, declared action, strike, Guard or item use passes through
 * {@code RESOLVING} and returns to {@code AWAITING_ACTION}, even at zero points, because only the explicit end of the
 * activation passes control (a speech-only utterance still costs nothing). A speech-only utterance changes only the
 * speech count.
 *
 * <p><b>Attacks</b> (P11.3, docs/11 sections 8-9): a strike draws, in this order, the two attack dice, then on a hit
 * each damage die, then on a strong hit the strong-hit die, so a miss reserves no damage draw. Costs and ammunition are
 * paid by the attempt, hit or miss. {@link CombatMath} does the arithmetic. Each strike writes a public
 * {@code STRIKE_RESOLVED} event (dice, score, outcome, damage taken) and an internal {@code STRIKE_CALCULATED} event
 * with the complete calculation and draw ordinals, whose defense, armor and Health values are hidden from the player
 * when they belong to another participant. Zero Health defeats a participant, which is never a death; the schedule
 * then skips it. A defeated participant's activation never starts and its stance ends.
 *
 * <p><b>Non-player tactics</b> are deliberately small until constrained choices and the full fallback exist
 * (P12.3/P12.4): a participant without an attack passes; an armed one first moves one edge toward the nearest opponent
 * when none is in reach, makes at most one strike at the first opponent in reach ({@link TacticCandidates#preference}), and
 * takes the Guard action with what is left. One strike per activation bounds the draws of an operation: nine strikes at
 * seven draws each plus eighteen initiative dice stay well inside {@code DeterministicDraw.MAX_DRAWS}.
 *
 * <p><b>Chosen tactics</b> (P12.3-B): {@link CombatTactics} may choose the activation of an armed participant that can act and
 * has more than one legal candidate. The choice is checked against the {@link TacticCandidates} menu of that very state, then
 * carried out through the same steps as the fixed tactic: a chosen move is followed by one strike at an opponent then in reach
 * and by Guard, a chosen strike by Guard, and a chosen Guard or end of the activation by nothing. So an activation still
 * makes at most one move, one strike and one Guard. A choice the menu does not list, or none, leaves the activation to the
 * fixed tactic. Each asked activation writes one internal {@code TACTIC_DECIDED}, and the receipt summary carries at most one
 * public notice code of a fallback. With {@link CombatTactics#FIXED} nothing is asked and nothing is written.
 *
 * <p><b>The opening strike</b> resolves once in the initiative operation: under {@code first} right after round one
 * opens, paid by granting fewer points at the player's round-one activation, and under {@code initiative} when that
 * activation starts. Its legality is judged at the slot, because the target may have moved or fallen by then. A strike
 * that cannot be made at its slot lapses with its public reason, costing nothing; so does one whose slot never comes,
 * where the fight ends ({@code ATTACKER_DOWN} for a fallen attacker, otherwise {@code ENCOUNTER_ENDED}). Either way
 * {@code opening_status} ends {@code RESOLVED}.
 *
 * <p><b>Reactions</b> (P11.4, docs/11 section 10) are predeclared and fire inside the action that provokes them: the
 * reactor's stored policy decides, never a choice after seeing a roll. Simultaneous reactions run by declared priority,
 * then initiative order, then participant ID. Depth is one: while a reaction resolves no other reaction is considered, so a
 * counter strike can never be braced or countered. A reaction that lacks its Focus, is prevented, cannot reach or would
 * not improve the defense spends nothing. Reactions per operation are bounded by {@link #MAX_REACTIONS}, and a counter
 * also needs room in the draw budget ({@link #COUNTER_DRAW_CEILING}), so every mandatory strike of the operation still fits.
 *
 * <p><b>Effects</b> (P11.4, docs/11 section 11) tick at their declared phase, simultaneous ones ordered by
 * {@link CombatEffects#order}. An effect applied while a phase is being processed first fires at a later trigger, and an
 * effect cannot apply another one, so automatic processing cannot loop; {@link #MAX_AUTOMATIC_EFFECTS} still bounds it per
 * operation, skipping the ticks beyond it with a public mark rather than failing the fight. An attack runs: declared
 * action ticks, {@code attacked} reactions, pre-roll ticks, the dice, hit reactions, damage, post-hit effects, defeat,
 * post-damage effects and {@code damaged} reactions. A tick that fells the actor at an activation start leaves it no points.
 *
 * <p><b>Social attempts and negotiation</b> (P11.5, docs/11 section 7.1): a social action pays its declared cost and, when
 * it declares a check, draws two recorded dice for a public {@code SOCIAL_CHECK_RESOLVED} and an internal
 * {@code SOCIAL_CHECK_CALCULATED} holding the difficulty and margin. A negotiation then gets {@link Negotiation#respond}'s
 * public {@code NEGOTIATION_RESPONDED}. A response other than a refusal puts terms on the table as one stored offer and
 * changes nothing else. The offer stands while the player only speaks or sets a reaction policy, and lapses with a public
 * {@code OFFER_LAPSED} when the activation ends or the player takes any other action, so nobody can strike first and accept
 * afterwards. Only an explicit answer ends it: declining is free and stays at the decision, and accepting pays what the terms
 * declare, then applies them. A truce is stored for the terminal predicates, and a surrender leaves the fight as a defeat
 * would, without the zero Health: stance and held effects end, and it takes no further activation. A surrendered
 * participant stays addressable by voice but can no longer be attacked or agree to more.
 *
 * <p><b>Ready/equip and Assess</b> (P11.5, docs/11 section 7, ADR 0034) are player actions like the others: they pay their
 * cost, pass through {@code RESOLVING}, run the declared-action ticks, take an offer off the table and return to the decision.
 * Readying takes over the equipment-derived values the commands layer computed ({@link #ready}); a tick that fells the
 * player first readies nothing. An assessment draws two recorded dice against the target's effective Resistance and reveals
 * the target's fighting values only on success, in a public {@code ASSESSMENT_RESOLVED}, with the difficulty and margin in
 * an internal {@code ASSESSMENT_CALCULATED}. Neither provokes a reaction.
 *
 * <p><b>Withdraw</b> (P11.5, docs/11 section 7, ADR 0035) is a move toward an escape zone at {@link TacticalRules#withdrawCost}:
 * it pays, runs the declared-action ticks and takes an offer off the table like a move, but no {@code leavesZone} reaction is
 * considered for it, so nobody answers the player leaving. It sets no status and decides nothing itself: arriving in an
 * escape zone ends the fight only through {@link EncounterOutcome#decide}, in its usual order.
 *
 * <p><b>Settlement</b> (P11.5, docs/11 section 14, ADR 0036) is the player's explicit confirmation of a fight waiting at
 * {@code OUTCOME_PENDING}. It decides the verdict again from the committed state, adds the unfinished round's seconds once
 * when the fight ended inside a round, ends every combat effect and stance, and passes {@code SETTLED} to stop at
 * {@code NARRATIVE_RESUME} with one public {@code ENCOUNTER_SETTLED} event. It draws nothing, runs no effect phase and changes
 * no pool, zone or standing.
 */
public final class CombatScheduler {
    /** Sides of each initiative die (kernel). */
    static final int INITIATIVE_SIDES = CombatProfile.INITIATIVE_SIDES;

    /** Most automatic effect ticks of one operation; a fight of many long-lasting effects skips the rest visibly. */
    static final int MAX_AUTOMATIC_EFFECTS = 64;
    /** Most reactions of one operation, which bounds its events. */
    static final int MAX_REACTIONS = 12;
    /**
     * A counter strike is considered only while the operation has used at most this many draws: 128 durable draws, less
     * seven for this strike, less seven each for the eight other participants' strikes and the opening strike that may
     * still follow.
     */
    static final int COUNTER_DRAW_CEILING = 58;
    /** Public notice of a choice the menu does not list, the code the tactic fallback gives an invalid choice. */
    static final String STALE_NOTICE = "tactic-fallback.invalid";

    /** Static entry point only. */
    private CombatScheduler() {
    }

    /** Source of recorded draws for the operation. */
    @FunctionalInterface
    public interface Dice {
        /**
         * Reserve or replay one draw.
         *
         * @param ordinal 0-based ordinal within the operation
         * @param sides faces of the die
         * @return a value in {@code 1..sides}; the same ordinal of the same operation always gives the same value
         */
        int value(int ordinal, int sides);
    }

    /**
     * Resolve one tactical intention with the fixed tactic for every non-player participant.
     *
     * @param state the encounter as read under the campaign lock
     * @param intent an intention {@link TacticalRules#refusal} accepts for {@code state}
     * @param dice recorded draws, used by the initiative roll, attacks, social checks and assessments
     * @return the complete plan
     * @throws IllegalStateException when the intention is refused (the rule gate should have stopped it) or a draw
     *         lies outside its die
     */
    public static TacticalPlan apply(EncounterState state, TacticalIntent intent, Dice dice) {
        return apply(state, intent, dice, CombatTactics.FIXED);
    }

    /**
     * Resolve one tactical intention.
     *
     * @param state the encounter as read for the operation
     * @param intent an intention {@link TacticalRules#refusal} accepts for {@code state}
     * @param dice recorded draws, used by the initiative roll, attacks, social checks and assessments
     * @param tactics who decides the activations of non-player participants; asked at most once per activation
     * @return the complete plan, the same for the same inputs and the same choices
     * @throws IllegalStateException when the intention is refused (the rule gate should have stopped it) or a draw
     *         lies outside its die
     */
    public static TacticalPlan apply(EncounterState state, TacticalIntent intent, Dice dice, CombatTactics tactics) {
        var refusal = TacticalRules.refusal(state, intent);
        if (refusal != null) {
            throw new IllegalStateException("validated tactical intention is refused: " + refusal);
        }
        var run = new Run(state);
        // Any of these can draw since P11.4: even a move can provoke a counter strike.
        run.draws(dice);
        run.tactics = java.util.Objects.requireNonNull(tactics, "tactics");
        switch (intent) {
            case TacticalIntent.RollInitiative roll -> {
                run.initiative();
                run.advance();
            }
            case TacticalIntent.EndActivation end -> {
                run.endActivation(true);
                run.advance();
            }
            case TacticalIntent.MoveZone move -> run.move(move.zone());
            case TacticalIntent.Withdraw withdraw -> run.withdraw(withdraw.zone());
            case TacticalIntent.Speech speech -> run.speak(speech);
            case TacticalIntent.Interact interact -> run.interact(interact);
            case TacticalIntent.Strike strike -> run.playerStrike(strike);
            case TacticalIntent.Guard guard -> run.playerGuard();
            case TacticalIntent.UseAbility use -> run.playerAbility(use);
            case TacticalIntent.SetReactionPolicy policy -> run.setPolicy(policy);
            case TacticalIntent.AnswerOffer answer -> run.answer(answer);
            case TacticalIntent.Assess assess -> run.assess(assess);
            case TacticalIntent.Settle settle -> run.settleEncounter();
            case TacticalIntent.UseItem use -> throw new IllegalStateException("an item use needs its resolved outcome");
            case TacticalIntent.Ready ready -> throw new IllegalStateException("readying needs its resolved equipment");
            case TacticalIntent.UseDraft draft -> throw new IllegalStateException("a draft needs its previewed candidate");
        }
        return run.plan();
    }

    /**
     * Resolve the player's draft (P15.4-B, docs/10 section 9) from the candidate ability the commands layer previewed under
     * the campaign lock. It runs exactly like a frozen ability: it pays the candidate's points and Focus, records the use
     * under the reserved candidate ID, announces {@code COMBAT_ABILITY_USED} and runs the operations with recorded draws. The
     * scheduler reads no pack data and learns nothing: the candidate exists only in this plan.
     *
     * @param state the encounter as read under the campaign lock
     * @param intent the player's draft intention
     * @param candidate the previewed ability, which {@link TacticalRules#draftRefusal} must accept for {@code state}
     * @param dice recorded draws for its operations' dice
     * @return the complete plan
     * @throws IllegalStateException when the draft is refused (the rule gate should have stopped it) or a draw lies outside
     *         its die
     */
    public static TacticalPlan useDraft(EncounterState state, TacticalIntent.UseDraft intent, CombatAbility candidate,
            Dice dice) {
        var refusal = TacticalRules.draftRefusal(state, intent, candidate);
        if (refusal != null) {
            throw new IllegalStateException("validated draft is refused: " + refusal);
        }
        var run = new Run(state);
        run.draws(dice);
        run.playerAbility(candidate, intent.targets());
        return run.plan();
    }

    /**
     * What a Ready/equip action changes, as the commands layer resolved it from the pinned item data and the player's
     * equipment rows (P11.5). The scheduler only charges the action and takes over these values; it reads no pack data.
     *
     * @param instance item instance put on or taken off
     * @param definition its canonical item definition
     * @param slot the equipment slot it occupies or leaves
     * @param equip true when it is put on
     * @param gear the player's equipment-derived values once the change is made
     * @param ammunition the player's unworn stacks of what the readied attacks consume, in identity order, once the change is
     *        made, so this operation's options already show the new weapons' ammunition
     */
    public record ReadyOutcome(java.util.UUID instance, String definition, String slot, boolean equip, ReadiedGear gear,
            List<EncounterState.Ammunition> ammunition) {
        /** Require identities; copy the stacks. */
        public ReadyOutcome {
            java.util.Objects.requireNonNull(instance, "instance");
            java.util.Objects.requireNonNull(definition, "definition");
            java.util.Objects.requireNonNull(slot, "slot");
            java.util.Objects.requireNonNull(gear, "gear");
            ammunition = List.copyOf(ammunition);
        }
    }

    /**
     * Resolve a Ready/equip action whose equipment change the commands layer already checked.
     *
     * @param state the encounter as read under the campaign lock
     * @param intent an intention {@link TacticalRules#refusal} accepts for {@code state}
     * @param outcome the resolved change, which must say the same thing as the intention
     * @param dice recorded draws for the run; nothing draws today, because readying provokes no reaction
     * @return the complete plan; the player's update holds the new values unless a declared-action tick felled the player
     *         first, in which case nothing was readied and the plan stops at {@code OUTCOME_PENDING} with that fall
     * @throws IllegalStateException when the intention is refused or contradicts the outcome
     */
    public static TacticalPlan ready(EncounterState state, TacticalIntent.Ready intent, ReadyOutcome outcome, Dice dice) {
        var refusal = TacticalRules.refusal(state, intent);
        if (refusal != null) {
            throw new IllegalStateException("validated tactical intention is refused: " + refusal);
        }
        if (intent.equip() != outcome.equip()) {
            throw new IllegalStateException("the resolved equipment change contradicts the intention");
        }
        var run = new Run(state);
        run.draws(dice);
        run.ready(outcome);
        return run.plan();
    }

    /**
     * What a pinned item's use contract did, as the commands layer resolved it with the catalog. The scheduler only
     * charges the action and takes over the resulting Health values; it reads no pack data.
     *
     * @param definition canonical item definition used
     * @param playerHealth the player's Health after the effects, above the pool's minimum
     * @param targetHealth the targeted ally's encounter-local Health after the effects, or null without such a target
     * @param healed Health the effects restored to the targeted ally
     */
    public record ItemOutcome(String definition, int playerHealth, Integer targetHealth, long healed) {
        /** Require the item. */
        public ItemOutcome {
            java.util.Objects.requireNonNull(definition, "definition");
        }
    }

    /**
     * Resolve the action of using an item whose effects the commands layer already calculated.
     *
     * @param state the encounter as read under the campaign lock
     * @param intent an intention {@link TacticalRules#refusal} accepts for {@code state}
     * @param outcome the item's resolved effects
     * @param dice recorded draws for the run; nothing draws today, because no reaction answers an item and a player it
     *        fells ends the fight
     * @param firstDraw the operation's first draw ordinal the item's own effects did not use
     * @return the complete plan; a player the item itself left at zero Health is defeated and the plan stops at
     *         {@code OUTCOME_PENDING} with that defeat, so no other participant acts after it
     * @throws IllegalStateException when the intention is refused
     */
    public static TacticalPlan useItem(EncounterState state, TacticalIntent.UseItem intent, ItemOutcome outcome,
            Dice dice, int firstDraw) {
        var refusal = TacticalRules.refusal(state, intent);
        if (refusal != null) {
            throw new IllegalStateException("validated tactical intention is refused: " + refusal);
        }
        var run = new Run(state);
        run.draws(dice);
        run.nextDraw = firstDraw;
        run.playerItem(intent, outcome);
        return run.plan();
    }

    /** Mutable working copy of one encounter during a single resolution. */
    private static final class Run {
        private final EncounterState base;
        private final CombatProfile profile;
        /** The operation's recorded draws; set by the intentions that can draw. */
        private Dice dice = (ordinal, sides) -> {
            throw new IllegalStateException("this intention draws no dice");
        };
        private final Map<String, Working> participants = new LinkedHashMap<>();
        private final List<TacticalPlan.Step> steps = new ArrayList<>();
        private final List<TacticalPlan.Note> notes = new ArrayList<>();
        private EncounterPhase phase;
        private int round;
        private Integer cursor;
        private Integer points;
        private int speech;
        private final List<EncounterAction.Passage> passages;
        private long elapsed;
        private String openingStatus;
        /** Points the {@code first} opening strike took from the player's round-one activation, until it starts. */
        private int openingCharge;
        /** Next durable draw ordinal of this operation. */
        private int nextDraw;
        private final List<EncounterState.Ammunition> ammunition;
        private final Map<java.util.UUID, TacticalPlan.AmmunitionUse> spent = new LinkedHashMap<>();
        private final List<Object> strikes = new ArrayList<>();
        private final Map<String, CombatEffect> library;
        private int effectsApplied;
        /** Automatic ticks of this operation. */
        private int automatic;
        /** Whether the automatic bound was reached and announced. */
        private boolean bounded;
        /** Reactions of this operation. */
        private int reactionsFired;
        /** True while a reaction resolves: the kernel's depth of one, so nothing it does can provoke another. */
        private boolean reacting;
        /** Counts the attacks and actions of this operation, for trigger keys that one round can repeat. */
        private int actionIndex;
        /** Public lines waiting for the next {@code EFFECTS_RESOLVED}. */
        private final List<Object> effectLines = new ArrayList<>();
        /** Lines naming hidden values, waiting for the next internal {@code EFFECTS_CALCULATED}. */
        private final List<Object> hiddenLines = new ArrayList<>();
        /** The verdict this operation reached, for the receipt; null while the fight goes on. */
        private EncounterOutcome outcome;
        /** Terms on the table; null when none wait for an answer. */
        private Negotiation.Offer offer;
        /** The truce the player accepted; null without one. */
        private Negotiation.Agreement agreement;
        /** What this operation's social attempt or answer did, for the receipt; null without one. */
        private Map<String, Object> social;
        /** What this operation's Ready/equip action changed, for the receipt; null without one. */
        private Map<String, Object> readiedLine;
        /** What this operation's assessment found, for the receipt; null without one. */
        private Map<String, Object> assessment;
        /** What this operation's settlement finalized, for the receipt; null without one. */
        private Map<String, Object> settlement;
        /** Who decides the activations of non-player participants. */
        private CombatTactics tactics = CombatTactics.FIXED;
        /** Public notice code of the first activation whose choice could not be used; null when every one could. */
        private String tacticNotice;

        /** Give the run the operation's draws. */
        void draws(Dice source) {
            dice = source;
        }

        /** Copy the state. */
        Run(EncounterState state) {
            base = state;
            profile = state.profile();
            phase = state.phase();
            round = state.round();
            cursor = state.cursor();
            points = state.actionPoints();
            speech = state.speechUsed();
            passages = new ArrayList<>(state.passages());
            openingStatus = state.openingStatus();
            ammunition = new ArrayList<>(state.ammunition());
            library = state.effects();
            effectsApplied = state.effectsApplied();
            offer = state.openOffer();
            agreement = state.agreement();
            for (var participant : state.participants()) {
                participants.put(participant.id(), new Working(participant));
            }
        }

        /** Roll and store initiative, announce the order, seed the effects the participants came with, open round one. */
        void initiative() {
            var rolled = new ArrayList<Working>();
            for (Working participant : participants.values()) {
                int first = draw(INITIATIVE_SIDES);
                int second = draw(INITIATIVE_SIDES);
                participant.dice = List.of(first, second);
                participant.initiative = first + second + participant.source.initiativeModifier();
                rolled.add(participant);
            }
            // Total descending, then finesse descending, then stable participant ID ascending (docs/11 section 6).
            rolled.sort(Comparator.comparingInt((Working w) -> -w.initiative)
                    .thenComparingInt(w -> -w.source.finesse())
                    .thenComparing(w -> w.source.id()));
            var order = new ArrayList<Object>();
            for (int rank = 0; rank < rolled.size(); rank++) {
                Working participant = rolled.get(rank);
                participant.rank = rank;
                var line = new TreeMap<String, Object>();
                line.put("participantId", participant.source.id());
                line.put("dice", participant.dice);
                line.put("modifier", participant.source.initiativeModifier());
                line.put("total", participant.initiative);
                order.add(line);
            }
            note("INITIATIVE_ROLLED", Map.of("encounterId", base.id().toString(), "order", order), false);
            for (Working participant : participants.values()) {
                for (String condition : participant.source.sheet().conditions()) {
                    // A condition without a combat block changes nothing here: it keeps its exploration meaning.
                    if (library.containsKey(condition)) {
                        applyEffect(participant, condition, null);
                    }
                }
            }
            flush("entry");
            openRound();
            if (pendingOpening() && base.opening() == OpeningPolicy.FIRST) {
                // Before the first activation: the blow moves ahead, its price stays in the player's own activation.
                if (openingStrike(false)) {
                    openingCharge = profile.value("strikeCost");
                }
            }
        }

        /** @return whether a declared opening strike still waits for its slot */
        private boolean pendingOpening() {
            return "PENDING".equals(openingStatus);
        }

        /**
         * Make the declared opening strike at its slot, or let it lapse with its public reason, paying nothing.
         *
         * @param charge whether to spend the strike's points from the activation in progress
         * @return whether the strike was made
         */
        private boolean openingStrike(boolean charge) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            Working target = participants.get(base.openingTarget());
            var current = state();
            var attacker = current.player();
            var victim = current.participant(target.source.id());
            CombatAttack chosen = null;
            String reason = player.status != EncounterState.Status.ACTIVE ? "ATTACKER_DOWN"
                    : current.prevented(attacker, CombatEffect.Prevents.ACTIONS) ? "PREVENTED"
                    : attacker.sheet().attacks().isEmpty() ? "NO_ATTACK" : null;
            boolean able = player.status == EncounterState.Status.ACTIVE
                    && !current.prevented(attacker, CombatEffect.Prevents.ACTIONS);
            for (CombatAttack attack : able ? attacker.sheet().attacks() : List.<CombatAttack>of()) {
                var block = TacticalRules.attackBlock(current.space(), attacker, attack, victim);
                boolean armed = attack.ammunition() == null || current.ammunitionOf(attack.ammunition()) > 0;
                if (block == null && armed) {
                    chosen = attack;
                    break;
                }
                reason = reason != null ? reason : block != null ? block.name() : "NO_AMMUNITION";
            }
            openingStatus = "RESOLVED";
            if (chosen == null) {
                lapse(reason);
                if (charge) {
                    step(phase);
                }
                return false;
            }
            int cost = profile.value("strikeCost");
            if (charge) {
                points -= cost;
                step(EncounterPhase.RESOLVING);
            }
            strike(player, chosen, target, cost, true, true);
            if (charge && !concluded()) {
                step(EncounterPhase.AWAITING_ACTION);
            }
            return true;
        }

        /** Announce that the opening strike cannot be made; it spends and draws nothing. */
        private void lapse(String reason) {
            note("OPENING_STRIKE_LAPSED", activation(participants.get(EncounterTemplate.PLAYER))
                    .put("targetId", base.openingTarget()).put("reason", reason).build(), true);
        }

        /**
         * Continue the schedule until the player's decision or a terminal predicate. A player out of the fight always has a
         * verdict, and so does a fight at the end of its last allowed round (the round cap is a predicate since P11.5), so the
         * schedule never runs on without one and never opens a round beyond the cap.
         */
        void advance() {
            for (int guard = 0; guard < TacticalPlan.MAX_STEPS; guard++) {
                switch (phase) {
                    case ROUND_OPEN -> next(-1);
                    case AWAITING_ACTION -> {
                        Working acting = acting();
                        if (acting.source.player()) {
                            return;
                        }
                        tactic(acting);
                        if (phase == EncounterPhase.OUTCOME_PENDING) {
                            return;
                        }
                        endActivation(false);
                    }
                    case ACTOR_END -> next(cursor);
                    case ROUND_END -> {
                        if (concluded()) {
                            return;
                        }
                        openRound();
                    }
                    case OUTCOME_PENDING -> {
                        return;
                    }
                    default -> throw new IllegalStateException("the scheduler cannot continue from " + phase);
                }
            }
            throw new IllegalStateException("the schedule did not reach a decision within its step bound");
        }

        /**
         * Move to {@code OUTCOME_PENDING} when a terminal predicate holds. The caller stands at a phase with that arrow.
         *
         * @return whether the fight is over
         */
        private boolean concluded() {
            var verdict = EncounterOutcome.decide(state());
            if (verdict == null) {
                return false;
            }
            conclude(verdict);
            return true;
        }

        /** Record the verdict; a declared opening strike still waiting for its slot lapses, because the slot never comes. */
        private void conclude(EncounterOutcome verdict) {
            if (pendingOpening()) {
                openingStatus = "RESOLVED";
                lapse(participants.get(EncounterTemplate.PLAYER).status != EncounterState.Status.ACTIVE
                        ? "ATTACKER_DOWN" : "ENCOUNTER_ENDED");
            }
            outcome = verdict;
            step(EncounterPhase.OUTCOME_PENDING);
            var payload = new TreeMap<String, Object>(verdict.publicForm());
            payload.put("encounterId", base.id().toString());
            payload.put("round", round);
            note("ENCOUNTER_OUTCOME_PENDING", payload, false);
        }

        /**
         * Settle the decided fight once (ADR 0036). The verdict comes from the committed state, so the stored fight, never the
         * request, says how it ended; a state without one breaks the guarantee that only a verdict reaches the outcome. A cursor
         * still set means the fight ended inside a round, which runs to its boundary here once: its seconds are added and no
         * phase runs, so no effect ticks for them. Every combat effect and Guard stance ends with the fight and is listed, since
         * no pack declares a conversion to exploration. Pools, zones and standings stay exactly as the fight left them.
         *
         * @throws IllegalStateException when the stored fight has no verdict
         */
        void settleEncounter() {
            var verdict = EncounterOutcome.decide(state());
            if (verdict == null) {
                throw new IllegalStateException("a fight waiting for settlement has no verdict");
            }
            outcome = verdict;
            elapsed = cursor != null ? profile.roundSeconds() : 0;
            var ended = new ArrayList<Object>();
            var standing = new ArrayList<Object>();
            for (Working participant : participants.values()) {
                for (CombatEffects.Active active : participant.effects) {
                    ended.add(Map.of("participantId", participant.source.id(), "effectId", active.effectId(),
                            "stacks", active.stacks()));
                }
                participant.effects = new ArrayList<>();
                participant.guarding = false;
                standing.add(Map.of("participantId", participant.source.id(), "side", participant.source.side().wire(),
                        "zone", participant.zone, "status", participant.status.name()));
            }
            // No activation outlives the fight.
            cursor = null;
            points = null;
            step(EncounterPhase.SETTLED);
            var payload = new TreeMap<String, Object>(verdict.publicForm());
            payload.put("encounterId", base.id().toString());
            payload.put("round", round);
            payload.put("seconds", elapsed);
            payload.put("participants", standing);
            payload.put("effectsEnded", ended);
            note("ENCOUNTER_SETTLED", payload, true);
            settlement = Map.of("seconds", elapsed, "effectsEnded", List.copyOf(ended));
            step(EncounterPhase.NARRATIVE_RESUME);
        }

        /**
         * Start the next active participant after a rank, or end the round when none is left. A fight already decided starts
         * nobody: the row passes through {@code ACTOR_START} with no points, because the state machine leads to the outcome
         * only from there, and no start trigger fires. That also covers a round whose opening ticks felled everyone.
         */
        private void next(int after) {
            Working next = participants.values().stream()
                    .filter(w -> w.rank != null && w.rank > after && w.status == EncounterState.Status.ACTIVE)
                    .min(Comparator.comparingInt(w -> w.rank)).orElse(null);
            var verdict = EncounterOutcome.decide(state());
            if (verdict != null && (next != null || phase == EncounterPhase.ROUND_OPEN)) {
                cursor = next != null ? next.rank : 0;
                points = 0;
                step(EncounterPhase.ACTOR_START);
                conclude(verdict);
                return;
            }
            if (next == null) {
                endRound(verdict != null);
                return;
            }
            cursor = next.rank;
            speech = 0;
            // Effects tied to the participant's next activation expire first (docs/11 section 6), then its start
            // triggers run, and only a participant that can still act receives usable points.
            next.guarding = false;
            expireUntil(next);
            fire(CombatEffect.Phase.ACTIVATION_START, List.of(next), "");
            flush(CombatEffect.Phase.ACTIVATION_START.wire());
            boolean able = next.status == EncounterState.Status.ACTIVE
                    && !CombatEffects.prevents(next.effects, library, CombatEffect.Prevents.ACTIONS);
            points = able ? profile.actionPoints() : 0;
            if (next.source.player()) {
                points = Math.max(0, points - openingCharge);
                openingCharge = 0;
            }
            step(EncounterPhase.ACTOR_START);
            note("ACTIVATION_STARTED", activation(next).put("actionPoints", points).build(), next.source.player());
            if (concluded()) {
                return;
            }
            step(EncounterPhase.AWAITING_ACTION);
            if (next.source.player() && pendingOpening()) {
                openingStrike(true);
            }
        }

        /** End the acting participant's activation: unused points and any offer still on the table expire. */
        void endActivation(boolean byPlayer) {
            Working acting = acting();
            int unused = points;
            points = 0;
            lapseOffer("ACTIVATION_ENDED");
            fire(CombatEffect.Phase.ACTIVATION_END, List.of(acting), "");
            var counted = CombatEffects.afterActivation(acting.effects, library);
            acting.effects = new ArrayList<>(counted.kept());
            counted.expired().forEach(active -> ended(acting, active, "EXPIRED"));
            flush(CombatEffect.Phase.ACTIVATION_END.wire());
            step(EncounterPhase.ACTOR_END);
            note("ACTIVATION_ENDED", activation(acting).put("unusedActionPoints", unused).build(), byPlayer);
        }

        /**
         * Close the round and add its world time.
         *
         * @param decided whether a terminal predicate already holds: the round still took its time, but no tick of a fight
         *        already over can change its result
         */
        private void endRound(boolean decided) {
            cursor = null;
            points = null;
            speech = 0;
            elapsed += profile.roundSeconds();
            if (!decided) {
                fire(CombatEffect.Phase.ROUND_END, standing(), "");
                for (Working participant : participants.values()) {
                    var after = CombatEffects.afterRound(participant.effects, library, profile.roundSeconds());
                    participant.effects = new ArrayList<>(after.kept());
                    after.expired().forEach(active -> ended(participant, active, "EXPIRED"));
                }
                flush(CombatEffect.Phase.ROUND_END.wire());
            }
            step(EncounterPhase.ROUND_END);
            note("ROUND_ENDED", Map.of("encounterId", base.id().toString(), "round", round,
                    "seconds", profile.roundSeconds()), false);
        }

        /** Open the next round: its number grows by one, reaction budgets refresh once and nobody has been struck in it. */
        private void openRound() {
            round++;
            for (Working participant : participants.values()) {
                if (participant.status == EncounterState.Status.ACTIVE) {
                    participant.reactions = profile.reactionsPerRound();
                }
                participant.struck = 0;
            }
            step(EncounterPhase.ROUND_OPEN);
            note("ROUND_STARTED", Map.of("encounterId", base.id().toString(), "round", round), false);
            fire(CombatEffect.Phase.ROUND_OPEN, standing(), "");
            flush(CombatEffect.Phase.ROUND_OPEN.wire());
        }

        /** @return the participants still standing, in roster order */
        private List<Working> standing() {
            return participants.values().stream().filter(w -> w.status == EncounterState.Status.ACTIVE).toList();
        }

        /** Move the player across one edge; an opponent's declared reaction can fell it before it leaves. */
        void move(String zone) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            int cost = TacticalRules.moveCost(base, zone);
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            traverse(player, zone, cost, true);
            settle();
        }

        /**
         * The player's Withdraw action (P11.5, ADR 0035): pay its price and cross one edge toward an escape zone. It runs the
         * declared-action ticks like any paid action, then arrives without considering any {@code leavesZone} reaction, which
         * is the only movement trigger the kernel supports; the public event names no reaction, so an opponent's hidden
         * reactions stay hidden. Reaching an escape zone is decided afterwards by the terminal predicates alone.
         */
        void withdraw(String zone) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            int cost = TacticalRules.withdrawCost(base, zone);
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            String from = player.zone;
            if (declare(player)) {
                player.zone = zone;
                note("PARTICIPANT_WITHDREW", activation(player).put("from", from).put("to", zone).put("actionPoints", cost)
                        .put("remainingActionPoints", points).build(), true);
            }
            settle();
        }

        /**
         * Cross one edge inside a resolving step: the mover declares, an opponent's declared reaction answers it leaving,
         * and a mover still standing arrives. The blow lands while the mover is still in the zone it is leaving.
         */
        private void traverse(Working mover, String zone, int cost, boolean byPlayer) {
            String from = mover.zone;
            if (!declare(mover)) {
                return;
            }
            var provocation = new Provocation(mover, null, null);
            react(CombatReaction.Trigger.LEAVES_ZONE, provocation, null);
            flush("movement");
            if (mover.status == EncounterState.Status.ACTIVE) {
                mover.zone = zone;
                note("PARTICIPANT_MOVED", activation(mover).put("from", from).put("to", zone).put("actionPoints", cost)
                        .put("remainingActionPoints", points).build(), byPlayer);
            }
        }

        /**
         * Return to the decision after the player's action, or stop at the outcome when the action decided the fight, as one
         * that left the player out of the fight always does.
         */
        private void settle() {
            flush("action");
            if (!concluded()) {
                step(EncounterPhase.AWAITING_ACTION);
            }
        }

        /**
         * The part of a trigger key that separates triggers one round can repeat: one operation's row version never recurs,
         * and the index separates the actions inside it.
         */
        private String repeatable() {
            actionIndex++;
            return ":v" + base.rowVersion() + "a" + actionIndex;
        }

        /** Fire the actor's declared-action ticks. @return whether the actor still stands to carry the action out */
        private boolean declare(Working actor) {
            fire(CombatEffect.Phase.ACTION_DECLARED, List.of(actor), repeatable());
            flush(CombatEffect.Phase.ACTION_DECLARED.wire());
            return actor.status == EncounterState.Status.ACTIVE;
        }

        /** Store one predeclared policy; nothing else changes, and it costs nothing. */
        void setPolicy(TacticalIntent.SetReactionPolicy policy) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            player.policies.put(policy.reaction(), policy.policy());
            step(phase);
            note("REACTION_POLICY_SET", activation(player).put("reactionId", policy.reaction())
                    .put("policy", policy.policy().canonicalForm()).build(), true);
        }

        /** Record one speech-only utterance; nothing else changes. */
        void speak(TacticalIntent.Speech words) {
            speech++;
            step(phase);
            note("COMBAT_SPEECH", activation(participants.get(EncounterTemplate.PLAYER))
                    .put("recipientId", words.recipient()).put("text", words.text()).build(), true);
        }

        /**
         * Attempt a declared action: pay its cost and either set a scene action's passage or carry out a social action's
         * declared check and response. A new attempt replaces whatever was on the table, because taking it declines by acting.
         */
        void interact(TacticalIntent.Interact interact) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            var action = base.action(interact.action());
            lapseOffer("ACTION_TAKEN");
            points -= action.cost();
            step(EncounterPhase.RESOLVING);
            if (declare(player)) {
                var announced = activation(player).put("actionId", action.id())
                        .put("kind", action.kind().wire()).put("actionPoints", action.cost())
                        .put("remainingActionPoints", points);
                if (action.kind() == EncounterAction.Kind.SOCIAL) {
                    announced.put("intent", action.intent().wire()).put("targetId", interact.target());
                    note("INTERACTION_ATTEMPTED", announced.build(), true);
                    socialOutcome(player, action, participants.get(interact.target()));
                } else {
                    var passage = action.passage();
                    passages.removeIf(set -> set.covers(passage.from(), passage.to()));
                    passages.add(passage);
                    announced.put("passage", Map.of("from", passage.from(), "to", passage.to(), "blocked", passage.blocked()));
                    note("INTERACTION_ATTEMPTED", announced.build(), true);
                }
            }
            settle();
        }

        /**
         * Resolve what a social attempt declares beyond its cost: the recorded check, then a negotiation's response, which at
         * most puts terms on the table. An action declaring neither leaves no trace in the receipt, as before P11.5.
         */
        private void socialOutcome(Working player, EncounterAction action, Working recipient) {
            if (action.check() == null && action.terms() == null) {
                return;
            }
            social = new TreeMap<>();
            social.put("actionId", action.id());
            social.put("targetId", recipient.source.id());
            var roll = action.check() == null ? null : socialCheck(player, action, recipient);
            var response = Negotiation.respond(action, roll);
            if (response == null) {
                return;
            }
            var responded = activation(recipient).put("actionId", action.id()).put("response", response.name());
            social.put("response", response.name());
            if (response != Negotiation.Response.REFUSED) {
                offer = Negotiation.offer(action, response, recipient.source.id(), base.rowVersion());
                responded.put("offerId", offer.id()).put("termsId", offer.terms().id())
                        .put("termsKind", offer.terms().kind().wire()).put("cost", offer.terms().cost());
                social.put("offerId", offer.id());
            }
            note("NEGOTIATION_RESPONDED", responded.build(), false);
        }

        /**
         * Draw and record a declared social check: {@code 2d10 + role + rank} against the fixed difficulty or the recipient's
         * effective Resistance. The public event states the dice and whether it worked; the difficulty and margin are hidden,
         * because either can stand for the recipient's Resistance.
         *
         * @return the roll; a strong result is one that meets the profile's {@code strongHitMargin}
         */
        private CombatMath.Roll socialCheck(Working player, EncounterAction action, Working recipient) {
            var check = action.check();
            int difficulty = check.difficulty() != null ? check.difficulty()
                    : CombatMath.resistance(recipient.source.sheet().resistance(),
                            CombatEffects.resistance(recipient.effects, library), profile.value("situationalGuardCap"));
            var ordinals = new ArrayList<Object>();
            int first = recorded(INITIATIVE_SIDES, ordinals);
            int second = recorded(INITIATIVE_SIDES, ordinals);
            int attribute = player.source.sheet().role(check.attribute());
            var roll = CombatMath.attack(first, second, attribute, check.rank(), 0, profile.value("situationalModifierCap"),
                    difficulty, profile.value("strongHitMargin"), true);
            note("SOCIAL_CHECK_RESOLVED", activation(player).put("actionId", action.id())
                    .put("targetId", recipient.source.id()).put("dice", List.of(first, second)).put("total", roll.total())
                    .put("success", roll.hit()).put("drawOrdinals", ordinals).build(), true);
            notes.add(new TacticalPlan.Note("SOCIAL_CHECK_CALCULATED", activation(player).put("actionId", action.id())
                    .put("targetId", recipient.source.id()).put("drawOrdinals", ordinals).put("attributeRole", check.attribute())
                    .put("attributeValue", attribute).put("rank", check.rank()).put("total", roll.total())
                    .put("difficulty", difficulty).put("margin", roll.margin()).put("success", roll.hit())
                    .put("strong", roll.strong()).build(), true, true));
            social.put("total", roll.total());
            social.put("success", roll.hit());
            return roll;
        }

        /**
         * Answer the offer on the table. Declining is a free decision that stays where it is. Accepting pays what the terms
         * declare and applies them, unless a declared-action tick of that payment fells the player first: then nothing was
         * agreed, and the fight ends with that fall.
         */
        void answer(TacticalIntent.AnswerOffer intent) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            var answered = offer;
            offer = null;
            var announced = activation(player).put("offerId", answered.id()).put("termsId", answered.terms().id())
                    .put("termsKind", answered.terms().kind().wire()).put("recipientId", answered.recipient());
            if (!intent.accept()) {
                step(phase);
                answered(answered, "DECLINED");
                note("OFFER_ANSWERED", announced.put("decision", "DECLINED").build(), true);
                return;
            }
            int cost = answered.terms().cost();
            points -= cost;
            step(EncounterPhase.RESOLVING);
            if (cost > 0 && !declare(player)) {
                announceLapse(answered, "ENCOUNTER_ENDED");
                settle();
                return;
            }
            answered(answered, "ACCEPTED");
            note("OFFER_ANSWERED", announced.put("decision", "ACCEPTED").put("actionPoints", cost)
                    .put("remainingActionPoints", points).build(), true);
            switch (answered.terms().kind()) {
                case TRUCE -> agreement = new Negotiation.Agreement(answered.id(), answered.terms().id(), answered.recipient());
                case RECIPIENT_SURRENDERS -> surrender(participants.get(answered.recipient()), answered.terms().id(), false);
                case PLAYER_SURRENDERS -> surrender(player, answered.terms().id(), true);
            }
            settle();
        }

        /** Record the player's answer for the receipt. */
        private void answered(Negotiation.Offer offer, String decision) {
            social = new TreeMap<>();
            social.put("offerId", offer.id());
            social.put("termsId", offer.terms().id());
            social.put("decision", decision);
        }

        /** Take the terms off the table, unanswered, for a public reason; nothing happens when none are there. */
        private void lapseOffer(String reason) {
            if (offer != null) {
                announceLapse(offer, reason);
                offer = null;
            }
        }

        /** Announce that terms lapsed unanswered; the caller already took them off the table or is about to. */
        private void announceLapse(Negotiation.Offer lapsed, String reason) {
            note("OFFER_LAPSED", activation(participants.get(lapsed.recipient())).put("offerId", lapsed.id())
                    .put("termsId", lapsed.terms().id()).put("reason", reason).build(), false);
        }

        /** A participant leaves the fight by accepted terms: no Health changes, and it stays addressable by voice. */
        private void surrender(Working participant, String terms, boolean byPlayer) {
            participant.status = EncounterState.Status.SURRENDERED;
            note("PARTICIPANT_SURRENDERED", activation(participant).put("termsId", terms).build(), byPlayer);
            leaveFight(participant, "HOLDER_SURRENDERED", "SOURCE_SURRENDERED");
        }

        /** The player's strike: pay, resolve inside {@code RESOLVING}, and return to the decision. */
        void playerStrike(TacticalIntent.Strike intent) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            int cost = profile.value("strikeCost");
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            if (declare(player)) {
                strike(player, player.source.sheet().attack(intent.attack()), participants.get(intent.target()), cost, true,
                        false);
            }
            settle();
        }

        /**
         * The player's Ready/equip action: pay {@code readyCost}, run the declared-action ticks, then take over the readied
         * values. A tick that fells the player first leaves the equipment as it was, so the caller writes no assignment
         * change. Readying provokes no reaction and returns to the decision, so nothing later in this operation reads the
         * player's attacks except the options of the receipt, which see the new ones and their ammunition.
         */
        void ready(ReadyOutcome outcome) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            int cost = profile.value("readyCost");
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            if (declare(player)) {
                player.sheet = player.source.sheet().withGear(outcome.gear());
                player.readied = outcome.gear();
                ammunition.clear();
                ammunition.addAll(outcome.ammunition());
                var attacks = outcome.gear().attacks().stream().map(attack -> (Object) attack.id()).toList();
                String change = outcome.equip() ? "EQUIPPED" : "UNEQUIPPED";
                // The player may see its own Guard and armor; nobody else's appear here.
                note("ITEM_READIED", activation(player).put("itemInstanceId", outcome.instance().toString())
                        .put("definitionId", outcome.definition()).put("change", change).put("slot", outcome.slot())
                        .put("actionPoints", cost).put("remainingActionPoints", points).put("guard", outcome.gear().guard())
                        .put("armor", outcome.gear().armor()).put("attacks", attacks).build(), true);
                readiedLine = new TreeMap<>();
                readiedLine.put("itemInstanceId", outcome.instance().toString());
                readiedLine.put("definitionId", outcome.definition());
                readiedLine.put("change", change);
                readiedLine.put("guard", outcome.gear().guard());
                readiedLine.put("armor", outcome.gear().armor());
                readiedLine.put("attacks", attacks);
            }
            settle();
        }

        /**
         * The player's assessment: pay {@code assessCost}, run the declared-action ticks, then draw a recorded check of
         * {@code 2d10 + insight} against the target's effective Resistance, the same score and margin as a social check with
         * no fixed difficulty. A success reveals the target's current and maximum Health, Guard, Resistance and armor as they
         * stand in its sheet, before any stance, cover or effect, in the public record; a failure reveals nothing. A strong
         * result adds nothing, because the action declares no strong-success benefit (docs/11 section 8). The difficulty and
         * margin stay internal, as a hidden defense does. Nothing about the target's Focus, reactions, policies, attacks or
         * abilities is ever revealed.
         */
        void assess(TacticalIntent.Assess intent) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            Working target = participants.get(intent.target());
            int cost = profile.value("assessCost");
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            if (declare(player)) {
                int difficulty = CombatMath.resistance(target.sheet.resistance(),
                        CombatEffects.resistance(target.effects, library), profile.value("situationalGuardCap"));
                var ordinals = new ArrayList<Object>();
                int first = recorded(INITIATIVE_SIDES, ordinals);
                int second = recorded(INITIATIVE_SIDES, ordinals);
                int insight = player.sheet.role("insight");
                var roll = CombatMath.attack(first, second, insight, 0, 0, profile.value("situationalModifierCap"), difficulty,
                        profile.value("strongHitMargin"), true);
                var shown = activation(player).put("targetId", target.source.id()).put("actionPoints", cost)
                        .put("remainingActionPoints", points).put("dice", List.of(first, second)).put("total", roll.total())
                        .put("success", roll.hit()).put("drawOrdinals", ordinals);
                assessment = new TreeMap<>();
                assessment.put("targetId", target.source.id());
                assessment.put("total", roll.total());
                assessment.put("success", roll.hit());
                if (roll.hit()) {
                    var revealed = new TreeMap<String, Object>();
                    revealed.put("health", target.health);
                    revealed.put("healthMax", target.source.healthMax());
                    revealed.put("guard", target.sheet.guard());
                    revealed.put("resistance", target.sheet.resistance());
                    revealed.put("armor", target.sheet.armor());
                    shown.put("revealed", revealed);
                    assessment.put("revealed", revealed);
                }
                note("ASSESSMENT_RESOLVED", shown.build(), true);
                notes.add(new TacticalPlan.Note("ASSESSMENT_CALCULATED", activation(player).put("targetId", target.source.id())
                        .put("drawOrdinals", ordinals).put("attributeRole", "insight").put("attributeValue", insight)
                        .put("total", roll.total()).put("difficulty", difficulty).put("margin", roll.margin())
                        .put("success", roll.hit()).put("strong", roll.strong()).build(), true, true));
            }
            settle();
        }

        /** The player's Guard action. */
        void playerGuard() {
            Working player = participants.get(EncounterTemplate.PLAYER);
            lapseOffer("ACTION_TAKEN");
            guard(player, true);
            settle();
        }

        /**
         * The player's ability: pay its points and Focus and record the use, then run its operations in order. One operation's
         * dice are drawn once, for all its targets; a target that has fallen by then is skipped. Damage here is no attack,
         * so no reaction answers it.
         */
        void playerAbility(TacticalIntent.UseAbility intent) {
            playerAbility(participants.get(EncounterTemplate.PLAYER).source.sheet().ability(intent.ability()), intent.targets());
        }

        /** The player's ability, frozen or a draft's previewed candidate (P15.4-B), on the targets the intention names. */
        void playerAbility(CombatAbility ability, List<String> named) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            lapseOffer("ACTION_TAKEN");
            points -= ability.cost();
            player.focus -= ability.focus();
            var use = player.uses.get(ability.id());
            player.uses.put(ability.id(), new CombatAbility.Use(round, use == null ? 1 : use.uses() + 1));
            step(EncounterPhase.RESOLVING);
            if (declare(player)) {
                var targets = ability.targets() == CombatAbility.Targets.SELF ? List.of(player)
                        : named.stream().map(participants::get).toList();
                var announced = activation(player).put("abilityId", ability.id()).put("actionPoints", ability.cost())
                        .put("remainingActionPoints", points).put("focus", ability.focus())
                        .put("targets", targets.stream().map(target -> (Object) target.source.id()).toList());
                note("COMBAT_ABILITY_USED", announced.build(), true);
                for (var operation : ability.operations()) {
                    operate(player, ability, operation, operation.toSelf() ? List.of(player) : targets);
                }
            }
            settle();
        }

        /** Run one ability operation for each standing affected participant. */
        private void operate(Working user, CombatAbility ability, CombatAbility.Operation operation, List<Working> affected) {
            switch (operation.kind()) {
                case DAMAGE, HEAL -> {
                    var ordinals = new ArrayList<Object>();
                    var faces = new ArrayList<Object>();
                    int sum = 0;
                    for (int die = 0; die < operation.diceCount(); die++) {
                        int value = recorded(operation.diceSides(), ordinals);
                        faces.add(value);
                        sum += value;
                    }
                    int attribute = operation.attribute() == null ? 0 : user.source.sheet().role(operation.attribute());
                    for (Working target : affected) {
                        if (target.status == EncounterState.Status.ACTIVE) {
                            amountLine(user, ability, operation, target, sum, attribute, faces, ordinals);
                        }
                    }
                }
                case APPLY -> affected.stream().filter(target -> target.status == EncounterState.Status.ACTIVE)
                        .forEach(target -> applyEffect(target, operation.effectId(), user));
                case REMOVE -> affected.forEach(target -> {
                    var removed = target.effects.stream().filter(active -> active.effectId().equals(operation.effectId()))
                            .toList();
                    target.effects.removeAll(removed);
                    removed.forEach(active -> ended(target, active, "REMOVED"));
                });
            }
        }

        /** Apply a damage or healing operation's amount to one target and record it. */
        private void amountLine(Working user, CombatAbility ability, CombatAbility.Operation operation, Working target,
                int sum, int attribute, List<Object> faces, List<Object> ordinals) {
            int before = target.health;
            var line = new TreeMap<String, Object>();
            line.put("kind", operation.kind().name());
            line.put("abilityId", ability.id());
            line.put("sourceId", user.source.id());
            line.put("holderId", target.source.id());
            line.put("dice", faces);
            line.put("drawOrdinals", ordinals);
            var hidden = new TreeMap<>(line);
            if (operation.kind() == CombatAbility.Kind.DAMAGE) {
                var damage = CombatMath.damage(sum, attribute, operation.flat(), 0, target.source.sheet().armor(),
                        operation.penetration(), CombatEffects.absorption(target.effects), target.health);
                target.health = damage.healthAfter();
                absorb(target, damage.absorbed());
                line.put("damage", damage.healthLoss());
                hidden.put("rawDamage", damage.raw());
                hidden.put("armor", target.source.sheet().armor());
                hidden.put("absorbed", damage.absorbed());
            } else {
                long healed = CombatMath.healed(target.health, target.source.healthMax(), sum + attribute + operation.flat());
                target.health += Math.toIntExact(healed);
                line.put("healed", healed);
            }
            hidden.put("healthBefore", before);
            hidden.put("healthAfter", target.health);
            if (target.source.player()) {
                line.put("healthAfter", target.health);
            }
            effectLines.add(line);
            hiddenLines.add(hidden);
            defeatIfDown(target);
        }

        /**
         * Pay for an item whose effects are already resolved and take over the Health values they left. A player left
         * at zero by its own item falls, and the fight ends there with a defeat.
         */
        void playerItem(TacticalIntent.UseItem intent, ItemOutcome outcome) {
            Working player = participants.get(EncounterTemplate.PLAYER);
            int cost = profile.value("useItemCost");
            lapseOffer("ACTION_TAKEN");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            var announced = activation(player).put("definitionId", outcome.definition()).put("actionPoints", cost)
                    .put("remainingActionPoints", points);
            player.health = outcome.playerHealth();
            if (intent.target() != null) {
                announced.put("targetId", intent.target()).put("healed", outcome.healed());
                Working target = participants.get(intent.target());
                if (outcome.targetHealth() != null) {
                    target.health = outcome.targetHealth();
                    defeatIfDown(target);
                }
            }
            note("COMBAT_ITEM_USED", announced.build(), true);
            defeatIfDown(player);
            // The contract already ran in the commands layer, which has the catalog, so the tick follows its effects.
            if (player.status == EncounterState.Status.ACTIVE) {
                declare(player);
            }
            settle();
        }

        /**
         * Play a non-player participant's activation (see the class comment). Every choice goes through the same legality as
         * the player's, so a tactic can never do what the player could not. A participant that cannot act is never asked about.
         */
        private void tactic(Working actor) {
            if (actor.source.sheet().attacks().isEmpty()) {
                return;
            }
            if (actor.status != EncounterState.Status.ACTIVE
                    || CombatEffects.prevents(actor.effects, library, CombatEffect.Prevents.ACTIONS)) {
                return;
            }
            if (tactics != CombatTactics.FIXED && chosen(actor)) {
                return;
            }
            standard(actor);
        }

        /**
         * Ask for a choice and carry it out when the menu it was asked over admits it.
         *
         * @return whether a choice played the activation; false leaves it to {@link #standard}
         */
        private boolean chosen(Working actor) {
            var current = state();
            var menu = TacticCandidates.menu(current);
            // The end of the activation is always listed, so a single candidate leaves nothing to ask.
            if (menu == null || menu.candidates().size() < 2) {
                return false;
            }
            switch (tactics.choose(current, menu)) {
                case CombatTactics.Choice.Fixed fixed -> {
                    return false;
                }
                case CombatTactics.Choice.FellBack fell -> {
                    fellBack(actor, fell.notice(), fell.detail());
                    return false;
                }
                case CombatTactics.Choice.Assisted choice -> {
                    if (!menu.admits(choice.intent())) {
                        fellBack(actor, STALE_NOTICE, "stale-choice");
                        return false;
                    }
                    decided(actor, "assisted", choice.candidateId(), choice.reasonCode(), null, null);
                    assisted(actor, choice.intent());
                    return true;
                }
            }
        }

        /** Carry out an admitted choice, then what the fixed tactic would still do after that step. */
        private void assisted(Working actor, TacticalIntent choice) {
            switch (choice) {
                case TacticalIntent.MoveZone move -> {
                    moveTo(actor, move.zone());
                    if (phase == EncounterPhase.OUTCOME_PENDING) {
                        return;
                    }
                    var reach = actor.status == EncounterState.Status.ACTIVE ? reach(actor) : null;
                    if (reach != null && points >= profile.value("strikeCost")
                            && strikeStep(actor, reach.attack(), reach.target())) {
                        return;
                    }
                    guardStep(actor);
                }
                case TacticalIntent.Strike strike -> {
                    if (!strikeStep(actor, actor.source.sheet().attack(strike.attack()), participants.get(strike.target()))) {
                        guardStep(actor);
                    }
                }
                case TacticalIntent.Guard guard -> guardStep(actor);
                case TacticalIntent.EndActivation end -> {
                    // The caller ends every activation; the unused points expire there.
                }
                default -> throw new IllegalStateException("not a choice of a non-player participant");
            }
        }

        /** Record that a choice was asked for and not used, and keep the first public notice of the operation. */
        private void fellBack(Working actor, String notice, String detail) {
            decided(actor, "fallback", null, null, notice, detail);
            if (tacticNotice == null) {
                tacticNotice = notice;
            }
        }

        /** Append the internal record of one asked activation; members without a value are left out. */
        private void decided(Working actor, String source, String candidateId, String reasonCode, String notice, String detail) {
            var payload = activation(actor).put("source", source);
            if (candidateId != null) {
                payload.put("candidateId", candidateId);
            }
            if (reasonCode != null) {
                payload.put("reasonCode", reasonCode);
            }
            if (notice != null) {
                payload.put("notice", notice).put("detail", detail);
            }
            notes.add(new TacticalPlan.Note("TACTIC_DECIDED", payload.build(), false, true));
        }

        /** The small deterministic tactic: approach when nothing is in reach, one strike, then Guard with what is left. */
        private void standard(Working actor) {
            int strikeCost = profile.value("strikeCost");
            if (reach(actor) == null && !CombatEffects.prevents(actor.effects, library, CombatEffect.Prevents.MOVEMENT)) {
                // No outcome check is needed after the approach: reactions never chain, so only the mover can change
                // during it, and a fight it ends has felled the mover, whom every later step requires standing. Should
                // that ever change, the next step's arrow out of OUTCOME_PENDING is refused rather than run.
                approach(actor);
            }
            var reach = actor.status == EncounterState.Status.ACTIVE ? reach(actor) : null;
            if (reach != null && points >= strikeCost && strikeStep(actor, reach.attack(), reach.target())) {
                return;
            }
            guardStep(actor);
        }

        /**
         * Make one affordable strike of a non-player participant and return to its decision.
         *
         * @return whether the strike ended the fight
         */
        private boolean strikeStep(Working actor, CombatAttack attack, Working target) {
            int strikeCost = profile.value("strikeCost");
            points -= strikeCost;
            step(EncounterPhase.RESOLVING);
            if (declare(actor)) {
                strike(actor, attack, target, strikeCost, false, false);
            }
            flush("action");
            if (concluded()) {
                return true;
            }
            step(EncounterPhase.AWAITING_ACTION);
            return false;
        }

        /** Take the Guard action of a standing non-player participant that can pay it and does not hold it already. */
        private void guardStep(Working actor) {
            if (actor.status == EncounterState.Status.ACTIVE && points >= profile.value("guardCost") && !actor.guarding) {
                guard(actor, false);
                flush("action");
                if (!concluded()) {
                    step(EncounterPhase.AWAITING_ACTION);
                }
            }
        }

        /** An attack and the target it reaches. */
        private record Reach(CombatAttack attack, Working target) {
        }

        /** @return the first declared attack that reaches an opponent, at the one {@link TacticCandidates#preference} puts first */
        private Reach reach(Working actor) {
            var current = state();
            var attacker = current.participant(actor.source.id());
            var space = current.space();
            var preference = TacticCandidates.preference(current, space, attacker);
            for (CombatAttack attack : attacker.sheet().attacks()) {
                var target = current.participants().stream()
                        .filter(other -> TacticalRules.attackBlock(space, attacker, attack, other) == null).min(preference);
                if (target.isPresent()) {
                    return new Reach(attack, participants.get(target.get().id()));
                }
            }
            return null;
        }

        /** Move one affordable edge that gets strictly closer to the nearest standing opponent, if there is one. */
        private void approach(Working actor) {
            var current = state();
            var space = current.space();
            var mover = current.participant(actor.source.id());
            var opponents = current.participants().stream()
                    .filter(other -> mover.opposes(other) && other.status() == EncounterState.Status.ACTIVE).toList();
            int best = nearest(space, mover.zone(), opponents);
            String destination = null;
            for (String zone : space.zones().keySet()) {
                int cost = TacticalRules.moveCost(current, mover.zone(), zone);
                if (cost >= 0 && cost <= points && nearest(space, zone, opponents) < best) {
                    best = nearest(space, zone, opponents);
                    destination = zone;
                }
            }
            if (destination != null) {
                moveTo(actor, destination);
            }
        }

        /** Walk one affordable edge as a non-player participant and return to its decision unless the fight is over. */
        private void moveTo(Working actor, String destination) {
            int cost = TacticalRules.moveCost(state(), actor.zone, destination);
            points -= cost;
            step(EncounterPhase.RESOLVING);
            traverse(actor, destination, cost, false);
            flush("action");
            if (!concluded()) {
                step(EncounterPhase.AWAITING_ACTION);
            }
        }

        /** @return the fewest action points of walking from a zone to an opponent; a large value when none can be reached */
        private int nearest(org.rpgengine.rules.ZoneGraph space, String zone, List<EncounterState.Combatant> opponents) {
            int best = Integer.MAX_VALUE;
            for (var opponent : opponents) {
                int cost = space.travelCost(zone, opponent.zone(), profile);
                if (cost >= 0) {
                    best = Math.min(best, cost);
                }
            }
            return best;
        }

        /**
         * Take the Guard action inside a resolving step; it holds until the start of the participant's next activation.
         * The caller returns from the step, because a declared-action tick can fell the actor.
         */
        private void guard(Working actor, boolean byPlayer) {
            int cost = profile.value("guardCost");
            points -= cost;
            step(EncounterPhase.RESOLVING);
            if (declare(actor)) {
                actor.guarding = true;
                note("GUARD_RAISED", activation(actor).put("bonus", profile.value("guardBonus")).put("actionPoints", cost)
                        .put("remainingActionPoints", points).build(), byPlayer);
            }
        }

        /** What one provoking action offers the reactions it triggers. */
        private static final class Provocation {
            private final Working attacker;
            private final Working target;
            private final CombatAttack attack;
            /** The highest Guard bonus a reaction gave against this attack. */
            private int guardBonus;
            /** Absorption reactions gave against this attack only. */
            private int absorb;

            /** Bind the action; a move has neither target nor attack. */
            Provocation(Working attacker, Working target, CombatAttack attack) {
                this.attacker = attacker;
                this.target = target;
                this.attack = attack;
            }
        }

        /**
         * Consider every reaction of one trigger (docs/11 section 10). Does nothing during another reaction: reactions
         * never chain. Simultaneous reactions run by declared priority, then initiative order, then participant ID.
         *
         * @param only when not null, consider only the reactions it accepts
         */
        private void react(CombatReaction.Trigger trigger, Provocation provocation, java.util.function.Predicate<CombatReaction> only) {
            if (reacting) {
                return;
            }
            record Row(Working reactor, CombatReaction reaction) {
            }
            var rows = new ArrayList<Row>();
            for (Working reactor : standing()) {
                for (CombatReaction reaction : reactor.source.sheet().allReactions()) {
                    if (reaction.trigger() == trigger && (only == null || only.test(reaction))
                            && answers(reactor, reaction, provocation)) {
                        rows.add(new Row(reactor, reaction));
                    }
                }
            }
            rows.sort(Comparator.comparingInt((Row row) -> -row.reaction().priority())
                    .thenComparingInt(row -> row.reactor().rank == null ? Integer.MAX_VALUE : row.reactor().rank)
                    .thenComparing(row -> row.reactor().source.id()).thenComparing(row -> row.reaction().id()));
            reacting = true;
            try {
                rows.forEach(row -> resolveReaction(row.reactor(), row.reaction(), provocation, trigger));
            } finally {
                reacting = false;
            }
        }

        /** Whether this reaction's own constraints cover this provocation, before its policy or budget is read. */
        private boolean answers(Working reactor, CombatReaction reaction, Provocation provocation) {
            if (reaction.trigger() == CombatReaction.Trigger.LEAVES_ZONE) {
                return reactor != provocation.attacker && reactor.zone.equals(provocation.attacker.zone)
                        && reactor.source.opposes(provocation.attacker.source);
            }
            boolean covered = reactor == provocation.target || reaction.protectsAllies()
                    && reactor.zone.equals(provocation.target.zone) && !reactor.source.opposes(provocation.target.source);
            // An attack from an obscured zone the reactor is outside of is not a visible attack.
            boolean visible = reactor.zone.equals(provocation.attacker.zone)
                    || !state().space().zones().get(provocation.attacker.zone).obscured();
            return covered && visible && reaction.attacks().admits(provocation.attack);
        }

        /** Fire one eligible reaction unless its policy, budget, Focus or usefulness says otherwise. */
        private void resolveReaction(Working reactor, CombatReaction reaction, Provocation provocation,
                CombatReaction.Trigger trigger) {
            if (reactor.status != EncounterState.Status.ACTIVE || reactor.reactions < 1 || reactionsFired >= MAX_REACTIONS
                    || !reactor.policy(reaction.id()).fires(reactor.health, reactor.source.healthMax(), reactor.focus)) {
                return;
            }
            if (CombatEffects.prevents(reactor.effects, library, CombatEffect.Prevents.REACTIONS)) {
                skipped(reactor, reaction, "PREVENTED");
                return;
            }
            if (reaction.focus() > 0 && (reaction.focus() > reactor.focus
                    || CombatEffects.prevents(reactor.effects, library, CombatEffect.Prevents.RESOURCES))) {
                skipped(reactor, reaction, "INSUFFICIENT_RESOURCES");
                return;
            }
            CombatAttack counter = null;
            int bonus = 0;
            switch (reaction.kind()) {
                case GUARD -> {
                    bonus = reaction.amount() > 0 ? reaction.amount() : profile.value("guardBonus");
                    var current = state();
                    var attacker = current.participant(provocation.attacker.source.id());
                    var target = current.participant(provocation.target.source.id());
                    // One stacking key: a Brace that would not raise the effective defense spends nothing.
                    if (TacticalRules.defense(current, attacker, provocation.attack, target, Math.max(bonus, provocation.guardBonus))
                            <= TacticalRules.defense(current, attacker, provocation.attack, target, provocation.guardBonus)) {
                        skipped(reactor, reaction, "REDUNDANT");
                        return;
                    }
                }
                case COUNTER -> {
                    if (nextDraw > COUNTER_DRAW_CEILING || provocation.attacker.status != EncounterState.Status.ACTIVE) {
                        skipped(reactor, reaction, "UNAVAILABLE");
                        return;
                    }
                    counter = counterAttack(reactor, reaction, provocation.attacker);
                    if (counter == null) {
                        skipped(reactor, reaction, "NO_ATTACK_IN_REACH");
                        return;
                    }
                }
                case ABSORB, APPLY -> { }
            }
            reactionsFired++;
            reactor.reactions--;
            reactor.focus -= reaction.focus();
            var announced = activation(reactor).put("reactionId", reaction.id()).put("trigger", trigger.wire())
                    .put("kind", reaction.kind().wire()).put("provokedBy", provocation.attacker.source.id());
            if (provocation.target != null) {
                announced.put("targetId", provocation.target.source.id());
            }
            note("REACTION_RESOLVED", announced.build(), reactor.source.player());
            switch (reaction.kind()) {
                case GUARD -> provocation.guardBonus = Math.max(provocation.guardBonus, bonus);
                case ABSORB -> provocation.absorb += reaction.amount();
                case APPLY -> {
                    Working holder = reaction.onAttacker() ? provocation.attacker : reactor;
                    if (holder.status == EncounterState.Status.ACTIVE) {
                        applyEffect(holder, reaction.effectId(), reactor);
                    }
                }
                case COUNTER -> strike(reactor, counter, provocation.attacker, 0, reactor.source.player(), false);
            }
        }

        /** The attack a counter makes: the named one or the first that reaches, armed, at the moment of the counter. */
        private CombatAttack counterAttack(Working reactor, CombatReaction reaction, Working target) {
            var current = state();
            var attacker = current.participant(reactor.source.id());
            var victim = current.participant(target.source.id());
            for (CombatAttack attack : attacker.sheet().attacks()) {
                boolean named = reaction.attackId() == null || reaction.attackId().equals(attack.id());
                boolean armed = attack.ammunition() == null
                        || reactor.source.player() && current.ammunitionOf(attack.ammunition()) > 0;
                if (named && armed && TacticalRules.attackBlock(current.space(), attacker, attack, victim) == null) {
                    return attack;
                }
            }
            return null;
        }

        /**
         * Record why the player's own reaction did not fire. An opponent's stays unstated, because its Focus and budget
         * are hidden; a reaction never invents a cost to go ahead.
         */
        private void skipped(Working reactor, CombatReaction reaction, String reason) {
            if (reactor.source.player()) {
                var line = new TreeMap<String, Object>();
                line.put("kind", "REACTION_SKIPPED");
                line.put("holderId", reactor.source.id());
                line.put("reactionId", reaction.id());
                line.put("reason", reason);
                effectLines.add(line);
            }
        }

        /**
         * Apply one frozen effect and announce the outcome. A stored definition is always there: the freeze step copied
         * every effect the encounter can reach.
         */
        private void applyEffect(Working holder, String effectId, Working source) {
            CombatEffect effect = library.get(effectId);
            if (effect == null) {
                throw new IllegalStateException("effect " + effectId + " has no frozen definition");
            }
            boolean own = cursor != null && holder.rank != null && cursor.equals(holder.rank);
            var applied = CombatEffects.apply(holder.effects, effect, library, source == null ? null : source.source.id(),
                    holder.source.id(), effectsApplied + 1, own);
            holder.effects = new ArrayList<>(applied.held());
            if (applied.instance() != null && applied.instance().sequence() == effectsApplied + 1) {
                effectsApplied++;
            }
            applied.removed().forEach(active -> ended(holder, active, "REPLACED"));
            var line = new TreeMap<String, Object>();
            line.put("kind", "APPLIED");
            line.put("holderId", holder.source.id());
            line.put("effectId", effectId);
            line.put("outcome", applied.outcome().name());
            if (source != null) {
                line.put("sourceId", source.source.id());
            }
            if (applied.instance() != null) {
                line.put("instanceId", applied.instance().instanceId());
                line.put("stacks", applied.instance().stacks());
            }
            effectLines.add(line);
        }

        /** Announce that an instance ended. The caller already removed it. */
        private void ended(Working holder, CombatEffects.Active active, String reason) {
            var line = new TreeMap<String, Object>();
            line.put("kind", "ENDED");
            line.put("holderId", holder.source.id());
            line.put("effectId", active.effectId());
            line.put("instanceId", active.instanceId());
            line.put("reason", reason);
            effectLines.add(line);
        }

        /** The participant's activation starts: effects that last until then end, on every holder. */
        private void expireUntil(Working actor) {
            for (Working holder : participants.values()) {
                var gone = holder.effects.stream().filter(active -> actor.source.id().equals(active.untilId())).toList();
                holder.effects.removeAll(gone);
                gone.forEach(active -> ended(holder, active, "EXPIRED"));
            }
        }

        /** Consume absorption from a holder's instances, announcing any shield this spends. */
        private void absorb(Working holder, int amount) {
            var before = holder.effects;
            var after = CombatEffects.consumeAbsorption(before, library, amount);
            holder.effects = new ArrayList<>(after);
            for (var active : before) {
                if (after.stream().noneMatch(kept -> kept.instanceId().equals(active.instanceId()))) {
                    ended(holder, active, "DEPLETED");
                }
            }
        }

        /**
         * Run one phase's ticks for these holders, simultaneous ones in effect order across all of them. The instances are
         * read once: one applied meanwhile first fires at a later trigger, and one that ended meanwhile does not fire, so
         * each resolves once for its trigger key. Beyond {@link #MAX_AUTOMATIC_EFFECTS} the rest is skipped visibly.
         *
         * @param scope what separates repeated triggers of this phase within one round; empty for one per round
         */
        private void fire(CombatEffect.Phase phase, List<Working> holders, String scope) {
            record Due(Working holder, CombatEffects.Active active, CombatEffect.Tick tick) {
            }
            var due = new ArrayList<Due>();
            for (Working holder : holders) {
                if (holder.status == EncounterState.Status.ACTIVE) {
                    for (var active : holder.effects) {
                        library.get(active.effectId()).ticks().stream().filter(tick -> tick.phase() == phase)
                                .forEach(tick -> due.add(new Due(holder, active, tick)));
                    }
                }
            }
            var order = CombatEffects.order(library);
            due.sort((left, right) -> order.compare(left.active(), right.active()));
            for (Due row : due) {
                if (row.holder().status != EncounterState.Status.ACTIVE || row.holder().effects.stream()
                        .noneMatch(active -> active.instanceId().equals(row.active().instanceId()))) {
                    continue;
                }
                if (automatic >= MAX_AUTOMATIC_EFFECTS) {
                    if (!bounded) {
                        bounded = true;
                        var line = new TreeMap<String, Object>();
                        line.put("kind", "BOUNDED");
                        line.put("phase", phase.wire());
                        effectLines.add(line);
                    }
                    return;
                }
                automatic++;
                tick(row.holder(), row.active(), row.tick(), phase, scope);
            }
        }

        /** One tick: a fixed amount per stack, damage through absorption and past armor, healing that never revives. */
        private void tick(Working holder, CombatEffects.Active active, CombatEffect.Tick tick, CombatEffect.Phase phase,
                String scope) {
            int amount = tick.amount() * active.stacks();
            int before = holder.health;
            var line = new TreeMap<String, Object>();
            line.put("kind", "TICK");
            line.put("holderId", holder.source.id());
            line.put("effectId", active.effectId());
            line.put("instanceId", active.instanceId());
            line.put("phase", phase.wire());
            line.put("triggerKey", active.instanceId() + ":" + round + ":" + phase.wire() + scope);
            var hidden = new TreeMap<>(line);
            if (tick.heal()) {
                long healed = CombatMath.healed(holder.health, holder.source.healthMax(), amount);
                holder.health += Math.toIntExact(healed);
                line.put("healed", healed);
            } else {
                var damage = CombatMath.damage(0, 0, amount, 0, 0, 0, CombatEffects.absorption(holder.effects), holder.health);
                holder.health = damage.healthAfter();
                absorb(holder, damage.absorbed());
                line.put("damage", damage.healthLoss());
                hidden.put("absorbed", damage.absorbed());
            }
            hidden.put("healthBefore", before);
            hidden.put("healthAfter", holder.health);
            if (holder.source.player()) {
                line.put("healthAfter", holder.health);
            }
            effectLines.add(line);
            hiddenLines.add(hidden);
            defeatIfDown(holder);
        }

        /** Publish the lines gathered since the last flush: one public event and, with hidden values, one internal. */
        private void flush(String phaseName) {
            if (!effectLines.isEmpty()) {
                note("EFFECTS_RESOLVED", Map.of("encounterId", base.id().toString(), "round", round, "phase", phaseName,
                        "lines", List.copyOf(effectLines)), false);
                effectLines.clear();
            }
            if (!hiddenLines.isEmpty()) {
                notes.add(new TacticalPlan.Note("EFFECTS_CALCULATED", Map.of("encounterId", base.id().toString(),
                        "round", round, "phase", phaseName, "lines", List.copyOf(hiddenLines)), false, true));
                hiddenLines.clear();
            }
        }

        /**
         * Resolve one legal attack: spend its ammunition, draw the dice, calculate, apply the damage and record both
         * events. The caller paid the action points and owns the surrounding phase steps.
         *
         * @param opening whether this is the opening strike, which also resolves at a slot where no points are in play
         */
        private void strike(Working attacker, CombatAttack attack, Working target, int cost, boolean byPlayer,
                boolean opening) {
            if (attack.ammunition() != null) {
                spend(attack.ammunition());
            }
            if (base.revision().spreadsStrikes()) {
                target.struck++;
            }
            var provocation = new Provocation(attacker, target, attack);
            react(CombatReaction.Trigger.ATTACKED, provocation, null);
            String scope = repeatable();
            fire(CombatEffect.Phase.PRE_ROLL, List.of(target), scope);
            if (target.status != EncounterState.Status.ACTIVE) {
                // A pre-roll tick felled the target: the attempt is paid, and nothing is left to roll against.
                note("STRIKE_LAPSED", activation(attacker).put("targetId", target.source.id()).put("attackId", attack.id())
                        .put("reason", "TARGET_DOWN").build(), byPlayer);
                flush(CombatEffect.Phase.PRE_ROLL.wire());
                return;
            }
            var current = state();
            var attackerNow = current.participant(attacker.source.id());
            int defense = TacticalRules.defense(current, attackerNow, attack, current.participant(target.source.id()),
                    provocation.guardBonus);
            var ordinals = new ArrayList<Object>();
            var sheet = attacker.source.sheet();
            int first = recorded(INITIATIVE_SIDES, ordinals);
            int second = recorded(INITIATIVE_SIDES, ordinals);
            int situational = CombatEffects.attack(attacker.effects, library);
            var roll = CombatMath.attack(first, second, sheet.role(attack.attribute()), attack.skill(), situational,
                    profile.value("situationalModifierCap"), defense, profile.value("strongHitMargin"), attack.strongHit());
            var damageDice = new ArrayList<Object>();
            int strongDie = 0;
            int sum = 0;
            CombatMath.Damage damage = null;
            int before = target.health;
            if (roll.hit()) {
                for (int die = 0; die < attack.diceCount(); die++) {
                    int value = recorded(attack.diceSides(), ordinals);
                    damageDice.add(value);
                    sum += value;
                }
                if (roll.strong()) {
                    strongDie = recorded(profile.value("strongHitDieSides"), ordinals);
                }
                // After the dice, before the damage: what a hit reaction adds can still meet this blow. Its counters wait
                // until this attack's record is complete.
                react(CombatReaction.Trigger.HIT, provocation, reaction -> reaction.kind() != CombatReaction.Kind.COUNTER);
                int contribution = attack.damageAttribute() == null ? 0 : sheet.role(attack.damageAttribute());
                int held = CombatEffects.absorption(target.effects);
                damage = CombatMath.damage(sum, contribution, attack.flat(), strongDie, target.source.sheet().armor(),
                        attack.penetration(), provocation.absorb + held, target.health);
                target.health = damage.healthAfter();
                // The reaction's absorption meets this blow first; only the rest wears down lasting shields.
                absorb(target, Math.max(0, damage.absorbed() - provocation.absorb));
            }
            int taken = damage == null ? 0 : damage.healthLoss();
            var shown = activation(attacker).put("targetId", target.source.id()).put("attackId", attack.id())
                    .put("actionPoints", cost).put("attackDice", List.of(first, second)).put("attackTotal", roll.total())
                    .put("hit", roll.hit()).put("strongHit", roll.strong()).put("damageDice", damageDice)
                    .put("damage", taken).put("drawOrdinals", ordinals);
            // A counter is paid by a reaction: the points in play belong to the participant it answers.
            if (points != null && !reacting) {
                shown.put("remainingActionPoints", points);
            }
            if (reacting) {
                shown.put("reaction", true);
            }
            if (strongDie > 0) {
                shown.put("strongDie", strongDie);
            }
            if (opening) {
                shown.put("opening", true);
            }
            if (target.source.player()) {
                // The player may see its own defense and Health; another participant's stay in the internal record.
                shown.put("defense", defense).put("targetHealthAfter", target.health);
            }
            if (attack.ammunition() != null) {
                shown.put("ammunition", attack.ammunition());
            }
            note("STRIKE_RESOLVED", shown.build(), byPlayer);
            var calculation = activation(attacker).put("targetId", target.source.id()).put("attackId", attack.id())
                    .put("drawOrdinals", ordinals).put("attackDice", List.of(first, second))
                    .put("attributeRole", attack.attribute()).put("attributeValue", sheet.role(attack.attribute()))
                    .put("skill", attack.skill()).put("situational", situational).put("attackTotal", roll.total())
                    .put("defenseKind", attack.defense().wire()).put("defense", defense).put("margin", roll.margin())
                    .put("hit", roll.hit()).put("strongHit", roll.strong()).put("healthBefore", before)
                    .put("healthAfter", target.health);
            if (damage != null) {
                calculation.put("damageDice", damageDice).put("strongDie", strongDie).put("flat", attack.flat())
                        .put("rawDamage", damage.raw()).put("armor", target.source.sheet().armor())
                        .put("penetration", attack.penetration()).put("effectiveArmor", damage.effectiveArmor())
                        .put("absorbed", damage.absorbed()).put("healthLoss", damage.healthLoss());
            }
            notes.add(new TacticalPlan.Note("STRIKE_CALCULATED", calculation.build(), byPlayer, true));
            var line = new TreeMap<String, Object>();
            line.put("attackerId", attacker.source.id());
            line.put("targetId", target.source.id());
            line.put("attackId", attack.id());
            line.put("attackTotal", roll.total());
            line.put("hit", roll.hit());
            line.put("strongHit", roll.strong());
            line.put("damage", taken);
            strikes.add(line);
            if (roll.hit()) {
                onHit(attacker, attack, target, CombatEffect.Phase.POST_HIT);
                fire(CombatEffect.Phase.POST_HIT, List.of(target), scope);
            }
            defeatIfDown(target);
            if (taken > 0) {
                onHit(attacker, attack, target, CombatEffect.Phase.POST_DAMAGE);
                fire(CombatEffect.Phase.POST_DAMAGE, List.of(target), scope);
            }
            flush(CombatEffect.Phase.POST_DAMAGE.wire());
            if (roll.hit()) {
                react(CombatReaction.Trigger.HIT, provocation, reaction -> reaction.kind() == CombatReaction.Kind.COUNTER);
            }
            if (taken > 0) {
                react(CombatReaction.Trigger.DAMAGED, provocation, null);
            }
            flush("reaction");
        }

        /** Apply the attack's declared effects of one phase; a holder that has fallen receives nothing. */
        private void onHit(Working attacker, CombatAttack attack, Working target, CombatEffect.Phase phase) {
            for (CombatAttack.OnHit effect : attack.onHit()) {
                Working holder = effect.toSelf() ? attacker : target;
                if (effect.phase() == phase && holder.status == EncounterState.Status.ACTIVE && holder.health > 0) {
                    applyEffect(holder, effect.effectId(), attacker);
                }
            }
        }

        /** A participant at zero Health is defeated, not dead (docs/11 section 13); its stance ends with it. */
        private void defeatIfDown(Working participant) {
            if (participant.health == 0 && participant.status == EncounterState.Status.ACTIVE) {
                participant.status = EncounterState.Status.DEFEATED;
                note("PARTICIPANT_DEFEATED", activation(participant).build(), false);
                leaveFight(participant, "HOLDER_DEFEATED", "SOURCE_DEFEATED");
            }
        }

        /**
         * What a participant leaving the fight ends. Its stance and its own effects end with it; another holder's follow their
         * definition, and one waiting for this participant's next activation has nothing left to wait for.
         */
        private void leaveFight(Working participant, String held, String sourced) {
            participant.guarding = false;
            participant.effects.forEach(active -> ended(participant, active, held));
            participant.effects = new ArrayList<>();
            String id = participant.source.id();
            for (Working holder : participants.values()) {
                for (var active : List.copyOf(holder.effects)) {
                    boolean source = id.equals(active.sourceId()) && library.get(active.effectId()).endsWithSource();
                    if (source || id.equals(active.untilId())) {
                        holder.effects.remove(active);
                        ended(holder, active, source ? sourced : "ACTOR_GONE");
                    }
                }
            }
        }

        /** Spend one unit from the player's first stack of this ammunition, in identity order. */
        private void spend(String definition) {
            for (int index = 0; index < ammunition.size(); index++) {
                var stack = ammunition.get(index);
                if (stack.definition().equals(definition) && stack.quantity() > 0) {
                    ammunition.set(index, new EncounterState.Ammunition(stack.instance(), definition, stack.quantity() - 1));
                    var used = spent.get(stack.instance());
                    spent.put(stack.instance(), new TacticalPlan.AmmunitionUse(stack.instance(), definition,
                            used == null ? 1 : used.quantity() + 1));
                    return;
                }
            }
            throw new IllegalStateException("validated attack has no ammunition");
        }

        /** Assemble the plan from the working copy. */
        TacticalPlan plan() {
            var updates = new ArrayList<TacticalPlan.ParticipantUpdate>();
            for (Working participant : participants.values()) {
                if (participant.changed()) {
                    // The player's pool lives in actor_resource: its row keeps a null local Health.
                    updates.add(new TacticalPlan.ParticipantUpdate(participant.source.id(),
                            participant.source.rowVersion(), participant.zone, participant.initiative, participant.rank,
                            participant.reactions, participant.status,
                            participant.source.player() ? null : (Integer) participant.health, participant.guarding,
                            participant.source.player() ? null : (Integer) participant.focus, participant.effects,
                            participant.policies, participant.uses, participant.readied, participant.struck));
                }
            }
            flush("operation");
            Working player = participants.get(EncounterTemplate.PLAYER);
            return new TacticalPlan(base.id(), base.rowVersion(), steps, updates, notes, elapsed, summary(),
                    player.health - player.source.health(), List.copyOf(spent.values()),
                    player.focus - player.source.focus());
        }

        /** Public summary of the resulting state for the receipt, with the player's legal options. */
        private Map<String, Object> summary() {
            var after = state();
            var summary = new TreeMap<String, Object>();
            summary.put("encounterId", base.id().toString());
            summary.put("phase", phase.name());
            summary.put("round", round);
            summary.put("zone", participants.get(EncounterTemplate.PLAYER).zone);
            Working acting = cursor == null || outcome != null ? null : acting();
            if (acting != null) {
                summary.put("acting", acting.source.id());
                summary.put("actionPoints", points);
            }
            if (outcome != null) {
                summary.put("outcome", outcome.publicForm());
            }
            var order = new ArrayList<Object>();
            participants.values().stream().filter(w -> w.rank != null).sorted(Comparator.comparingInt(w -> w.rank))
                    .forEach(w -> order.add(Map.of("participantId", w.source.id(), "initiative", w.initiative)));
            summary.put("initiative", order);
            var standing = new ArrayList<Object>();
            for (Working w : participants.values()) {
                var line = new TreeMap<String, Object>();
                line.put("participantId", w.source.id());
                line.put("side", w.source.side().wire());
                line.put("zone", w.zone);
                line.put("status", w.status.name());
                // Present only with active effects: a fight without any reads as it did before P11.4.
                if (!w.effects.isEmpty()) {
                    line.put("effects", w.effects.stream().map(active -> (Object) Map.of("effectId", active.effectId(),
                            "stacks", active.stacks())).toList());
                }
                standing.add(line);
            }
            summary.put("participants", standing);
            if (!strikes.isEmpty()) {
                summary.put("strikes", strikes);
            }
            if (social != null) {
                summary.put("social", social);
            }
            // Since P11.5, only for an operation with a Ready/equip action or an assessment.
            if (readiedLine != null) {
                summary.put("readied", readiedLine);
            }
            if (assessment != null) {
                summary.put("assessment", assessment);
            }
            // Only for the settlement, whose receipt also carries the verdict and the final standings above.
            if (settlement != null) {
                summary.put("settlement", settlement);
            }
            // Since P12.3-B, only when a choice for a non-player activation was asked for and could not be used.
            if (tacticNotice != null) {
                summary.put("tactics", Map.of("notice", tacticNotice));
            }
            var options = TacticalRules.options(after);
            if (!options.isEmpty()) {
                summary.put("options", options);
            }
            return summary;
        }

        /** The working copy as an encounter state, so the rules can list the options that follow. */
        private EncounterState state() {
            var list = new ArrayList<EncounterState.Combatant>();
            for (Working w : participants.values()) {
                var s = w.source;
                list.add(new EncounterState.Combatant(s.id(), s.ordinal(), s.actorId(), s.side(), w.zone, w.status,
                        s.finesse(), s.initiativeModifier(), w.initiative, w.rank, w.reactions, s.rowVersion(), w.health,
                        s.healthMax(), w.guarding, w.sheet, w.focus, s.focusMax(), w.effects, w.policies, w.uses,
                        w.struck));
            }
            return new EncounterState(base.id(), base.rowVersion(), phase, round, cursor, points, speech, passages,
                    profile, base.frozenSpace(), base.escapeZones(), base.actions(), base.opening(),
                    base.openingTarget(), openingStatus, list, ammunition, library, effectsApplied, base.objectives(), offer,
                    agreement, base.disengagement(), base.revision());
        }

        /** Record the current encounter row state after checking its arrow. */
        private void step(EncounterPhase next) {
            EncounterPhase previous = steps.isEmpty() ? base.phase() : steps.getLast().phase();
            if (next != previous) {
                previous.require(next);
            }
            phase = next;
            steps.add(new TacticalPlan.Step(phase, round, cursor, points, speech, passages, openingStatus, effectsApplied, offer,
                    agreement));
        }

        /** Append one event note. */
        private void note(String type, Map<String, Object> payload, boolean byPlayer) {
            notes.add(new TacticalPlan.Note(type, payload, byPlayer));
        }

        /** The acting participant's working copy. */
        private Working acting() {
            return participants.values().stream().filter(w -> cursor.equals(w.rank)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("the cursor names no participant"));
        }

        /** Common payload of an activation-scoped event; the player's events also name the player's actor. */
        private Payload activation(Working participant) {
            var payload = new Payload().put("encounterId", base.id().toString()).put("round", round)
                    .put("participantId", participant.source.id());
            if (participant.source.actorId() != null) {
                payload.put("actorId", participant.source.actorId().toString());
            }
            return payload;
        }

        /** Draw one die at the next ordinal of this operation and check its range. */
        private int draw(int sides) {
            int value = dice.value(nextDraw++, sides);
            if (value < 1 || value > sides) {
                throw new IllegalStateException("draw outside its die");
            }
            return value;
        }

        /** Draw one die and record its ordinal in the calculation that consumed it. */
        private int recorded(int sides, List<Object> ordinals) {
            ordinals.add(nextDraw);
            return draw(sides);
        }
    }

    /** Working tactical facts of one participant. */
    private static final class Working {
        private final EncounterState.Combatant source;
        private String zone;
        private Integer initiative;
        private Integer rank;
        private int reactions;
        private List<Integer> dice;
        private EncounterState.Status status;
        private int health;
        private boolean guarding;
        private int focus;
        private List<CombatEffects.Active> effects;
        private final Map<String, CombatReaction.Policy> policies;
        private final Map<String, CombatAbility.Use> uses;
        /** Current fighting values: the stored sheet, or the readied one once this operation readied an item. */
        private EncounterState.Sheet sheet;
        /** The values this operation's Ready/equip action set; null when it readied nothing. */
        private ReadiedGear readied;
        /** Strikes aimed at the participant this round. */
        private int struck;

        /** Start from the stored facts. */
        Working(EncounterState.Combatant source) {
            this.source = source;
            sheet = source.sheet();
            zone = source.zone();
            initiative = source.initiative();
            rank = source.rank();
            reactions = source.reactions();
            status = source.status();
            health = source.health();
            guarding = source.guarding();
            focus = source.focus();
            effects = new ArrayList<>(source.effects());
            policies = new TreeMap<>(source.policies());
            uses = new TreeMap<>(source.uses());
            struck = source.struck();
        }

        /** @return the participant's policy for a reaction; a reaction without one never fires */
        CombatReaction.Policy policy(String reaction) {
            return policies.getOrDefault(reaction, CombatReaction.Policy.OFF);
        }

        /** @return whether any stored fact differs */
        boolean changed() {
            return !zone.equals(source.zone()) || !java.util.Objects.equals(initiative, source.initiative())
                    || !java.util.Objects.equals(rank, source.rank()) || reactions != source.reactions()
                    || status != source.status() || health != source.health() || guarding != source.guarding()
                    || focus != source.focus() || !effects.equals(source.effects()) || !policies.equals(source.policies())
                    || !uses.equals(source.uses()) || struck != source.struck() || readied != null;
        }
    }

    /** Small ordered builder of non-null payload values. */
    private static final class Payload {
        private final Map<String, Object> values = new TreeMap<>();

        /** Add one value. */
        Payload put(String key, Object value) {
            values.put(key, java.util.Objects.requireNonNull(value, key));
            return this;
        }

        /** @return the payload */
        Map<String, Object> build() {
            return values;
        }
    }
}
