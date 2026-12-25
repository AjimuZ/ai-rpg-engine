"""Check `./start.sh --runtime` and what each command does while the second narration runtime is selected (P20.2-E).

Every case runs the launcher in a temporary copy with `docker` replaced by a recording function, so no Docker
is needed, no image is built and no account or provider is contacted. The function also records the two settings
that decide which key directory a container would mount. A function stands in for the terminal test, because a
child process here has no terminal; a real sign-in and the hidden prompt are manual checks.

The key is random and assembled at run time: no credential-shaped literal is stored here.
"""

import os
from pathlib import Path
import secrets
import shlex
import shutil
import socket
import subprocess
import tempfile
import unittest

from test_launcher import BASH


ROOT = Path(__file__).resolve().parents[2]
KEY = "fixture" + "-key-" + secrets.token_hex(16)
FILES = ("start.sh", "compose.yaml", "compose.claude.yaml", "compose.models.yaml", ".env.example")
ACCEPTED = "notice=1 mode={}\n"
OWN_LINES = "# mine\nAPP_PORT=8080\nENGINE_INFERENCE_SLOTS_LIGHT_MODEL=model-a\nENGINE_INFERENCE_SLOTS_LIGHT_EFFORT=low\n"
PLAIN = "compose --file compose.yaml "
SERVICE = PLAIN + "--profile claude "
SELECTED = PLAIN + "--file compose.claude.yaml --profile claude "
NO_KEY = "./.local/claude-no-key"
WITH_KEY = "./.local/secrets/claude"

# Each Compose call is one line: billing mode, key directory, arguments. FIXTURE_RUNNING names the running
# services and FIXTURE_ACCOUNT says whether the account volume exists.
DOCKER_STUB = r'''docker() {
    case "$*" in
        'context show') printf 'fixture\n'; return 0 ;;
        'info --format '*) printf 'linux 29.0.0\n'; return 0 ;;
        'compose version --short') printf '5.0.0\n'; return 0 ;;
        'buildx version') return 0 ;;
        'volume inspect '*_claude_account) [ -n "${FIXTURE_ACCOUNT:-}" ]; return ;;
        'volume inspect '*) return 1 ;;
        'compose --file compose.yaml '*) printf '%s|%s|%s\n' "${CLAUDE_AUTH_MODE:-}" "${CLAUDE_KEYS_DIR:-}" "$*" >>"$FIXTURE_LOG" ;;
        *) printf 'Unexpected Docker call: %s\n' "$*" >&2; return 97 ;;
    esac
    case "$*" in
        *' ps --status running --quiet '*)
            case " ${FIXTURE_RUNNING:-} " in *" ${*: -1} "*) printf 'fixture-id\n' ;; esac ;;
        *' signin-state') printf '%s\n' "${FIXTURE_STATE:-signed-in}" ;;
        *' login') return "${FIXTURE_LOGIN:-0}" ;;
        *' purge') return "${FIXTURE_PURGE:-0}" ;;
        *' logout') return "${FIXTURE_LOGOUT:-0}" ;;
        *' exec -T engine '*gameplay) printf '%s' "${FIXTURE_GAMEPLAY:-200}" ;;
        *' exec -T engine '*) printf '200' ;;
        *' logs '*) printf 'line with '; cat .local/secrets/claude/api-key; printf ' inside\n' ;;
    esac
}
'''


