"""Serve the owner's downloads of catalog models to the engine, one at a time.

Runs as the Compose service `models-download`, which `./start.sh --with-models` and `--with-images`
start (docs/34-inference-backends-and-model-selection.md section 5, ADR 0063). The engine is its only
peer, over an internal network:

    GET  /healthz        the process serves; never a finished download
    GET  /v1/downloads   {"models": [{"id", "state"}], "freeBytes": number or null, "job": job or null}
    POST /v1/downloads   {"model": catalog ID, "license": license ID}; 202 {"job": job}
    POST /v1/cancel      {}; 202 {"job": job}, the job ends shortly after. A cancel that comes after
                         the last byte changes nothing: the job completes.

`state` is `installed`, `incomplete` (some of its files are missing), `missing` or `conflict` (another
file has the name of one of its files). A job is {"id", "model", "state", "receivedBytes", "totalBytes",
"error"} with the state `running`, `completed`, `failed` or `cancelled`; `error` is a fixed code exactly
for `failed`. The last job stays visible until the next one starts or the service stops.

Guarantees:

- a request names a catalog entry and nothing else: no address, file name or path can be passed;
- nothing is downloaded without a request that repeats the license ID of the entry, so the owner's
  consent names the license that was shown. A different ID answers 409 `license-mismatch`;
- the files follow the rules of `model_fetch.install`: HTTPS only, exact size and SHA-256, nothing
  installed before every file has passed, and no existing file overwritten;
- one download runs at a time; a second request answers 409 `busy`;
- a cancelled, failed or stopped download installs nothing and leaves no part file behind, except after
  a hard kill, whose rest the next download removes;
- answers and log lines hold fixed codes, catalog IDs and counts, never an address or a server's text.

Limits: `installed` compares names and sizes only, as `./start.sh --models list` does. A download starts
again from the beginning. A stalled connection is noticed after `model_fetch.SOCKET_TIMEOUT_SECONDS`, so a
cancel can take that long. A `./start.sh --models fetch` during a download makes it fail.

Exit status: 0 stopped by SIGTERM or a passing `--health`; 1 a failing `--health` or a malformed catalog.
"""

import argparse
from collections.abc import Callable, Sequence
from dataclasses import dataclass
import http.client
import http.server
import json
from pathlib import Path
import secrets
import shutil
import signal
import sys
import threading
from typing import NoReturn, TextIO
import urllib.request

# Python's isolated mode leaves the script's own directory out of the module search path.
sys.path.insert(0, str(Path(__file__).resolve().parent))

import model_fetch  # noqa: E402  (needs the path above)


LISTEN_PORT = 8080
MAX_REQUEST_BYTES = 4096
READ_SECONDS = 30
HEALTH_SECONDS = 2
# Shorter than the stop grace period of the Compose service.
STOP_SECONDS = 10

RUNNING = "running"
COMPLETED = "completed"
FAILED = "failed"
CANCELLED = "cancelled"

INSTALLED = "installed"
INCOMPLETE = "incomplete"
MISSING = "missing"
CONFLICT = "conflict"


class Refusal(Exception):
    """A request that starts nothing, with its HTTP status and one fixed code."""

    def __init__(self, status: int, code: str) -> None:
        super().__init__(code)
        self.status = status
        self.code = code


class Cancelled(Exception):
    """The running download was asked to stop."""


@dataclass
class Job:
    """One requested download; `received` counts the files that were already there too."""

    identifier: str
    model: str
    total: int
    received: int = 0
    state: str = RUNNING
    error: str | None = None

    def document(self) -> dict:
        """Return the job as the module header describes it."""
        return {"id": self.identifier, "model": self.model, "state": self.state, "receivedBytes": self.received,
                "totalBytes": self.total, "error": self.error}


def event(log: TextIO, name: str, **facts: object) -> None:
    """Write one log line of fixed names and values that hold no address and no server text."""
    print(" ".join([f"event={name}", *(f"{key}={value}" for key, value in facts.items())]), file=log, flush=True)


