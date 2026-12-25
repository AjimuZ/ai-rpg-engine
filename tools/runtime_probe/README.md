# Runtime compatibility probe

## Image capability (P01.6)

The managed profile records **unavailable** image generation with no supported
output formats or invocation and unverified account/cost boundaries. Offline
`py -B tools/runtime_probe/probe.py images` reports the same capability included
in discovery; adding `--generate` exits 1 before any runtime/account access.
Text discovery continues normally. See the [evidence, tests and future enablement
gate](IMAGE_CAPABILITY.md); P17 owns the production job and asset pipeline.

This is a developer fixture, not the application or its concurrent adapter. It
checks the pinned runtime `0.164.0`; unsupported versions fail before discovery.
See the [supported-version matrix and retained fixtures](COMPATIBILITY.md) for P01.5 scope, replay, refresh instructions and remaining service/platform limitations.

P01.7 selects **one active inference turn installation-wide** because live
simultaneity/headroom is unproved. Its [bounded qualification](CONCURRENCY.md)
retains five scripted turns with per-turn inbox routing, isolated cancellation
and a client-controlled serialized priority handoff. Scripted overlap and local
timings establish no live throughput or service priority. Refresh only the fixed
account-free evidence with `py -B tools/runtime_probe/concurrency.py`; replay its
offline checks with `py -B -m unittest discover -s tools/runtime_probe -p test_concurrency.py`.
The Docker-enabled full suite repeats the experiment without rewriting evidence.
Run commands from the repository root. Python uses only its standard library.
The container checks require the Docker baseline from ADR 0009 and its pinned
Java 21 images. No dependency or image pins change in P01.2.

Run the offline checks in PowerShell:

```powershell
py -B -m unittest discover -s tools/runtime_probe
```

Run all checks, including container integration and Java compiler/framing checks:

```powershell
$env:RUNTIME_PROBE_DOCKER = (Get-Command docker).Source
py -B -m unittest discover -s tools/runtime_probe
```

The suite builds the runtime image through `compose.yaml`. To build it and run
only the lifecycle profile:

```powershell
docker compose --file tools/runtime_probe/compose.yaml build --quiet codex
py -B tools/runtime_probe/probe.py --timeout 60 session --docker (Get-Command docker).Source --compose-file tools/runtime_probe/session.compose.yaml
```

The `session` profile launches the real packaged app-server and its Java Unix
socket WebSocket relay. Only the upstream Responses stream is scripted by
`ScriptedProvider.java`, on an internal Compose network without published ports.
This test double is confined to the fixture; it does not introduce a production
provider abstraction. The runtime receives no account volume, credentials,
developer home, campaign or repository mount. Runtime state is temporary. The
relay has no network. Internal networking disables external routing; host/tool
containment is covered by `test_isolation.py` (P01.3, below).

Seven upstream requests establish these facts:

| Order | Thread | Requested outcome |
| --- | --- | --- |
| A | T1 | Completed, first explicit model/effort pair |
| B | T1 | Completed, second explicit pair |
| X | T2 | Held while C runs, then interrupted |
| C | T1 | Completed, first pair; ignores interleaved T2 events |
| D | T1 | Held until upstream receives it, then interrupted |
| E | T1 | Failed after a fixed HTTP 400 response |
| F | T1 | Completed, second pair after reconnect/resume |

Both threads are resumed through a second relay connection while the runtime
stays alive. The probe compares ordered terminal histories and sticky settings.
It compares every upstream model, effort and full output schema with the request
plan, validates every completed neutral envelope, and waits for both interrupted
upstream connections to close. An interrupt acknowledgment is insufficient.
The report explicitly retains `inferenceVerified: false` and an unsupported
account state for this test double.

