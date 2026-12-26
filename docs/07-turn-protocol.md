# Command and Turn Protocol

## 1. Command classes

| Class | Examples | Canonical effects |
| --- | --- | --- |
| Deterministic consultation | Sheet, inventory, legal abilities, known quests, current combat options | None; no Codex required |
| AI consultation | Ask a guide to explain a discovered clue | Read-only response; no world/turn/time/RNG changes |
| Narrative action | Speak, travel, investigate, use an item, attempt an uncertain action | One validated canonical operation if resolved |
| Combat action | Move, strike, guard, use ability, speak, negotiate, interact with the scene, react, end turn | Validated encounter transition and recorded consequences; chat uses the same turn/cost checks |
| Administrative operation | Export, restore preview, migrate pack, apply explicit correction | Separate permissions and audit rules |
| Presentation preference | Text size, theme, audio enabled | Preference store; no world effects |

Typing “inventory” inside a sentence must not accidentally become a command. Prefer explicit UI modes and structured command types, with a small documented exact-command parser as convenience.

Speaking to an in-world participant during a fight is a combat command, not a read-only guide consultation. The [combat dialogue policy](11-combat-system.md#71-dialogue-and-scene-changing-intent-during-combat) distinguishes bounded speech from a negotiation or other consequential action. Free text supplies the player's attempted words/action and intended recipient; it never directly rewrites a past event or the encounter. Identify the supported action, current actor, encounter and revision before resolution. Clarify unknown costs, ambiguous recipients or a combined speech/action request before spending anything. Outside an eligible player decision, keep an editable draft without submitting or silently queuing it for a future activation. A rejected, busy or stale submission leaves the fight unchanged and requires explicit review/resubmission; reconnect cannot send the draft.

## 2. Operation lifecycle

Optional [speech input](35-speech-input-and-hands-free-play.md) changes only the
input modality: recognition and voice preview/correction are draft work, with no
world operation. Explicit confirmation binds one current payload/decision to the
same command acceptance and durable request identity below. Microphone silence,
audio retries, playback, stale results and reconnect never submit. Out-of-turn
spoken input cannot queue a later action or spend any combat resource. STT is
unimplemented/disabled; its qualification is separate from TTS output.

P06.2 HTTP state/continue and known-state/inventory/quest/ability reads use a
consistent committed player snapshot with explicit scope/revision tokens. They
create no operation, transcript, event, random draw or narration job. Continue
only reloads the save; it cannot choose the pending decision. P06.3 creation
persists a version-1 starting marker at revision/turn/time/event zero. State/continue
expose its pinned localized public situation and `STARTING_SITUATION`/`FREE_TEXT`
metadata without an operation, transcript delivery or automatic player choice.
Clearing/replacing a marker belongs to a later canonical command; reading or
retrying creation never restores it. Exact text command
consultations use the P06.4 exact read adapter described below.

```mermaid
stateDiagram-v2
    [*] --> Accepted
    Accepted --> Planning
    Planning --> NeedsClarification
    Planning --> Validating
    Validating --> Rejected
    Validating --> Committing
    Committing --> Committed
    Committed --> Narrating
    Narrating --> Delivered
    Narrating --> CommittedNarrationPending
    Accepted --> Cancelled
    Planning --> Cancelled
    Validating --> Cancelled
    Committed --> CommittedNarrationPending
    Accepted --> FailedBeforeCommit
    Planning --> FailedBeforeCommit
    Validating --> FailedBeforeCommit
```

`NeedsClarification` is terminal for that proposed action and consumes nothing. The clarified response is a new command referencing the clarification. An operation is never reported as cancelled after its effects committed. `CommittedNarrationPending` is a successful game action with recoverable presentation work.

P07.5 adds two edges: `Accepted → Cancelled` (cancellation can win before the prepare
step starts) and `Committed → CommittedNarrationPending` (a presentation job can be
stopped or retired before narration starts). Neither can undo or skip a committed effect.

## 3. Acceptance

1. Validate local owner access, campaign ID, payload size, command type, and mode.
2. Normalize the command for hashing while preserving meaningful text and choices.
3. Insert an operation journal row using campaign-scoped idempotency key and payload hash. A duplicate with identical hash returns its current or final result; a changed payload using the same key returns a conflict.
4. Acquire the campaign mutation lease for actions, with a fencing token and base revision. A competing action is rejected as busy or stale, not silently queued behind an unseen future state.
5. Resolve deterministic consultations immediately from the last committed public projection. Record transcript delivery separately if desired.

The acceptance response identifies the durable operation. A dropped HTTP response does not mean the action failed.

P03.2 persistence guards now give each mutable journal row a storage `row_version`
separate from `operationVersion` and the canonical revision. JPA rejects a stale
copy; raw SQL must compare the expected row version and check the affected-row
count. PostgreSQL permits multiple uncommitted NULL revisions, but only one
operation per `(campaign_id, committed_revision)`. Committed statuses carry both
receipt and revision; other statuses carry neither. Once recorded, neither commit
field can change, and terminal statuses cannot reopen. These are database bounds;
P03.3 now adds the internal commit service, exact revision checks and durable outbox.
P03.5 supplies leases/fencing and P07.1 supplies owner-scoped admission/status;
typed/common gameplay authorization is supplied by P07.2, current-state rule validation by P07.3
and local calculation and execution by P07.4 below.
See [domain constraints](05-domain-model.md#3-database-organization).

### P07.1 durable admission

`OperationAdmissionService.submit` now authorizes the owner/adventure/campaign,
canonicalizes the envelope before opening a transaction, and serializes by owner
then campaign. It checks the stored campaign/request identity before freshness or
capacity: equal hashes return the existing status without a new lease; changed
hashes conflict. A new request requires the exact current revision, a free campaign
permit and fewer than two live mutation permits across all of the owner's adventures.
Busy, stale, conflicting or limited requests create no row and queue no future action.
Every rejection rolls back any attempted cleanup as well as insertion/grant.

The version-1 canonical UTF-8 JSON contains `commandType`, `expectedRevision`,
`payload` and `version`, hashed with SHA-256. Keys sort in Java UTF-16 order, array
order and exact text remain meaningful, and mandatory JSON escaping preserves
Unicode scalar values without normalization. Integers use plain decimal; decimals
use trailing-zero-stripped unscaled value plus exponent (`1.50` and `1.5` match,
but integer `10` differs from decimal `10.0`). Unsupported Java values, unpaired
surrogates, cycles, more than 64 nested containers including the envelope, decimal
scale overflow and canonical output beyond 32,768 bytes are rejected. Incremental
output budgets bound copying, sorting, numeric conversion and recursion for direct
callers as well as HTTP. A normalization change requires a new format version;
stored hashes must not be silently reinterpreted.

Admission journals `ACCEPTED` and grants a fresh holder/fence with a 180-second
PostgreSQL-clock deadline in one commit. The existing lease high-water row survives
release/expiry. Cleanup retires expired permits and fails orphaned pre-commit work
before granting a successor. Cleanup and the busy check use one captured database
timestamp: a permit that lapses during these checks conservatively returns busy;
a later request can retire it. Otherwise, differing clock reads could overwrite
a just-expired permit while leaving its old journal incorrectly active.

All internal `MutationLeaseService.acquire` paths share the same owner lock/cap,
including reacquisition after expiry. Matching live retries and renewals reuse one
slot. Renewals lock the owner before campaign/journal and must still be live at the
update; an expired permit cannot be revived by renewal after capacity was reused.
Commit/release/recovery only remove permits and never acquire the owner lock after
a campaign lock. Lock/statement/transaction bounds remain 2/5/10 seconds. These are
mutation limits, independent of runtime inference/job permits; background planners
obtain no campaign mutation permit through this change.

The owner lock serializes admission with renewal, but does not extend a lease's
lifetime. A renewal must still satisfy the database-time expiry predicate after
obtaining that lock, even if the request began while its permit was live. The
PostgreSQL acceptance corpus forces expiry during actual lock contention in both
acquisition orders: the late renewal fails and another campaign can consume the
expired slot without exceeding the owner cap. See the
[acceptance evidence](15-quality-and-acceptance.md) for the injected boundary and
remaining gameplay/delivery scope.

Status and identical retries return detached journal progress, base/committed
revision, operation version and timestamps. They perform no recovery or world write,
and reveal no payload, payload hash, internal receipt, draw, holder or fence. An
expired journal can still report its stored pre-commit status until a new admission
or startup reconciliation retires it; polling is not a heartbeat. Matching stored
commit receipts and draw reservations remain replayable internally before freshness
checks, with no repeated effects. The [HTTP contract](13-api-and-ui.md#p071-admission-and-status)
defines the bounded envelope, scope and stable error codes.

P07.1 installs admission/status only: there is no gameplay execution worker or
payload persistence for resuming unfinished intent. A lost permit eventually fails
before commit; an identical retry never recreates it. P07.2 adds the typed/common
semantic boundary below. Detailed rule resolution, public mechanical receipt
projection, browser submission, streaming and cancellation remain subsequent work.
Admission alone never claims an executed game action or a runtime request.

### P07.2 typed intentions and atomic common semantics

`TypedCommand` is a sealed, immutable vocabulary. A proposal contains an intention,
never a resource delta, field assignment, receipt, reward, dice result, executable
callback or arbitrary effect list. The initial exploration registry is deliberately
small; each new action must add an explicit type, closed payload and current-state
validator. Unsupported actions, including item/ability/trade/combat actions, fail
closed until their contracts and rule services are implemented.

| Type | Exact payload | Structural bounds |
| --- | --- | --- |
| `MOVE` | `destinationId` | Nonblank stable content reference, at most 256 UTF-16 units |
| `WAIT` | `seconds` | Exact JSON integer, 1..86,400 |
| `SPEAK` | `recipientActorId`, `text`, and optionally either `topicId` (P22.5-A) or `promise` (P22.5-C, [below](#p225-c-promises)) | Canonical UUID; nonblank text, at most 4,000 UTF-16 units; a topic ID of at most 128, absent and never null for words alone |

Text remains exact: no trimming, Unicode normalization or decimal/string coercion.
The wait cap is an input ceiling, not permission to advance a day. P07.3 below adds
`USE_ABILITY` plus reachability, recipient knowledge/range, ownership, prerequisite,
resource and causal rules; the legal wait duration is the world clock's since P10.4 (below). P07.4 below executes an
admitted intention locally in the same request; `ACCEPTED` on its own means only durable
admission after the checks implemented here.

Admission hashes a bounded canonical byte snapshot before locking. Under the
existing owner → campaign order it authorizes scope, replays/conflicts an existing
request, checks the exact revision, then decodes **those same bytes** and runs
`CommandSemantics` before cleanup, journal insertion or permit grant. A direct Java
caller mutating its input map during lock contention cannot change the validated
intention without changing its hash. Fresh unknown types, missing/extra fields,
nested patches, batches and client-selected actor/effect/cost fields are rejected
as a whole. Matching pre-registry requests still replay their stored progress,
without executing or authorizing their old payload; changed duplicates conflict
before current registry checks.

Common semantic validation requires `EXPLORATION`, either a null decision or the
exact supported version-1 starting marker, and the `CHARACTER` actor bound by the
immutable campaign-creation receipt. The server selects this player; a request
cannot nominate a different actor. Legacy campaigns without that binding and
unknown/future pending decisions fail closed. Addressed speech additionally requires
a recipient in the same campaign. All encounter intentions are rejected until the
encounter scheduler can validate decision ownership and costs; speech gains no
special bypass. Rejections roll back the whole admission transaction, including
any cleanup, and consume no request identity or permit.

Trusted resolution carries `CommandIntent` with owner, request, revision and a sealed
typed intention into `ResolvedCommit`. For registered player operations the canonical
transaction requires that evidence to match the journal's type/request/hash and
rechecks owner scope and current common semantics under its campaign lock, after
revision/operation/fence checks and before changing entities. An earlier valid
admission is not a reusable authorization stamp. Omitting or changing the evidence
cannot use the compatibility constructor to bypass validation. The legacy internal
resolved-plan constructors remain for trusted non-player operations; neither those
constructors nor resolved effects are exposed over HTTP or to narrative planners.
Local resolution, not the intention, remains responsible for choosing all effects.

All effects still share one canonical transaction. A later invalid resource effect
rolls back an earlier valid cost, counters, events, settlements, receipt, outbox and
lease release. Prior durable draw reservations remain independent and unchanged.
Matching committed receipt replay precedes current eligibility checks, since replay
cannot perform new effects. Background artifacts never enter this path as world
facts: their activation must construct an ordinary typed command and pass the same
current-state gate ([planning admission](28-asynchronous-narrative-planning.md#7-dependency-sensitive-staleness-and-admission)).

### P07.3 current-state rule validation

`CommandRules` runs immediately after `CommandSemantics`, in the same transaction and
under the same campaign row lock, at admission (before cleanup, journal insertion or
permit grant) and again at canonical commit (after replay, revision, operation and
fence checks, before any entity changes). Every premise is read from committed rows
at that moment; an earlier admission, a planning snapshot or a cached catalog never
counts as permission. Rejections use sanitized categories, roll back the whole
transaction and consume no request identity, permit, draw or world state. Matching
admission retries and committed receipts still replay before these rules.

P07.3 registers one more exploration intention. Costs, magnitudes, draws, outcomes
and actor overrides are never part of it; the server derives them during resolution.

| Type | Exact payload | Structural bounds |
| --- | --- | --- |
| `USE_ABILITY` | `abilityId`, `targetActorIds` | Nonblank stable content reference of at most 256 UTF-16 units; array of at most eight distinct canonical UUIDs in submitted order (order is hashed); empty means no explicit target |

| Intention | Rules, in order; the first failure wins | Category |
| --- | --- | --- |
| `MOVE` | The player has a current location; the destination differs from it, exists in the pinned closure, is not `knowledge: secret`, and an `accessible: true` authored link leads there from the current location | `DESTINATION_UNAVAILABLE` |
| | P10.4: the link's duration fits what is left of the bounded world clock | `TIME_ILLEGAL` |
| `SPEAK` | The recipient is another actor of this campaign, shares the player's non-null current location and is perceivable (below) | `ACTOR_UNAVAILABLE` |
| | P22.5-A: a `topicId` names a topic the pack gives that person, on a condition the player meets now. An unknown topic is the same refusal | `PREREQUISITE_UNMET` |
| | P22.5-C: a `promise` passes the rules of [promises](#p225-c-promises) | `TIME_ILLEGAL`, `QUEST_UNAVAILABLE`, `PREREQUISITE_UNMET` |
| | P22.6-A: a topic whose whole answer has not happened yet is refused like an unknown one ([below](#p226-a-lives)) | `PREREQUISITE_UNMET` |
| | P22.7-B: a topic that begins a stage of a bond is refused like an unknown one until it is the next stage, the value is there and the days have passed ([ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)) | `PREREQUISITE_UNMET` |
| `USE_ABILITY` | Ownership: a pinned ability the player has a `learned_ability` row for | `ABILITY_UNAVAILABLE` |
| | Prerequisites: every prerequisite ability learned and every skill at or above its rank in `character_state.skills` (missing means rank 0) | `PREREQUISITE_UNMET` |
| | Target policy: `self` takes no explicit target, `single` exactly one, `multiple` one to `maxTargets`; `area` needs encounter zones (P11) and every unknown policy fails closed | `TARGET_ILLEGAL` |
| | Every explicit target is perceivable and co-present; a single-target ability may name the player itself | `ACTOR_UNAVAILABLE` |
| | Resources: each nonzero declared cost is at most the player's current value above its minimum, in the vocabulary of the ability's declaring pack | `RESOURCE_INSUFFICIENT` |
| `WAIT` | P10.4: at most 14,400 seconds (four hours) and the step fits the bounded world clock | `TIME_ILLEGAL` |

**Knowledge.** An actor is perceivable when it has no authored origin, or its origin
resolves in the pinned closure and is not `knowledge: secret`. A creation profile is
the player's own origin and is never concealed. Secret locations and actors stay
undiscoverable and fail closed until a typed reveal discloses them to the player. Since P09.1
that means a current `TRUE` `EXISTS` claim about the location or actor that is `COMMON`, or
that the player currently `KNOWS` or `BELIEVES`
([docs/08 section 4](08-memory-and-continuity.md#p091-typed-knowledge)). Rumors, doubts,
false or undetermined claims, other actors' knowledge and the free-text `campaign_known_fact`
are not rule sources. Unknown,
concealed, unlinked, blocked or current destinations share one category, and missing,
foreign, self, absent and concealed recipients share another, so a rejection never
confirms that a hidden location, route or actor exists.

**Resource vocabulary.** Resource keys are unqualified. Campaign creation stores the
resource IDs declared by the creation profile's own pack, while ability costs name
resources of the ability's declaring pack. A nonzero cost from a different pack is
therefore never charged to a same-named player resource; it is unaffordable. Cost-free
dependency abilities remain usable. A player without a resolvable creation origin, or
without the resource row, cannot pay any cost.

**Causal attribution.** At canonical commit the rule result is the set of
participants: the player plus the speech recipient or explicit ability targets.
Every resolved resource change must belong to a participant and every event actor
must be absent or a participant; otherwise the trusted plan is rejected as a resolver
defect (`IllegalStateException`) before any write. Premises are re-derived after the
lock, so an effect cannot depend on a target that left, a cost already spent or a
link that closed after admission. Event causation references must name events of the
same campaign (database key), and the exact-revision check makes every such event
causally earlier than this operation. P07.3 checks only that the premises hold and that
effects are attributable; P07.4 below spends the cost and applies the effects.

**Pinned rule facts.** `CommandRuleCatalogs` loads a compact catalog before the lock:
it authorizes owner/adventure/campaign scope in a short read-only transaction, then
reparses and recompiles the campaign's sealed revision closure through `PackRegistry`.
It keeps only location links/disclosure, actor-origin disclosure, creation-profile
vocabularies, ability contracts and (P10.2) item valuations and use contracts plus the P10.1 character rule projection (stack bounds, equipment facts and slot vocabularies) under canonical IDs (root IDs unqualified,
dependency IDs `pack#id`); no prose, secret text, effect tree or localization is
retained. At most 16 revisions are cached (least recently used evicted); pinned
revisions are frozen by trigger and sealed bytes are immutable, so a cached catalog
equals the locked state, and the locked validator still compares the revision ID.
Load failures never throw from preload: a fresh command whose rules need definitions
then fails with `CONTENT_UNAVAILABLE`, while `WAIT` and speech to an actor without an
authored origin need no catalog. Recompilation therefore never extends lock hold time.

Encounter intentions (`ATTACK` and similar) remain unregistered and fail closed. Since P10.2 the
item intentions below are registered; an unknown item type, a forged instance or an attempted generic
field patch still cannot reach canonical state through any route.

### P10.2 item intentions

Five more exploration intentions name item instances, never effects. Prices, slots, magnitudes and
resulting quantities are never payload fields; the server derives them from pinned definitions and the
current rows.

| Type | Exact payload | Structural bounds |
| --- | --- | --- |
| `USE_ITEM` | `itemInstanceId`, `targetActorIds` | Canonical UUID; at most eight distinct canonical UUIDs in submitted order (hashed; the equivalent-attempt identity sorts them) |
| `EQUIP_ITEM`, `UNEQUIP_ITEM` | `itemInstanceId` | Canonical UUID |
| `TRANSFER_ITEM` | `itemInstanceId`, `recipientActorId`, `quantity` | Canonical UUIDs; exact integer 1..9999 |
| `TRADE_ITEMS` | `counterpartyActorId`, `offered`, `requested` | Canonical UUID; each side one to eight `{itemInstanceId, quantity}` lines (order hashed), no instance named twice across both sides |

| Intention | Rules, in order; the first failure wins | Category |
| --- | --- | --- |
| `USE_ITEM` | The instance is held by the player and its pinned definition has a `use` contract; a contract that consumes needs the instance unworn | `ITEM_UNAVAILABLE` |
| | Target policy and perceivable targets, exactly as for abilities | `TARGET_ILLEGAL`, `ACTOR_UNAVAILABLE` |
| | The effect program is executable (no damage, heal, move, condition or reveal node), fits the 128-draw budget, reads actor values only in the player's vocabulary and creates at most 64 units across all recipients | `EFFECT_UNSUPPORTED` |
| `EQUIP_ITEM` | The instance is held by the player | `ITEM_UNAVAILABLE` |
| | The definition names a slot of the player's vocabulary whose tags accept it, the slot has room, the hands suffice and the instance is not worn | `EQUIPMENT_ILLEGAL` |
| `UNEQUIP_ITEM` | The player wears the instance | `EQUIPMENT_ILLEGAL` |
| `TRANSFER_ITEM` | The recipient is another perceivable actor | `ACTOR_UNAVAILABLE` |
| | The instance is held by the player and unworn | `ITEM_UNAVAILABLE` |
| | The quantity does not exceed the units held | `QUANTITY_ILLEGAL` |
| `TRADE_ITEMS` | The counterparty is another perceivable actor | `ACTOR_UNAVAILABLE` |
| | Offered instances are held unworn by the player, requested instances unworn by the counterparty | `ITEM_UNAVAILABLE` |
| | Every quantity is within the units held | `QUANTITY_ILLEGAL` |
| | Every item has a declared `value`, and the value the counterparty receives is at least the value it gives | `TRADE_REFUSED` |

**Merchants (P17.1-D.3, [ADR 0088](adr/0088-a-merchant-sells-what-it-holds-at-pinned-prices.md); written, not built, not run).** Two
more intentions deal at the prices a pack fixes for a [merchant](09-adventure-packs.md#4-definition-model). No price, total or currency
field exists.

| Type | Exact payload | Structural bounds |
| --- | --- | --- |
| `BUY_ITEMS`, `SELL_ITEMS` | `merchantActorId`, `lines` | Canonical UUID; one to eight `{itemInstanceId, quantity}` lines (order hashed), no instance named twice. The lines name what is sold: the merchant's instances in a purchase, the player's in a sale |

| Rules of both, in order; the first failure wins | Category |
| --- | --- |
| The merchant is another perceivable actor | `ACTOR_UNAVAILABLE` |
| The actor is not held captive, and its definition declares `merchant` | `TRADE_REFUSED` |
| Each instance is held unworn by the seller and is not the merchant's currency | `ITEM_UNAVAILABLE` |
| Each quantity is within the units held | `QUANTITY_ILLEGAL` |
| Each item has a price of at least one unit of the currency | `TRADE_REFUSED` |
| The payer holds the total price | `RESOURCE_INSUFFICIENT` when the player pays, `TRADE_REFUSED` when the merchant does |
| At most 32 stacks of money cover it, the largest ones first | `TRADE_REFUSED` |

`TRADE_ITEMS` with a merchant is `TRADE_REFUSED`, because an exchange at declared values would go around its prices. Gifts stay legal.
The receipt lists the goods and the money in `items` and gains `shop` {kind (`BUY` or `SELL`), merchantActorId, currencyId, price}.

An instance that does not exist and an instance held by someone else share `ITEM_UNAVAILABLE`, so
probing identities reveals nothing. The commit repeats every rule under the campaign lock, re-binds the
plan's owners to the intention's participants and applies the plan with compare-and-set guards
([ADR 0024](adr/0024-atomic-item-commands-and-source-linked-creation.md)).

### P10.4 world clock, travel and rest

World time is a bounded counter of whole seconds that only a committed command moves
([ADR 0026](adr/0026-bounded-world-clock-travel-duration-and-rest.md)). One operation adds at most
86,400 seconds, the counter never passes 3,155,760,000 seconds, and PostgreSQL refuses a change of
`world_time_seconds` that does not come with a state-revision step. No read, stream, projection or worker
advances it.

| Type | Exact payload | Rule (category on failure) |
| --- | --- | --- |
| `WAIT` | `seconds` (exact integer 1..86,400 on the wire) | At most 14,400 and the step fits the clock (`TIME_ILLEGAL`) |
| `MOVE` | `destinationId` | As before, plus the link's duration fits the clock (`TIME_ILLEGAL`) |
| `REST` | `restId` (1..256 characters) | The pinned rest policy exists, the player's location carries its `locationTag` if it has one, a restoring policy uses the player's resource vocabulary, and the full duration fits the clock (`REST_UNAVAILABLE`, or `TIME_ILLEGAL` for the clock) |
| `DO_ACTIVITY` (P22.10-C) | `activityId` (1..256 characters) | [Below](#p2210-c-activities) (`ACTIVITY_UNAVAILABLE`, `EFFECT_UNSUPPORTED`, `ACTIVITY_CLOSED`, since P22.12-A `PREREQUISITE_UNMET`, `RESOURCE_INSUFFICIENT` or `TIME_ILLEGAL`) |
| `ARRANGE_MEETING` (P22.10-D) | `personActorId`, `locationId` (1..256), `day` (integer from 1), `partOfDay` (1..256) | [Below](#p2210-d-meetings) (`ACTOR_UNAVAILABLE`, `MEETING_UNAVAILABLE`) |
| `CHOOSE_MOMENT` (P22.11-A) | `momentId`, `choiceId` (1..256 each) | [Below](#p2211-a-moments) (`MOMENT_UNAVAILABLE`, `EFFECT_UNSUPPORTED` or `RESOURCE_INSUFFICIENT`) |
| `CONTEST_STEP` (P22.12-B) | `personActorId`, `contestId`, `stepId` (1..256 each) | [Below](#p2212-b-contests) (`ACTOR_UNAVAILABLE`, `CONTEST_UNAVAILABLE`, `EFFECT_UNSUPPORTED` or `PREREQUISITE_UNMET`) |

The rest policy, not the payload, decides the duration, the interruption chance, the restored amounts and
the conditions removed. A policy with an interruption chance reserves one durable percentile draw: a draw
at or below the chance interrupts (half the time, half the restoration, no condition removed). Events are
`REST_COMPLETED` or `REST_INTERRUPTED` {actorId, restId, interrupted, seconds, drawOrdinal?}, then
`RESOURCE_RECOVERED` {actorId, resourceKey, amount, before, after} per changed pool and `CONDITION_REMOVED`
{actorId, conditionId} per ended condition. The receipt gains `rest` {restId, interrupted, seconds,
conditionsEnded} only for a rest. A rest or wait can satisfy a `worldTime` quest predicate in the same
commit that moves the clock.

### P11.1 encounter entry

`ENGAGE` enters one authored encounter at the player's location
([ADR 0028](adr/0028-encounter-lifecycle-frozen-profiles-and-zone-graph.md),
[combat](11-combat-system.md#3-encounter-entry)). The intention names the template and, when the entering
action is itself an attack, the hostile participant it strikes. Roster, zones, profile, objectives and the
slot where the opening strike resolves are pinned rules, never payload fields.

| Type | Exact payload | Rule (category `ENCOUNTER_UNAVAILABLE` on failure) |
| --- | --- | --- |
| `ENGAGE` | `encounterId` (1..256 characters) and optionally either `openingStrike` (1..128 characters) or, since P13.2-C.5, `planId` (canonical UUID); no other field | The pinned template exists, its location is the player's current location and its pack is the player's vocabulary pack; the player has every role attribute the pack's combat profile maps, each an integer in the supported role range 0..6, and Health above its minimum; no encounter of the campaign is active; an opening strike needs a policy other than `forbidden` and names a hostile participant; a named plan belongs to this campaign and this template, has a fight and was made at the present revision and recovery generation |

In encounter mode the common semantic gate refuses every exploration intention, `ENGAGE` included, with
`MODE_ILLEGAL` before these rules run. The commit freezes the encounter (`FrozenEncounter`: canonical profile
and definition with their SHA-256, one row per participant), moves the campaign to `ENCOUNTER` mode, advances
the game turn and writes one public `ENCOUNTER_STARTED` event {actorId, encounterId, templateId, location, zone,
openingPolicy, openingStrike?, defeatId?, defeatRisks?, participants: [{id, side, zone}]}, whose `defeatId` names how the story goes on if the
fight is lost and whose `defeatRisks` what can be taken then
([P22.12-D1](#p2212-d1-defeats)). It takes no world time, reserves no draw and
changes no pool or item. The receipt gains `encounter` {encounterId, templateId, phase, zone, openingPolicy,
openingStrike} only for an entry. The opening strike is stored as `PENDING` and resolved once by P11.3.
A plan that enters encounter mode without an encounter, or a second active encounter, rolls the commit back.

With `planId` the player enters a prepared fight
([ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)). Entry composes the plan's opponents and
zones from the pinned template again, freezes the fight from current facts under the identity the plan reserved, and compares the
definition's hash with the admitted one. A difference ends the admitted operation as `REJECTED` and starts no fight. A stale plan
is refused exactly like one that never existed. The event and the receipt are those of any entry; the plan's identity is kept only
in the internal receipt details. The two earlier payload shapes keep their canonical bytes.

### P11.2 tactical intentions

Inside an encounter the player submits tactical intentions
([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md),
[combat](11-combat-system.md#6-initiative-and-round-order)). The common semantic gate admits them only in
`ENCOUNTER` mode (exploration intentions only in `EXPLORATION` mode); otherwise `MODE_ILLEGAL`. The rule gate
reads the active encounter's stored tactical state under the campaign lock and applies `TacticalRules`; the
resolver then runs the pure `CombatScheduler` over the same state. None of them reads the pinned pack.

| Type | Exact payload | Rule (first failing category) |
| --- | --- | --- |
| `ROLL_INITIATIVE` | `{}` | Phase `ENTERING` (`TURN_UNAVAILABLE`); the clock can take one round (`TIME_ILLEGAL`) |
| `MOVE_ZONE` | `zoneId` (1..128 characters) | The player's decision (`TURN_UNAVAILABLE`); a declared zone, not the current one, one unblocked directed edge away and below its capacity (`ZONE_UNAVAILABLE`); the edge's cost fits the remaining points (`ACTION_POINTS_INSUFFICIENT`) |
| `END_ACTIVATION` | `{}` | The player's decision (`TURN_UNAVAILABLE`); the clock can take one round (`TIME_ILLEGAL`) |
| `COMBAT_SPEAK` | `recipientId` (1..128) and `text` (1..500 UTF-16 units) | The player's decision; fewer than `speechPerActivation` utterances in this activation (`SPEECH_LIMIT_REACHED`); an addressable participant (`TARGET_ILLEGAL`) |
| `INTERACT` | `actionId` (1..128) and, for a social action, `targetId` (1..128) | The player's decision; a declared action usable from the player's zone that would change something (`INTERACTION_UNAVAILABLE`); a social action names an addressable participant its recipient policy admits and a scene action names none (`TARGET_ILLEGAL`); its cost fits (`ACTION_POINTS_INSUFFICIENT`) |

Every text field of a command (exploration ones too) refuses blank text and text PostgreSQL cannot store: an unpaired
surrogate or U+0000 is `INVALID_COMMAND` before anything is written, not a failed operation.

"The player's decision" is phase `AWAITING_ACTION` with the standing player at the cursor; at any other time,
including while another participant acts, nothing is accepted or queued. "Addressable" means a different
participant who is active or has surrendered within `maxRangeEdges` range bands of the player (range ignores
blocked edges). Effects:

- `ROLL_INITIATIVE` reserves two d10 per participant (ordinals in roster order), stores totals and ranks once,
  writes `INITIATIVE_ROLLED` {encounterId, order: [{participantId, dice, modifier, total}]} and continues the
  schedule (below).
- `MOVE_ZONE` and `INTERACT` pass through `RESOLVING` back to `AWAITING_ACTION`, spending their cost, and write
  `PARTICIPANT_MOVED` {encounterId, round, participantId, actorId, from, to, actionPoints, remainingActionPoints}
  or `INTERACTION_ATTEMPTED` {…, actionId, kind, actionPoints, remainingActionPoints, intent and targetId | passage
  {from, to, blocked}}. A scene action stores its passage state. A social attempt establishes no outcome; since P11.5 a
  declared check and a negotiation's response follow it (see [P11.5 negotiation](#p115-social-checks-negotiation-and-surrender)).
- `COMBAT_SPEAK` only counts the utterance and writes `COMBAT_SPEECH` {encounterId, round, participantId, actorId,
  recipientId, text}: no point, draw, world time or cursor change.
- `END_ACTIVATION` expires the remaining points (`ACTIVATION_ENDED` {…, unusedActionPoints}) and continues the
  schedule.

Continuing the schedule: start the next active participant by rank (`ACTIVATION_STARTED` {…, actionPoints}),
run a non-player activation (below; `ACTIVATION_ENDED`), end the round after the last
activation (`ROUND_ENDED` {encounterId, round, seconds}, adding `roundSeconds` of world time) and open the next
one (`ROUND_STARTED` {encounterId, round}, refreshing reaction budgets), until the player's own activation waits
for an action. Since P11.5 the schedule stops instead wherever a terminal predicate holds (below), and the end of round
`roundCap` is one: no fight waits at a round end any more. Each phase step is its own row version, so an operation adds at most one round's seconds. Every tactical
intention advances the game turn. The receipt gains `combat` {encounterId, phase, round, zone, acting,
actionPoints, initiative: [{participantId, initiative}], options?: {moves: [{zone, cost}], speech: {remaining,
recipients}, actions: [{actionId, kind, cost, targets}], endActivation}}; `options` appears only at the player's
decision.

### P11.3 attacks, Guard and items

Three more tactical intentions follow the same gates ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)):

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `STRIKE` | `attackId` (1..256) and `targetId` (1..128) | The player's decision; a frozen attack of the player with ammunition if it needs any; a standing opponent it can reach; `strikeCost` points left | `TURN_UNAVAILABLE`, `ATTACK_UNAVAILABLE`, `TARGET_ILLEGAL`, `ACTION_POINTS_INSUFFICIENT` |
| `GUARD` | none | The player's decision; not already taken this activation; `guardCost` points left | `TURN_UNAVAILABLE`, `GUARD_UNAVAILABLE`, `ACTION_POINTS_INSUFFICIENT` |
| `COMBAT_USE_ITEM` | `itemInstanceId` (UUID) and, for a single-target item, `targetId` (1..128) | The player's decision; a held instance with a runnable use contract (unworn if consumed); `useItemCost` points left; the player or a standing ally in the player's zone. Self-policy items name no target; other policies are not usable in a fight yet | `TURN_UNAVAILABLE`, `TARGET_ILLEGAL`, `ACTION_POINTS_INSUFFICIENT`, `ITEM_UNAVAILABLE`, `EFFECT_UNSUPPORTED` |

A strike pays its points and any ammunition, draws the two attack dice, then on a hit each damage die, then on a
strong hit the strong-hit die, and writes the public `STRIKE_RESOLVED` {encounterId, round, participantId, actorId?,
targetId, attackId, actionPoints, remainingActionPoints?, attackDice, attackTotal, hit, strongHit, damageDice, strongDie?,
damage, drawOrdinals, opening?, ammunition?, and for a player target defense and targetHealthAfter} and the internal
`STRIKE_CALCULATED` with the complete calculation. Zero Health adds `PARTICIPANT_DEFEATED`. `GUARD` writes `GUARD_RAISED`
{…, bonus, actionPoints, remainingActionPoints}. An item writes its contract's events (`ITEM_USED`, `EFFECT_RESOLVED`),
then `COMBAT_ITEM_USED` {…, definitionId, actionPoints, remainingActionPoints, targetId?, healed?}. Each passes through
`RESOLVING` and returns to `AWAITING_ACTION`, so only `END_ACTIVATION` passes control; since P11.5 an action that decides
the fight, such as an item that fells its own user, moves to `OUTCOME_PENDING` instead.

The initiative roll now also resolves a declared opening strike at its slot, or writes `OPENING_STRIKE_LAPSED` {…,
targetId, reason}. A non-player activation with an attack may write `PARTICIPANT_MOVED`, strike events and `GUARD_RAISED`
before `ACTIVATION_ENDED`. The receipt's `combat` gains `participants` [{participantId, side, zone, status}] and
`strikes` [{attackerId, targetId, attackId, attackTotal, hit, strongHit, damage}] (only for an operation with any), and `options` gains `strikes`
[{attackId, cost, targets, disabled}], `guard` {cost, available} and `useItem` {cost, available}. The player's Health
change appears in `resources` and spent ammunition in `items`. Steps of a fight skip the quest engine: the
possession facts they change are evaluated when the fight is settled (P22.8).

Since P12.3-B.1 the scheduler can take a non-player activation's choice from someone other than its fixed tactic
([combat section 12](11-combat-system.md#12-legal-actions-and-ai-tactics)). An activation asked about writes one internal
`TACTIC_DECIDED` {encounterId, round, participantId, actorId?, source: `assisted` or `fallback`, candidateId?, reasonCode?,
notice?, detail?} before what it does, and the receipt's `combat` gains `tactics` {notice} only when a choice could not be
used: the public code of the first such activation, never the participant, the choice or the detail.

Since P12.3-B.2 a tactical command resolves with a runtime's choices when the owner sets `engine.combat.ai.tactics.enabled`,
which is off by default and which the packaged installation does not offer yet. The wait happens in the resolve step, after the
prepare transaction and before the commit, so no transaction or row lock is held; the operation keeps its mutation lease of
180 seconds. One choice waits at most 15 seconds and all the choices of one operation 30 (each at most 2 more for the
runtime's own end), and no setting allows more than 62 seconds in total. A cancellation during the wait ends the operation
`CANCELLED` and the late choice changes nothing, but the command's own request answers only once that wait is over. With the
setting off, or with no runtime configured, neither the event nor the receipt member is ever written.

Since P12.4-C.1 the pipeline announces every committed tactical step to a reply queue, after the commit and outside every
transaction. When the owner sets `engine.combat.ai.replies.enabled` (off by default), a speech or a declared action with a target
queues one reply of the addressed participant, and any step ends a reply still being written. A queue that fails is logged and
changes neither the operation nor its receipt.


### P11.5 terminal predicates

Any operation can end a fight ([ADR 0032](adr/0032-terminal-predicates-from-committed-state.md)). When committed state
satisfies a terminal predicate the operation moves to `OUTCOME_PENDING` and writes the public `ENCOUNTER_OUTCOME_PENDING`
{encounterId, round, outcome: `VICTORY` | `DEFEAT` | `ESCAPE` | `OBJECTIVE` | `PLAYER_SURRENDER` | `HOSTILE_SURRENDER` |
`AGREEMENT` | `STALEMATE`, objectiveId?, termsId?, roundCap?, objectives: [{objectiveId,
status: `pending` | `met` | `failed`}]}. That operation's receipt has `combat.outcome` {outcome, objectiveId, termsId?, objectives} and
no acting participant, action points or `options`. A retry replays the same receipt. Every later
tactical intention but `SETTLE_ENCOUNTER` is refused with `TURN_UNAVAILABLE` and exploration stays `MODE_ILLEGAL`, writing
nothing, until the player settles (below). A declared opening strike still waiting lapses with `ATTACKER_DOWN` or `ENCOUNTER_ENDED`.

### P11.5 social checks, negotiation and surrender

A social action may declare a check and a negotiation may declare terms ([ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md)).
One more tactical intention follows the same gates:

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `ANSWER_OFFER` | `offerId` (1..64) and `decision` (exactly `accept` or `decline`; anything else is `INVALID_COMMAND`) | The player's decision; `offerId` names the offer on the table; to accept, the terms' `cost` is left and, when it is above zero, actions are not prevented | `TURN_UNAVAILABLE`, `OFFER_UNAVAILABLE`, `ACTION_PREVENTED`, `ACTION_POINTS_INSUFFICIENT` |

`INTERACT` on an action that proposes terms also needs a recipient still standing (`TARGET_ILLEGAL`). After its
`INTERACTION_ATTEMPTED`, a declared check draws two d10 and writes the public `SOCIAL_CHECK_RESOLVED` {encounterId, round,
participantId, actorId?, actionId, targetId, dice, total, success, drawOrdinals} and the internal `SOCIAL_CHECK_CALCULATED`, which adds
the role, rank, difficulty, margin and whether it was strong. A negotiation then writes `NEGOTIATION_RESPONDED` {encounterId, round, participantId, actorId?,
actionId, response: `REFUSED` | `COUNTEROFFERED` | `OFFERED`, offerId?, termsId?, termsKind?, cost?}. Any response but a refusal stores
one offer and changes nothing else: no status, outcome or further cost. Words saying "I accept" commit as speech and change nothing.

The offer stands through speech and `SET_REACTION_POLICY`. Any other action or the end of the activation takes it off the table
with the public `OFFER_LAPSED` {encounterId, round, participantId, actorId?, offerId, termsId, reason: `ACTION_TAKEN` | `ACTIVATION_ENDED` |
`ENCOUNTER_ENDED`}. Declining writes `OFFER_ANSWERED` {…, offerId, termsId, termsKind, recipientId, decision: `DECLINED`} and stays at
the decision. Accepting passes through `RESOLVING`, pays the terms' `cost`, runs declared-action ticks when that cost is above zero,
and writes `OFFER_ANSWERED` with `decision: ACCEPTED`, `actionPoints` and `remainingActionPoints`. A tick that fells the player first
lapses the offer instead, and the fight ends with that fall. Then:

- `truce` stores the agreement and ends the fight as `AGREEMENT`, every participant still standing.
- `recipientSurrenders` writes `PARTICIPANT_SURRENDERED` {…, termsId} for the recipient. The fight ends as `HOSTILE_SURRENDER` when no
  hostile is left active and otherwise returns to the decision.
- `playerSurrenders` does the same for the player and ends the fight as `PLAYER_SURRENDER`, failing every objective.

A surrendered participant keeps its Health and holds no stance or effect; `EFFECTS_RESOLVED` lines say `HOLDER_SURRENDERED` or
`SOURCE_SURRENDERED`. It takes no activation and cannot be attacked or asked for terms, but can still be spoken to. The receipt's
`combat` gains `social` {actionId?, targetId?, total?, success?, response?, offerId?, termsId?, decision?} for an operation with a
declared check, a response or an answer, and `options` gains `offer` {offerId, actionId, recipientId, response, terms: {termsId, kind,
cost}, canAccept} while one stands. `options.actions[]` gains `check` {attribute, skill, rank} and `terms` {termsId, kind, cost} when
declared; neither a difficulty nor a counteroffer not yet made is listed. A retry replays the same receipt, with no second draw, cost
or effect.

### P11.5 Ready/equip and Assess

Two more tactical intentions follow the same gates ([ADR 0034](adr/0034-ready-equip-and-assess-in-a-fight.md)):

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `READY_ITEM` | `itemInstanceId` (UUID) and `change` (exactly `equip` or `unequip`; anything else is `INVALID_COMMAND`) | The player's decision; not prevented; `readyCost` points left; then the `EQUIP_ITEM` or `UNEQUIP_ITEM` rules: a held instance whose slot, tags, slot capacity and hands allow it, or one the player wears. A full slot is refused, never emptied for the player. A weapon whose hit applies an effect the fight did not freeze is refused | `TURN_UNAVAILABLE`, `ACTION_PREVENTED`, `ACTION_POINTS_INSUFFICIENT`, `ITEM_UNAVAILABLE`, `EQUIPMENT_ILLEGAL`, `EFFECT_UNSUPPORTED` |
| `ASSESS` | `targetId` (1..128) | The player's decision; not prevented; a different standing participant within `maxRangeEdges` range bands, and from another zone not in an obscured zone; `assessCost` points left | `TURN_UNAVAILABLE`, `ACTION_PREVENTED`, `TARGET_ILLEGAL`, `ACTION_POINTS_INSUFFICIENT` |

Both pass through `RESOLVING`, run declared-action ticks, lapse an offer on the table with `ACTION_TAKEN` and return to the
decision; a tick that fells the player first does neither, and the fight ends with that fall. Readying writes the equipment change
as the commit's item effect and the public `ITEM_READIED` {encounterId, round, participantId, actorId, itemInstanceId, definitionId,
change: `EQUIPPED` | `UNEQUIPPED`, slot, actionPoints, remainingActionPoints, guard, armor, attacks}: the player's own new Guard,
armor and attack IDs. Assessing draws two d10 and writes the public `ASSESSMENT_RESOLVED` {…, targetId, actionPoints,
remainingActionPoints, dice, total, success, drawOrdinals, revealed?}, where `revealed` {health, healthMax, guard, resistance, armor}
appears only on a success, and the internal `ASSESSMENT_CALCULATED`, which adds the role, its value, the difficulty (the target's
effective Resistance), the margin and whether it was strong. The receipt's `combat` gains `readied` {itemInstanceId, definitionId,
change, guard, armor, attacks} or `assessment` {targetId, total, success, revealed?} for such an operation, and `options` gains
`ready` {cost, available} and `assess` {cost, targets}. Neither takes world time. A retry replays the same receipt with no second
draw or equipment change.

### P11.5 Withdraw and the round cap

One more tactical intention follows the same gates ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)):

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `WITHDRAW` | `zoneId` (1..128) | The player's decision; neither movement nor actions prevented; a legal `MOVE_ZONE` destination (one unblocked edge, below its capacity) whose cheapest walk to an escape zone, over the current passages, is strictly shorter than from the player's zone; its price left: `withdrawCost`, or the edge's Move price when that is higher | `TURN_UNAVAILABLE`, `ACTION_PREVENTED`, `ZONE_UNAVAILABLE`, `ACTION_POINTS_INSUFFICIENT` |

A withdrawal passes through `RESOLVING`, runs declared-action ticks and lapses an offer with `ACTION_TAKEN`, like a move, but no
`leavesZone` reaction is considered for it. It writes the public `PARTICIPANT_WITHDREW` {encounterId, round, participantId, actorId,
from, to, actionPoints, remainingActionPoints}, which names no reaction, and draws nothing. It sets no standing: an escape zone it
reaches ends the fight through the terminal predicates, in their order, and a tick that fells the player first leaves it where it
was. The receipt's `options` gains `withdraw` [{zone, cost}]. It takes no world time, and a retry replays the same receipt.

When round `roundCap` ends with no other predicate holding, the fight moves from `ROUND_END` to `OUTCOME_PENDING` with the
template's declared `disengagement`: `ENCOUNTER_OUTCOME_PENDING` carries `outcome: STALEMATE` (default) or `ESCAPE`, and
`roundCap: true`; the receipt's `combat.outcome` repeats `roundCap`. No other verdict carries the member. Nothing changes any
participant's Health, standing, zone or effects at the cap; the last round's own end, with its ticks and seconds, comes first.

### P11.5 settlement and the return to narrative

The last tactical intention leaves the fight ([ADR 0036](adr/0036-explicit-settlement-and-the-return-to-narrative.md)):

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `SETTLE_ENCOUNTER` | `encounterId` (canonical UUID text) | Encounter mode; the campaign's active encounter is the one named, waits at `OUTCOME_PENDING` and is played by this player; when it ended inside a round (cursor still set), the clock can take `roundSeconds` | `MODE_ILLEGAL`, `TURN_UNAVAILABLE`, `ACTOR_UNAVAILABLE`, `TIME_ILLEGAL` |

It costs nothing, draws nothing and is never prevented. The verdict is decided again from the stored state. The operation writes
`SETTLED` and then `NARRATIVE_RESUME`, both with no cursor, adds `roundSeconds` once when the fight ended inside a round (no effect
phase runs for it), ends every combat effect and Guard stance still held, and writes the public `ENCOUNTER_SETTLED` {encounterId,
round, seconds, the verdict's outcome, objectiveId?, termsId?, roundCap?, objectives, participants: [{participantId, side, zone,
status}], effectsEnded: [{participantId, effectId, stacks}]}, attributed to the player. In the same commit the campaign returns to
`EXPLORATION` with no pending decision; nothing is refilled, moved or converted to an exploration condition, unless the player lost and the
pack says [how the story goes on](#p2212-d1-defeats). Since
P22.8 (written, not built and not run) the quests, the lives and the promises are looked at in this commit too, so its events and its
receipt may also carry theirs; without a readable pinned pack that waits for the next command. Since P13.6-C the same commit pays the
challenge the encounter's template names, once and only when the verdict earns it: a settlement under `challenge:<challengeSourceId>`, then
`EXPERIENCE_GAINED` and, when a level is reached, `LEVEL_GAINED`
([encounters section 9](12-encounters-and-progression.md#9-default-advancement-proposal)). A quest that ends in this commit adds its
experience to that one award. Content that is unavailable or declares no progression pays nothing and never blocks the settlement. The
receipt's `combat` shows `phase: NARRATIVE_RESUME`, the outcome, the final standings and `settlement` {seconds, effectsEnded},
with no `options`. Like every command it owes narration. A lost response is retried with the same request ID and replays the stored
receipt, writing nothing; a fresh request, and every other tactical intention, is then `MODE_ILLEGAL`. The campaign accepts exploration
commands and a new `ENGAGE` at once. The canonical commit refuses any plan that leaves encounter mode without such a settlement.

### P11.4 reactions, effects and abilities

Two more tactical intentions follow the same gates ([ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)):

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `COMBAT_USE_ABILITY` | `abilityId` (1..256) and `targetIds` (0..9 distinct participants, 1..128 each) | The player's decision; not prevented; a frozen ability its limit and cooldown allow, its Focus spendable and held; targets of its side, standing, in range and sight, none for a self ability; its points left | `TURN_UNAVAILABLE`, `ACTION_PREVENTED`, `ABILITY_UNAVAILABLE`, `RESOURCE_INSUFFICIENT`, `TARGET_ILLEGAL`, `ACTION_POINTS_INSUFFICIENT` |
| `SET_REACTION_POLICY` | `reactionId` (1..256), `mode` (`off`, `first`, `healthAtMost`, `focusAtLeast`) and, only for a predicate, `value` (1..100 percent or 1..99 Focus) | At `ENTERING` or the player's decision; a reaction of the player's frozen profile, `brace` included. A mode and value that do not fit are `INVALID_COMMAND` | `TURN_UNAVAILABLE`, `REACTION_UNAVAILABLE` |

An active effect can also refuse the P11.2 and P11.3 actions: `MOVE_ZONE` while movement or actions are prevented, `STRIKE`, `GUARD`, `INTERACT` and `COMBAT_USE_ITEM` while actions are (`ACTION_PREVENTED`). Speech and `END_ACTIVATION` stay legal, so a prevented player is never stuck. An ability writes `COMBAT_ABILITY_USED` {…, abilityId, actionPoints, remainingActionPoints, focus, targets}. A policy writes `REACTION_POLICY_SET` {…, reactionId, policy}, costs nothing and passes through no other phase.

A reaction writes `REACTION_RESOLVED` {…, reactionId, trigger, kind, provokedBy, targetId?}, and a counter's `STRIKE_RESOLVED` carries `reaction: true` and no remaining points. Effects write one public `EFFECTS_RESOLVED` {encounterId, round, phase, lines} per flush, whose lines are `APPLIED` {holderId, effectId, outcome, sourceId?, instanceId?, stacks?}, `TICK` {holderId, effectId, instanceId, phase, triggerKey, damage or healed, healthAfter for the player}, `ENDED` {holderId, effectId, instanceId, reason}, `DAMAGE` and `HEAL` of an ability {abilityId, sourceId, holderId, dice, drawOrdinals, damage or healed, healthAfter for the player}, `REACTION_SKIPPED` of the player's own reaction {holderId, reactionId, reason} and `BOUNDED` {phase}, and one internal `EFFECTS_CALCULATED` with absorption and Health before and after. `STRIKE_LAPSED` {…, targetId, attackId, reason} records a paid attempt whose target fell to a pre-roll tick. `OPENING_STRIKE_LAPSED` gains the reason `PREVENTED`. The player's Focus change appears in `resources`. The receipt's `combat.options` gains `abilities` [{abilityId, cost, focus, targets, maxTargets, disabled}], `reactions` [{reactionId, policy}] and `reactionsLeft`, and a participant holding effects lists `effects` [{effectId, stacks}]. Plans now allow 256 events.

### P15.4-B creative drafts

One more tactical intention executes a player's draft ([ADR 0053](adr/0053-drafts-execute-only-through-an-explicit-fight-command-that-previews-again.md)). It is the only command that executes one; a preview never does.

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `COMBAT_USE_DRAFT` | `draft` {`label` (1..80), `targets` (`self`, `ally`, `hostile`), `maxTargets`, `range`, 1..4 `steps` {`kind` (`damage`, `heal`, `apply`, `remove`), `diceCount`, `diceSides`, `flat`, `penetration`, `toSelf`, optional `attribute` (1..32) and `effectId` (1..256)}}, numbers within ±999, and `targetIds` (0..9 distinct participants, 1..128 each). No cost, cooldown or limit field exists | The fight's pack declares a creative profile; the draft, previewed again now, fits it; the profile's prerequisites are learned; then the ability rules on the candidate: the player's decision, not prevented, its cooldown counted from the player's last draft, its derived Focus held, its targets, its points | `MODE_ILLEGAL`, `ABILITY_UNAVAILABLE`, `EFFECT_UNSUPPORTED`, `PREREQUISITE_UNMET`, `TURN_UNAVAILABLE`, `ACTION_PREVENTED`, `RESOURCE_INSUFFICIENT`, `TARGET_ILLEGAL`, `ACTION_POINTS_INSUFFICIENT` |

The draft's own problems are checked first, because a draft outside its profile is refused at every turn. Admission and the canonical commit each preview the draft again under the campaign lock, and the resolver hands the same candidate to the scheduler, which resolves it like a frozen ability under the reserved ID `#draft`: `COMBAT_ABILITY_USED` {…, abilityId `#draft`, actionPoints, remainingActionPoints, focus, targets} and the usual effect lines. The receipt gains `draft` {abilityId, actionPoints, focus, cooldownRounds}, the costs the engine derived. Using a draft learns nothing, and `COMBAT_USE_ABILITY` never finds `#draft`. A lost response replays the receipt like every command.

One exploration intention saves a draft as a learned recipe. It executes and spends nothing.

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `LEARN_DRAFT` | `recipeId` (`[a-z][a-z0-9-]{0,31}`) and `draft`, with exactly the form and bounds of `COMBAT_USE_DRAFT`'s. No version, cost or cooldown field exists | Exploration mode; the player's vocabulary pack declares a creative profile; the draft, previewed again now, fits it; the profile's prerequisites are learned; a new recipe ID leaves the player at most 8, and the recipe has fewer than 99 versions | `MODE_ILLEGAL`, `ABILITY_UNAVAILABLE`, `EFFECT_UNSUPPORTED`, `PREREQUISITE_UNMET` |

Admission and the canonical commit each preview the draft again under the campaign lock; Focus does not block a learning. The commit writes the public `RECIPE_LEARNED` {actorId, recipeId, version, abilityId, actionPoints, focus, cooldownRounds}, without the label, and one immutable `learned_recipe` row (V35) that cites it. The receipt gains `recipe` {recipeId, version, abilityId, complexity, actionPoints, focus, cooldownRounds}. From the next `ENGAGE` on, the latest version of each recipe that still fits the fight pack's profile, and whose prerequisites are learned, is a frozen ability `#recipe:<recipeId>`: `COMBAT_USE_ABILITY` uses it and `combat.options.abilities` lists it.

### P13.6-D advancement choices

One exploration intention spends the points a level granted. It names the choice alone; the cost, the value reached and the points left are the engine's.

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `ADVANCE_CHARACTER` | `kind` (`skill`, `attribute` or `ability`) and `id` (1..256: a canonical skill or ability ID, or an attribute's key). No cost, amount or point field exists | Exploration mode; the pack that declares the player's creation profile declares `progression`; the choice is one of that pack's skills, one of the player's attributes or an ability the profile lists; it is under its limit and not already learned; an ability's prerequisites are held; enough points are waiting | `MODE_ILLEGAL`, `ADVANCEMENT_UNAVAILABLE`, `PREREQUISITE_UNMET` |

Admission and the canonical commit each decide the choice again over the stored record under the campaign lock ([encounters section 9](12-encounters-and-progression.md#9-default-advancement-proposal)). The commit writes the public `CHARACTER_ADVANCED` {actorId, kind (`SKILL`, `ATTRIBUTE` or `ABILITY`), id, from, to, trainingCost, attributeCost}, the record with one value a step higher and the points spent, and for an ability one `learned_ability` row at rank 1. It takes no world time, draws nothing and changes no pool. It runs no quest step: a purchase changes no fact a quest reads, and one commit carries one advancement change, so a quest that is already complete ends with the next command. The receipt's `advancement` has `gained` 0, an unchanged level and one entry in `changes` {kind, id, from, to}. A lost response replays the receipt; a second choice sent for the same revision is stale.

### P13.6-E claimed loot

One exploration intention takes what a defeated opponent left. It names the fight and the lot alone; what the lot holds is the engine's.

| Intention | Payload | Legal when | Refusal |
| --- | --- | --- | --- |
| `CLAIM_LOOT` | `encounterId` (UUID) and `lotId` (1..64, the ID the pack gives the lot). No item, quantity or recipient field exists | Exploration mode; that fight is settled and took place at the player's current location; the player neither fell nor surrendered in it; the lot's holder was left defeated; no fight of the same template already gave this lot away; a later fight of the template did not leave it again; the item is pinned | `MODE_ILLEGAL`, `LOOT_UNAVAILABLE` |

`LOOT_UNAVAILABLE` never says which condition failed, so it reveals no fight or holder. The commit writes one settlement under `loot:<encounterId>:<lotId>` {encounterId, lotId, fromParticipantId, unequipped, items}, one `item_creation` row citing it and one public `ITEM_CREATED`, and puts the units in the player's inventory, never in a slot. It takes no world time and draws nothing. The quest step follows as after any exploration command, so an objective that asks for the item can end in the same commit. The receipt lists the units in `items` with kind `CREATED`. A lost response replays the receipt; a fresh request for the same lot is refused.

### P10.3 quest intentions

Three more exploration intentions name one quest by its stable identity and nothing else. Status,
outcome, objective and reward are never payload fields; the engine derives every other quest transition
from committed facts after the command's own effects.

| Type | Exact payload | Rule (category `QUEST_UNAVAILABLE` on failure) |
| --- | --- | --- |
| `ACCEPT_QUEST` | `questId` (1..256 characters) | The pinned, non-hidden quest is `available` |
| `SUSPEND_QUEST` | `questId` | The quest is `active` |
| `RESUME_QUEST` | `questId` | The quest is `suspended`; its predicates are evaluated in the same commit |

A quest without a stored row is read at its pack-declared initial status, so an undiscovered quest, a
hidden background quest and an unknown identity are indistinguishable. The commit repeats the rule
under the campaign lock. Movement, every item command and ability use also run the quest engine over
the facts they produce, so reaching a place or obtaining an item can finish an objective, end a quest
and settle its reward in the same commit ([ADR 0025](adr/0025-quest-lifecycle-objective-predicates-and-one-time-rewards.md)).
Since P22.8 plain words and the settlement of a fight run it too ([below](#p228-conditions-over-the-social-world)).
Receipts gain a `quests` list of public transitions (`DISCOVERED`, `ACCEPTED`, `SUSPENDED`, `RESUMED`,
`OBJECTIVE`, `COMPLETED`, `FAILED`, each with `questId`, plus `objectiveId` or `outcomeId`) only when
one happened; reward units appear as `CREATED` item lines. Since P13.6-C an ending also pays its milestone experience and the
challenge it shares with a fight. All endings of one commit make one award, stated after the quest events and shown in the
receipt's `advancement` block.

### P22.5-C promises

Decision: [ADR 0079](adr/0079-a-promise-ends-by-what-the-engine-sees.md). Written, not built and not run.

| Type | Exact payload | Rules, in order; the first failure wins |
| --- | --- | --- |
| `SPEAK` with `promise` | `text` of at most 500 UTF-16 units and `promise` {`kept`: `word`, `return` or `quest`; `questId` (1..256) for `quest` only; optional `dueInSeconds`, 60..2,592,000}, never beside `topicId` | The time fits the world clock (`TIME_ILLEGAL`); the quest is pinned, not hidden, known and not ended (`QUEST_UNAVAILABLE`); the player owes fewer than 8 open promises, fewer than 3 to this person, no other `return` to them and no other promise to them about the same quest, and a `return` is not promised to a companion (`PREREQUISITE_UNMET`) |
| `KEEP_PROMISE` | `commitmentId` | An open `PROMISE` the player owes on their word, or a [debt](#p2212-d2-debts), whose time is not over (`PREREQUISITE_UNMET`); the other person is perceived here (`ACTOR_UNAVAILABLE`); for a debt, the player holds its units and does not wear them (`RESOURCE_INSUFFICIENT`) |
| `RELEASE_PROMISE` | `commitmentId` | An open `PROMISE` between the player and somebody, in time when the player owes it, and no debt (`PREREQUISITE_UNMET`); the other person is perceived here (`ACTOR_UNAVAILABLE`) |

None of them takes world time. A promise becomes one open `actor_commitment` of the player to the person, `quoted`, `PARTIES`, with the
exact words in the campaign's language. Its `subject_ref` is what keeps it: `actor:<person>` for `return`, `definition:<quest>` for
`quest`, none for `word`. A commitment with any other subject counts as given on the character's word, except a
[meeting](#p2210-d-meetings) and a [debt](#p2212-d2-debts).

After its own effects, its quests and its time, every exploration command settles the open promises the player owes, in the order they
were made. Out of time is `BROKEN` first. Then a `return` is `FULFILLED` by speech to that person, when the player has moved since the
promise was made, and a `quest` becomes `FULFILLED` or `BROKEN` with the quest. The settlement of a fight does the same (P22.8). Other
tactical commands and reads settle nothing, and what somebody else owes is never settled.

| Event (public, v1) | Payload beside `actorId`, `debtorActorId` and `creditorActorId` |
| --- | --- |
| `PROMISE_MADE` | `basis` (`word`, `return`, `quest`) and, with a time, `dueWorldTime`. The words are in the `SPEECH_DELIVERED` of the same command. For the `basis` `meeting` (P22.10-D) also `fromWorldTime`, `statement` and `locale`, because nobody said them. For `debt` (P22.12-D2) `definitionId`, `quantity`, `statement` and `locale` |
| `PROMISE_KEPT` | `statement`, `locale`, `basis` (since P22.10-D also `meeting`, since P22.12-D2 also `debt`, then with `definitionId` and `quantity`) |
| `PROMISE_BROKEN` | `statement`, `locale`, `cause` (`late`, `failed`, and since P22.10-D `missed`) |
| `PROMISE_RELEASED` | `statement`, `locale`, and since P22.10-D the `cause` `absent` when the person could not come to a meeting, or `together` when they travelled with the player already, and since P22.12-D2 `gone` when a debt ran out and nobody was there to be paid |

### P22.7-D romance

Decision: [ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md). Written, not built and not run.

| Type | Exact payload | Rules, in order; the first failure wins |
| --- | --- | --- |
| `ASK_ROMANCE` | `personActorId`, `step` (`interested`, `courting`, `together`, `committed`) | The person is somebody else and perceived here (`ACTOR_UNAVAILABLE`); the pack gives them romance rules, they are neither captive nor dead, the player has romance turned on, and `step` is the next one, not beyond the last the player allows, not refused for good and not answered "not yet" on this world day (`PREREQUISITE_UNMET`) |
| `END_ROMANCE` | `personActorId` | Romance is turned on and, as far as the player knows, something is going on with that person, wherever they are (`PREREQUISITE_UNMET`) |

Neither takes world time or moves a value of the bond. The player's setting is read again at commit under the campaign lock. The answer is an
effect and never a refusal of the command. Of several reasons the first counts: the person does not go that far (`no`); there is somebody else
and one of the two people wants to be the only one (`exclusive`); the bond is strained (`strained`); a stage of the bond is missing (`story`);
the value is too low (`bond`); too few days have passed since the last step, or seven since an ending (`time`).

| Event (public, v1) | Payload beside `actorId` and `counterpartyActorId` |
| --- | --- |
| `ROMANCE_ANSWERED` | `step`, `answer` (`yes`, `not-yet`, `no`) and, with `not-yet`, `reason` |
| `ROMANCE_ENDED` | `step`, what the two were to each other, and `present`, whether the person was there |

### P22.8 conditions over the social world

Decision: [ADR 0086](adr/0086-conditions-read-the-social-world.md). Written, not built and not run.

Quests, topics, rumors and lives can wait for what happened between people and for how a fight ended ([atoms](09-adventure-packs.md#7-bounded-expressions-and-effects)).
Two commands are therefore looked at that were not before: `SPEAK` without a topic or a promise, and `SETTLE_ENCOUNTER`. Neither needs
the pinned pack to be legal; when it cannot be read, nothing that waits is looked at.

| Counts with the command itself | Counts from the next command |
| --- | --- |
| The person addressed was met and spoken with | People seen on arrival |
| Facts and rumors told, the stage begun, the promise made | The value of a bond, and who travels along because of it |
| The verdict of the fight settled | How a promise ended, and the clocks of factions |
| What an activity finds out (P22.12-C) | What the player sees become of somebody |

The left column is known before the events of the command are fixed; the right one follows from them. No payload, event or refusal is new.

### P22.10-B dated events

Decision: [ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md). Written, not built and not run.

After its own effects and before its quests, every command outside a fight, and the settlement of one, tells what the pack's calendar
wrote on the time that has passed: one public event `DATED_EVENT` for each dated event whose moment is reached and that this campaign has not
told, oldest first, at most eight. The others follow with the next command. An event the author marks `never` writes nothing.

The order of a command is therefore: its own effects, dated events, quests, lives, promises that end. The condition `happened` reads the
clock after the command, so a quest that waits for the event can open in the same command, right after it is told.

### P22.10-C activities

Decision: [ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md). Written, not built and not run.

`DO_ACTIVITY` {`activityId`} does one activity of the pinned content. The gate asks in this order, and the first answer that fails is the
refusal:

1. it exists, belongs to the player's place and its condition holds (`ACTIVITY_UNAVAILABLE`, one answer for all three);
2. the engine can carry out what comes of it (`EFFECT_UNSUPPORTED`);
3. it can begin at this hour and on this day, and its limit is not reached (`ACTIVITY_CLOSED`);
4. the player can pay its costs and holds, unworn, the items it uses up (`RESOURCE_INSUFFICIENT`);
5. its duration fits the clock (`TIME_ILLEGAL`).

The commit writes `ACTIVITY_DONE`, one `RESOURCE_SPENT` for each cost, one `ITEM_SPENT` for each kind of item, then the events of its effects,
and moves the clock by the authored minutes. After that it goes on like every command: dated events, quests, lives, promises that end.
Quests and lives count this time already. Since P22.11-A a [moment](#p2211-a-moments) may pass before the quests, and one may begin last.

**An attempt, since P22.12-A** ([ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md); written, not built, not run), is an activity
with a check. The gate works out its figures from committed rows: the effective attribute, the rank of the skill and the circumstances whose
conditions hold. In step 2 it also refuses a character of another vocabulary and a setback the engine cannot carry out
(`EFFECT_UNSUPPORTED`), and after step 3 an attempt that no dice could bring off (`PREREQUISITE_UNMET`). The resolver gets the same figures under the
locks of the command. It draws two ten-sided dice, ordinals 0 and 1, before anything else draws; a certain attempt draws none. Costs and items
are paid either way. After a success the effects of the activity follow, after a failure those of `setback`.

`ACTIVITY_DONE` then also has `attempt` (`success`, `difficulty`, `score`, `attributeKey`, `attribute`, `skillId`, `rank`, `circumstances`, `bonus`,
`percent`, `dice`, `drawOrdinals`), `result` and `resultLocale`, the author's words for how it went. The receipt shows `success`, `dice`, `bonus` and
`score`. The statement for the narrator says whether the attempt succeeds and repeats those words, without a figure. The condition
`succeeded` reads the event, and counts the command that makes it true.

**What an activity finds out, since P22.12-C** ([ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md); written, not built, not
run). Directly after `ACTIVITY_DONE` comes one `FACT_LEARNED` {`actorId`, `statement`, `locale`} for each fact of `reveals` that is new to the
player, in the author's order, and none after a failed attempt. There is no `informantActorId`; the belief is `KNOWS` and `OBSERVED`. A fact the
player knows, one the world corrected and one that has not happened yet are left out, so an activity that has nothing left to find is still
done. The statement for the narrator is `<name> finds out: "<the author's words>"`. Quests count what was learned with the same command.

### P22.10-D meetings

Decision: [ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md). Written, not built and not run.

`ARRANGE_MEETING` {`personActorId`, `locationId`, `day`, `partOfDay`} asks a person to meet the player at a place, in the part of the day that
begins on that day of the campaign. The person must be perceived here (`ACTOR_UNAVAILABLE`). Everything else is one refusal,
`MEETING_UNAVAILABLE`:

- the person is free, does not travel along, and their definition names this place in `meetings`;
- that part of the day suits the author's hours, begins later than now and at most seven days ahead, and ends within the clock;
- the player has no open meeting with this person, fewer than three in all, and room for one more promise.

Then the author's condition is the answer, read under the same locks. Neither answer takes world time. A yes writes `PROMISE_MADE` and one open
`actor_commitment` of the player to the person: subject `location:<place>`, `from_world_time`, `due_world_time`, `PARTIES`, not `quoted`. A no
writes `MEETING_DECLINED` {`actorId`, `counterpartyActorId`, `statement`, `locale`} and nothing else. `statement` holds the place and the hours in
the campaign's language. The receipt names `personActorId`.

Every later command settles the meeting with the other promises:

| What the command does | End |
| --- | --- |
| It leaves the player at the place, not before the beginning, and the player arrived or was there not after the end | `FULFILLED`, `PROMISE_KEPT` with `basis` `meeting` |
| The same, but the person is not `ACTIVE` | `RELEASED`, `PROMISE_RELEASED` with `cause` `absent` |
| It ends after the meeting without that | `BROKEN`, `PROMISE_BROKEN` with `cause` `missed` |
| The same, but the person was a companion of the player before the command | `RELEASED`, `PROMISE_RELEASED` with `cause` `together` |

`RELEASE_PROMISE` calls a meeting off, face to face; `KEEP_PROMISE` refuses it. After the commit, people with a schedule are placed: whoever has
an open or kept meeting that lasts at that moment is at its place, everybody else where the schedule says. A companion stays where it is, except
that it comes to the place of a meeting this very command kept.

### P22.11-A moments

Decision: [ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md). Written, not built and not run.

`CHOOSE_MOMENT` {`momentId`, `choiceId`} answers the open moment. The gate asks in this order:

1. the moment is the one that is open, it has that choice, and the condition of the choice holds (`MOMENT_UNAVAILABLE`, one answer for all);
2. the engine can carry out what comes of it (`EFFECT_UNSUPPORTED`);
3. the player can pay its costs and holds, unworn, the items it uses up (`RESOURCE_INSUFFICIENT`).

The receipt names `momentId` and `choiceId`.

Every command that evaluates quests, which is every one outside a fight except `ADVANCE_CHARACTER`, and the settlement of a fight, looks at the
moments at two points. The order of a command is therefore: its own effects, dated events, **the open moment passes**, quests, lives, once
more the open moment (somebody it needs may just have left), promises that end, **one moment begins**.

| The open moment passes when, after the command, | |
| --- | --- |
| the campaign is in a fight | the player is at another place than where it began |
| its parts of the day or weekdays are over | somebody of `with` is not at the place, or their life changed with this command |
| it is the `exchanges`-th command after the one it began with, not counting `ADVANCE_CHARACTER` | |

With an offer left it is only over for this day. After the last one it is over for good, with `otherwise` as its choice. Where people are is
reckoned as the commit will place them: a companion goes along, a meeting comes before the schedule. Whether the command itself makes somebody
a companion, or ends that, is only known at commit. An open moment then takes them as they were, and none begins with them unless they are at
the place in both cases.

A moment begins only when none is open, at the end of a command that leaves the player outside a fight. It is not the one that ended with
the same command, it has an offer left, and it did not begin or end earlier on the same day. A moment without choices is over as soon as it is
told, and counts as such from the next command.

| Event (public, v1) | Payload beside `actorId`, `momentId`, `name` and `locale` |
| --- | --- |
| `MOMENT_BEGAN` | `statement`, `statementLocale` (the opening), `offer` from 1, `open` (whether a choice is asked for), `turn`, `day`, `placeId`, and since P22.11-B `withActorIds`, the people it is about |
| `MOMENT_ENDED` | `over` (for good or only for now), `day`; when it is over `choiceId`; after a choice `choice` (its words); `statement` and `statementLocale` when the author wrote what follows; since P22.11-B, only after a choice, `withActorIds`, those of its people who are there |
| `ENDING_REACHED` (P22.11-C) | `route`, the canonical ID of the route it closes; `statement` and `statementLocale` (the epilogue); `day` |

The state is read from these events under the locks of the command. A retried command answers from its receipt, so it neither begins nor ends
a moment again; three unique indexes (V53) refuse a second beginning in one revision, a second telling of one offer and a second end.

**An ending, since P22.11-C** ([ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md); written, not built, not run), is a
moment without choices that has an epilogue. `ENDING_REACHED` directly follows its `MOMENT_BEGAN`, as the last event of the command. A moment
whose route has ended is not a candidate any more, also when the pinned content no longer has the ending that closed it, and a fourth unique
index (V55) refuses a second ending of one route. Without room for both events the ending waits for the next command. No command is refused
because of an ending. A decision and the ending that waits for it can come with the same command: the answer, then the ending.

**Who is told, since P22.11-B** (written, not built, not run). While a moment waits, [the list of
actions](13-api-and-ui.md#p088-exploration-actions) holds its opening, the choices the gate admits and the number of commands left. The
narrator has the fact `scene.moment`: the name, and the choices that depend on no condition. A choice with one is not named, because only
the gate says whether the player is offered it. When the author wrote a `brief`, `scene.moment.brief` follows, also in the commit that tells
a moment without choices or that answers one. When the answer lets another moment begin with the same command, both facts are about the new
one. The instruction has the narrator bring the telling up to the decision and leave it open. A person who answers for themselves has
`scene.moment` without the brief; the words that let a moment begin are answered by the narrator, who tells its beginning. Whoever the
moment is about and is there remembers the choice (`CHOICE`), or a moment that only told something (`SCENE`), and whoever stands by has seen
it. A moment that names nobody in `with`, and one that passes, leave no memory.

### P22.12-B contests

Decision: [ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md). Written, not built and not run.

`CONTEST_STEP` {`personActorId`, `contestId`, `stepId`} takes one step in a contest that the pack gives a person. `contestId` is the person's own
name for it, and `stepId` one of its approaches or wants. The gate asks in this order:

1. the person is somebody else and perceived here (`ACTOR_UNAVAILABLE`);
2. the contest is open and offers this step (`CONTEST_UNAVAILABLE`, one answer for all). The person is `ACTIVE`; the player's character uses the
   vocabulary of the contest; it was not won, and not lost fewer than `againAfterDays` calendar days ago; its condition and that of the approach
   hold; the player knows the fact of a want and has not given it in this round;
3. the engine can carry out what comes of either end (`EFFECT_UNSUPPORTED`);
4. some pair of dice would bring the approach off (`PREREQUISITE_UNMET`).

The resolver gets the same figures under the locks of the command. For an approach it draws two ten-sided dice, ordinals 0 and 1, before
anything else draws, also when every pair would succeed; a want draws none.

| Step | Progress | Strain |
| --- | --- | --- |
| A success | 1, or 2 when the total beats the score by six or more | 0 |
| A failure | 0 | 1 |
| An approach that offends now | as above | 1 more, unless this step wins |
| A want | 1 | 0 |

Progress 4 wins, else strain 3 loses. Winning runs `effects`, losing runs `setback`. A step takes no world time.

The public event `CONTEST_STEP` (v1) has `actorId`, `counterpartyActorId`, `contestId` (`<definition of the person>/<own name>`), `name` and `locale`,
`stepId`, `statement` and `statementLocale` (the words of the step), `round` from 1, `day`, `gained`, `pressed`, `goal` and `pressure` (after the
step), for an approach `attempt` as in [an activity](#p2210-c-activities), `offence` and `offenceLocale` when it offends, and on the step that
decides `result` (`won` or `lost`), `outcome` and `outcomeLocale`. These events are the only record of a contest: the last ones say its round,
where it stands, which wants were given and whether it is over. A unique index (V56) refuses the same standing twice in a round. A retried command
answers from its receipt, which has `attempt` and `contest` (`gained`, `pressed`, `goal`, `goalMax`, `pressure`, `pressureMax`, `result`, `againAfterDays`)
and names `personActorId`.

The narrator is told what was tried, whether it helped or helped a lot, why it offended, and either how the contest ended or that nothing is
decided, without a figure. The instruction has it let the person give in or refuse for good only when the statement says so. The person
remembers a step as talk (`TALK`) and the one that decides as `CONTEST`; whoever stands by has seen it. The condition `contest` and the cause
`contest-ended` count with the command that decides.

### P22.12-D1 defeats

Decision: [ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md). Written, not built and not run.

An encounter of the pinned pack may list how the story goes on when the player loses or surrenders ([format](09-adventure-packs.md)). `ENGAGE` takes
the first way whose condition holds under the locks of the command, a companion who carries the character out being at the place, and names it
in `ENCOUNTER_STARTED` as `defeatId`. `defeatRisks` [{definitionId, quantity}] lists what the way could take then: the units held and not worn, at
most those the author wrote, without items of which there are none. No command payload is new, and nothing is refused because of it. A
prepared fight reads the ways of the template its plan names.

`SETTLE_ENCOUNTER` reads both back from that event. With the verdict `defeat` or `playerSurrender` it then writes, after `ENCOUNTER_SETTLED` and in
this order:

| Event (v1, `PUBLIC`) | Payload | Written |
| --- | --- | --- |
| `DEFEAT_SUFFERED` | `actorId`, `encounterId`, `defeatId`, `statement` and `locale` (the author's words), `seconds`, and `byActorId`, who carried the character out | Always |
| `ITEM_TAKEN` | `actorId`, `definitionId`, `quantity` | For each kind of item of which something was taken |
| `RESOURCE_RECOVERED` | `actorId`, `resourceKey`, `amount`, `before`, `after` | When the way leaves more Health than the character has |
| `ACTOR_MOVED` | `actorId`, `from`, `to`, `cause` `defeat` | When the way leads to another place |

Nothing here can fail. The time is cut to what one command and the clock still take; units are taken from what is held and not worn, largest
stacks first, as many as there are and no more than `defeatRisks` says; Health is raised to the author's number or to the maximum of the pool, never lowered. The receipt shows the
time, the place as `destinationId`, the change of Health and one line of the kind `LOST` for each item. Then dated events, quests, lives and
promises follow as after any command, at the place the character came to, which counts as visited.

What the deeds of the fight mean to somebody, and who remembers it, is decided by who stood at the place of the fight. Everything after
`ACTOR_MOVED` belongs to the new place. Who carried the character out remembers `DEFEAT_SUFFERED` as `FIGHT`; without anybody it is nobody's memory.

When the pinned pack cannot be read, or the fight began before this step, no way is known: the settlement is as described [above](#p115-settlement-and-the-return-to-narrative).

### P22.12-D2 debts

Decision: [ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md). Written, not built and not run.

A way of `defeats` may leave the player's character owing somebody units of one item. `ENGAGE` takes such a way only while the debt is possible:
the person is `ACTIVE`, the clock has time left, and the player owes fewer than 8 open promises, fewer than 3 to this person and none of them
about the same item. `ENCOUNTER_STARTED` names the way as before and nothing about the debt.

`SETTLE_ENCOUNTER` asks the same again. If it still holds, it writes one more event after those of the [defeat](#p2212-d1-defeats), at the place the
character came to: `PROMISE_MADE` with the `basis` `debt`, `definitionId`, `quantity`, `dueWorldTime`, `statement` (what has to be done, in the language
of the playthrough) and `locale`. It opens one `actor_commitment` of the player to the person, not `quoted`, `PARTIES`, with the subject
`definition:<item>`. The person is a participant of the command wherever they are. The time to pay begins after the time the way passes.
If it does not hold any more, nothing is owed and nothing is said about it.

`KEEP_PROMISE` pays it: the units go from the player's unworn stacks, largest first and at most sixteen of them, to the person, and the receipt has one
line of the kind `GIVEN`. The event is `PROMISE_KEPT` with the `basis` `debt`. There is no part payment, and `RELEASE_PROMISE` is refused. Neither the
page nor typed words can make a debt: `SPEAK` refuses the way `debt`.

A debt that runs out is `PROMISE_BROKEN` with the cause `late`. If the person is not `ACTIVE` then, it is `PROMISE_RELEASED` with the cause `gone`. The
bond causes `promise-kept` and `promise-broken` and the condition `promise` read a debt like every other promise.

### P22.6-A lives

Decision: [ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md). Written, not built and not run.

After its quests, every command outside a fight, and since P22.8 the settlement of one, lets the changes happen
that the pack declares for its people and that are now due. For each person it takes the first one in the author's order whose
condition holds, that has not happened and that changes the status; one command changes at most 16 people, and the others follow with
the next one. The conditions read the places visited, the quests as this command leaves them, belongings and the time after the
command; a faction clock reads as it was before.

Each change writes one `LIFE_CHANGED` event. When the player perceives the person at the place the command leaves the player in, the
event is public, and the player gets the claim of the pack fact and a `KNOWS`, `OBSERVED` belief. Otherwise it is internal and
teaches nothing. The commit stores the change and the new status and place before any other rule of the world runs.

Somebody away or dead is in no place, so every command aimed at them is refused as for anybody who is not here
(`ACTOR_UNAVAILABLE`). A captive can be addressed and given things, and `TRADE_ITEMS` with them is `TRADE_REFUSED`.

### P07.4 local action execution

`CommandExecutionService` turns one registered intention into one canonical commit in the
caller's thread. There is no network client or background worker on this path, no inference except the optional
non-player choices of a fight ([P12.3-B.2](#p113-attacks-guard-and-items), off by default), and no payload is stored: a matching retry replays the stored status and receipt and never
resumes or re-executes an earlier attempt. Every step is its own bounded transaction:

1. **Admission** (P07.1–P07.3) journals `ACCEPTED` and grants the mutation lease atomically.
2. **Prepare** locks campaign then journal, moves the operation `ACCEPTED → PLANNING →
   VALIDATING`, re-runs `CommandSemantics` and `CommandRules` on current rows and reads a
   detached snapshot (player location and row version, attributes, skills, every
   participant's pools and origin vocabulary). A rule failure commits `REJECTED` and
   releases the lease.
3. **Calculate** with `LocalActionResolver`, a pure function of intention, snapshot, pinned
   catalog and draws. Each die reserves one durable draw (`RandomDrawService`, one
   committed transaction per ordinal) in evaluation order starting at ordinal 0.
4. **Commit** through `CanonicalCommitService`, which rechecks revision, lease, typed
   evidence, semantics, rules and attribution, then writes every effect, events, receipt,
   outbox intents and query-epoch bumps, and releases the lease.

After durable admission a failure is never reported as "nothing happened": a rule failure at
commit records `REJECTED`, any other failure `FAILED_BEFORE_COMMIT`, and the lease is
released; if even that bookkeeping fails, lease expiry plus admission cleanup or startup
reconciliation fail the operation. Draws reserved before a failure remain bound to that
operation, never reused by another one and never re-rolled for it.

| Intention | Effects | World time | Events (all v1) |
| --- | --- | --- | --- |
| `MOVE` | Typed `Placement` of the player at the destination, guarded by its actor row version | The authored `minutes` of the link (0 when it declares none) | `ACTOR_MOVED` {actorId, from, to, seconds} |
| `WAIT` | None | Exactly the requested seconds | `TIME_PASSED` {seconds} |
| `SPEAK` | None on the world. When the player does not know the recipient's name yet, the player learns it from them: one claim and one belief (P22.4-B, [ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md)). With a topic, the player learns each of its facts that is new to them: a belief, and the claim when the campaign does not hold it yet (P22.5-A, [ADR 0077](adr/0077-a-question-teaches-facts-the-author-wrote.md)). With a topic about rumors, the player hears up to four that this person has heard: one belief `RUMORED` each (P22.5-B, [ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md)) | 0 s | `SPEECH_DELIVERED` {speakerActorId, recipientActorId, text}, then `NAME_LEARNED` {actorId, personActorId, knownAs, name} in the first case and, with `informantActorId` too, for each new name the topic gives (P22.5-B.2), then one `FACT_LEARNED` {actorId, informantActorId, statement, locale} for each fact, or one `RUMOR_HEARD` with the same fields for each rumor. With a promise, `PROMISE_MADE` instead of the last two ([below](#p225-c-promises)). With a topic that begins a stage of a bond, `BOND_DEEPENED` {actorId, counterpartyActorId, stageId, name, locale} last (P22.7-B, [ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)) |
| `USE_ABILITY` | Exact cost payment, then the effect program | 0 s | `ABILITY_USED`, one `RESOURCE_SPENT` per nonzero cost, one `EFFECT_RESOLVED` per executed resource node, one `ITEM_CREATED` per recipient of a `createItem` node |
| `USE_ITEM` | One unit used up when the contract consumes, then the effect program | 0 s | `ITEM_USED`, then `EFFECT_RESOLVED` / `ITEM_CREATED` as above |
| `DO_ACTIVITY` | Exact payment of costs and items, then the effect program (P22.10-C), after a failed attempt the one of its setback (P22.12-A). Unless it failed, the player learns each fact it finds out that is new to them (P22.12-C) | The authored `minutes` | `ACTIVITY_DONE`, one `FACT_LEARNED` per new fact, one `RESOURCE_SPENT` per cost, one `ITEM_SPENT` per kind of item, then as above |
| `ARRANGE_MEETING` | One open promise, or nothing after a no (P22.10-D) | 0 s | `PROMISE_MADE` or `MEETING_DECLINED` |
| `CHOOSE_MOMENT` | The open moment is over; exact payment of costs and items, then the effect program (P22.11-A) | 0 s | `MOMENT_ENDED`, one `RESOURCE_SPENT` per cost, one `ITEM_SPENT` per kind of item, then as above |
| `CONTEST_STEP` | Nothing until the contest is decided, then the effect program of that end (P22.12-B) | 0 s | `CONTEST_STEP`, then as above |
| `EQUIP_ITEM`, `UNEQUIP_ITEM` | Worn-state change through the P10.1 constraints | 0 s | `ITEM_EQUIPPED` / `ITEM_UNEQUIPPED` {actorId, itemInstanceId, definitionId, slot, hands} |
| `TRANSFER_ITEM` | Units move to the recipient (reassign, merge or split). Nothing moves when the recipient refuses the item (P22.7-B, [ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)); the receipt line is then `DECLINED` instead of `GIVEN` | 0 s | `ITEM_TRANSFERRED` {fromActorId, toActorId, itemInstanceId, definitionId, quantity} and, when the recipient has a taste for the item, `reception`; or `GIFT_DECLINED` {fromActorId, toActorId, definitionId, quantity} |
| `TRADE_ITEMS` | Both legs move in one commit, offered first | 0 s | `ITEM_TRADED` {actorId, counterpartyActorId, offered, requested, givenValue, receivedValue} |
| `BUY_ITEMS`, `SELL_ITEMS` | The goods move first, then the money, in one commit; nothing is created or used up | 0 s | `ITEM_TRADED` as above, with the money as one line without `itemInstanceId` on the paying side |

Every action advances the game turn once and resolves to **no pending decision** (`null`),
which also clears the creation `STARTING_SITUATION` marker: the player may then submit any
registered exploration intention. Typed clarification, choice and encounter decisions arrive
with P08.2, P10.3 and P11. Durations follow the P10.4 world clock: only travel, waiting, rest
and activities take world time; abilities, speech and item commands take none. Every
commit requires narration (`NARRATION_REQUIRED` outbox intent); narration itself is P08.

**Effect programs.** The rule catalog compiles each ability's validated effect tree into
prose-free values (`EffectProgram`). Locally executable nodes are `modifyResource` and
`conditional`; since P10.2 also `createItem`; `damage`, `heal`, `move`, condition changes and `reveal` need
armor, conditions, forced movement or a resolver for `reveal` over the P09.1 knowledge records (P10.4, P11). `CommandRules` therefore adds a last ability rule, `EFFECT_UNSUPPORTED` (HTTP 422
`COMMAND_EFFECT_UNSUPPORTED`), refused before any journal row, permit or draw when the program
contains such a node, could need more than 128 draws (every die of every expression in every
branch, the per-operation draw ordinal limit) or reads `attribute`/`resource` atoms although
the ability's pack is not the player's creation vocabulary.

**Calculation rules.**

- Costs are paid exactly, in sorted key order, before effects. Top-level `pre` nodes run
  before `post` nodes, each group in authored order; nested nodes share their conditional's
  timing, and only the chosen branch runs.
- Expressions use exact `long` arithmetic with the compiler's semantics: truncating `div`,
  `clamp(v, lo, hi) = min(max(v, lo), hi)`, and `all`/`any` stop at the deciding operand (dice
  in skipped operands reserve nothing; the order is fixed, so this stays deterministic).
  Atoms read the acting player's running state: attributes, current resource values after
  earlier payments/effects, and skill ranks (missing rank is 0). A missing attribute or
  resource is a resolver failure, never a silent zero.
- A resource node's amount is evaluated **once** and applied to each affected actor:
  `self` is the player; `target`/`targets` are the explicit targets, or the player for an
  ability without explicit targets. The result is clamped to the pool's bounds (`APPLIED` or
  `CLAMPED`). An actor whose origin is not from the ability's pack, or who lacks the pool, is
  recorded as `NO_RESOURCE`; no pool is invented and no same-named key is charged.
- Net deltas merge per pool into one `ResourceChange` read at its row version; pools whose
  net change is zero are not written.
- `EFFECT_RESOLVED` is `INTERNAL` whenever it records another actor's pool values; all other
  events are `PUBLIC`. Event actor is always the player; payloads carry the effect path,
  calculated amount, draw ordinals and before/after values (docs/05 section 6).
- Query epochs `actor:<uuid>` are bumped for every actor whose placement or pools changed,
  invalidating plans that read them (docs/28 section 7).

**Receipts.** The stored receipt keeps `details` from the resolver (`resolver: local-v1`,
command type, acting player, elapsed seconds, turn advancement, cleared decision, move origin
and destination, ability, targets, calculations with draw ordinals, net per-pool changes)
plus the backend-owned `randomDraws`. `CommandReceipts` projects only an allowlist to the
owner: committed revision, event sequence range, command type, elapsed seconds, turn
advancement, move destination, the player's **own** net resource changes, ability
calculations (they read only the player's own state and draws) and committed draw
ordinals/sides/values. Other actors' values, actor/request identities, draw IDs, seeds,
algorithm names and unknown detail fields never leave the backend. Receipts not written by
this resolver project only their counters and draws.

**HTTP.** `POST /api/v1/campaigns/{id}/commands` now executes a fresh command and answers
202 with its final status (`COMMITTED` with `receipt`, or `REJECTED`/`FAILED_BEFORE_COMMIT`
with `receipt: null`); a replay answers 200 with the stored status and receipt, and the
status query returns the same projection. Admission failures keep their earlier codes and
journal nothing. Streaming, cancellation and post-commit presentation are added by P07.5
below; a fresh request can therefore also end `CANCELLED`.

### P07.5 public stream, cancellation and presentation jobs

**Cancellation races.** `POST /api/v1/campaigns/{id}/operations/{operationId}/cancel`
(`OperationCancellationService`) takes the campaign lock, then the journal lock, exactly
like admission, prepare, draws, commit and recovery, so the race has one arbiter:

| Cancellation finds | Result | Effects |
| --- | --- | --- |
| `ACCEPTED`, `PLANNING`, `VALIDATING` | `CANCELLED`; the mutation permit is retired with a fence step | None. The executing thread's next prepare, draw or commit fails its status, operation-version and lease checks; draws already reserved stay bound to the cancelled attempt |
| `COMMITTED`, `NARRATING` (commit won) | `ALREADY_COMMITTED` with the receipt; a queued presentation job ends pending at once, a running one finishes pending and discards its narration | All committed effects preserved |
| `DELIVERED`, `COMMITTED_NARRATION_PENDING` | `ALREADY_COMMITTED` | Unchanged |
| `CANCELLED` | `CANCELLED` again (idempotent) | Unchanged |
| `REJECTED`, `FAILED_BEFORE_COMMIT`, `NEEDS_CLARIFICATION` | `ALREADY_FINISHED` | Unchanged |

`COMMITTING` exists only inside the commit transaction, which holds the campaign lock, so a
cancellation can never observe it. Lock contention beyond the 2-second bound answers 409
`COMMAND_CAMPAIGN_BUSY` without writing; retrying the cancellation is safe. The executing
request reports whichever outcome won (`CANCELLED` or its commit).

**Equivalent-attempt policy.** Admission records an `attempt_key`: SHA-256 of the
version-1 canonical form of the command type, base revision and the intention's
*attempt payload*, which is the hashed payload except that `USE_ABILITY` targets are
sorted (target order cannot change resolution because each effect amount is evaluated
once). A fresh admission inherits the `draw_stream_id` of the earliest operation in the
campaign with the same key, else it is its own stream. Draw values are
`HMAC-SHA-256(seed, stream, ordinal, sides)` instead of using the operation identity, so
an equivalent new request after a cancelled, failed or rejected attempt reproduces the
already reserved values: cancelling or failing cannot fish for a better roll. A committed
attempt moves the revision, so the same intention afterwards is a new deliberate action
with its own stream; spending a turn (for example `WAIT`) is an in-world cost, and P10/P11
may add retry or cooldown rules. Legacy rows keep null columns and draw from their own
identity, so stored draws and receipts are unchanged.

**Resumable public stream.** The V11 trigger on `operation_journal` appends one
`campaign_stream_message` for the insert and for every status change, inside the
transaction that made the change, so no writer can omit, duplicate or pre-announce one.
Types: `operation.accepted` (`ACCEPTED`), `operation.progress` (`PLANNING`, `VALIDATING`,
`COMMITTING`, `NARRATING`), `operation.clarification`, `operation.rejected`,
`operation.cancelled`, `operation.failed`, `state.committed` (`COMMITTED`),
`narrative.ready` (`DELIVERED`) and `narrative.pending` (`COMMITTED_NARRATION_PENDING`).
A per-campaign head row allocates sequences and never decreases; the newest 1000 messages
are retained. Message identity is `<recoveryGeneration>:<sequence>`. Rows hold references
only; the adapter renders campaign/operation identity, command type, status, operation
version and state revision, plus the player-safe receipt for `state.committed` and a fixed
reason for `narrative.pending`, from the immutable journal outcome, so one identity always
renders the same content. A cursor from another generation (a restored save), beyond the
head or older than the retained window receives `stream.reset` with the head identity and
current revision; the client reloads its projection. A connection without a cursor starts
with `stream.ready`. Reconnect never submits anything. See the
[HTTP contract](13-api-and-ui.md#p075-stream-and-cancellation).

**Presentation messages (P05.7-B.1.1).** `PresentationEventStore.record` admits the drafts of one
committed operation with `PresentationEvents.acceptAll`, all or nothing, and only then inserts them
under the campaign lock with `on conflict do nothing`. The V26 trigger on `presentation_event`
appends a `presentation.event` message for each row actually inserted, so a stored cue
is in the log and a repeat allocates no sequence. Skip, reconnect and replay read this one log;
the message `id` stays a plain cursor and `deliveryId` stays the same on every delivery.

**Cues of a publication (P05.7-B.1.2.3.2).** The settling transaction of a delivered round calls the
store once, after inserting the publication and before the job and journal move, so the operation's
cue messages precede `narrative.ready` and copy the journal status of that moment (`NARRATING`, or
`COMMITTED_NARRATION_PENDING` on a retry round). The audience scope is read between narrate and settle,
because the resolver needs its own snapshot. Admission refuses before any SQL runs, so a refused list
leaves the transaction clean: the cues are dropped and logged by reason, and the narration is
published. A publication that is discarded records nothing, and a rolled-back settlement removes its
cues with it. The grounded publisher produces no cues yet, so no real turn announces one.

**Post-commit presentation jobs.** A commit that requires narration inserts exactly one
`presentation_job` (`NARRATION`, `QUEUED`, three attempts) in the canonical transaction; a
deferred foreign key proves the operation committed at that revision. The single
background worker (`PresentationWorker`, 1-second poll) claims a due job under campaign,
journal and job locks with one more attempt, a fresh fence and a database-clock lease
(30 seconds in P07.5; 120 seconds since P08.5, covering the 90-second narration budget),
moving the journal `COMMITTED → NARRATING`. It calls the runtime-neutral `NarrationPort`
outside any transaction (since P08.5 the grounded narration publisher, see
[section 6](#p085-publication-receipt-fallback-and-narration-only-retry)), then settles under
the same locks only if it still holds the exact live lease:

| Port outcome / state at settle | Job | Journal |
| --- | --- | --- |
| Cancellation requested meanwhile | `PENDING` `NARRATION_CANCELLED` (narration discarded) | `COMMITTED_NARRATION_PENDING` |
| `DELIVERED`, binding still current (P08.5) | `DELIVERED`; the validated narration is stored | `DELIVERED` |
| `DELIVERED`, locale or glossary changed meanwhile (P08.5) | narration discarded; as `FAILED` below | as `FAILED` below |
| `UNAVAILABLE` | `PENDING` `NARRATION_UNAVAILABLE` | `COMMITTED_NARRATION_PENDING` |
| `REJECTED` (P08.5: invalid after the single repair, declined or unnarratable) | `PENDING` `NARRATION_FAILED` | `COMMITTED_NARRATION_PENDING` |
| `FAILED` or exception, attempts left | `QUEUED`, backoff 2/4 s, fence step | stays `NARRATING` |
| `FAILED`, third attempt | `PENDING` `NARRATION_FAILED` | `COMMITTED_NARRATION_PENDING` |
| Lease expired, newer fence or job settled | nothing written (late result discarded) | unchanged |

An expired lease is an interrupted attempt: the next pass requeues it while attempts remain.
A job from an older recovery generation is retired `PENDING` `GENERATION_RETIRED`. Startup
reconciliation runs before the server and worker start; queued jobs stay queued, so owed
narration resumes after a restart without repeating the action (QA-18), and live leases
are preserved. Journal recovery leaves committed operations that have a job to this pass;
legacy commits with only an outbox intent still become `COMMITTED_NARRATION_PENDING`. Jobs
never write world rows, receipts or draws and never call the canonical commit service.
`COMMITTED_NARRATION_PENDING` remains terminal for the journal; a later narration-only
retry (P08.5) is presentation state, never a second game action: it adds a job round and,
when delivered, a publication, but never changes the journal.

### P07.6 plan admission and activation

A plan is preparation, never a second world-state store. P07.6 completes the second,
transactional admission check of [docs/28 section 7](28-asynchronous-narrative-planning.md#7-dependency-sensitive-staleness-and-admission)
and the check "at actual use". Both run under the campaign lock that every canonical
writer takes, so no world change can slip between a check and its write.

**Admission gate** (`PlanAdmissionService`, gate version `plan-gate-v1`). The pinned content
catalog (`PlanContentCatalogs`, 16 revisions cached, prose-free) is loaded before the lock.
Under the lock, after the P03.6 fencing and idempotency checks (holder, fence, live lease,
current generation, recorded result digest, one receipt per attempt), the gate returns the
first failing reason in this fixed order and writes the rejection (with at most one
regeneration within the attempt budget) or the immutable artifact:

| Order | Check | Reason |
| --- | --- | --- |
| 1 | Public snapshot locale/glossary tokens are current | `STALE_PRESENTATION` |
| 2 | Snapshot recovery generation is current | `STALE_GENERATION` |
| 3 | A public snapshot records no planner-private dependency | `AUDIENCE_SCOPE` |
| 4 | The campaign's pinned content can be reloaded from sealed bytes | `CONTENT_UNAVAILABLE` |
| 5 | Snapshot revision, pack hash and ruleset hash are the campaign's own | `STALE_CONTENT` |
| 6 | Every cited content reference is a pinned definition (`id` or `pack#id`) | `UNKNOWN_CONTENT` |
| 7 | A public snapshot cites no secret definition | `AUDIENCE_SCOPE` |
| 8 | The snapshot's author-constraint digest equals the pinned root policy's | `STALE_AUTHOR_CONSTRAINTS` |
| 9 | Every cited author constraint is a required or fixed authored entity | `UNKNOWN_AUTHOR_CONSTRAINT` |
| 10 | Every dependency has an evaluator (QUERY, or an exact version of a typed reference) | `UNSUPPORTED_DEPENDENCY` |
| 11 | Every cited campaign entity is covered by a recorded dependency | `UNRECORDED_DEPENDENCY` |
| 12 | Every QUERY epoch is current; every typed version is exact | `STALE_QUERY_EPOCH`, `STALE_DEPENDENCY` |
| 13 | Every cited campaign entity still exists in this campaign | `UNKNOWN_REFERENCE` |
| 14 | The version is new and builds on an admitted predecessor | `PLAN_VERSION_CONFLICT`, `STALE_PREDECESSOR` |

Typed version references are `actor:`, `resource:`, `item:` or `character:` (ENTITY_FIELD)
and `known-fact:` or `known-quest:` (FACT) followed by a lowercase UUID; they record the
row's storage `row_version`, which every canonical writer steps. A foreign reference is
indistinguishable from an absent one. Raw predicates and CONSTRAINT rows have no evaluator;
since P08.7 plan predicates are evaluated by the provisional validator and compiled onto the
typed reads they cite. The gate also refuses a proposal whose dependencies drop or alter a
recorded observation, weaken a captured branch guard or leave a cited entity observed only
(P08.7 narrowing). The cited references (`entityRefs`, `contentRefs`, `authorConstraintRefs`)
come from the provisional validator, never from body wording, and the receipt stores
them sorted. Snapshot capture applies checks 3 and 8 too, so an assembler cannot record
private reads in public input or claim author constraints the pin does not have.

**Invalidation.** Every canonical commit, after writing its effects, re-evaluates admitted
artifacts with `plan_dependency_fresh`: a moved epoch or a changed, removed or foreign row
appends `INVALIDATED` (ARTIFACT severity) or `PARTIALLY_INVALIDATED` (BRANCH severity only)
with `DEPENDENCY_CHANGED` or `QUERY_EPOCH_CHANGED`. Unrelated revisions change nothing, and
an observed-only row (BRANCH severity without branches, P08.7) changes no disposition.

**Activation.** Only an ordinary canonical command uses a plan. A trusted resolver that
built a command from an admitted branch cites it in `ResolvedCommit.Preparation.activations`
(at most four artifacts, one to eight branches each). The commit, after its own exact
revision, lease, typed-evidence and rule checks and before writing any effect, requires:

| Check | Reason |
| --- | --- |
| The artifact exists in this campaign | `PLAN_UNKNOWN` |
| Its receipt came from this gate; its latest disposition is `VALIDATED` or `PARTIALLY_INVALIDATED` | `PLAN_NOT_USABLE` |
| Its admission generation is current | `PLAN_GENERATION_RETIRED` |
| Each cited branch is an accepted branch | `PLAN_BRANCH_NOT_ACCEPTED` |
| No cited branch was already used | `PLAN_BRANCH_ALREADY_ACTIVATED` |
| Every ARTIFACT dependency and every BRANCH dependency naming a cited branch is fresh now | `PLAN_DEPENDENCY_STALE` |

A failure throws `PlanActivations.Rejected` and rolls back the whole command. On success
the commit writes one immutable `plan_activation` row per branch in the same transaction;
the primary key makes each branch usable once, and a deferred trigger proves the citing
operation committed at that revision. A matching retry replays the stored receipt before
any of these checks. The plan contributes no effect: events, time, turn, resources,
rewards and draws are exactly those the resolver built, and receipts never cite the
private plan. No player intention, HTTP route or job can supply a citation; P07.4's
`CommandExecutionService` cites none. Consumers that build commands from plans
(opportunities, pending-event adoption, reveals) arrive with P10, over the typed reveal records of P09.1; P08.7 supplies
the admitted plans and their usable branches but no consumer.

### P07.1 continuation checkpoint

The following paragraphs preserve the earlier review and dependency-recovery
history. The implementation above supersedes their then-current draft status;
the original eight migration files remain unchanged outside source.

On 26 October 2026, the preserved unfinished admission implementation was reviewed
against the journal, canonical commit, mutation lease and startup recovery services.
All eight draft files match their recorded migration hashes; none has been installed
in the source tree. This is a review checkpoint, not an implemented API or a passing
P07.1 result. The existing P03 transaction and recovery guarantees remain the baseline.

The draft proposes a versioned SHA-256 canonical form containing command type,
expected revision and payload; sorted object keys, exact string text, ordered arrays
and distinct integer/decimal types define identity. It proposes replay before
revision/busy/limit checks and one database transaction for journal insertion plus
lease grant, with owner → campaign → journal/lease serialization. Its candidate
limits are 32 KiB canonical data, two live campaign mutation permits per owner and
a 180-second database-clock lease. These are unverified command-admission defaults;
they do not change the separate single-active-inference-turn policy (enforced since
P08.6 by the fair inference scheduler and its V14 single-turn index) or grant
background planners a campaign mutation lease. Status views omit internal permit
tokens and unprojected receipt details.

Before promoting the drafts, bound recursion and incremental allocation for direct
Java callers as well as parsed input. The draft canonicalizer only checks length
after appending values and relies on the HTTP parser for depth bounds; cyclic or
deep in-memory containers therefore need explicit rejection. Check owner-wide
accounting across every lease-grant path: the existing internal
`MutationLeaseService.acquire` does not take the draft's owner admission lock or
check its cap. Define and enforce which callers may acquire or reacquire permits
before claiming that competing workers cannot exceed the limit. Retain immutable
receipt replay before freshness checks and fail expired workers before new draws
or canonical effects.

Required verification includes concurrent matching and conflicting duplicates,
revision changes, simultaneous admissions across an owner's campaigns, journal/lease
rollback fault injection, expiry/takeover and old-worker commit/draw rejection,
restart recovery, stored-result replay and owner-scoped status reads with no world
changes. The preserved tests are a starting corpus, not evidence those gates passed.
Typed semantic validation remains P07.2–P07.3, and stream/cancellation delivery remains
P07.5; this checkpoint does not advance those tasks.

The initial continuation container had no Java/JDK 21, Maven executable, PostgreSQL
tools or Docker/Podman runtime on PATH. The backend wrapper verification stops
before compilation with missing Java/javac and a subsequent distribution-checksum
validation error. That output does not establish a checksum mismatch; do not alter
the pinned distribution hash to bypass it. Resume with the documented toolchain
and disposable PostgreSQL 18.6 database from the [backend guide](../backend/README.md),
then run the command tests and full verification before marking P07.1 complete.

The recovery attempt on the same date reproduced the wrapper failure and found
`unzip` and both external download helpers absent as well. A separate download of
the exact Maven ZIP matched the committed SHA-256, ruling out a mismatch for those
downloaded bytes. JDK acquisition did not succeed (the Temurin metadata endpoint
returned HTTP 403), and no PostgreSQL service was provisioned. Recovery remains
unresolved; no compilation, database race/recovery pass or task completion is
claimed. See the [backend prerequisite diagnostics](../backend/README.md).

A later owner-provisioned dependency recovery on 26 October 2026 passes the
private helper's packaged backend verification with JDK 21.0.12.1, Maven 3.10.0
and a separate disposable PostgreSQL 18.6 fixture: 318 tests, no failures, errors
or skips. The 49 canonical commit cases exercise the existing concurrency,
rollback, fencing, replay and recovery foundation. Frontend typechecking, 49 tests,
four localization tests and the bilingual production build also pass. This
supersedes the missing-toolchain blocker for the helper's scoped environment;
the earlier failed attempts remain historical evidence. All eight admission
drafts remain unchanged outside source, so P07.1 and its exit checks remain open.
Use the verified helper described in the private handoff; the unscoped wrapper
still lacks its ZIP extraction prerequisite. No version/checksum pin, test gate
or runner configuration is changed. See the [recovery evidence](../backend/README.md).

## 4. Planning and validation

Capture a consistent state revision and assemble authorized context. Known structured actions bypass AI interpretation. Free text may need an intent proposal of the selected runtime ([below](#p088-e-interpretation-of-typed-words)). An ambiguous action that could spend a rare item, make a binding commitment, or affect several targets requires clarification before spending anything.

The proposal identifies intent, existing content IDs, targets, requested effects, a bounded content-creation proposal when necessary, and referenced facts. It does not contain authoritative dice results, resource deltas, or a claim that a reward has been granted.

Validate shape, operation allowlist, actor ownership, turn eligibility, target scope, prerequisites, known abilities, equipped items, current resources, range, knowledge, generation bounds, and causal dependencies. Reject unknown fields that imply hidden side effects. A multi-effect action is atomic as a whole unless the selected rule explicitly defines staged outcomes. Never apply the valid half of a potion or trade transaction.

The rules service produces a resolved mechanical plan. Random draws are allocated by the backend in a short durable planning transaction, keyed by operation and draw ordinal, before final resolution. Their values are private until relevant output is committed. A same-operation retry reuses them. A new deliberate attempt is a new action only if allowed by the game state. Cancelling after allocation does not permit reroll fishing: the reserved draw remains bound to the attempt and the attempt policy must prevent recreating an equivalent unresolved action solely to reroll.

P03.4 implements `RandomDrawService.reserve(context, ordinal, sides)` as a backend-only
database boundary for an already journaled `VALIDATING` operation. Call it outside any
ambient transaction, before canonical commit. It locks campaign then journal, checks
adventure/campaign/payload scope and reuses an existing ordinal before freshness checks.
Changing a reserved bound is a conflict. New ordinals require the exact current
revision/content/operation version; stale, cancelled or committed attempts cannot add
draws. A matching existing reservation remains readable internally after cancellation
or commit. Each call returns detached evidence only after its own COMMIT, uses the
same 2s lock/5s statement/10s transaction limits as canonical commit, and changes no
world or journal counters. This is not the speculative narrative planner: that planner
has no access to this primitive or its private seed data.

Canonical receipts now contain an ordinal-ordered backend-owned `randomDraws` array
with each operation reservation's ID, ordinal, sides, value, algorithm and version;
no draws produces an empty array. Caller `details` cannot override this array. The
receipt captures all reservations belonging to that committed operation, so the trusted
resolver must reserve only draws appropriate for its committed mechanical outcome.
Exact stored old receipts replay unchanged, including receipts predating this field.
Event-level calculation/reference schemas belong to later rules work. Seed bytes and
uncommitted values never enter outbox envelopes or runtime contexts. The service has
no public endpoint. P07.4 local execution reserves draws only for admitted, authorized
operations, after prepare re-validated them, and a matching retry replays instead of
re-rolling. P07.5 adds player cancellation and the equivalent-new-attempt policy: an
equivalent request at the same revision after a cancelled, failed or rejected attempt
shares that attempt's draw stream and so obtains the same values (see
[P07.5](#p075-public-stream-cancellation-and-presentation-jobs)).

### P08.8-E interpretation of typed words

Written on 25 December 2026, not built and not run. `FreeTextActions` reads the player's words as at most one command, `MOVE`, `WAIT`,
`SPEAK` or `USE_ABILITY`, before any operation exists.

- **It has no authority.** An interpretation has no operation, journal row, random draw, world time or commit. The player confirms the
  proposed command, which then goes through section 3 like any other. Only a press of the player's button starts one.
- **What is sent.** The words, the place, the narration read last, the terminology and the listed options, in the campaign's language
  ([docs/21 section 14](21-ai-task-contracts-and-prompts.md#14-implemented-intent-and-narration-contracts-p082)). Nothing the
  player does not know is sent.
- **What comes back.** One command; a question with two to four readings; or a reason. Speech must be a part of the player's own words.
  Choosing a reading that names everything proposes at once; any other is interpreted again within that reading. After two answered
  questions in a row the reply is `missing-information` instead of a third.
- **Judged when read.** A proposal or question made for another revision, recovery generation, content, language or terminology is
  stale. The admission rules judge a proposal at every read: a refused one shows its code and no command.
- **One at a time.** A newer request of the campaign stops an unfinished one. A stop always wins over an answer that comes later. An
  interpretation without an outcome ends ten seconds after its budget.
- **In memory only.** Requests are held in the process, at most `engine.intent.capacity`. A finished one can be read for
  `engine.intent.retention-seconds` and is freed at the next interpretation request after that. No table and no log has the words; the
  scheduler's ledger records only that a task ran. After a restart the player asks again.

The reasons are in [ADR 0093](adr/0093-typed-words-become-a-command-only-when-the-player-confirms-it.md).

## 5. Canonical commit

Open a short PostgreSQL transaction and re-check the revision, lease/fencing token, current encounter actor, selected ruleset, and affected resources. If stale, do not reuse the proposal against new state; fail or explicitly replan before committing.

Commit together:

- All domain changes and generated canonical definitions.
- World-time changes and scheduled consequences due within this action.
- Domain events and their provenance.
- Reward settlements due at this boundary.
- New state revision, game-turn increment where applicable, and pending decision.
- Operation receipt including calculation and random-draw references.
- Outbox messages for public state and required narration.

If this transaction fails, no canonical effects are visible. Durable operation and draw records may remain for diagnosis/retry, but are not world state. The save acknowledgment includes operation ID and committed revision; it is produced by the backend, never accepted from model prose.

P03.3 implements this persistence boundary for the currently available world,
resource, event and settlement types. `CanonicalCommitService.commit(ResolvedCommit)`
requires an already journaled `VALIDATING` operation, trusted backend-resolved data
and no ambient transaction. It locks campaign then operation, checks adventure scope,
payload hash, exact base/current revision, operation version and pinned content, and
checks resource scope/version/bounds. JPA also catches an intervening resource writer.
Fresh commits increment revision once; turn advancement is explicit and world duration
is supplied by deterministic resolution. Event sequence/provenance and receipt identity
are assigned inside the transaction. Matching retries return the exact stored receipt,
even after later world changes; changed payload hashes fail before replay.

Each commit writes one `PUBLIC_STATE` intent and, when requested, one
`NARRATION_REQUIRED` intent. These immutable outbox records carry only campaign,
operation and revision references. They neither publish data nor grant audience access.
No network client, callback or delivery listener participates in the transaction;
the caller receives detached receipt data after COMMIT. Database contention is bounded
by a 2-second lock timeout, a 5-second statement timeout and a 10-second transaction
timeout. Plans allow at most 128 resources, 256 events (at least one), 128 settlements
and 32 KiB receipt details; existing stored JSONB limits remain authoritative. P07.4
adds at most 16 typed actor `Placement` effects (unique per actor) applied by a
row-version-guarded update of `actor.location_id`; a stale version or foreign actor rolls
back the whole commit.

This internal primitive does not accept player/model proposals directly. P07.2 supplies common typed authorization for registered player operations, and P07.3
re-derives their current-state rules and requires effects attributable to the
intention's participants (resources, placements and event actors). P07.4's
`CommandExecutionService` is the only production caller for player intentions and builds
plans solely through `LocalActionResolver`. P07.5 adds cancellation coordination (the
campaign lock decides) and post-commit presentation jobs inserted by this transaction;
encounter checks remain later roadmap tasks. P07.1 admission and P03.5 leases/fences/startup
recovery now protect the durable operation boundary. New domain effect types must join the same explicit commit path.

## 6. Narration after authority

Codex narrates the **resolved event bundle**, receiving only the intended audience's permitted view. Do not stream unvalidated outcome prose to the player. During planning, show application-generated progress such as “Resolving your action.” Provider commentary, tool output, and intermediate JSON stay private.

The MVP publishes final narrative after validation against the resolved bundle. Checks include schema, actor/target references, forbidden secret markers, inconsistent numeric claims, and unsupported state assertions. These checks cannot prove every implication in natural language. Adversarial evaluations and a correction mechanism remain necessary. Use structured narrative sections and bounded length to make review tractable.

If prose is invalid, allow one narration-only repair. If repair fails or Codex is unavailable, publish a deterministic mechanical receipt and keep a narration-pending flag. Retrying narration cannot re-run the original action or roll new dice. Text generation is outside the canonical transaction.

Since P08.2 the narration contract and its validator exist ([docs/21 section 14](21-ai-task-contracts-and-prompts.md#14-implemented-intent-and-narration-contracts-p082)). It checks schema shape, references to the supplied events and facts, coverage of every event, speaker attribution (never the player), permitted numbers, privileged-marker leaks, glossary terms, protected quotes, the selected locale and the pending decision. `ContractRunner` gives an invalid output exactly one repair, never repairs a transport outcome, and returns the binding so a stale locale or glossary generation is never published. Since P08.3 narration always runs in the campaign's public `narrator` session, derived from the binding and never supplied by the caller, so no privileged planner or other role's conversation can render it ([docs/06 section 7](06-codex-integration.md#p083-session-scoping)).

### P08.5 publication, receipt fallback and narration-only retry

Implemented on 28 October 2026 in `org.rpgengine.narration` (`GroundedNarration`,
`NarrationContextAssembler`, `EventStatements`) and `org.rpgengine.presentation`
(`PresentationJobService`, V13 `narration_publication` and job rounds). The HTTP view is in
[docs/13](13-api-and-ui.md#p085-narration-presentation-and-retry).

- **Context.** One read-only repeatable-read snapshot of the committed operation builds the
  public `NarrationContext`: the operation's `PUBLIC` events in sequence order, each stated
  deterministically in the campaign's narrative locale (English or Italian) with what the player
  calls the actors it references: the name, or a public label until the name is learned (P22.4-B,
  [ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md)) (`event.<sequence>` is the cited identity); the decision is
  the generic free-action decision `decision.next`, because local actions resolve to no pending
  decision. `INTERNAL` events, raw payloads, hidden canon and planning artifacts are never read.
  The binding uses the campaign's recovery generation, committed revision, locale and glossary
  revisions, pinned content hash and the hash of the public narration policy label
  `rpgengine.narration.public-policy.v18`, so the task runs in the campaign's public narrator
  session. The task identity is derived from the job round and attempt.
- **Scene card** (P22.2, [ADR 0073](adr/0073-the-narrator-is-told-the-scene.md)). While the
  narrated action is the latest one, the context also holds background facts, identified as
  `scene.*`: the place, the world day and part of the day, up to four people perceived in that
  commit with public role and description, up to four open promises with them, up to four quests
  under way, and the player's conditions. Since P22.4-A each of those people may also have a
  voice ([ADR 0075](adr/0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md)). Since P22.7-C
  `scene.bond.*` says for each of them what the bond with the player's character has become, whether something
  stands between the two, and whether they travel along, as the player knows it
  ([ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md)). Since P22.7-D it also says where a romance stands while the
  player has it turned on, and whether the player wants it told with words and small gestures only. Since P22.11-B `scene.moment` says
  which authored moment waits for the player's decision, with the choices, or was just told, and `scene.moment.brief` how its
  author wants it told ([ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)). The facts
  take at most 1,200 estimated tokens, and descriptions are given up first. Goals, personas,
  authored facts, beliefs, hidden quests, concealed people and promises between others are never
  read. The addressed character and everybody perceived may speak, never the player's character and never
  somebody who dies or goes away in that commit. Somebody held captive is introduced as such (P22.6-A). A
  pack that cannot be loaded at that moment costs the card its authored texts, not the narration.
- **Memories** (P22.3, [ADR 0074](adr/0074-the-narrator-recalls-earlier-scenes-by-words-and-by-people.md)).
  Under the same condition the context holds up to four earlier things, identified as `recall.*`
  and within 800 estimated tokens: scenes already shown to the player, promises the player is
  party to, current statements the player holds or everybody knows, and the last known place of a
  person. Code finds them by the player's words and by the people involved, and a word or person
  found on many occasions counts for nothing. The latest ten commits, scenes that hold a corrected
  statement and scenes that repeat its old wording are left out. Words spoken in a fight are not
  searched for. A search that fails, or a statement of it that takes more than a second, costs the
  memories, not the narration. Since P22.6-B a scene names up to three other people who are present
  now and whom the player's character noticed there then ([ADR 0081](adr/0081-people-remember-what-they-were-part-of-or-saw.md)),
  and the instruction lets only them, whoever was spoken to and the parties of a promise know it.
- **The moments just before** (P22.6-C). Up to three facts identified as `recent.*` hold what was told in the latest ten commits by
  somebody other than the narrator, because a person's own answer is not in the narrator's conversation. What repeats a statement the
  owner has corrected since is left out. Like the memories, they are extra: when their search fails, the narration goes on without them.
- **Notes the player shares** (P22.9-C, [ADR 0090](adr/0090-what-the-player-keeps-beside-the-book-is-not-part-of-the-world.md); written, not
  built, not run). Up to five facts identified as `note.*`, each an opinion of the player about a page of the in-game book. The
  instruction forbids to state, confirm or deny them, and nobody in the scene knows of them. A note that is not shared is never read.
- **Whoever is spoken to answers** (P22.6-C, [ADR 0082](adr/0082-whoever-is-spoken-to-answers-for-themselves.md); written, not built, not
  run). Before all this `CharacterReplyAssembler` checks whether the operation is a line to one person and nothing else, and whether it is
  still the latest one. That person then answers it in their own session through the `character-reply` contract
  ([docs/21 section 15g](21-ai-task-contracts-and-prompts.md#15g-implemented-whoever-is-spoken-to-answers-p226-c)), with the same budget,
  the same single repair and the same receipt when it fails. The publication has the same shape: what can be seen of the person as
  prose, then their words under the name the player knows. A context that cannot be read leaves the line to the narrator. Somebody who
  has died or gone away before the answer arrives says nothing, and the receipt is shown.
- **What can be narrated.** The resolver's six event types (move, time passed, speech,
  ability used, resource spent, a player-only resolved effect), since P22.4-B a learned name, since P22.5-A a fact somebody
  told, since P22.5-B a rumor somebody passed on, since P22.5-C a promise made or ended and since P22.6-A what became of somebody before
  the player's eyes, at event version 1. An unknown
  type or version, a missing actor name, no public event, more than 32 events or a statement
  longer than 1,000 characters (for example very long speech) makes the operation
  unnarratable, and the receipt is its presentation at once.
- **Call.** If the runtime reports itself disabled, unavailable or stopping, the attempt ends
  `UNAVAILABLE` without reading or submitting anything. Otherwise the contract runs on the
  `standard` slot with the 90-second narration budget, which includes its single repair; the
  worker waits at most 10 seconds longer and cancels the call after that.
- **Publication.** Only accepted narrated output becomes a publication. The settling
  transaction re-reads the campaign's presentation settings under the job locks and stores it
  only when the locale and both revisions still equal the binding's; otherwise the narration is
  discarded and the attempt counts as failed, so a later attempt narrates in the new locale.
  The stored row is immutable and keeps the accepted text, the passage locale, the template
  hash, the repaired flag and runtime/model/effort provenance (owner diagnostics, never
  projected). Speaker names come from the trusted context. Cancellation requested meanwhile
  still wins and discards the narration.
- **Receipt fallback.** Output still invalid after its single repair, a declined
  (`cannot-complete`) answer and an unnarratable context end the round `PENDING`
  `NARRATION_FAILED` at once: no further attempt in that round, because asking again would be
  the loop section 9 forbids. Unavailable runtimes, cancellations, exhausted transport failures
  and retired generations end it as in P07.5. In every case the journal is
  `COMMITTED_NARRATION_PENDING` and the committed player-safe receipt, which was already
  published with `state.committed`, is the deterministic presentation.
- **Narration-only retry.** A pending operation may get one more round at a time, up to four
  rounds in total (the original and three retries), under the campaign's current generation.
  A round is an ordinary job (claim, lease, fence, attempts, backoff) but never changes the
  journal; when it is delivered, only the publication is added. At most one round is in flight
  and at most one is delivered per operation (V13 partial unique indexes). Rounds never re-run
  the action, roll or replay a draw, write the receipt or a world row, or append a stream
  message; the public `narrative.pending` reason stays that of round 1. Cancellation of a
  pending operation stops a queued or running retry round.
- **Not part of P08.5.** Browser rendering of published passages and the Retry control
  (P05.6/P05.7), a stream message for retry rounds, audience-filtered privileged phrase sets
  for the disclosure guard (not needed while the narrator receives nothing withheld, ADR 0073), pack
  display names for locations, abilities and resources inside the event statements, automatic regeneration after a runtime switch (P20.2), and live
  runtime narration quality (QA-07, EN/IT human review).

No second AI request is needed for local consultations. A structured action may need only a narration request. Free-text actions may need interpretation followed by narration. The engine must measure this cost rather than claim every turn is a single call.

## 7. Counters and time

Canonical state-changing player actions increment `gameTurn` once. Their rules determine world duration. Speaking a meaningful line may consume narrative time and create a fact, but editing a draft or viewing history does not. Administrative corrections can increment state revision and append events without advancing the game turn.

Combat player and NPC operations update initiative and encounter state according to the scheduler. World time advances once per completed combat round by the ruleset's round duration, not once per actor. Partial rounds persist their progress without prematurely advancing the round clock. If combat ends mid-round, apply one configured partial-round duration once at settlement; AI RPG Skirmish rounds this to one round. Time-triggered effects must use the encounter timing rules, not duplicate both world-time and round-time ticks.

## 8. Interrupt and recovery matrix

P03.5 foundations (verified 24 October 2026): `MutationLeaseService` grants an
internal worker one campaign mutation lease for 1..300 whole seconds measured with
PostgreSQL time. V5 keeps a persistent fence high-water mark per campaign; every
grant, release and expiry retirement increments it, so a late holder can never
match again. `ResolvedCommit.Context` carries the holder/fence token. New draws and
canonical commits check it under the campaign → journal → lease locks, while
immutable draw/receipt replay still comes first. A commit releases the lease in the
same transaction. Before the web server starts, `JournalRecoveryService` scans keyset
pages of 100, one transaction per operation. It preserves live leases, retires
expired ones and moves orphaned `ACCEPTED`/`PLANNING`/`VALIDATING`/`COMMITTING` work
to `FAILED_BEFORE_COMMIT`. It moves `NARRATING`, and `COMMITTED` with a narration
outbox intent, to `COMMITTED_NARRATION_PENDING`. Receipts, draws and world state are
unchanged; any recovery error aborts startup. P07.1 makes acceptance and lease
grant atomic under the shared campaign lock, so recovery cannot observe an
intermediate journal-only admission. Legacy internal journal writers must still
coordinate startup or accept that unleased work is abandoned.
`COMMITTED` without a narration intent stays `COMMITTED`. Since P07.5 a committed
operation with a presentation job is left to that job's reconciliation instead, so queued
narration resumes after restart; only legacy commits are marked pending here. P03.6 persists preparation
attempt accounting and lease renewal; runtime cancellation transport remains P07/P08. The
[database backup tool](../tools/database_backup/README.md) retires all saved leases
on restore and advances the campaign recovery generation.

P03.6 job recovery scans unfinished rows in keyset pages of 100, with campaign →
job lock order and one short transaction per job. A live current-generation lease
survives service restart. An expired lease closes the attempt as interrupted,
increments its fence and enters `RECONCILIATION_REQUIRED`; it never silently requeues
potentially running external work. Only explicit `confirmStopped` allows a bounded
retry, cancellation or expiry. Retired-generation work becomes `SUPERSEDED`.
Recovery failure aborts startup and keeps claims/admissions gated. Completed audit
rows remain immutable; duplicate admission also checks the current generation.

| Interruption point | Required behavior |
| --- | --- |
| Before planning completes | Cancel generation, release lease, no canonical changes |
| During validation | Cancel before commit if cancellation wins the commit lock |
| At commit boundary | Transaction decides; inspect receipt before reporting outcome |
| After canonical commit | Preserve effects; stop optional narration; mark presentation pending |
| After delivery but before HTTP acknowledgment | Same idempotency key returns committed result |
| Backend restart during generation | Reconcile journal; expire old lease; rotate affected AI context; no speculative commit |
| Codex dies or emits invalid output | No commit from incomplete proposal; retain committed results and pending narration |
| SSE connection drops | Reconnect from cursor or query operation; do not resubmit blindly |

Process cancellation is not database rollback. Killing Codex never undoes a committed turn. The UI must distinguish “cancelled before resolution” from “action saved; narration interrupted.”

## 9. Retry limits

Protocol reconnect may retry safe discovery/read requests. Proposal repair is limited to one bounded retry with the same canonical context (implemented for intent and narration contracts by `ContractRunner` in P08.2: same context digest, session and slot, remaining budget only, violation codes without the rejected text). A valid but disallowed action is a gameplay rejection, not a reason to ask AI repeatedly until it passes. State-changing transport retries always use the original operation key. AI service errors have capped backoff; no infinite automatic loop or silent provider switch. Narration-only retry (P08.5) is an explicit request that adds one presentation round, at most three after the original, and never repeats the action.

## 10. Player agency and narrative facts

An action resolves only the player's declared intent and unavoidable consequences. Suggested actions fill the composer or open a confirmation preview; they never submit themselves. A narrative answer must stop where another meaningful choice is needed.

Generated details that change future possibilities must be registered through the content/fact proposal path before their narration is published as canon. A final narrator can choose atmosphere and wording but cannot introduce a usable potion, secret passage, binding promise, new attacker, or extra player action after commit. If such a proposal is desirable, it belongs in a subsequent planned operation.

## 11. Background preparation and presentation

P03.6 implements the persistence/admission foundation below as internal services,
without a dispatcher or gameplay endpoint. `ResolvedCommit.Preparation` carries up
to 64 affected query scopes and 16 job intents. Epoch bumps, critical enqueue and
query-based plan invalidation share the world/event/receipt/outbox transaction; a
deferred database check requires a critical job's originating operation to have a
committed outcome. Duplicate intent must also match payload/schema and origin.

Snapshot capture checks assembler revision, recovery and presentation tokens under
locks, then stores the exact selected state and typed dependency manifest. Admission
requires that complete manifest, the recorded result digest, current job fence,
generation and query epochs. Public snapshot locale/glossary tokens must still
match; language-neutral private structure can survive a locale change. A public
snapshot requires an initialized presentation row so capture/admission can lock it.
Unrelated revision changes do not alone invalidate an artifact. P07.6 adds the
transactional scope, pinned-content, author-constraint and typed row-version checks and
activation through ordinary commands ([P07.6](#p076-plan-admission-and-activation));
raw predicate and constraint rows still reject with `UNSUPPORTED_DEPENDENCY`. Since P08.7
the semantic quest-plan contract evaluates typed plan predicates in its provisional
validator and compiles them onto the version and query reads they cite. The gate then lets
a captured whole-artifact read be narrowed to the branches citing it, or to observed only
when the plan never references it, but never dropped or altered
([docs/28 section 7](28-asynchronous-narrative-planning.md#selective-narrowing-and-replanning-p087)). Rejection permits at most one regeneration
within the durable attempt/deadline budget. Concurrent duplicate delivery stores one
immutable version/admission receipt; later versions append and supersede prior ones.

Quest acceptance commits its known terms and current pending decision through
this pipeline; it does not wait for a deep quest outline. A background job may
prepare compatible future possibilities from that snapshot. Until admission,
immediate narration uses only known/committed facts and the playable baseline,
never promises that an undiscovered clue or particular ending exists.

On completion, validate the versioned plan's scope, author constraints and
declared/read/query dependencies, then repeat the affected checks transactionally
with fencing and idempotency. Unrelated world revisions alone need not discard
independent content. New deaths, discoveries, removals or query phantoms do
invalidate affected assumptions. Reject or selectively replan with bounded
retries; never resurrect a required NPC or reopen a completed quest merely to
preserve a plan. The canonical [plan admission contract](28-asynchronous-narrative-planning.md)
defines the state machine and dependency rules.

Only ordinary validated commands activate facts, consequences or scheduled
events, with the existing receipts and source settlement keys; since P07.6 such a
command's commit rechecks and records the plan branches it used. Accepting a
noncanonical artifact, changing locale, reading a passage or playing audio has
no world effect. Typed public presentation events are derived after accepted
narration; replay/cancel/skip cannot resubmit a game command. Locale mismatch or
optional media failure preserves the original canonical receipt.

## Exact consultation delivery (P06.4)

The admitted consultation GET accepts only whole `status`/`stato` and
`inventory`/`inventario` aliases (outer whitespace and case ignored, 64 UTF-16
units maximum). Other text is rejected, never sent to interpretation or treated
as an action. It returns a detached typed passage plus its source scope/revision
from the existing read-only snapshot. Presentation delivery is distinct from
canonical state and operation receipts: no transcript row or delivery counter is
written, and repeating, displaying or discarding a passage changes no world
revision, turn, time, event sequence, resource, pending decision or RNG. Optional
durable transcript history remains a separate later presentation writer; its
identity/retry policy must not reuse canonical commits to track reading. See the
[HTTP contract](13-api-and-ui.md#exact-local-consultations-p064).
