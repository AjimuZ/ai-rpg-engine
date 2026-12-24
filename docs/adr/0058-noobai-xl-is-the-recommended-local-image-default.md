# ADR 0058: NoobAI-XL 1.1 is the recommended local image default

- Status: Accepted (owner decision, 24 December 2026), implemented in P21.5-D; no test was run with the change.
  The choice of the model is superseded by [ADR 0072](0072-anima-aesthetic-is-the-recommended-local-image-default.md)
- Supersedes: decision 1 of [ADR 0057](0057-owner-may-select-a-restricted-image-checkpoint.md), and for the `image` slot
  the default and the license rule of [ADR 0021](0021-inference-backends-and-model-selection.md)

## Context

ADR 0057 added NoobAI-XL 1.1 as an alternative that the owner had to select, because ADR 0021 lets no `restricted`
license supply a default. The owner then decided that it is the default among the local models.

## Decision

1. **The recommended local image checkpoint is NoobAI-XL 1.1**, in the image worker and in the hardware advisor.
   WAI-illustrious-SDXL v17.0, Pony Diffusion V6 XL and SDXL base 1.0 are the alternatives.
2. **It is one named exception, not a new rule.** The advisor names this entry as the owner's declared default. It ranks
   first when it fits and is recommended whatever its license class and digest state. Every other entry still needs a
   `permissive` or `use-restricted` license and a digest verified from downloaded bytes.
3. **Nothing is hidden.** The entry keeps class `restricted` and the notes `LICENSE_RESTRICTED`, `LICENSE_CONFIRMATION`,
   `HASH_UNVERIFIED` and `NSFW_CAPABLE`. The fetch command still shows the terms and asks for the owner's confirmation.
4. **When it does not fit, the ordinary rule applies.** It needs about 160 MiB more than WAI-illustrious by estimate.
5. **The worker's default is 28 steps instead of 24**, inside the ranges of both models. The engine already sends 28.

## Alternatives

- Keep WAI-illustrious as the default: rejected by the owner.
- Let every `restricted` license supply a default: it would also open Pony and any later entry without a decision.
- A default field in the catalog format: one entry does not justify a change of a strict format.

## Consequences

- An installation that keeps the defaults may not use the model or its images commercially. An owner who needs that sets
  `IMAGE_CHECKPOINT=wai-illustrious-sdxl-v17` and reviews that model's own terms.
- Images made with the default must not be shipped as project art under the repository's MIT license.
- The text defaults, the hosted backends and the owner's own image server are unchanged.
- The model was never downloaded, loaded or measured by this project, so it is recommended without evidence of memory,
  speed or quality. The digest is the publisher's until a download recomputes it.
