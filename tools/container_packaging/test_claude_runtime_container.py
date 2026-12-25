"""Prove the second narration runtime's isolation in its real image, with the real client and no account.

`test_claude_runtime.py` holds the server's rules with a scripted client. These cases run the image as the
Compose service does, but without any network: read-only root, no capability, UID 10001 and throw-away
volumes. They show that the packaged client starts at its pinned version, that the server answers over its
socket, that a planted credential stops the start without being printed, and that a stop ends the container
in time. No case signs in or sends a task, so nothing here is about an account, a model or an answer.

The build fetches the unmodified client, a few hundred megabytes, from the public npm registry. No test builds
the image: `docker build --tag rpg-engine/claude-runtime:2.1.323 docker/claude-runtime` does. An absent image
skips with a reason, also under `PACKAGING_DOCKER=1`, because no host was asked to build an optional runtime.
`PACKAGING_CLAUDE_RUNTIME=1` makes it fail instead. Any other Docker failure fails.
"""

import json
import os
import secrets
import subprocess
import textwrap
import time
import unittest

from docker_requirement import requires_docker_cli


VERSION = "2.1.323"
IMAGE = f"rpg-engine/claude-runtime:{VERSION}"
DEMAND_FLAG = "PACKAGING_CLAUDE_RUNTIME"
SENTINEL = "sentinel-key-" + secrets.token_hex(16)
OWNED = "uid=10001,gid=10001,mode=0700"
ISOLATED = ["--network", "none", "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges", "--init",
            "--platform", "linux/amd64", "--tmpfs", f"/var/lib/runtime/home:{OWNED}", "--tmpfs", f"/var/lib/runtime/workspace:{OWNED}",
            "--tmpfs", f"/run/claude-ipc:{OWNED}", "--tmpfs", f"/run/claude-schemas:{OWNED}", "--tmpfs", "/tmp:exec,mode=1777"]
SERVER = "/opt/claude-runtime/runtime_server.py"

# Runs inside the container as the service account and prints the server's raw status line.
ASK_STATUS = textwrap.dedent('''\
    import socket
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
        connection.settimeout(5)
        connection.connect("/run/claude-ipc/runtime.sock")
        connection.sendall(b'{"v":1,"op":"status"}\\n')
        print(connection.makefile("rb").read().decode(), end="")
''')


