import json
import unittest

import ci


class FakeGitHub:
    """Answers each `run list` with the next set of runs, the last one again and again."""

    def __init__(self, *polls, log="##[error]broken"):
        self.polls, self.log, self.runs = list(polls), log, []

    def __call__(self, *arguments):
        if arguments[:2] == ("run", "list"):
            self.runs = self.polls.pop(0) if len(self.polls) > 1 else self.polls[0]
            if isinstance(self.runs, Exception):
                raise self.runs
            return json.dumps(self.runs)
        if arguments[:2] == ("run", "view"):
            return json.dumps({"jobs": next(it["jobs"] for it in self.runs if str(it["databaseId"]) == arguments[2])})
        return self.log


def run(conclusion="", jobs=(), name="CI", number=1):
    return {"databaseId": number, "workflowName": name, "status": "completed" if conclusion else "in_progress", "conclusion": conclusion, "jobs": list(jobs)}


def job(name, conclusion=""):
    return {"databaseId": 7, "name": name, "status": "completed" if conclusion else "in_progress", "conclusion": conclusion, "url": "https://job"}


class CiTest(unittest.TestCase):
    def watch(self, *polls, timeout=1500, log="##[error]broken"):
        self.now, self.said = 0, []

        def sleep(seconds):
            self.now += seconds

        code = ci.watch("abc", timeout, FakeGitHub(*polls, log=log), lambda: self.now, sleep, self.said.append)
        return code, "\n".join(self.said)

    def test_it_waits_until_every_run_passed(self):
        code, said = self.watch([run()], [run("success"), run(name="CodeQL", number=2)], [run("success"), run("skipped", name="CodeQL", number=2)])
        self.assertEqual((code, said), (0, "CI: success\nCodeQL: skipped"))

    def test_a_workflow_that_registers_late_still_counts(self):
        late = run(name="CodeQL", number=2, jobs=[job("analyze", "failure")])
        self.assertEqual(self.watch([run("success")], [run("success"), late])[0], 1)

    def test_it_ends_at_the_first_failed_job_while_others_run(self):
        code, said = self.watch([run(jobs=[job("backend", "failure"), job("e2e")])], log="2027-01-02T00:00:00.1Z AppTest > fails() FAILED\n2027-01-02T00:00:00.1Z ##[error]exit 1")
        self.assertEqual(code, 1)
        self.assertIn("CI / backend: failure https://job", said)
        self.assertIn("AppTest > fails() FAILED\n##[error]exit 1", said)
        self.assertIn("Still running: CI (e2e)", said)

    def test_a_cancelled_job_and_a_run_without_jobs_fail(self):
        self.assertEqual(self.watch([run("cancelled", [job("e2e", "cancelled")])])[0], 1)
        self.assertEqual(self.watch([run("startup_failure")])[0], 1)

    def test_github_that_does_not_answer_is_said_and_ends_the_wait(self):
        code, said = self.watch(ci.GitHubError("no route to host"))
        self.assertEqual(code, 2)
        self.assertEqual(said.count("no route to host"), ci.ERRORS_IN_A_ROW)

    def test_one_error_of_github_is_survived(self):
        self.assertEqual(self.watch(ci.GitHubError("502"), [run("success")])[0], 0)

    def test_a_commit_without_runs_and_a_timeout_end_the_wait(self):
        self.assertEqual(self.watch([])[0], 2)
        code, said = self.watch([run(jobs=[job("e2e")])], timeout=600)
        self.assertEqual((code, said), (3, "Not done after 10 minutes: CI (e2e)"))

    def test_the_excerpt_keeps_telling_lines_before_the_end_and_every_error(self):
        log = "\n".join(["AppTest > fails() FAILED", *["noise"] * 50, "##[error]one", "after", "##[error]two"])
        lines = ci.excerpt(log)
        self.assertEqual((lines[0], lines[-2:]), ("AppTest > fails() FAILED", ["##[error]one", "##[error]two"]))
        self.assertLess(len(lines), 40)

    def test_an_empty_log_is_no_error(self):
        self.assertEqual(ci.excerpt(""), ["..."])


if __name__ == "__main__":
    unittest.main()
