# ADR 0066: The guide answers from built-in topics and the character's knowledge

- Status: Accepted. Implemented in P15.3-B.1 to P15.3-B.5 (25 December 2026); written, not built and not run. Written answers are off by default.
- Date: 25 December 2026
- Builds on: [ADR 0007](0007-audience-isolation.md) (audience-scoped knowledge), [ADR 0059](0059-packaged-start-enables-narration-and-suggests-models.md) (what a packaged start enables).

## Context

[Section 10 of the module document](../10-gameplay-modules.md#10-guide-persona-module) describes a guide as authored data: a name, a voice, senses and knowledge that an adventure defines. P15.3-A implemented the typed contract such a persona would use. No adventure can define one yet, because that needs new pack fields, a module switch and editor work.

A player needs help sooner than that, and mostly with two things: how the game works, and what their character already found out. Neither needs a persona, and the first is the same in every adventure. The questions are where the answers come from, what leaves the machine, and what happens without a runtime.

## Decision

1. **The guide belongs to the engine.** It is a section of the playthrough page, not a character of the world. It explains the game in ten reviewed topics that ship with the engine in English and Italian. A repository check compares the screen texts they quote with the interface catalog.
2. **Campaign facts come only from the player's own panels.** The guide words what the page already shows and keeps the stance the character holds, so a rumor stays a rumor. It has no other source, so nothing hidden can be asked for.
3. **Looking up needs no AI and is the default.** The mode `help` finds at most five entries by the words of the question. A question without a match gets no answer; nothing is guessed. `off` removes the section.
4. **A written answer is an addition.** The mode `ai` asks the `guide` contract for one answer that rests on at most 32 of the same entries. The matching entries are always returned as well, and they are all the player gets when the answer is late, invalid or about an older revision.
5. **The page says what is sent.** In the mode `ai` the question and what the character knows go to the backend of one text slot. The phrases the player must not learn stay in the engine. They guard the request and the answer.
6. **Asking changes nothing.** No revision, turn, time or random draw changes. The question is neither stored nor logged. One written answer is made at a time, because a waiting question holds one of the few places for browser changes.
7. **The guide cannot act.** Suggestions come from a fixed list of what the page offers now, and the page shows them as plain text. The player acts through the ordinary controls.
8. **Authored personas stay a separate task.** Pack-defined guides with their own senses, a `guide` module and help with drafting abilities need a pack schema change. P15.3 stays open for them.

## Alternatives considered

- Wait for authored personas: rejected. The help about the game does not depend on an adventure, and every adventure would have to repeat it.
- Written answers by default: rejected. They cost allowance and send what the character knows to a provider, and the lookup answers the common questions without either.
- Search the event history and the pack: rejected. Both hold what the player has not learned, so the guide would need its own filter beside the one the panels already have.
- Show an error when no written answer comes: rejected. The entries are a useful answer, and a reason would describe the runtime, not the game.
- Keep the questions to answer later ones in context: rejected. A question can be private, and stored questions would become campaign data to export, restore and delete.

## Consequences

- An installation without a runtime has working help.
- The lookup compares words. A question that shares no word with an entry finds nothing, even when an entry would answer it.
- Changing a screen text that a topic quotes fails the repository check until the topic is changed too.
- An adventure can neither replace the guide nor switch it off; only the owner's setting can. The part of QA-22 about disabled modules therefore has no evidence for the guide.
- The Italian topics had one author pass and no independent review.

## Verification

`GuideSettingsTest`, `GuideHelpTest`, `GuideKnowledgeTest`, `GuideServiceTest`, `GuideHttpTest`, two specs of the page and one case of `test_compose.py`. They were written and analysed, not run. No live answer was evaluated. See the [roadmap entry](../16-development-roadmap.md#19-p15--complete-supported-world-and-optional-modules).