class RuntimeLauncherCase(unittest.TestCase):
    """An installation in a temporary copy of the checkout."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="launcher runtime ")
        self.addCleanup(temporary.cleanup)
        self.checkout = Path(temporary.name)
        for name in FILES:
            shutil.copyfile(ROOT / name, self.checkout / name)
        (self.checkout / "docker-stub.sh").write_text(DOCKER_STUB, encoding="utf-8", newline="\n")
        self.log = self.checkout / "docker.log"
        self.env_file = self.checkout / ".env"
        self.state = self.checkout / ".local"
        self.acknowledgement = self.state / "claude-acknowledged"
        self.key_file = self.state / "secrets" / "claude" / "api-key"
        self.key_file.parent.mkdir(parents=True)
        self.write(self.state / "installation-id", "0123456789ab\n")
        self.write(self.state / "secrets" / "postgres-password", "fixture-password")

    @staticmethod
    def write(path: Path, text: str) -> None:
        """Write a text file with the line ends the launcher writes."""
        path.write_text(text, encoding="utf-8", newline="\n")

    def choose(self, mode: str = "subscription", runtime: str = "claude") -> None:
        """Leave the files of an installation whose owner chose `runtime`, with the notice accepted for `mode`."""
        self.write(self.env_file, f"{OWN_LINES}CLAUDE_AUTH_MODE={mode}\nNARRATION_RUNTIME={runtime}\n")
        self.write(self.acknowledgement, ACCEPTED.format(mode))
        if mode == "api-key":
            self.write(self.key_file, KEY)

    def launch(self, *arguments: str, typed: str = "", terminal: bool = False, **variables: str) -> subprocess.CompletedProcess:
        """Run one launcher command with `typed` on stdin; `calls` then holds its own Compose calls only.

        Every run also proves that the fixture key reached neither the output nor a Docker call.
        """
        self.log.write_bytes(b"")
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = str(probe.getsockname()[1])
        cleared = {"POSTGRES_PASSWORD_FILE", "COMPOSE_PROJECT_NAME", "COMPOSE_PROFILES", "GATEWAY_DESTINATIONS_FILE",
                   "GATEWAY_KEYS_DIR", "MODELS_DIR", "NARRATION_RUNTIME", "CLAUDE_AUTH_MODE", "CLAUDE_KEYS_DIR"}
        environment = {name: value for name, value in os.environ.items()
                       if name not in cleared and not name.startswith("ENGINE_INFERENCE_")}
        environment.update(APP_PORT=port, BASH_ENV=(self.checkout / "docker-stub.sh").as_posix(),
                           FIXTURE_LOG=self.log.as_posix(), **variables)
        script = "\n".join([f'source "{(self.checkout / "start.sh").as_posix()}"',
                            "stdin_is_terminal() { return 0; }" if terminal else "stdin_is_terminal() { return 1; }",
                            "main " + " ".join(shlex.quote(argument) for argument in arguments), ""])
        result = subprocess.run([BASH, "-c", script], cwd=self.checkout, env=environment, input=typed.encode("utf-8"),
                                capture_output=True, timeout=120, check=False)
        output = result.stdout.decode("utf-8", "replace"), result.stderr.decode("utf-8", "replace")
        recorded = self.log.read_text(encoding="utf-8")
        self.assertNotIn(KEY, output[0] + output[1] + recorded)
        self.settings = [tuple(line.split("|", 2)) for line in recorded.splitlines()]
        self.calls = [call for _, _, call in self.settings]
        return subprocess.CompletedProcess(arguments, result.returncode, *output)

    def succeed(self, *arguments: str, **options: object) -> str:
        """Run a command that must succeed and return its standard output."""
        result = self.launch(*arguments, **options)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        return result.stdout

    def refuse(self, *arguments: str, **options: object) -> str:
        """Run a command that must fail with status 1 and return its standard error."""
        result = self.launch(*arguments, **options)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        return result.stderr

    def snapshot(self) -> dict[str, bytes]:
        """Return the content of `.env` and of every private file."""
        paths = [self.env_file, *self.state.rglob("*")]
        return {path.relative_to(self.checkout).as_posix(): path.read_bytes() for path in paths if path.is_file()}

    def position(self, ending: str) -> int:
        """Return the index of the only recorded call with this ending."""
        found = [index for index, call in enumerate(self.calls) if call.endswith(ending)]
        self.assertEqual(1, len(found), (ending, self.calls))
        return found[0]


class RuntimeSelectionTest(RuntimeLauncherCase):
    """What `--runtime` asks, writes, stops and restarts."""

    def test_the_notice_is_shown_and_only_two_lines_of_the_settings_change(self) -> None:
        """The owner's other lines keep their content and order, and a stopped installation stays stopped."""
        self.write(self.env_file, OWN_LINES)
        output = self.succeed("--runtime", "claude", typed="yes\n", terminal=True)
        for text in ("EXPERIMENTAL", "your own Claude plan", "sent to Anthropic",
                     "https://code.claude.com/docs/en/legal-and-compliance", "type yes", "./start.sh --login"):
            self.assertIn(text, output)
        self.assertEqual(OWN_LINES + "CLAUDE_AUTH_MODE=subscription\nNARRATION_RUNTIME=claude\n",
                         self.env_file.read_text(encoding="utf-8"))
        self.assertEqual(ACCEPTED.format("subscription"), self.acknowledgement.read_text(encoding="utf-8"))
        self.assertFalse([call for call in self.calls if " ps " not in call], self.calls)
        self.succeed("--runtime", "codex")
        self.assertEqual(OWN_LINES + "CLAUDE_AUTH_MODE=subscription\nNARRATION_RUNTIME=codex\n",
                         self.env_file.read_text(encoding="utf-8"))

    def test_anything_but_yes_changes_nothing(self) -> None:
        """Neither does a missing terminal, unless the option records the confirmation."""
        self.write(self.env_file, OWN_LINES)
        before = self.snapshot()
        for typed in ("", "\n", "y\n", "YES\n", "yes please\n"):
            with self.subTest(typed=typed):
                self.assertIn("Nothing was changed", self.refuse("--runtime", "claude", typed=typed, terminal=True))
        self.assertIn("--accept-notice", self.refuse("--runtime", "claude", typed="yes\n"))
        self.assertEqual(before, self.snapshot())
        self.assertIn("EXPERIMENTAL", self.succeed("--runtime", "claude", "--accept-notice"))

    def test_an_accepted_notice_counts_for_its_own_billing_only(self) -> None:
        """The same choice asks nothing again; the other billing does."""
        self.choose("subscription")
        self.assertNotIn("EXPERIMENTAL", self.succeed("--runtime", "claude"))
        self.assertIn("--accept-notice", self.refuse("--runtime", "claude", "--api-key"))
        self.assertIn("CLAUDE_AUTH_MODE=subscription\n", self.env_file.read_text(encoding="utf-8"))

    def test_a_key_is_asked_for_once_and_stored_in_its_own_file(self) -> None:
        """Afterwards the runtime may start, and only its container gets the key's directory."""
        output = self.succeed("--runtime", "claude", "--api-key", "--accept-notice", typed=KEY + "\n", terminal=True)
        self.assertIn("billed per token", output)
        self.assertEqual(KEY.encode("ascii"), self.key_file.read_bytes())
        holding = [name for name, content in self.snapshot().items() if KEY.encode("ascii") in content]
        self.assertEqual([".local/secrets/claude/api-key"], holding)
        # Without an option the billing chosen before stays, and the stored key is not asked for again.
        self.succeed("--runtime", "claude")
        self.assertIn("CLAUDE_AUTH_MODE=api-key\n", self.env_file.read_text(encoding="utf-8"))
        self.succeed()
        up = self.settings[self.position("--wait-timeout 300")]
        self.assertEqual(WITH_KEY, up[1])

    def test_a_key_the_runtime_would_refuse_changes_nothing(self) -> None:
        """So does an empty answer, and a host without a terminal cannot type one."""
        before = self.snapshot()
        for typed, terminal in (("\n", True), ("k" * 512 + "\n", True), ("two words\n", True), (KEY + "\n", False)):
            with self.subTest(length=len(typed), terminal=terminal):
                self.refuse("--runtime", "claude", "--api-key", "--accept-notice", typed=typed, terminal=terminal)
        self.assertEqual(before, self.snapshot())

    def test_a_stored_sign_in_ends_before_the_key_is_used(self) -> None:
        """The runtime refuses to start with both, so the client's own sign-out runs first, without the key."""
        self.choose("subscription")
        self.write(self.key_file, KEY)
        self.succeed("--runtime", "claude", "--api-key", "--accept-notice", FIXTURE_ACCOUNT="1")
        out = self.position("claude logout")
        self.assertEqual(("subscription", NO_KEY, SERVICE + "run --rm --no-deps -T claude logout"), self.settings[out])
        self.assertEqual(SERVICE + "rm --stop --force claude", self.calls[out - 1])
        result = self.launch("--runtime", "claude", "--api-key", FIXTURE_ACCOUNT="1", FIXTURE_LOGOUT="1")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("did not confirm a sign-out", result.stderr)

    def test_a_running_installation_restarts_with_its_optional_services(self) -> None:
        """The first runtime stops after the build, and the restart keeps the model server."""
        self.write(self.env_file, OWN_LINES)
        # The stand-in cannot follow the switch, so both runtimes count as running all the time.
        output = self.succeed("--runtime", "claude", "--accept-notice", FIXTURE_STATE="signed-out",
                              FIXTURE_RUNNING="engine postgres codex claude models")
        prefix = SELECTED + "--file compose.models.yaml --profile models "
        build, stop = self.calls.index(prefix + "build"), self.calls.index(PLAIN + "rm --stop --force codex")
        self.assertLess(build, stop)
        self.assertLess(stop, self.calls.index(prefix + "up --detach --no-build --wait --wait-timeout 300"))
        self.assertIn("light=unassigned, standard=unassigned, deliberate=unassigned", output)
        self.assertIn("Run ./start.sh --login", output)
        self.assertNotIn("device-code", output)

    def test_leaving_deletes_the_conversations_and_forgets_the_notice(self) -> None:
        """The service stops first; the sign-in and the key stay."""
        self.choose("api-key")
        self.succeed("--runtime", "codex", FIXTURE_RUNNING="engine postgres claude", FIXTURE_ACCOUNT="1")
        purge = self.position("claude purge")
        self.assertEqual(NO_KEY, self.settings[purge][1])
        self.assertEqual(SERVICE + "rm --stop --force claude", self.calls[purge - 1])
        self.assertLess(purge, self.calls.index(PLAIN + "up --detach --no-build --wait --wait-timeout 300"))
        self.assertEqual("", self.acknowledgement.read_text(encoding="utf-8"))
        self.assertEqual(KEY.encode("ascii"), self.key_file.read_bytes())
        self.succeed(FIXTURE_ACCOUNT="1")
        self.assertFalse([call for call in self.calls if "claude" in call], self.calls)

    def test_a_failed_deletion_is_tried_again_at_the_next_start(self) -> None:
        """It never keeps the other runtime from starting, and a stopped installation is cleaned at once."""
        self.choose()
        result = self.launch("--runtime", "codex", FIXTURE_ACCOUNT="1", FIXTURE_PURGE="65")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("were not all deleted", result.stderr)
        self.assertEqual(ACCEPTED.format("subscription"), self.acknowledgement.read_text(encoding="utf-8"))
        self.succeed(FIXTURE_ACCOUNT="1")
        self.position("claude purge")
        self.assertEqual("", self.acknowledgement.read_text(encoding="utf-8"))

    def test_an_unknown_choice_is_a_usage_error_that_repeats_no_argument(self) -> None:
        """A key typed on the command line must not come back on the screen."""
        for arguments in ([], ["other"], [KEY], ["codex", "--api-key"], ["codex", "--accept-notice"], ["claude", KEY],
                          ["claude", "--api-key", "--subscription"], ["claude", "--api-key", "--api-key"]):
            with self.subTest(count=len(arguments)):
                result = self.launch("--runtime", *arguments)
                self.assertEqual((2, []), (result.returncode, self.calls), result.stderr)
        self.assertFalse(self.env_file.exists())

    def test_a_setting_exported_in_the_shell_is_not_overruled_silently(self) -> None:
        """It would win over the line in `.env`, so the command refuses and names it."""
        before = self.snapshot()
        self.assertIn("NARRATION_RUNTIME is set in this shell",
                      self.refuse("--runtime", "claude", "--accept-notice", NARRATION_RUNTIME="codex"))
        self.assertIn("CLAUDE_AUTH_MODE is set in this shell",
                      self.refuse("--runtime", "claude", "--subscription", "--accept-notice", CLAUDE_AUTH_MODE="api-key"))
        self.assertEqual(before, self.snapshot())

    def test_a_wrong_setting_stops_every_command_until_it_is_corrected(self) -> None:
        """The message names the setting, never its value, and `--runtime` itself still works."""
        for line, name, fix in (("NARRATION_RUNTIME=typo-value", "NARRATION_RUNTIME", ["codex"]),
                                ("NARRATION_RUNTIME=claude\nCLAUDE_AUTH_MODE=typo-value", "CLAUDE_AUTH_MODE",
                                 ["claude", "--accept-notice"])):
            with self.subTest(setting=name):
                self.write(self.env_file, line + "\n")
                error = self.refuse("--status")
                self.assertIn(name, error)
                self.assertNotIn("typo-value", error)
                self.succeed("--runtime", *fix)
                self.assertNotIn("typo-value", self.env_file.read_text(encoding="utf-8"))


