"""Check the second narration runtime's socket server without Docker, an account or the real client.

Input is `docker/claude-runtime/runtime_server.py`. The rules that need no process run on every host:
the start guard, the request header, the sign-in word, the image's pins and its file list. The relay
runs over a real Unix socket and real process groups, so those cases need a POSIX host and are skipped
elsewhere. Their supervisor is a scripted shell file that plays the client; the deletion of transcripts
goes to the real `supervise.sh`. So they prove what the server forwards, stops and deletes, and nothing
about the real client, which `test_claude_runtime_container.py` and `tools/runtime_probe` cover.
"""

import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import signal
import socket
import sys
import tempfile
import textwrap
import threading
import time
import types
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
CONTEXT = ROOT / "docker" / "claude-runtime"
SOURCE = CONTEXT / "runtime_server.py"
SUPERVISOR = CONTEXT / "supervisor" / "supervise.sh"
PROFILE_TEST = ROOT / "tools" / "runtime_probe" / "test_claude_profile.py"
SENTINEL = "sentinel-key-" + secrets.token_hex(16)
TASK = "2f0c1d3e-0000-4000-8000-000000000001"
SESSION = "77abf8e2-0000-4000-8000-000000000002"
OTHER = "77abf8e2-0000-4000-8000-000000000003"
SCHEMA = b'{"type":"object"}'
VERSION = "2.1.323"
POSIX = os.name == "posix" and hasattr(socket, "AF_UNIX")

# Plays the supervisor and the client in one: the first word of the prompt selects the behavior.
FAKE = textwrap.dedent('''\
    #!/bin/sh
    if [ "$1" = retire ]; then exec /bin/sh "@REAL@" "$@"; fi
    prompt=$(cat)
    env | sort > "@RECORD@/environment"
    printf '%s\\n' "$@" > "@RECORD@/arguments"
    printf '%s' "$prompt" > "@RECORD@/prompt"
    cp "$SUPERVISOR_SCHEMA_DIR/$5.json" "@RECORD@/schema"
    case $prompt in
      complete*) printf '{"type":"system",  "n": 1}\\n{"type":"result","text":"caff\\303\\250"}\\n' ;;
      slow*) trap 'echo "{\\"type\\":\\"result\\"}"; exit 130' INT
             echo '{"type":"system"}'; while :; do sleep 0.05; done ;;
      stubborn*) trap '' INT TERM; echo '{"type":"system"}'; while :; do sleep 0.05; done ;;
      garbage*) echo 'not json'; sleep 30 ;;
      list*) echo '[1]'; sleep 30 ;;
      cut*) printf '{"type":"system"}\\n{"type":' ;;
      long*) head -c 1100000 /dev/zero | tr '\\0' a; sleep 30 ;;
      flood*) line=$(head -c 60000 /dev/zero | tr '\\0' a); while :; do echo "{\\"pad\\":\\"$line\\"}"; done ;;
      refuse*) echo 'supervisor-refused model' >&2; exit 64 ;;
      guard*) echo 'supervisor-guard api-credentials-in-subscription-mode' >&2; exit 66 ;;
      pose*) echo 'supervisor-refused model' >&2; exit 1 ;;
      secret*) echo '@SENTINEL@' >&2; echo '{"type":"result"}'; exit 1 ;;
      denied*) echo '{"type":"assistant","error":"authentication_failed"}'; exit 1 ;;
      orphan*) sleep 30 & echo $! > "@RECORD@/helper"; echo '{"type":"result"}' ;;
    esac
''')


def load_server() -> types.ModuleType:
    """Load the server by path, because `docker/` is no package."""
    specification = importlib.util.spec_from_file_location("runtime_server", SOURCE)
    module = importlib.util.module_from_spec(specification)
    # Its dataclass looks its module up while the class is created.
    sys.modules["runtime_server"] = module
    specification.loader.exec_module(module)
    return module


server = load_server()


def header(operation: str = "run", **changes: object) -> dict:
    """Return a valid header of one operation with `changes` applied; a None value removes the member."""
    members = {"v": 1, "op": operation}
    if operation == "run":
        members |= {"task": TASK, "session": "none", "model": "claude-sonnet-5-5", "effort": "high",
                    "schemaBytes": len(SCHEMA), "promptBytes": 1}
    if operation == "retire":
        members["session"] = SESSION
    members |= changes
    return {name: value for name, value in members.items() if value is not None}


