#!/bin/sh
# Compose smoke test (PRD-18): start the stack, wait until it's healthy, generate a PDF run and an
# AFP run with `printlab` inside the app container, and wait until both jobs are COMPLETE.
# Needs only Docker (and curl) on the host.
#
#   docker/compose-smoke.sh
#
# Settings (environment):
#   PRINTLAB_PORT     host port, as for `docker compose up` (default 8080)
#   SMOKE_HOST        where that port is reachable (default localhost; `docker` behind dind);
#                     also passed to the app as PRINTLAB_ALLOWED_HOSTS unless that is set
#   PRINTLAB_BIND     address the port is published on (default 127.0.0.1 for localhost,
#                     else 0.0.0.0, so a dind host's port is reachable from the agent)
#   SMOKE_TIMEOUT     seconds to wait for health and for the jobs (default 120 each)
#   SMOKE_PROJECT     the Compose project name (default printlab-smoke)
#   SMOKE_BUILD       1 (default) builds the image first; 0 uses PRINTLAB_IMAGE as it is
#   PRINTLAB_IMAGE    the app image (default printlab:local, as in docker-compose.yml)
#   TMPDIR            where the data folder is made; behind dind it must be a path the Docker
#                     daemon can see too, such as the Jenkins workspace
#
# It runs as its own Compose project with its own data folder, so it never touches the
# repository's hotfolder/, work/ or output/, and removes both (and the database) when it ends.
set -eu

cd "$(dirname "$0")/.."

port="${PRINTLAB_PORT:-8080}"
host="${SMOKE_HOST:-localhost}"
timeout="${SMOKE_TIMEOUT:-120}"
project="${SMOKE_PROJECT:-printlab-smoke}"
image="${PRINTLAB_IMAGE:-printlab:local}"
export PRINTLAB_IMAGE="$image"
if [ "$host" = localhost ]; then
    export PRINTLAB_BIND="${PRINTLAB_BIND:-127.0.0.1}"
else
    export PRINTLAB_BIND="${PRINTLAB_BIND:-0.0.0.0}"
fi
# The app answers only the Host names it is told about (besides localhost), so tell it this one.
export PRINTLAB_ALLOWED_HOSTS="${PRINTLAB_ALLOWED_HOSTS:-$host}"
base="http://$host:$port"

PRINTLAB_DATA="$(mktemp -d "${TMPDIR:-/tmp}/printlab-smoke.XXXXXX")"
export PRINTLAB_DATA
# Made here: Docker would make missing bind-mount folders as root, and the app runs as uid 1000
# (the Dockerfile), not root. The Jenkins user is uid 1000 too; for anyone else these throwaway
# folders are opened to all.
mkdir -p "$PRINTLAB_DATA/hotfolder" "$PRINTLAB_DATA/work" "$PRINTLAB_DATA/output" \
    "$PRINTLAB_DATA/error"
[ "$(id -u)" = 1000 ] || chmod 0777 "$PRINTLAB_DATA" "$PRINTLAB_DATA"/*
compose() { docker compose -p "$project" "$@"; }
# A command in the app container. MSYS_NO_PATHCONV stops Git Bash on Windows from rewriting the
# container paths (/data/...) as Windows paths; elsewhere it does nothing.
in_app() { MSYS_NO_PATHCONV=1 docker compose -p "$project" exec -T app "$@"; }

finish() {
    status=$?
    if [ "$status" -ne 0 ]; then
        echo "--- smoke test failed; database and app logs follow ---"
        compose logs --no-color --tail 100 db app || true
    fi
    compose down -v --remove-orphans >/dev/null 2>&1 || true
    # The container writes as uid 1000; for any other user the folders may need a container to
    # remove them.
    rm -rf "$PRINTLAB_DATA" 2>/dev/null \
        || docker run --rm -v "$PRINTLAB_DATA:/d" alpine:3 rm -rf /d/hotfolder /d/work /d/output /d/error
    rm -rf "$PRINTLAB_DATA" 2>/dev/null || true
    exit "$status"
}
trap finish EXIT INT TERM

# Waits until the command succeeds, once a second, for at most $timeout seconds.
wait_for() {
    what=$1
    shift
    i=0
    until "$@"; do
        i=$((i + 1))
        if [ "$i" -ge "$timeout" ]; then
            echo "Timed out after ${timeout} s waiting for $what"
            return 1
        fi
        sleep 1
    done
    echo "$what after ${i} s"
}

healthy() { curl -fs "$base/api/health" | grep -q '"status":"UP"'; }

# Both generated files have a COMPLETE job; a job in ERROR ends the test at once.
jobs_complete() {
    curl -fs "$base/api/jobs" > "$PRINTLAB_DATA/jobs.json" || return 1
    if grep -q '"state":"ERROR"' "$PRINTLAB_DATA/jobs.json"; then
        echo "A job failed:"
        cat "$PRINTLAB_DATA/jobs.json"
        exit 1
    fi
    [ "$(grep -o '"state":"COMPLETE"' "$PRINTLAB_DATA/jobs.json" | wc -l)" -ge 2 ]
}

echo "Starting the stack on $base (data in $PRINTLAB_DATA)"
build=--build
[ "${SMOKE_BUILD:-1}" = 0 ] && build=--no-build
compose up -d "$build" --wait --wait-timeout "$timeout"
wait_for "healthy" healthy

# Generate into the work folder first and then move into the hot folder, so the watcher never
# sees a half-written file (it would wait for the size to settle anyway).
in_app printlab generate 20 /data/work/smoke.pdf 2 42
in_app printlab generate-afp 20 /data/work/smoke.afp 2 42
in_app mv /data/work/smoke.pdf /data/hotfolder/pdf/
in_app mv /data/work/smoke.afp /data/hotfolder/afp/

wait_for "both jobs COMPLETE" jobs_complete
echo "Smoke test passed"
