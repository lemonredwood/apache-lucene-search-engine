#!/usr/bin/env bash
# Run the same steps as the grader on your own machine:
#   build -> index -> search -> check the run file -> score it
#
# Usage:
#   ./run-local.sh                 # dataset in "Assignment Two/"
#   DOCS=/path/to/data ./run-local.sh
#   SKIP_INDEX=1 ./run-local.sh    # reuse the existing index, only search again
set -euo pipefail

DOCS="${DOCS:-Assignment Two}"
INDEX="${INDEX:-index}"
RUN="${RUN:-runs/student.run}"
QRELS="${QRELS:-qrels.assignment2.part1}"
JAR="target/cs7is3-search-1.0.0.jar"

step() { printf '\n== %s\n' "$*"; }
elapsed() { echo "   took $(( $(date +%s) - $1 ))s"; }

step "Building"
t=$(date +%s); mvn -q clean package -DskipTests; elapsed "$t"
[ -f "$JAR" ] || { echo "ERROR: $JAR was not created. The grader expects exactly this file."; exit 1; }

if [ "${SKIP_INDEX:-0}" != "1" ]; then
  [ -d "$DOCS" ] || { echo "ERROR: dataset folder '$DOCS' not found. Set DOCS=/path/to/dataset"; exit 1; }
  step "Indexing $DOCS"
  rm -rf "$INDEX"
  t=$(date +%s); java -jar "$JAR" index --docs "$DOCS" --index "$INDEX"; elapsed "$t"
fi

step "Searching"
mkdir -p "$(dirname "$RUN")"
t=$(date +%s); java -jar "$JAR" search --index "$INDEX" --topics topics --output "$RUN" --numDocs 1000; elapsed "$t"

step "Checking $RUN"
python3 tools/check_run.py "$RUN" --topics topics

if [ -f "$QRELS" ]; then
  step "Scoring with $QRELS"
  python3 tools/evaluate.py "$QRELS" "$RUN" --out_md out/standings.md --out_json out/metrics.json
else
  echo; echo "Skipping scoring: $QRELS not found."
fi
