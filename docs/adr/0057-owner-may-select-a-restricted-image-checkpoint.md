# ADR 0057: The owner may select a restricted image checkpoint that is never a default

- Status: Accepted (24 December 2026), implemented in P21.5-C; decision 1 superseded by [ADR 0058](0058-noobai-xl-is-the-recommended-local-image-default.md)
- Context: P21.5, [ADR 0021](0021-inference-backends-and-model-selection.md), docs/34 sections 5 and 8

## Context

The owner asked to bring NoobAI-XL 1.1, the image model of another of their projects, into the engine. Its model card
adds terms to FAIPL-1.0-SD: any commercial use of the model, of its derivatives and of the images made with it is
forbidden. ADR 0021 lets only the `permissive` and `use-restricted` license classes supply a recommended default.

The engine names no checkpoint in its image requests. The worker then loaded the recommended one, so a new catalog
entry alone could be downloaded but never used.

## Decision

1. **NoobAI-XL 1.1 is a catalog entry of class `restricted`.** The rule of ADR 0021 is unchanged: the advisor lists the
   entry with its notes and never recommends it. WAI-illustrious-SDXL v17.0 stays the recommended default.
2. **`IMAGE_CHECKPOINT` selects the checkpoint of the image worker.** It takes a catalog ID or the file name of a
   safetensors file in the model directory. Unset or empty means the recommended default. Any other value stops startup
   with the configuration status, as a wrong `IMAGE_CONTENT_POLICY` does.
3. **No silent replacement.** A selected file that is not installed is refused with `checkpoint-missing`.
4. **The setting is the owner's, not a request's.** It changes what a load without a name takes. A load that names a
   checkpoint keeps its meaning, and the content policy applies to every checkpoint alike.
5. **The worker's NoobAI tags leave out six negative tags of the card** (`mammal`, `anthro`, `furry`, `ambiguous form`,
   `feral`, `semi-anthro`). The engine is genre-neutral, and an adventure may show animals or beastfolk.

## Alternatives

- Make NoobAI-XL the recommended default: every installation would then be bound by default to a ban on commercial use,
  including of its images. It needs a decision that supersedes the license rule of ADR 0021.
- Add the catalog entry only: the owner could fetch the file and nothing would use it.
- Store the choice in the application's `image` slot: that slot is not connected to the worker yet, and the worker must
  also work without a change in the engine. The slot may replace this setting later.

## Consequences

- The owner who selects NoobAI-XL accepts its terms. The engine shows them before a fetch and does not enforce them.
- A selection outside the recommended default is not measured: memory, speed and picture quality are unknown.
- The digest of the entry is the publisher's. The file was not downloaded, so the entry carries `HASH_UNVERIFIED`. The
  fetch command still checks size and SHA-256 before it installs the file.
- Changing the setting takes effect when the worker's container is created again.
