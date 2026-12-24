# ADR 0061: Hosted APIs are reached one address per backend, through the gateway

- Status: Accepted (24 December 2026), implemented in P21.3-E.1 to E.7; read, not run, and no provider has answered
- Amends: [ADR 0021](0021-inference-backends-and-model-selection.md), decisions 1, 6 and 8, with the rules it left open for hosted text and images

## Context

The owner wants to choose their own models with an API key, for the game master and for images, beside the default runtime
that uses a signed-in account. ADR 0021 had decided the protocols and the isolated gateway, and the gateway existed. Nothing
called it, no command stored a key, and it was open which of a provider's interfaces to use, what a check may cost and when a
paid service may be used at all.

## Decision

1. **One address per backend.** `openai-compatible`, `anthropic-api`, `openai-images` and `a1111-http` each have at most one
   destination in the gateway, named after the backend. The engine names only that backend: it holds no key and no provider address.
2. **Chat Completions for `openai-compatible`.** The provider recommends a newer interface for new projects, but Chat
   Completions is also what other servers offer, so one adapter serves both. `anthropic-api` uses the Messages interface.
3. **Whole answers, no streaming.** The gateway reads an answer completely before it passes it on, so it can refuse one that
   is too large or holds a key. The engine validates a complete reply anyway before it shows anything.
4. **A task is sent once.** Neither the gateway nor the adapters repeat a call, because a lost answer may already have been
   billed. The contract's single repair is a new task and counts as a new call.
5. **Two checks.** The ordinary check reads the provider's model list, which is free. Only the owner's explicit live test
   sends a request, with a fixed sentence and no game content. Images have no live test, because it would be a paid picture.
6. **Paid services need three decisions of the owner:** a stored key, a start with `--with-api`, and a slot assigned to the
   backend with its class acknowledged. An unassigned image slot means the local worker, never a paid service.
7. **Limits count calls and belong to an address.** New paid destinations start with 200 calls a day and 2,000 a month for
   text, 20 and 200 for images. Another address starts from the defaults again, so a high limit for the owner's own server
   never reaches a provider.
8. **A key is typed only in the terminal.** The launcher asks for it at a hidden prompt and writes one private file, which
   only the gateway mounts. The browser, the engine, the database and the logs never receive it.
9. **Images through a signed-in runtime are not enabled.** The managed narration profile has no tools, and giving it one
   needs its own isolation decision. The owner chooses between a local model and an API key.

## Alternatives

| Alternative | Why not |
| --- | --- |
| The provider's newest text interface | Few compatible servers offer it, so a second adapter would be needed |
| Keys typed in Settings | The key would pass through the browser and the engine, which today cannot leak what they never hold |
| Keys in `.env` | Compose would copy them into a container's environment, where inspection commands show them |
| Limits in money | The gateway does not read bodies, and prices change; the provider's own spending limit does this better |
| Automatic change to another paid backend at a limit | ADR 0021 forbids crossing classes, and the owner would pay without noticing |
| Several addresses per backend | Useful for few owners, and every slot, limit and message would have to name an address as well |

## Consequences

- One installation cannot use two text servers of the `openai-compatible` kind at the same time.
- A limit bounds the number of calls, not the bill. The owner should also set a spending limit with the provider.
- Text appears only when the whole reply is ready. A long reply feels slower than a streamed one.
- Prompts of a hosted slot leave the computer with the story so far. When quest planning is on, the `standard` slot also
  sends hidden canon.
- The key file is private but not encrypted. Whoever can read the owner's files can read the key.
- Request and answer shapes follow the providers' public pages of 24 December 2026, listed in
  [docs/34 section 14](../34-inference-backends-and-model-selection.md#14-references). Only a live test shows whether they still hold.
