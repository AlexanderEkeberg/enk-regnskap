# ENK Regnskap

Faktura- og regnskapssystem for norske enkeltpersonforetak (ENK), bygget med Java, Spring Boot, PostgreSQL og React.
I selve appen er navnet AE Regnskap.

![Oversikt](docs/bilder/oversikt.png)

> [!WARNING]
> Dette er et hobbyprosjekt. Det er ikke brukt med ekte regnskap, og MVA-reglene er **ikke kontrollert av en regnskapsfører**.
> Du har selv ansvaret for tallene hvis du bruker det. Alle navn og tall i bildene er oppdiktet.

## Hva som virker

- **Faktura:** kunder, tjenester, faktura, kreditnota, PDF med egen logo, og sending på e-post
- **EHF:** lages og kontrolleres mot reglene til Peppol. Lokalt brukes en falsk sending.
- **Bilag:** last opp eller hent fra e-post. Appen leser PDF og EHF med regler på egen server, uten ekstern KI, og brukeren godkjenner før noe bokføres.
- **Utenlandsk valuta:** kurs fra Norges Bank, med valutagevinst og valutatap
- **Regnskap:** hovedbok, MVA-melding og eksport i SAF-T-format
- **Sikkerhet:** passkeys, kodeapp, eget skille mellom foretak i databasen og revisjonsspor

## Hva som mangler

- Direkte innsending av MVA-melding. Den må leveres manuelt hos Skatteetaten.
- Bokføring av kreditnota fra leverandører
- Mottak av EHF
- MVA på varer fra utlandet, delvis fradragsrett, og kjøp fra utlandet for foretak uten MVA-registrering
- Årsoppgjør, bankkobling og mobilvisning

| Bilag | MVA-melding |
|---|---|
| ![Bilag](docs/bilder/bilag.png) | ![MVA-melding](docs/bilder/mva.png) |

## Kjøre lokalt

Krever Docker.

```bash
cp infra/.env.example infra/.env     # bytt passordene
docker compose -f infra/docker-compose.yml up --build
```

- App: https://localhost (godta det lokale sertifikatet første gang)
- E-post som sendes lokalt: http://localhost:8025

Nye kontoer må godkjennes fra driftssiden. Se [frontend/README.md](frontend/README.md) for en testbruker og [docs/database.md](docs/database.md) for driftskontoen.

## Tester

```bash
cd backend && mvn verify             # trenger Docker
cd frontend && npm ci && npm run lint && npm run build
```

## Dokumentasjon

- [Arkitektur](docs/arkitektur.md) og [database](docs/database.md)
- [Risikovurdering](docs/risikovurdering.md)
- [Demo-verdier](docs/demo-verdier.md) som må byttes før produksjon
- [Legge appen på en server](docs/oppskrift-server.md)

## Lisens

[MIT](LICENSE). Noen testfiler kommer fra andre, se [THIRD_PARTY.md](THIRD_PARTY.md).
