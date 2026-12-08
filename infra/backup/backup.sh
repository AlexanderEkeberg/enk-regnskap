#!/usr/bin/env bash
set -euo pipefail
umask 077

infra_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
compose=(docker compose --env-file "${REGNSKAP_ENV_FILE:-$infra_dir/.env.prod}" -f "${REGNSKAP_COMPOSE_FILE:-$infra_dir/docker-compose.prod.yml}")
: "${DOCUMENTS_DIR:?Sett DOCUMENTS_DIR}"
: "${BACKUP_DIR:?Sett BACKUP_DIR til backupmålet}"
: "${BACKUP_STATUS_DIR:?Sett BACKUP_STATUS_DIR}"
: "${BACKUP_RECIPIENT:?Sett offentlig age-nøkkel}"
: "${BACKUP_SIGNING_KEY:?Sett banen til separat signeringsnøkkel}"
test -d "$DOCUMENTS_DIR"
test -d "$BACKUP_DIR"
test -d "$BACKUP_STATUS_DIR"

work=$(mktemp -d "${TMPDIR:-/tmp}/regnskap-backup.XXXXXXXX")
stage=''
marker=''
cleanup() {
  rm -rf -- "$work"
  if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi
  if [[ -n "$marker" ]]; then rm -f -- "$marker"; fi
}
trap cleanup EXIT
stage=$(mktemp -d "$BACKUP_DIR/.regnskap.XXXXXXXX")

# Innloggede økter tas ikke med. De gir tilgang uten passord, og trengs ikke etter en gjenoppretting.
"${compose[@]}" exec -T db sh -ec 'exec pg_dump --format=custom --no-owner --exclude-table-data="public.spring_session*" --username="$POSTGRES_USER" --dbname="$POSTGRES_DB"' > "$work/database.dump"
tar -C "$DOCUMENTS_DIR" -cf "$work/documents.tar" .
tar -C "$work" -cf - database.dump documents.tar | age --encrypt --recipient "$BACKUP_RECIPIENT" --output "$stage/backup.tar.age"
ssh-keygen -Y sign -n regnskap-backup -f "$BACKUP_SIGNING_KEY" "$stage/backup.tar.age"

destination="$BACKUP_DIR/regnskap-$(date -u +%Y%m%dT%H%M%SZ)-${stage##*.}"
test ! -e "$destination"
mv -- "$stage" "$destination"
stage=''
marker=$(mktemp "$BACKUP_STATUS_DIR/.last-success.XXXXXXXX")
date -u +%FT%TZ > "$marker"
chmod 644 "$marker"
mv -f -- "$marker" "$BACKUP_STATUS_DIR/last-success"
marker=''

if [[ -n "${BACKUP_HEARTBEAT_URL:-}" ]]; then
  curl --proto '=https' --fail --silent --output /dev/null --max-time 12 --retry 3 "$BACKUP_HEARTBEAT_URL"
fi
printf '%s\n' "$destination/backup.tar.age"
