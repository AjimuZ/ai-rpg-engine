"""Show, install, list, verify and remove catalog model files inside one-off containers.

`start.sh --models fetch|list|verify|remove` runs this file through four Compose services:
`models-license` (no network, no model directory), `models-fetch` (egress, writable model
directory), `models-check` (no network, read-only directory) and `models-remove` (no network,
writable directory); see docs/34-inference-backends-and-model-selection.md section 5. The
owner's confirmation is asked on the host, because the container has no terminal.

Commands:

    describe --catalog FILE ID...
    install --catalog FILE --models-dir DIR --accepted ID[,ID...] ID...
    list --catalog FILE --models-dir DIR [ID...]
    verify --catalog FILE --models-dir DIR [ID...]
    remove --catalog FILE --models-dir DIR --confirmed ID[,ID...] ID...

Exit status: 0 success; 1 a malformed catalog, a download, verification or filesystem
failure, or a refused removal; 2 a usage error, an unknown model ID or an ID without
confirmation; 130 and 143 an interrupted or stopped run.

Guarantees of `install`:

- every requested file is downloaded and verified, by exact size and SHA-256, before the
  first file is installed, so any failure installs nothing from that command;
- an existing file is never overwritten: identical content is reused, other content fails
  the command before any download;
- unfinished downloads stay in `.partial/`, end in `.part` so that the model server's
  directory scan ignores them, and are removed on failure and on a stop signal. A hard kill
  can leave them behind; the next `install` removes them. That also fails a concurrent
  `install` on the same directory, which then installs nothing;
- only HTTPS URLs and HTTPS redirects are followed. Redirects may change host, because the
  publishers serve files from their storage hosts and the hash decides the file's identity.

Guarantees of `remove`: it deletes only plain files that have a catalog name and exactly the
catalog size, keeps a file that another installed catalog model needs, and refuses the whole
command before the first deletion when any named file is something else.

`model_downloads.py` beside this file uses the same functions for downloads that the owner starts
in the application (ADR 0063).

The standard library is the only dependency, because the pinned image adds nothing else.
"""

import argparse
from collections.abc import Callable, Iterable, Sequence
from dataclasses import dataclass
import errno
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import signal
import sys
import tempfile
from typing import NoReturn
import urllib.error
import urllib.parse
import urllib.request


SCHEMA = "rpg-engine.model-catalog/1"
# Same rules as org.rpgengine.inference.catalog.ModelCatalog, which remains the strict parser.
ID_RULE = re.compile(r"[a-z0-9][a-z0-9._-]{0,63}")
# No path separator can pass: the name becomes a path below the model directory.
FILE_NAME_RULE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,159}")
SHA256_RULE = re.compile(r"[0-9a-f]{64}")
EXTENSIONS = {"gguf": ".gguf", "safetensors": ".safetensors"}
STAGING_DIRECTORY = ".partial"
PART_SUFFIX = ".part"
CHUNK_BYTES = 1024 * 1024
PROGRESS_BYTES = 1024 * 1024 * 1024
SOCKET_TIMEOUT_SECONDS = 60
USER_AGENT = "rpg-engine-model-fetch"
# The server's user 65534 must be able to read what this command's user installs.
INSTALLED_MODE = 0o644

USAGE_STATUS = 2
FAILURE_STATUS = 1
INTERRUPTED_STATUS = 130
STOPPED_STATUS = 143

# States of a catalog file in the model directory, as `installed_state` returns them.
INSTALLED = "installed"
MISSING = "missing"
OTHER_CONTENT = "not the catalog's file (another size, or not a plain file)"
# What an interrupt leaves behind, by command.
INTERRUPTED_NOTES = {"install": "nothing new was installed",
                     "remove": "a file reported as removed is gone, the others are untouched"}


class CatalogError(Exception):
    """The catalog cannot be trusted as input; the message names the JSON location."""


class RequestError(Exception):
    """The request names an unknown model or lacks confirmation; nothing was attempted."""


class FetchError(Exception):
    """A download, verification or filesystem step failed; nothing was installed.

    `code` is one of the fixed names `source-refused`, `source-unreachable`, `size-mismatch`,
    `digest-mismatch`, `file-conflict`, `no-space` and `directory-failure`, for a caller that must
    not show the message.
    """

    def __init__(self, message: str, code: str) -> None:
        super().__init__(message)
        self.code = code


class RemovalError(Exception):
    """A removal was refused or stopped; the message says what is left in place."""


