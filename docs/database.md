# Database – oppsett og sikkerhet

Systemdokumentasjon for databasen (bokføringsforskriften krever at oppsettet er beskrevet).
Skjemaet ligger i `backend/app/src/main/resources/db/migration/` og kjøres av Flyway ved oppstart.

## To databasebrukere

| Bruker | Brukes til | Rettigheter |
|---|---|---|
| Migreringsbrukeren (`DB_MIGRATION_USER`) | Flyway | Eier alle tabeller |
| `regnskap_app` (`DB_APP_PASSWORD`) | Appen | Bare det den trenger per tabell. Ikke eier, ikke superbruker, `NOBYPASSRLS` |

Rollen `regnskap_app` lages i `V2`. Passord og innlogging settes etter hver migrering av
`AppDatabaseUserCallback`, ut fra miljøvariabelen. Passordet står derfor aldri i Git eller i Flyway-historikken.
For å bytte passordet endrer du `DB_APP_PASSWORD` og starter appen på nytt.

## Row Level Security (RLS)

Alle tabeller med foretaksdata har kolonnen `company_id` og en policy som bare slipper gjennom
rader der `company_id = current_company_id()`. Funksjonen leser `app.company_id`, som appen setter
per transaksjon (`set_config('app.company_id', …, true)`). Er den ikke satt, ser appen null rader.

- `companies`, `account_approvals`, `feature_flag_companies`: RLS.
- `company_id_for_user(user_id)`: brukes ved innlogging for å finne brukerens foretak før
  `app.company_id` er satt. Den gir bare ut id-en.
- Bevisst **uten** RLS: `audit_log` (har også hendelser uten foretak) og `outbox` (jobben behandler alle
  foretak, og payload skal bare inneholde id-er). Testen `alleTabellerMedCompanyIdHarRls` feiler hvis
  en ny tabell med `company_id` mangler RLS uten å stå på denne listen.
- Brukertabellene (`users`, passkeys, TOTP, gjenopprettingskoder, økter) tilhører en bruker, ikke et
  foretak, og må kunne leses ved innlogging. De har ikke RLS.

## Foretaksregistrering

- Foretakets eier hentes fra en fullt autentisert brukerøkt. `CompanyContext` finner foretaket og setter `app.company_id` transaksjonslokalt.
- `GET /api/v1/company/onboarding` viser brukerens egen status. `GET /api/v1/company` krever et godkjent foretak. Andre moduler kan bruke `CompanyContext.withApprovedCompany` for å håndheve samme krav.
- Ved opprettelse genereres foretaks-id på serveren. Posten, registeropplysningene og hendelsen `COMPANY_REGISTERED` lagres i én transaksjon. Nyregistrering starter med status `PENDING`. En bruker kan ikke overta eller overskrive et eksisterende foretak.
- Oppslag og opprettelse validerer organisasjonsnummer og organisasjonsform på serveren. Lokal test bruker demoregisteret fra `demo-verdier.md`. Driftsansvarliges behandling av søknader bygges i A6.

## Revisjonsspor (`audit_log`)

- Appen har bare `INSERT` og `SELECT`. Triggere stopper `UPDATE`, `DELETE` og `TRUNCATE` for alle, også eieren.
- Databasen setter `id` (fortløpende uten hull), tidspunkt og hasher. Det appen sender inn for disse, overskrives.
- Hver rad har `prev_hash` (forrige rads hash) og `hash = sha256(prev_hash | id | tidspunkt | aktør | foretak | type | detaljer | ip)`.
- `SELECT audit_log_verify()` går gjennom hele kjeden og returnerer id-en til første rad som ikke stemmer
  (`NULL` = alt i orden). Bør kjøres jevnlig av overvåkingen.

## Outbox

Hendelser skrives med `Outbox.publish(...)` i samme transaksjon som endringen. `OutboxRelay` henter dem
hvert 5. sekund (`FOR UPDATE SKIP LOCKED`) og sender dem til en `OutboxHandler` for hendelsestypen.
Feiler en mottaker, prøves hendelsen igjen etter 30 s, 1 min, 2 min … opptil 1 time.
Mottakere må tåle å få samme hendelse mer enn én gang.

