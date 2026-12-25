"""Check the root start.sh launcher without starting any service (P02.6).

Inputs are the tracked launcher, Compose file and example environment. Outputs are
test assertions. Pure-Bash helpers (version comparison, .env parsing, redaction)
are exercised by sourcing the script in a temporary copy, so nothing touches the
real checkout's private state. Command-surface tests inject strict Docker metadata
fixtures instead of depending on the host's Docker version or daemon. Real BuildKit
contexts and Compose rendering remain in their separate integration tests.
The full build/start/stop path is verified manually
and documented in docs/22-container-deployment-and-startup.md, not here: it needs
the loopback port, minutes of build time and a developer's Docker state.
"""

import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
LAUNCHER = ROOT / "start.sh"
# Their containers run with `run --rm` and remove themselves, so a stop does not select them.
ONE_OFF_PROFILES = {"model-fetch"}


def find_bash() -> str:
    """Return a GNU Bash to run the launcher; LAUNCHER_BASH overrides discovery.

    On Windows `bash` on PATH can be the WSL stub, so prefer Git for Windows.
    """
    override = os.environ.get("LAUNCHER_BASH")
    if override:
        return override
    for base in (os.environ.get("ProgramFiles"), os.environ.get("ProgramW6432")):
        if base:
            candidate = Path(base) / "Git" / "bin" / "bash.exe"
            if candidate.exists():
                return str(candidate)
    return shutil.which("bash") or "bash"


BASH = find_bash()


def run_bash(*args: str, cwd: Path, extra_env: dict | None = None) -> subprocess.CompletedProcess:
    """Run Bash with captured text output; the caller inspects the result."""
    # Keep launcher state out of any inherited installation, its text slots included.
    env = {name: value for name, value in os.environ.items()
           if name not in {"APP_PORT", "POSTGRES_PASSWORD_FILE", "COMPOSE_PROJECT_NAME", "MODELS_DIR", "MODELS_USER",
                           "GATEWAY_DESTINATIONS_FILE", "GATEWAY_KEYS_DIR", "NARRATION_RUNTIME", "CLAUDE_AUTH_MODE",
                           "CLAUDE_KEYS_DIR"}
           and not name.startswith("ENGINE_INFERENCE_")}
    if extra_env:
        env.update(extra_env)
    return subprocess.run([BASH, *args], cwd=cwd, env=env, capture_output=True,
                          text=True, timeout=120, check=False)


def docker_daemon_available() -> bool:
    """Report daemon reachability for the separate opt-in lifecycle check."""
    try:
        return subprocess.run(["docker", "info"], capture_output=True, timeout=30,
                              check=False).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


def code_only(text: str) -> str:
    """Drop here-document help text and comments so rules apply to executable lines."""
    text = re.sub(r"<<'?(\w+)'?\n.*?\n\1\n", "\n", text, flags=re.S)
    return "\n".join(re.sub(r"(^|\s)#.*$", "", line) for line in text.splitlines())


class LauncherStaticTest(unittest.TestCase):
    """Source-level contract: file format, forbidden commands and safe teardown."""

    def setUp(self) -> None:
        self.text = LAUNCHER.read_text(encoding="utf-8")
        self.code = code_only(self.text)

    def test_file_format(self) -> None:
        """Require a Bash shebang, LF endings and valid syntax."""
        raw = LAUNCHER.read_bytes()
        self.assertTrue(raw.startswith(b"#!/usr/bin/env bash\n"))
        self.assertNotIn(b"\r", raw)
        result = run_bash("-n", str(LAUNCHER), cwd=ROOT)
        self.assertEqual(0, result.returncode, result.stderr)

    def test_executable_bit_is_tracked(self) -> None:
        """Require git mode 100755 so Linux/macOS checkouts can run ./start.sh."""
        try:
            result = subprocess.run(["git", "ls-files", "-s", "start.sh"], cwd=ROOT,
                                    capture_output=True, text=True, timeout=30, check=False)
        except OSError:
            self.skipTest("git is not available")
        if result.returncode != 0 or not result.stdout.strip():
            self.skipTest("start.sh is not tracked in this tree")
        self.assertTrue(result.stdout.startswith("100755 "), result.stdout)

    def test_no_unlisted_host_tools(self) -> None:
        """Forbid host HTTP/crypto/runtime tools; ADR 0009 allows only Docker plus basics."""
        for number, code in enumerate(self.code.splitlines(), start=1):
            line = code
            if "compose exec" in code:
                continue  # curl runs inside the engine image, not on the host
            if re.search(r"(?<![\w-])(curl|wget|openssl|jq|python3?|node|npm|mvn|java)(?![\w-])", code):
                self.fail(f"start.sh:{number} uses a host tool outside the baseline: {line.strip()}")

    def test_never_deletes_data(self) -> None:
        """Forbid commands that remove volumes or unrelated Docker resources."""
        forbidden = [r"down[^\n]*(\s-v\b|--volumes)", r"volume\s+(rm|remove|prune)",
                     r"\b(system|image|container|network|builder)\s+prune", r"\brm\s+-[a-z]*r"]
        for pattern in forbidden:
            self.assertIsNone(re.search(pattern, self.code), pattern)

    def test_does_not_print_secret_values(self) -> None:
        """Require that no output command expands the secret file, the generated value or a gateway key."""
        self.assertNotRegex(self.text, r"(echo|printf|info|warn|die)[^\n|>]*\$\(<\"?\$SECRET_FILE")
        self.assertNotRegex(self.text, r"cat\s+\"?\$SECRET_FILE")
        # The key goes from the prompt to its file, so no other line of output may name its variable.
        self.assertIsNone(re.search(r"\b(echo|printf|info|warn|die|compose|docker)\b[^\n]*\$\{?GATEWAY_KEY\b", self.code))
        self.assertNotRegex(self.code, r"export\s+GATEWAY_KEY\b")


