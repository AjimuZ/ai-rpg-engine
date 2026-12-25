# ADR 0078: A rumor is a fact somebody only heard

- Status: Accepted (25 December 2026), implemented in P22.5-B
- Builds on the topics and facts of [ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md) and on the witnesses and report
  routes of [ADR 0049](0049-npc-schedules-witnesses-and-first-hand-reports.md), whose rule that a sighting is told first-hand only
  stands unchanged.

## Context

Everything a person told was known for certain, and it came from the pack's author alone. Nobody could be wrong, nothing the player
did was talked about, and news never moved. The knowledge ledger already had the stance `RUMORED`, and the page already said "Not
verified", but nothing in play wrote either.

## Decision

1. **A fact with an ID may carry a `rumor`**: `from`, one to four NPCs who have heard it first; `truth`, which is `true`, `false` or
   `unknown` and defaults to `unknown`; and an optional condition `when` over what the player did and has.
2. **A rumor starts with a committed action**, the first one at which its condition holds. Without a condition that is the first
   action of the playthrough. A rumor never starts twice.
3. **It travels along the report routes that already exist**, and arrives the route's minutes after the teller heard it. Unlike a
   sighting it goes on from whoever heard it, because being passed on is what a rumor is. Everybody hears it once, so it cannot go
   round in circles.
4. **The player hears a rumor only by asking.** A topic with `rumors: true` tells no fixed fact: the answer is up to four rumors that
   person holds and the player has neither heard nor learned, the latest first. It is listed only while there is one.
5. **What is told is hearsay**: the public event `RUMOR_HEARD` and the player's belief `RUMORED`, told by that person.
6. **No answer for the player says whether a rumor is true.** Its truth is stored with the claim, for the rules and for the owner's
   correction. The event, the page and the narrator do not have it, and the narrator is told to keep it uncertain.
7. **Knowing replaces hearing.** A topic may tell the same fact as known only when the rumor is marked `true`; anything else does not
   compile. The player's hearsay is then superseded by knowledge from that person.
8. **A corrected rumor stops.** Nobody passes on a claim the world has superseded.
9. **Nothing tells that a rumor travels.** No event says so: the player learns it from the person who has heard it.
10. **It is bounded**: 32 rumors in a pack, 64 people reached by one commit with the rest due at the next, and 256 pairs of person and
    rumor in a campaign.

The policy label of the narrator becomes `rpgengine.narration.public-policy.v7`, which renews every narrator session.

## Alternatives

- Text of its own for each step of the way, so that a rumor changes as it travels: it needs an author or a model for every variant,
  and two people would hold two claims about the same thing.
- A chance for each hop: it adds a random draw to every commit and nothing the player can see or act on.
- Rumors that anybody at the same place picks up: with everyday schedules everybody soon knows everything, and an author could not say
  how news moves.
- A route of its own beside `reports`: two maps of who talks to whom would drift apart.
- Tell the player that a rumor is false, or mark it on the page: it would answer the question the rumor is there to raise.
- Let the narrator make up gossip: an invented rumor has no truth, nobody else has heard it, and it is forgotten with the passage.

## Consequences

- Only an NPC marked as a witness can have a route, so only a witness passes rumors on to other people. Anybody can tell the player.
- Both samples have three rumors. One is true and moves between the two residents, one nobody can settle, and one is about the
  player's own crossing. Those of Neon Alley are also in Italian. Existing playthroughs keep their version, without rumors.
- What the people of the world have heard is a claim the player does not hold, so the guard of the continuity summary withholds it.
- Once a campaign holds 256 pairs, further rumors neither start nor travel. The bound keeps the reader of all beliefs, which refuses
  more than 1,000 rows, usable.
- A fact that contradicts a rumor leaves both on the page: a pack cannot say that one refutes the other.
- A topic about rumors that no route ever reaches is never listed, and the compiler does not warn about it.