## Innlogging

- `email_verifications`: 6-sifrede koder, lagret som SHA-256, 15 min, maks 5 forsøk.
- `known_devices`: hash av en tilfeldig enhets-cookie. Innlogging fra ny enhet gir e-post.
- `totp_secrets.last_used_step`: samme TOTP-kode kan ikke brukes to ganger.
- `totp_secrets.pending_encrypted`: ny kodeapp under oppsett. Den gamle virker til den nye er bekreftet.
- Passord: PBKDF2-SHA256 (600 000 iterasjoner). Eldre hasher (310 000) byttes ut ved neste innlogging.
- Gjenopprettingskoder (ca. 74 bit) og e-postkoder: HMAC-SHA256 med nøkkel avledet av `TOTP_ENCRYPTION_KEY`, som ikke står i databasen. Byttes nøkkelen, må brukerne sette opp kodeapp og lage nye koder.
- TOTP-hemmeligheter: AES-256-GCM med nøkkel fra `TOTP_ENCRYPTION_KEY`.
- Økter: `spring_session` (Spring Session JDBC), cookie `regnskap_session` (HttpOnly, Secure, SameSite=Strict).

## Driftskonto og funksjonsbrytere

- `regnskap_operations` er en egen databaseinnlogging. Den har tilgang til godkjenningsmetadata, funksjonsbrytere og en visning med hendelsestyper fra drift. Den har ingen tilgang til innloggingshemmeligheter, registerdata, den underliggende revisjonstabellen eller regnskapsdata. Rollen kan ikke omgå RLS. Fra V16 får den i tillegg tellere og kontostatus gjennom egne visninger, og handlinger gjennom avgrensede funksjoner (se «Drift steg 2 (V16)»).
- Sett et separat `DB_OPERATIONS_PASSWORD` på minst 16 tegn og start appen på nytt. Flyway oppdaterer innloggingen. Tom verdi lukker databaseinnloggingen for drift.
- Sett `OPERATIONS_OWNER_ORG_NUMBER` til driftsansvarliges eget ENK. «Bare meg» gjelder kun dette godkjente foretaket.
- Opprett driftskontoen fra serveren med `infra/bin/operator-create.sh e-post "Navn"`. Åpne `/drift`, velg «Sett opp driftskonto» og bruk engangskoden fra terminalen innen 15 minutter. Registrer en passkey, og bekreft innloggingen med enheten. Oppbevar engangskoden som en hemmelighet. En ubrukt kode kan fornyes med samme kommando. Den nye koden erstatter den forrige. Hvis koden er brukt før oppsettet avbrytes, vent til oppsettsøkten på 30 minutter har utløpt før ny kode.
- En driftskonto kan innvilge eller avslå en ventende søknad én gang. Avgjørelsen og revisjonshendelsen lagres i samme transaksjon. Det samme gjelder hver endring av funksjonsbryter.
- Vanlige brukere får en funksjon bare gjennom sitt godkjente foretak. Backend avviser tilgang når bryteren er av, og frontend skjuler funksjonen.

## Fase B: kunder og tjenester (V10)

- `customers` og `services` har `company_id`, RLS (`company_isolation`) og bare `SELECT`, `INSERT` og `UPDATE` for appen. Ingen `DELETE`: rader som kan være brukt på fakturaer arkiveres (`archived_at`), og må finnes i 5 år.
- Endringer bruker optimistisk låsing (`version`). API-et svarer `STALE_VERSION` (409) hvis noen har endret raden i mellomtiden.
- `services.vat_code` er SAF-T-koden («3», «31», «33», «5», «6»). Salgskonto og konto for utgående MVA følger av koden (`shared/VatCode`). «Unntatt» (6, konto 3200) og «0 %» (5, konto 3100) er forskjellige.
- Beløp er `numeric(14,2)` i databasen og `BigDecimal` i Java. Pris sendes som tekst fra nettleseren og tolkes uten flyttall.

## kontoplan og hovedbok (V11)

