"""Run one client process per narration task for the engine, over a private Unix socket (P20.2).

Runs as the Compose service `claude` (docs/33-claude-runtime-integration.md section 4). The engine
opens one connection per operation, writes one JSON header line and, for a task, the output schema
and the prompt. Every task goes through the engine-owned `supervisor/supervise.sh`, which builds the
whole command line and environment of the unmodified client; this file never names a client option.

Guarantees:

- the start is refused when the volume or the environment holds credentials of the other sign-in
  mode, settings, instructions, extensions or MCP servers, or when the client is not the pinned
  version. A refusal names a fixed word: never a value, and never a path;
- one task runs at a time, in its own process group. The engine's `interrupt` line, a closed
  connection and a stopped container all end it: SIGINT first, then SIGTERM, then SIGKILL. A crashed
  engine therefore cannot leave a paid turn running for longer than the two grace periods;
- the client's events are forwarded unchanged, one JSON object per line. Request, line and turn sizes
  are bounded, and output that is not JSON ends the task;
- nothing the client writes on stderr leaves this process: only its size and the supervisor's own
  fixed refusal word do. Log lines hold fixed words, counts and exit codes only;
- no credential is read here, except that the API-key file is checked for size and shape at start.
  The sign-in state is one word taken from the client's own status command.

Operations: `status`, `run`, `retire` and `purge`. Response lines are `KIND SPACE JSON LF`, with the
kinds `status`, `event`, `exit`, `done` and `refused`. The last line of each operation is one of the
kinds other than `event`, and the connection is closed after it.

Commands: `serve` (default), `--health`, `signin-state`, `login`, `logout` and `purge`.
Exit status: 0 done or stopped by SIGTERM; 1 a failing `--health`; 2 bad usage; 65 a purge left
something; 78 a refused configuration.

The standard library is the only dependency, because the pinned image adds nothing else.
"""

from collections.abc import Callable, Mapping
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import selectors
import signal
import socket
import subprocess
import sys
import threading
import time
from typing import IO, Any


PROTOCOL = 1
MAX_HEADER = 4096
MAX_SCHEMA = 65536
MAX_PROMPT = 262144
MAX_LINE = 1 << 20
MAX_TURN = 8 << 20
MAX_CONNECTIONS = 4
MAX_KEY_FILE = 512
MAX_STATE_FILE = 4 << 20
MAX_STATUS_OUTPUT = 65536
READ_SIZE = 65536
STDERR_KEPT = 256

INT_GRACE = 3.0
TERM_GRACE = 3.0
# How long a pipe may stay open after the client has exited, because a helper process still holds it.
DRAIN_GRACE = 1.0
REQUEST_SECONDS = 10.0
# A send that blocks longer than this means the engine stopped reading: it counts as a closed peer.
SEND_SECONDS = 10.0
CLIENT_SECONDS = 10.0
RETIRE_SECONDS = 30.0
SIGNIN_REFRESH = 60.0
TICK_SECONDS = 0.5

EXIT_LEFT = 65
EXIT_CONFIG = 78

UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
SESSION = re.compile(r"none|(?:new|resume):" + UUID.pattern)
MODEL = re.compile(r"claude-[a-z0-9.-]{1,58}")
PAIR = re.compile(MODEL.pattern + r"@(?:low|medium|high|xhigh|max)")
EFFORTS = frozenset({"low", "medium", "high", "xhigh", "max"})
MODES = frozenset({"subscription", "api-key"})
SUPERVISOR_LINE = re.compile(rb"supervisor-(refused|guard) ([a-z-]{1,60})")
# An ISO-8601 instant. Any other shape of the client's expiry is dropped, because it was never observed.
INSTANT = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z")
SIGNIN_WORDS = frozenset({"signed-in", "signed-out", "unsupported", "api-key", "unknown"})
# Every one of these would select an account, an endpoint or a cloud provider behind the engine's back.
FOREIGN_VARIABLES = ("ANTHROPIC_", "CLAUDE_", "AWS_", "GOOGLE_", "AZURE_", "VERTEX_", "CLOUD_ML_")
SETTINGS_FILES = (".claude/settings.json", ".claude/settings.local.json", ".claude/CLAUDE.md", "CLAUDE.md",
                  ".mcp.json", ".claude/.mcp.json")