class RuntimeCase(unittest.TestCase):
    """A temporary layout that the start guard accepts."""

    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        for name in ("home", "workspace", "schemas", "record"):
            (root / name).mkdir()
        self.root = root
        self.layout = self.layout_with("subscription", None)
        # Log lines go to stderr; every case that reads them checks this list.
        self.logged: list[str] = []
        patcher = mock.patch.object(server, "log", self.logged.append)
        patcher.start()
        self.addCleanup(patcher.stop)

    def layout_with(self, mode: str, key_file: Path | None):
        """Return the case's layout for one sign-in mode."""
        return server.Layout(home=self.root / "home", workspace=self.root / "workspace", socket=self.root / "runtime.sock",
                             schemas=self.root / "schemas", supervisor=self.root / "supervise.sh", client="/nonexistent/client",
                             pairs=CONTEXT / "qualified-pairs.txt", mode=mode, key_file=key_file, version=VERSION)

    def write(self, name: str, content: str = "x") -> Path:
        """Write one file below the case's root, creating its directories."""
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8", newline="\n")
        return path


class GuardTest(RuntimeCase):
    """The start is refused beside anything that would change the account, the endpoint or the client's behavior."""

    def test_a_clean_volume_with_the_clients_own_state_is_accepted(self) -> None:
        """State files that the probe saw the client keep are no reason to refuse."""
        self.write("home/.claude.json", '{"mcpServers":{},"projects":{"/var":{"mcpServers":{}}}}')
        self.write("home/.claude/backups/.claude.json.backup.1")
        self.write("home/.claude/.credentials.json")
        (self.root / "home/.claude/plugins").mkdir()
        self.assertEqual([], server.guard(self.layout, {"PATH": "/usr/bin", "RUNTIME_CLIENT_VERSION": VERSION}))

    def test_each_foreign_variable_stops_the_start(self) -> None:
        """Keys, tokens, endpoints and cloud settings are refused by prefix, whatever their value."""
        for name in ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_BASE_URL", "ANTHROPIC_PROFILE",
                     "CLAUDE_CODE_OAUTH_TOKEN", "CLAUDE_CONFIG_DIR", "AWS_PROFILE", "GOOGLE_APPLICATION_CREDENTIALS",
                     "AZURE_CLIENT_ID", "VERTEX_REGION", "CLOUD_ML_REGION"):
            with self.subTest(variable=name):
                self.assertEqual(["environment"], server.guard(self.layout, {name: ""}))

    def test_each_inherited_file_is_named_by_a_fixed_word(self) -> None:
        """Settings, instructions, extensions, servers and a Console profile are not the engine's configuration."""
        cases = {name: "home-settings" for name in server.SETTINGS_FILES}
        cases |= {f".claude/{name}/planted.md": "home-extensions" for name in server.EXTENSION_DIRECTORIES}
        cases |= {".config/anthropic/profile.json": "profile"}
        for name, word in cases.items():
            with self.subTest(file=name):
                path = self.write("home/" + name)
                self.assertEqual([word], server.guard(self.layout, {}))
                path.unlink()
                if name.startswith(".config"):
                    path.parent.rmdir()
        self.write("workspace/CLAUDE.md")
        self.assertEqual(["workspace"], server.guard(self.layout, {}))

    def test_the_clients_state_file_may_not_name_servers_or_a_key_helper(self) -> None:
        """A damaged file is refused too, because what the client would read from it is unknown."""
        for content in ('{"mcpServers":{"a":{}}}', '{"projects":{"/var":{"mcpServers":{"a":{}}}}}', '{"apiKeyHelper":"/bin/x"}',
                        "[]", "{", '{"projects":[1]}', '{"projects":{"/var":1}}'):
            with self.subTest(content=content):
                self.write("home/.claude.json", content)
                self.assertEqual(["home-servers"], server.guard(self.layout, {}))

    def test_the_two_sign_in_modes_exclude_each_other(self) -> None:
        """A key in subscription mode and a login in API-key mode both stop the start."""
        key = self.write("keys/api-key", SENTINEL + "\n")
        self.assertEqual(["api-key-in-subscription-mode"], server.guard(self.layout_with("subscription", key), {}))
        paid = self.layout_with("api-key", key)
        self.assertEqual([], server.guard(paid, {}))
        self.write("home/.claude/.credentials.json")
        self.assertEqual(["login-in-api-key-mode"], server.guard(paid, {}))
        self.assertEqual(["auth-mode"], server.guard(self.layout_with("", None), {}))

    def test_a_key_file_holds_one_printable_line(self) -> None:
        """An empty, absent, oversized, spaced or two-line file is refused without repeating it."""
        for content in ("", "\n", "a b", "a\nb\n", "a\r\n", "a" * 513, "è"):
            with self.subTest(content=content[:10]):
                key = self.write("keys/api-key", content)
                self.assertEqual(["api-key-file"], server.guard(self.layout_with("api-key", key), {}))
        for absent in (None, self.root / "keys" / "absent"):
            self.assertEqual(["api-key-file"], server.guard(self.layout_with("api-key", absent), {}))

    @unittest.skipUnless(POSIX, "symbolic links need a POSIX host")
    def test_a_dangling_link_counts_as_present(self) -> None:
        """A link planted now could point at a real file later."""
        (self.root / "home/.claude").mkdir()
        (self.root / "home/.claude/settings.json").symlink_to(self.root / "absent")
        (self.root / "home/.claude/hooks").symlink_to(self.root / "absent")
        (self.root / "home/.claude.json").symlink_to(self.root / "absent")
        self.assertEqual(["home-settings", "home-extensions", "home-servers"], server.guard(self.layout, {}))

    def test_a_refused_start_names_words_only_and_never_serves(self) -> None:
        """The exit status is the configuration one, and neither the value nor the path is printed."""
        self.write("home/.claude/settings.json", SENTINEL)
        status = server.command_serve(self.layout, {"ANTHROPIC_API_KEY": SENTINEL})
        self.assertEqual(78, status)
        self.assertEqual(["refusing to start: environment", "refusing to start: home-settings"], self.logged)
        self.assertFalse(self.layout.socket.exists())

    def test_another_client_version_stops_the_start(self) -> None:
        """Only the exact version followed by a space counts, so 2.1.3230 is another client."""
        for answer in (None, (1, b"2.1.323 (x)"), (0, b"2.1.3230 (x)"), (0, b"2.1.324 (x)"), (0, b"")):
            with self.subTest(answer=answer), mock.patch.object(server, "ask_client", return_value=answer):
                self.logged.clear()
                self.assertEqual(78, server.command_serve(self.layout, {}))
                self.assertEqual(["refusing to start: client-version"], self.logged)
        with mock.patch.object(server, "ask_client", return_value=(0, b"2.1.323 (Claude Code)\n")):
            self.assertTrue(server.pinned_client(self.layout))

    def test_api_key_mode_has_no_sign_in_command(self) -> None:
        """The client's sign-in and sign-out are never started beside a key."""
        key = self.write("keys/api-key", SENTINEL)
        for action in ("login", "logout"):
            with self.subTest(action=action), mock.patch.object(server.os, "execve") as started:
                self.assertEqual(78, server.command_account(self.layout_with("api-key", key), {}, action))
                started.assert_not_called()


