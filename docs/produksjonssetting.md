# Første produksjonssetting

Skal du legge ut appen nå, følg [oppskrift-server.md](oppskrift-server.md). Her står bakgrunnen.

Før aktivering trengs en VPS i EU,
DNS og SMTP for domenet, et backupmål utenfor serveren og en ekstern
overvåkingstjeneste. Feilvarsler sendes på e-post til `ERROR_REPORT_EMAIL`.

## Ekte foretaksoppslag lokalt

Sett `ENTITY_REGISTER_MODE=brreg` i `infra/.env` og bygg opp den lokale stakken
på nytt med `docker compose -f infra/docker-compose.yml up -d --build`.
Appen spør det åpne [Enhetsregisteret](https://data.brreg.no/enhetsregisteret/api/dokumentasjon/no/)
om organisasjonsnummeret. I demo-modus brukes testforetakene fra `demo-verdier.md`.
I begge moduser må registrerte ENK godkjennes fra /drift.

## Klargjør VPS

1. Oppdater operativsystemet, bruk SSH-nøkler, aktiver automatiske
   sikkerhetsoppdateringer og åpne kun 80/443 og nødvendig SSH-tilgang.
2. Publiser versjonerte app- og Caddy-bilder via GitHub-jobben «Bygg produksjonsbilder».
   Sett disse bildereferansene i en kopi av `infra/.env.prod.example`, lagret som
   `infra/.env.prod` med filmodus 600. Bruk separate tilfeldige passord og nøkler.
3. Sett DNS for `regnskap.example.com` til VPS-en. Konfigurer e-post med DNS-postene
   som e-postleverandøren oppgir for SPF, DKIM og DMARC. Test e-post før bruk.
4. Opprett dokumentmappe og backupstatusmappe. Appens containerkjører må kunne
   skrive i dokumentmappen og lese backupstatusmappen. Gi tilganger til tar- og
   backupjobben fra vertsmaskinen.
5. Når de gjenstående demoverdiene er byttet, valider Compose og start appen.

```sh
docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml config --quiet
docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml pull
docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml up -d --wait
```

Driftskonto opprettes med `infra/bin/operator-create.sh`, og med
`REGNSKAP_COMPOSE_FILE=infra/docker-compose.prod.yml` og
`REGNSKAP_ENV_FILE=infra/.env.prod` fra prosjektroten.

## Sikkerhetsoppdateringer

- GitHub skanner pakker og bilder hver mandag (`Sikkerhetsskanning`). Feiler den, finnes det en rettelse på et alvorlig hull.
  Vanligvis holder det å kjøre «Bygg produksjonsbilder» på nytt, for da hentes siste rettelser. Ellers må pakken oppdateres i koden.
- «Bygg produksjonsbilder» publiserer ikke bilder som feiler i skanningen.
- Kjør også `pull` og `up -d --wait` minst én gang i måneden, så databasebildet (`postgres:17-alpine`) blir oppdatert. Ta backup først.
  Databasebildet er ikke med i skanningen. Det er bare på et internt nettverk uten tilgang utenfra.
- Skann lokalt med `infra/bin/scan-images.sh regnskap-app:latest regnskap-caddy:latest`.
- Godtatte funn står med begrunnelse i `infra/scan/grype.yaml`.

## Hemmelige nøkler

`TOTP_ENCRYPTION_KEY` og `CONNECTIONS_ENCRYPTION_KEY` lages hver for seg med `openssl rand -base64 32`.
Oppbevar en kopi i et passordhvelv utenfor serveren, atskilt fra backupen. Den som har både backup og nøkler
kan lese hemmelighetene. Mistes nøklene, må brukerne sette opp kodeapp, gjenopprettingskoder og tilkoblinger på nytt.
Bruk en VPS med kryptert disk hvis leverandøren tilbyr det.

## Backup og gjenoppretting

Planlegg `infra/backup/backup.sh` hver natt med cron eller systemd, som en
driftsbruker med tilgang til Docker og backupmål. Installer age og OpenSSH-verktøy.
Velg en offentlig age-nøkkel (`BACKUP_RECIPIENT`), separat Ed25519-signeringsnøkkel
(`BACKUP_SIGNING_KEY`) og en montert ekstern destinasjon (`BACKUP_DIR`). Sett
`DOCUMENTS_DIR` og `BACKUP_STATUS_DIR` i jobbens miljø. Oppbevar age-identiteten
og godkjent signeringsnøkkel utenfor VPS-en for gjenoppretting. Velg oppbevaringstid
for backup før første regnskapsdata lagres.

Innloggede økter er ikke med i backupen, så alle må logge inn på nytt etter en gjenoppretting.
Backup jobber mot PostgreSQL og dokumentmappen, og markerer suksess når det
krypterte, signerte arkivet ligger på målet. Sett om ønskelig `BACKUP_HEARTBEAT_URL`
for dødmannsbryteren. Hold URL-en privat.

For en gjenopprettingstest brukes `infra/backup/restore-test.sh` med arkivet,
nytt databasenavn på formen `regnskap_restore_<navn>` og en ny dokumentmappe.
Sett `BACKUP_IDENTITY` og `BACKUP_ALLOWED_SIGNERS`. Sistnevnte skal ha en linje
med `regnskap-backup` etterfulgt av den offentlige signeringsnøkkelen.
Databasen skal være tom. På et nytt PostgreSQL-miljø opprettes innloggingene
`regnskap_app` og `regnskap_operations` uten rettigheter på forhånd, slik at
arkivets GRANT-setninger kan gjenopprettes. Flyway-callbacken setter passord
og innlogging når appen startes etter en gjenoppretting.
Bruk Python 3.12 eller nyere for verifisert dokumentutpakking.

CI-øvelsen kjører mot lokal Docker. Den verifiserer at et manipulert arkiv
avvises, og at database, revisjonskjede og dokument blir gjenopprettet fra
det signerte arkivet. Før ekte data tas i bruk, gjenta øvelsen på et separat
gjenopprettingsmiljø med egne, beskyttede nøkler.

## Overvåking og aktivering

Sett ekstern oppetidssjekk til å kontrollere `/api/health` hvert minutt.
Bruk den beskyttede helsesjekken og dødmannsbryteren slik det er beskrevet
i [overvaking.md](overvaking.md). Utløs og bekreft et varsel før pilotbruk.