@dataclass(frozen=True)
class ModelFile:
    """One catalog file: a plain name, an HTTPS URL, its exact size and digest."""

    name: str
    url: str
    size: int
    sha256: str
    role: str


@dataclass(frozen=True)
class Model:
    """The catalog facts needed to show a license and to install the files."""

    identifier: str
    display_name: str
    page: str
    license_id: str
    license_class: str
    license_url: str
    license_basis: str
    attribution: str
    content_notes: tuple[str, ...]
    files: tuple[ModelFile, ...]


def text_field(node: dict, name: str, location: str) -> str:
    """Return the non-empty string `name`, or raise CatalogError naming its location."""
    value = node.get(name)
    if not isinstance(value, str) or not value:
        raise CatalogError(f"{location}/{name} must be a non-empty string")
    return value


def https_field(node: dict, name: str, location: str) -> str:
    """Return the HTTPS URL `name`; any other scheme is a CatalogError."""
    value = text_field(node, name, location)
    parts = urllib.parse.urlsplit(value)
    if parts.scheme != "https" or not parts.hostname:
        raise CatalogError(f"{location}/{name} must be an HTTPS URL")
    return value


def parse_file(node: object, extension: str, location: str) -> ModelFile:
    """Return one validated file; its name, URL, size and digest are all required."""
    if not isinstance(node, dict):
        raise CatalogError(f"{location} must be an object")
    name = text_field(node, "name", location)
    if not FILE_NAME_RULE.fullmatch(name) or not name.endswith(extension):
        raise CatalogError(f"{location}/name must be a plain file name ending in {extension}")
    size = node.get("bytes")
    if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
        raise CatalogError(f"{location}/bytes must be a positive integer")
    digest = text_field(node, "sha256", location)
    if not SHA256_RULE.fullmatch(digest):
        raise CatalogError(f"{location}/sha256 must be 64 lower-case hexadecimal characters")
    return ModelFile(name, https_field(node, "url", location), size, digest,
                     text_field(node, "role", location))


def parse_model(node: object, location: str) -> Model:
    """Return one validated entry with at least one file."""
    if not isinstance(node, dict):
        raise CatalogError(f"{location} must be an object")
    identifier = text_field(node, "id", location)
    if not ID_RULE.fullmatch(identifier):
        raise CatalogError(f"{location}/id is not a valid model ID")
    extension = EXTENSIONS.get(node.get("format"))
    if extension is None:
        raise CatalogError(f"{location}/format must be gguf or safetensors")
    source, license_node, files = node.get("source"), node.get("license"), node.get("files")
    if not isinstance(source, dict) or not isinstance(license_node, dict):
        raise CatalogError(f"{location} needs source and license objects")
    if not isinstance(files, list) or not files:
        raise CatalogError(f"{location}/files must be a non-empty array")
    notes = node.get("contentNotes")
    if not isinstance(notes, list) or not all(isinstance(note, str) for note in notes):
        raise CatalogError(f"{location}/contentNotes must be an array of strings")
    return Model(identifier, text_field(node, "displayName", location),
                 https_field(source, "page", f"{location}/source"),
                 text_field(license_node, "id", f"{location}/license"),
                 text_field(license_node, "class", f"{location}/license"),
                 https_field(license_node, "url", f"{location}/license"),
                 text_field(license_node, "basis", f"{location}/license"),
                 text_field(node, "attribution", location), tuple(notes),
                 tuple(parse_file(item, extension, f"{location}/files/{index}")
                       for index, item in enumerate(files)))


def load_catalog(path: Path) -> dict[str, Model]:
    """Return the catalog's models by ID, in catalog order.

    Raises CatalogError for an unreadable file, another schema, a duplicate ID or any field
    this command relies on. Other fields stay the business of the backend's strict parser.
    """
    try:
        document = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as failure:
        raise CatalogError(f"cannot read the catalog: {failure}") from failure
    if not isinstance(document, dict) or document.get("schema") != SCHEMA:
        raise CatalogError(f"/schema must be {SCHEMA}")
    entries = document.get("entries")
    if not isinstance(entries, list):
        raise CatalogError("/entries must be an array")
    models: dict[str, Model] = {}
    for index, node in enumerate(entries):
        model = parse_model(node, f"/entries/{index}")
        if model.identifier in models:
            raise CatalogError(f"/entries/{index}/id repeats {model.identifier}")
        models[model.identifier] = model
    return models