@requires_docker_cli
class ClaudeRuntimeContainerTest(unittest.TestCase):
    """Run the image offline and look at it from outside and inside."""

    def run_docker(self, *arguments: str, timeout: int = 120) -> subprocess.CompletedProcess:
        """Run Docker without a shell and return the outcome, whatever its exit code."""
        return subprocess.run(["docker", *arguments], capture_output=True, text=True, encoding="utf-8", errors="replace",
                              timeout=timeout, check=False)

    def setUp(self) -> None:
        """Return when the image is here; otherwise skip or fail as the module text says."""
        inspected = self.run_docker("image", "inspect", IMAGE, timeout=30)
        if inspected.returncode == 0:
            return
        if os.environ.get(DEMAND_FLAG) != "1" and "no such image" in inspected.stderr.lower():
            self.skipTest(f"{IMAGE} is not on this host, so nothing was proven about the packaged runtime; "
                          f"docker build --tag {IMAGE} docker/claude-runtime builds it "
                          f"(set {DEMAND_FLAG}=1 to fail instead of skip)")
        self.fail(f"{IMAGE} is not usable here. " + inspected.stderr[-2000:])

    def once(self, *command: str, mode: str | None = "subscription", variables: tuple[str, ...] = ()) -> subprocess.CompletedProcess:
        """Run one command of the image in a container that is removed afterwards."""
        settings = [] if mode is None else ["--env", f"SUPERVISOR_AUTH_MODE={mode}"]
        for variable in variables:
            settings += ["--env", variable]
        return self.run_docker("run", "--rm", *ISOLATED, *settings, IMAGE, *command)

    def serving(self) -> str:
        """Start the server in the background and return its container name once it answers."""
        name = "engine-claude-runtime-check-" + secrets.token_hex(4)
        self.addCleanup(self.run_docker, "rm", "--force", "--volumes", name)
        started = self.run_docker("run", "--detach", "--name", name, *ISOLATED, "--env", "SUPERVISOR_AUTH_MODE=subscription", IMAGE)
        self.assertEqual(0, started.returncode, started.stderr[-2000:])
        deadline = time.monotonic() + 60
        while self.run_docker("exec", name, "python", "-I", "-B", SERVER, "--health").returncode != 0:
            self.assertLess(time.monotonic(), deadline, self.run_docker("logs", name).stderr[-2000:])
            time.sleep(0.5)
        return name

    def test_the_server_answers_its_facts_and_stops_in_time(self) -> None:
        """The version is the pinned one, nobody is signed in, and SIGTERM ends the container with status 0."""
        name = self.serving()
        answer = self.run_docker("exec", name, "python", "-I", "-B", "-c", ASK_STATUS)
        self.assertEqual(0, answer.returncode, answer.stderr[-2000:])
        kind, _, body = answer.stdout.partition(" ")
        status = json.loads(body)
        self.assertEqual(("status", VERSION, "subscription", "signed-out", False),
                         (kind, status["client"], status["authMode"], status["signIn"], status["busy"]))
        self.assertEqual(4, len(status["pairs"]))
        mode = self.run_docker("exec", name, "stat", "-c", "%a %u", "/run/claude-ipc/runtime.sock", "/run/claude-ipc")
        self.assertEqual(["600 10001", "700 10001"], mode.stdout.splitlines())
        began = time.monotonic()
        self.assertEqual(0, self.run_docker("stop", "--time", "30", name).returncode)
        self.assertLess(time.monotonic() - began, 15)
        state = self.run_docker("inspect", "--format", "{{.State.ExitCode}}", name)
        self.assertEqual("0", state.stdout.strip())

    def test_a_planted_credential_stops_the_start_and_is_not_printed(self) -> None:
        """The refusal is one fixed word with the configuration exit status."""
        for variable in ("ANTHROPIC_API_KEY", "ANTHROPIC_BASE_URL", "CLAUDE_CODE_OAUTH_TOKEN"):
            with self.subTest(variable=variable):
                refused = self.once(variables=(f"{variable}={SENTINEL}",))
                self.assertEqual(78, refused.returncode, refused.stderr[-2000:])
                self.assertEqual("claude-runtime: refusing to start: environment\n", refused.stderr)
                self.assertNotIn(SENTINEL, refused.stdout)

    def test_a_missing_sign_in_mode_stops_the_start(self) -> None:
        """The image has no default, so a hand-made container cannot choose how the owner pays."""
        refused = self.once(mode=None)
        self.assertEqual((78, "claude-runtime: refusing to start: auth-mode\n"), (refused.returncode, refused.stderr))

    def test_the_other_commands_work_without_a_server(self) -> None:
        """The launcher uses these words in one-off containers."""
        self.assertEqual((0, "signed-out\n"), self.outcome(self.once("signin-state")))
        self.assertEqual((0, "purged 0\n"), self.outcome(self.once("purge")))
        self.assertEqual((1, ""), self.outcome(self.once("--health")))
        self.assertEqual((2, ""), self.outcome(self.once("shell")))

    @staticmethod
    def outcome(done: subprocess.CompletedProcess) -> tuple[int, str]:
        """Return the exit status and stdout of one command."""
        return done.returncode, done.stdout

    def test_the_service_account_cannot_change_its_own_files(self) -> None:
        """The profile, the pairs and the client belong to root, in an image that names no credential."""
        script = ("id -u; for file in /opt/claude-runtime/runtime_server.py /opt/claude-runtime/qualified-pairs.txt "
                  "/opt/claude-runtime/supervisor/supervise.sh /opt/claude-runtime/supervisor/settings.json /usr/local/bin/claude; "
                  "do stat -c '%u' \"$file\"; test ! -w \"$file\" || echo writable; done")
        done = self.run_docker("run", "--rm", *ISOLATED, "--entrypoint", "sh", IMAGE, "-c", script)
        self.assertEqual((0, ["10001"] + ["0"] * 5), (done.returncode, done.stdout.splitlines()), done.stderr[-2000:])
        configured = json.loads(self.run_docker("image", "inspect", "--format", "{{json .Config.Env}}", IMAGE).stdout)
        self.assertFalse([entry for entry in configured if entry.startswith(("ANTHROPIC_", "CLAUDE_", "SUPERVISOR_"))])


if __name__ == "__main__":
    unittest.main()