- `accounts` er kontoplanen (utvalg fra NS 4102). Det er felles referansedata uten `company_id`, og appen har bare lesetilgang.
- `journal_entries` og `journal_lines` har `company_id` og RLS. Appen har bare `SELECT` og `INSERT`.
- **Triggere** stopper `UPDATE`, `DELETE` og `TRUNCATE` for alle, også eieren av tabellene. Feil rettes med en ny post.
- **Balansesjekk:** en utsatt constraint-trigger sjekker ved commit at hver post har minst to linjer og at debet er lik kredit. Den kjører som `SECURITY DEFINER`, så den ser alle linjene.
- **Linjenivå:** hver linje er enten debet eller kredit, aldri begge. Linjen må tilhøre samme foretak som posten.
- **Bilagsnummer** tildeles fra `journal_sequences` per foretak og år. Raden låses med `INSERT … ON CONFLICT DO UPDATE`, så samtidige bokføringer får unike nummer uten hull. Ruller transaksjonen tilbake, rulles nummeret også tilbake.
- **Én bokføring per kilde:** unik indeks på (`company_id`, `source_type`, `source_id`), så samme faktura aldri bokføres to ganger.

## fakturaer (V12)

- **`invoices`** og **`invoice_lines`** har `company_id` og RLS.
  - Utkast kan endres og slettes.
  - Triggeren `invoice_guard` stopper all endring og sletting når `status = 'ISSUED'`, også for databaseeieren. Det samme gjelder linjene (`invoice_line_guard`).
  - Overgangen `DRAFT` → `ISSUED` er den eneste lovlige endringen.
- **Fakturanummer** tildeles fra `invoice_sequences` per foretak og år. Det skjer i samme transaksjon som:
  - bokføringen (`Ledger.post`, kilde `INVOICE`)
  - `invoice_deliveries`
  - outbox-hendelsen `invoice.issued`
  - revisjonssporet

  Feiler noe, rulles alt tilbake, også nummeret.
- **Utstedelsen** låser fakturaraden (`FOR UPDATE`). Et nytt forsøk på en utstedt faktura returnerer den uendret, så dobbeltklikk aldri gir to nummer eller to bokføringer.
- **`request_id`** (unik per foretak) gjør at dobbel innsending av «lag utkast» gir ett utkast.
- **Beløp per linje:**
  - netto = antall × pris
  - MVA = netto × sats

  Begge avrundes *half up* til øre.
- **Kundens navn, org.nr., e-post og adresse** kopieres til fakturaen ved utstedelse. Senere endringer på kunden endrer ikke utstedte fakturaer.
- **`invoice_deliveries`** holder sendestatus (`QUEUED`/`SENT`/`FAILED`/`MANUAL`) adskilt fra fakturaen.

## kreditnota (V13)

- **Lagring:** en kreditnota er en rad i `invoices` med `kind = 'CREDIT_NOTE'`, `credits_invoice_id` og `credit_reason`. Beløpene er positive; `kind` sier at det er en kreditnota.
- **Egen nummerserie** per år. `invoice_sequences` og den unike nøkkelen har fått `kind`.
- **Delvis kreditering:** `invoice_lines.credits_line_id` peker på fakturalinjen som krediteres. Det som gjenstår på en linje er
  antall − sum(antall på utstedte kreditnotalinjer).
- **Triggeren `invoice_credit_target`** sikrer at en kreditnota bare kan gjelde en utstedt faktura i samme foretak.
- **Bokføring:** motpostering med kilde `CREDIT_NOTE` (1500 kredit; salgskonto og 27xx debet). Den opprinnelige fakturaen og bokføringen dens endres aldri.

## fakturaoppsett og PDF (V14)

- `company_invoice_settings` (RLS) har selgerens adresse, kontonummer (11 sifre, kontrollsiffer sjekkes i koden), e-post og telefon. Dette kreves før første utstedelse.
- **Ved utstedelse kopieres selgerens opplysninger** til fakturaen (`seller_*`), som kundens. En PDF av en gammel faktura viser derfor alltid det som gjaldt da den ble utstedt.
- **`invoices.delivery_date`** er leveringsdato. Står den tom, settes den til fakturadato ved utstedelse.
- **MVA-registrering:** `companies.vat_registered` kommer fra Enhetsregisteret. Er foretaket ikke registrert, kan fakturalinjene bare ha kode 6 (unntatt/utenfor).
- **PDF:** lages ved behov fra de lagrede dataene og lagres ikke.