class HeaderTest(unittest.TestCase):
    """A request header is a closed object of version 1."""

    def refused(self, raw: bytes) -> str:
        """Return the word one header is refused with."""
        with self.assertRaises(server.Refusal) as refusal:
            server.parse_header(raw)
        return refusal.exception.reason

    def test_each_operation_accepts_exactly_its_members(self) -> None:
        """A missing or additional member refuses every operation."""
        for operation in ("status", "purge", "retire", "run"):
            valid = header(operation)
            with self.subTest(operation=operation):
                self.assertEqual(valid, server.parse_header(json.dumps(valid).encode()))
                self.assertEqual("header", self.refused(json.dumps(valid | {"extra": 1}).encode()))
                for name in set(valid) - {"v", "op"}:
                    self.assertEqual("header", self.refused(json.dumps(header(operation, **{name: None})).encode()))

    def test_another_version_is_told_apart_from_a_malformed_header(self) -> None:
        """The engine reports a version difference as such."""
        self.assertEqual("version", self.refused(json.dumps(header("status", v=2)).encode()))
        for raw in (b"", b"[]", b"{", b'{"v":true,"op":"status"}', b'{"v":1.0,"op":"status"}', b'{"op":"status"}',
                    b'{"v":1,"op":"start"}', b'{"v":1,"op":["status"]}', b'{"v":1,"v":1,"op":"status"}', b"\xff"):
            with self.subTest(raw=raw):
                self.assertEqual("header", self.refused(raw))

    def test_each_task_value_is_matched_whole(self) -> None:
        """Nothing that could be read as an option, a path or an unbounded size passes."""
        for name, value in (("task", TASK.upper()), ("task", "../settings"), ("task", TASK + "\n"), ("session", "new:"),
                            ("session", "resume:../x"), ("session", "none "), ("session", ["none"]), ("model", "--version"),
                            ("model", "claude-"), ("model", "claude-x y"), ("model", "claude-" + "a" * 59), ("effort", "extreme"),
                            ("effort", 1), ("schemaBytes", 0), ("schemaBytes", 65537), ("schemaBytes", True),
                            ("schemaBytes", "1"), ("promptBytes", 0), ("promptBytes", 262145), ("promptBytes", 1.5)):
            with self.subTest(member=name, value=value):
                self.assertEqual("header", self.refused(json.dumps(header(**{name: value})).encode()))
        for session in ("none", "new:" + SESSION, "resume:" + SESSION):
            self.assertEqual(session, server.parse_header(json.dumps(header(session=session)).encode())["session"])

    def test_a_body_is_one_json_object_and_utf8_text(self) -> None:
        """A schema of another shape would reach the client as an argument, so it is refused first."""
        server.check_body(SCHEMA, "perché".encode())
        for schema, prompt in ((b"[]", b"x"), (b"{", b"x"), (b"\xff", b"x"), (SCHEMA, b"\xff")):
            with self.subTest(schema=schema, prompt=prompt), self.assertRaises(server.Refusal) as refusal:
                server.check_body(schema, prompt)
            self.assertEqual("body", refusal.exception.reason)