def model_state(model: model_fetch.Model, directory: Path) -> str:
    """Return the state of one model by the names and sizes of its files."""
    states = {model_fetch.installed_state(item, directory) for item in model.files}
    if model_fetch.OTHER_CONTENT in states:
        return CONFLICT
    if states == {model_fetch.INSTALLED}:
        return INSTALLED
    return INCOMPLETE if model_fetch.INSTALLED in states else MISSING


class Downloads:
    """Run the downloads of one model directory; every method may be called from any thread."""

    def __init__(self, catalog: dict[str, model_fetch.Model], directory: Path,
                 opener: urllib.request.OpenerDirector, log: TextIO) -> None:
        self._catalog = catalog
        self._directory = directory
        self._opener = opener
        self._log = log
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._job: Job | None = None
        self._thread: threading.Thread | None = None

    def describe(self) -> dict:
        """Return the state of every catalog model, the free disk space and the last job."""
        try:
            free = shutil.disk_usage(self._directory).free
        except OSError:
            free = None
        with self._lock:
            job = None if self._job is None else self._job.document()
        # Read after the job, so that a job seen as completed is always followed by its installed files.
        models = [{"id": model.identifier, "state": model_state(model, self._directory)}
                  for model in self._catalog.values()]
        return {"models": models, "freeBytes": free, "job": job}

    def start(self, identifier: object, license_id: object) -> dict:
        """Start the download of one catalog model and return its job.

        Raises Refusal 404 `unknown-model`, 409 `license-mismatch`, `busy`, `already-installed` or
        `file-conflict`; then nothing was started.
        """
        model = self._catalog.get(identifier) if isinstance(identifier, str) else None
        if model is None:
            raise Refusal(404, "unknown-model")
        if license_id != model.license_id:
            raise Refusal(409, "license-mismatch")
        with self._lock:
            if self._job is not None and self._job.state == RUNNING:
                raise Refusal(409, "busy")
            state = model_state(model, self._directory)
            if state in (INSTALLED, CONFLICT):
                raise Refusal(409, "already-installed" if state == INSTALLED else "file-conflict")
            job = Job(secrets.token_hex(8), model.identifier, sum(item.size for item in model.files))
            self._stop.clear()
            self._job = job
            self._thread = threading.Thread(target=self._run, args=(job, model), name="model-download", daemon=True)
            self._thread.start()
            event(self._log, "started", model=model.identifier, bytes=job.total)
            return job.document()

    def cancel(self) -> dict:
        """Ask the running download to stop and return its job; Refusal 409 `no-job` when none runs."""
        with self._lock:
            if self._job is None or self._job.state != RUNNING:
                raise Refusal(409, "no-job")
            self._stop.set()
            return self._job.document()

    def close(self) -> None:
        """Stop the running download and wait up to STOP_SECONDS until its part files are gone."""
        self._stop.set()
        thread = self._thread
        if thread is not None:
            thread.join(STOP_SECONDS)

    def _advance(self, job: Job, count: int) -> None:
        """Count received bytes, or raise Cancelled once a stop was requested."""
        if self._stop.is_set():
            raise Cancelled
        with self._lock:
            job.received += count

    def _run(self, job: Job, model: model_fetch.Model) -> None:
        """Install the model and record how it ended; no exception leaves this thread."""
        state, error = COMPLETED, None
        try:
            model_fetch.install([model], self._directory, self._opener, report=lambda _message: None,
                                progress=lambda count: self._advance(job, count))
        except Cancelled:
            state = CANCELLED
        except model_fetch.FetchError as failure:
            state, error = FAILED, failure.code
        except Exception:
            state, error = FAILED, "internal-error"
        event(self._log, state, model=model.identifier, **({} if error is None else {"code": error}))
        with self._lock:
            job.state, job.error = state, error


