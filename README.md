# CS7IS3 Assignment 2: Search Engine (Round 1)

Build a Lucene search engine for the TREC "Assignment Two" collection. Each time you push to `main`, your code is built, run and scored automatically, and your score appears on the live leaderboard:

**https://leaderboard.qrameez.in**

You can push as often as you like during round 1. The leaderboard shows the score of your latest graded commit on `main`.

## What's in this repository

```
├── pom.xml                       Maven build (Java 17, Lucene 9.9.2). Don't rename the jar.
├── topics                        The 50 search topics (401–450)
├── qrels.assignment2.part1       Relevance judgements for topics 401–425, for checking scores locally
├── run-local.sh                  Runs the same steps as the grader on your machine
├── tools/
│   ├── evaluate.py               The scoring script the grader uses
│   └── check_run.py              Checks your run file's format
└── src/main/java/org/cs7is3/
    ├── App.java                  Command-line entry point (already done)
    ├── Indexer.java              TODO: build the index
    └── Searcher.java             TODO: search the topics, write the run file
```

There's no GitHub Actions workflow here on purpose: grading runs on the course's own grader, Actions are turned off for team repositories, and you don't need to set any secrets.

## Getting started

1. **Install** Java 17 or newer, Maven 3.9+, and Python 3.
2. **Get the dataset** from the course page and put the `Assignment Two/` folder in the repository root. It's in `.gitignore`, so it won't be committed.
3. **Implement** `Indexer.buildIndex` and `Searcher.searchTopics`.
4. **Test everything locally:**
   ```bash
   ./run-local.sh
   ```
   This builds the jar, indexes the dataset, searches all topics, checks `runs/student.run`, and scores it with `qrels.assignment2.part1`. After the first full run, use `SKIP_INDEX=1 ./run-local.sh` to re-run only the search.
5. **Push to `main`.**

## What happens when you push

1. The grader picks up your commit. A **"CS7IS3 grader"** check appears next to the commit on GitHub (in the commit list, or the ✓/✗ beside the latest commit), showing *Pending*, then *Grading*, then the result.
2. **Build and run:** in a container with no network access, the grader runs:
   ```bash
   mvn clean package
   java -jar target/cs7is3-search-1.0.0.jar index  --docs <dataset> --index index
   java -jar target/cs7is3-search-1.0.0.jar search --index index --topics topics --output runs/student.run --numDocs 1000
   ```
   The dataset path is set by the grader, so read it from `--docs` and never hard-code it.
3. **Score and submit:** the grader checks `runs/student.run`, scores it with `tools/evaluate.py`, and posts the scores to the leaderboard. The check on your commit then shows your MAP, or the reason it failed with the last lines of the error.

If you push again before grading starts, only your newest commit is graded. Pushes to other branches aren't graded, so use branches for experiments.

### Limits

| | Limit |
|---|---|
| Build | 10 minutes |
| Indexing | 20 minutes |
| Searching all topics | 5 minutes |
| Java memory | 8 GB |
| Repository size | 50 MB (no dataset, indexes or run files) |
| Network | None. Maven dependencies are pre-installed for the versions in `pom.xml`. Ask before adding a new dependency |

A job that goes over a limit fails and gets no score. Your previous score stays on the leaderboard.

## Run file format

One line per document, at most 1000 per topic:

```
401 Q0 FBIS3-10082 1 12.3456 my-run
```

The columns are: topic number, the literal text `Q0`, the document's `DOCNO`, rank, score and a run tag.

- **Documents are ranked by score**, highest first, as in `trec_eval`. The rank column is ignored.
- **Each document may appear only once per topic.**
- **Every topic needs results.** A topic with no results scores 0.

Check your file before pushing:
```bash
python3 tools/check_run.py runs/student.run
```

## Metrics

The leaderboard ranks teams by **MAP** (mean average precision), and also shows P@5 and nDCG@20. `tools/evaluate.py` also reports P@10, P@20, P@100, recall, MRR, R-precision and nDCG at several cut-offs. Running it locally with the same qrels gives the same numbers as the grader.

## Rules

- **Your code must not read any qrels file** or use relevance judgements in any way. A submission that does is disqualified.
- **Don't change the commands, the jar name or the main class.** The grader depends on them.
- **Only commit source code and small configuration files.** Don't commit the dataset, indexes or run files.
- **Work only in your team's repository**, and don't share code between teams.

## Troubleshooting

| Problem | What to check |
|---|---|
| Check fails at build | Run `mvn clean package` locally. Make sure `target/cs7is3-search-1.0.0.jar` is created |
| Fails while indexing | Read the error lines in the check's details. Check that a single bad document can't stop the run, and look at memory use |
| `check_run.py` errors | Check for duplicate documents, missing topics, or lines without 6 columns |
| MAP is 0 | Make sure your docnos match `<DOCNO>` exactly, with no spaces, and that the topic numbers are right |
| Score not on the leaderboard | Check that the grader check on your commit passed and that you pushed to `main` |
