# Risks and Open Decisions

P06.5's persisted library GETs expose only owner-authorized public workspace
metadata and never persist an active selection. Guarding the entire adventure
subtree closes the admission gap before further routes are introduced. This
checkpoint now includes opt-in derived specification/authored-media folders, but
not browser binding; preview draft isolation is still distinct from real workspace
recovery. Projection duplicates disk usage and verifies every sealed revision at
startup. Post-commit projection failure preserves registered content and requires
storage repair/retry. Roots must be private and quiescent; static-link rejection
does not protect against a hostile local process swapping ancestors. Failed private
staging folders require offline operator cleanup, never automatic deletion.
The browser library is now bound read-only, and stale replies are aborted when
switching adventures. The packaged jar serves `/saved/<uuid>` for reload and direct links.
Since P06.5-B.1 the backend has restart and real restore evidence for two same-name genres, covering
inventories, memory, owner-wide job limits and authored folders. Since P06.5-B.2 Vitest also proves,
for two same-name adventures, that browser drafts and stream cursors are keyed by adventure, that
switching aborts the pending reads and that a late reply cannot reach the other adventure's view. QA-33
remains open for late media events, open tabs and playing a saved campaign (the browser has no submit
path), and generated-image isolation is P17.6 scope. The restore rehearsal runs in the Docker packaging suite (`verify.sh containers` and hosted
CI's packaging job), so `verify.sh full` alone would not catch a regression in it. Later pages are fresh snapshots, so
concurrent additions may require refreshing the library from its first page.

P06.2 introduces explicit public DTOs and player-audience fact/quest storage;
all 296 packaged backend tests pass on PostgreSQL 18.6, including eleven real
HTTP tests, concurrent snapshot consistency and separate-JVM public-view restart.
It deliberately withholds raw pending decisions,
NPCs, pack bodies and planning artifacts. Learned abilities do not imply legal
current actions. P06.3 adds only a versioned starting-decision allowlist and
localized public entrypoint projection; unsupported decisions remain private and
no choices are synthesized. Missing translations explicitly fall back to the
source locale. All 299 packaged backend tests pass on 25 October 2026, including
EN/IT, fallback, authored revision pinning and restart; browser delivery remains
unimplemented. Reveal/progression writers, further decision types, frontend
API binding and full QA-33 media/draft/restore isolation remain later tasks.

P06.4 exact consultations are deterministic server reads, not a browser composer
integration or durable transcript store. Only documented English/Italian whole
aliases route locally; other text fails closed without runtime interpretation.
Detached passages carry committed source scope and are safe to repeat without
world writes. A future transcript writer still needs its own delivery identity,
deduplication and retention policy, independently of canonical commits. All 300
packaged backend tests pass on 25 October 2026, including progressed/depleted-save
no-write comparisons, scope rejection and consultation restart reconstruction.

P02.3 packaging evidence (23 October 2026): pinned engine/runtime images and root
Compose isolate networks/mounts; only engine/PostgreSQL receive the database
file secret. Account-free HTTP, IPC, secret consumption and neutral preservation
across recreation of all three containers pass on Windows Docker Desktop Linux
containers. Engine-only content/assets storage is reserved, not a pack/asset
pipeline. This does not close live account/tool containment, canonical campaign
recovery, launcher readiness or QA-28. ADR 0009 permits the current Java pins for
development; refreshing Java remains a release gate. Secret initialization and
host permission hardening remain P02.6 work; file mounts are not encrypted.
Native Linux-host UID readability remains unverified. Ordinary Spring overrides
retain their standard precedence; configtree is not a secret manager.


P06.1 has verified atomic creation and an opt-in local HTTP
adapter with configured owner/origin and bounded session/CSRF admission. All 290
packaged backend tests pass on PostgreSQL 18.6. Separate-JVM restart
acceptance now preserves both genre campaigns and rejects old browser sessions.
Dependency mechanics reload a bounded sealed
closure; conflicting versions of one pack ID are rejected rather than aliased.
Browser reload/projection acceptance remains later P06/P05 integration work.
Existing campaigns receive no invented character-state backfill.

## 1. Risk register

Partial P05.6 reduces translation drift for the 218 marked local-preview
messages through source freshness, exact ID and placeholder checks and separate
browser-reviewed EN/IT builds. Local recovery guidance, validation, unsaved receipts
and accessible names are reviewed; real transport errors and receipts remain open.
Review variants now persist device language and validate reading/draft state before
reload, restoring equivalent-control focus and invalidating old callbacks/replies.
Unsaved/conflicting drafts, unresolved recovery and real campaign contexts block
reload. They do not establish durable operation/cursor reconciliation. Both
variants now enter the jar/container with finite route handling and a root
device-preference selector; production resource/recreation checks cover both trees.
Real API localization remains a transport gate. Resource review does not establish independent bilingual playtest
acceptance or complete QA-35.

P05.6 scheduling audit (24 October 2026): real campaign reload, API localization
and source-pack fallback depend on the still-proposed P06/P07 browser transports.
P06 also lists P05 as a dependency; requiring full P05.6 acceptance before any
P06 work would deadlock delivery. Schedule prerequisite campaign/projection and
operation/stream work using the delivered interface contracts, then resume the
[P05.6 integration evidence matrix](29-localization.md#p056-integration-prerequisites-24-october-2026-audit).
Do not treat preview receipts or internal persistence tests as transport evidence.
Independent bilingual and screen-reader reviews remain human acceptance gates.

P05.5 reduces local UI asset/rights risk with original editable MIT SVG/CSS,
a complete public source inventory and shipped notice, without external art/font
dependencies. Browser-reviewed control/meter/frame fallbacks preserve text,
numeric labels, keyboard access and forced-colour/reduced-motion use. This covers
the local graphic kit only; it does not settle runtime generation capability,
campaign identity/rights, bilingual review or release accessibility gates.

P04.1–P04.4 now separate parsing, semantic compilation, protected staging and
transactional admission. `ParsedPack`/`CompiledPack` alone are not admitted
revisions. ZIP bytes never extract to disk; database seals prevent ordinary
mutation and late insertion, including concurrent writers. Directory imports
require owner-controlled, quiescent source trees: intermediate-directory races
against another local process are not excluded by portable path APIs. Media
signature/dimension checks do not prove codec validity, decoded memory bounds or
rights. Since P17.1-A one route serves registered assets with their stored type
and without decoding them. Since P16.2-D an import route exists, with one archive
operation at a time ([ADR 0067](adr/0067-an-import-is-checked-in-memory-and-confirmed-by-its-digest.md));
its memory need near the size limit is unmeasured. Decoder, frame and duration
limits are still missing. Original bytes live in
PostgreSQL, increasing database/backup size; moving them to managed folders later
requires a coherent migration. See [ADR 0018](adr/0018-protected-pack-registration.md).
Ruleset 1.0.0 and its descriptor digest remain provisional until P07. Reachability
is a heuristic, and no runtime caller enforces the generation gate before P10/P12.
P04.5 adds standalone fantasy/salvage fixtures and PostgreSQL checks for unchanged
directory/ZIP import, sealed byte preservation and invalid-reference rollback.
Optional modules remain disabled because no runtime exists. P04.6 validates EN/IT
text catalogs and source-owned policies, with explicit source fallback and sealed
coverage. It cannot prove prose fidelity or authorize an audience: future consumers
must filter the source owner/field before catalog lookup. Bilingual human playtest,
localized UI/narration, playable two-genre acceptance and full workspace isolation
remain later gates; successful fixture import does not establish those exits.

P03.6 verifies scoped durable jobs, complete snapshot manifests, fenced admission,
query-epoch races, cancellation/restart metadata and generation retirement on restore.
These remain internal foundations: every future gameplay writer must identify all
affected query scopes, or phantom protection is incomplete. Non-query semantic
dependencies fail closed until P08.7. Attempt/usage persistence does not enforce
installation-wide quotas or fairness, and persisted cancellation is not proof that
the runtime stopped; explicit stop confirmation is required before retry. P07/P08
must establish those boundaries before enabling scheduling or plan consumption.
The V6 backup remains database-only, with all old writers/workers stopped during
single-installation recovery; full content/assets and identity-remapping restore
remain P16. No completed QA-36/37 or narrative benefit is implied.

P07.6 adds typed row-version dependencies, the transactional scope/content/author gate
and plan activation only through ordinary canonical commands. Remaining risks: a later
writer (items and quests at P10; P09.1 knowledge writers comply) that neither steps the row versions it
changes nor bumps the affected query scopes would leave plans undetectably stale, so each
such writer needs the same epoch/version evidence in its tests; predicates and constraint
rows still fail closed until P08.7; and activation is at most once per artifact branch,
not per domain settlement, so a refined plan version can offer an equivalent branch again
until pending-event settlement keys arrive (P10).

P08.7 adds the quest-plan contract, selective narrowing and bounded replanning with
deterministic evidence only. Open risks:

- Narrative value, false-invalidation rates and preparation waste are unmeasured. The
  AP-12 live comparison is deferred to P14 (optional) and P18.6, so planning stays off by
  default.
- An observed-only read (one the plan never references) guards nothing. Plan prose that
  names such an entity without a predicate can go stale silently. This is accepted because
  plan prose is private, never canon and never narrated; actual use rechecks current state.
- Location membership has no query epoch yet, so an actor arriving after capture is not
  detected as a phantom.
- Branch predicates that read the holder's own row invalidate their branches whenever the
  player moves.
- No consumer builds commands from plans yet (P10).

P09.1 adds typed claims, beliefs, last known locations and commitments. Open risks:

- Two knowledge stores still exist: the free-text `campaign_known_fact` and `campaign_known_quest`
  projections (no writer; read only by the planner's `fact-known-to` predicate, the planning snapshot,
  the V16 operational checkpoint and the legacy `/quests` and `/known-state` sections) and the typed
  records. Since P09.2 context assembly and since P10.5 the player panels read only typed records and
  the engine's quest state ([ADR 0027](adr/0027-player-panels-and-journal-projection.md)). Dropping the
  old tables is deferred until the planner and checkpoint stop reading them (P15); doing it earlier
  would break saved planning snapshots.
- Observation is player-only and refreshes every co-present sighting on every action. That
  bumps `sightings:<player>` often, so a future reader that records this scope will see
  frequent staleness. More than 64 co-present actors records no observation at all.
- Nothing yet writes claims, beliefs or commitments from play: the `reveal` effect, plan
  consumers and dialogue-made promises are P10/P12/P15. Until then reveals and commitments
  exist only through trusted internal operations and tests.
- Content references (`location:`, `definition:`) are checked for form, not against the pinned
  closure. A trusted resolver that writes a dangling id creates a claim that reveals nothing.

P03.4 adds durable same-operation random reuse and pinned HMAC-SHA-256 v1 identity.
Private campaign seeds are trusted database/backup material, never runtime context.
Reservation survives failed/cancelled canonical work, but future command policy must
still prevent equivalent unresolved actions from using fresh operation IDs to fish
for rerolls. P03.5 adds a database-only backup and leases/fences; startup recovery assumes one
local installation. Seed/draw ledgers
must be preserved together and protocol changes must retain old replay support.

Owners below are implementation responsibilities, not assigned people. The project owner can combine roles in a solo project.

| Risk | Impact | Mitigation and evidence required | Owner / gate |
| --- | --- | --- | --- |
| Codex app-server protocol changes or unsupported behavior | AI integration unavailable | Pin adapter baseline; neutral fixtures; compatibility matrix; fail clearly on unsupported versions | AI integration / P01, every release |
| Claude Code client or terms change, or the owner's sign-in mode is not permitted for this use | Claude runtime unusable, account enforcement without notice, or unexpected metered billing | Unmodified pinned client; owner sign-in through Anthropic's own flow only; the engine never handles credentials; startup guard against mixed credentials; explicit acknowledgement; API-key mode as the documented alternative; terms review recorded before any supported claim; plan limits assume ordinary individual use. On fixtures, the pinned 2.1.323 client reports overage in use only after the paid answer is complete (P20.1-C, [docs/33 section 9](33-claude-runtime-integration.md#9-limits-and-errors)). The engine can stop later tasks but cannot keep the first one from running, so owners are told to turn overage off on the account | AI integration + Owner / P20, every release |
| The two runtimes diverge in narration quality, structured-output behavior or capabilities | Inconsistent play or hidden regressions after a switch | Shared contracts and fixtures (QA-42); continuity from canonical state, not threads; per-runtime compatibility matrix and capability table; no automatic switching | AI integration + QA / P20, P18 |
| Local model quality, speed or memory falls short on the owner's hardware | Slow or poor narration, out-of-memory failures, or a degraded desktop | Defaults chosen for fit (weights plus context within free VRAM minus a margin); measured profiles before admission; one heavy GPU resident; readiness probes with visible results; an explicit fallback to an agent runtime chosen by the owner; an honest supported-defaults table | Rules + AI integration / P21 |
| Untrusted model weights, custom endpoints or API keys widen the attack surface | Parser exploits, data exfiltration, key leakage or unexpected spend | Open formats only (GGUF, safetensors); model servers without egress and with read-only weights; one gateway holding keys as runtime-only secrets with a destination allowlist and budgets; no endpoints from packs or model output; hash-verified fetches. The gateway container with its allowlist, keys and bounds exists since P21.3-C.1, and daily and monthly call caps since P21.3-C.2, both tested on a scripted upstream. The adapters, the key command and `--with-api` exist since P21.3-E and were never run; no provider has been metered. A cap counts calls, not tokens or images, so it limits spending only as far as calls predict it. The image worker's container and its load-time file checks exist since P21.5-A, tested without its image, which has not been built | Security / P21 |
| Model licenses, attribution or content tags are misunderstood | Rights problems or unwanted content in assets | The catalog records license, source and notice, shown before a fetch; credits registry; safe-content defaults for image tags; no generated assets in the repository without review; the owner reviews licenses of models they add | Owner + Presentation / P21, P19 |
| Runtime cannot restrict tools/reads sufficiently on a target OS | Unwanted host access | Demonstrate effective policy; supported isolated runtime; do not expose canonical data or developer checkout. The 0.164.0 image has no system `bubblewrap`. P01.3 does not rely on the bundled sandbox: the managed profile removes every model tool, and the container is the boundary ([ADR 0013](adr/0013-narration-runtime-isolation.md)). The residual risk is that a runtime upgrade ignores a renamed key, so `test_isolation.py` must pass before any pin changes | Security / P01 |
| Assumed account/subscription access fails | User cannot play AI scenes | Supported authentication setup, account readiness, entitlement/error messages, no free/unlimited claims | Product + AI / P01 |
| Cloud inference mistaken for offline AI | Incorrect expectations/privacy claims | Explicit local-storage versus outbound-context documentation | Product / P14, P19 |
| Runtime turn outcome unknown after a lost connection, unconfirmed interrupt or backend restart | Duplicate or orphaned upstream work; quota use | P08.1 marks the thread ambiguous, retires its sessions and keeps the single permit until resume/list/interrupt reconciliation confirms no turn is running; proposals have no authority until committed. Since P08.6 the thread is recorded write-ahead in the durable scheduler ledger, the permit row stays `RECONCILING` until the runtime confirms, and a restarted backend hands the recorded threads back to the adapter for reconciliation before any new turn; durable operation receipts remain P09.5 | Engine / P08.1, P08.6, P09.5 |
| AI text contradicts committed outcome | False player understanding | Narrate resolved bundles; structured claims; one repair; mechanical receipt fallback; human evaluations | AI + QA / P08, P18 |
| Mechanical narration checks pass prose that paraphrases a secret, implies an unresolved consequence or uses the wrong language in short text | Hidden knowledge or false outcomes reach the player; mixed-language narration | P08.2 checks references, event coverage, permitted numbers, verbatim/whitespace-insensitive privileged markers, glossary forms, protected quotes and a function-word locale signal; short or mixed text only warns. Paraphrase and implication are not detected: keep markers specific, review EN/IT output with the human rubric (docs/21 section 13) and expand the invalid-output corpus from real failures | AI + QA / P08.2, P08.5, P18 |
| Secret leakage through prior thread context | Spoilers or private information exposed | P08.3 scopes every AI session by campaign, recovery generation, role, audience and pack/policy hash. Player-facing roles can never be privileged, and the scoped registry is the runtime port's only submitter (source-level test). A planner sentinel stays on the planner's thread in adapter tests. P09.2 filters context input by audience before retrieval and labels every item's standing. P09.3 keeps continuity summaries per audience (a public summary is built only from the public envelope, checked against the player's withheld phrases and assembled only into public contexts). P09.4 renews sessions by turn count, context pressure, unreliable turns and owner request, and rehydrates a renewed session only with a block assembled for its own audience (the summarizer gets none). The intent, narration and planner callers must still adopt the envelope (P10 onward), and sentinel tests across API, media and diagnostics are still needed. The registry is in memory, so a backend restart costs continuity, never isolation | Knowledge + QA / P08.3, P09, P18 |
| Long-session summary loses a promise or identity | Narrative discontinuity | Preserve structured obligations/provenance; fresh checkpoints; delayed recall tests. Since P09.5 restart reconciliation replaces unusable checkpoints from canonical state and invalidates summaries of a diverged or rolled-back history, so a stale summary cannot return after a restart | Memory / P09, P18 |
| Concurrent workers or retries duplicate actions | Corrupt resources/rewards | P03.2 adds row versions, frozen scope, resource bounds, unique committed revisions and write-once outcomes; real PostgreSQL races verify one duplicate winner and stale-writer rollback. P03.3 adds atomic state/event/receipt/outbox commits, exact revision checks and rollback/duplicate race evidence. P03.5 adds fenced mutation leases and startup journal reconciliation; dispatch and worker cancellation remain later tasks; SQL writers must compare expected row versions, and application boundaries still need authorization | Backend / P03, P07 |
| Genericity becomes arbitrary execution | Unsafe/unmaintainable packs | Bounded data/expressions; supported primitives; explicit extension contract | Content + Security / P04 |
| Encounter budget misses powerful combinations | Unfair or trivial fights | Combination caps, feasibility checks, simulations, human calibration, published limitations | Rules + QA / P13, P18 |
| Adaptive generation undermines player progress | Loss of trust | Freeze mechanics at entry; prebudget reinforcements; no secret counter-scaling | Rules / P13 |
| Too many modules delay a playable core | Endless design/development | Milestone gates, no optional vector/editor/media blockers, small complete combat slice | Product / every package |
| Pack upgrade invalidates an active campaign | Broken saves/abilities | Immutable snapshots, explicit migration preview, backups, dependency validation | Content + Operations / P16 |
| Event log mistaken for a fully replayable system | Unsupported recovery claims | Define tested replay scope; maintain current-state snapshots and schema versions | Backend / P03, P16 |
| Backups omit assets/content revisions | Incomplete recovery | Integrity manifest and fresh-storage restore rehearsal; the P03.5–P03.6 tool covers the database only, retires saved generations/leases/plans and refuses unknown tables or migrations | Operations / P16, P18 |
| Remote media disappears or tracks requests | Broken presentation/privacy | Optional origins, local fallback, rights registry, no gameplay dependency | Presentation / P17 |
| Generated portraits/items drift, cross scopes or reveal secrets | Inconsistent identity or leaked hidden content | P05.3 verifies scoped static preview speaker portraits and missing-image/no-artwork reading only. Runtime assets still require stable public appearance identity, durable original assets, source/audience validation, stale-job rejection and restore checks | Presentation + QA / P17, QA-31 |
| Parallel adventures share names or stale callbacks | Cross-world content, memory or artwork mixing | P05.4 verifies stable adventure/campaign draft keys, reload/selection persistence and callback epoch/revision rejection in local previews; shared-device drafts remain origin-local and latest-write-wins across tabs. Real campaign ownership, restart/restore, managed folders and scoped threads/jobs still require full same-name two-genre isolation checks | Domain + QA / P03, P06, P16–P17, QA-33 |
| Image generation is assumed available or spends without bounds | Unusable feature or unexpected account usage | P01.6 records [managed-profile unavailability](../tools/runtime_probe/IMAGE_CAPABILITY.md), empty generation formats and pre-runtime refusal; entitlement/cost remain unverified. Future enablement needs restricted invocation/account/format proof, finite budgets, duplicate-job reconciliation and static/category fallback | Integration + Presentation / P17.6 |
| Public release includes private demo material | Privacy/rights exposure | Neutral samples, explicit rights inventory, no recursive source copy | Owner / P19 |
| Stale documentation overstates implementation | Misleading public repository | One status matrix, evidence-linked milestones, docs link/fence check in CI (P02.4; hosted run pending) | Maintainer / every milestone |
| Vulnerable frontend development tooling | Development-server exposure or local command execution | npm overrides pin transitive Vite 8.3.8 and semver 7.8.6 because Angular build 22.2.3 pins older ones with advisories; full audit and Windows/Linux build/test checks gate the override. Reassess/remove when Angular includes the fixes ([ADR 0009](adr/0009-toolchain-baseline.md)) | Frontend + Maintainer / P02.4, every dependency update |
| Pinned backend line leaves open-source support or misses a dependency security fix | Unpatched framework or migration tooling | Spring Boot 4.1 open-source support ends 31 July 2027 and its patches keep Flyway 12.4; review advisories, plan the move to a supported line, and rerun PostgreSQL integration checks for any override ([ADR 0009](adr/0009-toolchain-baseline.md)) | Backend + Maintainer / every release, before July 2027 |
| Pinned base images lag security releases or drift through untracked updates | Known vulnerabilities in shipped images or unreproducible builds | Exact tag plus index digest for every image; refresh on security releases, milestones, and release candidates with build and integration checks. On 23 October 2026 the official tag API still returned no 21.0.13 tags. Local development may use verified existing exact pins under the ADR 0009 revision; this is not security equivalence to the newer release. Refresh both images when available and require the newest published Java update before release. P02.3 integration remains open. Root and independent runtime context allowlists and real BuildKit fixture exports now protect against private-path inclusion; source-content secret review remains required ([ADR 0009](adr/0009-toolchain-baseline.md)) | Operations + Maintainer / P02.3, P02.4, every release |
| Container runtime transport, account state, or socket permissions fail on the target host | Packaged launcher cannot provide playable readiness | Pin Linux image/client combination; verify IPC, supported sign-in, isolation, restart, and clear failure; do not substitute a host process silently. P01.1 verified the IPC and its UID boundary for 0.164.0 on Docker Desktop (`linux/amd64`) without an account; sign-in, persistent account volumes, and restart remain open ([deployment gate](22-container-deployment-and-startup.md#3-runtime-integration-gate)) | Integration + Operations / P01, P02, QA-28 |

## 2. Open decisions with safe working defaults

P01.7 explicitly selects [serialized inference](../tools/runtime_probe/CONCURRENCY.md),
one active turn installation-wide. Its bounded scripted routing/cancellation
evidence does not establish live simultaneity, headroom, service priority or
quota behavior. P08.6 implements production priority, fairness, quotas and
recovery with deterministic QA-37 evidence and keeps the increase gate closed
(`max-active` above 1 fails startup); the live QA-37 part and the P01 live isolation
recheck are still open.

Research-revision risks and defaults are tracked in the focused contracts:

| Risk | Safe initial decision | Gate / evidence |
| --- | --- | --- |
| A packaged installation could not reach any saved adventure: no owner was created and no pack could be imported | **Resolved in code.** `FirstStartProvisioning` creates the owner and the sample adventure at the first start, and `compose.yaml` forwards `ENGINE_HTTP_OWNER_ID`. The library page imports packs since P16.2-E ([ADR 0067](adr/0067-an-import-is-checked-in-memory-and-confirmed-by-its-digest.md)); that part was not run | P05.6-A eighth checkpoint (observed in Chrome), P05.6, QA-35 |
| Typed words are read as another action than the player meant | Nothing happens before the player confirms a card with the action, its cost and the exact speech; the admission rules judge every proposal; the list of actions needs no model ([ADR 0093](adr/0093-typed-words-become-a-command-only-when-the-player-confirms-it.md)). How well a runtime reads English and Italian is unmeasured | P08.8, QA-05, QA-07 |
| Interpreting typed words is slow or uses up the account's limits | One task per press and at most one repair, on the slot `light`, in the same fair queue as the narration; a newer request stops the older one; the player can stop it. Waiting time and use are unmeasured | P08.8, QA-37 |
| Planning from stale or incomplete dependencies | Engine-recorded read/query sets, branch invalidation and a second fenced transactional check; baseline when precision fails | P03.6/P07.6, QA-36 |
| Background work increases latency or consumes shared quota | One durable queue, default active1, interactive reservation, bounded cancellation/reconciliation and persisted usage; no pool/provider fallback. Implemented by P08.6 with deterministic evidence; live quota behavior is unmeasured | P01.7/P08.6, QA-37 |
| Extra roles improve appearance of sophistication without quality gain | Planner/reviewer/director optional enablement; paired bilingual baseline comparison and actual waste/usage metrics. P15.6-A keeps the director and reviewer disabled, with no task kind, and the planner off by default, because no comparison was run | P14/P18.6, QA-39 |
| Italian merely translates labels while prose/voices regress | First-class EN/IT resources, direct generation, glossary/quote policies and competent human review | P04.6/P05.6, QA-35/39 |
| Voice weights/recordings have separate restrictions or consent gaps | Conditional Qwen/Kokoro selection only after exact distributable/voice inventory; XTTS-v2 excluded from default commercial-compatible path | P17.7/P19.1, QA-38 |
| RTX4070 OOM or local image/TTS contention | Hardware is unmeasured; bounded single-heavy-job admission, unload/CPU/text fallback and no mandatory speech startup | P17.7/P18.6 |
| Shared story bundles leak private data or overwrite a recipient world | Export reusable authored content/rights only; preview, hostile-archive checks and fresh local identities | P16.2, QA-41, later E05–E06 |
| Misrecognition, engine echo or duplicate audio submits unintended gameplay | Draft-only STT; explicit scoped microphone control; voice-only preview/correction/confirmation/cancel; playback suppression; same command receipts and decision legality, no out-of-turn queue | P17.8–P17.10, QA-45; disabled until qualified |
| Microphone audio or vocabulary leaks across adventures or outbound services | Ephemeral bounded local capture/recognition, no silent remote fallback, scoped generations, no raw audio in ordinary logs/backups/exports and separate diagnostic opt-in | P17.8–P17.10, QA-45 |
| Recognition latency or shared text/image/TTS load undermines hands-free play | Concrete STT backend remains open; qualify exact rights, EN/IT quality, packaging and measured resource/latency budgets; expose limitations and retain complete typed fallback | P17.8–P17.10, QA-45 |

The [competitive matrix](27-competitive-analysis-and-gaps.md) distinguishes
observed source, claims and design inferences. No upstream license or model
support statement substitutes for reviewing exact assets/dependencies at release.

These are bounded decision records, not missing core specifications. Development can use the documented defaults after the applicable milestone review.

The repository-license decision was resolved on 22 October 2026: project software and documentation use the [MIT License](../LICENSE), with the upstream notice retained in [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md). Separate adventure-pack and asset rights still require their own provenance records.

| Decision | Working default | Resolve by | Evidence / authority |
| --- | --- | --- | --- |
| Publication naming checks | AI RPG Engine selected by the owner and recorded with its derived identifiers in [ADR 0010](adr/0010-name-scope-format-licensing.md); repository `AjimuZ/ai-rpg-engine` exists (private). No trademark search has been done | P19.1, before public release | Trademark/name review and owner publication decision |
| Exact dependency patches | Resolved by [ADR 0009](adr/0009-toolchain-baseline.md) for the frontend (Angular 22.2.3, TypeScript 6.0.3, Node.js 24.22.1 LTS, npm 11.19.1); the backend, build, and database (Spring Boot 4.1.2 on Java 21, Maven 3.10.0 through Maven Wrapper 3.3.4, Flyway 12.4.0, PostgreSQL 18.6 image by digest); and the host, image, Compose, and shell baseline (Temurin 21 JDK/JRE and Node.js 24.22.1 images by digest, Docker Engine 29.0+, Compose 5.0+, Buildx, GNU Bash 4.4+). The narration runtime image and executable are pinned too: release 0.164.0 by checksum on a digest-pinned Debian 13 base (P01.1) | Resolved; refresh under the ADR 0009 policy | Official compatibility and reproducible dependency matrix |
| Codex release baseline | App-server 0.164.0 is pinned. P01.1 verified discovery without an account over stdio and over the packaged Unix socket, which uses WebSocket framing. P01.2 verifies seven scripted turns across two threads, reconnect/resume, explicit upstream settings/schema, terminal states and interruption. The separate owner-signed-in neutral output/resume check also passed. P01.3 verifies the isolation profile with fixtures; its live re-check hit the account usage limit. P01.4 verifies lifecycle/EOF/timeout/stderr/early-event behavior with synthetic and real-runtime checks. Relay loss leaves turns active until reconciled; init is required for prompt service stop. P01.5 retains neutral projected exchanges and the [compatibility matrix](../tools/runtime_probe/COMPATIBILITY.md); this remains developer proof, not production readiness | P01.6, P02, P08 and live isolation recheck | Actual container/client/account contract and isolation tests |
| Narration runtime selection | `codex` by default; `claude` selectable, one at a time, no automatic failover ([ADR 0020](adr/0020-selectable-narration-runtime.md)) | P20 | Parity fixtures and startup guards are written and not run (P20.2 to P20.4-A); the terms review for the chosen sign-in mode is not recorded |
| Claude sign-in and billing mode | The owner's own subscription sign-in through Anthropic's flow; an owner API key as the explicit alternative; not called supported until the terms review is recorded | P20.1, P20.4 | Review of Anthropic's Consumer or Commercial terms ([inputs](#terms-review-inputs-for-the-second-narration-runtime)), plus an opt-in live neutral smoke |
| Default local models for the reference host | Text: Gemma 4 12B-it QAT Q4_0 resident for all three text slots. Image: Anima Aesthetic v1.1 by the owner's decision, the model for non-commercial use only ([ADR 0062](adr/0062-anima-aesthetic-is-the-recommended-local-image-default.md)), with RealVisXL V5.0 for photorealistic pictures, NoobAI-XL 1.1, WAI-illustrious-SDXL v17.0, Pony Diffusion V6 XL and SDXL base 1.0 as alternatives. Codex remains the default narration runtime ([ADR 0021](adr/0021-inference-backends-and-model-selection.md)) | P21.1–P21.6 | Reference-host measurements, bilingual narration evaluation, license review |
| Memory upgrade for local models | The host has one 16 GB module and three free slots; no purchase is assumed | Owner | Measured memory pressure in P21; a second matching module would restore dual-channel operation |
| Model catalog maintenance | Pinned, hash-verified entries reviewed with each release; owner-added entries are unverified by definition | P21.1 | Catalog schema and review checklist |
| Supported OS list | Windows 11 x64 with Docker Desktop (WSL 2 backend, Linux containers) and Git Bash first; Bash in a WSL distribution is a candidate; other hosts and shells unclaimed ([ADR 0009](adr/0009-toolchain-baseline.md)) | P01, P02, and P19 | Platform-specific launcher, runtime, and persistence verification |
| Model IDs and effort mapping | Logical catalog-resolved profiles | P08 | Available account catalog and quality/latency evaluation |
| Content authoring syntax | Resolved by [ADR 0010](adr/0010-name-scope-format-licensing.md) as pack contract 1: UTF-8, YAML 1.2 core schema (`.yaml`, no anchors, aliases, tags, or duplicate keys), equivalent JSON (`.json`), CommonMark prose (`.md`, no front matter or rendered HTML), JSON Schema draft 2020-12, directory or `.zip` distribution | P04 implements and verifies | Parser corpus tests, diagnostics, author usability |
| Defeat policy in neutral samples | Recoverable incapacitation; no automatic permanent death. Since P22.12-D1 a pack can say how a lost fight goes on ([ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)), since P22.12-D2 also with a debt; the samples do not yet | P11 | Rules review and playtest |
| Combat numeric tuning | AI RPG Skirmish confirmed as the implementable default ([ADR 0006](adr/0006-original-combat.md)); its numbers are the provisional defaults listed in the [combat register](11-combat-system.md#17-provisional-numerical-defaults), stored as ruleset-profile data | P13 and P18.3 | Simulations, statistical checks, and human playtests; changes ship as versioned ruleset revisions |
| Renewal thresholds | Ten completed tasks; context pressure thresholds | P09 | Context measurements and continuity results |
| Asset/audio strategy | Default visual novel and complete graphic kit; stable saved portrait/item identities; bounded v1 runtime images under [ADR 0011](adr/0011-visual-novel-and-persistent-artwork.md); audio remains optional | P05, P17 | Capability, rights, privacy, identity/recovery and failure tests |
| Backup retention path/settings | Owner data directory, rolling snapshots, independent daily backups | P16 | Disk usage and successful restore |
| Semantic retrieval | Deferred | Only after measured recall failures | Structured/full-text benchmark and new dependency decision |
| Romance module in v1 | Decided by the owner on 25 December 2026: yes. Optional, off by default, adults only, with explicit consent and no explicit scenes | P22.7-D implements it | [ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md); its tests still have to run |
| How much of P22 the v1 hardening waits for | P18 waits for P22.1–P22.9; the rest may follow v1 | Owner, before P18 | [Design section 15](37-long-campaigns-and-social-play.md#15-decisions-to-record-first) |
| Visual authoring editor | Deferred beyond v1 | Separate initiative | File-contract stability and author feedback |

### Terms-review inputs for the second narration runtime

These are inputs for the owner's review (P20.1-D), not its outcome. Nobody has decided yet whether either sign-in mode is
permitted for this use. The statements come from Anthropic's
[legal and compliance page](https://code.claude.com/docs/en/legal-and-compliance), read on 25 December 2026. The page can
change; the terms it links to decide, not this summary.

| The page says | What the engine does |
| --- | --- |
| Commercial Terms cover Team, Enterprise and API users; Consumer Terms cover Free, Pro, Max and Ultra | Both modes exist, so the terms to read depend on the mode and the account |
| Running Claude Code inside a product requires agreeing to the Commercial Terms | The engine starts the client in a container on the owner's computer |
| The binary must not be modified, and no built-in authentication method may be removed, disabled or restricted | The image installs the published, pinned binary. The start guard refuses credentials of the mode that was not chosen, and key mode has no sign-in command |
| Each end user signs in with their own key or plan and is billed directly; nobody may pay for, resell or intermediate usage for them | The owner uses their own account; the project has no server and no account of its own |
| Developers of products should use API keys. They may not offer Claude.ai login in their own application, or route requests through plan credentials on behalf of their users | The subscription is one of two modes. `./start.sh --login` runs the client's own sign-in in its container |
| Developers may not collect, store or intermediate Claude.ai credentials or session tokens; sign-in must complete through Anthropic's own flow | The client keeps the sign-in in a volume that only its container mounts. No other part reads it |
| Customers may provision and manage their own API keys | The launcher asks for the key and writes it to a private file that is not encrypted |
| A user may sign in to the unmodified binary with their own subscription, also where a platform hosts it | Subscription mode is meant to be this case |
| Plan limits assume ordinary individual use, and plan sign-in is designed for ordinary use of Claude Code | The engine sends one task at a time, but it writes them, and a long session can send many |
| A product may say in plain text that it runs Claude Code, without the names or logos in its own name | The documents and the interface use plain text only |
| Restrictions can be enforced without notice | The launcher's notice links the terms and says that the owner must check them. It does not mention this |

Questions that only the owner can answer, if needed with Anthropic:

1. Does an engine that starts the client for its own owner route requests "on behalf of" a user, or is the owner simply using
   their own client?
2. Is narration that a program requests an ordinary use of the plan?
3. Does refusing the other kind of credential restrict a built-in sign-in method, or is it only a check against accidental
   billing?
4. Does publishing the engine for other people change any of these answers?

| Mode | Outcome | Date |
| --- | --- | --- |
| Subscription | Not recorded | — |
| API key | Not recorded | — |

Until an outcome is recorded for a mode, the engine calls the runtime experimental. If a mode is refused, it is documented as
disabled and the other one stays.

## 3. Scope-change procedure

A change affecting authority, persistence, content compatibility, AI provider, combat scheduler, or hosting requires an ADR update and revised acceptance/roadmap mapping. A new pack's names, artwork, ordinary items, or supported abilities do not require rewriting engine architecture.

Record why a change is needed, what current behavior demonstrates the problem, which compatibility boundaries change, migration/recovery impact, and how to verify it. Do not silently adopt a source project's superseded decision merely because an old paragraph still contains it.
