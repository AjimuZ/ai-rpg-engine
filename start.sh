#!/usr/bin/env bash
# start.sh - single entry point for the packaged local installation (P02.6).
#
# Purpose: validate the host, initialize private configuration, build the pinned
# images with the Docker layer cache, start the Compose project, wait for
# health-based readiness, and offer sign-in, status, log and stop commands.
#
# Usage: ./start.sh [--check | --login | --status | --logs [SERVICE] [--no-follow]
#                    | --stop | --runtime codex
#                    | --runtime claude [--subscription | --api-key] [--accept-notice]
#                    | --models profile [--gpu-check]
#                    | --models fetch [--accept-license ID[,ID...]] ID...
#                    | --models advise | --models list [ID...] | --models verify [ID...]
#                    | --models remove [--confirm-remove ID[,ID...]] ID...
#                    | --models key set SERVICE [OPTIONS] | --models key list
#                    | --models key remove BACKEND
#                    | --models budget BACKEND --daily N --monthly N | --help]
#                    (no argument: validate, build, start)
#        ./start.sh [--with-models] [--with-images] [--with-api]
#                    (the same start, plus the local model server, the local image worker, the
#                    gateway to hosted services, or any of them, and the engine's addresses for them)
#
# Exit status: 0 success; 1 failure (prerequisite, configuration, build, start,
# health timeout, or a command that could not run); 2 usage error; 3 only for
# --status, meaning storage is ready but gameplay is not yet available.
#
# Design rules (docs/22-container-deployment-and-startup.md, ADR 0008/0009):
#   * Host commands are limited to Bash builtins, docker (Compose and Buildx) and
#     the utilities listed in ADR 0009 "Shell requirements": cat chmod dirname
#     grep head mkdir od sed tr uname (plus cygpath when present).
#   * Nothing here resets data: no volume is ever removed, no existing secret is
#     overwritten or regenerated, and no unrelated Docker resource is touched.
#   * No secret value is ever printed; log output passes through a redactor.
#   * Readiness comes from the engine's health groups, never from container
#     creation order, and never triggers live inference.

# --- Bash floor --------------------------------------------------------------
# This check must run before any construct that older shells cannot parse.
# Bash reads and executes one top-level command at a time, so exiting here
# protects a Bash 3.2 (macOS default) user from a cryptic syntax error later.
# 4.4 is the first release where an empty array expansion is safe under `set -u`.
if [ -z "${BASH_VERSINFO:-}" ] || [ "${BASH_VERSINFO[0]}" -lt 4 ] ||
   { [ "${BASH_VERSINFO[0]}" -eq 4 ] && [ "${BASH_VERSINFO[1]}" -lt 4 ]; }; then
    echo "start.sh: GNU Bash 4.4 or later is required (found ${BASH_VERSION:-unknown})." >&2
    echo "start.sh: install a newer Bash and run this script with it." >&2
    exit 1
fi

set -euo pipefail

# --- Constants ---------------------------------------------------------------
# Verified floors and matrix (ADR 0009 "Docker Engine, Compose, and Buildx").
readonly MIN_ENGINE_VERSION="29.0"
readonly MIN_COMPOSE_VERSION="5.0"
readonly VERIFIED_MATRIX="Docker Desktop 4.96.3 (WSL 2, Linux containers) with Engine 29.9.2, Compose v5.6.1, Buildx v0.38.1, Git Bash 5.3"
# Seconds to wait for the engine's readiness group after containers are healthy.
readonly READY_TIMEOUT=180
# Seconds Compose may wait for container health checks (first start initializes
# the database cluster and applies migrations).
readonly WAIT_TIMEOUT=300
# Log lines shown by --logs and in failure diagnostics (bounded on purpose).
readonly LOG_TAIL=200
readonly DIAG_TAIL=40
# Supported sign-in method for the pinned runtime. API-key sign-in is not an
# accepted fallback: the engine uses the owner's account only.
readonly LOGIN_ARGS=(-c cli_auth_credentials_store=file -c forced_login_method=chatgpt)
readonly AUTH_DOC_URL="https://learn.chatgpt.com/docs/auth"
readonly SERVICES="engine postgres codex"
# Overlay that gives the engine the model server's address (docs/34 section 7). It is
# merged only by `--with-models`, never by a plain start or by --check.
readonly MODELS_OVERLAY="compose.models.yaml"
# Overlay that gives the engine the image worker's address, the GPU admission settings and
# the switch for images (docs/34 section 10, ADR 0060). It is merged only by `--with-images`.
readonly IMAGES_OVERLAY="compose.images.yaml"
# Overlay that gives the engine the gateway's address, and with it the hosted backends (docs/34
# section 12). It is merged only by `--with-api`, because each request to one may cost money.
readonly GATEWAY_OVERLAY="compose.gateway.yaml"
# Overlay that makes the engine use the second narration runtime instead of the first (docs/33 section
# 4.3). It is merged only while NARRATION_RUNTIME names that runtime, and always before the others.
readonly CLAUDE_OVERLAY="compose.claude.yaml"
readonly CLAUDE_TERMS_URL="https://code.claude.com/docs/en/legal-and-compliance"
# Raise it when the notice says something new: the owner then accepts it again.
readonly CLAUDE_NOTICE_VERSION=1
# GPU MiB the desktop held on the reference host before a load: one sample, not a rule.
readonly DESKTOP_RESERVE_MIB=1313
# Admission sizes for a local image, calculated and never measured. compose.images.yaml repeats
# the three as its defaults; test_launcher.py compares them.
readonly IMAGE_DEMAND_MIB=9344
readonly GPU_HEADROOM_MIB=256
readonly UNMEASURED_EXTRA_MIB=512
# Container memory below which loading a checkpoint of about 6.6 GiB beside the other services is doubtful.
readonly IMAGE_CONTAINER_MEMORY_MIB=10240

# Resolve the script's own directory so the launcher works from any working
# directory and when the checkout path contains spaces. All later paths are
# relative to it, which also keeps absolute MSYS paths away from docker.exe.
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
cd -- "$SCRIPT_DIR"

# Git Bash (MSYS) rewrites arguments that look like POSIX paths before native
# docker.exe sees them; container paths such as /tmp would be corrupted.
case "$(uname -s)" in
    MINGW* | MSYS* | CYGWIN*)
        export MSYS_NO_PATHCONV=1
        export MSYS2_ARG_CONV_EXCL='*'
        ;;
esac

# Private, ignored state directory (see .gitignore: /.local/).
readonly STATE_DIR=".local"
readonly SECRET_DIR="$STATE_DIR/secrets"
readonly ID_FILE="$STATE_DIR/installation-id"
readonly DEFAULT_SECRET_FILE="$SECRET_DIR/postgres-password"
# The single owner's UUID (ADR 0046): created once, then passed to the engine on every start.
readonly OWNER_FILE="$STATE_DIR/owner-id"
# What the `gateway` service reads: its allowlist, and one key per file. The allowlist is rendered
# from one fragment per backend, which only this script reads.
readonly GATEWAY_DIR="$STATE_DIR/gateway"
readonly GATEWAY_FILE="$GATEWAY_DIR/destinations.json"
readonly GATEWAY_PARTS_DIR="$GATEWAY_DIR/destinations.d"
readonly GATEWAY_KEY_DIR="$SECRET_DIR/gateway"
# The notice the owner accepted for the second runtime. While it has content that runtime was chosen and
# not left yet, so a switch away still has conversations to delete.
readonly CLAUDE_ACK_FILE="$STATE_DIR/claude-acknowledged"
# The key of API-key billing, and the empty directory mounted in its place for subscription billing,
# where the runtime refuses to start beside a key.
readonly CLAUDE_KEY_DIR="$SECRET_DIR/claude"
readonly CLAUDE_NO_KEY_DIR="$STATE_DIR/claude-no-key"

# Filled in by resolve_config / identity helpers.
APP_PORT_VALUE=""
SECRET_FILE=""
PROJECT=""
# The selected narration runtime, which is also the name of its service, and the billing of the second one.
RUNTIME=codex
CLAUDE_AUTH=subscription
# Extra Compose arguments chosen by a start option, or by the logs of an optional service;
# empty otherwise, so the default selection and configuration are exactly compose.yaml's.
COMPOSE_SELECTION=()

# --- Output helpers ----------------------------------------------------------

# info MESSAGE... - progress line on stdout.
info() { printf 'start.sh: %s\n' "$*"; }

# warn MESSAGE... - non-fatal problem on stderr.
warn() { printf 'start.sh: warning: %s\n' "$*" >&2; }

# die MESSAGE... - print an actionable failure on stderr and exit 1. Callers
# must never pass secret values; diagnostics go through redact_stream instead.
die() {
    printf 'start.sh: error: %s\n' "$*" >&2
    exit 1
}

# usage - print the command summary. Used by --help (stdout) and usage errors.
usage() {
    cat <<'EOF'
Usage: ./start.sh [COMMAND]

  (no command)  Validate the host, create missing private configuration, build
                images with the layer cache, start the services, wait for
                readiness and print the local URL.
  --with-models The same start, and also the local model server (the `models`
                service, pinned image of about 2.6 GB pulled once, NVIDIA GPU
                needed) with the engine pointed at it. A plain start neither
                pulls nor starts it. The server lists only the files in the model
                directory: download some in Settings > Models, or with --models
                fetch, and assign a text slot to the `local` backend with a model
                ID the server lists (docs/34, section 7). Use --stop to stop it.
  --with-images The same start, and also the local image worker (the `image-worker`
                service, built once, several GB) with images turned on in the
                engine. It needs an NVIDIA GPU that reports at least 11425 MiB, a
                calculated figure, and refuses a smaller one. Without a checkpoint
                the game keeps its catalog art: download one in Settings > Models,
                or with --models fetch anima-aesthetic-v1.1 (docs/34, section 10).
  --with-api    The same start, and also the gateway to the hosted services whose
                key you stored with --models key set. The provider bills every
                request; the daily and monthly call limits stop them. Then assign
                a slot in Settings > Models. The three --with options can be given
                together, in any order.
  --check      Inspect prerequisites and configuration; changes nothing.
  --login       Run the supported owner-controlled runtime sign-in (device code).
  --status      Show service health, storage readiness and gameplay readiness.
  --logs [SERVICE] [--no-follow]
                Show the last 200 redacted log lines, then follow. SERVICE is
                engine, postgres, codex, claude, models, image-worker,
                models-download or gateway.
  --stop        Stop and remove this installation's containers and networks.
                Volumes (database, content, assets, runtime account) are kept.
  --runtime codex
  --runtime claude [--subscription | --api-key] [--accept-notice]
                Choose which signed-in runtime narrates, and restart a running
                installation with it. codex is the default. claude runs the
                unmodified Claude Code client and is experimental: read the notice
                it shows (billing, data, terms) and confirm it. --subscription
                uses your own plan and needs --login; --api-key asks for a Console
                key at a hidden prompt, and every task is then billed. Without
                either the earlier choice stays, at first --subscription. Without a
                terminal, --accept-notice records a confirmation already given.
                Only one runtime runs, each keeps its own sign-in, and saved
                adventures do not change. Afterwards assign the text slots in
                Settings > Models.
  --models profile [--gpu-check]
                Write the hardware profile .local/hardware.json for the model
                advisor (GPU memory from the NVIDIA driver tool, RAM, disk,
                container memory). --gpu-check also runs the pinned model-server
                image (about 2.6 GB, pulled once) to test container GPU access.
  --models advise
                Rate every catalog model for this computer from that profile and
                print which are recommended, the names to assign and three suggested
                sets. Builds the engine image if needed; starts no service.
  --models fetch [--accept-license ID[,ID...]] ID...
                Show the license and source of each named catalog model, ask for
                confirmation, download the files and install them in the model
                directory (MODELS_DIR, default .local/models) only after their
                exact size and SHA-256 match the catalog. Any failure installs
                nothing. --accept-license records a confirmation already given:
                it must name each model it accepts, among those requested, and
                without a terminal every requested model must be named there.
                Wildcards are refused, and nothing is downloaded otherwise.
  --models list [ID...]
                Show which catalog models are installed, their size on disk, and
                the other model files in the model directory. Compares names and
                sizes only.
  --models verify [ID...]
                Read the installed files in full and compare their SHA-256 with
                the catalog. Without an ID it checks every catalog file it finds.
  --models remove [--confirm-remove ID[,ID...]] ID...
                Delete the files of each named catalog model after confirmation.
                Your own files are never touched. Stop the installation first if
                it runs a model server. Without a terminal, --confirm-remove must
                name every requested model.
  --models key set openai
  --models key set anthropic [--workspace ID] [--daily N --monthly N]
  --models key set compatible|images-compatible --url URL [--no-key]
                [--allow-plaintext-key] [--daily N --monthly N]
  --models key set a1111 --url URL [--with-key] [--allow-plaintext-key]
                Ask for an API key at a hidden prompt and store it in a private
                file for the gateway. Never put a key on the command line. openai
                serves text and images; compatible and images-compatible are
                another server with the same API; a1111 is your own Forge or
                AUTOMATIC1111 server. For a server on this computer use the host
                name host.docker.internal, not localhost. A new paid service gets
                a limit of 200 calls a day and 2000 a month, 20 and 200 for
                images. Limits count calls, not money: also set a spending limit
                with the provider.
  --models key list
                Show each configured service, whether its key is stored, and its
                limits. Never shows a key.
  --models key remove BACKEND
                Forget a service and erase its key. BACKEND is openai-compatible,
                anthropic-api, openai-images or a1111-http, as in Settings.
  --models budget BACKEND --daily N --monthly N
                Change the call limits of a configured service.
  --help        Show this text.

Prerequisites: GNU Bash 4.4+, Docker Engine 29.0+ running Linux containers,
the Docker Compose plugin 5.0+ and the Buildx plugin. About 10 GB of free Docker
disk space and network access are needed for the first build. No host Java,
Maven, Node or npm is needed.

Sign-in: gameplay needs the owner's runtime account. Run ./start.sh --login and
open the displayed link. Device-code login must be enabled in the account's
security settings (managed workspaces: an administrator must allow it); see
https://learn.chatgpt.com/docs/auth. The launcher never changes account settings.
After --runtime claude, --login opens that client's own sign-in instead: open the
link, then paste the code it gives you.

Exit status: 0 success, 1 failure, 2 usage error, 3 (--status) storage ready
but gameplay not ready.
EOF
}

# --- Small utilities ---------------------------------------------------------