EXTENSION_DIRECTORIES = ("hooks", "skills", "agents", "commands", "plugins", "output-styles", "rules")
# The client names a project's transcripts after its working directory, `/var/lib/runtime/workspace`.
TRANSCRIPTS = ".claude/projects/-var-lib-runtime-workspace"


@dataclass(frozen=True)
class Layout:
    """Where this runtime finds its parts. `packaged` is the image's layout; tests use their own."""

    home: Path
    workspace: Path
    socket: Path
    schemas: Path
    supervisor: Path
    client: str
    pairs: Path
    mode: str
    key_file: Path | None
    version: str

    @staticmethod
    def packaged(environment: Mapping[str, str]) -> "Layout":
        """Return the image's layout with the container's own settings; nothing is validated here."""
        own = Path(__file__).resolve().parent
        key = environment.get("SUPERVISOR_API_KEY_FILE", "")
        return Layout(home=Path("/var/lib/runtime/home"), workspace=Path("/var/lib/runtime/workspace"),
                      socket=Path("/run/claude-ipc/runtime.sock"), schemas=Path("/run/claude-schemas"),
                      supervisor=own / "supervisor" / "supervise.sh", client="/usr/local/bin/claude",
                      pairs=own / "qualified-pairs.txt", mode=environment.get("SUPERVISOR_AUTH_MODE", ""),
                      key_file=Path(key) if key else None, version=environment.get("RUNTIME_CLIENT_VERSION", ""))


class Refusal(Exception):
    """A request that starts nothing; `reason` is the fixed word the engine receives."""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


def log(message: str) -> None:
    """Write one line. Callers pass fixed words, counts and exit codes only."""
    print(f"claude-runtime: {message}", file=sys.stderr, flush=True)


# --- startup guard -----------------------------------------------------------------------------


def guard(layout: Layout, environment: Mapping[str, str]) -> list[str]:
    """Return the fixed name of every reason not to start; an empty list means that nothing was found.

    This is a deny list, because the files the client keeps for itself are not fully known. Links
    count as present even when they dangle, so one planted now cannot take effect later.
    """
    refused = []
    if layout.mode not in MODES:
        refused.append("auth-mode")
    if any(name.startswith(FOREIGN_VARIABLES) for name in environment):
        refused.append("environment")
    if layout.mode == "subscription" and layout.key_file is not None and os.path.lexists(layout.key_file):
        refused.append("api-key-in-subscription-mode")
    if layout.mode == "api-key":
        if os.path.lexists(layout.home / ".claude" / ".credentials.json"):
            refused.append("login-in-api-key-mode")
        if not usable_key_file(layout.key_file):
            refused.append("api-key-file")
    if os.path.lexists(layout.home / ".config" / "anthropic"):
        refused.append("profile")
    if any(os.path.lexists(layout.home / name) for name in SETTINGS_FILES):
        refused.append("home-settings")
    if any(occupied(layout.home / ".claude" / name) for name in EXTENSION_DIRECTORIES):
        refused.append("home-extensions")
    if not plain_state(layout.home / ".claude.json"):
        refused.append("home-servers")
    if not layout.workspace.is_dir() or occupied(layout.workspace):
        refused.append("workspace")
    return refused


def usable_key_file(path: Path | None) -> bool:
    """Return whether the key file holds one printable line of plausible size. The key is not kept."""
    if path is None:
        return False
    try:
        with open(path, "rb") as stream:
            content = stream.read(MAX_KEY_FILE + 1)
    except OSError:
        return False
    line = content.removesuffix(b"\n")
    return 0 < len(line) and len(content) <= MAX_KEY_FILE and all(33 <= byte <= 126 for byte in line)


def occupied(path: Path) -> bool:
    """Return whether `path` exists as anything but an empty directory."""
    if not os.path.lexists(path):
        return False
    try:
        return path.is_symlink() or not path.is_dir() or any(path.iterdir())
    except OSError:
        return True


def plain_state(path: Path) -> bool:
    """Return whether the client's own state file is absent, or is JSON that names no MCP server or key helper."""
    if not os.path.lexists(path):
        return True
    try:
        if path.is_symlink() or not path.is_file() or path.stat().st_size > MAX_STATE_FILE:
            return False
        state = json.loads(path.read_bytes())
    except (OSError, ValueError, RecursionError):
        return False
    if not isinstance(state, dict) or state.get("mcpServers") or state.get("apiKeyHelper"):
        return False
    projects = state.get("projects") or {}
    return isinstance(projects, dict) and not any(
        not isinstance(project, dict) or project.get("mcpServers") for project in projects.values())


