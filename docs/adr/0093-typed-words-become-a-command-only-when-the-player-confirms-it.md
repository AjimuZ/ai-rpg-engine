# ADR 0093: Typed words become a command only when the player confirms it

- Status: Accepted (25 December 2026). Implemented in P08.8-A to P08.8-F; written, not built and not run
- Connects the intent contract of P08.2 to play. A confirmed command follows
  [docs/07](../07-turn-protocol.md) from its admission on, like every other command

## Context

The engine had a contract that turns typed words into one typed command, but nothing called it, and the page had no control for travel,
waiting or an ability outside a fight. A model can misread what somebody writes. A wrong reading must not cost the player an item, time
or a relationship. The game must also be complete without any model, and a wait for a model must not stop the campaign.

## Decision

1. **The list comes first and needs no model.** `ExplorationOptions` asks the admission rules what the player can do now, and the page offers
   it as controls. Free text is an addition to this list and never the only way to do something.
2. **An interpretation happens before admission.** `FreeTextActions` creates no operation, journal row, random draw, world time or
   commit. It answers with one command, one question or one reason.
3. **Only the player starts one.** The words are sent when the player presses "Interpret as an action", not while they type. Sending the
   draft as speech stays the other way out of the composer.
4. **Every proposal is confirmed.** The page shows the action, its cost or time and the exact words that would be spoken. The confirm
   button sends an ordinary command. This also holds for speech, which can bind the player.
5. **The rules judge, not the reading.** The options that are sent are the ones the list shows. At every read the admission rules judge the
   proposal again: one made for another revision, language or terminology is `stale`, and one the rules refuse is `refused`, with the code
   that a submission would get. The page also refuses a proposal that its list does not offer.
6. **Four kinds only:** `MOVE`, `WAIT`, `SPEAK` and `USE_ABILITY`. Speech must be a part of the player's own words. Items, rests, trades,
   quests and promises have their own controls.
7. **Doubt becomes a question.** A question has two to four readings. A reading that names everything proposes without a second task. After
   two answered questions in a row the engine says that information is missing.
8. **Short names.** Places and abilities travel as `d1` or `a1`, and the engine restores the identity. The runtime cannot name something
   that was not offered.
9. **The words are not stored.** They are in no table, log or error. The process holds at most `engine.intent.capacity` interpretations.
   A finished one can be read for `engine.intent.retention-seconds` and is freed at the next interpretation request after that. A restart
   forgets them all.
10. **The slot is `light` and the switch is on.** `ENGINE_INTENT_ENABLED` is `true` by default, because nothing is sent before the player
    asks. With `false`, or without a runtime, the list works as before.

## Alternatives

- Free text in the command route. The operation, its journal row and the campaign's turn would exist while a model is thinking, and a
  misreading would already be an operation.
- Carrying out a clear reading at once. "Clear" would be the model's own opinion of itself.
- Storing interpretations. A backup would then hold words that the player decided not to send.
- Interpreting while the player types. It would send unfinished thoughts to a provider and use up the account's limits.
- One classifier before the interpretation. It adds a task and a wait, and the contract already answers with a reason when the words are no
  action.

## Consequences

- An action from typed words takes two presses and one task, or more after a question or a repair. The list takes no task.
- The task waits in the same fair queue as the narration, so it can be slow after a turn. The page stays usable and offers "Stop".
- A misreading costs a look at the card. A player who confirms without reading it can still do something they did not mean.
- The words, the place, the last narration and the listed options go to the provider of the slot `light`
  ([docs/14](../14-security-and-operations.md)).
- Text in the words or in the narration can try to steer the model. The most it can reach is a proposal of a listed action, which the
  player sees before it happens.
- A fight has its own controls; typed words are not interpreted there.
- How well a runtime reads English and Italian is unknown until the owner tries it.

## Verification

The tests are listed in [docs/15](../15-quality-and-acceptance.md). None of them has been executed, and no runtime has
interpreted any words.