# version_ge ACTUAL MINIMUM - succeed when dotted version ACTUAL >= MINIMUM.
# Compares up to three numeric components; a leading "v" and any suffix after
# the numbers are ignored. Non-numeric components count as 0.
version_ge() {
    local actual="${1#v}" minimum="${2#v}"
    local -a a=() b=()
    local IFS=.
    read -r -a a <<<"${actual%%[!0-9.]*}"
    read -r -a b <<<"${minimum%%[!0-9.]*}"
    local i x y
    for i in 0 1 2; do
        x="${a[i]:-0}"
        y="${b[i]:-0}"
        # 10# forces decimal so a component such as "08" is not read as octal.
        if ((10#${x:-0} > 10#${y:-0})); then return 0; fi
        if ((10#${x:-0} < 10#${y:-0})); then return 1; fi
    done
    return 0
}

# config_value NAME DEFAULT - effective setting with Compose's precedence:
# exported environment first, then the ignored .env file, then DEFAULT.
# The .env file is parsed, never sourced, so its content cannot run code.
config_value() {
    local name="$1" default="$2" value=""
    if [ -n "${!name:-}" ]; then
        printf '%s' "${!name}"
        return 0
    fi
    if [ -f .env ]; then
        # Last assignment wins; strip CR (files edited on Windows), an inline
        # comment on unquoted values, and one pair of surrounding quotes.
        value="$(grep -E "^[[:space:]]*${name}=" .env | tail_one | tr -d '\r' || true)"
        value="${value#*=}"
        case "$value" in
            \"*\") value="${value#\"}"; value="${value%\"}" ;;
            \'*\') value="${value#\'}"; value="${value%\'}" ;;
            *) value="$(printf '%s' "$value" | sed -E 's/[[:space:]]+#.*$//; s/[[:space:]]+$//')" ;;
        esac
    fi
    printf '%s' "${value:-$default}"
}

# slot_summary NAME - startup assignment of one text slot (LIGHT, STANDARD or
# DELIBERATE): "model/effort", "unassigned", or "incomplete" when only part of the
# slot's lines is set, which the engine refuses at startup. With the second runtime the
# overlay empties the lines, which name models of the first.
slot_summary() {
    local model effort alternatives
    if [ "$RUNTIME" = claude ]; then printf 'unassigned'; return 0; fi
    model="$(config_value "ENGINE_INFERENCE_SLOTS_${1}_MODEL" "")"
    effort="$(config_value "ENGINE_INFERENCE_SLOTS_${1}_EFFORT" "")"
    alternatives="$(config_value "ENGINE_INFERENCE_SLOTS_${1}_ALTERNATIVES" "")"
    if [ -n "$model" ] && [ -n "$effort" ]; then
        printf '%s/%s' "$model" "$effort"
    elif [ -z "$model$effort$alternatives" ]; then
        printf 'unassigned'
    else
        printf 'incomplete'
    fi
}

# tail_one - print only the last line of stdin (tail is not in the host-command
# allowlist, so use sed).
tail_one() { sed -n '$p'; }

# compose ARGS... - run Compose for this installation. COMPOSE_PROJECT_NAME is
# exported by use_identity so every call targets exactly one project and never
# another installation's services or volumes.
compose() { docker compose --file compose.yaml "${COMPOSE_SELECTION[@]}" "$@"; }

# redact_stream - filter stdin to stdout, masking credential-shaped text and the
# exact values of the database password and every stored API key. Defence in depth:
# services should not log secrets, but diagnostics shown to the owner must never
# be the place they leak.
redact_stream() {
    local secret line file
    local -a secrets=()
    for file in "$SECRET_FILE" "$CLAUDE_KEY_DIR/api-key" "$(config_value GATEWAY_KEYS_DIR "$GATEWAY_KEY_DIR")"/*; do
        [ -f "$file" ] || continue
        # Builtin read: the value never appears in a process argument list.
        secret="$(<"$file")" || secret=""
        # A shorter value would mask ordinary text; no password or key is that short.
        if [ "${#secret}" -ge 8 ]; then secrets+=("$secret"); fi
    done
    # GNU sed (Git Bash, Linux): case-insensitive key=value, bearer tokens,
    # signed tokens and common API-key prefixes.
    sed -E \
        -e 's/Bearer +[A-Za-z0-9._~+\/=-]+/Bearer [redacted]/Ig' \
        -e 's/(password|passwd|secret|token|api[_-]?key|authorization)([=:"'"'"' ]+)[^ ,"'"'"'&]+/\1\2[redacted]/Ig' \
        -e 's/eyJ[A-Za-z0-9_-]{10,}(\.[A-Za-z0-9_-]+){0,2}/[redacted]/g' \
        -e 's/sk-[A-Za-z0-9_-]{16,}/[redacted]/g' |
        while IFS= read -r line || [ -n "$line" ]; do
            # Literal (quoted) replacement of the exact values, which an
            # owner-provisioned secret might make unrecognizable to the patterns.
            for secret in "${secrets[@]}"; do line="${line//"$secret"/[redacted]}"; done
            printf '%s\n' "$line"
        done
}

# on_interrupt - Ctrl+C / termination handler for long operations. Completed
# steps are reused by the next run, so the only duty is a clear message.
on_interrupt() {
    printf '\nstart.sh: interrupted. Nothing was reset; rerun ./start.sh to continue (completed steps are reused).\n' >&2
    exit 130
}

# Sign-in bookkeeping shared with the interrupt handler.
LOGIN_CONTAINER=""
LOGIN_RESTORE=0

# restore_runtime - restart the runtime service when --login paused it, then
# clear the flag so the work is done once. Returns the restart status.
restore_runtime() {
    [ "$LOGIN_RESTORE" -eq 1 ] || return 0
    LOGIN_RESTORE=0
    compose up --detach --no-build --wait --wait-timeout 120 "$RUNTIME" >/dev/null 2>&1
}

# on_login_interrupt - Ctrl+C / termination during --login: remove the one-off
# sign-in container (it is ours; the account volume is untouched), put the
# runtime service back as it was, and leave with the interrupt status.
on_login_interrupt() {
    printf '
start.sh: sign-in interrupted. Nothing was reset; rerun ./start.sh --login to try again.
' >&2
    [ -z "$LOGIN_CONTAINER" ] || docker rm --force "$LOGIN_CONTAINER" >/dev/null 2>&1 || true
    restore_runtime || true
    exit 130
}

# --- Host prerequisites --------------------------------------------------------

# require_utilities - fail when a utility used by this script is missing, naming
# it. Only the allowlisted utilities are required (ADR 0009).
require_utilities() {
    local tool
    for tool in cat chmod dirname grep mkdir od sed tr uname; do
        command -v "$tool" >/dev/null 2>&1 || die "required host utility '$tool' was not found on PATH."
    done
}

# check_docker - verify CLI, daemon (Linux containers), Engine, Compose and
# Buildx floors. Prints one summary line on success; exits with an actionable
# message otherwise. Never installs software, switches contexts or elevates.
check_docker() {
    command -v docker >/dev/null 2>&1 ||
        die "the 'docker' CLI was not found. Install Docker Desktop (Windows/macOS) or Docker Engine (Linux), then rerun."
    local context info engine_os engine_version compose_version
    context="$(docker context show 2>/dev/null || true)"
    # One call returns both values; a failure means the daemon is not reachable.
    if ! info="$(docker info --format '{{.OSType}} {{.ServerVersion}}' 2>/dev/null)"; then
        die "the Docker daemon is not reachable (context '${context:-unknown}'). Start Docker Desktop or the Docker service and rerun. The launcher does not change Docker contexts."
    fi
    engine_os="${info%% *}"
    engine_version="${info#* }"
    [ "$engine_os" = "linux" ] ||
        die "the Docker daemon runs '$engine_os' containers; switch Docker Desktop to Linux containers (WSL 2 backend) and rerun."
    version_ge "$engine_version" "$MIN_ENGINE_VERSION" ||
        die "Docker Engine $engine_version is older than the required $MIN_ENGINE_VERSION. Update Docker."
    compose_version="$(docker compose version --short 2>/dev/null || true)"
    [ -n "$compose_version" ] ||
        die "the Docker Compose plugin (5.0 or later) was not found. The legacy 'docker-compose' command is not supported."
    version_ge "$compose_version" "$MIN_COMPOSE_VERSION" ||
        die "Docker Compose $compose_version is older than the required $MIN_COMPOSE_VERSION. Update Docker."
    docker buildx version >/dev/null 2>&1 ||
        die "the Docker Buildx plugin was not found; Compose 5 builds through it. Install or update Docker."
    DOCKER_SUMMARY="context '${context:-unknown}', Engine $engine_version (linux), Compose ${compose_version#v}, Buildx present"
}

# --- Configuration -------------------------------------------------------------

# resolve_config - read and validate the effective settings used by the launcher
# (APP_PORT, the secret file location and the narration runtime). Exits on invalid
# values. Only paths and labels are handled here; no secret value is read.
resolve_config() {
    APP_PORT_VALUE="$(config_value APP_PORT 8080)"
    case "$APP_PORT_VALUE" in
        '' | *[!0-9]*) die "APP_PORT '$APP_PORT_VALUE' is not a number; set a port from 1 to 65535 in .env." ;;
    esac
    if [ "$((10#$APP_PORT_VALUE))" -lt 1 ] || [ "$((10#$APP_PORT_VALUE))" -gt 65535 ]; then
        die "APP_PORT $APP_PORT_VALUE is outside 1-65535."
    fi
    SECRET_FILE="$(config_value POSTGRES_PASSWORD_FILE "$DEFAULT_SECRET_FILE")"
    # Compose needs a path docker.exe understands. An absolute MSYS path such as
    # /c/Users/... is converted to mixed form; relative paths resolve from here.
    case "$SECRET_FILE" in
        /*)
            if command -v cygpath >/dev/null 2>&1; then
                export POSTGRES_PASSWORD_FILE
                POSTGRES_PASSWORD_FILE="$(cygpath -m "$SECRET_FILE")"
            fi
            ;;
    esac
    resolve_runtime
}

# resolve_runtime - set RUNTIME and CLAUDE_AUTH from the settings (ADR 0020). Exits on any value the
# engine would refuse; the billing is checked only where it is used.
resolve_runtime() {
    RUNTIME="$(config_value NARRATION_RUNTIME codex)"
    case "$RUNTIME" in
        codex | claude) ;;
        *) die "NARRATION_RUNTIME must be codex or claude; ./start.sh --runtime with one of them corrects it in .env." ;;
    esac
    CLAUDE_AUTH="$(config_value CLAUDE_AUTH_MODE subscription)"
    [ "$RUNTIME" = claude ] || return 0
    case "$CLAUDE_AUTH" in
        subscription | api-key) ;;
        *) die "CLAUDE_AUTH_MODE must be subscription or api-key; ./start.sh --runtime claude with --subscription or --api-key corrects it in .env." ;;
    esac
}

# select_runtime - add what the second runtime needs to every later Compose call; nothing for the first,
# so its calls are compose.yaml alone. Call it before the options that add their own overlays. The key
# reaches the container only with API-key billing.
select_runtime() {
    [ "$RUNTIME" = claude ] || return 0
    [ -f "$CLAUDE_OVERLAY" ] || die "$CLAUDE_OVERLAY is missing; the claude runtime needs the file from the checkout."
    if [ "$CLAUDE_AUTH" = api-key ]; then
        export CLAUDE_KEYS_DIR="./$CLAUDE_KEY_DIR"
    else
        export CLAUDE_KEYS_DIR="./$CLAUDE_NO_KEY_DIR"
    fi
    COMPOSE_SELECTION+=(--file "$CLAUDE_OVERLAY" --profile claude)
}

# report_runtime - name the selected runtime, and the billing of the second one.
report_runtime() {
    if [ "$RUNTIME" = claude ]; then
        info "narration runtime: claude (experimental, $CLAUDE_AUTH)"
    else
        info "narration runtime: codex"
    fi
}

# claude_acknowledgement AUTH - print the line that records an accepted notice for one kind of billing.
claude_acknowledgement() { printf 'notice=%s mode=%s' "$CLAUDE_NOTICE_VERSION" "$1"; }

# claude_is_acknowledged AUTH - succeed when the owner accepted the current notice for this billing.
claude_is_acknowledged() {
    [ -f "$CLAUDE_ACK_FILE" ] && [ "$(head -n 1 "$CLAUDE_ACK_FILE" | tr -d '\r')" = "$(claude_acknowledgement "$1")" ]
}

# claude_problem - print why the selected second runtime may not start yet; nothing when it may, or when
# the first one is selected. A setting written by hand must not skip the notice.
claude_problem() {
    [ "$RUNTIME" = claude ] || return 0
    if ! claude_is_acknowledged "$CLAUDE_AUTH"; then
        printf 'you have not accepted its notice for %s billing' "$CLAUDE_AUTH"
    elif [ "$CLAUDE_AUTH" = api-key ] && [ ! -s "$CLAUDE_KEY_DIR/api-key" ]; then
        printf 'no API key is stored for it'
    fi
}

# require_claude_ready - fail when the selected second runtime may not start yet; otherwise make the
# directories it mounts. Nothing happens while the first runtime is selected.
require_claude_ready() {
    [ "$RUNTIME" = claude ] || return 0
    local problem
    problem="$(claude_problem)"
    [ -z "$problem" ] ||
        die "the claude runtime cannot start: $problem. Run ./start.sh --runtime claude, or ./start.sh --runtime codex to go back."
    create_claude_directories
}

# create_claude_directories - make the two directories, one of which the second runtime mounts. Its
# container reads them as another user, hence the modes; .local/secrets keeps other accounts out.
create_claude_directories() {
    (umask 077 && mkdir -p -- "$SECRET_DIR") || die "could not create $SECRET_DIR."
    (umask 022 && mkdir -p -- "$CLAUDE_KEY_DIR" "$CLAUDE_NO_KEY_DIR") || die "could not create the directories of the claude runtime."
    chmod 700 -- "$SECRET_DIR" 2>/dev/null || true
    chmod 755 -- "$CLAUDE_KEY_DIR" "$CLAUDE_NO_KEY_DIR" 2>/dev/null || true
}

# load_identity - set PROJECT from the stored installation id without creating
# anything. Returns 1 when no id exists yet; dies when the file is malformed
# (regenerating would orphan the existing volumes).
load_identity() {
    [ -f "$ID_FILE" ] || return 1
    local id
    id="$(head -n 1 "$ID_FILE" | tr -d '\r')"
    case "$id" in
        '' | *[!0-9a-f]*) die "$ID_FILE is malformed. Restore it from backup; do not delete it, because it names this installation's Docker volumes." ;;
    esac
    [ "${#id}" -eq 12 ] || die "$ID_FILE is malformed (expected 12 lowercase hex characters)."
    PROJECT="rpg-engine-$id"
    export COMPOSE_PROJECT_NAME="$PROJECT"
}

# ensure_identity - create the stable per-checkout installation id when missing.
# The id makes the Compose project name unique to this checkout, so two clones
# cannot silently share containers, networks or volumes, while repeated launches
# of this checkout always reuse the same project.
ensure_identity() {
    if load_identity; then return 0; fi
    require_random_source
    mkdir -p -- "$STATE_DIR"
    local id
    # 6 random bytes -> 12 hex characters.
    id="$(od -An -N6 -tx1 /dev/urandom | tr -d ' \n')"
    [ "${#id}" -eq 12 ] || die "could not read the operating-system random source for the installation id."
    (umask 077 && printf '%s\n' "$id" >"$ID_FILE")
    load_identity
    info "created installation identity $PROJECT"
}

# load_owner - export ENGINE_HTTP_OWNER_ID from the stored owner UUID without
# creating anything. Returns 1 when no file exists yet; dies when it is malformed,
# because a new owner would not own this installation's adventures (the engine
# also refuses to start for a second owner).
load_owner() {
    [ -f "$OWNER_FILE" ] || return 1
    local owner
    owner="$(head -n 1 "$OWNER_FILE" | tr -d '\r')"
    [[ "$owner" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] ||
        die "$OWNER_FILE is malformed (expected one lowercase UUID). Restore it from backup; do not delete it, because it names the owner of this installation's adventures."
    export ENGINE_HTTP_OWNER_ID="$owner"
}

# ensure_owner - create the owner UUID once (random version 4, private file),
# then export it with the origin derived from APP_PORT, which the engine admits
# as the only browser origin. An existing file is never rewritten.
ensure_owner() {
    if ! load_owner; then
        require_random_source
        mkdir -p -- "$STATE_DIR"
        local hex variant
        hex="$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
        [ "${#hex}" -eq 32 ] || die "could not read the operating-system random source for the owner identity."
        # RFC 9562 version 4: the version nibble is 4 and the variant bits are 10.
        variant="$(printf '%x' $(( (16#${hex:16:1} & 3) | 8 )))"
        (umask 077 && set -C && printf '%s\n' "${hex:0:8}-${hex:8:4}-4${hex:13:3}-${variant}${hex:17:3}-${hex:20:12}" >"$OWNER_FILE") ||
            die "could not create $OWNER_FILE."
        load_owner
        info "created owner identity $OWNER_FILE (the engine provisions this owner and a sample adventure at first start)"
    fi
    export ENGINE_HTTP_ORIGIN="http://127.0.0.1:${APP_PORT_VALUE}"
}

# export_hardware_profile - hand the engine the last hardware profile, on one line, for the advice in
# Settings > Models. The document holds hardware models, sizes and versions only. Without one, or with
# one far larger than this script writes, the engine gets an empty value, which means no profile.
export_hardware_profile() {
    local document=""
    if [ -f "$HARDWARE_PROFILE" ]; then
        document="$(tr -d '\r\n' <"$HARDWARE_PROFILE")" || document=""
    fi
    if [ "${#document}" -gt "$MAX_PROFILE_LENGTH" ]; then
        warn "$HARDWARE_PROFILE is too large to be a hardware profile; run ./start.sh --models profile again."
        document=""
    fi
    export ENGINE_INFERENCE_HARDWARE_PROFILE="$document"
}

# require_random_source - fail with provisioning guidance when the OS
# cryptographic random device is unavailable. Passwords are never derived from
# anything weaker (no $RANDOM, timestamps or fixed values).
require_random_source() {
    [ -r /dev/urandom ] ||
        die "no operating-system random source (/dev/urandom). Provision $DEFAULT_SECRET_FILE yourself with a long random password, restricted to your account, and rerun."
}

# ensure_env_file - create the ignored .env from the sanitized example when it
# does not exist. An existing file is left alone; only --runtime changes its own two
# lines there. The copy contains no credentials; the database password lives in a
# separate private file.
ensure_env_file() {
    [ -f .env ] && return 0
    [ -f .env.example ] || die ".env.example is missing from the checkout; restore it from version control."
    (umask 077 && cat .env.example >.env)
    info "created .env from .env.example (edit it to change APP_PORT; no secrets belong there)"
}

# ensure_secret - guarantee the database password file exists and is usable.
# * Existing non-empty file: left byte-for-byte untouched.
# * Missing file with an existing database volume: refuse. PostgreSQL applies the
#   password only when the cluster is created, so a new random value would lock
#   the owner out of existing campaigns.
# * Otherwise: create a 256-bit random hex password from /dev/urandom with a
#   private directory (0700) and file (0600) and no trailing newline.
# The value is never printed.
ensure_secret() {
    if [ -f "$SECRET_FILE" ]; then
        [ -s "$SECRET_FILE" ] ||
            die "$SECRET_FILE is empty. Refusing to use it; if this is a brand-new installation delete the empty file and rerun, otherwise restore the original password."
        return 0
    fi
    # A volume of this project proves a cluster may already hold the old password.
    if docker volume inspect "${PROJECT}_database" >/dev/null 2>&1; then
        die "$SECRET_FILE is missing but the database volume '${PROJECT}_database' exists. A new password would not match it. Restore the original password file (or POSTGRES_PASSWORD_FILE); no data was changed."
    fi
    require_random_source
    local dir value
    dir="$(dirname -- "$SECRET_FILE")"
    (umask 077 && mkdir -p -- "$dir")
    # Also restrict the default directory explicitly (umask does not apply on
    # every filesystem); best effort for owner-chosen locations.
    chmod 700 -- "$dir" 2>/dev/null || true
    value="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
    [ "${#value}" -eq 64 ] || die "could not read the operating-system random source for the database password."
    # `set -C` (noclobber) makes the redirection fail rather than overwrite a
    # file that appeared concurrently.
    (umask 077 && set -C && printf '%s' "$value" >"$SECRET_FILE") ||
        die "could not create $SECRET_FILE."
    chmod 600 -- "$SECRET_FILE" 2>/dev/null || true
    value=""
    info "created database password file $SECRET_FILE (random, owner-only; value not shown)"
}

# port_is_busy PORT - succeed when something accepts connections on loopback.
# Uses Bash's /dev/tcp; a refused connection returns immediately.
port_is_busy() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null
}

# service_running SERVICE - succeed when SERVICE has a running container in this
# project.
service_running() {
    local ids
    ids="$(compose ps --status running --quiet "$1" 2>/dev/null || true)"
    [ -n "$ids" ]
}

# check_port - fail when the engine's loopback port is taken by something other
# than this installation's own engine (a repeated launch is not a conflict).
check_port() {
    if service_running engine; then return 0; fi
    if port_is_busy "$APP_PORT_VALUE"; then
        die "port $APP_PORT_VALUE on 127.0.0.1 is already in use. Stop the other program or set another APP_PORT in .env."
    fi
}

# --- Diagnostics and health ------------------------------------------------------

# service_table - one line per service: name, state and health. Plain rows are
# used instead of Compose's table format, whose empty Health header renders as
# "<no value>".
service_table() {
    compose ps --all --format '{{.Service}}: {{.State}} {{.Health}}'
}

# diagnostics - bounded, redacted evidence after a failed start. Never prints
# unredacted logs or environment.
diagnostics() {
    echo "--- service state ---" >&2
    service_table 2>&1 | redact_stream >&2 || true
    echo "--- last $DIAG_TAIL log lines per service (redacted) ---" >&2
    compose logs --no-color --tail "$DIAG_TAIL" 2>&1 | redact_stream >&2 || true
}

# engine_http_code PATH - HTTP status of an engine path, requested from inside
# the engine container (its curl, loopback). This needs no host HTTP client and
# works even when the published port differs. Prints "000" when unreachable.
engine_http_code() {
    local code
    code="$(compose exec -T engine curl --silent --output /dev/null --write-out '%{http_code}' --max-time 3 "http://127.0.0.1:8080$1" 2>/dev/null)" || code=""
    printf '%s' "${code:-000}"
}

# wait_ready - poll the readiness group (database + migrated schema) until it
# reports 200 or READY_TIMEOUT expires. Container health alone is not enough.
wait_ready() {
    local waited=0 code
    while [ "$waited" -lt "$READY_TIMEOUT" ]; do
        code="$(engine_http_code /actuator/health/readiness)"
        if [ "$code" = "200" ]; then return 0; fi
        sleep 2
        waited=$((waited + 2))
    done
    return 1
}

# runtime_signin_state - print "signed-in", "signed-out", "unsupported" or "unknown", or
# "api-key" for the second runtime with a key, using the selected runtime's own status
# command inside its running container. Only the classification leaves this function:
# account files are never read here and the command's text is not echoed (it could name
# an account).
runtime_signin_state() {
    local output
    if ! service_running "$RUNTIME"; then printf 'unknown'; return 0; fi
    if [ "$RUNTIME" = claude ]; then
        output="$(compose exec -T claude python -I -B /opt/claude-runtime/runtime_server.py signin-state 2>/dev/null | tr -d '\r')" || output=""
        case "$output" in
            signed-in | signed-out | unsupported | api-key) printf '%s' "$output" ;;
            *) printf 'unknown' ;;
        esac
        return 0
    fi
    if output="$(compose exec -T codex /usr/local/bin/codex "${LOGIN_ARGS[@]}" login status 2>&1)"; then
        case "$output" in
            *ChatGPT*) printf 'signed-in' ;;
            *) printf 'unsupported' ;; # e.g. API-key sign-in: not an accepted method
        esac
    else
        case "$output" in
            *"Not logged in"*) printf 'signed-out' ;;
            *) printf 'unknown' ;;
        esac
    fi
}

# report_gameplay - print the gameplay line and the account state; returns 0
# only when the gameplay group reports ready. Gameplay readiness never starts an
# inference request.
report_gameplay() {
    local code state
    code="$(engine_http_code /actuator/health/gameplay)"
    state="$(runtime_signin_state)"
    case "$state" in
        signed-in) info "runtime account: signed in" ;;
        api-key) info "runtime account: API key present (billed per token; not verified)" ;;
        signed-out)
            info "runtime account: NOT signed in. Run ./start.sh --login to sign in."
            if [ "$RUNTIME" = codex ]; then
                info "device-code login must be enabled in your account security settings: $AUTH_DOC_URL"
            fi
            ;;
        unsupported) info "runtime account: signed in with an unsupported method; run ./start.sh --login to use the supported account flow." ;;
        *) info "runtime account: state unknown (runtime not running or not answering)." ;;
    esac
    if [ "$code" = "200" ]; then
        info "gameplay: ready"
        return 0
    fi
    info "gameplay: NOT ready (health group answered $code). Saved data stays available; narration may be unavailable."
    case "$RUNTIME $state" in
        'codex signed-in')
            info "the account is signed in: check that every text slot has a model in Settings > Models (or in .env), then allow the runtime a few seconds."
            ;;
        'claude signed-in' | 'claude api-key')
            info "check that every text slot is assigned to claude in Settings > Models, then allow the runtime a few seconds."
            ;;
    esac
    return 1
}

# report_text_slots - print which model each text slot has at startup (names only).
# The slot lines of an existing .env are never rewritten, so an installation older than
# them is told how to assign its slots.
report_text_slots() {
    local light standard deliberate
    light="$(slot_summary LIGHT)"
    standard="$(slot_summary STANDARD)"
    deliberate="$(slot_summary DELIBERATE)"
    info "text slots at startup: light=$light, standard=$standard, deliberate=$deliberate (Settings > Models overrides them)"
    case " $light $standard $deliberate " in
        ' unassigned unassigned unassigned ')
            if [ "$RUNTIME" = claude ]; then
                info "the slot lines of .env name models of codex and are not used: assign each text slot to claude in Settings > Models"
            else
                info "no text slot is assigned at startup: assign them in Settings > Models, or copy the slot lines of .env.example into .env"
            fi
            ;;
        *' incomplete '*)
            warn "an incomplete text slot stops the engine at startup: in .env, set both its MODEL and EFFORT lines, or empty its three lines."
            ;;
    esac
}

# whole_mib NAME DEFAULT - an effective setting that must be a whole number of MiB. Fails with
# the setting's name and never its value. Seven digits are far above any card.
whole_mib() {
    local value
    value="$(config_value "$1" "$2")"
    case "$value" in '' | *[!0-9]*) die "$1 must be a whole number of MiB; correct it in .env." ;; esac
    [ "${#value}" -le 7 ] || die "$1 is out of range; correct it in .env."
    printf '%s' "$((10#$value))"
}

# resolve_image_budget - export the GPU budget the engine may use: the owner's, else the first
# card's total less the desktop's share. Fails on a card where the engine's admission rule (free
# memory covers the demand, the headroom and the extra) could never admit an image, because every
# image would then wait and fall back without a visible reason.
resolve_image_budget() {
    local demand headroom extra needed budget tool total
    demand="$(whole_mib ENGINE_INFERENCE_ADMISSION_IMAGE_GPU_DEMAND_MIB "$IMAGE_DEMAND_MIB")"
    headroom="$(whole_mib ENGINE_INFERENCE_ADMISSION_HEADROOM_MIB "$GPU_HEADROOM_MIB")"
    extra="$(whole_mib ENGINE_INFERENCE_ADMISSION_UNMEASURED_EXTRA_HEADROOM_MIB "$UNMEASURED_EXTRA_MIB")"
    if [ -n "$(config_value ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB "")" ]; then
        budget="$(whole_mib ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB "")"
    else
        tool="$(gpu_tool)" ||
            die "--with-images needs an NVIDIA GPU, and its driver tool (nvidia-smi) was not found. A plain ./start.sh plays with catalog art."
        total="$("$tool" --query-gpu=memory.total --format=csv,noheader,nounits 2>/dev/null | sed -n '1p' | tr -d ' \r' || true)"
        case "$total" in
            '' | *[!0-9]*) die "the NVIDIA driver tool did not report the GPU memory; set ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB in .env." ;;
        esac
        budget=$((total - DESKTOP_RESERVE_MIB))
    fi
    needed=$((demand + headroom + extra))
    [ "$budget" -ge "$needed" ] ||
        die "a local image needs $needed MiB of free GPU memory by calculation, and this installation may use $budget MiB. A plain ./start.sh plays with catalog art (docs/34, section 10)."
    export ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB="$budget"
}

# warn_about_images - name what would make every image fall back to catalog art. Only warns,
# because the game is playable either way. Requires MODELS_DIR from resolve_models_dir.
warn_about_images() {
    local memory
    if ! compgen -G "$MODELS_DIR/*.safetensors" >/dev/null; then
        warn "no image checkpoint is installed in $MODELS_DIR, so the game keeps its catalog art. Download one in Settings > Models, or with ./start.sh --models fetch anima-aesthetic-v1.1 (its license allows only non-commercial use of the model)."
    fi
    memory="$(docker info --format '{{.MemTotal}}' 2>/dev/null || true)"
    case "$memory" in
        '' | *[!0-9]*) ;;
        *)
            memory=$((memory / MIB))
            if [ "$memory" -lt "$IMAGE_CONTAINER_MEMORY_MIB" ]; then
                warn "containers have $memory MiB of memory; loading an image checkpoint of about 6.6 GiB may exhaust it. On Windows raise memory= in .wslconfig (docs/34, section 10); this script never changes it."
            fi
            ;;
    esac
}

# report_image_gpu - say whether the started image worker can read the GPU memory. The engine
# admits no image without that reading.
report_image_gpu() {
    local free
    free="$(compose exec -T image-worker python -I -B /opt/image-worker/image_worker.py --gpu-memory 2>/dev/null)" || free=""
    case "$free" in
        '' | *[!0-9]*) warn "the image worker cannot read the GPU memory, so the game keeps its catalog art. Test the card with ./start.sh --models profile --gpu-check." ;;
        *) info "image worker: $free MiB of GPU memory free now" ;;
    esac
}

# --- Commands --------------------------------------------------------------------

# cmd_start [MODELS] [IMAGES] [API] - the default command: validate, initialize, build, start, wait.
# Idempotent: every step reuses existing state and a second run only confirms it.
# A 1 for MODELS, IMAGES or API selects that optional service and the overlay that gives the
# engine its settings. With none, the Compose selection is compose.yaml's own, so nothing of the
# optional services is pulled, built, created or started.
cmd_start() {
    local with_models="${1:-0}" with_images="${2:-0}" with_api="${3:-0}"
    trap on_interrupt INT TERM
    require_utilities
    check_docker
    info "docker: $DOCKER_SUMMARY"
    resolve_config
    ensure_identity
    ensure_env_file
    # .env may have just been created; re-read settings from it.
    resolve_config
    report_runtime
    require_claude_ready
    ensure_secret
    ensure_owner
    export_hardware_profile
    # Selected before the first Compose call, so every call of this start sees the same project.
    select_runtime
    if [ "$with_models" -eq 1 ]; then
        [ -f "$MODELS_OVERLAY" ] || die "$MODELS_OVERLAY is missing; --with-models needs the file from the checkout."
        # The model directory must exist; an empty one starts a server that lists nothing.
        resolve_models_dir
        COMPOSE_SELECTION+=(--file "$MODELS_OVERLAY" --profile models)
        info "local model server selected: the engine will use http://models:8080 (no model is loaded until a task needs one)"
    fi
    if [ "$with_images" -eq 1 ]; then
        [ -f "$IMAGES_OVERLAY" ] || die "$IMAGES_OVERLAY is missing; --with-images needs the file from the checkout."
        resolve_image_budget
        resolve_models_dir
        COMPOSE_SELECTION+=(--file "$IMAGES_OVERLAY" --profile images)
        info "local image worker selected: the engine may use $ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB MiB of GPU memory (sizes are calculated, not measured). Its first build downloads several GB."
        warn_about_images
    fi
    if [ "$with_api" -eq 1 ]; then
        [ -f "$GATEWAY_OVERLAY" ] || die "$GATEWAY_OVERLAY is missing; --with-api needs the file from the checkout."
        resolve_gateway_files
        COMPOSE_SELECTION+=(--file "$GATEWAY_OVERLAY" --profile gateway)
        info "hosted services selected: a slot uses one only after you assign it in Settings > Models, and the provider bills each request"
        list_destinations
    fi
    check_port
    report_text_slots
    info "building images (cached layers are reused; the first build downloads dependencies and can take several minutes)"
    compose build || die "the image build failed; see the build output above. Rerunning reuses cached layers."
    info "starting services"
    stop_other_runtime
    if ! compose up --detach --no-build --wait --wait-timeout "$WAIT_TIMEOUT"; then
        diagnostics
        if [ "$RUNTIME" = claude ]; then
            info "./start.sh --logs claude shows whether the claude runtime refused to start, and why. ./start.sh --runtime codex goes back."
        fi
        if [ "$with_models" -eq 1 ]; then
            info "the model server needs an NVIDIA GPU visible to containers: ./start.sh --models profile --gpu-check tests it. A plain ./start.sh starts without the model server."
        fi
        if [ "$with_images" -eq 1 ]; then
            info "the image worker needs an NVIDIA GPU visible to containers: ./start.sh --models profile --gpu-check tests it, and ./start.sh --logs image-worker shows its own log. A plain ./start.sh starts without it."
        fi
        if [ "$with_api" -eq 1 ]; then
            info "./start.sh --logs gateway shows whether the gateway refused its files. A plain ./start.sh starts without it."
        fi
        die "services did not become healthy. Run ./start.sh --logs for more detail; rerun ./start.sh to retry (data is preserved)."
    fi
    info "waiting for storage readiness (database connection and migrated schema)"
    if ! wait_ready; then
        diagnostics
        die "the engine did not report storage readiness within ${READY_TIMEOUT}s. Rerun ./start.sh after checking ./start.sh --logs."
    fi
    info "storage: ready"
    if [ "$with_images" -eq 1 ]; then report_image_gpu; fi
    local gameplay=0
    report_gameplay || gameplay=1
    info "open http://127.0.0.1:${APP_PORT_VALUE}"
    info "commands: ./start.sh --status | --logs | --stop"
    if [ "$gameplay" -ne 0 ]; then
        info "started with gameplay incomplete (see above); this is not a startup failure."
    fi
}

# cmd_start_with OPTION... - the start with optional local services. Each option may be given
# once, in any order; anything else is a usage error that changes nothing.
cmd_start_with() {
    local models=0 images=0 api=0 option
    for option in "$@"; do
        case "$option" in
            --with-models) models=$((models + 1)) ;;
            --with-images) images=$((images + 1)) ;;
            --with-api) api=$((api + 1)) ;;
            *) usage >&2; exit 2 ;;
        esac
    done
    if [ "$models" -gt 1 ] || [ "$images" -gt 1 ] || [ "$api" -gt 1 ]; then usage >&2; exit 2; fi
    cmd_start "$models" "$images" "$api"
}

# cmd_check - read-only inspection of prerequisites and configuration. Reports
# what a normal start would create; creates nothing and touches no container.
cmd_check() {
    local failed=0
    require_utilities
    info "bash: ${BASH_VERSION}"
    check_docker
    info "docker: $DOCKER_SUMMARY"
    info "required: Engine >= $MIN_ENGINE_VERSION, Compose >= $MIN_COMPOSE_VERSION, Buildx present, Linux containers"
    info "verified matrix: $VERIFIED_MATRIX"
    resolve_config
    info "APP_PORT: $APP_PORT_VALUE (bound to 127.0.0.1 only)"
    if [ -f .env ]; then info ".env: present"; else info ".env: missing (a normal start copies .env.example)"; fi
    if load_identity; then info "installation: $PROJECT"; else info "installation: not initialized (a normal start creates $ID_FILE)"; fi
    if load_owner; then info "owner identity: present"; else info "owner identity: missing (a normal start creates $OWNER_FILE)"; fi
    if [ -f "$SECRET_FILE" ]; then
        if [ -s "$SECRET_FILE" ]; then info "database password file: present"; else warn "database password file is empty: $SECRET_FILE"; failed=1; fi
    else
        if [ -n "$PROJECT" ] && docker volume inspect "${PROJECT}_database" >/dev/null 2>&1; then
            # A fresh password would not match the existing cluster: report it
            # now instead of letting the start fail.
            warn "database password file is missing but the database volume exists; restore the original file (a start would refuse to generate a new one)"
            failed=1
        else
            info "database password file: missing (a normal start generates a random one)"
        fi
        [ -r /dev/urandom ] || { warn "no /dev/urandom: provision $SECRET_FILE manually"; failed=1; }
    fi
    report_gateway_files
    report_runtime
    local problem
    problem="$(claude_problem)"
    if [ -n "$problem" ]; then warn "the claude runtime cannot start: $problem (run ./start.sh --runtime claude)"; failed=1; fi
    select_runtime
    if [ -n "$PROJECT" ] && service_running engine; then
        info "port $APP_PORT_VALUE: in use by this installation's engine"
    elif port_is_busy "$APP_PORT_VALUE"; then
        warn "port $APP_PORT_VALUE on 127.0.0.1 is in use by another program"
        failed=1
    else
        info "port $APP_PORT_VALUE: free"
    fi
    # Syntax-level validation of the Compose model; needs no secret content.
    if compose config --quiet >/dev/null 2>&1; then info "compose.yaml: valid"; else warn "compose.yaml did not validate (run 'docker compose config' for details)"; failed=1; fi
    if [ "$failed" -ne 0 ]; then die "check found problems (see warnings above)."; fi
    info "check passed"
}

# cmd_status - report service state, storage readiness and gameplay readiness.
# Read-only. Exit 0 fully ready, 1 not running/unhealthy, 3 storage ready only.
cmd_status() {
    require_utilities
    check_docker
    resolve_config
    if ! load_identity; then
        info "not installed: run ./start.sh first."
        exit 1
    fi
    info "installation: $PROJECT"
    report_runtime
    select_runtime
    service_table || true
    if ! service_running engine; then
        info "engine is not running. Run ./start.sh to start."
        exit 1
    fi
    local code
    code="$(engine_http_code /actuator/health/readiness)"
    if [ "$code" != "200" ]; then
        info "storage: NOT ready (readiness group answered $code). See ./start.sh --logs."
        exit 1
    fi
    info "storage: ready"
    info "url: http://127.0.0.1:${APP_PORT_VALUE}"
    if report_gameplay; then exit 0; fi
    exit 3
}

# cmd_logs [SERVICE] [--no-follow] - bounded, redacted service logs. Follows by
# default; Ctrl+C ends the view and leaves the services running.
cmd_logs() {
    local service="" follow=1 arg
    for arg in "$@"; do
        case "$arg" in
            --no-follow) follow=0 ;;
            engine | postgres | codex) service="$arg" ;;
            # Compose knows an optional service only while its profile is selected.
            claude) service="$arg"; COMPOSE_SELECTION=(--profile claude) ;;
            models) service="$arg"; COMPOSE_SELECTION=(--profile models) ;;
            image-worker) service="$arg"; COMPOSE_SELECTION=(--profile images) ;;
            # In both local profiles; either one makes it known.
            models-download) service="$arg"; COMPOSE_SELECTION=(--profile models) ;;
            gateway) service="$arg"; COMPOSE_SELECTION=(--profile gateway) ;;
            *) echo "start.sh: unknown logs argument '$arg'" >&2; usage >&2; exit 2 ;;
        esac
    done
    require_utilities
    check_docker
    resolve_config
    load_identity || die "not installed: run ./start.sh first."
    [ -n "$service" ] || select_runtime
    local -a args=(logs --no-color --tail "$LOG_TAIL")
    [ "$follow" -eq 1 ] && args+=(--follow)
    [ -n "$service" ] && args+=("$service")
    # 130/141 are the normal results of Ctrl+C or a closed reader.
    local status=0
    compose "${args[@]}" 2>&1 | redact_stream || status=$?
    case "$status" in 0 | 130 | 141) return 0 ;; *) return "$status" ;; esac
}

# cmd_stop - stop this installation without data loss. `down` (never with -v)
# removes containers and networks but keeps every named volume; Compose stops the
# engine first (it depends on the others) within each service's grace period.
cmd_stop() {
    require_utilities
    check_docker
    resolve_config
    if ! load_identity; then
        info "nothing to stop: not installed."
        return 0
    fi
    info "stopping $PROJECT (volumes are preserved)"
    # The profiles are named so a selected second runtime, model server, image worker, model download
    # and gateway stop too. Left running, the runtime and the gateway would keep their credentials and
    # their egress network, the model server and the image worker their GPU memory, and each would
    # block removal of the network it shares.
    compose --profile claude --profile models --profile images --profile gateway down --timeout 35 || die "stopping failed; run 'docker compose -p $PROJECT ps' to inspect. Data is not affected."
    info "stopped. Run ./start.sh to start again; campaigns and the runtime account are kept."
}

# cmd_login - sign in the selected isolated runtime. The second one has its own flow
# (login_claude); the rest is the first one's supported ChatGPT device-code flow, which
# stores state only in this project's runtime account volume.
# Safety: the runtime service is stopped first so only one process uses the
# account volume, then restarted if it was running. Credentials are written by
# the runtime inside its volume; this script never reads or copies them.
cmd_login() {
    require_utilities
    check_docker
    resolve_config
    ensure_identity
    ensure_env_file
    resolve_config
    ensure_secret
    if [ "$RUNTIME" = claude ]; then login_claude; return; fi
    info "building the runtime image (cached layers are reused)"
    compose build codex || die "the runtime image build failed; see the output above."
    local was_running=0
    if service_running codex; then
        was_running=1
        LOGIN_RESTORE=1
        info "pausing the runtime service so only one process uses the account volume"
        compose stop --timeout 35 codex || die "could not stop the runtime service."
    fi
    info "device-code sign-in: open the link shown below and enter the one-time code."
    info "if it is rejected, enable device-code login in your account security settings (workspace administrators must allow it): $AUTH_DOC_URL"
    # -T: the device flow only prints a link and polls, and Git Bash terminals
    # cannot hand a TTY to docker.exe. --no-deps: do not start database/engine.
    # A fixed container name lets the interrupt handler remove the one-off
    # container even though the Compose client was the process interrupted.
    LOGIN_CONTAINER="${PROJECT}-codex-login"
    trap on_login_interrupt INT TERM
    local login_status=0
    compose run --rm --no-deps -T --name "$LOGIN_CONTAINER" codex "${LOGIN_ARGS[@]}" login --device-auth || login_status=$?
    if [ "$login_status" -ne 0 ]; then
        restore_runtime
        die "sign-in did not complete (exit $login_status). Enable device-code login in the account security settings and rerun ./start.sh --login: $AUTH_DOC_URL"
    fi
    local verify_output verify_status=0
    verify_output="$(compose run --rm --no-deps -T --name "$LOGIN_CONTAINER" codex "${LOGIN_ARGS[@]}" login status 2>&1)" || verify_status=$?
    if [ "$was_running" -eq 1 ]; then
        info "restarting the runtime service"
        restore_runtime || die "the runtime service did not restart; run ./start.sh."
    fi
    if [ "$verify_status" -ne 0 ] || [[ "$verify_output" != *ChatGPT* ]]; then
        die "sign-in finished but the runtime does not report a signed-in account. Rerun ./start.sh --login."
    fi
    info "runtime account: signed in. Live inference was not exercised."
    info "run ./start.sh to start (or ./start.sh --status to check readiness)."
}

# --- Narration runtime selection (P20.2-E, ADR 0020) ---------------------------
#
# `./start.sh --runtime` changes two lines of .env and restarts a running installation. Exactly one
# runtime runs. The engine notices the change at its next start, records it and opens new AI sessions;
# campaign data and the sign-in of the runtime left behind stay as they are (docs/33 section 4.4).

# login_claude - sign in the second runtime through the unmodified client's own flow, in a one-off
# container of its service. The client stores the credentials in its volume; this script never sees
# them. The caller has read the configuration and made the installation's private files.
login_claude() {
    local was_running=0 status=0 state=""
    local -a terminal=(-T)
    [ "$CLAUDE_AUTH" = subscription ] ||
        die "API-key billing has no sign-in: the runtime uses the key in $CLAUDE_KEY_DIR/api-key. ./start.sh --runtime claude --subscription uses your plan instead."
    require_claude_ready
    select_runtime
    info "building the runtime image (cached layers are reused; the first build downloads the client)"
    compose build claude || die "the runtime image build failed; see the output above."
    if service_running claude; then
        was_running=1
        LOGIN_RESTORE=1
        info "pausing the runtime service so only one process uses the account volume"
        compose stop --timeout 35 claude || die "could not stop the runtime service."
    fi
    info "open the link shown below in your browser and sign in, then paste the code you get here and press Enter."
    # The pasted code needs stdin, which `compose run` keeps attached. It gets a terminal only where one
    # can be handed over: Git Bash cannot give its own to docker.exe.
    if stdin_is_terminal && ! command -v cygpath >/dev/null 2>&1; then terminal=(); fi
    LOGIN_CONTAINER="${PROJECT}-claude-login"
    trap on_login_interrupt INT TERM
    compose run --rm --no-deps "${terminal[@]}" --name "$LOGIN_CONTAINER" claude login || status=$?
    if [ "$status" -eq 0 ]; then
        state="$(compose run --rm --no-deps -T --name "$LOGIN_CONTAINER" claude signin-state 2>/dev/null | tr -d '\r')" || state=""
    fi
    if [ "$was_running" -eq 1 ]; then
        info "restarting the runtime service"
        restore_runtime || warn "the runtime service did not restart; run ./start.sh."
    fi
    if [ "$state" != signed-in ]; then
        info "if the code could not be pasted here, run this in another terminal (on Windows: PowerShell), in this directory, and then ./start.sh:"
        info "  docker compose --project-name $PROJECT --file compose.yaml --file $CLAUDE_OVERLAY --profile claude run --rm --no-deps claude login"
        die "sign-in did not complete (exit $status, state '${state:-not read}')."
    fi
    info "runtime account: signed in. Live inference was not exercised."
    info "run ./start.sh to start (or ./start.sh --status to check readiness)."
}

# stop_other_runtime - stop the runtime that is not selected, right before the start of the other one.
# An installation that never chose the second runtime makes no Docker call here.
stop_other_runtime() {
    local -a selected=("${COMPOSE_SELECTION[@]}")
    if [ "$RUNTIME" = claude ]; then
        COMPOSE_SELECTION=()
        compose rm --stop --force codex >/dev/null 2>&1 ||
            die "could not stop the codex runtime; run ./start.sh --stop, then ./start.sh."
        COMPOSE_SELECTION=("${selected[@]}")
    elif [ -s "$CLAUDE_ACK_FILE" ]; then
        leave_claude
    fi
}

# claude_once COMMAND - run one command of the second runtime's image in a container of its own, after
# stopping the service, so that nothing else uses the account volume. It gets no key. Does nothing,
# and succeeds, when the runtime never ran here. Returns the command's status.
claude_once() {
    local status=0
    local -a selected=("${COMPOSE_SELECTION[@]}")
    docker volume inspect "${PROJECT}_claude_account" >/dev/null 2>&1 || return 0
    create_claude_directories
    COMPOSE_SELECTION=(--profile claude)
    compose rm --stop --force claude >/dev/null 2>&1 ||
        die "could not stop the claude runtime; run ./start.sh --stop, then the command again."
    CLAUDE_AUTH_MODE=subscription CLAUDE_KEYS_DIR="./$CLAUDE_NO_KEY_DIR" compose run --rm --no-deps -T claude "$1" || status=$?
    COMPOSE_SELECTION=("${selected[@]}")
    return "$status"
}

# leave_claude - stop the second runtime and delete the conversations it keeps. Then the accepted notice
# is forgotten, so choosing the runtime again shows it again. The sign-in and a stored key stay. A
# failed deletion only warns; the notice then stays, and with it the next start tries again.
leave_claude() {
    info "stopping the claude runtime and deleting the conversations it keeps"
    if claude_once purge; then
        : >"$CLAUDE_ACK_FILE"
    else
        warn "the conversations of the claude runtime were not all deleted; the next ./start.sh tries again. They stay in the volume ${PROJECT}_claude_account."
    fi
}

# claude_notice AUTH - print what the owner accepts before the first task (docs/33 section 5).
claude_notice() {
    cat <<EOF

Claude Code runtime - EXPERIMENTAL, not a supported mode of this engine yet.

  Client:   the unmodified Claude Code published by Anthropic, in a pinned version that the
            build downloads and verifies.
EOF
    if [ "$1" = api-key ]; then
        cat <<EOF
  Billing:  your own Console API key; every task is billed per token. Set a spending limit in
            the Console. A subscription sign-in stored by this runtime is signed out first.
EOF
    else
        cat <<EOF
  Billing:  your own Claude plan; its limits assume ordinary individual use. Turn off extra
            usage in your account: the engine sees it only after the first billed answer.
EOF
    fi
    cat <<EOF
  Data:     the campaign context of each task is sent to Anthropic. Retention and training
            follow your account settings.
  Terms:    $CLAUDE_TERMS_URL
            You are responsible for checking that your account's terms permit this use.
  Slots:    a text slot assigned to codex stops working until you assign it to claude in
            Settings > Models.

EOF
}

# accept_claude AUTH ACCEPTED - show the notice and require an exact "yes" on a terminal, or ACCEPTED=1.
# An acceptance already recorded for this billing is enough. With API-key billing and no stored key,
# ask for one and leave it in GATEWAY_KEY. Writes nothing; every refusal exits before any change.
accept_claude() {
    local answer=""
    if ! claude_is_acknowledged "$1"; then
        claude_notice "$1"
        if [ "$2" -eq 1 ]; then
            info "notice accepted by --accept-notice"
        else
            stdin_is_terminal ||
                die "no confirmation and no terminal to ask on. After reading the notice above, add --accept-notice. Nothing was changed."
            printf 'start.sh: type yes to use this runtime with %s billing: ' "$1"
            IFS= read -r answer || true
            [ "${answer%$'\r'}" = yes ] || die "the notice was not accepted. Nothing was changed."
        fi
    fi
    if [ "$1" = api-key ] && [ ! -s "$CLAUDE_KEY_DIR/api-key" ]; then
        read_gateway_key "the claude runtime"
        # The runtime reads at most this much, a line end included.
        [ "${#GATEWAY_KEY}" -le 511 ] || die "the key has an impossible length; copy it again. Nothing was changed."
    fi
}

# refuse_exported NAME VALUE - fail when the shell exports another value of a setting, because that one
# would win over the line about to be written.
refuse_exported() {
    case "${!1:-}" in
        '' | "$2") ;;
        *) die "$1 is set in this shell and wins over .env. Unset it and run the command again. Nothing was changed." ;;
    esac
}

# set_env_value NAME VALUE - set one line of .env in place, or add it. The text of every other line stays.
# VALUE is one of this script's own words, so it needs no quoting.
set_env_value() {
    local content
    content="$(<.env)" || die "could not read .env. Nothing was changed."
    if grep -qE "^[[:space:]]*$1=" <<<"$content"; then
        content="$(sed -E "s/^[[:space:]]*$1=.*\$/$1=$2/" <<<"$content")"
    else
        content+=$'\n'"$1=$2"
    fi
    printf '%s\n' "$content" >.env || die "could not write .env; check that its lines are complete."
    [ "$(config_value "$1" "")" = "$2" ] || die ".env does not hold $1=$2 after the change; correct it by hand."
}

# cmd_runtime NAME [--subscription | --api-key] [--accept-notice] - choose the narration runtime, and
# restart a running installation with the same optional services. Nothing changes before the notice and
# the key are accepted. A setting this script refuses elsewhere can be corrected here.
cmd_runtime() {
    local name="${1:-}" mode="" accepted=0 valid=1 option
    local engine=0 models=0 images=0 api=0
    [ "$#" -eq 0 ] || shift
    case "$name" in codex | claude) ;; *) valid=0 ;; esac
    for option in "$@"; do
        case "$name $option $mode" in
            'claude --subscription ' | 'claude --api-key ') mode="${option#--}" ;;
            'claude --accept-notice '*) accepted=1 ;;
            *) valid=0 ;;
        esac
    done
    if [ "$valid" -eq 0 ]; then
        echo "start.sh: --runtime needs codex, or claude with --subscription or --api-key and --accept-notice. A key is never given on the command line." >&2
        usage >&2
        exit 2
    fi
    refuse_exported NARRATION_RUNTIME "$name"
    require_utilities
    check_docker
    if [ "$name" = claude ]; then
        [ -f "$CLAUDE_OVERLAY" ] || die "$CLAUDE_OVERLAY is missing; the claude runtime needs the file from the checkout."
        [ -n "$mode" ] || mode="$(config_value CLAUDE_AUTH_MODE subscription)"
        [ "$mode" = api-key ] || mode=subscription
        refuse_exported CLAUDE_AUTH_MODE "$mode"
        accept_claude "$mode" "$accepted"
    fi
    ensure_identity
    ensure_env_file
    # The key, the setting and the acceptance belong together.
    trap '' INT TERM
    if [ "$name" = claude ]; then
        create_claude_directories
        if [ -n "$GATEWAY_KEY" ]; then
            write_gateway_file "$CLAUDE_KEY_DIR/api-key" "$GATEWAY_KEY"
            GATEWAY_KEY=""
            info "stored the key in $CLAUDE_KEY_DIR/api-key, a private file that is not encrypted. Delete that file to erase or replace the key."
        fi
        set_env_value CLAUDE_AUTH_MODE "$mode"
        (umask 077 && printf '%s\n' "$(claude_acknowledgement "$mode")" >"$CLAUDE_ACK_FILE") || die "could not write $CLAUDE_ACK_FILE."
    fi
    set_env_value NARRATION_RUNTIME "$name"
    trap - INT TERM
    info "the narration runtime is now $name (NARRATION_RUNTIME in .env)"
    COMPOSE_SELECTION=(--profile models --profile images --profile gateway)
    if service_running engine; then engine=1; fi
    if service_running models; then models=1; fi
    if service_running image-worker; then images=1; fi
    if service_running gateway; then api=1; fi
    COMPOSE_SELECTION=()
    if [ "$mode" = api-key ]; then
        claude_once logout ||
            warn "the client did not confirm a sign-out. If a subscription sign-in is still stored, the runtime refuses to start with a key, and ./start.sh --logs claude says so."
    fi
    if [ "$engine" -eq 1 ]; then
        info "restarting the installation with it"
        cmd_start "$models" "$images" "$api"
        return
    fi
    if [ "$name" = codex ] && [ -s "$CLAUDE_ACK_FILE" ]; then leave_claude; fi
    if [ "$mode" = subscription ]; then info "if you have not signed in to it yet, run ./start.sh --login"; fi
    info "run ./start.sh to start"
}

# --- Model hardware profile (P21.1) -------------------------------------------
#
# `./start.sh --models profile [--gpu-check]` writes .local/hardware.json, the
# input of the model advisor (docs/34-inference-backends-and-model-selection.md
# section 5). It reads hardware facts only: GPU model, VRAM, driver and compute
# capability from the NVIDIA driver tool (never from the Windows adapter field,
# a 32-bit value that reports about 4 GB on a 12 GB card); CPU model and thread
# count; RAM and, on Windows, the memory module layout; free disk space for the
# private model directory; the container engine's memory (the WSL 2 VM under
# Docker Desktop); and, with --gpu-check, the CUDA devices that the pinned
# model-server image sees through Docker GPU passthrough. It records no host or
# user name, serial number, UUID, IP address or absolute path.
#
# Every probe is optional: a missing or failing tool is recorded as unavailable
# or failed and never aborts the command. Only --gpu-check may download (the
# pinned image, once) or start a container, which is removed on exit and runs
# without network, capabilities, a writable root filesystem or root user.

# Pinned llama.cpp server image (build b11960, CUDA 12.8.1) as a multi-platform
# index digest, per the ADR 0009 image policy; mirrored in docs/adr/0009 and
# docs/34. The image's entrypoint is llama-server, whose --list-devices option
# prints every non-CPU device with total and free memory, then exits.
readonly MODEL_SERVER_IMAGE="ghcr.io/ggml-org/llama.cpp:server-cuda-b11960@sha256:4ccae195bf542f7844301ae06891baa32a7551cb16de8428af6e929403d4292c"
readonly HARDWARE_PROFILE="$STATE_DIR/hardware.json"
readonly HARDWARE_SCHEMA="rpg-engine.hardware-profile/1"
# Longest document handed to the engine as a setting; a real one has about 1,200 characters.
readonly MAX_PROFILE_LENGTH=16384
# Bytes per MiB and per KiB-to-MiB step, named so the conversions read clearly.
readonly MIB=1048576
readonly KIB_PER_MIB=1024

# read_proc NAME - print /proc/NAME when readable, else nothing (macOS has no
# /proc). Git Bash (MSYS2) and WSL both provide cpuinfo, meminfo and version.
# A separate function so tests can replay another host's files.
read_proc() {
    if [ -r "/proc/$1" ]; then cat "/proc/$1"; fi
}

# json_string VALUE - print VALUE as a JSON string literal. Control characters
# are dropped and backslash and double quote are escaped, which is complete
# for the hardware names and versions written here.
json_string() {
    local value
    value="$(printf '%s' "$1" | tr -d '\000-\037')"
    value="${value//\\/\\\\}"
    value="${value//\"/\\\"}"
    printf '"%s"' "$value"
}

# json_text VALUE - a JSON string, or null when VALUE is empty or a driver
# placeholder such as "[N/A]".
json_text() {
    case "$1" in
        '' | '[N/A]' | 'N/A' | '[Not Supported]') printf 'null' ;;
        *) json_string "$1" ;;
    esac
}

# json_count VALUE - VALUE as a JSON integer when it is all decimal digits,
# otherwise null (missing, "[N/A]" or malformed driver output).
json_count() {
    case "$1" in
        '' | *[!0-9]*) printf 'null' ;;
        *) printf '%s' "$((10#$1))" ;;
    esac
}

# trim VALUE - VALUE without leading and trailing blanks.
trim() {
    local value="$1"
    value="${value#"${value%%[![:space:]]*}"}"
    value="${value%"${value##*[![:space:]]}"}"
    printf '%s' "$value"
}

# profile_platform - windows (Git Bash), wsl, linux, macos or other.
profile_platform() {
    case "$(uname -s)" in
        MINGW* | MSYS* | CYGWIN*) printf 'windows' ;;
        Darwin) printf 'macos' ;;
        Linux)
            if read_proc version | grep -qi microsoft; then printf 'wsl'; else printf 'linux'; fi ;;
        *) printf 'other' ;;
    esac
}

# gpu_tool - print the NVIDIA driver tool to run, or fail when there is none.
# WSL exposes the Windows driver's tool under /usr/lib/wsl/lib, which is not
# always on PATH.
gpu_tool() {
    if command -v nvidia-smi >/dev/null 2>&1; then
        printf 'nvidia-smi'
    elif [ -x /usr/lib/wsl/lib/nvidia-smi ]; then
        printf '/usr/lib/wsl/lib/nvidia-smi'
    else
        return 1
    fi
}

# profile_gpus - set GPU_SOURCE (nvidia-smi, unavailable or failed) and
# GPUS_JSON (a JSON array, possibly empty). The driver tool reports memory in
# MiB with nounits; free memory is what remains after the desktop and other
# applications at the moment of profiling.
profile_gpus() {
    GPU_SOURCE="unavailable"
    GPUS_JSON="[]"
    local tool output line index name total used free driver capability entries=""
    tool="$(gpu_tool)" || return 0
    if ! output="$("$tool" --query-gpu=index,name,memory.total,memory.used,memory.free,driver_version,compute_cap \
        --format=csv,noheader,nounits 2>/dev/null)"; then
        GPU_SOURCE="failed"
        return 0
    fi
    GPU_SOURCE="nvidia-smi"
    while IFS=',' read -r index name total used free driver capability; do
        [ -n "$(trim "$index")" ] || continue
        entries+="${entries:+,}
    {
      \"index\": $(json_count "$(trim "$index")"),
      \"name\": $(json_text "$(trim "$name")"),
      \"memoryTotalMiB\": $(json_count "$(trim "$total")"),
      \"memoryUsedMiB\": $(json_count "$(trim "$used")"),
      \"memoryFreeMiB\": $(json_count "$(trim "$free")"),
      \"driverVersion\": $(json_text "$(trim "$driver")"),
      \"computeCapability\": $(json_text "$(trim "$capability")")
    }"
    done < <(printf '%s\n' "$output" | tr -d '\r')
    [ -z "$entries" ] || GPUS_JSON="[${entries}
  ]"
}

# profile_memory_modules - set MODULES_JSON (array or null) and SLOTS_JSON
# (integer or null). Only Windows exposes the module layout without elevation,
# through PowerShell's CIM classes; elsewhere both stay null.
profile_memory_modules() {
    MODULES_JSON="null"
    SLOTS_JSON="null"
    [ "$1" = windows ] || return 0
    command -v powershell.exe >/dev/null 2>&1 || return 0
    local output kind first second entries="" slots=0 slots_seen=0
    # Single quotes keep $_ for PowerShell; the MSYS path conversion is already
    # disabled for this script, so the command reaches PowerShell unchanged.
    output="$(powershell.exe -NoProfile -NonInteractive -Command \
        'Get-CimInstance -ClassName Win32_PhysicalMemory | ForEach-Object { "module {0} {1}" -f $_.Capacity, $_.ConfiguredClockSpeed }; Get-CimInstance -ClassName Win32_PhysicalMemoryArray | ForEach-Object { "slots {0}" -f $_.MemoryDevices }' \
        2>/dev/null)" || return 0
    while read -r kind first second; do
        case "$kind" in
            module)
                case "$first" in '' | *[!0-9]*) continue ;; esac
                entries+="${entries:+,}
      { \"capacityMiB\": $((first / MIB)), \"speedMTs\": $(json_count "$second") }"
                ;;
            slots)
                case "$first" in '' | *[!0-9]*) continue ;; esac
                slots=$((slots + first))
                slots_seen=1
                ;;
        esac
    done < <(printf '%s\n' "$output" | tr -d '\r')
    [ -z "$entries" ] || MODULES_JSON="[${entries}
    ]"
    [ "$slots_seen" -eq 0 ] || SLOTS_JSON="$slots"
}

# profile_container_engine - set ENGINE_JSON: the container engine's version,
# operating system label, memory and CPUs, or {"available": false}. Under
# Docker Desktop on Windows the memory is the WSL 2 VM's, the real ceiling for
# every container including a CPU-offloaded model.
profile_container_engine() {
    ENGINE_JSON='{ "available": false }'
    ENGINE_READY=0
    command -v docker >/dev/null 2>&1 || return 0
    local info os version label memory cpus
    info="$(docker info --format '{{.OSType}}|{{.ServerVersion}}|{{.OperatingSystem}}|{{.MemTotal}}|{{.NCPU}}' 2>/dev/null)" ||
        return 0
    IFS='|' read -r os version label memory cpus <<<"$(printf '%s' "$info" | tr -d '\r')"
    case "$memory" in '' | *[!0-9]*) memory="" ;; *) memory="$((memory / MIB))" ;; esac
    ENGINE_JSON="{
    \"available\": true,
    \"osType\": $(json_text "$os"),
    \"serverVersion\": $(json_text "$version"),
    \"operatingSystem\": $(json_text "$label"),
    \"memoryTotalMiB\": $(json_count "$memory"),
    \"cpus\": $(json_count "$cpus")
  }"
    [ "$os" = linux ] && ENGINE_READY=1
    return 0
}

# profile_container_gpu CHECK - set CONTAINER_GPU_JSON. With CHECK=1 and a
# Linux container engine, run the pinned model-server image with all GPUs and
# parse its --list-devices output. Status values: visible (at least one CUDA
# device), not-visible (the image ran and saw no CUDA device, or Docker could
# not attach a GPU), failed (the image could not be pulled or run), not-checked
# (no --gpu-check) and engine-unavailable.
profile_container_gpu() {
    local check="$1" status output line devices="" run_status=0
    CONTAINER_GPU_STATUS="not-checked"
    if [ "$check" -eq 1 ] && [ "$ENGINE_READY" -ne 1 ]; then
        CONTAINER_GPU_STATUS="engine-unavailable"
    elif [ "$check" -eq 1 ]; then
        if ! docker image inspect "$MODEL_SERVER_IMAGE" >/dev/null 2>&1; then
            info "pulling the pinned model-server image once (about 2.6 GB compressed)"
            docker pull "$MODEL_SERVER_IMAGE" >/dev/null 2>&1 || CONTAINER_GPU_STATUS="failed"
        fi
        if [ "$CONTAINER_GPU_STATUS" != failed ]; then
            output="$(docker run --rm --pull never --gpus all --network none --read-only \
                --cap-drop ALL --security-opt no-new-privileges:true --user 65534:65534 \
                "$MODEL_SERVER_IMAGE" --list-devices 2>&1)" || run_status=$?
            local name description total free
            while IFS= read -r line; do
                # "  CUDA0: NVIDIA GeForce RTX 4070 (12281 MiB, 11043 MiB free)"
                if [[ "$line" =~ ^[[:space:]]+([A-Za-z0-9_]+):[[:space:]](.+)[[:space:]]\(([0-9]+)[[:space:]]MiB,[[:space:]]([0-9]+)[[:space:]]MiB[[:space:]]free\)$ ]]; then
                    name="${BASH_REMATCH[1]}"; description="${BASH_REMATCH[2]}"
                    total="${BASH_REMATCH[3]}"; free="${BASH_REMATCH[4]}"
                    devices+="${devices:+,}
      { \"name\": $(json_string "$name"), \"description\": $(json_string "$description"), \"memoryTotalMiB\": $(json_count "$total"), \"memoryFreeMiB\": $(json_count "$free") }"
                    [[ "$name" == CUDA* ]] && CONTAINER_GPU_STATUS="visible"
                fi
            done < <(printf '%s\n' "$output" | tr -d '\r')
            if [ "$CONTAINER_GPU_STATUS" != visible ]; then
                # A GPU request Docker cannot satisfy fails before the image
                # runs; the daemon's message names the device or driver.
                if [ "$run_status" -eq 0 ] || [[ "$output" == *"Available devices:"* ]] ||
                   printf '%s' "$output" | grep -qiE 'gpu|device driver|nvidia'; then
                    CONTAINER_GPU_STATUS="not-visible"
                else
                    CONTAINER_GPU_STATUS="failed"
                fi
            fi
        fi
    fi
    if [ "$check" -eq 1 ]; then
        CONTAINER_GPU_JSON="{
    \"status\": $(json_string "$CONTAINER_GPU_STATUS"),
    \"image\": $(json_string "$MODEL_SERVER_IMAGE"),
    \"devices\": [${devices}${devices:+
    }]
  }"
    else
        CONTAINER_GPU_JSON="{
    \"status\": $(json_string "$CONTAINER_GPU_STATUS"),
    \"image\": $(json_string "$MODEL_SERVER_IMAGE"),
    \"devices\": []
  }"
    fi
}

# profile_now - the profiling time as UTC ISO-8601 to the second.
profile_now() { date -u '+%Y-%m-%dT%H:%M:%SZ'; }

# build_hardware_profile CHECK - set PROFILE_DOCUMENT to the complete profile
# (schema rpg-engine.hardware-profile/1) and leave GPU_SOURCE and
# CONTAINER_GPU_STATUS for the summary. It runs in the current shell, not in a
# command substitution, so those results and the pull notice reach the owner.
# Field order and layout are fixed so a profile can be compared byte for byte.
build_hardware_profile() {
    local check="$1" platform cpu_model cpu_threads total available scope disk now
    platform="$(profile_platform)"
    cpu_model="$(read_proc cpuinfo | grep -m 1 '^model name' | sed -E 's/^[^:]*:[[:space:]]*//; s/[[:space:]]+$//' || true)"
    cpu_threads="$(read_proc cpuinfo | grep -c '^processor' || true)"
    [ "$cpu_threads" != 0 ] || cpu_threads=""
    total="$(read_proc meminfo | sed -n -E '/^MemTotal:/{s/^MemTotal:[[:space:]]+([0-9]+) kB$/\1/p;q}')"
    available="$(read_proc meminfo | sed -n -E '/^MemAvailable:/{s/^MemAvailable:[[:space:]]+([0-9]+) kB$/\1/p;q}')"
    [ -z "$total" ] || total="$((total / KIB_PER_MIB))"
    [ -z "$available" ] || available="$((available / KIB_PER_MIB))"
    # Under WSL the kernel reports the VM's memory, not the machine's.
    case "$platform" in wsl) scope="vm" ;; *) scope="host" ;; esac
    # POSIX df output: the fourth field of the second line is available KiB.
    local _filesystem _blocks _used
    read -r _filesystem _blocks _used disk _ <<<"$(df -Pk "$STATE_DIR" 2>/dev/null | sed -n '2p' || true)"
    case "$disk" in '' | *[!0-9]*) disk="" ;; *) disk="$((disk / KIB_PER_MIB))" ;; esac
    now="$(profile_now)"
    profile_gpus
    profile_memory_modules "$platform"
    profile_container_engine
    profile_container_gpu "$check"
    PROFILE_DOCUMENT="$(cat <<EOF_PROFILE
{
  "schema": "$HARDWARE_SCHEMA",
  "generatedAt": $(json_string "$now"),
  "platform": "$platform",
  "cpu": { "model": $(json_text "$cpu_model"), "logicalCores": $(json_count "$cpu_threads") },
  "memory": {
    "scope": "$scope",
    "totalMiB": $(json_count "$total"),
    "availableMiB": $(json_count "$available"),
    "modules": $MODULES_JSON,
    "moduleSlots": $SLOTS_JSON
  },
  "gpuSource": "$GPU_SOURCE",
  "gpus": $GPUS_JSON,
  "disk": { "path": "$STATE_DIR", "freeMiB": $(json_count "$disk") },
  "containerEngine": $ENGINE_JSON,
  "containerGpu": $CONTAINER_GPU_JSON
}
EOF_PROFILE
)"
}

