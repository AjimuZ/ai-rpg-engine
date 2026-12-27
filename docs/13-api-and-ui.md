# Application API and Player Interface


P06.1 implements an owner-scoped creation service, durable request results and
`POST /api/v1/campaigns` behind local Host/Origin/session/CSRF admission.
The trusted owner comes from server configuration, never a client owner field.
Creation accepts external profiles and grants through a verified pinned
dependency closure. Custom skill keys use root-local IDs or `pack#definition`
for dependency skills, including skills local to an external creation profile;
bare equal IDs from other packs are rejected.

`GET /api/v1/session` bootstraps the local session described in
[HTTP security](14-security-and-operations.md#4-application-http-boundary).
Creation requires `Origin`, the session cookie, `X-CSRF-Token` and UTF-8
`application/json`. The body is at most 16 KiB (including chunked bodies):

```json
{
  "requestId": "a4ef32ab-d8d5-4f21-a769-245262e23f8d",
  "adventureId": "b4ef32ab-d8d5-4f21-a769-245262e23f8d",
  "contentRevisionId": "c4ef32ab-d8d5-4f21-a769-245262e23f8d",
  "title": "First expedition",
  "narrativeLocale": "en",
  "choices": {
    "name": "Traveler",
    "archetypeId": "surveyor",
    "attributes": {},
    "skills": {}
  }
}
```

Identities are canonical lowercase UUIDs. `choices.background` and `choices.role`
are optional bounded strings; `archetypeId` may be missing/null for custom
allocations. Both allocation maps are required, with exact integer values.
Unknown fields (including owner, resource/item/ability overrides), duplicate keys,
bad UTF-8, trailing documents and type coercions are rejected. IDs and budgets
must resolve in the selected sealed snapshot. The example uses fixture-specific
choices; applications obtain creation metadata from later projection work.
Successful creation and identical retries return HTTP 201 with exactly
`campaignId`, `actorId`, `contentRevisionId`. No narration or game counter advances.
Changed-payload retries return 409; inaccessible adventure/revision returns 404;
malformed JSON/shape returns 400; illegal choices return 422; oversized bodies
return 413; non-JSON/encoded bodies return 415; admission fails with 403,
capacity with 429 and unavailable configuration/storage/content with 503.
Failures return only a stable `code`; raw pack, SQL and exception messages are
excluded. Retry uncertain responses with the original request and payload.

### Campaign projections (P06.2)

The read adapters use the same configured local owner, Host/Origin checks and
session cookie as creation. GET needs no CSRF token and returns `Cache-Control:
no-store`. `GET /api/v1/campaigns` returns `{campaigns, nextAfter}`. Optional
`adventureId` filters the owner page; `after` is an exclusive campaign UUID
cursor and `limit` defaults to 50 (1–100). Ordering is by campaign UUID; null
`nextAfter` ends the page. A foreign adventure produces an empty owner page.

`GET /api/v1/campaigns/{id}/{section}?adventureId={uuid}` requires the exact
owned adventure/campaign pair. Sections are `state`, `continue`, `known-state`,
`inventory`, `quests` and `abilities`. State and continue return the same
snapshot: `scope`, `campaign`, `player`, `resources`, `inventory`, `abilities`,
`knownFacts`, `quests`. Other sections return `{scope, data}` for that collection.
Scope carries adventure, campaign and content revision IDs plus state revision.
Campaign metadata carries title, mode, four world counters, update timestamp
and `pendingDecisionAvailable`. Raw decision JSON, seed identity, NPC state,
internal events, plans and pack definitions are never returned. P06.3 adds nullable
`startingSituation: {text, locale, fallback}` and `pendingDecision: {type, inputMode}`
to state/continue. New campaigns store a version-1 `STARTING_SITUATION` marker;
its public type is `STARTING_SITUATION` and input mode is `FREE_TEXT`. Text resolves
only `$pack` `/entrypoint/situation` from the sealed pinned root in the campaign's
narrative locale. Missing overlays explicitly fall back to the source language.
There are no invented choices, prologue, guide or accepted action. Unknown decision
shapes/versions, cleared decisions and legacy characters return null for both
fields; `pendingDecisionAvailable` still indicates any stored pending decision.
Reads never recreate a cleared marker or backfill old saves. Frontend binding and
command submission remain P05.6/P07. Pending-content failures return sanitized 503.

Player includes identity, display name, own location, integer attributes/skills,
background and role. Legacy campaigns without a creation-bound character return
`player: null`. Resources expose exact current/minimum/maximum values. Inventory
exposes item UUID, pinned definition ID and quantity; abilities expose learned
definition ID and rank, without claiming current legal use. Known facts retain
`KNOWN`, `BELIEVED` or `RUMORED` confidence; quests expose only known title,
objective and status. Unrevealed records are absent, never inferred from lore.
Definition labels/artwork and action legality remain later projection work.

All sections share one read-only repeatable-read snapshot per request. A section
over 1,000 records fails closed rather than returning a misleading partial list.
Continue performs no activation, narration, transcript delivery or world write.
Missing required input or malformed/noncanonical scope/cursor/limit returns 400;
nonexistent/foreign/mismatched scope shares 404; admission returns 403;
unavailable storage/content returns 503.
Errors contain only a stable `code`. Frontend API binding remains P05.6.

### Exact local consultations (P06.4)

`GET /api/v1/campaigns/{id}/consultation?adventureId={uuid}&command={text}`
uses the same local admission, scope authorization, no-store policy and sanitized
errors as projection reads. Whole aliases `status`/`stato` and
`inventory`/`inventario` are accepted after outer whitespace removal and
locale-neutral case normalization. Input is at most 64 UTF-16 units before
normalization. Missing, empty, oversized or unsupported text returns 400
`CAMPAIGN_READ_INPUT_INVALID`; sentences, punctuation and slash commands are
not interpreted or submitted as actions. Both languages work independently of
presentation locale. Pack aliases and arbitrary intent interpretation are excluded.

The response is `{type: "DETERMINISTIC_CONSULTATION", scope, passage: {kind, data}}`.
`STATUS` data contains only `{player, resources}`; `INVENTORY` data is the existing
owned inventory collection. Scope identifies the committed source snapshot;
it is not a new revision or delivery sequence. A legacy player remains null.
The passage can be rendered as a transient transcript entry or panel without
claiming an accepted action, narrative continuation or legal ability.
No transcript record is persisted by this GET. Optional durable transcript
storage/deduplication and browser rendering remain later delivery work; a future
writer must use its own delivery identity and must not advance world counters.
Continue/state never deliver or replay this passage automatically. Retries return
the same data while the committed projection is unchanged; after a world commit,
a fresh read may legitimately return a newer source revision. No runtime call,
operation, event, draw, outbox intent, timestamp or game counter is written.

### Persisted adventure library (P06.5 checkpoint)

`GET /api/v1/adventures?after=<uuid>&limit=<1..100>` returns
`{adventures, nextAfter}` for the server-configured owner. The default page size
is 50; UUID ordering is ascending and `after` is exclusive. A null `nextAfter`
ends that snapshot's page sequence; later pages use fresh committed snapshots.
Empty workspaces appear independently of installed packs or saved campaigns.
`GET /api/v1/adventures/{adventureId}` returns the same detached metadata shape:
`adventureId`, `title`, `genre`, `sourceLocale`, `metadataRevision`, `createdAt`
and `updatedAt`. The metadata revision is a storage version, not a world counter.
Equal titles never merge identities. No owner ID, specification, pack bytes,
campaign secrets, job state or media path is returned.

Both GETs require local session admission and return `Cache-Control: no-store`.
All methods below the adventure subtree receive the admission guard, including
unknown routes. Canonical lowercase UUIDs and bounded controls are required;
malformed inputs return 400 `ADVENTURE_READ_INPUT_INVALID`. Missing and foreign
workspaces share 404 `ADVENTURE_SCOPE_UNAVAILABLE`; storage failures return 503
`ADVENTURE_READ_STORAGE_UNAVAILABLE`. Reads neither create nor activate a
workspace. Use the existing campaign listing with `adventureId` and scoped
continue to read its saves. The browser binds these reads read-only: `/library`
lists saved cards by UUID and `/saved/<adventureId>?playthrough=<campaignId>`
shows one scope and selects only playthroughs listed under that adventure.
Malformed, foreign or duplicate rows are rejected rather than rendered, and a 403
triggers one session re-bootstrap. Switching adventures aborts the previous reads.
The packaged jar serves `/saved/<uuid>` and `/{en,it}/saved/<uuid>` (canonical
lowercase UUID only; the opaque query and hash are interpreted by the browser) so a
reload or language switch lands on the same scope. Selecting a playthrough shows its
public state and a read-only view of its operations: the state projection's starting
situation with an explicit note when it is shown in the pack's source language,
operation statuses and receipts from the status query and the resumable stream, and
the scoped persistent draft. The view submits nothing by itself; the saved stream cursor and
operation identities are what the explicit language reload preserves
([integration status](29-localization.md#p056-campaign-integration-status-28-october-2026)).
Both browser keys embed the adventure ID before the playthrough ID
(`engine.story-draft.v1:["<adventureId>","<campaignId>"]`, `engine.campaign-sync.v1:[…]`), so two
adventures with equal names never share a draft or a cursor; `campaign-isolation.spec.ts` (P06.5-B.2) proves this with
Vitest, together with aborted reads and rejected late replies when switching.
When an applied stream message or a reset names a newer `stateRevision` than the
displayed state, the view re-reads the state before polling again; a reset's head
replaces the stored cursor even if the stored value is larger.
Creating an adventure workspace from the browser is still pending. Playthroughs are created there since P14.1-C, and actions are
sent since P12.2-A in a fight, P17.3-B as words to the last speaker, and P08.8-C for everything
[the exploration list](#p088-exploration-actions) offers.

### Installed packs and browser playthrough creation (P14.1-C)

`GET /api/v1/packs[?adventureId=<uuid>][&after=<uuid>][&limit=<1..100>]` (`InstalledPackService`,
[ADR 0047](adr/0047-installed-pack-listing-and-browser-playthrough-creation.md)) returns `{packs, nextAfter}`:
the owner's **sealed** content revisions, optionally only those of one adventure, ordered by revision UUID
(default page 50, exclusive `after`, null `nextAfter` ends the page). Each row has exactly `contentRevisionId`,
`adventureId`, `packId`, `packVersion`, `sourceLocale`, `admittedAt` and the sealed manifest's `title`, `summary`,
`authors` and `license` in the pack's source language. Hashes, file lists, rules, lore, secrets, import reports
and owner identity are never returned, and import diagnostics are not part of the listing yet. The whole
`/api/v1/packs` subtree has the same admission as `/api/v1/adventures` (session cookie for GET, `no-store`).
Malformed or noncanonical controls return 400 `PACK_READ_INPUT_INVALID`. A missing or foreign `adventureId`
returns 404 `PACK_SCOPE_UNAVAILABLE`, not an empty page. Storage failures return 503
`PACK_READ_STORAGE_UNAVAILABLE`, and a sealed manifest without its schema-guaranteed fields returns 503
`PACK_READ_CONTENT_UNAVAILABLE`.

`GET /api/v1/packs/{contentRevisionId}/characters?adventureId=<uuid>&locale=<en|it>` (`ReadyCharacterService`,
[ADR 0072](adr/0072-new-playthrough-offers-the-ready-made-characters.md)) returns `{contentRevisionId, locale, characters}`:
the ready-made characters of one sealed revision, in the order of the pack, or an empty list. Each has exactly `archetypeId`,
`name`, `attributes` and `skills`; a value is `{id, name, value}`, and a name is `{text, locale, fallback}`. The values are
resolved by the code that creates the character, and one that this code refuses is left out: a rank in a dependency's skill is
checked against that skill's own limit only there. Budgets, traits, starting items, abilities and secrets are never returned.
Admission and error codes are the ones of the listing above: 400 for a missing or malformed control, 404 for a missing, foreign
or unsealed revision, and 503 when storage or the sealed content cannot be read.

The browser binds the listing in `SavedLibraryClient.packs`. Its strict parser `parsePacks` rejects unknown page or row
fields, rows of another adventure, duplicate revisions, noncanonical UUIDs and unbounded text. The saved-adventure
view links to `/adventures/<adventureId>/create`. A URL matcher sends a canonical UUID there to
`PlaythroughCreation`, while preview identities keep the preview form. The screen reads the adventure and its
sealed revisions, preselects the only revision (several must be chosen), and validates a trimmed playthrough title
(1–200) and character name (1–60). For the chosen revision it reads the ready-made characters
(`SavedLibraryClient.readyCharacters`), shows their attributes and skills, and preselects the first. The last choice is an
untrained character, with every attribute and skill at its lowest value. When the list is empty or cannot be read, the screen
says that the playthrough starts with that character, offers to read a failed list again, and does not block creation. Every
failed read is announced.

Only the player's "Create playthrough" press sends `POST /api/v1/campaigns` (`CampaignTransport.create`, with the
CSRF proof). The body is `{requestId, adventureId, contentRevisionId, title, narrativeLocale, choices: {name,
archetypeId, attributes: {}, skills: {}}}`. `archetypeId` is missing for the untrained character, whose values are the
profile's minima, and `narrativeLocale` is the interface language. The 201 reply must have exactly `campaignId`, `actorId` and the requested
`contentRevisionId`. Then the screen opens `/saved/<adventureId>?playthrough=<campaignId>`, the live campaign view.

The same choices keep one request identity until the playthrough exists, so pressing again repeats the same request.
After a lost reply (network failure, or a body cut off) or an unverifiable one, the server then returns the stored
playthrough. The character that was sent stays selected for its content version until the player selects one, also when a
failed list is read again meanwhile. Changed choices, or `CREATION_REQUEST_CONFLICT`, start a new identity. A refused
creation stores nothing, so repeating its identity is safe. After a lost reply a 5xx, `CREATION_BUSY` or a refusal
without a `CREATION_*` code (session, request limit) says nothing about the first request, so the screen goes on saying
that the playthrough may exist, never "Nothing was created". Refusal codes have a closed table of English and
Italian sentences in `playthrough-creation.ts`. The pending identity is kept in memory only. Custom
allocations are not offered, because no read API projects the budgets of a creation profile yet.

### Import and export routes (P16.2-D)

An import has two steps, so the owner reads what would be installed before anything is written. `PackImports` holds one
checked upload for the whole installation, in memory only. A new upload replaces it, a restart forgets it, and it
expires after `engine.imports.preview-minutes` (15, 1 to 60). The [library page](#library-page-for-adventure-files-p162-e)
uses these routes since P16.2-E. The reasons are in [ADR 0067](adr/0067-an-import-is-checked-in-memory-and-confirmed-by-its-digest.md).

| Route | Success | Refusals |
| --- | --- | --- |
| `GET /api/v1/packs/imports` | 200 `{maximumBytes, pending}`; `pending` is the report below or null | 403 |
| `POST /api/v1/packs/imports[?destination=<uuid>]`, body `application/zip` | 200 with the report, also when `blocking` names a problem | 400 `IMPORT_INPUT_INVALID`, 404 `IMPORT_DESTINATION_UNAVAILABLE`, 413 `IMPORT_TOO_LARGE`, 415 `ZIP_REQUIRED`, 422 `IMPORT_REFUSED` with `diagnostic` (the archive cannot be read), 429 `IMPORT_BUSY`, 503 `IMPORT_STORAGE_UNAVAILABLE` |
| `POST /api/v1/packs/imports/{importId}/confirm`, body `{"sha256": "<digest of the report>"}` | 201 `{adventureId, adventureCreated, packs: [{id, version, revisionId, created}]}` | 400, 404 `IMPORT_EXPIRED` or `IMPORT_DESTINATION_UNAVAILABLE`, 409 `IMPORT_CHANGED` (another digest), 422 `IMPORT_REFUSED`, 429, 503 |
| `POST /api/v1/packs/imports/{importId}/discard`, body `{}` | 204 | 400, 404 `IMPORT_EXPIRED`, 429 |
| `GET /api/v1/packs/{contentRevisionId}/bundle?adventureId=<uuid>` | 200 `application/zip`, named `<pack ID>-<version>.zip` | 400 `EXPORT_INPUT_INVALID`, 404 `EXPORT_SCOPE_UNAVAILABLE`, 422 `EXPORT_REFUSED` with `diagnostic`, 429 `EXPORT_BUSY`, 503 `EXPORT_STORAGE_UNAVAILABLE` |
| `GET /api/v1/campaigns/{campaignId}/export?adventureId=<uuid>&audience=<player or full-owner>` | 200 `application/json`, named `playthrough-<first 8 of the ID>-r<revision>-<audience>.json` | as above; 422 has no `diagnostic` when the campaign exceeds an export bound |

- **Report.** `importId`, `sha256`, `expiresAt`, `kind` (`BUNDLE` or `PACK`), `destination` (null for a new adventure),
  `packs`, `warnings` (`code`, `file`, `line`, `message`; at most 100), `warningsTotal` and `blocking`. Each pack has `id`,
  `version`, `title`, `summary`, `sourceLocale`, `overlays`, `license`, `authors`, `provenance` (`source`, `notice`),
  `dependencies` (`id`, `version`), `fileCount`, `bytes`, `rulesetMatches` and `standing` (`NEW`, `INSTALLED`, `CONFLICT`).
- **Diagnostics.** `blocking` and `diagnostic` have `code`, `file`, `line`, `column` and `message`. The file is a name inside
  the uploaded archive, never a path of this computer.
- **Confirming.** The digest must be the one of the report, so what is imported is what the owner read. The archive is read
  and checked again. After an import its bytes are dropped and the result is remembered for one more preview life: a
  confirmation whose reply was lost can be repeated and returns the same identities.
- **After a storage failure** the preview stays and can be confirmed again. If no destination was named, that creates another
  new adventure; a part that the first attempt sealed stays in the first one.
- **Size.** One upload is at most `engine.imports.max-archive-mib` (64, 1 to 100). A declared oversize is refused before the
  body is read, and the browser may then report a lost connection instead of the 413. A page should therefore compare the
  file with `maximumBytes` first.
- **One at a time.** Uploading, confirming, discarding and the making of both exports share one permit. A second request gets
  429 at once and can be repeated.
- **Downloads** carry the SHA-256 of their bytes in `X-Content-SHA256`. In a file name, every character other than letters,
  digits, `.`, `_` and `-` becomes `-`. Refusals are JSON, so a caller of the bundle route accepts `application/json` too.

### Library page for adventure files (P16.2-E)

`/library` holds the import (`library/pack-import.ts`) and `/saved/{adventureId}` the downloads
(`library/adventure-downloads.ts`). Both use `library/pack-import-client.ts`, which validates every reply before a screen sees it.

- **On load** the library page asks once for the size limit and a checked file that still waits. A reload during the decision
  therefore shows the same report again. Nothing else is requested before the player chooses a file.
- **Checking.** The page compares the size with `maximumBytes` before it sends the file. It renews its CSRF proof first, because an
  engine that refuses an old proof answers before it has read the file. The destination is a new adventure or one that the list
  above has loaded.
- **Report.** The page shows each pack with its license, authors, origin, languages, dependencies, size and standing, then the
  SHA-256 and the time until which the engine keeps the file. Author texts are plain text in the pack's language, and diagnostics
  are English. A report with `blocking` has no confirm button.
- **Confirming** sends the digest of the report shown. After a lost reply, `IMPORT_BUSY` or `IMPORT_STORAGE_UNAVAILABLE` the report
  stays, so the player can repeat it. After `IMPORT_EXPIRED`, `IMPORT_CHANGED` or `IMPORT_DESTINATION_UNAVAILABLE` the player chooses
  a file again. The library then reads its list again.
- **Downloads.** The installed packs are read only when the player opens "Download and share". Each file is saved under the name the
  engine declared, and its SHA-256 is shown. Two buttons separate the player copy from the full copy with its secrets.
- **Codes.** `library/pack-import-messages.ts` explains every code of the two controllers;
  `python tools/repository_checks/checks.py localization` fails when one is missing.
- **Limits.** The page shows no progress of a long upload and offers no restore. Neither page was run in a browser.

## 1. Contract status
## 1. Contract status

Except for the session/creation/projection/consultation/library/installed-pack/import/export endpoints above, the following endpoints and DTO
fields are proposed v1 contracts. There are no generated OpenAPI definitions.
API and content versions are separate. Use an `/api/v1` namespace and explicit
schema versions for persisted/imported data.

## 2. Proposed endpoint families

| Method and path | Purpose | State behavior |
| --- | --- | --- |
| `GET /api/v1/health` | Application liveness | No AI call |
| `GET /api/v1/readiness` | Database, migrations, adapter support, configured AI readiness | Sanitized diagnostics |
| `GET /api/v1/packs/imports`, `POST /api/v1/packs/imports?destination={uuid}` | Read the held preview; upload one ZIP (a bundle or one plain pack) and check it completely | Owner action. Implemented (P16.2-D). Writes nothing to the database ([details](#import-and-export-routes-p162-d)) |
| `POST /api/v1/packs/imports/{importId}/confirm`, `POST /api/v1/packs/imports/{importId}/discard` | Import exactly the previewed archive, or forget it | Owner action. Implemented (P16.2-D). Seals new immutable revisions in a new or owned adventure; never overwrites one or touches a campaign. Repeating a confirmation returns the same identities |
| `GET /api/v1/packs/{contentRevisionId}/bundle?adventureId={uuid}` | Download a sealed revision with its dependencies as an adventure bundle for another person | Implemented (P16.2-D). No write. The ZIP holds the sealed files and a canonical `bundle.json` (format `engine.adventure-bundle`, version 1; [docs/09 section 14](09-adventure-packs.md#14-portable-stories-and-person-to-person-sharing)) |
| `GET /api/v1/packs` | List installed revisions and diagnostics | Public author metadata only. Implemented (P14.1-C) for the owner's sealed revisions without diagnostics ([details](#installed-packs-and-browser-playthrough-creation-p141-c)) |
| `POST /api/v1/campaigns` | Create from pack/ruleset revision and creation choices | Transactional and idempotent |
| `GET /api/v1/campaigns` | Owner's campaigns | Scope to local owner |
| `GET /api/v1/campaigns/{id}/state` | Player projection at one revision | No advancement |
| `GET /api/v1/campaigns/{id}/panels` | Player panels and journal at one revision (P10.5): clock, sheet, conditions, inventory and worn equipment, discovered quests, typed knowledge and promises, cursor-paged public event history; since P13.6-F also levels, priced choices and open lots | No advancement or write; public pack text only, no hidden quests or internal events ([details](#p105-panels-and-journal)) |
| `GET /api/v1/campaigns/{id}/book/{section}`, `GET /api/v1/campaigns/{id}/book/{section}/page`, `GET /api/v1/campaigns/{id}/book/chronicle/turning-points` | The in-game book (P22.9; written, not built, not run): the index of what the character knows, with a search, and one page. `chronicle` is the search of the past that was planned as `GET …/journal`; since P22.13-A it can be read with the turning points alone | No advancement or write; something unknown is as absent as something that does not exist ([details](#p229-in-game-book)) |
| `POST /api/v1/campaigns/{id}/book/{section}/opened`, `POST /api/v1/campaigns/{id}/book/{section}/mark` | How far the player has read, a bookmark and a note (P22.9-C; written, not built, not run) | The player's own marks: no revision, event or world time changes; only a note the player shares reaches the narrator ([details](#p229-in-game-book)) |
| `GET /api/v1/campaigns/{id}/actions` | What the player can do now outside a fight (P08.8-B, extended by P08.8-C): reachable places, people to speak to, learned abilities and held items with the reason one cannot be used, steps of known quests, possible rests, and the longest wait | No advancement or write; no hidden-information hints ([details](#p088-exploration-actions)) |
| `POST /api/v1/campaigns/{id}/romance` | What the player allows in matters of love (P22.7-D; written, not built, not run) | The player's own setting: no revision, event or world time changes. Off by default ([details](#p227-d-romance)) |
| `GET /api/v1/campaigns/{id}/story-memory`, `POST /api/v1/campaigns/{id}/story-memory` | Whether summaries of this playthrough are written in the background, and the attempts they used in 24 hours (P22.13-D; written, not built, not run) | The player's own setting: no revision, event or world time changes. Off by default ([details](#p2213-d-story-memory)) |
| `POST /api/v1/campaigns/{id}/interpretations`, `GET …/{requestId}`, `POST …/{requestId}/cancel` | Typed words read as one proposed action, a question or a reason (P08.8-E; written, not built, not run) | Submits and stores nothing; the player confirms a proposal through the command route ([details](#p088-interpretation-of-typed-words)) |
| `GET /api/v1/campaigns/{id}/guide`, `POST /api/v1/campaigns/{id}/guide` | In-game help (P15.3-B): read the topics; ask one question about the game or about what the character has discovered | No advancement or campaign write; the question is neither stored nor logged; hidden truth is never a source ([details](#p153-b-in-game-help)) |
| `POST /api/v1/campaigns/{id}/commands` | Submit one typed action | Returns durable operation |
| `GET /api/v1/campaigns/{id}/operations/{operationId}` | Operation progress, receipt, or clarification | Safe retry/reconnect path |
| `POST /api/v1/campaigns/{id}/operations/{operationId}/cancel` | Request cancellation | Receipt determines whether effects already committed |
| `POST /api/v1/campaigns/{id}/operations/{operationId}/narration/retry` | Narration-only retry of a committed operation whose narration is pending (P08.5) | Never re-runs the action, rolls a draw or changes the receipt; at most three retries |
| `GET /api/v1/campaigns/{id}/stream` | Resumable authorized event stream | Transport delivery only |
| `GET /api/v1/campaigns/{id}/encounter` | Public current combat projection (P12.1-A): initiative, action points, zones and passages, standings and conditions, the player's own values, defenses known from assessments, objectives, legal candidates with costs and targets, the verdict awaiting settlement | No advancement or write; no raw enemy secrets ([details](#p121-a-combat-projection)) |
| `GET /api/v1/campaigns/{id}/encounter/plan`, `POST /api/v1/campaigns/{id}/encounter/plan` | Preparation of one fight (P13.2-C.6): read where it stands; ask for one | No advancement or campaign write, and no fight starts; an ask queues background work that may use the provider's allowance; off by default ([details](#p132-c6-preparing-a-fight)) |
| `GET /api/v1/campaigns/{id}/shops` | The merchants the player can deal with now, their goods with prices, and what they would buy (P17.1-D.4; written, not built, not run) | No advancement or write; empty when nobody trades here, during a fight or while the campaign is paused ([details](#p171-d4-shops)) |
| `POST /api/v1/campaigns/{id}/ai-session/renew` | Renew every AI session of an idle campaign (P09.4) | Does not advance the world or change the transcript; 409 while anything of the campaign runs |
| `GET /api/v1/campaigns/{id}/resume` | Short factual resume card (P09.5) | No advancement or write; shows missing pinned content and the mutation pause |
| `GET /api/v1/runtime/status` | Selected narration runtime (Codex or Claude) with its version, billing, readiness, sign-in word, holds, estimated cost and last change. Implemented (P20.3-C); Settings shows it (P20.3-D) | Owner-only and read-only; sends nothing to the runtime; no credentials, account, model or raw RPC identifiers; the runtime is changed through the launcher ([details](#p203-c-narration-runtime-status)) |
| `GET /api/v1/models/status` | Slots, assigned backends and models, billing and privacy classes, probe results, hardware profile and admission state | No keys or endpoint credentials; read-only. Implemented (P21.3-A) for the four slots, their class badges, fallbacks, acknowledgements and last probe; the hardware profile has its own route below, and the admission state is not part of it yet |
| `GET /api/v1/models/advice` | Hardware advice (P21.3-F.4): the rating of every catalog model for this computer, suggested slot sets, and the models each backend offers now. Settings → Models shows it (P21.3-F.5) | Owner-only and read-only; no key, address, path or full hardware profile ([details](34-inference-backends-and-model-selection.md#p213-f4-advice-route)) |
| `GET /api/v1/models/backends` | State of every backend, of its key and of its call budget (P21.3-E.5). Settings → Models shows it (P21.3-E.7) | Owner-only and read-only; contacts no provider; no key, address or model name ([details](34-inference-backends-and-model-selection.md#p213-e5-backends-route)) |
| `GET /api/v1/models/downloads` | Every catalog model with its size, license, notes and the state of its files, the free disk space, and the running or last download (P21.3-F.10). Settings → Models shows it (P21.3-F.11) | Owner-only and read-only; no path; `service` is `not-configured` after a start without a local backend ([details](34-inference-backends-and-model-selection.md#p213-f10-download-routes)) |
| `POST /api/v1/models/downloads` | Start the download of one catalog model. Body `{"model", "license"}`, where `license` repeats the license ID that was shown | Owner-only; 202 with the job; 409 `MODEL_DOWNLOAD_LICENSE_CHANGED` for another license; one download at a time; no field for an address, a file name or a path |
| `POST /api/v1/models/downloads/cancel` | Ask the running download to stop. Body `{}` | Owner-only; 202 with the job, or 409 `MODEL_DOWNLOAD_NOT_RUNNING`; nothing of the download is installed |
| `PUT /api/v1/settings/models` | Owner-only slot assignment and same-class fallback lists | Validates; a class change needs acknowledgement; keys are never accepted here (ADR 0021). Implemented (P21.3-A) without an audit trail; saving a changed assignment clears its probe result and retires the AI sessions bound to that slot, leaving other slots' sessions open (P21.3-B). A 409 `CLASS_ACKNOWLEDGEMENT_REQUIRED` carries `from` and `to`; the Settings → Models panel (P21.3-D) holds the request and repeats it with `acknowledgeClass` after the owner confirms |
| `POST /api/v1/models/probe` | Run the readiness probe of one slot assignment and record the result of a saved one (P21.3-A); a startup assignment is probed without recording (P21.3-F.2); the image slot is compared with the checkpoints its backend lists (P21.5-G). Body `{"slot": "text.standard", "live": false}`; `live` is optional, and `true` lets a backend that has such a test send one real request, which can be billed (P21.3-E.2) | Owner-only; sends no game content; 400 `MODEL_SETTINGS_MALFORMED` for a `live` that is not a boolean or is `true` for the image slot; 404 `MODEL_SLOT_NOT_ASSIGNED` for a slot with neither a saved nor a startup assignment |
| `PUT /api/v1/preferences` | Reading, sound, routing, renewal preferences | No game effects |
| `GET /api/v1/campaigns/{id}/export?adventureId={uuid}&audience=player\|full-owner` | Download a full-owner or player-facing export | Explicit audience selection, no default. Implemented (P16.2-D; [details](#import-and-export-routes-p162-d)); it is a GET because it changes no state. The document has format `engine.campaign-export`, version 1: `full-owner` copies every campaign-scoped row, secrets included; `player` holds only the player panels and the whole public journal. Neither export includes account data. Since P17.2-C both documents also carry a top-level `music` section (`note`, `recordings`: the complete credit record of every reviewed music recording the engine may play; no audio, no media address; a restore ignores it) |
| `POST /api/v1/restore/preview` | Validate archive compatibility and integrity | No overwrite |
| `POST /api/v1/restore/apply` | Restore reviewed snapshot to a new campaign identity by default | Owner action with concrete preview token. Planned: no route or preview exists yet. Since P16.4-A the backend service `exports.CampaignRestores` restores a full-owner campaign export, checked against its SHA-256, as a new campaign of an explicitly named owned adventure, with fresh identities unless the caller asks to keep them; it never matches by title and never writes into a stored campaign |
| `POST /api/v1/campaigns/{id}/corrections/preview` | Show proposed administrative correction | No mutation |
| `POST /api/v1/campaigns/{id}/corrections/apply` | Apply validated correction | Audit, backup, revision increment |
| `GET /api/v1/assets/{assetId}` | Serve one registered authorized asset | Path never supplied directly by client. Not implemented under this name: since P17.1-A the route below serves by hash inside one campaign, because a campaign scope is what keeps equal names from resolving to another campaign's art |
| `GET /api/v1/campaigns/{campaignId}/assets/{sha256}?adventureId={uuid}` | Serve one asset by SHA-256 to the owner of a campaign associated with it, or whose pinned adventure version binds it as artwork or as a music track in its presentation file (P17.1-A; since P17.5-C a file the version ships without binding it, a data file and another version's file are refused) | Same local admission as the other campaign routes; the client supplies no path. 200 with the stored media type, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; sandbox` and the hash as `ETag`. 400 `ASSET_REQUEST_INVALID` for malformed identities or hash, 404 `ASSET_NOT_FOUND` for every unknown, foreign, undeclared or unreadable asset, the same bytes in every case so a refusal never shows that the asset exists, 503 `ASSET_STORAGE_UNAVAILABLE`. Since P17.1-B the item icons of the playthrough panels use it; the line-audio button of P05.7-B.2.1 still requests `/api/v1/assets/<assetId>`, which no route serves |
| `GET /api/v1/campaigns/{campaignId}/artwork?adventureId={uuid}` | List the artwork in force for the owner's campaign (P17.1-B) | Same local admission. 200 `{"scope":{adventureId,campaignId},"artwork":[{category,subject,appearanceRevision,sha256,mediaType,width,height,credit}]}`: the newest accepted appearance of each category and subject, ordered by category then subject, at most 500; `[]` when there is none. No prompt, seed, path, URL or provider. The browser looks an item up by `category: item` and its definition ID, builds the hash URL above, and lists the credits. Since P17.1-C the list also holds the artwork the pinned pack's `presentation` file binds to entities ([docs/09](09-adventure-packs.md#33-presentation-declaration)), unless an accepted association exists for that subject, and the browser draws scene, map, portrait and UI images in a gallery. 400 `ASSET_REQUEST_INVALID`, 403 without admission, 404 `ASSET_NOT_FOUND` for a campaign the owner does not hold in that adventure, 503 `ASSET_STORAGE_UNAVAILABLE`. Reading it never starts a generation |
| `GET /api/v1/campaigns/{campaignId}/music?adventureId={uuid}` | Deliver the pinned pack's mood policy and own tracks (P17.2-D) | Same local admission. 200 `{"scope":{adventureId,campaignId},"policy":{state:mood}\|null,"tracks":[{id,mood,title,creator,license,licenseUrl,source,notices,modifications,sha256,mediaType}]}`. `policy` keys are only the closed public states `quiet`, `offered`, `fight`, `won`, `lost`, `settled` in that order, and `policy` is null when the pack declares none. A track is a sealed audio file of the pinned revision, fetched only through the asset hash route above. The body names no entity, event, path or hidden value. The browser reads it once per playthrough with a strict parser that drops the whole listing on any unknown key, state, mood, license, URL or hash, and then keeps the default policy and no pack track. 400 `ASSET_REQUEST_INVALID`, 403 without admission, 404 `ASSET_NOT_FOUND`, 503 `ASSET_STORAGE_UNAVAILABLE` |
| `GET /api/v1/campaigns/{campaignId}/artwork/requests?adventureId={uuid}` | List the scene, portraits and items the player sees now with the state of their runtime art (P17.6-C) | Same local admission. 200 `{"scope":{adventureId,campaignId},"capability":"enabled\|disabled\|unavailable","budget":{charged,limit,queued,running},"subjects":[{category,subject,label,state,errorCode}]}`; `state` is `missing`, `pending`, `ready` or `failed` (then `errorCode` is a fixed lowercase code). Subjects: the current location (scene), actors seen there and not since found absent (portrait, subject = actor ID), carried item definitions (item) and, since P17.1-D.6, those a merchant here sells to the player; never a `knowledge: secret` location or NPC, never a dependency pack's definition, and no subject of a category the pinned pack's `imageGeneration` policy does not declare `bounded` (P17.6-D). Since P17.6-D the state comes from the subject's newest durable job row, so it survives a restart; new failure codes include `image-review-rejected` and `image-job-interrupted`, and since P21.5-G `image-slot-changed`; `unavailable` then also means that the saved image slot leads to no installed backend. Reading queues nothing. 400 `ARTWORK_REQUEST_INVALID`, 403, 404 `ARTWORK_SUBJECT_UNAVAILABLE` for a scope the owner does not hold, 503 `ARTWORK_STORAGE_UNAVAILABLE` |
| `POST /api/v1/campaigns/{campaignId}/artwork/requests?adventureId={uuid}` | Ask for the runtime image of one subject in view (P17.6-C) | Same local admission with CSRF. Body exactly `{"category":"scene\|portrait\|item","subject":"..."}`, at most 1024 bytes; the server builds the appearance from public pack fields, so any other field is 400 `ARTWORK_REQUEST_INVALID`. 202 `{"admission":"queued\|coalesced","subject":{...}}` when a job runs for it, 200 with `reused`, `stale-appearance`, `disabled`, `unavailable`, `queue-full` or `budget-exhausted`. A subject out of view, hidden or unknown and a foreign scope are the same 404 `ARTWORK_SUBJECT_UNAVAILABLE`; 413 `ARTWORK_REQUEST_TOO_LARGE`; 503 `ARTWORK_STORAGE_UNAVAILABLE`. Changes no game state |
| `POST /api/v1/application/shutdown` | Stop local application gracefully | Owner action; owned resources only |

No endpoint proxies arbitrary runtime methods, SQL, filesystem paths, shell commands, or general-purpose AI tools.

## 3. Command envelope

Required fields: `requestId` (idempotency identity), `expectedRevision`, `commandType`, and bounded `payload`. Include command locale where it cannot be derived from the campaign. Typed combat payloads include actor ID, action/ability ID, targets, and destination if applicable. Free text is explicit input, never a replacement for validation.

The backend returns operation ID, accepted status, base revision, and a query/stream reference. The final receipt includes status, committed revision if any, source event IDs, known mechanical consequences, pending decision, and narrative delivery state. Do not return provider thread IDs or internal prompt text.

Use HTTP 202 for accepted asynchronous work, 200 for current/final queries, 201 for created resources, 400 for malformed input, 403 for denied origin/owner/capability, 404 for inaccessible identities, 409 for busy/stale/idempotency conflicts, 422 for valid-shaped but illegal content/action, 429 for local admission limits, and 503 for unavailable required runtime dependencies. Keep detailed safe error codes stable across localized messages.

### P07.1 admission and status

Implemented routes use the existing local session/owner admission and return
`Cache-Control: no-store`:

- `POST /api/v1/campaigns/{campaignId}/commands?adventureId={uuid}` admits an envelope
  and, since P07.4, resolves a fresh one locally in the same request.
- `GET /api/v1/campaigns/{campaignId}/operations/{operationId}?adventureId={uuid}`
  reads its durable status without changing any row.

Path/query UUIDs and `requestId` require canonical lowercase UUID text. POST requires
Origin, session cookie, CSRF token and UTF-8 JSON, with a 16,384-byte body cap even
for chunked input. The object has exactly `requestId`, `expectedRevision`,
`commandType` and object-valued `payload`. Revisions are nonnegative exact JSON
integers within signed 64-bit range; decimals/strings are not coerced. Type syntax
is `[A-Z][A-Z0-9_]{0,63}`. Unknown envelope fields, duplicate keys, invalid UTF-8,
multiple documents and malformed UUIDs fail before storage. For new requests, P07.2 applies the closed `MOVE`/`WAIT`/`SPEAK` payloads and
transactional eligibility checks in the [turn protocol](07-turn-protocol.md#p072-typed-intentions-and-atomic-common-semantics);
P07.3 adds `USE_ABILITY` (`abilityId`, `targetActorIds`) and the
[current-state rules](07-turn-protocol.md#p073-current-state-rule-validation).
Unknown types, arbitrary patches, extra/missing fields and wrong payload types are
semantic 422 errors. These are intentions only; the server calculates every effect
([local execution](07-turn-protocol.md#p074-local-action-execution)).

New requests return 202 after local execution with their final status: `COMMITTED`,
or `REJECTED`/`FAILED_BEFORE_COMMIT` when current state or storage refused them after
durable admission, or `CANCELLED` when an owner cancellation won the race (P07.5). Identical retries return 200 with the same operation ID and its
stored status and receipt; they never re-execute. Both and GET return exactly
`operationId`, `campaignId`, `commandType`, `status`, `baseRevision`, nullable
`committedRevision`, `operationVersion`, `replayed`, `createdAt`, `updatedAt`, nullable
`receipt`, relative `query` URL and, since P07.5, relative `stream` URL. `replayed` is
false for GET. `receipt` is the player-safe projection of a committed operation:
`stateRevision`, `firstEventSequence`, `lastEventSequence`, and for locally resolved
commands `commandType`, `elapsedSeconds`, `turnAdvanced`, `destinationId` (moves, and since P22.12-D1 a lost fight that ends elsewhere),
`resources` (the player's own net `resourceKey`/`before`/`after` changes), `calculations`
(`path`, `kind`, `value`, `drawOrdinals`), since P22.12-A for an attempt `attempt` (`success`, `dice`, `bonus`,
`score`; no dice when it was certain), since P22.12-B for a step to win somebody over also `contest` (`gained`, `pressed`,
`goal`, `goalMax`, `pressure`, `pressureMax`, `result` null, `won` or `lost`, and `againAfterDays` after a lost one, else null),
then `randomDraws` (`ordinal`, `sides`,
`value`). Stored receipt details, other actors' values, speech text, clarifications,
payloads, hashes, draw identities/seeds and lease/holder/fence values are excluded. An
operation status is stored progress, not evidence that a worker is currently alive.

| HTTP | Stable command code | Meaning |
| --- | --- | --- |
| 400 | `COMMAND_INPUT_MALFORMED` | Invalid JSON/envelope or missing/malformed scope identity |
| 404 | `COMMAND_SCOPE_UNAVAILABLE` | Missing/foreign owner, adventure, campaign or operation |
| 409 | `COMMAND_REQUEST_CONFLICT` | Same request identity with different normalized command |
| 409 | `COMMAND_STALE_REVISION` | Expected revision is below or above current revision |
| 409 | `COMMAND_CAMPAIGN_BUSY` | Live campaign permit or transient admission contention (nothing journaled) |
| 413 | `COMMAND_BODY_TOO_LARGE` | Body exceeds the byte cap |
| 422 | `COMMAND_INVALID` | Canonical bounds, unknown command type, invalid closed payload or generic patch |
| 422 | `COMMAND_MODE_ILLEGAL` | Current scheduling mode has no supported command contract |
| 422 | `COMMAND_DECISION_UNAVAILABLE` | Pending decision shape/version does not permit supported input |
| 422 | `COMMAND_ACTOR_UNAVAILABLE` | Missing creation player; or a recipient/target that is missing, foreign, the speaker itself, not co-present or concealed |
| 422 | `COMMAND_DESTINATION_UNAVAILABLE` | Destination unknown, concealed, current, unlinked or blocked, or the player has no current location |
| 422 | `COMMAND_ABILITY_UNAVAILABLE` | Ability not pinned or not learned by the acting player |
| 422 | `COMMAND_PREREQUISITE_UNMET` | A prerequisite ability or skill rank is missing; since P13.6-D also one of the ability a player wants to unlock; since P22.12-A also an attempt that no roll could bring off, and since P22.12-B such a step of a contest |
| 422 | `COMMAND_TARGET_ILLEGAL` | Target count violates the ability's policy, or the policy needs encounter zones; since P11.2 also an encounter participant who cannot be addressed (missing, the player, of a side the declared action does not admit, not standing or beyond speaking range); since P11.3 also an attack target the attack cannot reach (not a standing opponent, out of range, no line of sight, full cover) and an item target who is not the player or a standing ally in the player's zone; since P11.4 also an ability's targets when they are not of its side, not standing, out of its range or sight, too many, or named by a self ability |
| 422 | `COMMAND_RESOURCE_INSUFFICIENT` | A declared cost exceeds the player's current resource above its minimum, or belongs to another pack's vocabulary. P17.1-D.3: or the player has too little money for a purchase |
| 422 | `COMMAND_CONTENT_UNAVAILABLE` | The pinned content closure cannot be loaded by this engine build for a rule that needs it |
| 409 | `COMMAND_DEPENDENCIES_MISSING` | P09.5: the campaign's sealed pinned closure is missing, corrupt or unusable, so every fresh command is refused until the same content is restored or imported (checked right after replay; nothing journaled) |
| 422 | `COMMAND_EFFECT_UNSUPPORTED` | The ability's or item's effect program needs a later system (damage, healing, conditions, movement, reveal), more than 128 draws, more than 64 created units, or actor values from another pack's vocabulary |
| 422 | `COMMAND_ITEM_UNAVAILABLE` | P10.2: an item instance is not held by the party that must hold it, does not exist, has no use contract, or is worn when the action would use it up, give it away or trade it |
| 422 | `COMMAND_EQUIPMENT_ILLEGAL` | P10.2: wearing the item breaks a pinned slot, tag, capacity or hand rule (or it is already worn), or the item to take off is not worn |
| 422 | `COMMAND_QUANTITY_ILLEGAL` | P10.2: more units are named than the stack holds |
| 422 | `COMMAND_TRADE_REFUSED` | P10.2: an item has no declared value, or the counterparty would receive less value than it gives. P17.1-D.3: or the person does not trade, a merchant does not deal in that item or cannot pay for it, the money is spread over more than 32 stacks, or `TRADE_ITEMS` names a merchant |
| 422 | `COMMAND_QUEST_UNAVAILABLE` | P10.3: the quest is unknown, undiscovered, hidden background content, ended, or not in the status the request needs (accept needs `available`, suspend `active`, resume `suspended`) |
| 422 | `COMMAND_TIME_ILLEGAL` | P10.4: a wait longer than four hours, or a duration (waiting, travel or rest) that would carry the bounded world clock past its end |
| 422 | `COMMAND_REST_UNAVAILABLE` | P10.4: the rest policy is unknown, the location lacks its required tag, or it restores resources of another vocabulary than the player's |
| 422 | `COMMAND_ACTIVITY_UNAVAILABLE` | P22.10-C: the activity is unknown, belongs to another place, or its condition does not hold; the three are not told apart |
| 422 | `COMMAND_ACTIVITY_CLOSED` | P22.10-C: the activity cannot begin at this hour or on this day, or was done as often as it can be for now |
| 422 | `COMMAND_MEETING_UNAVAILABLE` | P22.10-D: that person does not meet the player at that place and time, is not free, or there is no room for one more meeting; the reasons are not told apart. A person who says no is no refusal |
| 422 | `COMMAND_MOMENT_UNAVAILABLE` | P22.11-A: that moment is not open, has no such choice, or the condition of the choice does not hold; the reasons are not told apart |
| 422 | `COMMAND_CONTEST_UNAVAILABLE` | P22.12-B: the person has no such contest, it is won, was lost too recently or waits for something, or it does not offer that step now; the reasons are not told apart |
| 422 | `COMMAND_ENCOUNTER_UNAVAILABLE` | P11.1: the encounter is unknown, belongs to another location or vocabulary, the player is defeated (Health at its minimum) or has a mapped role attribute that is missing, not an integer or outside the supported range 0..6, an encounter is already active, or the declared opening strike is forbidden by the template or names no hostile participant. P13.2-C.5: or the named prepared fight is not one of this campaign for that encounter at its present revision |
| 422 | `COMMAND_TURN_UNAVAILABLE` | P11.2: the tactical intention is not legal now: initiative is already rolled, there is no active encounter, or it is not the player's own decision (another participant acts or the round has closed); nothing is queued |
| 422 | `COMMAND_ACTION_POINTS_INSUFFICIENT` | P11.2: the move or declared action costs more action points than remain in the player's activation |
| 422 | `COMMAND_ZONE_UNAVAILABLE` | P11.2: the destination zone is unknown, the current zone, not one unblocked edge away or at its capacity |
| 422 | `COMMAND_SPEECH_LIMIT_REACHED` | P11.2: the speech-only utterances of the current activation are used up |
| 422 | `COMMAND_INTERACTION_UNAVAILABLE` | P11.2: the encounter declares no such social or scene action, it cannot be used from the player's zone, or its passage already has the requested state |
| 422 | `COMMAND_ATTACK_UNAVAILABLE` | P11.3: the player has no such frozen attack, or no ammunition left for it |
| 422 | `COMMAND_GUARD_UNAVAILABLE` | P11.3: the Guard action was already taken in this activation |
| 422 | `COMMAND_REACTION_UNAVAILABLE` | P11.4: the player's frozen profile has no such reaction |
| 422 | `COMMAND_ACTION_PREVENTED` | P11.4: an active effect prevents this action, its movement or its Focus cost |
| 422 | `COMMAND_OFFER_UNAVAILABLE` | P11.5: no offer with this identity is on the table: it was never made, was answered or has lapsed |
| 422 | `COMMAND_ADVANCEMENT_UNAVAILABLE` | P13.6-D: the advancement choice cannot be bought: the content declares no progression, the choice is unknown or not offered, is at its limit or already made, or costs more points than are waiting |
| 422 | `COMMAND_LOOT_UNAVAILABLE` | P13.6-E: no such unclaimed lot lies here: the fight or lot is unknown, was fought elsewhere or lost, its holder was not defeated, or the lot was already taken |
| 429 | `COMMAND_ADMISSION_LIMIT` | Two live mutation permits already belong to this owner |
| 503 | `COMMAND_STORAGE_UNAVAILABLE` | Required transaction/storage unavailable |

The existing filter supplies its local 403/415/429/503 codes before these handlers.
Errors contain only `code`, with no SQL, submitted text or internal exception.
Duplicate replay precedes revision, current typed/semantic/rule and busy/capacity checks.
Fresh requests check the content pause (P09.5), exact revision, typed/common semantics,
current-state rules, busy, then owner capacity. Concealment-sensitive rule failures share one code each, so a
rejection never confirms that a hidden location, route or actor exists.
New rejected requests consume
no journal identity or capacity, and no action is queued. Retry an uncertain
transport result with its original identity/payload; review a stale action against
fresh state before explicitly submitting another command.

This checkpoint connects no gameplay executor or browser Send action. Admission
stores a hash and fenced permit only; uncompleted work eventually fails through
expiry/recovery. It cannot apply arbitrary payload fields to canonical state.
Typed semantic resolution and public receipts arrived with P07.2–P07.4, delivery and
cancellation with P07.5 below; browser Send binding is still not connected, and P05.7 did not add it.

### P07.5 stream and cancellation

`POST /api/v1/campaigns/{campaignId}/operations/{operationId}/cancel?adventureId={uuid}`
requires the usual Origin, session cookie, CSRF token and JSON content type; the body
must be exactly the empty object `{}` (at most 64 bytes, whitespace allowed). It answers
200 with the operation body above plus `cancellation`:

| `cancellation` | Meaning |
| --- | --- |
| `CANCELLED` | Cancelled before commit (now or by an earlier request); `status` is `CANCELLED`, `receipt` is null, nothing changed |
| `ALREADY_COMMITTED` | The commit won; `receipt` shows the saved effects; queued or running narration is stopped and ends pending |
| `ALREADY_FINISHED` | Already rejected, failed or awaiting clarification; nothing changed |

Errors: 400 `COMMAND_INPUT_MALFORMED` (identities or body), 404 `COMMAND_SCOPE_UNAVAILABLE`,
409 `COMMAND_CAMPAIGN_BUSY` (lock contention, nothing written, retry is safe), 503
`COMMAND_STORAGE_UNAVAILABLE`. The UI distinguishes "cancelled before resolution" from
"action saved; narration interrupted" by `cancellation` and `status`.

`GET /api/v1/campaigns/{campaignId}/stream?adventureId={uuid}[&after={cursor}]` returns
`text/event-stream` with `Cache-Control: no-store`. The cursor is the last delivered
identity `<generation>:<sequence>` (canonical decimal, no leading zeros); the
`Last-Event-ID` header that browsers send on reconnect takes precedence over `after`, and
two such headers are malformed. The response starts with `retry: 1000`, then one frame
per message (`id`, `event`, single-line JSON `data`), at most 100 per read. It is a
bounded long poll: the server waits up to 15 seconds for new messages (polling storage
every 250 ms, a comment heartbeat every 5 seconds), then ends the response and the client
reconnects with its last identity. At most eight streams run concurrently (429
`STREAM_CAPACITY_EXCEEDED`). Errors before the first byte use the codes above; a failure
after streaming began only ends the response.

| Event | Data (all also carry `campaignId`) |
| --- | --- |
| `operation.accepted`, `operation.progress`, `operation.clarification`, `operation.rejected`, `operation.cancelled`, `operation.failed`, `narrative.ready` | `operationId`, `commandType`, `status`, `operationVersion`, `stateRevision` |
| `state.committed` | the same plus `receipt` (the player-safe projection above) |
| `narrative.pending` | the same plus `reason`: `NARRATION_UNAVAILABLE`, `NARRATION_CANCELLED`, `NARRATION_FAILED`, `GENERATION_RETIRED` or `NARRATION_INTERRUPTED` (legacy recovery) |
| `presentation.event` | the same plus `deliveryId`, `kind` (`SCENE`, `POSE` or `LINE_AUDIO`), `ordinal` and the references that kind holds: `sceneId`, `actorId`, `poseId`, `expressionId`, `lineId`, `assetId` |
| `stream.ready` | `stateRevision`; first frame without a cursor, `id` is the current head |
| `stream.reset` | `stateRevision`, `reason`: `CURSOR_EXPIRED`, `CURSOR_UNKNOWN` or `GENERATION_CHANGED`; `id` is the current head; reload the full projection |

Payloads, speech text, recipients, other actors' values, internal events, draw
identities, hashes and permits never appear. Delivery is at-least-once: clients
deduplicate by `id`, ignore messages older than their projection's revision, and never
resubmit an action on reconnect. `encounter.updated`, `media.ready` and
`application.closing` remain proposed for P11/P17/P02 lifecycle work.

Since P05.7-B.1.1 a stored presentation event is one more message of this log, with the same
`id`, cursor, reset and retention rules. Its `deliveryId` is
`<generation>:<sequence>:<operationId>:<ordinal>` and never changes, so a client that keeps
cues across connections or stream resets can drop a repeat by it. A cue is announced once: inserting
the same campaign, operation and ordinal again adds no message, even after the message left
the retained window. The browser protocol validates these frames and refuses a value that
is not a plain reference. Since P05.7-B.1.2.3.2 the settlement of a
publication that carries cues announces them before its `narrative.ready`, with the journal status of
that moment, but the grounded publisher produces none, so no turn produces events yet.
Since P05.7-B.2.1 the playthrough screen keeps the cues it applied (at most 32 per scope, ordered by
`ordinal` within each operation, a repeated `deliveryId` dropped, in memory only so a reload does not
replay them) and shows them as a "Scene and voices" list of text lines: scene, pose with expression, and
spoken line. A line cue with an `assetId` has a "Play line audio" button that requests
`/api/v1/assets/<assetId>` only after it is activated; that route is documented above but not yet served.

### P08.5 narration presentation and retry

Every operation body (submit, status, cancellation and retry answers) carries `presentation`:
null until the operation commits, then an object with exactly these fields.

| Field | Meaning |
| --- | --- |
| `mode` | `IN_PROGRESS` (narration is being produced: the first round before settlement, or a queued or running retry), `NARRATED` (validated narration is published) or `RECEIPT` (the deterministic fallback: the stored player-safe `receipt` is the presentation) |
| `reason` | For `RECEIPT` only: `NARRATION_UNAVAILABLE`, `NARRATION_CANCELLED`, `NARRATION_FAILED` (transport failures exhausted, output still invalid after its single repair, or the narrator declined), `GENERATION_RETIRED` or `NARRATION_INTERRUPTED` (a legacy commit without any round); otherwise null |
| `retriesRemaining` | Narration-only retries still allowed; 0 unless `mode` is `RECEIPT` and `status` is `COMMITTED_NARRATION_PENDING` |
| `narration` | For `NARRATED` only: `locale`, `repaired` and ordered `passages` (`messageId`, `kind` `NARRATION` or `CHARACTER_SPEECH`, `speaker` null or `{actorId, name}`, `text`, `locale`) plus up to three `suggestions` (`suggestionId`, `kind` `REPLY`, `QUESTION` or `ACTION`, `label`, `draftText`, `actionId`) |

Message and suggestion identities (`<operationId>:p<n>`, `<operationId>:s<n>`) are assigned by
the backend, never by the model. Speaker names come from the trusted context, not from model
output. A suggestion only fills the composer; it never submits. Event references, prompts,
runtime, model, effort and raw output stay private.

`POST /api/v1/campaigns/{campaignId}/operations/{operationId}/narration/retry?adventureId={uuid}`
has the same admission, empty `{}` body and error codes as cancellation. It answers 202 with
the operation body plus `narrationRetry: QUEUED` when one more presentation round was queued,
otherwise 200 with `IN_PROGRESS` (a round is queued or running, or the first narration is
still owed), `ALREADY_NARRATED`, `EXHAUSTED` (the original round and three retries were used)
or `NOT_COMMITTED`. A retry round never changes `status`: `COMMITTED_NARRATION_PENDING` keeps
recording that the action was saved without narration, and the round's result appears only in
`presentation`. Clients re-read the operation after a retry; retry rounds publish no stream
message, because the public stream types stay closed until the browser consumes a new one.
Cancelling an operation whose narration is pending stops a queued or running retry round.

`POST /api/v1/campaigns/{campaignId}/ai-session/renew?adventureId={uuid}` (P09.4) has the same
admission and empty `{}` body. It retires every AI session of the owner's campaign when nothing
of the campaign is running (no live mutation lease, no operation being resolved or narrated, no
running presentation or summary job, no dispatched inference task) and answers 200
`{"outcome":"RENEWED","renewedSessions":n,"stateRevision":r}`; queued work is not a reason to
refuse, it simply starts in the renewed sessions. Otherwise it answers 409
`SESSION_RENEWAL_BUSY` (nothing retired), 404 `SESSION_RENEWAL_SCOPE_UNAVAILABLE`, 400
`SESSION_RENEWAL_INPUT_MALFORMED` or 503 `SESSION_RENEWAL_STORAGE_UNAVAILABLE`. The body never
names a session. Each line's next task starts a fresh conversation with a continuity block
([docs/08 section 7](08-memory-and-continuity.md#p094-renewal-triggers-session-records-and-rehydration)).
No UI control calls it yet.

### P09.5 resume card

`GET /api/v1/campaigns/{campaignId}/resume?adventureId={uuid}` uses the admission, `no-store`
policy and error codes of the campaign projections: 400 `CAMPAIGN_READ_INPUT_INVALID`, 404
`CAMPAIGN_SCOPE_UNAVAILABLE`, 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`, 403 from admission. It
answers 200 with exactly `scope` (adventure, campaign and content revision IDs, state revision),
`title`, `mode`, `gameTurn`, `worldTimeSeconds`, `location` (`id`, nullable public `name` in the
narrative language with `nameLocale` and `nameFallback`; null for a legacy save without a player
location), `presentActors` (`actorId`, `name` of actors the player last saw there and has not since
found absent), `resources` (`key`, `minimum`, `current`, `maximum`), `encounter` (null without an
active encounter; since P11.6-B `encounterId`, `templateId`, `phase`, `round`, `acting`, `actionPoints`,
`playerDecision`, `speechRemaining`, `offer` with `offerId`, `recipientId`, `response`, `termsId`,
`termsKind` and `cost`, and `outcome` at `OUTCOME_PENDING`; see [docs/08](08-memory-and-continuity.md#p095-restart-reconciliation-missing-dependencies-and-the-resume-card)),
`pendingDecision` (`STARTING_SITUATION`, `FREE_INPUT` or `OTHER`), `awaitingNarrationTotal`,
`awaitingNarration` (newest 16 committed actions without published narration: `operationId`,
`commandType`, `status`, `committedRevision`, the player-safe `receipt` and `narration` with `mode`
`IN_PROGRESS` or `RECEIPT`, the public `reason` and `retriesRemaining`), `dependencies` (`status`
`AVAILABLE`, `UNSEALED` or `MISSING`, `mutationPaused`, and `issues` of `code`, `packId`,
`packVersion`) and `continuity` (`checkpoint` verification status, `publicSummary` state). Raw
decision payloads, hashes, paths, private definitions, real NPC positions, seeds and job internals
are never returned. Reading the card advances nothing and writes nothing. The playthrough view
reads it with the state and shows it above the action list
([docs/08 section 10](08-memory-and-continuity.md#p095-restart-reconciliation-missing-dependencies-and-the-resume-card)).

### P10.5 panels and journal

`GET /api/v1/campaigns/{campaignId}/panels?adventureId={uuid}[&before={sequence}][&limit={1..100}]` uses
the admission, `no-store` policy and error codes of the other campaign reads (400
`CAMPAIGN_READ_INPUT_INVALID` for a noncanonical identity, a `before` that is not a positive integer or a
`limit` outside 1..100; 404 `CAMPAIGN_SCOPE_UNAVAILABLE`; 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`; 403 from
admission). It answers 200 with exactly one consistent snapshot ([ADR 0027](adr/0027-player-panels-and-journal-projection.md)):

- `scope` (adventure, campaign and content revision IDs, `stateRevision`), `locale` (the campaign's narrative
  language, in which the event statements are worded), `contentAvailable` (false when the pinned content cannot be
  loaded: no names, no quests) and `clock` (`seconds`, `day` from 1, `hour`, `minute`, `second`).
- `calendar` (P22.10, [ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md); written, not built, not run): the current
  moment in the adventure's words, `part`, nullable `weekday` and nullable `date` (`day`, `month`, nullable `year`). The page shows it
  after the clock: "Day 1, 18:30 · Market Day, Dusk, 3 Frost 412". The member is absent when no pack declares a calendar.
- `coming` (P22.10-B, same decision; written, not built, not run): `events`, the next five dated events everybody knows of (`eventId`,
  `name`, nullable `place`, `clock`, `calendar`), and `deadlines`, the next three promises of the player that can no longer be kept when their time
  has passed (`commitmentId`, nullable `creditor`, `terms`, `termsLocale`, `starts`, `clock`, nullable `calendar`). Since P22.10-D `starts` is when
  a meeting begins, and null for any other promise; a meeting is sorted by it, `calendar` names it, and `clock` is the end. The page shows
  them under "What is coming" with the days left, "In 3 days · Day 5, 18:00 · Market Day, Dusk", and says what happens to a promise that is
  missed. The member is absent when nothing is coming.
- `character` (null for a legacy save without a player): `actorId`, `name`, `role`, `location` (`id`, nullable
  public `name`), `attributes` (`key`, `name`, stored `base` and `effective` value after active conditions),
  `skills`, and `derived` statistics recomputed from the pinned rules. `resources` (`key`, `name`, `minimum`,
  `current`, `maximum`), `conditions` (`id`, `name`, `stacks`, `remainingRounds`) and `abilities` (`id`, `name`,
  `rank`; learned, not necessarily usable now).
- `inventory` (`itemId`, `definitionId`, `name`, `quantity`, `rarity`, `rarityName`, `wornIn` slot or null) and
  `equipment` (`itemId`, `definitionId`, `name`, `slot`, `hands`).
- `quests`: discovered quests only (`available`, `active`, `suspended`, `completed`, `failed`) in identity order, each
  with `name`, `summary`, `status`, `updatedRevision`, `objectives` (listed once accepted: `id`, `description`,
  `optional`, `satisfied`, and since P22.12-C `answer`, what the character found out for an objective that asks a question and is met, in the
  language in which the playthrough keeps that fact, or null) and, once ended, an `outcome` (`id`, `kind`, `description`, `rewards` of item units).
  Undiscovered quests and hidden background quests that have not ended are never listed.
- `knowledge`: `discoveries` (typed statements with `stance` KNOWS, BELIEVES, RUMORED, SUSPECTS, DOUBTS or COMMON,
  `acquisition`, `informant` (what the player calls whoever told it, or null), `learnedWorldTime`, `statement` and its language;
  never truth) and `promises` (`kind`, `direction` YOU_OWE, OWED_TO_YOU or
  BETWEEN_OTHERS, party names, `terms`, since P22.10-D `fromWorldTime` (when a meeting begins, or null), `dueWorldTime`, `overdue`, and
  since P22.5-C `keptBy` and `questId`), newest first, at most
  100 each, with the full `discoveriesTotal` and `promisesTotal`. `keptBy` is `word`, `return`, `quest`, `meeting` or, since P22.12-D2, `debt` for a promise the player
  owes, with the quest in `questId`, and null for every other entry and while the pinned content cannot be loaded.
- `bonds` (P22.7-C, [ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md); written, not built, not run): the people the
  character has dealt with and there is something to tell about, companions first, then the latest, at most 100. Each has `actorId`, `name`
  (what the player calls them), `companion`, `stage` (the author's name in the language it began in, or null), `strained` (only with a
  stage), since P22.7-D `romance` ([below](#p227-d-romance)), up to three `reasons`, newest first, and up to 64 `tastes`. A reason has `cause` (`spoken-to`, `gift`, `trade`, `promise-kept`,
  `promise-broken`, `quest-ended`, `encounter-ended`, `deed`, since P22.11-A `moment-chosen`, since P22.12-B `contest-ended`), `effect` (`better`, `worse`, `mixed`), `questId` and `questName` for
  `quest-ended` only, and `clock`. A taste has `itemId`, `name` and `taste` (`loved`, `liked`, `disliked`, `refuses`). All of it is as of the
  last time the two dealt with each other. Values and dimensions are never sent. Empty without relationship rules and while the pinned content
  cannot be loaded. The player export holds the same list.
- `journal`: `entries` (`sequence`, `type`, `stateRevision`, the `clock` reading and a `statement` worded by the
  deterministic event statements in the narrative language), newest first, and `nextBefore`, the cursor for the next
  older page or null at the oldest event. A cursor is a sequence number of an append-only log, so an old cursor keeps
  paging the same past after new commits.
- `advancement` and `loot` (P13.6-F) exist only in content that declares them; see
  [below](#p136-f-growth-and-loot-in-the-panels).

Every `name`, `summary` and `description` is `{text, locale, fallback}` public pack text or null; the interface then
shows the stable identifier. Raw payloads, `INTERNAL` events, hidden quests, truth values, seeds, hashes and private
definitions are never returned. Reading the panels advances nothing and writes nothing. The playthrough view reads
them with the state and the resume card, re-reads them when the stream reports a newer revision, renders them
read-only, and fetches older journal pages on request. The legacy `/quests` and `/known-state` sections of the
state endpoint still read the unchanged free-text tables and are not used by the interface.

#### P13.6-F growth and loot in the panels

Written on 25 December 2026, analysed by a compiler front end, not built, not run. Two members end the reply. Each is **absent**,
not null, when the content does not declare it, so replies for other packs keep their bytes.

`advancement` is present when the pack of the player's creation profile declares `progression`:

- `level`, `maxLevel` (null for none), `experience`, and the thresholds `levelStart` and `nextLevel` (null at the highest level);
- `trainingPoints` and `attributePoints` waiting to be spent;
- `choices`: attributes, then skills, then abilities, by identity inside each group. A learned ability is not a choice any more.
  - `kind` (`attribute`, `skill`, `ability`) and `id` are the payload `ADVANCE_CHARACTER` takes; `name`, `from` and `to` describe
    the step;
  - `trainingCost` and `attributeCost` are what the command charges. A refused choice shows its price too;
  - `refusal` is null when the choice can be bought, otherwise one of `RANK_CAP`, `ATTRIBUTE_CAP`, `PREREQUISITE_MISSING`,
    `NOT_ENOUGH_TRAINING`, `NO_ATTRIBUTE_POINT`;
  - `needs` lists the prerequisites of an ability (`kind` `skill` or `ability`, `id`, `name`, `rank`, `met`) and is empty otherwise.

`loot` is present when an opponent of the content carries something. It lists the lots `CLAIM_LOOT` would accept now at the
player's location: `encounterId`, `lotId`, `holder` (the opponent's public name), `definitionId`, `name`, `quantity`. It is empty
during a fight, because the command is refused then.

The engine decides both with the rules of the commands (`Advancement`, `ProgressionStore.openLots`), so the interface never
computes a price or an eligibility. During a fight `advancement` stays readable, but a purchase is refused with
`COMMAND_MODE_ILLEGAL`. The player-facing export contains both members.

##### On the page (P13.6-G)

Written on 25 December 2026; the types were analysed, nothing was built and no browser showed it. `app-player-choices` stands above
the panels and renders each member that is present:

- **Growth.** The level, the experience the next level needs, the unspent points, and the choices grouped as attributes, skills and
  abilities. A group with something to buy starts open. A refused choice has the reason in words and no button.
- **Items left behind here.** Every lot with its quantity and the opponent that carried it.
- **Review first.** A button opens a review under it, and only its confirm button sends `ADVANCE_CHARACTER` or `CLAIM_LOOT`. The page
  builds the payload only for what the panels list as possible at the shown revision. A newer revision discards the review, and a
  lost reply is retried with the same request identity.
- **Fight or pause.** Growth stays readable without buttons, and one sentence says when the choices return.

The receipt gains sentences for `advancement` (experience, a new level, what was improved or learned, the points left) and for
`items` of kind `CREATED`. P17.1-D.5 adds one for every other kind: received, given, used up, equipped and taken off, and P22.12-D1 one for `LOST`, taken after a lost fight. A receipt names
definitions by identifier.

### P22.9 in-game book

*Written, not built and not run.*

Two reads, and since P22.13-A a third, answer from what play has stored ([ADR 0087](adr/0087-the-book-is-read-from-what-play-has-stored.md),
[ADR 0089](adr/0089-the-book-knows-people-as-the-character-last-knew-them.md)), and two writes keep what is the player's own
([ADR 0090](adr/0090-what-the-player-keeps-beside-the-book-is-not-part-of-the-world.md)). The reads use the admission and
the `no-store` policy of the other campaign reads, and the codes 400 `CAMPAIGN_READ_INPUT_INVALID`, 403, 404 `CAMPAIGN_SCOPE_UNAVAILABLE`
and 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`. `{section}` is `places`, `people`, `things`, `recipes`, `quests`, `tales`,
`factions`, `adversaries`, since P22.11-C `endings`, or `chronicle`.

- `GET /api/v1/campaigns/{campaignId}/book/{section}?adventureId={uuid}[&q={words}][&cursor={next}][&limit={1..100}]` answers 200 with
  `scope`, `locale`, `contentAvailable`, `section`, `total`, `fresh`, `seen`, `entries`, `events` and `next`. An entry is
  `{ref, name, state, clock, fresh, pinned}`; bookmarked entries come first. `fresh` counts the new entries of the whole section and is null in the
  chronicle, where `seen` is the revision the player has read up to, or null. `q` (at
  most 100 characters) keeps the entries whose texts hold every word, whatever their case and accents. `total` counts what was found and is
  null in the chronicle, whose lines are in `events`, newest first. `next` is the cursor of the next part or null; in the chronicle it can be
  there after a part in which nothing was found, because one request examines at most 1,000 stored events.
- `GET /api/v1/campaigns/{campaignId}/book/chronicle/turning-points?adventureId={uuid}[&q={words}][&cursor={next}][&limit={1..100}]` (P22.13-A)
  answers with the same form as the index of `chronicle`, whose `section` it has, and with those events alone the rest of the story stands on
  ([ADR 0104](adr/0104-turning-points-are-read-out-of-the-events.md)). A line can say more than the same event does in the chronicle: whom the character
  got to know with it, who began or stopped travelling along, and the words of a promise.
- `GET /api/v1/campaigns/{campaignId}/book/{section}/page?adventureId={uuid}&ref={ref}[&before={nextBefore}][&limit={1..100}]` answers 200
  with `scope`, `locale`, `contentAvailable`, `section`, `entry`, the public `text`, exactly one of `place`, `person`, `thing`, `recipe`, `quest`,
  `tale`, `faction`, `meetings` and `turn` as the section asks (none for an ending), `events`, `nextBefore`, `seen` (as it was before this reading) and
  `mark` (`{pinned, note, shared, version}`; null for a turn). For the chronicle `ref` is the `sequence` of any event of the turn. A page the
  character has none of is 404 `BOOK_PAGE_UNAVAILABLE`, whether such a thing exists or not.
- `POST /api/v1/campaigns/{campaignId}/book/{section}/opened?adventureId={uuid}` with `{"ref": "…" or null, "revision": n}` records that the
  player has read a page, or with null the whole section, as it was at that revision, and answers 200 `{"seen": n}`. The stored revision never
  goes back. The chronicle takes only null. A revision that is not reached yet is 400.
- `POST /api/v1/campaigns/{campaignId}/book/{section}/mark?adventureId={uuid}` with `{"ref", "pinned", "note", "shared", "version"}` replaces the
  bookmark and the note of a page and answers 200 with the mark. `note` is null or up to 2,000 characters; a shared one has at most 200. Asking
  again for what is stored changes nothing. 409 `BOOK_MARK_CHANGED` refuses a change based on an older `version`, 409 `BOOK_NOTES_FULL` a
  sixth shared note, 413 `COMMAND_BODY_TOO_LARGE` a body that is too large. The chronicle has no marks.

Both writes need the CSRF proof, use the codes of the reads, and change neither the revision nor the time of the campaign.

| Section | `state` of an entry | What only its page has |
| --- | --- | --- |
| `places` | `here`, `visited`, `reachable`, `heard` | `place`: `first` and `last` arrival, `visits`, `ways` (`place`, `seconds`), `people` last known there, `tales` about it |
| `people` | `here`, `seen`, `heard` | `person`: `role`, `first` (`sequence`, `place`, `clock`), `last` (`place`, `clock`, `seen`, `informant`, `missed`), `life` (`active`, `away`, `captive`, `dead` or null), `bond` as in the panels, `stages`, `vows`, `facts` about them and what they `told` |
| `things` | `carried`, `past` | `thing`: `held`, `appearance`, `rarity`, `rarityName` |
| `recipes` | `learned` | `recipe`: `version`, `actionPoints`, `focus`, `cooldownRounds` of the latest version |
| `quests` | the status, as in the panels | `quest`: the same form as in the panels |
| `tales` | `knows`, `believes`, `rumored`, `suspects`, `doubts`, `common` | `tale`: `acquisition` (`observed`, `told`, `read`, `inferred` or null), `informant`, `about` (`section`, `ref`, `name`) or null |
| `factions` | `hostile`, `wary`, `neutral`, `friendly`, `trusted` | `faction`: `changes` (`quest`, `effect` `better` or `worse`, `clock`) |
| `adversaries` | `fighting`, `standing`, `defeated`, `surrendered`, `escaped` | `meetings`: the newest 100 fights with place, clock, last `round`, `outcome`, `fate`, and `known` from an assessment |
| `endings` | `reached` | Nothing of its own: `text` is the epilogue, never null, and `events` holds how the ending began |
| `chronicle` | `told` | `turn`: `place`, `previous` and `next` turn, `complete`, and the `passages` published about it |

The `ref` of a person is the actor's identity, which stays the same when the name is learned. Where a person is and what has become of them
is what the character last saw or was told, never the present state. `people`, `tales`, `facts`, `told`, `stages`, `vows` and `changes` have
at most 100 rows. The name of a statement is the statement. A faction is listed once a quest the player can read has changed its view.
An ending is listed once it is reached, the newest first, and neither read says that a pack has others
([ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md)); its page adds that the playthrough is not over.

An event is `{sequence, type, stateRevision, clock, place, statement}`; `place` is where the character was. Its statement, like those of the
P10.5 journal and the player export since this task, says what places, items, quests and opponents are called where the pack has a public
name.

The playthrough view has a closed section, "Book". Opening it reads the places. A page is shown over the index, links lead to other pages, and
Back returns the same way with the focus on the entry it was opened from. New lines and events say "New"; showing a page or the chronicle
reports the reading, and "Mark all as read" does it for a section. Under each page are the bookmark button, the note and the choice to tell it
to the narrator, with a sentence that it is sent to the configured service. Words that were not saved stay while the book is open. What is open stays until the next reply is there, also when a read
fails, and is read again when the playthrough moves to a newer revision. The chronicle has a button "Only the turning points" (P22.13-A) that
says whether it is pressed; a search then looks at them alone, another section releases it, and showing them reports no reading.

### P17.1-D.4 shops

`GET /api/v1/campaigns/{campaignId}/shops?adventureId={uuid}` (`ShopPanels`) uses the admission, `no-store` policy and error codes of the
other campaign reads. It answers 200 with one repeatable-read snapshot: `scope`, the `locale` of the names and `shops`, ordered by the
merchant's identity. A merchant is listed exactly while `BUY_ITEMS` and `SELL_ITEMS` would deal with it: it is here, the player perceives
it, it is not held captive, and no fight goes on. Each shop has:

- `merchantActorId` and `name`, which is the merchant's label until the player learns the name;
- `currencyId`, `currencyName`, `purse` (the merchant's money) and `wallet` (the player's);
- `stock`, what it sells, and `purchases`, what the player holds that it would buy. A ware has `itemId`, `definitionId`, `name`, `rarity`,
  `rarityName`, `quantity` and `unitPrice` in units of the money. At most 200 stacks are listed on each side; `stockTotal` and
  `purchasesTotal` give the number, counted up to 1,000 stacks.

Worn things, the money itself and goods without a price of at least one unit are on neither side. The percentages, what the pack says
about the merchant otherwise, and what a person holds who trades nothing are never returned. Reading writes nothing.

##### On the page (P17.1-D.5)

Written on 25 December 2026; the types were analysed, nothing was built and no browser showed it. The resume card has "See who trades
here" outside a fight and unless the playthrough is paused. The page reads `/shops` only then, and again with every newer revision while
somebody trades there. `app-shop-offers` shows each merchant:

- **Money and goods.** What the player has, what the merchant can pay, and the two lists. A ware has the picture it has in the
  inventory, or the built-in icon, its rarity in words, the quantity and the price of one unit. The text-focused layout draws no image.
- **Review first.** "Buy" or "Sell" opens a review under the ware. The player chooses how many and reads the total and the money left.
  Only its confirm button sends `BUY_ITEMS` or `SELL_ITEMS`, for one stack, without a price. A number that is not possible or too little
  money has a sentence and no confirmation.
- **After sending.** A newer revision discards the review. A refusal has a sentence in this section. A lost reply is retried with the same
  request identity, so nothing is paid twice.
- **Pictures.** A ware without a picture is listed under "New artwork" with the carried items (P17.1-D.6), where the player
  can ask for one.
- **Strict reading.** `shop-protocol.ts` refuses a reply with an unknown or missing field, a price below one or the same stack twice.

### P12.1-A combat projection

`GET /api/v1/campaigns/{campaignId}/encounter?adventureId={uuid}` (`CombatPanels`) uses the admission, `no-store` policy
and error codes of the other campaign reads (400 `CAMPAIGN_READ_INPUT_INVALID`; 404 `CAMPAIGN_SCOPE_UNAVAILABLE`; 503
`CAMPAIGN_READ_STORAGE_UNAVAILABLE`, also for an unreadable stored fight or more than 1,000 assessment events; 403 from
admission). It answers 200 with one repeatable-read snapshot: `scope` (adventure, campaign and content revision IDs,
`stateRevision`), the campaign `mode` and `encounter`, null outside a fight. During one, `encounter` holds:

- the cursor: `encounterId`, `templateId`, `phase`, `round`, `roundCap`, `acting` and `actionPoints` (both null between
  activations and once the fight has a verdict), `actionPointsPerActivation` and `playerDecision`;
- `initiative` (`rank`, `participantId`, rolled `initiative`), empty before the roll;
- the space: `zones` (`id`, `cover`, `obscured`, `capacity`; never the author tags), `edges` (`from`, `to`, `difficult`,
  `blocked` as the passages stand now, `cost` of one crossing or null while blocked) and `escapeZones`;
- `participants` in roster order: `participantId`, `side`, `zone`, `status`, `effects` (`effectId`, `stacks`) and `known`:
  for another participant, the values of the newest successful public assessment in this encounter (`health`,
  `healthMax`, `guard`, `resistance`, `armor` as the sheet held them, with the `round` and `stateRevision` they were learned
  at, because Health changes afterwards), otherwise null;
- `player`: the player's own `health`, `healthMax`, `focus`, `focusMax`, sheet `guard`, `resistance` and `armor`, the
  `guarding` stance and `reactionsLeft`;
- `objectives` (`objectiveId`, `kind`, `zone`, `participantId`, `rounds`, `status` `pending`, `met` or `failed`);
- `options`, the legal candidates with costs, targets and disabled reasons passed through the receipt allowlist, so they are
  member for member those of a tactical receipt at the same state (empty without a player decision), and `outcome`, the
  verdict in the receipt's form at `OUTCOME_PENDING`, otherwise null.

Another participant's current Health, Focus, defenses, stance, reactions, policies, attacks, abilities and role values,
any effect clock, absorption or source, a check's difficulty or margin, a counteroffer not yet made and anything from an
`INTERNAL` event or another encounter's event are never returned (QA-16, `CombatPanelTest`). Reading the projection writes
nothing and submits nothing. The playthrough page reads it since P12.1-B
([combat panel](#p121-b-combat-panel)). Since P13.2-B the body also has `offers`, the encounters the player may start, always
empty during a fight ([offered fights](#p132-b-starting-an-offered-fight)).

Since P12.4-C.2 the body also has `replies`, the generated replies of the active fight, empty outside one. Each has `sequence` (the
last event of the step it answers), `participantId`, `name`, `state`, `locale`, `speech` and `narration` (plain text, at least one of
the two). A reply with the state `shown` has its lines. One with the state `pending` is still being made for the present revision, and its
`locale`, `speech` and `narration` are null. At most the newest 40 are returned, oldest first. Why nobody answered and which runtime
wrote a line are never returned. The projection only reads them; [combat section
7.1](11-combat-system.md#71-dialogue-and-scene-changing-intent-during-combat) tells when one is made.

### P12.1-B combat panel

`CombatPanel` (`frontend/src/app/campaign/combat-panel.ts`) renders the projection above; `parseCombatView` validates it
(unknown phase, side, standing, cover, objective kind or status, reaction mode or outcome, a non-integer or negative number,
an oversized list or a foreign scope reject the whole body) and `combat-messages.ts` words it. The page reads
`GET …/encounter` only when the resume card reports a fight (`inFight`, the card's `encounter` member being non-null), after
the panels and in the same re-read, so a playthrough outside a fight issues no extra request; a read refused by the server or
failing validation shows the usual localized error and no panel. The component is loaded lazily when the first projection with a
fight arrives. Outside a fight the page reads the projection only when the player asks for the fights offered there (P13.2-B).

It shows, in order: the phase sentence, the round of the cap and the acting participant with the points left; the verdict at
`OUTCOME_PENDING`; the initiative order (the acting participant carries `aria-current`); zones and passages with the crossing
price (a blocked passage has none) and the escape zones; each participant's side, standing, zone and effects, and for another
participant its known defenses with the round and revision they were learned at, or "not assessed yet"; the player's own values;
the objectives; and, only while `playerDecision` is true, the candidates grouped as movement, attacks, abilities, social and scene
actions, other actions (guard, item, ready, assess, withdraw, speech, end turn) and reactions, each with its price, targets and
the wording of its disabled reason. The reasons are a closed table (`NO_AMMUNITION`, `NO_TARGET_IN_REACH`, `ACTION_POINTS`,
`PREVENTED`, `FOCUS`, `LIMIT`, `COOLDOWN`); an unknown reason shows a generic sentence, never its code. Participants, zones,
attacks, abilities, effects and terms are shown by their pack identifier because frozen fights carry no display names. The panel
never computes a cost or a legality. Since P12.2-A it also lists the named actions to send ([below](#p122-a-tactical-actions)).

Keyboard and narrow screens: each section is a native `details` element (open by default; Tab reaches each summary, Space or
Enter toggles it), the zone map sits in a labelled, focusable scroll region, long identifiers wrap, and the layout holds at 320 px.
Strings are `combat.*` messages with reviewed Italian targets and the usual ID and placeholder parity check.

### P12.2-A tactical actions

The "Send an action" section of the panel (`combat-actions.ts`) turns the projection's legal candidates into named buttons, one per
action and target: move to a zone, attack with a named attack on a target, use an ability (one listed target, or none), a
declared social or scene action, take a guarded stance, and end the turn. They exist only while `playerDecision` is true. A
disabled candidate stays listed with its stable reason and cannot be chosen. Not offered yet: items, readying, assessing,
withdrawing, reactions, the settlement of a verdict, abilities with several targets and creative drafts (the backend's
`COMBAT_USE_DRAFT` since P15.4-B, which no page sends). A learned recipe (`#recipe:<id>`) is a frozen ability, so the backend
lists it in `combat.options.abilities`; no browser run has shown how the panel presents one, and no page sends the
exploration command `LEARN_DRAFT` that saves one. Speech, free text and the answer to an
offer are sent from the [combat chat](#p122-b-combat-chat) (the two answers are also listed here when an offer stands).

Choosing an action sends nothing. It opens a review that states, from the projection and without computing any rule, the
action's name and target, the action points it spends and how many remain, the Focus it spends and how many remain, a declared
check and terms, that ending the turn forfeits the unused points and hands control to the others, and that the game decides the
result and a sent action cannot be undone. Only the review's "Confirm and send" button hands the action to the page, which
validates it again against its newest projection (`resolveChoice`): out of turn, not listed, disabled, or costing more points or
Focus than remain is refused with a sentence and no request. Otherwise the page makes one
`POST /api/v1/campaigns/{id}/commands?adventureId=…` with the session cookie and the CSRF proof of `GET /api/v1/session`, and the
closed envelope of [section 3](#3-command-envelope): `requestId` (a fresh UUID), `expectedRevision` (the revision of the shown
projection), `commandType` and `payload`:

| Action | `commandType` | `payload` |
| --- | --- | --- |
| Move | `MOVE_ZONE` | `zoneId` |
| Attack | `STRIKE` | `attackId`, `targetId` |
| Ability | `COMBAT_USE_ABILITY` | `abilityId`, `targetIds` |
| Social or scene action | `INTERACT` | `actionId` and, for a social action, `targetId` |
| Guarded stance | `GUARD` | none |
| End the turn | `END_ACTIVATION` | none |

A review is dropped as soon as the projection moves to another revision or no longer allows the action, and the buttons are
disabled while a send is in flight, so a second confirmation cannot be made. A refused command (HTTP 4xx with a stable `code`)
changed nothing: the page words it as a sentence ending "Nothing changed" and shows no code, and a stale revision also re-reads the
state. A reply that never arrives keeps the request identity, so confirming the same action at the same revision again returns the
stored operation instead of playing it twice. After an answer the page tracks the operation like any other (the "Actions" list and
the stream) and re-reads the projection. The server still decides legality and every effect; the page's check only avoids
sending what the projection already shows to be illegal.

**Notices of combat assistance (P12.3-B.3).** While the end of the turn or the initiative roll is being sent, the review also says
that the other participants act next and that this can take up to a minute. The page says so for every such send, because it does
not know whether a runtime chooses for them ([combat section 12](11-combat-system.md#12-legal-actions-and-ai-tactics)). When a
choice could not be used, the receipt's `combat.tactics.notice` becomes one line of the operation: the standard tactic was played.
The parser keeps only the three known codes, so another code shows nothing and is not an error.

### P12.2-B combat chat

Below the combat panel, a "Conversation" section (`combat-chat.ts`, [combat chat](#71-combat-chat)) keeps the fight's talk beside
the tactical controls. It sits outside the fight's own section, so an unsent draft survives a re-read of the projection, and it
is tied to its encounter: another fight starts with an empty draft.

- **Attributed transcript.** The public lines of the newest fight in the journal's first page (`COMBAT_SPEECH`,
  `INTERACTION_ATTEMPTED`, `NEGOTIATION_RESPONDED`, `OFFER_ANSWERED`, `SOCIAL_CHECK_RESOLVED`, `OFFER_LAPSED`,
  `PARTICIPANT_SURRENDERED`), oldest first, at most 40. Each line is the server's own sentence, which names who spoke or answered,
  preceded by a text label (Said, Attempt, Reply, Decision, Result), so roles do not depend on color. The log is a focusable,
  labelled, polite live region in the journal's language. A "Reply" is the rule-driven response of a recipient to a social action, and
  nothing is invented by the page.
- **Generated replies (P12.4-C.2; types analysed, not built, not run).** With the owner's setting on
  (`ENGINE_COMBAT_AI_REPLIES_ENABLED` in `.env`), the line of an addressed
  participant stands right after the step it answers, with the label "Reacts" and the name the server gives. A note below the log says
  that such lines are written by AI, agree to nothing and change nothing. While a reply is being made the log says who is answering, and
  the page re-reads the fight every two seconds, at most 30 times. If the player acts first or no reply comes, that line goes away.
  The draft and an open review stay through every re-read.
- **Recipient.** A selector of the known participants other than the player that are active or have surrendered, shown with their
  side. Nobody is chosen by default and a recipient is never inferred from the words. Speech is accepted only for the projection's
  speech recipients, otherwise the draft is refused with a reason.
- **Composer and send.** A text area (500 characters, with a count) and a separate "Review and send" control. Speech is speech-only:
  `COMBAT_SPEAK` `{recipientId, text}` with the exact words as typed, at no action points and within the speech left this turn. The
  review states the words, the recipient, that no action points are spent and the speech left afterwards; only "Confirm and send"
  sends, through the same host `send` as the named actions (fresh `requestId` per distinct words and revision, reused after a lost
  reply). Outside the player's decision, after the allowance is spent, without a recipient, or for blank, too long or unstorable
  text the review is disabled with the reason; the draft stays editable and is never queued.
- **Quick replies.** At most three suggestions for the chosen recipient's side (a hostile: "Why are you attacking us?", "Let's
  negotiate.", "Is there another way to settle this?"; an ally: "Stay close to me.", "Cover me.", "Hold your position."). Choosing
  one only fills the draft; a draft the player wrote is replaced only after an explicit "Replace my words" ("Keep my words"
  declines). They are static localized sentences, not generated from the situation, and name no object or place.
- **Talk, negotiation and scene intents.** The projection's declared social actions are listed for the chosen recipient only,
  scene actions always, as named buttons that open the same cost review as P12.2-A (points before and after, declared check and
  terms) and send `INTERACT`. The offer on the table shows "Accept the terms" and "Decline the terms" (`ANSWER_OFFER`
  `{offerId, decision}`, the offer identity taken from the projection): accepting is refused when the projection says it cannot be
  accepted or costs more points than remain, its review says that it binds the player and cannot be taken back, and declining is
  free. Words never accept anything; only this answer does. The two answers also appear in "Send an action".
- **Failure.** A refusal by the server or the page keeps the draft and shows a sentence ending "Nothing changed". The draft is
  cleared only once a newer revision arrives with no refusal and nothing in flight, or by the player's own "Clear words".

Not implemented: speech input, a separate mobile dialogue/tactics switch (the section is a collapsible `details`), paging older
conversation, and narrator and per-command receipt lines as separate entries. Draft persistence and the settlement of a verdict exist since P12.5-B, below.

### P12.5-B settlement and the kept combat draft

- **Settlement.** When the projection shows the fight at `OUTCOME_PENDING` with a verdict, "Send an action" lists exactly one
  choice, "Settle the fight" (`combat-actions.ts`, key `settle`), and no tactical choice or speech is valid then. It goes through
  the same review as every named action: the review says that settling confirms the verdict, ends the fight and returns the player
  to the story, and cannot be taken back. Only "Confirm and send" sends `SETTLE_ENCOUNTER` `{encounterId}`, the identity taken from
  the projection. The page never sends it by itself, on a newer projection, on a reconnect or from the chat. A lost reply keeps the
  request identity (same choice at the same revision), so pressing confirm again replays the stored operation instead of settling
  twice; a refusal by the server is final for that identity.
- **Kept draft.** The chat's recipient and words are stored on the device with every edit (`combat-draft.ts`, key
  `engine.combat-draft.v1:["<adventureId>","<campaignId>"]`, the same storage port as the narrative draft), one record per
  playthrough tagged with the encounter it was written in. After a reload or a reconnect the same fight shows them again; another
  fight never does, and a malformed or foreign record is ignored. The copy is emptied only when a newer revision arrives with no
  refusal after the player confirmed those exact words, or by the player's own "Clear words"; a refusal or a lost reply keeps it.
  Since P12.5-A the host also empties the device copy itself before re-reading the playthrough. It does this only when the server
  answered the speech with a committed operation (new or replayed) and the stored words are still exactly the words sent. The
  re-read can rebuild the chat before the chat sees the commit, and the rebuilt chat would otherwise bring back words already said
  (seen in a real browser). The recipient is kept. If the page is reloaded while the words are being sent, they return as a draft and are not sent again. Refused storage keeps
  the draft in the page only.
- **Starting a fight (`ENGAGE`)** was not connected by P12.5-B: no projection named an encounter the player may start. Since
  P13.2-B the projection's `offers` does, below.

### P13.2-B starting an offered fight

- **Read model** ([ADR 0042](adr/0042-offered-encounters-reveal-only-what-entry-reveals.md)). Outside a fight,
  `GET …/encounter` returns `offers`: every pinned template at the player's current location that a plain `ENGAGE` would admit on
  the same snapshot, in template ID order (`EncounterOffers`, which calls the `ENGAGE` rule gate itself). A template elsewhere,
  of another vocabulary, for a defeated player, under a paused campaign or an unsupported starting decision, or during a fight is
  never named, so the list confirms nothing a refused `ENGAGE` would not. Each offer holds `templateId`, `playerZone`,
  `participants` (`participantId`, `side` `ally` or `hostile`, `zone`), `escapeZones`, `objectives` (`objectiveId`, `kind`,
  `zone`, `participantId`, `rounds`) and `openingPolicy` with `openingTargets` (the hostile participants; none under
  `forbidden`). It never holds statistics, threat tiers, attacks, reactions, conditions, the portrayed NPC, the zone graph, cover,
  capacity, tags, declared actions or display text (`CombatPanelTest`).
- **What a defeat brings (P22.12-D1; written, not built, not run).** Each offer also has `defeat`, null when the pack says nothing
  ([ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)): `text`, nullable `place`, `seconds` and `risks` (`name`, `quantity`: what could
  be taken of what the character holds now). `text`, `place` and `name` are `{text, locale}`; with the `person` of a debt they are the only display text of an offer. The page shows them
  under "If you lose or surrender" and says without them that the player stays and loses nothing. A prepared fight has `defeat` null; the page
  shows that of the listed fight with the same `templateId`. Since P22.12-D2 ([ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)) `defeat` has a nullable
  `debt`: `person`, a plain string with what the player calls whoever would be owed, `name` of the item (`{text, locale}`), `quantity` and
  `seconds`, the time there would be to pay.
- **Page.** Outside a fight and unless the playthrough is paused, the resume card has "Look for fights you can start here", which
  reads the projection once (`CampaignPlaythrough.lookForFights`); the page never reads it by itself outside a fight. A projection
  showing a fight or another revision than the card's re-reads the whole view instead. `parseCombatView` refuses an offer during a
  fight, a repeated template, an unknown policy or side, and an opening target that is not one of the offer's hostile
  participants or is named under `forbidden`. `app-encounter-offers` lists each offer by its identifier with "You start in …",
  the participants with their side and zone, the escape zones, the stakes (objective sentences) and the opening policy, or says
  "No fight can be started here right now." Any newer revision clears the list.
- **Send.** Each offer has "Start the fight …" and, per opening target, "Start the fight … by attacking …" (`combat-entry.ts`).
  Choosing one opens a review that says starting cannot be taken back; only its "Confirm and send" sends. The page validates the
  entry again (`resolveEntry`: during a fight, an unoffered template or an unlisted target sends nothing) and posts `ENGAGE`
  `{encounterId}` or `{encounterId, openingStrike}` through the same host path and identity rule as the named actions: a lost
  reply keeps the `requestId` for the same entry at the same revision. A refusal is worded ("That fight cannot be started now.
  Nothing changed." for `COMMAND_ENCOUNTER_UNAVAILABLE`).
- **Initiative (P14.1-A.2).** After entry the fight waits at phase `ENTERING`, round 0, for `ROLL_INITIATIVE`; the engine never
  rolls it by itself. The send list of the combat panel then holds exactly one choice, "Roll initiative" (`kind: 'roll'`,
  `awaitsInitiative` in `combat-actions.ts`), built only while the projection reads `ENTERING`, round 0 and no outcome. Its review
  says the roll opens the first round and cannot be taken back. Only "Confirm and send" posts `ROLL_INITIATIVE` with the empty
  payload through the same host path and identity rule as the other actions; every other choice, and the roll at any other phase,
  is refused locally with nothing sent. Two messages carry Italian targets (`combat.rollOption`, `combat.rollBinds`).
- **Not done.** Offers are authored templates only, not budget-checked and not composed by the encounter contract of P13.2-A.

### P13.2-C.6 preparing a fight

Written on 25 December 2026, analysed by a compiler front end, not built, not run. Both routes take `?adventureId={uuid}` and use the
admission and `no-store` policy of the other campaign routes ([ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)).
What a preparation does is in [docs/12 section 3](12-encounters-and-progression.md#3-planning-pipeline).

`GET /api/v1/campaigns/{campaignId}/encounter/plan` reads where the preparation of the present revision stands.
`POST` on the same path asks for one; its body is empty or exactly `{}`, at most 1,024 bytes. An ask never waits for the work.
It answers 202 while the preparation is queued or runs and 200 with any other state; a read always answers 200. Both return:

- `scope` (`adventureId`, `campaignId`, `stateRevision`);
- `capability`: `enabled`, or `disabled` by the owner's setting `engine.encounters.enabled` (`ENGINE_ENCOUNTERS_ENABLED` in `.env`). An ask then only reads;
- `state`: `none` (nobody asked at this revision), `preparing`, `ready`, `no-encounter` (no fight suits the player now) or `failed`;
- `planId` and `offer`, both null unless the state is `ready`. `offer` has the members of an authored offer
  ([above](#p132-b-starting-an-offered-fight)). Its `openingTargets` is always empty, because `ENGAGE` takes a plan or an
  opening strike and not both.

The player enters a ready fight with `ENGAGE` `{"encounterId": offer.templateId, "planId": planId}`
([docs/07](07-turn-protocol.md#p111-encounter-entry)). Any commit, a wait included, ends the use of a preparation, and the state is
`none` again. Asking again is safe: it finds the same preparation while one runs or has an answer. After a failure it makes a new
one, at most three per revision; then the state stays `failed`.

The reply never says why a preparation ended as it did, what the opponents cost, which difficulty applies or whether a runtime
took part (ADR 0042). Errors use existing codes: 400 `CAMPAIGN_READ_INPUT_INVALID` for a malformed identity or body; 404
`CAMPAIGN_SCOPE_UNAVAILABLE`; 413 `COMMAND_BODY_TOO_LARGE`; 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`; 403 from admission.

**On the page (P13.2-C.7; types analysed, not built, not run).** Below the list of fights the player may start, a section "A fight
prepared for you" has one button, "Prepare a suited fight":

- The section is shown only when at least one fight is offered and the capability is `enabled`. If the route is missing or its reply
  cannot be read, the list of fights is shown alone.
- Only the button asks. The page then re-reads the state every two seconds, at most 60 times, and stops when the revision changes, a
  fight starts or the page closes. Meanwhile the listed fights can still be started.
- A ready fight is shown like an offered one, without an opening attack, and starts through the same review and one `ENGAGE`.
- One sentence tells where the preparation stands. After a failure or a lost reply the player can ask again.

### P08.8 exploration actions

`GET /api/v1/campaigns/{campaignId}/actions?adventureId={uuid}` (P08.8-B, `ActionLists`) lists what the player can do now with
the exploration commands `MOVE`, `SPEAK`, `USE_ABILITY` and `WAIT` and, since P08.8-C, `USE_ITEM`, `EQUIP_ITEM`,
`UNEQUIP_ITEM`, `TRANSFER_ITEM`, `ACCEPT_QUEST`, `SUSPEND_QUEST`, `RESUME_QUEST` and `REST`, and since P22.5-C a promise in
`SPEAK`, `KEEP_PROMISE` and `RELEASE_PROMISE`, since P22.7-D `ASK_ROMANCE` and `END_ROMANCE`, since P22.10-C `DO_ACTIVITY`, since P22.10-D `ARRANGE_MEETING`, since
P22.11-B `CHOOSE_MOMENT`, and since P22.12-B `CONTEST_STEP`. Trades, drafts and entering a fight are not listed. It uses the admission, `no-store`
policy and error codes of the other campaign reads (400 `CAMPAIGN_READ_INPUT_INVALID`; 404 `CAMPAIGN_SCOPE_UNAVAILABLE`; 503
`CAMPAIGN_READ_STORAGE_UNAVAILABLE`; 403 from admission). It answers 200 from one repeatable-read snapshot, with these members in
this order:

- `scope` (adventure, campaign and content revision IDs, `stateRevision`) and `locale`, the campaign's language;
- `available`, and `reason` when it is false: the `COMMAND_*` code an exploration command would be refused with now
  (`COMMAND_MODE_ILLEGAL`, `COMMAND_DECISION_UNAVAILABLE`, `COMMAND_ACTOR_UNAVAILABLE`, `COMMAND_DEPENDENCIES_MISSING` or
  `COMMAND_CONTENT_UNAVAILABLE`). Then `self` and `wait` are null and the lists are empty;
- `interpretation`: whether typed words can be turned into an action ([below](#p088-interpretation-of-typed-words)): `enabled`,
  `disabled` by the owner (`ENGINE_INTENT_ENABLED` in `.env`), or `unavailable` because no runtime takes work;
- `self` and `people` (`actorId`, `name`): the player, and the actors at the same place that the player perceives. Here and in every
  other answer for the player, `name` is what the player's character calls the person: a public label until the name is learned
  (P22.4-B, [ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md));
- `topics` (`actorId`, `topicId`, `ask`, and since P22.7-C `deepens`, true for a scene that begins a stage of the bond and can be played once; P22.5-A, [ADR 0077](adr/0077-a-question-teaches-facts-the-author-wrote.md)): what a listed person can
  be asked about now and still has something new to say about, at most 64, by person and then in the author's order. `ask` is the
  question, in the form of a name below. Sending it as `SPEAK` with its `topicId` teaches the answer. Since P22.5-B a topic may ask for
  rumors ([ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md)); it is listed while that person has heard one the player has not,
  and the answer has no mark for it;
- `pledges` (`actorId`, `comingBack`, `quests`, `maxSeconds`; P22.5-C, [ADR 0079](adr/0079-a-promise-ends-by-what-the-engine-sees.md)):
  the listed people who can be promised something now. The player's word is always enough; `comingBack` says whether a return can be
  promised, `quests` names the listed quests whose completion can be, and `maxSeconds` is the longest time, 0 when it can have none;
- `promises` (`commitmentId`, `actorId`, `owed`, `words`, `locale`, `keepable`, since P22.12-D2 `debt`): the open promises between the player and a listed
  person, at most 64, in the order they were made. Each but a debt can end by agreement now (`RELEASE_PROMISE`). `owed` is false for one the
  person owes, and `keepable` says whether the player can say that it is kept (`KEEP_PROMISE`).
  A row with `debt` is owed and keepable, is listed only while the player holds what it asks for, and cannot be released; the page offers to pay it;
- `meetings` (`actorId`, `locationId`, `place`, `slots`; P22.10-D, [ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md);
  written, not built, not run): where a listed person can be asked to meet the player, at most 64, by person and then in the author's order.
  `slots` has 1..28 times, the next one first: `day`, `partOfDay` and its `name`, nullable `weekday`, `startSeconds`, `endSeconds`. The person
  and place of a row with the `day` and `partOfDay` of one of its times are the payload of `ARRANGE_MEETING`. Whether the person would agree is
  not said. Somebody the player has a meeting with already is absent;
- `contests` (`actorId`, `contestId`, `name`, `opening`, `goal`, `goalMax`, `pressure`, `pressureMax`, `percent`, `steps`; P22.12-B,
  [ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md); written, not built, not run): what a listed person can be won over for now, at most
  32, by person and then in the author's order. `percent` is the chance to win from here with the best step every time, counting only what is
  offered now. `steps` has 1..9 rows, first what is rolled and then what the person wants: `stepId`, `text`, `attempt` as for an activity below, or
  null for a want, `offends` (why it strains the person) or null, and `blocked`: null or `COMMAND_PREREQUISITE_UNMET` when no dice could bring it
  off. `actorId`, `contestId` and `stepId` are the payload of `CONTEST_STEP`. The page shows each contest as a group of its own, with how it stands
  and what a step can do before the player confirms. What the person wants is not mentioned until the player knows it;
- `destinations` (`destinationId`, `name`, `travelSeconds`): the places one move reaches;
- `abilities` (`abilityId`, `name`, `targetPolicy`, `maxTargets`, `costs` of `resourceKey` and `amount`, `blocked`): the learned
  abilities, at most 64. `maxTargets` is the most targets one use is admitted with: the authored limit, or fewer when the units
  created for each target would exceed the 64 one action can create. `blocked` is the code a use would be refused with whoever is
  present, or null;
- `items` (`itemId`, `definitionId`, `name`, `quantity`, `worn`, `use`, `wear`, `giveable`): the held stacks, at most 256. `use`
  is null for an item without one, else `targetPolicy`, `maxTargets`, `consumes` and `blocked`. `wear` is null when no slot takes
  the item, else its `blocked` is the code that taking it off (when worn) or putting it on would be refused with, or null.
  `giveable` says whether the whole stack can be given to a listed person;
- `quests` (`questId`, `name`, `step`): the known quests the player can `accept`, `suspend` or `resume`, at most 64;
- `rests` (`restId`, `name`, `seconds`, `interruptionPercent`, `restores` of `resourceKey` and `amount`): the rests that can be
  taken here now, at most 64. An interruption halves the length and the amounts;
- `activities` (P22.10-C, [ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md); written, not built, not run): what the player can
  spend time on at this place, at most 64, by ID: `activityId`, `name`, nullable `description`, `seconds`, `costs` as above, `items` used up
  (`definitionId`, `name`, `quantity`), `partsOfDay` and `weekdays` in which it can begin (names, empty when they do not matter), `limit`
  (`times`, `every` `day` or `campaign`, `left`) or null, `attempt` or null, `finds` or null, and `blocked`: null, `COMMAND_ACTIVITY_CLOSED`,
  `COMMAND_PREREQUISITE_UNMET` (an attempt no dice could bring off) or `COMMAND_RESOURCE_INSUFFICIENT`. Its texts are the author's and never
  null. An activity whose condition does not hold is absent. `attempt` (P22.12-A,
  [ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md)) says what it would be rolled with now: `attributeKey`, `attribute`,
  `skillId`, `skill` (its name), `rank`, `circumstances` (`why`, `amount`), `difficulty`, `score`, `bonus` and `percent`. The page shows all of it
  on the card before the player confirms. `finds` (P22.12-C, [ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)) says
  whether there is something new to find out by it, and is null for an activity that never finds anything out. What it is is not said;
- `wait` (`maxSeconds`), or null when no more time can pass;
- `romance` (P22.7-D), or null when nobody in the adventure can be interested or nothing is available ([below](#p227-d-romance));
- `moment` (P22.11-B, [ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md); written, not built, not run), or null when no decision
  waits: `momentId`, `name`, `opening`, `left` (1..12, how many commands the player has for it, the decision included) and `choices` (1..4, in the
  author's order): `choiceId`, `text`, `costs` and `items` as for an activity, and `blocked`, null or `COMMAND_RESOURCE_INSUFFICIENT`. The
  `momentId` with a `choiceId` is the payload of `CHOOSE_MOMENT`. Its texts are never null. A choice whose condition does not hold is absent, and
  what follows from a choice is not said.

The name of a place, ability, item, quest or rest is `{text, locale, fallback}`, or null for a definition without a public name
and for every definition of a dependency pack. The options come from the admission rules themselves
(`commands.ExplorationOptions`), so a blocked link, a secret place, a concealed person, an undiscovered quest or a rest that needs
another place is absent rather than listed as refused. An option is still an offer and not a permission: the command route checks
everything again.

**On the playthrough page (P08.8-C).** The section "What you can do here" (`campaign-actions.ts`), below the composer, reads this
route once after each read of the playthrough, so also when "Check for updates" finds the same revision. It is not read or shown
during a fight or while the playthrough is paused, and during a re-read it can be neither read nor used.

- A moment that waits for a decision comes first, under its name, with what happened and how many actions the player has left for it
  (P22.11-B). Everything else on the page stays usable. Every other action counts as one of those, except spending a point of growth; leaving
  the place, beginning a fight, or letting its hours or its people go ends the moment at once ([rules](07-turn-protocol.md#p2211-a-moments)).
- The other rows are grouped as scenes that deepen a bond, romance, asking, winning somebody over (one group for each contest, P22.12-B),
  talking, promising, meetings, open promises, places, quests, abilities, items, activities and time. Something the player
  has but cannot use now is named with the reason and has no button. Waits of 10 and 30 minutes and of 1, 4 and 8 hours are offered
  up to `maxSeconds`.
- A row only opens a review card. The card states the action, its cost or time as listed, and for speech the exact words. It asks
  whom a use or a gift is for, and how many units a gift moves. Only its confirm button sends the command, through the usual
  command route.
- Asking (P22.5-A) sends the question the author wrote, which the review card shows in the language it is written in. The words in the
  composer stay. The answer appears in "What you know" with who told it and when, a rumor as not verified, and the question leaves the list once that
  person has nothing new.
- Promising (P22.5-C) takes the words of the composer too, at most 500 characters. The review card asks what keeps the promise (only the
  player's word, coming back, or one of the listed quests) and by when (no limit, or 1 or 4 hours, 1, 3, 7 or 30 days up to
  `maxSeconds`), and says what follows. Words that are only said never promise anything. A lost reply is repeated like that of spoken
  words, under the same conditions; other conditions make another promise.
- An open promise with somebody here can be ended: the player says that it is kept, where only the player can know, asks to be let off,
  or lets the person off. A debt (P22.12-D2) can only be paid: while the player holds everything it asks for, the page offers to give it, and
  it offers no release. The card repeats the exact words. "Promises and agreements" lists every open one, also of people elsewhere,
  with what keeps it.
- Talking takes the words of the composer. This is how the player speaks first to somebody: Send only answers the person who spoke
  last. The draft is emptied once the words are committed, unless it was changed meanwhile; the same holds for Send.
- The card is discarded when the playthrough reaches another revision, and a status line says so. A re-read that finds the same
  revision keeps it.
- A lost reply keeps the request identity, so confirming the same card again cannot act twice. Any other action chosen at a later
  revision is a new request.
- Words keep that identity also at a later revision and after other actions, whether Send or a card repeats them. The page stores
  it beside the draft (`engine.unanswered-words.v1:["<adventureId>","<campaignId>"]`, `unanswered-words.ts`, the last eight), so a
  reload or a visit to another playthrough does not lose it. When the device refuses to store it, it lasts as long as the page,
  and the interface language cannot be changed until it is stored.
- Tabs share that record. What another tab does never takes back a repeat that this page has promised. When the other tab had to
  say the same words under a new identity, this page repeats that one, so the server answers with what was said and nothing is said
  again. For this the record keeps answered lines, with a mark, until newer lines need their place: up to eight texts of the player
  therefore stay on the device after they were said, as they do in the journal. Marked lines are given up first, then those sent
  longest ago.
- That identity ends only when the operation of the words is over, or when a refusal proves that they were never stored. At a
  repeat only the command route proves it, after it has looked the identity up: a 409, 422 or 429 with a `COMMAND_*` code.
  `COMMAND_CAMPAIGN_BUSY` and every 5xx prove nothing even at a first try, because the outcome of a commit can be read too late.
  When the refusal is `COMMAND_STALE_REVISION`, the words were never stored, so the same press sends them once more at the
  revision the player chose them at.
- When a repeat finds an operation that is not over, the draft, the card and the identity stay, and the page asks the player to try
  again in a moment: such an operation can still end without saying the words.
- When the operation ended without saying the words (rejected, failed or cancelled), the draft and the card stay and the page says
  so once, beside Send or in the card. The next press is a new request.
- The note below the composer promises a repeat only while Send would repeat the lost words to the same person, also while another
  action is on its way. When a repeated request turns out to have been committed before the press, the note says that the words
  were not said again.
- The confirm button is never natively disabled: while it cannot be used it carries `aria-disabled` and its reason stands in a live
  region, also while the page re-reads or another command is on its way. Focus therefore stays on it after a refusal or a lost reply.
  When a card disappears, a focus inside it moves to the row it came from after "Do not send", if that row is still usable, and
  otherwise to the title of the section. A fight or a pause removes the whole section: a focus inside it moves to the composer, and
  the note there explains a review that was open.
- A name from the pack carries its own language (`lang`) inside each sentence.
- A failed read offers nothing and leaves the rest of the page usable. "Check for updates" reads the list again.

### P22.7-D romance

*Written, not built and not run* ([ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)).

`romance` in the list of actions has `on`, `farthest` (`interested`, `courting`, `together` or `committed`: the last step the player wants to be
offered), `reserved` and `people`, which is empty while it is off. Before the player decides, it is off, `committed` and not reserved. A
person is listed while something can be asked or ended with them now:

- `actorId` and `name`, as everywhere;
- `standing`: `interested`, `courting`, `together` or `committed`; `ended` when the player stepped back or `left` when the person did; null before
  anything happened. For somebody elsewhere it is as of the last meeting;
- `ask`: the next step, when it can be asked for now, else null. It is offered also to somebody who will say no;
- `endable`: whether the player can end it. Only that is possible with somebody elsewhere, who is then not in the list `people` of the reply.

`bonds` of the panels and `bond` on the page of a person in the book have `romance` with the same words as `standing`, or null, also while it is off.

`POST /api/v1/campaigns/{campaignId}/romance?adventureId={uuid}` stores what the player allows. It needs local admission and the CSRF token. The
body has exactly `on`, `adult`, `farthest` and `reserved`. `adult` is the player's word that the protagonist is an adult. It answers 204, also
when nothing changed; 400 `CAMPAIGN_READ_INPUT_INVALID` for a malformed body or `on` without `adult`; 403 `LOCAL_ADMISSION_DENIED`; 404
`CAMPAIGN_SCOPE_UNAVAILABLE`; 409 `ROMANCE_NOT_OFFERED` when it is turned on where nobody can be interested; 413 `COMMAND_BODY_TOO_LARGE`; 503
`CAMPAIGN_READ_STORAGE_UNAVAILABLE`.

While it is off, the journal and the book do not list its events, and a person's page is not marked as new for them
([ADR 0108](adr/0108-a-romance-that-is-turned-off-is-left-out-wherever-the-past-is-told.md); written, not built and not run). The story keeps the passages the player has read, also
on the page of that turn. The next task of a model begins a new conversation
([docs/08](08-memory-and-continuity.md#what-is-left-out-while-romance-is-off)).

**On the page.** Where the adventure has somebody who can be interested, "What you can do here" ends with a closed form
(`romance-settings.ts`) that says whether romance is on. It cannot be turned on before "My character is an adult" is ticked, and nothing is
stored before "Save these choices". Then the page reads everything again. A question and an ending are rows like every other action and are
reviewed first. The card says that asking costs nothing, when one can ask again and that a no is final. The Bonds panel and the book tell where a
romance stands in one sentence.

### P22.13-D story memory

*Written, not built and not run* ([ADR 0107](adr/0107-the-player-turns-the-story-memory-on.md)).

`GET /api/v1/campaigns/{campaignId}/story-memory?adventureId={uuid}` answers 200 with exactly:

- `scope`: `adventureId` and `campaignId`;
- `offered`: whether this installation lets a playthrough have a story memory (`engine.memory.summaries.enabled`);
- `on`: what the player decided. Without `offered` it has no effect;
- `attempts`: `used`, those of the last 24 hours, and `limit`, the most there can be. An attempt is one request to a model, or two when the first
  answer cannot be used. One that nothing answered is not counted. A restored copy counts those its source made.

Reading starts nothing. `POST` on the same address, with the CSRF token and a body of exactly `{"on": true}` or `{"on": false}`, stores the
decision and answers like the `GET`, with what is in force now, also when nothing changed. Refusals: 400 `CAMPAIGN_READ_INPUT_INVALID`; 403
`LOCAL_ADMISSION_DENIED`; 404 `CAMPAIGN_SCOPE_UNAVAILABLE`; 409 `STORY_MEMORY_NOT_OFFERED` when it is turned on where it is not offered (it can always be
turned off); 413 `COMMAND_BODY_TOO_LARGE`; 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`.

**On the page.** The section "Story memory" (`story-memory.ts`) follows the help. It says what the summaries are for, that they are extra requests to
the configured AI service and how many attempts there can be, and has one button that turns them on or off. The number of attempts used is read
again after each committed change. When the reply to the button is lost, the page reads what is in force instead of guessing. Where it is not offered,
or when it cannot be read, there is no section.

### P08.8 interpretation of typed words

Written on 25 December 2026 (P08.8-E), not built and not run. `InterpretationsController` serves `FreeTextActions`; what an
interpretation is, and what it never does, is in [docs/07](07-turn-protocol.md#p088-e-interpretation-of-typed-words). The playthrough
page asks for one since P08.8-F ([below](#p088-f-interpretation-on-the-playthrough-page)).

- `POST /api/v1/campaigns/{campaignId}/interpretations?adventureId={uuid}` starts one. The body, at most 16,384 bytes, has exactly
  `requestId` (a UUID chosen by the page), `expectedRevision`, `text` (1 to 4,000 characters, as for speech) and `reading`: null, or
  `{"interpretationId", "readingId"}` to answer the question of an earlier interpretation of the same words. An equal body replays;
  another one under the same `requestId` is a conflict. A new request stops an unfinished one of the campaign.
- `GET /api/v1/campaigns/{campaignId}/interpretations/{requestId}?adventureId={uuid}` reads it, judged on the campaign as it is now.
- `POST …/interpretations/{requestId}/cancel?adventureId={uuid}` with the body `{}` stops it. One that has ended stays as it is.

Each answers 200, and a request the runtime has not answered yet gets 202, with these members:

- `requestId`, `campaignId`, `baseRevision` and `locale`, the language of a question;
- `status`, and `reason` where the table names one;
- `command` (`commandType`, `payload`), only when `proposed`. Its confirmation is an ordinary `POST …/commands` with an
  `expectedRevision` equal to `baseRevision`;
- `clarification` (`question`, `readings` of `readingId` and `label`), only for `clarification`.

| `status` | Meaning | `reason` |
| --- | --- | --- |
| `pending` | The runtime has not answered yet | null |
| `proposed` | One command can be confirmed | null |
| `clarification` | The player is asked which reading is meant | null |
| `declined` | The words are no action that is possible here | `unsupported-intention`, `missing-information` or `not-permitted` |
| `refused` | The rules refuse the proposed command now | the `COMMAND_*` code a submission would get |
| `failed` | No usable answer came | `invalid-output`, `timed-out`, `no-model`, `limit`, `disabled`, `unavailable` or `error` |
| `cancelled` | The player or a newer request stopped it | null |
| `stale` | The campaign, its language or its terminology changed | null |

`disabled` and `unavailable` are not kept, so the same request can be sent again. Errors: 400 `COMMAND_INPUT_MALFORMED`; 413
`COMMAND_BODY_TOO_LARGE`; 404 `CAMPAIGN_SCOPE_UNAVAILABLE`, and `COMMAND_INTERPRETATION_UNKNOWN` for one that was never requested, has
expired or was lost at a restart; 409 `COMMAND_REQUEST_CONFLICT`, `COMMAND_STALE_REVISION` or `COMMAND_DEPENDENCIES_MISSING`; 422
`COMMAND_INVALID` for unusable words or a reading that does not belong to them, and the code of the list of actions when nothing can
be done now; 429 `COMMAND_ADMISSION_LIMIT` when too many are unfinished; 503 `COMMAND_STORAGE_UNAVAILABLE`; 403 from admission. No
error repeats the words.

#### P08.8-F interpretation on the playthrough page

Written on 25 December 2026, not built and not run. "What you can do here" starts with "Interpret as an action"
(`campaign-interpretation.ts`), which reads the draft of the composer. So a draft has two exits that never replace each other: Send says
it, and this button asks what action it means.

- Only a press of the button sends the draft to the configured runtime, and the text beside the button says so. Nothing is
  interpreted while the player types.
- A proposal opens the review card of the list, marked "Understood from your draft". The card is written from the list, like that of a
  pressed row: it shows the action, its cost or time, and the exact words that would be spoken. Only its confirm button sends the
  command. The whole draft is emptied once the command is committed, unless it was changed meanwhile.
- A proposal that the shown list does not offer is refused by the page, whatever the reply says.
- A question shows its readings as buttons, with "None of these". The question and the readings are shown as plain text and carry
  their language (`lang`). An answer is a new request for the same words.
- While it waits, the page reads once per second and offers "Stop". The rest of the page stays usable. A lost reply is repeated under
  the same `requestId`; after three in a row the page gives up and says so.
- An answer for a draft that has changed since, or for another revision, is dropped with a sentence that says why.
- Every other end is one sentence in a status region, and the draft stays. Codes are never shown.
- The focus moves to the card or to the question only when it was inside this block. When a control disappears under the focus, the
  focus goes to the button. While the button cannot be used it carries `aria-disabled` and keeps the focus.
- With `disabled` or `unavailable` a sentence stands in place of the button, and the list works as before. During a fight or a pause the
  whole section is absent.

### P20.3-C narration runtime status

Written on 25 December 2026. Analysed by a compiler front end, not built, not run. `GET /api/v1/runtime/status` (owner only) answers from what the engine already knows and sends nothing to the runtime.

```json
{"runtime": "claude", "version": "2.1.323", "billing": "subscription", "experimental": true,
 "state": "unavailable", "reason": "sign-in-required", "signIn": "signed-out", "loginExpiresAt": null,
 "unavailableUntil": null, "estimatedCostUsd": null, "queued": 0, "active": 0, "suspension": null,
 "lastChange": {"from": {"runtime": "codex", "version": "0.164.0"}, "to": {"runtime": "claude", "version": "2.1.323"},
                "billing": "subscription", "at": "2026-12-25T10:00:00Z"}}
```

- `runtime` is `codex`, `claude` or `none`. With `none` the engine runs without a narration runtime: `state` is `disabled`, `reason` is `runtime-not-configured`, and the account members are null. Other backends may still serve text slots.
- `state` is `starting`, `ready`, `unavailable`, `disabled`, `stopping` or `stopped`, and describes this runtime alone. `reason` is a fixed code, null when ready; those of the second runtime are in [its document](33-claude-runtime-integration.md#42-engine-adapter-p203-a).
- `signIn` is `signed-in`, `signed-out`, `unsupported`, `api-key`, `unknown`, or null when the adapter reports none, as for Codex. `unavailableUntil` is the expected end of a usage limit, null when nothing holds the runtime or the end is unknown.
- `estimatedCostUsd` is the client's own estimate since the engine started, as text with six decimals. It is present only with API-key billing and is not a bill.
- `suspension` (`code`, `until`) is the pause of background work after a limit or an account problem. Player actions are not paused.
- `lastChange` is the latest recorded change of runtime, version or billing. `from` is null when nothing was recorded before.
- 403 `LOCAL_ADMISSION_DENIED`; 503 `RUNTIME_STATUS_UNAVAILABLE` when the record cannot be read.

**In Settings (P20.3-D).** The Runtime section names the runtime with its version, says who bills for it, and gives its state or the
reason it cannot work. Below that it lists only what applies: that the runtime is an experiment, the end of a usage limit or of a
pause, the estimated cost, and the last change. A reason this page does not know gets a general sentence, never the raw code. The section
reads the route once, when Settings opens, and has no control except "Try again" after a failed read. Changing the runtime and signing in
stay with the launcher. Types analysed, not built, not run.

### P15.3-B in-game help

Written on 25 December 2026, analysed by a compiler front end, not built, not run. Both routes take `?adventureId={uuid}`, use the
admission and `no-store` policy of the other campaign routes and speak the campaign's narrative language. What the help knows and
what it sends is in [docs/10 section 10](10-gameplay-modules.md#10-guide-persona-module).

`GET /api/v1/campaigns/{campaignId}/guide` answers 200 with, in this order:

- `scope` (`adventureId`, `campaignId`, `stateRevision`) and `locale`;
- `mode`: `off`, `help` or `ai`, the owner's setting `engine.guide.mode` (`ENGINE_GUIDE_MODE` in `.env`);
- `answers`: whether a question can get a written answer now: `enabled`, `disabled` by the setting, or `unavailable` because no
  runtime accepts tasks or the save has no player character;
- `topics` (`id`, `title`, `text`), empty when the mode is `off`.

`POST /api/v1/campaigns/{campaignId}/guide` takes exactly `{"question":"..."}`: one line of 1 to 300 characters after surrounding
space is removed, in a body of at most 4,096 bytes. It answers 200 with `scope` and:

- `outcome`: `answered`; `help` when there is no written answer, whatever the reason; or `busy` when another question is still being
  answered. Neither of the last two is an error;
- `answer`, null unless the outcome is `answered`: `text` (plain text), `uncertain`, `sources` and `suggestions` (`id`, `label`). A
  suggestion names something the page already offers, and the engine has executed nothing;
- `matches`: at most five entries (`id`, `kind` `topic` or `knowledge`, `title`, `text`) that share words with the question.

A question waits for at most the budget of a written answer (30 seconds by default) and ten more. It changes nothing in the campaign,
so asking again is safe, but in the mode `ai` each question can use the provider's allowance.

Errors use existing codes: 400 `CAMPAIGN_READ_INPUT_INVALID` for a malformed identity, body or question; 404
`CAMPAIGN_SCOPE_UNAVAILABLE` for a missing, foreign or mismatched scope and for a question while the mode is `off`; 413
`COMMAND_BODY_TOO_LARGE`; 503 `CAMPAIGN_READ_STORAGE_UNAVAILABLE`; 403 from admission. No error repeats the question.

**On the page (P15.3-B.4; types analysed, not built, not run).** A playthrough has a "Help" section with the topics, one field and
one button:

- The page reads the section once per playthrough. With the mode `off`, a server without the route or an unreadable reply it shows no
  section, and play goes on.
- A question is sent only when the player submits it, and one at a time. The field keeps its text after a reply and after a failure.
- In the mode `ai` the section says that the question and what the character knows go to the configured AI service. If no written
  answer came, it says so above the matching entries. A busy guide and a question without a match have their own sentence.
- An answer, its sources and its suggestions are plain text. None is a link or a button, so the player still acts through the ordinary
  controls.
- A reply for another playthrough, or with a missing, extra or unknown field, is refused whole.

## 4. Stream contract

P07.5 implements this contract for operation lifecycle messages; see
[P07.5 stream and cancellation](#p075-stream-and-cancellation). Use durable public
message IDs and `Last-Event-ID` resumption. Proposed message types: `operation.accepted`, `operation.progress`, `operation.clarification`, `operation.rejected`, `state.committed`, `narrative.ready`, `narrative.pending`, `encounter.updated`, `media.ready`, and `application.closing`.

Only committed state events carry mechanical consequences. Progress text is application-generated. The client deduplicates delivery IDs and ignores messages from an obsolete campaign or revision. If a cursor is outside retention, return a reset instruction and retrieve a complete current projection. Reconnect never auto-submits an action.

The SSE stream is at-least-once delivery, not exactly-once gameplay. Durable operation idempotency and transactional settlements provide the latter guarantee for canonical effects.

## 5. Screens

P05.1 implements these seven initial shells in the [frontend](../frontend/README.md):
library, character creation, visual-novel story, sheet, inventory, journal and
settings. Two hand-authored local genre previews provide original vector scenes
and narrator/character passages, bounded read-only Continue and a revealed-text
chronicle. Character-name validation produces an unsaved preview only. Library
adventures and installed packs remain distinct; unknown preview identities fail
closed. No campaign/pack API binding, canonical stats/items/quests, playable input,
full graphic kit or bilingual interface is claimed. Later P05/P06 tasks retain
the full contracts below; the shells do not satisfy full QA-29/30/35.

P05.2 binds these shells to typed public content metadata: closed terminology keys,
stable attribute/resource IDs with display names, and optional guide/creative-ability
panel configuration. Navigation, headings and character-name labels derive from the
current adventure's projection; absent or blank labels use neutral English wording
(definition IDs are the last-resort name). Optional panels appear only when configured;
direct disabled routes show an unavailable state. Labels/descriptions render as text,
never markup, route paths or executable directives. Resource definitions show “Not
connected” instead of fabricated balances. Local samples mirror fixture resource
names (Awareness/Vigor and Logic/Charge) and demonstrate different terminology and
optional panels. They are public preview projections, not a new authored-pack schema
or an implementation of pack module execution. Registered pack/campaign API binding
remains P06, catalog locale resolution and bilingual UI remain P05.6.

| Screen | Responsibilities |
| --- | --- |
| Library | Independent adventure workspaces and create/continue playthroughs; reusable installed packs managed separately |
| Character creation | Pack-defined choices, budgets, preview, validation, explicit create |
| Narrative play | Default visual-novel scene, attributed narrator/character/player passages, editable quick replies, persistent composer and expandable chronicle |
| Character/inventory | Authoritative stats, skills, equipment, resources, conditions, item actions |
| Journal/world | Known quests, discoveries, map knowledge, promises, event history |
| Combat | Initiative, active actor, AP/reactions, zones, legal actions, targets, consequences and persistent dialogue/action chat |
| Advancement | Pending entitlements, legal purchases, cost/effect preview |
| Settings | Reading, theme, sound, narration-runtime readiness (the selected runtime is shown; it is changed through the launcher), the Models panel (implemented in P21.3-D: per-slot backend, model, effort and fallbacks, probe results, class badges and the class-change acknowledgement; advice for this computer and suggested sets since P21.3-F.5; keys, call limits and a live test of hosted models since P21.3-E.7; downloads of catalog models since P21.3-F.11), routing, context renewal |
| Author/owner tools | Validation, export, restore/correction previews, credits and diagnostics. Planned: no panel exists yet. Since P16.3-A the backend service `corrections.CanonCorrections` previews, applies and reads back audited corrections of knowledge claims, and since P16.4-A `exports.CampaignRestores` restores a full-owner export into a named adventure; there is no route for either |

## 6. Interface direction

P05.3 adds a Settings reading-layout choice: default visual novel or text focused,
with no scene/portrait elements in text mode and a live scene description instead.
The tab preference and reading positions survive local navigation, not reload.
Portraits resolve from stable public speaker IDs scoped to each preview; failed
or absent artwork keeps live speaker attribution and a neutral initial fallback.
The ordered chronicle contains only revealed passages and explicit speaker roles.
Native Continue and Chronicle controls support Enter/Space and visible focus;
on the final advancement, focus moves to the dialogue before Continue disables.
There are no global reading shortcuts to intercept input. No animation or audio
is used. P05.4 adds persisted drafts below; durable campaign projections and real player submissions remain later work.

P17.3-A finishes both layouts of this local preview story: the scene takes about 62% of the viewport height with the
portrait overlapping its lower edge (visual novel), the text-focused layout requests no image at all, a two-line
attributed read-back of the previous passage sits outside the live region, and Settings adds two reading tokens (line
spacing and reading width) next to text size, all kept in the tab's reading record. The details, limits and the
list of what is not delivered are in [presentation assets](23-presentation-assets.md#2-development-time-ui-asset-kit).
Since P17.3-B the live campaign screen uses the same layouts, tokens and layout choice (a "Story layout" select on the
screen; the choice is kept in the same tab record). It reads the operation's `presentation` (section P08.5 above: passages
and up to three suggestions, validated and fail-closed) and shows the newest passage, the read-back and a chronicle. The scene
comes from the playthrough's artwork listing (newest scene cue, else the resume card's location) and the portrait from the
speaking actor's identity; `data-scene` is `none` when no image is registered. The text-focused layout draws no image on the
whole screen. Quick replies come from the newest narrated operation, only while the world is at the revision it committed and
no later action is unfinished, never during a fight or a pause; a chip only fills an empty draft. Send is enabled only for
words and a recipient (the speaker of the newest passage) and sends a typed `SPEAK` command with the exact words; a lost
reply repeats the same request identity and revision. QA-29 was run on the local preview story and on the live screen
against a scripted narration source; QA-29 with narration from a real signed-in runtime is not claimed (owner gate P17.3-O).

Retain the first project's structured RPG panels and readable dark-theme option. Its obsidian, violet, gold, and cyan palette can become the default theme. It is not mandatory for all packs; support neutral and high-contrast profiles. Content terminology and visible panels derive from enabled modules.

The **default play experience is a dynamic visual novel**: one dominant scene image, a readable dialogue area, and the player's persistent composer. On desktop the scene should occupy approximately the upper 60–70% of the story workspace when space permits; text size and actual content take precedence over a fixed ratio. Character portraits may overlay the scene without replacing it. Character sheet, inventory, map and journal open through compact navigation or dismissible panels, rather than permanently surrounding the story with dense columns. Combat can expose its dedicated tactical controls when needed. A text-focused alternative remains complete without artwork and is available as a reading/accessibility preference.

### 6.1 Speakers and reading flow

Each passage identifies **narrator**, a known **character**, or **you/the protagonist** through explicit labels, with a portrait when available. Character labels and portraits resolve from stable public identities; unknown people use an appropriate public label. Distinguish narration from quoted speech without relying on color. Player speech comes from the player's submitted words, never newly invented protagonist dialogue. A submitted action can appear as a pending attempt; rejection must not make it look like an action that occurred.

Show the current passage and optionally a compact preceding exchange; the complete attributed transcript is in an expandable chronicle. `Continue` reveals the next already available passage and never starts a new world action, spends time/resources, submits input or requests continuation beyond the pending player decision. Reading back, opening a panel and changing text size are local UI actions. Optional text-reveal animation can be skipped immediately and respects reduced motion. Reconnect preserves reading position and deduplicates messages.

### 6.2 Contextual quick replies and free input

Offer up to three concise, optional replies/questions/actions when useful, especially after an NPC question. They are dynamic suggestions grounded in the current public situation and pending decision, not a fixed branching story script. For example, after a question about investigating a lighthouse: “I'll come with you,” “What do you know about it?” and “Let's look from here first.” The player can always ignore them and write freely.

Selecting a chip **fills an editable draft**; only the separate, explicit Send action submits it. Outside a fight a draft can also be interpreted as an action, which needs its own press and its own confirmation ([P08.8-F](#p088-f-interpretation-on-the-playthrough-page)). Do not overwrite a nonempty unsent draft without a deliberate replacement action. Label speech, question and action suggestions clearly; consequential actions disclose known costs and targets. All submitted drafts use the same validation/idempotency pipeline as typed input. Suggestions must not reveal hidden information, invent available objects or imply the protagonist has agreed. No suggestions is a valid outcome. Invalidate them when the source scene/revision/pending decision changes, and do not resubmit them on reconnect. Their absence or generation failure never disables the composer.

### 6.3 Graphics, persistent portraits and item identity

P05.5 implements the local [graphic-kit inventory](../frontend/public/ui/README.md):
original scalable controls, resource/progress bars, 20 allowlisted line icons,
dialogue/portrait/item frames, a separate sample item illustration and persistent
help disclosure. Settings links the review surface and bundled MIT/source notices.
Unavailable campaign resources/items retain explicit text fallbacks; review-page
numbers/artwork are examples only. Native focus/selected/disabled/busy/invalid and
pointer states, contrast and narrow/forced-colour/reduced-motion variants pass
browser checks. Campaign media delivery/persistence and runtime images remain P17.

Building the UI includes delivering its complete usable asset kit, not leaving the illustrative mockup as a substitute. Produce original graphics through supported image-generation tools when suitable, or obtain them from verified free libraries with preserved notices. Use accessible CSS/SVG for scalable bars and controls; decorative frames, textures, portraits and distinct item artwork can be separate image assets. Text, focus indicators and numerical values remain live UI elements. The inventory, required interaction states, source records and acceptance checks are specified in [presentation assets](23-presentation-assets.md).

During play, supported bounded image-generation jobs can create new scene art, character portraits and identifying item icons. Save and reuse the results by stable entity/appearance identity. A named sword in a shop retains its image when inspected, purchased, equipped, saved or restored. Equivalent copies can share definition artwork; a visually distinct unique variant has its own identity. A reusable decorative portrait frame is distinct from the character portrait. Rarity uses an explicit tier name plus shape/icon/text treatment and the pack's rules, never color or artwork alone.

Technical details such as model ID, reasoning level, session counters, and latency belong in settings/diagnostics. Ordinary play displays clear progress and save status. A guide panel is shown only if configured. A creative-ability panel is not labeled Rune unless the pack chooses that label.

The header identifies the selected adventure/playthrough. Switching restores its drafts, reading position and art while rejecting old callbacks. The adventure-list/create/detail routes and selected-adventure campaign envelope are specified in [workspace isolation](25-adventure-workspaces.md); a world is not merely a quick-save slot.

## 7. Combat interaction

Combat is a dedicated tactical mode that returns to visual-novel play after settlement, preserving actors, inventory and canonical state. Use the default ruleset unless the adventure pins another supported configuration. The later editor exposes the bounded customization in [combat](11-combat-system.md) and [its editor plan](26-adventure-editor-roadmap.md#4-combat-as-a-customizable-mode).

Show active actor, initiative order, remaining action points, available reaction policy, visible positions, known conditions, and objective. Actions expose known costs and legal targets before submission. Highlight reachability and cover with text/icon equivalents. A target card shows only revealed enemy statistics; the engine may know exact hidden values without returning them.

Free text can express intent, but ambiguous targets or resource spending produce a clarification. Selecting a suggestion only prepares input unless the control is explicitly a named action button with a clear cost and submit behavior. No auto-attack, automatic protagonist dialogue, or automatic build choice occurs merely because Codex proposes it.

During NPC activations, show resolved public consequences. Maintain a pause/interrupt control for AI work, with accurate wording after a state commit. Rule-only NPC fallback may finish a bounded activation; the next player decision must remain explicit.

### 7.1 Combat chat

Keep a readable attributed conversation and editable composer available alongside tactical controls throughout the fight. The player can address known participants, speak to allies/enemies, negotiate, offer surrender or describe actions that could change the scene. Distinguish player words, NPC replies, narrator descriptions and mechanical receipts without relying on color. On desktop use a compact expandable panel or lower dialogue area; on mobile use a reachable dialogue/tactics switch that preserves draft, target and reading position. Conversation must not cover the active actor, remaining AP or the explicit end-turn control. Both views remain keyboard/screen-reader usable, and the public conversation joins the campaign chronicle after combat.

Show an optional recipient selector from permitted public identities, plus free input and a separate Send control. Do not invent a recipient for ambiguous text. Contextual quick replies such as “Why are you attacking us?”, “Let's negotiate” or “Mira, cover the exit” fill an editable draft only. An ally's reply does not itself execute that ally's requested movement or attack. Name the supported action and disclose known AP/resource costs and targets before confirming a consequential interpretation. Speech-only input follows the bounded policy in [combat section 7.1](11-combat-system.md#71-dialogue-and-scene-changing-intent-during-combat); the chat is not an unlimited free-action channel.

During an NPC activation or a pending operation, keep reading/drafting available and explain why Send is unavailable; never queue a draft for automatic submission on the next turn. A recipient can refuse or counteroffer. Agreement terms require an explicit player decision. Only an accepted receipt updates the battle, and a negotiated ending uses the usual settlement/return-to-story path. Rejection, clarification, stale revision, provider failure and committed-but-narration-pending states retain the draft/operation identity and a usable mechanical recap. Retry/reconnect/renewal cannot duplicate speech costs, checks, effects or settlement. Suggestions and recipient projections refresh with the encounter revision without silently replacing the player's draft.

Optional [speech input](35-speech-input-and-hands-free-play.md) can prepare these
same dialogue/action drafts, with voice-only preview, correction, confirmation and
cancel. It cannot change turn eligibility, auto-submit next turn or force an NPC
agreement. See section 13 for the proposed input boundary.

This is a P11/P12 contract. The P05.1 preview shells do not implement playable combat chat. Since P12.2-B the playthrough page
implements the recipient selector, composer with a separate review-and-send, editable quick replies, attributed transcript and
the talk, negotiation, scene and offer-answer intents ([combat chat](#p122-b-combat-chat)); the mobile dialogue/tactics switch,
speech input and generated replies are not implemented; the draft persists across a reload since P12.5-B.

Since P11.2 the backend side of this boundary exists ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md),
[turn protocol](07-turn-protocol.md#p112-tactical-intentions)): `COMBAT_SPEAK` stores one bounded speech-only
utterance per activation at no cost, `INTERACT` attempts a declared social or scene action at its declared cost,
both only at the player's own decision, and every tactical receipt lists the legal options (moves with costs,
speech allowance and recipients, declared actions with costs and targets). Generated replies remain P12.4; the panel and the
composer exist since P12.1-B and P12.2-B. Since P11.3 ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md))
receipts also show strikes, public standings and attack, Guard and item options; no frontend control uses them yet.
Since P11.5 ([ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md)) a receipt also shows a declared check's result,
the recipient's response and the offer on the table with what accepting costs, and `ANSWER_OFFER` is the explicit player decision
this section requires. Since P12.2-B the chat previews and sends that answer after an explicit confirmation.
Since P11.5-C.1 ([ADR 0034](adr/0034-ready-equip-and-assess-in-a-fight.md)) a receipt also shows what a Ready/equip action changed,
with the player's own new Guard, armor and attacks, what an assessment found (a target's values only after a success), and the
prices of readying and assessing with the participants that can be assessed. No frontend control uses them yet (P12.1/P12.2).
Since P11.5-C.2 ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)) a receipt also lists the zones the player can withdraw to with
their price, and an outcome the round limit decided says so (`roundCap`); a stalemate exists only that way. No frontend control
uses them yet (P12.1/P12.2).
Since P11.5-C.3 ([ADR 0036](adr/0036-explicit-settlement-and-the-return-to-narrative.md)) the return-to-story path exists on the
backend: `SETTLE_ENCOUNTER` {encounterId} is the player's explicit confirmation of a fight waiting at its outcome, its receipt shows
`NARRATIVE_RESUME`, the verdict, the final standings and `settlement` {seconds, effectsEnded}, and the campaign accepts exploration
commands again. A lost response of the settlement, or of the negotiated ending before it, replays its own receipt. Since P12.5-B
the page sends it from an explicit, reviewed "Settle the fight" confirmation ([settlement](#p125-b-settlement-and-the-kept-combat-draft)).
Since P11.6-B ([ADR 0038](adr/0038-combat-dialogue-recovery-and-the-resume-card-encounter.md)) the resume card's `encounter`
shows a reconnecting client the fight's cursor, whether the player may act, the speech left, the offer waiting for an explicit
answer and the verdict waiting for an explicit settlement; reading it submits nothing. The server keeps no draft. A request held
from before the reconnect is refused as a stale revision or by the rule it now breaks, an attempt cut off before its commit rolls
its reserved dice when asked again, and the conversation's public lines are unchanged through restore, renewal and reconnect.
Since P12.1-B the page uses the member only to know that a fight is active (its "Encounter" line, and the decision to read the
combat projection); since P12.5-B the chat draft is kept on the device across a reload and reconnect.
Since P12.1-A the backend side of the panel exists: `GET /api/v1/campaigns/{id}/encounter` ([combat projection](#p121-a-combat-projection))
shows the active actor, initiative order, remaining points, zones and passages, known conditions, the player's own values,
defenses revealed only by an assessment, objectives and the candidates with their known costs and targets, without hidden
values. Since P12.1-B the page renders it read-only ([combat panel](#p121-b-combat-panel)); since P12.2-A the controls that send
the named tactical actions exist ([tactical actions](#p122-a-tactical-actions)); since P12.2-B the dialogue chat and the answer to
an offer exist ([combat chat](#p122-b-combat-chat)); since P12.5-B the confirmation of the verdict exists, while the other
candidates and starting a fight remain later work.

## 8. Loading, empty, error, and recovery states

Every panel defines loading, empty, unavailable, and error states. Last committed state remains inspectable while AI works. Avoid replacing a valid inventory with an empty one when a request times out.

Distinguish no installed pack, invalid pack, no campaign, missing asset, disconnected narration runtime, stale revision, awaiting clarification, cancelled before commit, committed with narration pending, and restore required. These are actionable states, not one generic “AI error.”

Since P09.5 the playthrough view shows two of them on the resume card: committed actions whose
narration is pending or resuming, each with its receipt, and an alert when the campaign is paused
because pinned adventure content is missing or damaged, naming each pack and asking for a restore
or a re-import of the same content. A paused command answers `COMMAND_DEPENDENCIES_MISSING`, which
the interface explains in English and Italian.

After reconnect, fetch operation status before enabling a retry. Reusing the original request identity is a retry; editing the action creates a new request. Keep an unsent draft separate from submitted text so a refresh cannot accidentally replay it.

P05.4 implements this foundation in the local previews with a separate
`StoryInputState` feature service. Public deliveries carry stable adventure/campaign
IDs, a nonnegative canonical revision and an independent presentation revision;
reading changes only the presentation revision. Scope activation gives callbacks
an epoch, including when leaving the story and returning to the same scope. Detachment
invalidates callbacks and reactivation refreshes reply references. Wrong-scope, old-epoch,
older and duplicate deliveries leave the accepted snapshot intact. Accepted
revision history survives route changes in memory. A newer snapshot replaces
contextual replies without replacing the unsent draft; recovery states retain the
last accepted snapshot. A projection is public display data, never a world write.

The composer stores up to 4,000 UTF-16 code units and bounded selection offsets
in versioned same-origin device storage keyed by the pair of stable IDs. Local
samples use the reserved `local-preview` campaign identity. Drafts survive route
changes/reload; no operation, receipt, submitted text, credential or hidden world
state is persisted by this service. Corrupt/incompatible data produces a visible
fallback; denied/quota storage keeps the new draft in memory with an explicit
warning. Device storage is local convenience, not a campaign backup or cross-tab
merge protocol (the latest device write wins). Shared-device users can explicitly
clear each draft. P05.6 review variants preserve these drafts/selections on explicit
language reload and refuse unsaved/conflicting storage. Real campaign scopes
additionally persist their stream cursor and operation identities (`engine.campaign-sync.v1`,
validated and byte-verified before reload); independent browser acceptance remains open.

Suggestions are at most three unique typed speech/question/action plain-text replies (240 code units each),
supplied by revealed public fixture context. Choosing requires an empty composer
and the exact current reply object; old deliveries, dismissed chips and recovery
states cannot populate it. Existing authored text must be explicitly cleared
before replacement. Choosing focuses editable text, dismissal changes no text,
and neither action advances reading, canonical revision, time or the world.

The screen distinguishes loading, local preview, current context, disconnected,
reconnecting, refresh error, stale revision, clarification, cancelled-before-commit,
narration pending and restore required. Browser connectivity is only a hint:
returning online requires future operation-status reconciliation before retry.
Raw errors are never rendered. All states preserve drafting and reading. Send
remains disabled in every preview state; this increment implements no command
submission, operation-status endpoint, automatic replay or retry. Real durable
operation identity/submitted-text separation and reconciliation remain P06/P07.

P05.6 review variants provide English/Italian public sample passages, attribution,
suggestion types/dismiss names, media fallbacks, status/persistence notices and
native form validation/unsaved receipts. Every local preview screen and neutral
term has reviewed resources. Chronicle counts use ICU plural branches; meter
text uses the compiled locale while numeric ARIA values remain unchanged. These
are local presentation messages, not implemented backend error-code or operation
receipt contracts. Compiled review Settings now persists English/Italian device
language, verifies draft bytes across scopes and reloads with validated tab reading
preferences/positions and equivalent-control focus. Unknown saved preferences
fall back visibly to English; storage failure and unresolved recovery block
reload even after leaving the story. Old projection callbacks and reply references
are invalidated. Real campaign contexts reload only after their operation/cursor
record verifies in storage; a recorded real-server transcript replays that reload in
the frontend suite (see the [sixth checkpoint](29-localization.md#sixth-checkpoint-recorded-real-server-contract-28-october-2026)),
and the Italian variant renders the same replies and every routed screen with the reviewed
catalog, checked for English leftovers and accessible names (the
[seventh checkpoint](29-localization.md#seventh-checkpoint-the-italian-variant-rendered-with-the-reviewed-catalog-28-october-2026)).
Free-form adventure titles and genres are shown literally with their source `lang`.
The unlocalized default build does not offer switching; the packaged jar serves the
compiled locale variants.

## 9. Accessibility and responsive behavior

- All controls support keyboard navigation and visible focus.
- Dialogs trap/restore focus correctly and support escape where safe.
- Narrative text size initially supports 15–24 px, following the demo; allow zoom and future wider ranges without layout loss.
- Respect reduced motion and avoid flashing effects.
- Do not encode health, rarity, threat, faction, or target legality by color alone.
- Provide meaningful accessible names, scene descriptions, and media alternatives.
- Keep composer, submit, and interruption controls available on narrow screens.
- Preserve reading position unless the player is following the newest output.
- Announce concise operation status, not every streamed token, to assistive technology.
- Audio is optional, user-activated, independently adjustable, and never required for clues.
- Dynamic music uses the reviewed catalog and complete current-track/Music Credits treatment in [music and credits](24-dynamic-music-and-credits.md); ordinary play cannot trigger unapproved remote requests.

The "Skip to content" link moves focus to the main region and never follows its anchor: the document base is `/`, so a bare
`#main` would leave the current screen for the application root (found and fixed by the P17.4-A browser check).

These are targets requiring actual browser and assistive-technology review. A stylesheet or DOM unit test does not certify accessibility.
`frontend/tools/accessibility-check.mjs` (P17.4-A) is the repeatable real-browser check of the routed screens: desktop, 390 px,
the 320 px reflow width, reduced motion and enlarged text, with axe and a Tab walk. It is not a screen-reader review.

## 10. Frontend state ownership

Signals hold UI selections, drafts, dialog state, and the latest server projection. RxJS handles transport streams, cancellation, and retries. The backend owns rules and canonical state. Client-side previews are labeled estimates and must be replaced by the accepted receipt. Do not locally decrement inventory as if an optimistic display change were a saved game effect.

Use revision-aware feature services and presentational components. Avoid a single application component that directly owns chat, combat, inventory, audio, settings, and model routing. This preserves the modular design intended by the primary project.

## 11. Illustrative advanced-gameplay concept

The primary narrative-screen concept is below. It illustrates the owner's visual-novel direction, including speaker separation, quick-suggestion chips and free input. Italian labels are consistent with the subsequent first-class EN/IT requirement; English remains the default. This is a design image, not an implemented UI or a runtime asset kit. [Prompt and provenance](mockups/visual-novel-ui-v1.prompt.md).

![Visual-novel concept with a large harbor scene, named character portrait, narrator/player exchanges, dialogue, suggestions and free input](mockups/visual-novel-ui-v1.png)

The earlier image below remains a secondary **combat-screen** concept; it does not define the default story layout.

![Concept of the advanced AI RPG Engine combat interface with character sheet, party, equipment, scene, tactical zones, target details, and action controls](mockups/advanced-gameplay-ui-v1.png)

This generated design concept illustrates an evolved campaign during a turn-based encounter. It is not implemented software. The example adventure, names, portraits, inventory, and numerical values are illustrative and do not change the generic engine or mechanical rules. Character and item images here are baked into one concept image; this does not implement dynamic asset generation. [Final prompt and provenance](mockups/advanced-gameplay-ui-v1.prompt.md).

## 12. Bilingual presentation-event contract

Language settings follow [localization](29-localization.md): English default,
Italian fully supported, persisted UI/campaign narrative preferences and a safe
variant reload preserving draft, operation ID, cursor and reading position.
Localized API errors use stable codes/parameters. Source-language content
fallbacks are visible. A language change cannot submit a draft or advance time.

Proposed `PresentationEvent` fields: stable delivery ID, adventure/campaign and
audience scope, narrative/message/line ID, source scene/revision, locale and
presentation generations, allowlisted kind, and bounded typed payload. Initial
kinds are `scene.show`, `character.show`, `character.expression`, `ambient.set`
and `speech.ready`. Actor/pose/asset references must exist in the authorized
public projection. Expression/position uses admitted enums, normalized bounded
slots and registered appearance variants, never arbitrary CSS/JavaScript, URLs,
HTML, SSML, shell commands or instructions to fetch local files.

Implemented so far (P05.7-A, P05.7-B.1.1 and P05.7-B.1.2.3.2): the kinds `SCENE`, `POSE` and
`LINE_AUDIO`, with plain references checked against the audience's allowlist, delivery as
[`presentation.event`](#p075-stream-and-cancellation) with a stable `deliveryId`, and a settlement
path for cues that a narration publication carries. A refused list costs the cues, never the
narration. The other fields and the kinds above remain proposed.

Client behavior implemented in P05.7-B.2.1 and checked in headless Chrome by P05.7-B.2.2 against the packaged
interface with a scripted API and stream (no real turn produces cues; see the roadmap for what was not proven):
every cue is a labelled text line, so the written account is complete with no cue, with a cue whose asset
fails, and with audio never started. Audio is opt-in: a native button creates the player and plays on
activation (Enter and Space activate a native button), one line plays at a time, nothing autoplays or
replays on reconnect, and a load or playback failure shows "Audio is not available for this line" beside
unchanged text. Cue entrance fades run only when `prefers-reduced-motion: reduce` is reported as not set; an
unknown preference counts as reduced, and a stylesheet rule disables animation and transition under the query.
A frame the protocol refuses is never shown and stops the stream follower until "Check for updates", which resumes
after the last accepted frame. References appear as sent, because packs declare no localized names for them.
No scene or pose image is drawn yet, and separate voice/music/effect controls, volume, captions and live
speaker labels remain planned.

The backend derives/validates cues from admitted public facts and accepted
narration; a narrator suggestion is not a trusted frontend command. Events
cannot introduce a hidden actor, threat, costume/item change or new canonical
location. Missing assets retain the prior compatible frame or a labeled public
fallback. Reconnect deduplicates delivery; switching scenes/adventures/languages
invalidates stale callbacks. Reading/skipping a line never changes world state.
Keep multi-character composition readable on narrow screens and expose live
speaker labels, reduced-motion transitions and keyboard focus.

Speech is explicitly enabled, plays only validated accepted lines and follows
their language/voice identity. Text is available first; skip/cancel/history replay
are local presentation actions. No automatic old audio replay on reconnect;
history playback is deliberate. Separate voice/music/effect controls, captions,
volume/mute and optional speech progress remain accessible. Optional planning
status is generic and public-safe; do not reveal a quest secret through queue
labels or imply a future branch is guaranteed. Core play does not wait for
advanced planning, illustrations or speech. See QA-35, QA-38, QA-40 and the
[speech contract](30-local-speech-synthesis.md).

## 13. Optional microphone input and hands-free interaction

This is an unimplemented, disabled-by-default P17.8–P17.10 contract under
[ADR 0022](adr/0022-optional-speech-input.md), distinct from TTS playback. The
[STT specification](35-speech-input-and-hands-free-play.md) defines capture,
recognition, EN/IT qualification, voice controls, privacy and QA-45. No concrete
recognizer or audio transport/endpoint is selected here.

The UI requires deliberate microphone enablement, selected device/input language,
bounded push-to-talk or opt-in hands-free mode, visible/accessible listening and
transcribing status, and independent microphone mute/stop. Typed controls remain
complete. Speech prepares a labelled editable draft; silence, partial results and
playback completion never submit. Consequential input requires a separate public
action preview and explicit confirmation. Full hands-free support includes
audible known costs/targets and voice-only repeat, correction and cancel; if
audible output is unavailable, show the limitation and retain dictation/text.

The future capture boundary uses existing admitted owner/session/origin controls
and finite audio duration/byte/rate limits. Bind every session, utterance, chunk
and result to adventure, campaign, capture generation and input locale; include
sequence/finality and bounded transcript fields. Recognition results are transient
input proposals, never `state.committed`, `speech.ready` or world operations.
No raw paths, credentials, hidden actor vocabulary or arbitrary recognizer options
are accepted. Raw audio is ephemeral and absent from ordinary history/exports.

Confirmations reference an immutable preview identity, payload, expected revision
and pending decision. Correction, scope/locale switch or stale state invalidates
the old preview. The final command uses the existing command envelope and one
durable `requestId`, with duplicate/conflict/receipt semantics unchanged. Audio
retries and duplicate recognition results cannot generate new gameplay requests.
Cancellation after submission uses the existing operation-cancel contract and
reports committed effects accurately. No confirmation can override combat
legality or queue an out-of-turn action.

Stop capture on scope switch, permission/device loss, reload or disconnect;
reconcile pending operations and require explicit resume. Reject stale results.
Suspend recognition during TTS/readback and clear contaminated audio; mute
soundtrack/effects during listening windows unless their isolation is qualified.
Return to listening after bounded readback only in the same still-enabled scope;
continuous music cannot block input indefinitely. Qualify interruption/echo
separately before advertising it. Mic, worker or shared
resource failure leaves the committed state and typed composer usable. All
microphone, voice-only and audio/browser acceptance checks remain unrun.
