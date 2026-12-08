# Risikovurdering

Skrevet 7.12.2026, før appen er på nett. Gå gjennom den på nytt når innsending til Skatteetaten er bygget, før første ekte bruker, og når appen åpnes for flere enn piloten.

**Sannsynlighet** og **konsekvens** er vurdert med tiltakene som finnes i dag.

## Innlogging

| Hva kan gå galt | Sannsynlighet | Konsekvens | Det vi gjør | Det som gjenstår |
|---|---|---|---|---|
| Noen gjetter eller stjeler passordet | Lav | Høy | Passkey først. Passord krever kode i tillegg, har minst 12 tegn og sjekkes mot kjente lekkasjer. Kontoen låses i 15 minutter etter 5 feil. | Anbefale passkey til alle i piloten. |
| Brukeren lures til en falsk side | Lav | Høy | Passkey virker bare på vårt domene. | Passord og kode kan fortsatt lures fra brukeren. |
| Noen bruker en maskin som står åpen | Middels | Middels | Skjermen låses etter 1 time, og økten varer i høyst 24 timer. Nytt kontonummer, eksport av regnskapet og endring av innlogging krever bekreftelse som er høyst 5 minutter gammel. | Brukeren må låse maskinen selv. |
| Noen later som de er brukeren for å få ny tilgang | Lav | Høy | Drift ringer et kjent nummer. Så er det 24 timers ventetid med varsel, og både lenke og kode trengs. | Avtale telefonnummer med hver bruker før pilotstart. |
| Driftskontoen blir tatt over | Lav | Høy | Krever passkey. Drift ser ikke regnskapsdata. | Ha to passkeys på driftskontoen. Den kan ikke gjenopprettes i appen. |

## Lagring

| Hva kan gå galt | Sannsynlighet | Konsekvens | Det vi gjør | Det som gjenstår |
|---|---|---|---|---|
| Et foretak ser tallene til et annet | Lav | Svært høy | Foretaket hentes fra innlogget bruker på serveren. Databasen har i tillegg eget skille per foretak. Testes automatisk. | Nye endepunkter må inn i testene. |
| Regnskapet går tapt | Middels til backup er satt opp | Svært høy | Kryptert og signert backup er laget, og gjenoppretting testes i CI. | Sette opp backup utenfor serveren, og prøve gjenoppretting der før ekte data. |
| Noen får tak i databasen eller en backup | Lav | Svært høy | Databasen er ikke åpen mot nett. Passord er hashet. Kodeapp-nøkler og tilkoblinger er kryptert. Backup er kryptert. | Fakturaer og bilag er ikke kryptert i selve databasen. Velg kryptert disk, og oppbevar nøkler atskilt fra backup. |
| Bokførte tall endres i det skjulte | Lav | Høy | Databasen stopper endring og sletting av bokførte poster og revisjonsspor. | Ingen. |
| En ondsinnet fil i et bilag angriper appen | Lav | Høy | Filtype og størrelse sjekkes. PDF leses i en egen, begrenset prosess. | Holde pakkene oppdatert. |
| Et kjent hull i en pakke utnyttes | Middels | Høy | Pakker og bilder skannes hver mandag og før nye bilder publiseres. | Noen må følge med på varslene og oppdatere serveren. Databasebildet skannes ikke, og hentes på nytt hver måned. |

## Innsending av MVA

Direkte innsending er ikke bygget. Kolonnen «Krav» er det som må være på plass før bryteren slås på for noen.

| Hva kan gå galt | Konsekvens | Finnes i dag | Krav før innsending |
|---|---|---|---|
| Feil tall sendes inn | Høy | Tallene kommer fra hovedboken og kontrolleres. Levering avvises hvis noe er bokført siden brukeren så tallene. Negative beløp krever forklaring. | Skatteetatens validering må være godkjent. Regnskapsfører må ha sett over MVA-føringene. |
| Meldingen sendes to ganger | Middels | Versjonen hindrer at samme levering lagres to ganger. | Lagre status før og etter hvert steg. Sjekke hos Altinn før nytt forsøk. |
| Appen sier «levert», men meldingen kom ikke frem | Høy | Et svar appen ikke forstår, blir aldri regnet som godkjent. | Vise «levert» først når kvitteringen er mottatt. Ellers vise at det ikke er bekreftet, og hva brukeren skal gjøre. |
| Meldingen sendes for feil foretak | Høy | Foretaket hentes fra innlogget bruker. | Skatteetaten og Altinn avgjør om personen har rett til å levere for foretaket. Feilen må vises tydelig. |
| Tilgangen fra ID-porten kommer på avveie | Høy | Ikke i bruk ennå. | Bare på serveren, bare så lenge innsendingen varer, aldri i logg eller nettleser. Fødselsnummer lagres ikke. Bruke `state`, `nonce` og PKCE. |
| Den private nøkkelen vår kommer på avveie | Høy | Ikke i bruk ennå. | Ligger bare på serveren, aldri i Git eller chat. Egne nøkler for test og produksjon. Ha en oppskrift for å bytte den. |
| Brukeren betaler til feil konto | Høy | Appen viser ikke kontonummer eller KID ennå. | Bare vise det Skatteetaten har svart for akkurat denne meldingen. Aldri regne ut eller gjette. |
| Skatteetaten eller ID-porten er nede | Middels | Brukeren kan levere selv hos Skatteetaten. | Beholde denne veien når direkte innsending kommer. |
| Feil frist vises | Middels | Fristen regnes ut med helg og helligdager. | Når Frister er koblet til: vise Skatteetatens frist, og si fra når den ikke kunne hentes. |

## Før første ekte bruker

- [ ] Backup utenfor serveren, og gjenoppretting prøvd der
- [ ] Egne hemmelige nøkler, lagret i et passordhvelv
- [ ] Varsel ved feil og nedetid prøvd
- [ ] To passkeys på driftskontoen
- [ ] Telefonnummer avtalt med hver bruker
- [ ] Regnskapsfører har sett over MVA-føringer og SAF-T
- [ ] Databehandleravtaler med leverandørene av server, backup, e-post og EHF
- [ ] Fast dag i måneden for oppdatering av serveren
