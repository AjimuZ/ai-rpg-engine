"""Check `./start.sh --models key|budget`: what is written, what is refused and what is never shown.

Every case runs the launcher in a temporary copy with `docker` replaced by a recording function, so no
Docker is needed and nothing contacts a provider. The files it writes are read back with the
gateway's own parser (`docker/gateway/gateway.py`), so a document that these cases accept is one that
the gateway accepts. A function stands in for the terminal test, because a child process here has no
terminal; the hidden prompt in a real terminal is a manual check.

The key is random and assembled at run time: no credential-shaped literal is stored here.
"""

import io
import json
import os
from pathlib import Path
import secrets
import shlex
import shutil
import stat
import subprocess
import tempfile
import unittest

from test_gateway import gateway
from test_launcher import BASH


ROOT = Path(__file__).resolve().parents[2]
KEY = "fixture" + "-key-" + secrets.token_hex(16)
OTHER_KEY = "fixture" + "-other-" + secrets.token_hex(16)
TEXT_LIMITS = (200, 2000)
IMAGE_LIMITS = (20, 200)
COMPOSE = "compose --file compose.yaml --profile gateway "

DOCKER_STUB = r'''docker() {
    printf '%s\n' "$*" >>"$FIXTURE_LOG"
    case "$*" in
        'compose --file compose.yaml --profile gateway ps --status running --quiet gateway')
            printf '%s\n' "${FIXTURE_RUNNING:-}" ;;
        'compose --file compose.yaml --profile gateway restart gateway') return "${FIXTURE_RESTART_STATUS:-0}" ;;
        *) printf 'Unexpected Docker call: %s\n' "$*" >&2; return 97 ;;
    esac
}
'''