# --- Model files (P21.2, P21.3-F.6) -----------------------------------------------
#
# Catalog weights reach the model directory only by `./start.sh --models fetch` or by a
# download that the owner starts in Settings > Models (service `models-download`, ADR 0063);
# both use one program (docs/34-inference-backends-and-model-selection.md section 5). The
# catalog, the download, the hash checks and the removal all run in one-off pinned containers
# (docker/model-fetch/model_fetch.py), because ADR 0009 allows no JSON parser, HTTP client
# or hash tool on the host. Only the confirmation stays here: the license is shown from a
# container with no network, and the container with egress starts only after every
# requested model has been accepted. A catalog entry's `confirmationRequired` flag does not
# relax this: every model is confirmed, whatever its license class. `list` and `verify` see
# the directory read-only, and only `remove` can delete from it.

readonly MODEL_CATALOG="backend/src/main/resources/inference/model-catalog.json"
readonly MODEL_CATALOG_IN_CONTAINER="/catalog/model-catalog.json"
readonly DEFAULT_MODELS_DIR="./$STATE_DIR/models"
readonly MODEL_ID_RULE='^[a-z0-9][a-z0-9._-]{0,63}$'

# Name of the running helper container and the command it serves, shared with the interrupt handler.
FETCH_CONTAINER=""
MODEL_ACTION=""
# Model IDs named on the command line, each once, and those already confirmed by its option.
MODEL_IDS=()
ACCEPTED_MODELS=()

