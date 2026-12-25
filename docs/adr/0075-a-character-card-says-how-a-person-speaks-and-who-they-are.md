# ADR 0075: A character card says how a person speaks and who they are

- Status: Accepted (25 December 2026), implemented in P22.4-A
- Extends the NPC definition of [docs/09 section 4](../09-adventure-packs.md#4-definition-model) and the scene card of
  [ADR 0073](0073-the-narrator-is-told-the-scene.md). [ADR 0007](0007-audience-isolation.md) stands unchanged.

## Context

A pack could give a person a name, a role, a public description and goals. Nothing said how the person speaks. The narrator
invented a voice for each reply, so the same ferry keeper was solemn on one evening and playful on the next, and in Italian the
form of address changed between tu, Lei and voi. The design of P22 also needs what a character values, fears and refuses, before
characters answer for themselves (P22.6) and before any romance content (P22.7).

## Decision

1. **An NPC definition may have a card**: four optional, closed and bounded fields. A pack without them compiles and plays as
   before. No module is needed.
2. **`voice` is public**, because anybody hears it: `manner` (rhythm and choice of words), `avoid` (up to five words or phrases
   the person never uses, separated by commas), `address` (the Italian form of address: `tu`, `lei` or `voi`) and up to three
   sample `lines`. Its texts are in the text catalog, with the visibility of the NPC, so they can be translated.
3. **`persona` and `boundaries` are private to the character**, like its goals: traits, values, fears, what the person never
   becomes, and what the person refuses. They are in no text catalog, so no reader of public text can reach them. They stay in
   the language of the pack, because only a task that plays that character will read them (P22.6).
4. **`adult` is false unless the author says otherwise.** No name, role, description or bond makes a character an adult.
5. **The narrator is told the voice of each person perceived**, as the fact `scene.person.N.voice`, in the existing budget of
   1,200 estimated tokens. Voices come after every short fact and before every description: a description that is left out costs
   an image, and a voice that is left out makes somebody else speak.
6. **Words follow the language of the narration.** `avoid` and `lines` are told only when they exist in it, because foreign sample
   lines would be copied. `manner` is told anyway, with its language named. The form of address is told only in Italian.
7. **The instruction says what a voice is for**: words that sound like it, never the sample lines themselves. The policy label
   becomes `rpgengine.narration.public-policy.v4`. The new label and instruction renew every narrator session.

## Alternatives

- A separate `publicFace` field, as first designed: the public `description` already says what anybody sees, and two such texts
  would drift apart.
- Let the narrator keep its own notes about each voice: a model would then decide who somebody is, and a renewed session would
  lose it.
- Check each reply for the words to avoid: refusing a whole narration for one word costs more than the word. P22.6 decides it for
  replies written in the character's own voice.
- One list of words for each language: the overlay of the pack already translates a text, and a list needs its own identities.
- Read the persona into the narration now: the narrator speaks to the player, who must not learn a fear nobody told them.

## Consequences

- `persona`, `boundaries` and `adult` are validated and stored in the sealed pack, and nothing reads them yet.
- A person known only after being revealed speaks without a voice, because what the pack says about a secret person stays secret.
- A campaign keeps the pack version it started with, so existing campaigns get no voices.
- Both sample adventures give their two residents a card. Lantern Ford has no Italian text, so an Italian campaign there is told
  the manner and the form of address, and no sample lines.
- With four talkative people in one place, their descriptions may no longer fit.

## Verification

`PackCompilerTest#validatesCharacterCards`, `SceneCardTest` (wording in both languages, order, budget, longest voice) and
`NarrationSceneTest` (a real campaign: the voice is told; a persona, boundaries and the voice of a concealed person are not).
Written, not executed. A static analysis of the sources reports no error; it builds nothing.
