#!/usr/bin/env python3
"""
Check that a run file is valid before you push.

Usage:
    python3 tools/check_run.py runs/student.run [--topics topics]

The grader runs the same checks. Errors fail the pipeline; warnings don't.
"""
import argparse
import math
import re
import sys
from collections import defaultdict
from pathlib import Path

MAX_DOCS = 1000


def topic_ids(path):
    text = path.read_text(encoding="utf-8", errors="replace")
    return re.findall(r"<num>\s*Number:\s*(\d+)", text)


def main():
    p = argparse.ArgumentParser(description="Validate a TREC run file.")
    p.add_argument("run", type=Path)
    p.add_argument("--topics", type=Path, default=Path("topics"))
    args = p.parse_args()

    errors, warnings = [], []
    if not args.run.is_file() or args.run.stat().st_size == 0:
        print(f"ERROR: {args.run} is missing or empty")
        sys.exit(1)

    expected = topic_ids(args.topics) if args.topics.is_file() else []
    if not expected:
        warnings.append(f"could not read topic numbers from {args.topics}; skipping topic coverage check")

    docs = defaultdict(set)
    counts = defaultdict(int)
    bad_lines = 0
    with open(args.run, encoding="utf-8", errors="replace") as f:
        for line_no, line in enumerate(f, 1):
            parts = line.split()
            if not parts:
                continue
            problem = None
            if len(parts) != 6:
                problem = f"expected 6 columns, found {len(parts)}"
            else:
                qid, q0, docno, rank, score, _tag = parts
                if q0 != "Q0":
                    problem = f"second column should be Q0, found '{q0}'"
                elif not rank.isdigit():
                    problem = f"rank '{rank}' is not a whole number"
                else:
                    try:
                        if not math.isfinite(float(score)):
                            problem = f"score '{score}' is not finite"
                    except ValueError:
                        problem = f"score '{score}' is not a number"
                if problem is None:
                    if docno in docs[qid]:
                        problem = f"document {docno} appears twice for topic {qid}"
                    docs[qid].add(docno)
                    counts[qid] += 1
            if problem:
                bad_lines += 1
                if bad_lines <= 10:
                    errors.append(f"line {line_no}: {problem}")
    if bad_lines > 10:
        errors.append(f"... and {bad_lines - 10} more bad lines")

    for qid, n in sorted(counts.items()):
        if n > MAX_DOCS:
            errors.append(f"topic {qid} has {n} documents (maximum {MAX_DOCS})")
        elif n < MAX_DOCS:
            warnings.append(f"topic {qid} has only {n} documents (aim for {MAX_DOCS})")

    if expected:
        missing = [t for t in expected if t not in counts]
        extra = [t for t in counts if t not in set(expected)]
        if missing:
            errors.append(f"{len(missing)} topics have no results: {', '.join(missing[:10])}"
                          + (" ..." if len(missing) > 10 else ""))
        if extra:
            warnings.append(f"results for unknown topics: {', '.join(sorted(extra)[:10])}")

    for w in warnings[:15]:
        print(f"WARNING: {w}")
    if len(warnings) > 15:
        print(f"WARNING: ... and {len(warnings) - 15} more warnings")
    for e in errors:
        print(f"ERROR: {e}")

    total = sum(counts.values())
    print(f"{args.run}: {len(counts)} topics, {total} lines, "
          f"{len(errors)} errors, {len(warnings)} warnings")
    sys.exit(1 if errors else 0)


if __name__ == "__main__":
    main()
