# Arkitektur

## Valg

- **Modulær monolitt.** Hver del er en egen Maven-modul, og alt settes sammen til én jar. Spring Modulith håndhever grensene i `ModuleStructureTest`.
- **Java 21, Spring Boot, PostgreSQL og Flyway.** Databasen brukes via JDBC, ikke JPA.
- **Asynkront arbeid** går via en outbox-tabell og planlagte jobber. Ingen egen meldingskø.
- **Caddy** står foran med HTTPS og sikkerhetsheadere. Antall forespørsler begrenses i appen.
- **Liten server.** Appen er laget for én VPS med 2 GB minne.

## Sikkerhet

- Hver bruker har ett foretak. Foretaket hentes alltid fra innlogget bruker på serveren, aldri fra adressen eller klienten.
- Alle foretakstabeller har `company_id` og Row Level Security i PostgreSQL.
- Innlogging med passkey, eller passord og kode fra app. Aldri kode på e-post eller SMS som andre faktor.
- Nye endepunkter er stengt til de åpnes.
- Driftskontoen ser aldri regnskapsdata.
- PDF-filer leses i en egen, begrenset prosess. Leverandørens fil kjøres aldri i appen.

## Regnskap

- Beløp er `BigDecimal` og aldri flyttall.
- Bokførte poster endres aldri. Feil rettes med nye poster eller kreditnota.
- «Unntatt MVA» og «0 % MVA» er to forskjellige ting.
- Bilag leses med regler på egen server, uten ekstern KI. Brukeren godkjenner alltid før noe bokføres.

## Moduler

| Modul | Ansvar |
|---|---|
| `shared` | Felles typer |
| `platform` | Outbox, jobber, funksjonsbrytere, e-post og overvåking |
| `audit` | Revisjonsspor |
| `identity-access` | Registrering, innlogging og tilgang |
| `tenant-company` | Foretaket |
| `customers`, `services` | Kunder og tjenester |
| `invoicing` | Faktura, kreditnota, betaling og PDF |
| `ehf-integration` | EHF |
| `accounting` | Hovedbok, MVA-melding og SAF-T |
| `documents`, `purchases` | Filer, leverandører og bilag |
| `connections` | Brukerens egne tilkoblinger |
| `operations` | Driftssiden |
| `app` | Oppstart, migreringer og integrasjonstester |

Tabeller og rettigheter er beskrevet i [database.md](database.md).
