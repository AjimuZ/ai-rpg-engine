"""Run one command of the ordinary CI and name what failed in its annotations.

A hosted log can only be read by somebody signed in, while the annotations of a public run
are public. The command's output passes through unchanged and its exit status is returned, so
a step wrapped in this script passes and fails exactly as before. Only when the command fails,
``::error`` workflow commands follow with, in this order of preference:

* the failed cases of the JUnit reports given with ``--reports`` (Surefire, Vitest);
* the ``FAIL:``/``ERROR:`` blocks of a Python ``unittest`` run found in the output;
* the last lines of the output.

The runner keeps ten errors for one step and 4,096 characters for each, so several failures
share an annotation, each cut to one short paragraph, and the last one says how many were left
out. The script reads the output and the reports only; it needs no network, account or secret.

Usage: ``python tools/repository_checks/report_failures.py [--reports GLOB]... COMMAND [ARGUMENT]...``
"""

from __future__ import annotations

from collections import deque
import glob
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree

MAX_ANNOTATIONS = 10
MAX_MESSAGE = 4096
MAX_FAILURE = 420
TAIL_LINES = 40
# Enough for every unittest traceback of one run; an endless output cannot fill the memory.
KEPT_LINES = 20000


def one_line(text: str, limit: int) -> str:
    """Collapse white space and cut to ``limit`` characters, marking a cut with an ellipsis."""
    flat = " ".join(text.split())
    return flat if len(flat) <= limit else flat[: limit - 1] + "…"


def place_of(text: str) -> str:
    """The first test source position of a stack trace, or an empty string."""
    found = re.search(r"\((\w*(?:Test|Tests|IT)\.java:\d+)\)|([\w./-]+\.spec\.ts:\d+)", text)
    return (found.group(1) or found.group(2)) if found else ""


def describe(name: str, message: str, trace: str) -> str:
    """One failure as a short paragraph: name, position, message and the innermost cause."""
    place = place_of(trace)
    causes = re.findall(r"^\s*Caused by: (.*)$", trace, re.M)
    text = f"{one_line(name, 130)}{f' ({place})' if place else ''}: {one_line(message, 230)}"
    if causes and one_line(causes[-1], 60) not in text:
        text += f" | caused by {one_line(causes[-1], 200)}"
    return one_line(text, MAX_FAILURE)


def report_failures(patterns: list[str], since: float) -> list[str]:
    """The failed cases of every JUnit report that matches and was written after ``since``.

    A report that cannot be read is named as a failure itself: it must not look like success.
    """
    failures: list[str] = []
    for path in sorted({p for pattern in patterns for p in glob.glob(pattern, recursive=True)}):
        if os.path.getmtime(path) < since:
            continue
        try:
            cases = list(ElementTree.parse(path).getroot().iter("testcase"))
        except ElementTree.ParseError as error:
            failures.append(f"{os.path.basename(path)} cannot be read: {error}")
            continue
        for case in cases:
            for kind in ("failure", "error"):
                for found in case.findall(kind):
                    owner = case.get("classname", "").rsplit("/", 1)[-1].removeprefix("org.rpgengine.")
                    trace = found.text or ""
                    message = found.get("message") or trace or found.get("type") or kind
                    failures.append(describe(f"{owner} {case.get('name', '')}", message, trace))
    return failures


def unittest_failures(output: str) -> list[str]:
    """The failed cases of a Python ``unittest`` run, each with the last line of its traceback."""
    failures: list[str] = []
    # The first line of a test's docstring may stand between its name and the ruler.
    blocks = re.findall(r"^={70}\n(FAIL|ERROR): ([^\n]*)\n(?:[^\n]*\n)?-{70}\n(.*?)(?=^={70}$|^-{70}$)", output, re.M | re.S)
    for kind, name, trace in blocks:
        frames = [i for i, line in enumerate(trace.splitlines()) if line.startswith("  File ")]
        lines = trace.splitlines()
        # What follows the last frame is the exception with its own, possibly long, message.
        message = "\n".join(lines[frames[-1] + 1:] if frames else lines)
        where = re.search(r'"(?:.*[/\\])?([^/\\"]+)", line (\d+)', lines[frames[-1]]) if frames else None
        failures.append(one_line(f"{kind} {name}{f' ({where.group(1)}:{where.group(2)})' if where else ''}: {message}", MAX_FAILURE))
    return failures


def packed(failures: list[str]) -> list[str]:
    """Join failures into at most ``MAX_ANNOTATIONS`` messages; the last tells how many are missing."""
    messages: list[str] = []
    taken = 0
    room = MAX_MESSAGE - 60
    for failure in failures:
        entry = f"- {failure}"
        if messages and len(messages[-1]) + 1 + len(entry) <= room:
            messages[-1] += "\n" + entry
        elif len(messages) < MAX_ANNOTATIONS:
            messages.append(entry)
        else:
            break
        taken += 1
    if taken < len(failures):
        messages[-1] += f"\n- and {len(failures) - taken} more"
    return messages


def escaped(text: str, title: bool = False) -> str:
    """Encode text for a workflow command, so that it can neither end nor start another one."""
    text = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return text.replace(":", "%3A").replace(",", "%2C") if title else text


def commands(failures: list[str], output: list[str]) -> list[str]:
    """The workflow commands for a failed run, from its failures or else the end of its output."""
    if failures:
        title = f"{len(failures)} failed"
        messages = packed(failures)
    else:
        title = "Last lines of the output"
        messages = ["\n".join(line[:400] for line in output[-TAIL_LINES:])[-MAX_MESSAGE:] or "The command printed nothing."]
    total = len(messages)
    return [f"::error title={escaped(f'{title} ({number}/{total})', title=True)}::{escaped(message)}"
            for number, message in enumerate(messages, start=1)]


def main(argv: list[str]) -> int:
    """Run the command and return its status; 2 when none is given, 127 when it cannot start."""
    patterns: list[str] = []
    while len(argv) >= 2 and argv[0] == "--reports":
        patterns.append(argv[1])
        argv = argv[2:]
    if not argv:
        print(__doc__.rsplit("Usage: ", 1)[1].strip(), file=sys.stderr)
        return 2
    # File times can be coarser than the clock; one second cannot reach back to another run's report.
    since = time.time() - 1
    kept: deque[str] = deque(maxlen=KEPT_LINES)
    sink = sys.stdout.buffer
    try:
        with subprocess.Popen(argv, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as process:
            for raw in process.stdout:
                sink.write(raw)
                sink.flush()
                kept.append(raw.decode("utf-8", "replace").rstrip("\r\n"))
        status = process.returncode
    except OSError as error:
        kept.append(f"{argv[0]} cannot start: {error}")
        status = 127
    if status != 0:
        failures = report_failures(patterns, since) or unittest_failures("\n".join(kept))
        for command in commands(failures, list(kept)):
            sink.write((command + "\n").encode("utf-8"))
        sink.flush()
    return status if status >= 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
