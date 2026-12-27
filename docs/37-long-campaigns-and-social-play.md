# Long Campaigns, Social Play and Combat Balance

## 1. Scope and status

The owner asked on 24 December 2026 for a study of other projects' code, to improve long campaigns: memory, consistent
characters, an in-game book that fills itself, party management, social links, dating-sim and visual-novel play, and combat
balance. Not every campaign has to involve fighting.

This document turns that study into a design. **Everything here is a proposal unless a line says it is delivered.** The work is
split into the tasks of [P22](16-development-roadmap.md#27-p22--long-campaigns-social-play-and-balance), in dependency order.
Each task that changes a recorded decision needs its own ADR first; section 15 lists them.

What was done: static reading of the pinned sources in section 2 and of this repository, and a Python re-implementation of the
combat rules used to measure fights (section 13). What was **not** done: no competitor was run, no Java was compiled, no engine
test was executed and no model was called. Numbers marked *start* are first values to calibrate, not results.

## 2. Sources

Only ideas were studied. No code, prompt, text or media is copied, whatever the license says, and this document claims nothing
about license compatibility. The [competitive analysis](27-competitive-analysis-and-gaps.md) covers five earlier projects with
the same evidence rules.

| Project | Commit read | License text in the tree | Studied for |
| --- | --- | --- | --- |
| [1A7432/loreweaver](https://github.com/1A7432/loreweaver/tree/2c1ea3c7372932a8143b92fa4982381d7560c1fa) | `2c1ea3c737`, 2026-12-01 | MIT | memory, book, stage |
| [ackness/covel](https://github.com/ackness/covel/tree/725e31a262b487d3cd8fb15d361b2910779a2813) | `725e31a262`, 2026-12-23 | MIT | stage, bonds, book |
| [AventurasTeam/Aventuras](https://github.com/AventurasTeam/Aventuras/tree/7df4c477065ed0c2dab13eec32e7a48cf4274e23) | `7df4c47706`, 2026-12-24 | AGPL-3.0 | memory, book |
| [diceframe/diceframe](https://github.com/diceframe/diceframe/tree/c07d40a6143ec620ffdbbb83d7f53fc23cebb0a4) | `c07d40a614`, 2026-12-25 | AGPL-3.0 | memory, play without fights, combat |
| [electricsheephq/WorldOS](https://github.com/electricsheephq/WorldOS/tree/721ddd7df3dd2503ea749b070f9530fd8cca0073) | `721ddd7df3`, 2026-11-26 | source-available commercial EULA | party, book, combat |
| [horizonfps/project-lunar](https://github.com/horizonfps/project-lunar/tree/20a284eb91d9f3da5d670cc08b61c7ec11bff067) | `20a284eb91`, 2026-09-07 | no license file in the tree | memory, characters, combat |
| [jschm42/taleweaver](https://github.com/jschm42/taleweaver/tree/7d968c6f7cac6930f26a982859bc8a96dc979973) | `7d968c6f7c`, 2026-12-24 | MIT | party, stage |
| [Lebbitheplow/open-game-master](https://github.com/Lebbitheplow/open-game-master/tree/3e777587fddcc493b4896481604719a79b877e0b) | `3e777587fd`, 2026-12-23 | MIT | every theme |
| [linux4life1/front-porch-AI](https://github.com/linux4life1/front-porch-AI/tree/6df7db34d0e24101e6bcb4a597c2ca9faddc1a5f) | `6df7db34d0`, 2026-12-18 | AGPL-3.0 | characters, bonds |
| [lovetimo0421/yumina-oss](https://github.com/lovetimo0421/yumina-oss/tree/1442335ead3a563d0416e6ff839919327252009e) | `1442335ead`, 2026-12-21 | AGPL-3.0 | memory, bonds |
| [MoonlightByte/NeverEndingQuest](https://github.com/MoonlightByte/NeverEndingQuest/tree/d1280a777b7cceff2607051e46f50686ac81c188) | `d1280a777b`, 2026-12-24 | Fair Source 1.0 | memory, characters, party, combat |
| [RachelForster/Shinsekai](https://github.com/RachelForster/Shinsekai/tree/dcc0355d0c6fab7362dea4c55c95ad9de6bb2aa7) | `dcc0355d0c`, 2026-12-24 | PolyForm Strict 1.0.0 | stage |
| [Sagesheep/NarrativeEngine-P](https://github.com/Sagesheep/NarrativeEngine-P/tree/842665b9a3569a91cd94497ea0a535360fe25fad) | `842665b9a3`, 2026-12-19 | MIT | memory, characters, combat |
| [stefanocaronia/rpg-engine](https://github.com/stefanocaronia/rpg-engine/tree/3b32fee1a1b62f454b1b1612d1fe76c3536e694f) | `3b32fee1a1`, 2026-12-23 | MIT | book, combat |
| [mistval/yozakura](https://github.com/mistval/yozakura/tree/7acd9a0cc266ed7acc77335a6a1f5e8099e12ee9) | `7acd9a0cc2`, 2026-12-01 | AGPL-3.0 | characters |
| [envy-ai/ai_rpg](https://github.com/envy-ai/ai_rpg/tree/e92ee76268efb47e7f91fba1eb2ae48aaac50d0c) | `e92ee76268`, 2026-11-13 | MIT | bonds, party |

Codes such as [Y1] link to the line that shows a mechanism. A mechanism that exists in code was not observed
running.

## 3. What blocks long and social play today

| Blocker | State |
| --- | --- |
| A campaign had no NPC, so nobody could be addressed | Closed by P15.7: every new campaign starts with its packs' NPCs, and both samples have residents |
| The page had no control outside a fight | Closed by P08.8-C: people, places, quests, items, rests and waits, with an explicit confirmation |
| The narrator knows a name and the current events, nothing else | Written, not executed: the scene, and earlier scenes and promises ([P22.2 and P22.3](#5-what-the-narrator-is-told)). Voices (P22.4) and bonds (P22.7-C) are written too |
| Speech changes only a number | In part written, not executed: a question about a topic fills "What you know" (P22.5-A), people pass on rumors (P22.5-B), and promises are made, kept and ended from the page (P22.5-C) |
| Bonds are invisible and can be farmed | In part written, not executed: repeating counts less, causes have limits, and endings and deeds count (P22.7-A); a bond has stages that begin with a scene, and people have tastes (P22.7-B); the page shows both in words (P22.7-C); a romance is asked for and answered (P22.7-D). Open: the other person starting (P22.11) |
| Quests cannot read the social world | In part written, not executed: meetings, talks, bonds, stages, companions, promises, facts and ended fights (P22.8), the part of the day, the weekday and dated events (P22.10), moments and choices (P22.11-A) |
| The past is a list of events | In part written, not executed: a page per place, person, thing, recipe, quest, statement, faction and adversary, a searchable chronicle, lines with names, marks for what is new, bookmarks and notes (P22.9). Open: the time of a page on a long campaign |
| Old story is stored and never read again | Written, not measured: turning points, chapters and books are told again, the last two only where the player turned the story memory on (P22.13) |
| Companions follow and never fight or answer | Open: nobody can invite or dismiss one (P22.14) |
| The stage shows only the last passage | Open: up to seven earlier passages of the same reply are visible only in the chronicle (P22.15) |
| Fights offer no decision | Open: see section 13 (P22.1, P22.16) |

## 4. Rules every part keeps

1. **The engine decides, the model words it.** No approval, memory, promise, consent, clue or outcome comes from model text
   ([ADR 0003](adr/0003-canonical-transactions.md)). Two sources show the cost of the alternative: affection read from keywords
   [Y2] and odds taken from the player's prose [U1].
2. **Every audience sees only its own knowledge** ([ADR 0007](adr/0007-audience-isolation.md)). A page, a count, an empty slot, a
   file name and a suggestion are all ways to leak. One source filters witnesses at the scene level and loses the filter in its
   higher summaries [U2]; another hides undiscovered quests only in the browser [Q1].
3. **Absent data keeps today's behavior.** Every new pack field is optional, so old packs keep their hash and their rules.
4. **Each stored change cites its cause**, as relationship changes already do
   ([ADR 0050](adr/0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md)).
5. **No extra model call by default.** Where one could help, it is optional, bounded, and never on the player's turn.
6. **English and Italian from the start**: authored text goes through the pack's locale overlay, engine text through both catalogs.
7. **A number never creates consent, romance or an obligation** ([gameplay modules](10-gameplay-modules.md), section 12).

## 5. What the narrator is told

The narration contract already accepts up to 64 public facts that the narrator may cite and need not tell. Before P22.2 only the
current events were sent.

**Scene card (P22.2, written: [ADR 0073](adr/0073-the-narrator-is-told-the-scene.md)).** Code adds a bounded block of public facts,
in this order, within its budget (*start*: 1,200 tokens). Descriptions are given up before any short fact:

1. the place: public name and description, and the world day and part of the day;
2. each perceived person present, at most four: name, role, voice with form of address (P22.4-A), public description;
3. promises between the player and somebody present;
4. the active quests with an open objective, by public title;
5. the player's conditions. Packs cannot say yet which ones others can see.

Since P22.11-B the authored moment that waits for the player, or was just told, follows the time ([ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)).

Every perceived person present may speak, not only the one addressed. Facts are marked as background, so an old or static fact is
never told as a new event. The policy label and its hash change, which renews the narrator's sessions.

**Recall block (P22.3, written: [ADR 0074](adr/0074-the-narrator-recalls-earlier-scenes-by-words-and-by-people.md)).** When the
player's words or the people involved call back something older, code adds up to four past items (*start*: 800 tokens): the best
match with its original passage, the others shorter [N1]. Any word can match, because the present full-text query needs
every word and a whole sentence rarely has them, and each word or person counts by how rare it is in the campaign. Items from the
same scene are not repeated, and the block says that related memories were left out [A1], without a number, because
prose may state any digit found in a fact.

**Proof without a model.** A seeded campaign in both languages plants a promise with exact words, a person seen once, a broken
promise, a secret known to one character and a corrected fact. At 100, 300 and 500 turns a test asks for each one and checks that
the context holds it, that the wrong audience does not, and that the size stays in budget. This is the first part of P18.1.

## 6. Characters who stay the same person

**Character card (P22.4-A, written: [ADR 0075](adr/0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md)).** Optional
fields of an NPC definition. What anybody sees stays in the public `description`:

| Field | Audience | Content |
| --- | --- | --- |
| `voice` | everybody | manner, up to five words the character never uses, Italian form of address (tu, Lei, voi), up to three sample lines, each translatable |
| `persona` | the character only | up to three traits, values, fears, and what the character never becomes |
| `boundaries` | the character, and the player once stated | what the character refuses, whatever the bond |
| `adult` | engine | required before any romance content (section 9) |
| `knownAs` (P22.4-B) | the player until the name is learned | "Ferry keeper", written like a name. The first talk teaches the name; somebody else can tell it too (P22.5-B.2) |

The card never changes during a campaign. Slow change comes only from authored milestones: a typed condition (an episode, a bond
stage, a quest ending) and a closed effect (one more trait sentence, a stance, a fact that may now be shared, a new look). Each
one fires once and records its cause [F1].

**Names.** One reader answers "what may this viewer call this person" ([ADR 0076](adr/0076-a-person-is-known-by-a-label-until-the-name-is-learned.md)).
Options, narration, panels, image requests and exports use it instead of the stored name, and sort by its answer. The label has no
article, because it stands where a name stands. Learning a name is a claim and a belief, and the event that teaches it keeps the
label beside the name. Similar names are asked, never
merged silently [O1].

**Life status (P22.6-A, written: [ADR 0080](adr/0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)).** ACTIVE, AWAY, CAPTIVE or
DEAD, with the causing event. DEAD is final except for an explicit owner
correction. A dead or absent person cannot speak, trade, follow a routine or be addressed
[Q2]. The author writes each change with its condition and its words; whoever is there sees
it, and everybody else has to be told. The owner correction is not written yet.

**What a character remembers (P22.6-B, written: [ADR 0081](adr/0081-people-remember-what-they-were-part-of-or-saw.md)).** At commit,
code writes one episode row for each named character who was the target of a public event or was present: event, role (target, witness,
told by), kind and a pinned mark. First meeting, promise made, kept or broken, gift, rescue, betrayal, confession, stated boundary,
joining and leaving are always pinned. A character's context gets its pinned rows first (*start*: six), then the best others by place,
people and age. No row means the character honestly does not remember [Q3]. Older campaigns have no
rows, and the engine does not guess them. Confession and stated boundary are not written yet.

**Answering in its own voice (P22.6-C, written: [ADR 0082](adr/0082-whoever-is-spoken-to-answers-for-themselves.md)).** A line said to
one person gets one reply built from that person's own audience, in place of the narration call, so the number of calls does not grow.
The engine offers two or three stances computed from the bond, what the player last did to the person and the boundaries; the reply must
return one of them [N2]. What only the person knows is not in the context, because everything they say
reaches the player. Before publishing, code checks that the speaker is alive and there, that the stance was offered, and that no withheld
phrase, no text of the persona and no word they avoid appears. One repair is allowed, then the receipt is shown, as today.

## 7. Speech with an effect

P22.5 gives words three possible effects, all chosen by the player and confirmed:

- **Ask about a topic (P22.5-A, written: [ADR 0077](adr/0077-a-question-teaches-facts-the-author-wrote.md)).** An NPC declares
  `topics`: a question, a condition and the pack facts it reveals. The answer writes the claim and the player's belief, with the
  NPC as informant. A topic is listed while it still teaches something.
- **Promise something (P22.5-C, written: [ADR 0079](adr/0079-a-promise-ends-by-what-the-engine-sees.md)).** The player's exact words,
  the person and an optional deadline in world time become a commitment. Reading a promise out of free text may only *propose* it; it
  never creates one, and nothing proposes one yet.
- **Keep, break or release a promise.** Kept by an engine condition (the quest ended, the character came back) or by an explicit
  action, which moves no bond. An overdue promise becomes BROKEN when world time passes its deadline. An item delivered is not a
  condition yet.

Pack facts have an ID, so they can be translated and unlocked. So far only a topic opens one. By design a fact also opens with its
page, by a visit, or when a predicate becomes true. Unlocks per commit are bounded and the rest stay due. A secret fact never
reaches the narrator before its unlock, because what the narrator reads can end up in its prose.

**Rumors (P22.5-B, written: [ADR 0078](adr/0078-a-rumor-is-a-fact-somebody-only-heard.md))** are the same facts with the stance
RUMORED and a named source. They start with the people the author names, also because of something the player did, and travel along
the report routes. The page says "Heard from Mara", when, and "Not verified". Whether a rumor is true never appears in any reply. One
source keeps a rumor list that nothing in play ever fills [T1], so both samples have rumors that
travel.

## 8. The in-game book

**Every section of the table is written, not executed
([ADR 0087](adr/0087-the-book-is-read-from-what-play-has-stored.md),
[ADR 0089](adr/0089-the-book-knows-people-as-the-character-last-knew-them.md)), and so are marks for what is new, bookmarks and notes
([ADR 0090](adr/0090-what-the-player-keeps-beside-the-book-is-not-part-of-the-world.md)).** Not there: one list of all bookmarks, and marks in an
export.

P22.9 is one read-only projection beside the panels. No model writes it, and opening it changes nothing in the world. Two sources
build the same idea from stored rows alone [O2], with an allowlist of fields a player may see
[L1].

| Section | One page shows | Source |
| --- | --- | --- |
| People | how you met, last place and time seen *as far as you know*, role, what you know and from whom, promises, moments, bond words | actors, sightings, claims, commitments, relationship changes |
| Places | heard of, reached or visited; dates, people seen there, quests, routes with travel time; district, city, region | visits, movement events, pack locations |
| Factions | what is publicly known, your standing in words, what changed it | quest endings, clocks |
| Things and tales | notable items, recipes, facts and rumors, each with its source | inventory events, claims |
| Adversaries | seen, faced, understood, and how each encounter ended. "Understood" comes from observing, talking or an authored fact, not from a kill [W1] | encounter participants, assessments |
| Quests | state, objectives reached, public outcome | quest state |
| Endings | the endings reached, each with its epilogue; never how many there are (P22.11-C) | ending events |
| Chronicle | events by day and place; a line opens the passage that told it | public events, published narration |

Rules:

- Filter first, then search, count and sort. Unmet people and hidden facts leave no empty slot and no count.
- Pages use public names, and so do the event lines, which showed IDs before.
- Lists have cursors instead of a fixed cap, and a page opens in bounded time on a 500-turn campaign.
- A person known only by sight has a page under their label [R1]. When the name is learned the
  page keeps its history and notes.
- "New since you last opened it", pins and private notes live outside world state. A note reaches the narrator only if the player
  shares it, within a visible limit, as the player's opinion and never as a fact.
- The map is a view of known routes with an equal, accessible list. A drawn map is optional artwork.

The first delivery can hold places, items, quests, adversaries and the chronicle. People, facts and bonds fill in as P22.5 to
P22.7 arrive.

## 9. Bonds, social links and romance

**Pacing (P22.7-A; written, not executed; [ADR 0083](adr/0083-bonds-follow-what-the-player-does-not-how-often.md)).** Repeated acts
count less: 100, 60, 30, then 0 percent of the declared change for the same cause and person within one world day (*start*). Each cause
may also declare a limit. Quest endings, encounter outcomes and the deeds an author marks them with (mercy, cruelty, honesty) are
causes, so bonds follow what the player does and not how often they say hello [W2].

**What the player sees (P22.7-C; written, not executed; [ADR 0085](adr/0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md)).** Words
and reasons, not points: "Brought you closer: a promise you kept." The page shows a bond as it was when the two last dealt with each
other, so it never reports what somebody far away thinks by now. The narrator is told the same about the people present.

**Stages (P22.7-B; written, not executed; [ADR 0084](adr/0084-a-bond-grows-by-scenes-and-is-never-taken-back.md)).** An NPC may declare
up to ten ordered stages, and the author's names for them say whether it is a friendship, a rivalry or a mentorship. Reaching the value
makes a scene *available*. The stage rises only when the player starts that scene and it is committed. A minimum world time
separates two stages (*start*: 1, 2, 3, 5 and 7 days). A stage never falls by arithmetic; harm marks the bond as strained until
amends are made. A scene can open small things: a secret, a place, a contact. Still open: +1 on a social check with that person
(P22.12).

**Tastes (P22.7-B; written, not executed).** `loved`, `liked`, `disliked` and `refuses` list items or tags. A gift's price never matters,
and a taste never turns a no into a yes: what is refused stays with the player. The book shows a taste learned on the page of the person (P22.9-B).

**Romance is a separate module, off by default**, and needs both the pack and the player to switch it on. The owner agreed to it for the first
version on 25 December 2026 (P22.7-D; written, not executed; [ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)):

- The compiler refuses a romance block on an NPC without `adult: true`, and the player confirms an adult protagonist. The check is
  repeated at commit. It is a rule of the engine, not a sentence in a prompt.
- The states are none, interested, courting, together, committed and ended. Each step is an explicit question with two answers.
  The person answers from authored rules: yes, not yet with a visible reason, or no. No model and no dice decide it: in
  one source a refusal near the threshold is a die roll, so asking again can work [O3]. Attraction, exclusivity and
  the player's consent to advances are checked in code there too [O4].
- An authored "not interested" is permanent and cannot be worn down. A refusal costs nothing and keeps the
  friendship. Either side can step back at any time. As built, a refusal costs nothing at any time, because nothing can be asked twice on one day.
- Stated boundaries, on either side, override every value.
- Scenes are not explicit; they close before intimacy. A campaign setting can lower the tone further, not raise it.

**The other person starts too.** Code picks at most one due moment: a talk, a request, an apology, a letter after a long absence.
It waits between moments, expires quietly and never punishes the player for not seeing somebody [O5].

## 10. Campaigns without a fight

**Conditions (P22.8; written, not executed; [ADR 0086](adr/0086-conditions-read-the-social-world.md)).** Closed atoms ask for a bond's
value or stage, whom the player met and spoke with, a fact heard or known, the state of a promise, a companion and how a fight ended. One
evaluator serves quests, topics, rumors and lives, and later moments, activities and endings. What waits is also looked at after plain
words and after a settled fight. What a command itself says or settles counts at once; what its commit works out counts from the next one.
A threshold fires when it is crossed, once [Y3]. The part of the day and the weekday can be read since P22.10-A
(written, not run). Moments seen and choices made follow with P22.11.

**Calendar and activities (P22.10).** A pack may name parts of the day, weekdays, months and dated events over the existing
clock, which stays the only time authority. Two commands follow: do an activity (place, part of the day, duration, cost, result)
and arrange a meeting (the person accepts or declines by rule; missing it breaks a promise). The screen shows "Tuesday evening,
five days to the festival" and at most three open deadlines, each with what happens if it is missed. The best structured
example studied is a school world without fights [C1].
*Written so far (26 December 2026, not run):* names for the hours, days and months, and the hour a playthrough begins at (P22.10-A); dated
events that are told once, and the list of what is coming with the open deadlines (P22.10-B); activities with a place, hours, a duration, a
price, a result and a limit, and the condition that counts them (P22.10-C); meetings that a person accepts or declines by the author's
condition, comes to and can be missed (P22.10-D). Lantern Ford begins at dusk and uses all four (P22.10-E).

**Moments (P22.11).** An authored scene says who must be there, where and when, its condition, a brief for the narrator, optional
choices with closed effects, a limit of exchanges and a default way out [S1]. After a command code selects
at most one [C2]. It is offered three times at most and never during a fight. A choice is a command: the
effect is committed first and the prose follows. Endings are named moments with an epilogue, one per route, and the campaign may
continue after them.
*Written so far (26 December 2026, not run):* moments and choices with everything above (P22.11-A,
[ADR 0097](adr/0097-a-moment-begins-by-itself-and-the-player-decides.md)), and the choices on the page, the brief, the narrator who leaves the decision to the
player, and the memory of those present (P22.11-B). The default way out has no effects, so silence costs nothing by itself.
Endings are written too (P22.11-C, [ADR 0098](adr/0098-an-ending-closes-a-route-and-the-campaign-goes-on.md)): a moment without choices, an
epilogue, a route that ends once, and a section of the book. Lantern Ford asks one question and has two
endings (P22.11-D), so it can be played to an ending without a fight.

**Attempts, contests and investigations (P22.12).** The 2d10 check of [gameplay modules](10-gameplay-modules.md) section 2 becomes
a command outside fights, with the difficulty shown first. A contest is a short race: goal 4 against pressure 3, where a
declared want of the other person wins without a roll and an offence adds pressure. By calculation, at difficulty 12 a total bonus
of 0, 2 or 4 wins 31, 70 or 93 percent, and one known want raises the first two to 46 and 80. Learning about a person is therefore
the best preparation. An investigation needs three ways to reach every required discovery, checked when the pack is compiled
[O6].
*Written so far (26 December 2026, not run):* attempts (P22.12-A,
[ADR 0099](adr/0099-an-attempt-shows-its-chance-and-is-rolled-once.md)). They are activities with a check, so an author says where one can be
made; the page shows the difficulty, the bonus with its reasons and the exact chance first. Then contests (P22.12-B,
[ADR 0100](adr/0100-a-person-is-won-over-in-a-short-race.md)): the race above, in the definition of a person. A known want is one step
without a roll, once in each contest. Which want the player knows is a fact they have learned. Then investigations (P22.12-C,
[ADR 0101](adr/0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)): an activity can find facts out, an objective can be a question that a
fact answers, and a pack whose quest needs a discovery with fewer than three ways is refused.

**Losing continues the story.** Defeat policies become pack data: wakes elsewhere, captured, something taken, owes a debt, carried
out by a companion. The stakes are shown before the fight. Encounters must not become more frequent after a loss, a death spiral
found in one source [D1].
*Written so far (26 December 2026, not run):* all of these (P22.12-D1,
[ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md), and for the debt P22.12-D2,
[ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)). A capture is another place and the author's words. A debt is a promise that is paid in person. A fight begins only when the
player starts it, so a loss brings no other one.

## 11. Memory for hundreds of turns

P22.13 completes [memory and continuity](08-memory-and-continuity.md):

- **Milestones** are computed from typed events, with one importance scale: first meeting, promise made, kept or broken, stage
  reached, somebody joined or left, quest ended, death, major discovery. They are a list the model cannot lose
  [O7].
- **Chapters** close at an arc boundary, a quest ending or after a number of summaries. Each is written from its summaries plus the
  milestone list. Contexts carry the newest chapters in full and older ones in one sentence. About twenty chapters form a book
  [N3]. A corrected source makes only its own chapter stale.
- **Search always covers the original events**, never only the summaries. In one source a summary silently forgets its own key
  facts [D2], and a rolling summary of summaries loses minor people for good [Y1].
- **Pressure decides when to summarize**, not a fixed count: when unsummarized events would leave the window, or at a scene
  boundary, after the narration is published [L2]. At most two jobs per turn, with a daily ceiling.
- Characters never receive a chapter that covers an event they did not witness.

*Written (27 December 2026; the last part not run):* the milestones (P22.13-A, [ADR 0104](adr/0104-turning-points-are-read-out-of-the-events.md)). They are
in the block a renewed session starts with, and the book can show its chronicle with them alone. Pressure and the ceilings (P22.13-B,
[ADR 0105](adr/0105-pressure-asks-for-a-summary-and-play-does-not-make-one-stale.md)): a summary is due at 16 untold events, or at 8 when a
scene ends, and only a correction or a restore takes it away. Chapters of three to six summaries and books of ten chapters (P22.13-C,
[ADR 0106](adr/0106-chapters-retell-summaries-and-books-retell-chapters.md), which says why not twenty). The setting (P22.13-D, [ADR 0107](adr/0107-the-player-turns-the-story-memory-on.md)): the player turns the story memory on for one
playthrough, on its page, and sees the attempts it used.

Estimated cost at 500 significant actions: about 40 to 110 light calls for summaries and up to 20 for chapters, zero when off. Turning it
on by default waits for live measurements, as docs/08 requires.

## 12. The party

P22.14 changes who decides, then lets companions fight.

- **Invite and answer.** The bond makes a person *willing*. The player invites, the person accepts or declines by rule. States:
  traveling, waiting here, at home, away. *Start*: two active companions, four at most.
- **A warning before leaving.** Content, uneasy, warning, ultimatum, leaves. No step is skipped except for a declared red line, and
  nobody leaves during a fight [O8]. One threshold today makes a companion join and leave on a single point; two
  thresholds fix that.
- **In a fight a companion is itself**, with its own numbers, wounds and equipment. At zero Health it is down, not dead, unless the
  pack says otherwise and says so before the fight [T2].
- **Stance and one free order.** Balanced, aggressive, protective or support, plus attack this, protect them, hold, fall back.
  Orders are buttons, never read from words, so both languages work the same. The stance weighs the options of one deterministic tactic
  [N4]. The owner may play the companion instead.
- **Non-fighters stay in the scene**, speak and are never targeted.
- Companions must not join fights before section 13's target and defeat rules change.

## 13. Combat: what was measured and what to change

The simulator re-implements the rules from the Java sources and docs. It repeats the worked fight of
[scenario 20](20-worked-scenarios.md) event by event and several values that the Java combat tests assert. Win rates come from
scripted players (4,000 to 10,000 fights each, 95 percent half-width at most 1.5 points) or from exact calculation. The bodies of
the minor, elite and anchor tiers are assumptions, because the engine defines none. **These are not balance claims**; docs/11
section 17 reserves tuning for a versioned revision with human playtests.

| Finding | Measured |
| --- | --- |
| The first fight of both samples is close to a coin toss | The ready-made character (both attributes and the weapon skill at 2) wins 61.4 percent. Creation uses the pack's fixed pool of 8, not the documented 24 |
| The character the browser created loses it | Before P22.1-B, New playthrough offered no ready-made character, so every attribute and skill was 0: 0.8 percent of the fights are won. Leaving always works, and the truce of both fights has no check |
| A fight offers no decision | Strike then Guard is optimal in every state of nine exactly solved cases. In a duel the third action point is worth nothing, because Brace already gives the same +2 |
| One attribute decides | One more point of the attacking attribute is worth 26 or 27 points of win rate; Insight 0.5; Resolve 0. A social character is punished whenever a fight cannot be avoided |
| A larger party is weaker | At the same relative band, 150 percent, one to four actors win 43, 13, 3 and 0.5 percent. Every opponent aims at the player, and the player's fall alone is DEFEAT |
| The threat cost does not predict difficulty | Three rosters of cost 12 are won 43, 78 and 88 percent |
| Wounds add up | Three such fights in a row are won 6 percent of the time with a pool of 8, and neither sample lets the player rest. The abilities of both samples restore 1 outside a fight, free and without limit, so this holds only for a player who does not repeat them |
| A solo player often has no legal roster | 46 of 320 combinations of party, level and band are empty, 45 of them solo |

**Content only, no engine change (P22.1).** In both samples: pool 12; `steady` and `stim-patch` also heal 2 in a fight for one
action point with a cooldown of two rounds; a rest at a safe place; and in the second sample the combat roles are split between
its two attributes. For the ready-made character the first fight then goes from 61 to 93 percent, and the share of turns with a
real choice from 0 to 42 percent. The rest at a safe place was modeled only as Health regained between fights, without its time or
its interruptions.

**The first version of this section was wrong about who plays that fight.** It called the ready-made character "preselected", but
the page did not offer one. For a character with every value at 0 the same changes raise the first fight from 0.8 to 10.3 percent
only. Content alone therefore did not make the first fight fair in the browser. Since P22.1-B, New playthrough offers the
ready-made characters of a pack and preselects the first one
([ADR 0072](adr/0072-new-playthrough-offers-the-ready-made-characters.md)).

**Rules, each a versioned revision (P22.16):**

1. Opponents choose the nearest target, then the one struck least this round. Four against four standard bodies: 78 to 99.6 percent.
   (Written in P22.16-B, [ADR 0109](adr/0109-a-fight-keeps-the-combat-rules-it-began-with.md).)
2. Allies may continue when the player falls, if the template says so.
3. One small ability for Resolve (heal) and one for Insight (precise damage). The gap between the best and the worst build falls
   from 56 to 9 points at pool 24.
4. A declared Health pool that grows with level (*start*: 16 + 2 per level) replaces the unimplemented formula. (Written in P22.16-C.)
5. Statistic bands per threat tier and one growth table per level, first as warnings for authors. (Written in P22.16-C as one body for each tier and a distance in steps,
   [ADR 0110](adr/0110-a-threat-tier-stands-for-a-body.md).)
6. `threat-heuristic/2`: 25 percent cost per level and a Gentle band from 50 percent. A danger word is shown before entry, and a
   fight above Hard needs a way out [W3].
7. Morale: when the leader falls, half the side is down or one opponent is left, a recorded check may make them flee or offer terms.
   The player always answers [N5].
8. Tactic profiles in pack data over one deterministic scorer; the tier limits how much an opponent considers
   [N6].

**Tested and rejected:** four action points, more or no reactions, another Guard bonus, a plain aim bonus, a smaller Finesse die and
a lower creation cap. They move the result without creating a decision.

A test-side simulator that drives the real scheduler comes before rules 1 to 8, with accepted ranges checked by a test
[N7]. (The simulator is written, P22.16-A; [docs/15](15-quality-and-acceptance.md#reference-fights) has its bodies and shares.) *Start*: Gentle at least 95 percent, Standard 85–95, Hard 65–85, Severe 45–65.

**Improvised manoeuvres** come later: the player's idea becomes at most two items of a closed list, with the chance, cost and effect
shown before the roll [N8].

## 14. The visual-novel stage

P22.15 has two halves:

- **Reading.** One passage at a time: next, back, show all, automatic advance by text length, skip only what was already read, and
  history [C3]. Continue never acts on the world, as [API and UI](13-api-and-ui.md) section 6.1 says. Reduced
  motion and a screen reader get the same text once.
- **Showing.** Code chooses the place's picture from location and part of the day, and the pose from the bond, the outcome and an
  optional expression that the narrator picks from the speaker's declared list. An unknown expression is dropped and never
  invalidates the text. Up to three people stand in fixed positions with the speaker highlighted [C4]. A pack
  without expressions looks as it does now. A seen moment can leave a picture in the gallery; a locked one shows no title.

**Reference adventure (P22.17).** A third bundled pack in English and Italian: about six adults with routines, topics and bonds,
three promises, a festival, quests without a required fight and one encounter that can be talked through. Romance stays off in it.

## 15. Decisions to record first

| Decision | Changes | Owner input |
| --- | --- | --- |
| Romance as an adult-only, consent-based, optional module | ADR 0050 decision 7; gameplay modules sections 6 and 12 | **Yes**: whether it belongs to v1. Answered on 25 December 2026: it does ([ADR 0091](adr/0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)) |
| Bonds shown as words | ADR 0050 decision 7 (values are hidden from every audience) | No |
| Joining by invitation | ADR 0050 decision 5 (membership is only derived) | No |
| The player's fall and standing allies | ADR 0032 | No |
| Health pool and growth | docs/11 sections 4 and 17 | No |
| `threat-heuristic/2` and a danger word before entry | ADR 0040, ADR 0042 | No |
| Whether P18 hardening waits for all of P22 | Roadmap order | **Yes**. Working default: P18 waits for P22.1 to P22.9 |

## 16. What stays out

- One permanent model agent per character, a model that audits every reply, or a model that sets bond values.
- Explicit content, in any setting.
- Rewinding to an earlier decision. Checkpoints serve restart and export today, and the study did not cover it.
- Promoting an improvised person to a permanent character. It needs the card, the names and a pack template first, and stays a
  candidate after P22.17.
- A vector database. Section 5's probes decide whether full-text search is enough.

[Y1]: https://github.com/lovetimo0421/yumina-oss/blob/1442335ead3a563d0416e6ff839919327252009e/packages/engine/src/memory/summaryception-core.ts#L7
[Y2]: https://github.com/lovetimo0421/yumina-oss/blob/1442335ead3a563d0416e6ff839919327252009e/packages/engine/src/bundles/mechanic-packs.ts#L128
[U1]: https://github.com/horizonfps/project-lunar/blob/20a284eb91d9f3da5d670cc08b61c7ec11bff067/backend/app/engines/combat_engine.py#L110
[U2]: https://github.com/horizonfps/project-lunar/blob/20a284eb91d9f3da5d670cc08b61c7ec11bff067/backend/app/engines/memory_engine.py#L209
[Q1]: https://github.com/MoonlightByte/NeverEndingQuest/blob/d1280a777b7cceff2607051e46f50686ac81c188/web/web_interface.py#L5508
[N1]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/src/services/archive-memory/recall.ts#L121
[A1]: https://github.com/AventurasTeam/Aventuras/blob/7df4c477065ed0c2dab13eec32e7a48cf4274e23/src/lib/services/generation/phases/RetrievalPhase.ts#L239
[F1]: https://github.com/linux4life1/front-porch-AI/blob/6df7db34d0e24101e6bcb4a597c2ca9faddc1a5f/lib/services/chat/growth_physics.dart#L35
[O1]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/dm/entity-logic.ts#L78
[Q2]: https://github.com/MoonlightByte/NeverEndingQuest/blob/d1280a777b7cceff2607051e46f50686ac81c188/core/nql/occupants.py#L1146
[Q3]: https://github.com/MoonlightByte/NeverEndingQuest/blob/d1280a777b7cceff2607051e46f50686ac81c188/core/npc/pov_overlay.py#L52
[N2]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/src/services/npc/reactionMenu.ts#L22
[T1]: https://github.com/jschm42/taleweaver/blob/7d968c6f7cac6930f26a982859bc8a96dc979973/backend/models/session_state.py#L40
[O2]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/codex/codex-logic.ts#L172
[L1]: https://github.com/1A7432/loreweaver/blob/2c1ea3c7372932a8143b92fa4982381d7560c1fa/core/chronicle.py#L66
[W1]: https://github.com/electricsheephq/WorldOS/blob/721ddd7df3dd2503ea749b070f9530fd8cca0073/servers/engine/bestiary.py#L492
[R1]: https://github.com/stefanocaronia/rpg-engine/blob/3b32fee1a1b62f454b1b1612d1fe76c3536e694f/src/commands/view/known/strangers.ts#L72
[W2]: https://github.com/electricsheephq/WorldOS/blob/721ddd7df3dd2503ea749b070f9530fd8cca0073/servers/engine/server.py#L12872
[O3]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/dm/relationship-logic.ts#L98
[O4]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/attraction.ts#L84
[O5]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/dm/romance-scene-logic.ts#L35
[Y3]: https://github.com/lovetimo0421/yumina-oss/blob/1442335ead3a563d0416e6ff839919327252009e/packages/engine/src/bundles/mechanic-packs.ts#L146
[C1]: https://github.com/ackness/covel/blob/725e31a262b487d3cd8fb15d361b2910779a2813/worlds/haruka-academy/data/quests.en-US.yaml#L8
[S1]: https://github.com/RachelForster/Shinsekai/blob/dcc0355d0c6fab7362dea4c55c95ad9de6bb2aa7/core/story/runtime.py#L740
[C2]: https://github.com/ackness/covel/blob/725e31a262b487d3cd8fb15d361b2910779a2813/plugins/story-events/lib/select.js#L16
[O6]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/story/clues-logic.ts#L28
[D1]: https://github.com/diceframe/diceframe/blob/c07d40a6143ec620ffdbbb83d7f53fc23cebb0a4/src/rulesets/dnd2024/encounters/rhythm.py#L288
[O7]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/dm/compaction.ts#L62
[N3]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/src/services/archive-memory/bookEngine.ts#L21
[D2]: https://github.com/diceframe/diceframe/blob/c07d40a6143ec620ffdbbb83d7f53fc23cebb0a4/src/memory/summarizer.py#L239
[L2]: https://github.com/1A7432/loreweaver/blob/2c1ea3c7372932a8143b92fa4982381d7560c1fa/infra/config.py#L156
[O8]: https://github.com/Lebbitheplow/open-game-master/blob/3e777587fddcc493b4896481604719a79b877e0b/src/lib/dm/companion-values-logic.ts#L175
[T2]: https://github.com/jschm42/taleweaver/blob/7d968c6f7cac6930f26a982859bc8a96dc979973/backend/engine/party/companion_config.py#L29
[N4]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/packages/engine/src/combat/director/tables.ts#L25
[W3]: https://github.com/electricsheephq/WorldOS/blob/721ddd7df3dd2503ea749b070f9530fd8cca0073/servers/engine/server.py#L11039
[N5]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/packages/engine/src/combat/party.ts#L88
[N6]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/packages/engine/src/combat/ai/tables.ts#L67
[N7]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/packages/engine/src/combat/simulate.ts#L37
[N8]: https://github.com/Sagesheep/NarrativeEngine-P/blob/842665b9a3569a91cd94497ea0a535360fe25fad/packages/engine/src/combat/glyphs/stunt.ts#L13
[C3]: https://github.com/ackness/covel/blob/725e31a262b487d3cd8fb15d361b2910779a2813/apps/web/src/components/session/stage/StageReader.tsx#L40
[C4]: https://github.com/ackness/covel/blob/725e31a262b487d3cd8fb15d361b2910779a2813/plugins/scene-stage/runtimes/direction/handler.js#L12
