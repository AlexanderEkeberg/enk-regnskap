#!/bin/sh
set -eu

if [ "$#" -ne 2 ]; then
  printf '%s\n' 'Bruk: infra/bin/operator-create.sh E-POST NAVN' >&2
  exit 2
fi

infra_dir=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
token=$(openssl rand -hex 32)
hash=$(printf '%s' "$token" | openssl dgst -sha256 -r | cut -d ' ' -f 1)

result=$(docker compose --env-file "${REGNSKAP_ENV_FILE:-$infra_dir/.env}" \
  -f "${REGNSKAP_COMPOSE_FILE:-$infra_dir/docker-compose.yml}" exec -T db sh -c '
  exec psql -X --quiet --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" \
    --set=ON_ERROR_STOP=1 --set=email="$1" --set=full_name="$2" --set=token_hash="$3"
' sh "$1" "$2" "$hash" <<'SQL'
BEGIN;
WITH account AS (
    INSERT INTO users (email, full_name, role, email_verified_at)
    VALUES (lower(trim(:'email')), trim(:'full_name'), 'OPERATOR', now())
    ON CONFLICT (lower(email)) DO UPDATE SET updated_at = now()
    WHERE users.role = 'OPERATOR' AND users.status = 'ACTIVE' AND users.password_hash IS NULL
        AND NOT EXISTS (
            SELECT 1 FROM user_credentials c JOIN user_entities e ON e.id = c.user_entity_user_id
            WHERE e.name = users.id::text
        )
    RETURNING id
), enrollment AS (
    INSERT INTO operator_enrollments (user_id, token_hash, expires_at)
    SELECT id, :'token_hash', now() + interval '15 minutes' FROM account
    ON CONFLICT (user_id) DO UPDATE SET token_hash = EXCLUDED.token_hash, expires_at = EXCLUDED.expires_at, used_at = NULL
    WHERE operator_enrollments.used_at IS NULL
        OR (operator_enrollments.expires_at <= now() AND operator_enrollments.used_at + interval '30 minutes' <= now())
    RETURNING user_id
), recorded AS (
    INSERT INTO audit_log (actor_user_id, event_type)
    SELECT user_id, 'OPERATOR_PROVISIONED' FROM enrollment
    RETURNING actor_user_id
)
SELECT EXISTS (SELECT 1 FROM recorded) AS issued
\gset
\if :issued
COMMIT;
\echo issued
\else
ROLLBACK;
SELECT COALESCE((
    SELECT CASE
        WHEN u.role <> 'OPERATOR' OR u.password_hash IS NOT NULL THEN
            'E-postadressen er allerede i bruk. Velg en egen e-postadresse for drift.'
        WHEN u.status <> 'ACTIVE' THEN
            'Driftskontoen er deaktivert.'
        WHEN EXISTS (
            SELECT 1 FROM user_credentials c JOIN user_entities e ON e.id = c.user_entity_user_id
            WHERE e.name = u.id::text
        ) THEN
            'Driftskontoen har allerede en passkey. Velg «Logg inn med passkey» på /drift.'
        ELSE
            'Engangskoden er allerede brukt. Fullfør oppsettet i samme vindu, eller prøv igjen 30 minutter etter at koden ble brukt.'
    END FROM users u WHERE lower(u.email) = lower(trim(:'email'))
), 'Ingen engangskode ble opprettet.') AS reason
\gset
\echo :reason
\endif
SQL
)

if [ "$result" != issued ]; then
  printf '%s\n' "$result" >&2
  exit 1
fi

printf 'Engangskode for passkey-oppsett på /drift. Utløper om 15 minutter.\n%s\n' "$token"
