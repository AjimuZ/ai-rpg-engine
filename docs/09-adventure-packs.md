# Adventure Pack Specification


P06.1 adds an atomic snapshot consumer for creation: it loads only a
sealed revision in the selected adventure, verifies the byte inventory hash and
current ruleset contract, and recompiles it inside the creation transaction.
Player allocations cannot supply grants. Creation reloads the transitive dependency
closure using exact adventure-scoped ID/version/hash pins, verifies every sealed
inventory and ruleset, and recompiles each pack. No filesystem or network is read.
The closure permits at most 32 revisions, traversal depth 16 (root depth zero),
and 250 MiB of stored file bytes in total. Cycles and different versions of the
same pack ID fail closed; `pack#definition` references cannot distinguish versions.
These are campaign loading limits; registration can admit a larger dependency graph.

Creation references are resolved relative to their declaring pack and only its
direct declared dependencies. An external creation profile uses its own attribute
and resource rules; rules from unrelated packs are never merged. Persisted IDs and
custom skill allocation keys keep root-local IDs bare and qualify all other IDs
as `pack#definition`. Preset skills and starting grants receive the same canonical
identities. Actual dependency skill/stack caps are checked at creation, even when
registration validated only export metadata. The immutable root manifest and its
transitive sealed manifests pin the closure; no mutable dependency index is saved.
Preset skill maps accept the same typed qualified references as skill allowlists;
attribute/property map keys remain local identifiers. With export metadata alone,
the compiler checks external preset ranks against the global cap of ten; creation
then enforces each dependency skill's actual maximum before committing any state.

P06.3 consumes the existing required `entrypoint.situation` as the public starting
presentation. It resolves the fixed `$pack` `/entrypoint/situation` text key in the
campaign's narrative locale, with explicit source-language fallback. Only the
root's pinned sealed snapshot supplies prose, including when creation mechanics
come from a dependency. No new manifest fields, optional prologue, guide, quest
or hardcoded choice list are required. A versioned pending marker preserves the
waiting-for-input state across restart without copying privileged pack content.

## 1. Purpose and contract status

