# ADR 0060: Local images are an optional start with calculated sizes

- Status: Accepted (24 December 2026), implemented in P21.5-F; read, not run
- Amends: [ADR 0021](0021-inference-backends-and-model-selection.md), for how the packaged installation turns local images on

## Context

The image worker, the engine's client for it, the shared GPU admission and the player's button for images all existed, but
no command joined them. The owner would have had to start the worker by hand and give the engine its settings one by one. With the
engine's own defaults no image could load either: an unmeasured model asks for the whole GPU budget plus two margins, which
is more than the reference card has free.

## Decision

1. **`./start.sh --with-images` is the one way in.** It adds `compose.images.yaml` and the `images` profile to the ordinary
   start, and combines with `--with-models` in any order. A plain start reads neither and stays as it was.
2. **The launcher computes the GPU budget** from the first card: its total less 1,313 MiB, what the reference desktop held.
   The owner can set `ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB` instead, for example where the card cannot be read.
3. **An image asks for 9,344 MiB**, the size of the default checkpoint's file (6,776 MiB) plus the catalog's estimate of
   2,560 MiB for the work, rounded up. The headroom is 256 MiB and the extra margin for unmeasured models 512 MiB.
4. **A card that could never load an image is refused before the build.** 9,344 + 256 + 512 = 10,112 MiB must fit the
   budget, so a card needs 11,425 MiB in all. Without the check every image would wait and then fall back with no visible reason.
5. **What can still be corrected later is only a warning**: no checkpoint in the model directory, container memory below
   10,240 MiB, or a worker that cannot read the card. The game keeps its catalog art in all three cases.

## Why these margins

| Choice, on 10,969 MiB free | Needed | Spare |
| --- | --- | --- |
| Engine defaults (demand = budget, margins 1,024 and 1,024) | 13,017 | -2,048, never loads |
| Demand 9,344, margins 256 and 1,024 | 10,624 | 345 |
| **Demand 9,344, margins 256 and 512** | **10,112** | **857** |

The worker process keeps some GPU memory after its first unload, by an unknown amount, and the desktop alone varied by
181 MiB. With 345 MiB to spare, a small leftover would refuse every image after the first. If the margin turns out too thin,
the worker answers `gpu-out-of-memory`, that image fails and the catalog art stays. The headroom cannot grow beyond 256,
because the recorded 12B text model needs 10,621 + 256 of the same 10,969.

## Alternatives

- Images on in every start: it would need an NVIDIA card and a download of several GB from players who never asked for art.
- Settings by hand in `.env`: the budget depends on the card, and a wrong one shows only as images that never come.
- Smaller defaults for 8 GB cards: they need offloading to RAM, which the worker does not do.

## Consequences

- Every figure is calculated or a single sample. The first measured peak of a real job must replace the demand.
- Pony Diffusion V6 XL needs about 9,496 MiB with its VAE, so its owner sets
  `ENGINE_INFERENCE_ADMISSION_IMAGE_GPU_DEMAND_MIB=9536`.
- With `--with-models` too, text and images take turns on the card. A text model without a recorded size asks for the whole
  budget and never loads until the owner sets `ENGINE_INFERENCE_ADMISSION_TEXT_GPU_DEMAND_MIB`.
- The engine gives an image up to 300 seconds to be admitted and 1,200 seconds in all, longer than its own defaults, because
  a text turn holds images back and the first load may take minutes.
- Not shown: the worker's image was never built, and no packaged start with images has run.