def select_models(catalog: dict[str, Model], identifiers: Iterable[str]) -> list[Model]:
    """Return the named models once each, in request order; an unknown ID is a RequestError."""
    selected: dict[str, Model] = {}
    for identifier in identifiers:
        if identifier not in catalog:
            raise RequestError(f"unknown model ID '{identifier}'. Catalog IDs: {', '.join(catalog)}")
        selected[identifier] = catalog[identifier]
    if not selected:
        raise RequestError("name at least one model ID")
    return list(selected.values())


def describe(models: Iterable[Model]) -> str:
    """Return what the owner must read before accepting: license, source, files and notes."""
    lines: list[str] = []
    for model in models:
        total = sum(item.size for item in model.files)
        lines += [f"Model {model.identifier}: {model.display_name}",
                  f"  License: {model.license_id} (class {model.license_class}, basis {model.license_basis})",
                  f"  License terms: {model.license_url}",
                  f"  Source: {model.page}",
                  f"  Attribution: {model.attribution}"]
        if model.content_notes:
            lines.append(f"  Content notes: {', '.join(model.content_notes)}")
        lines.append(f"  Download: {total} bytes ({total / PROGRESS_BYTES:.2f} GiB)")
        for item in model.files:
            lines += [f"  File ({item.role}): {item.name}, {item.size} bytes",
                      f"    URL: {item.url}",
                      f"    SHA-256: {item.sha256}"]
    return "\n".join(lines)


class HttpsOnlyRedirects(urllib.request.HTTPRedirectHandler):
    """Follow redirects only to HTTPS; a downgrade or a file URL raises FetchError."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """Return the next request, after refusing every scheme except HTTPS."""
        if urllib.parse.urlsplit(newurl).scheme != "https":
            raise FetchError(f"refused a redirect from {req.full_url} to a non-HTTPS address", "source-refused")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def default_opener() -> urllib.request.OpenerDirector:
    """Return the production opener. Tests pass their own to `main`; no setting replaces it."""
    opener = urllib.request.build_opener(HttpsOnlyRedirects())
    opener.addheaders = [("User-Agent", USER_AGENT)]
    return opener


def file_sha256(path: Path) -> str:
    """Return the lower-case SHA-256 of a file's content, read in bounded chunks."""
    digest = hashlib.sha256()
    with path.open("rb") as source:
        while chunk := source.read(CHUNK_BYTES):
            digest.update(chunk)
    return digest.hexdigest()


def is_installed(item: ModelFile, destination: Path) -> bool:
    """Return whether `destination` already holds exactly this file.

    False when nothing is there. A symbolic link, another size or another digest raises
    FetchError, because the command never replaces something it did not verify.
    """
    if not os.path.lexists(destination):
        return False
    if (destination.is_file() and not destination.is_symlink()
            and destination.stat().st_size == item.size and file_sha256(destination) == item.sha256):
        return True
    raise FetchError(f"{item.name} already exists in the model directory with other content; "
                     "move it away and rerun. It was left untouched.", "file-conflict")


def planned_files(models: Iterable[Model]) -> list[ModelFile]:
    """Return each file once; two entries naming one file with other content is a FetchError."""
    planned: dict[str, ModelFile] = {}
    for model in models:
        for item in model.files:
            earlier = planned.setdefault(item.name, item)
            if (earlier.size, earlier.sha256) != (item.size, item.sha256):
                raise FetchError(f"two requested models use the file name {item.name} with different content",
                                 "file-conflict")
    return list(planned.values())


def storage_code(failure: OSError) -> str | None:
    """Return the code of a failure of the model directory, or None for one of the connection."""
    if failure.errno in (errno.ENOSPC, errno.EDQUOT):
        return "no-space"
    return "directory-failure" if failure.errno in (errno.EACCES, errno.EPERM, errno.EROFS, errno.EIO) else None


def no_progress(_count: int) -> None:
    """Ignore received bytes; the commands report whole files instead."""


