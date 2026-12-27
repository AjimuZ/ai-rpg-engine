# Domain Model and Persistence

## 1. Identity and versioning

Use opaque identifiers for runtime entities. Every mutable entity belongs to a campaign. Content identifiers are namespaced, such as `sample:travel-ration`; a runtime item instance additionally has its own identity. Human-readable labels can change without changing identity.

Separate these counters:

| Counter | Meaning |
| --- | --- |
| `stateRevision` | Monotonic canonical revision; increments once per successful state-changing operation |
| `gameTurn` | Resolved in-world player actions; administrative or presentation changes do not increment it |
| `worldTime` | Campaign-relative elapsed time; independent of computer time |
| `eventSequence` | Monotonic append-only domain event ordering per campaign |
| `aiSessionNumber` | Number of the renewable AI context generation |
| `encounterRound` | Current tactical round inside one encounter |
| `operationVersion` | Journal updates for progress and delivery; not a world revision |

One game action can emit many events but advances the game turn once. An NPC combat action has its own state-changing operation and advances the combat scheduler; it does not add a human player game turn. A read-only consultation may create a transcript record without changing canonical revision, game turn, time, RNG, or event sequence.

## 2. Core aggregates

| Aggregate | Principal fields and responsibilities |
| --- | --- |
| `OwnerProfile` | Local identity, display preferences, administrative access; no Codex token material |
| `InstalledPack` | Pack ID, semantic version, content hash, schema version, ruleset constraints, provenance |
| `RulesetRevision` | Ruleset ID/version/hash, attributes, formulas, action and effect vocabulary, policy selections |
| `Campaign` | Owner, pack snapshot hash, ruleset hash, seed identity, revision, turn, time, mode, pending decision |
| `Actor` | Character/NPC/creature instance; origin definition, appearance data, location, public labels |
| `CharacterState` | Attribute values, trained skills, XP/level or advancement track, resources, conditions |
| `AbilityDefinition` | Costs, targeting, tags, predicates, effect graph, disclosure and generation constraints |
| `LearnedAbility` | Actor, definition version, unlocked rank, acquisition source, configured choices |
| `ItemDefinition` | Category, stack policy, slot tags, prices or valuation policy, validated rarity tier, effects, visual identity, provenance |
| `ItemInstance` | Owner/container, quantity, durability/charges, definition, bound/quest status, optional admitted appearance variant |
| `EquipmentAssignment` | Actor, slot ID, item instance; hand/slot compatibility and availability |
| `QuestInstance` | Definition/version, discovered state, objective progress, outcome, reward settlement identity |
| `LocationState` | Definition, spatial adjacency, discovered properties, dynamic conditions, last observed time |
| `FactionState` | Goals, relationships, reputation, clocks, known/public state |
| `Relationship` | Directed actor pair, dimensions, commitments, private/public disclosures, sources |
| `KnowledgeFact` | Typed claim, truth category, audience, source, valid time, supersession, confidence where meaningful. Since P09.1 split into `knowledge_claim` (proposition, privileged truth, disclosure, provenance, interval) and `knowledge_belief` (holder stance and acquisition), with `actor_sighting` for last known locations and `actor_commitment` for promises ([docs/08 section 4](08-memory-and-continuity.md#p091-typed-knowledge)) |
| `Encounter` | Frozen roster/profile, spatial state, initiative, round, current actor, lifecycle, objectives |
| `EffectInstance` | Source operation, rule definition, target, magnitude, timing, duration, stacking key |
| `RewardSettlement` | Unique source key, recipients, XP/items/currency, applied revision |
| `CampaignOperation` | Idempotency key, payload hash, base revision, lease/fence, statuses, result receipt |
| `DomainEvent` | Campaign sequence, event type/version, operation, causation, correlation, rule/source, payload |
| `NarrativeRecord` | Ordered attributed passages, message IDs, public speaker identity, audience, source events, submitted-player linkage, delivery revision |
| `Checkpoint` | Snapshot revision/hash, pending decision, memory references, combat state, RNG cursor |
| `MemorySummary` | Source event interval, source revision, audience, text, covered entities, freshness status. Since P22.13-C also chapters and books, which retell several of them |
| `AiSession` | Logical role, private thread reference, generation number, counters, source checkpoint hash. Since P08.3 its isolation key exists in memory as `SessionScope` (campaign, recovery generation, role, audience, pack and policy hashes) in the `ScopedSessions` registry ([docs/06 section 7](06-codex-integration.md#p083-session-scoping)); since P09.4 the durable record is `ai_session_record` (V17): line generation and predecessor, opening cause, retirement reason, turn/completed/context counters, rehydration basis and digest, and the verified checkpoint hash ([docs/08 section 7](08-memory-and-continuity.md#p094-renewal-triggers-session-records-and-rehydration)) |
| `AssetRecord` | Category, content hash, path/object reference, rights metadata, entity links, audience |
| `VisualIdentity` | Stable subject/definition identity, appearance/style revision, category, accepted asset reference and generation status |
| `AdventureWorkspace` | Stable adventure ID, title/genre/locale, specifications, admitted content revisions, managed media scope and owned campaigns |
| `AiJob` | Adventure/campaign/role/audience, source snapshot, dedup key, priority/budget reservation, attempt/deadline, lease/fence, terminal result and admission reference |
| `PlanningSnapshot` | Immutable selected facts, read/negative/query dependencies, author constraints and content/rules/policy hashes; not a full database copy |
| `QuestPlanArtifact` | Immutable versioned candidate/validated plan, branch predicates, dependencies, provenance and disposition; not a quest state transition |
| `PlanDependency` | Typed entity/field/source/query-epoch observation and expected version, visibility and branch relevance |
| `VoiceIdentity` | Scoped actor/narrator identity, approved voice recipe/model/reference rights and revision; no gameplay authority |

Definition entities are immutable per revision. Campaign instances may extend them using validated namespaced data. New generated definitions are campaign-scoped unless explicitly exported by the owner into a pack.

## 3. Database organization

P03.4 adds V4 `campaign_random_seed` and `operation_random_draw`. Seeds are created
lazily from JDK `SecureRandom`, retained as private database bytes and resolved by
campaign; `Campaign.seedIdentity` remains an opaque pinned label, never key material.
No seeds or historical draws are backfilled on upgrade. Both tables reject UPDATE
and DELETE. Draws have a unique `(campaign_id, operation_id, ordinal)`, a scoped
journal foreign key, bounded ordinal/value and a seed algorithm/version foreign key.
Reservation changes neither world counters nor journal versions. No mutable RNG
cursor is needed: the durable operation/ordinal set is the reservation ledger. Since
P07.5 the HMAC message uses the operation's draw stream (its own identity, or the
earliest equivalent attempt's identity) in place of the operation UUID, so an
equivalent new attempt reproduces retained values; legacy rows use their own identity.

The protocol `HMAC-SHA-256`, version 1, maps a private 32-byte campaign seed
and operation UUID/ordinal/bound to an unbiased integer in `1..sides`. The message
is ASCII `engine-draw-v1` followed by NUL, UUID high/low 64-bit words, ordinal,
sides and rejection counter (three 32-bit integers), all big endian. Counter starts
at zero; take the first unsigned 32 bits of each HMAC and reject samples at or above
`2^32 - (2^32 mod sides)` before modulo mapping. Ordinals are 0..127; sides are
1..2,147,483,647. Identity/version changes require a new protocol, never silent drift.

Proposed table families: `content_*`, `campaign_*`, `actor_*`, `inventory_*`, `quest_*`, `world_*`, `knowledge_*`, `combat_*`, `memory_*`, `ai_*`, `operation_*`, and `presentation_*`. Use explicit foreign keys and campaign-scoped unique constraints.

P03.1 implements the first migration, `V1__canonical_foundations.sql`, with ten foundation tables: `identity_owner_profile`, `adventure_workspace`, `content_revision`, `campaign`, `presentation_campaign_settings`, `actor`, `operation_journal`, `campaign_event`, `reward_settlement` and `campaign_checkpoint`. Campaign-owned relationships use composite `(campaign_id, id)` foreign keys, and a campaign pins a content revision of its own adventure, so cross-campaign and cross-adventure references fail in PostgreSQL. The canonical counters of section 1 live only on the campaign row; locale and presentation generations live in `presentation_campaign_settings`. Events, content revisions, checkpoints and reward settlements are immutable rows.

P03.2 adds `V2__campaign_bounds_and_versions.sql` without changing V1. The seven mutable tables (owner, workspace, campaign, presentation settings, actor, operation and new `actor_resource`) have a nonnegative `row_version`, initialized to zero and mapped with JPA `@Version`. Each UPDATE must advance it exactly once. This storage token is separate from every counter in section 1: Hibernate compares the expected version; raw SQL must likewise include `WHERE row_version = :expected` and reject a zero affected-row count. Incrementing alone is not a stale-read check. Owner profiles and workspaces are administrative scope roots; campaign-owned mutable entities derive owner/adventure scope through their campaign.

V2 freezes row identities, owner/adventure/campaign associations and creation provenance after insert; campaign content revision and seed are pinned. Resource identity, actor and content key are fixed. `actor_resource` has a composite actor/campaign foreign key, uniqueness on `(campaign_id, actor_id, resource_key)` and inclusive `minimum_value <= current_value <= maximum_value` bounds. Integer values and declared bounds use BIGINT; adjustments reject overflow or an out-of-range result without clamping, and unknown values are never inserted as zero. Resource revision cannot rewind. Rules/content determine the declared bounds and available resource keys; debt and inventory ownership are separate later entities.

Canonical counters and presentation generations cannot decrease, and a campaign state revision advances by at most one per row update. Committed journal statuses require both revision and receipt; other statuses require neither. Commit outcomes are write-once, terminal statuses cannot reopen, and `(campaign_id, committed_revision)` is unique while uncommitted NULL revisions remain distinct. Checkpoints and settlements also expose composite campaign/identity unique keys for later relationships. P03.3 adds the internal atomic commit/revision/outbox boundary described below; P03.4 adds draw records above. P03.5 adds the V5 campaign mutation lease/fence and startup journal recovery ([turn protocol §8](07-turn-protocol.md#8-interrupt-and-recovery-matrix)). P07.1 now supplies owner-scoped admission/status APIs. Java owns the full lifecycle transition table. Scoped repository methods are persistence primitives; future application boundaries must authorize owner/adventure/campaign before calling them, and must not expose inherited unscoped repository methods.

JSONB object bounds use UTF-8 bytes of PostgreSQL's normalized text rendering: pending decision and reward payload 16,384 bytes, receipt and event payload 65,536 bytes, checkpoint snapshot 8,388,608 bytes. Java rejects oversized input early; JSONB whitespace/escape normalization can change the byte count, so the database remains authoritative. Larger exports/media belong outside these payloads. The constraints, boundary values, races and populated-upgrade checks pass in the full backend verification on PostgreSQL 18.6 (24 October 2026); see the [evidence scope](15-quality-and-acceptance.md#1-evidence-policy). The other table families above remain later work, except the P03.6 preparation
foundation verified on 24 October 2026. Its V6 rows store immutable snapshots,
plan versions/dependencies/admission receipts, fenced jobs/attempts and query epochs.
Snapshot inputs carry assembler revision, recovery and presentation tokens; admission
must retain their complete manifest. Since P07.6 typed row-version dependencies are
evaluated; raw predicate and constraint rows still fail closed. Since P08.7 the quest-plan
validator evaluates typed plan predicates and compiles them onto the reads they cite. A
retained manifest entry may then be narrowed from whole-artifact to the citing branches,
or to observed only (`BRANCH` severity with an empty `branch_refs`, guarding nothing), with
no schema change. These internal services expose no gameplay endpoint.

V6 adds `ai_job`, `ai_job_attempt`, `planning_snapshot`, `query_epoch`,
`quest_plan_artifact`, `plan_dependency`, `plan_admission` and `plan_disposition`.
Composite keys bind jobs to their adventure/campaign, snapshots to the campaign's
pinned content, and plans/dependencies/receipts to scoped attempts. Snapshot digest
inputs include the full selected state, source references, typed dependency manifest,
audience, source counters and policy/content hashes. Selected state and plan bodies
are bounded to 65,536 normalized JSONB bytes; manifests allow at most 512 typed
dependencies and 65,536 bytes. Artifact versions, snapshots, dependencies and
admissions cannot be rewritten; dispositions append a new sequence. Job attempts
retain write-once runtime/result/outcome history, a finite retry budget and a fence
that increases on claim/release. `campaign.recovery_generation` is independent of
canonical revision and advances on database restore. Usage counters are durable
accounting primitives. Since P08.6 global admission uses the separate inference ledger
(V14 `inference_task`: rolling estimated-usage quotas, queue places and the single turn
permit; [docs/06 section 12](06-codex-integration.md#p086-durable-fair-scheduling));
`AiJob` budgets stay per job.

P03.3 adds `V3__canonical_outbox.sql` and the internal `CanonicalCommitService`. A bounded immutable resolved plan commits world counters/mode/decision, typed resource adjustments, ordered events, settlements, a backend-built receipt and outbox intents together. The service serializes by campaign, rechecks snapshot tokens, rejects ambient transactions and returns only after COMMIT. Outbox kinds are `PUBLIC_STATE` and optional `NARRATION_REQUIRED`; envelopes contain only identity, campaign, operation, committed revision, kind and creation time. `(campaign_id, operation_id, kind)` is unique; a deferred composite foreign key requires the referenced journal outcome to be committed at the same revision. Rows cannot be updated/deleted. Historic operations receive no fabricated outbox records on upgrade. Delivery state/retention and workers are later work. See [commit contract and bounds](07-turn-protocol.md#5-canonical-commit).

Core state is relational. Immutable compiled content and event payloads may use JSONB with an explicit schema version. Store large media on disk under managed identifiers, keeping metadata and hashes in PostgreSQL. Do not store arbitrary user-supplied paths as trusted URLs.

Minimum indexes include campaign/revision, campaign/event sequence, operation idempotency key, current actor and encounter, knowledge audience/entity, quest source settlement, source-summary event range, and owned item/container. Full-text indexes support lore and event retrieval. Indexes must be justified by measured query plans later.

### Durable command admission (P07.1)

No new migration is needed: `operation_journal` already stores the campaign/request
unique key, payload hash, base revision and lifecycle/outcome, while V5 stores the
campaign permit and monotonically increasing fence. Admission uses these existing
rows in one transaction, locking owner before campaign and inserting the journal
before its lease foreign key. A matching identity/hash replays without a new permit;
a different hash conflicts, and a fresh command must target the exact revision.

The two-live-permit owner cap spans adventures and applies equally to new admission,
internal acquisition/reacquisition and renewal serialization. Committed release and
startup retirement preserve the fence high-water mark. Scope never derives from
client owner fields. Read-only status exposes a detached allowlist, excluding raw
receipt/payload/hash and worker capabilities. The service retains the hash, not
unfinished intent: restart does not automatically rerun a command. See the
[admission contract](07-turn-protocol.md#p071-durable-admission) for normalization,
bounds, expiry classification and the later semantic/worker boundary.

### Typed command boundary (P07.2)

The sealed exploration intention types (`MOVE`, `WAIT`, `SPEAK`) are closed data,
not generic entity patches. The acting character derives from immutable
`campaign_creation`, not a submitted actor ID or display name. A new command's
canonical byte snapshot is both hashed and decoded; input mutation cannot cause
one payload to be journaled while another is validated. Typed/common semantic
checks and journal/lease admission share the campaign lock and transaction.

Registered player commits additionally require immutable `CommandIntent` evidence
matching the journal's owner scope, request, type, revision and payload hash. Current
mode/decision/player/recipient eligibility is rechecked in the canonical transaction;
a prior admission is never unconditional authorization. Historical matching retries
and committed receipt replay remain read-only and precede newer eligibility checks.
No schema migration, fabricated legacy player binding or background-artifact world
write is added. P07.3 adds the current-state rules below and P07.4 the local
execution after them. See the [closed payloads and transaction
contract](07-turn-protocol.md#p072-typed-intentions-and-atomic-common-semantics).

### Command rules (P07.3)

Rule premises are read from committed rows under the campaign lock at admission and
again at canonical commit: `actor.location_id` for position and co-presence,
`learned_ability` for ownership, `character_state.skills` for skill ranks and
`actor_resource` (current above minimum) for affordability. Authored facts come from
the campaign's pinned sealed closure: location links with their `accessible` flag,
`knowledge: secret` on locations and NPCs, and ability prerequisites, costs and
target policy. Identities are canonical, exactly as creation stores them: root IDs
unqualified, dependency IDs `pack#id`. Resource keys stay unqualified and belong to
the creation profile's declaring pack, so a cost declared by another pack's
vocabulary is never charged to a same-named resource. Secret definitions fail closed
unless a typed reveal discloses them to the player (P09.1: a current `TRUE` `EXISTS` claim
that is common knowledge or that the player knows or believes). At commit, every resource change and event
actor must belong to the intention's participants (player plus recipient/targets).
No table, trigger or migration is added; the immutable compiled rule facts are an
in-memory cache keyed by sealed revision. See the
[rule contract](07-turn-protocol.md#p073-current-state-rule-validation).

### Local command execution (P07.4)

A fresh registered intention moves `ACCEPTED → PLANNING → VALIDATING` and then to
`COMMITTED`, `REJECTED` (rules refused it after admission) or `FAILED_BEFORE_COMMIT`
(any other failure), always releasing its lease. Calculated effects are typed: resource
deltas read at row version, and the new actor `Placement` effect that updates
`actor.location_id` under its row version. Each commit appends ordered v1 events
(`ACTOR_MOVED`, `TIME_PASSED`, `SPEECH_DELIVERED`, `ABILITY_USED`, `RESOURCE_SPENT`,
`EFFECT_RESOLVED`) attributed to the player, advances the game turn once, clears the
pending decision (removing the starting marker), writes a receipt with calculation
inputs and draw references, `PUBLIC_STATE` and `NARRATION_REQUIRED` outbox intents, and
bumps the `actor:<uuid>` query epoch of every actor whose placement or pools changed.
Resource keys are applied only to actors whose origin belongs to the ability's pack;
others are recorded as unaffected. No table, trigger or migration is added. See the
[execution contract](07-turn-protocol.md#p074-local-action-execution).

Since P22.4-B (V43) `actor.known_as` holds the public label of a person whose name is to be learned, null for everybody else. It
is set when the campaign is created and never changes. `actor.display_name` stays the real name. What a viewer calls a person is
the answer of the SQL function `actor_name_for(viewer, actor)`, which reads the claims and beliefs of the knowledge ledger
([ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md)). A query for a player must not read
`display_name` of another actor.

Since P15.1-A an NPC's `actor.location_id` has one more writer. Its pack `schedule`, applied by the
commit itself after the plan's effects, updates it under the row version read in the same
transaction and bumps `actor:<npc>`. This is an engine rule over committed world time. It is not a
resolver `Placement`, so participant attribution does not apply to it, and no event announces it.
Witness and report sightings are written through the knowledge ledger in the same commit
([ADR 0049](adr/0049-npc-schedules-witnesses-and-first-hand-reports.md)).

Since P22.5-B the same commit also starts the rumors that are due and lets them travel along the report routes, as ordinary claims
and `RUMORED` beliefs of the people who hear them. A sighting stays first-hand, while a rumor goes on from whoever heard it
([ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md)). No event announces that it travelled.

Since P22.6-A (V45) `actor.life_status` says whether a person of the world is `ACTIVE`, `AWAY`, `CAPTIVE` or `DEAD`
([ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)). Somebody away or dead has a null `location_id`, by a
check constraint, so no query for who is present finds them. `actor_life_change`, keyed by `(campaign_id, actor_id, change_id)`, is the
immutable history: `status_before`, `status_after`, `fact_ref` (the pack fact that tells it), `changed_revision`, `changed_world_time`
and `event_sequence`, an event of the same revision. There is at most one change of a person per revision. A trigger refuses a status
whose change is not recorded at the campaign's current revision, and every change of somebody `DEAD`. The commit writes these
changes before clocks, relationships and routines, and a captive or somebody who comes back is placed there. The status is a fact of
the world, never part of a player projection.

Since P22.6-B (V46) `actor_episode`, keyed by `(campaign_id, actor_id, event_sequence)`, says what each person of the world remembers
([ADR 0081](adr/0081-people-remember-what-they-were-part-of-or-saw.md)): `role` (`TARGET`, `WITNESS`, `TOLD`), `kind`, `noticed`
(whether the player's character saw them there), `pinned`, `location_id` (null when unknown, always for `TOLD`), `episode_revision` and
`episode_world_time`. Rows are immutable and copy nothing of the event. Triggers refuse an event of another revision, an event that is
not `PUBLIC`, and anybody but a living NPC. The commit of a player's intention writes them last, when every rule of the world has moved
people. The narrator's memories read who was there and noticed. Since P22.7-C the latest noticed `TARGET` row of a person also says up to which
commit the player knows their bond ([ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md)); no player projection shows the rows themselves.

Since P15.1-B a companion's `actor.location_id` has a third writer. When the acting player's `ACTOR_MOVED` starts where
the companion stands, the commit moves the companion to the same destination under its row version and bumps
`actor:<npc>`, and the companion's schedule does not apply. V33 adds `relationship_change`, keyed by
`(campaign_id, changed_revision, ordinal)`. Each row is one change of an NPC's bounded dimension toward another actor:
`holder_actor_id`, `subject_actor_id`, `dimension_id`, `cause` (`SPOKEN_TO`, `GIFT`, `TRADE`, `PROMISE_KEPT`,
`PROMISE_BROKEN`), `cause_event_sequence` (an event of the same revision, checked by trigger), `commitment_id` (set
exactly for promises), `delta`, `value_before`, `value_after` (different, both in -100..100), `membership` (`JOINED`,
`LEFT` or null) and `changed_world_time`. Rows are immutable. The current value is `value_after` of the latest row, or
the authored initial value when there is none. V47 (P22.7-A) adds the causes `QUEST_ENDED`, `ENCOUNTER_ENDED` and `DEED`, and `cause_ref`,
which names the quest, the fight or the deed exactly for those three; `ordinal` goes up to 255
([ADR 0083](adr/0083-bonds-follow-what-the-player-does-not-how-often.md)). A stage of a bond has no row here: the event `BOND_DEEPENED` is
its only record, and V48 (P22.7-B) allows one for each stage between two people ([ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)). Companion membership is derived from that value, so no separate table
records it ([ADR 0050](adr/0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md)). Only
content that enables the `relationships` module writes here.

Since P22.9-C (V49) `book_page_mark`, keyed by `(campaign_id, section, ref)`, holds what the player keeps beside the in-game book:
`opened_revision`, `pinned`, `note`, `shared` and `mark_version`. An empty `ref` stands for the whole section and has neither bookmark nor note. It
is not part of the world: no revision, event or rule depends on it
([ADR 0090](adr/0090-what-the-player-keeps-beside-the-book-is-not-part-of-the-world.md)).

V50 (P22.7-D) adds `campaign_romance`, one row for each campaign in which the player decided about romance: `enabled`, `adult_confirmed`
(required while it is on), `farthest` (`INTERESTED`, `COURTING`, `TOGETHER`, `COMMITTED`) and `reserved`. Without a row it is off. Like the
marks it belongs to the player, but the rule gate reads it. A step of a romance has no table: the events `ROMANCE_ANSWERED` and
`ROMANCE_ENDED` are its only record, and that a person stepped back is read from `relationship_change`
([ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)). `actor_episode.kind` gains `COURTED`, `ROMANCE` and `PARTED`.

V51 (P22.10-B) adds no table: a unique index on `campaign_event` lets a campaign tell each dated event of its calendar once
([ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md)).

V52 (P22.10-D) adds one column, `actor_commitment.from_world_time`: when a meeting begins ([ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md)). It is
set only on a promise whose subject is a location and whose `due_world_time`, the end of the meeting, is later; it is frozen like the terms.
Two people have at most one open meeting.

V53 (P22.11-A) adds no table and no column. Three unique indexes on `campaign_event` keep the moments apart: one beginning in a revision, one
event for each offer, one final end ([ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)).
`relationship_change` gains the cause `MOMENT_CHOSEN`, whose `cause_ref` is the moment.

V54 (P22.11-B) adds no table and no column: `actor_episode.kind` gains `SCENE`, a moment that only told something, and `CHOICE`, what the
player decided in one. The people of `withActorIds` have it as `TARGET`; a moment that passes is nobody's memory.

V55 (P22.11-C) adds no table and no column. A unique index on `campaign_event` lets a route of the story end once in a campaign, and the
check of `book_page_mark` knows the section `endings` ([ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md)).

V56 (P22.12-B) adds no table and no column. A unique index on `campaign_event` refuses the same standing twice in one round of a contest
([ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)). `actor_episode.kind` gains `CONTEST`, how one ended, and
`relationship_change` the cause `CONTEST_ENDED`, whose `cause_ref` is the person's own name for the contest.

V57 (P22.13-C) adds no table. `memory_summary_job.kind` says what a job writes and is frozen like its range. `memory_summary.kind` may also be
`CHAPTER` or `BOOK`, for the audience `public` only; such a row may name 4,096 events instead of 64, and more sources and entities, because it has
those of all its parts ([ADR 0106](adr/0106-chapters-retell-summaries-and-books-retell-chapters.md)).

V58 (P22.13-D) adds `campaign_story_memory`, one row for each campaign in which the player decided about the story memory: `enabled`. Without a row it is
off, and no model is asked for a summary, chapter or book of that campaign. Like `campaign_romance` it belongs to the player: no
revision and no event. An export holds the row; a restored copy does not get it
([ADR 0107](adr/0107-the-player-turns-the-story-memory-on.md)).

V59 (P22.16-B) adds no table. `encounter_participant.struck` counts the strikes aimed at a participant in the round in progress, hit or miss. Only fights
entered with combat revision 2 or later count, and a new round begins from zero ([ADR 0109](adr/0109-a-fight-keeps-the-combat-rules-it-began-with.md)).

### Stream, cancellation and presentation jobs (P07.5)

V11 adds, without backfilling history:

- `operation_journal.attempt_key` (SHA-256 of the normalized intention and base revision)
  and `draw_stream_id` (scoped self-reference to the earliest equivalent attempt), both
  fixed at insert and null for legacy rows.
- `campaign_stream_head` (per-campaign monotonic high-water sequence, never deleted) and
  `campaign_stream_message` (sequence, recovery generation, operation, operation version,
  message type, status, state revision). An `AFTER INSERT OR UPDATE OF status` trigger on
  the journal appends one message per status change in the same transaction and keeps the
  newest 1000 per campaign; messages reject UPDATE.
- `presentation_job`: one `NARRATION` job per committed operation (unique per operation,
  deferred foreign key to the committed journal revision), `QUEUED → RUNNING →
  DELIVERED | PENDING` with `RUNNING → QUEUED` retries, attempts 1..5 (engine default 3),
  a fence that steps exactly when the lease holder changes, write-once cancellation request
  and outcome, frozen identity, no deletion and terminal `DELIVERED`/`PENDING`.

None of these rows is world state: they never advance revision, turn, time, event
sequence or resources. Cancellation, presentation settlement and recovery change only
journal statuses, permits, job rows and (through the trigger) stream messages. See the
[delivery contract](07-turn-protocol.md#p075-public-stream-cancellation-and-presentation-jobs).

V26 (P05.7-B.1.1) adds `presentation_event`: one immutable row per admitted cue, keyed by campaign,
operation and ordinal (0..15), with a foreign key to the journal's committed revision, a kind
(`SCENE`, `POSE`, `LINE_AUDIO`), the typed references of that kind and an actor of the same campaign.
An `AFTER INSERT` trigger appends one `presentation.event` row to `campaign_stream_message`, whose new
`presentation_ordinal` names the cue, through the same head and retention as the journal trigger. A
partial unique index allows one message per cue. Retention removes messages only, so a cue stays
recorded and is never announced again. These rows are not world state either.

### Plan admission gate and activation (P07.6)

V12 adds, without backfilling history:

- `plan_reference_version(campaign, reference)`: a read-only evaluator for the closed
  typed-version grammar `actor:`, `resource:`, `item:`, `character:` (ENTITY_FIELD) and
  `known-fact:`, `known-quest:` (FACT) followed by a lowercase UUID. It returns the row's
  storage `row_version`, or null for a malformed, unsupported, absent or foreign reference.
  `plan_dependency_fresh(campaign, dependency)` combines it with query epochs; predicates and
  CONSTRAINT rows are never fresh.
- `plan_admission.gate_version` and `checked_references` (sorted entity, content and
  author-constraint references, at most 32,768 bytes); both are set together by the
  transactional gate and stay null on receipts written before V12.
- `plan_activation`: one immutable row per artifact branch an ordinary committed command
  used (primary key artifact + branch), scoped to the artifact's campaign and the citing
  operation, with a deferred check that the operation committed at the recorded revision.

Admission, invalidation and activation checks are metadata: they never write world rows,
counters, rewards, draws, events or outbox intents. The canonical commit invalidates
artifacts whose recorded epoch or row version it changed and records the branches a
trusted resolver cited; the plan itself supplies no effect. See the
[admission contract](07-turn-protocol.md#p076-plan-admission-and-activation).

### Campaign creation (P06.1)

V9 introduces `character_state`, `item_instance`, `learned_ability` and immutable
`campaign_creation`. The internal creation service authorizes owner/adventure,
loads sealed original bytes, checks the pinned ruleset and validates the manifest's
profile before inserting the campaign, player actor, allocations, full resources,
starting stacks/abilities and presentation locale in one transaction. Request IDs
are scoped to the adventure; exact retries return stored identities and changed
payloads fail. Creation starts at revision, turn and event zero, and at time zero or, since P22.10, at the hour the
pack's calendar sets. It makes no draw, job or narration call. Legacy campaigns receive no invented character rows.
Since P15.7-A ([ADR 0070](adr/0070-a-campaign-starts-with-the-npcs-of-its-packs.md); written, not compiled, not run) the same
transaction also inserts one `actor` of kind `NPC` per NPC definition of the pinned closure, with the canonical definition ID,
the authored location (or, since P22.10, where its schedule puts it at the hour the campaign begins), the name in the campaign's language
and `created_revision` 0.

The full backend packaged verification passes 290 tests on PostgreSQL 18.6,
including creation/rollback/retry, populated upgrade, protected HTTP and separate-JVM
restart coverage. HTTP ownership is server-configured, never selected by a client;
see [local admission](14-security-and-operations.md#4-application-http-boundary).
P06.3 stores a versioned `STARTING_SITUATION` pending marker atomically at creation.
It contains no prose, selected action or branching script. State/continue resolve
only the pinned public entrypoint in the saved narrative locale, retaining actual
language/fallback metadata and typed free-input decision metadata. Cleared or
unsupported decisions and legacy saves receive no invented starting presentation.
Equipment state and its rules arrived in P10.1 and the item commands that change inventories in P10.2 (below). The commands that spend growth points and take loot followed in P13.6 ([ADR 0092](adr/0092-experience-and-loot-change-hands-only-in-a-canonical-commit.md)).
Creation verifies the complete pinned sealed dependency closure before writing;
external profiles, skills, locations and grants resolve in their declaring pack.
Dependency IDs persist as `pack#definition`; root IDs retain their local form.
An external profile uses its own pack's attribute/resource rules. Closure bounds
and conflicting-version rejection are defined in the [pack contract](09-adventure-packs.md).
Initial grants are explicit authored grants, not ability
use. Attribute cost is above declared minima, skill cost is total ranks; omitted
values use minima/zero and unspent points are allowed. Repeated starting item
grants aggregate into one bounded stack, so duplication cannot bypass `maxStack`.

### Player read projections (P06.2)

`CampaignProjectionService` authorizes owner/adventure/campaign before reading
children and resolves the player through immutable `campaign_creation`, never
by display name or a client-supplied actor. Reads use an independent read-only
repeatable-read transaction. The response allowlist excludes raw pending
decisions, internal events, seed references, planning artifacts and other actors.
V10 adds bounded `campaign_known_fact` and `campaign_known_quest` records with
composite actor/campaign foreign keys, audience indexes and version guards.
These hold only explicitly revealed player text and confidence/objective/status;
secret authored truth and quest graphs stay elsewhere. No legacy knowledge is
backfilled. Canonical reveal writers remain later command work and
must persist their evidence and these audience records atomically. Experience has its own
record in `character_state` (V39), written by the commit that settles it (P13.6-C) or that spends its points (P13.6-D).

### Character rules and state (P10.1)

V18 adds `actor_condition` (one row per actor and condition: stacks 1–10, remaining rounds
1–10,000, applied and updated revision) and `equipment_assignment` (one row per worn item
instance: slot, hands, equip revision), plus a unique `item_instance (campaign_id, actor_id, id)`
that lets an assignment prove the instance belongs to the same actor. Nothing is backfilled: an
older save has no conditions and nothing equipped. Both tables are character state, not events;
they change only through `CharacterService`, which checks the campaign's pinned
`CharacterRuleCatalog` and runs inside the caller's transaction ([ADR 0023](adr/0023-character-rules-and-equipment-constraints.md)).

- **Sheet.** The effective attributes (stored base plus per-stack condition modifiers, held inside
  each attribute's declared range), skill ranks, derived statistics and active conditions are
  recomputed from committed rows on every read; nothing derived is stored. A derived statistic is a
  pure function of attributes and skills, its result must lie in the bounds declared by the pack, and
  a statistic whose attributes the actor lacks is absent.
- **Vocabulary.** Attribute ranges, derived statistics, hands and slots come from the pack that
  declares the actor's creation profile; skills, abilities, items and conditions use canonical
  identities (`pack#id` for dependencies). An item whose slot key is missing from that vocabulary is
  not wearable.
- **Equipment.** Wearing checks slot existence, tag compatibility, slot capacity and the actor's total
  hands together and reports every violated constraint. An equipped instance cannot be transferred
  (foreign key) until unequipped, an equipped item must not stack, and the database bounds stack size
  and total hands at four even for a stray writer. Only an explicit `equipped: true` starting item is
  worn at creation.
- **Conditions.** Application follows the definition's `none`, `refresh` or `stack` policy and its
  `maxStacks`; elapsed rounds shorten durations and delete exhausted rows. A rest removes the conditions its
  policy lists (P10.4). Condition ticks over rounds and the effect of world time on durations are later work (P11).
- **Abilities.** `learnAbility` checks the pinned skill ranks and prerequisite abilities against the
  actor's stored skills and learned abilities, then records rank 1 with the acquisition revision.
  Advancement is a separate operation: since P13.6-C a settled fight or an ended quest raises the player's
  experience and level, and since P13.6-D `ADVANCE_CHARACTER` spends the points on one rank, attribute point or
  ability. The commit learns a bought ability through `learnAbility`, so its prerequisites are checked again.
- **Rarity.** The catalog carries the declared tier ID of each item and no appearance data, so
  artwork, price and inspection cannot change a tier, slot, hands, tags or bonus.

### Item commands and creation (P10.2)

V19 adds the append-only `item_creation` ledger. The item commands (`USE_ITEM`, `EQUIP_ITEM`,
`UNEQUIP_ITEM`, `TRANSFER_ITEM`, `TRADE_ITEMS`) and the executable `createItem` effect change inventories
only through an `ItemPlan` that a canonical commit applies beside the events that announce it
([ADR 0024](adr/0024-atomic-item-commands-and-source-linked-creation.md)).

- **Conservation.** For every definition, the net unit change of the instance mutations equals the
  units declared as created minus those declared as consumed (`ITEM_USED`, `ITEM_SPENT` for an activity or a choice, and `ITEM_TAKEN`
  after a lost fight). A transfer or trade creates and destroys
  nothing. The plan proves this when it is built, and the writer guards every update and delete with the
  exact owner, quantity, definition and storage version that were read; a stale plan rolls the whole
  commit back.
- **Ownership.** An instance has exactly one owner. Moving the rest of a stack reassigns the same
  instance (a unique item keeps its identity and artwork); otherwise units fill the receiver's open
  stacks of the definition in ascending identity order and then open new stacks. A worn instance cannot
  be given, traded or consumed (rule gate and equipment foreign key).
- **Creation ledger.** Every created unit has a row naming the operation, the announcing event, a source
  kind (`EFFECT` keyed `<operation>#<effect path>`, or `REWARD` keyed by a settlement of the same commit),
  the recipient, definition and quantity. Rows are immutable, unique per source, recipient and
  definition, and have no foreign key to the instance, so history outlives a consumed stack.
- **Trade.** Items carry an optional explicit `value`; the counterparty accepts iff every item is priced
  and it receives at least the value it gives. Currency is an item with a value.
- **Merchants (P17.1-D.3).** `BUY_ITEMS` and `SELL_ITEMS` exchange goods for the merchant's currency at the prices its pack fixes
  ([ADR 0088](adr/0088-a-merchant-sells-what-it-holds-at-pinned-prices.md)). Both sides hold what they give, so a deal is two
  transfers and writes no ledger row.
- **Events (version 1).** `ITEM_USED`, `ITEM_CREATED` (internal when the recipient is not the player),
  `ITEM_TRANSFERRED`, `ITEM_TRADED`, `ITEM_EQUIPPED`, `ITEM_UNEQUIPPED`; resource effects of a use reuse
  `EFFECT_RESOLVED`. Receipts list the player's own item lines.

### Encounters (P11.1)

`encounter` (V22) is the `Encounter` aggregate's frozen part and its lifecycle cursor
([ADR 0028](adr/0028-encounter-lifecycle-frozen-profiles-and-zone-graph.md)). A row is written only by the
`ENGAGE` commit, beside its `ENCOUNTER_STARTED` event, and starts at phase `ENTERING`, round 0. It pins the
template, location, content revision and ruleset hash, the resolved combat profile and the frozen definition
(zones, edges, escape zones, objectives, opening policy and target, defeat policy, roster) as canonical JSON with
their SHA-256; none of these columns ever changes. Phase, round and opening-strike status move only along the
docs/11 state machine (a trigger mirrors `EncounterPhase`), and a campaign has at most one active encounter.
`encounter_participant` holds the roster: the player at ordinal 0 backed by its actor (Health and Focus stay in
`actor_resource`) and each template participant with encounter-local Health and Focus, a side, a zone and a
status (`ACTIVE`, `DEFEATED`, `ESCAPED`, `SURRENDERED`). Initiative, activations, action points, reactions and
effect timers were added by P11.2 to P11.4. Since V32 (P11.6-A, [ADR 0037](adr/0037-the-operational-checkpoint-records-the-active-encounter.md))
the operational checkpoint records the active encounter with all of these and the world time at which the round in progress ends;
a campaign without an active encounter still records `"encounter": null`.
Since P11.5 ([ADR 0032](adr/0032-terminal-predicates-from-committed-state.md)) the scheduler stores `OUTCOME_PENDING` when
a terminal predicate holds. No column stores the outcome: it follows from the row and is stated by a public event. The cursor
stays set when the fight ended inside a round, and is empty when it ended at a round end. Since V30
([ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md)) the row also holds `open_offer`, the one set of terms waiting
for the player's explicit answer, only at `AWAITING_ACTION`, and `agreement`, the accepted truce, only with the outcome it causes
and never changed. `SURRENDERED` is set only by accepted terms and is never undone; a surrendered participant keeps its Health and
holds no stance or effect. Since V31 ([ADR 0034](adr/0034-ready-equip-and-assess-in-a-fight.md)) the player's participant row also
holds `readied`, the Guard, armor, attacks and worn items its last Ready/equip action left, which replace the frozen values for the
rest of the fight; only an actor-backed participant can hold it, and once set it is replaced, never removed. The equipment
assignment itself stays in `equipment_assignment`, changed by the same commit. Since P11.5-C.2
([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)) the frozen `definition` also holds the template's `disengagement` when it is
not the default stalemate, and the end of round `roundCap` is itself a terminal predicate, so no row waits at a round end; a
withdrawal changes only the player's zone, never a status. Since P11.5-C.3
([ADR 0036](adr/0036-explicit-settlement-and-the-return-to-narrative.md)) the player's settlement moves the row from
`OUTCOME_PENDING` through `SETTLED` to `NARRATIVE_RESUME`, clearing the cursor, and clears every participant's effects and stance; the
row then stays as history, inactive, and the campaign returns to `EXPLORATION` in the same commit. Still no column stores the outcome:
the public `ENCOUNTER_SETTLED` event records it with the final standings and the effects that ended.

`encounter_plan` (V41, [ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)) holds one immutable
row per finished encounter preparation: a composition the runtime proposed, an authored template unchanged, or no fight. It is not
canonical world state. A plan names its template, the chosen opponents with their zones, the identity the fight will have and the
hash of the admitted definition, and it is usable only at the campaign revision and recovery generation it was made for. Its cause,
diagnostic code, difficulty and threat cost are private. Encounter preparation writes it, off by default, and `ENGAGE` may name it; the
encounter it starts keeps the reserved identity and does not refer back to the row.

`combat_reply` (V42, [ADR 0069](adr/0069-a-runtime-assists-a-fight-without-deciding-it.md)) holds at most one generated reply per committed speech or
declared action of a fight. It is presentation, not canonical state: no rule, event, receipt, memory or narration reads it. A row
names its operation, the revision and recovery generation it answers, the addressed participant and the operation's last event. It
goes from `QUEUED` to `RUNNING` and ends `SHOWN`, with the validated lines, their language and the speaker's name, or `SILENT`, with
a private cause and code. No prompt is stored. The combat assistance writes it, off by default. Like `encounter_plan` it has no
foreign key, and a campaign restore leaves it out.

Since P11.2 (V23, [ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)) the
encounter row also holds the tactical cursor: `actor_cursor` (initiative rank of the acting participant) and
`action_points` (its remaining points), both set exactly while an activation is in progress, `speech_used`
(speech-only utterances of the current activation) and `passages` (passage states set by declared scene
actions). Each participant row holds its `initiative` total and `initiative_rank`, written once before the first
round opens, and its `reactions` left this round. `EncounterWriter.state` reads these back with the frozen
profile, zone graph and declared actions into an `EncounterState`; `CombatScheduler` turns a tactical intention
into a `TacticalPlan` whose steps the commit writes one row version at a time.

Since P11.3 (V24, [ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)) a participant
row also holds `guarding`, and `status` and `health_current` move with the fight: zero Health is `DEFEATED`, which
never returns. The frozen profile holds armor, defenses and `attacks`. The player's Health stays in its
`actor_resource` pool, read relative to the pool's minimum; ammunition stays ordinary item units.

Since P11.4 (V25, [ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)) a participant row also holds `effects` (its active instances: definition, source, application sequence, units left, stacks, absorption, the actor whose next activation ends it), `reaction_policies` and `ability_uses`, as canonical JSON, and the encounter row `effects_applied`, the application counter that orders simultaneous effects. The frozen definition holds the definitions those instances name. Every value stays bounded in storage, a stored use and the counter never go back, and only a standing participant can hold an effect.

### World clock, travel and rest (P10.4)

`campaign.world_time_seconds` is the in-world clock: whole seconds since the campaign began, copied onto every
event and checkpoint. V21 bounds it (at most 3,155,760,000, one hundred 365.25-day years) and lets it change
only in an update that also advances `state_revision`, by at most 86,400 seconds
([ADR 0026](adr/0026-bounded-world-clock-travel-duration-and-rest.md)). It is changed in exactly one place, the
canonical commit, from the resolved plan's elapsed time; every read leaves it alone. `WorldClock` converts it to
a calendar reading (day from 1, hour, minute, second) for presentation.

Since P22.10 a new campaign begins at the hour its pack's calendar sets, 0 without one
([ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md)). The counter still says what the clock shows; time played is the
difference from that start, which conditions and faction clocks use. `WorldCalendar` reads the counter in the pack's words and stores
nothing.

- **Travel.** A location link's `minutes` is the elapsed time of a move along it. `ACTOR_MOVED` records `seconds`.
- **Waiting.** At most four hours per command.
- **Rest.** `REST` applies a pack `rest` policy: recovery per resource (clamped to the pool maximum), removal
  of listed conditions through `ResolvedCommit.ConditionRemoval`, and one recorded percentile draw when the
  policy can be interrupted. Events `REST_COMPLETED`/`REST_INTERRUPTED`, `RESOURCE_RECOVERED` and
  `CONDITION_REMOVED` (version 1).

- **Activities (P22.10-C; written, not built, not run).** `DO_ACTIVITY` spends the authored minutes of a pack's `activities` rule on
  something at the player's place ([ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md)). It pays the costs, uses up
  units of items and applies effects that work outside a fight. No table is added: how often it was done is the number of its
  `ACTIVITY_DONE` events, by day or in the campaign. Since P22.12-A an activity may be an attempt
  ([ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md)): the same event then holds the figures, the dice and whether it succeeded.
  Since P22.12-C it may find facts out ([ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)), which are stored like facts
  that somebody told, and an objective of a quest may ask for such a fact.

- **Contests (P22.12-B; written, not built, not run).** `CONTEST_STEP` takes one step to win a person over
  ([ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)). No table is added: how far a contest has come, which wants were
  given and whether it is over are read from its `CONTEST_STEP` events. The person remembers how it ended.

- **Defeats (P22.12-D1; written, not built, not run).** An encounter may say how the story goes on when the player loses or surrenders
  ([ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)). No table is added: `ENCOUNTER_STARTED` names the way that counts, and the
  settlement reads it back from there. It may move the character, pass time, raise their Health and take items they do not wear. The memories
  of what happened before that move hold the place of the fight and the people who stood there. Since P22.12-D2
  ([ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)) it may leave a debt: an open promise of the player whose subject is the item. That it is
  a debt, and how many units it asks for, is read from its `PROMISE_MADE` event, so no column is added.

- **Meetings (P22.10-D; written, not built, not run).** `ARRANGE_MEETING` asks a person to be at a place in one part of one day. A yes is an
  open promise of the player with a beginning and an end; while it lasts, `NpcWorld` places the person there instead of where their schedule
  would ([ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md)).

- **Moments (P22.11-A; written, not built, not run).** A pack's `anchor` definitions are scenes that begin by themselves after a command, at most
  one each time, and `CHOOSE_MOMENT` answers the open one ([ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)).
  No table is added: which one is open, how often it was offered and how it ended is read from `MOMENT_BEGAN` and `MOMENT_ENDED`.
  Since P22.11-B the narrator is told which one waits, and the people it is about, if they are there, remember what the player decided.
  Since P22.11-C a moment without choices can be an ending: `ENDING_REACHED` holds its epilogue and the route it closes, and the campaign goes
  on ([ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md)).

### Faction clocks (P15.2-B)

V34 adds `faction_clock_change`, keyed by `(campaign_id, changed_revision, ordinal)` with ordinal 0..31
([ADR 0052](adr/0052-faction-clocks-record-each-caused-change-with-bounded-catch-up.md)). Each row is one change of a
faction clock declared by the pinned content:

- the clock: `faction_id` (canonical) and `clock_id`;
- the cause: `cause` (`WORLD_TIME`, `QUEST_ENDED` or `CLOCK_COMPLETED`) with `due_world_time`, plus `cause_quest_id` and
  `cause_event_sequence` for a quest ending, or `cause_faction_id` and `cause_clock_id` for a completion;
- the values: `value_before`, `value_after` (higher, at most `target`, 1..12), `completed` (exactly when the target is
  reached) and `changed_world_time`.

Rows are immutable, and each value, tick boundary, quest and source clock appears at most once per clock (unique
indexes). An insert trigger checks provenance: the row belongs to the campaign's current revision and world time, its
`value_before` is the clock's current value, a cited quest ended with that event at that time, and a cited clock
completed at that due time. The current value is the latest `value_after`, or 0. `FactionClocks`, a participant of the
canonical commit, derives the due causes from these rows, the terminal `quest_state` rows and the committed world time,
and records at most 32 per commit in due order. The rest stay due for the next commit. `QuestStore` reads the values for
the `clock` quest atom. Only content that declares clocks writes here.

### Learned recipes (P15.4-B)

V35 adds `learned_recipe`, keyed by `(campaign_id, actor_id, recipe_id, version)`
([ADR 0053](adr/0053-drafts-execute-only-through-an-explicit-fight-command-that-previews-again.md)). Each row is one
version of a creative recipe a player saved with the explicit `LEARN_DRAFT` command:

- the recipe: `recipe_id` (`[a-z][a-z0-9-]{0,31}`, the player's choice), `version` 1..99, `label` and `draft` (the draft's
  wire form, at most 4096 bytes, with no cost field);
- what it was checked against: `profile_pack_id`, `profile_id` and `content_revision_id`;
- what the engine derived: `complexity` 1..32, `action_points`, `focus` and `cooldown_rounds`;
- provenance: `learned_revision`, `learned_event_sequence` (its `RECIPE_LEARNED` event, unique) and `learned_world_time`.

Rows are immutable. An insert trigger requires the event to belong to `learned_revision`, a version above 1 to follow its
predecessor, and a new recipe ID to leave the actor at most 8. `LearnedRecipes`, called by the canonical commit, writes
the row after the plan's events. An encounter entry reads only the latest version of each recipe and previews it again
before freezing it as a `#recipe:<id>` ability; nothing else reads the table. Only content that enables the
`creativeAbilities` module writes here.

### Quests, visits and reward settlement (P10.3)

V20 adds `quest_state`, `quest_objective` and `location_visit`. A pure `QuestPlan` derives every quest
transition from committed facts after each fact-changing command, and the same canonical commit that
changed the facts writes the transition, its events and its one-time reward
([ADR 0025](adr/0025-quest-lifecycle-objective-predicates-and-one-time-rewards.md)).

- **Rows.** `quest_state` is keyed by campaign and canonical quest ID and exists only once a quest has
  left its pack-declared initial status; a quest without a row reads at that initial status. It stores
  the status, the outcome of a terminal quest, the announcing event and a storage version. Terminal rows
  are immutable and nothing returns to `available` (trigger). `quest_objective` rows (satisfied
  objectives) and `location_visit` rows (first visits per actor) are immutable.
- **Lifecycle.** `undiscovered -> available -> active -> completed | failed`, `active <-> suspended`.
  Discovery, objective satisfaction and outcome selection are derived; accept, suspend and resume are
  the only player requests. Objective satisfaction is sticky.
- **Reward source.** An ending with item rewards writes one `reward_settlement` for the player with the
  source key `quest:<canonical quest id>:outcome` (recipient key: the actor ID) and reward-sourced
  `item_creation` rows citing it. Since P13.6-E a claimed lot does the same under `loot:<encounterId>:<lotId>`, because an
  opponent that exists only in its template has no item instances to transfer. The settlement is unique per campaign, source and
  recipient, so a quest pays at most once whatever outcome or paraphrase is presented later.
- **Reputation (P15.2-A).** An outcome may carry typed `ReputationChange(faction, delta)` entries. The
  player's standing with a faction (`Reputation`) is not stored: it is derived from the terminal
  `quest_state` rows and their recorded outcomes, summed and clamped once to -100..100
  ([ADR 0051](adr/0051-faction-reputation-is-derived-from-quest-endings.md)). It writes no row and no
  event of its own.
- **Events (version 1).** `QUEST_AVAILABLE`, `QUEST_ACCEPTED`, `QUEST_SUSPENDED`, `QUEST_RESUMED`,
  `QUEST_OBJECTIVE_SATISFIED`, `QUEST_COMPLETED`, `QUEST_FAILED`; reward units are announced by
  `ITEM_CREATED` with the settlement's source key. The steps of a hidden background quest are internal
  until its ending.
- **Visits.** A move records its origin and its destination; the actor's current location counts as
  visited without a row.

### Local consultation presentation (P06.4)

`LocalConsultation` parses a bounded exact alias and transforms an authorized
committed player snapshot into a detached typed passage. Its source scope/revision
identifies the facts read, not a new world or delivery revision. No narrative
record, operation, event, draw or presentation timestamp is persisted by this
read adapter. Optional durable transcript storage must be a separate presentation
writer with its own delivery identity; recording a read must never use a
canonical commit to increment revision, turn, time or event sequence.

## 4. Mandatory invariants

### Campaign and operations

- A transaction cannot mix campaign IDs or content hashes from another campaign.
- Each campaign belongs to one adventure workspace; entity, media, memory and job ownership checks include it. Equal display names never justify cross-workspace reuse; see [workspace isolation](25-adventure-workspaces.md).
- `expectedRevision` must equal the current revision at commit.
- A state-changing operation has exactly one canonical receipt and at most one successful commit.
- An idempotency key is unique within its campaign; the same key with a different normalized payload is a conflict.
- Committed event sequence numbers are unique and increasing. Gaps in internal reserved numbers are acceptable; reuse and reordering are not.
- No schema-valid proposal becomes canon without semantic validation and a source.

### Actors and resources

- Resource values stay within declared bounds; debt is a separate entity if enabled.
- Unknown values are represented explicitly, not silently converted to zero.
- Unlocked abilities reference a valid definition and acquisition event.
- Derived statistics use a pinned formula and source values; cached derived values carry a revision.
- Defeat, death, unconsciousness, and recoverable incapacitation are distinct statuses.

### Inventory

- Quantities are integers and positive while a row exists; a used-up or fully merged stack is deleted, and its history remains in the events and, for created units, the creation ledger (P10.2).
- A unique item has exactly one owner/container at a time. Since P10.2 commands move instances by compare-and-set on owner, quantity and storage version, and a unit-conservation proof covers every commit.
- Equipment references an item actually possessed and available to the actor.
- Hand occupancy, slots, capacity, ammunition, charges, and binding rules are checked together.
- Consumption and effect resolution are atomic. An attack cannot consume ammunition twice on a network retry.
- Item descriptions do not create mechanical bonuses. Bonuses require a validated effect definition.
- Item rarity is a validated tier reference; art, color, purchase and inspection cannot change it. Shop and owned-instance views resolve the same visual identity unless an explicit visible variant is admitted. Since P10.1 the rule catalog stores only the tier ID and storage rejects an equipment assignment for a stack or for an instance of another actor.

### Knowledge and progression

- A rumor is not a confirmed world fact; a believed fact can differ from truth.
- Current real location and an observer's last known location are separate records
  (`actor.location_id` and `actor_sighting` since P09.1).
- A reward source has one settlement per defined recipient policy. Since P10.3 a quest's source is `quest:<id>:outcome` for the player, enforced by the unique settlement and the immutable terminal quest row. Since P13.6-C a challenge's source is `challenge:<id>`, paid by whichever ends first of the fights and quests that name it.
- Level/skill/stat changes require a supported advancement operation; narration cannot award them directly.
- A correction appends evidence of what changed; it does not edit the historical event that originally occurred.

## 5. Typed operations instead of arbitrary patches

Permitted commands include move actor, use item, equip item, perform ability, inspect target, speak, transfer item, create bounded content, reveal fact, advance objective, change relationship for a documented cause, and propose encounter. Their exact effects are determined by rules.

Do not accept generic operations such as “set any field,” arbitrary JSON Patch paths, raw SQL, or AI-specified HP deltas. A model may identify an intended ability or propose a definition; the engine derives HP changes, costs, target legality, and reward consequences.

New facts also require a boundary: world compatibility, allowed generation category, scope, conflicts, identity resolution, and provenance. A decorative description may enrich a scene, but a locked door, weapon, exit, NPC identity, or promise with future consequences must be registered before becoming an actionable canonical fact.

## 6. Event envelope

Every event includes campaign ID, event ID and sequence, operation ID, event type/version, actor, targets, real creation timestamp, in-world time, ruleset hash, causation references, visibility classification, and a bounded typed payload. Mechanical events include calculation inputs and random-draw references.

Examples: `ItemConsumed`, `ResourceChanged`, `ActorMoved`, `AbilityLearned`, `FactDiscovered`, `QuestObjectiveSatisfied`, `EncounterStarted`, `CombatActionResolved`, `ActorDefeated`, `RewardSettled`, and `CanonCorrectionApplied`.

Implemented event types (P07.4, event and payload schema version 1): `ACTOR_MOVED`, `TIME_PASSED`, `SPEECH_DELIVERED`, `ABILITY_USED`, `RESOURCE_SPENT` and `EFFECT_RESOLVED`. All carry the acting player as event actor, the operation as correlation and no causation reference (events of one operation are ordered by sequence). Target identities live in the payload; `EFFECT_RESOLVED` records the effect path, calculated amount, draw ordinals and per-actor `APPLIED`/`CLAMPED`/`NO_RESOURCE` outcomes, and is `INTERNAL` when it contains another actor's pool values. See the [execution contract](07-turn-protocol.md#p074-local-action-execution). Since P22.4-B a `SPEAK` may also write `NAME_LEARNED`, the public event that a person gave their name, or since P22.5-B.2 that of somebody else (then with `informantActorId`), and since P22.5-A one `FACT_LEARNED` for each fact that person tells about the chosen topic ([ADR 0077](adr/0077-a-question-teaches-facts-the-author-wrote.md)). Since P22.12-C a `DO_ACTIVITY` may write it too, for each fact the character finds out; it then has no `informantActorId`, and the belief is `OBSERVED` ([ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)). The claim of such a fact has the predicate `STATEMENT` and names the pack's fact in `knowledge_claim.fact_ref` (V44), which is unique in a campaign, so a campaign holds it once, whoever tells it. Since P22.5-B a `SPEAK` may instead write one `RUMOR_HEARD` for each rumor the person passes on ([ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md)). It carries the words and who said them, never whether they are true. Since P22.5-C a `SPEAK` that promises also writes `PROMISE_MADE`, and any exploration command may write `PROMISE_KEPT`, `PROMISE_BROKEN` or `PROMISE_RELEASED` for an open promise ([ADR 0079](adr/0079-a-promise-ends-by-what-the-engine-sees.md)); each cites the two people as `debtorActorId` and `creditorActorId`, and the `actor_commitment` row it opens or ends cites the event. Since P22.6-A an exploration command may write `LIFE_CHANGED` ([ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)) with `subjectActorId`, `before` and `after` (`active`, `away`, `captive`, `dead`), `statement` and `locale`. It is `PUBLIC` only when the player perceives that person where the command leaves them, else `INTERNAL`. Since P22.7-B ([ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)) a `SPEAK` whose topic begins a stage of a bond also writes `BOND_DEEPENED` {`actorId`, `counterpartyActorId`, `stageId`, `name`, `locale`}, `ITEM_TRANSFERRED` carries `reception` (`loved`, `liked`, `disliked`) when the person has a taste for the item, and a gift the person refuses writes `GIFT_DECLINED` {`fromActorId`, `toActorId`, `definitionId`, `quantity`} instead and moves nothing. Since P22.7-D `ASK_ROMANCE` writes the public event `ROMANCE_ANSWERED` {`actorId`, `counterpartyActorId`, `step`, `answer` (`yes`, `not-yet`, `no`), and with `not-yet` a `reason`}, and `END_ROMANCE` writes `ROMANCE_ENDED` {`actorId`, `counterpartyActorId`, `step`, `present`} ([ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)). Since P22.10-B any exploration command, and the settlement of a fight, may write the public event `DATED_EVENT` {`eventId`, `name`, `locale`, `at`, and where the pack has them `statement` with its own `statementLocale` and `placeId`} for what the calendar wrote on a moment now reached ([ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md)); `at` is the world time it happened at, which can be earlier than that of the event row. Since P22.10-C `DO_ACTIVITY` writes the public events `ACTIVITY_DONE` {`actorId`, `activityId`, `name`, `locale`, `seconds`, `day`, where the pack has one `statement` with its own `statementLocale`, and since P22.12-A for an attempt `attempt`, `result` and `resultLocale`}, whose `day` is the day of the campaign it began on, and one `ITEM_SPENT` {`actorId`, `definitionId`, `quantity`} for each kind of item it used up ([ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md)). Since P22.10-D `ARRANGE_MEETING` writes `PROMISE_MADE` with the `basis` `meeting`, `fromWorldTime`, `dueWorldTime`, `statement` and `locale`, or the public event `MEETING_DECLINED` {`actorId`, `counterpartyActorId`, `statement`, `locale`}; its end is a `PROMISE_KEPT` with the `basis` `meeting`, a `PROMISE_BROKEN` with the `cause` `missed` or a `PROMISE_RELEASED` with the `cause` `absent` or `together` ([ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md)). Since P22.11-A any exploration command, and the settlement of a fight, may write the public events `MOMENT_BEGAN` and `MOMENT_ENDED` ([payloads](07-turn-protocol.md#p2211-a-moments), [ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)). Since P22.12-B `CONTEST_STEP` writes the public event of the same name ([payload](07-turn-protocol.md#p2212-b-contests), [ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)). Since P22.12-D1 the settlement of a fight the player lost or surrendered may write the public events `DEFEAT_SUFFERED`, `ITEM_TAKEN`, `RESOURCE_RECOVERED` and an `ACTOR_MOVED` with the `cause` `defeat` ([payloads](07-turn-protocol.md#p2212-d1-defeats), [ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)).

The event log is an audit and recovery foundation. Current state is maintained transactionally alongside it. v1 does not promise that every future database version can be rebuilt solely by replaying events. Full replay requires versioned reducers and explicit support tests; distinguish that from replaying an encounter's recorded calculations.

## 7. Save and checkpoint model

Every canonical operation is saved by its transaction. A checkpoint is an additional consistent snapshot for fast restart, export, and AI rehydration. A checkpoint failure after a canonical commit cannot undo the committed action; the snapshot job retries from its revision.

A complete checkpoint references exact pack/ruleset/prompt-policy versions, current actors and resources, inventory, quest state, world time and clocks, knowledge scopes, unresolved commitments, current encounter, pending player decision, event high-water mark, RNG algorithm/version/cursor, and summary freshness. It does not need to contain the provider's conversation history.

## 8. Corrections and migrations

Content upgrades require a dry-run migration, backup, compatibility checks, reference mapping, and owner confirmation of concrete changes. Running campaigns do not silently follow edited pack files. New content versions apply to newly created campaigns unless a migration is performed.

Administrative corrections have a reason, before/after values, dependencies affected, actor identity, and a new revision. If a correction invalidates a summary or active encounter, mark it stale and revalidate. Rewinding a campaign is a restore or branch operation, never deletion of audit history presented as if it never occurred.

## 9. Derived planning and presentation records

Plan artifacts and job status belong to durable `ai_*`/presentation records,
separate from canonical world state. Background completion can update their
administrative revision and emit a safe status outbox record without incrementing
`stateRevision`, `gameTurn`, time or RNG. Admission is not activation; any new
actionable entity/fact or pending world event is created only by its validated
ordinary canonical operation. Track branch dependency versions and predicate
query epochs to catch inserts/removals and negative-read phantoms, not just
existing-row updates. Enforce ownership in every unique/FK relationship. P07.6
implements typed row-version dependencies, the transactional admission gate and
at-most-once branch activation by ordinary commands (V12 above).

Owner `uiLocale`, campaign `narrativeLocale`/`localeRevision`, immutable
`NarrativeRecord.passageLocale`, glossary revision and media configuration
generation are presentation data. They cannot change mechanical definitions or
overwrite old text. Cache keys and background consumers bind these generations
as well as adventure/campaign/audience. See [planning](28-asynchronous-narrative-planning.md),
[localization](29-localization.md) and [speech](30-local-speech-synthesis.md).

Exports preserve admitted plan/voice provenance according to audience and rights;
restore invalidates active job leases, process/thread IDs and delivery cursors,
remaps ownership and revalidates derived artifacts against the restored snapshot.
Do not import another person's live queue, tokens or account-bound state.
