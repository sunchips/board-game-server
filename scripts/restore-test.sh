#!/usr/bin/env bash
#
# Proves the newest remote backup can be restored. Downloads it, loads it into
# a throwaway Postgres container and checks the tables and Flyway history.
#
# Never touches the live database: the container has a unique generated name,
# no network and no published ports, and is removed with its volume on exit.
#
# The systemd timer (board-game-restore-test.timer) runs this once per week.
# Manual usage:  ~/apps/board-game/board-game-server/scripts/restore-test.sh

set -euo pipefail
umask 077

script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=scripts/backup-lib.sh
source "$script_dir/backup-lib.sh"

readonly WORK_ROOT="${RESTORE_WORK_DIR:-$HOME/.local/state/board-game/restore-test}"
readonly RCLONE_REMOTE="${RCLONE_REMOTE:-gdrive}"
readonly RCLONE_PATH="${RCLONE_PATH:-BoardGameBackups}"
readonly REMOTE_DIR="${RCLONE_REMOTE}:${RCLONE_PATH}"
# The newest backup being older than this means the daily job is broken.
readonly MAX_AGE_DAYS="${RESTORE_MAX_AGE_DAYS:-2}"
readonly READY_TIMEOUT="${RESTORE_READY_TIMEOUT:-90}"
readonly EXPECTED_TABLES=(users players game_records flyway_schema_history)

readonly TEST_CONTAINER="boardgame-restore-test-$(date -u +%s)-$$"
readonly TEST_DB="restore_test"
# The dump assigns ownership to this role, so it has to exist here too.
readonly DB_USER="${POSTGRES_USER:-boardgame}"

export DOCKER_HOST="${DOCKER_HOST:-unix:///run/user/$(id -u)/docker.sock}"

fail() { log "RESTORE TEST FAILED: $*"; exit 1; }

# Same Postgres version as the live stack, so the test follows upgrades.
image="${RESTORE_IMAGE:-$(sed -n 's/^ *image: *\(postgres:[^ ]*\).*/\1/p' "$script_dir/../docker-compose.yml")}"
[[ "$image" == postgres:* && "$image" != *$'\n'* ]] || fail "cannot determine the Postgres image"

mkdir -p "$WORK_ROOT"
work=$(mktemp -d "$WORK_ROOT/run.XXXXXX")
dump="$work/dump.sql.gz"
started=0
cleanup() {
    local status=$?
    if ((started)) && ! docker rm -f -v "$TEST_CONTAINER" >/dev/null; then
        log "WARNING: could not remove container $TEST_CONTAINER"
    fi
    find "${work:?}" -maxdepth 1 -type f -delete
    rmdir "${work:?}"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

today=$(date -u +%Y%m%d)
listing=$(rclone lsf "$REMOTE_DIR" --files-only)
newest=$(dated_backups "$today" <<<"$listing" | sed -n 1p)
[[ -n "$newest" ]] || fail "no backups found in $REMOTE_DIR"
read -r day name <<<"$newest"

age_days=$(( ($(date -u -d "$today" +%s) - $(date -u -d "$day" +%s)) / 86400 ))
((age_days <= MAX_AGE_DAYS)) || fail "newest backup $name is $age_days days old"

log "downloading $name"
rclone copyto "${REMOTE_DIR}/${name}" "$dump"
verify_dump "$dump" || fail "$name is incomplete or corrupt"

log "starting $image as $TEST_CONTAINER"
started=1
# Trust auth is confined to this container, which has only loopback.
docker run -d --name "$TEST_CONTAINER" --network none \
    -e POSTGRES_HOST_AUTH_METHOD=trust \
    -e POSTGRES_USER="$DB_USER" \
    -e POSTGRES_DB="$TEST_DB" \
    "$image" >/dev/null

# Probe over TCP: the image's init phase runs a temporary server that listens
# only on the Unix socket and then restarts.
deadline=$((SECONDS + READY_TIMEOUT))
until docker exec "$TEST_CONTAINER" pg_isready -q -h 127.0.0.1 -U "$DB_USER" -d "$TEST_DB"; do
    ((SECONDS < deadline)) || fail "Postgres not ready after ${READY_TIMEOUT}s"
    sleep 1
done

# Terse errors keep row contents (personal data) out of the journal.
run_psql() {
    docker exec -i "$TEST_CONTAINER" psql -X -q -At \
        -v ON_ERROR_STOP=1 -v VERBOSITY=terse -U "$DB_USER" -d "$TEST_DB" "$@"
}

log "restoring $name"
gzip -dc "$dump" | run_psql >/dev/null || fail "psql could not load $name"

for table in "${EXPECTED_TABLES[@]}"; do
    present=$(run_psql -c "SELECT to_regclass('public.$table') IS NOT NULL" </dev/null)
    [[ "$present" == t ]] || fail "table $table is missing"
done

applied=$(run_psql -c "SELECT count(*) FROM flyway_schema_history WHERE success" </dev/null)
failed=$(run_psql -c "SELECT count(*) FROM flyway_schema_history WHERE NOT success" </dev/null)
((applied > 0)) || fail "Flyway history is empty"
((failed == 0)) || fail "Flyway history has $failed failed migration(s)"

counts=$(run_psql -F ' ' -c "SELECT (SELECT count(*) FROM users), (SELECT count(*) FROM players), (SELECT count(*) FROM game_records)" </dev/null)
read -r users players records <<<"$counts"
log "restore test passed: $name, $applied migrations, $users users, $players players, $records records"
