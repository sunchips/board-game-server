#!/usr/bin/env bash
#
# Self-hosted CD entrypoint. Runs on the server (via the GitHub webhook, and
# the board-game-deploy.timer systemd user unit as a retry). Idempotent: a
# no-op if origin/main of both board-game-server and board-game-record is what
# was last verified as live.
#
# A failed deploy is retried by later runs with exponential backoff, up to
# MAX_ATTEMPTS per pair of commits; after that only a new commit or FORCE=1
# starts another one.
#
# Manual usage (FORCE=1 redeploys regardless of state and backoff):
#   ~/apps/board-game/board-game-server/scripts/deploy.sh
#   FORCE=1 ~/apps/board-game/board-game-server/scripts/deploy.sh
#
# Layout assumed on the server:
#   ~/apps/board-game/
#     board-game-server/    (this repo)
#     board-game-record/    (sibling, used by docker build context)
#     state/                (created here: last verified deploy, failed attempts)
#
# Override targets for testing:
#   DEPLOY_DIR=/tmp/staging ./scripts/deploy.sh

set -euo pipefail

readonly DEPLOY_DIR="${DEPLOY_DIR:-$HOME/apps/board-game}"
readonly SERVER_DIR="$DEPLOY_DIR/board-game-server"
readonly RECORD_DIR="$DEPLOY_DIR/board-game-record"
readonly VERSION_URL="${VERSION_URL:-http://127.0.0.1:28080/version}"
readonly LOCK="${LOCK:-/tmp/board-game-deploy.lock}"
readonly STATE_DIR="${STATE_DIR:-$DEPLOY_DIR/state}"
readonly DEPLOYED_FILE="$STATE_DIR/deployed"
readonly ATTEMPTS_FILE="$STATE_DIR/attempts"
readonly MAX_ATTEMPTS="${MAX_ATTEMPTS:-5}"
readonly RETRY_BASE_SECONDS="${RETRY_BASE_SECONDS:-300}"
readonly FORCE="${FORCE:-0}"

# Rootless Docker context. Without this, non-interactive shells (systemd,
# cron) default to the root daemon socket which doesn't know about our stack.
export DOCKER_HOST="${DOCKER_HOST:-unix:///run/user/$(id -u)/docker.sock}"

log() { printf '[%s] %s\n' "$(date -u +%FT%TZ)" "$*"; }

# Single-flight: serialise concurrent invocations from the webhook + timer.
# Block (don't drop) so a webhook firing during a slow build queues behind
# it. The queued run will git-fetch fresh state when its turn comes — if
# nothing new arrived, it short-circuits on the state comparison below.
exec 9>"$LOCK"
flock 9

for d in "$SERVER_DIR" "$RECORD_DIR"; do
    if [[ ! -d "$d/.git" ]]; then
        log "missing git checkout: $d"
        exit 1
    fi
done

mkdir -p "$STATE_DIR"

# Ride out brief network failures: three tries, 5s then 15s apart.
fetch() {
    local delay
    for delay in 5 15; do
        git -C "$1" fetch --quiet origin && return 0
        log "fetch failed in $1; retrying in ${delay}s"
        sleep "$delay"
    done
    git -C "$1" fetch --quiet origin
}

fetch "$SERVER_DIR"
fetch "$RECORD_DIR"

server_local=$(git -C "$SERVER_DIR" rev-parse HEAD)
server_remote=$(git -C "$SERVER_DIR" rev-parse origin/main)
record_local=$(git -C "$RECORD_DIR" rev-parse HEAD)
record_remote=$(git -C "$RECORD_DIR" rev-parse origin/main)

target="$server_remote $record_remote"

deployed=$(cat "$DEPLOYED_FILE" 2>/dev/null || true)
if [[ "$FORCE" != 1 && "$deployed" == "$target" ]]; then
    # Quiet on the no-op path so journalctl stays readable.
    exit 0
fi

# True when the running server reports both target commits.
is_live() {
    local body
    body=$(curl -s --max-time 5 "$VERSION_URL" || true)
    deployed_sha=$(grep -o '"commit":"[^"]*"' <<<"$body" | cut -d'"' -f4 || true)
    deployed_record_sha=$(grep -o '"record_commit":"[^"]*"' <<<"$body" | cut -d'"' -f4 || true)
    [[ "$deployed_sha" == "$server_remote" && "$deployed_record_sha" == "$record_remote" ]]
}