## EHF (V15)

- **Strukturert adresse:** `invoices` har `seller_address_line/postal_code/city` og `customer_address_line/postal_code/city`. De kopieres ved utstedelse fordi EHF krever gate, postnummer og sted hver for seg.
- **`ehf_documents`** (RLS) er EHF-filen slik den ble sendt, med SHA-256.
  - Den lages første gang fakturaen sendes, og brukes igjen ved nye forsøk.
  - Appen har bare `SELECT` og `INSERT`, og en trigger stopper endring og sletting.
  - En egen trigger sikrer at dokumentet hører til en utstedt faktura i samme foretak.
- **`invoice_delivery_attempts`** (RLS) har ett innslag per sendeforsøk (`SENT`/`FAILED`/`MANUAL`) med transportreferanse og en melding til brukeren. Tabellen kan bare få nye rader.
- **`invoice_deliveries.next_attempt_at`:** når neste automatiske forsøk skjer. Et feilet forsøk lagrer status og legger en ny outbox-hendelse med forsinkelse (1, 5, 15, 30 og 60 min, maks 6 forsøk). Feil som ikke går over av seg selv, prøves ikke igjen, for eksempel at mottakeren ikke er i Peppol.
- **Bryteren `ehf`:** av betyr at EHF-fakturaer merkes «Send selv».

## Drift steg 2 (V16)

Drift kan gjøre mer, men får fortsatt aldri se regnskapsdata, e-post eller passord. Alt nytt går gjennom visninger med tellere og funksjoner (`SECURITY DEFINER`) som gjør én avgrenset handling og skriver den i revisjonssporet:

- `system_settings`: vedlikeholdsmodus og en melding til alle brukere, på én rad. Appen kan bare lese den, og drift kan endre de to feltene.
- `operations_accounts`: per foretak kontostatus, låst til, sist innlogget, om passkey eller TOTP er satt opp, og antall aktive økter.
- `operations_security_stats`, `operations_delivery_stats`, `operations_outbox_stats`: bare tellere.
- `operations_failed_deliveries` og `operations_outbox`: foretaksnavn, kanal, antall forsøk og tidspunkt. Aldri fakturainnhold, beløp eller payload.
- `operations_set_blocked`, `operations_unlock`, `operations_revoke_sessions`, `operations_retry_outbox`: krever aktiv driftskonto og virker bare på eieren av et foretak, aldri på en driftskonto. Sperring setter `users.status = 'DISABLED'` og sletter alle økter. Ingen data slettes.
- `operations_events` viser drifts egne handlinger og driftskontoens innlogginger, med foretaksnavn og en kort detalj.

Testet i `OperationsActionsTest` og `OperationsDatabaseTest`.


## Drift etter designet (V17)

- `operations_accounts` får `ehf_month`: antall sendte EHF for foretaket denne måneden (norsk tid). Bare et tall, aldri innhold eller beløp.
- `operations_pending_applicants`: navn, e-post, selskapsform og registreringstid for søkeren, **bare mens foretaket venter på godkjenning**. Drift trenger dette for å sjekke at personen er innehaver. Raden forsvinner når kontoen er godkjent eller avvist (testet i `OperationsActionsTest`).
- `regnskap_operations` får lese `feature_flags.updated_at`, så drift ser når en bryter sist ble endret.

## Betaling og fakturaopplysninger (V18)

