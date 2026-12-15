#!/usr/bin/env bash
# Runs the reproduction of each known YDB bug (sqlancer.ydb.bugs.YDBKnownBug) in a YDB of its own and writes
# DIR/summary.txt, one line per bug: "YDBKnownBug <ID> <ticket> <verdict> <detail>". DIR/<ID>/ keeps run.log, node.log
# and verify.txt. Run from the repository root after mvn package.
#
#   scripts/ydb/ydb-known-bugs.sh [--log-dir DIR] [ID...]
#
# The exit code is 1 if a reproduction gives a NEW_BUG or no verdict (failed, timed out after KNOWN_BUG_TIMEOUT
# seconds, default 600). Docker is called as ${DOCKER:-docker}.
set -euo pipefail
cd "$(dirname "$0")/../.."
LOG_DIR=target/known-bugs
if [ "${1:-}" = --log-dir ]; then LOG_DIR=$2; shift 2; fi
mkdir -p "$LOG_DIR"
CP="target/classes:$(ls target/sqlancer-*.jar | head -1):target/lib/*"
LIST=$(java -cp "$CP" sqlancer.ydb.bugs.YDBKnownBugRunner --list)
read -r -d '' -a KNOWN <<< "$LIST" || true
[ ${#KNOWN[@]} -gt 0 ] || { echo "no known bugs listed" >&2; exit 1; }
if [ $# -gt 0 ]; then IDS=("$@"); else IDS=("${KNOWN[@]}"); fi
# an ID becomes a path, so only the listed ones are accepted
for id in "${IDS[@]}"; do
  [[ " ${KNOWN[*]} " == *" $id "* ]] || { echo "unknown bug $id, one of: ${KNOWN[*]}" >&2; exit 2; }
done
: > "$LOG_DIR/summary.txt"
rc=0
for id in "${IDS[@]}"; do
  mkdir -p "$LOG_DIR/$id"
  : > "$LOG_DIR/$id/run.log"
  scripts/ydb/ydb-isolated.sh --log-dir "$LOG_DIR/$id" -- \
    bash -c 'timeout "$3" java -cp "$0" sqlancer.ydb.bugs.YDBKnownBugRunner --bug "$1" > "$2" 2>&1' \
    "$CP" "$id" "$LOG_DIR/$id/run.log" "${KNOWN_BUG_TIMEOUT:-600}" && run_rc=0 || run_rc=$?
  line=$(grep -h "^YDBKnownBug $id " "$LOG_DIR/$id/run.log" 2>/dev/null || true)
  if [ "$(printf '%s' "$line" | grep -c .)" != 1 ]; then
    line="YDBKnownBug $id ? NO_RESULT exit $run_rc, see $LOG_DIR/$id/run.log"
    rc=1
  elif [ ! -s "$LOG_DIR/$id/node.log" ]; then
    # without the node log a crash cannot be told from a lost connection
    line="YDBKnownBug $id ? NO_RESULT no node log, $line"
    rc=1
  elif [ "$run_rc" != 0 ]; then
    rc=1
  fi
  echo "$line" >> "$LOG_DIR/summary.txt"
done
cat "$LOG_DIR/summary.txt"
exit $rc
