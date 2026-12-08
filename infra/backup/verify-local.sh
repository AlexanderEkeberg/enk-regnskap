#!/usr/bin/env bash
set -euo pipefail
umask 077

infra_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
export REGNSKAP_COMPOSE_FILE="$infra_dir/docker-compose.yml"
export REGNSKAP_ENV_FILE="$infra_dir/.env"
compose=(docker compose --env-file "$REGNSKAP_ENV_FILE" -f "$REGNSKAP_COMPOSE_FILE")

temp=$(mktemp -d "${TMPDIR:-/tmp}/regnskap-verify.XXXXXXXX")
trap 'rm -rf -- "$temp"' EXIT
export DOCUMENTS_DIR="$temp/source"
export BACKUP_DIR="$temp/archives"
export BACKUP_STATUS_DIR="$temp/status"
mkdir "$DOCUMENTS_DIR" "$BACKUP_DIR" "$BACKUP_STATUS_DIR"
printf '%s\n' 'testdokument for A9' > "$DOCUMENTS_DIR/dokument.txt"
age-keygen -o "$temp/age-key"
export BACKUP_RECIPIENT
BACKUP_RECIPIENT=$(age-keygen -y "$temp/age-key")
ssh-keygen -q -t ed25519 -N '' -f "$temp/signing"
export BACKUP_SIGNING_KEY="$temp/signing"
export BACKUP_IDENTITY="$temp/age-key"
export BACKUP_ALLOWED_SIGNERS="$temp/allowed_signers"
printf 'regnskap-backup %s\n' "$(cat "$temp/signing.pub")" > "$BACKUP_ALLOWED_SIGNERS"
unset BACKUP_HEARTBEAT_URL

database="regnskap_restore_${temp##*.}"
database=$(printf '%s' "$database" | tr '[:upper:]' '[:lower:]')
archive=$("$infra_dir/backup/backup.sh")
test -s "$archive"
test -s "$archive.sig"
test -s "$BACKUP_STATUS_DIR/last-success"

cp -- "$archive" "$temp/endret.age"
cp -- "$archive.sig" "$temp/endret.age.sig"
printf 'endret' >> "$temp/endret.age"
if "$infra_dir/backup/restore-test.sh" "$temp/endret.age" "${database}_bad" "$temp/avvist"; then
  printf '%s\n' 'Gjenoppretting godtok arkiv med ugyldig signatur.' >&2
  exit 1
fi
test ! -e "$temp/avvist"

"$infra_dir/backup/restore-test.sh" "$archive" "$database" "$temp/restored"
cmp "$DOCUMENTS_DIR/dokument.txt" "$temp/restored/dokument.txt"
verified=$("${compose[@]}" exec -T db sh -ec '
  exec psql -X -Aqt -v ON_ERROR_STOP=1 --username="$POSTGRES_USER" --dbname="$1" \
    -c "SELECT to_regclass(\$\$public.companies\$\$) IS NOT NULL AND audit_log_verify() IS NULL AND EXISTS (SELECT 1 FROM users) AND NOT EXISTS (SELECT 1 FROM spring_session);"
' sh "$database")
test "$verified" = t
printf '%s\n' 'Databasen, revisjonskjeden, brukerne og dokumentet er verifisert.'
