"""Check the download service of the application on fixtures only: states, refusals, cancel and routes.

Input is `docker/model-fetch/model_downloads.py` with a fixture catalog and a recording opener. The
only sockets are loopback connections to the service itself; no case can reach a source, because every
URL is under the reserved `.invalid` domain and the opener serves from memory. The rules for the files
themselves are in `test_model_fetch.py`, and the service's networks and mounts in `test_compose.py`.
"""

import contextlib
import errno
import http.client
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock
import urllib.error

from test_model_fetch import FixtureOpener, FixtureResponse, file_node, model_node


ROOT = Path(__file__).resolve().parents[2]
SERVICE = ROOT / "docker" / "model-fetch" / "model_downloads.py"
WAIT_SECONDS = 10


def load_service():
    """Import the service by path, as the container runs it; it imports its sibling itself."""
    specification = importlib.util.spec_from_file_location("model_downloads", SERVICE)
    module = importlib.util.module_from_spec(specification)
    # Dataclasses look their module up here while the class is being created.
    sys.modules["model_downloads"] = module
    specification.loader.exec_module(module)
    return module


model_downloads = load_service()
# The very module the service uses: another test file may have loaded a second copy.
model_fetch = model_downloads.model_fetch


class GatedOpener(FixtureOpener):
    """Hold every response body until `gate` is set; `reached` tells that a download waits there."""

    def __init__(self, bodies: dict[str, bytes]) -> None:
        super().__init__(bodies)
        self.gate = threading.Event()
        self.reached = threading.Event()

    def open(self, url: str, timeout: float) -> FixtureResponse:
        """Return the fixture response with a first read that waits for the gate."""
        response = super().open(url, timeout)
        read = response.read

        def wait_then_read(size: int = -1) -> bytes:
            self.reached.set()
            if not self.gate.wait(WAIT_SECONDS):
                raise AssertionError("the gate was never opened")
            return read(size)

        response.read = wait_then_read
        return response


