# Browser interface previews

P05.6 currently provides separate [English/Italian review builds](src/locale/README.md)
for all local preview screens, public sample text, forms, preview receipts, recovery
and accessibility, plus the campaign view's errors, statuses, receipts and fallback
notices (317 unique messages; the 77 newest Italian targets await independent review). Chronicle ICU plurals and localized
numeric meter formatting retain stable IDs and numeric protocol values. Run `npm run test:i18n` and
`npm run build:locales`, then `node tools/browser-smoke.mjs --locales` after
`npm run build`. The jar/container consumes both localized production variants;
the default unlocalized build remains available for development review.
Review Settings persists device language and safely reloads EN/IT with scoped
drafts/selections, tab reading preferences/positions and equivalent-control focus.
Reload blocks on unsaved/conflicting drafts or unresolved recovery, including
after leaving the story. Real campaign scopes reload only after their persisted
operation identities and stream cursor verify byte for byte (`src/app/campaign/`);
independent bilingual/accessibility acceptance and a browser journey on the packaged
origin remain open. Spring serves
explicit locale preview routes and selects the device preference at root; see
the [jar assembly instructions](../backend/README.md#single-origin-jar-assembly-p023).

This is a standalone Angular interface with SCSS, strict TypeScript/templates,
zoneless change detection, and no runtime calls or credentials. P05.1 provides
library, character-creation, story, sheet, inventory, journal and settings shells.
The library contains explicitly local Mosslight Trail and Silent Relay samples,
inspired by the neutral import fixtures; these are hand-authored display previews,
not registered workspaces or compiled pack projections. P05.2 binds these shells
to typed public metadata in `src/app/preview/content-metadata.ts`: terminology,
attribute/resource names and optional guide/creative-ability panel configuration.
Mosslight uses Awareness/Vigor and a Trail guide; Relay uses Logic/Charge, Crew
profile/Cargo/Mission log and Field techniques. Names are literal text; missing
labels fall back to neutral English (or a definition's stable ID). Navigation and
direct routes both respect optional module presence, including after scope changes.
This preview contract does not change the pack schema or execute pack modules;
registered pack/campaign projections remain P06. Current resource values are never
invented from definitions.

Open `/library`, `/settings`, or `/adventures/mosslight/story` (also `relay`).
P06.5 adds a "Saved adventures" panel to `/library` that reads the local
persisted library (`src/app/library/`). It uses the same-origin session cookie and
sends no credentials of its own. Cards are keyed by adventure UUID, so equal titles
stay separate. `/saved/<adventureId>?playthrough=<campaignId>` shows one adventure
and selects only playthroughs listed under it. Switching aborts earlier reads.
Malformed or foreign payloads show an explained failure instead of data. The view
is read-only, and the packaged jar serves `/saved/<uuid>` (also under `/en/` and `/it/`).
Selecting a playthrough adds `src/app/campaign/`: the authorized state (starting
situation with an explicit source-language note), operations and receipts re-queried by
identity, a resumable stream follower with bounded backoff, localized error codes and a
persistent scoped draft. Nothing is submitted; the saved cursor survives language reload.
A newer `stateRevision` on an applied message or reset makes the view re-read the state.
`campaign-isolation.spec.ts` (P06.5-B.2) serves two adventures with equal titles and names and checks that draft and
stream-cursor keys embed the adventure ID, drafts never cross, switching aborts the pending reads and a late reply, even
from a transport that ignores the abort, cannot reach the other adventure's view.
`campaign-contract.spec.ts` replays real backend replies recorded by the backend test
`CampaignInterfaceContractTest` (`contract/campaign-reload-transcript.json`, kept identical
to the backend golden file by the repository `contracts` check) through the validators and an
EN→IT→EN reload with an operation in flight; see the
[sixth checkpoint](../docs/29-localization.md#sixth-checkpoint-recorded-real-server-contract-28-october-2026).
`src/app/italian-variant.spec.ts` loads the reviewed `src/locale/messages.it.xlf` into
`$localize` before importing the application and renders every routed screen and the same
recorded replies in Italian, failing on English-only catalog text, uncatalogued English
phrases, unnamed controls or broken ARIA references
([seventh checkpoint](../docs/29-localization.md#seventh-checkpoint-the-italian-variant-rendered-with-the-reviewed-catalog-28-october-2026)).
The replay server shared by both specs is `src/app/campaign/contract/transcript-server.ts`. One answer in it is not
recorded: the artwork listing of P17.1-B postdates the transcript, so the server returns the empty listing the real route
gives a campaign without artwork instead of listing the read as unrecorded; the producer test does not record it yet. The
music listing of P17.2-D is answered the same way, with no policy and no track.
`campaign-artwork.spec.ts` (22 cases, one for the pack music listing) covers the listing parser, the hash URL lookup, the tier frames, the item icons in
the routed panels with their fallback, the credits, the scene/map/portrait/UI gallery with its thumbnails (P17.1-C), and the
identity of an item's image, frame and tier across an equip re-read and a reopened page (two cases that hold the stream
behind a gate). `tools/artwork-journey.mjs` has the phases `create`, `view` and `equip` against the packaged installation;
`view ... art` expects the bundled sample's authored sword icon and its credit line. `tools/music-journey.mjs` (P17.2-D)
runs QA-32 against the packaged installation: phase `play` (activation, playback, loop, pause/mute/volume, crossfade,
secret sentinels, playthrough switch, optional fight), phase `fail decode|source|offline`, phase `adventures [en|it]`
(both bundled samples listed, a playthrough of each created and opened, no cross-adventure read) and phase `switch` (music
across an adventure switch). `music-pack.spec.ts` covers the strict music-listing parser, the player's pack tracks and the
player's teardown, which pauses every source and stops the fade timer so no test run is kept alive.
P05.5 adds `/interface-kit`, linked from Settings, for the shared original MIT
SVG/CSS theme: control states, 20 icons, bounded numeric meters, progress,
dialogue/portrait/item frames, empty slots and independent sample item artwork.
Navigation/story controls, sheet placeholders and inventory use these primitives.
The [public source inventory](public/ui/README.md) and full MIT notice ship with
the build; no external asset/font dependencies or raster generation are used.
Review-page values/art are explicitly examples, never campaign data. Persistent
help disclosure provides keyboard/touch access without hover-only tooltips.

Each adventure has `create`, `story`, `sheet`, `inventory` and `journal` routes;
`guide` and `creative` render only when their public configuration is present.
Unknown adventure IDs show an unavailable screen. Creation validates a 1–60
character trimmed name and previews it without saving. Changing adventures clears
both the form and unsaved summary, including when returning to an earlier preview.
Sheet/inventory/journal
show explicit unconnected states, never invented authoritative statistics.
New adventure, pack import, campaign creation and Send are disabled until their
services exist. There is no playable campaign or continue-saved-game claim.

The default story uses separate original [vector scene assets](public/scenes/README.md)
and attributed public sample passages. Continue reveals only supplied text;
Chronicle shows already revealed passages. Reading positions remain independent
per sample in validated tab storage. Settings adjusts story text from 15–24 px;
reload restores the supported layout, size and known passage indexes. Storage
failures retain the in-memory view with a Settings notice and block language reload.
Separate review variants cover English and Italian with safe persisted language
reload in both the review harness and packaged locale variants. These samples have no operation or
stream cursor; real campaign contexts reload only after their operation/cursor record verifies.
These samples carry no presentation cues; a saved playthrough shows the cues it receives as text with opt-in
line audio (P05.7, [docs/13](../docs/13-api-and-ui.md)). No submitted player dialogue is fabricated.

P05.3 adds a Settings layout choice: default scene-led visual novel or a narrow
text-focused column with a live scene description and no artwork requests.
Original [speaker portraits](public/portraits/README.md) resolve by scoped public
identity and retain live names/roles on failure. Chronicle lists revealed text
with attribution; text-size preferences apply to both current text and history.
Native keyboard controls keep visible focus, transferring it to the dialogue
when the last available passage disables Continue. No global shortcuts or motion
are used. Acceptance passes all 18 frontend tests, typecheck, production build
(325.63 kB), and audit (zero vulnerabilities). Chrome 155 checks Enter/Space,
final-passage focus/Tab, portrait/scene failures, text mode without artwork loads,
24px text at 320px and landscape sizes, and reduced-motion operation. Desktop,
mobile and text-mobile screenshots were visually reviewed. All 22 repository
tests pass. This is local reading acceptance; full QA-29 input/reconnect behavior
and an assistive-technology audit remain pending.

P05.4 adds an editable composer with up to three typed contextual quick replies.
Selecting requires an empty draft; explicit Clear draft permits replacement.
Selecting, editing, dismissing and pressing Enter in the textarea never submit,
advance reading or mutate a world. Dismissal restores focus to the composer.
The separate `StoryInputState` service guards adventure/campaign IDs, callback
epochs and monotonic canonical/presentation revisions; stale/duplicate deliveries
cannot overwrite context or drafts. Reading changes only presentation context.

Unsent text (4,000 UTF-16 code units) and selection offsets persist in versioned
same-origin localStorage, keyed by adventure/campaign ID. Samples use the reserved
`local-preview` campaign ID. Reload/navigation restores drafts; reading/layout
preferences remain tab-lifetime. Storage denial/quota/corruption shows a visible
fallback and preserves current edits in memory. Clear draft saves an empty value.
This device-local convenience has no cross-tab merge, backup or encryption claim;
latest device write wins. It stores no operations, credentials or hidden state.

Specific loading, offline/reconnect, refresh error, stale, clarification,
cancelled, narration-pending and restore-required states preserve last context
and editing. Browser online is only a hint and never enables Send/retry or replays
text. Campaign operation status/idempotency wiring belongs to P06/P07. P05.6
retains bilingual language switching and complete reload/reading-cursor acceptance.
Full QA-29/33/35 and assistive-technology review remain pending.

Use Node.js 24.22.1 and npm 11.19.1 from [ADR 0009](../docs/adr/0009-toolchain-baseline.md).

From `frontend/`:

```sh
npm ci
npm run typecheck
npm test
npm run build
npm start
```

The development server binds to `127.0.0.1:4200`. The default test command runs once
using Angular's Vitest builder and jsdom; it needs no browser or account.
The production output is `dist/engine-ui/browser/`. The backend's opt-in
[`packaged-ui` profile](../backend/README.md#single-origin-jar-assembly-p023)
embeds this output and the adjacent extracted license notices in one executable
jar; engine container integration remains P02.3.
No lint target exists; CI runs `npm ci`, `typecheck`, `test`, `build` and `npm audit` ([workflow](../.github/workflows/ci.yml)).

After building, run `node tools/browser-smoke.mjs` for a production-browser smoke
check. It uses installed Chrome on Windows by default; set `BROWSER_PATH` to an
installed Chromium executable elsewhere. No browser download or owner profile is
used. An ephemeral loopback server and fresh profile are stopped/removed on exit;
desktop/mobile screenshots stay under ignored `.local/scratch/`. The check covers
navigation, keyboard Continue, chronicle, character preview, reading settings and
unknown identities, and rejects page exceptions and nonlocal/action requests.
The P05.1 acceptance run passed all 11 tests, typecheck, build and audit, plus this
smoke check in Chrome 155.0.8059.85 at 1440×1100 and 390×844; screenshots were
visually reviewed. These checks do not establish full QA-29/30/35 acceptance.

P05.2 passes 15 tests, typecheck, production build and audit (zero vulnerabilities).
The browser smoke now also checks metadata terminology/resources, configured panels
and disabled direct routes, including responsive navigation at the same sizes;
all three screenshots were visually reviewed. Tests cover empty metadata, literal
markup, blank-label fallbacks and scope changes without fabricated resource values.
Repository tests pass 22/22 and all four policy scans report zero findings.

P05.4 passes 26 tests, strict typecheck/build and a zero-vulnerability audit.
Chrome desktop/mobile also checks keyboard suggestion editing/dismissal, native
multiline input, draft/selection reload, adventure isolation, offline/reconnecting
states and explicit clear, with no page exceptions or nonlocal/action requests.
The mobile composer screenshot was visually reviewed. All 22 repository tests
pass; campaign submission/reconciliation and full accessibility acceptance remain
later gates.

Vite is overridden to 8.3.8 and semver to 7.8.6 to fix the advisories in the versions
Angular build 22.2.3 depends on, while preserving that Angular version; see ADR 0009.

All direct dependencies are exact pins and the npm lockfile is committed. Install
scripts are enabled for the reviewed build dependencies (including esbuild's native
binary validation); use `npm ci` only with the reviewed lockfile. npm 11.19.1 reports uncovered scripts in `@parcel/watcher`, `esbuild`, `lmdb`,
and `msgpackr-extract`; this workspace retains the default execution policy and
does not add a broad `allowScripts` grant. No blanket
`--ignore-scripts` policy is claimed. Review lockfile and lifecycle-script changes
when upgrading; optional platform binaries must remain in the lockfile for Windows
and Linux builds. No test-library helper images or browser downloads are used.
