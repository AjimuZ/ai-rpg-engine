# ADR 0071: A newer bundled sample is added beside the sealed one

- Status: Accepted (24 December 2026), implemented in P15.7-C
- Supersedes in part: [ADR 0046](0046-automatic-first-start-provisioning-of-the-owner-and-a-sample-adventure.md), decision 5,
  second point ("a sample workspace that already has a revision never receives another one"), and the last sentence of decision
  3 of [ADR 0055](0055-first-start-seals-two-neutral-sample-adventures.md). Every other rule of both stands. It also ends
  decision 5 of [ADR 0048](0048-the-bundled-sample-offers-one-unchecked-free-truce.md), which rested on the first one.

## Context

Since P15.7-B both bundled samples declare people to meet. Under ADR 0046 an installation that had already sealed a sample
would never see them: no page or route imports a pack, so an owner cannot update a sample by hand. The rule was a cautious
default for a detail the owner had left open. Its purpose was to leave an owner's adventures alone.

Revisions already make this safe. A sealed revision never changes, one adventure can hold several versions of a pack, and each
campaign pins the revision it was created from.

## Decision

1. **A higher version is added.** At each start of a packaged installation, a bundled sample is also registered when its
   version is higher, by SemVer precedence, than every version of the same pack in that sample's own workspace.
2. **Nothing is replaced.** The earlier revisions stay sealed and selectable, and every campaign stays on the revision it pins.
   No campaign is migrated.
3. **Everything else gets nothing.** An equal or lower version adds nothing, so starting an earlier image is harmless. Neither
   does a sample workspace that holds only other packs. An owner with adventures still never receives a new workspace.
4. **Bundled content changes only with a new version.** The same version with other bytes is never registered, so a change to a
   sample without a version change reaches fresh installations only.

## Alternatives

- Keep the old rule: every improvement of a sample would reach fresh installations only.
- Replace the earlier revision: its campaigns pin it, and sealed content is immutable by design.
- Move the campaigns to the new revision: that is a content migration, which the player has to decide on. The people of a
  campaign are placed at its creation only ([ADR 0070](0070-a-campaign-starts-with-the-npcs-of-its-packs.md)).
- Offer the update in the browser: a pack import is a separate feature with its own review.

## Consequences

- After an update the New playthrough page lists both versions of a sample, each with its number. With more than one entry the
  page selects none, so the player picks one.
- A new sample version is stored whole, about 460 KB for Lantern Ford and 340 KB for Neon Alley, because revisions share no
  files.
- A bundled update that does not seal on its own build stops the start, exactly as a bundled sample already did on a fresh
  installation. The sample is part of the image, so this is a defect of the image.

## Verification

`FirstStartProvisioningTest` (`aNewerSampleIsAddedBesideTheEarlierOne`, `anEqualOrLowerSampleIsNeverAdded`) and
`PackDiagnosticsTest#tellsAnUpdateFromTheRegisteredVersions`. Written, not executed; no installation was updated.

Since P13.6-H (25 December 2026) Lantern Ford is 1.2.0, the first change that follows decision 4 after 1.1.0. Since P22.10-E
(26 December 2026) it is 1.3.0, and since P22.11-D (the same day) 1.4.0.
