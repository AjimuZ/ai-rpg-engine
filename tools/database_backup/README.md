# Database backup and restore (V18 scope)

A trusted-owner disaster-recovery tool for the canonical PostgreSQL database. It
uses only the Python standard library and the `pg_dump`/`pg_restore` clients inside
the pinned PostgreSQL 18.6 container, reached with `docker exec`. It reads no
password, account or configuration file, and on failure it prints only a fixed
message, never database diagnostics or row values.

```sh
# Stop the engine (all writers) first, then write a new private directory.
py -B tools/database_backup/backup.py backup --container <db-container> --role engine \
    --database engine --directory backups/2026-10-24
# Restore into a NEW database; existing databases are never dropped or overwritten.
py -B tools/database_backup/backup.py restore --container <db-container> --role engine \
    --database engine --directory backups/2026-10-24 --new-database engine_restored
py -B -m unittest discover -s tools/database_backup -v   # offline unit tests
sh .agents/ralph/verify.sh containers                    # includes the live two-genre rehearsal
```

## What it does

- **Backup** checks the exact server and client version, the exact table set and
  successful migrations V1–V18, including immutable pack bytes and sealed reports. It then creates the target directory, which must
  not already exist, and writes `database.dump` (custom format, no owners or
  privileges). It re-reads the catalog and writes `manifest.json` last. The manifest
  holds the format, schema and PostgreSQL versions, the scope, the byte count, the
  SHA-256 and the catalog. A directory without a manifest is incomplete and must
  not be restored.
- **Restore** validates the manifest, size and checksum before any write. It refuses
  symbolic links, empty dumps and dumps over 2 GiB. It runs `CREATE DATABASE` as an
  exclusive claim (an existing name fails), restores in a single transaction with
  `--exit-on-error`, and compares the restored catalog with the manifest. It then
  atomically increments each campaign's recovery generation and storage version,
  appends `INVALIDATED`/`GENERATION_RETIRED` to usable plan histories, and retires
  every saved mutation lease (fence + 1, owner cleared). Canonical counters and
  immutable preparation records remain unchanged; old callbacks cannot be admitted.
