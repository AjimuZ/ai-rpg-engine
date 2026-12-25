# ADR 0082: Whoever is spoken to answers for themselves

- Status: Accepted (25 December 2026), implemented in P22.6-C
- Builds on audience isolation ([ADR 0007](0007-audience-isolation.md)), the character-voice role
  ([ADR 0039](0039-a-character-voice-role-for-combat-replies.md)), the character card
  ([ADR 0075](0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md)) and what people remember
  ([ADR 0081](0081-people-remember-what-they-were-part-of-or-saw.md)). It decides what ADR 0075 left open: whether an answer is checked
  for the words its speaker never uses.

## Context

One narrator spoke for everybody. It is told how a person sounds, but not what they are like inside, because it speaks to the player. It
could not know what this one person remembers, and nothing in the engine said whether they are pleased to see the player.

## Decision

1. **The person answers in place of the narrator.** When an operation is a line to one person, one `character-reply` task runs in
   that person's own audience (`character:actor:<id>`) and its answer is the presentation of the operation. The number of calls
   stays the same.
2. **An operation is a line when nothing else happened in it.** Its public events are the words and what they did between the two: a
   name, a fact or a rumor the person tells, a promise made or ended. A line that also completes a quest, or after which the player has
   already acted again, is told by the narrator. So is one whose person comes from a dependency pack, has no definition, or whose context
   cannot be read in time.
3. **The person is given their whole card.** Persona and boundaries, which no other task reads, the place, who else is there, the open
   promises between the two, their own memories, and what was said in the latest commits.
4. **What only the person knows is not in the context.** Everything they say reaches the player, and only an event teaches the player
   something. The person is given the statements that the player's character has too. Every other statement of the campaign, the words of
   promises between others and every fact of the pinned packs that nobody has told the player, in both languages, are compared with the
   card first: a card that repeats one is not used, and the narrator tells the line. Then up to 256 of them are guarded phrases: an answer
   that repeats one is refused. A phrase counts without the punctuation around it, and both with the names it has and with the labels the
   card gives in their place.
5. **Their memories are their own.** Without an `actor_episode` they do not remember. The oldest pinned memory and the five newest
   pinned ones come first, then up to four others by the words just said, the place, the people present and age. The context says when there
   are more, so that nobody denies what they were not told.
6. **The engine offers the stances.** The bond and what the player's character last did to the person in seven days add up:
   warm or plain, plain or guarded, cold or guarded. Refusing is offered to whoever has a boundary. An answer with another stance is
   refused. The bond leans once a dimension has used a third of its room from where it began; a dimension that good deeds lower counts
   the other way.
7. **An answer never uses a word its speaker avoids**, when the pack gives those words in the language of the answer, and never
   repeats a text of the persona. Boundaries may be said aloud.
8. **Both sides know what was just said.** A person's answer is not in the narrator's conversation and the narrator's scenes are not in
   the person's. Up to three publications of the latest ten commits are told as facts to whoever did not tell them; a person gets
   only their own words of them. One that says what the owner has corrected since is left out, and a search that fails costs these facts
   only.
9. **A renewed session of this role gets no summary of what came before.** The summary would hold everything the person knows. Each task
   brings what it may use.
10. **When it fails, the receipt is shown**, after one repair, as for the narrator. The narrator is not asked in the person's place,
    because that could double the cost of a line. Somebody who dies or goes away while the answer is written says nothing.

The policy label of the task is `rpgengine.narration.character-policy.v1`. That of the narrator becomes
`rpgengine.narration.public-policy.v11`, which renews every narrator session.

## Alternatives

- Ask for the answer and then for the narration around it: two calls for the most frequent thing a player does.
- Give the person all they know and tell them what to keep quiet: an instruction does not keep a secret, and a check finds only
  repeated words.
- Let the model choose any mood and record it: who somebody is to the player would then depend on a sentence.
- Give the narrator the persona too: it speaks for everybody, to the player.
- Fall back to the narrator after a refused answer: it hides that the person's answer failed, and costs up to two more calls.
- Refuse a whole narration for one avoided word: the narrator tells several people at once, so it is still only told.

## Consequences

- A person can be asked about a secret and cannot lie about it knowingly: they do not know that they hold it back. They say that they
  cannot or will not tell. An author who wants a person to hide something writes it as a boundary, without the secret itself.
- Every fact counts as untold until somebody tells it, also one the author marked public, because no text shows it to the player before.
- A secret of the plot does not belong in `persona`: the answer may be led by it, and only a repetition word for word is refused. A card
  that repeats one word for word is never used until the player has learned it.
- Names in the card that the player has not learned are replaced by the label, when they are written whole.
- The stance is checked and not stored. The stage can show it with P22.15.
- What a sentence implies is not checked. That stays an evaluation by people.
- A trade, a gift, a journey and everything else are told by the narrator, who still lets people speak there.
- Creatures have no voice of their own.

## Verification

`CharacterReplyContractTest` and a case in `ContractSchemaTest` (the contract), `CharacterReplyAssemblerTest`, `WithheldTest`,
`SceneTextsTest`, `PersonalMemoryTest`, `LatelySaidTest` and `RelationshipRulesTest` (pure rules), and `CharacterReplyInPlayTest` (a
real campaign with a scripted runtime: who answers, what they are given, whose memories, a long life, a secret, a card that tells one,
a correction, the stances, a death meanwhile, memories that cannot be read), with changed cases in `MemoryContinuityTest`,
`GroundedNarrationTest` and `NarrationRecallTest`. Written, not executed. No answer of a live model was read. A static analysis of the
sources reports no error; it builds nothing and does not read SQL.
