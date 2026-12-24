# ADR 0072: Anima Aesthetic v1.1 is the recommended local image default

- Status: Accepted (owner decision, 24 December 2026), implemented in P21.5-I and P21.5-J; read, not compiled, not run
- Supersedes: [ADR 0058](0058-noobai-xl-is-the-recommended-local-image-default.md) for the choice of the model. Its form,
  one named exception to the license rule of [ADR 0021](0021-inference-backends-and-model-selection.md), stays.

## Context

The owner asked whether NoobAI-XL 1.1 is the best default for an adventure, whose pictures show different characters but
also landscapes, places and objects, and accepted the replacement after the comparison.

- NoobAI-XL is an SDXL model. Its CLIP encoders read tags, 77 tokens at a time, and relate several subjects of one
  sentence poorly. The engine describes a scene in sentences.
- Anima (CircleStone Labs with Comfy Org) reads a prompt with a language model, in tags or sentences. Its card names
  anime and other illustration as its purpose and says that it does not do realism well.
- Its files are smaller: 5.6 GB with the text encoder and the VAE, against 7.1 GB.
- Its license forbids commercial use of the model and allows any use of the images. NoobAI-XL's card forbids both.

## Decision

1. **The recommended local image checkpoint is Anima Aesthetic v1.1**, in the image worker and in the hardware advisor.
   It is the owner's declared default: it ranks first when it fits, whatever its license class and digest state, and its
   notes stay visible.
2. **Every earlier checkpoint stays selectable**: RealVisXL V5.0 for pictures that look like photographs, NoobAI-XL 1.1,
   WAI-illustrious-SDXL v17.0, Pony Diffusion V6 XL and SDXL base 1.0.
3. **The worker runs two architectures**, SDXL and Anima, one checkpoint at a time. The tensor names of the file decide
   which one it is, never its name.
4. **The catalog keeps the three files that the authors publish** (checkpoint, text encoder, VAE), each with its size and
   digest. The worker gives each part of the library's Anima pipeline its tensors at load time and refuses a file with a
   missing or unexpected one. Only the nine configuration and tokenizer files come from the authors' Diffusers version,
   baked into the image by checksum.
5. **An entry counts as installed only with all its files**, in the advice and in the check of an image slot.
6. **The admission size of an image stays 9,344 MiB**, because it must cover whatever checkpoint the slot names. An owner
   who uses only Anima may lower it to 7,936 MiB.

## Alternatives

- Keep NoobAI-XL 1.1: replaced by the owner.
- The authors' Diffusers version of the whole model: it exists for the Base version, not for Aesthetic, and one model in
  many files does not fit the catalog's one-file rule for weights.
- Anima Base: it follows LoRAs more closely, but needs more prompt work for the same quality. An owner can place it in the
  model directory and name it; it needs the same text encoder and VAE.
- Anima Turbo: it runs at CFG 1, which ignores the negative prompt and with it most of the safe-content defaults.
- FLUX.2 klein 4B or Z-Image-Turbo, both Apache-2.0: not chosen now. FLUX.2 klein accepts reference images, so it is the
  first candidate for drawing the same character again with the same face. No model that reads only text guarantees that.

## Consequences

- The same subject still gets a new drawing for every new request. What keeps pictures consistent today is the stored
  image, reused for the same subject and state ([presentation assets](../23-presentation-assets.md)), and the style text.
- An installation that keeps the default may not use the model commercially. Its images may be used, under the license's
  other terms. An owner who needs commercial use of the model asks its authors for a license or selects another checkpoint.
- A LoRA made for SDXL does not work with Anima, and the reverse; the job then fails without an image.
- Sides are multiples of 16 pixels for Anima and of 8 for SDXL. Every size that the engine asks for fits both.
- An owner who had fetched only NoobAI-XL and left the slot unassigned must fetch the new default, or set
  `IMAGE_CHECKPOINT=noobai-xl-1.1`. Until then images fall back to the catalog art.
- The model was never downloaded, loaded or measured by this project: memory, speed and quality are not evidence here.
