# Logging og overvåking

Apploggen skrives som JSON på standard ut. Ved en uventet feil får brukeren en
feilkode. Det samme feltet heter `error_id` i loggen. Søk etter den koden i
stedet for å be om skjermbilder med regnskapsdata. Rapporter inneholder kode,
tidspunkt, komponent og feiltype. De inneholder ikke feilmelding, forespørselsdata,
e-postadresse, token eller regnskapstall.

Når `ERROR_REPORT_EMAIL` er satt, sendes feilrapportene på e-post dit via samme SMTP-konto som
resten av appen. Første feil varsles innen ett minutt. Like feil samles, og det går høyst én
e-post hvert kvarter. Er e-postserveren nede, prøves det igjen til den svarer, men varsler som venter
forsvinner hvis appen startes på nytt. Loggen har alltid alle feilene. Uten adressen (lokalt)
tas de 100 nyeste rapportene vare på i minnet, og demo-vakten stopper oppstart i produksjon.

## Helsesjekker

- `/api/health` kan brukes til enkel oppetidssjekk og returnerer bare status.
- `/api/health/monitoring` går via Caddy over HTTPS til den interne Actuator-porten.
  Send `Authorization: Bearer <MONITORING_TOKEN>`. Bruk en egen tilfeldig
  verdi med minst 32 tegn. Tom eller ugyldig verdi gir ingen tilgang.
- Actuator svarer på database, disk, outbox og backup. `backup` viser
  tidspunkt for siste vellykkede backup fra filen i `BACKUP_MARKER`.
  Manglende eller mer enn 26 timer gammel markør gir en feilstatus.
- `infra/backup/restore-test.sh` skriver `last-restore-test` i samme mappe som
  `BACKUP_MARKER` når `BACKUP_STATUS_DIR` er satt. Driftssiden viser begge tidspunktene
  og ber om en ny test når det har gått mer enn 31 dager.
- Docker bruker separat readiness mot app og database. Manglende backup stopper
  ikke den lokale stakken, men vises som feil i den beskyttede helsesjekken.

Koble til ekstern oppetidssjekk og dødmannsbryter før produksjon, slik at varsel også kan
sendes når selve serveren er nede.