class Handler(http.server.BaseHTTPRequestHandler):
    """Map the routes of the module header onto one `Downloads`; every answer is JSON."""

    server: "DownloadServer"
    protocol_version = "HTTP/1.1"
    timeout = READ_SECONDS

    def log_message(self, format: str, *args: object) -> None:
        """Say nothing: the default line would print request paths without the fixed-code rule."""

    def answer(self, status: int, document: dict) -> None:
        """Send one JSON document and close, so that no partly read request can linger."""
        body = json.dumps(document).encode("utf-8")
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def run(self, success: int, action: Callable[[], dict]) -> None:
        """Answer `success` with what `action` returns, or its fixed code; other faults answer 500."""
        try:
            status, document = success, action()
        except Refusal as refusal:
            event(self.server.log, "refused", code=refusal.code, status=refusal.status)
            status, document = refusal.status, {"error": refusal.code}
        except Exception:
            event(self.server.log, "request-failed", code="internal-error")
            status, document = 500, {"error": "internal-error"}
        self.answer(status, document)

    def json_body(self, fields: set[str]) -> dict:
        """Return a small JSON object with exactly these fields; anything else is `invalid-request`."""
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            raise Refusal(400, "invalid-request") from None
        if not 0 <= length <= MAX_REQUEST_BYTES:
            raise Refusal(400, "invalid-request")
        try:
            document = json.loads(self.rfile.read(length) or b"{}")
        except ValueError:
            raise Refusal(400, "invalid-request") from None
        if not isinstance(document, dict) or set(document) != fields:
            raise Refusal(400, "invalid-request")
        return document

    def do_GET(self) -> None:
        """Serve the health and state routes."""
        if self.path == "/healthz":
            self.answer(200, {"status": "serving"})
        elif self.path == "/v1/downloads":
            self.run(200, self.server.downloads.describe)
        else:
            self.answer(404, {"error": "unknown-route"})

    def do_POST(self) -> None:
        """Serve the start and cancel routes; both answer before the download has ended."""
        downloads = self.server.downloads

        def start() -> dict:
            body = self.json_body({"model", "license"})
            return {"job": downloads.start(body["model"], body["license"])}

        def cancel() -> dict:
            self.json_body(set())
            return {"job": downloads.cancel()}

        route = {"/v1/downloads": start, "/v1/cancel": cancel}.get(self.path)
        if route is None:
            self.answer(404, {"error": "unknown-route"})
        else:
            self.run(202, route)


class DownloadServer(http.server.ThreadingHTTPServer):
    """Serve one `Downloads`. Threads keep every route answering while a download runs."""

    daemon_threads = True

    def __init__(self, address: tuple[str, int], downloads: Downloads, log: TextIO) -> None:
        super().__init__(address, Handler)
        self.downloads = downloads
        self.log = log

    def handle_error(self, request: object, client_address: object) -> None:
        """Log a dropped connection by code: the default traceback can quote request data."""
        event(self.log, "connection-failed")


def healthy(port: int = LISTEN_PORT) -> bool:
    """Return whether the service in this container answers its health route."""
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=HEALTH_SECONDS)
    try:
        connection.request("GET", "/healthz")
        return connection.getresponse().status == 200
    except (OSError, http.client.HTTPException):
        return False
    finally:
        connection.close()


def stop_on_signal(_signal_number: int, _frame: object) -> NoReturn:
    """Turn `docker stop` into a normal unwind of `serve_forever`. PID 1 would otherwise ignore SIGTERM."""
    raise SystemExit(0)


def main(argv: Sequence[str] | None = None) -> int:
    """Serve until SIGTERM, or run the health check, and return the documented exit status."""
    parser = argparse.ArgumentParser(prog="model_downloads", description=__doc__.splitlines()[0])
    parser.add_argument("--health", action="store_true", help="check the service in this container and exit")
    parser.add_argument("--catalog", type=Path)
    parser.add_argument("--models-dir", type=Path)
    arguments = parser.parse_args(argv)
    if arguments.health:
        return 0 if healthy() else 1
    if arguments.catalog is None or arguments.models_dir is None:
        parser.error("--catalog and --models-dir are required")
    try:
        catalog = model_fetch.load_catalog(arguments.catalog)
    except model_fetch.CatalogError as failure:
        print(f"model downloads: invalid catalog: {failure}", file=sys.stderr, flush=True)
        return 1
    downloads = Downloads(catalog, arguments.models_dir, model_fetch.default_opener(), sys.stdout)
    signal.signal(signal.SIGTERM, stop_on_signal)
    with DownloadServer(("0.0.0.0", LISTEN_PORT), downloads, sys.stdout) as server:
        event(sys.stdout, "serving", models=len(catalog))
        try:
            server.serve_forever()
        finally:
            downloads.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
