# Demo-verdier

Systemet bygges ferdig først. Der ekte opplysninger mangler, brukes demo-verdier og falske tjenester.
Med `REGNSKAP_ENV=prod` **nekter appen å starte** så lenge en demo-verdi i tabellen under er aktiv
(se `DemoValueGuard`). Lokalt logges en advarsel per demo-verdi ved oppstart.

| Innstilling | Demo-verdi nå | Må byttes før | Slik byttes den |
|---|---|---|---|
| `TOTP_ENCRYPTION_KEY` | Fast demo-nøkkel i koden (tom verdi) | Produksjon | `openssl rand -base64 32`, settes i miljøet på serveren. **Byttes før første ekte bruker**: TOTP-hemmeligheter kryptert med demo-nøkkelen må settes opp på nytt. |
| `CONNECTIONS_ENCRYPTION_KEY` | Fast demo-nøkkel i koden (tom verdi) | Produksjon | `openssl rand -base64 32`, settes i miljøet på serveren. Krypterer passord til tilkoblet e-post. **Byttes før første ekte bruker**: tilkoblinger lagret med demo-nøkkelen må kobles til på nytt. |
| `WEBAUTHN_RP_ID` / `WEBAUTHN_ORIGINS` | `localhost` / `https://localhost` | Produksjon | `regnskap.example.com` / `https://regnskap.example.com`. Passkeys er knyttet til domenet og må lages på nytt etter bytte. |
| `ENTITY_REGISTER` | Lokale eksempeloppføringer. `999 000 029` og `999 000 045` er ENK i demoregisteret. `999 000 053` er AS. | Før produksjon | Sett `ENTITY_REGISTER_MODE=brreg` for å bruke det åpne Enhetsregisteret. Produksjonsoppsettet velger denne modusen. |
| `ERROR_REPORTER` | Lokal mottaker for trygge feilrapporter, maksimalt 100 rapporter i minnet. | Før produksjon | Sett `ERROR_REPORT_EMAIL` til adressen som skal få varsel på e-post. |
| `EHF_TRANSPORT` | `DemoRecommandTransport`: later som den sender via Recommand. Svarer «levert» med referanse `demo-…`, men sender ingenting ut. EHF-filen lages og lagres som ekte. Lokalt kan `REGNSKAP_EHF_TRANSPORT=manual` brukes: da merkes EHF-fakturaer «Send selv», og filen lastes ned. | Før første ekte EHF | Opprett konto hos Recommand (testmiljø først), legg API-nøkkelen i miljøet på serveren og skriv `RecommandTransport` bak `EInvoiceTransport`. Test faktura og kreditnota i testmiljøet. Til da kan `manual` brukes i produksjon. |
| `DEMO_PAGES` | `true` lokalt: sidene uten backend ennå (faste fakturaer, timer, kjøring, årsoppgjør, Innstillinger → Varsler) kan vises med eksempeldata. Hver side har egen bryter i `/drift` som starter som «Av». Bryteren virker bare når `DEMO_PAGES` er `true`. Kunder, tjenester, fakturaer og regnskap har ekte data. Tallene ligger i `frontend/src/app/pages/`. | Før siden tas i bruk | Hver side kobles til ekte API og mister merket. Når alle har ekte data: sett `DEMO_PAGES=false` og fjern eksempeldataene. Appen nekter å starte i produksjon mens den er `true`. `docker-compose.prod.yml` setter den til `false`, så sidene uten ekte data er skjult i produksjon. |

## Ikke demo (gjøres riktig fra start)

Sikkerhet (kryptering, RLS, passkeys, TOTP), penger og regnskapsregler (`BigDecimal`, ekte norske
MVA-satser, NS 4102) og revisjonssporet.

## Andre innstillinger som må settes i produksjon

Ikke demo-verdier, men må være riktige på serveren:

- `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM`: SMTP hos e-postleverandøren (med SPF, DKIM og DMARC).
- `BREACHED_PASSWORD_CHECK=hibp`: sjekk mot kjente lekkasjer (standard). Sender bare 5 tegn av en SHA-1-hash.

## Merknad: MVA-registrering i demoregisteret

Demoregisteret (`DemoEntityRegister`) sier at alle demoforetak **ikke** er MVA-registrert. Da kan de bare fakturere med «Unntatt». Slik prøver du MVA lokalt:

```sql
UPDATE companies SET vat_registered = true WHERE org_number = '<org.nr.>';
```

Med ekte oppslag i Enhetsregisteret kommer registreringen derfra. Dette er ikke en egen demo-verdi, men følger `DemoEntityRegister`.