def download_verified(item: ModelFile, stage: Path, opener: urllib.request.OpenerDirector,
                      report: Callable[[str], None], progress: Callable[[int], None] = no_progress) -> Path:
    """Download one file into `stage` and return its path after exact verification.

    `progress` gets the size of every chunk before it is written. An exception it raises ends the
    download and reaches the caller.

    A declared length is checked before the first byte is written, and reading stops as soon
    as the size is exceeded, so a wrong or endless response costs no more than the catalog
    size. Raises FetchError for a wrong size or digest and for any transfer failure.
    """
    target = stage / (item.name + PART_SUFFIX)
    digest = hashlib.sha256()
    received = 0
    report(f"downloading {item.name} ({item.size} bytes)")
    try:
        with opener.open(item.url, timeout=SOCKET_TIMEOUT_SECONDS) as response:
            declared = response.headers.get("Content-Length")
            if declared is not None and declared.isdigit() and int(declared) != item.size:
                raise FetchError(f"{item.name}: size mismatch, the source declares {declared} bytes "
                                 f"and the catalog {item.size}", "size-mismatch")
            with target.open("xb") as sink:
                while chunk := response.read(CHUNK_BYTES):
                    received += len(chunk)
                    if received > item.size:
                        raise FetchError(f"{item.name}: size mismatch, more than the catalog's {item.size} bytes",
                                         "size-mismatch")
                    progress(len(chunk))
                    digest.update(chunk)
                    sink.write(chunk)
                    if received // PROGRESS_BYTES > (received - len(chunk)) // PROGRESS_BYTES:
                        report(f"  {item.name}: {received} of {item.size} bytes")
                sink.flush()
                os.fsync(sink.fileno())
    except urllib.error.HTTPError as failure:
        raise FetchError(f"{item.name}: the source answered HTTP {failure.code}; if it asks for "
                         "a sign-in, this command cannot provide one", "source-refused") from failure
    except (urllib.error.URLError, http.client.HTTPException, OSError) as failure:
        code = storage_code(failure) if isinstance(failure, OSError) else None
        raise FetchError(f"{item.name}: download failed: {failure}", code or "source-unreachable") from failure
    if received != item.size:
        raise FetchError(f"{item.name}: size mismatch, received {received} bytes and the catalog has {item.size}",
                         "size-mismatch")
    if digest.hexdigest() != item.sha256:
        raise FetchError(f"{item.name}: SHA-256 mismatch, received {digest.hexdigest()} "
                         f"and the catalog has {item.sha256}", "digest-mismatch")
    try:
        target.chmod(INSTALLED_MODE)
    except OSError:
        # Docker Desktop's Windows shares ignore modes and may refuse the call; every
        # container reads those files anyway.
        pass
    return target


def commit(staged: Sequence[tuple[ModelFile, Path]], models_dir: Path, report: Callable[[str], None]) -> None:
    """Move verified files into place, undoing this run's moves if one of them fails.

    A file that appeared after the first check is left alone and fails the command.
    """
    installed: list[Path] = []
    try:
        for item, source in staged:
            destination = models_dir / item.name
            if os.path.lexists(destination):
                raise FetchError(f"{item.name} appeared in the model directory during this run. It was left untouched.",
                                 "file-conflict")
            os.replace(source, destination)
            installed.append(destination)
    except BaseException:
        for destination in installed:
            destination.unlink(missing_ok=True)
        raise
    for destination in installed:
        report(f"installed {destination.name}")


def check_free_space(models_dir: Path, required: int) -> None:
    """Raise FetchError when the model directory's disk cannot hold `required` more bytes."""
    free = shutil.disk_usage(models_dir).free
    if free < required:
        raise FetchError(f"the model directory has {free} bytes free and this download needs {required}", "no-space")


def install(models: Sequence[Model], models_dir: Path, opener: urllib.request.OpenerDirector,
            report: Callable[[str], None] = print, progress: Callable[[int], None] = no_progress) -> None:
    """Install the models' files all together, or none of them (see the module guarantees).

    Requires an existing model directory. Raises FetchError with nothing new installed. `progress`
    gets the bytes of a file that is already there, then those of every received chunk; an exception
    it raises stops the run, which then installs nothing and removes its part files.
    """
    staging = models_dir / STAGING_DIRECTORY
    try:
        pending = []
        for item in planned_files(models):
            if is_installed(item, models_dir / item.name):
                report(f"{item.name} is already installed and verified")
                progress(item.size)
            else:
                pending.append(item)
        if not pending:
            return
        check_free_space(models_dir, sum(item.size for item in pending))
        if staging.exists():
            shutil.rmtree(staging)
        staging.mkdir()
        try:
            stage = Path(tempfile.mkdtemp(prefix="run-", dir=staging))
            commit([(item, download_verified(item, stage, opener, report, progress)) for item in pending],
                   models_dir, report)
        finally:
            shutil.rmtree(staging, ignore_errors=True)
    except OSError as failure:
        code = storage_code(failure) or "directory-failure"
        raise FetchError(f"model directory failure: {failure}", code) from failure


