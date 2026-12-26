"""Tests of the wrapper that names failed CI tests in annotations.

Every case runs small Python programs written for it in a temporary directory. No network,
account, workflow or other tool is involved.
"""

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import report_failures  # noqa: E402  (path setup must precede the import)

SCRIPT = Path(report_failures.__file__)

SUREFIRE = """\
<testsuite name="org.rpgengine.commands.DoorTest">
  <testcase name="opens" classname="org.rpgengine.commands.DoorTest"/>
  <testcase name="closes" classname="org.rpgengine.commands.DoorTest">
    <failure message="expected: &lt;1&gt; but was: &lt;2&gt;" type="AssertionFailedError">x
	at org.rpgengine.commands.DoorTest.closes(DoorTest.java:41)</failure>
  </testcase>
  <testcase name="starts" classname="org.rpgengine.commands.DoorTest">
    <error message="Failed to load ApplicationContext" type="IllegalStateException">java.lang.IllegalStateException
Caused by: outer
	at a.B.c(B.java:1)
Caused by: relation "door" does not exist</error>
  </testcase>
</testsuite>
"""


class ReportFailuresTest(unittest.TestCase):
    """Exit status, pass-through and the text of the annotations."""

    def setUp(self) -> None:
        """Give every case its own directory, removed afterwards."""
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def run_wrapped(self, program: str, *options: str) -> subprocess.CompletedProcess:
        """Run the script around one Python program."""
        return subprocess.run([sys.executable, "-B", str(SCRIPT), *options, sys.executable, "-B", "-c", program],
                              cwd=self.root, capture_output=True, encoding="utf-8")

    def test_success_adds_nothing(self) -> None:
        """A passing command keeps its output and its status, even beside an old failed report."""
        (self.root / "TEST-old.xml").write_text(SUREFIRE, encoding="utf-8")
        done = self.run_wrapped("import sys; print('fine'); print('also', file=sys.stderr)", "--reports", "TEST-*.xml")
        self.assertEqual((0, True, True), (done.returncode, "fine" in done.stdout, "also" in done.stdout))
        self.assertNotIn("::error", done.stdout)

    def test_reports_name_the_failed_cases(self) -> None:
        """Position, message and innermost cause of each failed case; passed cases stay out."""
        program = f"import pathlib, sys; pathlib.Path('TEST-new.xml').write_text({SUREFIRE!r}, encoding='utf-8'); sys.exit(3)"
        done = self.run_wrapped(program, "--reports", "TEST-*.xml")
        self.assertEqual(3, done.returncode)
        errors = [line for line in done.stdout.splitlines() if line.startswith("::error")]
        self.assertEqual(1, len(errors))
        self.assertTrue(errors[0].startswith("::error title=2 failed (1/1)::- commands.DoorTest closes (DoorTest.java:41): "))
        self.assertIn("expected: <1> but was: <2>%0A- commands.DoorTest starts", errors[0])
        self.assertIn('caused by relation "door" does not exist', errors[0])
        self.assertNotIn("opens", errors[0])

    def test_an_unreadable_report_is_named(self) -> None:
        """A cut report is a failure of its own instead of silence."""
        (self.root / "TEST-cut.xml").write_text("<testsuite>", encoding="utf-8")
        self.assertIn("TEST-cut.xml cannot be read", report_failures.report_failures([str(self.root / "*.xml")], 0)[0])

    def test_unittest_blocks_are_found_in_the_output(self) -> None:
        """Failures and errors of a Python suite, with the position of the last frame."""
        (self.root / "test_door.py").write_text(
            "import unittest\nclass Door(unittest.TestCase):\n"
            "    def test_a(self):\n        'Said first.'\n        self.assertEqual(1, 2)\n"
            "    def test_b(self):\n        raise ValueError('jammed')\n"
            "    def test_c(self):\n        pass\n", encoding="utf-8")
        done = self.run_wrapped("import runpy, sys; sys.argv = ['unittest', 'test_door']; sys.path.insert(0, '.'); "
                                "runpy.run_module('unittest', run_name='__main__')")
        error = next(line for line in done.stdout.splitlines() if line.startswith("::error"))
        self.assertIn("title=2 failed (1/1)", error)
        self.assertIn("AssertionError: 1 != 2", error)
        self.assertIn("(test_door.py:7): ", error)
        self.assertIn("ValueError: jammed", error)
        self.assertNotIn("test_c", error)

    def test_other_output_shows_its_end(self) -> None:
        """Without recognizable failures the last lines are shown, encoded as one command."""
        done = self.run_wrapped("import sys\nfor i in range(100): print('line', i)\nprint('50% done')\nsys.exit(1)")
        errors = [line for line in done.stdout.splitlines() if line.startswith("::error")]
        self.assertEqual(1, len(errors))
        self.assertTrue(errors[0].endswith("line 99%0A50%25 done"))
        self.assertNotIn("line 59%0A", errors[0])

    def test_a_command_that_cannot_start(self) -> None:
        """A missing program is a failure with a reason."""
        done = subprocess.run([sys.executable, "-B", str(SCRIPT), str(self.root / "absent")], capture_output=True, encoding="utf-8")
        self.assertEqual(127, done.returncode)
        self.assertIn("cannot start", done.stdout)
        self.assertEqual(2, subprocess.run([sys.executable, "-B", str(SCRIPT)], capture_output=True).returncode)

    def test_many_failures_respect_the_limits(self) -> None:
        """Ten annotations at most, none over the limit, and the rest is counted."""
        failures = [report_failures.describe(f"Case{i} test", "m" * 1000, "") for i in range(400)]
        messages = report_failures.packed(failures)
        self.assertEqual(report_failures.MAX_ANNOTATIONS, len(messages))
        self.assertLessEqual(max(map(len, messages)), report_failures.MAX_MESSAGE)
        shown = sum(message.count("- Case") for message in messages)
        self.assertTrue(messages[-1].endswith(f"- and {400 - shown} more"))


if __name__ == "__main__":
    unittest.main()
