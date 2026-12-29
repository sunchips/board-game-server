#!/usr/bin/env bash
#
# Daily Postgres backup → Google Drive via rclone.
# Keeps 14 daily, 8 weekly and 12 monthly backups (see backup-lib.sh).
#
# Order matters: dump to a temp file, verify, rename, upload, confirm the
# remote copy, and only then prune. Any failure exits non-zero before pruning.
#
# Prerequisites (one-time, on the server):
#   1. Install rclone:       curl https://rclone.org/install.sh | sudo bash
#   2. Configure Google Drive: rclone config  (create a remote named "gdrive")
#   3. Create the target folder in Drive, or let rclone create it.
#
# The systemd timer (board-game-backup.timer) runs this once per day.
# Manual usage:  ~/apps/board-game/board-game-server/scripts/backup-db.sh
# A verified dump from earlier the same day (UTC) is reused; delete it from
# BACKUP_DIR first to force a fresh one.

set -euo pipefail
umask 077

# shellcheck source=scripts/backup-lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/backup-lib.sh"

readonly BACKUP_DIR="${BACKUP_DIR:-$HOME/.local/state/board-game/backups}"
readonly RCLONE_REMOTE="${RCLONE_REMOTE:-gdrive}"
readonly RCLONE_PATH="${RCLONE_PATH:-BoardGameBackups}"
readonly REMOTE_DIR="${RCLONE_REMOTE}:${RCLONE_PATH}"
readonly KEEP_LOCAL=3

readonly CONTAINER="boardgame-postgres"
readonly DB_NAME="${POSTGRES_DB:-boardgame}"
readonly DB_USER="${POSTGRES_USER:-boardgame}"

export DOCKER_HOST="${DOCKER_HOST:-unix:///run/user/$(id -u)/docker.sock}"

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"

exec 9>"$BACKUP_DIR/.lock"
if ! flock -n 9; then
    log "ERROR: another backup is already running"
    exit 1
fi

today=$(date -u +%Y%m%d)
filename="boardgame-${today}.sql.gz"
filepath="$BACKUP_DIR/$filename"

# Safe under the lock: only a killed run can have left these behind.
find "$BACKUP_DIR" -maxdepth 1 -type f -name '.partial.*' -delete
partial=""
trap '[[ -z "$partial" ]] || rm -f "${partial:?}"' EXIT

if [[ -f "$filepath" ]] && verify_dump "$filepath"; then
    log "verified backup already exists for today: $filename"
else
    log "dumping $DB_NAME from container $CONTAINER"
    partial=$(mktemp "$BACKUP_DIR/.partial.XXXXXX")
    docker exec "$CONTAINER" pg_dump -U "$DB_USER" "$DB_NAME" | gzip > "$partial"
    if ! verify_dump "$partial"; then
        log "ERROR: dump is incomplete or corrupt; nothing uploaded or pruned"
        exit 1
    fi
    sync "$partial"
    mv -f "$partial" "$filepath"
    partial=""
    log "dump complete: $(du -h "$filepath" | cut -f1)"
fi

log "uploading $filename to ${REMOTE_DIR}/"
rclone copyto "$filepath" "${REMOTE_DIR}/${filename}"

# Compares size and, where the remote supports it (Drive does), checksum.
log "confirming remote copy"
rclone check "$BACKUP_DIR" "$REMOTE_DIR" --one-way --include "/${filename}"
remote_files=$(rclone lsf "$REMOTE_DIR" --files-only)
if ! grep -Fx -e "$filename" <<<"$remote_files" >/dev/null; then
    log "ERROR: $filename is missing from the remote listing; nothing pruned"
    exit 1
fi

expired=$(select_expired "$today" <<<"$remote_files")
while IFS= read -r name; do
    [[ -n "$name" && "$name" != "$filename" ]] || continue
    log "pruning remote $name"
    rclone deletefile "${REMOTE_DIR}/${name}"
done <<<"$expired"

find "$BACKUP_DIR" -maxdepth 1 -type f -name 'boardgame-*.sql.gz' -printf '%f\n' |
    dated_backups "$today" | tail -n "+$((KEEP_LOCAL + 1))" |
    while read -r _ name; do
        log "pruning local $name"
        rm -f "${BACKUP_DIR:?}/${name:?}"
    done

log "done"
