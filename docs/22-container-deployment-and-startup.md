# Container Deployment and Single-Command Startup

## 1. Status and owner requirement

**Application shell packaging and root launcher implemented; gameplay pending.** P02.3
provides the pinned engine/runtime images and root Compose services, serving the
neutral Angular shell and health from one loopback origin. P05.6 extends that
artifact with compiled `/en/` and `/it/` variants, root device language selection,
finite preview GET routes and shared root artwork/notices. Missing bundles and
API routes remain errors, and no command selects a locale. Account-free build,
secret, IPC and storage recreation checks pass. P02.6 adds the root `start.sh`
entry point (see the launcher contract in section 5). Its Windows/Git Bash idempotence,
interruption, graceful-stop and restart-preservation verification is recorded in P02.7 (section 8);
Linux/macOS hosts, interactive Ctrl+C and owner sign-in remain unverified, and gameplay readiness remains P14.

The packaged local installation must run the application, database, and isolated Codex runtime through Docker Compose. Users must not need host Java, Maven, Node, or npm to build and launch that packaged profile. Codex service connectivity and supported account access are still required. Host-based development and stdio protocol probes remain optional developer workflows, not the completed packaged installation.

This supersedes the earlier database-only Compose plan. The decision and compatibility implications are recorded in [ADR 0008](adr/0008-containerized-startup.md).

## 2. Runtime topology

| Compose service | Responsibility | Access and persistence |
| --- | --- | --- |
| `engine` | Spring Boot API, deterministic rules, background jobs, and compiled Angular assets at one browser origin | Canonical database connection; registered content/assets; private runtime IPC |
| `postgres` | Canonical campaign state, receipts, events, checkpoints, and migrations | Private data network; dedicated durable database volume |
| `codex` | Pinned app-server runtime and isolated role/campaign workspaces | Own account/state volume and inference egress; no database credentials, data volume, or source checkout |

The engine remains one modular Java application. A dedicated runtime container is an isolation and packaging boundary, not a split into gameplay microservices or a generic provider service. A multi-stage engine image builds Angular and the Java application with pinned toolchains, then serves the compiled interface from the Java runtime. A separate frontend development container may be offered later for hot reload; it is not required for normal play.

Only the engine's web entry point is published, bound to loopback. Its default is `http://127.0.0.1:8080`, configurable with `APP_PORT`. PostgreSQL and runtime-control endpoints are not published to the host. Keep the database network separate from the runtime's inference network.

## 3. Runtime integration gate

The packaged design targets a private Unix-domain socket shared between `engine` and `codex` through a Docker-managed Linux IPC volume. The volume contains only the control socket; database data and credentials are never placed there. The backend adapter must support the selected transport, permissions, framing, reconnect, and request correlation. Compose owns the runtime container; the backend owns its connections, threads, and turns. Renewing a thread does not recreate the container or reset a campaign.