class GatewayKeyLauncherTest(unittest.TestCase):
    """The key and limit commands in a temporary copy of the checkout."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="launcher key ")
        self.addCleanup(temporary.cleanup)
        self.checkout = Path(temporary.name)
        shutil.copyfile(ROOT / "start.sh", self.checkout / "start.sh")
        (self.checkout / "docker-stub.sh").write_text(DOCKER_STUB, encoding="utf-8", newline="\n")
        self.log = self.checkout / "docker.log"
        self.log.touch()
        self.state = self.checkout / ".local"
        self.allowlist = self.state / "gateway" / "destinations.json"
        self.keys = self.state / "secrets" / "gateway"

    def models(self, *arguments: str, typed: str = KEY + "\n", terminal: bool = True, prelude: str = "",
               **variables: str) -> subprocess.CompletedProcess:
        """Run `--models ARGUMENTS` with `typed` on stdin, as a terminal unless told otherwise.

        Every run also proves that neither fixture key reached the output or a Docker call. The typed
        text is bytes, because text mode on Windows would add a carriage return.
        """
        cleared = {"APP_PORT", "POSTGRES_PASSWORD_FILE", "COMPOSE_PROJECT_NAME", "COMPOSE_PROFILES",
                   "GATEWAY_DESTINATIONS_FILE", "GATEWAY_KEYS_DIR"}
        environment = {name: value for name, value in os.environ.items() if name not in cleared}
        environment.update(BASH_ENV=(self.checkout / "docker-stub.sh").as_posix(), FIXTURE_LOG=self.log.as_posix(),
                           **variables)
        script = "\n".join([f'source "{(self.checkout / "start.sh").as_posix()}"', prelude,
                            "stdin_is_terminal() { return 0; }" if terminal else "",
                            "main --models " + " ".join(shlex.quote(argument) for argument in arguments), ""])
        result = subprocess.run([BASH, "-c", script], cwd=self.checkout, env=environment, input=typed.encode("utf-8"),
                                capture_output=True, timeout=120, check=False)
        output = result.stdout.decode("utf-8", "replace"), result.stderr.decode("utf-8", "replace")
        for key in (KEY, OTHER_KEY):
            self.assertNotIn(key, output[0] + output[1])
            self.assertNotIn(key, self.log.read_text(encoding="utf-8"))
        return subprocess.CompletedProcess(arguments, result.returncode, *output)

    def succeed(self, *arguments: str, **options: str) -> str:
        """Run a command that must succeed and return its standard output."""
        result = self.models(*arguments, **options)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        return result.stdout

    def calls(self) -> list[str]:
        """Return the recorded Docker calls, one per line."""
        return self.log.read_text(encoding="utf-8").splitlines()

    def destinations(self) -> dict:
        """Return the written destinations as the gateway reads them; a document it refuses fails here."""
        return gateway.load_settings(self.allowlist).destinations

    def loaded_keys(self) -> dict[str, bytes]:
        """Return the keys the gateway would load, by destination."""
        settings = gateway.load_settings(self.allowlist)
        return gateway.load_keys(settings, self.keys, gateway.EventLog(io.StringIO()))

    def limits(self, backend: str) -> tuple[int, int] | None:
        """Return the daily and monthly limits of a written destination."""
        budget = self.destinations()[backend].budget
        return (budget.daily_calls, budget.monthly_calls) if budget is not None else None

    def files_holding(self, key: str) -> list[str]:
        """Return the names of the files of the checkout that hold a key."""
        return sorted(path.name for path in self.checkout.rglob("*")
                      if path.is_file() and key.encode("ascii") in path.read_bytes())

    def snapshot(self) -> dict[str, bytes]:
        """Return the content of every private file."""
        return {path.relative_to(self.state).as_posix(): path.read_bytes()
                for path in self.state.rglob("*") if path.is_file()}

    def test_one_key_serves_text_and_images(self) -> None:
        """`openai` writes two destinations with their own limits, and one file holds the key."""
        output = self.succeed("key", "set", "openai")
        found = self.destinations()
        self.assertEqual({"openai-compatible", "openai-images"}, set(found))
        for backend, destination in found.items():
            self.assertEqual(backend, destination.protocol)
            self.assertEqual(("https", "api.openai.com", 443), destination.origin)
            self.assertEqual("/v1", destination.base_path)
            self.assertEqual(("openai.key", "Authorization", "Bearer "),
                             (destination.key.file, destination.key.header, destination.key.prefix))
        self.assertEqual((TEXT_LIMITS, IMAGE_LIMITS), (self.limits("openai-compatible"), self.limits("openai-images")))
        self.assertEqual(dict.fromkeys(found, KEY.encode("ascii")), self.loaded_keys())
        self.assertEqual(["openai.key"], self.files_holding(KEY))
        self.assertIn("--with-api", output)
        self.assertIn("Settings > Models", output)

    def test_the_messages_api_gets_its_version_and_the_named_workspace(self) -> None:
        """The version header is fixed; the workspace header appears only when named."""
        self.succeed("key", "set", "anthropic")
        destination = self.destinations()["anthropic-api"]
        self.assertEqual(("https", "api.anthropic.com", 443), destination.origin)
        self.assertEqual((("anthropic-version", "2026-10-21"),), destination.headers)
        self.assertEqual(TEXT_LIMITS, self.limits("anthropic-api"))
        self.succeed("key", "set", "anthropic", "--workspace=workspace_fixture", "--daily", "5", "--monthly=50")
        destination = self.destinations()["anthropic-api"]
        self.assertEqual({"anthropic-version": "2026-10-21", "anthropic-workspace-id": "workspace_fixture"},
                         dict(destination.headers))
        self.assertEqual((5, 50), self.limits("anthropic-api"))

    def test_a_compatible_server_keeps_its_own_path(self) -> None:
        """The address is split into origin and base path; each of the two services writes one backend."""
        self.succeed("key", "set", "compatible", "--url", "https://relay.example/api/v1/")
        self.succeed("key", "set", "images-compatible", "--url", "https://pictures.example:8443", typed=OTHER_KEY + "\n")
        found = self.destinations()
        self.assertEqual({"openai-compatible", "openai-images"}, set(found))
        self.assertEqual((("https", "relay.example", 443), "/api/v1"),
                         (found["openai-compatible"].origin, found["openai-compatible"].base_path))
        self.assertEqual((("https", "pictures.example", 8443), "/v1"),
                         (found["openai-images"].origin, found["openai-images"].base_path))
        self.assertEqual({"openai-compatible": KEY.encode("ascii"), "openai-images": OTHER_KEY.encode("ascii")},
                         self.loaded_keys())
        self.assertEqual((TEXT_LIMITS, IMAGE_LIMITS), (self.limits("openai-compatible"), self.limits("openai-images")))

    def test_a_server_of_the_owner_needs_no_key_no_limit_and_no_terminal(self) -> None:
        """Plain http is for the owner's own server; a key goes there only when explicitly allowed."""
        self.succeed("key", "set", "compatible", "--url", "http://host.docker.internal:11434", "--no-key", terminal=False)
        self.succeed("key", "set", "a1111", "--url", "http://host.docker.internal:7860/", terminal=False)
        found = self.destinations()
        self.assertEqual(("http", "host.docker.internal", 11434), found["openai-compatible"].origin)
        self.assertEqual(("http", "host.docker.internal", 7860), found["a1111-http"].origin)
        for destination in found.values():
            self.assertIsNone(destination.key)
            self.assertIsNone(destination.budget)
        self.assertEqual([], self.files_holding(KEY))
        self.succeed("key", "set", "a1111", "--url", "http://host.docker.internal:7860", "--with-key", "--allow-plaintext-key")
        self.assertEqual({"a1111-http": KEY.encode("ascii")}, self.loaded_keys())

    def test_a_refused_command_line_changes_nothing_and_is_not_repeated(self) -> None:
        """Usage errors come before the prompt, and none shows what was typed: it may be a key."""
        cases = [[], [KEY], ["set"], ["set", KEY], ["set", "openai", KEY], ["set", "openai", "--key=" + KEY],
                 ["set", "openai", "--url", "https://relay.example"], ["set", "openai", "--daily", "5", "--monthly", "9"],
                 ["set", "anthropic", "--daily", "5"], ["set", "anthropic", "--daily", "0", "--monthly", "5"],
                 ["set", "anthropic", "--daily", "5", "--monthly", "1000000000"],
                 ["set", "anthropic", "--daily", "5", "--daily", "6", "--monthly", "7"],
                 ["set", "anthropic", "--workspace", "a b"], ["set", "anthropic", "--workspace"],
                 ["set", "compatible"], ["set", "a1111", "--no-key"],
                 ["set", "a1111", "--url", "http://images.example:7860/sdapi"],
                 ["set", "a1111", "--url", "http://images.example:7860/other"],
                 ["set", "a1111", "--url", "http://images.example:7860", "--with-key"], ["list", KEY], ["remove"],
                 ["remove", KEY], ["remove", "codex"], ["remove", "openai-images", "openai-compatible"]]
        cases += [["set", "compatible", "--url", url] for url in (
            "", "relay.example", "ftp://relay.example", "https://user:" + KEY + "@relay.example/v1",
            "https://relay.example/v1?key=" + KEY, "https://relay.example/v1#" + KEY, 'https://relay.example/"', "https://relay.example/a b",
            "https://relay.example/v1/chat/completions", "https://relay.example//v1", "https://relay.example/../v1",
            "https://relay.example:0", "https://relay.example:65536", "http://localhost:1234", "http://127.0.0.1:1234",
            # A key over plain http needs the explicit permission.
            "http://relay.example/v1")]
        for arguments in cases:
            with self.subTest(arguments=[argument.replace(KEY, "<key>") for argument in arguments]):
                result = self.models("key", *arguments)
                self.assertEqual(2, result.returncode, result.stdout + result.stderr)
                self.assertNotIn("paste the key", result.stdout)
                self.assertFalse(self.state.exists())
                self.assertEqual([], self.calls())

    def test_a_refused_key_changes_nothing(self) -> None:
        """No terminal, no key, a short one, or one with a character that no key has."""
        for typed in ("", "\n", "short\n", "two words here\n", "a\ttab-inside\n", "\u00e8" * 10 + "\n", "x" * 8193 + "\n"):
            with self.subTest(typed=typed[:20]):
                result = self.models("key", "set", "openai", typed=typed)
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn("Nothing was changed", result.stderr)
                self.assertFalse(self.state.exists())
                if typed.strip():
                    self.assertNotIn(typed.strip(), result.stdout + result.stderr)
        piped = self.models("key", "set", "openai", terminal=False)
        self.assertEqual(1, piped.returncode)
        self.assertIn("needs a terminal", piped.stderr)
        self.assertFalse(self.state.exists())

    def test_a_carriage_return_is_not_part_of_the_key(self) -> None:
        """A Windows terminal may deliver CR LF, which would make every header invalid."""
        self.succeed("key", "set", "anthropic", typed=KEY + "\r\n")
        self.assertEqual({"anthropic-api": KEY.encode("ascii")}, self.loaded_keys())

    def test_a_new_key_replaces_the_old_one_and_keeps_the_limits(self) -> None:
        """Changing a key must not silently reopen spending that the owner had limited."""
        self.succeed("key", "set", "openai")
        output = self.succeed("budget", "openai-compatible", "--daily", "7", "--monthly", "70")
        self.assertIn("at most 7 calls a day and 70 a month", output)
        self.succeed("key", "set", "openai", typed=OTHER_KEY + "\n")
        self.assertEqual(((7, 70), IMAGE_LIMITS), (self.limits("openai-compatible"), self.limits("openai-images")))
        self.assertEqual([], self.files_holding(KEY))
        self.assertEqual(["openai.key"], self.files_holding(OTHER_KEY))

    def test_limits_do_not_follow_a_backend_to_another_address(self) -> None:
        """A generous limit for the owner's server must not reach a paid service, and its key is erased."""
        self.succeed("key", "set", "compatible", "--url", "https://relay.example", "--daily", "900000", "--monthly", "900000")
        output = self.succeed("key", "set", "openai", typed=OTHER_KEY + "\n")
        self.assertEqual(TEXT_LIMITS, self.limits("openai-compatible"))
        self.assertIn("erased the key in compatible.key", output)
        self.assertEqual([], self.files_holding(KEY))
        self.succeed("key", "set", "compatible", "--url", "http://host.docker.internal:11434", "--no-key")
        self.assertIsNone(self.limits("openai-compatible"))
        # The images destination still uses the shared key.
        self.assertEqual({"openai-images": OTHER_KEY.encode("ascii")}, self.loaded_keys())

    def test_limits_can_be_added_changed_and_only_for_a_configured_service(self) -> None:
        """The rest of the destination stays as it was; a backend that is absent or never metered is refused."""
        self.succeed("key", "set", "compatible", "--url", "http://host.docker.internal:11434/api", "--no-key")
        before = self.destinations()["openai-compatible"]
        for limits in ((3, 30), (4, 40)):
            self.succeed("budget", "openai-compatible", "--daily", str(limits[0]), "--monthly", str(limits[1]))
            after = self.destinations()["openai-compatible"]
            self.assertEqual(limits, self.limits("openai-compatible"))
            self.assertEqual((before.origin, before.base_path, before.key), (after.origin, after.base_path, after.key))
        content = self.snapshot()
        missing = self.models("budget", "anthropic-api", "--daily", "3", "--monthly", "30")
        self.assertEqual(1, missing.returncode)
        self.assertIn("anthropic-api is not configured", missing.stderr)
        for arguments in (["a1111-http", "--daily", "3", "--monthly", "30"], ["openai-compatible"], [],
                          ["openai-compatible", "--daily", "3"], ["openai-compatible", "3", "30"]):
            with self.subTest(arguments=arguments):
                self.assertEqual(2, self.models("budget", *arguments).returncode)
        self.assertEqual(content, self.snapshot())

    def test_removing_a_backend_erases_a_key_only_when_nothing_uses_it(self) -> None:
        """Two backends share one key, so the first removal keeps it and the second erases it."""
        self.succeed("key", "set", "openai")
        self.succeed("key", "remove", "openai-compatible")
        self.assertEqual({"openai-images": KEY.encode("ascii")}, self.loaded_keys())
        output = self.succeed("key", "remove", "openai-images")
        self.assertIn("erased the key in openai.key", output)
        self.assertEqual({}, self.destinations())
        self.assertEqual([], self.files_holding(KEY))
        again = self.models("key", "remove", "openai-images")
        self.assertEqual(1, again.returncode)
        self.assertIn("is not configured", again.stderr)
        self.assertIn("no hosted service is configured", self.succeed("key", "list"))

    def test_files_managed_by_hand_are_left_alone(self) -> None:
        """An edited allowlist or a path setting stops every change; an emptied file starts over."""
        self.succeed("key", "set", "openai")
        written = self.allowlist.read_bytes()
        document = json.loads(written)
        document["max_in_flight"] = 4
        self.allowlist.write_text(json.dumps(document), encoding="utf-8")
        edited = self.snapshot()
        changes = (["key", "set", "anthropic"], ["key", "remove", "openai-images"],
                   ["budget", "openai-images", "--daily", "3", "--monthly", "30"])
        for arguments in changes:
            with self.subTest(arguments=arguments):
                result = self.models(*arguments)
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn("by hand", result.stderr)
                self.assertNotIn("paste the key", result.stdout)
                self.assertEqual(edited, self.snapshot())
        self.assertIn("by hand", self.succeed("key", "list"))
        self.allowlist.write_bytes(b"")
        self.succeed("budget", "openai-images", "--daily", "3", "--monthly", "30")
        self.assertEqual({"openai-compatible", "openai-images"}, set(self.destinations()))
        for name in ("GATEWAY_DESTINATIONS_FILE", "GATEWAY_KEYS_DIR"):
            with self.subTest(setting=name):
                self.assertEqual(1, self.models("key", "remove", "openai-images", **{name: "./elsewhere"}).returncode)

    def test_the_list_says_where_a_key_goes_and_whether_it_is_there(self) -> None:
        """One line per backend, and a missing key is visible before a start."""
        self.succeed("key", "set", "openai")
        lines = self.succeed("key", "list", terminal=False).splitlines()
        self.assertEqual(["start.sh: openai-compatible: https://api.openai.com/v1, key stored, at most 200 calls a day and 2000 a month",
                          "start.sh: openai-images: https://api.openai.com/v1, key stored, at most 20 calls a day and 200 a month"],
                         lines)
        (self.keys / "openai.key").write_bytes(b"")
        self.assertEqual(2, self.succeed("key", "list").count("key MISSING"))
        self.assertEqual([], self.calls())

    def test_a_running_gateway_is_restarted_after_the_files_are_written(self) -> None:
        """It reads its files once at start; a failed restart is reported without undoing the change."""
        self.assertIn("--with-api starts it", self.succeed("key", "set", "openai", FIXTURE_RUNNING="0123abcd"))
        self.assertEqual([], self.calls(), "without an installation there is nothing to restart")
        (self.state / "installation-id").write_text("0123456789ab\n", encoding="ascii", newline="\n")
        self.succeed("key", "set", "openai")
        self.assertNotIn(COMPOSE + "restart gateway", self.calls())
        self.succeed("key", "set", "openai", FIXTURE_RUNNING="0123abcd")
        self.assertEqual(COMPOSE + "restart gateway", self.calls()[-1])
        failed = self.models("key", "remove", "openai-images", FIXTURE_RUNNING="0123abcd", FIXTURE_RESTART_STATUS="1")
        self.assertEqual(1, failed.returncode)
        self.assertIn("the change is saved, but the gateway did not restart", failed.stderr)
        self.assertEqual({"openai-compatible"}, set(self.destinations()))

    def test_a_damaged_installation_id_stops_the_change_before_the_prompt(self) -> None:
        """The restart needs the installation, so its identity is checked while nothing has changed yet."""
        self.state.mkdir()
        (self.state / "installation-id").write_text("not-an-id\n", encoding="ascii")
        result = self.models("key", "set", "openai")
        self.assertEqual(1, result.returncode)
        self.assertIn("installation-id is malformed", result.stderr)
        self.assertNotIn("paste the key", result.stdout)
        self.assertEqual({"installation-id"}, set(self.snapshot()))

    @unittest.skipIf(os.name == "nt", "NTFS does not keep POSIX modes")
    def test_the_container_can_read_the_files_that_other_accounts_cannot_reach(self) -> None:
        """Under umask 077 the mounted directory and files are world-readable, below one that is not."""
        self.succeed("key", "set", "openai", prelude="umask 077")
        modes = {path: stat.S_IMODE((self.state / path).stat().st_mode)
                 for path in ("secrets", "secrets/gateway", "secrets/gateway/openai.key", "gateway/destinations.json")}
        self.assertEqual({"secrets": 0o700, "secrets/gateway": 0o755, "secrets/gateway/openai.key": 0o644,
                          "gateway/destinations.json": 0o644}, modes)


if __name__ == "__main__":
    unittest.main()
