import tempfile
import unittest
from pathlib import Path

import gradle

REPORT = """<testsuite tests="2"><testcase name="passes()" classname="idp.AppTest"/>
<testcase name="fails()" classname="idp.AppTest"><failure message="m">org.opentest4j.AssertionFailedError: expected:&lt;2&gt; but was:&lt;1&gt;
\tat org.junit.Assert.fail(Assert.java:1)
\tat idp.AppTest.fails(AppTest.kt:9)
</failure></testcase></testsuite>"""


class GradleTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.backend = Path(folder.name)

    def report(self, task_folder="modules/identity/build/test-results/test"):
        folder = self.backend / task_folder
        folder.mkdir(parents=True)
        (folder / "TEST-idp.AppTest.xml").write_text(REPORT)

    def summary(self, log, exit_code=1):
        return "\n".join(gradle.summary(log, self.backend, exit_code))

    def test_a_failed_test_comes_with_its_message_and_our_frames(self):
        self.report()
        text = self.summary("> Task :modules:identity:test\n> Task :modules:identity:test FAILED\nBUILD FAILED in 6s")
        self.assertIn("idp.AppTest > fails()", text)
        self.assertIn("expected:<2> but was:<1>", text)
        self.assertIn("idp.AppTest.fails(AppTest.kt:9)", text)
        self.assertNotIn("org.junit.Assert", text)
        self.assertTrue(text.endswith("BUILD FAILED in 6s, 2 tests ran"))

    def test_a_task_that_succeeded_names_no_failure_of_a_first_try(self):
        self.report()
        self.assertEqual(self.summary("> Task :modules:identity:test\nBUILD SUCCESSFUL in 6s", 0), "BUILD SUCCESSFUL in 6s, 2 tests ran")

    def test_the_old_report_of_a_task_that_did_not_run_counts_nothing(self):
        self.report()
        for outcome in ("UP-TO-DATE", "FROM-CACHE", "SKIPPED"):
            self.assertIn(", 0 tests ran", self.summary(f"> Task :modules:identity:test {outcome}\nBUILD SUCCESSFUL in 1s", 0))

    def test_compile_errors_and_findings_are_named_once_from_the_backend_on(self):
        log = f"e: file://{self.backend}/app/A.kt:4:15 Unresolved reference 'x'.\n" * 2 + f"{self.backend}/app/B.kt:9:141 Exceeded max line length"
        self.assertEqual(
            self.summary(log),
            "Compile errors: 1\n  app/A.kt:4:15 Unresolved reference 'x'.\n"
            "ktlint: 1\n  app/B.kt:9:141 Exceeded max line length\nGradle ended with 1, 0 tests ran",
        )

    def test_coverage_below_the_limit_is_named(self):
        rule = "Rule violated for package idp.identity: lines covered ratio is 0.79, but expected minimum is 0.80"
        self.assertIn(rule, self.summary(f"[ant:jacocoReport] {rule}\nBUILD FAILED in 1s"))

    def test_an_unknown_failure_shows_what_gradle_says(self):
        log = "* What went wrong:\nTask 'nope' not found in root project 'idp'.\n\n* Try:\n> Run gradlew tasks\nBUILD FAILED in 1s"
        text = self.summary(log)
        self.assertIn("Task 'nope' not found", text)
        self.assertNotIn("Run gradlew tasks", text)

    def test_a_failure_without_any_reason_shows_the_end_of_the_log(self):
        self.assertIn("Could not create the Java Virtual Machine", self.summary("Could not create the Java Virtual Machine"))

    def test_a_long_list_is_cut_and_says_so(self):
        log = "\n".join(f"e: file:///x/A.kt:{line}:1 wrong" for line in range(25))
        self.assertIn("... and 5 more", self.summary(log))


if __name__ == "__main__":
    unittest.main()
