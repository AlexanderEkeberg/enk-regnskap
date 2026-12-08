/// <reference lib="dom" />

import { execFile } from 'node:child_process'
import { randomInt, randomUUID } from 'node:crypto'
import { promisify } from 'node:util'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'
import { totp } from './totp.js'

const mailpit = process.env.MAILPIT_URL ?? 'http://localhost:8025'

// Nytt demoforetak for hver kjøring, også på en eksisterende lokal testdatabase.
function demoOrgNumber() {
  const weights = [3, 2, 7, 6, 5, 4, 3, 2]
  while (true) {
    const number = '998' + String(randomInt(100_000)).padStart(5, '0')
    const sum = [...number].reduce((total, digit, index) => total + Number(digit) * weights[index], 0)
    const check = (11 - sum % 11) % 11
    if (check < 10) return number + check
  }
}

async function verificationCode(request: APIRequestContext, email: string) {
  let code: string | undefined
  await expect.poll(async () => {
    const response = await request.get(mailpit + '/api/v1/search', { params: { query: 'to:' + email } })
    const { messages } = await response.json() as { messages: { Subject: string }[] | null }
    code = messages?.find(({ Subject }) => Subject.startsWith('Bekreftelseskode: '))
      ?.Subject.match(/[0-9]{6}$/)?.[0]
    return code
  }, { timeout: 20_000 }).toMatch(/^[0-9]{6}$/)
  return code!
}

async function recoveryLink(request: APIRequestContext, email: string, page: string) {
  let link: string | undefined
  await expect.poll(async () => {
    const response = await request.get(mailpit + '/api/v1/search', { params: { query: 'to:' + email } })
    const { messages } = await response.json() as { messages: { ID: string }[] | null }
    for (const { ID } of messages ?? []) {
      const { Text } = await (await request.get(`${mailpit}/api/v1/message/${ID}`)).json() as { Text: string }
      link ??= Text.match(new RegExp(`https://\\S+(/kom-inn-igjen/${page}#[A-Za-z0-9_-]{43})`))?.[1]
    }
    return link
  }, { timeout: 90_000 }).toBeTruthy()
  return link!
}

async function sql(statement: string) {
  await promisify(execFile)('docker', ['compose', '-f', '../infra/docker-compose.yml', 'exec', '-T', 'db', 'sh', '-c',
    `psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "${statement}"`])
}