class SignInTest(RuntimeCase):
    """The sign-in state is one word taken from two members of the client's own answer."""

    def test_each_answer_of_the_client_becomes_one_word(self) -> None:
        """An account name in the answer goes nowhere, and an unknown method is not taken for a sign-in."""
        def answer(code: int, **members: object) -> tuple[int, bytes]:
            return code, json.dumps({"email": SENTINEL, **members}).encode()
        cases = [((0, b"no json"), ("unknown", None)), (None, ("unknown", None)), ((0, b"[]"), ("unknown", None)),
                 (answer(1, authMethod="none"), ("signed-out", None)), ((1, b""), ("signed-out", None)),
                 (answer(0, authMethod="none"), ("signed-out", None)), (answer(2, authMethod="claude.ai"), ("unknown", None)),
                 (answer(0), ("unknown", None)), (answer(0, authMethod="claude.ai"), ("signed-in", None)),
                 (answer(0, authMethod="claude.ai", loginExpiresAt="2027-01-02T03:04:05.678Z"), ("signed-in", "2027-01-02T03:04:05.678Z")),
                 (answer(0, authMethod="claude.ai", loginExpiresAt=SENTINEL), ("signed-in", None)),
                 (answer(0, authMethod="claude.ai", loginExpiresAt=1800000000), ("signed-in", None))]
        cases += [(answer(0, authMethod=method), ("unsupported", None))
                  for method in ("oauth_token", "api_key", "api_key_helper", "third_party")]
        for given, expected in cases:
            with self.subTest(answer=given):
                self.assertEqual(expected, server.sign_in_state(given))
                self.assertIn(expected[0], server.SIGNIN_WORDS)

    def test_api_key_mode_asks_the_client_nothing(self) -> None:
        """There is no sign-in to report, and the word says so."""
        ask = mock.Mock()
        state = server.SignIn(self.layout_with("api-key", None), ask)
        state.refresh()
        ask.assert_not_called()
        self.assertEqual(("api-key", None), state.read())

    def test_the_state_is_refreshed_after_a_suspicion_but_never_beside_a_task(self) -> None:
        """The watcher waits for the running task to end before it starts the client again."""
        asked, stopping, busy = threading.Event(), threading.Event(), threading.Event()

        def ask(*_: object) -> tuple[int, bytes]:
            asked.set()
            return 1, b""
        state = server.SignIn(self.layout, ask)
        busy.set()
        with mock.patch.object(server, "TICK_SECONDS", 0.01):
            watcher = threading.Thread(target=state.watch, args=(busy.is_set, stopping), daemon=True)
            watcher.start()
            state.suspect()
            self.assertFalse(asked.wait(0.2))
            busy.clear()
            self.assertTrue(asked.wait(5))
            stopping.set()
            state.suspect()
            watcher.join(5)
        self.assertFalse(watcher.is_alive())
        self.assertEqual(("signed-out", None), state.read())


