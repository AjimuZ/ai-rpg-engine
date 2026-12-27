# Compile-time localization resources

P05.6 now reviews 218 unique semantic messages across all local preview screens,
public sample metadata/passages/suggestions, neutral terminology, validation,
unsaved preview receipts, recovery states, graphic kit and accessibility text.
Chronicle ICU plurals cover zero/one/many; numeric meters format using the compiled
locale while their numeric ARIA values stay locale-independent. Proper adventure
titles, source icon identifiers, asset paths and user-authored drafts stay literal.
English templates and
`$localize` calls are authoritative; `messages.it.xlf` retains their exact source
alongside reviewed Italian targets. Review preserves meaning, units, identifiers,
proper names and legal attribution. This is resource review, not an independent
human bilingual playtest or screen-reader qualification.

From `frontend/`, run `npm run test:i18n` and `npm run build:locales`.
The latter extracts fresh English into ignored `.angular/i18n/messages.en.xlf`,
checks exact source/target ID parity, stale source text, empty targets, duplicate
IDs and named-placeholder occurrence counts, then compiles EN/IT variants with
missing/duplicate translations configured as errors. Placeholder order may change
to support Italian word order. Keep mixed-content whitespace unchanged; XML
pretty-printers can alter the source text beside a leading placeholder.
Checker fixtures also reject source whitespace drift, including added line breaks.

Use descriptive IDs such as `settings.textSize`. When changing English, update
its reviewed Italian source and target in the same change. Do not copy fresh
English over the catalog without reviewing the translations. Parser warnings
fail the check. Tests use Angular's pinned parser rather than a second XML
implementation or a new dependency.

Review output is `dist/engine-ui-localized/browser/{en,it}/`, with localized
document languages and base paths. The backend `packaged-ui` profile and engine
image consume these variants; `npm run build` remains the unlocalized development
preview. `node tools/browser-smoke.mjs
--locales` checks both review variants as well as the original English journeys;
it requires both builds. The test server exposes known preview routes only,
compares actual HTTP resource hashes and checks missing-resource 404s. It does
not establish Spring routing on its own. Add `--packaged-origin=http://127.0.0.1:PORT`
to run the bilingual journeys against an owned packaged fixture, including root
preference, unsupported/denied storage, direct locale links and query/hash preservation.
The packaging fixture runs this with `PACKAGING_BROWSER=1`; only loopback HTTP
origins are accepted and each browser uses a fresh temporary profile.

Review Settings offers English/Italian language selection. The preference is saved
as `engine.ui-locale.v1` on the device; draft bytes/selection remain under their
existing stable scope keys. `engine.preview-reading.v1` in tab storage restores
validated preferences and known passage positions. A one-use tab focus marker
returns keyboard focus to the equivalent language selector. Literal drafts are
never translated/submitted. All edited or restored nonempty drafts are checked
for storage loss/conflicting writes; unresolved recovery survives detachment and
blocks reload. Previous projection callbacks and reply references are invalidated
before navigation. Denied storage and unsupported saved locale values have
reviewed notices. The unlocalized default build explains this review-only scope.

