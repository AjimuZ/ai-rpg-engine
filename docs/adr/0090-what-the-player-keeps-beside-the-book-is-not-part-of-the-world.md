# ADR 0090: What the player keeps beside the book is not part of the world, and the narrator hears a note only as an opinion

- Status: Accepted (25 December 2026), implemented in P22.9-C. Written, not built and not run
- Extends [ADR 0087](0087-the-book-is-read-from-what-play-has-stored.md) and
  [ADR 0089](0089-the-book-knows-people-as-the-character-last-knew-them.md) with marks for what is new, bookmarks and notes. A `GET` of the
  book still stores nothing.
- Follows [ADR 0007](0007-audience-isolation.md): what reaches a model is chosen by code, and an opinion is never told as a fact.

## Context

After a long campaign the book has hundreds of lines, and the player cannot see which of them say something new. They also want to mark a page
and write down what they think. Both belong to the person at the keyboard: a player's character does not know that a page was opened, and a
suspicion does not make anything true.

The narrator tells the story from facts that code has chosen. If a private note got in there, a model would read words nobody meant for it. If
a shared note got in as a fact, a player could write themselves a truth.

## Decision

1. **Marks have a table of their own** (`book_page_mark`, V49), one row for each page or section the player touched. Writing one changes no
   revision and no world time, adds no event, and no rule, planner or summary reads it.
2. **A line is new until its page is read, and again when the character learns more of it.** Each section says what counts: the first
   arrival in a place and a statement about it; meeting a person, being told where they are, a stage of the bond, a promise made or ended and
   a statement about or by them; an item that is made or changes hands; a new version of a recipe; a step of a quest; a quest that moves a
   faction's view; the beginning and end of a fight and what an assessment finds. Coming back, talking again and using a thing are not news.
   The page itself marks every event later than the last reading.
3. **Reading is reported by the page, after it is shown**, with the revision that was shown. The stored revision only grows, so an old window
   takes nothing back. A whole section can be marked as read. The chronicle is read as a whole.
4. **A bookmark and a note carry a version.** A change based on an older version is refused, and asking again for what is stored changes
   nothing. A page the character does not have can be neither read nor marked, with the refusal of the page itself.
5. **A note is private until the player shares it.** A shared note has at most 200 characters, and one campaign shares at most five. The
   narrator gets it as `note.*`, worded as an opinion of the player about the thing under the name the character knows, and the instruction
   says that it is never stated, confirmed or denied and that nobody in the scene knows of it. The page says beside the choice that the note is
   sent to the configured model service. Nobody but the narrator gets it: not the people who answer for themselves, the planner or the help.

## Alternatives

- Marks as events of the campaign: they would raise the revision, so opening a page would make every other window stale and discard prepared
  work.
- Marks in the browser: another browser, or a cleared one, would show everything as new, and a backup would lose the notes.
- A `GET` that records the reading: a prefetch or a repeated request would count as reading.
- New after every event on a page: each visit and each greeting would mark the line, and the mark would mean nothing.
- Every note for the narrator: the player could not write down a suspicion without sending it to a service.
- A shared note without a limit: it would push memories and scene facts out of a bounded context.

## Consequences

- Migration V49 with one table. A database backup holds the notes in clear, like the rest of the campaign.
- A campaign begun before has no marks, so at first every line is new. "Mark all as read" ends that for a section.
- The export of a campaign for its player does not hold marks yet, and a restored copy starts without them.
- The narrator's policy version is 13, so its running sessions are renewed once.
- A number in a shared note may be repeated by the narrator, as a number in any other fact it was given.
- A turn of the chronicle has no bookmark, and no page lists the bookmarks of all sections.
- A change of the pinned content is no news, because the character learned nothing.

## Verification

`BookMarksTest` covers what is new in places, people, statements and the chronicle, readings that never go back, bookmarks and notes that leave
every world table as it was, versions, limits, refusals, the codes of the two routes, and the narrator's context with a shared, a private and a
withdrawn note. `campaign-book.spec.ts` covers the page. They were written and not executed. A static analysis of the backend sources reports no
error; it builds nothing and does not read SQL.
