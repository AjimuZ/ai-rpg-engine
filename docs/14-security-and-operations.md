# Security, Privacy, and Operations


P06.1 exposes creation through a protected local adapter with trusted owner
context. It rejects inaccessible adventure/revision scopes before returning stored
identities and accepts no player-supplied item or ability grants. HTTP creation
requires an exact configured loopback Host/Origin and server-side owner,
with bounded ephemeral sessions and independent CSRF proofs. V9
backup scope now includes character state, item instances, learned abilities and
immutable creation requests; older schema archives remain explicitly rejected.

## 1. Deployment threat model

The initial supported product is a local application for one owner. Relevant threats still include malicious adventure files, prompt injection, generated operations outside rules, secret leakage, unsafe asset paths, cross-origin requests to localhost, corrupted saves, duplicate actions, inherited runtime tooling, and mistaken shutdown of unrelated processes.

Publishing the repository does not authorize hosting the backend publicly. Public deployment needs a separate reviewed design. Loopback binding alone is not authentication or full request protection.

## 2. Trust boundaries

Treat player text, imported packs, Markdown lore, AI output, remote media, and restored archives as untrusted data. They cannot override engine permissions. Distinguish owner administration from fictional player actions. A character saying “delete the world files” is game input, not an administrative command.

The canonical writer is the backend application service using constrained database credentials. The runtime process (Codex or Claude) receives no database credentials, canonical filesystem write roots, developer repository, or general administrative API. The frontend receives authorized projections, not raw saves.

P03.2 hardens the database boundary with immutable owner/adventure/campaign
associations, campaign-scoped foreign keys and resource keys, explicit optimistic
row versions, bounded resource balances and bounded JSONB objects. Database
constraints protect storage integrity; they do not authorize reads. Future
application boundaries must verify owner and selected adventure/campaign and use
scoped repository queries, keeping inherited administrative methods private.
P06.1 adds an owner-scoped creation service/API with explicit adventure/revision
authorization. Database row-level security remains unimplemented; QA-20 evidence
covers constraints, scoped persistence queries and creation admission, not future APIs.

## 3. Codex capability controls

These controls apply to every selectable narration runtime; the Claude profile is specified in [Claude runtime integration](33-claude-runtime-integration.md). Local model servers, the image worker and the gateway follow the same container profile plus the rules of [inference backends](34-inference-backends-and-model-selection.md): untrusted weights, no egress for model servers, and keys held only by the gateway. Use a separately scoped runtime directory and an explicit supported restricted capability profile. Verify inherited global/project instructions, plugins, MCP servers, shell tools, filesystem roots, network tools, hooks, and agent delegation rather than assuming they are absent. Record effective policy in diagnostics without secrets.

Read-only filesystem permission controls writes; it does not by itself establish safe reads, eliminate shell access, or constrain every connected tool. Enforce restricted roots and unavailable tools through supported runtime/OS boundaries. The adapter compatibility gate must prove these controls on each claimed platform. If unsupported, disable AI mutation workflows until a supported isolated profile is available.

Prompt text reinforces these rules but is not sufficient enforcement. Structured outputs also need semantic checks. An authorized tool in a future version must expose a narrow capability with its own input validation, audience, quotas, and audit trail.

P02.2 development scope: the backend binds to loopback and exposes only status-only
Actuator health, with no diagnostic endpoint exposure, credentials, gameplay APIs,
or runtime account integration. PostgreSQL configuration is external. These shell
checks do not satisfy the complete HTTP protection or readiness design below.

