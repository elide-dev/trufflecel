#!/usr/bin/env python3
# Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
# SPDX-License-Identifier: Apache-2.0 OR MIT
"""Check commit sign-offs and verify signatures for commits introduced by a push."""

import argparse
from pathlib import Path
import subprocess
import sys


def git(*args, data=None):
    return subprocess.check_output(["git", *args], input=data, text=True)


def check_message(path):
    message = git("stripspace", "--strip-comments", data=path.read_text(encoding="utf-8"))
    trailers = git("interpret-trailers", "--parse", "--no-divider", data=message)
    signoffs = set()
    for line in trailers.splitlines():
        name, _, value = line.partition(":")
        if name.casefold() == "signed-off-by":
            signoffs.add(value.strip())
    identities = {
        git("var", variable).strip().rsplit(" ", 2)[0]
        for variable in ("GIT_AUTHOR_IDENT", "GIT_COMMITTER_IDENT")
    }
    if signoffs.isdisjoint(identities):
        print("Add your DCO sign-off with git commit --signoff.", file=sys.stderr)
        return 1
    return 0


def check_push(refs):
    tips, previous = set(), set()
    for line in refs:
        if not line.strip():
            continue
        _, new_oid, _, old_oid = line.split()
        if set(new_oid) == {"0"}:
            continue
        # Peel annotated tags. Git cannot push a branch pointing to a non-commit.
        tip = subprocess.run(
            ["git", "rev-parse", "--verify", "--quiet", f"{new_oid}^{{commit}}"],
            capture_output=True, text=True, check=False,
        )
        if tip.returncode:
            continue
        tips.add(tip.stdout.strip())
        if set(old_oid) != {"0"}:
            known = subprocess.run(
                ["git", "cat-file", "-t", old_oid], capture_output=True, text=True, check=False,
            )
            if known.returncode == 0 and known.stdout.strip() in {"commit", "tag"}:
                previous.add(f"^{old_oid}")
    if not tips:
        return 0
    # Skip history already reachable from a remote-tracking branch.
    revisions = "\n".join(sorted(tips | previous)) + "\n"
    commits = git("rev-list", "--stdin", "--not", "--remotes", data=revisions).splitlines()
    failed = False
    for commit in commits:
        verification = subprocess.run(
            ["git", "verify-commit", "--", commit], capture_output=True, text=True, check=False,
        )
        if verification.returncode:
            print(f"Cannot verify the Git signature on {commit}.", file=sys.stderr)
            if verification.stderr:
                print(verification.stderr.rstrip(), file=sys.stderr)
            failed = True
    if failed:
        print("Sign new commits with git commit -S and configure Git to verify them.", file=sys.stderr)
    return int(failed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_subparsers(required=True, dest="check")
    mode.add_parser("message").add_argument("path", type=Path)
    mode.add_parser("push")
    args = parser.parse_args()
    return check_message(args.path) if args.check == "message" else check_push(sys.stdin)


if __name__ == "__main__":
    sys.exit(main())
