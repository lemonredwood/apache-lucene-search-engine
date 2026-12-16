#!/usr/bin/env python3
"""
CS7IS3 Assignment 2 evaluator.

This is the same script the leaderboard grader uses, so the numbers you get
locally match the official ones for the same qrels.

Usage:
    python3 tools/evaluate.py QRELS RUN [RUN ...] [--out_csv F] [--out_md F] [--out_json F]

Conventions (follow trec_eval):
  * Documents are ranked by score (descending); ties are broken by docno
    (descending). The rank column in your run file is ignored.
  * Duplicate docnos within a topic are dropped (first, highest-scored kept).
  * At most 1000 documents per topic are evaluated.
  * Averages are over every topic in the qrels that has at least one relevant
    document. Topics you return nothing for score 0.
  * nDCG uses graded relevance (gain = qrels value) and a log2(rank + 1)
    discount. All other metrics treat relevance > 0 as relevant.
"""
import argparse
import csv
import json
import math
import sys
from collections import defaultdict
from pathlib import Path

MAX_DOCS = 1000


def read_qrels(path):
    """topic -> {docno: relevance}"""
    qrels = defaultdict(dict)
    with open(path, encoding="utf-8") as f:
        for line_no, line in enumerate(f, 1):
            parts = line.split()
            if not parts:
                continue
            if len(parts) < 4:
                print(f"warning: qrels line {line_no} ignored (expected 4 columns)", file=sys.stderr)
                continue
            qid, _, docno, rel = parts[:4]
            try:
                qrels[qid][docno] = int(rel)
            except ValueError:
                print(f"warning: qrels line {line_no} ignored (bad relevance '{rel}')", file=sys.stderr)
    return qrels


def read_run(path):
    """topic -> [docno, ...] in evaluation order. Returns (run, problems)."""
    by_topic = defaultdict(list)
    problems = defaultdict(int)
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            parts = line.split()
            if not parts:
                continue
            if len(parts) != 6:
                problems["lines without exactly 6 columns"] += 1
                continue
            qid, _, docno, _, score, _ = parts
            try:
                s = float(score)
            except ValueError:
                problems["lines with a non-numeric score"] += 1
                continue
            if not math.isfinite(s):
                problems["lines with a non-finite score"] += 1
                continue
            by_topic[qid].append((s, docno))

    run = {}
    for qid, rows in by_topic.items():
        rows.sort(key=lambda r: (r[0], r[1]), reverse=True)
        seen, ordered = set(), []
        for _, docno in rows:
            if docno in seen:
                problems["duplicate documents within a topic"] += 1
                continue
            seen.add(docno)
            ordered.append(docno)
        if len(ordered) > MAX_DOCS:
            problems[f"topics with more than {MAX_DOCS} documents (truncated)"] += 1
            ordered = ordered[:MAX_DOCS]
        run[qid] = ordered
    return run, dict(problems)


def average_precision(ranked, relevant):
    hits, total = 0, 0.0
    for i, d in enumerate(ranked, 1):
        if d in relevant:
            hits += 1
            total += hits / i
    return total / len(relevant)


def precision_at(ranked, relevant, k):
    return sum(1 for d in ranked[:k] if d in relevant) / k


def recall_at(ranked, relevant, k=None):
    top = ranked if k is None else ranked[:k]
    return sum(1 for d in top if d in relevant) / len(relevant)


def r_precision(ranked, relevant):
    r = len(relevant)
    return sum(1 for d in ranked[:r] if d in relevant) / r


def reciprocal_rank(ranked, relevant):
    for i, d in enumerate(ranked, 1):
        if d in relevant:
            return 1.0 / i
    return 0.0


def ndcg_at(ranked, grades, k):
    dcg = sum(grades.get(d, 0) / math.log2(i + 1) for i, d in enumerate(ranked[:k], 1))
    ideal = sorted((g for g in grades.values() if g > 0), reverse=True)[:k]
    idcg = sum(g / math.log2(i + 1) for i, g in enumerate(ideal, 1))
    return dcg / idcg if idcg > 0 else 0.0