P01.5 retains only [projected account-free protocol evidence](../tools/runtime_probe/COMPATIBILITY.md#retained-fixtures-and-replay): aliased IDs, selected policy/status fields and independently validated neutral final text. Arbitrary account metadata, raw errors, stderr and private prompts are excluded. Capture never mounts an account volume; new fixtures require field review and isolation checks before widening supported versions or platforms.

## 4. Application HTTP boundary

P06.2 applies the local admission filter to every method in the campaign API
subtree, including unsupported sections and malformed identities. Listing and
all read sections require a live configured-owner session and exact Host; any
supplied Origin/fetch metadata must also pass. GET requires no CSRF proof.
Responses are non-cacheable. Owner/adventure/campaign authorization precedes
child queries, and public DTOs never serialize persistence entities, internal
events, raw pending decisions, planning artifacts or seed identities. Independent
read-only repeatable-read transactions prevent torn revision/data snapshots.
Bounded collections fail closed; missing and foreign save scopes share 404.

`engine.http.owner-id` selects the local owner server-side; absent
configuration disables session and campaign routes with 503. A packaged start
through `start.sh` always configures it from the ignored `.local/owner-id`. The
engine then creates that owner, a sample workspace and its sealed sample pack at
first start, idempotently, and refuses to start for a database of another owner
([ADR 0046](adr/0046-automatic-first-start-provisioning-of-the-owner-and-a-sample-adventure.md)).
No route creates owners or seeds data. The whole campaign
subtree passes admission before routing; admitted unknown routes return 404.
Future APIs outside that subtree must join the admission boundary explicitly.
The installed-pack subtree `/api/v1/packs` joined it in P14.1-C: its listing reveals
only the owner's sealed revisions with public author metadata
([ADR 0047](adr/0047-installed-pack-listing-and-browser-playthrough-creation.md)).
`engine.http.origin` defaults to
`http://127.0.0.1:8080` and accepts only an exact HTTP loopback origin with explicit
port. API Host must match its authority. Forwarded headers are not trusted.
`GET /api/v1/session` returns a random CSRF token and sets an independent 256-bit
`ENGINE_SESSION` HttpOnly, SameSite=Strict, path `/` cookie. Neither secret is
logged or persisted. Sessions expire after 30 minutes and restart invalidates
them; capacity is 32 without eviction of live sessions. Reuse the cookie for
bootstrap to avoid allocating another slot. Cross-site fetch metadata and
nonmatching/duplicate Origin or Host headers are denied. Mutations require the
exact Origin, cookie, `X-CSRF-Token`, UTF-8 JSON and one of four concurrent slots. One path is an exception since P16.2-D:
`POST /api/v1/packs/imports` takes exactly `application/zip` instead of JSON, after the same origin, session and CSRF checks.
API responses disable caching and MIME sniffing. This boundary trusts local
processes and same-origin scripts; it is not public-hosting authentication.

Bind to loopback; use one origin for release frontend/backend where practical. Validate Host, Origin, content type, body size, and local session identity on mutation endpoints. Use an unpredictable local application session/CSRF token stored with appropriate browser restrictions rather than treating a fixed custom header as authentication. Do not enable wildcard CORS.

Validate all campaign IDs and object references against the current owner. Apply the same authorization to SSE, exports, asset IDs, and diagnostics. Return inaccessible objects as safe not-found responses where appropriate. No arbitrary directory browsing, file-serving route, or remote URL proxy exists.

Campaign authorization also resolves its owning adventure workspace. Specifications, narrative memory, drafts, jobs and generated-image paths cannot cross adventure/campaign scopes, even for equal entity names. Reject selected-adventure mismatches and escaped filesystem roots; follow [workspace isolation](25-adventure-workspaces.md).

## 5. Content and media security

Pack imports use the containment, parser, size, alias, and archive limits in [the pack specification](09-adventure-packs.md). Reject unsupported executable types. Never render raw HTML from lore or model output without a strict sanitization policy; the default narrative format is plain text or a small safe Markdown subset.

Model weights (ADR 0021, P21.1) are admitted only in open formats: the catalog accepts GGUF for text and safetensors for images and rejects any other extension, so pickle checkpoints cannot be listed. Each file is pinned to a source revision, an HTTPS URL on the source's own host, an exact size and a SHA-256 digest. The hardware profile `.local/hardware.json` holds hardware models, sizes and versions only, with no host or user name, serial number, GPU UUID, address or path, and stays in the ignored private directory. The launcher's GPU check runs the pinned model-server image by digest with no network, a read-only root, no capabilities, `no-new-privileges` and an unprivileged user, and removes it afterwards. The image worker (P21.5-A) applies the rule again at load time, because the owner can add files by hand: only a regular file inside the model directory whose safetensors header checks out reaches a loader, and its libraries load offline from configurations baked in by checksum. A prompt can quote private adventure text, so its log lines hold fixed codes and counts only.

P04.4 stages ZIP bytes entirely in memory, checks both ZIP views and bounded
inflation, and admits only allowlisted media signatures and declared image sizes.
Directory sources must be owner-controlled and quiescent: static links/reparse
points are rejected, but portable path-based traversal does not exclude a local
process swapping intermediate directories during import. Use ZIP for hostile
distribution. Media headers are not full decoder validation. Since P17.1-A one route
serves registered assets with their stored media type, `nosniff` and a CSP that allows
nothing; the engine does not decode them. Limits on decoder allocation, frames and
duration are still missing. The import routes of P16.2-D let one archive operation run
at a time, which bounds the memory of the per-pack caps
([ADR 0067](adr/0067-an-import-is-checked-in-memory-and-confirmed-by-its-digest.md)).

Registered bytes and reports are immutable database rows. V7 serializes sealing
and file insertion under READ COMMITTED, checks stored sizes/hashes and rejects
later files or mutations. Failed registration rolls back all bytes. These guards
protect ordinary application writes, not a database administrator disabling
triggers or truncating tables. License declarations are preserved, not evidence
of redistribution rights; export still requires provenance/rights review.
P04.6 keeps localized text in a separate catalog: callers must authorize the source
owner/field before resolving it. Neither locale coverage nor glossary metadata is
an audience projection. Report version 2 adds deterministic coverage; V8 widens
only the accepted version constraint and retains version 1 seals unchanged.

Serve registered assets with validated MIME type, content hash, containment checks, and `nosniff`. Disallow active SVG scripts or use a validated static subset; a file extension is insufficient. Default CSP permits only required local sources. Remote audio/image origins require an explicit configured allowlist and owner preference, with no arbitrary model-generated URL fetch.

Since P17.1-A (21 November 2026) the route `GET /api/v1/campaigns/{campaignId}/assets/{sha256}` serves media by hash
only to the owning campaign, with the media type stored after a signature check, `nosniff` and a CSP that allows nothing;
SVG, markup and unknown formats never enter the registry (`PackMedia.inspectBytes`), and a request for anything the
campaign is not associated with is a uniform 404. Since P17.5-C a sealed pack file is served only when the pinned revision's
presentation binds it as artwork or as a music track: a file the pack ships without declaring it for display, a data file and a
file of a revision the campaign does not pin are refused with the same bytes as an unknown hash (`ManagedAssetsTest`). The
refusal is uniform in content, not in timing: a request that misses the campaign's associations recompiles the pinned pack.
Media are still checked by header only: embedded metadata chunks in a
registered image are served as stored, and the registry does not strip them (the image adapters of P21.5 do for their own
output).

Bounded image jobs use a separately verified restricted capability, public appearance inputs, finite budgets and managed temporary/output roots. Do not expose canonical storage, database credentials, private NPC notes or unrestricted developer tools to obtain an illustration. A generated image is untrusted media until validated and registered; it cannot change item data or choose its own serving path. Keep saved originals and subject associations in audience-aware backup/restore, as specified in [presentation assets](23-presentation-assets.md).

P01.6 [records explicit image unavailability](../tools/runtime_probe/IMAGE_CAPABILITY.md)
for the managed narration profile and refuses generation before runtime/account
access. Empty generation formats grant no media acceptance. Text sign-in/catalog
success and development-client image tools cannot establish runtime entitlement
or cost authorization; bounded policy alone cannot override this refusal.

## 6. Secrets and audience separation

P03.4 stores private 32-byte campaign random seeds in `campaign_random_seed`,
separate from canonical entities and receipt/outbox projections. These are gameplay
secrets: database/backups remain trusted and require the same access protections as
hidden world data; this is not encryption at rest. Never log/export seed bytes to
runtime contexts or owner-facing diagnostics. Uncommitted draw values are internal
preparation data; only a committed receipt exposes its operation's values/references.
Seeds and immutable draw reservations must be retained together in backups; preserve
the pinned algorithm/version when restoring. The P03.5 database backup captures both
in one `pg_dump` snapshot. Application authorization and equivalent-new-attempt policy remain future
gates; durable same-operation reuse alone does not prevent new-operation reroll fishing.

Never put runtime credentials (Codex or Claude), database passwords, `.env` files, auth stores, private saves, personal notes, or raw provider traces in Git. Diagnostic exports redact keys, tokens, absolute personal paths, private content, and RPC identifiers unless an owner explicitly selects a suitably protected full diagnostic mode.

The tracked root [`.env.example`](../.env.example) contains only the consumed loopback application port and neutral database labels. The labels do not configure authentication. Supply passwords through private secret files and account state through the supported owner-controlled sign-in flow; never add either to a public example. Ignore rules are a staging safeguard, not a secret scanner or a substitute for reviewing the staged content. The root and independent runtime `.dockerignore` policies now default-deny build inputs and recursively exclude private names inside admitted source trees. Real BuildKit fixture exports verify both policies (`py -B -m unittest discover -s tools/container_packaging -v`); they do not scan arbitrary source content or establish full application containment.

P16.2-A campaign exports (`exports.CampaignExports`; a download route since P16.2-D) keep the two audiences apart by source. The
`full-owner` export copies every row of every campaign-scoped table from one snapshot. It deliberately includes the
random seed, the seed identity, hidden quests and internal events, every actor's knowledge, jobs, plans and
runtime-session records, because a restore (`exports.CampaignRestores`, P16.4-A) needs them to continue the campaign. Treat it like a
backup: it is for the owner, not for sharing. The `player` export is built only from the player panels and their public
journal, so it can show nothing those panels cannot. Neither export carries the owner profile, the owner's identity or
installation-wide settings. A sentinel test (`CampaignExportsTest`) plants each of these secrets and checks that none
reaches the player export. It cannot detect a secret paraphrased into public text.

Player DTOs must omit unrevealed lore, private NPC knowledge, relationship internals, hidden encounter participants/statistics, and planner reasoning. Use separate role/audience threads so secret context cannot persist invisibly into a public narration task. Prevent media/audio choices from leaking a hidden threat before it is observed.

P08.3 enforces the thread separation for inference ([docs/06 section 7](06-codex-integration.md#p083-session-scoping)). Every task runs in the session of its campaign, generation, role, audience, pack hash and policy hash. Player-facing roles can never be scoped to the privileged audience. Only the scoping registry may submit to the runtime port, and tests enforce this at the source level. This prevents context carry-over through a shared conversation. It does not filter what a caller puts into a public context, and it does not detect a paraphrased secret in output.

The root Compose shell gives only PostgreSQL and engine the database file
secret. Runtime account/workspace volumes are separate from canonical storage;
the runtime joins inference egress only, never the internal data network. Only
engine publishes HTTP on host loopback. Local Compose secrets are read-only host file
mounts, not encrypted storage. The launcher still must create and restrict the
host secret file in P02.6. PostgreSQL's official entrypoint initializes ownership
as root and then drops privileges; engine and runtime use UID/GID 10001, drop all
capabilities and have read-only root filesystems. Engine mounts only read-only
socket IPC plus engine-only content/assets, never runtime account/workspace.
The optional model server (P21.2-A) runs under its own profile as user 65534 with
a read-only root filesystem, no capabilities and no secrets. It mounts only the
model directory, read-only, and its only network is internal and shared with the
engine alone, so it has no default route. Containers on an internal network can
still address the bridge's own host-side interface; that path was not tested. No
API key protects the engine-to-server hop yet.
API keys of hosted services ([ADR 0061](adr/0061-hosted-apis-behind-the-gateway.md); written, not run) follow
these rules:

- The owner types a key at the launcher's hidden prompt. It is never an argument, an environment variable, a form
  field or a database value, and the launcher's log command masks it.
- It is stored in one file under `.local/secrets/gateway/`, private to the owner's account but not encrypted. Only
  the `gateway` container mounts it. It is not part of the database backup.
- The gateway sends it only to the address stored with it and refuses an answer that contains it. The engine and
  the browser learn only whether a key is loaded.
- A slot assigned to a hosted service sends its prompts, with the story so far, to that provider. When quest planning
  is on, the `standard` slot also sends hidden canon. Settings shows the privacy class of every slot.
- Interpreting typed words sends them to the slot `light`, with the place, the last narration and the actions the page lists,
  only when the player asks for it. The engine neither stores nor logs these words. `ENGINE_INTENT_ENABLED=false` switches it off.
- Four optional features send more to the provider of a text slot, signed-in runtimes included, and only after the owner
  switches them on ([docs/22 section 5](22-container-deployment-and-startup.md#5-launcher-contract)):
  - a written answer of the guide sends the player's question and what the character knows, never hidden content;
  - preparing a fight sends the fights declared for the place, opponents the player has not seen included, and nothing the
    player wrote;
  - a tactic sends what one participant of a fight sees and believes, which the player may not know, and nothing the player
    wrote. What that participant cannot see, such as the player's ammunition or a hidden fighter, is left out;
  - a combat reply sends the player's words to the participant, the public outcome and the beliefs both hold true.
- If a key may have leaked, revoke it with the provider first; removing it here does not disable it.

Catalog weights are downloaded into the model directory only by `./start.sh --models fetch`
(P21.2) and by the service `models-download` (below); the owner may still place a file there
by hand, as docs/34 section 6 allows, and the engine does not verify such a file. The fetch command's one-off containers run a pinned image with a read-only root, no
capabilities and no secrets, and only the second has egress and write access to that
directory. That one starts only after the owner has seen the license and confirmed it
for the named model. A file is installed only when its exact size and SHA-256 match the
reviewed catalog, and HTTPS is required for catalog URLs and redirects. The digest, not
the transport or the host, establishes a file's identity. This protects integrity
against the catalog's recorded hash. It says nothing about a model's safety or quality.

The service `models-download` ([ADR 0063](adr/0063-the-owner-downloads-local-models-in-the-application.md); written, not run)
applies the same file rules for a download that the owner starts in the application. It is the one long-running container
with both egress and write access to the model directory, so what it accepts is narrow: a catalog ID with the license ID that was
shown, never an address, a name or a path. Only the engine can reach it, over an internal network. It has no secret, database or
published port. It runs with the owner's numeric account, because its files belong to the owner, with a read-only root and no
capability. The engine keeps neither a route out nor a mount of the directory. No key protects the hop from the engine.

The account-free integration test verifies HTTP, socket access,
password-authenticated TCP and neutral persistence on recreation of all services;
it never loads an account. This does not establish tool/inference containment or
account readiness. See [deployment details](22-container-deployment-and-startup.md).

The backend's opt-in Spring `packaged` profile now requires a config tree at
`/run/secrets/` and consumes `postgres_password` without a password environment
variable or command argument. Missing mount/password properties abort startup;
normal explicit Spring overrides still apply. Tests use only neutral temporary
files and cover trailing newlines and paths with spaces. This is application
configuration and verified Compose engine secret wiring on Windows Docker
Desktop Linux containers. Native Linux secret-file UID readability remains a
host qualification requirement: do not solve it by making secrets world-readable.

## 7. Data storage and retention

Store application data outside the source checkout. The packaged profile uses separate Docker-managed persistent volumes for PostgreSQL, registered content/assets, and private runtime state; host development may use an OS-appropriate owner data directory. Separate exports, logs, and temporary workspaces, and record their actual locations and retention during implementation. Never rely on a container's writable layer for durable campaigns. See [container deployment](22-container-deployment-and-startup.md).

Default retention proposal: committed state/events until owner deletion; five rolling recovery snapshots plus daily backups according to configured retention; ordinary diagnostic logs seven days; raw AI prompts/traces off by default; expired temporary workspaces cleaned after task reconciliation. Retention is configurable and recorded in settings. Do not claim deletion from the local disk also deletes provider-side data; account/service policies are separate.

P03.3's internal canonical commit accepts bounded, already-resolved backend data and
rejects ambient transactions. Only database/JSON dependencies execute inside it;
inference and delivery must run outside. Campaign/journal locks, exact revision and
resource version checks protect atomic state/events/settlements/receipt/outbox writes.
Immutable outbox envelopes contain scoped references only; future workers must build
authorized projections and deduplicate delivery by message identity. No worker,
acknowledgment, pruning policy or owner authorization endpoint is delivered here.
P03.5 adds a database-clock campaign mutation lease with a monotonic fence; commits
and new draws require the current token, and a commit releases it atomically. See [commit limits and timeout contract](07-turn-protocol.md#5-canonical-commit).

## 8. Backups and restore

An independently restorable backup includes database data, referenced immutable content revisions, registered asset files, schema/version manifest, and checksums. A copy of one summary or a checkpoint in the same database is not sufficient.

Create backups before migration, restore replacement, and significant canon correction. Restore first validates archive limits, hashes, schema versions, content dependencies, ruleset support, and inventory/encounter invariants. Default restore creates a new campaign identity with source provenance, avoiding accidental overwrite. Replacing an existing campaign requires a concrete preview and explicit owner action.

P16.3-A (21 November 2026) implements this for canon corrections of knowledge claims, as a backend service with no
route yet (`corrections.CanonCorrections`). The preview runs the correction and rolls it back, so it reports the
exact impact: the claim before and after, its source events, carried beliefs, changed plans and summaries that
become stale. Applying requires the approved preview's digest. Before writing, the engine takes a full-owner campaign
export at the corrected revision. The approved preview and that export are stored in `canon_correction` (V36), and the
database checks both digests. The correction appends one internal audit event and never edits an earlier event. This
backup lives in the same database: it records the state before the correction, it is not an independent recovery
copy. Since P16.4-A its bytes can be restored as a new campaign (below). Content-revision migration previews are not
implemented.

P16.4-A (21 November 2026) restores one full-owner campaign export, as a backend service with no route or preview
yet (`exports.CampaignRestores`). The owner names the destination adventure; nothing is inferred and nothing is
matched by title. A restore always creates a new campaign and never writes into, replaces or merges with a stored
one. Before writing, it checks the size (96 MiB), the SHA-256 the export reported, the format and audience, the
document's own consistency, the Flyway schema version and the exact set of campaign tables, the owner's destination,
and a sealed destination revision with the same pack, version, content hash and ruleset. Exports carry no pack
files, so that revision supplies the original artwork; an adventure bundle can bring it first. Fresh identities are
the default: every UUID of the exported rows gets a new one, in the same order, and each occurrence in text and JSON
values is replaced as well. Kept identities are an explicit choice for a clean installation, and any collision
refuses the restore. Rows are inserted in one transaction with ordinary triggers suspended
(`session_replication_role = replica`, transaction-local), because the triggers guard live transitions and append
stream messages the export already holds. Check and unique constraints still apply, and every foreign key of the
restored rows is verified before commit. This needs a database role allowed to set that parameter. The source's
scheduler tasks (`inference_task`), image jobs (`runtime_image_job`), prepared fights (`encounter_plan`), generated combat replies (`combat_reply`) and
the player's decision about the story memory (`campaign_story_memory`) are not restored. Not yet implemented: source provenance on the restored campaign,
a restore preview, replacement of an existing campaign, and the trigger-level invariants (encounter, quest and
provenance guards), which are not rechecked on restored rows.

Test restoration into a fresh database and asset directory. Verify sample encounters, quests, operations, and pending decisions. A backup job is not considered successful merely because an archive file exists.

P03.5 delivers a baseline [database backup tool](../tools/database_backup/README.md) for a
trusted owner with writers stopped. It produces a `pg_dump` custom archive and a
manifest written last, holding the version, catalog, size and SHA-256. Restore
validates the archive before any write and goes only into a newly created database,
in one transaction. It compares the migration catalog and retires every saved
mutation lease; engine startup reconciliation then runs before HTTP. A manual
PostgreSQL 18.6 rehearsal checked backup, refusal to reuse a directory, tamper
rejection, restore, data equality, lease retirement and reconciliation on startup.
External assets, unregistered packs, campaign-identity restore, replacement preview
and the full QA-23 rehearsal remain later work (P16, P18). P04.6 extends the exact
backup allowlist to V8, including registered original pack bytes, hashes, exports
and both sealed report versions; it does not rewrite old seals or accept older
archive schemas implicitly. A disposable V8 dump/restore rehearsal preserved both
complete bilingual fixture inventories, raw hashes, exports, metadata and sealed
report versions 1/2 exactly, with the source unchanged. Reports were explicit
recovery fixtures; this does not establish a historical pack import or full QA-23.

P14.2-B (21 November 2026) rehearses the shipped tool on the bundled sample with
`tools/container_packaging/test_sample_restore.py`. The backup is taken during an
active fight, with an attempt cut off before its commit, its permit held and
narration owed. It is restored into a new database and started in a new JVM with an
empty managed-folder root. All rows, content hashes and an image asset come back. The
attempt ends before commit with its dice, a consumed item and a paid quest reward
replay their receipts without repeating, and the fight continues with the same dice.
A fight inside a round, stored cues, a runtime session record, campaign-identity
restore and a packaged `./start.sh` restore remain unrehearsed; see the
[backup tool notes](../tools/database_backup/README.md#live-sample-rehearsal-p142-b-v32).

P03.6 extends that tool to V6 and all preparation tables. After verified restore,
one transaction increments recovery generations/storage versions, appends an
invalidation to usable plans and retires mutation leases. All old writers/runtime
workers must be stopped: this is single-installation recovery, not concurrent
campaign cloning. Job startup reconciliation supersedes unfinished old-generation
work and preserves attempt history before claims/admissions are allowed. A populated
V6 rehearsal on 24 October 2026 preserved snapshots, plan/admission bytes, delivered
critical-job origins and Italian preferences; generation 0→1 and fence 4→5 retired
saved capabilities, the plan became invalidated, and jar startup superseded a saved
running job. World revision/turn/time/event counters remained 7/3/60/12.

## 9. Startup and shutdown

The packaged entry point is the future root `start.sh`. It orchestrates the Compose stack, validates prerequisites and account readiness, and preserves existing configuration and volumes on repeated start or stop. The backend sequence below runs inside that deployment. Database health and backend readiness must be checked explicitly. Runtime account availability is a separate gameplay-readiness state, not a reason to erase data or a live-inference health probe.

Startup order: load configuration → verify filesystem permissions → connect database → validate/apply supported migrations after required backup policy → reconcile unfinished operations, leases and preparation jobs (P03.5–P03.6; a failure aborts startup) → check content dependencies → start HTTP → lazily connect Codex when requested or when an opted-in readiness check runs.

An unavailable narration runtime does not prevent local inspection of a valid saved campaign. A missing database or incompatible schema blocks mutation. Startup never silently resets a campaign.

Since P09.5 the "check content dependencies" step is the memory reconciliation pass, a lifecycle
step after every recovery callback and before HTTP: it diagnoses each campaign's pinned content
(a missing, corrupt or rules-incompatible closure pauses that campaign's mutation, which command
admission enforces with 409 `COMMAND_DEPENDENCIES_MISSING`), replaces unusable checkpoints from
canonical state and retires summary work of a diverged or rolled-back history. Unlike the journal
pass, a failure there is logged and does not abort startup, because it repairs only derived data
and every decision is re-derived where it is used
([docs/08 section 10](08-memory-and-continuity.md#p095-restart-reconciliation-missing-dependencies-and-the-resume-card)).

For the packaged profile, the backend closes owned turns/connections and Compose stops only that installation's services with an appropriate grace period. Direct child-process termination applies only to the local stdio probe/development profile. Stop and restart preserve persistent volumes; destructive reset and independent backup/restore remain separate owner operations.

Shutdown: reject new mutation requests → stop admitting background jobs → request cancellation of live AI tasks → reconcile receipts → persist final operation states → stop or flush bounded jobs → close owned runtime input and wait → terminate only owned child processes if necessary → stop HTTP and close database pools. Closing a browser tab does not necessarily stop the backend. The UI must explain actual application status.

## 10. Observability

Measure local read latency, rule execution time, database commit time, AI queue/generation latency, time to first permitted narrative, context estimate, output validity, repair count, session renewal reason, encounter fallback rate, and stale-summary jobs. Correlate operation, campaign, source revision, and adapter generation using privacy-safe IDs.

Avoid logging complete prompts or private dialogue by default. Structured error codes should diagnose unsupported runtime, account unavailable, context overflow, invalid proposal, illegal action, stale state, lost lease, interrupted before commit, and committed narration pending.

The P01.2 probe retains only recognized runtime error variants; unknown strings or object keys become `unclassified`, since even an unknown error key can contain private data. Its final report omits raw errors, stderr and upstream bodies. Only the account-free scripted fixture logs upstream request bodies (neutral text plus runtime instructions) for settings/schema comparison, and its containers are removed afterwards. This fixture logging must not be enabled for live tasks. The opt-in live profile requires an explicitly named existing account volume and never copies host credentials or creates a missing volume. Internal fixture networking alone does not establish host/tool containment; the P01.3 managed tool-less profile and container isolation are verified separately ([ADR 0013](adr/0013-narration-runtime-isolation.md)).

P01.4 extends diagnostics with a bounded stderr summary: bytes classified (at most 65,536), truncation, line/level counts and a 16-entry tail. Line prefixes are limited to 512 bytes; raw text is discarded, including after the byte limit while the pipe continues to drain. Exact known module labels are allowlisted; unknown log-shaped labels become `unclassified` to prevent newline injection from smuggling private text into a diagnostic field. Shutdown records contain stage, exit code and duration only. EOF closes the RPC generation and discards/counts its buffered events. An unresolved request requires fresh-connection reconciliation; a timeout does not authorize replay or prove upstream cancellation.

## 11. Performance budgets

P01.7's [bounded qualification](../tools/runtime_probe/CONCURRENCY.md) explicitly
selects one active inference turn installation-wide. Scripted overlap measures
no live throughput, account headroom or service priority. Do not release a
permit on interrupt acknowledgment or connection loss; await terminal
confirmation/reconcile uncertain work. P08.6 implements the production priority,
finite queues, fairness, quotas, durable account backoff and restart reconciliation
with deterministic QA-37 evidence ([docs/06 section 12](06-codex-integration.md#p086-durable-fair-scheduling));
its ledger stores no instructions or outputs, and runtime references stay internal.
Optional jobs stay disabled or in explicit idle maintenance windows when safe
preemption is unproved; higher concurrency still requires authorized live evidence
and fails startup until then.

Initial targets on documented reference hardware with a warmed local database: public status/inventory query p95 under 200 ms; deterministic combat calculation excluding persistence p95 under 50 ms; normal canonical commit p95 under 250 ms; operation acceptance under 300 ms. These are measurable targets, not achieved benchmarks.

Do not give an end-to-end AI latency guarantee before measurement. Record provider latency separately from application overhead and include account/profile, context size, and test sample size in reports. A faster response with broken continuity is not an optimization.

## 12. Upgrades and incident recovery

Research extensions keep background planning and local media within the same
trust model. [Plan admission](28-asynchronous-narrative-planning.md) checks complete
engine-recorded dependencies, query epochs, ownership and fences twice; neither
a reviewer approval nor a model echo authenticates an output. Privileged plans,
budgets, job names and errors are never public narrative/media input. Reserve
interactive capacity, cap retries/speculation and preserve usage accounting
through restart/renewal; multiple runtime processes do not multiply entitlement.
P08.7 keeps planner work inside this model. Planning is off by default. Planner tasks run
only in the `quest-planner`/`privileged` session as preemptible background work, and their
prompts and outputs are never logged or stored in the scheduler ledger. Plan bodies live
only in private preparation tables, which only the preparation and planning packages read
(`PlanningBoundaryTest`). The preparation standing is internal and exposed by no endpoint.
The real-PostgreSQL suite checks that a secret plan proposal never reaches events, outbox,
journal, stream, publication or presentation rows.

The optional [speech worker](30-local-speech-synthesis.md) has no canonical-store,
runtime-account, host-home or Docker socket mount. Admit fixed public model
revisions and rights before an explicit installation, validate audio bounds and
reference types, keep consented private voice references out of ordinary story
exports, and reject arbitrary URLs, serialized code and model-supplied SSML.
GPU admission/OOM/worker loss falls back to text and must not restart a game
action. Locale changes and translated errors cannot bypass audience filtering.

Story bundles are untrusted imports regardless of sender; preview rights,
compatibility and IDs, enforce existing archive limits and create fresh local
identities. Do not transfer account credentials or private playthrough history
with a reusable authored adventure. See [portable stories](09-adventure-packs.md#14-portable-stories-and-person-to-person-sharing).

P16.2-B (`exports.AdventureBundles`; routes since P16.2-D) applies this as follows.
- A bundle is read only from sealed pack files. It cannot carry a save, a journal, account data or local identifiers.
- Import passes the whole archive through the pack staging boundary before anything else. Traversal, links,
  duplicates, ZIP64, bombs and the size limits are therefore refused there.
- Import then requires the canonical `bundle.json` to match the received packs byte for byte, and refuses files
  outside the pack folders, unlisted files and dependencies the bundle does not carry.
- An existing pack version with other bytes in a chosen destination stops the import before any write.
- Since P16.2-C every pack is also compiled in a read-only rehearsal before the first write. A pack that the engine refuses
  therefore leaves no workspace and no revision. A ZIP of one plain pack passes the same boundary but has no `bundle.json`,
  so nothing shows that its bytes are the author's; the SHA-256 of the archive identifies only what was received.
- Since P16.2-D the owner's browser can upload and download these files ([docs/13](13-api-and-ui.md#import-and-export-routes-p162-d)).
  - An upload is bounded (64 MiB by default), is held only in memory until the owner confirms its digest, and expires. No
    temporary file is written.
  - One archive operation runs at a time, and never more than one upload is held. A held upload stays in memory while an
    export is made. Expired bytes are freed at the next import request, not by a timer.
  - A refusal names the pack's own file and line and never a host path. Exception texts are not returned.
  - A campaign export needs a named audience. The `full-owner` file contains the campaign's secrets and is not for sharing.
  - The library page (P16.2-E) shows the texts of a file as plain text and never as markup or a link. It confirms only the digest it has
    shown, and it says before each download whether the file contains secrets.
- `AdventureBundlesTest` checks that none of ten hostile or inconsistent archives writes a row. It also checks that a
  recipient's save and conflicting revision are unchanged afterwards.
- Media are still checked by header only, and the pack contract has no per-asset rights records. Sharing rights
  therefore remain the author's declaration, not something the engine verifies.

Optional [STT input](35-speech-input-and-hands-free-play.md) has a separate
microphone boundary: explicit enablement and capture status, independent mute,
bounded ephemeral audio, admitted owner/session/origin checks and no account or
hidden-state access for the recognizer. Scope audio, vocabulary, drafts and late
results by adventure/campaign/capture generation. Raw recordings stay out of
ordinary logs, backups and exports; diagnostic retention requires separate opt-in.
No silent browser/OS/cloud recognition fallback is allowed. Treat transcripts as
untrusted drafts, bind explicit confirmations to one current preview, suppress
engine playback echo and route only confirmed input through the existing command
pipeline. Silence, reconnect or recognition failure cannot authorize a world
change. QA-45 passed only at disabled scope (P17.10-A: no capture, no audio
route, typed fallback); enabled-profile qualification is pending and capture
remains unimplemented/disabled.

Maintain supported engine, pack schema, ruleset, database, and narration runtime adapter compatibility tables (one per supported runtime). Back up before an upgrade that changes persistent formats. Unsupported inputs produce a controlled migration-required state. Do not silently downgrade content or rules.

For a suspected incorrect action, preserve the operation receipt, source event references, and last good backup. Disable further mutation if invariants are violated. Use an explicit correction or restore after diagnosis. Do not edit event history to conceal the fault.
