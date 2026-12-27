# Gameplay Modules

## 1. Shared rule model

Every module uses typed intentions, deterministic prerequisites, effects, domain events, and knowledge-aware projections. An action in exploration and the same ability in combat share mechanical definitions; only scheduling, targeting, and timing differ. Descriptions never replace executable rule data.

The engine distinguishes **attributes** (broad capacities), **skills** (trained competencies), **derived statistics** (calculated values), **resources** (spendable pools), **abilities** (performable actions), **traits** (passive rules), and **conditions** (temporary effects). Pack terminology can differ without collapsing these concepts into an unvalidated generic number map.

P04.5's [neutral genre fixtures](../backend/src/test/resources/packs/README.md)
compile Trailcraft/Vigor and Systems/Charge, distinct creation budgets, recovery
abilities and exploration objectives through the same engine. This is content
import evidence only. Both fixtures leave guide, creative abilities and romance
disabled, without claiming gameplay checks. Since P15.1-B the engine supports the
optional module `relationships` (section 6), and since P15.4-B also
`creativeAbilities` (section 9). Since P22.7-D it supports `romance` (section 6). Every other
module ID is still refused.

Since P10.1 the character part of this model is executable: attributes with ranges, skills with a
maximum rank, derived statistics, learned abilities with prerequisites, conditions with stacking,
explicit item rarity tiers and equipment slots with hand limits are pack rules the backend
validates and applies ([ADR 0023](adr/0023-character-rules-and-equipment-constraints.md),
[domain model](05-domain-model.md#character-rules-and-state-p101)). Using them during play
is P10.2 (atomic use, transfer, equip and trade commands and source-linked item creation, done), P10.3 (quest transitions and one-time rewards, done below), P10.4 (movement duration, rest and the bounded world clock, done) and P10.5 (panels and journal, done, [ADR 0027](adr/0027-player-panels-and-journal-projection.md)). Since P11.1 the same actor enters an authored encounter with its current Health, worn items and conditions; tactical mode, per-adventure combat profiles and encounter templates are described in [combat](11-combat-system.md#2-combat-state-machine) and [ADR 0028](adr/0028-encounter-lifecycle-frozen-profiles-and-zone-graph.md); since P11.2 initiative, rounds, activations with action points, zone movement, bounded combat speech and declared social and scene actions run inside it ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)); since P11.3 worn items add Guard, armor and attacks to that actor's frozen profile, and strikes, the Guard action and healing items resolve with recorded draws ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)). Mechanics are
never derived from artwork or prose: an item's tier, slot, hands, tags and any bonus come from its
definition.

## 2. Exploration and action resolution

Locations form a directed graph with traversal requirements and durations (since P10.4 a link's `minutes` is the time a move along it adds to the world clock, see [ADR 0026](adr/0026-bounded-world-clock-travel-duration-and-rest.md)). A character's actual position is separate from map discovery. Moving checks accessibility, presence, hazards, and equipment. Travel can produce a proposed encounter, but the engine must admit that encounter before reporting an attack.

Use a deterministic result for an obviously possible or impossible action. An uncertain action uses the configured check formula and difficulty. The default AI RPG Skirmish noncombat check is `2d10 + relevant attribute + trained skill + bounded situational modifier` against 8 routine, 12 demanding, 16 difficult, 20 severe, or 24 exceptional. Do not roll a routine action solely to manufacture failure. Skill/attribute selection and difficulty are disclosed before a player commits a consequential attempt when the character can reasonably judge them.

The default situational modifier range is -3 to +3 after combining supported sources. Success meets or exceeds difficulty. A margin of six or more may activate a rule-defined additional benefit; failure can advance a complication clock or consume the attempted action's time/resources according to its definition. The narrator cannot invent permanent injury from an unrelated minor failure.

**Attempts (P22.12-A; written, not built, not run).** The check above works for activities
([ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md)): an author gives one an attribute, a skill, a difficulty, circumstances and
both outcomes. The player sees the difficulty, the bonus with its reasons and the exact chance before confirming; at bonus 0, 2 and 4 a
demanding attempt succeeds 45, 64 and 79 times out of 100. A certain one is not rolled and a hopeless one is refused. Activities have no benefit
for a margin of six or more, and there are no checks for anything the author did not list.

**Contests (P22.12-B; written, not built, not run).** Winning a person over is a race of several checks: four steps of progress win, three of strain
lose ([ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)). A margin of six or more counts as two steps. A way that offends strains
the person even when it helps, and something the player knows they want is one step without a roll. The chance to win from here is shown, and a
contest stays where it is until somebody comes back to it.

**Investigations (P22.12-C; written, not built, not run).** An activity can find out facts of the story, with a check only when it succeeds, and a
quest can ask a question that such a fact answers ([ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)). The player reads
that there is something to find, not what. A question the quest needs has at least three ways to its answer, different people or activities, and
the dice cannot close the last one; the compiler refuses a pack without them.

## 3. Inventory and economy

Support stackable consumables, unique equipment, containers, quest objects, materials, and currency. Pack-defined equipment slots include capacity and compatibility tags. Inspecting an item is a query; drawing, equipping, trading, consuming, or discarding is an action when the rules assign time/cost.

Trades commit the offered items, prices, currency, ownership, and event together. A price rumor is not an accepted offer. Currency cannot become negative unless an explicit debt system is enabled. Unique objects cannot be held by two actors. A generated reward must be admitted as a valid definition/instance with a recorded source.

Since P10.2 these rules are executable. The player can use an item, wear and take off equipment, give units to a co-present actor and trade; each is one atomic commit of the rows, resources, events and receipt ([ADR 0024](adr/0024-atomic-item-commands-and-source-linked-creation.md)). An item's pack data declares whether it can be used (`use`), what it does (the ability effect grammar, with `consumes` deciding whether a unit is used up) and what it is worth (`value`). A trade is accepted by rule, not by wording: every item must have a declared value and the counterparty must receive at least the value it gives. Currency is an item with a value, so it cannot go negative, and the player's whole stack of a unique item keeps its identity and artwork when it changes hands. Units that enter the campaign through an effect are written to an append-only creation ledger with the operation, the announcing event and the source, so a replayed source cannot create them twice. Since P10.5 the inventory panel shows each stack's quantity, public name, rarity tier and the slot of a worn instance, and the equipment list shows what is worn and the hands it occupies, all read from committed rows. Weight, capacity and durability, NPC stock and shop screens remain later work (P13.4).

Weight/capacity and durability are supported configurable policies in v1, with clear disabled behavior. Inventory displays quantities and current equipment from the backend. The UI must not infer magical bonuses or resource restoration from text.

## 4. Character creation

A creation profile specifies an attribute budget, skill choices, optional archetypes, trait exclusions, initial resources, known abilities, and starting loadout. The backend validates the total rather than trusting UI restrictions. Archetypes are data presets, not mandatory classes.

The default proposal uses four attributes, Force, Finesse, Insight, and Resolve; each begins in the range 0–4 with a creation budget of eight points. Skills begin 0–2 with six total skill points across the pack's allowed skill list. These numbers belong to the default ruleset, not the engine kernel, and are provisional ([combat register](11-combat-system.md#17-provisional-numerical-defaults)). A pack may supply a compatible profile within validated limits.

Creation previews are read-only. Campaign creation commits actor, loadout, initial world state, content hashes, initial event, and pending decision together. Reopening a campaign never recreates its starting inventory.

## 5. Quests and objectives

Supported lifecycle: undiscovered → available → active → completed or failed; active may become suspended and return to active. Availability and discovery are distinct. A journal shows only discovered information. Quest objective predicates include acquired fact, visited location, possession/transfer, defeated encounter, completed interaction, and a bounded clock threshold.

Progress is derived from committed events and checked state. Avoid natural-language completion tests as the sole authority. A model can propose that an objective appears satisfied, but the engine evaluates its predicate. Completed quests cannot be re-awarded under a new paraphrase of the same source. Alternative outcomes have explicit settlement policies and consequences.

Since P10.3 this lifecycle is executable ([ADR 0025](adr/0025-quest-lifecycle-objective-predicates-and-one-time-rewards.md)). After every command that can change a fact a predicate reads (movement, waiting, item commands, ability use, the quest commands and, since P22.8, words and the settlement of a fight), a deterministic engine re-evaluates the pinned quests over committed state and the commit writes the result with the command's own effects:

- an `undiscovered` quest becomes `available` once its `availableWhen` holds (always, when it has none); becoming available is the discovery event, so eligibility and knowledge are not yet separate (rumors and issuers arrive with P10.5 and P15);
- the player accepts an `available` quest, may suspend an `active` one and resume it; nothing else is a player request, and accepting does not need the issuer nearby yet;
- an `active` quest marks each objective satisfied when its predicate holds (`visited` a location, `possesses` units of an item, another quest's status or objective); a satisfied objective stays satisfied even if the proof is given away;
- the first outcome, in authored order, whose predicate holds ends the quest: `success` and `alternative` complete it, `failure` fails it. Its item rewards are granted to the protagonist at that moment, once, and later predicates in the same commit already count them, so one command can finish a chain of quests;
- suspended quests track nothing, ended quests never change again, and a returning player is never paid twice;
- a quest declared `secret` is hidden background content: it starts by itself, no command addresses it, its progress stays internal and only its ending is public.

- since P15.2-A an outcome may also change the player's standing with up to 8 factions (section 7), and later predicates in the same commit already read the new standing.

The compiled grammar also offers the bounded clock (P10.4), faction standing (P15.2-A) and, since P22.8 (written, not built, not run; [ADR 0086](adr/0086-conditions-read-the-social-world.md)), whom the player met and spoke with, bonds and their stages, companions, promises, facts heard or known, and how fights ended. Since P22.10 (written, not built, not run) it also offers the part of the day, the weekday, whether a dated event has happened and how often the player did an activity. Moments and choices come with P22.11. The engine evaluates what the grammar offers and does not read prose. Since P10.5 the playthrough view shows the result: the quest panel lists every discovered quest from the engine's state with its objectives (done, open or optional) and, once ended, its outcome and the units it paid, while a hidden background quest stays out until its ending is committed. The journal beside it is the public event history, worded in the campaign's language and paged by a stable cursor. Neither panel computes anything; both display what the last commit stored.

An emergent quest is validated content: it needs an identity, achievable conditions, issuer/source, known or hidden scope, reward budget, and failure/expiry behavior. It is not simply an AI sentence ending in “quest completed.”

## 6. NPCs, companions, and relationships

NPCs have stable identity, goals, personality constraints, current or last known position, beliefs, possessions, and remembered interactions. Background schedules advance only through world-time rules. The engine need not simulate every NPC each minute; evaluate relevant scheduled boundaries lazily and preserve event order.

**The cast of a new campaign (P15.7-A; [ADR 0070](adr/0070-a-campaign-starts-with-the-npcs-of-its-packs.md); written, not compiled, not run).** A campaign starts with one actor for every NPC that its packs declare, dependencies included. Each stands at its authored `location`, or where its schedule puts it at the hour the campaign begins (P22.10), and has its name in the campaign's language. A secret NPC is there too, and the player does not perceive it until something reveals it. Limits:

- An NPC has no attributes, skills or resources yet. Its `profile` is read by encounters only. Only a merchant has belongings: its goods and
  its money ([docs/09](09-adventure-packs.md#4-definition-model), P17.1-D.2; written, not built, not run).
- An encounter participant that portrays an NPC is separate from that NPC's actor, so defeating it changes nothing about the actor.
- Nobody is added to a campaign after its creation, so a campaign made before this change has no NPCs.
- The stored name does not follow a later change of the campaign's language.

**Schedules, witnesses and reports (P15.1-A, implemented; [ADR 0049](adr/0049-npc-schedules-witnesses-and-first-hand-reports.md)).** An NPC definition may declare three optional world rules:

- `schedule`: 1..24 entries `{from: "HH:MM", location}` in increasing order. Each entry holds until the next one starts, and the last one wraps past midnight. The entry in force at 00:00 must be the NPC's `location`.
- `witness: true`: the NPC remembers where it saw the player.
- `reports`: up to 8 routes `{to: <npc>, minutes}`, allowed only on a witness.

Since P22.10-D such an NPC may also list `meetings`, places where it agrees to meet the player at a chosen time (written, not built, not run;
[ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md)). While an arranged meeting lasts, it takes the place of the
schedule.

Every committed command first places each scheduled NPC actor where its routine puts it at the committed world time. Then every witness beside the acting player records an OBSERVED sighting of the player. Then each report whose arrival (the witness's sighting time plus the route's minutes) has been reached is delivered to the recipient as a TOLD sighting, unless the recipient already learned something about the player at or after that sighting. A report is relayed only first-hand, and at most 64 arrive per commit. Reads never run any of this, so looking at the game moves no NPC and spreads no news. A schedule move bumps the NPC's row version and `actor:` scope, but no event announces it.

Limits:

- These rules act on the NPCs a campaign started with (P15.7-A, above). A campaign made before that has none.
- `goals` remain authored text that no rule reads.
- Witnesses record the player's location, not the events they watched.

Companions additionally have party membership, control policy, formation/zone, resource state, and their own knowledge. Control options are player-directed or AI-assisted within legal actions. The owner selects a policy; Codex cannot silently control the protagonist. A guide persona does not become a party combatant without an explicit actor profile and membership event.

Relationship dimensions are pack-defined bounded values, such as trust or respect. Significant changes need an event and cause. Hidden values stay hidden. Commitments and expressed boundaries are independent facts, not automatic consequences of crossing a numeric threshold. Optional romance is a content module and is disabled by default in neutral samples; it is not a condition for engine functionality.

**Relationship causes and companions (P15.1-B, implemented; [ADR 0050](adr/0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md)).** This is the engine's first optional module. A pack enables it with `"modules": [{"id": "relationships"}]`. An NPC definition of that pack may then declare `relationship`:

- `dimensions`: 1..4 entries `{id, min, max, initial}`. The bounds lie within -100..100 with min below max, and `initial` defaults to 0.
- `causes`: 1..16 entries `{on, dimension, delta, limit}`, one per trigger, target and dimension. `delta` is 1..10 in either direction.
  `limit` (optional) is the most the cause moves its dimension in all. `on` is one of:
  - `spoken-to`: the player addressed the NPC;
  - `gift`: the player gave it units of an item;
  - `trade`: the player traded with it;
  - `promise-kept` or `promise-broken`: a commitment owed to the NPC was resolved FULFILLED or BROKEN. A promise kept only on the
    character's word is not such a cause (P22.5-C, [ADR 0079](adr/0079-a-promise-ends-by-what-the-engine-sees.md));
  - `quest-ended`: a quest the rules name ended, with the named outcome or any, wherever the NPC is (P22.7-A);
  - `encounter-ended`: a fight the rules name ended, with the named verdict or any, wherever the NPC is (P22.7-A);
  - `deed`: a quest or a fight ended in a way its author marked with this word, for example `mercy`, where the NPC stands (P22.7-A);
  - `moment-chosen`: a moment the rules name ended for good, with the named choice, its default way out or any end, wherever the NPC is
    (P22.11-A, [ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md));
  - `contest-ended`: the player won or lost a contest with the NPC (P22.12-B, section 2).
- `companion` (optional): `{dimension, atLeast}`. The threshold must lie above the initial value.

In every committed command, each declared cause found among that revision's typed events or resolved commitments moves the value of that NPC toward the player (or toward the debtor, for a promise), clamped to its bounds. A change that moves the value is stored as one immutable row that cites the causing event of the same revision, with the values before and after. A clamped no-op stores nothing. At most 256 changes are recorded per commit. An NPC is a companion exactly while its companion value toward the player is at least the threshold; the rows that cross it are marked JOINED or LEFT. A companion that stands where the player's move starts arrives with the player in the same commit, and its schedule does not apply while it is a companion. Since P22.6-A somebody away, held captive or dead does not travel along; the bond stays, and a companion who is free again goes along again ([ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)).

**Pacing (P22.7-A; written, not built, not run; [ADR 0083](adr/0083-bonds-follow-what-the-player-does-not-how-often.md)).** For the same NPC and cause, the first change in a world day counts in full, the second for 60 percent, the third for 30 percent, and later ones for nothing. A broken promise always counts in full. Each quest, fight and deed is a cause of its own. Companions follow the player's move before the causes are judged, so they see what happens on arrival, and whoever joins there stays where they are.

**Stages and tastes (P22.7-B; written, not built, not run; [ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)).** A bond may have up to ten
stages, each with a name the author gives it. When the value is there and enough days have passed, the player is offered a scene with that
person; choosing it begins the stage. A stage is never taken back. While the value is below what the latest stage asked for, the bond is
strained, and the person meets the player as somebody who thinks worse of them until amends raise it again.

A person may love, like, dislike or refuse items, or everything with a tag. The player sees at once how a gift is taken, and a cause `gift`
can count for one of these only. A gift that is refused stays with the player. All gifts of a day share one pace. A `limit` counts what moved the value the
same way.

**What the player sees (P22.7-C; written, not built, not run; [ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md)).** The page lists the
people the character has dealt with: what the bond has become, whether something stands between the two, whether the person travels along, up to
three latest reasons in words, and the tastes discovered. Everything is as it was at the last meeting, so what somebody far away thinks by now is not
shown. The narrator is told the same about the people present. A scene that begins a stage is set apart from ordinary questions.

**Romance (P22.7-D; written, not built, not run; [ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)).** This is
the optional module `romance`. It is off until both the pack and the player turn it on, and the player confirms that the protagonist is an
adult. Only an NPC with `adult: true` can have rules for it.

- A romance has four steps: interested, courting, together, committed. The player asks for the next one, and the person answers from the
  author's rules: yes, not yet, or no. "Not yet" says why: there is somebody else, something stands between the two, a scene is missing, they do
  not know each other well enough, or it is too soon. It can be asked again on the next world day.
- A no is final. The author says how far a person goes, and no value changes that. Asking costs nothing, whatever the answer.
- The player can end a romance at any time and from anywhere. The person steps back when the bond falls below a value the author set.
  A new beginning needs seven world days. The rest of the bond stays.
- Somebody can want to be the only one, which is the default: then they say "not yet" while the player is a couple with somebody else.
- Words the player types never count as asking. The narrator speaks of love only when an event or a fact says so, never explicitly, and closes
  the scene before intimacy. The player can ask for a more reserved tone and set the last step to be offered.
- Turned off, nothing is offered, asked or told; what was recorded stays. Since 27 December 2026 this also holds for the journal, for what a model is
  told of the past and for the conversations that are open ([ADR 0108](adr/0108-a-romance-that-is-turned-off-is-left-out-wherever-the-past-is-told.md); written, not
  built, not run).

Disabled behavior: a pack that does not enable the module cannot declare `relationship` (`MODULE_DISABLED`). Its campaigns read nothing and write nothing for relationships, and they behave exactly as before.

Limits:

- The values, dimensions, thresholds and limits are shown to nobody. The page lists at most 100 people. Since P22.9-B each of them has a page in the book, which tells the bond in the same words.
- Companions do not take part in combat, and have no control policy or formation.
- Romance is a module of its own. Expressed boundaries of a person reach only that person's own answers (P22.4-A), and faction relationships are
  not part of this module.

## 7. World state, factions, and clocks

Factions maintain goals, reputation, resources, relationships, and bounded event clocks. A player action can start or advance a clock. Trigger evaluation is causal and deterministic for mechanics; Codex can suggest narrative interpretation or candidate developments.

**World clock (P10.4, implemented).** The campaign's in-world time is a counter of whole seconds. It moves only when a committed command resolves a duration (travel along a link, a wait of at most four hours, or a rest), by at most one in-world day per command, and it never passes one hundred years; the database refuses any other change. Looking at the game (state, resume card, stream, any `GET`) never advances it, and neither does real time. Quest predicates can read it with `worldTime`. Faction clocks (P15.2-B, below) count its boundaries. Since P22.10 (written, not built, not run) a pack may name the parts of the day, weekdays and months and set the hour a playthrough begins at ([ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md)); the calendar only reads this counter, and elapsed time is counted from the start hour. It may also write events on a date: each is told once, by the command whose time reaches it, however long that command takes.

**Quest reputation (P15.2-A, implemented; [ADR 0051](adr/0051-faction-reputation-is-derived-from-quest-endings.md)).** A quest outcome may declare `reputation` changes `{faction, delta}`, with a non-zero delta within -25..25. The player's standing with a faction is derived from the quests that have ended: the changes of each recorded outcome are summed and the sum is clamped once to -100..100. Ended quests never change, so every point has a stored cause (the quest's ending event), no quest counts twice, and the order of the endings does not matter. The numeric `reputation` atom lets availability, objective and outcome predicates read the standing. Within one commit an ending already counts for the quests evaluated after it.

Limits:

- Quest outcomes are the only source of reputation. Encounters, dialogue and clocks do not change it.
- No view, panel, receipt or narration context shows the number. Since P22.9-B the page of a faction in the book says in one of five words how it sees the player ([ADR 0089](adr/0089-the-book-knows-people-as-the-character-last-knew-them.md)).
- Faction goals, resources and stances are still read by no rule.
- Because the sum is clamped once, a standing pushed past a bound keeps the excess.

A clock has owner, current value, target, tick policy, trigger, visibility, and settlement identity. On a long time jump, process due boundaries in order with a cap; if too many accumulate, pause for bounded catch-up rather than blocking indefinitely or skipping consequential events. UI reads do not trigger hidden world advancement.

**Faction clocks (P15.2-B, implemented; [ADR 0052](adr/0052-faction-clocks-record-each-caused-change-with-bounded-catch-up.md)).** A faction (the owner) may declare up to 4 clocks. Each fills from 0 to its target of 1..12 segments. Three kinds of cause advance it:

- a time tick: one segment each `every.minutes` (15..10,080) of world time, counted from the campaign's start or, with `from: advance`, from the clock's first caused change;
- the ending of a named quest of the same pack, optionally only with a given outcome;
- the completion of another clock of a faction of the same pack.

At every committed command, the causes due at the committed world time are derived from stored facts and applied in one order: due time, then tick before quest ending before completion, then clock and cause identity. Each change is one immutable row that names its cause and its due time, with the values before and after. A clock that reaches its target is complete and takes nothing more, so its completion is recorded once; that completion is due at once for the clocks that name it. At most 32 changes are recorded per commit. The rest stay due and are recorded first by the next command, so a long wait or rest is caught up over a few commands without skipping or reordering anything. Quest predicates read a clock with the numeric `clock` atom. They see the values recorded by earlier commands, so a quest reacts to a clock from the command after the change. Reads and real time never advance a clock.

Limits:

- No view, panel, receipt, journal event or narration context shows a clock, and there is no clock visibility setting.
- Clocks only rise. They do not reset, repeat, run backwards or change reputation, NPCs or other state; their only effect is through quest predicates.
- Causes and atoms cannot name quests or factions of dependency packs.
- Quests are not evaluated during a fight. Clocks tick with round time, and quests react when the fight is settled (P22.8).

Knowledge propagates through witnesses, messages, travel, or other declared mechanisms. A remote town does not instantly know a player's private conversation. Off-scene events cannot grant the protagonist knowledge without a recorded discovery. Since P15.1-A, the declared mechanisms are witness NPCs and their delayed `reports` routes (section 6). They carry only where the player was seen. Travel-based and multi-hop propagation remain planned.

## 8. Rest, recovery, and defeat

Rest requires a location, duration, interruption policy, resource recovery table, and condition-removal rules. It is an action, not a session reset. **Implemented in P10.4:** the `REST` command names a pack rest policy (`ruleType: rest`) with a duration, an optional location tag, an interruption chance, a resource recovery table and a list of conditions it removes. One recorded percentile draw decides interruption; an interrupted rest passes half the time, restores half and removes no condition. The player cannot choose the duration or the amounts. Ending combat still refills nothing (P11). Short and extended rest are configurable labels and policies, with no required external ruleset behavior.

**Activities (P22.10-C; written, not built, not run).** Between resting and adventuring a pack may offer things to spend time on: helping, studying,
making something small. Each has a place, hours, a duration, a price and a result, all authored, and an optional limit by day or campaign
([ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md)). There is no roll, unless the author gives it a check (P22.12-A, section 2).

Default extended recovery takes eight in-world hours in a safe place and restores supported recoverable resources; injuries or story conditions may need specific treatment. Ending combat does not automatically refill health. Defeat follows the pack's declared recovery, capture, retreat, or permanent-loss policy. Irreversible risks must be communicated through known stakes and rules.

**Defeats (P22.12-D1; written, not built, not run).** The author of a fight says how the story goes on when the player loses or surrenders
([ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)): the character comes to somewhere else, time passes, something is taken from them, a
companion carries them out. The way that counts is fixed when the fight begins, and the player reads it before. It has no dice, takes nothing the
character wears and starts no other fight. A capture is a place and words; nothing holds the character there.

**Debts (P22.12-D2; written, not built, not run).** A lost fight may also leave the character owing somebody something
([ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)): some units of one item, to be handed over in person within some days. It is shown before the
fight like everything else, stands among the promises, and cannot be talked away. It does not grow: whoever is owed something is not owed
it twice. A debt that is not paid in time is a broken promise.

## 9. Creative abilities module

This module generalizes Rune without requiring its lore. A player describes a desired effect or edits a bounded symbolic recipe. Codex may translate intent into an effect graph using supported primitives. The backend validates target, magnitude, resources, complexity, duration, cooldown, prerequisites, and world constraints.

Flow: draft → validate → show cost/targets → player commits → rules resolve → narration → optional save as a learned reusable ability. Drafting and explaining a recipe do not execute it. Successful learning has provenance and a versioned ability definition.

Implemented since P15.4-A: the draft and validate/preview steps of this flow. `creative/DraftPreview` checks an `AbilityDraft` of at most a profile's number of steps (the combat ability operations damage, heal, apply and remove of an authored effect) against a `CreativeProfile`'s bounds on targets, range, dice, amounts, effects, effect duration and complexity. A valid draft is previewed as the frozen combat ability it would become, with costs the engine derives (the profile's action points, and Focus and cooldown proportional to a provisional complexity), the durations of its effects and the blockers of the user's current state (missing prerequisite, too little Focus). The preview is a value: it spends, moves, records and learns nothing.

Implemented since P15.4-B ([ADR 0053](adr/0053-drafts-execute-only-through-an-explicit-fight-command-that-previews-again.md)): the "player commits" and "rules resolve" steps, in fights only, and the optional save as a learned reusable ability.

- A pack that enables the `creativeAbilities` module may declare one `ruleType: creative` profile ([docs/09](09-adventure-packs.md)). Any other pack gets `MODULE_DISABLED`.
- Profiles have a power tier. A `standard` profile (the default) has a complexity budget of at most 16, must charge Focus or a cooldown and cannot apply persistent effects. Only `power: high` lifts those three limits, up to a budget of 32. Neither tier exceeds a frozen ability's bounds, and every draft costs at least one action point.
- The tactical command `COMBAT_USE_DRAFT` is the one explicit player action that executes a draft. The rule gate previews the draft again under the campaign lock against the fight pack's profile and current state. The combat scheduler then resolves the candidate like a frozen ability. Every draft's use is recorded under one reserved ID, so a draft waits its own cooldown counted from the player's last draft.
- Entry freezes the effects the profile permits. Using a draft learns nothing.
- The exploration command `LEARN_DRAFT` {recipeId, draft} is the one explicit player action that saves a draft. It previews the draft again against the profile of the player's own vocabulary pack, which is the pack of every fight the player can enter; it spends nothing, and Focus does not block it. Each learning stores the next version of the named recipe as an immutable `learned_recipe` row (V35) with its provenance: the profile and content revision it was previewed against, the derived complexity and costs, and the revision and event that announced it. A player holds at most 8 recipes and 99 versions of one.
- Entry previews the latest version of each recipe again and freezes every one that still fits, and whose prerequisites are learned, as an ordinary frozen ability under `#recipe:<id>`. In the fight `COMBAT_USE_ABILITY` uses it, with its own cooldown.

Disabled behavior (shown by P15.5-A's `ModuleAbsenceTest`): with the same pack and the same commands, a campaign whose pack does not enable the module is refused `LEARN_DRAFT`. None of its campaign reads (state, resume card, panels, combat panel, stream) or receipts contains a draft or a recipe, and it stores no recipe row. With the module, the learned recipe appears only as an ordinary legal ability of the fight. `AdventureIndependenceTest` checks that the engine's code and resources name no identifier or title of the bundled or fixture packs.

Not implemented: use of a draft or recipe outside a fight, forgetting or renaming a recipe, a contract that translates a description into a draft, a route or panel that shows a preview or sends either command, and the "bypass ordinary uncertainty" rule below. Details are in the backend README.

Profiles may support constrained, high-power, or author-controlled creative play. A zero-cost profile is an explicit ruleset/content choice, not the default inherited from the demo's personal retcon. “Unlimited creativity” does not mean unbounded CPU, arbitrary code execution, infinite targets, unvalidated state, or freedom to expose secrets. An authored high-power effect can still use bounded engine operations and bypass ordinary uncertainty through an explicit rule.

## 10. Guide persona module

A guide can provide onboarding, rule explanations, remembered discoveries, risk analysis, and ability-drafting assistance. Its name, voice, visual representation, narrative presence, senses, and knowledge are authored data. It has a separate limited-audience AI session.

Default behavior is reactive assistance. Advice cannot spend resources, complete quests, move the player, or execute a drafted ability. A guide may recommend a legal action but must require the player's ordinary submit flow. It must explain uncertainty rather than pretending to know hidden world truth.

Implemented since P15.3-A (contract only): the `guide` task kind in [docs/21 section 15f](21-ai-task-contracts-and-prompts.md#15f-implemented-guide-answers-p153-a). A persona answers in its own `character:guide:<persona>` session from the facts and offered actions its caller supplies. The answer has no field that can carry a command, a draft or a state change, and a suggestion is only the identity of an offered action. Not implemented: authored persona data in packs, a `guide` module switch, and ability-drafting assistance. What exists instead is a guide of the engine itself ([ADR 0066](adr/0066-the-guide-answers-from-built-in-topics-and-the-characters-knowledge.md)), described below.

Since P15.3-B.1 (written, not built and not run) the package `org.rpgengine.guide` holds the part of the help that needs no inference:

- **Topics.** Ten reviewed explanations of how the game works, in English and Italian, in `guide-help/1/topics.json`. A repository check verifies that every screen text a topic quotes exists in the interface.
- **Known facts.** The player's own panels, worded as entries: place, time, level, quests, discoveries, promises, resources, conditions, abilities, items and open loot. A discovery keeps the stance the character holds, so a rumor is never presented as a fact. The panels already leave out hidden quests and truth, so nothing hidden can be asked for.
- **Matching.** A question finds at most five entries by its words, whatever their accents, case and endings. A question without a match gets no answer, and nothing is guessed.
- **Settings.** `engine.guide.mode` is `off`, `help` (the default) or `ai`; `engine.guide.slot` (`standard`) and `engine.guide.budget-seconds` (30, at most 60) apply to written answers. A packaged installation sets the mode with `ENGINE_GUIDE_MODE` in `.env` ([docs/22 section 5](22-container-deployment-and-startup.md#5-launcher-contract)).

Since P15.3-B.2 (written, not built and not run) `GuideService` answers a question:

- **Always the matching entries.** They need no runtime. In the mode `ai` one written answer may be added through the `guide` contract, by a built-in persona called "Guide" ("Guida").
- **What is sent.** In the mode `ai` only: the question, at most 32 entries (the matches, place, time, open quests, the topics, the newest discoveries and promises), the actions the page offers now, and the pack's terminology for them. Hidden quests and other characters' knowledge are never sent, and an answer that repeats a withheld phrase is refused.
- **What is shown.** Only a valid answer about the campaign's current revision, with the entries it rests on. An answer that rests on no entry is marked as uncertain. In every other case the player gets the matching entries.
- **What is kept.** Nothing changes in the campaign, and the question is neither stored nor logged. The task ledger records that a task ran, without its text.
- **One at a time.** A second question gets its matching entries and is told that another one is being answered.
- **Language.** The help uses the campaign's narrative language, as the panels do.

Since P15.3-B.3 (written, not built and not run) the browser can reach it through
[two routes](13-api-and-ui.md#p153-b-in-game-help). Since P15.3-B.4 (types analysed, not built and not run) the playthrough page has a "Help" section that uses them.

## 11. Media and atmosphere

Assets are registered by category: scene, map, portrait, item, UI, music, or effect. A new scene illustration does not replace the map. A portrait reference is not the current scene. Assets do not establish distances, new entities, or mechanical effects unless separately admitted as canonical data.

Static/catalog assets support the MVP. Full v1 includes bounded asynchronous scene/portrait/item generation, registry, persistent visual identity, credits, safe delivery and fallback, as specified in [presentation assets](23-presentation-assets.md) and [ADR 0011](adr/0011-visual-novel-and-persistent-artwork.md). Codex text access alone does not establish image capability; verify it before enabling generation. Local English/Italian voice generation is an optional v1 capability under [its separate contract](30-local-speech-synthesis.md), with text-only fallback and rights/hardware/quality gates.

Each admitted item definition or visible unique variant has an identifying icon shared across shop, inventory, inspection and equipment; equivalent copies can reuse it. A purchase or save reload does not regenerate art. Character portraits and theme frames are separate reusable assets. Rarity is validated pack/ruleset data with an explicit tier label; ornate artwork never grants rarity, bonuses, price or loot odds. Missing art has a readable category fallback while a bounded job is pending.

Generate or request a new illustration only for a meaningful observable visual change or explicit owner/player request. Reuse during minor dialogue and inspections. Media jobs use source revision and scene identity so stale results cannot replace the current scene after the player moves.

Optional dynamic music follows public scene/combat state using reviewed licensed catalog entries, stable loops, bounded crossfades and explicit user activation. Remote playback must not require a manual download, but must respect hosting, privacy and license conditions and degrade to silence. The policy and researched reference-only credit records are in [dynamic music and credits](24-dynamic-music-and-credits.md); no audio integration is implemented here.

Audio follows observable committed state, starts after a user gesture, uses separate volume preferences, and tolerates missing sources. Effects are keyed to a committed event and play at most once per client delivery cursor. Loading a campaign does not replay old combat hits. Remote streams are opt-in with documented availability and privacy implications; no remote catalog from the private demo is copied by default.

## 12. Living-world and narrative preparation refinements

Model NPC intentions as persistent goals with priorities, prerequisites, known
resources, remembered causes and commitments. Relationships include directed
beliefs, rivalries/alliances, expressed boundaries and source-linked milestones;
trust/affection numbers alone cannot create consent, romance or an obligation.
Romance follows this since P22.7-D: a value only decides how a question is answered.
Lies record the claimed fact and audience separately from canonical truth.
Witnesses and causal message routes bound off-screen knowledge propagation.

Use three relevance levels: deterministic/lazy schedule and clock updates for
ordinary actors, bounded event-driven goal selection for relevant off-screen
actors, and occasional deeper planning for significant unresolved situations.
No continuous per-NPC model loop and no real-time wall-clock world advancement.
Time jumps retain due-event order and catch-up limits. Preparatory world/director
output is not a simulation event; mechanics change only through validated
world-time operations.

Quest plans supply flexible motives, clues and optional approaches, including
failure/abandonment; they never prescribe the player's solution. A lightweight
direction policy tracks repetition, unresolved tension and foreshadowing sources
and occasionally requests a scoped planning task. It cannot secretly buff an
enemy, force a fight or erase an advantage for pacing. See [planning](28-asynchronous-narrative-planning.md)
and [paired evaluations](31-research-validation-and-evaluations.md) before
enabling more costly adaptive behavior. Direct narration and system terminology
follow the selected [English/Italian contract](29-localization.md).

**Disposition (P15.6-A, 21 November 2026): disabled.** No direction policy, world-director or plan-review
task, or goal selection for significant off-screen actors is implemented. The agency, coherence and cost
comparison needed to enable them was not run. The verified fallback is the deterministic rules of
sections 6 and 7: schedules and witness reports, caused relationship changes and bounded faction clock
catch-up, which run in every committed command and queue no inference task
([docs/28 section 12](28-asynchronous-narrative-planning.md#12-delivery-boundaries-and-dependencies)).
