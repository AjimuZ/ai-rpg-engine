# Documentation Index

Baseline date: **22 October 2026**, research revision **23 October 2026**. Technical language: English; the owner-facing report 32 is Italian. Status: planned gameplay contracts with separately recorded verified scaffold/runtime-probe work; design acceptance is not feature completion.

Requirements stated by the project owner are binding for this design. Technical defaults and numerical rules are proposals, explicitly identified where relevant. An unchecked roadmap task is incomplete; any verified partial implementation and remaining gates are recorded beside it. Observations about predecessor projects do not count as AI RPG Engine features.

## Product and research

| Document | Purpose |
| --- | --- |
| [01 — Product vision](01-product-vision.md) | Identity, audience, genericity, options, and naming |
| [02 — Source analysis](02-source-analysis.md) | Evidence, predecessor maturity, reuse, conflicts, and gaps |
| [03 — Requirements and scope](03-requirements-and-scope.md) | Traceable functional requirements and release boundaries |

## Runtime specifications

| Document | Purpose |
| --- | --- |
| [04 — Architecture](04-architecture.md) | Stack, modules, dependencies, deployment, and trust boundaries |
| [05 — Domain and persistence](05-domain-model.md) | Entities, identity, constraints, versioning, and storage |
| [06 — Codex integration](06-codex-integration.md) | Process lifecycle, protocol contract, routing, security, and compatibility |
| [33 — Claude runtime integration](33-claude-runtime-integration.md) | Selectable alternative to Codex: capability comparison, fixed launch profile, runtime service, engine adapter and launcher choice, authentication and terms gates, limits, isolation evidence |
| [34 — Inference backends and model selection](34-inference-backends-and-model-selection.md) | Free local models, API-key and custom backends, owner-assigned slots, hardware advisor, shared GPU admission, reference-host defaults |
| [35 — Speech input and hands-free play](35-speech-input-and-hands-free-play.md) | Optional unimplemented EN/IT STT, explicit microphone controls, voice-only review/confirmation, exploration/combat commands, echo/privacy/resource gates and text fallback; backend unselected |
| [07 — Turn protocol](07-turn-protocol.md) | Commands, transactions, retries, interruptions, and narration consistency |
| [08 — Memory and continuity](08-memory-and-continuity.md) | Long sessions, context selection, renewal, summaries, and recovery |
| [09 — Adventure packs](09-adventure-packs.md) | File-driven customization, formats, validation, import, and migrations |
| [10 — Gameplay modules](10-gameplay-modules.md) | Exploration, inventory, quests, companions, world simulation, and optional systems |
| [11 — Combat system](11-combat-system.md) | Original tactical rules, state machine, actions, effects, and outcomes |
| [12 — Encounters and progression](12-encounters-and-progression.md) | Dynamic encounter creation, difficulty, enemy tactics, rewards, and advancement |
| [13 — API and UI](13-api-and-ui.md) | Proposed application contracts, player experience, and accessibility |
| [14 — Security and operations](14-security-and-operations.md) | Data protection, sandboxing, backups, diagnostics, and installation design |

## Delivery and governance