# models_usage_error MESSAGE - report a bad --models command line and exit 2.
models_usage_error() {
    echo "start.sh: $*" >&2
    usage >&2
    exit 2
}

# stdin_is_terminal - succeed when a person can answer on stdin. A function, so that tests
# can stand in for a terminal; every other stdin fails closed.
stdin_is_terminal() { [ -t 0 ]; }

# list_contains VALUE ITEM... - succeed when VALUE is one of the items.
list_contains() {
    local value="$1" item
    shift
    for item in "$@"; do
        [ "$item" != "$value" ] || return 0
    done
    return 1
}

# resolve_models_dir - create the model directory Compose will mount and leave its path in
# MODELS_DIR for Compose, with the same precedence and default as the `models` service. A
# new directory is world-readable because the model server runs as user 65534; an existing
# one is the owner's and keeps its mode. MODELS_USER is this host account's numeric identity:
# the `models-download` service runs with it, so that it can write there and its files stay the owner's.
resolve_models_dir() {
    local directory
    directory="$(config_value MODELS_DIR "$DEFAULT_MODELS_DIR")"
    if [ ! -d "$directory" ]; then
        mkdir -p -- "$directory" || die "could not create the model directory $directory."
        chmod 755 -- "$directory" 2>/dev/null || true
    fi
    MODELS_DIR="$(docker_path "$directory")"
    MODELS_USER="$UID:${GROUPS[0]:-$UID}"
    export MODELS_DIR MODELS_USER
}