- Starting the engine on the restored database runs startup journal, presentation and
  job reconciliation before HTTP serves requests. Interrupted operations become
  `FAILED_BEFORE_COMMIT`. Committed operations that still need narration become
  `COMMITTED_NARRATION_PENDING`: legacy commits directly, and P07.5 presentation jobs
  because the restore advanced their campaign generation (`GENERATION_RETIRED`).
  Public stream cursors from before the restore receive `stream.reset` for the same
  reason. Unfinished jobs from retired generations become
  `SUPERSEDED`, retaining interrupted attempt history. Claims/admissions remain
  gated until the job scan succeeds. See [turn protocol §8](../../docs/07-turn-protocol.md#8-interrupt-and-recovery-matrix).

## Limits

P06.5 optional workspace folders contain derived copies of these sealed originals,
not additional canonical data. Restore into a new offline database, then start
the engine with `ENGINE_WORKSPACES_ROOT` pointing to an empty private persistent
directory to reconstruct adventure/revision folders and integrity manifests with
the preserved IDs. An existing complete projection is verified byte-for-byte;
altered or partial published trees fail startup for offline operator repair.
Generated campaign media and identity-remapped workspace restores remain outside
this checkpoint. This does not change the database archive format or table scope.

- The scope is the database only. Registered pack bytes (including declared assets
  and EN/IT resources), hashes, exports and immutable version 1/2 reports are included.
  External assets, unregistered pack directories and configuration are not included.
  Earlier-schema archives require a separately reviewed recovery procedure; this
  tool accepts only the current exact schema. A future migration or table makes the tool refuse until it is
  reviewed, and `test_scope_matches_backend_migrations` enforces that.
- The checksum detects corruption, not deliberate tampering by someone who can
  rewrite the manifest. Restore only archives you created and stored privately.
- Directory and file modes `0700`/`0600` apply on POSIX hosts. On Windows they are
  not enforced, so keep archives under the user profile or the ignored `backups/`
  directory, never in a shared or synced folder.
- This is single-installation recovery with preserved campaign identities. Stop all
  writers and old runtime workers before backup/restore and keep the restored target
  offline until successful startup reconciliation. Campaign cloning/identity remapping
  remains P16. The tool detects schema changes
  during the dump but not concurrent row writes; `pg_dump` itself gives one
  consistent snapshot.
- A failed restore leaves the new database in place but offline, for diagnosis.
  The tool never deletes it automatically.
- The P04.6 V8 rehearsal (24 October 2026) seeded both complete bilingual fixture
  inventories with sealed report versions 1 and 2, then backed up and restored into
  a new disposable database. Original bytes, aggregate/per-file hashes, revision
  metadata, exports, reports and migration catalogs matched exactly; the source
  remained unchanged. These were explicit recovery rows, not historical registry
  imports. This check does not extend gameplay/startup acceptance.
- The P03.5 rehearsal ran manually against PostgreSQL 18.6 (backup, tamper
  rejection, restore, data comparison, lease retirement and engine startup
  reconciliation). CI runs only the offline unit tests.
- The P03.6 rehearsal (24 October 2026) restored V6 snapshots, accepted plans,
  admissions, a completed critical job with a delivered origin, a live running job
  and Italian preferences. Immutable rows matched; recovery generation advanced 0→1,
  mutation fence 4→5, a usable plan gained an invalidation, and jar startup superseded
  the old running job. Canonical revision/turn/time/event counters stayed 7/3/60/12.

V9 scope includes `character_state`, `item_instance`, `learned_ability` and
`campaign_creation`, so initial allocations, grants and idempotent request results
are retained with campaign pins. The schema/table allowlist tests cover this scope;
the earlier V8 live dump/restore rehearsal is not V9 rehearsal evidence.

V10 scope also includes `campaign_known_fact` and `campaign_known_quest`, preserving
explicit actor audiences, fact confidence and known quest objectives/status.
The exact migration/table regression check reproduced the P06.2 CI failure before
this scope update; older schemas and unknown tables remain rejected. Offline
checks cover the V10 manifest/catalog. The P06.5 rehearsal (25 October 2026)
used the shipped backup/restore commands on PostgreSQL 18.6 with two same-title
adventures and sealed fantasy/science-fiction imports. All 32 canonical tables
matched the source after restore; a fresh JVM with an empty workspace root rebuilt
34 byte-identical specification/artwork files and integrity manifests. The source
database remained unchanged. This verifies V10 authored-content recovery, not
populated gameplay memory, drafts, jobs or generated-media recovery under QA-33.

V11 scope (P07.5) adds `campaign_stream_head`, `campaign_stream_message` and
`presentation_job`, so the stream high-water mark, the retained public messages and
owed presentation survive a backup. Offline checks cover the V11 manifest/catalog; no
live V11 dump/restore rehearsal has been run.

V12 scope (P07.6) adds `plan_activation` (one immutable row per plan branch an
ordinary committed command used) and two nullable gate columns on `plan_admission`.
Restore keeps activation history as audit evidence; the existing restore step still
retires every usable plan with a `GENERATION_RETIRED` disposition, and activation
refuses retired generations, so a restored plan cannot be used again. Offline checks
cover the V12 manifest/catalog; no live V12 dump/restore rehearsal has been run.

V13–V15 scope (P08.5, P08.6, P09.1) adds `narration_publication` (immutable accepted
narration per operation), `inference_task` and `inference_scheduler_state` (the fair
scheduler ledger and the installation-wide account backoff), and the typed knowledge
records `knowledge_claim`, `knowledge_belief`, `actor_sighting` and `actor_commitment`.
Restore needs no new retirement step: publications and knowledge are append-only
history, the preserved backoff only delays background admissions, and engine startup
already ends restored `QUEUED` inference tasks `ABANDONED` and takes over `DISPATCHED`/
`RECONCILING` rows as `RECONCILING` with their charge, while the advanced recovery
generation retires presentation jobs. The exact migration/table regression check
reproduced the hosted CI failure (run 40743829288) before this scope update. Offline
checks cover the V15 manifest/catalog; no live V13–V15 dump/restore rehearsal has been run.

V16 scope (P09.3) adds `memory_summary_job`, `memory_summary` and `memory_invalidation`
(continuity summaries, their bounded jobs and explicit invalidations) and the
`memory_operational_snapshot` function behind operational checkpoints, which stay in
`campaign_checkpoint`. Restore needs no new retirement step: the advanced recovery
generation makes every restored summary stale, the next job claim scan cancels queued
summary jobs of the old generation (`GENERATION_RETIRED`), and a restored `RUNNING` job is
requeued or failed by lease recovery and can no longer record because its generation is
retired. Checkpoints describe canonical state at their revision, which a restore does not
change. Offline checks cover the V16 manifest/catalog; no live V16 dump/restore rehearsal
has been run.

V17 scope (P09.4) adds `ai_session_record`, the durable records of logical AI sessions and
their renewal (counters, rehydration basis and the verified checkpoint hash). They are
diagnostics and continuity provenance, never canonical state. Restore needs no new
retirement step: the restored backend's startup recovery marks every record left `ACTIVE`
as retired with reason `RESTART`, no runtime conversation survives a restart, and the
advanced recovery generation makes each line's next session rehydrate from the restored
state. Offline checks cover the V17 manifest/catalog; no live V17 dump/restore rehearsal
has been run.

V18 scope (P10.1) adds `actor_condition` (active conditions with stacks and remaining rounds)
and `equipment_assignment` (which item instance each actor wears, with its slot and hands), and
a unique constraint on `item_instance (campaign_id, actor_id, id)`. Both tables are canonical
character state: restore them with the campaign rows they reference. They need no extra
restore step. Offline checks cover the V18 manifest/catalog; no live V18 dump/restore
rehearsal has been run.

V19 scope (P10.2) adds `item_creation`, the append-only ledger that links every item unit created
after campaign creation to its operation, announcing event and source (an effect node or a settled
reward). It references `operation_journal`, `campaign_event` and `actor`, so restore it with the
campaign rows; it needs no extra restore step, and a restored ledger keeps a replayed source from
creating a second time. Offline checks cover the V19 manifest/catalog; no live V19 dump/restore
rehearsal has been run.

V20 scope (P10.3) adds `quest_state` (one row per quest that has left its pack-declared initial
status, with its outcome once it has ended), `quest_objective` (objectives that were satisfied; rows
are never changed) and `location_visit` (locations an actor has been recorded at). They reference
`campaign`, `campaign_event` and `actor`, so restore them with the campaign rows. A restored ended quest
stays ended and its reward settlement in `reward_settlement` stays unique, so a restore cannot pay a
quest reward a second time. Offline checks cover the V20 manifest/catalog; no live V20 dump/restore
rehearsal has been run.

V21 scope (P10.4) adds no table: it bounds `campaign.world_time_seconds` and `campaign_event.world_time_seconds`
at 3,155,760,000 seconds (check constraints) and adds the `campaign_world_time_step` trigger, which lets the clock
change only in an update that also advances `state_revision`, by at most 86,400 seconds. A restore inserts rows,
so only the check constraints apply to restored values: a dump whose clock passes the bound is refused, while the
step trigger guards later updates and does not re-check restored history. Offline checks cover the V21
manifest/catalog; no live V21 dump/restore rehearsal has been run.

V22 scope (P11.1) adds `encounter` (one row per started encounter: template, location, pinned content revision
and ruleset hash, the frozen combat profile and definition with their SHA-256, the opening policy and the
lifecycle phase, round and opening-strike status) and `encounter_participant` (the frozen roster: the player
at ordinal 0 backed by its actor, template participants with encounter-local Health and Focus). They reference
`campaign`, `content_revision`, `operation_journal`, `campaign_event` and `actor`, so restore them with the
campaign rows. `pg_restore` creates triggers after loading data, so a restored encounter in any phase loads;
the lifecycle, frozen-column and one-active-encounter guards apply to later writes, and the partial unique
index is built over the restored rows. Offline checks cover the V22 manifest/catalog; no live V22 dump/restore
rehearsal has been run.

V23 scope (P11.2) adds no table: `encounter` gains the tactical cursor (`actor_cursor`, `action_points`,
`speech_used`) and the `passages` changed by scene actions, and `encounter_participant` gains `initiative`,
`initiative_rank` (unique per encounter) and `reactions`. Check constraints tie the cursor to its points and to
the activation phases; the `encounter_schedule` and `encounter_initiative_once` triggers guard later updates
(initiative before the first round and never re-rolled, points granted only at an activation start and within the
frozen allowance, the speech allowance). A restore inserts rows, so only the check and unique constraints apply to
restored values. Offline checks cover the V23 manifest/catalog; no live V23 dump/restore rehearsal has been run.

V24 scope (P11.3) adds no table: `encounter_participant` gains `guarding`, with a check that only an active participant
holds a stance, and the `encounter_participant_vitals` trigger guards later updates (local Health within the frozen maximum,
zero Health cannot stand, no return from defeat). A restore inserts rows, so only the check constraint applies to restored
values. Offline checks cover the V24 manifest/catalog; no live V24 dump/restore rehearsal has been run.

V25 scope (P11.4) adds no table: `encounter` gains `effects_applied`, and `encounter_participant` gains `effects`,
`reaction_policies` and `ability_uses`, with checks on their shape, at most eight effects and none on a participant who does
not stand. The `encounter_effects_applied` and `encounter_participant_timers` triggers guard later updates (a counter that never
goes back, reactions and local Focus within their frozen limits, ability uses that never go back). A restore inserts rows, so
only the check constraints apply to restored values. Offline checks cover the V25 manifest/catalog; no live V25 dump/restore
rehearsal has been run.

V26 scope (P05.7-B.1.1) adds `presentation_event` (one immutable row per admitted presentation event) and gives
`campaign_stream_message` a nullable `presentation_ordinal`, so a stored cue and its retained message survive a backup. A
restore creates triggers after loading rows, so restored cues announce nothing again. Offline checks cover the V26
manifest/catalog. The rehearsal below ran on V26 but held no cue rows, because no real turn produces cues yet, so
restoring a stored cue remains unrehearsed.

V27 scope (P21.3-A) adds `inference_slot_setting` and `inference_slot_fallback`, the owner's model-slot assignments (identifiers,
class, acknowledgement and last probe; no key or endpoint). They are installation-wide rather than campaign state, so a restore
brings back the assignments with the database, and the next start reads them. Offline checks cover the V27 manifest/catalog;
no live V27 dump/restore rehearsal has been run, and the rehearsal below ran on V26.

