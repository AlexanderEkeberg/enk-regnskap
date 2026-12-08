# Oppskrift: fra Mac til nett

Steg for steg for første gang appen legges ut. Bakgrunn og detaljer står i [produksjonssetting.md](produksjonssetting.md).
Regn med et par timer. Ikke legg inn ekte regnskapstall før steg 8 er gjort.

Produksjonsoppsettet er prøvd lokalt 7.12.2026 med tilfeldige hemmeligheter: det starter uten demo-verdier, og
driftskonto kan opprettes. Ekte server, domene, e-post og backupmål er ikke prøvd.

## Dette må du skaffe

| Hva | Krav | Merk |
|---|---|---|
| Server (VPS) | 2 GB minne, 40 GB disk, i EU, Ubuntu 24.04 | Må være **x86/AMD64**, ikke ARM. Bildene bygges for x86. |
| Domene | Tilgang til DNS for domenet ditt | `regnskap.example.com` er bare et eksempel. Bytt det ut overalt. |
| E-post | SMTP-server, brukernavn og passord | Egen adresse, f.eks. `regnskap@example.com`. |
| Backupmål | Lagring et annet sted enn serveren | Velges sammen. Helst en annen leverandør enn serveren. |
| Overvåking | Tjeneste som sjekker en nettside hvert minutt | Varsler når serveren er nede. Da kan ikke appen varsle selv. |
| Passordhvelv | For nøklene under | Mistes nøklene, må alle sette opp innloggingen på nytt. |

## 1. Serveren

Lag en SSH-nøkkel på Macen hvis du ikke har en, og legg inn den offentlige nøkkelen når du bestiller serveren:

```sh
ssh-keygen -t ed25519
cat ~/.ssh/id_ed25519.pub
```

Logg inn med `ssh root@SERVERENS-IP` og kjør:

```sh
apt update && apt upgrade -y
apt install -y unattended-upgrades ufw age python3 curl
dpkg-reconfigure -plow unattended-upgrades
ufw allow OpenSSH && ufw allow 80/tcp && ufw allow 443/tcp && ufw enable
curl -fsSL https://get.docker.com | sh
mkdir -p /srv/regnskap/documents /srv/regnskap/backup-status
```

Slå av innlogging med passord: sett `PasswordAuthentication no` i `/etc/ssh/sshd_config.d/10-regnskap.conf` og kjør
`systemctl restart ssh`. Sjekk i et **nytt** vindu at du fortsatt kommer inn før du lukker det gamle.

## 2. Domenet

Lag en A-post for `regnskap` som peker på serverens IPv4-adresse. Har serveren IPv6, lag også en AAAA-post.
Vent til `dig +short regnskap.example.com` viser riktig adresse. Sertifikatet (HTTPS) hentes automatisk ved oppstart.

## 3. E-posten

Legg inn SPF-, DKIM- og DMARC-postene som e-postleverandøren oppgir. Uten dem havner koder og fakturaer lett i søppelposten.

## 4. Bygg versjonen

På GitHub: **Actions → Bygg produksjonsbilder → Run workflow** på `main`. Bildene får commit-nummeret som versjon:

```text
ghcr.io/BRUKERNAVN/REPO-app:COMMIT
ghcr.io/BRUKERNAVN/REPO-caddy:COMMIT
```

Lageret er privat. Lag et GitHub-token (classic) med bare `read:packages`, og logg inn på serveren:
`docker login ghcr.io -u BRUKERNAVN`

## 5. Innstillingene

Kopier oppsettet fra prosjektmappen på Macen til serveren, uten den lokale `.env`-filen:

```sh
rsync -a --exclude '.env' --exclude '.env.prod' infra root@SERVERENS-IP:/srv/regnskap/
```

På serveren:

```sh
cd /srv/regnskap
cp infra/.env.prod.example infra/.env.prod && chmod 600 infra/.env.prod
nano infra/.env.prod
```