An adventure pack is a versioned set of declarative files describing playable content and supported rules configuration. It is not a script that can command the host computer. P04.1–P04.4 implement parsing, semantic compilation, protected directory/ZIP staging and immutable registration through internal Java APIs. Only `PackRegistry` admits staged bytes as a sealed `ContentRevision`; `ParsedPack` and `CompiledPack` alone do not establish admission. P04.5 adds two standalone neutral genre fixtures and import checks; P04.6 adds optional validated EN/IT text catalogs, policies and source-fallback reports. Import UI/endpoints and playable campaigns remain later work. The concrete file syntax of pack contract 1 (`schemaVersion: 1`) is fixed by [ADR 0010](adr/0010-name-scope-format-licensing.md#decision-initial-pack-file-format-pack-contract-1). It covers UTF-8 encoding, YAML 1.2 core-schema `.yaml` files without anchors, aliases, tags, or duplicate keys, `.json` as an equivalent, CommonMark `.md` prose without front matter or rendered HTML, and directory or `.zip` distribution.

The engine must not need a fixed plot. A minimal pack supplies world principles, a starting location/situation, character creation, a ruleset, and generation boundaries. Quests, endings, a prologue, companions, and a guide are optional.

## 2. Proposed file tree

```text
my-adventure/
  adventure.yaml
  world/
    overview.md
    locations.yaml
    factions.yaml
    timeline.yaml
    secrets.yaml
  characters/
    creation.yaml
    npcs.yaml
  gameplay/
    items.yaml
    abilities.yaml
    conditions.yaml
    progression.yaml
    encounters.yaml
    quests.yaml
  narrative/
    style.md
    generation.yaml
    anchors.yaml
  presentation/
    theme.yaml
    assets.yaml
    audio.yaml
  extensions/
    guide.yaml
    creative-abilities.yaml
  assets/
  LICENSE.md
  CREDITS.md
```

Only `adventure.yaml` and the files it requires are mandatory. Files can be split into subdirectories through explicit manifest references. There is no unrestricted include, script loader, or recursive remote fetch.

## 3. Manifest fields

| Field | Required | Meaning |
| --- | --- | --- |
| `schemaVersion` | Yes | Version of the pack contract |
| `id` | Yes | Stable namespaced pack identifier |
| `version` | Yes | Semantic content release version |
| `title`, `summary` | Yes | Display information |
| `authors` | Yes | Credited people/organizations, without required personal contact details |
| `license` | Yes for distributable packs | SPDX identifier or explicit license-file reference |
| `engineCompatibility` | Yes | Supported engine version range |
| `ruleset` | Yes | Supported ruleset ID, version range, selected policy profile |
| `contentLocale` | Yes | Language tag for story content |
| `narrativeMode` | Yes | Authored, emergent, or hybrid |
| `entrypoint` | Yes | Starting situation/location and creation profile reference |
| `files` | Yes | Explicit content file references and categories |
| `modules` | Yes | Enabled supported modules and configuration references |
| `generationPolicy` | Yes | Allowed content categories, budgets, canon constraints |
| `presentationProfile` | No | Theme, panels, scene/map/audio behavior |
| `presentation` | No | One listed `presentation` file declaring public scene, line and asset references and per-actor poses and expressions ([section 3.3](#33-presentation-declaration)) |
| `contentGuidance` | No | Tone, themes, exclusions, audience guidance |
| `dependencies` | No | Locally installed, explicitly versioned content packages |
| `provenance` | No | Source/authoring information and inherited material |

The parser produces a deeply immutable JSON-shaped manifest and a content digest covering the root manifest and every explicitly listed file, including asset bytes, in sorted relative-path order. Import timestamps and installation paths are metadata outside that digest. A changed byte in the distributed pack produces a different digest even if the author forgot to bump its version; registration reports `HASH_CONFLICT` with both hashes. YAML/JSON equivalence means the same schema and values, not the same raw-byte digest.

### 3.1 Concrete manifest shape

The bundled [manifest schema](../backend/src/main/resources/pack-contract/1/manifest.schema.json)
is JSON Schema draft 2020-12. Unknown fields are errors, including inside nested
manifest records. This stage requires a nonempty license declaration for every
pack; P04.4 preserves that declaration but does not verify SPDX identifiers,
license-file contents or redistribution rights. Per-asset provenance and export
rights review remain part of the later asset/editor/export workflows. Version is a
SemVer release label. Engine/ruleset range strings and policy/module IDs are
structurally required; support and compatibility are checked by the compiler.
`contentLocale` retains its authored language tag; this stage checks its lexical
shape without mapping it to a player language or claiming locale coverage.
Compilation and registration accept supported source locales (`en`, `it`). P04.6
validates optional text overlays, glossary/quote policies and coverage separately
from the language-independent mechanical definitions.

```yaml
schemaVersion: 1
id: example:harbor
version: 1.0.0
title: Harbor
summary: A quiet harbor.
authors: [Example Authors]
license: MIT
engineCompatibility: '>=0.1.0 <1.0.0'
ruleset: {id: skirmish, version: '>=1.0.0 <2.0.0', policyProfile: standard}
contentLocale: en
narrativeMode: emergent
entrypoint: {situation: arrival, location: harbor, creationProfile: visitor}
files:
  - {path: world.yaml, category: locations}
  - {path: generation.json, category: generationPolicy}
modules: []
generationPolicy: generation.json
```

This illustrates manifest syntax, not a complete playable fixture. `files` is an
array of unique `{path, category}` records. The root is exactly one of
`adventure.yaml`/`adventure.json`, excluded from `files`. Every other supplied file
must be listed; hidden/unreferenced extra bytes are rejected. Logical paths use
portable ASCII names, `/`, at most 240 characters, and no empty, `.` or `..`
segments. Absolute paths, backslashes and case collisions fail. Filesystem
containment, reparse points, Windows reserved names, ZIP handling and media
type/size checks run in P04.4 staging/registration; this parser API receives bytes
and opens no paths.

Categories `lore`, `narrativeStyle`, `license`, `credits` require `.md`;
`asset` holds opaque binary bytes. Structured `.yaml`/`.json` categories are
`locations`, `factions`, `timeline`, `secrets`, `creation`, `npcs`, `items`,
`skills`, `abilities`, `conditions`, `progression`, `encounters`, `quests`,
`rules`, `generationPolicy`, `anchors`, `theme`, `assetCatalog`, `audio`, `guide`,
`creativeAbilities`, and the optional `presentation` ([3.3](#33-presentation-declaration)).
Category never comes from a filename guess.
`generationPolicy` names a listed file of that category; optional
`presentationProfile` names a listed `theme`. Modules are `{id, configuration?}`
records with unique IDs and optional listed structured-file paths. Dependencies
are `{id, version, hash}` records, where `hash` is lowercase hexadecimal SHA-256;
resolution/conflicts remain later compiler work. `contentGuidance` accepts
`tone`, `themes`, `exclusions`, `audience`; `provenance` accepts `source`, `notice`.
P04.6 adds structured `localization` and `textResources` categories. Optional
`localizations: {en: [path], it: [path]}` binds unique listed overlay files; optional
`textResources: path` binds one listed source-resource file. Unbound text files,
unsupported locales and reused overlay paths fail. See the exact
[localization contract](29-localization.md#4-pack-localization-contract).
P05.7-B.1.2.1 adds the structured `presentation` category and the optional manifest field
`presentation: path` (see [3.3](#33-presentation-declaration)).

The [definition-envelope schema](../backend/src/main/resources/pack-contract/1/definitions.schema.json)
publishes `{schemaVersion: 1, definitions: [{id, kind, data}]}`. It checks only
the envelope; `data` intentionally remains an object awaiting category-specific
P04.2–P04.3 schemas. Passing this schema cannot validate mechanics, visibility,
references or author constraints and cannot authorize registration.
The parser applies it to `locations`, `factions`, `creation`, `npcs`, `items`,
`skills`, `abilities`, `conditions`, `progression`, `encounters`, `quests`,
`rules`, `anchors`. Other structured categories currently require an object
root and safe parsing; their category-specific semantics are still unavailable.
Whole-value schema patterns require the actual end of input, including rejection
of a final line terminator in identifiers, versions, locales, paths and hashes.
They use an ECMAScript-compatible negative any-character assertion because `$`
alone can match before a final newline.

### 3.2 Normalized hash protocol

Pack raw protocol 1 computes SHA-256 over the UTF-8 domain
`rpgengine.pack.raw.v1` followed by one NUL byte, then a four-byte unsigned
big-endian file count. For each ASCII relative path in ascending ordinal order,
append its four-byte big-endian UTF-8 byte length, its UTF-8 bytes, the eight-byte
big-endian raw file byte length, and the 32 raw SHA-256 digest bytes of that file.
The root manifest participates exactly like other files. The result and per-file
digests use lowercase hexadecimal. No JSON reserialization, whitespace/comment,
Unicode, BOM or line-ending normalization occurs. Identical inventories have
identical hashes regardless of caller map order or host root; renamed files,
changed comments, assets, LF/CRLF or YAML/JSON source representations change them.
The immutable output does not expose caller-owned byte arrays. Future revisions
must preserve this framing or introduce an explicit new digest protocol.

### 3.3 Presentation declaration

Implemented in P05.7-B.1.2.1. A pack may name one listed file of category `presentation` with the
manifest field `presentation: path`. The category is new and additive: a pack without the field and
file compiles to the same definitions, policies and file hashes as before and receives an empty
declaration (`PackPresentation.NONE`). A `presentation` file that the manifest does not name, or a
second one, is a `FILE_REFERENCE` error.

```json
{
  "schemaVersion": 1,
  "assets": ["harbor-backdrop", "greeting-voice"],
  "scenes": [{"id": "harbor-dawn", "backdrop": "harbor-backdrop"}, {"id": "market-day"}],
  "lines": [{"id": "greeting.01", "audio": "greeting-voice"}, {"id": "farewell"}],
  "actors": [{"actor": "keeper", "poses": ["idle", "wave"], "expressions": ["calm", "smile"]}]
}
```

Every key but `schemaVersion` is optional, and unknown keys are errors.

- A reference (`assets` entries, scene and line `id`, `backdrop`, `audio`, poses, expressions) must
  match `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`, the same pattern as a runtime presentation event. A URL, path,
  markup, whitespace, an empty value or more than 64 characters is a `SCHEMA` error.
- Each of `assets`, `scenes`, `lines`, `actors`, and each actor's `poses` and `expressions`, holds at most
  256 entries (`PublicPresentationScope.MAX_ENTRIES`). References are unique within their list
  (`DUPLICATE`).
- `backdrop` and `audio` are optional and must name an entry of `assets`; any other value is an
  undeclared asset and is `REFERENCE_UNKNOWN`. Asset references are opaque names: this stage does not
  bind them to `asset` files or check that a file exists.
- `actor` must be the ID of an `npc` definition of this pack, at most once (`REFERENCE_UNKNOWN`,
  `DUPLICATE`). Dependency packs declare their own actors.
- A diagnostic carries the file, line, column and pointer (an array index, never the value) and a fixed
  message; it never repeats the rejected value.

**Artwork bindings (P17.1-C).** An optional `artwork` list (at most 256 entries) binds authored images to what they
depict: `{"category": "item", "subject": "sword", "file": "assets/sword.png", "credit": "..."}`. `category` is `scene`,
`map`, `portrait`, `item` or `ui`; `subject` is a reference of the pattern above and must be the ID of an `item` definition
(category `item`), of an `npc` definition (`portrait`) or of a scene declared in the same file (`scene`), while `map` and
`ui` subjects are free references; `file` must be a manifest file of category `asset` (`FILE_REFERENCE` otherwise);
`credit` is 1 to 200 characters without control characters and not blank; one binding per category and subject
(`DUPLICATE`). Diagnostics are located and never repeat the value. The bundled sample's `presentation.json` is a working
example. The `assets` list above stays opaque names; bindings name files directly. The asset registry lists the bindings
with a campaign's artwork ([docs/23](23-presentation-assets.md#4-bounded-generation-during-play)). A binding, like a
music track, is public from the start of every campaign on the revision. Since P17.5-C only bound files and track files are
served at all, so an `asset` file kept for a later reveal stays private until a later pack version binds it; never bind a spoiler.

**Music policy and tracks (P17.2-D).** An optional `music` object declares the pack's mood policy and its own credited
recordings ([ADR 0054](adr/0054-packs-declare-a-closed-mood-policy-and-their-own-credited-tracks.md)):
`{"moods": {"offered": "tension", "fight": "tension"}, "tracks": [{"id", "mood", "file", "title", "creator", "license",
"source", "notices", "modifications"}]}`. `moods` keys must be among the closed public states `quiet`, `offered`, `fight`,
`won`, `lost` and `settled` (any other key is an unknown field), and values among the moods `exploration`, `dialogue`,
`rest`, `tension`, `combat`, `victory`, `defeat`; an undeclared state keeps the client default. A track's `file` must be a
manifest file of category `asset` with an `.ogg`, `.mp3` or `.wav` extension (`FILE_REFERENCE`), its `mood` one of the
moods, at most one track per mood (`DUPLICATE`, so at most seven tracks), its `license` one of `CC0-1.0`, `CC-BY-3.0`,
`CC-BY-4.0` or `MIT`, and every credit text 1 to 200 characters without control characters. `source` is plain text, never a
URL to fetch. Unknown keys are refused, and diagnostics are located and never repeat the value. The policy is part of the
sealed revision, so a campaign keeps its pinned pack's policy. `GET /api/v1/campaigns/{campaignId}/music` delivers it
([docs/13](13-api-and-ui.md)), and the `presentation.json` of each bundled sample (`sample-adventure/` and, since
[ADR 0055](adr/0055-first-start-seals-two-neutral-sample-adventures.md), `sample-adventure-2/`) is a working example with
two original WAV loops made by `node tools/sample-music/make-sample-music.mjs`.

**Image generation policy (P17.6-D).** An optional `imageGeneration` object says per category whether runtime image jobs
may generate missing art for the pack ([ADR 0056](adr/0056-runtime-image-jobs-are-durable-rows-reviewed-before-storage.md)):
`{"scene": "bounded", "portrait": "catalogOnly", "item": "disabled"}`. Keys must be among `scene`, `portrait` and `item`
(any other key is an unknown field), and values among `bounded`, `catalogOnly` and `disabled` (`SCHEMA`, located, never
repeating the value). An undeclared category is `bounded`. Only `bounded` lets the engine generate, and only after the
owner enabled image generation; `catalogOnly` and `disabled` both keep the category to the pack's own artwork and the
built-in fallback. The policy is part of the sealed revision. Neither bundled sample declares one.

`CompiledPack.presentation()` returns the immutable declaration and so reaches `CampaignPackSnapshot`.
It is internal content like the rest of the compiled pack. `PresentationScopeResolver` (P05.7-B.1.2.3.1)
builds the per-audience `PublicPresentationScope` of a committed operation from it: an actor appears only
when the operation's public events reference it and its `definition_id` is a declared `actor`. Since
P05.7-B.1.2.3.2 a settling presentation job checks a publication's cues against that scope, but the
grounded narration publisher produces no cues yet, so no real turn reads the declaration during play.

## 4. Definition model

| Definition | Required design data |
| --- | --- |
| Location | ID, name, public description, links, accessibility, tags, initial conditions, knowledge visibility |
| NPC | ID, identity, role, personality constraints, goals, initial location, actor profile, optional merchant terms and stock, private/public facts |
| Faction | ID, public identity, goals, relationships, relevant clocks, initial knowledge |
| Item | ID, type, stack/slot policy, validated rarity tier and mechanical properties, public appearance/visual identity, description, provenance |
| Ability | ID, display text, prerequisites, action/resource costs, target policy, effect graph, tags |
| Condition | ID, timing, duration, stacking policy, supported modifiers/effects, removal conditions |
| Quest | ID, discoverability, objectives as predicates, transitions, outcomes, settlement policy |
| Encounter template | Eligible scene tags, roles, roster bounds, threat weights, zones, objectives, escape policy |
| Moment (kind `anchor`) | Name, opening words, people, place and hours, condition, choices with outcomes, default way out, or the epilogue of an ending; never an event already completed (P22.11) |
| Character creation | Allowed names/backgrounds/roles, attribute budget, skills, starting items and abilities |
| Progression profile | Thresholds, rewards, purchase choices, unlock requirements, caps |

P04.2 implements the semantic shapes for rule (`attributes`, `resources`, `rarityTiers`, plus `derivedStats` and `equipment` since P10.1, `rest` since P10.4, and `calendar` and `activities` since P22.10), location, faction, NPC, item, skill, ability, condition and creation definitions in `PackCompiler`; each `data` object is closed, so unknown fields are errors. Rule definitions supply the attribute, resource and rarity vocabularies that items, creation profiles and abilities are checked against. Item appearance identities are unique per pack and items must name a defined rarity tier when tiers exist. Creation profiles bound attribute and skill budgets, archetype presets and starting stacks. P04.3 adds quest definitions: visibility, initial status (`undiscovered`/`available`), optional issuer/faction, an optional `availableWhen` predicate, 1..32 objectives with `when` predicates (since P22.12-C with a `discovery` instead, [below](#7-bounded-expressions-and-effects)), and 1..8 outcomes (`success`/`failure`/`alternative`, at least one success) with optional item rewards and consequence texts. Since P11.1 encounter definitions and the `combat` rule type are implemented (below), and since P13.6-A progression definitions (below), and since P22.11-A moments (below), the definitions of the kind `anchor`. With them every kind has a semantic schema.

**Every NPC a pack declares is in the campaign from the start (P15.7-A; written, not compiled, not run).** [ADR 0070](adr/0070-a-campaign-starts-with-the-npcs-of-its-packs.md). It stands at its `location`, or where its `schedule` puts it when the pack's calendar begins at another hour than 00:00 (P22.10). A `knowledge: secret` NPC is there too, hidden from the player. Five situations compile with a warning:

- `TOO_MANY_NPCS`: the pack and its direct dependencies declare more than 500 NPCs. No campaign can be created from it (`CREATION_CONTENT_UNSUPPORTED`).
- `LONG_NPC_NAME`: the name has more than 120 characters, and a campaign cuts it there. A translated name is cut without a warning.
- `CROWDED_LOCATION`: more than 64 NPCs start at one location, and a player in a place that crowded perceives nobody. Since P22.6-A it counts everybody at their `location`, also those who start somewhere else.
- `NAME_GIVEN_AWAY`: a public text of an NPC with a `knownAs` label contains its name (P22.4-B, below).
- `FACT_NOT_TAUGHT`: a condition `knows` or a want of a contest reads a fact that no topic tells, no activity finds and no change of a life shows (P22.12-C, [below](#7-bounded-expressions-and-effects)). It is reported once for each fact.

The `npcs.json` of each bundled sample is a working example with a witness, a report route, a daily routine (P15.7-B), character cards (P22.4-A), topics (P22.5-A) and, with its `locations.json`, rumors (P22.5-B). Since P13.6-H the files of `sample-adventure/` are also an example of a merchant, a `progression` definition, an encounter `reward`, a carried item and quest experience, since P22.10-E of a calendar with a dated event, activities and a meeting, and since P22.11-D, in `moments.json`, of a moment that only tells, one with choices and two endings of one route, and, in `npcs.json`, of a topic that opens after a choice.

**NPC world rules (P15.1-A).** [ADR 0049](adr/0049-npc-schedules-witnesses-and-first-hand-reports.md) adds three optional, closed NPC fields:

- `schedule`: 1..24 entries `{from, location}`. `from` is `HH:MM` from `00:00` to `23:59`; any other value is `SCHEMA`. Start times strictly increase. The entry in force at 00:00 (an entry starting then, or else the last one) must be the NPC's `location`. Both rules are `CONSTRAINT_CONFLICT`.
- `witness`: boolean, default false.
- `reports`: up to 8 `{to, minutes}`. `to` is another NPC, named at most once. `minutes` is 0..1440, default 0. A self or repeated recipient, and any route on an NPC that is not a witness, is `CONSTRAINT_CONFLICT`. Since P22.5-B a route also carries rumors (below).

A wrong reference kind is `REFERENCE_KIND`, and a missing one is `REFERENCE_UNKNOWN`. The runtime meaning is in [gameplay modules section 6](10-gameplay-modules.md#6-npcs-companions-and-relationships).

**NPC relationship rules (P15.1-B).** [ADR 0050](adr/0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md) adds one optional, closed NPC field, `relationship`. Only a pack whose own manifest lists `{"id": "relationships"}` in `modules` may declare it. In any other pack it is `MODULE_DISABLED`, located at the field. Listing the module with a `configuration` file is `CONSTRAINT_CONFLICT`; the same holds for `romance` (below). The field holds:

- `dimensions`: 1..4 entries `{id, min, max, initial}`. Values lie in -100..100 (outside is `SCHEMA`), and `initial` defaults to 0. A min not below max, or an initial value outside the bounds, is `CONSTRAINT_CONFLICT`. A repeated `id` is `DUPLICATE`.
- `causes`: 1..16 entries `{on, dimension, delta, limit}`. `on` is `spoken-to`, `gift`, `trade`, `promise-kept`, `promise-broken`, `quest-ended`, `encounter-ended`, `deed`, `moment-chosen` or `contest-ended` (any other value is `SCHEMA`). `dimension` must be declared (`REFERENCE_UNKNOWN`). `delta` is -10..10 and not 0 (`SCHEMA`). `limit` (optional) is 1..200, the most this cause moves the dimension in all. A repeated trigger, target and dimension is `DUPLICATE`. Two causes about the same quest, or the same encounter, that move the dimension the same way count towards each other's limit, whichever ending they name.
  - `quest-ended` needs `quest`, a quest of this pack, and takes an `outcome` of that quest (`REFERENCE_UNKNOWN` when it has none of that name). Without `outcome` any ending counts, and no other cause of the same dimension may name that quest (`DUPLICATE`).
  - `encounter-ended` needs `encounter`, an encounter of this pack, and takes a `verdict`: `victory`, `hostileSurrender`, `objective`, `agreement`, `escape`, `stalemate`, `defeat` or `playerSurrender`. Without `verdict` any counts, as for quests.
  - `deed` needs `deed`, a lowercase identifier that an ending shows (below). When nothing in this pack shows it, the report warns with `DEED_NOT_SHOWN`; another pack of the campaign may show it.
  - `moment-chosen` (P22.11) needs `moment`, a [moment](#7-bounded-expressions-and-effects) of this pack that asks for a choice (`CONSTRAINT_CONFLICT`
    for one that only tells), and takes a `choice` of it, or `otherwise` for the default way out (`REFERENCE_UNKNOWN` for anything else). Without
    `choice` every end counts, the default way out included. A moment that only passes and can come back moves nothing.
  - `contest-ended` (P22.12) needs `contest`, one of this NPC's own [contests](#7-bounded-expressions-and-effects) (`REFERENCE_UNKNOWN`), and takes
    the `result` `won` or `lost`. Without `result` both count, as for quests.
  - `gift` takes a `taste` (P22.7-B): `loved`, `liked`, `disliked` or `neutral`. Without it every gift the person takes counts, and no other `gift` cause of the same dimension is allowed (`DUPLICATE`).
  - Any of these fields on another trigger is `SCHEMA`.
- `companion` (optional): `{dimension, atLeast}`. The dimension must be declared (`REFERENCE_UNKNOWN`). A threshold at or below the initial value, or above the maximum, is `CONSTRAINT_CONFLICT`.
- `stages` and `tastes` (optional): see below.

Example:

```json
"relationship": {
  "dimensions": [{"id": "trust", "min": -5, "max": 5}],
  "causes": [{"on": "spoken-to", "dimension": "trust", "delta": 1, "limit": 2},
             {"on": "promise-broken", "dimension": "trust", "delta": -3},
             {"on": "quest-ended", "quest": "ferry", "outcome": "done", "dimension": "trust", "delta": 2},
             {"on": "deed", "deed": "mercy", "dimension": "trust", "delta": 1}],
  "companion": {"dimension": "trust", "atLeast": 4}
}
```

**Deeds (P22.7-A; written, not built, not run).** [ADR 0083](adr/0083-bonds-follow-what-the-player-does-not-how-often.md) lets an author say what an ending shows about the player. The word is yours; the engine gives it no meaning, and no text the player reads contains it. People who stand where the player is judge it if their `relationship` names it. No module is needed to mark an ending.

- A quest outcome takes `deeds`: up to 4 unique lowercase identifiers, for example `"deeds": ["mercy"]`.
- An encounter takes `deeds`: up to 4 entries `{deed, verdicts}`, one per deed, with at least one verdict of the list above, for example `"deeds": [{"deed": "mercy", "verdicts": ["hostileSurrender", "agreement"]}]`.

The same cause counts less and less on one world day, so give `spoken-to` a small number and a `limit`, and let what the player does carry the bond.

**Stages and tastes (P22.7-B; written, not built, not run).** [ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)
lets a bond become something more, and lets a person have tastes. Both are optional closed fields of `relationship`.

`stages` is `{dimension, steps}`. `dimension` must be declared (`REFERENCE_UNKNOWN`). `steps` holds 1..10 closed entries, in order:

| Field | Rule |
| --- | --- |
| `id` | Required, unique in the bond (`DUPLICATE`) |
| `name` | Required: what the two are to each other from then on, at most 60 characters (`SCHEMA`). The player reads it when the stage begins, so it is in no public list of the pack's texts |
| `atLeast` | Required: the value from which the stage can begin. It rises from stage to stage, from above the initial value to at most the maximum (`CONSTRAINT_CONFLICT`) |
| `afterDays` | Optional, 0..30: world days since the stage before it. Without it 1, 2, 3 and 5 days, then 7 for every later stage. The first stage follows no other and takes none (`CONSTRAINT_CONFLICT`) |

A stage begins with a scene: a topic of the same NPC with `deepens`. Each stage needs exactly one (`CONSTRAINT_CONFLICT` without it,
`DUPLICATE` for a second one). The scene is offered once the value is there and the days have passed, and a stage that began is never taken
back. When the value falls below what the latest stage asked for, the bond is strained, and the person is cool until it is back there.

`tastes` has up to four lists, `loved`, `liked`, `disliked` and `refuses`, each with up to 16 entries `{item}` or `{tag}`. An item must exist
(`REFERENCE_UNKNOWN`); a tag that no item has is not reported. An item or a tag has one taste (`DUPLICATE`). An item named outright decides
over its tags, and among tags `refuses` and `disliked` decide over `loved` and `liked`. What a person refuses stays with the player. Without
causes for them, tastes change only what the player reads.

Since P22.7-C the page lists for each person the player has dealt with the `name` of the stage, whether the bond is strained, up to three
latest reasons and the tastes found out ([ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md)). It never shows a dimension, a value, a threshold,
the id of a deed, or a taste nobody has found out. A topic with `deepens` is listed apart from the questions, as a moment that happens once.

```json
"relationship": {
  "dimensions": [{"id": "trust", "min": -5, "max": 10}],
  "causes": [{"on": "quest-ended", "quest": "ferry", "outcome": "done", "dimension": "trust", "delta": 3},
             {"on": "gift", "taste": "loved", "dimension": "trust", "delta": 2, "limit": 4},
             {"on": "gift", "taste": "disliked", "dimension": "trust", "delta": -1}],
  "stages": {"dimension": "trust", "steps": [{"id": "known", "name": "Familiar faces", "atLeast": 2},
                                             {"id": "friend", "name": "Friends", "atLeast": 6, "afterDays": 2}]},
  "tastes": {"loved": [{"tag": "music"}], "refuses": [{"item": "stolen-seal"}]}
},
"topics": [{"id": "tea", "ask": "Shall we have tea?", "deepens": "known"},
           {"id": "brother", "ask": "Who taught you to row?", "deepens": "friend", "reveals": [{"fact": "brother"}]}]
```

**Romance (P22.7-D; written, not built, not run).** [ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md) lets an adult
NPC answer a romance. Add `{"id": "romance"}` to `modules` beside `relationships`, and `romance` to the NPC's `relationship`. Without the module
the field is `MODULE_DISABLED`; for an NPC without `adult: true` it is `CONSTRAINT_CONFLICT`. The player still has to turn romance on in each
playthrough. Write either `{"never": true}` alone, for somebody who is not interested, or these fields:

| Field | Rule |
| --- | --- |
| `dimension` | Required: the declared dimension that decides (`REFERENCE_UNKNOWN`) |
| `steps` | Required: 1..4 closed entries, in the order `interested`, `courting`, `together`, `committed` without a gap (`CONSTRAINT_CONFLICT`). A step you leave out is a final no |
| `exclusive` | Optional, default `true`: the person wants to be the only one |
| `endsBelow` | Optional: the value under which the person steps back, from the minimum up to what the first step asks (`CONSTRAINT_CONFLICT`). Default: the initial value |

A step has `step`, `atLeast` (the value from which the person agrees; above the initial value for the first step, never less than the step before
and at most the maximum, else `CONSTRAINT_CONFLICT`), and optionally `stage`, a stage of the bond that must have begun (`REFERENCE_UNKNOWN`), and
`afterDays`, 0..30 world days since the step before. Without `afterDays` the steps after the first need 2, 5 and 14 days; the first takes none
(`CONSTRAINT_CONFLICT`).

An NPC without the field is never offered. With `never` or a missing step, the player is offered the question like with anybody else and gets
the no when they ask, so consider a topic in which the person says it before. Give the scenes of a romance to stages of the bond: `stage` then
lets the person agree only after the scene.

```json
"adult": true,
"relationship": {
  "dimensions": [{"id": "affection", "min": -20, "max": 100}],
  "causes": [{"on": "promise-kept", "dimension": "affection", "delta": 6}],
  "romance": {"dimension": "affection", "endsBelow": 5,
              "steps": [{"step": "interested", "atLeast": 10}, {"step": "courting", "atLeast": 25, "afterDays": 3},
                        {"step": "together", "atLeast": 40}]}
},
```

**Character card (P22.4-A; written, not built, not run).** [ADR 0075](adr/0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md)
adds four optional NPC fields. They need no module. A wrong shape or a text that is too long is `SCHEMA`.

| Field | Who reads it | Rule |
| --- | --- | --- |
| `voice` | The player hears it, so the narrator is told | Closed. `manner`: required, at most 200 characters. `avoid`: up to 5 words or phrases separated by commas, at most 120 characters. `address`: `tu`, `lei` or `voi`, used in Italian. `lines`: up to 3 closed entries `{id, text}` of at most 140 characters; a repeated `id` is `DUPLICATE` |
| `persona` | The character only | Closed. `traits`, `values`, `fears` and `never`: up to 3 texts each, of at most 200 characters, and at least one text in all |
| `boundaries` | The character only | Up to 5 texts of at most 200 characters: what the character refuses |
| `adult` | The engine | `true` or `false`, default `false`. Nothing else makes a character an adult |

An overlay translates `/voice/manner`, `/voice/avoid` and `/voice/lines/<id>/text`. A translated sample line of more than 140
characters is not told, and other translated texts are cut at the limits above. `persona` and `boundaries` are not translated and
are never sent to the narrator. Since P22.6-C the person reads them when the player speaks to them and they answer for themselves
([ADR 0082](adr/0082-whoever-is-spoken-to-answers-for-themselves.md)); such an answer never uses a word of `avoid`. Write in the
`description` what anybody sees, and in `persona` what the person is like. Do not write a secret of the plot there: write it as a
fact, and as a boundary that the person does not speak of it. A card that repeats a fact word for word is not used until somebody has
told the player that fact; until then the narrator answers for the person. Example:

```json
"voice": {"manner": "Short, plain sentences.", "avoid": "hurry, luck", "address": "tu",
  "lines": [{"id": "work", "text": "Rope first. Talk after."}]},
"persona": {"values": ["Nobody is left on the wrong bank."], "fears": ["The ferry rope parting."]},
"boundaries": ["She does not discuss who crossed before you."]
```

**A name to be learned (P22.4-B; written, not built, not run).** [ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md)
adds one optional NPC field, `knownAs`: what the player calls the person until the name is learned, at most 120 characters
(`SCHEMA`). Without it the name is public from the start. The first time the player speaks to the person, they say their name.

Write the label like a name, without an article, because it stands where a name stands: `"knownAs": "Ferry keeper"`, and in the
Italian overlay `{"id": "ferry-keeper", "field": "/knownAs", "text": "Custode del traghetto"}`. Prefer what anybody can see to a
trade nobody has told the player: "Man with the reed knife".

`NAME_GIVEN_AWAY` checks the label, the `role`, the `description`, the whole `voice`, the questions of its `topics` and the texts of its
`contests` for the name, or for a part of it written with a capital, in the source language. It cannot check the rest, so the author must: translated texts, places, quests, common
facts and the identifiers a fight shows can still name somebody the player has not met.

**Topics and facts (P22.5-A; written, not built, not run).** [ADR 0077](adr/0077-a-question-teaches-facts-the-author-wrote.md)
lets the player ask a person about something and learn what the author wrote. It needs no module.

An entry of `facts`, on a place or an NPC, may have an `id`, unique there (`DUPLICATE`). Its `text` then has at most 500 characters
(`SCHEMA`) and is never public, whatever its `visibility` says: the player reads it once somebody has told it. A fact without an `id`
works as before, and nobody can tell it.

An NPC may have `topics`, up to 12 closed entries:

| Field | Rule |
| --- | --- |
| `id` | Required, unique in the NPC (`DUPLICATE`) |
| `ask` | Required: the question as the player asks it, at most 140 characters (`SCHEMA`). It is public like the NPC, and is listed as soon as the topic is open |
| `when` | Optional condition over the player's quests, visits, belongings, standing and the time, and since P22.8 over what happened between people and in fights ([section 7](#7-bounded-expressions-and-effects)), in the same form as a quest's `when` and with the same errors. Without it the topic is always open |
| `reveals` | Required, unless the topic has `rumors` or `deepens`: 1..4 closed entries `{of, fact}`. `of` names a place or another NPC of this pack; without it the fact is this NPC's own. A fact that is not declared is `REFERENCE_UNKNOWN`, and a repeated one is `DUPLICATE`. Since P22.5-B.2 an entry can be `{nameOf}` instead, and gives the name of another public NPC of this pack that has a `knownAs` label (anything else is `CONSTRAINT_CONFLICT`). The answer gives names before facts |
| `rumors` | Boolean, default false. With `true` the answer is what the person has heard by then (below), and `reveals` is a `CONSTRAINT_CONFLICT` |
| `deepens` | Optional: the stage of this NPC's bond that begins with the scene (P22.7-B, above). A stage the bond does not have is `REFERENCE_UNKNOWN`; together with `rumors` it is a `CONSTRAINT_CONFLICT`. A `when` applies as well |

A topic is listed while it is open and has something new to tell, or a stage to begin. Several people may tell the same fact; the player learns it once.
Write a fact as one or two plain sentences that stay true, because the player keeps them, and let nobody be named whom the player may
not have met. An overlay translates `/topics/<id>/ask`, `/facts/<id>/text` and
`/relationship/stages/<id>/name` within the same limits. Example:

```json
"facts": [{"id": "father", "text": "The reed cutter's father cut the same bank before him.", "visibility": "secret"}],
"topics": [{"id": "trade", "ask": "Have you always cut reeds here?", "reveals": [{"fact": "father"}]},
  {"id": "far-side", "ask": "What is on the far bank?", "when": {"visited": "ford-camp"},
    "reveals": [{"of": "far-bank", "fact": "dry-path"}]}]
```

**Rumors (P22.5-B; written, not built, not run).** [ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md) lets people talk
about things they only heard, also about what the player did. It needs no module. A fact with an `id` may have one closed object
`rumor`:

| Field | Rule |
| --- | --- |
| `from` | Required: 1..4 NPCs who have heard it first (`SCHEMA`), each named once (`DUPLICATE`) |
| `truth` | `"true"`, `"false"` or `"unknown"`, default `"unknown"` (`SCHEMA`). It is stored for the rules and the owner's correction, and no answer for the player says it |
| `when` | Optional condition, as for a topic. The rumor starts with the first action at which it holds; without it, with the first action of the playthrough |

A fact without an `id` cannot be a rumor (`CONSTRAINT_CONFLICT`), and a pack has at most 32 (`LIMIT`). A rumor travels along the
`reports` routes, which only a witness can have, and goes on from everybody who heard it. The player hears it from a person with a
topic that has `rumors: true`: up to four at a time, the latest first, each as hearsay. Such a topic is listed while that person has
something new, so give it to everybody who should be worth asking. A topic may also reveal the same fact, told by somebody who knows,
only when its `truth` is `"true"` (`CONSTRAINT_CONFLICT`). Example:

```json
"facts": [{"id": "stranger-crossed", "text": "A stranger has made it across the ford.", "visibility": "secret",
  "rumor": {"truth": "true", "from": ["ferry-keeper"],
    "when": {"questStatus": {"quest": "crossing", "status": "completed"}}}}]
```

**What becomes of a person (P22.6-A; written, not built, not run).** [ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)
lets a person be away, held captive or dead, from the start or because of what happens in play. It needs no module. An NPC may have
one closed object `life`:

| Field | Rule |
| --- | --- |
| `starts` | `active`, `away`, `captive` or `dead`, default `active` (`SCHEMA`) |
| `at` | Optional place where somebody who starts `captive` is held; without it they are held at their `location`. Beside any other start it is `CONSTRAINT_CONFLICT` |
| `changes` | 0..8 closed entries, below. A life that starts `active` needs one, and one that starts `dead` can have none (`CONSTRAINT_CONFLICT`) |

| Field of a change | Rule |
| --- | --- |
| `id` | Required, unique in the NPC (`DUPLICATE`) |
| `to` | Required: the new status (`SCHEMA`) |
| `when` | Required condition, as for a topic |
| `fact` | Required: the `id` of one of this NPC's own facts (`REFERENCE_UNKNOWN`), which says what happened. Each change has its own (`DUPLICATE`). A fact that is also a rumor needs `truth` `"true"` (`CONSTRAINT_CONFLICT`) |
| `at` | Optional place where a captive is held or where somebody comes back to. Without it a captive is held where they are, and somebody who was nowhere comes back to their `location`. It is `CONSTRAINT_CONFLICT` with `away` and `dead`, and with `active` when the NPC has a `schedule`, which places them |

A change happens once, with the first action at which it is due, and one person changes at most once per action, in the order of the
list. Write the fact so that it reads well both to somebody who sees it and to somebody who is told later, and give it to a topic or
a rumor of whoever would know, or the player never hears of it. A question is not listed before its answer has happened, but its words
are public: do not let another question give the news away. Example:

```json
"facts": [{"id": "taken", "text": "Two riders took the miller to the old mill.", "visibility": "secret",
  "rumor": {"truth": "true", "from": ["ferry-keeper"]}},
  {"id": "freed", "text": "The miller cut the rope and walked home.", "visibility": "secret"}],
"life": {"changes": [
  {"id": "taken", "to": "captive", "at": "old-mill", "when": {"visited": "far-bank"}, "fact": "taken"},
  {"id": "freed", "to": "active", "when": {"questStatus": {"quest": "ransom", "status": "completed"}}, "fact": "freed"}]}
```

**Merchants (P17.1-D; [ADR 0088](adr/0088-a-merchant-sells-what-it-holds-at-pinned-prices.md)).** One optional, closed NPC field, `merchant`, says what the NPC trades. It needs no module.

| Field | Rule |
| --- | --- |
| `currency` | Required item reference: the money. The item needs a `value` and a `maxStack` of at least 100 (`CONSTRAINT_CONFLICT`) |
| `purse` | Money it starts with, 0..1000000, default 0 (`SCHEMA`), and at most 32 stacks of the currency (`RANGE`) |
| `sellPercent` | Share of an item's `value` the player pays, 1..1000, default 100 (`SCHEMA`) |
| `buyPercent` | Share of an item's `value` the merchant pays, 0..1000, default 50 (`SCHEMA`). 0 means it buys nothing. More than `sellPercent` is `CONSTRAINT_CONFLICT` |
| `stock` | 1..32 closed lines `{item, quantity}` with `quantity` 1..9999 (`SCHEMA`). An item is listed once (`DUPLICATE`), has a `value` and is not the currency (`CONSTRAINT_CONFLICT`), and opens at most 8 stacks (`RANGE`) |

A pack declares at most 16 merchants (`LIMIT`). A price is a whole number of currency units per unit of the item: `value` times
the percentage, divided by the currency's own `value`. What the player pays is rounded up, so nothing is free. What the merchant
pays is rounded down, and 0 means it does not buy that item. Buying an item and selling it back never gains money.

A merchant that buys but starts with an empty purse compiles with the warning `MERCHANT_WITHOUT_PURSE`. The value and stack limit
of an item that belongs to a dependency are not checked here, because the compiler sees only the kind of such an item. They are
checked when a playthrough is created: a merchant with an item that has no `value`, or that breaks a stack limit of the table, refuses
the playthrough with `CREATION_CONTENT_UNSUPPORTED`.

A new playthrough gives the NPC its stock and its purse as ordinary items, split into stacks of the item's `maxStack`. Nothing is
refilled: what the merchant has sold is gone, and it pays with the money it holds. The player deals with it through `BUY_ITEMS` and
`SELL_ITEMS` ([docs/07](07-turn-protocol.md#p102-item-intentions)), which the page offers in its
[shop section](13-api-and-ui.md#p171-d4-shops).

Example:

```json
"merchant": {
  "currency": "coin", "purse": 60, "sellPercent": 120, "buyPercent": 50,
  "stock": [{"item": "potion", "quantity": 3}, {"item": "shield", "quantity": 1}]
}
```

**Faction clocks (P15.2-B).** [ADR 0052](adr/0052-faction-clocks-record-each-caused-change-with-bounded-catch-up.md) adds one optional, closed faction field, `clocks`: 0..4 entries, each closed:

- `id`: unique within the faction (`DUPLICATE` otherwise).
- `segments`: the target, 1..12.
- `every` (optional): `{minutes, from}`. `minutes` is 15..10,080. `from` is `start` (default) or `advance`.
- `causes`: 0..8 entries. Each names exactly one of `quest` or `clock` (both or neither is `SCHEMA`) and may set `segments` (1..the clock's target, default 1).
  - A `quest` cause names a quest of the same pack. A dependency quest is `SCHEMA`, a wrong kind `REFERENCE_KIND` and an unknown one `REFERENCE_UNKNOWN`. Its optional `outcome` must be an outcome of that quest (`REFERENCE_UNKNOWN`).
  - A `clock` cause is `{faction, id}`, naming a clock of a faction of the same pack. A dependency faction is `SCHEMA`, and an unknown clock is `REFERENCE_UNKNOWN`.

Several more rules apply. A clock needs `every` or a cause. `from: advance` needs a cause. A clock cannot name itself. Each of these is `CONSTRAINT_CONFLICT`. Two causes that could match the same ending (an outcome-less cause beside another cause for that quest, or a repeated outcome) or the same clock are `DUPLICATE`. Any other bound or value is `SCHEMA`.

World predicates may read a clock with the numeric atom `{"clock": {"faction": "<faction>", "id": "<clock>"}}`, whose proven interval is 0..its target. The faction must be defined in the same pack (`SCHEMA`). A wrong kind is `REFERENCE_KIND`, and a missing clock is `REFERENCE_UNKNOWN`. The atom is not readable in actor scope. The runtime meaning is in [gameplay modules section 7](10-gameplay-modules.md#7-world-state-factions-and-clocks).

Example:

```json
"clocks": [
  {"id": "patrol", "segments": 6, "every": {"minutes": 60}},
  {"id": "raid", "segments": 3, "every": {"minutes": 240, "from": "advance"},
   "causes": [{"quest": "warn-village", "outcome": "ignored", "segments": 2},
              {"clock": {"faction": "raiders", "id": "patrol"}}]}
]
```

**Combat profile and encounters (P11.1).** [ADR 0028](adr/0028-encounter-lifecycle-frozen-profiles-and-zone-graph.md) adds one rule type and the `encounter` kind, both closed and bounded:

- `combat` (at most one per pack): `roles` maps `force`, `finesse`, `insight` and `resolve` to attributes of the pack (`REFERENCE_UNKNOWN` otherwise; several roles may share one attribute) whose whole declared range lies within the supported role range 0..6 (`CONSTRAINT_CONFLICT` otherwise; attributes no role maps keep their own range); `health` names a resource of the pack and the optional `focus` another one (`DUPLICATE` when equal). `scheduler` may only be `initiative-rounds` and `space` only `zones`: a different scheduler or spatial model is an engine extension (section 6, level 5), not pack data, and fails as `SCHEMA`. `values` may override any provisional parameter of [docs/11 section 17](11-combat-system.md#17-provisional-numerical-defaults) inside its bound: `actionPoints` 1..6 (default 3), `reactionsPerRound` 0..3 (1), `roundSeconds` 1..60 (8), `roundCap` 1..100 (30), `guardBase` and `resistanceBase` 0..20 (10), `equipmentGuardCap` 0..6 (3), `situationalGuardCap` 0..8 (4), `armorMax` 0..10 (4), `guardBonus` 1..4 (2), `partialCoverBonus` 0..4 (2), `situationalModifierCap` 0..6 (3), `strongHitMargin` 1..20 (6), `strongHitDieSides` 2..12 (4), `maxRangeEdges` 0..4 (2), `speechPerActivation` 0..3 (1), `difficultTerrainMultiplier` 1..3 (2), and the action costs `moveCost` 1..3 (1), `strikeCost` (2), `guardCost` (1), `useItemCost` (2), `readyCost` (1), `interactCost` (1), `assessCost` (1) and `withdrawCost` (2), each 1..6. An unknown parameter is `SCHEMA`; a cost above `actionPoints`, a difficult edge costing more than one activation, or a Guard or cover bonus above `situationalGuardCap` is `CONSTRAINT_CONFLICT`. The combat rule is validated after the attribute and resource rules, whatever the file order.
- `encounter` (category `encounters`): `name`, optional `description`, `location` (the location where `ENGAGE` can start it), 1..16 `zones` (`id`, `name`, up to 8 `tags`, `cover` `none`/`partial`/`full`, `visibility` `clear`/`obscured`, optional `capacity` 1..16), up to 64 directed `edges` after expansion (`from`, `to`, `difficult`, `blocked`, `bidirectional` default true), `playerZone`, optional `escapeZones`, 1..8 `participants` (`id` other than `player`, `name`, `side` `ally`/`hostile`, `zone`, optional `npc` reference, `threat` `minor`/`standard`/`elite`/`anchor` (default `standard`), since P22.16-C optional `level` 1..20 (default 1), and `stats` with `health` 1..999, `focus` 0..999, `guard` and `resistance` 0..40, `armor` 0..the profile's `armorMax`, and `force`, `finesse`, `insight`, `resolve` 0..6, default 0), 1..8 `objectives` (`id`, optional `name`, `kind` `defeatHostiles`, `escape`, `reachZone` with `zone`, `survive` with `rounds` 1..`roundCap`, or `protect` with an allied `participant`; a kind accepts only its own parameter) and `opening` `initiative` (default), `first` or `forbidden`; since P11.5 optional `disengagement` `stalemate` (default) or `escape`, what an undecided fight becomes when its last allowed round (`roundCap`) ends ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)); any other value is `SCHEMA`. The pack must declare a combat rule (`CONSTRAINT_CONFLICT`). Zone references are `REFERENCE_UNKNOWN`; a self-edge, a duplicate edge, a disconnected zone, an escape or objective zone that equals the start or cannot be reached along unblocked edges, an escape objective without escape zones, a zone over its starting capacity, no hostile participant, or more hostiles than party size plus two are `CONSTRAINT_CONFLICT`. Zone, participant and objective names are localizable public text. Since P11.2 ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)) an encounter may also declare up to 8 `actions`, the only way words or interactions change a fight: each has `id`, `name`, optional `description`, `kind` `social` or `scene` and an optional `cost` (1..the profile's `actionPoints`, default its `interactCost`). A `social` action needs `intent` (`persuade`, `intimidate`, `negotiate`, `distract` or `request`) and may set `recipients` (`hostile` default, `ally` or `any`). A `scene` action may name the `zone` it is used from and needs `passage` {`from`, `to`, `blocked`}: two zones joined by at least one declared edge (`REFERENCE_UNKNOWN` otherwise) and the state the action leaves every edge between them in. Unknown fields, a social field on a scene action and the reverse are `SCHEMA` errors; action names are localizable public text. A hostile participant whose statistics do not fit its `threat` at its `level` is the warning `OPPONENT_OFF_TIER` ([what a tier stands for](12-encounters-and-progression.md#4-initial-threat-heuristic); written, not built, not run).

**Attacks and item combat data (P11.3).** [ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md) adds two closed shapes. A template participant may declare up to 4 `attacks`, each with a unique `id` and an optional `skill` rank 0..10. An equippable item (one with a `slot`) may declare `combat` {`guard` 0..the profile's `equipmentGuardCap`, `armor` 0..its `armorMax`, optional `attack`}, whose `attack` may reference a `skill` definition and an `ammunition` item consumed per attempt; combat data on an item that cannot be worn, or in a pack without a combat rule, is `CONSTRAINT_CONFLICT`. Both attack forms share `attribute` (a ruleset role: `force`, `finesse`, `insight` or `resolve`), `damage` {`count` 1..4 default 1, `sides` 2..20, `attribute` (a role, `none`, or the attack's own when omitted), `flat` -5..20 default 0}, `penetration` 0..10, `range` 0..the profile's `maxRangeEdges` (0 is melee), `defense` `guard` (default) or `resistance`, and `strongHit` (default true). The effect type `heal` now runs: it restores the Health resource the declaring pack's combat rule names and is refused at use as `EFFECT_UNSUPPORTED` without one.

**Reactions, effects and combat abilities (P11.4).** [ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md) adds closed shapes. A `condition` may declare `combat` {optional `stackingKey`, `stacking` `replace`, `refresh`, `strongest` (default), `independent` or `additive`, `cap` 1..8 only for the last two (default 3), required `duration` {`clock` `instant`, `nextActivation` (with `actor` `target` default or `source`), `activations`, `roundEnds` or `worldSeconds` (these three with `count` 0..10000), or `persistent`}, `priority` -10..10, `guard`, `resistance` and `attack` -4..4, `absorption` 0..99, `prevents` any of `movement`, `actions`, `reactions`, `resources`, up to 2 `ticks` {`phase` `roundOpen`, `activationStart`, `actionDeclared`, `preRoll`, `postHit`, `postDamage`, `activationEnd` or `roundEnd`, and exactly one of `damage` or `heal` 1..99}, `sourceDefeated` `persist` (default) or `end`}. A template participant may set `brace` and declare up to 4 `reactions` and up to 8 entry `conditions`; an attack, on an item or a template, up to 2 `onHit` {`condition`, `phase` `postHit` (default) or `postDamage`, `to` `target` (default) or `self`}. A reaction has `trigger` `attacked`, `hit`, `damaged` or `leavesZone`, `priority`, `focus` 0..99, `protects` `self` (default) or `ally`, `attacks` `any` (default), `melee` or `ranged`, an `effect` {`type` `guard` (with `amount` 1..the situational cap, default the Guard bonus), `absorb` (`amount` 1..99), `counter` (optional `attack`, one of the participant's own) or `apply` (`condition`, `to` `self` default or `attacker`)} and an optional `policy` {`mode` `off`, `first`, `healthAtMost` or `focusAtLeast`, and for a predicate `value` 1..100 or 1..99}; `brace` is such a policy. An `ability` may declare `combat`: either {`reaction`: the fields above}, frozen under the ability's ID when learned and first by default, or an active form {`cost` 0..the profile's `actionPoints`, `limit` `none` (default), `activation` or `encounter`, `cooldownRounds` 0..30, `focus` 0..99, `target` `self` (default), `ally` or `hostile`, `maxTargets` 1..9 (not for self), `range` 0..the profile's `maxRangeEdges`, 1..4 `operations` {`type` `damage` or `heal` with optional `dice` {`count` 1..4, `sides` 2..20}, `attribute` (a role), `flat` -5..20 and for damage `penetration` 0..10, or `apply` or `remove` with `condition`, each with `to` `target` (default) or `self`}, at most 16 dice}. A free ability without a limit, a timing a reaction's effect cannot answer (a Guard bonus after the hit, a counter before the dice, absorption after the damage, a protective or filtered `leavesZone`), a Focus cost or predicate without the combat rule's `focus`, an ability's combat form without a combat rule, and a combat reference to a condition without a combat block or from another pack are `CONSTRAINT_CONFLICT`; a counter naming an attack the participant lacks is `REFERENCE_UNKNOWN`; too many dice is `LIMIT`; unknown fields and out-of-bound values are `SCHEMA`.

**Social checks and negotiation (P11.5).** [ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md) adds closed fields to a `social` action. Any social action may declare `check` {`attribute` (a role: `force`, `finesse`, `insight` or `resolve`), optional `skill` (a skill definition, whose rank the player holds is frozen at entry), optional `difficulty` 0..40, otherwise the recipient's effective Resistance}. A `negotiate` action addressing `hostile` recipients may declare `terms` and a `counteroffer`, each {`id`, `name`, optional `description`, `kind` `truce`, `recipientSurrenders` or `playerSurrenders`, `cost` 0..the profile's `actionPoints`, default 0}. A failed check is a refusal; a success is the counteroffer when one is declared and the margin is below `strongHitMargin`, otherwise the terms. Without a check the counteroffer stands, otherwise the terms do. Terms on any other intent or recipients and a counteroffer without terms are `CONSTRAINT_CONFLICT`, a counteroffer with the terms' ID is `DUPLICATE`, an unknown skill is `REFERENCE_UNKNOWN`, another kind of definition is `REFERENCE_KIND`, and unknown fields, out-of-bound values and a check or terms on a scene action are `SCHEMA`. Terms' names are localizable public text under `/actions/<id>/terms` and `/actions/<id>/counteroffer`. An action declaring none of these keeps its earlier frozen form and draws nothing.

**Progression, rewards and carried items (P13.6-A).** The rules behind these declarations are in [docs/12 sections 8 and 9](12-encounters-and-progression.md#9-default-advancement-proposal). Since P13.6-C settled fights and ended quests pay the experience, since P13.6-D the player can spend the points it brings, and since P13.6-E the player can take what a defeated opponent carried, once per lot in a campaign however often the fight is won. All shapes are closed and bounded:

- `progression` (category `progression`, at most one definition per pack, `DUPLICATE` otherwise): optional `maxLevel` 2..100 (absent means no maximum), `healthPerLevel` 0..10 (default 2), `focusPerLevel` 0..10 (default 1), `abilityCost` 1..20 training points (default 1) and `abilities`, the abilities that can be unlocked. Each must be defined in the same pack, and the pack must declare a combat rule, which names the Health and Focus resources a level raises (`CONSTRAINT_CONFLICT` otherwise). Skills and attributes keep the maxima they declare themselves.
- An `encounter` may declare `reward` {`challenge`, `magnitude` `minor`, `standard` or `major`, optional `earnedBy`}. `challenge` is a lowercase identifier of at most 64 characters without a colon. `earnedBy` lists any of `victory`, `hostileSurrender`, `objective`, `agreement`, `escape` and `stalemate`; absent or empty means the first four. Encounters that name the same challenge are one challenge, paid once, so they must declare the same reward (`CONSTRAINT_CONFLICT`).
- A hostile `participant` may declare up to 8 `carries` {`id`, `item`, `quantity` (default 1), `equipped` (default false)}: the lots it leaves when it is defeated. `quantity` is 1..32, like one quest reward line. A lot ID has the form of a challenge ID and is unique in the encounter (`DUPLICATE`). Lots on an ally are `CONSTRAINT_CONFLICT`. Carrying items needs no `progression` definition.
- A quest outcome's `settlement` may declare `xp` (a magnitude: the quest's own milestone) and `challenge` (one that an encounter of the same pack declares, `REFERENCE_UNKNOWN` otherwise). The fight and the quest pay a shared challenge once between them. A `failure` outcome cannot name a challenge (`CONSTRAINT_CONFLICT`).

`reward`, `xp` and `challenge` in a pack without a `progression` definition are `CONSTRAINT_CONFLICT`, because nothing could receive the experience. Example:

```json
{"id": "growth", "kind": "progression", "data": {"maxLevel": 20, "abilities": ["riposte"]}}
```

**Creative profile (P15.4-B).** [ADR 0053](adr/0053-drafts-execute-only-through-an-explicit-fight-command-that-previews-again.md) adds one closed rule type, `creative`, the bounds a player's draft must fit and the rates of its engine-derived cost. Only a pack whose own manifest lists `{"id": "creativeAbilities"}` in `modules` may declare it; in any other pack it is `MODULE_DISABLED`, located at `ruleType`. Listing the module with a `configuration` file is `CONSTRAINT_CONFLICT`. A pack declares at most one (`DUPLICATE`), and it needs the pack's combat rule (`CONSTRAINT_CONFLICT`); it is validated after the combat rule, whatever the file order. Members:

- `power`: `standard` (default) or `high`.
- Required: `maxOperations` 1..4, `maxTargets` 1..9, `maxDice` 0..16, `kinds` (1..4 distinct of `damage`, `heal`, `apply`, `remove`), `complexityBudget` 1..32, `actionPoints` 1..the combat profile's `actionPoints`, `focusPerComplexity` 0..99 and `cooldownPerComplexity` 0..30. Both rates are required, so even a free profile states its cost.
- Optional: `maxRange` 0..the profile's `maxRangeEdges` (default 0), `maxFlat` 0..20 (0), `maxEffectCount` 0..10000 (0), `persistentEffects` (false), `effects` (conditions of this pack with a combat block, which entry freezes into every fight of the pack; another condition is `CONSTRAINT_CONFLICT`) and `prerequisites` (abilities the player must have learned).
- Joint rules, each `CONSTRAINT_CONFLICT`: a Focus rate needs the combat rule's `focus`; the budget times each rate must stay within 99 Focus and 30 cooldown rounds; and a `standard` profile has a budget of at most 16, charges Focus or a cooldown and cannot set `persistentEffects`. Unknown members and out-of-bound values are `SCHEMA`, and unknown references `REFERENCE_UNKNOWN`.

Example:

```json
{"id": "rules.creative", "kind": "rule", "data": {"ruleType": "creative", "maxOperations": 2, "maxTargets": 2,
  "maxRange": 1, "maxDice": 2, "maxFlat": 2, "kinds": ["damage", "apply"], "effects": ["winded"], "maxEffectCount": 2,
  "complexityBudget": 8, "actionPoints": 2, "focusPerComplexity": 1, "cooldownPerComplexity": 1}}
```

The runtime meaning is in [gameplay modules section 9](10-gameplay-modules.md#9-creative-abilities-module). The profile of the pack that declares the player's creation profile also bounds the recipes a player learns with `LEARN_DRAFT`, and the profile of each fight's pack decides which learned recipes that fight's entry freezes. Recipes are campaign state (`learned_recipe`), never pack data.

P10.1 ([ADR 0023](adr/0023-character-rules-and-equipment-constraints.md)) adds two rule types and a few fields, all closed and bounded:

- `equipment`: `hands` (1–4, default 2) and 1–16 `slots` with `id`, `name`, `capacity` (1–8, default 1) and optional `accepts` tags. A pack has at most one equipment rule. A slot with `accepts` takes only items carrying one of those tags.
- `derivedStats`: 1–16 `stats` with `id`, `name`, a numeric `formula` over `attribute` and `skill` atoms (dice and `resource` atoms are `SCHEMA` errors) and `min` (default 0) and `max`. The formula's proven interval must lie inside the declared bounds (`RANGE`); an ID may not equal an attribute or resource (`DUPLICATE`). Derived statistics are validated after the other rules, so file order does not matter.
- Item: `slot` must name a slot of the pack's equipment rule (`REFERENCE_UNKNOWN`, listing the defined slots; a pack without that rule has none), `hands` (0–4, at most the pack's hands, and only with a slot), `tags` (up to 16 identifiers, one must match a slot that accepts tags: `CONSTRAINT_CONFLICT`) and `maxStack` 1 for any item with a slot, because an assignment names one instance. `rarity` is unchanged: a declared tier, never derived from `appearance`.
- Condition: `maxStacks` (1–10, default 3 for `stack`); any other stacking policy allows exactly one stack.
- Creation `startingItems[].equipped` (default false): the item starts worn. Local items are checked at compile time for slot capacity and hands (`CONSTRAINT_CONFLICT`, listing every equipped item); items from dependencies are rechecked against the pinned closure when the campaign is created.

References are plain local IDs, or `packId#definitionId` for a definition exported by a declared dependency. A dependency (`id`, `version`, `hash`) must be resolved by a locally installed pack through the `DependencyCatalog`; the compiler never downloads anything, and an unresolved, duplicated or self-referencing dependency is a `DEPENDENCY` error. Reference diagnostics use `REFERENCE_UNKNOWN` and `REFERENCE_KIND`; other codes are `DUPLICATE_ID`, `KIND_MISMATCH`, `RANGE`, `DUPLICATE` and `SCHEMA`.

Definitions reference stable IDs, never display-name matching. A label can be localized. Unknown optional data must be in a namespaced extension block validated by an enabled module; arbitrary unknown mechanical fields are errors.

## 5. Markdown versus structured data

Markdown holds atmosphere, lore descriptions, personality notes, and author guidance. YAML or JSON holds mechanics, references, conditions, starting state, and generation policies. Front matter is not part of pack contract 1: a leading metadata block in a Markdown file is a blocking error, so prose cannot hide operational instructions or a second set of metadata. A later contract version may add one documented front-matter schema.

Prose may say that a sword is remarkable, but a numerical bonus requires a structured effect. A lore note saying “this always succeeds” cannot override target legality, resource bounds, or engine permissions. Import diagnostics should point to this mismatch rather than relying on the model to reconcile it.

Secrets use separate files and explicit visibility. They may be shipped in a full author pack but are not sent to player projections. A full author export inherently contains secrets; a player-facing campaign export is a separate product action.

## 6. Supported customization levels

1. **Presentation:** names, terminology, text, art, panel visibility, theme tokens, music mappings.
2. **Content:** NPCs, factions, locations, objects, quests, abilities, encounter templates.
3. **Rules data:** attribute/skill definitions and limits, costs, progression, approved formulas, allowed condition combinations.
4. **Policy selection:** difficulty bands, defeat/recovery policy, retreat behavior, loot policy, authored/emergent mode.
5. **Engine extension:** new effect primitive, scheduler, spatial model, or custom execution. Requires reviewed engine code in a future implementation phase; it cannot be achieved safely by arbitrary prose or JavaScript in a pack.

## 7. Bounded expressions and effects

The proposed expression language permits constants, allowed stat/resource references, arithmetic, bounded comparisons, boolean combinations, min/max/clamp, and references to supported dice expressions resolved by the backend. No loops, recursion, reflection, file access, network access, evaluation of host-language code, or imported functions.

Validate expression depth, node count, numeric ranges, division by zero, overflow, missing references, and evaluation cost. Recommended initial limits are depth 12, 200 nodes per formula, 20 effect nodes per ability, and eight targets per normal action. Ruleset-specific larger actions require explicit bounded support.

Effects are declarative nodes such as damage, heal, move, apply/remove condition, modify a supported resource, reveal a permitted fact, or create a bounded item instance from an admitted definition. Each has target, timing, source, and validation rules. Conditional effects are acyclic and use pre-resolution or post-resolution timing explicitly.

P04.3 implements this as a static analyzer (`Expressions`); nothing is evaluated at import. An expression is an integer or boolean constant, or a single-key object naming an operator (`add`, `mul`, `min`, `max` with 2..8 operands; `sub`, `div`, `clamp`; comparisons `eq ne lt le gt ge`; `all`, `any`, `not`) or an atom. Actor-scope atoms read `attribute`, `resource`, `skill` and `dice` (`{count 1..20, sides 2..100}`); world-scope quest predicates read `visited`, `possesses`, `questStatus`, `objective`, (since P10.4) `worldTime`, (since P22.10) `partOfDay`, `weekday`, `happened` and `timesDone`, (since P15.2-A) `reputation`, (since P15.2-B) `clock` and (since P22.8) the atoms of the social world below, and may not roll dice. `reputation` takes one faction reference and is the player's standing with it, a number in -100..100 (for example `{"ge": [{"reputation": "wardens"}, 15]}`; see the quest semantics below). `clock` takes `{faction, id}` naming a faction clock of the same pack and is the number of its segments recorded as filled before the command, 0..its target (see faction clocks above). `worldTime` takes one unit (`seconds`, `minutes`, `hours` or `days`) and is the number of whole units of the bounded in-world clock that have elapsed since the campaign began, rounded down, with the clock's own proven interval (for example `{"ge": [{"worldTime": "hours"}, 8]}`); it is not readable in actor-scope expressions. `partOfDay` and `weekday` each take the ID of one entry of the pack's own calendar and say whether it is that part of the day or that day now (for example `{"all": [{"weekday": "market-day"}, {"not": {"partOfDay": "dark"}}]}`); a pack without a calendar can name the engine's four parts of the day and no weekday. `happened` takes the ID of a dated event of that calendar and is true from its moment on (for example `{"happened": "low-tide"}`), whether or not the player was told. `timesDone` takes the ID of an activity of this pack and is the number of times the player did it (for example `{"ge": [{"timesDone": "help-stall"}, 3]}`). Limits: depth 12, 200 nodes, 40 dice, integer constants within ±1,000,000, and every intermediate interval within ±10⁹. Numbers and booleans never mix. Violations are `LIMIT`, `COST`, `OVERFLOW`, `DIVISION_BY_ZERO` (a divisor interval containing zero), `RANGE` (inverted clamp), `REFERENCE_UNKNOWN`/`REFERENCE_KIND`, `CONSTRAINT_CONFLICT` (something that can never be so) or `SCHEMA`.

**Conditions over the social world (P22.8; written, not built, not run).** [ADR 0086](adr/0086-conditions-read-the-social-world.md) adds
these atoms. They work wherever a condition does: in quests, topics, rumors and lives.

| Atom | It holds when |
| --- | --- |
| `{"met": "mara"}` | The player's character has seen this person |
| `{"spokenWith": "mara"}` | The character has said something to them |
| `{"companion": "mara"}` | They travel along now. Their relationship must declare `companion` |
| `{"bond": {"npc": "mara", "dimension": "trust"}}` | A number, the value of that dimension now, inside its bounds. Compare it: `{"ge": [{"bond": …}, 5]}` |
| `{"bondStage": {"npc": "mara", "id": "friends"}}` | This stage of the bond has begun. It is never taken back, even while the bond is strained |
| `{"promise": {"to": "mara", "status": "open"}}` | At least one promise of the character to them is `open`, `kept`, `broken` or `released`. One that the character only says they kept does not count as `kept` |
| `{"knows": {"of": "mill", "fact": "owner"}}` | The character knows this fact. `of` is the place or person that declares it and is always written |
| `{"heard": {"of": "mill", "fact": "owner"}}` | The character has heard it, as a rumor or as something known |
| `{"encounterEnded": {"encounter": "ambush", "verdicts": ["escape", "agreement"]}}` | This fight was settled at least once with one of these verdicts; without `verdicts`, at all |
| `{"momentOver": "lantern"}` | This moment is over for good: the player chose, the default way out holds, or it only told something (P22.11) |
| `{"chose": {"moment": "lantern", "choice": "light"}}` | The moment ended with this choice; `otherwise` stands for the default way out |
| `{"succeeded": "climb-wall"}` | The character brought off this activity at least once. It must have a `check` (P22.12-A) |
| `{"contest": {"npc": "ines", "id": "key", "result": "won"}}` | This contest was `won`, or was `lost` at least once (P22.12-B) |

`met`, `spokenWith`, `promise`, `encounterEnded` and `momentOver` may name people, fights and moments of a dependency; the others only those of
this pack (`SCHEMA`). A stage, dimension, fact, choice or contest that is not declared is `REFERENCE_UNKNOWN`. `companion` for somebody who never travels along, a bond
with somebody who has no `relationship`, and `knows` for a rumor whose `truth` is not `true` are `CONSTRAINT_CONFLICT`, because they
could never hold. `verdicts` takes the words of `encounter-ended` above, each once.

- What the command itself says, settles, chooses or brings off counts at once: a quest that waits for `spokenWith` opens with the words themselves. The value of a
  bond, who travels along, who is seen on arrival and how a promise ended count from the next command.
- A quest that opened, a rumor that started and a life that changed stay so when the bond falls again. A topic is offered only while its
  condition holds, so for something that must not disappear ask for a `bondStage` and not for a value.
- The compiler does not find a circle, such as the scene of a stage that waits for that stage. Such a condition never holds.
- A quest that waits for a feeling tells the player something about it. Name it for what happens, not for the value.

Example: Mara asks for help once the two are friends, or as soon as the player has got away from the ambush.

```json
"availableWhen": {"any": [{"bondStage": {"npc": "mara", "id": "friends"}},
  {"encounterEnded": {"encounter": "ambush", "verdicts": ["escape"]}}]}
```

**Time and rest (P10.4).** A location link may declare `minutes` (an integer 0..1,440, default 0): the in-world time a move along that link takes. A `rule` definition of `ruleType: rest` lists `policies` (1..16), each with `id`, `name`, `minutes` (1..1,440), an optional `locationTag` (the player's location must carry that tag), `interruptionChancePercent` (0..99, default 0), up to eight `restores` (`resource`, `amount` 1..1,000,000; the resource must be declared by a `resources` rule of the pack and is restored up to its maximum) and up to eight `removesConditions` (condition references). A policy must restore a resource or remove a condition; policy IDs are unique within the pack, and restored resource keys belong to the declaring pack's vocabulary like ability costs. Rest rules are validated after the other rules because they read the resource vocabulary. See [ADR 0026](adr/0026-bounded-world-clock-travel-duration-and-rest.md) and [rest](10-gameplay-modules.md#8-rest-recovery-and-defeat).

**Calendar (P22.10; written, not built, not run).** A `rule` definition of `ruleType: calendar` says what the adventure calls its days and
when a playthrough begins ([ADR 0094](adr/0094-a-calendar-names-the-moments-of-the-one-clock.md)). A pack declares at most one, and it must
have at least one of these parts:

| Field | Meaning | Without it |
| --- | --- | --- |
| `partsOfDay` | 2..8 of `{id, name, from}`, `from` as `HH:MM` in strictly increasing order. The last one lasts past midnight until the first one begins | `morning` 05:00, `afternoon` 12:00, `evening` 18:00, `night` 22:00 |
| `weekdays` | 2..14 of `{id, name}` in their order | Days have only a number |
| `months` | 1..24 of `{id, name, days}`, `days` 1..400. After the last month a new year begins | No dates |
| `start` | `time` (`HH:MM`), `weekday`, `month`, `day` of the month and `year` (0..99,999) of the first day, each optional. `weekday` needs `weekdays`; the others need `months`. An empty `start` is refused | 00:00, the first weekday, the first day of the first month, years not counted |
| `events` | 1..64 of `{id, name, description?, day, time?, announce?, place?}`, below | Nothing happens by date |

```json
{"id": "rules.calendar", "kind": "rule", "data": {"ruleType": "calendar",
 "partsOfDay": [{"id": "day", "name": "Day", "from": "06:00"}, {"id": "dusk", "name": "Dusk", "from": "18:00"},
  {"id": "dark", "name": "Dark", "from": "21:00"}],
 "weekdays": [{"id": "toil-day", "name": "Toil Day"}, {"id": "market-day", "name": "Market Day"}],
 "months": [{"id": "thaw", "name": "Thaw", "days": 30}, {"id": "frost", "name": "Frost", "days": 28}],
 "start": {"time": "18:30", "weekday": "market-day", "month": "frost", "day": 3, "year": 412}}}
```

Names have at most 40 characters and are translated like other nested names (`/partsOfDay/dusk/name`). A day begins at midnight: the weekday
and the date change then, even while the night goes on. The start hour is where the clock of a new campaign begins, and people with a
`schedule` start where it puts them at that hour; their `location` is still the place at 00:00. Two packs of one adventure cannot both have a
calendar: such an adventure compiles but starts no campaign, so a pack meant for others should not declare one.

A dated event (P22.10-B) happens once, whatever the player does. `day` counts the days of the campaign from 1, whatever the calendar calls
them, `time` is `HH:MM` (00:00 without it), and the moment must be after the start. `name` has at most 80 characters and `description`, the
words the player is told, at most 400; both are translated (`/events/<id>/name`, `/events/<id>/description`). `place` is a location.
`announce` says who knows of it:

| `announce` | Before | When it happens |
| --- | --- | --- |
| `before` (default) | Listed under "What is coming", with its place | The player is told once |
| `then` | Nothing | The player is told once |
| `never` | Nothing | Nothing; only conditions see it |

An event that is told cannot name a secret location of the pack (`CONSTRAINT_CONFLICT`). The event itself changes nothing: a quest, a life or
a topic waits for it with the condition `happened`.

```json
{"events": [{"id": "night-market", "name": "Night Market", "description": "Stalls open by lantern light.", "day": 3, "time": "18:00",
  "place": "square"}, {"id": "low-tide", "name": "Low Tide", "day": 4, "announce": "never"}]}
```

**Activities (P22.10-C; written, not built, not run).** A `rule` definition of `ruleType: activities` lists 1..32 `activities`, things the
player can spend time on at a place ([ADR 0095](adr/0095-an-activity-is-what-the-author-offers-at-a-place.md)). IDs are unique in the pack.

| Field | Meaning | Without it |
| --- | --- | --- |
| `id`, `name` | At most 80 characters for the name | Required |
| `description` | What the character does, at most 400 characters. The player reads it before and the narrator gets it afterwards | Only the name is told |
| `minutes` | 1..1,440, the time it takes | Required |
| `place` or `locationTag` | One location, or the tag a location needs; never both | It can be done everywhere |
| `partsOfDay`, `weekdays` | Names of the pack's calendar (or the engine's parts of the day) in which it can begin | It can begin at any time |
| `when` | A condition like that of a quest. Until it holds nobody hears of the activity | It is always offered |
| `costs` | Up to 8 of `{resource, amount}`, at least 1 | It costs nothing |
| `items` | Up to 4 of `{item, quantity}`, 1..999 units used up, 1 by default, and at most 16 full stacks of the item (`RANGE`). A worn item is never taken | It uses up nothing |
| `effects` | What comes of it for the character: `heal`, `modifyResource`, `createItem` and `conditional`. `heal` needs a `combat` rule in this pack (`CONSTRAINT_CONFLICT`). All branches together create at most 64 units (`RANGE`) | Only time passes |
| `limit` | `{times, every}`: 1..99 times each `day` or in the whole `campaign` | As often as the player likes |
| `check` | How it can fail (P22.12-A), see below | It always gives what the author wrote |
| `reveals` | Up to 4 facts the character finds out, `{of, fact}` each (P22.12-C), see below | It finds nothing out |

```json
{"id": "rules.activities", "kind": "rule", "data": {"ruleType": "activities", "activities": [
 {"id": "help-stall", "name": "Help at the stall", "description": "You carry crates and call out prices until the lamps are lit.",
  "minutes": 120, "place": "market", "partsOfDay": ["afternoon"], "costs": [{"resource": "vigor", "amount": 2}],
  "effects": [{"type": "createItem", "item": "coin", "quantity": 4}], "limit": {"times": 1, "every": "day"}}]}}
```

Name and description are translated (`/activities/<id>/name`, `/activities/<id>/description`). An activity of this place that is closed now is
listed with the reason: its hours, its limit, or what is missing. Conditions count it with `timesDone`, for example for a quest that ends when
the player helped three times. Give anything that pays more than it costs a limit, because nothing else keeps it from being repeated.
The weekday is that of the moment an activity begins, so after midnight it is the next day's; a meeting goes by the day on which its part of
the day begins. Costs and healing work for characters of the same pack only, as with abilities.

**Attempts (P22.12-A; written, not built, not run).** An activity with a `check` may fail
([ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md)). Two ten-sided dice, the attribute, the rank of the skill and what helps
or hinders have to reach the difficulty. The player reads the difficulty, the bonus with its reasons and the exact chance before confirming.

| Field | Meaning | Without it |
| --- | --- | --- |
| `attribute` | One attribute of this pack, with its value at that moment. A character whose creation profile does not have it is not offered the attempt | Required |
| `skill` | One skill; whoever has not learned it adds nothing | No skill counts |
| `difficulty` | `routine` 8, `demanding` 12, `difficult` 16, `severe` 20 or `exceptional` 24 | Required |
| `modifiers` | Up to 4 of `{id, when, amount, why}`: a condition, -3..3 but not 0, and a reason of at most 80 characters, which the player reads while it counts. All together count for 3 at most | Nothing helps or hinders |
| `success`, `failure` | What is told, at most 300 characters each | Required |
| `setback` | What happens after a failure, with the effects an activity may have | Only the time and the price are lost |

```json
{"id": "climb-wall", "name": "Climb the mill wall", "minutes": 20, "place": "mill", "costs": [{"resource": "vigor", "amount": 1}],
 "effects": [{"type": "createItem", "item": "coin", "quantity": 3}], "limit": {"times": 1, "every": "day"},
 "check": {"attribute": "might", "skill": "climbing", "difficulty": "demanding",
  "modifiers": [{"id": "dark", "when": {"partOfDay": "night"}, "amount": -2, "why": "It is dark"}],
  "success": "You pull yourself over the edge and find a purse in the gutter.", "failure": "A stone gives way and you slide back down.",
  "setback": [{"type": "modifyResource", "resource": "vigor", "amount": -1}]}}
```

- `effects` of the activity happen only after a success. Time, `costs` and `items` are gone either way, and every try counts for the `limit` and
  for `timesDone`. `{"succeeded": "climb-wall"}` holds once it was brought off.
- With the bonus a character brings, 0, 2 or 4, a demanding attempt succeeds 45, 64 or 79 times out of 100. What is certain is not rolled. What no
  dice could bring off is listed with that reason and cannot be tried.
- A failure must leave the story a way on. Do not make an attempt with a `limit` in the campaign the only way to something the player needs.
- Write `why` without a full stop, because it stands in a list, and keep secrets out of it. `success` and `failure` are read only when it went so.
- They are translated with `/activities/<id>/check/success`, `/activities/<id>/check/failure` and `/activities/<id>/check/modifiers/<id>/why`.

**Investigations (P22.12-C; written, not built, not run).** An activity can find something out, and a quest can ask a question
([ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)).

- `reveals` of an activity takes entries like those of a topic, but `of` is always written: the place or person of this pack that declares the
  fact (`REFERENCE_UNKNOWN`). Each fact is named once (`DUPLICATE`), and a rumor only when its `truth` is `true` (`CONSTRAINT_CONFLICT`). With a
  `check` the character finds it only when the attempt succeeds.
- The player reads whether there is something new to find out, not what. The text of the fact is what they read afterwards, so write it as
  something one can see or conclude.
- An objective of a quest takes `"discovery": {of, fact}` in place of `when` (both are `CONSTRAINT_CONFLICT`). Write its `description` as the
  question. While the quest is under way it is met as soon as the character knows the fact, whoever told it, and the quest then shows the fact
  as the answer. What a change of a life shows counts from the next command on.
- A discovery needs at least **three ways**, with `"optional": true` one (`CONSTRAINT_CONFLICT`). A way is another person with a topic that
  reveals the fact, or another activity that finds it. Several topics of one person are one way. A way whose condition asks for the fact itself
  is none, also when it asks through other facts, or for one that is only ever learned together with the answer.
- One of the ways must be **lasting**: a person, an activity without a `check`, or one whose `limit` is not for the whole campaign. If its
  condition asks for another fact, that one needs a lasting way too.
- The compiler does not look at other conditions. Do not let all three ways wait for the same event, person or place.
- All quests of a pack have at most 64 discoveries (`LIMIT`).

```json
"objectives": [{"id": "who", "description": "Who cut the nets?", "discovery": {"of": "harbor", "fact": "culprit"}}]
```

```json
{"id": "search-pier", "name": "Search the pier", "minutes": 30, "place": "harbor", "reveals": [{"of": "harbor", "fact": "culprit"}],
 "check": {"attribute": "might", "difficulty": "demanding", "success": "Behind a crate you find a knife.",
  "failure": "The tide has taken what there was."}}
```

**Meetings (P22.10-D; written, not built, not run).** An NPC with a `schedule` may list 1..4 `meetings`, the places where it agrees to meet the
player ([ADR 0096](adr/0096-a-meeting-is-a-promise-with-a-place-and-a-beginning.md)). Without a schedule the field is `CONSTRAINT_CONFLICT`,
because the schedule is what the NPC goes back to.

| Field | Meaning | Without it |
| --- | --- | --- |
| `place` | A location, named once for each NPC. It is never a secret one (`CONSTRAINT_CONFLICT`), because the player is told of it | Required |
| `partsOfDay`, `weekdays` | Names of the pack's calendar (or the engine's parts of the day) the player can choose from | Every part of every day |
| `when` | A condition like that of a quest. When it does not hold the NPC says no | The NPC always agrees |

```json
"schedule": [{"from": "00:00", "location": "mill"}, {"from": "08:00", "location": "market"}],
"meetings": [{"place": "bridge", "partsOfDay": ["evening"], "when": {"spokenWith": "ines"}}]
```

The player is offered every matching part of a day of the next seven days, at most 28 for a place. A yes is a promise to be there while that
part of the day lasts, and the NPC is there for as long, whatever its schedule says. Being there keeps the promise; when the time is over
without it the promise is broken, which counts for the causes `promise-kept` and `promise-broken` of a bond and for the condition about
promises. The player reads that the NPC said no, but not why: let a topic or a description hint at it. A part of the day that is long is easy to
keep, a short one is not.

**Contests (P22.12-B; written, not built, not run).** An NPC may list 1..4 `contests`, what the player can win them over for
([ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)). It is a race: four steps of progress win, three of strain lose. Every step
is the player's choice among the ways the author wrote, and the page shows how it stands, what each step is rolled with and the chance to win.

| Field | Meaning | Without it |
| --- | --- | --- |
| `id`, `name`, `opening` | A lowercase identifier of this NPC's own, what is at stake (80 characters), and how the NPC faces the player (400) | Required |
| `when` | A condition for the whole contest | It can always be tried |
| `approaches` | 1..6 ways to try: `id`, `text` (160), then `attribute`, `skill`, `difficulty` and `modifiers` as in a `check` above; optionally `when`, and `offends` with `why` (80) and its own `when` | Required |
| `wants` | Up to 3 of `{id, text, fact}`: what the player can offer (160) once they know this `fact` of the NPC | Only the dice help |
| `success`, `failure` | What is told at the end, at most 300 characters each | Required |
| `effects`, `setback` | What happens when it is won or lost, with the effects an activity may have | Only the words |
| `againAfterDays` | 1..30 calendar days until a lost contest can be tried again | 1 |

```json
"facts": [{"id": "debt", "text": "Ines still owes the smith for the lantern.", "visibility": "secret"}],
"topics": [{"id": "smith", "ask": "Why does the smith ask for you?", "reveals": [{"fact": "debt"}]}],
"contests": [{"id": "key", "name": "The key of the tower", "opening": "Ines closes her hand around the key.",
  "approaches": [
    {"id": "ask", "text": "Say what you need it for", "attribute": "insight", "difficulty": "demanding"},
    {"id": "threaten", "text": "Say you will take it", "attribute": "might", "difficulty": "routine", "offends": {"why": "Ines was threatened before"}}],
  "wants": [{"id": "pay", "text": "Offer to settle the debt with the smith", "fact": "debt"}],
  "success": "Ines puts the key into your hand.", "failure": "Ines pockets the key and turns away.",
  "effects": [{"type": "createItem", "item": "tower-key", "quantity": 1}], "againAfterDays": 2}]
```

- One approach needs neither `when` nor `offends` (`CONSTRAINT_CONFLICT` otherwise), so the player always has something to try that offends nobody.
  Approaches and wants share their identifiers (`DUPLICATE`).
- With one demanding approach a bonus of 0, 2 or 4 wins 31, 70 or 93 contests out of 100. A known want makes that 46, 80 or 95. An approach that
  always offends wins only 3, 15 or 38. After three wants one success is enough.
- Each want has a fact of its own (`DUPLICATE`), not a rumor unless its `truth` is `true` (`CONSTRAINT_CONFLICT`). Let a topic, somebody
  else or an activity teach the fact: a want that nothing teaches is never offered, and the report warns with `FACT_NOT_TAUGHT`. The words of a
  want are read only by a player who knows the fact.
- An offence strains whether the step helps or not, but not on the step that wins. The player reads `why` before trying. Write it without a full
  stop and keep secrets out of it; the same holds for the `why` of a modifier.
- A contest that is not decided stays where it is, also for days. A won one is over for good. A lost one begins again from nothing after
  `againAfterDays`, wants included. Do not make a contest the only way to something the story needs.
- `{"contest": …}` and the cause `contest-ended` read how it ended. A step is not speech: `spokenWith` and `spoken-to` do not count it.
- All texts are read before the NPC's name is learned, so with `knownAs` a name in them is the warning `NAME_GIVEN_AWAY`. They are translated
  with `/contests/<id>/name`, `/opening`, `/success`, `/failure`, `/approaches/<id>/text`, `/approaches/<id>/offends/why`,
  `/approaches/<id>/modifiers/<id>/why` and `/wants/<id>/text`.

**Defeats (P22.12-D1; written, not built, not run).** An `encounter` may list 1..4 `defeats`, how the story goes on when the player loses it or
surrenders ([ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md)). The first way that holds **when the fight begins** counts, and the
page shows it before the player confirms.

| Field | Meaning | Without it |
| --- | --- | --- |
| `id` | A lowercase identifier of this encounter's own | Required |
| `stakes` | What the player reads before the fight, at most 300 characters | Required |
| `outcome` | What is told after a loss, at most 400 characters | Required |
| `when` | A condition like that of a quest | The way always holds |
| `by` | An NPC of this pack with a `companion` rule, who carries the character out. The way holds only while they travel along and are there | Nobody does |
| `to` | A location of this pack where the character comes to | They stay at the place of the fight |
| `minutes` | 0..1440, how much time passes until then | 0 |
| `health` | 0..999, the Health the character has at least by then | As the fight left it |
| `takes` | Up to 4 of `{item, quantity}`, what is taken from them; `quantity` is 1 when absent | Nothing |
| `owes` | `{to, item, quantity, days}`, what the character owes an NPC from then on (P22.12-D2); `quantity` is 1 when absent, `days` 1..30 is required | Nothing |

```json
"defeats": [
  {"id": "carried", "by": "ines", "stakes": "Ines would get you out of there.",
   "outcome": "Ines drags you up the bank and does not let go before the mill.", "to": "mill", "minutes": 60, "health": 6},
  {"id": "robbed", "stakes": "They want your purse, not your life.",
   "outcome": "You wake up in the ditch. The purse is gone.", "to": "road", "minutes": 180, "health": 4,
   "takes": [{"item": "coin", "quantity": 20}]}]
```

- Exactly the last way has neither `when` nor `by` nor `owes`; anything else is `CONSTRAINT_CONFLICT`. An `id` or an item named twice is `DUPLICATE`.
- `to` is a location of this pack (`REFERENCE_UNKNOWN`; `SCHEMA` for one of a dependency). It is another one than the encounter's, not
  `secret`, and has a link with `"accessible": true` to a place that is not secret (`CONSTRAINT_CONFLICT`). Nobody should wake up where they
  cannot leave.
- `by` is an NPC who can travel along (`CONSTRAINT_CONFLICT`). They count if they did so when the fight began.
- `quantity` is at most 999, and at most sixteen stacks of the item (`RANGE`). Whoever has fewer loses what they have. Worn things are
  never taken, nor what the page did not show as at stake, and the money of a pack is an item like any other.
- `owes` leaves a debt ([ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)): `"owes": {"to": "bailiff", "item": "coin", "quantity": 20, "days": 5}`. `to` is an NPC of
  this pack (`REFERENCE_UNKNOWN`; `SCHEMA` for one of a dependency) and not `secret` (`CONSTRAINT_CONFLICT`); `quantity` has the bounds of `takes`
  (`RANGE`). The compiler does not see the stacks of a dependency's item; there the debt is cut to sixteen of them when the playthrough reads the
  pack. The way holds only while that person is alive, not away and not captive, and is not owed the same item already. The character pays
  everything at once, in person. Let the person be found somewhere and let the item be earned: the compiler checks neither. What a debt that is
  not paid brings is written with the condition `promise` and with the bond cause `promise-broken`.
- Give `health` at least 1 when the character should be able to go on. Without Health above the minimum they cannot begin another fight.
- The player reads `stakes` together with the place, the time and what could be taken now. Write what the character can guess, keep secrets for
  `outcome`, and let the two agree: the compiler cannot compare them.
- A surrender always comes from terms the player accepted. If those promise something else than a lost fight does, say so in both texts.
- Without `defeats` the character stays where they are, nothing is taken, and Health stays as it is.
- The texts are translated with `/defeats/<id>/stakes` and `/defeats/<id>/outcome`.

**Moments (P22.11-A, B and C; written, not built, not run).** A definition of the kind `anchor`, in a file of the category `anchors`, is a short scene that
begins by itself when everything it needs is so, and that may ask the player for a choice ([ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)). A pack
has at most 64 (`LIMIT`).

| Field | Meaning | Without it |
| --- | --- | --- |
| `name`, `opening` | What it is called (80 characters) and what the player reads when it begins (600) | Required |
| `brief` | How the narrator should tell it, at most 400 characters: the mood, what to dwell on, what somebody does with their hands (P22.11-B) | The narrator has only the opening |
| `with` | Up to 4 NPCs of this pack who have to be there. None of them is a secret one (`CONSTRAINT_CONFLICT`) | It needs nobody |
| `place` or `locationTag`, `partsOfDay`, `weekdays`, `when` | As for an activity | Everywhere, always |
| `priority` | 0..100. Of several moments that could begin, the higher one does; of equals, the one whose ID comes first | 0 |
| `choices` | Up to 4, in the order the player reads them (below) | It only tells something, and is over |
| `offers` | 1..3, how often it can begin while the player does not choose, each time on a later day | 3 |
| `exchanges` | 1..12, how many commands the player has for the choice | 4 |
| `otherwise` | What the player reads when it passed for the last time, at most 400 characters. It has no effects | It passes silently |
| `ending` | Only without `choices`: `{route, epilogue}`, what makes it an ending of the story (P22.11-C, below) | It is no ending |

| Field of a choice | Meaning | Without it |
| --- | --- | --- |
| `id` | Unique in the moment, never `otherwise` | Required |
| `text`, `outcome` | What the player decides (120 characters) and what follows from it (400) | Required |
| `when` | A condition; until it holds the choice cannot be made | It is always open |
| `costs`, `items`, `effects` | As for an activity | It costs and changes nothing |

```json
{"id": "lantern", "kind": "anchor", "data": {"name": "The Last Lantern", "with": ["ines"], "place": "bridge", "partsOfDay": ["evening"],
  "opening": "Ines holds out the last lantern. \"One of us should carry it over.\"", "brief": "Quiet. The river is louder than they are.",
  "when": {"spokenWith": "ines"}, "offers": 2,
  "otherwise": "Ines carries the lantern over the bridge alone.", "choices": [
    {"id": "carry", "text": "Carry it yourself", "outcome": "You reach the far side with the light still burning.",
     "costs": [{"resource": "vigor", "amount": 1}]},
    {"id": "leave", "text": "Leave it to her", "outcome": "She nods and goes ahead."}]}}
```

- One choice at least has no `when`, `costs` or `items` (`CONSTRAINT_CONFLICT`), so a player who is asked can always answer. `offers`, `exchanges`
  and `otherwise` without choices are `CONSTRAINT_CONFLICT` too.
- A moment passes when the player does other things for `exchanges` commands, leaves the place, or its hours or people are gone, and when a fight
  begins. Then nothing is decided yet, unless it was the last offer.
- Every text can be translated (`/name`, `/opening`, `/brief`, `/otherwise`, `/choices/<id>/text`, `/choices/<id>/outcome`,
  `/ending/epilogue`) within the same limits. None of them is public before the moment comes. Write only what the character can see, and no name the player may not know yet.
- The player never reads the `brief`, but the narrator has it while the moment waits, so it can shine through: put no secret in it, and nothing
  about what a choice brings. The narrator is told of the choices without a `when`. One with a `when` is only on the page, while it is open.
- The people of `with` remember what the player decided, and a moment that only tells something. One that passes is not remembered,
  nor is one without `with`, whoever is standing there.
- What is worth remembering is a condition away: a quest, a topic, a change of a life or another moment can wait for `chose`, and a bond for
  `moment-chosen`. An ID that a playthrough has seen keeps its meaning, so give a rewritten moment a new one.
- A condition that never stops holding suits a moment better than one about the present, because a player may be elsewhere when it becomes so.

**Endings (P22.11-C; written, not built, not run).** An ending is a moment that tells how a route of the story came out
([ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md)). `epilogue` is required, at most 800 characters, and follows the
opening at once. `route` is an ID of your own; without it the ending belongs to `main`.

```json
{"id": "light-kept", "kind": "anchor", "data": {"name": "The Light Is Kept", "place": "bridge",
  "opening": "On the far bank somebody lights a second lantern.", "when": {"chose": {"moment": "lantern", "choice": "carry"}},
  "ending": {"route": "lanterns", "epilogue": "From now on there is a light on both banks, and nobody asks who began it."}}}
```

- An ending has no `choices` (`CONSTRAINT_CONFLICT`). Put the decision into a moment of its own and let the ending wait for it with `chose`.
  When everything else holds, the two come with the same command.
- A route ends once. Give the endings that exclude each other the same `route`; the first that comes closes it, and of two that could begin the
  one with the higher `priority` does. Every route of a pack can end, and so can those of its dependencies.
- The campaign goes on. Nothing is locked and no quest is closed, so write an epilogue that is still true the next morning. What should be
  different afterwards can ask for `momentOver` with the ID of the ending.
- The book keeps the name and the epilogue of an ending that was reached. No screen says how many there are.

**Quest semantics (P10.3).** The engine evaluates quest predicates over committed state ([ADR 0025](adr/0025-quest-lifecycle-objective-predicates-and-one-time-rewards.md)). `initialStatus: undiscovered` becomes `available` in the first evaluation where `availableWhen` holds, and always when it is absent, so an author who wants a gated quest writes the predicate. `visibility: secret` makes the quest hidden background content: the engine starts it as soon as it is available, the player cannot address it, and only its ending is public. Objective `when` predicates are evaluated in authored order; outcomes in authored order, and the first that holds ends the quest (`success` and `alternative` complete it, `failure` fails it). `optional` on an objective is informational: it gates nothing unless a predicate names it. An outcome may reward at most 32 item units in total (the compiler reports `LIMIT`); rewards naming the same item are merged and granted once, to the protagonist, under the source key `quest:<id>:outcome`. `visited` is true for every location the player has been recorded at and for the current location; `possesses` counts units across all the player's stacks. Consequence texts are not yet shown by any screen.

**Quest reputation (P15.2-A).** An outcome's `settlement` may also list up to 8 `reputation` entries `{faction, delta}`: one per faction reference, with a non-zero integer `delta` within -25..25. Violations are `SCHEMA`, `DUPLICATE`, `REFERENCE_UNKNOWN` or `REFERENCE_KIND`. The player's standing with a faction is the sum of the changes of the outcomes that ended quests, clamped once to -100..100. It starts at zero and has no storage of its own ([ADR 0051](adr/0051-faction-reputation-is-derived-from-quest-endings.md)). Only the outcome that ended a quest counts.

Effect types are `damage`, `heal`, `move`, `applyCondition`, `removeCondition`, `modifyResource`, `reveal`, `createItem` and `conditional`; amounts are expressions whose derived interval must stay inside the effect's bounds. A `conditional` branches on an actor boolean expression into `then`/`else` lists. Nesting is limited to 4 levels and each top-level list to 20 effect nodes including nested ones. Timing (`pre`/`post`) is inherited from the enclosing conditional, and a contradicting nested timing is `SCHEMA`. Ability targets use `self`, `single`, `multiple` or `area` with `maxTargets` 1..8. Conditions define stacking (`none`, `refresh`, `stack`), `durationRounds`, up to 8 attribute-unique modifiers in −100..100, and tick effects. Ability prerequisite chains, conditions applied by condition ticks, and quest predicates that unconditionally require another quest (not one alternative of a multi-way `any`, nor under `not`) form dependency graphs; a cycle is a `CYCLE` error whose message lists the path (`Cyclic quest dependency: a -> b -> a`). A quest predicate may read its own objectives without creating an edge.

**Item values and use contracts (P10.2).** An item may carry an integer `value` (1 to 1,000,000 trade units; absent means the item is unpriced and cannot be traded) and a `use` object: `consumes` (boolean, default `true`: one unit is used up), an optional `target` (`policy` `self`, `single`, `multiple` or `area`, `maxTargets` 1..8, default `self`) and `effects`, a non-empty list in exactly the grammar, node budget and timing rules of an ability's effects (there are no costs and no prerequisites). A `createItem` effect names an `item` and may carry `quantity` 1..99 (default 1 per recipient). Value, rarity, artwork and prose never substitute for each other: only `value` prices an item, only `use` makes it usable. The engine executes `modifyResource`, `createItem` and `conditional` nodes; the other types are refused when the item or ability is used ([P10.2 intentions](07-turn-protocol.md#p102-item-intentions), [ADR 0024](adr/0024-atomic-item-commands-and-source-linked-creation.md)). Existing packs and their content hashes are unchanged.

## 8. AI generation policy

Per category, select `disabled`, `catalogOnly`, or `bounded`. A bounded policy defines eligible tags, existing templates, numerical ranges, maximum new entities per scene, allowed novelty, forbidden contradictions, knowledge scope, budget, and approval behavior.

Generated additions remain proposals until validated and committed. Record generation profile, content source, base revision, references, and assigned campaign ID. The same named NPC must resolve to an existing identity when appropriate. A later scene must retrieve the admitted definition rather than generate the person again.

Presentation policy separately selects `disabled`, `catalogOnly` or `bounded` scene/portrait/item art, authorized style/reference assets and generation budgets. Artwork belongs to the admitted entity/appearance identity, is durably saved and reused, and never changes mechanical definitions. Pack-defined rarity tiers carry stable IDs, localized names and accessible presentation tokens; any mechanical effect or pricing rule must be explicit supported rules data. See [presentation assets](23-presentation-assets.md).

P04.3 compiles the manifest's `generationPolicy` file into an immutable `GenerationPolicy`. `categories` maps `locations`, `factions`, `npcs`, `items`, `abilities`, `conditions`, `quests` or `encounters` to a `mode`. Categories that are absent are disabled. A `bounded` category requires `maxNewPerScene` (1..8) and `maxNewPerCampaign` (≥ the scene budget, ≤ 1,000), and may list `tags`, authored `templates` of the category's kind, and up to 16 numeric `ranges` (`{min,max}`). `constraints` lists `required` entity IDs, `fixed` entries (`entity` plus the authored `fields` generation may not touch) and `excludedTags`. Constraints may only name this pack's own definitions, and a fixed field must already be authored. An excluded tag that a bounded category allows, or that a required entity carries, is `CONSTRAINT_CONFLICT`. The pure `GenerationGate` checks proposals against the compiled pack. `checkNew` rejects disabled/catalog-only categories, authored IDs, exhausted budgets, tags/templates/ranges outside policy, excluded tags and unauthored references. `checkFill` rejects fixed fields and any field already authored. `checkRetire` rejects removing a required entity. It reports every violation at once. Runtime callers arrive with scene generation (P10/P12).

In combat, generated mechanics must use supported templates/effects and fit the frozen budget. Codex cannot invent an ability that bypasses the player's only available defense or retroactively increase a monster's HP. Secret content cannot be hinted by a public media cue.

## 9. Import and compilation pipeline

P06.5 can project sealed originals into separate private specification/authored-media
folders when `engine.workspaces.root` is configured. Registration commits PostgreSQL
first, then publishes an atomic revision directory; projection failure leaves the
sealed registration intact and an identical retry reconciles it. Startup rebuilds
missing directories from the same canonical bytes. These files are not editable
pack authority, player exports or public assets; see [workspace storage](25-adventure-workspaces.md#2-separate-managed-folders).

P04.4 implements `PackStaging.directory(Path)` and `archive(InputStream)` followed
by `PackRegistry.preview(adventureId, staged)` or `register(adventureId, staged)`.
Staging buffers bytes in memory without extraction or execution; its inventory
has a private constructor and defensive byte-array copies. Preview compiles and
returns a deterministic report without writes. No import endpoint or UI is exposed.

P16.1-A adds `PackDiagnostics.validate(adventureId, staging)`, the author's validation report over this same pipeline.
It runs the staging step, the parser and the preview, and returns the first blocking diagnostic as data instead of
throwing it. The diagnostic carries its stage (`STAGING`, `PARSING` or `COMPILATION`), its code, its file, line, column
and pointer, and its explanation. A valid result carries the preview's import report and warnings. When the manifest
parses, the report also shows how the version compares with registered versions of the same pack, and the state of each
declared dependency (section 11). Nothing is written. Staging diagnostics name only the sanitized logical file, because
no document exists yet. As with the preview, there is no endpoint or UI yet.

1. Stage the owner-selected directory/archive in a non-executable area.
2. Reject absolute paths, `..` traversal, symlinks/reparse points, case collisions, executable payload types, oversized or explosive archives, and remote includes.
3. Parse with safe YAML 1.2 core-schema and JSON settings. Prohibit tags and object construction, reject anchors, aliases, merge keys, and duplicate keys (contract 1 allows no aliases), and bound nesting and file count.
4. Validate manifest and individual definition schemas, preserving filename/line/field locations.
5. Resolve dependencies and cross-file references; detect duplicate IDs and unsupported versions.
6. Validate rules, effect graphs, expressions, creation budgets, quest cycles, and initial invariants.
7. Validate asset paths/types/hashes and the required nonempty license/authorship declarations; these declarations do not prove rights.
8. Detect direct mechanical contradictions and issue warnings for unverifiable narrative ambiguity.
9. Produce a normalized immutable pack revision and an import report.
10. Register only if no blocking errors remain. Preview is read-only; activation requires the owner's import action.

Default staging limits are 100 MiB compressed, 250 MiB expanded, 2,000 files,
4,000 total file/directory entries, 32 MiB per file, and 50:1 expanded bytes to
whole archive bytes. Text categories have a further 1 MiB parser limit, including
Markdown. `PackStaging.Limits` can tighten budgets for callers/tests; parser and
media ceilings still apply. Actual reads/inflation enforce budgets independently
of declared lengths. Concurrent imports need a future request-level memory budget;
the per-pack limits are not a bound on process-wide memory.

Portable logical names are ASCII, at most 240 characters and 16 path components.
Each component starts with an ASCII letter, digit or underscore and otherwise
contains only letters, digits, underscores, dots and hyphens; trailing dots and
Windows device names (including stems before extensions) are forbidden. Paths
cannot be absolute, contain backslashes/drive prefixes, dot traversal or empty
components. File and directory-prefix spellings must agree under case folding;
files cannot shadow directory names. Diagnostics contain bounded logical names,
never host source paths. Directory staging rejects links/junctions/special files
and opens files without following final links. The owner-selected source tree
must remain under owner control and quiescent: portable JDK path traversal does
not prevent another local process replacing an intermediate directory during
the walk. Use the in-memory ZIP boundary for untrusted distributed content.

ZIP accepts only stored/deflate, single-disk, nonencrypted, non-ZIP64 entries with
portable ASCII names. Central and local names, methods, flags, CRCs, sizes and
streaming descriptors must agree. Local records must be contiguous with no
overlap, prefix or hidden entries; every deflate stream must finish and consume
all compressed bytes. Links, special files, directory payloads, unknown flags,
truncation and CRC mismatches fail closed. A single top folder containing the
manifest is stripped only when every entry belongs to it; its name and ZIP
metadata do not enter the content hash. Extra fields never override entry names
or trigger filesystem writes. [ADR 0018](adr/0018-protected-pack-registration.md)
records the accepted subset and storage decision.

Assets allow PNG, JPEG, WebP, Ogg, MP3 and WAV with matching extension and magic
bytes; SVG, HTML, scripts, fonts and nested archives are refused. Images must
declare sides of 1..8,192 and at most 32 Mi pixels. Inspection is bounded header
validation, not full codec validation or a decompressed-memory guarantee. Future
decoding/serving must impose allocation, frame/duration and audience restrictions,
validated MIME and `nosniff`; there is no media-serving API yet.

Registration locks the owning adventure, compiles against only its already sealed
local dependencies, and stores original bytes, file hashes, revision coordinates,
exports and an import report in one PostgreSQL transaction. Same ID/version/hash
returns the existing revision; different bytes require a new version. Legacy
metadata without a sealed inventory cannot satisfy a retry (`UNSEALED_REVISION`).
V7 file/report triggers reject updates/deletes and serialize file insertion and
sealing on the revision row under READ COMMITTED; other write isolation levels
are rejected. A seal checks count/total size, each file's digest/size is recomputed
by the database, and late insertion is forbidden. Failed sealing rolls back the
entire registration. `PackRegistry.files` verifies the full content hash on reload.

Report version 2 adds localization coverage to the version-1 pack/ruleset
coordinates, source locale, file hashes,
sizes/categories/media types/dimensions, definition counts and compiler warnings.
V8 accepts versions 1 and 2 without rewriting seals; identical re-imports retain
the original report, while a new preview can report current coverage. It excludes host paths, timestamps and archive metadata; PostgreSQL JSONB may
reorder object keys without changing its meaning. The provisional ruleset hash
frames the ruleset ID/version and sorted policy profiles with SHA-256; it is a
contract descriptor until P07 pins executable mechanics, not a kernel code hash.

The P04.1 in-memory boundary enforces at most 2,000 files/250 MiB total,
1 MiB per text file (including Markdown), depth 32, 20,000 nodes including mapping
keys, 65,536 UTF-16 units per scalar, 128 source characters per number and exact
decimal scale magnitude at most 1,000. YAML uses parser events and an explicit
[YAML 1.2 core resolver](https://yaml.org/spec/1.2.2/#1032-tag-resolution), never
the library's YAML 1.1 scalar resolution or object constructors. `yes/no/on/off`,
timestamps and `1:30` remain strings; `0777` is decimal 777, `0o17` is 15.
Nonfinite numbers and YAML directives are rejected as contract restrictions;
quoted scalars stay strings. JSON is strict RFC syntax with one root, no comments,
trailing commas, duplicate/merge keys or unpaired Unicode surrogates. Diagnostics
carry a stable code, relative filename, one-based line/column and RFC 6901 pointer;
raw parser messages and source snippets are not returned. Markdown is returned as
unrendered text; future rendering must preserve the HTML/remote-fetch restrictions.

## 10. Diagnostic examples

| Condition | Required diagnostic |
| --- | --- |
| Ability references an unknown resource | File, ability ID, field path, missing resource ID, supported alternatives |
| Item requires an undefined equipment slot | Item ID and missing slot reference |
| Starting loadout violates hand capacity | Actor profile, conflicting items, source definitions |
| Quest completion depends on itself | Cycle path and affected quest IDs |
| Mandatory scene requires an impossible capability | Entrypoint/anchor path and unsatisfied prerequisite |
| Unsupported module | Module ID, required engine contract version |
| Image path escapes pack root | Path rejected; no host content included in output |
| Same ID/version has changed bytes | Existing/new hashes; require a new release or explicit local development revision |

Do not label a pack valid merely because YAML parses. Narrative reachability cannot always be proved statically; distinguish warnings from guaranteed checks.

P04.3 compiler codes: `engineCompatibility` and `ruleset.version` are SemVer 2.0.0 ranges of 1..4 space-separated comparators (`>=`, `<=`, `>`, `<`, `=`, default `=`); the pack and dependency versions are exact SemVer versions; malformed ones are `VERSION_SYNTAX`. The pack is checked against `EngineContract.current()` (engine 0.1.0, ruleset `skirmish` 1.0.0, provisional until P07, policy profile `standard`; since P15.1-B the module `relationships`, since P15.4-B `creativeAbilities` and since P22.7-D `romance`, none of which takes a `configuration`), giving `INCOMPATIBLE_ENGINE`, `INCOMPATIBLE_RULESET` and `UNSUPPORTED_MODULE`. `HASH_CONFLICT` fires when the catalog already has the same pack ID and version with a different content hash, or when a dependency's declared hash differs from the installed one. Other codes are `CYCLE`, `CONSTRAINT_CONFLICT` and the expression codes from section 7. The only non-blocking result of that task is the `UNREACHABLE_LOCATION` warning (`CompiledPack.warnings()`). It names locations that cannot be reached over links from the entrypoint. Locked links count as reachable, and move effects are ignored, so this is a heuristic rather than a guarantee.

## 11. Author workflow

Write a minimal manifest and world overview. Define character creation and starting situation. Select the default ruleset. Add only content needed for the first scene and set generation boundaries. Run validation, inspect diagnostics, preview a campaign, and perform a short playtest. Revise files, bump version, and import a new revision. Existing campaigns continue on their pinned snapshot.

P16.1-A provides the backend half of the "run validation, inspect diagnostics" steps, with no route or page yet:

- `PackDiagnostics.validate` reports either one located blocking diagnostic, or the import report with its warnings. It
  stops at the first blocking diagnostic, as the compiler does, so fixing one error can reveal the next.
- Version standing: the candidate is `NEW_PACK`, `NEW_VERSION`, `IDENTICAL` (registering again changes nothing) or
  `HASH_CONFLICT` (other bytes under a registered version; bump the version). The report also gives the highest
  registered version and flags a candidate that falls below it.
- Dependency graph: each declared dependency, located at `/dependencies/<index>`, is `SEALED`, `UNSEALED`,
  `HASH_MISMATCH` (with the registered hash) or `MISSING`. A sealed dependency also carries the closure diagnosis of its
  own pinned dependencies (P09.5 codes).
- `PackDiagnostics.versions(adventureId, packId)` lists registered revisions in SemVer order. For each it gives the
  sealed state, report version, whether this build provides its ruleset, and how many campaigns pin it as their root.
  Campaigns that reach it only through a dependency are not counted.

The campaign preview and the playtest steps still have no tool.

Since P16.2-C an author can hand over the pack as one ZIP: `adventure.json` or `adventure.yaml` at the archive root, or inside
one folder as "compress folder" tools produce it, with no `bundle.json`. The import service checks and compiles it like a
[bundle](#14-portable-stories-and-person-to-person-sharing). The ZIP brings no dependency, so every pack that it pins must
already be sealed in the destination adventure. Since P16.2-D the engine takes the file over HTTP
([docs/13](13-api-and-ui.md#import-and-export-routes-p162-d)), and since P16.2-E the
[library page](13-api-and-ui.md#library-page-for-adventure-files-p162-e) offers it. A refused file shows the line to correct.

### 11.1 Manual file authoring guide

An author needs only a text editor. The complete neutral example is the directory
[`manual-authoring-example`](../backend/src/test/resources/packs/manual-authoring-example/) (pack `example:harbor-lamp`
1.0.0, "Harbor Lamp": two linked locations, one attribute, one resource, one skill, one item, one self-recovery ability
and one creation profile, no module, no locale, no asset). `ManualAuthoringExampleTest` compiles it through
`PackStaging`, `PackParser` and `PackCompiler` with no warnings. Copy it as a starting point.

1. **Folder.** One directory is one pack root. `adventure.json` is the manifest; every other distributed file must be
   listed in its `files` array with a `path` and a `category` (`rules`, `locations`, `skills`, `abilities`, `items`,
   `creation`, `generationPolicy`, `lore`, `credits`, `license`, `asset`, `localization`, `textResources`). Prose
   categories (`lore`, `credits`, `license`) need `.md` files.
2. **Identity.** `id` is `namespace:name`; `version` is an exact SemVer. `engineCompatibility` and `ruleset.version` are
   ranges; the example uses the ones the current engine accepts (`>=0.1.0 <1.0.0`, ruleset `skirmish` `>=1.0.0 <2.0.0`).
   Keep `modules` as `[]` unless you need `relationships`, `creativeAbilities` or `romance`.
3. **Definitions.** Each structured file is `{"schemaVersion": 1, "definitions": [...]}`; a definition is
   `{"id", "kind", "data"}`. The `rules.*` ids and `kind: "rule"` entries (attributes, resources, rarity tiers) are the
   ruleset's fixed slots. Every other id is yours, unique inside the pack, and referenced by id, never by display name.
4. **Entrypoint.** `entrypoint.location` and `entrypoint.creationProfile` name definitions of the pack. The creation
   profile's attributes, skills, starting items and abilities name definitions too.
5. **Generation policy.** `generation.json` lists the ids the narrator must keep (`constraints.required`) and which
   categories are `catalogOnly`.
6. **Validate.** Run the pack through `PackDiagnostics.validate` (see above). It stops at the first blocking
   diagnostic, so fix one error and run it again.
7. **Evolve.** The bytes of a released version never change. Any edit, even a newline in `lore.md`, changes the content
   hash. Bump `version` (for example `1.0.1`), validate, and import the result as a new revision. Existing campaigns
   stay on the revision they pinned.

| Symptom | Code | Likely cause and fix |
| --- | --- | --- |
| A starting item, ability, skill or link names something that does not exist | `REFERENCE_UNKNOWN` | A typo in an id. The diagnostic gives the file and pointer, for example `creation.json` at `/definitions/0/data/startingItems/0/item`. |
| A file is in the folder but not in `files` | `FILE_REFERENCE` | List it with a category, or move it out of the pack root (editor notes and backups belong outside). |
| A listed file is absent, a path is duplicated, or the manifest lists itself | `FILE_REFERENCE` | Fix the path or remove the entry. |
| A prose category points at a non-`.md` file | `FILE_TYPE` | Rename the file or change its category. |
| The same id and version are already registered with other bytes | `HASH_CONFLICT` | Bump `version`; a registered version is immutable. |
| The pack asks for an engine or ruleset this build lacks | `INCOMPATIBLE_ENGINE`, `INCOMPATIBLE_RULESET` | Widen or correct the range; see section 10. |
| A locale overlay targets a protected field such as `/visibility` | `TEXT_TARGET` | Overlays may change text fields only (section 15). |
| A version is not valid SemVer | `VERSION_SYNTAX` | Use `MAJOR.MINOR.PATCH`. |

Line endings: keep files in UTF-8; a CRLF/LF change alters the hash like any other edit. Strict JSON has no comments or
trailing commas. `ManualAuthoringExampleTest` reproduces the `REFERENCE_UNKNOWN`, both `FILE_REFERENCE` rows and the
hash change; the other rows are documented from the compiler and registry sources and tested elsewhere
(`NeutralGenreImportTest` for `HASH_CONFLICT` and `TEXT_TARGET`).

A future editor must write this same contract. Its visual form cannot become a second incompatible authoring model.

Author-specified facts, required entities and supported constraints are fixed inputs, not suggestions the narrator can replace. Use stable IDs and supported requirement predicates; generate only permitted missing details within policy/budgets. Missing required technical fields and contradictory constraints are diagnostics, not permission to invent rules. The integrated text/graphical editor, genre examples and fixed/open workflow are in [the later editor roadmap](26-adventure-editor-roadmap.md).

## 12. Engine-generic acceptance

One neutral fantasy exploration pack and one science-fiction salvage pack must differ in vocabulary, world structure, skills, resources, assets, and optional guide/creative-ability settings. Both must run with the same built engine. Neither needs a full authored plot. Shared mechanics can remain AI RPG Skirmish while their presentation and supported numerical configuration differ.

P04.5 supplies [Mosslight Trail and Silent Relay](../backend/src/test/resources/packs/README.md)
as complete contract-1 test-resource directories with explicit inventories,
connected location graphs, creation profiles, abilities, quests, original MIT
map assets and source-language prose. `NeutralGenreImportTest` imports both
unchanged through the same registry and recompiles stored bytes; it also proves
directory/ZIP equivalence, idempotency, adventure-local revision identities and
located rejection of broken references without partial writes. Production source
and the engine contract are unchanged. This establishes the import portion of
QA-01/02, not gameplay or full QA-33. The current contract has no module runtime,
so both packs keep `modules: []`; distinct guide/creative settings and their
behavior remain deferred until supported. (Since P15.1-B and P15.4-B the contract
supports the `relationships` and `creativeAbilities` modules, and since P22.7-D
`romance`; these two fixtures still enable none, and no guide module exists.) P04.6 adds reviewed EN/IT resources
for every approved catalog leaf, source-owned tutorial/quote text and explicit
English quote fallback in Italian. Source-only prose remains outside that coverage.

P14.1-B adds a playable second genre fixture, the
[cyberpunk Neon Alley pack](../backend/src/test/resources/packs/README.md), beside the bundled fantasy
sample. It declares an encounter with a negotiated ending and an escape zone, and an Italian overlay for the opening
text, the names panels show, its two people and the encounter's zone, participant, objective, action and terms text. `CyberpunkSliceTest`
imports it through the registry next to the sealed sample, checks that no definition identity or display name is shared,
and plays the same path in English and Italian without production source change. Both packs still keep `modules: []`.

## 13. Export and migration

Export an admitted campaign-generated NPC or ability only through a review that removes private runtime identifiers, selects rights/provenance, resolves dependencies, and creates stable content IDs. Do not copy the live save into an adventure pack and call it reusable content.

Pack migration is explicit, previewed, backed up, and reference-mapped. Removing an ability used by an active encounter blocks migration until a supported resolution is selected. The engine must never hot-reload changed combat formulas into a fight already in progress.

## 14. Portable stories and person-to-person sharing

An adventure bundle is the reusable story/world definition, distributed as the
existing contract-1 directory or `.zip`: manifest, explicit lore/entity/rule
files, authored anchors/generation boundaries, locale overlays/glossary, and
licensed presentation assets. An editor export uses this same contract; manual
authors can exchange it before the later editor exists. A finished plot is
optional and an exported story can remain authored, emergent or hybrid.

Export a new immutable pack revision with stable pack/content IDs, exact
supported schemas/engine/ruleset ranges, dependency versions/hashes, file/asset
hash manifest, provenance and per-component license/credit records. Bundle
permitted local dependencies explicitly or list required separately installable
revisions; no silent remote include or account-bound runtime dependency.
Nonredistributable assets are omitted with a diagnostic and usable fallback;
never claim that free playback or local generation automatically grants sharing
rights. Optional model weights/reference voice recordings are not part of an
ordinary story bundle.

Default export includes authored public and clearly marked GM/secret content
needed to run the story, not private campaign transcripts, player choices,
generated private memories/plans, job leases, provider IDs, credentials, machine
paths or active saves. Warn authors that a complete editable adventure can
contain plot secrets; a player-facing journal export is a separate audience.
Promoting a campaign-generated character/artifact into reusable authored content
requires an explicit reviewed content-export operation, rights and dependency
checks; do not export the whole playthrough implicitly.

Recipients preview origin, title, version, supported locales, dependencies,
rights, required modules and warnings before explicit import. Apply the existing
hostile-archive/parser limits regardless of trusted sender. An existing ID/version
with different hashes is a conflict; never overwrite silently. Duplicate imports
are idempotent, and a deliberate fork receives explicit new identity/provenance.
Install content immutably, then create a new local adventure/campaign with local
IDs. No recipient account, active world or save is replaced by import.

P16.2-B (21 November 2026) implements the interchange as the backend service `exports.AdventureBundles`. P16.2-D adds the
[routes](13-api-and-ui.md#import-and-export-routes-p162-d) and P16.2-E the [page](13-api-and-ui.md#library-page-for-adventure-files-p162-e).
- **Layout.** A bundle is one ZIP. `bundle.json` sits at its root, and the folders `pack-1` … `pack-n` each hold the
  exact sealed files of one revision of the exported revision's pinned dependency closure. Dependencies come first and
  the root last, with at most 32 packs.
- **Manifest.** `bundle.json` has format `engine.adventure-bundle`, version 1. For each pack it lists the integrity
  data (coordinates, every file's category, size and SHA-256), the dependency pins, the locales (source and overlays),
  the rights (license, authors, provenance, license and credit files) and the sender's ruleset coordinates. It is
  canonical: import rebuilds it from the received packs and refuses any difference.
- **Preview.** Preview writes nothing and marks each pack `NEW`, `INSTALLED` or `CONFLICT` for the chosen destination.
- **Import.** Without a destination, import creates a new workspace. Into an owned destination, it reuses identical
  revisions and refuses a conflict before any write. Each pack is then sealed through the normal registration path,
  with local UUIDs.
- **Check (P16.2-C, 24 December 2026).** `check` is the preview plus a rehearsal: every pack is compiled as registration would
  do it, against the packs before it and the sealed packs of the destination, and nothing is written. It returns the
  description, the compiler warnings and the first problem that would stop the import, with the pack folder in the file name
  (`pack-2/creation.json`). Import runs the same rehearsal first, so a refused pack no longer leaves an empty adventure or
  some of its packs behind. Only a storage failure or another registration in between can; repeating the import repairs it.
- **Plain packs (P16.2-C).** A ZIP of one pack without `bundle.json` takes the same path ([section 11](#11-author-workflow)).
- **Preview before import (P16.2-D).** The owner uploads the file, reads the report and confirms it by its SHA-256. The upload
  waits in memory for 15 minutes; nothing is written before the confirmation.
- **Not implemented.**
  - Dependencies already installed at the recipient are not used in place of bundled ones. A plain pack does use them.
  - The pack contract has no per-asset rights records, so a nonredistributable asset cannot be omitted with a
    fallback.
  - A deliberate fork with new identity is not offered.
  - Exporting a campaign-generated character or artifact as reusable content is not offered.

P16.2/P16.5 verify export followed by import on a separate clean installation,
both locales/genres, missing dependencies/assets, incompatible revisions,
malicious files and unchanged sender/recipient saves. The later editor E05/E06
adds graphical preview and round-trip tests over exactly this interchange format.

## 15. Localized content and narrative plans

P04.6 implements the optional `localizations` map and source-owned `textResources`
in [localization](29-localization.md#4-pack-localization-contract). Catalog lookup
never patches definitions: stable IDs, formulas, references and source visibility
remain authoritative. Nested text keys use stable child IDs rather than array
offsets. Closed fields, placeholder parity and glossary/quote policy are validated
with source locations. The sealed import report includes EN/IT coverage, fallback
keys and source-only Markdown paths; every listed overlay/policy byte participates
in the existing revision hash. Both neutral fixtures include reviewed EN/IT
catalog resources. Partial external translations are valid, with source-language
fallback; import/play labels and runtime audience-filtered rendering remain future
consumer responsibilities. The internal catalog and its reports are not public
projections or semantic translation-quality guarantees.

Authors may define flexible quest premises, allowed planning categories, protected
facts/required entities, forbidden developments and supported conditional beats.
The [plan contract](28-asynchronous-narrative-planning.md) references compiled IDs
and predicates, not arbitrary executable scripts. Generated plans cannot override
author-fixed inputs, invent guaranteed future events or authorize player choices.