- `companies.business_registered`: registrert i Foretaksregisteret (fra Enhetsregisteret ved registrering). Kopieres til `invoices.seller_business_registered` ved utstedelse. Da står «Foretaksregisteret» ved org.nr. på PDF-en og som `CompanyLegalForm` i EHF.
- `invoices.delivery_place`: leveringssted (maks 120 tegn). Tomt betyr kundens adresse, og det er den som står på PDF-en.
- `invoice_payments`: «Marker som betalt». Bare `INSERT` (trigger stopper `UPDATE`/`DELETE`). Hele restbeløpet bokføres som egen post med `source_type = 'PAYMENT'`: debet 1920, kredit 1500. «Angre» lager en rad `REVERSAL` som peker på betalingen, og en motpost med dagens dato.

## Filer og fakturautseende (V19)

- `documents`: logo, brevark og bilag som `bytea`. RLS per foretak, bare `INSERT` (trigger stopper `UPDATE`/`DELETE`/`TRUNCATE`). `purpose` er `LOGO`, `LETTERHEAD` eller `VOUCHER`. `sha256` og størrelse lagres.
- `company_invoice_settings.logo_document_id` / `accent_color`: trigger sjekker at logoen tilhører samme foretak og er en logo.
- `invoices.seller_logo_document_id` / `seller_accent_color`: kopiert ved utstedelse, så en utstedt faktura beholder utseendet.

## E-posttilkobling (V26)

- `company_mail_connections`: én per foretak. Leverandør, adresse, servere og passord kryptert med AES-256-GCM (`CONNECTIONS_ENCRYPTION_KEY`, foretakets id som tilleggsdata). RLS. `uid_validity`/`last_uid` husker hvor langt innboksen er lest.
- `mail_imported_messages`: Message-ID per foretak, så en e-post aldri blir bilag to ganger. Bare INSERT.
- `vouchers.source` (`UPLOAD`/`EMAIL`) og `received_from`.
- `mail_fetch_due()`: SECURITY DEFINER, gir bare foretaks-id-er for jobben «Hent fakturaer fra e-post» (hvert 15. minutt).

## Recommand per foretak (V27)

- `company_ehf_connections`: foretakets egen Recommand-nøkkel og hemmelighet, kryptert sammen (AES-256-GCM, foretakets id som tilleggsdata). Lagrer også Recommand-foretakets id, navn, om det er testmiljø (playground) og om det er verifisert. RLS. Brukes av EHF-sendingen når den finnes.

## EHF-kvittering og månedsgrense (V28)

- `invoice_deliveries.confirmation` (`PENDING`/`DELIVERED`/`FAILED`), `confirmation_at`, `confirmation_error` og `confirmation_checked_at`. Settes til `PENDING` når EHF er sendt via foretakets Recommand-konto. Webhook eller kontrolljobben setter endelig status, og en endelig status overskrives aldri av `PENDING`.
- `company_ehf_connections`: `monthly_limit` (standard 25), `webhook_id`, `webhook_token` (i webhook-adressen) og `webhook_secret_enc` (kryptert HMAC-hemmelighet).
- `ehf_usage`: ett dokument per rad, bare INSERT. Teller mot månedsgrensen; dokumenter fra testmiljø (playground) teller ikke.
- `ehf_webhook_company(token)` og `ehf_pending_confirmations()`: SECURITY DEFINER, gir bare foretaks-id.

## Sletting av konto fra drift (V30)

- `operations_delete_account(operatør, org.nr.)` sletter brukeren, foretaket og alt som ikke er bokført: utkast, kunder, tjenester, leverandører, innstillinger, tilkoblinger og opplastede filer.
- Den nekter (SQLSTATE 55000) når foretaket har posteringer, utstedte fakturaer, betalinger, EHF-filer, sendinger eller bokførte bilag. Regnskap skal oppbevares, så slike kontoer sperres i stedet.
- `documents` og `vouchers` kan bare slettes inne i denne funksjonen. Vernet er `company_being_deleted()`, som krever transaksjonsflagget og at koden kjører som eieren av tabellene.
- Revisjonssporet får `ACCOUNT_DELETED` med org.nr., uten navn og e-post.

## SWIFT, vår referanse og rabatt per linje (V31)

