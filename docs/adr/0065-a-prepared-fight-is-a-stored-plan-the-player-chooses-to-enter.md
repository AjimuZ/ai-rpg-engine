# ADR 0065: A prepared fight is a stored plan the player chooses to enter

- Status: Accepted. The storage is implemented in P13.2-C.3, the preparation service in P13.2-C.4, the entry by plan in P13.2-C.5, the route in P13.2-C.6, the page in P13.2-C.7 and the packaged setting in P13.2-C.8 (25 December 2026). Preparation is off by default. Changes no decision of ADRs 0040 to 0043.
- Date: 25 December 2026
- Builds on: [ADR 0041](0041-template-bounded-encounter-compositions-and-an-authored-fallback.md) (proposals and the authored fallback), [ADR 0042](0042-offered-encounters-reveal-only-what-entry-reveals.md) (what entry reveals), [ADR 0043](0043-planned-encounters-are-frozen-once-and-admitted-only-when-feasible.md) (frozen once, admitted only when feasible).

## Context

ADRs 0040 to 0043 describe how a fight is planned: a snapshot of the player's capabilities, a composition the runtime may propose, an authored fallback, and one frozen definition that is admitted only when it is feasible. All of it is pure code that nothing calls.

Connecting it to play raises questions those records leave open:

- A runtime call takes seconds and can fail. The world may move on before it returns.
- The result must reach `ENGAGE`, which is a player command with its own rules, receipt and replay behavior.
- A fight must never start by itself, and the player must not learn hidden facts from the preparation.

## Decision

1. **Preparation ends in one stored row.** A finished job writes one `encounter_plan` row (V41) together with its own completion: a proposed composition, an authored template unchanged, or the fact that no fight suited the player. The row never changes. A second row for the same job is refused.
2. **A plan is a recipe, not a fight.** It holds the template, the chosen opponents with their starting zones, the identity the fight will have and the hash of the definition that was admitted. It does not hold the definition. Entry composes and freezes the encounter again from committed facts and compares the hash, so a stored plan can never put stale statistics into play.
3. **A plan is good for one revision.** It can be entered only by its own campaign, at the campaign revision and recovery generation it was made for. Any commit or restore makes it stale. A stale, foreign or unknown plan gives the same answer, so the refusal reveals nothing.
4. **The player starts the fight.** The player asks for a preparation and enters its result with a confirmed `ENGAGE` that names the plan. The engine never enters a plan by itself. The authored list of ADR 0042 stays available, with or without a preparation.
5. **Why a plan looks as it does stays private.** The cause, its diagnostic code, the threat cost and the difficulty are for diagnosis. The page is told only what ADR 0042 lets an offer reveal, never whether a runtime took part.
6. **No runtime text is stored.** A composition is made of declared identifiers. The diagnostic code follows a fixed pattern, which the table checks.
7. **Plans do not travel with a restored campaign.** An export of the owner's full data contains them, but a campaign restore skips them, because a restored campaign has a new generation and could never enter them. The table has no foreign key, as `asset_association` and `runtime_image_job` have none.

## Alternatives considered

- Store the frozen definition in the plan and enter it as it is: rejected, because the row would then be a second source of the player's statistics, and entry would have to prove it is not stale anyway.
- Keep plans in memory: rejected, because a restart between the preparation and the entry would lose work the player waited for and paid for.
- Let the engine start a prepared fight when the player reaches a place: rejected for now. It needs an authored trigger and a rule for warnings, and docs/12 section 3 asks for observable stakes before the first irreversible action.
- Offer plans in the resume card: rejected for the reason ADR 0042 gives, because the card is read on every load.

## Consequences

- Every commit discards the preparation, so a plan can be paid for and never used. The preparation service limits how often it may be asked for at one revision and stays off by default.
- A new diagnostic cause or difficulty needs a migration, because the table lists both.
- The backup tool covers schema 41.

## Verification

`EncounterPlansTest`, one case of `CampaignRestoresTest`, `EncounterPlanningTest` and four cases of `EncounterCommandsTest`. They were written and analysed, not run, and the migration has not been applied to a database. See the [roadmap entry](../16-development-roadmap.md#17-p13--dynamic-encounter-and-advancement-pipeline).