# --- the client's own commands -----------------------------------------------------------------


def client_environment(home: Path) -> dict[str, str]:
    """Return the environment of the client's version, status and sign-in commands.

    It equals the fixed part of `supervise.sh`, which a test compares. Tasks do not use it: the
    supervisor builds theirs.
    """
    return {"HOME": str(home), "PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "NO_COLOR": "1",
            "DISABLE_TELEMETRY": "1", "DISABLE_ERROR_REPORTING": "1", "DISABLE_AUTOUPDATER": "1",
            "DISABLE_FEEDBACK_COMMAND": "1", "CLAUDE_CODE_DISABLE_FEEDBACK_SURVEY": "1",
            "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1", "CLAUDE_CODE_DISABLE_AUTO_MEMORY": "1",
            "CLAUDE_CODE_DISABLE_LEGACY_MODEL_REMAP": "1", "CLAUDE_CODE_MAX_RETRIES": "0"}


def ask_client(layout: Layout, *arguments: str) -> tuple[int, bytes] | None:
    """Run one short command of the client; return its exit status and stdout, or None when it did not answer."""
    try:
        done = subprocess.run([layout.client, *arguments], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, env=client_environment(layout.home), cwd=layout.workspace,
                              timeout=CLIENT_SECONDS, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return (done.returncode, done.stdout) if len(done.stdout) <= MAX_STATUS_OUTPUT else None


def pinned_client(layout: Layout) -> bool:
    """Return whether the installed client reports exactly the version this image was built for."""
    answer = ask_client(layout, "--version")
    return bool(layout.version) and answer is not None and answer[0] == 0 \
        and answer[1].startswith(layout.version.encode() + b" ")


def sign_in_state(answer: tuple[int, bytes] | None) -> tuple[str, str | None]:
    """Reduce the client's `auth status` answer to one word and the expiry of the login, if it names one.

    Only the method and the expiry are read. The rest, which names the account, is dropped here.
    """
    if answer is None:
        return "unknown", None
    code, output = answer
    try:
        document = json.loads(output)
    except (ValueError, RecursionError):
        document = None
    method = document.get("authMethod") if isinstance(document, dict) else None
    if code == 1 or method == "none":
        return "signed-out", None
    if code != 0 or not isinstance(method, str):
        return "unknown", None
    if method != "claude.ai":
        return "unsupported", None
    expires = document.get("loginExpiresAt")
    return "signed-in", expires if isinstance(expires, str) and INSTANT.fullmatch(expires) else None


class SignIn:
    """The cached sign-in state. A status request reads the cache, so it never waits for the client."""

    def __init__(self, layout: Layout, ask: Callable[..., tuple[int, bytes] | None] = ask_client) -> None:
        self._layout = layout
        self._ask = ask
        self._state: tuple[str, str | None] = ("api-key" if layout.mode == "api-key" else "unknown", None)
        self._wake = threading.Event()

    def read(self) -> tuple[str, str | None]:
        """Return the last known word and login expiry."""
        return self._state

    def refresh(self) -> None:
        """Ask the client now. In API-key mode there is no sign-in and nothing is asked."""
        if self._layout.mode != "api-key":
            self._state = sign_in_state(self._ask(self._layout, "auth", "status"))

    def suspect(self) -> None:
        """Ask again soon, because a task just reported a failed authentication."""
        self._wake.set()

    def watch(self, busy: Callable[[], bool], stopping: threading.Event) -> None:
        """Refresh once a minute and after `suspect`, but never beside a running task."""
        while not stopping.is_set():
            self._wake.wait(SIGNIN_REFRESH)
            self._wake.clear()
            while busy() and not stopping.wait(TICK_SECONDS):
                pass
            if not stopping.is_set():
                self.refresh()


# --- requests ----------------------------------------------------------------------------------


def unique_members(pairs: list[tuple[str, object]]) -> dict[str, object]:
    """Build a JSON object, refusing a repeated member instead of keeping its last value."""
    members = dict(pairs)
    if len(members) != len(pairs):
        raise ValueError("repeated member")
    return members


def parse_header(raw: bytes) -> dict[str, Any]:
    """Return one validated request header; raise `Refusal` with `version` or `header` otherwise.

    Objects are closed: a missing, unknown or mistyped member refuses the request, because the engine
    and this file are released together and a difference means that they are not.
    """
    try:
        header = json.loads(raw, object_pairs_hook=unique_members)
    except (ValueError, RecursionError):
        raise Refusal("header") from None
    if not isinstance(header, dict) or type(header.get("v")) is not int:
        raise Refusal("header")
    if header["v"] != PROTOCOL:
        raise Refusal("version")
    checks = {"status": {}, "purge": {}, "retire": {"session": lambda value: matches(UUID, value)},
              "run": {"task": lambda value: matches(UUID, value), "session": lambda value: matches(SESSION, value),
                      "model": lambda value: matches(MODEL, value), "effort": lambda value: value in EFFORTS,
                      "schemaBytes": lambda value: type(value) is int and 1 <= value <= MAX_SCHEMA,
                      "promptBytes": lambda value: type(value) is int and 1 <= value <= MAX_PROMPT}}
    operation = header.get("op")
    if not isinstance(operation, str) or operation not in checks:
        raise Refusal("header")
    members = checks[operation]
    if set(header) != {"v", "op", *members}:
        raise Refusal("header")
    for name, accepts in members.items():
        value = header[name]
        if not isinstance(value, (str, int)) or not accepts(value):
            raise Refusal("header")
    return header


def matches(pattern: re.Pattern[str], value: object) -> bool:
    """Return whether `value` is text that the whole pattern matches."""
    return isinstance(value, str) and pattern.fullmatch(value) is not None


class Reader:
    """Read one bounded request from a connection, keeping whatever arrived after it."""

    def __init__(self, connection: socket.socket) -> None:
        self._connection = connection
        self._deadline = time.monotonic() + REQUEST_SECONDS
        self.pending = bytearray()

    def line(self) -> bytes:
        """Return the header line without its LF; raise `Refusal` when it is too long or incomplete."""
        while (end := self.pending.find(b"\n", 0, MAX_HEADER)) < 0:
            if len(self.pending) >= MAX_HEADER or not self._more():
                raise Refusal("header")
        return self._take(end + 1)[:-1]

    def body(self, size: int) -> bytes:
        """Return exactly `size` bytes; raise `Refusal` when the peer closed before sending them."""
        while len(self.pending) < size:
            if not self._more():
                raise Refusal("body")
        return self._take(size)

    def _take(self, size: int) -> bytes:
        taken = bytes(self.pending[:size])
        del self.pending[:size]
        return taken

    def _more(self) -> bool:
        """Append what arrives before the request's deadline; return False at the end of the stream."""
        left = self._deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError
        self._connection.settimeout(left)
        data = self._connection.recv(READ_SIZE)
        self.pending += data
        return bool(data)


def send(connection: socket.socket, kind: str, body: dict[str, object]) -> None:
    """Send one response line; raise OSError when the peer does not take it in time."""
    send_raw(connection, kind, json.dumps(body, separators=(",", ":")).encode())


def send_raw(connection: socket.socket, kind: str, body: bytes) -> None:
    """Send one response line whose JSON is already encoded."""
    connection.settimeout(SEND_SECONDS)
    connection.sendall(kind.encode() + b" " + body + b"\n")


# --- one task ----------------------------------------------------------------------------------


def signal_group(process: subprocess.Popen, number: int) -> None:
    """Signal the client's own process group; a group that is already gone needs nothing."""
    try:
        os.killpg(process.pid, number)
    except ProcessLookupError:
        pass


def feed(stream: IO[bytes], prompt: bytes) -> None:
    """Write the prompt to the supervisor and close its input; a client that stopped reading is not an error here."""
    try:
        with stream:
            stream.write(prompt)
    except OSError:
        pass


class Relay:
    """Forward one client process's events to the engine and stop it when asked to.

    `run` returns when the process has exited. `reason` is then the first cause that stopped it, or
    None when it ended by itself.
    """

    def __init__(self, connection: socket.socket, process: subprocess.Popen, pending: bytes,
                 stopping: threading.Event) -> None:
        self._connection = connection
        self._process = process
        self._stopping = stopping
        self._peer = bytearray()
        self._line = bytearray()
        self._received = 0
        self._forwarding = True
        self._stop_began: float | None = None
        self._signals = 0
        self.reason: str | None = None
        self.events = 0
        self.stderr = bytearray()
        self.stderr_bytes = 0
        self.authentication_failed = False
        self._pending = pending

    def run(self) -> None:
        """Relay until the process has exited and its pipes are drained."""
        with selectors.DefaultSelector() as selector:
            pipes = {pipe.fileno(): accept for pipe, accept in ((self._process.stdout, self._stdout),
                                                               (self._process.stderr, self._stderr)) if pipe is not None}
            for pipe in pipes:
                selector.register(pipe, selectors.EVENT_READ, "pipe")
            selector.register(self._connection, selectors.EVENT_READ, "peer")
            if self._pending:
                self._peer_data(self._pending)
            exited: float | None = None
            while True:
                for key, _ in selector.select(TICK_SECONDS if pipes and self._stop_began is None else 0.05):
                    if key.data == "peer":
                        if not self._read_peer():
                            selector.unregister(self._connection)
                        continue
                    data = os.read(key.fd, READ_SIZE)
                    if data:
                        exited = None
                        pipes[key.fd](data)
                    else:
                        selector.unregister(key.fd)
                        del pipes[key.fd]
                now = time.monotonic()
                if self._stopping.is_set():
                    self._stop("shutdown")
                self._escalate(now)
                if self._process.poll() is not None:
                    exited = now if exited is None else exited
                    if not pipes or now - exited >= DRAIN_GRACE:
                        break
        if self._forwarding and self._line and self.reason is None:
            # The client ends every event with LF, so a rest means that its last event was cut.
            self.reason = "output-invalid"

    def _stop(self, reason: str) -> None:
        """Begin the stop sequence once and keep its first reason.

        After an interruption the client's closing events are still forwarded: they can carry a usage
        limit. After every other reason nothing more is.
        """
        if reason != "interrupted":
            self._forwarding = False
            self._line.clear()
        if self.reason is None:
            self.reason = reason
        if self._stop_began is None:
            self._stop_began = time.monotonic()
            self._signals = 1
            signal_group(self._process, signal.SIGINT)

    def _escalate(self, now: float) -> None:
        """Send SIGTERM and then SIGKILL to a client that outlives its grace periods."""
        if self._stop_began is None:
            return
        if self._signals == 1 and now - self._stop_began >= INT_GRACE:
            self._signals = 2
            signal_group(self._process, signal.SIGTERM)
        elif self._signals == 2 and now - self._stop_began >= INT_GRACE + TERM_GRACE:
            self._signals = 3
            signal_group(self._process, signal.SIGKILL)

    def _read_peer(self) -> bool:
        """Read from the engine; return False when the connection must no longer be watched."""
        try:
            data = self._connection.recv(READ_SIZE)
        except OSError:
            data = b""
        if not data:
            self._stop("peer-closed")
            return False
        return self._peer_data(data)

    def _peer_data(self, data: bytes) -> bool:
        """Accept the one line `interrupt`; anything else is not this protocol and closes the task."""
        self._peer += data
        while self._peer.startswith(b"interrupt\n"):
            del self._peer[:len(b"interrupt\n")]
            self._stop("interrupted")
        if b"interrupt\n".startswith(self._peer):
            return True
        self._stop("peer-closed")
        return False

    def _stderr(self, data: bytes) -> None:
        """Count the client's stderr and keep only enough to recognize the supervisor's own line."""
        self.stderr_bytes += len(data)
        self.stderr += data[:STDERR_KEPT - len(self.stderr)]

    def _stdout(self, data: bytes) -> None:
        """Split the client's output into lines and forward each one."""
        self._received += len(data)
        if not self._forwarding:
            return
        if self._received > MAX_TURN:
            self._stop("turn-too-large")
            return
        self._line += data
        while self._forwarding and (end := self._line.find(b"\n")) >= 0:
            line = bytes(self._line[:end])
            del self._line[:end + 1]
            self._event(line)
        if len(self._line) > MAX_LINE:
            self._stop("event-too-large")

    def _event(self, line: bytes) -> None:
        """Forward one event unchanged, after checking that it is one JSON object of bounded size."""
        if len(line) > MAX_LINE:
            self._stop("event-too-large")
            return
        try:
            event = json.loads(line)
        except (ValueError, RecursionError):
            event = None
        if not isinstance(event, dict):
            self._stop("output-invalid")
            return
        if event.get("error") == "authentication_failed":
            self.authentication_failed = True
        try:
            send_raw(self._connection, "event", line)
        except OSError:
            self._stop("peer-closed")
            return
        self.events += 1


# --- the server --------------------------------------------------------------------------------


class Server:
    """Serve the engine's connections. At most one operation that touches the client's files runs at a time."""

    def __init__(self, layout: Layout, sign_in: SignIn) -> None:
        self._layout = layout
        self._sign_in = sign_in
        self._pairs = qualified_pairs(layout.pairs)
        # Held by `run`, `retire` and `purge`, so that no transcript is deleted beside a running client.
        self._work = threading.Lock()
        self._connections = threading.BoundedSemaphore(MAX_CONNECTIONS)
        self.stopping = threading.Event()

    def busy(self) -> bool:
        """Return whether a task or a deletion runs now."""
        return self._work.locked()

    def serve(self, listener: socket.socket) -> None:
        """Accept connections until `stopping` is set, then wait for the active task to be stopped."""
        listener.settimeout(TICK_SECONDS)
        while not self.stopping.is_set():
            try:
                connection, _ = listener.accept()
            except TimeoutError:
                continue
            except OSError:
                break
            if self._connections.acquire(blocking=False):
                threading.Thread(target=self._serve_one, args=(connection,), daemon=True).start()
            else:
                with connection:
                    self._refuse(connection, "busy")
        self.stopping.set()
        # Every connection gives its slot back once its closing line is sent, a stopped task's included.
        deadline = time.monotonic() + INT_GRACE + TERM_GRACE + DRAIN_GRACE + 2
        for _ in range(MAX_CONNECTIONS):
            self._connections.acquire(timeout=max(0.0, deadline - time.monotonic()))

    def _serve_one(self, connection: socket.socket) -> None:
        """Answer one connection and close it; a peer that went away needs no answer."""
        try:
            with connection:
                try:
                    self._answer(connection)
                except Refusal as refusal:
                    self._refuse(connection, refusal.reason)
                except OSError:
                    log("connection lost before an answer")
        finally:
            self._connections.release()

    @staticmethod
    def _refuse(connection: socket.socket, reason: str) -> None:
        """Send the one line that says nothing was started."""
        log(f"refused {reason}")
        try:
            send(connection, "refused", {"reason": reason})
        except OSError:
            pass

    def _answer(self, connection: socket.socket) -> None:
        """Read one request and carry it out."""
        reader = Reader(connection)
        header = parse_header(reader.line())
        if header["op"] == "status":
            send(connection, "status", self.status())
        elif header["op"] == "run":
            schema = reader.body(header["schemaBytes"])
            prompt = reader.body(header["promptBytes"])
            check_body(schema, prompt)
            self._run(connection, header, schema, prompt, bytes(reader.pending))
        else:
            session = header.get("session")
            send(connection, "done", {"removed": self.remove([session] if session else None)})

    def status(self) -> dict[str, object]:
        """Return the non-sensitive facts the engine checks before it sends a task."""
        word, expires = self._sign_in.read()
        return {"v": PROTOCOL, "client": self._layout.version, "authMode": self._layout.mode, "signIn": word,
                "loginExpiresAt": expires, "busy": self.busy(), "pairs": list(self._pairs)}

    def remove(self, sessions: list[str] | None) -> int:
        """Delete the transcripts of `sessions`, or of every session when None, and return how many there were."""
        if not self._work.acquire(blocking=False):
            raise Refusal("busy")
        try:
            return remove_transcripts(self._layout, sessions)
        finally:
            self._work.release()

    def _run(self, connection: socket.socket, header: dict[str, Any], schema: bytes, prompt: bytes,
             pending: bytes) -> None:
        """Run one task and send its closing line, after the runtime is free for the next one."""
        if self.stopping.is_set() or not self._work.acquire(blocking=False):
            raise Refusal("busy")
        try:
            outcome = self._task(connection, header, schema, prompt, pending)
        finally:
            self._work.release()
        try:
            send(connection, "exit", outcome)
        except OSError:
            log("connection lost before the closing line")

    def _task(self, connection: socket.socket, header: dict[str, Any], schema: bytes, prompt: bytes,
              pending: bytes) -> dict[str, object]:
        """Start the supervisor for one task, relay it and return the closing line's members."""
        layout = self._layout
        schema_file = layout.schemas / f"{header['task']}.json"
        environment = {"HOME": str(layout.home), "PATH": "/usr/bin:/bin", "SUPERVISOR_AUTH_MODE": layout.mode,
                       "SUPERVISOR_SCHEMA_DIR": str(layout.schemas)}
        if layout.key_file is not None:
            environment["SUPERVISOR_API_KEY_FILE"] = str(layout.key_file)
        created = False
        try:
            with open(os.open(schema_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as stream:
                created = True
                stream.write(schema)
            process = subprocess.Popen(
                ["/bin/sh", str(layout.supervisor), "run", header["session"], header["model"], header["effort"],
                 header["task"]],
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=environment,
                cwd=layout.workspace, start_new_session=True)
        except OSError:
            if created:
                schema_file.unlink(missing_ok=True)
            log("task not started")
            return {"code": None, "signal": None, "reason": "not-started", "stderrBytes": 0}
        relay = Relay(connection, process, pending, self.stopping)
        try:
            threading.Thread(target=feed, args=(process.stdin, prompt), daemon=True).start()
            relay.run()
        finally:
            # Also after a normal end: a helper that the client left behind must not outlive the task.
            signal_group(process, signal.SIGKILL)
            code = process.wait()
            for pipe in (process.stdout, process.stderr):
                if pipe is not None:
                    pipe.close()
            schema_file.unlink(missing_ok=True)
        if relay.authentication_failed:
            self._sign_in.suspect()
        reason = relay.reason or supervisor_reason(code, bytes(relay.stderr))
        log(f"task ended code={code} reason={reason} events={relay.events} stderr-bytes={relay.stderr_bytes}")
        return {"code": code if code >= 0 else None, "signal": -code if code < 0 else None, "reason": reason,
                "stderrBytes": relay.stderr_bytes}


def check_body(schema: bytes, prompt: bytes) -> None:
    """Raise `Refusal` unless the schema is one JSON object and the prompt is UTF-8 text."""
    try:
        if not isinstance(json.loads(schema.decode("utf-8")), dict):
            raise Refusal("body")
        prompt.decode("utf-8")
    except (ValueError, RecursionError):
        raise Refusal("body") from None


def supervisor_reason(code: int, stderr: bytes) -> str | None:
    """Return `refused-WORD` or `guard-WORD` when the supervisor itself ended the task, else None.

    Only its two exit statuses with its one exact line count, so nothing the client prints can pose as it.
    """
    found = SUPERVISOR_LINE.fullmatch(stderr.removesuffix(b"\n"))
    if found is None or code != {b"refused": 64, b"guard": 66}[found.group(1)]:
        return None
    return f"{found.group(1).decode()}-{found.group(2).decode()}"


def qualified_pairs(path: Path) -> tuple[str, ...]:
    """Return the qualified `model@effort` pairs; raise ValueError when the image's own list is damaged."""
    pairs = tuple(path.read_text(encoding="utf-8").split())
    if not pairs or len(set(pairs)) != len(pairs) or not all(PAIR.fullmatch(pair) for pair in pairs):
        raise ValueError("qualified pairs")
    return pairs


def remove_transcripts(layout: Layout, sessions: list[str] | None) -> int:
    """Delete transcripts through the supervisor; raise `Refusal` with `left` when one could not be deleted.

    The caller makes sure that no client runs. Every session is tried before a failure is reported.
    """
    stored = stored_sessions(layout)
    left = False
    for session in stored if sessions is None else sessions:
        try:
            done = subprocess.run(["/bin/sh", str(layout.supervisor), "retire", session], stdin=subprocess.DEVNULL,
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, cwd=layout.workspace,
                                  env={"HOME": str(layout.home), "PATH": "/usr/bin:/bin"}, timeout=RETIRE_SECONDS,
                                  check=False)
            left |= done.returncode != 0
        except (OSError, subprocess.TimeoutExpired):
            left = True
    if left:
        raise Refusal("left")
    return len(stored if sessions is None else stored.intersection(sessions))


def stored_sessions(layout: Layout) -> set[str]:
    """Return the UUIDs that name a file or directory among the workspace's transcripts."""
    try:
        names = os.listdir(layout.home / TRANSCRIPTS)
    except OSError:
        return set()
    return {stem for stem in (name.removesuffix(".jsonl") for name in names) if UUID.fullmatch(stem)}


# --- commands ----------------------------------------------------------------------------------


def request(layout: Layout, operation: str, seconds: float) -> tuple[str, dict[str, object]] | None:
    """Send one operation without a body to the running server and return the kind and body of its last line.

    None means that no server listens. A server that listens but gives no usable answer in time returns
    an empty kind, so that a caller never takes a slow server for an absent one.
    """
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
        connection.settimeout(seconds)
        try:
            connection.connect(str(layout.socket))
        except (FileNotFoundError, ConnectionRefusedError):
            return None
        except OSError:
            return "", {}
        try:
            connection.sendall(json.dumps({"v": PROTOCOL, "op": operation}).encode() + b"\n")
            answer = bytearray()
            while not answer.endswith(b"\n") and len(answer) <= MAX_LINE and (data := connection.recv(READ_SIZE)):
                answer += data
            kind, _, body = bytes(answer).partition(b" ")
            document = json.loads(body)
            return (kind.decode("ascii"), document) if isinstance(document, dict) else ("", {})
        except (OSError, ValueError):
            return "", {}


def refuse_start(names: list[str]) -> int:
    """Print the fixed name of each reason and return the exit status of a refused configuration."""
    for name in names:
        log(f"refusing to start: {name}")
    return EXIT_CONFIG


def command_serve(layout: Layout, environment: Mapping[str, str]) -> int:
    """Check the configuration and the client, then serve until SIGTERM."""
    refused = guard(layout, environment)
    if not refused and not pinned_client(layout):
        refused = ["client-version"]
    if refused:
        return refuse_start(refused)
    sign_in = SignIn(layout)
    # Before the first connection, so that the engine's first question gets a real answer.
    sign_in.refresh()
    server = Server(layout, sign_in)
    layout.socket.unlink(missing_ok=True)
    previous = os.umask(0o177)
    try:
        listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        listener.bind(str(layout.socket))
    finally:
        os.umask(previous)
    with listener:
        listener.listen(MAX_CONNECTIONS)
        for number in (signal.SIGTERM, signal.SIGINT):
            signal.signal(number, lambda *_: server.stopping.set())
        threading.Thread(target=sign_in.watch, args=(server.busy, server.stopping), daemon=True).start()
        log("serving")
        server.serve(listener)
    log("stopped")
    return 0


def command_health(layout: Layout) -> int:
    """Return 0 when the server answers `status`: the process serves, which says nothing about the account."""
    answer = request(layout, "status", 2.0)
    return 0 if answer is not None and answer[0] == "status" else 1


def command_signin_state(layout: Layout) -> int:
    """Print the sign-in state as one word; the client's own output is never shown.

    A running server is asked for the state it knows, because a client started here would use the
    account's files beside a task. Only without a server does this start one.
    """
    answer = request(layout, "status", 2.0)
    if answer is None:
        sign_in = SignIn(layout)
        sign_in.refresh()
        state: object = sign_in.read()[0]
    else:
        state = answer[1].get("signIn")
    print(state if isinstance(state, str) and state in SIGNIN_WORDS else "unknown")
    return 0


def command_account(layout: Layout, environment: Mapping[str, str], action: str) -> int:
    """Hand the terminal to the client's own `auth login` or `auth logout`; return only when that must not start."""
    refused = guard(layout, environment)
    if not refused and layout.mode == "api-key":
        refused = ["no-sign-in-in-api-key-mode"]
    if refused:
        return refuse_start(refused)
    os.chdir(layout.workspace)
    os.execve(layout.client, [layout.client, "auth", action], client_environment(layout.home))


def command_purge(layout: Layout) -> int:
    """Delete every transcript, through the running server when there is one, so that no task loses its own."""
    answer = request(layout, "purge", RETIRE_SECONDS)
    if answer is not None and answer[0] == "done":
        removed = answer[1].get("removed")
    elif answer is not None:
        log(f"purge refused: {'busy' if answer[1].get('reason') == 'busy' else 'left'}")
        return EXIT_LEFT
    else:
        try:
            removed = remove_transcripts(layout, None)
        except Refusal:
            log("purge refused: left")
            return EXIT_LEFT
    print(f"purged {removed}")
    return 0


def main(arguments: list[str], environment: Mapping[str, str]) -> int:
    """Run one command of the image; see the module text for the words and exit statuses."""
    layout = Layout.packaged(environment)
    commands = {"serve": lambda: command_serve(layout, environment), "--health": lambda: command_health(layout),
                "signin-state": lambda: command_signin_state(layout),
                "login": lambda: command_account(layout, environment, "login"),
                "logout": lambda: command_account(layout, environment, "logout"),
                "purge": lambda: command_purge(layout)}
    word = arguments[0] if arguments else "serve"
    if len(arguments) > 1 or word not in commands:
        log("usage: serve | --health | signin-state | login | logout | purge")
        return 2
    return commands[word]()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ))
