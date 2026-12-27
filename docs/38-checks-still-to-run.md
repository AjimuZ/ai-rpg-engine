# Checks Still to Run

Everything after commit `4bda4dd` (22 November 2026) was **written without being built or run on the owner's computer**, which cannot
run the game. The owner decided on 26 December 2026 to go on writing and to test later. This page is the reminder and the order of
work for that day. It replaces no roadmap entry: each entry keeps its own list of tests and of what is not proven.

What is done before each commit: reading, a static analysis of the Java sources that does not read SQL, a type check of the page
that does not read templates, and the repository checks. None of them proves behavior.

**Hosted runs.** Since 26 December 2026 every commit goes to `main` on GitHub, where the [workflow](../.github/workflows/ci.yml) builds
the parts and runs the automatic tests of [section 2](#2-build-and-automatic-tests) on a disposable PostgreSQL. A new push stops the run before it, so not every commit has a
finished run. Nobody plays in these runs: sections 3, 5 and 6 stay open whatever they say.

| Run | Commit | Result |
| --- | --- | --- |
| [51965551262](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51965551262) | `9353b03` | Repository checks passed. Page: type check, tests, production build and localization passed; the audit of the dependencies failed. Backend: it compiled and its tests ran; about twenty failed, and many others could not start because the test contexts used up the connections of the database. Containers: five tests failed, and the two steps after them did not run |
| [51970976164](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51970976164) | `4e460e3` | Repository checks, page and containers passed, every step of them. Backend: it compiled and its tests ran; one failed, `DefeatsInPlayTest.whatWasNotAtStakeIsNotTaken`, which compared stored JSON as text although the database orders its fields. No other failure was reported |
| [51972201855](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51972201855) | `eb33eae` | **All four jobs passed, every step of them**: repository checks; type check, tests, production build, localization and dependency audit of the page; build and tests of the backend on PostgreSQL; containers |
| [51975084254](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51975084254) | `9c70015` | Repository checks, page and containers passed, every step of them. Backend: it compiled and its tests ran; one failed, a test of the text model's residency that wanted a turn to start on one certain thread, although the scheduler may also start it on the thread that asked. The test is corrected; no failure touched the debts of P22.12-D2 |
| [51976700115](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51976700115) | `0e8d879` | **All four jobs passed, every step of them**, with the corrected test |
| [51980877740](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/51980877740) | `8ca0ac3` | **All four jobs passed, every step of them**, with the tests of the turning points (P22.13-A) |
| [52130219917](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52130219917) | `a53104e` | **All four jobs passed, every step of them**, with the tests of when a summary is written (P22.13-B) |
| [52135027617](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52135027617) | `ab45c55` | **All four jobs passed, every step of them**, with the tests of the chapters and books (P22.13-C) |
| [52137827668](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52137827668) | `2fbc1f9` | **All four jobs passed, every step of them**, with the tests of the story memory (P22.13-D) |
| [52141406938](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52141406938) | `9178311` | **All four jobs passed, every step of them**, with the tests of a romance that is turned off (P22.7) |
| [52142577534](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52142577534) | `88c1f4f` | **All four jobs passed, every step of them**, with the simulator and the reference fights (P22.16-A) |
| [52144579419](https://github.com/AjimuZ/ai-rpg-engine/actions/runs/52144579419) | `ba06ec8` | **All four jobs passed, every step of them**, with the frozen combat revision and the shared strikes (P22.16-B) |

So the automatic tests written up to P22.16-B have run and passed in the hosted workflow. Roadmap entries that call them "not executed"
say what was true when they were written.

One of the tests that failed in the first run showed a defect of the product, in the gateway: a reply cut off at the time limit passed as complete on Linux. The
others no longer said what the product does, or had fixtures that no longer fit it.

## 1. Rules for the day of the tests

- Use a computer with Docker Engine 29.0+ and Compose 5.0+, JDK 21 and Node 24.22.1, or let the
  [workflow](../.github/workflows/ci.yml) do section 2 after a push.
- Never test on a database with real playthroughs. Make a [backup](../tools/database_backup/README.md) first.
- Read the newest hosted run first. Repair what fails there before judging behavior.
- Write the exact result of each run into the roadmap entry it proves, and only then tick its box.

## 2. Build and automatic tests

In this order, because each step needs the one before:

1. `python -B tools/repository_checks/checks.py all`
2. In `frontend/`: `npm ci`, `npm run typecheck`, `npm test`, `npm run build`, `npm run test:i18n`, `npm run build:locales`.
3. In `backend/`, with a disposable PostgreSQL 18 as in the workflow: `./mvnw -B -ntp verify`. It applies every migration to
   an empty database.
4. `python -B -m unittest discover -s tools/repository_checks`, then the same for `tools/database_backup`, `tools/gpu_contention`,
   `tools/runtime_probe` and, with Docker, `tools/container_packaging`.

`git diff --name-only 4bda4dd -- "*Test.java" "*.spec.ts" "tools/**/test_*.py"` lists every test file that is new or changed since the last run.

## 3. The database

- Migrations V39 and later on an empty database, and on a copy that stopped at V38 and holds playthroughs.
- `CanonicalMigrationUpgradeTest` covers versions 1 to 32 only; the upgrade from 38 needs a case.
- A backup taken before the upgrade, restored after it, and a playthrough continued from it.
- The time of a page of the book, of its turning points, and of a command, on a playthrough of 500 turns.

## 4. Suites that prove each part

| Part | Roadmap | Look first at |
| --- | --- | --- |
| Actions outside a fight, chosen or typed | P08.8 | `ExplorationOptionsTest`, `ActionsHttpTest`, `FreeTextActionsTest`, `InterpretationHttpTest`; `campaign-actions.spec.ts`, `campaign-interpretation.spec.ts` |
| Prepared fights and assisted fights | P12, P22.16 | `EncounterPlansTest`, `EncounterPlanningTest`, `TacticAdvisorTest`, `AssistedCombatCommandsTest`, `CombatReplyServiceTest` |
| Growth, loot, shops | P13.6, P13 | `AdvancementCommandsTest`, `LootCommandsTest`, `ProgressionStoreTest`, `ShopCommandsTest`; `shop-trade.spec.ts` |
| Guide | P15.3 | `GuideServiceTest`, `GuideHttpTest`, `GuideKnowledgeTest`; `campaign-guide.spec.ts` |
| People from the packs, new sample versions | P15.7 | `NpcPlacementTest`, `SampleBalanceTest` |
| Sharing and importing adventures | P16.2 | `PackImportsTest`, `PackImportHttpTest`; `pack-import.spec.ts` |
| Narration runtimes, model choices, API keys, downloads | P17, P20, P21 | `SelectedRuntimeTest`, `ClaudePortContractTest`, `CodexPortContractTest`, `HostedTaskAdapterTest`, `ModelBackendsControllerTest`; `test_claude_runtime.py`, `test_gateway_key_launcher.py`, `test_model_downloads.py` |
| Balance of the samples and of the reference fights | P22.1, P22.16 | `SampleFightsTest`, `FightBalanceTest` |
| Rules a fight keeps, shared strikes | P22.16 | `CombatRevisionTest`, `FightBalanceTest`, `TacticCandidatesTest`, `StrikeCommandsTest`, `EncounterCommandsTest`, `TacticalCommandsTest`, `AssistedCombatCommandsTest`, `EngineApplicationTest`; `test_backup.py` (V59) |
| What a threat tier stands for | P22.16 | `TierBodyTest`, `CombatPackTest`, `SampleBalanceTest`, `FightBalanceTest` |
| What the narrator is told | P22.2, P22.3 | `SceneCardTest`, `NarrationSceneTest`, `RecallTest`, `NarrationRecallTest` |
| Characters, names, topics, rumors, promises | P22.4, P22.5 | `NamesLearnedInPlayTest`, `TopicsInPlayTest`, `RumorsInPlayTest`, `PromisesInPlayTest` |
| Lives, memories, replies | P22.6 | `LivesInPlayTest`, `EpisodesInPlayTest`, `CharacterReplyInPlayTest` |
| Bonds and romance | P22.7 | `RelationshipRulesTest`, `BondViewTest`, `RomanceRulesTest`, `RomanceInPlayTest` |
| Conditions over the social world | P22.8 | `SocialConditionsTest` |
| The in-game book | P22.9 | `BookTest`, `BookOfPeopleTest`, `BookMarksTest`; `campaign-book.spec.ts` |
| Calendar and start hour | P22.10 | `CalendarPackTest`, `WorldCalendarTest`, `CampaignCreationPersistenceTest`, `NpcPlacementTest`, `SceneCardTest`; `campaign-panels.spec.ts` |
| Dated events and what is coming | P22.10 | `ComingTest`, `CalendarPackTest`, `LocalActionResolverTest`, `ClockCommandsTest`, `EventWordingTest`; `campaign-panels.spec.ts`; `test_backup.py` (V51) |
| Activities | P22.10 | `ActivityPackTest`, `ActivitiesTest`, `ClockCommandsTest`, `ActionsHttpTest`, `InventoryModelTest`, `EventStatementsTest`; `campaign-actions.spec.ts` |
| Meetings | P22.10 | `MeetingPackTest`, `MeetingsTest`, `MeetingsInPlayTest`, `LocalActionResolverTest`, `ActionsHttpTest`, `ComingTest`; `campaign-actions.spec.ts`, `campaign-panels.spec.ts`; `test_backup.py` (V52) |
| Moments | P22.11 | `MomentPackTest`, `MomentsTest`, `MomentsInPlayTest`, `EndingsInPlayTest`, `BookTest`, `LocalActionResolverTest`, `SocialConditionsTest`, `EventStatementsTest`, `RelationshipRulesTest`, `QuestPredicateTest`, `TypedCommandTest`, `PackCompilerTest`, `AdvancementCommandsTest`, `SceneCardTest`, `SceneTextsTest`, `EpisodesTest`, `ContractSchemaTest`, `ActionsHttpTest`, `ExplorationOptionsTest`; `campaign-actions.spec.ts`, `campaign-book.spec.ts`, `campaign-messages.spec.ts`, `campaign-panels.spec.ts`, `italian-variant.spec.ts`; `test_backup.py` (V53, V54, V55) |
| An evening in Lantern Ford | P22.10 | `SampleBalanceTest`, `FirstStartProvisioningTest`, `SampleFightsTest`, `ReadyCharactersTest` |
| The endings of Lantern Ford | P22.11 | `SampleBalanceTest`, `FirstStartProvisioningTest`, `AdventureIndependenceTest`, `SampleFightsTest`, `RuntimeImageRequestsTest` |
| Attempts | P22.12 | `CheckRulesTest`, `ActivityPackTest`, `ActivitiesTest`, `ClockCommandsTest`, `LocalActionResolverTest`, `EventStatementsTest`, `QuestPredicateTest`, `ActionsHttpTest`; `campaign-actions.spec.ts`, `campaign-messages.spec.ts`, `italian-variant.spec.ts` |
| Contests | P22.12 | `ContestRulesTest`, `ContestPackTest`, `ContestsInPlayTest`, `LocalActionResolverTest`, `TypedCommandTest`, `EventStatementsTest`, `EpisodesTest`, `RelationshipRulesTest`, `QuestPredicateTest`, `ActionsHttpTest`; `campaign-actions.spec.ts`, `campaign-messages.spec.ts`, `campaign-panels.spec.ts`, `italian-variant.spec.ts`; `test_backup.py` (V56) |
| Investigations | P22.12 | `DiscoveryPackTest`, `InvestigationsInPlayTest`, `LocalActionResolverTest`, `ClockCommandsTest`, `EventStatementsTest`, `GuideKnowledgeTest`, `PackCompilerTest`, `ContestPackTest`; `campaign-actions.spec.ts`, `campaign-panels.spec.ts`, `italian-variant.spec.ts` |
| Defeats | P22.12 | `DefeatPackTest`, `DefeatsInPlayTest`, `EventStatementsTest`, `EpisodesTest`, `InventoryModelTest`, `CombatPanelTest`, `SettlementCommandsTest`, `EncounterPlansTest`; `combat-entry.spec.ts`, `campaign-messages.spec.ts`, `encounter-plan-protocol.spec.ts`, `italian-variant.spec.ts` |
| Debts after a defeat | P22.12 | `DefeatPackTest`, `DefeatsTest`, `DefeatsInPlayTest`, `LocalActionResolverTest`, `TypedCommandTest`, `EventStatementsTest`, `EpisodesTest`, `PresentationScopeResolverTest`, `InventoryModelTest`, `ActionsHttpTest`; `combat-entry.spec.ts`, `campaign-actions.spec.ts`, `campaign-panels.spec.ts`, `italian-variant.spec.ts` |
| Turning points | P22.13 | `MilestonesTest`, `MilestonesInPlayTest`, `RomanceInPlayTest`, `BookTest`, `PlayPanelsTest`, `NamesLearnedInPlayTest`, `ContextAssemblerTest`, `MemoryContinuityTest`; `campaign-book.spec.ts`, `italian-variant.spec.ts` |
| When a summary is written | P22.13 | `SummaryPressureTest`, `MemoryContinuityTest`, `AdventureIsolationTest`, `CanonCorrectionsTest`, `MemoryStartupReconciliationTest` |
| Chapters and books | P22.13 | `ChaptersTest`, `ChapterContractTest`, `ContractSchemaTest`, `MemoryContinuityTest`, `CanonCorrectionsTest`, `EngineApplicationTest` |
| Romance turned off | P22.7 | `RomanceInPlayTest`, `IntentContextAssemblerTest`, and as before `NarrationRecallTest`, `CharacterReplyInPlayTest`, `ContextAssemblerTest`, `MemoryContinuityTest`, `PlayPanelsTest`, `BookTest` |
| Story memory | P22.13 | `MemoryContinuityTest`, `CampaignRestoresTest`, `AdventureIsolationTest`, `EngineApplicationTest`; `story-memory.spec.ts`, `campaign-contract.spec.ts`, `italian-variant.spec.ts` |

A step written later adds its row in the same commit.

## 5. The game started for real

- `./start.sh` from a fresh clone: first start, stop, start again, playthroughs kept.
- The journeys of `frontend/tools` in a browser, in English and Italian: `browser-smoke.mjs`, `reading-journey.mjs`, `artwork-journey.mjs`,
  `media-fallback-journey.mjs`, `music-journey.mjs`, `live-screen-check.mjs`, `accessibility-check.mjs`.
- One playthrough of each sample by hand: talk, ask about a topic, make and keep a promise, trade, a fight, loot, growth, the book.
- Keyboard only, reduced motion and a screen reader, with the [review kit](36-italian-and-screen-reader-review-kit.md).

## 6. Checks that need an account, a key, a graphics card or a person

These cost money, time or hardware, so each needs the owner's word first.

- **Narration:** a signed-in Codex, then Claude, on the instructions that changed: scene, recall, voices, memories, opinions.
- **Hosted services:** one key with a low limit, `--with-api`, one text and one image, and what happens at the limit.
- **Local images:** both recommended checkpoints on the reference graphics card, on a computer meant for it.
- **Combat help and encounter preparation:** off by default; compare with them on before proposing another default.
- **People:** a second reader for the Italian texts, a player for the balance, the owner for the terms of the Claude runtime.