**Selectable runtime (ADR 0020, partly implemented in P20.2).** `NARRATION_RUNTIME=codex|claude` in the private `.env` selects the runtime. Unset means `codex`, and the engine refuses any other value. Compose defines one service per runtime, and `compose.claude.yaml` with the profile `claude` starts the second one instead of the first ([section 4.3 of its document](33-claude-runtime-integration.md#43-packaged-service-p202-d); rendered, never started). `./start.sh --runtime codex|claude` changes the setting and restarts a running installation, `--login` signs in to the selected runtime, and `--check` and `--status` report it (P20.2-E, behavior below; written, never run). The `claude` service follows the same rules as `codex`: read-only root, dropped capabilities, private account volume and IPC, no database route, no credentials in images or `.env`, and no Docker socket ([Claude runtime integration](33-claude-runtime-integration.md)). [ADR 0021](adr/0021-inference-backends-and-model-selection.md) adds three more services under the same rules: `models` (local text server, started by `--with-models`), `gateway` (hosted APIs and custom endpoints, the only service holding keys, started by `--with-api`) and `image-worker` (local image worker, started by `--with-images`; its image has never been built). `models-download` fetches catalog models for the owner and starts with either local server ([ADR 0063](adr/0063-the-owner-downloads-local-models-in-the-application.md)). None of the three `--with` options has been verified by a run. `./start.sh --models` profiles the hardware and fetches, lists, verifies, removes and advises on model files (behavior below). It never changes WSL, Docker or driver settings ([inference backends](34-inference-backends-and-model-selection.md)).

Official [app-server documentation](https://learn.chatgpt.com/docs/app-server) describes Unix-socket and stdio connections and identifies TCP WebSocket transport as experimental and unsupported. P01 must validate the exact pinned Linux runtime and Java client before accepting this transport. No production-support claim is inferred from the availability of a command option. A different transport requires an explicit decision update, authentication/isolation review, and new contract evidence; the launcher must not silently expose a TCP listener or mount the Docker socket into the backend to run `docker exec`.

**P01.1 evidence (23 October 2026, runtime 0.164.0, `linux/amd64`):** the pinned image ([`docker/codex-runtime/Dockerfile`](../docker/codex-runtime/Dockerfile)) and a Java 21 client completed initialization, the account-state read, and catalog pagination over this socket. Neither container had a network attached ([`tools/runtime_probe/compose.yaml`](../tools/runtime_probe/compose.yaml)). These findings bind P02.3 and P08.1:

- **Framing:** `--listen unix://PATH` serves WebSocket (RFC 6455) over the socket: an HTTP/1.1 upgrade, then one JSON-RPC message per text message. `java.net.http` has no Unix-socket transport, so the adapter needs its own bounded WebSocket client on `UnixDomainSocketAddress`. The probe's `UnixRelay.java` is the reference for the handshake and framing checks.
- **Socket location:** the runtime binds the real socket, with mode `0600`, at `/tmp/codex-daemon-<uid>/<sha256(PATH)>`. That file sits in a `0700` directory next to a lock file, and `PATH` itself holds only a symlink to it.
  - The IPC volume is therefore mounted at that daemon directory in `codex`, with `PATH`'s directory on a private tmpfs.
  - The engine connects to the hashed file name. P08.1 implements this client as
    `UnixSocketFrameWire` in the backend, behind the runtime-neutral task port
    ([docs/06](06-codex-integration.md#p081-production-adapter)).
- **UID boundary:** the runtime and the engine must share one UID, 10001 in the probe. Relays running as UID 10002 and as root without capabilities were refused.
- **Volume:** a tmpfs-backed IPC volume owned by UID 10001 keeps nothing at rest. `compose down` without `-v` leaves the named volume in place, and the launcher must not delete volumes.
- **Not yet proven:** sign-in, account readiness, and authenticated runtime restart. P02.3 separately verifies account-free infrastructure recreation and neutral volume preservation below.

**P01.2 fixture evidence (same pin and platform):** [`session.compose.yaml`](../tools/runtime_probe/session.compose.yaml) adds a scripted upstream solely for deterministic testing, on an internal network with no published ports; the relay still has no network and the runtime receives no account. Seven turns across two threads verify explicit upstream model/effort/schema, correlated terminal statuses and active-stream interruption. A second relay connection resumes both threads and checks their ordered histories and sticky settings while the same runtime stays alive. This proves connection resume, not runtime restart or persistent sign-in. Production remains Codex-only; the scripted upstream is never a deployment alternative. See the [probe instructions](../tools/runtime_probe/README.md) for commands and the successful separately retained owner-signed-in neutral stdio smoke. That check verifies output and resume across two stdio processes, not packaged socket restart or full application readiness.

**P01.3 isolation profile (same pin and platform):** the runtime image installs a root-owned managed configuration, requirements, engine model catalog and neutral instructions in `/etc/codex`, and starts through a guard ([ADR 0013](adr/0013-narration-runtime-isolation.md)). The model receives no tools. Approval is pinned to `never`, sandbox to `read-only` and search to `disabled`, and inherited extension servers are removed. The guard exits with code 78 if the runtime home contains `config.toml`, `AGENTS.md` or `AGENTS.override.md`. The runtime-account volume must therefore hold sign-in state only. The future launcher must report such a refusal and never delete or edit files in the volume. The packaging recreation check passes with the guarded image.

Stdio remains the isolated local protocol-probe option. If the packaged runtime cannot satisfy authentication, isolation, or connection requirements, containerized delivery remains incomplete. It is not replaced with a different model provider or silently presented as a fully Dockerized host-runtime setup.

P01.5's [compatibility matrix](../tools/runtime_probe/COMPATIBILITY.md) records
this exact image/client/host scope and retained neutral fixtures. Other hosts and
architectures, authenticated packaged restart and full startup remain unverified;
the matrix does not complete the integration gate.

P01.6 [records images as unavailable](../tools/runtime_probe/IMAGE_CAPABILITY.md)
in the managed runtime, with no generation formats or invocation. Image account
entitlement/cost is unverified and is not a text-readiness prerequisite. These
checks use no account volume; no image service, API credential, wider tool profile
or launcher sign-in is introduced. Future enablement remains separately gated.

P01.7 [qualifies managed-profile scripted dispatch/cancellation](../tools/runtime_probe/CONCURRENCY.md)
on the existing private IPC fixture, without account mounts or topology changes.
It explicitly selects one active inference turn per installation; additional
threads/campaigns/containers do not imply more qualified live capacity.
Live simultaneity/headroom and authenticated packaged restart remain unverified.
Production admission is the P08.6 fair scheduler; any increase requires authorized
live evidence, and the packaged backend refuses `max-active` above 1.

## 4. Planned repository artifacts

| Artifact | Purpose |
| --- | --- |
| Root `start.sh` | Stable, executable entry point for ordinary local operation |
| Root `compose.yaml` | Named services, networks, volumes, health checks, secrets, and lifecycle settings |
| `docker/` | Reviewed engine/runtime image definitions and build support |
| Root `.dockerignore` | Exclude credentials, local assistant settings, private data, Git history, and irrelevant build context |
| Root `.env.example` | Sanitized public configuration example without working credentials |
| Version/compatibility records | Pin build/runtime images, dependency locks, runtime protocol, Compose features, and supported host environment; the pre-scaffold baseline is in [ADR 0009](adr/0009-toolchain-baseline.md) |

The tracked root [`.env.example`](../.env.example) contains the consumed application port, neutral database labels and, since P21.3-F.1, a suggested model and effort for each text slot ([ADR 0059](adr/0059-packaged-start-enables-narration-and-suggests-models.md)). It contains no database password or runtime credential; two commented lines name the narration runtime and its billing. P02.3 supplies the engine/runtime images, root Compose and packaged interface; P02.6 adds the launcher, which creates the ignored `.env` from this example on first start and the private database-password file. Keep actual `.env`, secret files, account state, and private data untracked. The root [`.dockerignore`](../.dockerignore) and independent [runtime context policy](../docker/codex-runtime/.dockerignore) exclude local `.agents`, `.claude`, `.codex`, `AGENTS.md`, and `CLAUDE.md`; gameplay containers do not inherit development instructions or hooks.

The context policies default-deny inputs: the root admits only Angular/Java build inputs and the engine Dockerfile, while the runtime context admits its reviewed Dockerfile/profile files. Final recursive exclusions protect private names even inside admitted source trees. New build inputs require policy and regression-test updates. The policies do not inspect arbitrary source contents for secrets. Build-context tests export neutral scratch-stage fixtures through real BuildKit without sending checkout contents or starting services; the opt-in integration test builds the actual stack. A host with no `docker` executable skips the BuildKit context and Compose render cases with an explicit reason. The CI packaging step (`PACKAGING_REQUIRE_DOCKER=1`) and any hosted GitHub Actions job run them anyway, so a missing tool still fails there. See the [test guide](../tools/container_packaging/README.md#hosts-without-docker).

**P02.3 development image revision (23 October 2026):** the official Docker Hub tag API still returns zero tags matching `21.0.13`; the exact existing JDK/JRE tags resolve to their recorded ADR 0009 indexes. The owner-requested unblocking revision permits local development builds using those pins with every isolation and integration check retained. Refresh both official images when available; the newest published Java update remains mandatory before release. This revision itself does not build an engine image or claim packaged operation.

### Single-origin application artifact (P02.3)

The [backend `packaged-ui` build](../backend/README.md#single-origin-jar-assembly-p023)
now copies Angular production assets and its extracted third-party notices into
Spring's static classpath resources. Use a clean build after compiling Angular;
missing index/notices fail before packaging. Three real HTTP integration tests
verify index/bundle/notices responses and preserve 404s for missing APIs/assets.
No frontend server, CORS exception or catch-all route is introduced. Two ordinary
backend tests also pass; they remain frontend-independent without this profile.

The [engine Dockerfile](../docker/engine/Dockerfile) builds Angular with pinned
Node/npm and the jar with pinned Java/Maven. It runs frontend typechecks/unit
tests and four account-free secret configuration tests during assembly. Its
JDK `verification` target retains Maven dependencies for the complete nine-test
suite offline on the fixture's internal database network. The final JRE stage
copies only the jar, with no Node, JDK, Maven, source or build caches.
The separate Spring runtime profile
`packaged` now requires `configtree:/run/secrets/` and maps the shared
`postgres_password` file to the datasource password. A private absolute directory
ending in `/` can override the tree through `engine.secrets-directory` for tests.
Missing mounts/password properties fail startup, with no fallback password;
ordinary explicit Spring property overrides retain their normal precedence.
The profile binds inside the container on `0.0.0.0`; Compose publishes only on
host loopback. Do not use it for host development. Engine Compose secret and
durable content/assets mounts are now verified on Docker Desktop Linux containers.
Four neutral configuration tests pass, including unchanged host defaults. An
absent mount fails import; an empty mount fails actual database authentication
during startup, rather than individual-file validation by the config-tree loader.
No full packaged readiness is claimed.

All nine packaged backend tests pass against disposable PostgreSQL 18. The actual
engine image/service runs as UID/GID 10001 with a read-only root, no capabilities
and no-new-privileges. Host HTTP verifies index, JS/CSS, notices, minimal health
and sensitive-path/API 404s before and after recreation. A WebSocket upgrade
from engine to the private socket verifies UID/mount accessibility without RPC
or account access. Missing secret-tree startup fails. No native Linux-host
file permission or account readiness claim is made.

## 5. Launcher contract

**Application shell (P02.3):** root [`compose.yaml`](../compose.yaml) defines
`engine`, `postgres` and `codex`. Engine alone publishes loopback HTTP and joins
`web` plus internal `data`, `models`, `gateway`, `images` and `downloads`; PostgreSQL joins only `data`; runtime joins only
`inference` for required egress. The engine has no runtime-account mount, and
the runtime has no engine/database storage, database secret or Docker socket.
The optional `models` service (P21.2-A) runs only under `--profile models` and joins
only internal `models`, which is empty otherwise. It mounts `${MODELS_DIR:-./.local/models}`
read-only and publishes nothing ([inference backends section 7](34-inference-backends-and-model-selection.md#7-local-text-server-profile)).
The optional `image-worker` service (P21.5-A) runs and builds only under `--profile images`, joins
only internal `images`, which it shares only with the engine, mounts the same directory read-only
and publishes nothing. `IMAGE_CONTENT_POLICY` (`safe` when unset, or `owner-private`) sets its content
defaults, and `IMAGE_CHECKPOINT` (a catalog ID or file name; the recommended default when unset) the
checkpoint it loads ([inference backends section 8](34-inference-backends-and-model-selection.md#8-local-image-worker-profile)).
The engine reaches it only with `engine.inference.image-worker.url` and the admission switch set, which
`./start.sh --with-images` does through `compose.images.yaml` ([section 10](34-inference-backends-and-model-selection.md#p215-f-packaged-start-with-images)).
The optional `gateway` service (P21.3-C.1) runs only under `--profile gateway`, joins internal
`gateway`, which it shares only with the engine, and `gateway_egress`, which only it joins, and
publishes nothing. It mounts `${GATEWAY_DESTINATIONS_FILE:-./.local/gateway/destinations.json}` and
`${GATEWAY_KEYS_DIR:-./.local/secrets/gateway}` read-only. Both variables hold paths, never keys.
`./start.sh --models key set` writes both paths, and `./start.sh --with-api` selects the service and, through
`compose.gateway.yaml`, gives the engine its address ([inference backends section 12](34-inference-backends-and-model-selection.md#p213-e6-keys-limits-and-the-start-with-hosted-services)).
Its one writable path is the named volume `gateway_state` at `/var/lib/gateway`, UID/GID 10002, mode
0700, which holds budget counts and no key ([P21.3-C.2](34-inference-backends-and-model-selection.md#p213-c2-gateway-budgets)).
The optional `models-download` service (P21.3-F.9, [ADR 0063](adr/0063-the-owner-downloads-local-models-in-the-application.md))
runs under either `--profile models` or `--profile images`. It joins internal `downloads`, which it shares
only with the engine, and `downloads_egress`, which only it joins, and publishes nothing. It mounts the model
directory writable and runs with the numeric host account that the launcher exports as `MODELS_USER`. It
downloads one catalog model at a time, only when the engine asks for it
([inference backends section 5](34-inference-backends-and-model-selection.md#p213-f9-download-service)).
The one-off services `models-license` (no network) and `models-fetch` (bridge network, which
adds files to the model directory; only it and `models-download` download catalog
weights, and the owner may still add files by hand) run only for `./start.sh --models fetch`, under
the `model-fetch` profile. `models-check` (model directory read-only) and `models-remove` (writable)
run for `--models list|verify|remove` under the same profile, both without a network (P21.3-F.6).
`models-advise` runs the engine image for `--models advise`, without a network or volume (P21.3-F.7).
None of them joins a project network or holds a secret.
Named `database`, `content`, `assets`, `runtime_account`, and `runtime_workspace` volumes persist,
as does `gateway_state` once the gateway has been selected;
`runtime_ipc` is tmpfs-backed, UID/GID 10001, mode 0700. The runtime has a read-only
root filesystem, no capabilities, no account bind from the host, and no database
secret. PostgreSQL's official entrypoint initializes volume ownership as root
before dropping to its service identity. Health checks prove process/socket
availability only, not sign-in, schema compatibility or gameplay readiness.

The database reads `/run/secrets/postgres_password` from the private host file
`${POSTGRES_PASSWORD_FILE:-./.local/secrets/postgres-password}`. This variable
contains a path, never a password. Local Compose file secrets use read-only bind
mounts, not encrypted storage; restrict the host file to its owner. Missing files
must fail startup. The launcher creates the file on first start (see the launcher
behavior below). `POSTGRES_DB` and
`POSTGRES_USER` configure both services; `APP_PORT` selects engine host HTTP. Never
change a database password by replacing the file alone on an existing cluster:
PostgreSQL uses it only on initial cluster creation. Preserve volumes on stop
and recreation; never use `down -v`. See the [packaging checks](../tools/container_packaging/README.md).

The launcher (P02.6) provides the commands below. Manual shell build/start/stop
commands remain in the [packaging guide](../tools/container_packaging/README.md).

```text
./start.sh           Validate, build with cache, start services, and report readiness
./start.sh --with-models  The same start, plus the optional local model server and the engine's address for it (P21.2-F)
./start.sh --with-images  The same start, plus the optional local image worker with images turned on (P21.5-F); combines with --with-models
./start.sh --with-api     The same start, plus the gateway to the hosted services whose key is stored (P21.3-E.6); combines with both
./start.sh --check   Inspect prerequisites and configuration without changing campaign data
./start.sh --login   Run the supported owner-controlled runtime sign-in flow
./start.sh --status  Show service and gameplay readiness
./start.sh --logs    Follow bounded service logs with secret redaction
./start.sh --stop    Stop this installation while preserving persistent data
./start.sh --runtime codex  Narrate with the default runtime (P20.2-E)
./start.sh --runtime claude [--subscription | --api-key] [--accept-notice]  Narrate with the second one, experimental (P20.2-E)
./start.sh --models profile [--gpu-check]  Write the hardware profile for the model advisor (P21.1)
./start.sh --models advise          Print the rating of the model catalog for this computer (P21.3-F.7)
./start.sh --models fetch [--accept-license ID[,ID...]] ID...  Confirm licenses, then install hash-verified catalog models (P21.2)
./start.sh --models list [ID...]    Show which catalog models are installed and the other model files (P21.3-F.6)
./start.sh --models verify [ID...]  Compare the SHA-256 of installed files with the catalog (P21.3-F.6)
./start.sh --models remove [--confirm-remove ID[,ID...]] ID...  Delete the files of named catalog models (P21.3-F.6)
./start.sh --models key set openai|anthropic|compatible|images-compatible|a1111 [OPTIONS]  Store an API key and its destinations (P21.3-E.6)
./start.sh --models key list        Show the configured services, never a key (P21.3-E.6)
./start.sh --models key remove BACKEND  Forget a service and erase its key (P21.3-E.6)
./start.sh --models budget BACKEND --daily N --monthly N  Change the call limits of a service (P21.3-E.6)
./start.sh --help    Explain prerequisites and supported commands
```

Normal startup must:

1. Resolve paths relative to the script itself, including when invoked from another directory or a path containing spaces. Use LF line endings and preserve the Git executable bit.
2. Check the container CLI, a reachable daemon running Linux containers, the Docker Engine, Compose, and Buildx floors, the selected Docker context, required configuration, and application-port availability. Report an actionable failure; do not install software, change Docker contexts, or request elevated privileges automatically.
3. Establish a stable installation/project identity. Repeated launches must reuse the same services and volumes; separate installations must not accidentally share them.
4. Initialize missing private configuration safely, without overwriting owner values or generating known/shared passwords. Create secrets from an operating-system cryptographic random source, or require explicit owner provisioning when secure generation is unavailable.
5. Build or reuse pinned images with dependency/build caches, then start only this Compose project's services. First-run downloads and builds may take time and require network access; subsequent starts should reuse unchanged layers and images.
6. Wait for database health, complete supported migration and operation-reconciliation steps, then verify the web/API and runtime connection. Container creation order alone is not readiness.
7. Distinguish API/storage readiness from gameplay readiness. Check runtime account/capability availability without generating a scene or consuming a gameplay turn. Never perform a live inference merely as an automatic health check.
8. Print the local browser URL, effective status, and supported stop/log commands. Report failure with a nonzero exit code and bounded, redacted diagnostics. Never print secrets or raw account files.

**Launcher behavior (P02.6, `start.sh`):**

- **Exit codes:** 0 success, 1 failure, 2 usage error, and 3 only from `--status` when storage is ready but gameplay is not. `--check` changes nothing and exits 1 on any failed prerequisite.
- **Identity:** the first run writes a random 12-hex installation id to the ignored `.local/installation-id` and exports `COMPOSE_PROJECT_NAME=rpg-engine-<id>`. Later runs reuse it, so services and volumes are stable; a malformed id file is refused, never regenerated.
- **Configuration:** `.env` is copied from `.env.example` when absent and then parsed as `KEY=value` lines, never sourced, so its content cannot run code. An existing file changes only through `--runtime`, which sets the lines `NARRATION_RUNTIME` and `CLAUDE_AUTH_MODE`. Exported variables take precedence. An invalid `APP_PORT` or a busy port (the launcher's own running engine excepted) fails with the variable name and the way to change it.
- **Database password:** 64 hex characters from `/dev/urandom` written without a newline to `.local/secrets/postgres-password` (or `POSTGRES_PASSWORD_FILE`), created exclusively with umask 077. An existing non-empty file is never touched. An empty file, or a missing file while this installation's database volume exists, is refused with instructions, because a new password would not match the existing cluster. The value is never printed.
- **Owner and first adventure (P14.1-A.1, [ADR 0046](adr/0046-automatic-first-start-provisioning-of-the-owner-and-a-sample-adventure.md)):** the first start writes one random version-4 UUID to the ignored `.local/owner-id` (umask 077, never rewritten; a malformed file is refused). Every start exports it as `ENGINE_HTTP_OWNER_ID`, with `ENGINE_HTTP_ORIGIN=http://127.0.0.1:<APP_PORT>`. `compose.yaml` forwards both (owner empty and origin `http://127.0.0.1:8080` by default) and sets `ENGINE_PROVISIONING_ENABLED=true`. Before serving HTTP, the engine creates that owner when missing. When the owner has no workspace, it creates one sample workspace. It then seals the bundled `sample:lantern-ford` pack into that workspace while the workspace has no revision. An image with a newer version of a sample adds it beside the ones the sample's workspace holds, and existing playthroughs keep theirs (P15.7-C, [ADR 0071](adr/0071-a-newer-bundled-sample-is-added-beside-the-sealed-one.md); written, not run). A restart of the same image creates nothing more, and saved reads no longer answer `503 LOCAL_OWNER_UNCONFIGURED`. A database holding a different owner stops the engine at startup: restore the original `.local/owner-id`. A plain `docker compose up` without the launcher still has no owner. `--check` reports whether the file exists. Verified by `FirstStartProvisioningTest`, launcher function tests and Compose rendering. No live packaged start has been recorded.
- **Start:** `docker compose build` reuses the layer cache; `up --detach --no-build --wait` follows, then the launcher polls `/actuator/health/readiness` by executing `curl` inside the engine container (the host needs no HTTP client). On failure it prints bounded, redacted service status and recent log lines and exits 1. It then reports `gameplay` readiness separately and prints the loopback URL and the status, log, stop and sign-in commands.
- **Sign-in:** `--login` stops the runtime service, runs `codex login --device-auth` in a one-off container created from the runtime service definition without its dependencies (so no database or engine is started; file credential store, ChatGPT method), then verifies the state and restores the runtime if it was running. Interruption removes the one-off container and restores the runtime. `--status` classifies sign-in from `codex login status` output only; credential files are never read, printed or copied. The launcher enables no paid overage or API-key fallback and does not change account settings. Device-code prerequisites are in section 6.
- **Logs and stop:** `--logs [SERVICE] [--no-follow]` (`engine`, `postgres`, `codex`, `models`, `image-worker`, `models-download`, `gateway` or `claude`) prints the last 200 lines through a redactor (Bearer tokens, `key=value` credentials, signed tokens, `sk-` keys and the exact values of the password and of every stored API key) and then follows. `--stop` runs `compose --profile claude --profile models --profile images --profile gateway down --timeout 35` without `-v`, so every volume is kept and a selected second runtime, model server, image worker, model download or gateway stops too.
- **Narration runtime (P20.2-E, [ADR 0020](adr/0020-selectable-narration-runtime.md)):** `--runtime` shows the notice of the second runtime and needs the exact answer `yes` or `--accept-notice`, sets the two lines of `.env`, and starts a running installation again with the optional services it had. A start, a sign-in and `--check` refuse the runtime `claude` without that acceptance, so a line written by hand does not skip it. The start stops the runtime that is not selected right before `up`. While `claude` is selected, every Compose call carries `--file compose.claude.yaml --profile claude` before the overlays of the `--with` options; otherwise the calls are the same as before this command existed. Steps, sign-in and the key are in [section 4.4 of its document](33-claude-runtime-integration.md#44-choosing-it-with-the-launcher-p202-e). Not verified by any run.
- **Local model server (P21.2-F):** `--with-models` runs the ordinary start with `--file compose.models.yaml --profile models` added to every Compose call. It creates `MODELS_DIR` (default `.local/models`) when missing, and the overlay gives the engine `ENGINE_INFERENCE_LOCAL_URL=http://models:8080`, which is the setting `engine.inference.local.url`, and the address of `models-download`, which starts beside the server. A plain start passes neither, so it does not pull, create or start the `models` service and renders exactly `compose.yaml`. The server needs an NVIDIA GPU visible to containers; without one the start fails with the Compose error and a hint. It does not assign a slot or choose a model: see [docs/34 section 7](34-inference-backends-and-model-selection.md#7-local-text-server-profile) for router model IDs. `--stop` stops the server. Verified only with a recording Docker stand-in and Compose rendering; no real start of the server through the launcher is recorded.
- **Local images (P21.5-F, [ADR 0060](adr/0060-local-images-are-an-optional-start.md)):** `--with-images` runs the ordinary start with `--file compose.images.yaml --profile images` added to every Compose call, after those of `--with-models` when both are given. Before the build it computes `ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB` from the NVIDIA driver tool (total less 1,313 MiB), unless `.env` sets it, and refuses a card on which no checkpoint could be admitted (below 11,425 MiB with the default sizes). It creates `MODELS_DIR` when missing. It warns when no checkpoint is installed, when containers have less than 10,240 MiB of memory, and after the start when the worker cannot read the GPU; the game then keeps its catalog art. The first start builds the worker's image, several GB. All sizes are calculated ([docs/34 section 10](34-inference-backends-and-model-selection.md#p215-f-packaged-start-with-images)). Not verified by any run.
- **Hardware profile (P21.1):** `--models profile` writes `.local/hardware.json` from the NVIDIA driver tool, `/proc`, PowerShell's CIM classes (Windows only), `df` and `docker info`, and never fails because a probe is missing. It needs no Docker daemon and starts nothing. `--gpu-check` also runs the pinned llama.cpp CUDA image with `--list-devices`, all GPUs, no network, a read-only root, no capabilities and user 65534, removed afterwards, and pulls it by digest first if absent (about 2.6 GB). The profile holds hardware models, sizes and versions only. Every start hands the last one to the engine as `ENGINE_INFERENCE_HARDWARE_PROFILE`, for the model advice (P21.3-F.4). Format and advisor: [inference backends section 5](34-inference-backends-and-model-selection.md#5-catalog-and-hardware-advisor). It ran on the reference host on 31 October 2026 (P21.1-A) and saw the device; behavior under load is unverified.
- **Model fetch (P21.2):** `--models fetch` prints each named model's license from a container with no network, then needs the exact answer `yes` on a terminal or the model's ID in `--accept-license`. Only then does a second one-off container with egress download the files. They are installed in `MODELS_DIR` (default `./.local/models`) only after every requested file matches the catalog's exact size and SHA-256, so any failure installs nothing. An existing different file is never replaced. Exit 2 means a usage error or unknown ID; exit 1 means a refusal or a failure. Both containers run with the host account's numeric IDs, a read-only root and no capabilities. The first fetch pulls the pinned helper image by digest. It has been tested on fixtures only, with no real model download ([inference backends section 5](34-inference-backends-and-model-selection.md#p212-model-fetch)).
- **Installed models (P21.3-F.6):** `--models list` compares names and sizes, and `--models verify` reads the files and compares SHA-256. `--models remove` needs the exact answer `yes` or the ID in `--confirm-remove`, refuses while a model server of this installation runs, and deletes only plain files with a catalog name and size. All run without a network. Not verified by any run ([inference backends section 5](34-inference-backends-and-model-selection.md#p213-f6-list-verify-and-remove)).
- **Model advice (P21.3-F.7):** `--models advise` needs a hardware profile. It builds the engine image and runs it once, without a network, volume or secret, to print the rating of the catalog. No service starts. Not verified by any run ([inference backends section 5](34-inference-backends-and-model-selection.md#p213-f7-advise)).
- **API keys and hosted services (P21.3-E.6):** `--models key set` reads a key at a hidden prompt, needs a terminal, and writes it to `.local/secrets/gateway/<service>.key`. It never takes a key as an argument and never prints one. It also writes the gateway's allowlist, `.local/gateway/destinations.json`, unless the owner edited that file or set `GATEWAY_DESTINATIONS_FILE` or `GATEWAY_KEYS_DIR`; then it changes nothing. A running gateway is restarted, because it reads its files once. `--with-api` runs the ordinary start with `--file compose.gateway.yaml --profile gateway` added to every Compose call, after those of the other two options, and refuses to start when no service is configured. Not verified by any run ([inference backends section 12](34-inference-backends-and-model-selection.md#p213-e6-keys-limits-and-the-start-with-hosted-services)).
- **Limits:** NTFS ignores the `chmod` modes on the password file and the key files, and native Linux ownership is not verified. Compose file secrets are bind mounts, not encrypted storage. The password file and the key files are host-user-readable secrets, not a vault. The key files are mode 0644 so that the gateway's UID 10002 can read them; on Linux and macOS the 0700 directory `.local/secrets` keeps other accounts out.

**Optional help from AI during play.** Compose passes these settings from `.env` to the engine. A plain start uses the
defaults, which call no runtime unless the player asks for an interpretation. A change applies at the next `./start.sh`, and a value outside the list stops the engine's
start. Each request goes to the backend of the named text slot and counts against its plan or key; an invalid
answer is asked for once more. Without a working runtime play goes on: an authored fight is prepared, the help shows its entries,
the standard tactic plays, nobody answers in words, and actions are chosen from the lists.

| Setting in `.env` | Default | Other values | What the other value adds and sends |
| --- | --- | --- | --- |
| `ENGINE_ENCOUNTERS_ENABLED` | `false` | `true` | A button that prepares a fight suited to the character ([ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)). Sends the fights declared for the place, unseen opponents included, to the slot `standard` |
| `ENGINE_GUIDE_MODE` | `help` | `off`, `ai` | `off` removes the "Help" section. `ai` adds written answers ([ADR 0066](adr/0066-the-guide-answers-from-built-in-topics-and-the-characters-knowledge.md)) and sends the question and what the character knows to the slot `standard` |
| `ENGINE_COMBAT_AI_TACTICS_ENABLED` | `false` | `true` | The runtime chooses for the other participants of a fight, among legal candidates ([ADR 0069](adr/0069-a-runtime-assists-a-fight-without-deciding-it.md)). The player waits for it, about 30 seconds at most per command. Sends what each participant sees and believes to the slot `light`, one request per activation |
| `ENGINE_COMBAT_AI_REPLIES_ENABLED` | `false` | `true` | A participant the player addressed can answer in words, after the command (same decision). Sends the player's words and the public outcome to the slot `standard`, one request per addressed step |
| `ENGINE_INTENT_ENABLED` | `true` | `false` | `false` removes the reading of typed words as an action ([docs/07](07-turn-protocol.md#p088-e-interpretation-of-typed-words)). `true` sends, only when the player asks, those words, the last narration and the listed actions to the slot `light` |

The finer limits (slot, time, attempts, difficulty) exist only as engine properties; `application.properties` lists them. Rendered
with Compose, never started.

**Health contract (P02.5):** status-only Actuator groups, each HTTP 200 when `UP` and 503 otherwise:
`liveness` (process only, never touches the database), `readiness` (storage readiness: `readinessState`,
database connection and Flyway schema validity with no pending migration) and `gameplay`
(narration runtime/account). The root `/actuator/health` aggregates storage health and lists
the group names; it exposes no components or details. `gameplay` reads the runtime-neutral task
port's cached status without inference. Since P21.3-F.2 it is `UP` only when every text slot has a
model and the backend of each is connected, on the pinned version and signed in (`READY`).
Otherwise it is `UNKNOWN`, mapped to 503; `UNKNOWN` ranks lowest so it never lowers the root or
readiness status. An installed backend that no slot uses does not count. The
packaged profile names the real socket (`engine.inference.codex.socket-path`), and since P21.3-F.1
`compose.yaml` selects the `unix` transport unless `.env` sets
`ENGINE_INFERENCE_CODEX_TRANSPORT=disabled`. Packaged gameplay is therefore `UNKNOWN` until the owner
signs in and `UP` after it, provided that each text slot has a model. The adapter retries by itself,
so the sign-in needs no engine restart. No packaged check has shown this yet. Startup failures (unreachable database, rejected credentials, schema/migration mismatch)
abort with a fixed message and action that never echo driver text or credentials; a missing
secret tree is reported by Boot's configuration-data analyzer. The container health check
still proves root availability only. Verified live: an unreachable database prints the
description; rejected credentials are covered by unit tests (the disposable server trusted
its own network namespace, so a live wrong-password run was not possible).

Missing runtime authentication must lead to the supported sign-in instructions and a clear incomplete-gameplay status. Saved-data inspection can remain available while narration is unavailable. A successful packaged-gameplay readiness result requires the runtime gate to pass; starting the web server alone is insufficient.

No startup, restart, log, or stop action may reset campaigns, regenerate existing secrets, prune unrelated resources, or delete persistent volumes. Partial startup and interruption must be recoverable by rerunning the launcher. A data reset, if introduced later, is a separate explicitly destructive owner operation, never an automatic repair.

## 6. Host and authentication prerequisites

The research revision adds an optional local speech worker under [ADR 0016](adr/0016-optional-local-speech.md).
It is off by default and is not part of mandatory text-only startup readiness.
Admit explicit model/voice revisions, rights, download sizes and hashes before
an owner installs the optional media profile. A missing GPU/worker/model must
produce usable text, not a failed game startup or silent cloud/API substitute.
The intended RTX 4070 12 GB / 32 GB Windows/WSL2 profile is an evaluation target,
not measured support. Its private service network and least-privilege mounts
exclude PostgreSQL, runtime accounts and the Docker socket. Keep the accepted
core packaged topology; do not add an agent framework or runtime pool for speech.

The host needs:

- Docker Engine 29.0 or later running Linux containers, the Docker Compose plugin 5.0 or later, and the Buildx plugin;
- GNU Bash 4.4 or later, with the limited host-command set in [ADR 0009](adr/0009-toolchain-baseline.md#shell-requirements);
- enough disk and memory (provisionally at least 10 GB of free Docker disk space);
- network access for first builds and inference.

The first validation target is Windows 11 x64 with Docker Desktop's WSL 2 backend and Linux containers, running `start.sh` from Git Bash. That combination was verified with Docker Desktop 4.96.3, Engine 29.9.2, Compose v5.6.1, and Bash 5.3 for the pinned images and Compose features; the P02.6 launcher was exercised on that same combination, and P02.7 verified idempotent launch, stop, interruption and restart/image-recreation preservation on it (see the P02.7 evidence below). Bash inside a WSL distribution is an unverified candidate. Native PowerShell and `cmd.exe` do not run the shell script. Linux and macOS support must be claimed only after their launcher and runtime checks pass; macOS's default Bash 3.2 is below the floor.

Codex authentication is completed by the owner using supported mechanisms inside the dedicated runtime environment. Persist its state in a private runtime-only volume; never bake credentials into an image or mount the owner's entire home/development configuration. The `--login` command runs the device-code flow for the pinned version in a one-off runtime container; it never reads or prints the stored credentials. While the second runtime is selected it runs that client's own sign-in in the same way ([its document](33-claude-runtime-integration.md#44-choosing-it-with-the-launcher-p202-e)). Refresh and expiry handling beyond reporting the signed-in or signed-out state remains later work. See [official authentication guidance](https://learn.chatgpt.com/docs/auth) and [the integration specification](06-codex-integration.md).

The launcher does not guarantee that a desktop/editor login transfers into Linux containers. Account entitlement, service availability, rate limits, and billing remain applicable. Ordinary CI checks use fixtures and do not require account credentials.

**Required for the verified ChatGPT device-code flow:** enable device-code login in the account's security settings before `--login`; for a managed workspace, an administrator must allow that login method. The owner then completes the browser link/code displayed by the runtime. `./start.sh --login` and its help text explain this setting and link the official instructions without changing account settings. The `--help` text and the `--login` failure message name this setting and link the instructions, and a failed sign-in ends the command with a nonzero status instead of retrying. P02.7 confirmed the help text and read the failure path; a live rejected sign-in was not exercised. The [current probe setup](../tools/runtime_probe/README.md#owner-account-setup-for-the-live-check) documents the manual command used successfully in P01.2. Other upstream sign-in methods have separate requirements; this is the prerequisite for the verified device-code path.

## 7. Data, secrets, and lifecycle

Use distinct persistent storage for PostgreSQL, registered content/assets, runtime account/session state, and temporary workspaces. Canonical state belongs to PostgreSQL, not the container's writable layer or the runtime transcript. Backups must include the database, pinned content revisions, and referenced registered assets; a surviving Docker volume alone is not an independent backup.

Within managed content/asset storage, keep each adventure's specifications and campaign-specific generated scene/portrait/item folders separate as defined in [adventure workspaces](25-adventure-workspaces.md). Database mappings remain canonical; container restart retains those identities and original media without regeneration or cross-world folder reuse.

The pinned PostgreSQL 18 image keeps its cluster in `/var/lib/postgresql/18/docker`. Mount the database volume at `/var/lib/postgresql`; the `/var/lib/postgresql/data` path used by PostgreSQL 17 and earlier images would not persist data across container re-creation. Moving to a new PostgreSQL major version is an explicit backup-and-migrate operation, never an image tag update ([ADR 0009](adr/0009-toolchain-baseline.md)).

Provide database credentials only to `postgres` and the canonical backend through reviewed secret-file handling. Runtime authentication is available only to `codex`. Local Compose secret files are not a promise of encrypted host storage. Docker Desktop presents secret files from the Windows drive as mode `0777`, owned by root, inside containers, so confidentiality rests on host file permissions and per-service secret mounts. Linux hosts keep host ownership, so each secret must be readable by its consuming service's UID. Run services without privileged mode, without a Docker-daemon socket mount, and with minimum writable paths and capabilities. Test effective filesystem/network/tool restrictions; containerization alone does not prove them.

The runtime service uses `init: true`: runtime 0.164.0 running as PID 1 ignores SIGTERM, while the init-enabled service forwards it and exits promptly with code 0 under `docker stop`. This applies to root Compose and both probe fixtures. Local stdio runtime EOF exits cleanly, even during a turn; it does not establish terminal interruption. Disconnecting the packaged relay leaves an active turn running in the service. P01.4 therefore requires interrupt/terminal confirmation before normal connection closure, or fresh-connection resume/history reconciliation after a loss. Only developer probes may escalate against their uniquely named container; the backend never receives Docker access. See [lifecycle evidence](../tools/runtime_probe/README.md#process-lifecycle-p014).

On normal shutdown, stop admitting commands, reconcile or cancel in-flight work, flush receipts/outbox state, and close connections before service termination. Compose stop grace periods must permit that sequence. Restart and image recreation must recover active combat, pending operations, and campaign identity from canonical state. Pack/ruleset and database migrations remain explicit compatibility operations, not side effects of every launch.

## 8. Delivery and verification

P00.3 pinned the container, host, and shell baseline ([ADR 0009](adr/0009-toolchain-baseline.md)), verified with a throwaway Compose probe rather than the launcher. P01 proves isolated runtime transport and account readiness. P02 delivers images, Compose, configuration, and the launcher. P14 proves the packaged playable loop. P16 and P19 validate recovery and fresh-clone release behavior.

The implementation must verify clean first start without host build toolchains; a second idempotent launch; invocation from another directory and paths with spaces; daemon unavailable; missing/incompatible Compose; busy port; first-build failure; missing/expired account access; runtime unavailable with saved-data inspection; interrupted startup; graceful stop; restart and image recreation with unchanged campaign/party/inventory/combat; migration failure without reset; independent restore; and absence of secrets, private saves, or development instructions in images and ordinary logs.

Record the supported host/shell/engine/runtime matrix and measured cold/warm startup behavior. Do not claim container, shell, authentication, or recovery checks passed before an executable implementation exists.

**P02.6 evidence (24 October 2026):** on Windows 11 with Docker Desktop 4.96.3 (Engine 29.9.2, Compose v5.6.1) and Git Bash 5.3.15, the launcher was run against real Docker for first start, repeated start, status, bounded logs, stop with volumes kept, restart reusing the database and password, busy port, invalid port, unreachable daemon, a missing secret with an existing database volume, and `--login` up to the displayed device-code prompt. Sixteen launcher unit tests (`tools/container_packaging/test_launcher.py`) cover file format, the tracked executable bit, forbidden host tools, volume safety, `.env` parsing, redaction, identity and secret handling, and a read-only `--check` from a path with spaces. Not verified there: Linux or macOS hosts, a completed owner sign-in (human-only) and gameplay readiness (503 until P14); P02.7 closed the stop-timing, interruption and image-recreation gaps below.

**P02.7 evidence (24 October 2026):** the opt-in `tools/container_packaging/test_lifecycle.py` (`PACKAGING_LIFECYCLE=1`) drove the real launcher on the same Windows 11 / Docker Desktop 4.96.3 / Git Bash 5.3.15 combination from a disposable copy of the tracked files on port 18480, with a warm layer cache. A repeated `./start.sh` kept all container IDs and the password hash, and `--status` exited 3 with `storage: ready`. `--stop` took 3.5 s against a 40 s budget; Docker recorded exit 0 for the database and runtime-support service and 143 for the engine (the JVM shutdown hook after SIGTERM, not SIGKILL 137); no containers remained and the volume set was unchanged. After restart a neutral database row, a content-volume file and the password were intact. SIGINT during the image build and again during service startup produced exit 130 with the rerun message and no containers left, and the following run completed. A frontend change rebuilt the engine image (new image ID) with markers, password and volumes preserved. The sanitized [report](../tools/container_packaging/evidence/launcher-lifecycle-windows.json) holds timings, exit codes and booleans only.

Limits: the interrupt came from a Git Bash job-control shell, and Bash ran the trap after the in-flight Docker command finished, so a human Ctrl+C on an interactive terminal and prompt cancellation of a running build are unverified. The markers stand in for campaign data because no campaign schema exists before P03; QA-28's campaign and combat preservation must be rerun with real data. The engine does not yet drain in-flight commands (`server.shutdown=graceful` is not set; planned with P03/P16). A cold build, Linux/macOS, WSL Bash and native Linux secret ownership were not measured or verified. See FR-029, QA-28, and the linked roadmap tasks.

## 9. Implementation references

- [Compose startup and health dependencies](https://docs.docker.com/compose/how-tos/startup-order/)
- [Compose startup command and wait behavior](https://docs.docker.com/reference/cli/docker/compose/up/)
- [Compose networks](https://docs.docker.com/compose/how-tos/networking/)
- [Compose secrets](https://docs.docker.com/compose/how-tos/use-secrets/)