class SelectedRuntimeCommandsTest(RuntimeLauncherCase):
    """The other commands while the second runtime is selected."""

    def test_a_start_needs_the_accepted_notice_and_the_key(self) -> None:
        """A line written by hand builds and starts nothing."""
        self.write(self.env_file, "NARRATION_RUNTIME=claude\n")
        self.assertIn("you have not accepted its notice", self.refuse())
        self.assertEqual([], self.calls)
        self.choose("api-key")
        self.key_file.unlink()
        self.assertIn("no API key is stored", self.refuse())
        self.assertEqual([], self.calls)

    def test_a_start_uses_the_overlay_and_no_key(self) -> None:
        """Every call after the selection names it, except the one that stops the first runtime."""
        self.choose()
        self.write(self.key_file, KEY)
        output = self.succeed()
        self.assertIn("narration runtime: claude (experimental, subscription)", output)
        others = [call for call in self.calls if not call.startswith(SELECTED)]
        self.assertEqual([PLAIN + "rm --stop --force codex"], others)
        self.assertEqual({NO_KEY}, {directory for _, directory, _ in self.settings})
        self.assertTrue((self.checkout / NO_KEY).is_dir())

    def test_a_start_of_the_first_runtime_never_names_the_second(self) -> None:
        """An installation that never chose it makes the calls it always made."""
        self.succeed()
        self.assertFalse([call for call in self.calls if "claude" in call or " rm " in call], self.calls)

    def test_sign_in_pauses_the_service_and_verifies_the_result(self) -> None:
        """One container at a time uses the account volume."""
        self.choose()
        output = self.succeed("--login", FIXTURE_RUNNING="claude")
        name = "--name rpg-engine-0123456789ab-claude-login"
        self.assertEqual([SELECTED + call for call in (
            "build claude", "ps --status running --quiet claude", "stop --timeout 35 claude",
            f"run --rm --no-deps -T {name} claude login", f"run --rm --no-deps -T {name} claude signin-state",
            "up --detach --no-build --wait --wait-timeout 120 claude")], self.calls)
        self.assertIn("runtime account: signed in", output)

    def test_a_failed_sign_in_restores_the_service_and_names_another_way(self) -> None:
        """Both a failing client and a client that reports no sign-in count as failed."""
        self.choose()
        for variables in ({"FIXTURE_LOGIN": "1"}, {"FIXTURE_STATE": "signed-out"}):
            with self.subTest(**variables):
                result = self.launch("--login", FIXTURE_RUNNING="claude", **variables)
                self.assertEqual(1, result.returncode)
                self.assertIn("sign-in did not complete", result.stderr)
                self.assertIn("claude run --rm --no-deps claude login", result.stdout)
                self.assertTrue(self.calls[-1].endswith("--wait-timeout 120 claude"), self.calls)

    def test_a_key_has_no_sign_in(self) -> None:
        """The command says where the key is instead of starting the client."""
        self.choose("api-key")
        self.assertIn("API-key billing has no sign-in", self.refuse("--login"))
        self.assertEqual([], self.calls)

    def test_status_reports_the_runtime_and_one_known_word(self) -> None:
        """Any other answer of the container is unknown and is not repeated."""
        self.choose()
        for state, expected in (("signed-in", "runtime account: signed in"), ("signed-out", "NOT signed in"),
                                ("unsupported", "unsupported method"), ("api-key", "billed per token; not verified"),
                                ("other-word", "state unknown")):
            with self.subTest(state=state):
                output = self.succeed("--status", FIXTURE_RUNNING="engine claude", FIXTURE_STATE=state)
                self.assertIn("narration runtime: claude (experimental, subscription)", output)
                self.assertIn(expected, output)
                self.assertNotIn("other-word", output)
                self.assertNotIn("device-code", output)
        waiting = self.launch("--status", FIXTURE_RUNNING="engine claude", FIXTURE_GAMEPLAY="503")
        self.assertEqual(3, waiting.returncode, waiting.stderr)
        self.assertIn("assigned to claude in Settings > Models", waiting.stdout)

    def test_check_reports_a_runtime_that_cannot_start(self) -> None:
        """With the accepted notice the same check passes, and it creates nothing."""
        self.choose()
        before = self.snapshot()
        self.assertIn("narration runtime: claude", self.succeed("--check"))
        self.assertIn(SELECTED + "config --quiet", self.calls)
        self.assertEqual(before, self.snapshot())
        self.assertFalse((self.checkout / NO_KEY).exists())
        self.acknowledgement.unlink()
        self.assertIn("you have not accepted its notice", self.refuse("--check"))

    def test_logs_mask_the_key(self) -> None:
        """`launch` proves that the key itself is absent; the line around it stays."""
        self.choose("api-key")
        output = self.succeed("--logs", "claude", "--no-follow")
        self.assertEqual([SERVICE + "logs --no-color --tail 200 claude"], self.calls)
        self.assertIn("line with [redacted] inside", output)


if __name__ == "__main__":
    unittest.main()