V28 scope (P21.3-B) adds no table: `ai_session_record` accepts `SLOT_CHANGED` as an opening cause and a retirement reason, and no
row changes. Offline checks cover the V28 manifest/catalog. The live rehearsal below passed on V28 on 31 October 2026 (58 tables, 229
rows, a 371,216-byte dump), but it held no `ai_session_record` row, so restoring that value remains unrehearsed.

V29 scope (P21.4-A) adds `resource_lease`, the admission coordinator's record of GPU and RAM leases (a model identifier, byte counts,
times and the owning process; no prompt, output, key or endpoint). It is installation-wide operating state, so a restore brings back
the open leases with the database, and the next start takes them over as reconciling holds that reserve their capacity until a caller
confirms the model is gone. Offline checks cover the V29 manifest/catalog; no live V29 dump/restore rehearsal has been run, and the
rehearsal below ran on V28 before this table existed.

V30 scope (P11.5-B) adds no table: `encounter` gains `open_offer` and `agreement`, nullable JSON objects with checks that an offer
exists only at `AWAITING_ACTION` and an agreement only from `OUTCOME_PENDING` on. The `encounter_agreement_once` and
`encounter_participant_surrender` triggers guard later updates (an accepted agreement never changes, a surrendered participant does
not return). A restore inserts rows, so only the check constraints apply to restored values. Offline checks cover the V30
manifest/catalog; no live V30 dump/restore rehearsal has been run.

