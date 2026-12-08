#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ $# -ne 3 || ! "${2:-}" =~ ^regnskap_restore_[a-z0-9_]{1,30}$ ]]; then
  printf '%s\n' 'Bruk: restore-test.sh ARKIV regnskap_restore_<navn> NY_DOKUMENTMAPPE' >&2
  exit 2
fi
archive=$1
database=$2
documents=$3
infra_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
compose=(docker compose --env-file "${REGNSKAP_ENV_FILE:-$infra_dir/.env.prod}" -f "${REGNSKAP_COMPOSE_FILE:-$infra_dir/docker-compose.prod.yml}")
: "${BACKUP_IDENTITY:?Sett banen til privat age-nøkkel}"
: "${BACKUP_ALLOWED_SIGNERS:?Sett banen til listen over godkjente signeringsnøkler}"

if [[ -e "$documents" || -L "$documents" ]]; then
  printf '%s\n' 'Gjenopprettingsmappen må være ny.' >&2
  exit 2
fi

ssh-keygen -Y verify -f "$BACKUP_ALLOWED_SIGNERS" -I regnskap-backup -n regnskap-backup -s "$archive.sig" < "$archive"
work=$(mktemp -d "${TMPDIR:-/tmp}/regnskap-restore.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
age --decrypt --identity "$BACKUP_IDENTITY" --output "$work/payload.tar" "$archive"
python3 - "$work" <<'PY'
import pathlib
import sys
import tarfile

base = pathlib.Path(sys.argv[1])
with tarfile.open(base / 'payload.tar', 'r:') as outer:
    entries = outer.getmembers()
    if sorted(member.name for member in entries) != ['database.dump', 'documents.tar'] or not all(m.isfile() for m in entries):
        raise SystemExit('Backup har ukjent innhold.')
    outer.extractall(base, filter='data')
directory = base / 'documents'
directory.mkdir()
with tarfile.open(base / 'documents.tar', 'r:') as files:
    if not all(m.isfile() or m.isdir() for m in files.getmembers()):
        raise SystemExit('Dokumentarkivet må bestå av mapper og vanlige filer.')
    files.extractall(directory, filter='data')
PY

# createdb feiler hvis målet allerede finnes. Kildedatabasen røres ikke.
"${compose[@]}" exec -T db sh -ec '
  test "$1" != "$POSTGRES_DB"
  exec createdb --username="$POSTGRES_USER" "$1"
' sh "$database"
"${compose[@]}" exec -T db sh -ec '
  exec pg_restore --exit-on-error --single-transaction --no-owner --username="$POSTGRES_USER" --dbname="$1"
' sh "$database" < "$work/database.dump"

mkdir -- "$documents"
cp -R -- "$work/documents/." "$documents/"
printf 'Backup gjenopprettet til %s og %s.\n' "$database" "$documents"

# Driftssiden viser når gjenoppretting sist ble testet. Filen inneholder bare tidspunktet.
if [[ -n "${BACKUP_STATUS_DIR:-}" && -d "$BACKUP_STATUS_DIR" ]]; then
  marker=$(mktemp "$BACKUP_STATUS_DIR/.last-restore-test.XXXXXXXX")
  date -u +%FT%TZ > "$marker"
  chmod 644 "$marker"
  mv -f -- "$marker" "$BACKUP_STATUS_DIR/last-restore-test"
fi
