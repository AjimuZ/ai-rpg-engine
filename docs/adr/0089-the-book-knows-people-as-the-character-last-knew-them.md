# ADR 0089: The book knows people as the character last knew them, and tells a standing in words

- Status: Accepted (25 December 2026), implemented in P22.9-B. Written, not built and not run
- Extends [ADR 0087](0087-the-book-is-read-from-what-play-has-stored.md) with people, statements, factions and recipes. Follows
  [ADR 0076](0076-a-person-is-known-by-a-label-until-the-name-is-learned.md) (a label until the name is learned),
  [ADR 0080](0080-what-becomes-of-a-person-is-an-event-with-a-cause.md) (what becomes of a person) and
  [ADR 0085](0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md) (a bond in words).
- Changes one consequence of [ADR 0051](0051-faction-reputation-is-derived-from-quest-endings.md): a view now shows how a faction stands
  towards the player, in words. How the standing is derived stays as it was.

## Context

The database holds where every person is now and what has become of them. The player's character does not know it: somebody met in the grove
last week may have died since. A page that shows the stored state gives this away, and so does a page that disappears or changes its
address. The identifier a pack gives a person is often their name, and a character may know them only as "Gate keeper".

A standing with a faction is a number between -100 and 100 that quest endings move. No view showed it, so the player could not tell why a
quest opened or why nobody of the faction would talk about something.

## Decision

1. **A person is in the book** when the character has seen them or dealt with them, when somebody told the character something about them, or
   when their existence was revealed. A person the pack keeps secret needs the sight or the revelation: a rumor about them is told, but the
   page of the rumor does not say that there is somebody it means.
2. **The address of the page is the actor's identity**, never the pack's identifier. The page stays the same when the name is learned, and
   nothing in the reply gives the name away before.
3. **Everything about a person is as of the last time.** The place is that of the last sighting, with who told it if the character did not
   see it, and with the time they looked there again in vain. What has become of them is the status in the commit of the last sighting, or
   what a later statement the character knows says. The present row of the person is not shown.
4. **Looks and role are known by sight.** The page of somebody the character was only told about has their name and what was told.
5. **Statements are pages.** Each fact, rumor and piece of common knowledge has one, with how certain the character is, who told it and what it
   is about. Whether it is true is not read, so no reply can contain it.
6. **A faction appears once a quest the player can read has moved its view.** The page says hostile, wary, neutral, friendly or trusting, and
   which quests changed it for better or worse. The number, the clocks, goals and members of a faction are not told.
7. **Links lead only to pages the character has.** A statement about something they do not know has no link and does not say so.

## Alternatives

- The person's row as it is now, hidden behind a "last seen" note: every new field would have to remember the rule.
- The pack's identifier as the address: it names people before they are introduced, also in the browser's history of requests.
- The standing as a number: it invites playing for points, and authors choose the thresholds for their conditions, not for display.
- A list of all factions with "neutral": it tells that a faction exists before the character has heard of it.
- A page for a secret person as soon as a rumor names them: the rumor may be false, and the page would confirm it.

## Consequences

- No migration. The pages are read from sightings, episodes, life changes, claims, beliefs, commitments, bond events and quest states.
- A person who died, left or was taken where the character could not see it still has their old place and status on the page until
  somebody tells the character. That is intended, and the page says "as far as you know".
- The bond on the page is the one of the panels, made by the same code.
- Somebody whose first shared event is older than the memory of episodes (P22.3) has no first meeting on the page.
- Without the pack's content only people the character has seen, or whose existence was revealed, are listed, because nothing else says who
  is secret. Factions are not listed then.
- The words for a standing have fixed bounds (-50, -10, 10 and 50). A pack cannot choose others.

## Verification

`BookOfPeopleTest` plays a campaign with a person known by a label, one who dies unseen, one only spoken of and one kept secret, and reads
every section. `KnownPeopleTest` covers what is known of a life, `BookTest` factions and statements, `DraftCommandsTest` a recipe and
`RelationshipWorldTest` a bond with its stages. `campaign-book.spec.ts` and `italian-variant.spec.ts` cover the page. They were written and
not executed. A static analysis of the backend sources reports no error; it builds nothing and does not read SQL.