V31 scope (P11.5-C.1) adds no table: `encounter_participant` gains `readied`, a nullable JSON object with the Guard, armor,
attacks and worn items of the player's last Ready/equip action, checked to be an object with those four members of the right
JSON types and to belong only to an actor-backed participant. The `encounter_participant_readied_kept` trigger guards later
updates (readied values are replaced, never removed). A restore inserts rows, so only the check constraints apply to restored
values. Offline checks cover the V31 manifest/catalog; no live V31 dump/restore rehearsal has been run.

V32 scope (P11.6-A) adds no table and changes no row: it replaces the `memory_operational_snapshot` function so that an
operational checkpoint also records the campaign's active encounter (phase, round, actor cursor, action points, speech count,
the world time at which the round in progress ends, the offer and truce, and every participant's initiative, reaction budget and
policies, local pools, stance, effect instances, ability uses and readied values). This is snapshot layout version 2. A restore
brings `campaign_checkpoint` rows back as they were, and the retirement step above changes only columns the snapshot does not
read. Startup then retires narration that was still queued, and the snapshot has listed that narration's status since V16, so a
checkpoint taken while narration was queued is discarded as `DIVERGED` (which also invalidates the summaries that the new
generation has already made stale) and captured again. Its encounter, resources, items and RNG members stay the same. A checkpoint
of layout version 1 (from V16–V31) verifies `UNSUPPORTED`, and startup reconciliation discards it without invalidating any summary,
then captures a new one. Offline checks cover the V32 manifest/catalog. `CombatRecoveryTest` runs the retirement statement and the
journal, presentation and memory startup passes on a fight stopped inside a round, on the same database rather than a dump, and the
fight continues from the same cursors. The [live sample rehearsal](#live-sample-rehearsal-p142-b-v32) ran on V32 with a fight entered
but stopped before its first round. The two-genre rehearsal below holds no encounter.

V33 scope (P15.1-B) adds `relationship_change`, the append-only history of NPC relationship values: one row per change with
the NPC, the actor it is held toward, the dimension, the cause (an event of the same revision and, for a kept or broken
promise, the commitment), the values before and after, and a JOINED/LEFT companion mark. It holds no prose. Rows are immutable
and the current value and companion membership are derived from them, so a restore needs no retirement step for this table.
Offline checks cover the V33 manifest/catalog; no live V33 dump/restore rehearsal has been run, and both rehearsals below ran
before this table existed.

V34 scope (P15.2-B) adds `faction_clock_change`, the append-only history of faction clocks: one row per change with the
faction, the clock, the cause (a time boundary, a quest ending with its event, or another clock's completion), the world
time at which the cause was due, the values before and after, the target and a completion flag. It holds no prose. Rows are
immutable, and a clock's value, its completion and the causes still due are derived from them and from quest rows, so a
restore needs no retirement step for this table. Offline checks were updated for the V34 manifest/catalog but were not run
in the session that added it; no live V34 dump/restore rehearsal has been run, and both rehearsals below ran before this
table existed.

V35 scope (P15.4-B) adds `learned_recipe`, one immutable row per version of a creative recipe a player learned: the
player's recipe ID and version, the draft's label and wire form, the creative profile and content revision it was previewed
against, the costs the engine derived, and the revision, announcing event and world time of the learning. The label and the
draft are the player's own text. Rows are immutable and an encounter entry reads only the latest version of each recipe, so a
restore needs no retirement step for this table. Offline checks were updated for the V35 manifest/catalog but were not run
in the session that added it; no live V35 dump/restore rehearsal has been run, and both rehearsals below ran before this
table existed.

V36 scope (P16.3-A) adds `canon_correction`, one immutable row per owner canon correction: the correction operation, its
base revision, the exact approved preview document and the full-owner campaign export taken before the correction, each
with a SHA-256 digest the database checks. The export is a complete campaign copy with its secrets, so a dump holding
corrections is as private as the campaign itself, and each correction adds up to one more export to the dump's size.
Rows reference the operation journal and never change, so a restore needs no retirement step for this table. Offline
checks were updated for the V36 manifest/catalog but were not run in the session that added it; no live V36
dump/restore rehearsal has been run, and both rehearsals below ran before this table existed.

V37 scope (P17.1-A) adds `managed_asset`, the content-addressed media bytes (up to 32 MiB each, keyed by SHA-256, shared
across campaigns), and `asset_association`, one immutable row per campaign, category, subject and appearance revision with
the hash, the revisions and a credit line. Neither holds a prompt, path or credential. Generated images are art the owner
may want kept, so a dump holding them is larger by their sizes. The association table has no foreign key; its rows name
a campaign and a hash that a restore must bring along, and the tool dumps both tables whole. The tool and its offline
checks were updated for the V37 manifest/catalog; `test_backup.py` was not run in the session that added it, and no live
V37 dump/restore rehearsal has been run.

V38 scope (P17.6-D) adds `runtime_image_job`, one row per runtime image job with its public appearance text, the
revisions it was requested under, its status and budget charge, and for an accepted image its hash and provenance
(adapter-reported hashes and settings, never prompt text), plus the plain sequence `runtime_image_job_order` that orders
rows. The table has no foreign key and is dumped whole. A restore needs no extra retirement step: the restore's
recovery-generation bump makes the next engine start end every open row of the old generation as `STALE_GENERATION`
(queued rows get their charge back, sent rows keep it). `verify.sh repo` ran `test_backup.py` after the update and passed;
no live V38 dump/restore rehearsal has been run.

V39 scope (P13.6-B) adds four columns to `character_state`: cumulative experience, level and the unspent training and
attribute points. There is no new table and no text, and the row was already dumped whole, so a restore needs no
retirement step. The tool was updated for schema 39; `test_backup.py` was not run in the session that added it, and no live
V39 dump/restore rehearsal has been run.

V40 scope (P20.3-B) adds `inference_runtime_selection`, one row with the narration runtime, version and billing mode of
the latest start, and `inference_runtime_change`, one immutable row per change. They hold no account, credential, path,
model or prompt. Both are dumped whole, and a restore needs no retirement step: the next engine start compares its own
setting with the restored record and writes the difference as a change. The tool was updated for schema 40;
`test_backup.py` was not run in the session that added it, and no live V40 dump/restore rehearsal has been run.

V41 scope (P13.2-C.3) adds `encounter_plan`, one immutable row per finished encounter preparation: the template and
opponents of a prepared fight, or the fact that none suited the player, with the revision and recovery generation it was
made for, two hashes and a private diagnostic code. It holds no prompt and no text a runtime wrote. The table has no foreign
key and is dumped whole. A restore needs no retirement step: the recovery-generation bump makes every restored plan unusable.
The tool was updated for schema 41; `test_backup.py` was not run in the session that added it, and no live V41 dump/restore
rehearsal has been run.

V42 scope (P12.4-C.1) adds `combat_reply`, at most one row per speech or declared action the player addressed to a participant of
a fight: the short lines a runtime wrote for that participant, with their language, model settings and template hash, or a private
code that says why nobody answered. It holds no prompt. The table has no foreign key and is dumped whole. A restore needs no
retirement step: the recovery-generation bump makes every queued reply stale, and the next engine start ends a reply that was
being asked for. The tool was updated for schema 42; `test_backup.py` was not run in the session that added it, and no live V42
dump/restore rehearsal has been run.

V43 scope (P22.4-B) adds the column `known_as` to `actor`, a public label of at most 120 characters, and two SQL functions that
read the knowledge ledger. There is no new table, and the row was already dumped whole, so a restore needs no retirement step.
The offline checks in `test_backup.py` passed after the update; no live V43 dump/restore rehearsal has been run.

V44 scope (P22.5-A) adds the column `fact_ref` to `knowledge_claim`: which fact of the adventure's pack a claim states, as a content
reference and never as text. There is no new table, and the row was already dumped whole, so a restore needs no retirement step.
The offline checks in `test_backup.py` passed after the update; no live V44 dump/restore rehearsal has been run.

V45 scope (P22.6-A) adds the column `life_status` to `actor` and the immutable table `actor_life_change`: which declared change of a
person happened, when, by which event and which pack fact tells it, as a reference and never as text. Both are dumped whole, and a
restore needs no retirement step. The offline checks in `test_backup.py` passed after the update; no live V45 dump/restore rehearsal
has been run.

V46 scope (P22.6-B) adds the immutable table `actor_episode`: which public event each person of the world was part of or saw, with the
role, the kind and the place as references and never as text. It is dumped whole, and a restore needs no retirement step. The offline
checks in `test_backup.py` passed after the update; no live V46 dump/restore rehearsal has been run.

V47 scope (P22.7-A) adds one column to `relationship_change`, which says what quest, fight or deed changed a bond, and three causes to
its check. The table was already dumped whole and stays immutable, so a restore needs no new step. The offline checks in
`test_backup.py` passed after the update; no live V47 dump/restore rehearsal has been run.

V48 scope (P22.7-B) adds no table and no column: a unique index on `campaign_event` keeps two people from beginning the same stage of
their bond twice, and the check of `actor_episode` knows two more kinds. Both belong to the schema part of the dump, so a restore needs no
new step. The offline checks in `test_backup.py` passed after the update; no live V48 dump/restore rehearsal has been run.

V49 scope (P22.9-C) adds the table `book_page_mark`: how far the player has read each page of the in-game book, their bookmarks and
their notes. A note is the player's own text, so an archive holds it in clear like the rest of the campaign. The table is dumped whole, and
a restore needs no retirement step. `test_backup.py` has not been run on it, and no live V49 dump/restore rehearsal has been run.

V50 scope (P22.7-D) adds the table `campaign_romance`: whether the player allows a romance in a campaign, their word that the protagonist
is an adult, the farthest step and the tone. The check of `actor_episode` knows three more kinds. The table is dumped whole, and a restore
needs no retirement step. `test_backup.py` has not been run on it, and no live V50 dump/restore rehearsal has been run.

V51 scope (P22.10-B) adds no table and no column: a unique index on `campaign_event` keeps a dated event of the calendar from being told
twice. It belongs to the schema part of the dump, so a restore needs no new step. `test_backup.py` has not been run on it, and no live
V51 dump/restore rehearsal has been run.

V52 scope (P22.10-D) adds one column to `actor_commitment`: when a meeting begins. The table is dumped whole, and a restore needs no new
step. `test_backup.py` has not been run on it, and no live V52 dump/restore rehearsal has been run.

V53 scope (P22.11-A) adds no table and no column: three unique indexes on `campaign_event` for authored moments, and one more cause of a
bond in the two checks of `relationship_change`. All of it belongs to the schema part of the dump, so a restore needs no new step.
`test_backup.py` has not been run on it, and no live V53 dump/restore rehearsal has been run.

V54 scope (P22.11-B) adds no table and no column: the check of `actor_episode` knows two more kinds of memory. The table is dumped whole,
and a restore needs no new step. `test_backup.py` has not been run on it, and no live V54 dump/restore rehearsal has been run.

V55 scope (P22.11-C) adds no table and no column: a unique index on `campaign_event` lets a route of the story end once, and the check of
`book_page_mark` knows one more section. Both belong to the schema part of the dump, so a restore needs no new step. `test_backup.py` has
not been run on it, and no live V55 dump/restore rehearsal has been run.

V56 scope (P22.12-B) adds no table and no column: a unique index on `campaign_event` for the steps of a contest, one more kind of memory in
the check of `actor_episode`, and one more cause of a bond in the two checks of `relationship_change`. All of it belongs to the schema part
of the dump, so a restore needs no new step. `test_backup.py` has not been run on it, and no live V56 dump/restore rehearsal has been run.

V57 scope (P22.13-C) adds no table: one column on `memory_summary_job`, which says whether a job writes a summary, a chapter or a book, and
wider checks on `memory_summary`, where chapters and books are kept. Both tables are dumped whole, and a restore needs no new step.
`test_backup.py` has not been run on it, and no live V57 dump/restore rehearsal has been run.

V58 scope (P22.13-D) adds the table `campaign_story_memory`: whether the player has turned the story memory on in a campaign. It is dumped
whole like every other, so a restored database keeps the decision, while a copy of one playthrough starts with it off (`CampaignRestores`).
`test_backup.py` has not been run on it, and no live V58 dump/restore rehearsal has been run.

V59 scope (P22.16-B) adds no table: one column on `encounter_participant`, the strikes aimed at a participant in the round in progress. The table is
dumped whole, and a restore needs no new step. `test_backup.py` has not been run on it, and no live V59 dump/restore rehearsal has been run.

V40 to V42 and V43 to V48 were written side by side and joined on 25 December 2026. The tool now expects the whole history from V1 to
V59 and refuses a database without one of these versions. `test_backup.py` has not been run on the joined files.

## Live two-genre rehearsal (P06.5-B.1, V26)

`tools/container_packaging/test_restore_isolation.py` runs this tool as an operator would on a populated world, then
checks the result. It needs Docker but no opt-in flag, so `verify.sh containers` and hosted CI's packaging job run it;
offline unit tests and `verify.sh full` do not. The run recorded on 31 October 2026 (schema 26, 56 tables, 227 rows, a 365,367-byte dump):

- The source is two equal-title adventures with same-name NPCs and items, seeded by `AdventureRestoreCheck` through
  production paths: item commands, knowledge through the canonical commit, summaries and fair-queue tasks.
- A backup changes no source row. Before any engine starts, the restored database matches the source in every row of
  every table, except the columns the retirement step above changes (`campaign.recovery_generation` and `row_version`;
  the lease `fence`, `operation_id`, `holder_id` and `expires_at`).
- A new JVM on the restored database and an empty managed root then serves byte-identical reads for both adventures,
  and rebuilds 30 byte-identical files. Inventories and memory records are unchanged and do not mix.
- Rolling usage and the account backoff survive and still refuse background work of both adventures. The bound on
  unfinished summary jobs still holds for new work.
- Startup retires what belonged to the restored generation, as documented above: restored summaries turn `STALE`, queued
  summary jobs end `CANCELLED`/`GENERATION_RETIRED`, queued inference tasks end `ABANDONED`, and narration still owed
  becomes receipt-only with `GENERATION_RETIRED`. Neither the restore nor that startup changes the source.

This is not a browser or generated-media check. See the [roadmap entry](../../docs/16-development-roadmap.md) for what
it does not prove. Its containers carry a unique suffix and are always removed, and it creates no Docker volume. A killed
run can leave them behind without blocking a later run.

## Live sample rehearsal (P14.2-B, V32)

`tools/container_packaging/test_sample_restore.py` uses the same harness, under the same Docker policy, with the
backend's `SampleRestoreCheck` (QA-03, QA-23). The run recorded on 21 November 2026 covered schema 32, 59 tables and
154 rows, with a 378,636-byte dump.

- The source starts as a packaged first start does. It holds the provisioned `sample:lantern-ford` (since P17.2-D, ADR
  0055, also the second provisioned sample `sample:cyberpunk-neon-alley`, with no campaign; the figures above predate it
  and were not measured again) and a campaign that
  entered the ford ambush. That campaign's initiative roll was cut off after its dice were reserved and its permit was
  held, so the backup holds an active fight (entered, initiative not yet rolled), a `VALIDATING` attempt, a held permit and
  narration still owed. A supplies variant of the sample, in a second workspace, adds a tonic, coins paid by the
  crossing quest and an image asset. Its tonic use and quest-completing move were each retried under the same request
  identity before the backup.
- Before any engine starts, the restored database matches the source in every row of every table except the
  retirement columns. The attempt is still `VALIDATING`, and its permit is retired.
- A new JVM on the restored database and an empty managed-folder root changes no canonical row and provisions nothing
  again. It ends the attempt `FAILED_BEFORE_COMMIT` with the same dice. Narration owed by the retired generation becomes
  receipt-only (`COMMITTED_NARRATION_PENDING`), and the memory pass reports no failure. The asset's bytes match the
  fixture, both in the database and in the rebuilt folder.
- Both lost responses replay their receipts and write nothing: one tonic consumed, five coins and one reward
  settlement. The cut roll's lost response replays `FAILED_BEFORE_COMMIT`, and the roll asked again commits with the
  same dice and opens the first round. Neither phase changes the source.

It does not restore a fight inside a round, a stored presentation cue or a narration session record, and it runs no
narration runtime, browser or `./start.sh` stop and start.
