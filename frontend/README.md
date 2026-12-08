# Frontend

React, TypeScript, Vite og Tailwind.

```sh
npm ci
npm run dev      # http://localhost:5173, /api går til :8080
npm run lint
npm run build
```

## Nettlesertester

Start den lokale Docker-stakken fra prosjektroten. Kjør så fra `frontend/`:

```sh
npx playwright install chromium
npm run test:e2e
```

Testene bruker `https://localhost` og Mailpit på `http://localhost:8025`.
`PLAYWRIGHT_BASE_URL` og `MAILPIT_URL` kan peke på en annen lokal teststakk.

## Prøv innlogging med en lokal testbruker

Med den lokale Docker-stakken i gang, kjør `npm run demo:account` fra `frontend/`.
Kommandoen registrerer en ny testkonto, leser e-postkoden fra lokal Mailpit og
viser e-post og et tilfeldig passord. Den bruker kun localhost. Logg inn med
passord på `https://localhost` og velg din egen passkey eller autentiseringsapp.

For å se oversikten, velg et ledig ENK fra [demoregisteret](../docs/demo-verdier.md)
og godkjenn det fra `/drift` med oppsettet i [databasedokumentasjonen](../docs/database.md).
