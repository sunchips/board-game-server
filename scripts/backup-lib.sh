# shellcheck shell=bash
#
# Helpers shared by backup-db.sh and restore-test.sh. Sourced, not executed.

readonly KEEP_DAILY=14
readonly KEEP_WEEKLY=8
readonly KEEP_MONTHLY=12
# Upper bound on remote deletions per run. A normal day removes one or two
# files; the cap stops a surprising listing from wiping out history.
readonly MAX_PRUNE=5

log() { printf '[%s] %s\n' "$(date -u +%FT%TZ)" "$*"; }

# True if $1 is an intact gzip that contains a finished pg_dump. pg_dump writes
# the marker only at the very end; newer releases add an \unrestrict line after
# it, so look at the last few lines rather than just the last one.
verify_dump() {
    gzip -t "$1" 2>/dev/null &&
        gzip -dc "$1" | tail -n 20 | grep -x -e '-- PostgreSQL database dump complete' >/dev/null
}

# stdin: file names. stdout: "YYYYMMDD name" for real backup names dated no
# later than $1 (YYYYMMDD), newest first. Anything else is ignored, which also
# means it is never pruned.
dated_backups() {
    local today=$1 name day
    while IFS= read -r name; do
        [[ "$name" =~ ^boardgame-([0-9]{8})\.sql\.gz$ ]] || continue
        day=${BASH_REMATCH[1]}
        [[ "$(date -u -d "$day" +%Y%m%d 2>/dev/null)" == "$day" ]] || continue
        [[ "$day" > "$today" ]] && continue
        printf '%s %s\n' "$day" "$name"
    done | sort -ru
}

# stdin: file names. $1: today (YYYYMMDD). stdout: names to delete, oldest
# first, at most MAX_PRUNE.
#
# Keeps the newest KEEP_DAILY backups, plus the newest backup in each of the
# latest KEEP_WEEKLY ISO weeks and KEEP_MONTHLY months that have one. Tiers
# count backups that exist, not calendar age, so a long outage never expires
# the last good copies.
select_expired() {
    local day name week month keep daily=0
    local -A weeks=() months=()
    local expired=()
    while read -r day name; do
        week=$(date -u -d "$day" +%G-%V)
        month=${day:0:6}
        keep=0
        if ((daily < KEEP_DAILY)); then
            daily=$((daily + 1))
            keep=1
        fi
        if [[ -z "${weeks[$week]:-}" ]] && ((${#weeks[@]} < KEEP_WEEKLY)); then
            weeks[$week]=1
            keep=1
        fi
        if [[ -z "${months[$month]:-}" ]] && ((${#months[@]} < KEEP_MONTHLY)); then
            months[$month]=1
            keep=1
        fi
        ((keep)) || expired+=("$name")
    done < <(dated_backups "$1")

    local i pruned=0
    for ((i = ${#expired[@]} - 1; i >= 0 && pruned < MAX_PRUNE; i--)); do
        printf '%s\n' "${expired[i]}"
        pruned=$((pruned + 1))
    done
}