class ImageFileTest(unittest.TestCase):
    """The image's inputs stay pinned, few and in step with what the runtime probe qualified."""

    def test_the_final_base_is_the_gateways_and_every_copied_file_is_admitted(self) -> None:
        """The ignore file admits exactly what the Dockerfile copies."""
        text = (CONTEXT / "Dockerfile").read_text(encoding="utf-8")
        gateway = (ROOT / "docker" / "gateway" / "Dockerfile").read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^FROM (\S+)", gateway, re.M)[-1], re.findall(r"^FROM (\S+)", text, re.M)[-1])
        lines = [line for line in (CONTEXT / ".dockerignore").read_text(encoding="utf-8").splitlines()
                 if line and not line.startswith("#")]
        self.assertEqual("**", lines[0])
        admitted = {line[1:] for line in lines if line.startswith("!") and not line.endswith("/")}
        present = {path.relative_to(CONTEXT).as_posix() for path in CONTEXT.rglob("*")
                   if path.is_file() and path.suffix != ".pyc"}
        self.assertEqual(present - {".dockerignore"}, admitted)
        self.assertIn('ENTRYPOINT ["python", "-I", "-B", "/opt/claude-runtime/runtime_server.py"]\nCMD ["serve"]\n', text)
        self.assertIn("\nUSER 10001:10001\n", text)

    def test_the_image_sets_no_variable_that_its_own_guard_refuses(self) -> None:
        """Otherwise the packaged runtime could never start."""
        text = (CONTEXT / "Dockerfile").read_text(encoding="utf-8")
        final = text[text.rindex("\nFROM "):]
        names = re.findall(r"(?m)^(?:ENV |    )([A-Z_]+)=", final)
        self.assertEqual(["HOME", "RUNTIME_CLIENT_VERSION"], names)
        self.assertFalse([name for name in names if name.startswith(server.FOREIGN_VARIABLES)])

    def test_the_qualified_pairs_are_the_ones_the_probe_found_ready(self) -> None:
        """A pair whose effort the client drops silently never enters the list."""
        table = PROFILE_TEST.read_text(encoding="utf-8").split("READINESS = {", 1)[1].split("}", 1)[0]
        ready = re.findall(r"'([^']+)': 'ready'", table)
        self.assertEqual(4, len(ready))
        self.assertEqual(tuple(ready), server.qualified_pairs(CONTEXT / "qualified-pairs.txt"))

    def test_a_damaged_pair_list_is_refused(self) -> None:
        """An empty, repeated or malformed line means that the image is not the reviewed one."""
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "pairs.txt"
            for content in ("", "claude-a@high\nclaude-a@high\n", "claude-a\n", "claude-a@extreme\n", "other@high\n"):
                with self.subTest(content=content):
                    path.write_text(content, encoding="utf-8")
                    with self.assertRaises(ValueError):
                        server.qualified_pairs(path)

    def test_the_clients_own_commands_get_the_supervisors_environment(self) -> None:
        """Version, status and sign-in run under the same fixed variables as a task."""
        code = " ".join(SUPERVISOR.read_text(encoding="utf-8").replace("\\\n", " ").split())
        listed = re.search(r'set -- HOME="\$HOME" (PATH=.*?CLAUDE_CODE_MAX_RETRIES=0)', code).group(1).split()
        expected = {"HOME": str(Path("/home/x"))} | dict(item.split("=", 1) for item in listed)
        self.assertEqual(expected, server.client_environment(Path("/home/x")))

    def test_the_server_names_no_client_option(self) -> None:
        """The launch profile has one owner, the supervisor; this file only runs three fixed commands."""
        text = SOURCE.read_text(encoding="utf-8")
        self.assertNotIn("\r", text)
        self.assertEqual({"--version", "--health"}, set(re.findall(r'"(--[a-z-]+)"', text)))


