package org.rpgengine.commands;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.rpgengine.characters.CharacterRuleViolation;
import org.rpgengine.characters.CharacterService;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.combat.OpeningPolicy;
import org.rpgengine.combat.TacticalIntent;
import org.rpgengine.combat.TacticalRules;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.inventory.ItemChange;
import org.rpgengine.inventory.MerchantRules;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.progression.Advancement;
import org.rpgengine.progression.AdvancementChange;
import org.rpgengine.progression.EncounterLoot;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.quests.QuestFacts;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.quests.QuestStore;
import org.rpgengine.rules.CheckRules;
import org.rpgengine.rules.CombatProfile;
import org.rpgengine.rules.RestRules;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.Relationships;
import org.rpgengine.world.RomanceRules;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Current-state rule gate for registered intentions (P07.3), shared by admission and
 * canonical commit. It runs after {@link CommandSemantics} in the same transaction, while
 * the caller holds the campaign row lock that every canonical writer takes first, so the
 * facts read here cannot change before the caller's journal insert or effects commit.
 *
 * <p>Checked rules, each against committed state rather than a copied validation flag:
 * <ul>
 *   <li><b>Reachability and knowledge</b> — {@code MOVE} needs a current location, a different
 *       pinned destination that is disclosed or revealed to the player (P09.1) and an accessible
 *       authored link from here.</li>
 *   <li><b>Recipient knowledge and range</b> — {@code SPEAK} and ability targets must be other
 *       campaign actors that share the player's current location and are not concealed, or whose
 *       concealed origin has been revealed to the player (P09.1).</li>
 *   <li><b>Ownership and prerequisites</b> — {@code USE_ABILITY} needs a pinned ability the player
 *       has learned, its prerequisite abilities and skill ranks.</li>
 *   <li><b>Target policy and resources</b> — target count must fit the ability's policy and every
 *       declared nonzero cost must be affordable above the minimum of the acting player's own
 *       resource from the same pack vocabulary as the ability.</li>
 *   <li><b>Executable effects</b> — the ability's effect program must be one the local resolver
 *       executes, read actor values only in the player's own vocabulary and fit the per-operation
 *       durable draw budget (P07.4).</li>
 *   <li><b>Items (P10.2)</b> — {@code USE_ITEM} needs an instance the player holds whose pinned
 *       definition has a use contract (targets and effects are checked like an ability's, and a
 *       consuming use needs the instance unworn); {@code EQUIP_ITEM}/{@code UNEQUIP_ITEM} apply the
 *       P10.1 equipment constraints; {@code TRANSFER_ITEM} gives units of an unworn instance to a
 *       perceivable actor; {@code TRADE_ITEMS} needs a perceivable counterparty, unworn instances
 *       on both sides, every item priced and a counterparty that receives at least the value it gives. A merchant deals at its own
 *       prices only, so it refuses that exchange ({@code TRADE_REFUSED}).</li>
 *   <li><b>Merchants (P17.1-D.3)</b> — {@code BUY_ITEMS} and {@code SELL_ITEMS} need a perceivable actor whose pinned definition
 *       trades and who is free ({@code TRADE_REFUSED}), unworn instances of the seller that are not the currency
 *       ({@code ITEM_UNAVAILABLE}) in units it holds ({@code QUANTITY_ILLEGAL}), a price of at least one coin for each, and a payer
 *       with enough money: {@code RESOURCE_INSUFFICIENT} for the player, {@code TRADE_REFUSED} for the merchant and for money
 *       spread over more than {@link MerchantRules#MAX_PAYMENT_STACKS} stacks.</li>
 *   <li><b>Quests (P10.3)</b> — {@code ACCEPT_QUEST}, {@code SUSPEND_QUEST} and {@code RESUME_QUEST} name a
 *       pinned, non-secret quest whose stored status (or initial status, when it has no row) is
 *       {@code available}, {@code active} and {@code suspended} respectively. An unknown, undiscovered,
 *       hidden or ended quest, and any other status, share one category ({@code QUEST_UNAVAILABLE}).</li>
 *   <li><b>Topics (P22.5-A)</b> — a {@code SPEAK} that names a topic needs one the pack gives the person spoken to, on a
 *       condition the player meets now ({@code PREREQUISITE_UNMET}); words alone need none.</li>
 *   <li><b>Promises (P22.5-C)</b> — a {@code SPEAK} that promises needs room for one more open promise, no open one to that
 *       person about the same thing, a quest the player knows and has not ended ({@code QUEST_UNAVAILABLE}) and a time inside the
 *       clock ({@code TIME_ILLEGAL}); a companion who travels along cannot be promised a return. {@code KEEP_PROMISE} needs an
 *       open promise of the player on their word, or a debt (P22.12-D2) whose units the player holds unworn
 *       ({@code RESOURCE_INSUFFICIENT}), {@code RELEASE_PROMISE} any open promise between the two that is no debt, both the other person
 *       perceived here and what the player owes still in time. The other refusals are {@code PREREQUISITE_UNMET}.</li>
 *   <li><b>Romance (P22.7-D)</b> — {@code ASK_ROMANCE} needs the player's own consent for this campaign with an adult protagonist, a
 *       free person perceived here whom the author declares an adult and gives an answer, and exactly the next step, not beyond what
 *       the player allows, not after a no and not twice in one world day. {@code END_ROMANCE} needs a romance that has not ended,
 *       wherever the person is. Every refusal is {@code PREREQUISITE_UNMET}, so none says how somebody feels.</li>
 *   <li><b>Meetings (P22.10-D)</b> — {@code ARRANGE_MEETING} names a free person perceived here who does not travel along, one of the
 *       places where the author lets them meet the player, and a part of a day that begins later and within a week ({@link Meetings}).
 *       The player has no meeting with them yet and room for one more. Every refusal but the perception is {@code MEETING_UNAVAILABLE}.
 *       A person who does not want to is no refusal: that is their answer.</li>
 *   <li><b>Time and rest (P10.4)</b> — a wait is at most four hours, and every duration (travel along an
 *       authored link, waiting, a rest policy's full length) must fit the bounded clock. {@code REST} names a
 *       pinned policy whose required location tag the player's location carries and whose resource vocabulary
 *       is the player's, otherwise the one {@code REST_UNAVAILABLE} category applies.</li>
 *   <li><b>Activities (P22.10-C)</b> — {@code DO_ACTIVITY} names a pinned activity of the player's location whose condition is met,
 *       otherwise {@code ACTIVITY_UNAVAILABLE}. It can begin at this hour and on this day and is not at its limit
 *       ({@code ACTIVITY_CLOSED}), the player can pay what it costs and holds, unworn, what it uses up
 *       ({@code RESOURCE_INSUFFICIENT}), the engine can execute what comes of it ({@code EFFECT_UNSUPPORTED}) and it fits the clock.</li>
 *   <li><b>Moments (P22.11)</b> — {@code CHOOSE_MOMENT} names the one moment that waits for a choice and one of its choices whose
 *       condition is met, otherwise {@code MOMENT_UNAVAILABLE}. What the choice takes and does is checked like an activity's. Whether the
 *       moment passes is never decided here: it did so with an earlier command or it is still open.</li>
 *   <li><b>Contests (P22.12-B)</b> — {@code CONTEST_STEP} names a free person perceived here, one of their contests that is neither won
 *       nor lost too recently, and a step that {@link Contests#open} offers now, otherwise {@code CONTEST_UNAVAILABLE}. The engine can
 *       execute what comes of winning and of losing ({@code EFFECT_UNSUPPORTED}), and some dice could bring the step off
 *       ({@code PREREQUISITE_UNMET}).</li>
 *   <li><b>Encounter entry (P11.1)</b> — {@code ENGAGE} names a pinned encounter template whose location is the
 *       player's current location and whose pack is the player's vocabulary (its combat profile maps the player's own
 *       attributes and Health pool); the player has every mapped role attribute as an integer in the supported role
 *       range (since P11.2, because a fight whose initiative total cannot be stored could never start) and Health above
 *       its minimum, no encounter of the campaign is active, and an opening strike is declared only when the template's
 *       policy allows
 *       one and it names a hostile participant. Since P13.2-C.5 a named prepared fight must also be one of this campaign for
 *       that template, made at its present revision and recovery generation ({@link EncounterPlans#enterable}). Every refusal
 *       shares {@code ENCOUNTER_UNAVAILABLE}, so a stale plan reads like one that never existed.</li>
 *   <li><b>Tactical intentions (P11.2, P11.3)</b> — the campaign's active encounter must exist and its player participant
 *       must be the acting player; {@link TacticalRules} then decides turn, movement, addressing, speech allowance,
 *       declared-action eligibility, attack reach, the Guard action, abilities, prevention, reaction policies, answers to an
 *       offer and action points over the stored tactical state ({@code TURN_UNAVAILABLE},
 *       {@code ZONE_UNAVAILABLE}, {@code TARGET_ILLEGAL}, {@code SPEECH_LIMIT_REACHED}, {@code INTERACTION_UNAVAILABLE},
 *       {@code OFFER_UNAVAILABLE}, {@code ACTION_POINTS_INSUFFICIENT}). The initiative roll and the end of an activation may close a round, so
 *       the clock must be able to take one round's seconds ({@code TIME_ILLEGAL}). Since P11.5 {@code READY_ITEM} also applies the
 *       {@code EQUIP_ITEM}/{@code UNEQUIP_ITEM} rules ({@code ITEM_UNAVAILABLE}, {@code EQUIPMENT_ILLEGAL}) and refuses a weapon whose
 *       hit applies an effect the fight did not freeze ({@code EFFECT_UNSUPPORTED}), and {@code SETTLE_ENCOUNTER} needs the
 *       fight it names at its outcome ({@code TURN_UNAVAILABLE}) and, when that fight ended inside a round, room on the clock
 *       for the round's seconds ({@code TIME_ILLEGAL}). Since P15.4-B {@code COMBAT_USE_DRAFT} previews the draft again
 *       against the fight pack's pinned creative profile ({@link DraftUse}: {@code ABILITY_UNAVAILABLE} without a profile,
 *       {@code EFFECT_UNSUPPORTED} outside its bounds, {@code PREREQUISITE_UNMET}), then applies the ability rules to the
 *       candidate (its cooldown counted from the player's last draft, prevention, Focus, targets, points). The exploration
 *       command {@code LEARN_DRAFT} previews its draft against the profile of the player's vocabulary pack with the same
 *       three categories, and refuses a ninth recipe or a hundredth version as {@code ABILITY_UNAVAILABLE}
 *       ({@link LearnedRecipes}).</li>
 *   <li><b>Advancement (P13.6-D)</b> — {@code ADVANCE_CHARACTER} is decided by {@link Advancement#purchase} over the player's
 *       stored record and the growth profile of the player's vocabulary pack. A missing prerequisite is
 *       {@code PREREQUISITE_UNMET}; no profile or record, an unknown or unoffered choice, a limit, an ability already learned
 *       and too few points share {@code ADVANCEMENT_UNAVAILABLE}.</li>
 *   <li><b>Loot (P13.6-E)</b> — {@code CLAIM_LOOT} names a lot that {@link ProgressionStore#openLots} still offers at the
 *       player's location: left by a defeated opponent of a settled fight the player did not lose, never claimed before, and of a
 *       pinned item. Every other case, an unknown fight included, shares {@code LOOT_UNAVAILABLE}.</li>
 *   <li><b>Causal attribution</b> — at commit, resolved effects may only touch the participants
 *       this intention lawfully involves ({@link #requireAttributed}).</li>
 * </ul>
 * {@code WAIT} is legal up to {@link WorldClock#MAX_WAIT_SECONDS}; {@code MOVE}, {@code WAIT} and
 * {@code REST} must also fit what is left of the bounded world clock ({@code TIME_ILLEGAL}). {@code REST}
 * needs a pinned rest policy the player can take here ({@code REST_UNAVAILABLE}, P10.4).
 * {@link LocalActionResolver} calculates the effects of an intention that passed here.
 * A reveal is a typed knowledge record ({@link KnowledgeLedger#revealedTo}): a current TRUE
 * {@code EXISTS} claim about the location or actor that is common knowledge or that the player
 * KNOWS or BELIEVES. Free-text {@code campaign_known_fact} rows, rumors and suspicions never reveal.
 * {@link #perceived} reuses the same perception rule for the observation that follows a commit.
 * Every rule rejection is a sanitized {@link OperationAdmissionFailure}; an unattributable
 * resolved effect is a trusted-resolver defect and raises {@link IllegalStateException}.
 * Both escape the caller's transaction and therefore roll back everything it wrote.
 */
final class CommandRules {
    /**
     * Most units one operation may create across all recipients. It keeps the instance mutations,
     * ledger entries and announcing events of a single commit far below the plan bounds.
     */
    static final int MAX_CREATED_UNITS = org.rpgengine.content.PackCompiler.CREATED_UNITS_MAX;

    /** Static transaction participant with no lifecycle or external clients. */
    private CommandRules() { }

    /**
     * Most dice an item's use contract may draw in a fight, half the operation's budget of 128. Since P11.5 an item that
     * fells the player ends the fight, so no strike follows it in the operation and the budget alone would allow more; the
     * limit stays as the documented refusal ({@code EFFECT_UNSUPPORTED}) rather than as a sum of what must still fit.
     */
    private static final int MAX_COMBAT_ITEM_DRAWS = 64;

    /** One held instance as read under the campaign lock: definition, units and whether it is worn. */
    private record Held(String definition, int quantity, boolean worn) { }

    /**
     * Validate one decoded intention for the already eligible acting player.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign whose row the caller has locked
     * @param player acting player returned by {@link CommandSemantics#requireEligible}
     * @param command decoded intention from the frozen canonical bytes
     * @param content catalog preloaded outside the lock; required only by rules that need definitions
     * @return actors this intention involves: the player plus a recipient or explicit targets
     * @throws OperationAdmissionFailure with the first violated rule's category
     */
    static Set<UUID> require(JdbcTemplate jdbc, UUID campaign, UUID player, TypedCommand command,
            CommandRuleCatalogs.Content content) {
        var check = new Check(jdbc, campaign, player, content);
        var participants = new LinkedHashSet<UUID>();
        participants.add(player);
        switch (command) {
            case TypedCommand.Move move -> check.reachable(move.destinationId());
            case TypedCommand.Wait wait -> check.waitable(wait.seconds());
            case TypedCommand.Rest rest -> check.rest(rest.restId());
            case TypedCommand.DoActivity activity -> check.activity(activity.activityId());
            case TypedCommand.ChooseMoment chosen -> check.moment(chosen.momentId(), chosen.choiceId());
            case TypedCommand.Engage engage -> check.engage(engage);
            case TypedCommand.Tactical tactical -> {
                check.tactical(tactical);
                if (tactical instanceof TypedCommand.SettleEncounter) {
                    // Whoever a lost fight leaves the player owing something is party to the debt, wherever they are (P22.12-D2).
                    participants.addAll(check.creditor());
                }
            }
            case TypedCommand.Speak speech -> {
                if (speech.recipientActorId().equals(player)) {
                    throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
                }
                check.perceivable(speech.recipientActorId());
                if (speech.topicId() != null) {
                    check.topic(speech.recipientActorId(), speech.topicId());
                }
                if (speech.promise() != null) {
                    check.promise(speech.recipientActorId(), speech.promise());
                }
                participants.add(speech.recipientActorId());
            }
            case TypedCommand.UseAbility use -> participants.addAll(check.ability(use));
            case TypedCommand.UseItem use -> participants.addAll(check.itemUse(use));
            case TypedCommand.EquipItem equip -> check.equip(equip.itemInstanceId());
            case TypedCommand.UnequipItem unequip -> check.unequip(unequip.itemInstanceId());
            case TypedCommand.TransferItem gift -> {
                if (gift.recipientActorId().equals(player)) {
                    throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
                }
                check.perceivable(gift.recipientActorId());
                check.give(gift.itemInstanceId(), gift.quantity());
                participants.add(gift.recipientActorId());
            }
            case TypedCommand.AcceptQuest accept -> check.quest(accept.questId(), QuestStatus.AVAILABLE);
            case TypedCommand.SuspendQuest suspend -> check.quest(suspend.questId(), QuestStatus.ACTIVE);
            case TypedCommand.ResumeQuest resume -> check.quest(resume.questId(), QuestStatus.SUSPENDED);
            case TypedCommand.LearnDraft learn -> check.learnDraft(learn);
            case TypedCommand.AdvanceCharacter advance -> check.advance(advance);
            case TypedCommand.ClaimLoot claim -> check.loot(claim);
            case TypedCommand.KeepPromise keep -> participants.add(check.keepPromise(keep.commitmentId()));
            case TypedCommand.ReleasePromise release -> participants.add(check.releasePromise(release.commitmentId()));
            case TypedCommand.AskRomance ask -> {
                check.askRomance(ask.personActorId(), ask.step());
                participants.add(ask.personActorId());
            }
            case TypedCommand.EndRomance end -> {
                check.endRomance(end.personActorId());
                participants.add(end.personActorId());
            }
            case TypedCommand.ArrangeMeeting ask -> {
                check.arrange(ask);
                participants.add(ask.personActorId());
            }
            case TypedCommand.ContestStep step -> {
                check.contest(step);
                participants.add(step.personActorId());
            }
            case TypedCommand.TradeItems trade -> {
                if (trade.counterpartyActorId().equals(player)) {
                    throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
                }
                check.perceivable(trade.counterpartyActorId());
                check.trades(trade.counterpartyActorId());
                check.trade(trade);
                participants.add(trade.counterpartyActorId());
            }
            case TypedCommand.Shopping deal -> {
                if (deal.merchantActorId().equals(player)) {
                    throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
                }
                check.perceivable(deal.merchantActorId());
                check.trades(deal.merchantActorId());
                check.shop(deal);
                participants.add(deal.merchantActorId());
            }
        }
        return Set.copyOf(participants);
    }

    /**
     * Reject resolved effects that the admitted intention cannot have caused: every adjusted
     * resource, placed actor, item mutation, created item and equipment change must belong to a
     * participant, every settled reward addressed to an actor must name one as its recipient, every recorded visit must be a
     * participant's, and every event actor must be absent or a participant. An advancement change must belong to a participant
     * and raise only that actor's own pools (P13.6-C); it changes the build only as the one step an {@code ADVANCE_CHARACTER}
     * names (P13.6-D). Loot is settled only by the {@code CLAIM_LOOT} that names that very lot (P13.6-E). A resolver bug or a
     * forged plan therefore cannot charge or credit an uninvolved actor. Runs under the commit's campaign lock before any entity
     * changes.
     *
     * @throws IllegalStateException for an unattributable or out-of-scope effect
     */
    static void requireAttributed(JdbcTemplate jdbc, UUID campaign, Set<UUID> participants, ResolvedCommit plan) {
        for (var change : plan.resources()) {
            List<UUID> owner = owner(jdbc, campaign, change.resourceId());
            if (owner.isEmpty() || !participants.contains(owner.getFirst())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        for (var placement : plan.placements()) {
            if (!participants.contains(placement.actorId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        // Items: every instance mutation, creation and equipment change must stay between participants.
        for (ItemChange change : plan.items().changes()) {
            boolean attributable = switch (change) {
                case ItemChange.Update update -> participants.contains(update.expectedOwner())
                        && participants.contains(update.newOwner());
                case ItemChange.Delete delete -> participants.contains(delete.expectedOwner());
                case ItemChange.Insert insert -> participants.contains(insert.ownerId());
            };
            if (!attributable) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        for (var creation : plan.items().creations()) {
            if (!participants.contains(creation.recipientId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        for (var removal : plan.conditions()) {
            if (!participants.contains(removal.actorId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        for (var change : plan.items().equipment()) {
            if (!participants.contains(change.actorId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        // A reward whose recipient names an actor must name a participant; other recipient keys (a group or
        // faction recipient policy) do not identify an actor and are not attributed here. A recorded visit
        // belongs to the visiting participant. A lot is taken only by the intention that names it.
        String lot = plan.intent() != null && plan.intent().command() instanceof TypedCommand.ClaimLoot claim
                ? EncounterLoot.sourceKey(claim.encounterId(), claim.lotId()) : null;
        for (var reward : plan.rewards()) {
            if (isActorKey(reward.recipientKey()) && participants.stream()
                    .noneMatch(actor -> actor.toString().equals(reward.recipientKey()))
                    || reward.sourceKey().startsWith(EncounterLoot.SOURCE_PREFIX) && !reward.sourceKey().equals(lot)) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        // An encounter entry may name campaign actors only among the participants (the player in P11.1).
        if (plan.encounter() != null) {
            for (var participant : plan.encounter().frozen().participants()) {
                if (participant.actorId() != null && !participants.contains(participant.actorId())) {
                    throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
                }
            }
        }
        // Tactical progress may only advance the campaign's own active encounter (P11.2).
        if (plan.progress() != null && !EncounterWriter.active(jdbc, campaign)
                .map(active -> active.id().equals(plan.progress().encounterId())).orElse(false)) {
            throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
        }
        for (var visit : plan.quests().visits()) {
            if (!participants.contains(visit.actorId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        // A learned recipe belongs to the learning participant (P15.4-B).
        if (plan.recipe() != null && !participants.contains(plan.recipe().actorId())) {
            throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
        }
        // Advancement belongs to a participant and raises only that actor's pools. An award never changes the build: skills,
        // attributes and abilities are the player's own choice, made one step at a time by a command that earns nothing.
        if (plan.advancement() != null) {
            var change = plan.advancement();
            var purchase = plan.intent() != null && plan.intent().command() instanceof TypedCommand.AdvanceCharacter advance
                    ? advance.purchase() : null;
            if (!participants.contains(change.actorId()) || change.purchase() != (purchase != null)
                    || purchase != null && !bought(jdbc, campaign, change, purchase) || !change.maxima().stream()
                    .allMatch(raised -> owner(jdbc, campaign, raised.resourceId()).contains(change.actorId()))) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        for (var event : plan.events()) {
            if (event.actorId() != null && !participants.contains(event.actorId())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
        // Knowledge records of uninvolved actors (their beliefs, sightings, commitments or testimony)
        // cannot be written by this intention; a mere subject of a claim or sighting is not touched.
        for (var change : plan.knowledge()) {
            if (!participants.containsAll(change.actors())) {
                throw new IllegalStateException("resolved effect is not attributable to the admitted intention");
            }
        }
    }

    /**
     * Whether a change is exactly the step a purchase names, on the record as stored now (P13.6-D): one more rank or point of
     * that skill or attribute with every other value as it was, or that one ability, and a standing that earns nothing.
     */
    private static boolean bought(JdbcTemplate jdbc, UUID campaign, AdvancementChange change, Advancement.Purchase purchase) {
        var stored = ProgressionStore.read(jdbc, campaign, change.actorId()).orElse(null);
        if (stored == null) {
            return false;
        }
        var before = stored.standing();
        var after = change.after();
        boolean paid = after.xp() == before.xp() && after.level() == before.level()
                && after.trainingPoints() <= before.trainingPoints() && after.attributePoints() <= before.attributePoints();
        return paid && switch (purchase) {
            case Advancement.SkillRank rank -> stepped(stored.build().skills(), rank.skillId()).equals(change.skills());
            case Advancement.AttributeIncrease increase -> stepped(stored.build().attributes(), increase.attribute())
                    .equals(change.attributes());
            case Advancement.Unlock unlock -> unlock.abilityId().equals(change.unlocked());
        };
    }

    /** The same values with one of them a step higher; an absent one counts as zero. */
    private static Map<String, Integer> stepped(Map<String, Integer> values, String key) {
        var next = new HashMap<>(values);
        next.merge(key, 1, Integer::sum);
        return next;
    }

    /** The actor that owns a resource pool of this campaign, or an empty list for an unknown pool. */
    private static List<UUID> owner(JdbcTemplate jdbc, UUID campaign, UUID resource) {
        return jdbc.query("select actor_id from actor_resource where id = ? and campaign_id = ?",
                (row, index) -> row.getObject(1, UUID.class), resource, campaign);
    }

    /** Whether a reward recipient key is the canonical text of an actor identity. */
    private static boolean isActorKey(String key) {
        try {
            return UUID.fromString(key).toString().equals(key);
        } catch (IllegalArgumentException notAnActor) {
            return false;
        }
    }

    /**
     * What the acting player perceives after the commit's effects: its current location and every
     * other campaign actor there that passes the same perception rule as {@code SPEAK} recipients,
     * ordered by identity. Runs under the commit's campaign lock after placements and knowledge
     * changes were written, so movement and reveals of this very operation count.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign whose row the caller has locked
     * @param player acting player
     * @param content pinned catalog, possibly unavailable
     * @return the perception, or null when nothing can be observed safely: no current location, no
     *         pinned catalog (concealment could not be decided) or more co-present actors than
     *         {@link KnowledgeLedger#MAX_OBSERVED}; null never records a sighting or an absence
     */
    static Perception perceived(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content) {
        if (content.catalog() == null) {
            return null;
        }
        var check = new Check(jdbc, campaign, player, content);
        try {
            check.catalog();
        } catch (OperationAdmissionFailure unavailable) {
            // A catalog of another revision cannot decide concealment for this campaign.
            return null;
        }
        String here = check.here();
        if (here == null) {
            return null;
        }
        List<UUID> present = jdbc.queryForList("select id from actor where campaign_id = ? and location_id = ? "
                + "and id <> ? order by id limit ?", UUID.class, campaign, here, player, KnowledgeLedger.MAX_OBSERVED + 1);
        if (present.size() > KnowledgeLedger.MAX_OBSERVED) {
            return null;
        }
        var seen = new java.util.ArrayList<UUID>();
        for (UUID actor : present) {
            try {
                check.perceivable(actor);
                seen.add(actor);
            } catch (OperationAdmissionFailure concealed) {
                // Concealed, unresolvable or revealed-to-nobody actors are simply not perceived.
            }
        }
        return new Perception(here, List.copyOf(seen));
    }

    /**
     * Result of {@link #perceived}.
     *
     * @param location the player's current location
     * @param actors perceived co-present actors, ordered by identity
     */
    record Perception(String location, List<UUID> actors) { }

    /**
     * The authored encounters the player could enter now with a plain {@code ENGAGE} (P13.2-B): every pinned template at
     * the player's current location that the {@code ENGAGE} rule gate ({@code Check#engage}) admits without an opening
     * strike, in template ID order. The gate is the admission gate itself, not a copy, so an offered template is one the
     * same committed state would admit and a refused one is never named. Runs in the caller's transaction (a read-only
     * snapshot is enough: the gate only reads), so the list describes the revision that snapshot sees.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign already authorized by the caller
     * @param player the campaign's creation player, already checked to be a character by the caller
     * @param content catalog preloaded outside the caller's transaction
     * @return the admissible templates; empty without a pinned catalog of this revision (including a paused campaign) or
     *         without a current location
     */
    static List<EncounterTemplate> engageable(JdbcTemplate jdbc, UUID campaign, UUID player,
            CommandRuleCatalogs.Content content) {
        if (content.catalog() == null) {
            return List.of();
        }
        var check = new Check(jdbc, campaign, player, content);
        CommandRuleCatalog catalog;
        try {
            catalog = check.catalog();
        } catch (OperationAdmissionFailure unavailable) {
            // A catalog of another revision cannot decide entry for this campaign.
            return List.of();
        }
        String here = check.here();
        if (here == null) {
            return List.of();
        }
        var offered = new java.util.ArrayList<EncounterTemplate>();
        for (EncounterTemplate template : new TreeMap<>(catalog.combat().templates()).values()) {
            if (!here.equals(template.location())) {
                continue;
            }
            try {
                check.engage(new TypedCommand.Engage(template.id(), null));
                offered.add(template);
            } catch (OperationAdmissionFailure refused) {
                // Refused entry is simply not offered; the reason stays private, as an ENGAGE refusal's does.
            }
        }
        return List.copyOf(offered);
    }

    /**
     * The merchants at the player's location that {@code BUY_ITEMS} and {@code SELL_ITEMS} would address now, chosen by the gate
     * itself: perceived, free and with pinned prices (P17.1-D.4). A read-only snapshot is enough.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign already authorized by the caller
     * @param player the campaign's creation player, already checked to be a character by the caller
     * @param content catalog preloaded outside the caller's transaction
     * @return the merchants; none without a pinned catalog of this revision (including a paused campaign) or without a location
     */
    static ShopOffers.Here merchants(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content) {
        if (content.catalog() == null) {
            return ShopOffers.Here.NOBODY;
        }
        var check = new Check(jdbc, campaign, player, content);
        CommandRuleCatalog catalog;
        try {
            catalog = check.catalog();
        } catch (OperationAdmissionFailure unavailable) {
            // A catalog of another revision cannot decide a deal for this campaign.
            return ShopOffers.Here.NOBODY;
        }
        if (catalog.merchants().isEmpty() || check.here() == null) {
            return ShopOffers.Here.NOBODY;
        }
        var trading = new java.util.ArrayList<ShopOffers.Merchant>();
        for (UUID actor : jdbc.queryForList("select id from actor where campaign_id = ? and location_id = ? and id <> ? "
                + "and definition_id = any(?) order by id", UUID.class, campaign, check.here(), player,
                catalog.merchants().keySet().toArray(new String[0]))) {
            try {
                check.perceivable(actor);
                check.trades(actor);
                trading.add(new ShopOffers.Merchant(actor, check.prices(actor)));
            } catch (OperationAdmissionFailure refused) {
                // A concealed or captive merchant is simply not listed; the reason stays private.
            }
        }
        var values = new HashMap<String, Integer>();
        catalog.items().forEach((id, item) -> {
            if (item.value() != null) {
                values.put(id, item.value());
            }
        });
        return new ShopOffers.Here(player, trading, values);
    }

    /** Build a sanitized category for {@code throw}; the caller's transaction rolls back every write. */
    private static OperationAdmissionFailure fail(OperationAdmissionFailure.Kind kind) {
        return new OperationAdmissionFailure(kind);
    }

    /**
     * Call-local rule reader. The pinned catalog is resolved lazily so that rules needing
     * no definitions (for example speech to an actor without an authored origin) never fail
     * merely because content is unavailable.
     */
    private static final class Check {
        private final JdbcTemplate jdbc;
        private final UUID campaign;
        private final UUID player;
        private final CommandRuleCatalogs.Content content;
        private CommandRuleCatalog catalog;
        private String here;
        private String origin;
        private boolean located;

        /** Bind the locked campaign, acting player and preloaded content. */
        Check(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalogs.Content content) {
            this.jdbc = jdbc;
            this.campaign = campaign;
            this.player = player;
            this.content = content;
        }

        /** Return the catalog for the campaign's frozen revision, or fail closed. */
        CommandRuleCatalog catalog() {
            if (catalog == null) {
                catalog = content.require(jdbc.queryForObject("select content_revision_id from campaign where id = ?",
                        UUID.class, campaign));
            }
            return catalog;
        }

        /** Current committed location of the player; null when the save records none. */
        String here() {
            if (!located) {
                // Location is mutable world state; the creation-profile origin is frozen by a trigger.
                var row = jdbc.queryForObject("select location_id, definition_id from actor "
                        + "where campaign_id = ? and id = ?", (result, index) -> new String[] {result.getString(1),
                        result.getString(2)}, campaign, player);
                here = row[0];
                origin = row[1];
                located = true;
            }
            return here;
        }

        /** Canonical creation-profile ID the player was created from; null for legacy rows. */
        private String origin() {
            here();
            return origin;
        }

        /**
         * Movement uses one authored link. Unknown, concealed (and not revealed), current, unlinked
         * and blocked destinations share one category so a secret location or route is never confirmed.
         */
        void reachable(String destination) {
            String current = here();
            if (current == null || current.equals(destination)) {
                throw fail(OperationAdmissionFailure.Kind.DESTINATION_UNAVAILABLE);
            }
            var rules = catalog();
            var origin = rules.locations().get(current);
            var target = rules.locations().get(destination);
            if (origin == null || target == null || !origin.accessibleLinks().contains(destination)
                    || (!target.disclosed() && !KnowledgeLedger.revealedTo(jdbc, campaign, player,
                            KnowledgeRefs.location(destination)))) {
                throw fail(OperationAdmissionFailure.Kind.DESTINATION_UNAVAILABLE);
            }
            // The journey's authored duration must fit what is left of the bounded clock.
            timeFits(origin.travelSeconds(destination));
        }

        /**
         * A wait is legal up to {@link WorldClock#MAX_WAIT_SECONDS}; anything longer is a rest or a journey,
         * which declare their own duration. It must also fit what is left of the bounded clock.
         */
        void waitable(long seconds) {
            if (seconds > WorldClock.MAX_WAIT_SECONDS) {
                throw fail(OperationAdmissionFailure.Kind.TIME_ILLEGAL);
            }
            timeFits(seconds);
        }

        /**
         * A rest names a pinned policy that the player can take here: any required location tag is present,
         * the policy's resource vocabulary is the player's (only needed when it restores a resource), and its
         * full duration fits the clock. An interrupted rest takes less time, so the full duration is the bound.
         */
        void rest(String restId) {
            var policy = catalog().rests().get(restId);
            String current = here();
            if (policy == null || current == null) {
                throw fail(OperationAdmissionFailure.Kind.REST_UNAVAILABLE);
            }
            var location = catalog().locations().get(current);
            if (policy.locationTag() != null && (location == null || !location.tags().contains(policy.locationTag()))) {
                throw fail(OperationAdmissionFailure.Kind.REST_UNAVAILABLE);
            }
            if (!policy.restores().isEmpty() && !policy.pack().equals(vocabulary())) {
                throw fail(OperationAdmissionFailure.Kind.REST_UNAVAILABLE);
            }
            timeFits(RestRules.elapsedSeconds(policy, false));
        }

        /**
         * An activity is offered at a place, on a condition; then it has hours and a limit; then it may be beyond the character; then it
         * takes something. The first group shares one refusal, so nobody learns of an activity they are not offered.
         */
        void activity(String activityId) {
            var activity = catalog().activities().get(activityId);
            String current = here();
            if (activity == null || current == null || !activity.at(current, catalog().locations().get(current))
                    || !holds(activity.when())) {
                throw fail(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE);
            }
            var check = activity.check();
            runnable(activity.contract(), 0, check == null ? 0 : CheckRules.DICE);
            Attempts.Odds odds = null;
            if (check != null) {
                runnable(check.setback(), 0, CheckRules.DICE);
                // An attribute key belongs to a pack, like the resource of a cost: another pack's means something else.
                odds = activity.contract().pack().equals(vocabulary()) ? Attempts.read(jdbc, campaign, player, check, catalog()) : null;
                if (odds == null) {
                    throw fail(OperationAdmissionFailure.Kind.EFFECT_UNSUPPORTED);
                }
            }
            if (!activity.hours().open(now()) || activity.limit() != null
                    && Activities.left(jdbc, campaign, player, activityId, activity.limit(), now()) == 0) {
                throw fail(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED);
            }
            if (odds != null && odds.figures().hopeless()) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
            affordable(activity.contract(), activity.items());
            timeFits(activity.seconds());
        }

        /**
         * A choice belongs to the moment that is open, and its condition holds; then it takes something. The first group shares one
         * refusal, so nobody learns of a moment that is not theirs to decide.
         */
        void moment(String momentId, String choiceId) {
            var moment = catalog().moments().get(momentId);
            var choice = moment == null ? null : moment.choice(choiceId);
            var open = choice == null ? null : Moments.open(jdbc, campaign, player, catalog());
            if (open == null || !open.id().equals(momentId) || !holds(choice.when())) {
                throw fail(OperationAdmissionFailure.Kind.MOMENT_UNAVAILABLE);
            }
            runnable(choice.contract(), 0);
            affordable(choice.contract(), choice.items());
        }

        /** Whether a condition over what the player did and has is met now; an absent one always is. */
        private boolean holds(QuestPredicate when) {
            return when == null || when.test(QuestFacts.read(jdbc, campaign, player, catalog().quests(), catalog().conditions(),
                    catalog().relationships()));
        }

        /** The player can pay what an activity or a choice costs and holds, unworn, what it uses up. */
        private void affordable(CommandRuleCatalog.Ability contract, Map<String, Integer> items) {
            payable(contract);
            items.forEach(this::carries);
        }

        /** The player holds these units, unworn, in stacks one command can take them from. */
        private void carries(String item, int quantity) {
            // Only the largest stacks count, the ones InventoryModel#spend takes, so one command changes a bounded number of rows.
            Long units = jdbc.queryForObject("select coalesce(sum(held.quantity), 0) from (select i.quantity from item_instance i "
                    + "where i.campaign_id = ? and i.actor_id = ? and i.definition_id = ? and not exists (select 1 from "
                    + "equipment_assignment e where e.campaign_id = i.campaign_id and e.item_instance_id = i.id) order by "
                    + "i.quantity desc limit ?) held", Long.class, campaign, player, item,
                    org.rpgengine.inventory.InventoryModel.MAX_SPENT_STACKS);
            if (units == null || units < quantity) {
                throw fail(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT);
            }
        }

        /**
         * Entry needs the named template here, a profile over the player's own vocabulary, a standing player and no
         * active encounter; an opening strike also needs a policy that allows one and a hostile target, and a prepared
         * fight must be enterable now and belong to the named template. Template existence, location, vocabulary, target
         * and plan share one category, so a refusal does not confirm that an encounter exists elsewhere.
         */
        void engage(TypedCommand.Engage engage) {
            var combat = catalog().combat();
            var template = combat.templates().get(engage.encounterId());
            String current = here();
            if (template == null || current == null || !current.equals(template.location())
                    || !template.pack().equals(vocabulary())) {
                throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
            }
            var profile = combat.profiles().get(template.pack());
            // A defeated (minimum Health) player cannot start a fight, and a save without the Health pool has none.
            var health = jdbc.query("select current_value > minimum_value from actor_resource where campaign_id = ? "
                    + "and actor_id = ? and resource_key = ?", (row, index) -> row.getBoolean(1), campaign, player,
                    profile.health());
            if (health.isEmpty() || !health.getFirst()) {
                throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
            }
            // Every role attribute must be a stored integer in the supported range: the frozen profile never reads a
            // silent zero, and a value outside the range could not store its initiative total (V23), which would leave
            // the fight at ENTERING for good.
            for (String attribute : new java.util.TreeSet<>(profile.roles().values())) {
                var stored = jdbc.query("select attributes ->> ? from character_state where campaign_id = ? and actor_id = ? "
                        + "and jsonb_typeof(attributes -> ?) = 'number'", (row, index) -> row.getString(1), attribute,
                        campaign, player, attribute);
                if (stored.isEmpty() || !roleValue(stored.getFirst())) {
                    throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
                }
            }
            // The mode gate already refuses entry during combat; the stored lifecycle is checked as well.
            if (Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from encounter where campaign_id = ? "
                    + "and phase not in ('SETTLED', 'NARRATIVE_RESUME'))", Boolean.class, campaign))) {
                throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
            }
            if (engage.openingStrike() != null) {
                var target = template.participant(engage.openingStrike());
                if (template.opening() == OpeningPolicy.FORBIDDEN || target == null
                        || target.side() != EncounterTemplate.Side.HOSTILE) {
                    throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
                }
            }
            // Checked again inside the commit, before the revision advances, so both checks see the plan's own revision.
            if (engage.planId() != null && EncounterPlans.enterable(jdbc, campaign, engage.planId())
                    .filter(plan -> plan.template().equals(template.id())).isEmpty()) {
                throw fail(OperationAdmissionFailure.Kind.ENCOUNTER_UNAVAILABLE);
            }
        }

        /**
         * A tactical intention needs the campaign's active encounter, played by this player, and the
         * {@link TacticalRules} verdict over its stored tactical state. A missing encounter is a turn refusal: there is
         * no decision to take.
         */
        void tactical(TypedCommand.Tactical tactical) {
            var state = EncounterWriter.state(jdbc, campaign)
                    .orElseThrow(() -> fail(OperationAdmissionFailure.Kind.TURN_UNAVAILABLE));
            if (!player.equals(state.player().actorId())) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
            // A draft is previewed again here, at this state (P15.4-B): its own problems come before the turn, because a draft
            // that breaks its profile is refused at every turn; then its candidate meets the ability rules.
            var refusal = tactical instanceof TypedCommand.CombatUseDraft draft
                    ? TacticalRules.draftRefusal(state, (TacticalIntent.UseDraft) draft.intent(),
                            DraftUse.candidate(catalog(), state, draft.draft(), learned()))
                    : TacticalRules.refusal(state, tactical.intent());
            if (refusal != null) {
                throw fail(switch (refusal) {
                    case TURN -> OperationAdmissionFailure.Kind.TURN_UNAVAILABLE;
                    case ACTION_POINTS -> OperationAdmissionFailure.Kind.ACTION_POINTS_INSUFFICIENT;
                    case ZONE -> OperationAdmissionFailure.Kind.ZONE_UNAVAILABLE;
                    case TARGET -> OperationAdmissionFailure.Kind.TARGET_ILLEGAL;
                    case SPEECH_LIMIT -> OperationAdmissionFailure.Kind.SPEECH_LIMIT_REACHED;
                    case ACTION -> OperationAdmissionFailure.Kind.INTERACTION_UNAVAILABLE;
                    case ATTACK -> OperationAdmissionFailure.Kind.ATTACK_UNAVAILABLE;
                    case GUARD -> OperationAdmissionFailure.Kind.GUARD_UNAVAILABLE;
                    case ABILITY -> OperationAdmissionFailure.Kind.ABILITY_UNAVAILABLE;
                    case RESOURCE -> OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT;
                    case REACTION -> OperationAdmissionFailure.Kind.REACTION_UNAVAILABLE;
                    case PREVENTED -> OperationAdmissionFailure.Kind.ACTION_PREVENTED;
                    case OFFER -> OperationAdmissionFailure.Kind.OFFER_UNAVAILABLE;
                });
            }
            if (tactical instanceof TypedCommand.CombatUseItem use) {
                combatItem(use, state);
            }
            if (tactical instanceof TypedCommand.ReadyItem ready) {
                readyItem(ready, state);
            }
            if (tactical.intent() instanceof TacticalIntent.EndActivation
                    || tactical.intent() instanceof TacticalIntent.RollInitiative) {
                timeFits(state.profile().roundSeconds());
            }
            // Settling a fight that ended inside a round runs that round to its boundary (ADR 0036).
            if (tactical.intent() instanceof TacticalIntent.Settle && state.cursor() != null) {
                timeFits(state.profile().roundSeconds());
            }
        }

        /**
         * Using an item in a fight: a held instance with a runnable use contract, as in exploration, whose target policy
         * matches what the intention names. A self-policy item names nobody; a single-target item names a participant
         * {@link TacticalRules} accepted, and a campaign-less ally can receive healing but not items, so an item that
         * creates units cannot target one. A contract may use at most {@link #MAX_COMBAT_ITEM_DRAWS} dice, well inside
         * the operation's draw budget. Other target
         * policies stay refused: an item runs the exploration effect program, and a multi-target or hostile form belongs to
         * an ability's frozen combat block (P11.4).
         */
        private void combatItem(TypedCommand.CombatUseItem use, org.rpgengine.combat.EncounterState state) {
            Held item = held(use.itemInstanceId(), player);
            var rule = catalog().items().get(item.definition());
            if (rule == null || rule.use() == null || (rule.use().consumes() && item.worn())) {
                throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
            }
            var contract = rule.use().contract();
            boolean targeted = use.targetId() != null;
            if (!(contract.targetPolicy().equals("self") && !targeted)
                    && !(contract.targetPolicy().equals("single") && targeted)) {
                throw fail(OperationAdmissionFailure.Kind.TARGET_ILLEGAL);
            }
            runnable(contract, targeted ? 1 : 0);
            boolean ally = targeted && !use.targetId().equals(state.player().id());
            if (EffectProgram.maxDraws(contract.effects()) > MAX_COMBAT_ITEM_DRAWS
                    || (ally && EffectProgram.maxCreatedUnits(contract.effects()) > 0)) {
                throw fail(OperationAdmissionFailure.Kind.EFFECT_UNSUPPORTED);
            }
        }

        /**
         * Readying an item in a fight (P11.5, ADR 0034): exactly the exploration rules of {@link #equip} and {@link #unequip},
         * so a full slot or too few free hands is refused and never resolved by taking something else off. A weapon whose
         * attack applies an effect this fight did not freeze is refused as unsupported, because the fight could not resolve
         * its hit without reading the pack.
         */
        private void readyItem(TypedCommand.ReadyItem ready, org.rpgengine.combat.EncounterState state) {
            if (!"equip".equals(ready.change())) {
                unequip(ready.itemInstanceId());
                return;
            }
            equip(ready.itemInstanceId());
            var gear = catalog().combat().library().gear().get(held(ready.itemInstanceId(), player).definition());
            if (gear != null && gear.attack() != null && gear.attack().onHit().stream()
                    .anyMatch(effect -> !state.effects().containsKey(effect.effectId()))) {
                throw fail(OperationAdmissionFailure.Kind.EFFECT_UNSUPPORTED);
            }
        }

        /**
         * Learning a draft (P15.4-B): the draft previewed again against the creative profile of the player's vocabulary pack,
         * the pack of every fight the player can enter ({@link LearnedRecipes#learnable}), then room for the version it adds
         * ({@link LearnedRecipes#nextVersion}). The mode gate already limits it to exploration.
         */
        void learnDraft(TypedCommand.LearnDraft learn) {
            String pack = vocabulary();
            LearnedRecipes.learnable(pack == null ? null : catalog().creative().get(pack), learn.draft(),
                    catalog().combat().library().effects(), learned());
            LearnedRecipes.nextVersion(LearnedRecipes.latest(jdbc, campaign, player), learn.recipeId());
        }

        /**
         * One advancement choice (P13.6-D): the pure purchase rules over the player's stored record, with only the skills and
         * abilities the growth profile of the player's vocabulary pack offers. The mode gate already limits it to exploration.
         */
        void advance(TypedCommand.AdvanceCharacter advance) {
            var rules = catalog().progression().rules(vocabulary(), catalog().characters());
            var stored = rules == null ? null : ProgressionStore.read(jdbc, campaign, player).orElse(null);
            if (stored == null) {
                throw fail(OperationAdmissionFailure.Kind.ADVANCEMENT_UNAVAILABLE);
            }
            var refusal = Advancement.purchase(rules, stored.standing(), stored.build(), advance.purchase()).refusal();
            if (refusal != null) {
                throw fail(refusal == Advancement.Refusal.PREREQUISITE_MISSING
                        ? OperationAdmissionFailure.Kind.PREREQUISITE_UNMET
                        : OperationAdmissionFailure.Kind.ADVANCEMENT_UNAVAILABLE);
            }
        }

        /**
         * One lot of a settled fight (P13.6-E): still open at the player's location and of an item the pinned catalog has. The
         * refusal never says which condition failed, so it reveals no fight, lot or holder the player has not met.
         */
        void loot(TypedCommand.ClaimLoot claim) {
            var items = catalog().characters().items();
            if (ProgressionStore.openLots(jdbc, campaign, here(), catalog().progression()).stream()
                    .noneMatch(open -> open.is(claim.encounterId(), claim.lotId())
                            && items.containsKey(open.lot().holding().definitionId()))) {
                throw fail(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE);
            }
        }

        /** @return the canonical abilities the player has learned, read under the caller's lock */
        private Set<String> learned() {
            return Set.copyOf(jdbc.queryForList("select definition_id from learned_ability where campaign_id = ? "
                    + "and actor_id = ?", String.class, campaign, player));
        }

        /**
         * Whether a stored attribute's text is an integer in the supported role range. A fraction is not a role value:
         * the prepare step reads integers only, so it must not pass this gate and fail later.
         */
        private static boolean roleValue(String stored) {
            try {
                return CombatProfile.roleInRange(Long.parseLong(stored));
            } catch (NumberFormatException notAnInteger) {
                return false;
            }
        }

        /** Fail with {@code TIME_ILLEGAL} unless the campaign's committed clock can take the step. */
        private void timeFits(long seconds) {
            if (!WorldClock.fits(now(), seconds)) {
                throw fail(OperationAdmissionFailure.Kind.TIME_ILLEGAL);
            }
        }

        /** The campaign's committed clock. */
        private long now() {
            return jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class, campaign);
        }

        /**
         * A quest request needs a pinned, addressable quest in exactly the status the transition leaves.
         * A quest without a stored row is read at its pack-declared initial status, so an undiscovered
         * quest is indistinguishable from an unknown one.
         */
        void quest(String questId, QuestStatus needed) {
            if (questStatus(questId) != needed) {
                throw fail(OperationAdmissionFailure.Kind.QUEST_UNAVAILABLE);
            }
        }

        /** Current status of a pinned, addressable quest; an unknown and a secret one are the same refusal. */
        private QuestStatus questStatus(String questId) {
            var quest = catalog().quests().quests().get(questId);
            if (quest == null || quest.secret()) {
                throw fail(OperationAdmissionFailure.Kind.QUEST_UNAVAILABLE);
            }
            var stored = QuestStore.read(jdbc, campaign, player).states().get(questId);
            return stored == null ? quest.initial() : stored.status();
        }

        /**
         * A promise to somebody already perceived (P22.5-C). A quest must be one the player knows and has not ended, so a refusal
         * says no more than an {@code ACCEPT_QUEST} refusal does. A companion travels along, so coming back to them means nothing.
         */
        void promise(UUID person, TypedCommand.Promise promise) {
            if (promise.dueInSeconds() != null && promise.dueInSeconds() > Promises.longestTime(now())) {
                throw fail(OperationAdmissionFailure.Kind.TIME_ILLEGAL);
            }
            if (promise.kept() == Kept.QUEST) {
                QuestStatus status = questStatus(promise.questId());
                if (status == QuestStatus.UNDISCOVERED || status.terminal()) {
                    throw fail(OperationAdmissionFailure.Kind.QUEST_UNAVAILABLE);
                }
            }
            if (!Promises.room(Promises.open(jdbc, campaign, player), player, person, Promises.subject(promise, person))
                    || promise.kept() == Kept.RETURN && travelsAlong(person)) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
        }

        /** Whether that person is a companion of the player now. */
        private boolean travelsAlong(UUID person) {
            String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class,
                    campaign, person);
            return origin != null && Relationships.accompanies(jdbc, campaign, catalog().relationships().get(origin), person, player);
        }

        /** Who the player would owe something if the fight that is settled now is lost; empty when nobody. */
        Set<UUID> creditor() {
            var fight = EncounterWriter.active(jdbc, campaign).orElse(null);
            var counted = fight == null ? null : Defeats.begun(jdbc, campaign, player, fight.id(), fight.templateId(), content.catalog());
            return counted == null || counted.creditor() == null ? Set.of() : Set.of(counted.creditor());
        }

        /**
         * Only what the player owes on their word can be said to be kept, to the person it was promised to, before its time is over. A
         * debt is paid the same way (P22.12-D2), with all its units at once, of which none is worn.
         *
         * @return the person
         */
        UUID keepPromise(UUID commitment) {
            var promise = openPromise(commitment);
            if (!promise.debtor().equals(player) || promise.debt() == null
                    && promise.kept(catalog().quests().quests()) != Kept.WORD) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
            perceivable(promise.creditor());
            if (promise.debt() != null) {
                carries(promise.debt().item(), promise.debt().quantity());
            }
            return promise.creditor();
        }

        /**
         * A promise ends by agreement between the two people, face to face. Nobody lets the player off a debt (P22.12-D2): what a lost
         * fight costs would be nothing if asking were enough.
         *
         * @return the other person
         */
        UUID releasePromise(UUID commitment) {
            var promise = openPromise(commitment);
            if (promise.debt() != null) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
            UUID other = promise.other(player);
            perceivable(other);
            return other;
        }

        /** An open promise of the player, whose time is not over when the player owes it; an unknown one is the same refusal. */
        private Promises.Open openPromise(UUID commitment) {
            long now = now();
            return Promises.open(jdbc, campaign, player).stream()
                    .filter(open -> open.id().equals(commitment) && !(open.debtor().equals(player) && open.late(now))).findFirst()
                    .orElseThrow(() -> fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET));
        }

        /**
         * A topic must be one the pack gives that person, on a condition the player meets now (P22.5-A). An unknown topic and one
         * whose condition is not met are the same refusal, so a refusal tells nothing about what the person knows. The scene that
         * begins a stage also needs the bond to be ready for it (P22.7-B), with the same refusal.
         */
        void topic(UUID person, String topicId) {
            // Read only after the person was perceived, so the row exists.
            String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class,
                    campaign, person);
            var rules = origin == null ? null : catalog().topics().get(origin);
            var topic = rules == null ? null : rules.topic(topicId).orElse(null);
            if (topic == null || !topic.available(QuestFacts.read(jdbc, campaign, player, catalog().quests(),
                    catalog().conditions(), catalog().relationships()),
                    Lives.pending(jdbc, campaign, catalog())) || topic.deepens() != null && !Relationships.ready(jdbc, campaign,
                            catalog().relationships().get(origin), person, player, topic.deepens().id(), now())) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
        }

        /**
         * The player may ask this person for this step now (P22.7-D, ADR 0091). Whoever is held captive is not asked, because nobody
         * can answer freely there. What the person answers is not decided here: a no is an answer, not a refusal of the command.
         */
        void askRomance(UUID person, RomanceRules.Step step) {
            if (person.equals(player)) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
            perceivable(person);
            var rules = romantic(person);
            var settings = Romances.settings(jdbc, campaign);
            if (rules == null || !Boolean.TRUE.equals(jdbc.queryForObject("select life_status = 'ACTIVE' from actor where campaign_id = ? "
                    + "and id = ?", Boolean.class, campaign, person))
                    || Romances.standing(jdbc, campaign, rules, person, player, null).open(settings, now()) != step) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
        }

        /** The player may end what they know to be going on, also with somebody who has turned away elsewhere without their knowledge. */
        void endRomance(UUID person) {
            var rules = romantic(person);
            if (rules == null || !Romances.settings(jdbc, campaign).on()
                    || Bonds.seen(jdbc, campaign, player, person, rules).step() == null) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
        }

        /** The person meets the player at this place in this part of that day, if they agree; what they answer is not decided here. */
        void arrange(TypedCommand.ArrangeMeeting ask) {
            UUID person = ask.personActorId();
            if (person.equals(player)) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
            perceivable(person);
            // Read only after the person was perceived, so the row exists.
            String origin = jdbc.queryForObject("select case when life_status = 'ACTIVE' then definition_id end from actor where "
                    + "campaign_id = ? and id = ?", String.class, campaign, person);
            var place = origin == null ? null : Meetings.place(catalog().meetings().get(origin), ask);
            if (place == null || Meetings.slot(place, ask, now()) == null || travelsAlong(person)
                    || !Meetings.room(Promises.open(jdbc, campaign, player), player, person)) {
                throw fail(OperationAdmissionFailure.Kind.MEETING_UNAVAILABLE);
            }
        }

        /** The person is here and free, and {@link Contests#open} offers this step. How it goes is not decided here. */
        void contest(TypedCommand.ContestStep step) {
            UUID person = step.personActorId();
            if (person.equals(player)) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
            perceivable(person);
            // Read only after the person was perceived, so the row exists.
            String origin = jdbc.queryForObject("select case when life_status = 'ACTIVE' then definition_id end from actor where "
                    + "campaign_id = ? and id = ?", String.class, campaign, person);
            var contest = origin == null ? null : Contests.named(catalog().contests().get(origin), step.contestId());
            // An attribute key belongs to a pack, like the resource of a cost: another pack's means something else.
            var open = contest == null || !contest.prize().pack().equals(vocabulary()) ? null
                    : Contests.open(jdbc, campaign, player, contest, catalog(), now());
            var option = open == null ? null : open.option(step.stepId());
            if (option == null) {
                throw fail(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE);
            }
            // Both ends have to be possible from the first step on, because dice decide which one comes.
            runnable(contest.prize(), 0, CheckRules.DICE);
            runnable(contest.setback(), 0, CheckRules.DICE);
            if (option.hopeless()) {
                throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
            }
        }

        /** The rules of somebody who can be asked for a romance, or null; an unknown identity has none either. */
        private RelationshipRules romantic(UUID person) {
            var origins = jdbc.queryForList("select definition_id from actor where campaign_id = ? and id = ? and kind = 'NPC'",
                    String.class, campaign, person);
            var rules = origins.isEmpty() || origins.getFirst() == null ? null : catalog().relationships().get(origins.getFirst());
            return rules == null || rules.romance() == null ? null : rules;
        }

        /**
         * Perception basis for addressing an actor: same campaign, a shared non-null current
         * location and an authored origin that is disclosed, or concealed but revealed to the player
         * as this actor. An origin that does not resolve in the pinned content is treated as
         * concealed and cannot be revealed, because disclosure cannot be established. Actors without
         * an authored origin are perceived through co-presence alone.
         */
        void perceivable(UUID actor) {
            String current = here();
            var rows = jdbc.query("select location_id, definition_id from actor where campaign_id = ? and id = ?",
                    (row, index) -> new String[] {row.getString(1), row.getString(2)}, campaign, actor);
            if (rows.isEmpty() || current == null || !current.equals(rows.getFirst()[0])) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
            String origin = rows.getFirst()[1];
            if (origin == null) {
                return;
            }
            Boolean disclosed = catalog().actorDefinitions().get(origin);
            if (disclosed == null || (!disclosed && !KnowledgeLedger.revealedTo(jdbc, campaign, player,
                    KnowledgeRefs.actor(actor)))) {
                throw fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
            }
        }

        /**
         * Ability rules in a fixed order: ownership, prerequisites, target policy, perceived
         * targets, affordable costs and finally an executable effect program. The first failure
         * wins deterministically.
         *
         * @return explicit targets that become commit participants
         */
        List<UUID> ability(TypedCommand.UseAbility use) {
            var ability = catalog().abilities().get(use.abilityId());
            if (ability == null || !learned(use.abilityId())) {
                throw fail(OperationAdmissionFailure.Kind.ABILITY_UNAVAILABLE);
            }
            for (String required : ability.abilities()) {
                if (!learned(required)) {
                    throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
                }
            }
            for (var need : ability.skills()) {
                // CASE keeps the cast behind the type test; a missing row or skill is rank zero.
                if (!Boolean.TRUE.equals(jdbc.query("select case when jsonb_typeof(skills -> ?) = 'number' "
                                + "then (skills ->> ?)::numeric >= ? else false end from character_state "
                                + "where campaign_id = ? and actor_id = ?", (row, index) -> row.getBoolean(1),
                        need.skill(), need.skill(), need.rank(), campaign, player).stream().findFirst().orElse(false))) {
                    throw fail(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET);
                }
            }
            targets(ability.targetPolicy(), ability.maxTargets(), use.targetActorIds());
            payable(ability);
            runnable(ability, use.targetActorIds().size());
            return use.targetActorIds();
        }

        /** The player can pay every cost of a contract, an ability's or an activity's, from what lies above each minimum. */
        private void payable(CommandRuleCatalog.Ability contract) {
            // Sorted keys give a deterministic first failure when several costs are unaffordable.
            for (var cost : new TreeMap<>(contract.costs()).entrySet()) {
                if (cost.getValue() == 0) {
                    continue;
                }
                // Resource keys are unqualified: a cost declared by another pack's vocabulary may
                // share a key with the player's resource while meaning something else, so the
                // player cannot pay it. Cost-free dependency abilities remain usable. A player
                // without a resolvable creation origin has no provable vocabulary and cannot pay.
                if (!contract.pack().equals(vocabulary())) {
                    throw fail(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT);
                }
                List<Long> headroom = jdbc.query("select current_value - minimum_value from actor_resource "
                                + "where campaign_id = ? and actor_id = ? and resource_key = ?",
                        (row, index) -> row.getLong(1), campaign, player, cost.getKey());
                if (headroom.isEmpty() || headroom.getFirst() < cost.getValue()) {
                    throw fail(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT);
                }
            }
        }

        /**
         * Target count must fit the policy, and every explicit target must be perceivable. Shared by
         * abilities and item uses so both follow one targeting rule.
         */
        private void targets(String policy, int maxTargets, List<UUID> targets) {
            int count = targets.size();
            boolean legal = switch (policy) {
                case "self" -> count == 0;
                case "single" -> count == 1;
                case "multiple" -> count >= 1 && count <= maxTargets;
                // Area targeting needs encounter zones (P11); unknown future policies fail closed.
                default -> false;
            };
            if (!legal) {
                throw fail(OperationAdmissionFailure.Kind.TARGET_ILLEGAL);
            }
            for (UUID target : targets) {
                perceivable(target);
            }
        }

        /** {@link #runnable(CommandRuleCatalog.Ability, int, int)} for a command that draws nothing itself. */
        private void runnable(CommandRuleCatalog.Ability contract, int targetCount) {
            runnable(contract, targetCount, 0);
        }

        /**
         * Effects the resolver cannot execute are refused now, before a journal row, permit or draw
         * exists. Attribute/resource atoms and resource changes use unqualified keys, so reading them
         * is meaningful only in the player's own vocabulary. Writing a foreign vocabulary key is
         * allowed: the resolver records that actor as explicitly unaffected. The units an action can
         * create are bounded so a single operation writes a bounded number of rows and ledger entries.
         *
         * @param rolled dice the command itself draws before its effects
         */
        private void runnable(CommandRuleCatalog.Ability contract, int targetCount, int rolled) {
            var effects = contract.effects();
            if (!EffectProgram.supported(effects)
                    || EffectProgram.maxDraws(effects) + rolled > org.rpgengine.rules.DeterministicDraw.MAX_DRAWS
                    || (EffectProgram.readsActorValues(effects) && !contract.pack().equals(vocabulary()))
                    // Healing restores the Health the pack's combat rule names, so it needs that rule and vocabulary.
                    || (EffectProgram.heals(effects) && (!contract.pack().equals(vocabulary())
                            || !catalog().combat().profiles().containsKey(contract.pack())))
                    || (long) EffectProgram.maxCreatedUnits(effects) * Math.max(1, targetCount) > MAX_CREATED_UNITS) {
                throw fail(OperationAdmissionFailure.Kind.EFFECT_UNSUPPORTED);
            }
        }

        /**
         * Item use: a held instance whose pinned definition declares a use contract. A contract that
         * consumes a unit needs the instance unworn, because a worn instance is bound to its slot.
         *
         * @return explicit targets that become commit participants
         */
        List<UUID> itemUse(TypedCommand.UseItem use) {
            Held item = held(use.itemInstanceId(), player);
            var rule = catalog().items().get(item.definition());
            if (rule == null || rule.use() == null || (rule.use().consumes() && item.worn())) {
                throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
            }
            var contract = rule.use().contract();
            targets(contract.targetPolicy(), contract.maxTargets(), use.targetActorIds());
            runnable(contract, use.targetActorIds().size());
            return use.targetActorIds();
        }

        /**
         * Wearing an instance: it must be held and unworn, and the P10.1 equipment constraints (slot,
         * tags, capacity, hands) must all hold. Facts the character rules do not know reject the action.
         */
        void equip(UUID instance) {
            held(instance, player);
            try {
                if (!new CharacterService(jdbc).equipViolations(campaign, player, instance, catalog().characters()).isEmpty()) {
                    throw fail(OperationAdmissionFailure.Kind.EQUIPMENT_ILLEGAL);
                }
            } catch (CharacterRuleViolation violation) {
                throw fail(violation.reason() == CharacterRuleViolation.Reason.UNKNOWN_ITEM
                        ? OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE : OperationAdmissionFailure.Kind.EQUIPMENT_ILLEGAL);
            }
        }

        /** Taking off requires an instance the player actually wears. */
        void unequip(UUID instance) {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from equipment_assignment "
                    + "where campaign_id = ? and actor_id = ? and item_instance_id = ?)", Boolean.class, campaign,
                    player, instance))) {
                throw fail(OperationAdmissionFailure.Kind.EQUIPMENT_ILLEGAL);
            }
        }

        /** A gift moves units of an unworn instance of the player; the player cannot give more than held. */
        void give(UUID instance, int quantity) {
            Held item = held(instance, player);
            if (item.worn()) {
                throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
            }
            if (quantity > item.quantity()) {
                throw fail(OperationAdmissionFailure.Kind.QUANTITY_ILLEGAL);
            }
        }

        /** Somebody held captive has nothing to trade with, although the player can talk to them and give them things (P22.6-A). */
        void trades(UUID counterparty) {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("select life_status = 'ACTIVE' from actor where campaign_id = ? and id = ?",
                    Boolean.class, campaign, counterparty))) {
                throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
        }

        /**
         * Trade lines must be unworn instances held by the right side in the stated quantities, every
         * item must carry a declared value, and the counterparty must receive at least the value it
         * gives. Sums use exact long arithmetic (value &le; 10^6, quantity &le; 9999, at most 16 lines). A merchant accepts
         * its own prices only, or an exchange at declared values would go around them.
         */
        void trade(TypedCommand.TradeItems trade) {
            if (prices(trade.counterpartyActorId()) != null) {
                throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
            long given = value(trade.offered(), player);
            long received = value(trade.requested(), trade.counterpartyActorId());
            if (given < received) {
                throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
        }

        /** The pinned prices of an actor that trades, or null for everybody else (P17.1-D.3). */
        private MerchantRules prices(UUID actor) {
            String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class,
                    campaign, actor);
            return origin == null ? null : catalog().merchants().get(origin);
        }

        /**
         * A purchase or a sale at the merchant's prices: the seller holds what is sold, every line has a price, and the payer
         * can cover the total from its {@link MerchantRules#MAX_PAYMENT_STACKS} largest stacks of money, which are the ones
         * {@link org.rpgengine.inventory.InventoryModel#pay} takes. A refusal says nothing about the money the merchant holds
         * beyond that it is not enough.
         */
        void shop(TypedCommand.Shopping deal) {
            MerchantRules rules = prices(deal.merchantActorId());
            if (rules == null) {
                throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
            boolean buys = deal instanceof TypedCommand.BuyItems;
            UUID seller = buys ? deal.merchantActorId() : player;
            long price = 0;
            for (var line : deal.lines()) {
                Held item = held(line.itemInstanceId(), seller);
                if (item.worn() || item.definition().equals(rules.currency())) {
                    throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
                }
                if (line.quantity() > item.quantity()) {
                    throw fail(OperationAdmissionFailure.Kind.QUANTITY_ILLEGAL);
                }
                var rule = catalog().items().get(item.definition());
                long unit = rule == null || rule.value() == null ? 0
                        : buys ? rules.asks(rule.value()) : rules.pays(rule.value());
                if (unit < 1) {
                    throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
                }
                price = Math.addExact(price, Math.multiplyExact(unit, line.quantity()));
            }
            var money = jdbc.queryForList("select quantity from item_instance where campaign_id = ? and actor_id = ? "
                    + "and definition_id = ? order by quantity desc", Long.class, campaign,
                    buys ? player : deal.merchantActorId(), rules.currency());
            if (money.stream().mapToLong(Long::longValue).sum() < price) {
                throw fail(buys ? OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT
                        : OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
            if (money.stream().limit(MerchantRules.MAX_PAYMENT_STACKS).mapToLong(Long::longValue).sum() < price) {
                throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
            }
        }

        /** Total declared value of lines that {@code holder} must hold; unpriced items refuse the trade. */
        private long value(List<TypedCommand.TradeItems.Line> lines, UUID holder) {
            long total = 0;
            for (var line : lines) {
                Held item = held(line.itemInstanceId(), holder);
                if (item.worn()) {
                    throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
                }
                if (line.quantity() > item.quantity()) {
                    throw fail(OperationAdmissionFailure.Kind.QUANTITY_ILLEGAL);
                }
                var rule = catalog().items().get(item.definition());
                if (rule == null || rule.value() == null) {
                    throw fail(OperationAdmissionFailure.Kind.TRADE_REFUSED);
                }
                total = Math.addExact(total, Math.multiplyExact((long) rule.value(), line.quantity()));
            }
            return total;
        }

        /**
         * Read one instance that {@code owner} must hold. A missing instance and an instance of
         * another actor share one category, so probing identities reveals nothing.
         */
        private Held held(UUID instance, UUID owner) {
            var rows = jdbc.query("select i.definition_id, i.quantity, exists(select 1 from equipment_assignment e "
                    + "where e.campaign_id = i.campaign_id and e.item_instance_id = i.id) from item_instance i "
                    + "where i.campaign_id = ? and i.id = ? and i.actor_id = ?",
                    (row, index) -> new Held(row.getString(1), row.getInt(2), row.getBoolean(3)), campaign, instance,
                    owner);
            if (rows.isEmpty()) {
                throw fail(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE);
            }
            return rows.getFirst();
        }

        /**
         * Declaring pack of the player's creation profile, which supplied its resource and
         * attribute keys; null for a player without a resolvable creation origin.
         */
        private String vocabulary() {
            String origin = origin();
            return origin == null ? null : catalog().resourceVocabularies().get(origin);
        }

        /** Whether the acting player currently holds a learned row for the canonical ability ID. */
        private boolean learned(String ability) {
            return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from learned_ability "
                    + "where campaign_id = ? and actor_id = ? and definition_id = ?)", Boolean.class,
                    campaign, player, ability));
        }
    }
}
