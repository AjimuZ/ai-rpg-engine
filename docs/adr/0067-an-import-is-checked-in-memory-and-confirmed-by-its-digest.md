# ADR 0067: An import is checked in memory and confirmed by its digest

- Status: Accepted (25 December 2026). Implemented in P16.2-C, P16.2-D and P16.2-E; written, not built and not run
- Builds on [ADR 0018](0018-protected-pack-registration.md): the staging boundary and the immutable registration stay as they are.
  This record says how an uploaded file reaches them from the browser

## Context

The engine could read, check and register an adventure bundle, but only from Java code. A browser upload brings three new questions.
The person must see what a file contains, and who wrote it under which license, before it is installed. A file from somebody else is
untrusted, and an expanded archive is large. An import registers packs one after the other, so a pack refused halfway would leave
the earlier ones behind.

## Decision

1. **Two steps.** An upload is checked and reported, and writes nothing. A second request installs it. The page shows the report between
   the two, and a file with a blocking problem cannot be confirmed.
2. **One checked file, in memory only.** `PackImports` holds the bytes and the report of one upload for the whole installation. A new
   upload replaces it, also when the new file is then refused. A restart forgets it, and it expires after
   `engine.imports.preview-minutes` (15, from 1 to 60). No temporary file is written, so there is nothing to clean up or to back up.
3. **The digest binds the two steps.** A confirmation names the SHA-256 of the report. Another digest is refused, and the held bytes are
   read and checked again before they are installed, because the destination may have changed in between.
4. **Every pack is rehearsed before the first write.** `PackRegistry.previewAll` compiles the packs in order, as registration would, in
   one read-only transaction. A refused pack therefore leaves no workspace and no revision.
5. **A confirmation can be repeated.** The result is remembered for one more preview life, so a lost reply does not import twice.
6. **One archive operation at a time.** `ArchiveGate` has one permit for uploads, confirmations, discards and both exports. A second request
   is refused at once with `IMPORT_BUSY` or `EXPORT_BUSY` and does not wait.
7. **A narrow door.** `LocalHttpAdmission` lets `application/zip` through for one path only, after the checks of owner, origin, session and
   CSRF. An upload is at most `engine.imports.max-archive-mib` (64, from 1 to 100). A value outside its bounds stops the start.
8. **A plain pack is accepted too.** A ZIP of one pack without `bundle.json` passes the same boundary. Its dependencies must already be
   installed in the destination.
9. **Exports are reads.** Both downloads are GET, because they change nothing. A campaign export has no default audience: the person
   chooses between the player copy and the full copy, which contains the secrets.

## Alternatives

- Installing on upload. The person would learn the author, the license and the problems of a file after it was installed, and revisions
  are immutable.
- A temporary file or a database row for the waiting upload. Both survive a restart, need cleaning, and put an untrusted file that nobody
  accepted into the data directory or into backups.
- Keeping the expanded files between the two steps. They can be several times larger than the archive, and they would have to be checked
  again anyway.
- One transaction around all registrations. Registration takes a lock per adventure and seals each revision in its own transaction;
  the rehearsal removes the usual reason for a partial import without changing that.
- A queue of uploads. This is a single-owner installation. A refusal that can be repeated is simpler than a wait that holds memory.

## Consequences

- The largest cost is memory: one archive, and during an operation its expansion, at most 250 MiB. The need of a file near the limit was not measured.
- Two browser tabs share one waiting file. The later upload wins, and the earlier tab is told that its check has expired.
- A storage failure, or another registration in between, can still leave a part of a bundle. Those revisions are valid. Repeating the import
  into the same adventure reuses them; without a named destination a repetition creates another adventure.
- Expired bytes are freed at the next import request, not by a timer.
- The digest shows that the installed file is the one reported. It does not show who made it: packs are not signed.
- A campaign export cannot be restored from the browser.

## Verification

`PackImportsTest`, `PackImportHttpTest`, `AdventureBundlesTest`, `PackRegistryPersistenceTest`, `LocalHttpAdmissionTest` and
`pack-import.spec.ts`. None of the cases added since P16.2-C has been executed.

The number 0068 is not used. It was kept free for merchants, whose record became
[ADR 0088](0088-a-merchant-sells-what-it-holds-at-pinned-prices.md).