class LauncherCommandSurfaceTest(unittest.TestCase):
    """Run the real script for commands that need no Docker daemon."""

    def run_check(self, launcher: Path, cwd: Path,
                  extra_env: dict | None = None) -> subprocess.CompletedProcess:
        """Execute --check with explicit Docker metadata, refusing mutation calls."""
        with tempfile.TemporaryDirectory(prefix="launcher docker fixture ") as tmp:
            startup = Path(tmp) / "docker-fixture.sh"
            startup.write_text('''docker() {
    case "$*" in
        'context show') printf 'fixture\\n' ;;
        'info --format '*)
            [ "${FIXTURE_DAEMON:-ready}" = ready ] || return 1
            printf '%s %s\\n' "${FIXTURE_OS:-linux}" "${FIXTURE_ENGINE:-29.0.0}" ;;
        'compose version --short') printf '%s\\n' "${FIXTURE_COMPOSE:-5.0.0}" ;;
        'buildx version') [ "${FIXTURE_BUILDX:-present}" = present ] ;;
        'compose --file compose.yaml config --quiet') return 0 ;;
        *) printf 'Unexpected Docker call: %s\\n' "$*" >&2; return 97 ;;
    esac
}
''', encoding="utf-8", newline="\n")
            # Pick a currently unused port instead of assuming 8080 is free.
            with socket.socket() as probe:
                probe.bind(("127.0.0.1", 0))
                port = str(probe.getsockname()[1])
            env = {"APP_PORT": port, "BASH_ENV": startup.as_posix(),
                   "FIXTURE_OS": "linux", "FIXTURE_ENGINE": "29.0.0",
                   "FIXTURE_COMPOSE": "5.0.0", "FIXTURE_DAEMON": "ready",
                   "FIXTURE_BUILDX": "present"}
            if extra_env:
                env.update(extra_env)
            return run_bash(str(launcher), "--check", cwd=cwd, extra_env=env)

    def test_help_and_usage_errors(self) -> None:
        """`--help` exits 0 with every command; unknown or extra arguments exit 2."""
        result = run_bash(str(LAUNCHER), "--help", cwd=Path(tempfile.gettempdir()))
        self.assertEqual(0, result.returncode, result.stderr)
        for command in ("--check", "--login", "--status", "--logs", "--stop", "--with-models", "--with-images", "--with-api",
                        "--models key set", "--models budget", "--runtime codex", "--runtime claude", "--help"):
            self.assertIn(command, result.stdout)
        self.assertIn("https://learn.chatgpt.com/docs/auth", result.stdout)
        for args in (["--bogus"], ["--stop", "extra"], ["--status", "x"]):
            failed = run_bash(str(LAUNCHER), *args, cwd=ROOT)
            self.assertEqual(2, failed.returncode, (args, failed.stderr))

    def test_stop_selects_every_long_running_profile(self) -> None:
        """`down` skips a service of an unnamed profile, which would keep running and hold its network.

        The profiles are read from compose.yaml, so a new one fails here until the stop command
        names it or it joins the one-off profiles, whose containers remove themselves.
        """
        compose = (ROOT / "compose.yaml").read_text(encoding="utf-8")
        declared = {name.strip() for names in re.findall(r"^\s+profiles: \[([^\]]+)\]$", compose, re.M)
                    for name in names.split(",")}
        self.assertLessEqual({"claude", "models", "gateway", *ONE_OFF_PROFILES}, declared)
        with tempfile.TemporaryDirectory(prefix="launcher stop ") as tmp:
            copy = Path(tmp)
            for name in ("start.sh", "compose.yaml"):
                shutil.copyfile(ROOT / name, copy / name)
            (copy / ".local").mkdir()
            (copy / ".local" / "installation-id").write_text("0123456789ab\n", encoding="ascii", newline="\n")
            log = copy / "docker.log"
            (copy / "docker-fixture.sh").write_text('''docker() {
    case "$*" in
        'context show') printf 'fixture\\n' ;;
        'info --format '*) printf 'linux 29.0.0\\n' ;;
        'compose version --short') printf '5.0.0\\n' ;;
        'buildx version') return 0 ;;
        'compose '*) printf '%s\\n' "$*" >>"$FIXTURE_LOG" ;;
        *) printf 'Unexpected Docker call: %s\\n' "$*" >&2; return 97 ;;
    esac
}
''', encoding="utf-8", newline="\n")
            result = run_bash(str(copy / "start.sh"), "--stop", cwd=copy, extra_env={
                "BASH_ENV": (copy / "docker-fixture.sh").as_posix(), "FIXTURE_LOG": log.as_posix()})
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            calls = log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(1, len(calls), calls)
        words = calls[0].split()
        self.assertEqual(["down", "--timeout", "35"], words[-3:])
        selected = {words[index + 1] for index, word in enumerate(words) if word == "--profile"}
        self.assertEqual(declared - ONE_OFF_PROFILES, selected)

    def start_calls(self, *arguments: str, env_file: str | None = None, checkpoint: bool = False,
                    card: str = "12282", free: str = "9800", memory: str = "",
                    hosted: bool = False) -> tuple[subprocess.CompletedProcess, list[str]]:
        """Run a start with a Docker stand-in that logs every Compose call and answers readiness.

        Any Docker command other than Compose, such as a pull or a run, makes the launcher fail,
        so a start that stays inside the logged calls neither pulls nor starts anything else.
        `env_file` is the text of an .env that exists before the start; without it the launcher
        copies the example. `checkpoint` puts an empty stand-in for a checkpoint in the model
        directory. `card` is the total MiB that a stand-in for the NVIDIA driver tool reports, empty
        for a host without the tool. `free` is the MiB the image worker reports, empty when it cannot
        read the card. `memory` is the container memory in bytes, empty when unknown. `hosted` puts
        one destination and an empty key directory where the gateway reads them. Returns the
        result and the logged Compose calls; `models_directory_created` records whether the start
        created the model directory in its temporary checkout, and `env_file_after` holds the .env
        that the start left there, if any.
        """
        with tempfile.TemporaryDirectory(prefix="launcher start ") as tmp:
            copy = Path(tmp)
            for name in ("start.sh", "compose.yaml", "compose.models.yaml", "compose.images.yaml", "compose.gateway.yaml",
                         ".env.example"):
                shutil.copyfile(ROOT / name, copy / name)
            (copy / ".local" / "secrets").mkdir(parents=True)
            (copy / ".local" / "installation-id").write_text("0123456789ab\n", encoding="ascii", newline="\n")
            (copy / ".local" / "secrets" / "postgres-password").write_text("fixture-password", encoding="ascii")
            if env_file is not None:
                (copy / ".env").write_text(env_file, encoding="utf-8", newline="\n")
            if checkpoint:
                (copy / ".local" / "models").mkdir()
                (copy / ".local" / "models" / "stand-in.safetensors").touch()
            if hosted:
                (copy / ".local" / "gateway").mkdir()
                (copy / ".local" / "gateway" / "destinations.json").write_text('{"destinations":[{"id":"stand-in"}]}\n',
                                                                               encoding="ascii", newline="\n")
                (copy / ".local" / "secrets" / "gateway").mkdir()
            log = copy / "docker.log"
            (copy / "docker-fixture.sh").write_text('''docker() {
    case "$*" in compose\\ --*) printf '%s\\n' "${MODELS_USER:-}" >>"$FIXTURE_LOG.user" ;; esac
    case "$*" in
        'context show') printf 'fixture\\n' ;;
        'info --format {{.MemTotal}}') printf '%s\\n' "$FIXTURE_MEMORY" ;;
        'info --format '*) printf 'linux 29.0.0\\n' ;;
        'compose version --short') printf '5.0.0\\n' ;;
        'buildx version') return 0 ;;
        'compose '*' --gpu-memory') printf '%s\\n' "$*" >>"$FIXTURE_LOG"
            [ -n "$FIXTURE_FREE" ] || return 1
            printf '%s\\n' "$FIXTURE_FREE" ;;
        'compose '*' exec '*) printf '%s\\n' "$*" >>"$FIXTURE_LOG"; printf '200' ;;
        'compose '*) printf '%s\\n' "$*" >>"$FIXTURE_LOG" ;;
        *) printf 'Unexpected Docker call: %s\\n' "$*" >&2; return 97 ;;
    esac
}
if [ -n "$FIXTURE_CARD" ]; then
    nvidia-smi() { printf '%s\\n' "$FIXTURE_CARD"; }
else
    command() { [ "$*" != '-v nvidia-smi' ] && builtin command "$@"; }
fi
''', encoding="utf-8", newline="\n")
            with socket.socket() as probe:
                probe.bind(("127.0.0.1", 0))
                port = str(probe.getsockname()[1])
            result = run_bash(str(copy / "start.sh"), *arguments, cwd=copy, extra_env={
                "APP_PORT": port, "BASH_ENV": (copy / "docker-fixture.sh").as_posix(),
                "FIXTURE_LOG": log.as_posix(), "FIXTURE_CARD": card, "FIXTURE_FREE": free,
                "FIXTURE_MEMORY": memory})
            calls = log.read_text(encoding="utf-8").splitlines() if log.exists() else []
            users = Path(f"{log}.user")
            self.exported_users = set(users.read_text(encoding="utf-8").split("\n")[:-1]) if users.exists() else set()
            self.models_directory_created = (copy / ".local" / "models").is_dir()
            left = copy / ".env"
            self.env_file_after = left.read_text(encoding="utf-8") if left.exists() else None
        return result, calls

    def test_a_plain_start_neither_selects_nor_pulls_the_model_server(self) -> None:
        """Every Compose call of a plain start is compose.yaml alone: no profile and no overlay."""
        result, calls = self.start_calls()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertTrue(calls)
        for call in calls:
            self.assertTrue(call.startswith("compose --file compose.yaml "), call)
            self.assertNotIn("--profile", call)
            self.assertNotIn("compose.models.yaml", call)
            self.assertNotIn("compose.images.yaml", call)
            self.assertNotIn("compose.gateway.yaml", call)
        up = [call for call in calls if " up " in call]
        self.assertEqual(["compose --file compose.yaml up --detach --no-build --wait --wait-timeout 300"], up)
        self.assertFalse(self.models_directory_created)
        self.assertNotIn("models:8080", result.stdout)
        # A new installation copies the example, whose slot lines assign every text slot (ADR 0059).
        self.assertIn("light=gpt-6-luna/low", result.stdout)
        self.assertNotIn("no text slot is assigned", result.stdout)

    def test_an_env_file_older_than_the_slot_lines_is_kept_and_explained(self) -> None:
        """The launcher never rewrites .env: it says that no slot is assigned and how to assign one."""
        existing = "APP_PORT=8080\nPOSTGRES_DB=engine\n"
        result, calls = self.start_calls(env_file=existing)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(existing, self.env_file_after)
        self.assertIn("light=unassigned, standard=unassigned, deliberate=unassigned", result.stdout)
        self.assertIn("no text slot is assigned at startup", result.stdout)
        self.assertIn(".env.example", result.stdout)
        up = [call for call in calls if " up " in call]
        self.assertEqual(["compose --file compose.yaml up --detach --no-build --wait --wait-timeout 300"], up)

    def test_an_incomplete_slot_is_named_before_the_build(self) -> None:
        """Half a pair stops the engine at startup, so the launcher warns before the long build."""
        result, _ = self.start_calls(env_file="ENGINE_INFERENCE_SLOTS_LIGHT_MODEL=model-a\n")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("light=incomplete, standard=unassigned, deliberate=unassigned", result.stdout)
        self.assertLess(result.stdout.index("light=incomplete"), result.stdout.index("building images"))
        self.assertIn("an incomplete text slot stops the engine", result.stderr)
        self.assertNotIn("no text slot is assigned", result.stdout)

    def test_the_models_option_selects_the_service_and_the_engine_address(self) -> None:
        """`--with-models` adds the overlay and the profile to every Compose call, and nothing else."""
        result, calls = self.start_calls("--with-models")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        prefix = "compose --file compose.yaml --file compose.models.yaml --profile models "
        self.assertTrue(calls)
        for call in calls:
            self.assertTrue(call.startswith(prefix), call)
        up = [call for call in calls if " up " in call]
        self.assertEqual([prefix + "up --detach --no-build --wait --wait-timeout 300"], up)
        self.assertTrue(self.models_directory_created)
        self.assertIn("http://models:8080", result.stdout)

    def test_downloads_run_as_the_account_of_the_owner(self) -> None:
        """Each local start exports the numeric host account that the `models-download` service runs with (ADR 0063)."""
        expected = run_bash("-c", 'printf "%s" "$UID:${GROUPS[0]:-$UID}"', cwd=ROOT).stdout
        self.assertRegex(expected, r"^\d+:\d+$")
        for option in ("--with-models", "--with-images"):
            with self.subTest(option=option):
                result, _ = self.start_calls(option, checkpoint=True)
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertEqual({expected}, self.exported_users)
        self.start_calls()
        self.assertEqual({""}, self.exported_users)

    def test_a_start_option_takes_no_other_argument_and_no_repetition(self) -> None:
        """Anything but each start option once is a usage error that reaches no Docker command."""
        for arguments in (["--with-models", "--stop"], ["--with-images", "--stop"], ["--with-images", "x"],
                          ["--with-models", "--with-models"], ["--with-images", "--with-models", "--with-images"],
                          ["--with-api", "--with-api"], ["--with-api", "openai"], ["--with-key"]):
            with self.subTest(arguments=arguments):
                failed, calls = self.start_calls(*arguments)
                self.assertEqual(2, failed.returncode, failed.stderr)
                self.assertEqual([], calls)

    def test_the_images_option_selects_the_worker_and_computes_the_budget(self) -> None:
        """`--with-images` adds the overlay and the profile to every call; the card gives the budget (ADR 0060)."""
        result, calls = self.start_calls("--with-images", checkpoint=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        prefix = "compose --file compose.yaml --file compose.images.yaml --profile images "
        self.assertTrue(calls)
        for call in calls:
            self.assertTrue(call.startswith(prefix), call)
        up = [call for call in calls if " up " in call]
        self.assertEqual([prefix + "up --detach --no-build --wait --wait-timeout 300"], up)
        # 12,282 MiB less the 1,313 of the desktop.
        self.assertIn("may use 10969 MiB", result.stdout)
        self.assertIn("image worker: 9800 MiB of GPU memory free now", result.stdout)
        self.assertNotIn("catalog art", result.stderr)

    def test_both_start_options_give_one_selection_in_either_order(self) -> None:
        """The order on the command line changes nothing: the models overlay always comes first."""
        prefix = ("compose --file compose.yaml --file compose.models.yaml --profile models "
                  "--file compose.images.yaml --profile images ")
        for arguments in (("--with-models", "--with-images"), ("--with-images", "--with-models")):
            with self.subTest(arguments=arguments):
                result, calls = self.start_calls(*arguments, checkpoint=True)
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertTrue(calls)
                for call in calls:
                    self.assertTrue(call.startswith(prefix), call)

    def test_the_api_option_selects_the_gateway_only_with_a_configured_service(self) -> None:
        """`--with-api` adds the overlay and the profile to every call; with nothing to serve it changes nothing."""
        result, calls = self.start_calls("--with-api", hosted=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        prefix = "compose --file compose.yaml --file compose.gateway.yaml --profile gateway "
        self.assertTrue(calls)
        for call in calls:
            self.assertTrue(call.startswith(prefix), call)
        up = [call for call in calls if " up " in call]
        self.assertEqual([prefix + "up --detach --no-build --wait --wait-timeout 300"], up)
        self.assertIn("the provider bills each request", result.stdout)
        refused, calls = self.start_calls("--with-api")
        self.assertEqual(1, refused.returncode, refused.stdout + refused.stderr)
        self.assertIn("--models key set openai", refused.stderr)
        self.assertEqual([], calls)

    def test_the_three_start_options_combine_in_one_fixed_order(self) -> None:
        """Models, images, then the gateway, whatever the order on the command line."""
        prefix = ("compose --file compose.yaml --file compose.models.yaml --profile models "
                  "--file compose.images.yaml --profile images --file compose.gateway.yaml --profile gateway ")
        result, calls = self.start_calls("--with-api", "--with-images", "--with-models", checkpoint=True, hosted=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertTrue(calls)
        for call in calls:
            self.assertTrue(call.startswith(prefix), call)

    def test_images_are_refused_where_no_checkpoint_could_ever_load(self) -> None:
        """A small card, a missing driver tool or a malformed size fails before anything is built or started."""
        cases = [({"card": "11264"}, "needs 10112 MiB"), ({"card": "[N/A]"}, "did not report the GPU memory"),
                 ({"env_file": "ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB=10111\n"}, "may use 10111 MiB"),
                 ({"env_file": "ENGINE_INFERENCE_ADMISSION_IMAGE_GPU_DEMAND_MIB=9 GB\n"},
                  "ENGINE_INFERENCE_ADMISSION_IMAGE_GPU_DEMAND_MIB must be a whole number")]
        if not Path("/usr/lib/wsl/lib/nvidia-smi").exists():
            cases.append(({"card": ""}, "nvidia-smi"))
        for fixture, reason in cases:
            with self.subTest(fixture=fixture):
                result, calls = self.start_calls("--with-images", **fixture)
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn(reason, result.stderr)
                self.assertEqual([], calls)

    def test_an_owner_budget_replaces_the_reading_of_the_card(self) -> None:
        """With a budget in .env the driver tool is not needed, and exactly the needed amount is accepted."""
        result, _ = self.start_calls("--with-images", card="", checkpoint=True,
                                     env_file="ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB=10112\n")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("may use 10112 MiB", result.stdout)

    def test_what_keeps_images_on_catalog_art_is_a_warning(self) -> None:
        """No checkpoint, little container memory or an unreadable card is named, and the game still starts."""
        result, calls = self.start_calls("--with-images", free="", memory=str(7823 * 1024 * 1024))
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertTrue(self.models_directory_created)
        self.assertIn("no image checkpoint is installed", result.stderr)
        self.assertIn("Settings > Models", result.stderr)
        self.assertIn("containers have 7823 MiB of memory", result.stderr)
        self.assertIn("cannot read the GPU memory", result.stderr)
        self.assertTrue([call for call in calls if " up " in call])

    def test_the_log_of_an_optional_service_selects_its_profile(self) -> None:
        """Compose knows an optional service only under its profile; the others need none."""
        for service, selection in (("models", "--profile models "), ("image-worker", "--profile images "),
                                   ("models-download", "--profile models "), ("gateway", "--profile gateway "), ("engine", "")):
            with self.subTest(service=service):
                result, calls = self.start_calls("--logs", service, "--no-follow")
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertEqual([f"compose --file compose.yaml {selection}logs --no-color --tail 200 {service}"], calls)

    def test_image_sizes_agree(self) -> None:
        """The launcher checks the card against the overlay's own defaults, which cover the catalog's estimate."""
        launcher = LAUNCHER.read_text(encoding="utf-8")
        overlay = (ROOT / "compose.images.yaml").read_text(encoding="utf-8")
        sizes = {}
        for constant, setting in (("IMAGE_DEMAND_MIB", "IMAGE_GPU_DEMAND_MIB"), ("GPU_HEADROOM_MIB", "HEADROOM_MIB"),
                                  ("UNMEASURED_EXTRA_MIB", "UNMEASURED_EXTRA_HEADROOM_MIB")):
            name = f"ENGINE_INFERENCE_ADMISSION_{setting}"
            value = re.search(rf"^readonly {constant}=(\d+)$", launcher, re.M)
            default = re.search(rf"^      {name}: \$\{{{name}:-(\d+)\}}$", overlay, re.M)
            self.assertIsNotNone(value, constant)
            self.assertIsNotNone(default, name)
            self.assertEqual(value.group(1), default.group(1), name)
            sizes[constant] = int(value.group(1))
        catalog = json.loads((ROOT / "backend/src/main/resources/inference/model-catalog.json").read_text(encoding="utf-8"))
        estimates = {entry["id"]: sum(file["bytes"] for file in entry["files"]) + entry["requirements"]["activationBytes"]
                     for entry in catalog["entries"] if entry["kind"] == "image"}
        for entry in ("anima-aesthetic-v1.1", "noobai-xl-1.1", "realvisxl-v5.0", "wai-illustrious-sdxl-v17",
                      "sdxl-base-1.0"):
            self.assertLessEqual(estimates[entry], sizes["IMAGE_DEMAND_MIB"] * 1024 * 1024, entry)

    def test_old_bash_is_rejected_before_parsing(self) -> None:
        """The version guard text sits before the first Bash-4-only construct."""
        text = LAUNCHER.read_text(encoding="utf-8")
        guard = text.index("BASH_VERSINFO")
        self.assertLess(guard, text.index("set -euo pipefail"))
        self.assertLess(guard, text.index("local -a"))

    def test_check_is_read_only_and_works_from_a_spaced_path(self) -> None:
        """`--check` from another directory creates no file in a path with spaces."""
        with tempfile.TemporaryDirectory(prefix="launcher check ") as tmp:
            copy = Path(tmp) / "checkout copy"
            copy.mkdir()
            for name in ("start.sh", "compose.yaml", ".env.example"):
                shutil.copyfile(ROOT / name, copy / name)
            shutil.copytree(ROOT / "docker", copy / "docker")
            before = {p.relative_to(copy): p.read_bytes() for p in copy.rglob("*") if p.is_file()}
            result = self.run_check(copy / "start.sh", cwd=Path(tmp))
            self.assertEqual(0, result.returncode, result.stderr + result.stdout)
            self.assertEqual(before, {p.relative_to(copy): p.read_bytes()
                                      for p in copy.rglob("*") if p.is_file()})
            self.assertFalse((copy / ".local").exists())
            self.assertIn("check passed", result.stdout)
            self.assertIn("hosted services: 0 configured", result.stdout)

    def test_check_reports_an_invalid_port(self) -> None:
        """A non-numeric APP_PORT is a nonzero, actionable failure."""
        with tempfile.TemporaryDirectory(prefix="launcher port ") as tmp:
            copy = Path(tmp)
            for name in ("start.sh", "compose.yaml", ".env.example"):
                shutil.copyfile(ROOT / name, copy / name)
            result = self.run_check(copy / "start.sh", cwd=copy,
                                    extra_env={"APP_PORT": "abc"})
            self.assertEqual(1, result.returncode)
            self.assertIn("APP_PORT", result.stderr)

    def test_check_rejects_unsupported_docker_prerequisites(self) -> None:
        """Old/missing prerequisites must fail before configuration inspection."""
        cases = [
            ({"FIXTURE_ENGINE": "28.0.4"}, "Docker Engine 28.0.4"),
            ({"FIXTURE_COMPOSE": "2.40.0"}, "Docker Compose 2.40.0"),
            ({"FIXTURE_OS": "windows"}, "Linux containers"),
            ({"FIXTURE_DAEMON": "unreachable"}, "daemon is not reachable"),
            ({"FIXTURE_BUILDX": "missing"}, "Buildx plugin was not found"),
        ]
        with tempfile.TemporaryDirectory(prefix="launcher prerequisites ") as tmp:
            copy = Path(tmp)
            shutil.copyfile(LAUNCHER, copy / "start.sh")
            for env, message in cases:
                with self.subTest(env=env):
                    result = self.run_check(copy / "start.sh", cwd=copy, extra_env=env)
                    self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                    self.assertIn(message, result.stderr)
                    self.assertNotIn("APP_PORT:", result.stdout)
                    self.assertFalse((copy / ".local").exists())


class LauncherFunctionTest(unittest.TestCase):
    """Source the launcher in a temporary copy and call its pure helpers."""

    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory(prefix="launcher fn ")
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        shutil.copyfile(LAUNCHER, self.dir / "start.sh")

    def call(self, snippet: str, extra_env: dict | None = None) -> subprocess.CompletedProcess:
        """Source the copy (defines functions only) and run SNIPPET in that shell."""
        script = f'source "{(self.dir / "start.sh").as_posix()}"\n{snippet}\n'
        return run_bash("-c", script, cwd=self.dir, extra_env=extra_env)

    def test_version_comparison(self) -> None:
        """Dotted versions compare numerically with floors from ADR 0009."""
        cases = [("29.9.2", "29.0", 0), ("29.0.0", "29.0", 0), ("28.9.9", "29.0", 1),
                 ("v5.6.1", "5.0", 0), ("4.99", "5.0", 1), ("29.10", "29.9", 0),
                 ("29.09", "29.9", 0), ("29.0.0-rc1", "29.0", 0)]
        for actual, minimum, expected in cases:
            result = self.call(f'version_ge "{actual}" "{minimum}" && echo 0 || echo 1')
            self.assertEqual(str(expected), result.stdout.strip().splitlines()[-1],
                             (actual, minimum, result.stderr))

    def test_env_file_parsing(self) -> None:
        """Parse .env without executing it; environment wins; defaults apply."""
        (self.dir / ".env").write_bytes(
            b"# comment\r\nAPP_PORT=9090 # inline\r\nPOSTGRES_DB=\"quoted db\"\r\n"
            b"INJECT=$(touch pwned)\r\n")
        result = self.call('echo "[$(config_value APP_PORT 1)][$(config_value POSTGRES_DB x)]'
                           '[$(config_value MISSING dflt)][$(config_value INJECT z)]"')
        self.assertEqual("[9090][quoted db][dflt][$(touch pwned)]", result.stdout.strip(), result.stderr)
        self.assertFalse((self.dir / "pwned").exists())
        override = self.call('echo "$(config_value APP_PORT 1)"', extra_env={"APP_PORT": "7777"})
        self.assertEqual("7777", override.stdout.strip())

    def test_slot_summary_names_the_pair_or_what_is_missing(self) -> None:
        """A slot is its model and effort, unassigned when all three lines are empty, else incomplete."""
        cases = [({"MODEL": "model-a", "EFFORT": "low"}, "model-a/low"),
                 ({"MODEL": "model-a", "EFFORT": "low", "ALTERNATIVES": "model-b@low"}, "model-a/low"),
                 ({}, "unassigned"),
                 ({"MODEL": "", "EFFORT": "", "ALTERNATIVES": ""}, "unassigned"),
                 ({"MODEL": "model-a"}, "incomplete"),
                 ({"EFFORT": "low"}, "incomplete"),
                 ({"ALTERNATIVES": "model-b@low"}, "incomplete")]
        for lines, expected in cases:
            with self.subTest(lines=lines):
                (self.dir / ".env").write_text("".join(
                    f"ENGINE_INFERENCE_SLOTS_STANDARD_{part}={value}\n" for part, value in lines.items()),
                    encoding="utf-8", newline="\n")
                result = self.call('printf "[%s][%s]" "$(slot_summary STANDARD)" "$(slot_summary LIGHT)"')
                self.assertEqual(f"[{expected}][unassigned]", result.stdout, result.stderr)

    def test_an_unready_game_names_the_slots_only_when_the_account_is_signed_in(self) -> None:
        """Sign-in is the first thing to fix; with it in place, a slot without a model is the usual cause."""
        for state, code, status, hint in (("signed-in", "503", 1, True), ("signed-out", "503", 1, False),
                                          ("unknown", "503", 1, False), ("signed-in", "200", 0, False)):
            with self.subTest(state=state, code=code):
                result = self.call(f"engine_http_code() {{ printf '{code}'; }}; "
                                   f"runtime_signin_state() {{ printf '{state}'; }}; report_gameplay")
                self.assertEqual(status, result.returncode, result.stderr)
                self.assertEqual(hint, "check that every text slot has a model" in result.stdout, result.stdout)
                self.assertEqual(status == 0, "gameplay: ready" in result.stdout, result.stdout)

    def test_redaction(self) -> None:
        """Credential-shaped text and the exact values of the password and of every gateway key never survive."""
        sample = "0123456789abcdef" + "0123456789abcdef"
        (self.dir / "pw").write_text(sample)
        # A key of no known shape, so that only the exact match can find it, with characters a pattern would read.
        gateway_key = "odd*[shape]?" + "of-a-key"
        keys = self.dir / ".local" / "secrets" / "gateway"
        keys.mkdir(parents=True)
        (keys / "compatible.key").write_text(gateway_key, encoding="ascii")
        (keys / "openai.key").write_text("", encoding="ascii")
        # Fixtures are assembled from pieces so no credential-shaped literal is stored in
        # the repository (the secrets check would otherwise flag this file).
        key_value = "pass" + "word=hunter2abc ok"
        bearer = "Authorization: Bearer " + "abc.def-123456"
        api_key = "key " + "sk-" + "abcdefghijklmnopqrstuv x"
        lines = [f"db {key_value}", bearer, f"leak {sample} end", api_key, f"echoed {gateway_key} end", "plain line"]
        printf = " ".join(f"'{line}'" for line in lines)
        result = self.call(f'SECRET_FILE="{(self.dir / "pw").as_posix()}"\n'
                           f'printf "%s\\n" {printf} | redact_stream')
        self.assertEqual(0, result.returncode, result.stderr)
        for fragment in ("hunter2abc", "abc.def-123456", sample, "sk-" + "abcdefghijklmnopqrstuv", gateway_key):
            self.assertNotIn(fragment, result.stdout)
        self.assertIn("echoed [redacted] end", result.stdout)
        self.assertIn("plain line", result.stdout)

    def test_identity_and_secret_generation(self) -> None:
        """Generate a private 64-hex password once and refuse to overwrite or leak it."""
        (self.dir / ".env.example").write_text("APP_PORT=8080\n")
        result = self.call('mkdir -p .local; SECRET_FILE=.local/secrets/postgres-password\n'
                           'PROJECT=launcher-test\n'
                           'docker() { return 1; }  # no volume exists\n'
                           'ensure_secret; first="$(<"$SECRET_FILE")"; ensure_secret\n'
                           '[ "$first" = "$(<"$SECRET_FILE")" ] && echo same\n'
                           'echo "len=${#first}"; [[ "$first" =~ ^[0-9a-f]{64}$ ]] && echo hex\n'
                           'ensure_identity; echo "$PROJECT"')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("same", result.stdout)
        self.assertIn("len=64", result.stdout)
        self.assertIn("hex", result.stdout)
        self.assertRegex(result.stdout, r"rpg-engine-[0-9a-f]{12}")
        secret = (self.dir / ".local" / "secrets" / "postgres-password").read_text()
        self.assertNotIn(secret, result.stdout + result.stderr)
        self.assertFalse(secret.endswith("\n"))

    def test_missing_secret_with_existing_database_is_refused(self) -> None:
        """A new password must never be generated for an existing database volume."""
        result = self.call('SECRET_FILE=.local/secrets/postgres-password; PROJECT=launcher-test\n'
                           'docker() { return 0; }  # the volume exists\n'
                           '( ensure_secret ) || echo "rc=$?"')
        self.assertIn("rc=1", result.stdout)
        self.assertIn("database volume", result.stderr)
        self.assertFalse((self.dir / ".local" / "secrets" / "postgres-password").exists())

    def test_empty_secret_is_refused_and_untouched(self) -> None:
        """An existing empty file is reported, not silently replaced."""
        secrets_dir = self.dir / "s"
        secrets_dir.mkdir()
        (secrets_dir / "pw").write_text("")
        result = self.call('SECRET_FILE=s/pw; PROJECT=x\n( ensure_secret ) || echo "rc=$?"')
        self.assertIn("rc=1", result.stdout)
        self.assertEqual("", (secrets_dir / "pw").read_text())

    def test_owner_identity_is_created_once_and_exported_with_the_origin(self) -> None:
        """One random version-4 UUID is stored privately, reused unchanged and exported (ADR 0046)."""
        result = self.call('APP_PORT_VALUE=9191\n'
                           'ensure_owner; first="$ENGINE_HTTP_OWNER_ID"; unset ENGINE_HTTP_OWNER_ID\n'
                           'ensure_owner; [ "$first" = "$ENGINE_HTTP_OWNER_ID" ] && echo same\n'
                           'echo "owner=$ENGINE_HTTP_OWNER_ID"; echo "origin=$ENGINE_HTTP_ORIGIN"\n'
                           'env | grep -E "^ENGINE_HTTP_(OWNER_ID|ORIGIN)=" | sort')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("same", result.stdout)
        stored = (self.dir / ".local" / "owner-id").read_text(encoding="ascii")
        self.assertRegex(stored, r"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\n$")
        self.assertIn("owner=" + stored.strip(), result.stdout)
        self.assertIn("origin=http://127.0.0.1:9191", result.stdout)
        # Exported, so Compose interpolates both into the engine's environment.
        self.assertIn("ENGINE_HTTP_ORIGIN=http://127.0.0.1:9191", result.stdout)
        self.assertIn("ENGINE_HTTP_OWNER_ID=" + stored.strip(), result.stdout)
        self.assertEqual(1, result.stdout.count("created owner identity"))

    def test_the_hardware_profile_is_exported_on_one_line(self) -> None:
        """The engine gets the document without line ends; no file, or one too large to be a profile, gives nothing."""
        state = self.dir / ".local"
        state.mkdir()
        snippet = 'export_hardware_profile; env | grep "^ENGINE_INFERENCE_HARDWARE_PROFILE="'
        inherited = {"ENGINE_INFERENCE_HARDWARE_PROFILE": "inherited"}
        missing = self.call(snippet, extra_env=inherited)
        self.assertEqual("ENGINE_INFERENCE_HARDWARE_PROFILE=\n", missing.stdout, missing.stderr)
        for end in ("\n", "\r\n"):
            with self.subTest(end=end):
                (state / "hardware.json").write_text(f'{{{end}  "name": "a \\\\ b $(touch pwned)"{end}}}{end}',
                                                     encoding="utf-8", newline="")
                result = self.call(snippet, extra_env=inherited)
                self.assertEqual('ENGINE_INFERENCE_HARDWARE_PROFILE={  "name": "a \\\\ b $(touch pwned)"}\n',
                                 result.stdout, result.stderr)
        self.assertFalse((self.dir / "pwned").exists())
        (state / "hardware.json").write_text("x" * 16385, encoding="ascii")
        oversized = self.call(snippet)
        self.assertEqual("ENGINE_INFERENCE_HARDWARE_PROFILE=\n", oversized.stdout, oversized.stderr)
        self.assertIn("--models profile", oversized.stderr)

    def test_malformed_owner_identity_is_not_regenerated(self) -> None:
        """A damaged owner file fails loudly; a new owner would not own the saved adventures."""
        (self.dir / ".local").mkdir()
        (self.dir / ".local" / "owner-id").write_text("not-a-uuid\n")
        result = self.call('APP_PORT_VALUE=8080; ( ensure_owner ) || echo "rc=$?"')
        self.assertIn("rc=1", result.stdout)
        self.assertIn("owner-id is malformed", result.stderr)
        self.assertEqual("not-a-uuid\n", (self.dir / ".local" / "owner-id").read_text())

    def test_malformed_identity_is_not_regenerated(self) -> None:
        """A damaged installation id fails loudly; regenerating would orphan volumes."""
        (self.dir / ".local").mkdir()
        (self.dir / ".local" / "installation-id").write_text("not-an-id\n")
        result = self.call('( ensure_identity ) || echo "rc=$?"')
        self.assertIn("rc=1", result.stdout)
        self.assertEqual("not-an-id\n", (self.dir / ".local" / "installation-id").read_text())


if __name__ == "__main__":
    unittest.main()
