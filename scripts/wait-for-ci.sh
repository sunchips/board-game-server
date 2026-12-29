#!/usr/bin/env bash
#
# Deploy gate. Exits 0 only when the "Tests" workflow (tests.yml) succeeded on
# main for every given checkout that has something new to deploy, i.e. whose
# HEAD differs from its already fetched origin/main. Any other outcome (failed
# run, no run, timeout, newer push) exits 1 with a "deploy refused" line.
#
# Called by deploy.sh, under its lock, after the fetch and before the pull:
#   wait-for-ci.sh <checkout dir>...
#
# Uses the public GitHub API without a token, which allows 60 requests an hour
# per IP. Requests are therefore spaced out, counted across invocations in
# CI_STATE_DIR, and a failed commit is not looked up again for a few minutes.

set -euo pipefail

readonly API="${GITHUB_API_URL:-https://api.github.com}"
readonly TIMEOUT="${CI_TIMEOUT:-1200}"            # seconds, for all repos together
readonly INTERVAL="${CI_POLL_INTERVAL:-90}"
readonly MAX_PER_HOUR="${CI_MAX_REQUESTS:-45}"
readonly FAILURE_TTL="${CI_FAILURE_TTL:-300}"
readonly STATE_DIR="${CI_STATE_DIR:-${XDG_STATE_HOME:-$HOME/.local/state}/board-game-deploy}"
readonly LEDGER="$STATE_DIR/api-requests"

log() { printf '[%s] %s\n' "$(date -u +%FT%TZ)" "$*"; }
refuse() { log "deploy refused: $*"; exit 1; }
now() { date +%s; }

[[ $# -gt 0 ]] || { echo "usage: $0 <checkout dir>..." >&2; exit 2; }

mkdir -p "$STATE_DIR"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
deadline=$(( $(now) + TIMEOUT ))

# Sleep, unless that would run past the deadline.
pause() { # <seconds> <what we are waiting for>
    (( $(now) + $1 < deadline )) || refuse "timed out waiting for $2"
    sleep "$1"
}

# Wait until another request fits in the hourly budget, then record it.
take_request_slot() { # <what we are waiting for>
    local t oldest count
    while :; do
        t=$(now)
        touch "$LEDGER"
        awk -v since="$(( t - 3600 ))" '$1 > since' "$LEDGER" > "$work/ledger"
        cp "$work/ledger" "$LEDGER"
        count=$(wc -l < "$LEDGER")
        (( count >= MAX_PER_HOUR )) || break
        oldest=$(head -n 1 "$LEDGER")
        log "GitHub API budget used up ($count requests in the last hour), waiting"
        pause "$(( oldest + 3601 - t ))" "$1 (GitHub API budget)"
    done
    echo "$t" >> "$LEDGER"
}

# Prints "<state> <url>" for the newest matching run. State is "none",
# "pending", or the run's conclusion. Pull request runs don't count: they test
# a merge commit, and a fork's branch can be called main too.
parse_run() { # <sha>
    python3 -I -c '
import json, sys
runs = [r for r in json.load(sys.stdin)["workflow_runs"]
        if r["head_sha"] == sys.argv[1] and r["head_branch"] == "main"
        and r["event"] in ("push", "workflow_dispatch")]
if not runs:
    print("none -")
else:
    run = max(runs, key=lambda r: r["run_number"])
    done = run["status"] == "completed"
    print((run["conclusion"] or "unknown") if done else "pending", run["html_url"])
' "$1"
}

# Seconds until GitHub lifts a rate limit, from the response headers.
rate_limit_wait() {
    awk -F': *' -v now="$(now)" '
        { sub(/\r$/, ""); h = tolower($1) }
        h == "retry-after" { retry = $2 + 0 }
        h == "x-ratelimit-remaining" { remaining = $2; seen = 1 }
        h == "x-ratelimit-reset" { reset = $2 + 0 }
        END {
            if (retry > 0) print retry
            else if (seen && remaining + 0 == 0 && reset > now) print reset - now + 1
            else print 0
        }' "$work/headers"
}

# Fails when a newer commit is on main. deploy.sh pulls main as it is then, so
# going on would deploy a commit that was never checked. The newer push has its
# own webhook, whose run is queued behind the deploy lock.
is_current() { # <dir> <sha>
    local tip
    tip=$(timeout 60 git -C "$1" ls-remote origin refs/heads/main | cut -f1) || tip=""
    [[ -n "$tip" ]] || return 2
    [[ "$tip" == "$2" ]]
}

wait_for_commit() { # <dir> <sha>
    local dir="$1" sha="$2" slug name what failed code result state url at wait rc
    slug=$(git -C "$dir" remote get-url origin | sed -E 's#/*$##; s#\.git$##; s#^.*[:/]([^/:]+/[^/]+)$#\1#')
    name="${slug##*/}"
    what="Tests on $name ${sha:0:7}"
    failed="$STATE_DIR/failed-$name"

    # A person at a terminal has probably just re-run the tests: look again.
    if [[ ! -t 1 && -f "$failed" ]]; then
        read -r state at < "$failed" || true
        if [[ "$state" == "$sha" ]] && (( $(now) - ${at:-0} < FAILURE_TTL )); then
            refuse "$what did not succeed (checked recently)"
        fi
    fi

    log "waiting for $what"
    while :; do
        take_request_slot "$what"
        : > "$work/headers"
        code=$(curl -sS --max-time 20 -D "$work/headers" -o "$work/body" -w '%{http_code}' \
            -H 'Accept: application/vnd.github+json' \
            "$API/repos/$slug/actions/workflows/tests.yml/runs?branch=main&head_sha=$sha&per_page=20") || code=000

        wait=$INTERVAL
        case "$code" in
            200)
                result=$(parse_run "$sha" < "$work/body" 2>/dev/null) || result="unreadable -"
                read -r state url <<< "$result"
                case "$state" in
                    success)
                        log "$what passed: $url"
                        return 0 ;;
                    none | pending | unreadable) ;;
                    *)
                        echo "$sha $(now)" > "$failed"
                        refuse "$what ended as '$state': $url" ;;
                esac ;;
            403 | 429)
                wait=$(rate_limit_wait)
                (( wait >= INTERVAL )) || wait=$INTERVAL
                log "GitHub API answered $code, next try in ${wait}s" ;;
            *)
                # Includes 404, which GitHub gives until it knows the workflow.
                log "GitHub API answered $code, next try in ${wait}s" ;;
        esac

        rc=0; is_current "$dir" "$sha" || rc=$?
        (( rc != 1 )) || refuse "$name ${sha:0:7} is no longer the tip of main; the newer push deploys instead"
        pause "$wait" "$what"
    done
}

for dir in "$@"; do
    sha=$(git -C "$dir" rev-parse origin/main)
    [[ "$(git -C "$dir" rev-parse HEAD)" == "$sha" ]] || wait_for_commit "$dir" "$sha"
done

# Also for the repos with nothing new: they get pulled too.
for dir in "$@"; do
    sha=$(git -C "$dir" rev-parse origin/main)
    rc=0; is_current "$dir" "$sha" || rc=$?
    case "$rc" in
        0) ;;
        1) refuse "$(basename "$dir") main moved past ${sha:0:7} meanwhile; the newer push deploys instead" ;;
        *) refuse "could not read the current main of $(basename "$dir")" ;;
    esac
done