Browser checks perform native keyboard EN→IT→EN reloads with two independent
draft scopes, selection, reading layout/size/positions, focus, unsupported locale
and storage denial. Unit tests additionally reject corrupt snapshots, pending
recovery, real campaign contexts, conflicting writes and obsolete callbacks.
The campaign view (`src/app/campaign/`) adds 77 messages with `campaign.*` IDs:
error codes (a closed table; unknown codes use one generic sentence), operation
statuses, receipt lines with named placeholders (`path`, `kind`, `resource`, `before`,
`after`, ...), narration and stream-reset reasons, command labels and the source-language
fallback notice. Numbers are formatted for the compiled locale only; resource keys and
destinations stay literal identifiers. The Settings → Models panel (`src/app/models/`, P21.3-D) adds 82 `models.*` messages, so
`npm run check:i18n` now reports 515 messages; backend and model names stay literal and the refusal table in `models-messages.ts`
is checked against the backend codes by `python tools/repository_checks/checks.py localization`. Those 82 targets had one author pass
and no independent review, and they are not yet in the review kit table. The [review kit](../../../docs/36-italian-and-screen-reader-review-kit.md)
lists every Italian target with its English source for the independent review and holds the screen-reader script; its
first-pass fixes are by the same author line and are not independent.
The saved-adventure playthrough creation screen (`src/app/library/playthrough-creation.ts`, P14.1-C) adds 22 messages
(`newPlaythrough.*` and `saved.newPlaythrough`), so the catalog now holds 736 units. Those targets had one author pass,
no independent review, and they are not yet in the review kit table either.
The combat panel's initiative roll (P14.1-A.2) adds two more (`combat.rollOption` and `combat.rollBinds`), so the catalog
now holds 738 units, with the same single author pass and no independent review.
The item art credits (P17.1-B) add two more (`campaign.panels.credits` and `campaign.panels.noCredits`), so the catalog now
holds 740 units, with the same single author pass and no independent review.
The artwork gallery of the playthrough panels (P17.1-C) adds five (`campaign.panels.gallery` and the four category names
`campaign.panels.galleryScene`, `galleryMap`, `galleryPortrait` and `galleryUi`), so the catalog now holds 745 units, with the
same single author pass and no independent review.
The optional music panel (`src/app/music/`, P17.2-B) adds 24 `music.*` messages and P17.2-C 7 more (effects volume, notices,
changes, rights date and the credits of the visit), so the catalog now holds 776 units, with the
same single author pass and no independent review; the credit data of the reviewed tracks is shown verbatim and marked `lang="en"`.
The reading tokens and read-back of the story screen (P17.3-A) add nine more (`settings.spacing*`, `settings.measure*` and
`story.previously`), so the catalog now holds 785 units, with the same single author pass and no independent review.
The runtime artwork section of the playthrough screen (P17.6-C) adds 29 `campaign.artwork.*` messages, so the catalog now
holds 820 units, with the same single author pass and no independent review.
The readiness reasons of P21.3-F.2 add five `models.probe.code.*` messages and reword `settings.noRuntime`, so the catalog
then held 825 units (`italian-variant.spec.ts` pins the count), with the same single author pass and no independent review.
The advice section of Settings → Models (P21.3-F.5) adds 45 `models.advice.*` messages, so the catalog then held 870 units,
with the same single author pass and no independent review.
The keys, call limits and live test of hosted models (P21.3-E.7) add 47 `models.*` messages and 8 `campaign.artwork.failed*`
messages, so the catalog then held 925 units, with the same single author pass and no independent review.
The refusal of an advancement choice (P13.6-D) adds one `campaign.error.*` message, so the catalog then held 926 units, with
the same single author pass and no independent review.
The refusal of a loot claim (P13.6-E) adds one more, which made 927 units, again with a single author pass.
The two sentences on the style of an image model (P21.5-H) make 929.
The downloads section of Settings → Models (P21.3-F.11) adds 48 `models.*` messages and rewords `models.advice.installed.no`, so
the catalog then held 977 units, with a single author pass and no independent review.
The adventure files of the library page (P16.2-E) add 68 `library.*` and `saved.*` messages and remove `library.new`,
`library.packUnavailable` and `library.import`, so the catalog then held 1042 units, again with one author pass only.
The Runtime section of Settings (P20.3-D) adds 28 `runtime.*` messages and removes `settings.noRuntime`, so the catalog then held
1069 units. Their targets had one author pass and no independent review.
The notices of combat assistance (P12.3-B.3) add three `campaign.receipt.tactic*` messages and `combat.othersActing`, so the
catalog then held 1073 units, again with one author pass only.
The help section of a playthrough (P15.3-B.4) adds 18 `campaign.guide.*` messages, the prepared fight (P13.2-C.7) nine
`combat.plan*` messages and the generated combat replies (P12.4-C.2) five `combat.*` messages, so the catalog then held 1105 units,
with a single author pass and no independent review.
Growth and items left behind (P13.6-G) add 31 `growth.*` messages, two `campaign.command.*` and six `campaign.receipt.*`, so the
catalog then held 1144 units, again with one author pass only.
The phases P15.7, P08.8-C, P14.5-B and P22 were written beside the steps above and joined to them on 25 December 2026, so the
counts of the next lines leave those steps out: `newPlaythrough.contentUnsupported` (P15.7-A) made 926, under the same terms.
The actions list of the playthrough screen (P08.8-C) adds 42 `campaign.actions.*` messages and `campaign.command.rest`, and rewords
`campaign.view.composerHelp`, which made 969 units, with the same single author pass and no independent review.
The questions one can ask (P22.5-A) add `campaign.actions.askTitle` and `campaign.actions.ask`, and who told a statement adds
`campaign.panels.toldBy` and `campaign.panels.heardFrom`, which made 990 units, under the same terms.
Promises, lives, bonds and the book (P22.5-C to P22.9) made 1088. The joined catalog then held 1307 units, each with a single
author pass and no independent review.
The shops (P17.1-D.5) add 21 `shop.*` messages, `campaign.resume.lookForShops`, two `campaign.command.*` and five
`campaign.receipt.*`, which made 1336 units, under the same terms.
Interpreted words (P08.8-E) add `campaign.error.interpretationUnknown`, which made 1337 units.
The interpretation of a draft (P08.8-F) adds 20 `campaign.intent.*` messages, which made 1357 units. The people, statements, factions and
recipes of the in-game book (P22.9-B) add 49 `campaign.book.*` messages, which made 1406 units. Its marks and notes (P22.9-C) add 16
`campaign.book.*` and two `campaign.error.*` messages, which made 1424 units. Romance (P22.7-D) adds 19 `campaign.romance.*`, ten `campaign.actions.*`,
two `campaign.command.*` and one `campaign.error.*` message, which made 1456 units. What is coming in the panels (P22.10-B) adds six
`campaign.panels.*` messages, which made 1462 units. Activities (P22.10-C) add eight `campaign.actions.*`, two `campaign.error.*` and one
`campaign.command.*` message, which made 1473 units. Meetings (P22.10-D) add seven `campaign.actions.*`, three `campaign.panels.*`, one
`campaign.error.*` and one `campaign.command.*` message, which made 1485 units. A meeting that has already
begun (review of P22.10) adds one `campaign.panels.*` message, which made 1486 units. Authored moments (P22.11-A) add one `campaign.error.*`
and one `campaign.panels.*` message, which made 1488 units. The page of a moment (P22.11-B) adds three `campaign.actions.*` and one
`campaign.command.*` message, which made 1492 units. Its review removed `campaign.view.noSituation`, which said that no decision was waiting
also while a moment waited, which made 1491 units. Endings in the in-game book (P22.11-C) add three `campaign.book.*` messages, which made
1494 units. Attempts (P22.12-A) add seven `campaign.actions.*`, five `campaign.difficulty.*` and three `campaign.receipt.*` messages, which
made 1509 units. Contests with a person (P22.12-B) add eleven `campaign.actions.*`, four `campaign.receipt.*` and one each of
`campaign.command.*`, `campaign.error.*` and `campaign.panels.*`, which made 1527 units. Investigations (P22.12-C) add two `campaign.actions.*` and
one `campaign.panels.*` message, which made 1530 units. What a defeat puts at stake (P22.12-D) adds five `combat.*` and one
`campaign.receipt.*` message, which made 1536 units. What is owed after a defeat (P22.12-D2) adds two `combat.*`, three `campaign.actions.*` and
one `campaign.panels.*` message, which made 1542 units. The turning points in the in-game book (P22.13-A) add two `campaign.book.*` messages,
which made 1544 units. The story memory (P22.13-D) adds eight `campaign.memory.*` and one `campaign.error.*` message, so the catalog now holds
1553 units, under the same terms.
P14.5-B rewords `saved.readOnly` again without adding a unit. Its new target had one author pass and no independent review,
so the review of 28 October 2026 described below does not cover it.
The Italian targets of those 77 messages (plus the
reworded `saved.readOnly`) had one author review pass on 28 October 2026, which corrected
11 targets (ambiguous `Ricevuta`, identical sentences for two narration reasons, `tempo di
gioco` for world time, `Estrazione` for a die roll, mixed verb/noun command labels and four
less idiomatic sentences). They have **not** had independent human review. `python tools/repository_checks/checks.py localization` fails when a backend
campaign error code has no message. Language reload of a real campaign scope requires
a verified `engine.campaign-sync.v1` record (cursor and operation identities, no text).
No browser journey was run for these screens; full QA-35 and independent
bilingual/screen-reader acceptance remain open.

`npm test` includes `src/app/italian-variant.spec.ts`, which imports this catalog as text,
loads its targets with `loadTranslations` before any application module is evaluated and
renders the routed screens and recorded real campaign replies in Italian. It fails when an
English-only catalog string, an uncatalogued English phrase, an unnamed control or a broken
ARIA reference appears in the Italian render, so a new template string without `i18n` or a
target that silently falls back to English is caught without a browser. A template keeps the
texts it was first created with, so `angular.json` runs every spec file with modules of its
own (`isolate`); without that, whichever spec came first decided the language of the others. Its serializer
mirrors Angular's parser for `ph`, `pc` and ICU text; adding another inline element to the
catalog makes it throw until the serializer is extended. After compiling, `build:locales`
runs `tools/localize-index.mjs`, which writes the reviewed `shell.brand` message into each
variant's `<title>` (Angular does not translate `index.html`); `npm run test:i18n` covers it.
The same spec also pins the two first-pass fixes (the overdue text with its space before the
clock placeholder, and the typographic apostrophe in the four audio-cue texts), because the
parity check and the render checks pass with or without them.