- `company_invoice_settings.swift` (8 eller 11 tegn) og `our_reference` (kontaktperson). IBAN lagres ikke; den regnes ut fra kontonummeret (ISO 13616, mod 97).
- Begge kopieres til fakturaen ved utstedelse (`invoices.seller_swift`, `seller_our_reference`), som resten av selgeropplysningene.
- `invoice_lines.discount_percent` (0 til under 100). Nettobeløp = antall × pris × (1 − rabatt/100), avrundet én gang til øre. Kreditnotalinjer arver rabatten. I EHF blir rabatten en `AllowanceCharge` på linjen (årsakskode 95).

## Gjenoppretting når alt er mistet (V36)

- `account_recoveries`: én rad per forespørsel, høyst én åpen per bruker. `REQUESTED` → `WAITING` (bekreftet på telefon) → `READY` (lenke sendt) → `COMPLETED`, eller `STOPPED`/`EXPIRED`.
- Lenkene lagres som SHA-256 av 32 tilfeldige byte, engangskoden som HMAC. Kode- og passordhash slettes når saken er avsluttet.
- Databasen nekter kortere ventetid enn 24 timer (`account_recoveries_wait`) og mer enn fem forsøk.
- Lenken virker i 24 timer. Et oppsett som er i gang, kan fullføres inntil 30 minutter etter det.
- `operations_recoveries` gir drift foretak, status og tidspunkt. Navnet er bare med mens personen skal ringes. Driftsrollen har ingen tilgang til tabellen.
- `operations_events` viser `RECOVERY_*`-hendelsene. Driftsrollen kan ikke skrive dem selv.
- Bryteren `gjenoppretting` stenger nye saker og lenker. Å stoppe en sak går alltid.

## MVA-melding (V37)

- `vat_returns` og `vat_return_lines`: hver leverte melding slik den var, i hele kroner. Bare INSERT; endring og sletting avvises også for eieren av tabellene. En korrigert melding er en ny `version`.
- `last_entry_number` er siste bilagsnummer i året ved levering. Alt etter det er bokført senere.
- Levering låser raden i `journal_sequences`, så ingenting kan bokføres mens meldingen lagres.
- Et foretak med leverte meldinger kan ikke slettes fra drift (SQLSTATE 55000).
- Revisjonssporet får `VAT_RETURN_DELIVERED` med år, termin og versjon, uten beløp.

## Årstermin (V38)

- `vat_term_choices`: årstermin eller tomånedlige terminer fra og med et år. Uten rad gjelder tomånedlige terminer.
- Termin `0` i `vat_returns` er hele året. En trigger hindrer at samme år får både årsmelding og terminmeldinger.
- År med leverte meldinger kan ikke bytte terminlengde. Byttet gir `VAT_TERMS_CHANGED` i revisjonssporet.

## MVA-oppgjør (V39)

- Ved levering flyttes terminens MVA fra 270x/271x til 2740, datert siste dag i terminen (`VAT_SETTLEMENT`). En korrigert melding flytter bare forskjellen. Øre føres på 7740.
- Rapporter som viser MVA på salg og kjøp, må holde `VAT_SETTLEMENT` utenfor.
- `vat_payments`: betalt (positivt) eller mottatt (negativt), bokført mellom 2740 og 1920 (`VAT_PAYMENT`). Bare INSERT. En angret betaling er en ny rad med motsatt beløp.
- Hele det utestående beløpet føres på én gang. Renter, gebyrer og motregning hos Skatteetaten støttes ikke.

## Tjenester fra utlandet (V41)

- `voucher_lines.foreign_service`: fakturaen har ingen MVA, så `vat_rate` og `vat_amount` er 0. Beløpet er det leverandøren får.
- Ved bokføring beregnes 25 % av hver linje: debet 2714 og kredit 2704, begge med MVA-kode 86.
- `vat_return_lines.remark` (`V42`) er merknaden Skatteetaten krever når et beløp er negativt. Serveren avviser levering uten den. Tom for meldinger levert før `V42`.
- `vat_return_lines` har én rad for kode 86 med den beregnede MVA-en. Den teller både som utgående og inngående.
- MVA på salg i året holder 2704 utenfor.

## Frister (V40)

Bryteren `frister` står på `ALL`, siden siden ikke lenger er en skisse. Den har ingen egne tabeller.