async function register(page: Page, request: APIRequestContext) {
  const email = `test-${randomUUID()}@example.test`
  const password = `Test-${randomUUID()}`
  await page.goto('/opprett-konto')
  await page.getByLabel('Fullt navn').fill('Testbruker Regnskap')
  await page.getByLabel('E-post').fill(email)
  await page.getByLabel('Passord', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Fortsett' }).click()
  await page.getByLabel('Kode fra e-post').fill(await verificationCode(request, email))
  await page.getByRole('button', { name: 'Bekreft e-post' }).click()
  await expect(page.getByRole('heading', { name: 'Sikre kontoen' })).toBeVisible()
  return { email, password }
}

async function confirmRecoveryCodes(page: Page) {
  const codes = page.getByRole('list', { name: 'Gjenopprettingskoder' }).getByRole('listitem')
  await expect(codes).toHaveCount(10)
  const firstCode = await codes.first().innerText()
  await page.getByRole('button', { name: 'Jeg har lagret kodene' }).click()
  await expect(page.getByRole('heading', { name: 'Ditt foretak' })).toBeVisible()
  return firstCode
}

async function submitPassword(page: Page, email: string, password: string) {
  await page.getByLabel('E-post').fill(email)
  await page.getByLabel('Passord', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Fortsett' }).click()
}

test('registrering, TOTP, feil passord og gjenopprettingskode', async ({ page, request }) => {
  const { email, password } = await register(page, request)
  const setupResponse = page.waitForResponse((response) => response.url().endsWith('/security/totp/setup'))
  await page.getByRole('button', { name: 'Bruk autentiseringsapp' }).click()
  const { secret } = await (await setupResponse).json() as { secret: string }
  const setupStep = Math.floor(Date.now() / 30_000)
  await page.getByLabel('Kode fra autentiseringsapp').fill(totp(secret, setupStep))
  await page.getByRole('button', { name: 'Bekreft oppsett' }).click()
  const recoveryCode = await confirmRecoveryCodes(page)

  await page.getByRole('button', { name: 'Logg ut' }).click()
  await page.getByRole('button', { name: 'Logg inn med passord' }).click()
  await submitPassword(page, email, 'feil-passord')
  await expect(page.getByRole('alert')).toBeVisible()
  await submitPassword(page, email, password)
  await expect(page.getByRole('heading', { name: 'Bekreft innloggingen' })).toBeVisible()
  // En allerede brukt TOTP-kode avvises. Vent til neste tidssteg.
  await expect.poll(() => Math.floor(Date.now() / 30_000), { timeout: 35_000 }).toBeGreaterThan(setupStep)
  await page.getByLabel('Kode fra autentiseringsapp').fill(totp(secret, Math.floor(Date.now() / 30_000)))
  await page.getByRole('button', { name: 'Logg inn', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Logg inn raskere neste gang' })).toBeVisible()
  await page.getByRole('button', { name: 'Ikke nå' }).click()
  await page.getByRole('button', { name: 'Logg ut' }).click()
  await expect(page.getByRole('heading', { name: 'Logg inn', exact: true })).toBeVisible()

  await page.goto('/kom-inn-igjen')
  await submitPassword(page, email, password)
  await page.getByLabel('Gjenopprettingskode').fill(recoveryCode)
  await page.getByRole('button', { name: 'Logg inn', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Ditt foretak' })).toBeVisible()
  await page.getByLabel('Organisasjonsnummer').fill('999000053')
  await page.getByRole('button', { name: 'Finn foretak' }).click()
  await expect(page.getByRole('alert')).toContainText('Bare enkeltpersonforetak')
  await page.getByLabel('Organisasjonsnummer').fill(demoOrgNumber())
  await page.getByRole('button', { name: 'Finn foretak' }).click()
  await expect(page.getByText('Kilde: Demodata for Enhetsregisteret')).toBeVisible()
  await page.getByRole('button', { name: 'Send til godkjenning' }).click()
  await expect(page.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
  expect((await page.request.get('/api/v1/company')).status()).toBe(403)
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
})

test('registrering og innlogging med passkey i Chromium', async ({ page, context, request }) => {
  const cdp = await context.newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: {
      protocol: 'ctap2',
      transport: 'internal',
      hasResidentKey: true,
      hasUserVerification: true,
      isUserVerified: true,
    },
  })

  await register(page, request)
  await page.getByRole('button', { name: 'Lag passkey (anbefalt)' }).click()
  await confirmRecoveryCodes(page)
  await page.getByRole('button', { name: 'Logg ut' }).click()
  await page.getByRole('button', { name: 'Logg inn med passkey' }).click()
  await expect(page.getByRole('heading', { name: 'Ditt foretak' })).toBeVisible()
})

test('bruker på ventesiden kan bytte til drift i samme nettleservindu', async ({ page }) => {
  let signedIn = true
  await page.route('**/api/v1/auth/status', (route) => route.fulfill({
    json: {
      authenticated: signedIn,
      stage: signedIn ? 'FULL' : null,
      locked: false,
      pendingEmailVerification: false,
      ...(signedIn ? { user: { id: 'testbruker', role: 'USER' } } : {}),
    },
  }))
  await page.route('**/api/v1/company/onboarding', (route) => route.fulfill({
    json: { status: 'PENDING', company: { name: 'Eksempel ENK', orgNumber: '999000029' } },
  }))
  await page.route('**/api/v1/auth/csrf', (route) => route.fulfill({ json: {} }))
  await page.route('**/api/v1/auth/logout', (route) => {
    signedIn = false
    return route.fulfill({ status: 204 })
  })

  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
  await page.getByRole('link', { name: 'Bytt til driftskonto' }).click()
  await expect(page).toHaveURL(/\/drift$/)
  await expect(page.getByRole('heading', { name: 'Bytt til driftskonto' })).toBeVisible()
  expect(signedIn).toBe(true)
  await page.getByRole('button', { name: 'Logg ut og fortsett til drift' }).click()
  await expect(page.getByRole('heading', { name: 'Logg inn i drift' })).toBeVisible()
  await expect(page).toHaveURL(/\/drift$/)
  await page.getByRole('button', { name: 'Sett opp driftskonto' }).click()
  await expect(page.getByLabel('Engangskode')).toBeVisible()
})

test('driftskonto godkjenner foretak og styrer tilgang via funksjonsbryter', async ({ page, browser, context, request, baseURL }) => {
  const token = process.env.E2E_OPERATOR_TOKEN
  test.skip(!token, 'Opprett en separat driftskonto for nettlesertesten.')
  test.setTimeout(240_000)

  async function virtualPasskey(p: Page) {
    const cdp = await p.context().newCDPSession(p)
    await cdp.send('WebAuthn.enable')
    const { authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', {
      options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true },
    })
    return { cdp, authenticatorId }
  }

  async function apply(p: Page, org: string) {
    await virtualPasskey(p)
    const { email } = await register(p, request)
    await p.getByRole('button', { name: 'Lag passkey (anbefalt)' }).click()
    await confirmRecoveryCodes(p)
    await p.getByLabel('Organisasjonsnummer').fill(org)
    await p.getByRole('button', { name: 'Finn foretak' }).click()
    await p.getByRole('button', { name: 'Send til godkjenning' }).click()
    await expect(p.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
    return email
  }

  async function recoverAccount(operator: Page, email: string, org: string) {
    const lostContext = await browser.newContext({ baseURL, ignoreHTTPSErrors: true })
    try {
      const lost = await lostContext.newPage()
      await virtualPasskey(lost)
      await lost.goto('/kom-inn-igjen')
      await lost.getByRole('button', { name: 'Jeg har mistet alt' }).click()
      await lost.getByLabel('E-posten du logger inn med').fill(email)
      await lost.getByRole('button', { name: 'Be om hjelp' }).click()
      await expect(lost.getByRole('heading', { name: 'Takk, vi har mottatt forespørselen' })).toBeVisible()

      await operator.reload()
      await operator.getByRole('tab', { name: /Kontoer/ }).click()
      const row = operator.locator(`[data-recovery="${org}"]`)
      await row.getByRole('button', { name: 'Hjelp brukeren' }).click()
      const confirm = operator.getByRole('button', { name: 'Bekreft med din passkey' })
      await expect(confirm).toBeDisabled()
      await operator.getByLabel('Jeg har ringt et nummer jeg kjenner fra før').check()
      await operator.getByLabel('Jeg har bekreftet at det er innehaveren jeg snakker med').check()
      await confirm.click()
      const code = await operator.getByTestId('engangskode').innerText()
      await operator.getByRole('button', { name: 'Jeg har lest opp koden' }).click()
      await expect(row).toContainText('Venter til')

      await lost.goto(await recoveryLink(request, email, 'status'))
      await expect(lost.getByRole('heading', { name: 'Vi venter 24 timer' })).toBeVisible()
      // Ventetiden spoles fram i testdatabasen. Jobben sender lenken innen et minutt.
      await sql(`UPDATE account_recoveries SET confirmed_at = confirmed_at - interval '25 hours', ready_at = ready_at - interval '25 hours' WHERE status = 'WAITING'`)
      await lost.goto(await recoveryLink(request, email, 'ny-innlogging'))
      await lost.getByLabel('Engangskode').fill('AAAA-AAAA')
      await lost.getByRole('button', { name: 'Fortsett' }).click()
      await expect(lost.getByRole('alert')).toContainText('4 forsøk igjen')
      await lost.getByLabel('Engangskode').fill(code)
      await lost.getByRole('button', { name: 'Fortsett' }).click()
      await expect(lost.getByRole('heading', { name: 'Lag ny innlogging' })).toBeVisible()
      expect((await lost.request.get('/api/v1/company')).status()).toBe(403)
      await lost.getByLabel('Nytt passord').fill(`Nytt-${randomUUID()}`)
      await lost.getByRole('button', { name: 'Lag passkey', exact: true }).click()
      await expect(lost.getByRole('list', { name: 'Gjenopprettingskoder' }).getByRole('listitem')).toHaveCount(10)
      await lost.getByLabel('Jeg har lagret kodene et trygt sted').check()
      await lost.getByRole('button', { name: 'Fullfør' }).click()
      await lost.getByRole('button', { name: 'Gå til oversikten' }).click()
      await expect(lost.getByRole('navigation', { name: 'Hovedmeny' })).toBeVisible()

      // Den nye passkeyen virker ved vanlig innlogging, den gamle gjør det ikke
      await lostContext.clearCookies()
      await lost.goto('/logg-inn')
      await lost.getByRole('button', { name: 'Logg inn med passkey' }).click()
      await expect(lost.getByRole('navigation', { name: 'Hovedmeny' })).toBeVisible()
      const old = secondContext.pages()[0]
      await old.goto('/logg-inn')
      await old.getByRole('button', { name: 'Logg inn med passkey' }).click()
      await expect(old.getByRole('alert')).toBeVisible()
      expect((await old.request.get('/api/v1/company')).status()).toBe(401)
    } finally {
      await lostContext.close()
    }
  }

  const ownerOrg = '999000029'
  const secondOrg = demoOrgNumber()
  const secondContext = await browser.newContext({ baseURL, ignoreHTTPSErrors: true })
  const operatorContext = await browser.newContext({ baseURL, ignoreHTTPSErrors: true })
  try {
    const second = await secondContext.newPage()
    await apply(page, ownerOrg)
    const secondEmail = await apply(second, secondOrg)
    expect((await page.request.get('/api/v1/operations')).status()).toBe(403)
    expect((await context.request.get('/api/v1/company/activity')).status()).toBe(403)

    const operator = await operatorContext.newPage()
    const authenticator = await virtualPasskey(operator)
    await operator.goto('/drift')
    await operator.getByRole('button', { name: 'Sett opp driftskonto' }).click()
    await operator.getByLabel('Engangskode').fill(token!)
    await operator.getByRole('button', { name: 'Start oppsett' }).click()
    await expect(operator.getByRole('heading', { name: 'Opprett passkey for drift' })).toBeVisible()
    expect((await operator.request.get('/api/v1/operations')).status()).toBe(403)
    await operator.getByRole('button', { name: 'Opprett passkey', exact: true }).click()
    await expect(operator.getByRole('heading', { name: 'Regnskap · Drift', exact: true })).toBeVisible()
    expect((await operator.request.get('/api/v1/company')).status()).toBe(403)
    expect((await operator.request.get('/api/v1/company/activity')).status()).toBe(403)

    await expect(operator.getByText('Trenger deg nå')).toBeVisible()
    await operator.getByRole('tab', { name: /Kontoer/ }).click()
    for (const org of [ownerOrg, secondOrg]) {
      const applicant = operator.locator(`[data-pending="${org}"]`)
      await expect(applicant).toContainText('ENK i Enhetsregisteret')
      await applicant.getByRole('button', { name: 'Godkjenn' }).click()
      await expect(applicant).toHaveCount(0)
      await expect(operator.locator(`tr[data-org="${org}"]`)).toContainText('Aktiv')
    }

    async function assertActivity(p: Page, enabled: boolean) {
      await p.reload()
      await expect(p.getByRole('navigation', { name: 'Hovedmeny' })).toBeVisible()
      expect((await p.request.get('/api/v1/company/activity')).status()).toBe(enabled ? 200 : 404)
      await expect(p.getByRole('link', { name: 'Aktivitetsoversikt' })).toHaveCount(enabled ? 1 : 0)
    }

    const flagLabels: Record<string, string> = { OFF: 'Av', ONLY_ME: 'Bare meg', SELECTED: 'Utvalgte', ALL: 'Alle' }
    async function switchFlag(state: string) {
      await operator.getByRole('tab', { name: 'Funksjonsbrytere' }).click()
      const flag = operator.getByRole('group', { name: 'Aktivitetsoversikt for foretaket' })
      const saved = operator.waitForResponse((response) => response.url().endsWith('/operations/feature'))
      await flag.getByRole('radio', { name: flagLabels[state], exact: true }).click()
      if (state === 'SELECTED') {
        await flag.getByRole('checkbox', { name: new RegExp(secondOrg.replace(/(\d{3})(\d{3})(\d{3})/, '$1 $2 $3')) }).check()
        await flag.getByRole('button', { name: 'Lagre utvalg' }).click()
      }
      expect((await saved).status()).toBe(204)
      await expect(flag.getByRole('radio', { name: flagLabels[state], exact: true })).toHaveAttribute('aria-checked', 'true')
    }

    for (const [p, width] of [[page, 1440], [second, 820]] as const) {
      await p.setViewportSize({ width, height: width === 820 ? 1180 : 900 })
      await p.reload()
      await expect(p.getByRole('heading', { level: 1 })).toContainText(/^(God (morgen|dag|kveld)|Hei), Testbruker$/)
      await p.getByRole('link', { name: 'Innstillinger' }).click()
      await expect(p.getByRole('heading', { name: 'Innloggingsmetoder' })).toBeVisible()
      await expect(p.getByText('Denne økten')).toBeVisible()
      await p.getByRole('link', { name: 'Foretak', exact: true }).click()
      await expect(p.getByRole('heading', { name: 'Foretaksopplysninger' })).toBeVisible()
      expect(await p.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
      await p.goto('/finnes-ikke')
      await expect(p.getByRole('heading', { name: 'Fant ikke siden' })).toBeVisible()
      await p.getByRole('link', { name: 'Til oversikten' }).click()
      await expect(p.getByRole('navigation', { name: 'Hovedmeny' })).toBeVisible()
    }

    await assertActivity(page, false)
    await assertActivity(second, false)
    await switchFlag('ONLY_ME')
    await assertActivity(page, true)
    await assertActivity(second, false)
    await switchFlag('SELECTED')
    await assertActivity(page, false)
    await assertActivity(second, true)
    await switchFlag('ALL')
    await assertActivity(page, true)
    await assertActivity(second, true)
    await switchFlag('OFF')
    await assertActivity(page, false)
    await assertActivity(second, false)

    await operator.getByRole('tab', { name: 'Sikkerhet' }).click()
    await expect(operator.getByText(/^Godkjente /)).toHaveCount(2)
    await expect(operator.getByText(/^Satt «Aktivitetsoversikt for foretaket» til /)).toHaveCount(4)

    // Vedlikeholdsmodus: brukerne stenges ute, drift kommer fortsatt inn
    await operator.getByRole('tab', { name: 'Server og backup' }).click()
    operator.once('dialog', (dialog) => void dialog.accept())
    await operator.getByRole('switch', { name: 'Vedlikeholdsmodus' }).click()
    await expect(operator.getByRole('switch', { name: 'Vedlikeholdsmodus' })).toHaveAttribute('aria-checked', 'true')
    await page.reload()
    await expect(page.getByRole('heading', { name: 'Vedlikehold pågår' })).toBeVisible()
    expect((await page.request.get('/api/v1/company')).status()).toBe(503)
    await operator.getByRole('switch', { name: 'Vedlikeholdsmodus' }).click()
    await expect(operator.getByRole('switch', { name: 'Vedlikeholdsmodus' })).toHaveAttribute('aria-checked', 'false')
    await operator.getByLabel('Meldingstekst').fill('Oppdatering søndag kl. 22–23.')
    await operator.getByRole('switch', { name: 'Melding til alle brukere' }).click()
    await expect(operator.getByRole('switch', { name: 'Melding til alle brukere' })).toHaveAttribute('aria-checked', 'true')
    await page.reload()
    await expect(page.getByText('Oppdatering søndag kl. 22–23.')).toBeVisible()
    await operator.getByRole('switch', { name: 'Melding til alle brukere' }).click()
    await expect(operator.getByRole('switch', { name: 'Melding til alle brukere' })).toHaveAttribute('aria-checked', 'false')

    // Sperr logger ut og stopper innlogging; opphev gir tilgang igjen
    await operator.getByRole('tab', { name: /Kontoer/ }).click()
    const secondRow = operator.locator(`tr[data-org="${secondOrg}"]`)
    operator.once('dialog', (dialog) => void dialog.accept())
    await secondRow.getByRole('button', { name: 'Sperr' }).click()
    await expect(secondRow).toContainText('Sperret')
    expect((await second.request.get('/api/v1/company')).status()).toBe(401)
    await secondRow.getByRole('button', { name: 'Opphev sperring' }).click()
    await expect(secondRow).not.toContainText('Sperret')

    // Flere kontoer samtidig: logg ut begge overalt med ett klikk
    await second.goto('/logg-inn')
    await second.getByRole('button', { name: 'Logg inn med passkey' }).click()
    await expect(second.getByRole('navigation', { name: 'Hovedmeny' })).toBeVisible()
    await operator.reload()
    await operator.getByRole('tab', { name: /Kontoer/ }).click()
    await operator.locator(`tr[data-org="${ownerOrg}"]`).getByRole('checkbox').check()
    await secondRow.getByRole('checkbox').check()
    const toolbar = operator.getByRole('toolbar', { name: 'Valgte kontoer' })
    await expect(toolbar).toContainText('2 valgt')
    operator.once('dialog', (dialog) => void dialog.accept())
    await toolbar.getByRole('button', { name: /^Logg ut overalt/ }).click()
    await expect(operator.getByRole('status').filter({ hasText: 'Logg ut overalt: 2 av 2 utført' })).toBeVisible()
    expect((await page.request.get('/api/v1/company')).status()).toBe(401)
    expect((await second.request.get('/api/v1/company')).status()).toBe(401)

    await operator.getByRole('tab', { name: 'Sikkerhet' }).click()
    await expect(operator.getByText(/^Sperret /)).toHaveCount(1)
    await expect(operator.getByText(/^Logget ut .* overalt$/)).toHaveCount(2)
    await expect(operator.getByText(/^Slo vedlikeholdsmodus/)).toHaveCount(2)
    await operator.getByRole('radio', { name: 'Brytere', exact: true }).click()
    await expect(operator.getByText(/^Satt «Aktivitetsoversikt for foretaket» til /)).toHaveCount(4)
    await expect(operator.getByText(/^Godkjente /)).toHaveCount(0)
    await operator.getByRole('radio', { name: 'Alle', exact: true }).click()
    await expect(operator.getByText(/^Godkjente /)).toHaveCount(2)

    // Mistet alt: telefon, ventetid, lenke og kode, og ny passkey i en ny nettleser
    await recoverAccount(operator, secondEmail, secondOrg)

    await operator.getByRole('button', { name: 'Logg ut og gå til vanlig innlogging' }).click()
    await expect(operator).toHaveURL(/\/logg-inn$/)
    await authenticator.cdp.send('WebAuthn.setUserVerified', {
      authenticatorId: authenticator.authenticatorId, isUserVerified: false,
    })
    const assertion = operator.waitForResponse((response) => response.url().endsWith('/login/webauthn'), { timeout: 5000 })
      .catch(() => null)
    await operator.getByRole('button', { name: 'Logg inn med passkey' }).click()
    const denied = await assertion
    if (denied) expect(denied.status()).toBe(401)
    expect((await operator.request.get('/api/v1/operations')).status()).toBe(401)
  } finally {
    await operatorContext.close()
    await secondContext.close()
  }
})

test('lokal testbruker kan logge inn og sette opp egen sikkerhet', async ({ page, baseURL }) => {
  test.skip(baseURL !== 'https://localhost' || Boolean(process.env.MAILPIT_URL), 'Kommandoen bruker bare den lokale Docker-stakken.')
  const { stdout } = await promisify(execFile)(process.execPath, ['scripts/demo-account.mjs'])
  const { email, password } = JSON.parse(stdout) as { email: string; password: string }
  await page.goto('/logg-inn')
  await page.getByRole('button', { name: 'Logg inn med passord' }).click()
  await submitPassword(page, email, password)
  await expect(page.getByRole('heading', { name: 'Sikre kontoen' })).toBeVisible()
})


test('systemside ved midlertidig utilgjengelig tjeneste', async ({ page }) => {
  await page.route('**/api/v1/auth/status', (route) => route.fulfill({
    status: 503, json: { code: 'UNAVAILABLE', message: 'Tjenesten er midlertidig utilgjengelig.' },
  }))
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Midlertidig utilgjengelig' })).toBeVisible({ timeout: 15_000 })
  await page.unroute('**/api/v1/auth/status')
  await page.getByRole('button', { name: 'Prøv igjen' }).click()
  await expect(page.getByRole('heading', { name: 'Logg inn' })).toBeVisible()
})

test('systemside viser den samme feilkoden som API-et returnerer', async ({ page }) => {
  const code = '4f1a540f-86c4-4bc7-90b6-4e051fe269ed'
  await page.route('**/api/v1/auth/status', (route) => route.fulfill({
    status: 500, json: { code: 'UNEXPECTED_ERROR', message: 'Noe gikk galt.', errorId: code },
  }))
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Noe gikk galt' })).toBeVisible({ timeout: 15_000 })
  await expect(page.getByText(`Feilkode: ${code}`)).toBeVisible()
})
