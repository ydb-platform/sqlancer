#!/usr/bin/env bash
# Runs one command against a YDB of its own: a fresh local-ydb container on a free port, removed afterwards. The node
# log is kept, so a crash (VERIFY) of the node is seen and does not affect any other run.
#
#   scripts/ydb/ydb-isolated.sh [--image IMAGE] [--log-dir DIR] -- COMMAND [ARGS...]
#
# The command gets YDB_URL (jdbc:ydb:grpc://localhost:PORT/local), YDB_NODE_LOG (the node log, written while it runs)
# and YDB_CONTAINER. Afterwards DIR holds node.log and verify.txt (the VERIFY lines, empty if none). The exit code is
# the command's. Docker is called as ${DOCKER:-docker}, e.g. DOCKER="sudo docker".
set -euo pipefail

IMAGE=ydbplatform/local-ydb:26.4.1.5
LOG_DIR=
while [ $# -gt 0 ]; do
  case "$1" in
    --image) IMAGE=$2; shift 2 ;;
    --log-dir) LOG_DIR=$2; shift 2 ;;
    --) shift; break ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
[ $# -gt 0 ] || { echo "usage: $0 [--image IMAGE] [--log-dir DIR] -- COMMAND [ARGS...]" >&2; exit 2; }
read -r -a DOCKER_CMD <<< "${DOCKER:-docker}"
LOG_DIR=${LOG_DIR:-$(mktemp -d)}
mkdir -p "$LOG_DIR"
LOG_DIR=$(cd "$LOG_DIR" && pwd)

# local-ydb announces GRPC_PORT in discovery, so the port inside and outside the container must be the same
PORT=$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
NAME=ydb-iso-$$-$RANDOM
ID=
LOGGER=

# only the container this script created (by its id) is read and removed
cleanup() {
  [ -n "$LOGGER" ] && kill "$LOGGER" 2>/dev/null || true
  [ -n "$ID" ] || return 0
  "${DOCKER_CMD[@]}" logs "$ID" > "$LOG_DIR/node.log" 2>&1 || true
  grep -a -h "VERIFY failed" -A5 "$LOG_DIR/node.log" > "$LOG_DIR/verify.txt" || true
  "${DOCKER_CMD[@]}" rm -fv "$ID" > /dev/null 2>&1 || true
}
trap cleanup EXIT

ID=$("${DOCKER_CMD[@]}" run -d --name "$NAME" -h localhost -p "127.0.0.1:$PORT:$PORT" -e GRPC_PORT="$PORT" \
  -e YDB_USE_IN_MEMORY_PDISKS=true "$IMAGE")
"${DOCKER_CMD[@]}" logs -f "$ID" > "$LOG_DIR/node.log" 2>&1 &
LOGGER=$!
for _ in $(seq 1 100); do
  [ "$("${DOCKER_CMD[@]}" inspect -f '{{.State.Health.Status}}' "$ID")" = healthy ] && break
  sleep 3
done
[ "$("${DOCKER_CMD[@]}" inspect -f '{{.State.Health.Status}}' "$ID")" = healthy ] \
  || { echo "YDB in $NAME did not become healthy" >&2; exit 3; }

export YDB_URL="jdbc:ydb:grpc://localhost:$PORT/local" YDB_NODE_LOG="$LOG_DIR/node.log" YDB_CONTAINER="$ID"
set +e
"$@"
rc=$?
set -e
exit $rc