class DownloadsFixture(unittest.TestCase):
    """A catalog of two models, a two-file `pair` and a one-file `single`, over an empty directory."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="model downloads ")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.models = self.root / "models"
        self.models.mkdir()
        self.nodes = {"weights": file_node("pair.gguf", b"weights"), "vae": file_node("pair-vae.gguf", b"vae", role="vae"),
                      "single": file_node("single.gguf", b"single")}
        self.bodies = {self.nodes["weights"]["url"]: b"weights", self.nodes["vae"]["url"]: b"vae",
                       self.nodes["single"]["url"]: b"single"}
        path = self.root / "catalog.json"
        path.write_text(json.dumps({"schema": model_fetch.SCHEMA, "entries": [
            model_node("pair", self.nodes["weights"], self.nodes["vae"]), model_node("single", self.nodes["single"])]}),
            encoding="utf-8")
        self.catalog = model_fetch.load_catalog(path)
        self.log = io.StringIO()

    def service(self, opener: FixtureOpener | None = None):
        """Return a `Downloads` over the fixture directory, stopped at the end of the case."""
        downloads = model_downloads.Downloads(self.catalog, self.models, opener or FixtureOpener(self.bodies), self.log)
        self.addCleanup(downloads.close)
        return downloads

    def finish(self, downloads) -> dict:
        """Wait for the running download and return the last job."""
        downloads._thread.join(WAIT_SECONDS)
        self.assertFalse(downloads._thread.is_alive(), "the download did not end")
        return downloads.describe()["job"]

    def refused(self, status: int, code: str, call) -> None:
        """Require a refusal with this status and code."""
        with self.assertRaises(model_downloads.Refusal) as raised:
            call()
        self.assertEqual((status, code), (raised.exception.status, raised.exception.code))

    def tree(self) -> list[str]:
        """Return every path below the model directory, so a leftover cannot go unseen."""
        return sorted(path.relative_to(self.models).as_posix() for path in self.models.rglob("*"))


class DownloadsTest(DownloadsFixture):
    """One confirmed catalog model at a time, installed whole or not at all."""

    def states(self, downloads) -> dict[str, str]:
        """Return the state of each model by its ID."""
        return {model["id"]: model["state"] for model in downloads.describe()["models"]}

    def test_the_state_follows_the_files_of_a_model(self) -> None:
        """Missing, partly there, complete, and a file of another size under a catalog name."""
        downloads = self.service()
        self.assertEqual({"pair": "missing", "single": "missing"}, self.states(downloads))
        (self.models / "pair.gguf").write_bytes(b"weights")
        self.assertEqual("incomplete", self.states(downloads)["pair"])
        (self.models / "pair-vae.gguf").write_bytes(b"vae")
        self.assertEqual("installed", self.states(downloads)["pair"])
        (self.models / "pair-vae.gguf").write_bytes(b"another file")
        self.assertEqual("conflict", self.states(downloads)["pair"])
        document = downloads.describe()
        self.assertIsNone(document["job"])
        self.assertGreater(document["freeBytes"], 0)

    def test_a_confirmed_download_installs_every_file_and_counts_the_bytes(self) -> None:
        """The first answer is a running job; the last one is complete with the exact total."""
        downloads = self.service()
        started = downloads.start("pair", "fixture-license")
        self.assertEqual(("pair", "running", 10, None),
                         (started["model"], started["state"], started["totalBytes"], started["error"]))
        job = self.finish(downloads)
        self.assertEqual({**started, "state": "completed", "receivedBytes": 10}, job)
        self.assertEqual(["pair-vae.gguf", "pair.gguf"], self.tree())
        self.assertEqual("installed", self.states(downloads)["pair"])

    def test_only_the_missing_file_of_an_incomplete_model_is_downloaded(self) -> None:
        """The file that is there is verified and counts as received."""
        (self.models / "pair.gguf").write_bytes(b"weights")
        opener = FixtureOpener(self.bodies)
        downloads = self.service(opener)
        downloads.start("pair", "fixture-license")
        job = self.finish(downloads)
        self.assertEqual(("completed", 10), (job["state"], job["receivedBytes"]))
        self.assertEqual([self.nodes["vae"]["url"]], opener.opened)

    def test_a_request_outside_the_rules_starts_nothing(self) -> None:
        """An unknown name, another license, a model that is there and a foreign file are refused."""
        opener = FixtureOpener(self.bodies)
        downloads = self.service(opener)
        for name in ("other", "https://fixtures.invalid/single.gguf", "../single", None, 7, ["single"]):
            with self.subTest(name=name):
                self.refused(404, "unknown-model", lambda: downloads.start(name, "fixture-license"))
        for license_id in ("", "another-license", None, True):
            with self.subTest(license_id=license_id):
                self.refused(409, "license-mismatch", lambda: downloads.start("single", license_id))
        (self.models / "single.gguf").write_bytes(b"single")
        self.refused(409, "already-installed", lambda: downloads.start("single", "fixture-license"))
        (self.models / "single.gguf").write_bytes(b"another file")
        self.refused(409, "file-conflict", lambda: downloads.start("single", "fixture-license"))
        self.assertEqual(b"another file", (self.models / "single.gguf").read_bytes())
        self.assertIsNone(downloads.describe()["job"])
        self.assertEqual([], opener.opened)

    def test_one_download_runs_at_a_time_and_a_cancel_leaves_nothing(self) -> None:
        """A second request is `busy`; after the cancel no file and no part file is left."""
        opener = GatedOpener(self.bodies)
        downloads = self.service(opener)
        self.refused(409, "no-job", downloads.cancel)
        downloads.start("pair", "fixture-license")
        self.assertTrue(opener.reached.wait(WAIT_SECONDS))
        self.refused(409, "busy", lambda: downloads.start("single", "fixture-license"))
        self.assertEqual("running", downloads.cancel()["state"])
        opener.gate.set()
        job = self.finish(downloads)
        self.assertEqual(("cancelled", None), (job["state"], job["error"]))
        self.assertEqual([], self.tree())
        self.refused(409, "no-job", downloads.cancel)
        # The next request starts from the beginning.
        downloads.start("pair", "fixture-license")
        self.assertEqual("completed", self.finish(downloads)["state"])

    def test_stopping_the_service_cancels_the_download(self) -> None:
        """`close` waits until the part files are gone."""
        opener = GatedOpener(self.bodies)
        downloads = self.service(opener)
        downloads.start("single", "fixture-license")
        self.assertTrue(opener.reached.wait(WAIT_SECONDS))
        release = threading.Timer(0.05, opener.gate.set)
        release.start()
        self.addCleanup(release.cancel)
        downloads.close()
        self.assertEqual("cancelled", downloads.describe()["job"]["state"])
        self.assertEqual([], self.tree())

    def test_each_failure_has_a_fixed_code_and_installs_nothing(self) -> None:
        """The code names the cause; no address and no text of a server reaches the job or the log."""
        url = self.nodes["single"]["url"]
        refused = FixtureOpener({})
        refused.open = mock.Mock(side_effect=urllib.error.HTTPError(url, 403, "Forbidden by the source", None, None))
        broken, full = FixtureOpener({url: b"sin"}), FixtureOpener({url: b"sin"})
        broken.failures[url] = ConnectionResetError("reset by the source")
        full.failures[url] = OSError(errno.ENOSPC, "No space left on device")
        cases = {"source-refused": refused, "source-unreachable": FixtureOpener({}),
                 "size-mismatch": FixtureOpener({url: b"sin"}), "digest-mismatch": FixtureOpener({url: b"SINGLE"}),
                 "no-space": full}
        for code, opener in [*cases.items(), ("source-unreachable", broken)]:
            with self.subTest(code=code):
                downloads = self.service(opener)
                downloads.start("single", "fixture-license")
                job = self.finish(downloads)
                self.assertEqual(("failed", code), (job["state"], job["error"]))
                self.assertEqual([], self.tree())
        self.assertNotIn("fixtures.invalid", self.log.getvalue())
        self.assertNotIn("the source", self.log.getvalue())

    def test_a_full_disk_and_an_unexpected_fault_are_named_too(self) -> None:
        """The space is checked before the first request; an unknown fault ends the job as `internal-error`."""
        opener = FixtureOpener(self.bodies)
        downloads = self.service(opener)
        with mock.patch.object(model_fetch.shutil, "disk_usage", return_value=mock.Mock(free=1)):
            downloads.start("single", "fixture-license")
            job = self.finish(downloads)
        self.assertEqual(("failed", "no-space"), (job["state"], job["error"]))
        self.assertEqual([], opener.opened)
        with mock.patch.object(model_fetch, "install", side_effect=RuntimeError("private detail")):
            downloads.start("single", "fixture-license")
            self.assertEqual("internal-error", self.finish(downloads)["error"])
        self.assertNotIn("private detail", self.log.getvalue())


class RoutesTest(DownloadsFixture):
    """The HTTP surface: fixed routes, closed bodies and fixed error codes."""

    def setUp(self) -> None:
        super().setUp()
        self.opener = GatedOpener(self.bodies)
        self.downloads = self.service(self.opener)
        self.server = model_downloads.DownloadServer(("127.0.0.1", 0), self.downloads, self.log)
        self.port = self.server.server_address[1]
        serving = threading.Thread(target=self.server.serve_forever, daemon=True)
        serving.start()
        # Cleanups run in reverse: open the gate, stop serving, then `Downloads.close`.
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.addCleanup(self.opener.gate.set)

    def call(self, method: str, path: str, body: bytes | None = None, **headers: str) -> tuple[int, dict]:
        """Send one request and return the status and the JSON answer."""
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=WAIT_SECONDS)
        self.addCleanup(connection.close)
        connection.request(method, path, body, headers)
        response = connection.getresponse()
        self.assertEqual("application/json", response.headers["Content-Type"])
        return response.status, json.loads(response.read())

    def test_a_download_is_started_watched_and_cancelled(self) -> None:
        """202 for both actions; the state route answers while the download runs."""
        status, answer = self.call("POST", "/v1/downloads", b'{"model":"single","license":"fixture-license"}')
        self.assertEqual((202, "single", "running"), (status, answer["job"]["model"], answer["job"]["state"]))
        self.assertTrue(self.opener.reached.wait(WAIT_SECONDS))
        status, document = self.call("GET", "/v1/downloads")
        self.assertEqual(200, status)
        self.assertEqual({"models", "freeBytes", "job"}, set(document))
        self.assertEqual(answer["job"], document["job"])
        self.assertEqual((409, {"error": "busy"}),
                         self.call("POST", "/v1/downloads", b'{"model":"pair","license":"fixture-license"}'))
        self.assertEqual(202, self.call("POST", "/v1/cancel", b"{}")[0])
        self.opener.gate.set()
        self.assertEqual("cancelled", self.finish(self.downloads)["state"])
        self.assertEqual((409, {"error": "no-job"}), self.call("POST", "/v1/cancel", b"{}"))

    def test_a_body_outside_the_format_is_refused(self) -> None:
        """An extra field, a missing one, another type and an oversized body start nothing."""
        invalid = (400, {"error": "invalid-request"})
        for body in (None, b"", b"[]", b"{", b'{"model":"single"}', b"\xff",
                     b'{"model":"single","license":"fixture-license","url":"https://fixtures.invalid/x"}'):
            with self.subTest(body=body):
                self.assertEqual(invalid, self.call("POST", "/v1/downloads", body))
        # Refused by its declared length, before a byte of it is read.
        for length in (str(model_downloads.MAX_REQUEST_BYTES + 1), "-1", "many"):
            with self.subTest(length=length):
                self.assertEqual(invalid, self.call("POST", "/v1/downloads", **{"Content-Length": length}))
        self.assertEqual(invalid, self.call("POST", "/v1/cancel", b'{"model":"single"}'))
        self.assertIsNone(self.downloads.describe()["job"])

    def test_health_and_unknown_routes(self) -> None:
        """The health route needs no download, and every other path is a fixed 404."""
        self.assertEqual((200, {"status": "serving"}), self.call("GET", "/healthz"))
        self.assertTrue(model_downloads.healthy(self.port))
        for method, path in (("GET", "/"), ("GET", "/v1/downloads/single"), ("POST", "/v1/downloads/"),
                             ("POST", "/healthz")):
            with self.subTest(method=method, path=path):
                self.assertEqual((404, {"error": "unknown-route"}), self.call(method, path))

    def test_a_stopped_service_is_not_healthy(self) -> None:
        """A refused connection is an unhealthy container, not an exception."""
        self.server.shutdown()
        self.server.server_close()
        self.assertFalse(model_downloads.healthy(self.port))


class CommandTest(unittest.TestCase):
    """The command line of the container."""

    def test_the_sibling_module_is_found_in_isolated_mode(self) -> None:
        """`python -I` leaves the script's directory out of the path, as in the container's entrypoint."""
        result = subprocess.run([sys.executable, "-I", "-B", str(SERVICE), "--help"], capture_output=True, text=True,
                                timeout=60, check=False, stdin=subprocess.DEVNULL)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("--models-dir", result.stdout)

    def test_missing_arguments_and_a_malformed_catalog_do_not_serve(self) -> None:
        """2 for a usage error, 1 for a catalog that cannot be trusted."""
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as stopped:
            model_downloads.main([])
        self.assertEqual(2, stopped.exception.code)
        with contextlib.redirect_stderr(io.StringIO()) as error:
            self.assertEqual(1, model_downloads.main(["--catalog", str(SERVICE), "--models-dir", str(SERVICE.parent)]))
        self.assertIn("invalid catalog", error.getvalue())

    def test_the_service_stops_inside_the_grace_period_of_its_container(self) -> None:
        """A stopped download has time to remove its part files before Docker kills the process."""
        compose = (ROOT / "compose.yaml").read_text(encoding="utf-8")
        base = compose[compose.index("x-model-fetch-base:"):compose.index("\nservices:")]
        self.assertIn("stop_grace_period: 15s", base)
        self.assertLess(model_downloads.STOP_SECONDS, 15)


if __name__ == "__main__":
    unittest.main()