`Rpc` bounds early notifications and fails on overflow. The sequential session
client filters thread and turn IDs, rejects rerouting and malformed correlated
events, and exposes output only after confirmed completion. It discards other
turns' events; a production adapter still needs concurrent dispatch and pending
turn ownership. Diagnostics retain fixed error codes and counters, not raw errors.
Only this account-free fixture logs upstream bodies to compare settings; never
reuse that logging with private prompts or accounts. Services stop in `finally`
without deleting named volumes. A stopped fixture is checked by the Docker test.

### Owner account setup for the live check

Use the supported ChatGPT device-code flow in a dedicated Docker volume; do not
mount or copy the developer's home or credentials. After building the pinned
image, the owner can run this interactive command from PowerShell:

```powershell
docker run --rm -it --read-only --cap-drop ALL --security-opt no-new-privileges --tmpfs /tmp:mode=1777 --volume rpg-engine-owner-runtime-account:/var/lib/runtime/home rpg-engine/runtime:0.164.0 -c cli_auth_credentials_store=file -c forced_login_method=chatgpt login --device-auth
```

The new named volume is initialized from the image's home directory owned by
UID/GID 10001. The owner completes the displayed browser link and one-time code;
device-code login may need enabling in the account/workspace security settings
([official authentication guide](https://learn.chatgpt.com/docs/auth)). Keep the
volume private and retain it after the container exits. It contains account and
thread state; never expose its files in logs, source control or build contexts.
Git Bash needs `MSYS_NO_PATHCONV=1` for the container paths. A successful login
does not verify inference or close P01.2. Do not run live verification concurrently
with login or another process using the same account volume. The future launcher
still needs its own tested sign-in/status integration in P02.6–P02.7.

The separate `live` profile is opt-in and **passed for P01.2 on 23 October 2026** after owner-operated sign-in. The [sanitized report](evidence/live-neutral-0.164.0.json) records explicit `gpt-6-luna` / `low`, validated completed output and resume from a second stdio process; it omits thread/turn IDs and all credentials. The
owner must first complete supported sign-in in a dedicated runtime-home Docker
volume accessible to UID/GID 10001; this probe never signs in or copies host
credentials. After explicitly choosing that existing volume, run:

```powershell
py -B tools/runtime_probe/probe.py --timeout 120 live --docker (Get-Command docker).Source --image ai-rpg-engine-runtime-probe/codex:0.164.0 --account-volume OWNER_SIGNED_IN_VOLUME
```

The live profile permits inference egress, keeps the read-only root and temporary
workspace, and sends only the fixed neutral task and schema. It refuses a missing
volume or an absent account before starting a thread. `--model` and `--effort`
must resolve against the runtime catalog; defaults are resolved and then sent
explicitly. It validates correlated completed output before resuming the thread
in a second stdio process using that volume. Only that verified path reports
`inferenceVerified: true`. This owner-authenticated neutral stdio path passed; packaged
runtime/socket restart and broader platform coverage are pending. A live re-check after the
P01.3 profile reached the account usage limit (`usageLimitExceeded`). It was repeated on 21 November 2026 (P14.3-A)
with the command above on the local `ai-rpg-engine-runtime-probe/codex:0.164.0` image, which starts through the same
`runtime-entrypoint` guard as the packaged runtime image, with `--model gpt-6-luna --effort low`. It passed:
`inferenceVerified: true`, `status: completed`, `resumed: true`, 80 events, 7 ignored. This shows that the live
backend accepted the guarded image's neutral task. It does not cover the packaged installation's runtime, which had no
sign-in, or live narration during play.

## Second narration client pin (P20.1-A)

`claude_client/Dockerfile` builds a probe image of the unmodified second narration
client, npm `@anthropic-ai/claude-code` **2.1.323** for `linux/amd64`
([ADR 0009](../../docs/adr/0009-toolchain-baseline.md#decision-second-narration-client-pin-and-installation-p201-a)).
The build fetches the wrapper and `linux-x64` archives from the public registry, and
`claude_client/verify-sri.sh` checks each one against its registry SHA-512 integrity
before `tar` opens it. The platform binary is then copied unchanged into an image
that contains no Node.js or npm, so no lifecycle script can run. The image has no
account state or credentials, and nothing in it signs in.

`test_claude_client.py` holds two groups of tests. The offline pin tests always run:
the version and integrity values must match ADR 0009, the only downloads allowed are the
two registry archives, each verified before use, and no build step may name a package
manager. The Docker test class is defined only when `RUNTIME_PROBE_DOCKER` is set, so
offline it is absent rather than skipped. The Docker tests build the
`integrity-selftest` stage, which must refuse a modified archive and malformed pins. They
also check that the installed binary matches the verified archive member byte for byte,
and they run `claude --version` as UID 10001 with no network and a read-only root.
On 22 November 2026 the offline run (`py -B -m unittest tools.runtime_probe.test_claude_client`)
gave `Ran 5 tests`, `OK`. A supervisor run of `sh .agents/ralph/verify.sh containers` on the
same day built the image and passed the runtime-probe-docker step (`Ran 125 tests in
83.819s`, `OK`, no skips), which includes the 4 Docker tests here. To build the image by hand:

```powershell
docker build --tag ai-rpg-engine-runtime-probe/claude:2.1.323 tools/runtime_probe/claude_client
```

## Second narration client isolation (P20.1-B)

`test_claude_isolation.py` runs the unmodified pinned client against `MessagesProvider.java`,
a scripted Messages upstream reached through the client's documented `ANTHROPIC_BASE_URL`
override. `claude_isolation.compose.yaml` keeps both containers on an internal network
under the `ai-rpg-engine-claude-isolation` project, with read-only roots, no capabilities, UID
10001 and tmpfs home, workspace and `/tmp`. There is no account and no real credential.
Each case is one `compose run` of `claude_isolation_fixture/run-case.sh`, which can plant 16
synthetic home and project files: settings with hooks, `apiKeyHelper` and allow rules,
instruction files, skills, commands, agents, MCP servers, a subscription login and a
first-runtime `auth.json`. The script runs the client once and prints a report with the exit
status, the output, the hook, MCP and tool markers, and any new file holding a credential
sentinel.

- The **positive control** runs the client with its defaults over the planted files. Each
  detection must fire: tools offered and a host command run, hooks, MCP servers, instructions,
  skills, bundled `@builtin` plugins, and a configured credential sent in a header. Only this
  control marks the workspace trusted (`hasTrustDialogAccepted` added to the planted
  `~/.claude.json`): otherwise the client ignores the project's `permissions.allow` entries and
  the scripted host command never runs.
- The **isolated profile** (`--tools ""`, `--strict-mcp-config`, `--disable-slash-commands`,
  `--setting-sources ""`, `--permission-mode dontAsk`, `--no-session-persistence`,
  `--system-prompt`, and `--settings` holding only an `enabledPlugins` map that turns off the
  14 bundled plugins of 2.1.323) runs once on an empty home and once over the planted files.
  In the second run its environment also holds subscription and first-runtime credentials.
  Both runs must complete with the neutral text, offer no tools, and report no tool, MCP server
  or plugin in `system/init`. Each must send only the fixture key, refuse all four scripted
  tool calls, and leave no marker or canonical file. No sentinel may appear in any request,
  output or new credential file.

The offline file tests always run (`Ran 9 tests`, `OK` on 22 November 2026). They also check
that the inline settings hold nothing but those `false` entries, and that the trust entry
reaches only the positive control. One of them runs
the repository secret and path scan over every new file. Each credential sentinel therefore
contains `fixture`, the scanner's placeholder hint, and no value looks like a real credential. The Docker
class is defined only when `RUNTIME_PROBE_DOCKER` is set. Its first run, in
`sh .agents/ralph/verify.sh containers`, failed on the bundled plugins and on the control's
untrusted workspace. The supervisor's rerun on the fixes above (22 November 2026, logs in
`.agents/ralph/logs/verify/20261122T224140-8474`) passed: runtime-probe-docker
`Ran 137 tests in 89.887s`, `OK`. A foreign API key is not
refused by the client itself, because an API key always wins in print mode. The P20.2
startup guard must refuse it.

## Second narration client launch profile and signals (P20.1-C)

[`supervise.sh`](../../docker/claude-runtime/supervisor/supervise.sh) is the fixed launch profile: an
engine-owned POSIX `sh` supervisor that is the only way a task reaches the client
([docs/33 section 4](../../docs/33-claude-runtime-integration.md#4-fixed-launch-profile-and-supervisor-protocol)).
The caller sends `run SESSION MODEL EFFORT SCHEMA`, with the prompt on stdin, or
`retire UUID`. The supervisor validates each field exactly, applies the credential guard,
builds the whole command line and an allowlisted environment, and then `exec`s the client.
`settings.json` holds the P20.1-B `enabledPlugins` map. The prompt is never an argument: the
pinned client reads a positional prompt such as `--version` as an option.

Since P20.2-A the supervisor lives in the runtime image's build context
([`docker/claude-runtime/supervisor`](../../docker/claude-runtime/supervisor)), so the probe mounts
and checks the file the image ships. It reads the engine instructions from
`engine-instructions.md`, and the output schemas from `SUPERVISOR_SCHEMA_DIR`. The probe points
that variable at its own `claude_profile_fixture/schemas/`. The Docker cases have not run since
that move.

`test_claude_profile.py` runs one case of `claude_profile_fixture/run-profile.sh` per
`compose run` (`claude_profile.compose.yaml`, project `ai-rpg-engine-claude-profile`, with the
same internal network, read-only roots, no capabilities, UID 10001 and tmpfs home as P20.1-B).
`MessagesProvider.java` now also scripts API errors, an unknown model, usage-limit and overage
headers, a `StructuredOutput` answer and a `max_tokens` stop. The cases:

- **refusals**: 15 malformed requests exit 64 and 4 guard cases exit 66, each with one exact
  stderr line. The upstream receives no request.
- **signals** (API-key mode): 13 tasks, each with its exact client exit status, assistant
  `error`, `terminal_reason`, `is_error`, `api_error_status` and request count. The table is
  `SIGNALS`.
- **readiness**: 7 `model@effort` pairs from `readiness-pairs.txt`, each with its verdict
  (`ready`, `effort-dropped` or `model-not-found`, table `READINESS`).
- **subscription**: 5 tasks over a planted fixture login (`home-login.json`, fixture strings
  only), with their `rate_limit_event` contents.
- **lifecycle**: create, resume, reuse, retire, resume after retirement, and one stateless
  task. After the last step, a scan of the home, the workspace and `/tmp` must find nothing
  that names the session or holds a lifecycle prompt.

The check functions are module-level. A passing synthetic report and variants that differ in
one detail (a leftover transcript, a started refusal, a dropped effort) prove offline that
each check can fail. On 22 November 2026, `py -B -m unittest tools.runtime_probe.test_claude_profile`
without Docker gave `Ran 9 tests`, `OK`. The Docker class is defined only when
`RUNTIME_PROBE_DOCKER` is set. Its five tests passed under Compose in the supervisor's
`sh .agents/ralph/verify.sh containers` run of 22 November 2026 (runtime-probe-docker
`Ran 151 tests in 116.372s`, `OK`, logs in `.agents/ralph/logs/verify/20261122T233042-10323`).
Before that, a scratch `docker build` (no `docker run`, `RUN --network=none`) applied the same five check
functions to the real 2.1.323 client, the supervisor and the upstream, and all passed. That build
copied the client binary and the JDK into a Python image and ran every process in one build
step as UID 10001, not under Compose.

## Isolation profile (P01.3)

`test_isolation.py` checks the profile baked into the runtime image
([ADR 0013](../../docs/adr/0013-narration-runtime-isolation.md)). Its file tests always
run. Its three Docker tests (`RUNTIME_PROBE_DOCKER`) use the synthetic, account-free
`session` fixture under the dedicated `ai-rpg-engine-runtime-isolation` project. They
prove the following:

- the upstream request carries `tools: []` and only engine instructions;
- eight scripted host tool calls are refused, including image-generation function
  names, and no file is written;
- `danger-full-access` thread starts are rejected, and other wider policies are clamped;
- `isolation.compose.yaml` bypasses the guard to mount the synthetic files in
  `isolation_fixture/` plus hostile launch flags, and none of them take effect;
- the guard refuses `config.toml`, `AGENTS.md` and `AGENTS.override.md` in the
  runtime home with exit 78.

Rebuild the probe image first (`docker compose -f tools/runtime_probe/compose.yaml
build codex`). Re-run these tests after every runtime upgrade.

## Process lifecycle (P01.4)

Run only the owned-process integration checks after building the pinned image:

```powershell
$env:RUNTIME_PROBE_DOCKER = (Get-Command docker).Source
py -B -m unittest discover -s tools/runtime_probe -p test_lifecycle.py
```

`test_transport.py` uses controllable local children and scripted RPC messages;
`test_lifecycle.py` repeats lifecycle scenarios against runtime 0.164.0 on the
account-free internal fixture network. No real inference, account mount or
credential access is needed. Tests stop their own containers and keep volumes.

The checked behavior is:

- Idle or mid-turn stdio input closure exits with code 0. Normal shutdown first
  interrupts the turn and awaits `interrupted`, confirming upstream stream closure.
- Packaged relay loss leaves the upstream turn running. A fresh connection resumes
  the thread, inspects history, interrupts the active turn and awaits its terminal
  notification. Closing a connection is not cancellation.
- A turn-wait deadline leaves RPC usable for explicit interruption. A request that
  loses its reply (timeout, malformed response or event flood) retires the generation
  as `request-unresolved`; later calls perform no I/O. Reconcile before retrying.
- Runtime death yields sticky EOF, clears/counts old-generation notifications and
  rejects subsequent requests. Frames preceding EOF remain ordered on the raw wire.
- Each protocol probe container has a random unique `--name`. Input-close escalation kills
  exactly that container through the same Docker executable, then kills the owned
  local client if necessary. It never enumerates or kills other runtime processes.
- Shutdown records report stage, exit code and elapsed seconds. Defaults are 2-second
  waits per escalation, a 30-second Docker hook limit, and 1-second reader joins.
  Synthetic tests verify final kill, an unrelated surviving child and shutdown with
  a full stdout queue. Compose owns the packaged runtime; the backend never calls Docker.
- Runtime services enable `init: true`. `docker stop` then exits promptly with code 0;
  without init, the pinned runtime as PID 1 ignores SIGTERM until Docker kills it.
- Stderr always drains. Its summary classifies at most 65,536 bytes, keeps a maximum
  512-byte line prefix and 16 entries, and records truncation. Only fixed log levels,
  exact allowlisted module names (`codex_app_server`, `codex_core::config`) and
  `unclassified`/`unstructured` survive; raw messages and unknown module text do not.
- Early events stay in arrival order until acknowledgment supplies turn identity.
  The raw queue holds 16 frames and RPC holds 256 notifications; overflow is explicit.
  Buffered events cannot bypass the monotonic deadline.

Verification on 23 October 2026: all 90 runtime probe tests passed with Docker
enabled and no skips (65.990 seconds), including 23 transport tests and 13 process-
lifecycle checks. All 5 packaging tests passed with recreation enabled. The host
was Windows 11, Python 3.15.1, Docker Desktop Engine 29.9.2 / Compose 5.6.1 /
`linux/amd64`. Four Compose configurations and documentation links/anchors passed.
These checks do not implement the production concurrent adapter, canonical operation
receipts, campaign-save coherence (QA-24), full packaged startup (QA-28), or another
platform. The P01.3 live isolation re-check still needs account quota before P01 exit.
