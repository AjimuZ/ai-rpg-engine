# Neutral genre import fixtures

These are complete contract-1 source inventories for the existing internal
`PackStaging` → `PackRegistry` import path. Each child directory is a pack root;
this README is outside both inventories and must not be included in their ZIPs.
The fixtures are test resources, excluded from the production jar. Authors can
copy either directory or ZIP its contents without editing engine source.

| Content | fantasy-exploration | science-fiction-salvage |
| --- | --- | --- |
| Title | Mosslight Trail | Silent Relay |
| Structure | Trailhead ↔ grove | Dock ↔ junction ↔ reactor |
| Attribute / skill | Awareness / Trailcraft | Logic / Systems |
| Resource cap | Vigor, 8 | Charge, 12 |
| Creation budgets | 2 attribute, 1 skill | 3 attribute, 2 skill |
| Starting tool | Trail Kit | Insulated Scanner |
| Ability | Catch Breath | Emergency Cell |
| Quest | Find the Waystone | Survey the Core |
| Map | Green woodland schematic | Blue station schematic |

Each pack contains an explicit manifest, rule vocabulary, connected locations,
skill, bounded recovery ability, item/appearance identity, creation preset,
available quest with a visited-location predicate and success settlement,
catalog-only generation policy, opening choice, credits and full MIT license.
Both deliberately reuse local IDs such as `kit`, `fieldwork`, `traveler` and
`survey`; references resolve by pack identity, never by display name. The original
48×32 PNGs are valid schematic import assets, not production artwork. All fixture
bytes, including credits and assets, participate in the immutable content hash.

`NeutralGenreImportTest` reads these directories as authored, previews without
writing, registers each directory and equivalent ZIP, checks idempotency and
stored byte equality, recompiles the stored inventories, and imports each ZIP
into an independent adventure. A separate case corrupts a real starting-item
reference in memory and requires a located rejection with no partial rows.

Run from `backend/` with the pinned JDK 21 and a disposable PostgreSQL 18.6
configured as described in the backend README:

```sh
./mvnw -B -ntp -Dtest=NeutralGenreImportTest test
```

This proves import and compilation on one build. Campaign creation, commands,
UI rendering, restart/restore isolation and playable QA-01/QA-33 remain future
work. The current engine supports no loadable modules: both manifests use
`modules: []`, so guide, creative abilities and romance are disabled. Distinct
optional module behavior must be demonstrated after those runtimes exist;
unvalidated configuration files would not establish it. English is the source
language. P04.6 adds `locales/en.json`, `locales/it.json` and
`text-resources.json` to each explicit inventory. The ruleset descriptor is
provisional until P07.

## Playable cyberpunk fixture (P14.1-B)

`cyberpunk-neon-alley` (`sample:cyberpunk-neon-alley` 1.1.0, title Neon Alley) is the second genre of the playable
slice. Unlike the two import fixtures it declares an encounter and is walked by `CyberpunkSliceTest`
(`org.rpgengine.adventure`), which seals it into a second workspace of the owner that holds the provisioned fantasy
sample. It shares no definition identity or display name with that sample outside the ruleset's fixed `rules.*` slots.
Since P17.2-D ([ADR 0055](../../../../../docs/adr/0055-first-start-seals-two-neutral-sample-adventures.md)) the engine
also bundles a copy of this pack as its second sample (`src/main/resources/sample-adventure-2/`), with the same text
and data plus a `presentation.json` mood policy and two generated music loops. Keep the two copies' text in step.

| Content | lantern-ford (bundled sample) | cyberpunk-neon-alley |
| --- | --- | --- |
| Structure | Ford camp ↔ far bank | Tram stop ↔ data dock |
| Attributes / resource | Awareness, Might / Vigor (12) | Reflex, Tech / Integrity (12) |
| Combat roles | Might: Force, Resolve. Awareness: Finesse, Insight | Reflex: Force, Insight. Tech: Finesse, Resolve |
| Recovery | Catch Breath, also in a fight; a rest on the far bank | Stim Patch, also in a fight; a rest at the data dock |
| Skills | Trailcraft, Bladework | Netrunning, Shooting |
| Starting items | Trail Kit, Sword, Cloak, 20 Ford Marks | Cyberdeck, Machine Pistol, Armored Jacket |
| People, and what the player calls them before they give their name | Mara (Ferry keeper), Tobin (Man with the reed knife), Wren (Peddler with the handcart) | Ines (Booth clerk), Sorin (Dock technician) |
| Questions, and what opens the later ones | Mara: another way, the far bank, who cuts the reeds (after a visit there), why the lanterns (once their night has begun), how the wick is trimmed (for whoever took the lamp). Tobin: his trade, who knows you are here. Wren: the raider's cudgel | Ines: another way, the dock at night, who looks after the racks (after a visit there). Sorin: who knows you are here |
| Encounter | Ford Ambush: raider, offer of a fair crossing | Lane Standoff: enforcer, offer of a toll, one plain step to the rooftop |
| Growth, loot, shop (P13.6-H) | Second Wind at level two; the raider's cudgel; Wren's tea and cloak | None |
| Days, work, meetings (P22.10-E) | Begins at 18:30 of a Rope Day; the Night of the Floating Lanterns on day 2; three activities; Tobin at the camp at dusk | Begins at midnight; none |
| Moments and endings (P22.11-D) | Mara trims the lamp on the first night; from the night of the lanterns on she asks who should mind it; two endings of one route, at the camp and on the far bank | None |
| Locales | English only | English source and `locales/it.json` |

The test plays both endings in both languages (the paid passage, an agreement; the climb to the rooftop, an escape),
settles each once and replays the lost responses. The overlay is a reviewed author pass of one author, not an independent
review. The fixture is excluded from the production jar, so a packaged installation does not hold it, and it declares no
module (`modules: []`) because the engine still has none to load.

## Manual authoring example (P16.5-A)

`manual-authoring-example` (`example:harbor-lamp` 1.0.0, Harbor Lamp) is the minimal complete pack used by the
authoring guide in `docs/09-adventure-packs.md` section 11.1. `ManualAuthoringExampleTest` compiles it without a
database and reproduces the guide's troubleshooting rows. It has no locale, asset or module.

## Bilingual resource review (P04.6)

All 24 fantasy and 26 salvage catalog leaves have EN/IT entries. Review compares
the source/English/Italian pairs for equivalent meaning, stable identity, correct
resource terminology and unchanged numeric claims (one Vigor/Charge restored).
Trailcraft/Conoscenza dei sentieri and Systems/Sistemi stay under `fieldwork`;
Awareness/Consapevolezza and Logic/Logica retain their rule child IDs. Tutorials
state that choosing a next step has not yet performed an action. Both authored
mottos use explicit `verbatim` policy: “Look before you leap.” remains English,
including in the Italian overlay, and is the one reported Italian source fallback.
This is resource/contract review, not independent human bilingual playtest.

Coverage counts only approved catalog leaves. Lore, credits/license and
settlement consequence arrays remain source-language prose; no complete authored
translation or localized UI/narration claim is made. `PackLocalizationTest` checks
both inventories, policy enforcement, placeholder parity, immutable mechanics and
source visibility. The registry suite also checks exact sealed localized inventories,
coverage, stored recompilation, altered-overlay hash conflicts and atomic hostile
overlay rejection. Run both with
`./mvnw -B -ntp -Dtest=PackLocalizationTest,NeutralGenreImportTest test`.
