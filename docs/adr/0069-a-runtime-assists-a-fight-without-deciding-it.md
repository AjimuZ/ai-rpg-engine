# ADR 0069: A runtime assists a fight without deciding it

- Status: Accepted. The place for a chosen tactic is implemented in P12.3-B.1, the runtime's choices in P12.3-B.2, the replies in P12.4-C.1, the page in P12.3-B.3 and P12.4-C.2 and the packaged settings in P12.3-B.4 and P12.4-C.3 (25 December 2026); written, not built and not run. Both parts are off by default. Changes no decision of ADRs 0029 or 0039.
- Date: 25 December 2026
- Builds on: [ADR 0007](0007-audience-isolation.md) (audience-scoped knowledge), [ADR 0029](0029-initiative-rounds-activations-and-bounded-combat-dialogue.md) (activations and bounded speech), [ADR 0039](0039-a-character-voice-role-for-combat-replies.md) (replies in the speaker's own audience), [ADR 0042](0042-offered-encounters-reveal-only-what-entry-reveals.md) (what a fight reveals).

## Context

P12.3-A and P12.4 defined two contracts for a fight: the choice of a non-player activation and the reply of a participant the player addressed. Both were pure code that nothing called. Connecting them to play raises questions the earlier records leave open:

- A tactical command resolves every non-player activation up to the player's next decision. A choice is needed in the middle of that, so the player waits for it.
- A reply is wanted after the command, while the player may already be typing the next one.
- Both cost a runtime call, can fail, and are built from things the player may not know.

## Decision

**Tactics**

1. **One choice per activation.** The scheduler asks once, for an armed participant that can act and has more than one legal candidate. It checks the answer against the menu of the state it holds, runs it through the steps of its fixed tactic, and completes the activation itself: a chosen move is followed by one strike in reach and by Guard. A runtime never plans a sequence.
2. **The wait is bounded and holds nothing.** It happens between the prepare transaction and the commit. One choice waits at most 15 seconds and all choices of a command at most 30; no setting allows more than 60. A runtime that failed once is not asked again during the same command.
3. **The fixed tactic is always the fallback.** Every failure ends in it, with one public notice code for the command. The choice, its source and its diagnostic code are an internal event, never part of the receipt.

**Replies**

4. **A reply comes after the commit and nothing waits for it.** A committed speech, or a declared action with a target, queues one row of `combat_reply` (V42). A background worker asks for one reply at a time. The command has its result before the row exists, so a queue or a runtime that fails costs only the reply.
5. **A reply never speaks over a newer state.** It is stored as shown only while the campaign has the revision, recovery generation, narrative language and glossary it was made for. One statement compares them and stores the lines, without a lock a command would wait for. The next step of the fight also ends a call that is still running.
6. **A character voices only what the player holds true as well.** Of the speaker's beliefs, only those the player shares reach the request. What the player must not learn guards both the request and the reply. The speaker has the name the fight already shows, so a participant that portrays an NPC is not unmasked by its own answer.
7. **Sent at most once.** A restart ends a reply that was being asked for instead of asking again, because asking twice could pay twice for one answer. A queued reply was never sent, so it stays queued.
8. **The reason for silence stays private.** The row keeps a cause and a fixed code. The player sees a reply or nothing, as ADR 0039 decided.
9. **Replies are not canon.** No rule, event, receipt, memory or narration reads the table. An export of the owner's full data contains it. A campaign restore skips it, as it skips `encounter_plan` and `inference_task`.

**Both**

10. **Off by default.** Each part has its own switch, because the first makes the player wait and the second does not. With both off, no row, event or call is made.

## Alternatives considered

- Let the runtime plan all activations of a round in one call: rejected. Each activation changes the state the next one depends on, and each participant may know only its own side.
- Ask for the tactic in the background and commit the round later: rejected. The player would face a fight with no legal action and no result.
- Generate the reply inside the command: rejected. The player would wait for words that change nothing.
- Store the reply as a `campaign_event`: rejected. The event log is the record of what happened, and memory and narration are built from it. A generated line would become a fact of the world.
- Give the speaker all of its own beliefs and rely on the guard: rejected. The guard finds a phrase, not a paraphrase, so a belief the player does not share must not be in the request at all.
- Lock the campaign while the reply is stored: rejected. The comparison in the statement is enough, and a lock would delay the next command.

## Consequences

- The backup tool covers schema 42.
- A reply can be paid for and never shown, when the player acts quickly.
- A participant brings beliefs only when the campaign has exactly one actor of the NPC it portrays. Creation places these actors since [ADR 0070](0070-a-campaign-starts-with-the-npcs-of-its-packs.md); in an older campaign replies rest on the fight and on the player's words.
- The glossary is not passed to a reply. Its revision is still compared.
- A packaged installation switches each part on with its own line of `.env` ([docs/22 section 5](../22-container-deployment-and-startup.md#5-launcher-contract)).

## Verification

`AssistedTacticTest`, `TacticAdvisorTest`, `AssistedCombatCommandsTest`, `CombatReplyServiceTest`, `CharacterBeliefsTest`, `CombatAiSettingsTest` and one case of `CampaignRestoresTest`. They were written and analysed, not run, and the migration has not been applied to a database. See the [roadmap entry](../16-development-roadmap.md#16-p12--combat-interface-and-ai-tactics).