@unittest.skipUnless(POSIX, "the relay needs Unix sockets and process groups")
class RelayTest(RuntimeCase):
    """Tasks over the real socket, with a scripted supervisor in its own process group."""

    def setUp(self) -> None:
        super().setUp()
        self.record = self.root / "record"
        text = FAKE.replace("@REAL@", str(SUPERVISOR)).replace("@RECORD@", str(self.record)).replace("@SENTINEL@", SENTINEL)
        self.write("supervise.sh", text)
        for name, value in (("INT_GRACE", 0.4), ("TERM_GRACE", 0.4), ("DRAIN_GRACE", 0.4), ("TICK_SECONDS", 0.05)):
            patcher = mock.patch.object(server, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.sign_in = mock.Mock(**{"read.return_value": ("signed-in", None)})
        self.server = server.Server(self.layout, self.sign_in)
        listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(listener.close)
        listener.bind(str(self.layout.socket))
        listener.listen(8)
        serving = threading.Thread(target=self.server.serve, args=(listener,), daemon=True)
        serving.start()
        # Cleanups run last first: stop the server, then close its listener and remove its files.
        self.addCleanup(serving.join, 10)
        self.addCleanup(self.server.stopping.set)

    def connect(self) -> socket.socket:
        """Open one connection to the server; it is closed when the case ends."""
        connection = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(connection.close)
        connection.settimeout(20)
        connection.connect(str(self.layout.socket))
        return connection

    def start(self, prompt: str, **changes: object) -> tuple[socket.socket, object]:
        """Send one task and return its connection and a reader of its raw response lines."""
        connection = self.connect()
        body = prompt.encode()
        connection.sendall(json.dumps(header(promptBytes=len(body), **changes)).encode() + b"\n" + SCHEMA + body)
        return connection, connection.makefile("rb")

    def task(self, prompt: str, **changes: object) -> tuple[list[bytes], tuple[str, dict]]:
        """Run one task to its end; return the raw events and the kind and body of the last line."""
        _, lines = self.start(prompt, **changes)
        return self.finish(lines)

    def finish(self, lines) -> tuple[list[bytes], tuple[str, dict]]:
        """Read until the server closes the connection."""
        received = [line.removesuffix(b"\n") for line in lines]
        self.assertTrue(all(line.startswith(b"event ") for line in received[:-1]))
        kind, _, body = received[-1].partition(b" ")
        return [line.removeprefix(b"event ") for line in received[:-1]], (kind.decode(), json.loads(body))

    def ask(self, operation: str, **changes: object) -> tuple[str, dict]:
        """Send an operation without a body and return its one line."""
        connection = self.connect()
        connection.sendall(json.dumps(header(operation, **changes)).encode() + b"\n")
        events, last = self.finish(connection.makefile("rb"))
        self.assertEqual([], events)
        return last

    def eventually(self, condition, message: str) -> None:
        """Wait a bounded time for a state that another thread reaches."""
        deadline = time.monotonic() + 10
        while not condition():
            self.assertLess(time.monotonic(), deadline, message)
            time.sleep(0.02)

    def transcript(self, session: str) -> Path:
        """Store one transcript as the client does."""
        return self.write(f"home/{server.TRANSCRIPTS}/{session}.jsonl", json.dumps({"sessionId": session}))

    def test_events_pass_unchanged_and_the_supervisor_gets_data_only(self) -> None:
        """Spacing and encoding are the client's; the schema arrives as a file and the prompt on stdin."""
        events, last = self.task("complete perché", session="new:" + SESSION)
        self.assertEqual(['{"type":"system",  "n": 1}'.encode(), '{"type":"result","text":"caffè"}'.encode()], events)
        self.assertEqual(("exit", {"code": 0, "signal": None, "reason": None, "stderrBytes": 0}), last)
        self.assertEqual(["run", "new:" + SESSION, "claude-sonnet-5-5", "high", TASK],
                         (self.record / "arguments").read_text(encoding="utf-8").splitlines())
        self.assertEqual("complete perché", (self.record / "prompt").read_text(encoding="utf-8"))
        self.assertEqual(SCHEMA, (self.record / "schema").read_bytes())
        names = {line.partition("=")[0] for line in (self.record / "environment").read_text(encoding="utf-8").splitlines()}
        self.assertLessEqual(names, {"HOME", "PATH", "SUPERVISOR_AUTH_MODE", "SUPERVISOR_SCHEMA_DIR", "PWD", "OLDPWD", "SHLVL", "_"})
        self.assertEqual([], list(self.layout.schemas.iterdir()), "the schema file outlived its task")

    def test_one_task_runs_at_a_time_and_the_next_one_can_start_at_once(self) -> None:
        """Another task and a purge are refused meanwhile; the closing line means that the runtime is free."""
        connection, lines = self.start("slow")
        self.assertEqual(b'event {"type":"system"}\n', lines.readline())
        self.assertTrue(self.ask("status")[1]["busy"])
        self.assertEqual(([], ("refused", {"reason": "busy"})), self.task("complete"))
        self.assertEqual(("refused", {"reason": "busy"}), self.ask("purge"))
        connection.sendall(b"interrupt\n")
        events, last = self.finish(lines)
        self.assertEqual([b'{"type":"result"}'], events, "the closing events of an interrupted client are kept")
        self.assertEqual(("exit", {"code": 130, "signal": None, "reason": "interrupted", "stderrBytes": 0}), last)
        self.assertEqual("exit", self.task("complete")[1][0])

    def test_a_client_that_ignores_both_signals_is_killed(self) -> None:
        """The two grace periods bound how long an interrupted task can go on."""
        connection, lines = self.start("stubborn")
        lines.readline()
        connection.sendall(b"interrupt\n")
        _, last = self.finish(lines)
        self.assertEqual(("exit", {"code": None, "signal": int(signal.SIGKILL), "reason": "interrupted", "stderrBytes": 0}), last)

    def test_a_lost_engine_stops_its_task(self) -> None:
        """Closing the connection means the same as an interruption, and so do bytes outside the protocol."""
        connection, lines = self.start("slow")
        lines.readline()
        lines.close()
        connection.close()
        self.eventually(lambda: not self.server.busy(), "the task outlived its connection")
        connection, lines = self.start("slow")
        lines.readline()
        connection.sendall(b"hello\n")
        self.assertEqual("peer-closed", self.finish(lines)[1][1]["reason"])

    def test_an_interruption_sent_with_the_request_is_not_lost(self) -> None:
        """The line may arrive in the same packet as the prompt."""
        connection = self.connect()
        connection.sendall(json.dumps(header(promptBytes=4)).encode() + b"\n" + SCHEMA + b"slowinterrupt\n")
        self.assertEqual("interrupted", self.finish(connection.makefile("rb"))[1][1]["reason"])

    def test_a_stopped_container_ends_the_task_and_still_says_so(self) -> None:
        """The engine learns that the client is gone, so it has nothing to reconcile."""
        _, lines = self.start("slow")
        lines.readline()
        self.server.stopping.set()
        self.assertEqual("shutdown", self.finish(lines)[1][1]["reason"])

    def test_output_outside_the_contract_ends_the_task(self) -> None:
        """Text, another JSON type, a cut event, one too long and too many are all refused."""
        with mock.patch.object(server, "MAX_TURN", 300000):
            for prompt, reason in (("garbage", "output-invalid"), ("list", "output-invalid"), ("cut", "output-invalid"),
                                   ("flood", "turn-too-large")):
                with self.subTest(prompt=prompt):
                    self.assertEqual(reason, self.task(prompt)[1][1]["reason"])
        self.assertEqual("event-too-large", self.task("long")[1][1]["reason"])

    def test_only_the_supervisors_own_refusal_leaves_as_a_word(self) -> None:
        """The same text with another exit status is the client's, and its stderr is reduced to a size."""
        self.assertEqual((64, "refused-model"), self.closing("refuse"))
        self.assertEqual((66, "guard-api-credentials-in-subscription-mode"), self.closing("guard"))
        self.assertEqual((1, None), self.closing("pose"))
        events, last = self.task("secret")
        self.assertEqual(len(SENTINEL) + 1, last[1]["stderrBytes"])
        self.assertNotIn(SENTINEL, repr((events, last, self.logged)))

    def closing(self, prompt: str) -> tuple[int | None, str | None]:
        """Return the exit code and the reason of one task's closing line."""
        body = self.task(prompt)[1][1]
        return body["code"], body["reason"]

    def test_a_failed_authentication_refreshes_the_sign_in_state(self) -> None:
        """Other tasks do not, because the client's status command takes time."""
        self.task("complete")
        self.sign_in.suspect.assert_not_called()
        self.task("denied")
        self.sign_in.suspect.assert_called_once_with()

    def test_a_helper_left_behind_is_killed_and_does_not_hold_the_task(self) -> None:
        """The pipe that the helper keeps open is given up after the drain period."""
        began = time.monotonic()
        self.assertEqual((0, None), self.closing("orphan"))
        self.assertLess(time.monotonic() - began, 10)
        helper = int((self.record / "helper").read_text(encoding="utf-8"))
        self.eventually(lambda: gone(helper), "the client's helper outlived the task")

    def test_a_supervisor_that_cannot_start_is_reported_as_not_started(self) -> None:
        """A leftover schema file of the same task is refused and not overwritten."""
        leftover = self.write(f"schemas/{TASK}.json", "kept")
        self.assertEqual(("exit", {"code": None, "signal": None, "reason": "not-started", "stderrBytes": 0}), self.task("complete")[1])
        self.assertEqual("kept", leftover.read_text(encoding="utf-8"))
        self.assertFalse(self.server.busy())

    def test_an_incomplete_or_oversized_request_starts_nothing(self) -> None:
        """A header above the bound and a body that ends early get one fixed word each."""
        for sent, reason in ((b"{" * 5000, "header"), (json.dumps(header(promptBytes=50)).encode() + b"\n" + SCHEMA, "body"),
                             (json.dumps(header(schemaBytes=2)).encode() + b"\n[]x", "body")):
            connection = self.connect()
            connection.sendall(sent)
            connection.shutdown(socket.SHUT_WR)
            with self.subTest(reason=reason):
                self.assertEqual(([], ("refused", {"reason": reason})), self.finish(connection.makefile("rb")))
        self.assertFalse((self.record / "arguments").exists())

    def test_status_reports_facts_without_an_account(self) -> None:
        """The members are fixed, and the state comes from the cache."""
        kind, body = self.ask("status")
        self.assertEqual("status", kind)
        self.assertEqual({"v": 1, "client": VERSION, "authMode": "subscription", "signIn": "signed-in", "loginExpiresAt": None,
                          "busy": False, "pairs": list(server.qualified_pairs(self.layout.pairs))}, body)

    def test_the_sign_in_command_prints_what_the_running_server_knows(self) -> None:
        """No second client starts beside the server."""
        with mock.patch("builtins.print") as printed, mock.patch.object(server, "SignIn") as started:
            self.assertEqual(0, server.command_signin_state(self.layout))
        printed.assert_any_call("signed-in")
        started.assert_not_called()

    def test_retire_and_purge_delete_transcripts_through_the_real_supervisor(self) -> None:
        """Retiring twice is not an error, and only names that are session identifiers are touched."""
        kept, retired, purged = self.write(f"home/{server.TRANSCRIPTS}/notes.jsonl"), self.transcript(SESSION), self.transcript(OTHER)
        self.assertEqual(("done", {"removed": 1}), self.ask("retire"))
        self.assertEqual((False, True), (retired.exists(), purged.exists()))
        self.assertEqual(("done", {"removed": 0}), self.ask("retire"))
        self.assertEqual(("done", {"removed": 1}), self.ask("purge"))
        self.assertEqual((False, True), (purged.exists(), kept.exists()))

    def test_a_trace_that_stays_is_reported(self) -> None:
        """A file that quotes the session without being named after it is not deleted, so the purge is incomplete."""
        self.transcript(SESSION)
        self.write("home/.claude/notes.txt", SESSION)
        self.assertEqual(("refused", {"reason": "left"}), self.ask("purge"))

    def test_the_purge_command_uses_the_running_server_and_works_without_one(self) -> None:
        """Beside a running task the command deletes nothing."""
        self.transcript(SESSION)
        connection, lines = self.start("slow")
        lines.readline()
        with mock.patch("builtins.print") as printed:
            self.assertEqual(65, server.command_purge(self.layout))
            connection.sendall(b"interrupt\n")
            self.finish(lines)
            self.assertEqual(0, server.command_health(self.layout))
            self.assertEqual(0, server.command_purge(self.layout))
            self.transcript(OTHER)
            self.server.stopping.set()
            self.layout.socket.unlink()
            self.assertEqual(1, server.command_health(self.layout))
            self.assertEqual(0, server.command_purge(self.layout))
        self.assertEqual([mock.call("purged 1"), mock.call("purged 1")], printed.mock_calls)
        self.assertEqual(set(), server.stored_sessions(self.layout))


def gone(process: int) -> bool:
    """Return whether a process has ended; one that only waits to be reaped has."""
    try:
        os.kill(process, 0)
    except ProcessLookupError:
        return True
    try:
        return Path(f"/proc/{process}/stat").read_text(encoding="utf-8").rpartition(")")[2].split()[0] == "Z"
    except FileNotFoundError:
        return Path("/proc/self/stat").exists()


if __name__ == "__main__":
    unittest.main()
