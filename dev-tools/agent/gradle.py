#!/usr/bin/env python3
"""Runs Gradle in backend and prints only what went wrong: compile errors, ktlint findings, failed tests with their message, coverage.

usage: dev-tools/agent/gradle.py <arguments of ./gradlew>

The whole output goes to a file that the last line names. The exit code is the one of Gradle.
"""
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from xml.etree import ElementTree

BACKEND = Path(__file__).resolve().parents[2] / "backend"
SHOWN = 20
MESSAGE_LINES = 12

COMPILE_ERROR = re.compile(r"^e: (?:file://)?(.+)$")
LINT_FINDING = re.compile(r"^(/\S+\.kts?:\d+:\d+ .+)$")
COVERAGE = re.compile(r"Rule violated for .+")
TASK = re.compile(r"^> Task (:\S+?)(?: (FAILED|UP-TO-DATE|NO-SOURCE|SKIPPED|FROM-CACHE))?$")
WENT_WRONG = "* What went wrong:"


def unique(items):
    return list(dict.fromkeys(items))


def results_of(task, backend):
    *project, name = task.strip(":").split(":")
    return sorted((backend.joinpath(*project) / "build" / "test-results" / name).glob("TEST-*.xml"))


def message_of(problem):
    lines = (problem.text or problem.get("message") or "").strip().splitlines()
    message = [line for line in lines if not line.startswith("\tat ")][:MESSAGE_LINES]
    ours = [line.strip() for line in lines if line.startswith("\tat ") and re.search(r"\bidp\.", line)][:2]
    return message + ours


def tests_of(task, backend):
    count, failed = 0, []
    for file in results_of(task, backend):
        for case in ElementTree.parse(file).getroot().iter("testcase"):
            count += 1
            problem = case.find("failure")
            problem = case.find("error") if problem is None else problem
            if problem is not None:
                failed.append("\n    ".join([f"{case.get('classname')} > {case.get('name')}", *message_of(problem)]))
    return count, failed


def went_wrong(lines):
    blocks, inside = [], False
    for line in lines:
        if line.startswith("* "):
            inside = line == WENT_WRONG
        elif inside and line.strip():
            blocks.append(line)
    return unique(blocks)


def section(title, items):
    if not items:
        return []
    more = [f"  ... and {len(items) - SHOWN} more"] if len(items) > SHOWN else []
    return [f"{title}: {len(items)}", *(f"  {item}" for item in items[:SHOWN]), *more]


def summary(log, backend, exit_code):
    lines = log.splitlines()
    home = f"{backend}/"
    # A task that fails is named twice, first without its outcome.
    tasks = {match[1]: match[2] for match in map(TASK.match, lines) if match}
    compile_errors = unique(match[1].replace(home, "") for match in map(COMPILE_ERROR.match, lines) if match)
    findings = unique(match[1].replace(home, "") for match in map(LINT_FINDING.match, lines) if match)
    coverage = unique(match[0] for match in map(COVERAGE.search, lines) if match)
    count, failed = 0, []
    for task, outcome in tasks.items():
        if outcome in (None, "FAILED") and task.lower().endswith("test"):
            ran, broken = tests_of(task, backend)
            count += ran
            # A test that passed on its second try leaves a failure in the report of a task that succeeded.
            failed += broken if outcome == "FAILED" else []
    known = [
        *section("Compile errors", compile_errors),
        *section("ktlint", findings),
        *section("Failed tests", failed),
        *section("Coverage", coverage),
    ]
    if exit_code != 0 and not known:
        known = section("What went wrong", went_wrong(lines)) or lines[-SHOWN:]
    result = next((line for line in reversed(lines) if line.startswith("BUILD ")), f"Gradle ended with {exit_code}")
    return [*known, f"{result}, {count} tests ran"]


def main(arguments):
    if not arguments or "--help" in arguments:
        sys.exit(__doc__)
    with tempfile.NamedTemporaryFile("w", prefix="gradle-", suffix=".log", delete=False) as log:
        exit_code = subprocess.run(
            ["./gradlew", "--console=plain", *arguments], cwd=BACKEND, stdout=log, stderr=subprocess.STDOUT, check=False
        ).returncode
    print("\n".join(summary(Path(log.name).read_text(errors="replace"), BACKEND, exit_code)))
    print(f"Log: {log.name}")
    return exit_code


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
