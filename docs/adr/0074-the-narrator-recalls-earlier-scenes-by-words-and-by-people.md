# ADR 0074: The narrator recalls earlier scenes by words and by people

- Status: Accepted (25 December 2026), implemented in P22.3
- Extends [ADR 0073](0073-the-narrator-is-told-the-scene.md): a second block of background facts beside the scene card. Its rules
  about presence, public text and past moments stand. [ADR 0007](0007-audience-isolation.md) stands unchanged.

## Context

After a hundred actions the narrator had no way to answer "do you remember the silver bell?". Its session is renewed from time to
time, the continuity block holds a summary and the latest scenes, and the scene card describes the present only. The full-text
search of `ContextAssembler` needs every word of the query to match, which a spoken sentence rarely does, and no caller passes it a
query. So a pact, a person met once or a broken promise was lost, or was made up again with other words.

## Decision

1. **Code chooses up to four memories** for each narration of the latest action, before the narrator is called. No model chooses,
   summarizes or rates them. They are facts identified as `recall.*`, after the scene card.
2. **Only what the player's character already has can be found**: an earlier scene, which is what the player said and what was
   published; a promise the player is party to, open or ended; a current statement the player holds, told with how firmly it is
   held, or common knowledge; the last place where the player saw a person or was told they were. Beliefs of others, promises
   between others, unshared statements and `INTERNAL` events are never read.
3. **The clues are the player's words and the people involved.** Words are compared in their stemmed form, English and
   Italian, because a campaign can change language, without the function words of either. Words that only greet, thank or ask
   ("remember", "tell") are ignored. People are those the narrated events name, also as one target among others, and those the
   player's words name, if the player knows them.
4. **A clue is worth what it is rare.** A word or person found in more than half of the earlier scenes is worth nothing. A memory
   counts only when its clues came together on at most one occasion for every sixteen scenes, so a habitual phrase calls nothing
   back. An occasion is one conversation: scenes at most three commits apart, for at most ten commits. Counting its lines one by
   one, as the first version did, took every talk of six lines for a habit.
5. **The order leaves room for different things**: the best match, the older of equal ones; the best match of the other sort (a
   record beside a scene, or a scene beside a record); what the people call for by themselves; and the origin, the oldest matching
   scene with a person who is a telling clue, or else the oldest matching scene. Without the origin, a question asked twice would
   recall its own first asking instead of what it is about.
6. **Some things need no word.** Somebody who broke a promise to the player, or to whom the player broke one, is met with it. The
   last scene with somebody comes back when they have not met in the latest ten commits. A person who is named and absent brings
   the last place where the player saw them.
7. **The latest ten commits are not recalled**, because the narrator's conversation still has them. Scenes within three commits
   of each other count as one.
8. **A corrected statement does not come back.** A scene that established it or taught it to the player is left out, and the
   corrected statement is told instead. A scene played between the statement and its correction is left out too when it has a word
   that only the old wording has. This also loses a few scenes that use the word for something else, which costs less than a
   narrator who contradicts the correction.
9. **Quotations are exact.** The best scene is quoted with up to 160 characters of what the player said and 400 of what was told,
   the others with 80 and 140, around the sentences that share most. A text in another language says which. The whole block takes
   at most 800 estimated tokens (1,600 bytes as rendered). A memory that does not fit is left out and the next one is tried.
10. **The block says in words that more was found, never how many**, because prose may state any digit found in a fact.
11. **No index and no migration.** Each search reads the rows of one campaign. An index is added when a measurement asks for it.
12. **The instruction says what a memory is**: something past, known only to the player's character and to the people it names. The
    policy label becomes `rpgengine.narration.public-policy.v3`. The new label and instruction renew every narrator session.

13. **A search that fails costs the memories, not the narration.** Each statement may take one second. After an error the
    narration goes on with its events and its scene.

## Alternatives

- One search that joins the words with OR and orders by `ts_rank`: the rank does not know how common a word is in this campaign, so
  "the road" in every scene would weigh as much as "the silver bell" in one.
- Vectors of meaning: they need another model, which this project does not add for memory
  ([docs/08 section 11](../08-memory-and-continuity.md)). They would also find paraphrases, which this block does not.
- Let the narrator ask for memories: a second request for each action, and a wrong question finds nothing.
- Rely on summaries: they lose the exact words, and they stay off by default until P22.13 measures them.
- Tell how many memories were left out: the number would become a digit the prose may state.

## Consequences

- A narration request grows by at most 800 estimated tokens. Most actions recall nothing and cost only the search.
- A paraphrase without a shared word or a named person finds nothing. A place is found by its words only, not by its identity.
- Words spoken during a fight are not used as clues.
- The player's old words do not say which language they are in, because the event does not store it. No command changes the language
  of a campaign today; the one that will must store it.
- The days and the digits inside a quotation may be stated by the prose, as with every fact.
- Whoever is present may be made to speak about a memory they were not part of. Only the instruction forbids it until P22.6 records
  what each character witnessed.
- The time of a search grows with the campaign. The probes log it at 100, 300 and 500 turns.
- `ContextAssembler` keeps its own search, which still needs every word.

## Verification

`RecallTest` (choice, order, wording in both languages, budget) and `NarrationRecallTest` (real campaigns in English and Italian:
an exact pact, a person met once with a broken promise, a corrected fact, a secret of somebody else, a promise between others and a
habitual phrase at 100, 300 and 500 turns). Written, not executed. An independent review by reading led to the present form of
points 3, 4, 8 and 13. A static analysis of the sources reports no error; it builds
nothing.
