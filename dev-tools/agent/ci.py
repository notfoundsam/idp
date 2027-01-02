#!/usr/bin/env python3
"""Waits for the workflows of a commit on GitHub and ends at the first failed job, with the end of its log.

The target is the number of a pull request or a branch, tag or commit. Without one it takes the commit checked out. It exits with 0
when everything passed, 1 when a job failed, 2 when GitHub shows no run or does not answer, and 3 after the timeout, 25 minutes by
default.
"""
import argparse
import json
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

PASSED = {"success", "skipped", "neutral"}
POLL_SECONDS = 30
NO_RUN_SECONDS = 180
ERRORS_IN_A_ROW = 5
LOG_LINES = 30
NOISE = re.compile(r"^\S+Z ?|\x1b\[[0-9;]*[A-Za-z]")
TELLING = re.compile(r"FAILED|^e: |^not ok|✘|AssertionError|Rule violated|^\s*Error:")


class GitHubError(Exception):
    pass


def gh(*arguments):
    command = shutil.which("gh") or str(Path.home() / ".local/bin/gh")
    done = subprocess.run([command, *arguments], capture_output=True, text=True, errors="replace", timeout=60, check=False)
    if done.returncode != 0:
        raise GitHubError(done.stderr.strip() or f"gh ended with {done.returncode}")
    return done.stdout


def commit_of(target, github=gh):
    if target and target.isdigit():
        return json.loads(github("pr", "view", target, "--json", "headRefOid"))["headRefOid"]
    if target:
        return json.loads(github("api", f"repos/{{owner}}/{{repo}}/commits/{target}"))["sha"]
    return subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()


def excerpt(log):
    lines = [NOISE.sub("", line) for line in log.splitlines()]
    end = next((at for at, line in enumerate(lines) if line.startswith("##[error]")), len(lines) - 1)
    start = max(0, end + 1 - LOG_LINES)
    later = [line for line in lines[end + 1 :] if line.startswith("##[error]")]
    return [*[line for line in lines[:start] if TELLING.search(line)][:LOG_LINES], "...", *lines[start : end + 1], *later[:LOG_LINES]]


def log_of(job, github=gh):
    try:
        return excerpt(github("api", f"repos/{{owner}}/{{repo}}/actions/jobs/{job['databaseId']}/logs", "--allow-escape-sequences"))
    except GitHubError as error:
        return [f"No log: {error}"]


def state(commit, github=gh):
    runs = json.loads(github("run", "list", "--commit", commit, "--json", "databaseId,workflowName,status,conclusion"))
    failed, waiting = [], []
    for run in runs:
        if run["status"] == "completed" and run["conclusion"] in PASSED:
            continue
        jobs = json.loads(github("run", "view", str(run["databaseId"]), "--json", "jobs"))["jobs"]
        broken = [job for job in jobs if job["status"] == "completed" and job["conclusion"] not in PASSED]
        failed += [{**job, "workflow": run["workflowName"]} for job in broken]
        if run["status"] != "completed":
            names = [job["name"] for job in jobs if job["status"] != "completed"]
            waiting.append(f"{run['workflowName']} ({', '.join(names) or 'starting'})")
        elif not broken:
            failed.append({**run, "name": "the run", "workflow": run["workflowName"], "url": "", "databaseId": None})
    return runs, failed, waiting


def watch(commit, timeout, github=gh, clock=time.monotonic, sleep=time.sleep, say=print):
    start, errors, settled, waiting = clock(), 0, False, []
    while clock() - start < timeout:
        try:
            runs, failed, waiting = state(commit, github)
            errors = 0
        except (GitHubError, subprocess.TimeoutExpired, ValueError) as error:
            errors += 1
            say(f"GitHub does not answer: {error}")
            if errors == ERRORS_IN_A_ROW:
                return 2
            sleep(POLL_SECONDS)
            continue
        if failed:
            for job in failed:
                say(f"{job['workflow']} / {job['name']}: {job['conclusion']} {job['url']}")
            for job in [it for it in failed if it["databaseId"]][:2]:
                say("\n".join([f"--- {job['name']}", *log_of(job, github)]))
            say(f"Still running: {'; '.join(waiting) or 'nothing'}")
            return 1
        if not runs and clock() - start >= NO_RUN_SECONDS:
            say(f"No run for {commit}")
            return 2
        done = bool(runs) and not waiting
        # Another workflow of the same push can register a moment later, so a second look has to agree.
        if done and settled:
            say("\n".join(f"{run['workflowName']}: {run['conclusion']}" for run in runs))
            return 0
        settled = done
        sleep(POLL_SECONDS)
    say(f"Not done after {timeout / 60:.0f} minutes: {'; '.join(waiting) or 'nothing started'}")
    return 3


def main(arguments):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("target", nargs="?")
    parser.add_argument("--timeout", type=float, default=25)
    options = parser.parse_args(arguments)
    try:
        commit = commit_of(options.target)
    except GitHubError as error:
        sys.exit(f"{options.target} names no commit on GitHub: {error}")
    print(f"Commit {commit}", flush=True)
    return watch(commit, options.timeout * 60, say=lambda line: print(line, flush=True))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