def installed_state(item: ModelFile, directory: Path) -> str:
    """Return INSTALLED, MISSING or OTHER_CONTENT by name, type and size. It reads no content."""
    path = directory / item.name
    if not os.path.lexists(path):
        return MISSING
    if path.is_file() and not path.is_symlink() and path.stat().st_size == item.size:
        return INSTALLED
    return OTHER_CONTENT


def is_complete(model: Model, directory: Path) -> bool:
    """Return whether every file of the model is installed."""
    return all(installed_state(item, directory) == INSTALLED for item in model.files)


def list_models(models: Iterable[Model], directory: Path) -> str:
    """Return one line per model with its state and bytes on disk, and one per file it lacks."""
    lines = ["Catalog models, by file name and size (the content is not read; verify reads it):"]
    for model in models:
        states = [(item, installed_state(item, directory)) for item in model.files]
        if all(state == MISSING for _, state in states):
            lines.append(f"  {model.identifier}: not installed")
            continue
        stored = sum(item.size for item, state in states if state == INSTALLED)
        lacking = [f"    {item.name}: {state}" for item, state in states if state != INSTALLED]
        lines.append(f"  {model.identifier}: {'incomplete' if lacking else 'installed'}, "
                     f"{stored} bytes ({stored / PROGRESS_BYTES:.2f} GiB)")
        lines += lacking
    return "\n".join(lines)


def other_files(catalog: dict[str, Model], directory: Path) -> str:
    """Return the model files directly in the directory that no catalog entry names, or an empty string.

    Their names are the owner's, so characters a terminal could interpret are shown as `?`.
    """
    known = {item.name for model in catalog.values() for item in model.files}
    lines = []
    for path in sorted(directory.iterdir()):
        if path.suffix in EXTENSIONS.values() and path.name not in known and path.is_file():
            name = "".join(character if character.isprintable() else "?" for character in path.name)
            lines.append(f"  {name}: {path.stat().st_size} bytes")
    return "\n".join(["Other model files, not from the catalog:", *lines]) if lines else ""


def present_files(catalog: dict[str, Model], directory: Path) -> list[ModelFile]:
    """Return the catalog files found in the directory, each name once.

    When two entries give one name to different files, the one with the size on disk is meant.
    """
    present: dict[str, ModelFile] = {}
    for model in catalog.values():
        for item in model.files:
            state = installed_state(item, directory)
            if state == INSTALLED or (state != MISSING and item.name not in present):
                present[item.name] = item
    return list(present.values())


def verify(files: Iterable[ModelFile], directory: Path, report: Callable[[str], None]) -> bool:
    """Read every file in full and return whether all of them match the catalog's size and SHA-256."""
    matching = True
    for item in files:
        problem = installed_state(item, directory)
        if problem == INSTALLED:
            report(f"reading {item.name} ({item.size} bytes)")
            if file_sha256(directory / item.name) == item.sha256:
                report(f"{item.name}: matches the catalog")
                continue
            problem = "SHA-256 differs from the catalog"
        matching = False
        report(f"{item.name}: {problem}")
    return matching


def remove(catalog: dict[str, Model], models: Sequence[Model], directory: Path,
           report: Callable[[str], None]) -> None:
    """Delete the files of the named models (see the module guarantees).

    A model that is not installed is reported and is no failure. Raises RemovalError before the
    first deletion when a named file is not the catalog's, and when a file changes meanwhile.
    """
    requested = {model.identifier for model in models}
    needed: dict[str, str] = {}
    for model in catalog.values():
        if model.identifier not in requested and is_complete(model, directory):
            for item in model.files:
                needed.setdefault(item.name, model.identifier)
    selected: dict[str, ModelFile] = {}
    for model in models:
        states = [(item, installed_state(item, directory)) for item in model.files]
        foreign = [item.name for item, state in states if state == OTHER_CONTENT]
        if foreign:
            raise RemovalError(f"{', '.join(foreign)}: {OTHER_CONTENT}. Nothing was removed; move or delete it yourself.")
        present = {item.name: item for item, state in states if state == INSTALLED}
        if not present:
            report(f"{model.identifier} is not installed")
        selected.update(present)
    for name, item in selected.items():
        if name in needed:
            report(f"kept {name}: {needed[name]} needs it too")
            continue
        if installed_state(item, directory) != INSTALLED:
            raise RemovalError(f"{name} changed during this command and was left in place")
        (directory / name).unlink()
        report(f"removed {name}")