METRICS = [
    ("map", "MAP", lambda r, rel, g: average_precision(r, rel)),
    ("p5", "P@5", lambda r, rel, g: precision_at(r, rel, 5)),
    ("p10", "P@10", lambda r, rel, g: precision_at(r, rel, 10)),
    ("p20", "P@20", lambda r, rel, g: precision_at(r, rel, 20)),
    ("p100", "P@100", lambda r, rel, g: precision_at(r, rel, 100)),
    ("recall20", "Recall@20", lambda r, rel, g: recall_at(r, rel, 20)),
    ("recall100", "Recall@100", lambda r, rel, g: recall_at(r, rel, 100)),
    ("total_recall", "Recall@1000", lambda r, rel, g: recall_at(r, rel)),
    ("mrr", "MRR", lambda r, rel, g: reciprocal_rank(r, rel)),
    ("r_precision", "R-Prec", lambda r, rel, g: r_precision(r, rel)),
    ("ndcg5", "nDCG@5", lambda r, rel, g: ndcg_at(r, g, 5)),
    ("ndcg10", "nDCG@10", lambda r, rel, g: ndcg_at(r, g, 10)),
    ("ndcg20", "nDCG@20", lambda r, rel, g: ndcg_at(r, g, 20)),
    ("ndcg100", "nDCG@100", lambda r, rel, g: ndcg_at(r, g, 100)),
]


def evaluate(qrels, run):
    topics = sorted(q for q, g in qrels.items() if any(v > 0 for v in g.values()))
    sums = {key: 0.0 for key, _, _ in METRICS}
    with_results = with_relevant_found = retrieved_total = relevant_total = 0
    for qid in topics:
        grades = qrels[qid]
        relevant = {d for d, v in grades.items() if v > 0}
        ranked = run.get(qid, [])
        relevant_total += len(relevant)
        retrieved_total += len(ranked)
        if ranked:
            with_results += 1
        if any(d in relevant for d in ranked):
            with_relevant_found += 1
        for key, _, fn in METRICS:
            sums[key] += fn(ranked, relevant, grades)

    n = len(topics) or 1
    result = {key: sums[key] / n for key, _, _ in METRICS}
    result.update(
        topics_evaluated=len(topics),
        topics_with_results=with_results,
        topics_with_relevant=with_relevant_found,
        total_relevant_docs=relevant_total,
        total_retrieved_docs=retrieved_total,
        avg_docs_per_topic=retrieved_total / n,
    )
    return result


def main():
    p = argparse.ArgumentParser(description="Evaluate TREC run files against qrels.")
    p.add_argument("qrels", type=Path)
    p.add_argument("runs", nargs="+", type=Path)
    p.add_argument("--out_csv", type=Path, help="write a CSV table of all runs")
    p.add_argument("--out_md", type=Path, help="write a Markdown table of all runs")
    p.add_argument("--out_json", type=Path, help="write all metrics for the first run as JSON")
    args = p.parse_args()

    qrels = read_qrels(args.qrels)
    if not qrels:
        sys.exit(f"error: no judgements found in {args.qrels}")

    rows = []
    for path in args.runs:
        run, problems = read_run(path)
        for what, count in problems.items():
            print(f"warning: {path.name}: {count} {what}", file=sys.stderr)
        rows.append({"run": path.name, **evaluate(qrels, run), "problems": problems})

    headline = ["map", "p5", "p10", "p20", "ndcg20", "mrr", "r_precision", "total_recall"]
    labels = {key: label for key, label, _ in METRICS}

    print(f"{'Run':<24}" + "".join(f"{labels[k]:>13}" for k in headline))
    for r in rows:
        print(f"{r['run']:<24}" + "".join(f"{r[k]:>13.4f}" for k in headline))
    first = rows[0]
    print(f"\nTopics evaluated: {first['topics_evaluated']}, with results: {first['topics_with_results']}, "
          f"avg docs/topic: {first['avg_docs_per_topic']:.1f}")

    ranked_rows = sorted(rows, key=lambda r: (r["map"], r["ndcg20"], r["p20"]), reverse=True)
    if args.out_csv:
        args.out_csv.parent.mkdir(parents=True, exist_ok=True)
        with open(args.out_csv, "w", newline="", encoding="utf-8") as f:
            cols = ["rank", "run"] + [labels[k] for k, _, _ in METRICS]
            w = csv.writer(f)
            w.writerow(cols)
            for i, r in enumerate(ranked_rows, 1):
                w.writerow([i, r["run"]] + [f"{r[k]:.4f}" for k, _, _ in METRICS])
    if args.out_md:
        args.out_md.parent.mkdir(parents=True, exist_ok=True)
        with open(args.out_md, "w", encoding="utf-8") as f:
            f.write("| Rank | Run | " + " | ".join(labels[k] for k in headline) + " |\n")
            f.write("|---:|:---|" + "---:|" * len(headline) + "\n")
            for i, r in enumerate(ranked_rows, 1):
                f.write(f"| {i} | {r['run']} | " + " | ".join(f"{r[k]:.4f}" for k in headline) + " |\n")
    if args.out_json:
        args.out_json.parent.mkdir(parents=True, exist_ok=True)
        out = {k: v for k, v in first.items() if k not in ("run",)}
        args.out_json.write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