# docker_path PATH - print PATH as docker.exe understands it, as resolve_config does for the
# password file: an absolute MSYS path in mixed form, any other path unchanged.
docker_path() {
    case "$1" in
        /*) if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; return; fi ;;
    esac
    printf '%s' "$1"
}

# fetch_tool SERVICE ARGS... - run the fetch helper once in SERVICE, with this host
# account's numeric identity so that installed files belong to the owner. Returns the
# helper's exit status. `-T`: Git Bash terminals cannot hand a TTY to docker.exe.
fetch_tool() {
    local service="$1"
    shift
    compose --profile model-fetch run --rm --no-deps -T --name "$FETCH_CONTAINER" \
        --user "$UID:${GROUPS[0]:-$UID}" "$service" "$@"
}

# on_fetch_interrupt - Ctrl+C / termination while the helper runs. The Compose client may be
# what was interrupted, so stop the named container: the stop signal makes the helper remove
# its unfinished files, and then the container itself is removed. A fetch leaves nothing in the
# model directory, because files move there only after every download has been verified.
on_fetch_interrupt() {
    local left
    case "$MODEL_ACTION" in
        fetch) left="Nothing new was installed; rerun the command to download again." ;;
        remove) left="A file reported as removed is gone; the others are untouched." ;;
        *) left="Nothing was changed." ;;
    esac
    printf '\nstart.sh: model %s interrupted. %s\n' "$MODEL_ACTION" "$left" >&2
    if [ -n "$FETCH_CONTAINER" ]; then
        docker stop --time 15 "$FETCH_CONTAINER" >/dev/null 2>&1 || true
        docker rm --force "$FETCH_CONTAINER" >/dev/null 2>&1 || true
    fi
    exit 130
}

# accept_models OPTION LIST - add the comma-separated value of OPTION to ACCEPTED_MODELS.
# An empty element would hide a mistyped list, and a wildcard is not a model ID: both are
# usage errors, so a confirmation always names exactly what it accepts.
accept_models() {
    local option="$1" item
    local -a named=()
    case "$2" in
        '' | ,* | *, | *,,*) models_usage_error "$option needs comma-separated model IDs, each one named." ;;
    esac
    IFS=, read -r -a named <<<"$2"
    for item in "${named[@]}"; do
        [[ "$item" =~ $MODEL_ID_RULE ]] ||
            models_usage_error "$option takes exact model IDs; '$item' is not one."
        ACCEPTED_MODELS+=("$item")
    done
}

# parse_model_ids ACTION OPTION ARGS... - read `[OPTION ID[,ID...]] ID...` into MODEL_IDS and
# ACCEPTED_MODELS. An action with a confirmation OPTION needs at least one ID; an empty OPTION
# means that the action asks for nothing and that no ID stands for every model.
parse_model_ids() {
    local action="$1" option="$2" item
    shift 2
    while [ "$#" -gt 0 ]; do
        if [ -n "$option" ] && [ "$1" = "$option" ]; then
            [ "$#" -ge 2 ] || models_usage_error "$option needs model IDs."
            accept_models "$option" "$2"
            shift 2
        elif [ -n "$option" ] && [ "${1%%=*}=" = "$option=" ]; then
            accept_models "$option" "${1#*=}"
            shift
        elif [ "${1#-}" != "$1" ]; then
            models_usage_error "unknown --models $action argument '$1'"
        else
            [[ "$1" =~ $MODEL_ID_RULE ]] || models_usage_error "'$1' is not a model ID."
            list_contains "$1" "${MODEL_IDS[@]}" || MODEL_IDS+=("$1")
            shift
        fi
    done
    [ -z "$option" ] || [ "${#MODEL_IDS[@]}" -gt 0 ] ||
        models_usage_error "--models $action needs at least one model ID."
    for item in "${ACCEPTED_MODELS[@]}"; do
        list_contains "$item" "${MODEL_IDS[@]}" ||
            models_usage_error "$option names '$item', which this command does not $action."
    done
}

# confirm_models ACTION - return when every ID of MODEL_IDS is in ACCEPTED_MODELS or answered
# with exactly `yes`. ACTION is fetch or remove. Dies on any other answer, on end of input and,
# without a terminal, on any unnamed ID, always before a file is downloaded or deleted.
confirm_models() {
    local action="$1" answer identifier given question unnamed refused
    for identifier in "${MODEL_IDS[@]}"; do
        case "$action" in
            fetch)
                given="license accepted by --accept-license"
                question="accept the license of $identifier and download it"
                unnamed="After reading the license above, name it: --accept-license $identifier. Nothing was downloaded."
                refused="the license of $identifier was not accepted. Nothing was downloaded."
                ;;
            remove)
                given="removal confirmed by --confirm-remove"
                question="delete the files of $identifier"
                unnamed="Name it: --confirm-remove $identifier. Nothing was deleted."
                refused="the removal of $identifier was not confirmed. Nothing was deleted."
                ;;
        esac
        if list_contains "$identifier" "${ACCEPTED_MODELS[@]}"; then
            info "$identifier: $given"
            continue
        fi
        stdin_is_terminal || die "no confirmation for $identifier and no terminal to ask on. $unnamed"
        printf 'start.sh: type yes to %s: ' "$question"
        answer=""
        IFS= read -r answer || true
        [ "${answer%$'\r'}" = yes ] || die "$refused"
    done
}

# prepare_model_tool ACTION - check the host and set what the helper containers need.
prepare_model_tool() {
    require_utilities
    [ -f "$MODEL_CATALOG" ] || die "$MODEL_CATALOG is missing from the checkout; restore it from version control."
    check_docker
    resolve_config
    ensure_identity
    MODEL_ACTION="$1"
    FETCH_CONTAINER="$PROJECT-model-$1-$$"
    trap on_fetch_interrupt INT TERM
}

# model_tool FAILURE CONSEQUENCE SERVICE COMMAND ARGS... - run one helper command on the
# catalog. A usage error or an unknown ID ends the launcher with 2, as the helper has explained
# it; any other failure dies with the two sentences.
model_tool() {
    local failure="$1" consequence="$2" service="$3" command="$4" status=0
    shift 4
    fetch_tool "$service" "$command" --catalog "$MODEL_CATALOG_IN_CONTAINER" "$@" || status=$?
    case "$status" in
        0) ;;
        2) exit 2 ;;
        *) die "$failure (exit $status). $consequence" ;;
    esac
}

# cmd_models_fetch ARGS... - parse, show the licenses, confirm, then download and install.
# Exit status: 0 installed or already present; 1 refused or failed, with nothing installed
# from this command; 2 a usage error or unknown model ID; 130 interrupted.
cmd_models_fetch() {
    parse_model_ids fetch --accept-license "$@"
    prepare_model_tool fetch

    info "reading the catalog in a container with no network (the first use pulls the pinned helper image, about 45 MB)"
    model_tool "could not read the licenses" "Nothing was downloaded." models-license describe "${MODEL_IDS[@]}"
    confirm_models fetch

    resolve_models_dir
    info "downloading to $MODELS_DIR; files are installed only after size and SHA-256 match the catalog"
    local confirmed="${MODEL_IDS[*]}"
    model_tool "model fetch failed" "See the message above. Nothing new was installed." \
        models-fetch install --models-dir /models --accepted "${confirmed// /,}" "${MODEL_IDS[@]}"
    info "model fetch complete: ${MODEL_IDS[*]}"
}

# require_models_unused - die while a service of this installation that may have a model file
# open or be writing one is running. Both profiles are named, because Compose otherwise hides those services; a
# failed question counts as running.
require_models_unused() {
    local running
    running="$(compose --profile models --profile images ps --status running --services)" ||
        die "could not ask Docker which services are running. Nothing was deleted."
    case $'\n'"$running"$'\n' in
        *$'\nmodels\n'* | *$'\nimage-worker\n'* | *$'\nmodels-download\n'*)
            die "this installation runs a model server that may be using the file. Stop it first with ./start.sh --stop. Nothing was deleted."
            ;;
    esac
}

# cmd_models_files ACTION ARGS... - `list`, `verify` or `remove`, in containers with no network.
# Exit status: 0 done; 1 refused, failed, or a file that does not match the catalog; 2 a usage
# error or unknown model ID; 130 interrupted.
cmd_models_files() {
    local action="$1" option="" directory
    shift
    [ "$action" != remove ] || option=--confirm-remove
    parse_model_ids "$action" "$option" "$@"
    prepare_model_tool "$action"
    # Only `list` is useful without a directory, since it also shows what can be fetched. Creating
    # one for the others would hide a mistyped MODELS_DIR.
    directory="$(config_value MODELS_DIR "$DEFAULT_MODELS_DIR")"
    [ "$action" = list ] || [ -d "$directory" ] ||
        die "the model directory $directory does not exist, so there is nothing to $action."
    [ "$action" != remove ] || require_models_unused
    resolve_models_dir
    info "model directory: $MODELS_DIR"
    case "$action" in
        list)
            model_tool "could not list the models" "See the message above." \
                models-check list --models-dir /models "${MODEL_IDS[@]}"
            ;;
        verify)
            info "reading the files in full; several GB take minutes"
            model_tool "model verify found a problem" "See the message above. Move a file that does not match away, then fetch it again. Nothing was changed." \
                models-check verify --models-dir /models "${MODEL_IDS[@]}"
            info "model verify complete"
            ;;
        remove)
            model_tool "could not list the models" "Nothing was deleted." \
                models-check list --models-dir /models "${MODEL_IDS[@]}"
            confirm_models remove
            local confirmed="${MODEL_IDS[*]}"
            model_tool "model remove failed" "See the message above." \
                models-remove remove --models-dir /models --confirmed "${confirmed// /,}" "${MODEL_IDS[@]}"
            info "model remove complete: ${MODEL_IDS[*]}"
            info "a slot that still names a removed model answers 'not listed' until you assign another one in Settings > Models."
            ;;
    esac
}

# cmd_models_profile [--gpu-check] - write the hardware profile and say what happens to it.
cmd_models_profile() {
    local check=0
    case "$#:${1:-}" in
        0:) ;;
        1:--gpu-check) check=1 ;;
        *) models_usage_error "unknown --models profile argument '$1'" ;;
    esac
    require_utilities
    mkdir -p "$STATE_DIR"
    build_hardware_profile "$check"
    printf '%s\n' "$PROFILE_DOCUMENT" > "$HARDWARE_PROFILE" || die "could not write $HARDWARE_PROFILE."
    info "hardware profile written to $HARDWARE_PROFILE"
    info "gpu source: $GPU_SOURCE; container gpu: $CONTAINER_GPU_STATUS"
    info "the next ./start.sh hands it to the engine, which rates the model catalog for this computer; ./start.sh --models advise prints that rating now."
    if [ "$GPU_SOURCE" != nvidia-smi ]; then
        info "no NVIDIA driver tool answered: local models are advised for CPU only."
    fi
    if [ "$check" -eq 0 ]; then
        info "run ./start.sh --models profile --gpu-check to test GPU access from a container."
    fi
}

# cmd_models_advise - print the engine's rating of the catalog for this computer (P21.3-F.7). The
# advisor is part of the engine and the host has no JSON parser (ADR 0009), so the engine image
# runs once as the one-off service `models-advise`, which has no network, secret or volume.
cmd_models_advise() {
    [ "$#" -eq 0 ] || models_usage_error "--models advise takes no argument."
    require_utilities
    [ -f "$HARDWARE_PROFILE" ] || die "there is no hardware profile. Run ./start.sh --models profile first."
    check_docker
    resolve_config
    ensure_identity
    export_hardware_profile
    info "building the engine image (cached layers are reused; the first build can take several minutes)"
    compose --profile model-fetch build models-advise || die "the engine image build failed; see the build output above."
    MODEL_ACTION=advise
    FETCH_CONTAINER="$PROJECT-model-advise-$$"
    trap on_fetch_interrupt INT TERM
    compose --profile model-fetch run --rm --no-deps -T --name "$FETCH_CONTAINER" models-advise ||
        die "the model advice could not be printed; see the message above."
}

# --- Keys and limits of hosted services ------------------------------------------
# `./start.sh --models key` and `--models budget` write what the `gateway` service reads (docs/34
# section 12, P21.3-E.6). A key is typed at a hidden prompt and goes from there to its file only:
# never an argument, a variable of another process, a message or a log line. The allowlist is
# rendered from fragments of one line each, which this script wrote, because the host has no JSON
# parser (ADR 0009). An allowlist that the owner edited by hand is recognized and left alone.

# The backends of Settings > Models that the gateway serves. Each is also the identifier of its
# destination, the name of its protocol and the name of its fragment.
readonly GATEWAY_BACKENDS=(openai-compatible anthropic-api openai-images a1111-http)
# Every key file this script writes, named after the service of `--models key set`.
readonly GATEWAY_KEY_FILES=(openai.key anthropic.key compatible.key images-compatible.key a1111.key)
# Origin, host, port and path prefix. No character of a match needs escaping in JSON.
readonly GATEWAY_URL_RULE='^(https?://([A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?)(:([0-9]{1,5}))?)(/[A-Za-z0-9._~/-]*)?$'
readonly WORKSPACE_RULE='^[A-Za-z0-9_-]{1,128}$'
readonly CALL_LIMIT_RULE='^[1-9][0-9]{0,8}$'
# The API version whose rules the engine's anthropic-api adapter follows.
readonly ANTHROPIC_VERSION="2026-10-21"
# Calls per day and per month of a new paid destination.
readonly TEXT_CALL_LIMITS="200 2000"
readonly IMAGE_CALL_LIMITS="20 200"

# What the command line asked for, filled in by the functions below.
declare -A GATEWAY_OPTIONS=()
GATEWAY_ORIGIN=""
GATEWAY_BASE_PATH=""
GATEWAY_BUDGET=""
# The key between the prompt and its file; emptied as soon as it is written.
GATEWAY_KEY=""

# read_part BACKEND - print the fragment of one destination, nothing when it is not configured.
read_part() {
    local file="$GATEWAY_PARTS_DIR/$1.json"
    [ ! -s "$file" ] || printf '%s' "$(<"$file")"
}

# part_text PART FIELD - print the string FIELD of a fragment, nothing when it has none.
part_text() {
    local rule="\"$2\":\"([^\"]*)\""
    [[ ! "$1" =~ $rule ]] || printf '%s' "${BASH_REMATCH[1]}"
}

# part_budget PART - print the limits of a fragment as "DAILY MONTHLY", nothing without limits.
part_budget() {
    local rule='"budget":\{"daily_calls":([0-9]+),"monthly_calls":([0-9]+)\}'
    [[ ! "$1" =~ $rule ]] || printf '%s %s' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
}

# budget_field LIMITS - print "DAILY MONTHLY" as the last field of a fragment, nothing for none.
budget_field() {
    [ -z "$1" ] || printf ',"budget":{"daily_calls":%s,"monthly_calls":%s}' "${1% *}" "${1#* }"
}

# render_destinations - print the allowlist document of the current fragments.
render_destinations() {
    local backend part list=""
    for backend in "${GATEWAY_BACKENDS[@]}"; do
        part="$(read_part "$backend")"
        [ -z "$part" ] || list+="${list:+,}"$'\n'"  $part"
    done
    printf '{"schema":"rpg-engine.gateway-destinations/1","destinations":[%s\n]}\n' "$list"
}

# gateway_is_managed - succeed when the gateway's files are this script's to write: no setting
# points elsewhere, and the allowlist is absent, empty or exactly what the fragments render.
gateway_is_managed() {
    [ -z "$(config_value GATEWAY_DESTINATIONS_FILE "")$(config_value GATEWAY_KEYS_DIR "")" ] || return 1
    [ ! -s "$GATEWAY_FILE" ] || [ "$(<"$GATEWAY_FILE")" = "$(render_destinations)" ]
}

# describe_destination BACKEND - print one line about a configured destination, never its key.
describe_destination() {
    local part file budget key="no key" limits="no call limit"
    part="$(read_part "$1")"
    file="$(part_text "$part" file)"
    if [ -n "$file" ]; then
        if [ -s "$GATEWAY_KEY_DIR/$file" ]; then key="key stored"; else key="key MISSING"; fi
    fi
    budget="$(part_budget "$part")"
    [ -z "$budget" ] || limits="at most ${budget% *} calls a day and ${budget#* } a month"
    info "$1: $(part_text "$part" url)$(part_text "$part" base_path), $key, $limits"
}

# list_destinations - describe every configured destination.
list_destinations() {
    local backend found=0
    if ! gateway_is_managed; then
        info "hosted services: you manage the gateway's files by hand, so they are not listed"
        return 0
    fi
    for backend in "${GATEWAY_BACKENDS[@]}"; do
        [ -n "$(read_part "$backend")" ] || continue
        found=1
        describe_destination "$backend"
    done
    [ "$found" -eq 1 ] || info "no hosted service is configured. ./start.sh --models key set openai stores a key."
}

# report_gateway_files - the line of --check about hosted services. Reads only.
report_gateway_files() {
    local backend count=0
    if ! gateway_is_managed; then
        info "hosted services: the gateway's files are managed by hand"
        return 0
    fi
    for backend in "${GATEWAY_BACKENDS[@]}"; do
        [ -z "$(read_part "$backend")" ] || count=$((count + 1))
    done
    info "hosted services: $count configured (used only by --with-api)"
}

# resolve_gateway_files - check that the gateway has something to serve, and export the owner's
# paths in the form Compose needs. The defaults are compose.yaml's own.
resolve_gateway_files() {
    local file directory
    file="$(config_value GATEWAY_DESTINATIONS_FILE "$GATEWAY_FILE")"
    directory="$(config_value GATEWAY_KEYS_DIR "$GATEWAY_KEY_DIR")"
    { [ -s "$file" ] && grep -q '"id"' "$file"; } ||
        die "no hosted service is configured, so --with-api has nothing to start. Store a key first: ./start.sh --models key set openai (or anthropic, compatible, images-compatible, a1111)."
    [ -d "$directory" ] || die "the key directory $directory does not exist; correct GATEWAY_KEYS_DIR, or create it."
    case "$file" in /*) GATEWAY_DESTINATIONS_FILE="$(docker_path "$file")"; export GATEWAY_DESTINATIONS_FILE ;; esac
    case "$directory" in /*) GATEWAY_KEYS_DIR="$(docker_path "$directory")"; export GATEWAY_KEYS_DIR ;; esac
}

# option_given NAME - succeed when the command line had this option, even with an empty value.
option_given() { [ -n "${GATEWAY_OPTIONS[$1]+given}" ]; }

# parse_gateway_options ALLOWED ARGS... - read the options named in ALLOWED, each at most once,
# into GATEWAY_OPTIONS. A refused argument is never repeated on the screen: it may be a key.
parse_gateway_options() {
    local option
    local -a allowed=()
    read -r -a allowed <<<"$1"
    shift
    while [ "$#" -gt 0 ]; do
        case "$1" in --*=*) set -- "${1%%=*}" "${1#*=}" "${@:2}" ;; esac
        option="$1"
        list_contains "$option" "${allowed[@]}" ||
            models_usage_error "this command does not take one of its arguments (options here: ${allowed[*]:-none}). A key is never given on the command line: you are asked for it."
        ! option_given "$option" || models_usage_error "$option is given twice."
        case "$option" in
            --url | --workspace | --daily | --monthly)
                [ "$#" -ge 2 ] || models_usage_error "$option needs a value."
                GATEWAY_OPTIONS[$option]="$2"
                shift 2
                ;;
            *)
                GATEWAY_OPTIONS[$option]=1
                shift
                ;;
        esac
    done
}

# read_budget_options - leave the limits of the command line in GATEWAY_BUDGET, empty for none.
# The gateway accepts no destination with only one of the two.
read_budget_options() {
    local value
    GATEWAY_BUDGET=""
    if ! option_given --daily && ! option_given --monthly; then return 0; fi
    for value in "${GATEWAY_OPTIONS[--daily]:-}" "${GATEWAY_OPTIONS[--monthly]:-}"; do
        [[ "$value" =~ $CALL_LIMIT_RULE ]] ||
            models_usage_error "--daily and --monthly go together, each a number of calls from 1 to 999999999."
    done
    GATEWAY_BUDGET="${GATEWAY_OPTIONS[--daily]} ${GATEWAY_OPTIONS[--monthly]}"
}

# parse_gateway_url URL SERVICE - leave the origin of an address in GATEWAY_ORIGIN and the path that
# stands for /v1 there in GATEWAY_BASE_PATH. A refusal never repeats the address, which may hold a
# password.
parse_gateway_url() {
    # The ranges of the rule mean ASCII only in this locale.
    local LC_ALL=C host port path
    { [ "${#1}" -le 1024 ] && [[ "$1" =~ $GATEWAY_URL_RULE ]]; } ||
        models_usage_error "--url needs an address such as https://host/v1 or http://host:port, without a user name, a query or a key."
    GATEWAY_ORIGIN="${BASH_REMATCH[1]}"
    host="${BASH_REMATCH[2]}"
    port="${BASH_REMATCH[5]:-1}"
    path="${BASH_REMATCH[6]:-}"
    if [ "$((10#$port))" -lt 1 ] || [ "$((10#$port))" -gt 65535 ]; then
        models_usage_error "the port in --url is outside 1-65535."
    fi
    case "${host,,}" in
        localhost | 127.* | 0.0.0.0)
            models_usage_error "in --url that host name means the gateway's own container. For a server on this computer use host.docker.internal (Docker Desktop) or this computer's network address."
            ;;
    esac
    while [ "${path%/}" != "$path" ]; do path="${path%/}"; done
    case "$path/" in
        *//* | */./* | */../*) models_usage_error "the path in --url has an empty or dotted part." ;;
        */chat/completions/ | */images/generations/ | */sdapi/*)
            models_usage_error "--url needs the base address of the server, not the address of one of its routes."
            ;;
    esac
    [ "$2" != a1111 ] || [ -z "$path" ] || models_usage_error "for a1111, --url has no path."
    GATEWAY_BASE_PATH="${path:-/v1}"
}

# prepare_gateway_change - check that a change may be written, before anything is asked or changed.
prepare_gateway_change() {
    require_utilities
    gateway_is_managed ||
        die "you manage the gateway's files by hand: GATEWAY_DESTINATIONS_FILE or GATEWAY_KEYS_DIR is set, or $GATEWAY_FILE was edited. Edit them directly; or unset both settings and empty that file, and this command writes its own destinations again. Nothing was changed."
    # Only a running gateway needs the installation; a damaged identity must fail before the change.
    load_identity || true
}

# read_gateway_key SERVICE - ask for a key without showing it and leave it in GATEWAY_KEY. The
# rules are the gateway's: 8 to 8192 visible ASCII characters.
read_gateway_key() {
    local LC_ALL=C
    stdin_is_terminal ||
        die "a key is typed at a hidden prompt, so this command needs a terminal. Nothing was changed."
    printf 'start.sh: paste the key for %s and press Enter (it is not shown): ' "$1"
    GATEWAY_KEY=""
    IFS= read -rs GATEWAY_KEY || true
    printf '\n'
    GATEWAY_KEY="${GATEWAY_KEY%$'\r'}"
    case "$GATEWAY_KEY" in
        '') die "no key was entered. Nothing was changed." ;;
        *[![:graph:]]*) die "the key holds a space or another character that no key has; copy it again. Nothing was changed." ;;
    esac
    if [ "${#GATEWAY_KEY}" -lt 8 ] || [ "${#GATEWAY_KEY}" -gt 8192 ]; then
        die "the key has an impossible length; copy it again. Nothing was changed."
    fi
}

# budget_for BACKEND - print the limits of a destination about to be written: those just given, else
# those it has at the same address, else the defaults. A server over plain http is the owner's own
# and bills nothing, so it gets none. Limits never follow a backend to another address.
budget_for() {
    local part
    part="$(read_part "$1")"
    if [ -n "$GATEWAY_BUDGET" ]; then
        printf '%s' "$GATEWAY_BUDGET"
    elif [ "$(part_text "$part" url)" = "$GATEWAY_ORIGIN" ] && [ -n "$(part_budget "$part")" ]; then
        part_budget "$part"
    else
        case "$1 $GATEWAY_ORIGIN" in
            a1111-http\ * | *\ http://*) ;;
            openai-images\ *) printf '%s' "$IMAGE_CALL_LIMITS" ;;
            *) printf '%s' "$TEXT_CALL_LIMITS" ;;
        esac
    fi
}

# destination_part BACKEND KEY_FILE HEADERS - print the fragment of a destination at GATEWAY_ORIGIN.
# HEADERS are JSON fields. Every value matched a rule above, so none needs escaping.
destination_part() {
    local backend="$1" key_file="$2" headers="$3"
    printf '{"id":"%s","protocol":"%s","url":"%s"' "$backend" "$backend" "$GATEWAY_ORIGIN"
    case "$backend" in openai-*) printf ',"base_path":"%s"' "$GATEWAY_BASE_PATH" ;; esac
    if [ -n "$key_file" ]; then
        printf ',"key":{"file":"%s","header":"Authorization","prefix":"Bearer "}' "$key_file"
        case "$GATEWAY_ORIGIN" in http://*) printf ',"plaintext_key":true' ;; esac
    fi
    [ -z "$headers" ] || printf ',"headers":{%s}' "$headers"
    budget_field "$(budget_for "$backend")"
    printf '}'
}

# create_gateway_directories - make the directories of the gateway's files. The container reads them
# as another user, so they and their files are world-readable below .local/secrets, which only this
# account can enter.
create_gateway_directories() {
    (umask 077 && mkdir -p -- "$SECRET_DIR") || die "could not create $SECRET_DIR."
    (umask 022 && mkdir -p -- "$GATEWAY_KEY_DIR" "$GATEWAY_PARTS_DIR") || die "could not create the gateway's directories."
    chmod 700 -- "$SECRET_DIR" 2>/dev/null || true
    chmod 755 -- "$GATEWAY_KEY_DIR" "$GATEWAY_DIR" 2>/dev/null || true
}

# write_gateway_file PATH TEXT - replace a file's content in place, so that a bind mount of the file
# keeps showing it. TEXT stays inside this shell.
write_gateway_file() {
    (umask 022 && printf '%s' "$2" >"$1") || die "could not write $1."
    chmod 644 -- "$1" 2>/dev/null || true
}

# store_destinations - write the allowlist from the fragments, then erase each key no destination uses.
store_destinations() {
    local backend file used=" "
    write_gateway_file "$GATEWAY_FILE" "$(render_destinations)"$'\n'
    for backend in "${GATEWAY_BACKENDS[@]}"; do used+="$(part_text "$(read_part "$backend")" file) "; done
    for file in "${GATEWAY_KEY_FILES[@]}"; do
        case "$used" in *" $file "*) continue ;; esac
        [ -s "$GATEWAY_KEY_DIR/$file" ] || continue
        write_gateway_file "$GATEWAY_KEY_DIR/$file" ""
        info "erased the key in $file, which no service uses any more"
    done
}

# reload_gateway - make a running gateway read the change, since it reads its files once at start.
reload_gateway() {
    COMPOSE_SELECTION=(--profile gateway)
    if [ -n "$PROJECT" ] && service_running gateway; then
        info "restarting the gateway to read the change"
        compose restart gateway >/dev/null 2>&1 ||
            die "the change is saved, but the gateway did not restart. Run ./start.sh --stop, then ./start.sh --with-api."
    else
        info "the gateway is not running; ./start.sh --with-api starts it with this change"
    fi
}

# cmd_models_key_set SERVICE OPTIONS... - store a key and the destinations that use it. Everything is
# checked before the key is asked for, and nothing is written before the key is accepted.
cmd_models_key_set() {
    local service="${1:-}" key_file headers="" backend part
    local -a backends=()
    [ "$#" -eq 0 ] || shift
    case "$service" in
        openai)
            parse_gateway_options "" "$@"
            backends=(openai-compatible openai-images)
            GATEWAY_ORIGIN="https://api.openai.com"
            GATEWAY_BASE_PATH=/v1
            ;;
        anthropic)
            parse_gateway_options "--workspace --daily --monthly" "$@"
            backends=(anthropic-api)
            GATEWAY_ORIGIN="https://api.anthropic.com"
            headers="\"anthropic-version\":\"$ANTHROPIC_VERSION\""
            if option_given --workspace; then
                [[ "${GATEWAY_OPTIONS[--workspace]}" =~ $WORKSPACE_RULE ]] ||
                    models_usage_error "--workspace needs the ID of a workspace."
                headers+=",\"anthropic-workspace-id\":\"${GATEWAY_OPTIONS[--workspace]}\""
            fi
            ;;
        compatible | images-compatible)
            parse_gateway_options "--url --no-key --allow-plaintext-key --daily --monthly" "$@"
            if [ "$service" = compatible ]; then backends=(openai-compatible); else backends=(openai-images); fi
            ;;
        a1111)
            parse_gateway_options "--url --with-key --allow-plaintext-key" "$@"
            backends=(a1111-http)
            ;;
        *)
            models_usage_error "--models key set needs one of: openai, anthropic, compatible, images-compatible, a1111. A key is never given on the command line: you are asked for it."
            ;;
    esac
    key_file="$service.key"
    case "$service" in
        compatible | images-compatible | a1111)
            option_given --url || models_usage_error "--models key set $service needs --url."
            parse_gateway_url "${GATEWAY_OPTIONS[--url]}" "$service"
            # The owner's own image server usually has no key, the others usually do.
            if option_given --no-key || { [ "$service" = a1111 ] && ! option_given --with-key; }; then key_file=""; fi
            ;;
    esac
    case "$key_file:$GATEWAY_ORIGIN" in
        ?*:http://*)
            option_given --allow-plaintext-key ||
                models_usage_error "over http:// a key travels unencrypted. Leave the key out if the server needs none (--no-key), or add --allow-plaintext-key for a server on your own network."
            ;;
    esac
    read_budget_options
    prepare_gateway_change
    [ -z "$key_file" ] || read_gateway_key "$service"
    create_gateway_directories
    # An interruption between these files would look like an edit by hand.
    trap '' INT TERM
    if [ -n "$key_file" ]; then
        write_gateway_file "$GATEWAY_KEY_DIR/$key_file" "$GATEWAY_KEY"
        GATEWAY_KEY=""
        info "stored the key in $GATEWAY_KEY_DIR/$key_file, a private file that is not encrypted"
    fi
    for backend in "${backends[@]}"; do
        part="$(destination_part "$backend" "$key_file" "$headers")"
        write_gateway_file "$GATEWAY_PARTS_DIR/$backend.json" "$part"$'\n'
    done
    store_destinations
    trap - INT TERM
    for backend in "${backends[@]}"; do describe_destination "$backend"; done
    reload_gateway
    info "then choose it for a slot in Settings > Models: ${backends[*]}. Before that the engine only reads the service's list of models, which is free."
}

# cmd_models_key_remove BACKEND - forget one destination and erase its key unless another uses it.
cmd_models_key_remove() {
    { [ "$#" -eq 1 ] && list_contains "$1" "${GATEWAY_BACKENDS[@]}"; } ||
        models_usage_error "--models key remove needs one of: ${GATEWAY_BACKENDS[*]}."
    prepare_gateway_change
    [ -n "$(read_part "$1")" ] || die "$1 is not configured. Nothing was changed."
    trap '' INT TERM
    write_gateway_file "$GATEWAY_PARTS_DIR/$1.json" ""
    store_destinations
    trap - INT TERM
    info "$1 is no longer configured. A slot that names it fails until you assign another backend in Settings > Models."
    reload_gateway
}

# cmd_models_key ACTION ARGS... - dispatch one key command.
cmd_models_key() {
    local action="${1:-}"
    [ "$#" -eq 0 ] || shift
    case "$action" in
        set) cmd_models_key_set "$@" ;;
        list)
            [ "$#" -eq 0 ] || models_usage_error "--models key list takes no argument."
            list_destinations
            ;;
        remove) cmd_models_key_remove "$@" ;;
        *) models_usage_error "--models key needs one of: set, list, remove. A key is never given on the command line." ;;
    esac
}

# cmd_models_budget BACKEND --daily N --monthly N - change the call limits of a destination. The
# gateway keeps its counts, so a higher limit continues from the calls already made.
cmd_models_budget() {
    local backend="${1:-}" part marker=',"budget":'
    [ "$#" -eq 0 ] || shift
    case "$backend" in
        openai-compatible | anthropic-api | openai-images) ;;
        *) models_usage_error "--models budget needs one of: openai-compatible, anthropic-api, openai-images." ;;
    esac
    parse_gateway_options "--daily --monthly" "$@"
    read_budget_options
    [ -n "$GATEWAY_BUDGET" ] || models_usage_error "--models budget needs --daily N and --monthly N."
    prepare_gateway_change
    part="$(read_part "$backend")"
    [ -n "$part" ] || die "$backend is not configured; ./start.sh --models key set configures it. Nothing was changed."
    # The limits are the last field of a fragment; without them only its closing brace goes.
    case "$part" in *"$marker"*) part="${part%"$marker"*}" ;; *) part="${part%?}" ;; esac
    trap '' INT TERM
    write_gateway_file "$GATEWAY_PARTS_DIR/$backend.json" "$part$(budget_field "$GATEWAY_BUDGET")}"$'\n'
    store_destinations
    trap - INT TERM
    describe_destination "$backend"
    reload_gateway
}

# cmd_models ACTION ARGS... - dispatch one model-management command.
cmd_models() {
    local action="${1:-}"
    [ "$#" -eq 0 ] || shift
    case "$action" in
        profile) cmd_models_profile "$@" ;;
        advise) cmd_models_advise "$@" ;;
        fetch) cmd_models_fetch "$@" ;;
        list | verify | remove) cmd_models_files "$action" "$@" ;;
        key) cmd_models_key "$@" ;;
        budget) cmd_models_budget "$@" ;;
        *) models_usage_error "unknown --models command '$action'" ;;
    esac
}

# --- Entry point -----------------------------------------------------------------

# main ARGS... - dispatch exactly one command. Unknown input is a usage error
# (exit 2) and changes nothing.
main() {
    local command="${1:-}"
    case "$command" in
        '') cmd_start ;;
        --with-models | --with-images | --with-api) cmd_start_with "$@" ;;
        --check) [ "$#" -eq 1 ] || { usage >&2; exit 2; }; cmd_check ;;
        --login) [ "$#" -eq 1 ] || { usage >&2; exit 2; }; cmd_login ;;
        --status) [ "$#" -eq 1 ] || { usage >&2; exit 2; }; cmd_status ;;
        --logs) shift; cmd_logs "$@" ;;
        --stop) [ "$#" -eq 1 ] || { usage >&2; exit 2; }; cmd_stop ;;
        --runtime) shift; cmd_runtime "$@" ;;
        --models) shift; cmd_models "$@" ;;
        --help | -h) usage ;;
        *) echo "start.sh: unknown argument '$command'" >&2; usage >&2; exit 2 ;;
    esac
}

# Run only when executed. Sourcing the file (the unit tests do this) defines the
# functions without starting anything.
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
    main "$@"
fi