def stop_on_signal(_signal_number: int, _frame: object) -> NoReturn:
    """Turn `docker stop` into a normal unwind. PID 1 would otherwise ignore SIGTERM."""
    raise SystemExit(STOPPED_STATUS)


def parse_arguments(argv: Sequence[str] | None) -> argparse.Namespace:
    """Return the parsed command line; argparse exits with status 2 on a usage error."""
    parser = argparse.ArgumentParser(prog="model_fetch", description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)
    # Command, whether it opens the model directory, its confirmation option, and its ID count.
    for name, opens_directory, confirmation, count in (
            ("describe", False, None, "+"), ("install", True, "--accepted", "+"), ("list", True, None, "*"),
            ("verify", True, None, "*"), ("remove", True, "--confirmed", "+")):
        command = commands.add_parser(name)
        command.add_argument("--catalog", type=Path, required=True)
        if opens_directory:
            command.add_argument("--models-dir", type=Path, required=True)
        if confirmation:
            command.add_argument(confirmation, dest="confirmed", required=True,
                                 help="comma-separated confirmed model IDs")
        command.add_argument("identifiers", nargs=count, metavar="ID")
    return parser.parse_args(argv)


def require_confirmation(models: Iterable[Model], confirmed: str) -> None:
    """Raise RequestError unless every model is named in the comma-separated `confirmed`."""
    unconfirmed = [model.identifier for model in models if model.identifier not in confirmed.split(",")]
    if unconfirmed:
        raise RequestError(f"no confirmation for: {', '.join(unconfirmed)}")


def run(arguments: argparse.Namespace, opener: urllib.request.OpenerDirector | None,
        report: Callable[[str], None]) -> int:
    """Run the parsed command and return 0, or 1 for a verification that found a difference."""
    catalog = load_catalog(arguments.catalog)
    # `list` and `verify` may name no model, which means all of them.
    models = select_models(catalog, arguments.identifiers) if arguments.identifiers else []
    if arguments.command == "describe":
        report(describe(models))
    elif arguments.command == "install":
        require_confirmation(models, arguments.confirmed)
        install(models, arguments.models_dir, opener or default_opener(), report)
    elif arguments.command == "list":
        report(list_models(models or catalog.values(), arguments.models_dir))
        others = "" if models else other_files(catalog, arguments.models_dir)
        if others:
            report(others)
    elif arguments.command == "verify":
        named = {(item.name, item.sha256): item for model in models for item in model.files}
        files = list(named.values()) if models else present_files(catalog, arguments.models_dir)
        if not files:
            report("no catalog file is in the model directory")
        return 0 if verify(files, arguments.models_dir, report) else FAILURE_STATUS
    else:
        require_confirmation(models, arguments.confirmed)
        remove(catalog, models, arguments.models_dir, report)
    return 0


def main(argv: Sequence[str] | None = None, opener: urllib.request.OpenerDirector | None = None) -> int:
    """Run one command and return the documented exit status. `opener` exists for fixtures."""
    arguments = parse_arguments(argv)
    signal.signal(signal.SIGTERM, stop_on_signal)
    label = "model fetch" if arguments.command in ("describe", "install") else f"model {arguments.command}"

    def complain(message: str) -> None:
        print(f"{label}: {message}", file=sys.stderr, flush=True)

    try:
        return run(arguments, opener, lambda message: print(message, flush=True))
    except RequestError as failure:
        complain(str(failure))
        return USAGE_STATUS
    except CatalogError as failure:
        complain(f"invalid catalog: {failure}")
        return FAILURE_STATUS
    except FetchError as failure:
        complain(str(failure))
        complain("nothing new was installed by this command.")
        return FAILURE_STATUS
    except RemovalError as failure:
        complain(str(failure))
        return FAILURE_STATUS
    except OSError as failure:
        # `install` reports its own; here a file could not be read or deleted.
        complain(f"model directory failure: {failure}")
        return FAILURE_STATUS
    except KeyboardInterrupt:
        complain(f"interrupted; {INTERRUPTED_NOTES.get(arguments.command, 'nothing was changed')}.")
        return INTERRUPTED_STATUS


if __name__ == "__main__":
    sys.exit(main())