- Passordene til databasen og `MONITORING_TOKEN`: lag hver for seg med `openssl rand -hex 24`.
- `TOTP_ENCRYPTION_KEY` og `CONNECTIONS_ENCRYPTION_KEY`: lag hver for seg med `openssl rand -base64 32`. **Lagre begge i passordhvelvet.**
- `OPERATIONS_OWNER_ORG_NUMBER`: organisasjonsnummeret til ditt eget ENK.
- `ERROR_REPORT_EMAIL`: adressen som skal få varsel når noe feiler.

## 6. Start

```sh
cd /srv/regnskap
alias regnskap='docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml'
regnskap config --quiet && regnskap pull && regnskap up -d --wait
curl https://regnskap.example.com/api/health
```

Svaret skal være `{"status":"ok"}`. Starter ikke appen, viser `regnskap logs app` hva som mangler.

## 7. Driftskontoen og ditt eget foretak

```sh
export REGNSKAP_COMPOSE_FILE=infra/docker-compose.prod.yml REGNSKAP_ENV_FILE=infra/.env.prod
infra/bin/operator-create.sh DRIFT-EPOST "Ditt navn"
```

Bruk en annen e-postadresse enn den du skal føre regnskap med. Gå til `/drift` innen 15 minutter, lim inn koden og lag en passkey.
Opprett så din vanlige konto på forsiden, og godkjenn den fra `/drift`.

## 8. Backup

Lag krypteringsnøkkelen **på Macen** (`brew install age`), så serveren aldri kan lese sine egne gamle backuper:

```sh
age-keygen -o regnskap-backup-nokkel.txt
```

Lagre filen i passordhvelvet. Linjen som begynner med `age1…`, er den offentlige nøkkelen serveren skal ha.
På serveren, med backupmålet montert på `/mnt/backup`:

```sh
ssh-keygen -t ed25519 -N '' -f /root/regnskap-signering
cat > /root/regnskap-backup.env <<'SLUTT'
export DOCUMENTS_DIR=/srv/regnskap/documents
export BACKUP_STATUS_DIR=/srv/regnskap/backup-status
export BACKUP_DIR=/mnt/backup
export BACKUP_RECIPIENT=age1…
export BACKUP_SIGNING_KEY=/root/regnskap-signering
SLUTT
chmod 600 /root/regnskap-backup.env
chmod 755 /srv/regnskap/backup-status
echo '15 2 * * * root mountpoint -q /mnt/backup && . /root/regnskap-backup.env && /srv/regnskap/infra/backup/backup.sh >> /var/log/regnskap-backup.log 2>&1' > /etc/cron.d/regnskap-backup
```

Ta også vare på `/root/regnskap-signering.pub` utenfor serveren. Den trengs for å kontrollere backupen.

Kjør én backup for hånd, og **prøv å hente den tilbake** med `infra/backup/restore-test.sh`, slik det står i produksjonssetting.md.
En backup som ikke er prøvd, teller ikke. Gamle backuper slettes ikke automatisk. Regnskap skal normalt oppbevares i fem år.

## 9. Overvåking

Sett tjenesten til å sjekke `https://regnskap.example.com/api/health` hvert minutt, og varsle deg. Prøv den: kjør `regnskap stop app`,
vent på varselet, og kjør `regnskap up -d --wait`.

## 10. Siste sjekk før de andre slippes inn

- [ ] Innlogging med passkey virker på Mac og iPad, og gjenopprettingskodene er lagret.
- [ ] E-post kommer fram til Gmail og Outlook, ikke i søppelposten.
- [ ] En testfaktura til deg selv ser riktig ut. Den får et ekte nummer, så krediter den etterpå.
- [ ] Backup er tatt og hentet tilbake.
- [ ] Varselet fra overvåkingen kom fram.
- [ ] Bryterne på `/drift` er gått gjennom. Skissesidene vises aldri i produksjon.

## Ny versjon senere

Ta backup, bygg nye bilder (steg 4), bytt de to bildelinjene i `infra/.env.prod` og kjør `regnskap pull && regnskap up -d --wait`.
Ta vare på de gamle linjene. En ny versjon kan ha endret databasen, så gå ikke tilbake til en gammel uten å sjekke det først.
