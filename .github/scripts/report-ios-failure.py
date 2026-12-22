#!/usr/bin/env python3
"""Report an iOS CI failure by opening or commenting on a GitHub issue.

The Actions job log itself can only be downloaded with admin rights, so the
interesting lines are copied into an issue body, which is publicly readable.

Environment:
  GH_TOKEN     token for gh CLI (GITHUB_TOKEN is fine)
  LOG          path to the captured xcodebuild / step log
  RUN_URL      link to the workflow run
  COMMIT       commit SHA being built
  ISSUE_TITLE  exact issue title used for search and creation
  HEADER       one-line description placed at the top of the issue body
"""

import json
import os
import subprocess

FALLBACK_TAIL = 120
MAX_ERROR_LINES = 80
MAX_BODY = 60000

MARKERS = (": error:", ": fatal error:", "BUILD FAILED", "ARCHIVE FAILED", "** ARCHIVE FAILED **")


def extract_errors(lines):
    picked = []
    seen = set()
    for raw in lines:
        line = raw.rstrip()
        if not any(marker in line for marker in MARKERS):
            continue
        if line not in seen:
            seen.add(line)
            picked.append(line)
    return picked


def main():
    log = os.environ["LOG"]
    title = os.environ["ISSUE_TITLE"]
    picked = []
    if os.path.exists(log):
        with open(log, "r", encoding="utf-8", errors="replace") as handle:
            raw = handle.readlines()
        picked = extract_errors(raw)
        if not picked:
            picked = [line.rstrip() for line in raw[-FALLBACK_TAIL:]]

    body = [
        os.environ["HEADER"],
        "",
        "- 提交：`%s`" % os.environ["COMMIT"],
        "- 运行日志：%s" % os.environ["RUN_URL"],
        "",
        "```text",
    ]
    body.extend(picked[:MAX_ERROR_LINES])
    body.append("```")
    text = "\n".join(body)[:MAX_BODY]
    with open("issue-body.md", "w", encoding="utf-8") as out:
        out.write(text)

    listing = subprocess.run(
        [
            "gh", "issue", "list", "--state", "open", "--limit", "5",
            "--search", "%s in:title" % title, "--json", "number",
        ],
        capture_output=True, text=True, check=True,
    )
    existing = json.loads(listing.stdout or "[]")
    if existing:
        subprocess.run(
            ["gh", "issue", "comment", str(existing[0]["number"]), "--body-file", "issue-body.md"],
            check=True,
        )
    else:
        subprocess.run(
            ["gh", "issue", "create", "--title", title, "--body-file", "issue-body.md"],
            check=True,
        )


if __name__ == "__main__":
    main()