| Document | Purpose |
| --- | --- |
| [15 — Quality and acceptance](15-quality-and-acceptance.md) | Verification strategy, scenarios, budgets, and release gates |
| [16 — Development roadmap](16-development-roadmap.md) | Ordered work packages, dependencies, deliverables, and exit criteria |
| [17 — Risks and open decisions](17-risks-and-open-decisions.md) | Bounded uncertainty, owners, and decision deadlines |
| [18 — GitHub publication](18-github-publication.md) | Repository structure, licensing, attribution, contribution, and release preparation |
| [19 — Glossary and references](19-glossary-and-references.md) | Shared terminology, primary references, and evidence limits |
| [20 — Worked scenarios](20-worked-scenarios.md) | Cross-module examples, including a complete combat calculation |
| [21 — AI task contracts and prompts](21-ai-task-contracts-and-prompts.md) | Structured task envelopes, authority limits, and generic English prompt drafts |
| [22 — Container deployment and startup](22-container-deployment-and-startup.md) | Dockerized application, root launcher, authentication, persistent data, and startup/recovery gates |
| [23 — Presentation assets](23-presentation-assets.md) | Complete UI graphics, persistent character/item artwork, bounded runtime generation, rarity and provenance |
| [24 — Dynamic music and credits](24-dynamic-music-and-credits.md) | Planned public-state soundtrack, optional online playback, licensed candidates, credits and failure checks |
| [25 — Adventure workspaces](25-adventure-workspaces.md) | Distinct personalized worlds, campaigns, folders, memory/media scope, switching and restore |
| [26 — Later adventure editor](26-adventure-editor-roadmap.md) | Post-core text/graphical authoring, fixed requirements, bounded gap completion, genres and combat customization |
| [27 — Competitive analysis and gaps](27-competitive-analysis-and-gaps.md) | Revision-pinned source evidence for five projects, feature/gap matrix, priorities, rights and design recommendations |
| [28 — Asynchronous narrative planning](28-asynchronous-narrative-planning.md) | Durable priority jobs, scoped roles, versioned quest plans, selective staleness, admission, quotas and recovery |
| [29 — English and Italian localization](29-localization.md) | First-release language contract, Angular variants, preference/reload, content overlays, direct generation and tests |
| [30 — Optional local speech](30-local-speech-synthesis.md) | Verified candidate/license comparison, persistent voices, audio cache/playback, GPU admission and conditional selection |
| [31 — Research evaluation protocol](31-research-validation-and-evaluations.md) | Planned paired narrative studies, bilingual quality, 100/500-turn safety/continuity and speech/GPU measurements |
| [32 — Italian technical summary](32-research-executive-summary-it.md) | Owner-facing findings, decisions, priorities, sharing, remaining risks and actual documentation scope |
| [36 — Italian and screen-reader review kit](36-italian-and-screen-reader-review-kit.md) | Every Italian UI string with its English source and context, the screen-reader script for both variants, empty reviewer evidence tables and axe/accessibility-tree tool evidence (not a review) |
| [37 — Long campaigns and social play](37-long-campaigns-and-social-play.md) | Proposed design for memory, consistent characters, the in-game book, bonds, party, play without fights, the visual-novel stage and measured combat balance; sixteen pinned sources |
| [38 — Checks still to run](38-checks-still-to-run.md) | What has been written since 22 November 2026 without trying it, what the hosted runs say of it, and the order in which to test it |
| [Visual-novel story UI concept](mockups/visual-novel-ui-v1.png) | Primary narrative-screen direction; [prompt and provenance](mockups/visual-novel-ui-v1.prompt.md) |
| [Advanced gameplay UI concept](mockups/advanced-gameplay-ui-v1.png) | Illustrative interface image; [prompt and provenance](mockups/advanced-gameplay-ui-v1.prompt.md) |
| [Architecture decision records](adr/README.md) | Rationale and consequences of major proposed decisions |

## Reading by role

- **Owner:** 01, 03, 11, 16, 17.
- **Backend developer:** 04–12, 14–16, ADRs.
- **Frontend developer:** 03, 05, 07, 11, 13, 15.
- **Adventure author:** 01, 09, 10, 11, 12, 20.
- **Contributor or reviewer:** 02, 15, 18, root contribution and security documents.

## Interpretation rules

“Must” defines a required behavior of the proposed system. “Should” defines a preferred behavior with a documented exception. “May” defines an optional capability. These words describe the target, not existing code.

Core identifiers, ruleset versions, events, and state revisions have consistent meanings across documents. If a numerical example conflicts with the combat rules, the rules take precedence and the example must be corrected. If an adventure conflicts with engine security or canonical state, it is rejected or explicitly migrated; prose cannot override those boundaries.

**Runtime wording.** A runtime-neutral statement that says “Codex” (for example “Codex narrates the resolved events”) describes the selected narration runtime: Codex by default, or Claude when selected under [ADR 0020](adr/0020-selectable-narration-runtime.md). Statements about app-server, thread RPC, device-code sign-in or the pinned 0.164.0 image are Codex-specific. Claude-specific statements live in [Claude runtime integration](33-claude-runtime-integration.md), and model slots, local backends and API-key backends in [inference backends and model selection](34-inference-backends-and-model-selection.md).
