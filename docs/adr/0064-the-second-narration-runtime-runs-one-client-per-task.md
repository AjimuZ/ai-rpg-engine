# ADR 0064: The second narration runtime is a service that runs one client per task

- Status: Accepted (25 December 2026). Implemented in P20.2-A to P20.3-D, not run: no image was built, no service was started
  and no account was used
- Completes: [ADR 0020](0020-selectable-narration-runtime.md), which chose the runtime and left its operation open
- Amends: decision 7 of ADR 0020, which wanted the estimated cost of each task recorded (decision 7 below)

## Context

ADR 0020 decided that the owner can narrate with Claude Code instead of Codex, one runtime at a time. The first runtime is a
server that keeps threads and lists its models. The second is a command-line client: it runs one task and exits, keeps each
conversation as a plaintext file, has no list of models, and says nothing when it drops an effort that a model does not
support. Packaging it needed answers that ADR 0020 does not give: what stays running, how the engine knows that the runtime
works without spending the owner's quota, when conversations are deleted, and what the engine does after a limit.

## Decision

1. **One small server, one client per task.** The container runs one server of the project on a private Unix socket. For each
   task it starts the unmodified client through the fixed supervisor script and stops it afterwards. The engine sends data
   only: identifiers, a qualified model and effort, a schema and a prompt. One task runs at a time.
2. **No test task at startup.** The engine reads the server's facts: client version, sign-in word, qualified pairs. A pair of
   model and effort is offered only when the fixtures showed that the pinned client really sends it. Whether the account may
   use it shows at the first real task. A refused pair is not offered again until the engine restarts.
3. **An idle runtime is the proof.** After a lost answer the engine starts nothing until the server says that no client runs.
   The same answer settles what an earlier engine process left behind, whichever runtime recorded it.
4. **Conversations are short-lived.** They are deleted when a session is retired, when a task fails, once at the start of each
   engine process, and when the owner leaves the runtime. Continuity comes from the engine's checkpoints.
5. **The runtime waits for the owner.** A usage limit holds tasks until its reported end. A refused sign-in holds them until
   the sign-in changes. A billing signal holds them until the engine restarts. Nothing moves to the other runtime.
6. **Choosing it is an overlay and an acknowledgement.** `compose.claude.yaml` replaces the first runtime's service and
   empties the slot suggestions, which name its models, so the owner assigns the slots in Settings. The launcher shows the
   billing mode, the data flow and the terms link, and needs the exact answer `yes`, once per billing mode and text version.
7. **The bill is the provider's.** With an API key the engine adds up the client's own estimate since it started and shows it
   in Settings. It stores no cost per task and sets no spending cap. With a subscription it shows no amount. With a key the
   slots of this runtime count as `metered`.
8. **It stays experimental.** The launcher, the status route and Settings say so until the owner has recorded the terms review
   and the live check ([inputs](../17-risks-and-open-decisions.md#terms-review-inputs-for-the-second-narration-runtime)).

## Alternatives

| Alternative | Why not |
| --- | --- |
| A new container for each task | The engine would need the Docker socket, which ADR 0008 forbids |
| One long-lived client with streamed input | One crash or one injected instruction would reach every later task, and no fixture covers it |
| A paid test task for each pair at every start | It spends the owner's quota on every restart and still does not show which effort was used |
| Keep conversations across engine restarts | No AI session outlives its engine process, so the files would only be private text with no reader |
| Rewrite saved slots when the runtime changes | The owner chose those models; a switch back would find them changed |
| A cost record for each task | The estimate is made by the client, and a table of estimates looks like a bill. It can be added later without a change of protocol |

## Consequences

- A task pays for starting a client. The time this adds is not measured.
- A new client version needs a new fixture run before its pairs can be offered.
- The first task after a sign-in can fail because the account may not use the model. The message says so, and nothing falls
  back.
- With a subscription, the first task that uses paid extra usage cannot be prevented, because the client reports it after the
  answer. The owner must turn extra usage off in the account.
- After a switch the text slots are unassigned until the owner chooses models in Settings.

## Verification

- Written, not run: the image and server tests, the launcher and Compose tests, the adapter's tests and the contract that both
  adapters share ([coverage](../33-claude-runtime-integration.md#121-where-each-part-of-qa-42-is-tested)).
- Run on 22 November 2026, before the move into the image: the fixtures of the pinned client's profile, isolation, signals and
  deletion ([docs/33 section 10](../33-claude-runtime-integration.md#10-isolation-evidence-required)).
- Open: a build of the image, a real sign-in, a real task, the terms review.