# Only ever called once is_live has succeeded.
record_success() {
    printf '%s\n' "$target" >"$DEPLOYED_FILE.tmp"
    mv "$DEPLOYED_FILE.tmp" "$DEPLOYED_FILE"
    rm -f "$ATTEMPTS_FILE"
}

# No state file yet, or the last run gave up on a server that came up late:
# trust what is actually running rather than rebuilding it.
if [[ "$FORCE" != 1 ]] && is_live; then
    record_success
    log "already live: server ${server_remote:0:7}, record ${record_remote:0:7}"
    exit 0
fi

# Stop while the old container is still serving, before anything is merged or
# built. Not counted as a failed attempt, so the next run retries once .env is fixed.
if ! "$SERVER_DIR/scripts/check-prod-env.sh"; then
    log "ABORTED: production settings check failed; the running container was not touched"
    exit 1
fi

# Refuses (non-zero) unless the Tests workflow passed for each commit that is
# about to be pulled. Not counted as a failed deploy attempt.
"$SERVER_DIR/scripts/wait-for-ci.sh" "$SERVER_DIR" "$RECORD_DIR"

# Failed attempts at this exact pair of commits: "<server> <record> <count> <epoch>".
# A new commit in either repo changes the pair, which resets the count.
attempts=0
if [[ "$FORCE" != 1 && "$(cat "$ATTEMPTS_FILE" 2>/dev/null || true)" =~ ^"$target "([1-9][0-9]?)" "([1-9][0-9]*)$ ]]; then
    attempts=${BASH_REMATCH[1]}
    retry_at=$((BASH_REMATCH[2] + RETRY_BASE_SECONDS * 2 ** (attempts - 1)))
    if ((attempts >= MAX_ATTEMPTS)); then
        log "giving up on server ${server_remote:0:7}, record ${record_remote:0:7} after $attempts attempts; push a fix or run with FORCE=1"
        exit 1
    fi
    if (($(date +%s) < retry_at)); then
        log "attempt $attempts/$MAX_ATTEMPTS failed; next retry after $(date -u -d "@$retry_at" +%FT%TZ)"
        exit 1
    fi
fi

# Count the attempt up front so a killed or timed-out run is bounded too.
attempts=$((attempts + 1))
save_attempt() {
    printf '%s %s %s\n' "$target" "$attempts" "$(date +%s)" >"$ATTEMPTS_FILE.tmp"
    mv "$ATTEMPTS_FILE.tmp" "$ATTEMPTS_FILE"
}
save_attempt
# Back off from the end of a failed attempt, not its start.
trap '(($? == 0)) || save_attempt' EXIT

log "deploying (attempt $attempts/$MAX_ATTEMPTS): server ${server_local:0:7} -> ${server_remote:0:7}, record ${record_local:0:7} -> ${record_remote:0:7}"

# Merge the exact commits fetched above; a pull would fetch again and could
# pick up a newer commit than the one that was checked.
git -C "$RECORD_DIR" merge --ff-only --quiet "$record_remote"
git -C "$SERVER_DIR" merge --ff-only --quiet "$server_remote"

if [[ "$(git -C "$SERVER_DIR" rev-parse HEAD) $(git -C "$RECORD_DIR" rev-parse HEAD)" != "$target" ]]; then
    log "a checkout has commits that are not on origin/main; refusing to deploy"
    exit 1
fi

cd "$SERVER_DIR"
GIT_COMMIT="$server_remote" RECORD_COMMIT="$record_remote" \
    docker compose -f docker-compose.yml -f docker-compose.prod.yml build
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d

# Spring Boot takes ~15-20s to start. Backoff sequence sums to ~140s — more
# than enough headroom for a cold JIT.
for delay in 2 3 5 8 13 21 34 55; do
    if is_live; then
        record_success
        log "verified: server ${server_remote:0:7}, record ${record_remote:0:7} is live"
        exit 0
    fi
    sleep "$delay"
done

log "WARNING: expected server ${server_remote:0:7}, record ${record_remote:0:7} but got ${deployed_sha:-none}, ${deployed_record_sha:-none}. Container may still recover; check docker logs boardgame-server."
exit 1
