/// <reference lib="dom" />

import { execFile } from 'node:child_process'
import { randomInt, randomUUID } from 'node:crypto'
import { mkdirSync, readFileSync } from 'node:fs'
import { promisify } from 'node:util'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'
import { totp } from './totp.js'

/**
 * Gjennomgang av hele systemet for to foretak: alle sider åpnes og fanger opp feil i nettleseren og
 * uventede feilsvar fra API-et, et fullt fakturaløp med EHF og e-post, regnskapet må balansere, og
 * foretak B skal ikke se noe av foretak A. Til slutt utlogging og ny innlogging med passkey.
 */

const mailpit = process.env.MAILPIT_URL ?? 'http://localhost:8025'
const shots = process.env.SYSTEM_SHOTS
const run = promisify(execFile)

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
    code = messages?.find(({ Subject }) => Subject.startsWith('Bekreftelseskode: '))?.Subject.match(/[0-9]{6}$/)?.[0]
    return code
  }, { timeout: 20_000 }).toMatch(/^[0-9]{6}$/)
  return code!
}

async function approve(org: string) {
  const sql = `UPDATE companies SET approval_status = 'APPROVED', vat_registered = true WHERE org_number = '${org}'`
  await run('docker', ['compose', '-f', '../infra/docker-compose.yml', 'exec', '-T', 'db', 'sh', '-c',
    `psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "${sql}"`])
}

/** Samler feil i nettleseren og uventede feilsvar fra API-et */
function watch(page: Page, expected: RegExp[] = []) {
  const problems: string[] = []
  page.on('pageerror', (e) => problems.push(`JS-feil på ${page.url()}: ${e.message}`))
  page.on('console', (m) => {
    if (m.type() === 'error' && !/Failed to load resource/.test(m.text())) problems.push(`console på ${page.url()}: ${m.text()}`)
  })
  page.on('response', (r) => {
    const url = new URL(r.url())
    if (!url.pathname.startsWith('/api/') || r.status() < 400) return
    const line = `${r.request().method()} ${url.pathname} ${r.status()}`
    if (!expected.some((e) => e.test(line))) problems.push(`${line} (på ${page.url()})`)
  })
  return problems
}

async function newOwner(page: Page, request: APIRequestContext, name: string) {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true },
  })
  const email = `system-${randomUUID()}@example.test`
  await page.goto('/opprett-konto')
  await page.getByLabel('Fullt navn').fill(name)
  await page.getByLabel('E-post').fill(email)
  await page.getByLabel('Passord', { exact: true }).fill(`Test-${randomUUID()}`)
  await page.getByRole('button', { name: 'Fortsett' }).click()
  await page.getByLabel('Kode fra e-post').fill(await verificationCode(request, email))
  await page.getByRole('button', { name: 'Bekreft e-post' }).click()
  await page.getByRole('button', { name: 'Lag passkey (anbefalt)' }).click()
  await page.getByRole('button', { name: 'Jeg har lagret kodene' }).click()
  const org = demoOrgNumber()
  await page.getByLabel('Organisasjonsnummer').fill(org)
  await page.getByRole('button', { name: 'Finn foretak' }).click()
  await page.getByRole('button', { name: 'Send til godkjenning' }).click()
  await expect(page.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
  await approve(org)
  await page.reload()
  await expect(page.getByRole('heading', { name: new RegExp(`, ${name.split(' ')[0]}$`) })).toBeVisible()
  return { email, org }
}

const pages = [
  '/', '/fakturaer', '/fakturaer/ny', '/kunder', '/leverandorer', '/tjenester', '/regnskap', '/aktivitet',
  '/faste-fakturaer', '/frister', '/timer', '/bilag', '/kjoring', '/bank', '/arsoppgjor',
  '/innstillinger/konto', '/innstillinger/foretak', '/innstillinger/faktura-og-ehf', '/innstillinger/varsler',
  '/finnes-ikke',
]

async function visitAll(page: Page, tag: string) {
  for (const path of pages) {
    await page.goto(path)
    await page.waitForLoadState('networkidle')
    await expect(page.getByRole('heading').first()).toBeVisible()
    if (shots) await page.screenshot({ path: `${shots}/${tag}${path.replaceAll('/', '_') || '_'}.png`, fullPage: true })
  }
}

test('hele systemet: alle sider, fakturaløp, balanse og skille mellom foretak', async ({ browser, request }) => {
  test.setTimeout(240_000)
  if (shots) mkdirSync(shots, { recursive: true })

  // Foretak A
  const a = await browser.newContext({ viewport: { width: 1280, height: 800 } })
  const page = await a.newPage()
  page.on('dialog', (d) => void d.accept())
  const problems = watch(page, [
    /GET \/api\/v1\/auth\/status 401/,
    /GET \/api\/v1\/company\/onboarding 404/,
    /POST \/api\/v1\/invoices\/[^/]+\/issue 4\d\d/, // forventet avvisning testes under
    /POST \/api\/v1\/customers\/lookup 404/, // nummeret finnes ikke i testregisteret
    /POST \/api\/v1\/security\/passkeys\/[^/]+\/remove 400/, // siste innloggingsmåte kan ikke fjernes
  ])
  const owner = await newOwner(page, request, 'Kari Systemsen')

  // Tomme sider før det finnes data
  await visitAll(page, 'a-tom')

  // Skissesidene er skjult til drift slår dem på, og MVA-snarveien åpner riktig fane
  await page.goto('/')
  const menu = page.getByRole('navigation', { name: 'Hovedmeny' })
  await expect(menu.getByRole('link', { name: 'Regnskap', exact: true })).toBeVisible()
  for (const name of ['Faste fakturaer', 'Timer og kalender', 'Kjøring', 'Årsoppgjør']) {
    await expect(menu.getByRole('link', { name })).toHaveCount(0)
  }
  await menu.getByRole('link', { name: 'MVA-oversikt' }).click()
  await expect(page.getByRole('navigation', { name: /^Terminer i \d{4}$/ })).toBeVisible()

  // Passordet kan byttes under Innstillinger
  await page.goto('/innstillinger/konto')
  await page.getByRole('button', { name: 'Bytt passord' }).click()
  const change = page.getByRole('form', { name: 'Bytt passord' })
  const newPassword = `nytt-passord-${randomUUID()}`
  await change.getByLabel('Nytt passord', { exact: true }).fill(newPassword)
  await change.getByLabel('Gjenta nytt passord').fill(`${newPassword}-feil`)
  await change.getByRole('button', { name: 'Bytt passord' }).click()
  await expect(change.getByRole('alert')).toHaveText('Passordene er ikke like.')
  if (shots) await page.screenshot({ path: `${shots}/bytt-passord.png`, fullPage: true })
  await change.getByLabel('Gjenta nytt passord').fill(newPassword)
  await change.getByRole('button', { name: 'Bytt passord' }).click()
  await expect(page.getByText('Passordet er byttet. Alle andre enheter er logget ut.')).toBeVisible()

  // Oppsett, kunder og tjeneste
  await page.goto('/innstillinger/faktura-og-ehf')
  await page.getByLabel('Adresse').fill('Storgata 1')
  await page.getByLabel('Postnr.').fill('1440')
  await page.getByLabel('Sted').fill('Drøbak')
  await page.getByLabel('Kontonummer for innbetaling').fill('1234.56.78903')
  await page.getByRole('button', { name: 'Lagre' }).click()
  await expect(page.getByText('Lagret.', { exact: true })).toBeVisible()

  const customerEmail = `kunde-${randomUUID()}@example.test`
  await page.goto('/kunder')
  await page.getByRole('button', { name: 'Legg til din første kunde' }).click()
  let form = page.getByRole('form', { name: 'Ny kunde' })
  await form.getByLabel('Navn').fill('Treningsglade Ola')
  await form.getByLabel('E-post for faktura').fill(customerEmail)
  await form.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('heading', { name: 'Treningsglade Ola' })).toBeVisible()

  await page.goto('/kunder')
  await page.getByRole('button', { name: '+ Ny kunde' }).click()
  form = page.getByRole('form', { name: 'Ny kunde' })
  await form.getByLabel('Organisasjonsnummer').fill('964 948 798')
  await expect(form.getByText(/^Vi fant ikke nummeret/)).toBeVisible()
  await form.getByLabel('Navn').fill('Frogn kommune')
  await form.getByRole('button', { name: /^Flere valg/ }).click()
  await form.getByLabel('Leveringsmåte').selectOption('EHF')
  await form.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('heading', { name: 'Frogn kommune' })).toBeVisible()

  await page.goto('/tjenester')
  await page.getByLabel('Navn').fill('Personlig trening')
  await page.getByLabel('Pris eks. MVA').fill('620')
  await page.getByLabel('MVA', { exact: true }).selectOption('3')
  await page.getByRole('button', { name: 'Lagre' }).click()
  await expect(page.getByRole('cell', { name: 'Personlig trening', exact: true })).toBeVisible()

  // E-postfaktura: 2 timer à 620 + 25 % = 1 550
  await page.goto('/fakturaer/ny')
  await page.getByLabel('Kunde', { exact: true }).selectOption({ label: 'Treningsglade Ola' })
  await expect(page.locator('#tjenester option')).not.toHaveCount(0) // prisen hentes fra listen
  await page.getByLabel('Beskrivelse linje 1').fill('Personlig trening')
  await page.getByLabel('Antall linje 1').fill('2')
  await expect(page.getByText('kr 1 550,00').first()).toBeVisible()
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('heading', { name: /^Faktura \d{4}-001$/ })).toBeVisible()
  const emailInvoice = page.url()

  // EHF-faktura uten kjøperreferanse avvises, og går gjennom med den. Blandet MVA: 25 % og unntatt.
  await page.goto('/fakturaer/ny')
  await page.getByLabel('Kunde', { exact: true }).selectOption({ label: 'Frogn kommune' })
  await expect(page.locator('#tjenester option')).not.toHaveCount(0) // prisen hentes fra listen
  await page.getByLabel('Beskrivelse linje 1').fill('Personlig trening')
  await page.getByLabel('Antall linje 1').fill('4')
  await page.getByRole('button', { name: '⊕ Ny linje' }).click()
  await page.getByLabel('Beskrivelse linje 2').fill('Seniortrim')
  await page.getByLabel('Antall linje 2').fill('6')
  await page.getByLabel('Pris linje 2').fill('900')
  await page.getByLabel('MVA linje 2').selectOption('6')
  await expect(page.getByText('kr 8 500,00').first()).toBeVisible() // 2 480 + 620 MVA + 5 400
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('alert')).toContainText(/kjøperreferanse/i)
  await page.getByLabel(/Kjøperreferanse/).fill('Ressurs 4711')
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('heading', { name: /^Faktura \d{4}-002$/ })).toBeVisible()
  const ehfInvoice = page.url()
  await expect.poll(async () => { await page.reload(); await page.getByRole('heading', { name: /^Faktura \d{4}-002$/ }).waitFor(); return page.getByText(/EHF sendt/).count() },
    { timeout: 30_000 }).toBeGreaterThan(0)
  const ehf = await page.request.get(ehfInvoice.replace('/fakturaer/', '/api/v1/invoices/') + '/ehf')
  expect(ehf.status()).toBe(200)
  expect(await ehf.text()).toContain('<cbc:BuyerReference>Ressurs 4711</cbc:BuyerReference>')

  // E-postfakturaen kommer frem med PDF
  await expect.poll(async () => {
    const response = await request.get(mailpit + '/api/v1/search', { params: { query: 'to:' + customerEmail } })
    const { messages } = await response.json() as { messages: { Attachments: number }[] | null }
    return messages?.[0]?.Attachments
  }, { timeout: 30_000 }).toBe(1)

  // Delvis kreditnota på e-postfakturaen
  await page.goto(emailInvoice)
  await page.getByRole('button', { name: 'Lag kreditnota' }).click()
  await page.getByLabel('Årsak (vises for kunden)').fill('Én time for mye')
  const quantity = page.getByLabel(/Antall.*linje 1|Krediter antall/i)
  if (await quantity.count()) await quantity.first().fill('1')
  await page.getByRole('button', { name: 'Utsted kreditnota' }).click()
  await expect(page.getByRole('heading', { name: /^Kreditnota K\d{4}-001$/ })).toBeVisible()

  // Regnskapet balanserer: saldobalansen summerer til null
  // SAF-T lastes ned fra Regnskap-siden, med bare dette foretakets tall
  await page.goto('/regnskap')
  // Er det for lenge siden brukeren bekreftet, må det gjøres på nytt før filen lastes ned
  await page.route('**/accounting/saft.xml*', (route) => route.fulfill({ status: 403, json: { code: 'STEP_UP_REQUIRED', message: 'Bekreft at det er deg før du fortsetter.' } }), { times: 1 })
  await page.getByRole('button', { name: 'Eksporter SAF-T' }).click()
  const confirm = page.getByRole('dialog', { name: 'Er det deg?' })
  await expect(confirm).toBeVisible()
  if (shots) await page.screenshot({ path: `${shots}/bekreft-eksport.png` })
  const [saftFile] = await Promise.all([page.waitForEvent('download'), confirm.getByRole('button', { name: 'Bekreft med passkey' }).click()])
  await expect(confirm).toHaveCount(0)
  expect(saftFile.suggestedFilename()).toMatch(new RegExp(`^SAF-T Financial_${owner.org}_\\d{14}\\.xml$`))
  const saft = readFileSync(await saftFile.path(), 'utf8')
  expect(saft).toContain('urn:StandardAuditFile-Taxation-Financial:NO')
  expect(saft.match(/<TotalDebit>(.*?)</)?.[1]).toBe(saft.match(/<TotalCredit>(.*?)</)?.[1])
  if (process.env.SAFT_OUT) await saftFile.saveAs(process.env.SAFT_OUT)
  if (shots) await page.screenshot({ path: `${shots}/regnskap-saft.png` })

  // Nytt kontonummer krever også bekreftelse, og lagres først etterpå
  await page.goto('/innstillinger/faktura-og-ehf')
  await page.getByLabel('Kontonummer for innbetaling').fill('8601.11.17947')
  await page.route('**/invoices/settings', (route) => route.fulfill({ status: 403, json: { code: 'STEP_UP_REQUIRED', message: 'Bekreft at det er deg før du fortsetter.' } }), { times: 1 })
  await page.getByRole('button', { name: 'Lagre', exact: true }).click()
  await expect(confirm).toBeVisible()
  if (shots) await page.screenshot({ path: `${shots}/bekreft-konto.png` })
  await confirm.getByRole('button', { name: 'Bekreft med passkey' }).click()
  await expect(page.getByText('Lagret.')).toBeVisible()
  await expect(confirm).toHaveCount(0)

  const trial = await page.request.get('/api/v1/accounting/trial-balance')
  expect(trial.status()).toBe(200)
  const body = await trial.json() as { accounts?: { balance: string }[]; rows?: { balance: string }[] }
  const rows = body.accounts ?? body.rows ?? []
  expect(rows.length).toBeGreaterThan(0)
  expect(rows.reduce((sum, r) => sum + Math.round(Number(r.balance) * 100), 0)).toBe(0)

  // Oversikten viser de ekte tallene: 2 480 (25 %) + 5 400 (unntatt). E-postfakturaen er kreditert.
  await page.goto('/')
  await expect(page.getByRole('region', { name: 'Nøkkeltall' })).toContainText('kr 7 880')
  await expect(page.getByText('Eksempeldata')).toHaveCount(0)
  // Hold over inneværende måned i grafen: tallene vises, de andre månedene dempes
  const month = new Date().toLocaleDateString('nb-NO', { month: 'long', timeZone: 'Europe/Oslo' })
  await page.getByRole('button', { name: new RegExp(`^${month}: inntekter`, 'i') }).hover()
  await expect(page.getByRole('status').filter({ hasText: 'Resultat' })).toContainText('kr 7 880')
  if (shots) await page.screenshot({ path: `${shots}/a-graf-hover.png` })
  for (const link of ['Fakturaer', 'Kunder', 'Mine tjenester', 'Regnskap']) {
    await expect(page.getByRole('navigation', { name: 'Hovedmeny' }).getByRole('link', { name: link, exact: true })).toBeVisible()
  }

  // Ny faktura: hele linjen får plass uten å rulle sidelengs, også på iPad
  await page.goto('/fakturaer/ny')
  await page.getByLabel('Beskrivelse linje 1').fill('Seniortrim tirsdag og torsdag i november, inkludert leie av sal og utstyr')
  await page.getByLabel('Pris linje 1').fill('12500')
  await page.getByRole('button', { name: 'Ny linje' }).click()
  for (const width of [820, 1180, 1440]) {
    await page.setViewportSize({ width, height: 1180 })
    const description = page.getByLabel('Beskrivelse linje 1')
    // Hele teksten kan leses: for lang tekst fortsetter på linjen under, som i PDF-en
    const whole = description.locator('xpath=following-sibling::span')
    await expect(whole).toBeVisible()
    await expect(whole).toHaveText(await description.inputValue())
    expect(await whole.evaluate((el) => el.scrollWidth <= el.clientWidth && el.scrollHeight <= el.clientHeight), `beskrivelse ved ${width}`).toBe(true)
    await expect(page.getByRole('button', { name: 'Fjern linje 1' })).toBeInViewport({ ratio: 1 })
    if (shots) await page.screenshot({ path: `${shots}/ny-faktura-${width}.png`, fullPage: true })
  }

  // Alle sider med data, i laptop- og iPad-bredde
  await visitAll(page, 'a-data')
  await page.setViewportSize({ width: 820, height: 1180 })
  await visitAll(page, 'a-ipad')
  await page.setViewportSize({ width: 1280, height: 800 })

  // Foretak B ser ingenting av A
  const b = await browser.newContext()
  const other = await b.newPage()
  const otherProblems = watch(other, [
    /GET \/api\/v1\/auth\/status 401/,
    /GET \/api\/v1\/company\/onboarding 404/,
    /GET \/api\/v1\/invoices\/[^/]+(\/(pdf|ehf))? 404/,
  ])
  await newOwner(other, request, 'Per Annensen')
  for (const url of [emailInvoice, ehfInvoice]) {
    const id = url.split('/').pop()
    expect((await other.request.get(`/api/v1/invoices/${id}`)).status()).toBe(404)
    expect((await other.request.get(`/api/v1/invoices/${id}/pdf`)).status()).toBe(404)
    expect((await other.request.get(`/api/v1/invoices/${id}/ehf`)).status()).toBe(404)
    await other.goto(new URL(url).pathname)
    await expect(other.getByText(/finnes ikke|fant ikke|ikke funnet/i).first()).toBeVisible()
  }
  for (const api of ['/api/v1/invoices', '/api/v1/customers', '/api/v1/services']) {
    const list = await (await other.request.get(api)).json() as unknown[] | { items: unknown[] }
    expect(Array.isArray(list) ? list : list.items).toHaveLength(0)
  }

  // Utlogging og ny innlogging med passkey
  await page.goto('/')
  await page.getByRole('button', { name: /Logg ut/ }).first().click()
  await expect(page).toHaveURL(/logg-inn/)
  await page.getByRole('button', { name: /Logg inn med passkey/ }).click()
  await expect(page.getByRole('heading', { name: /, Kari$/ })).toBeVisible()

  // Mistet enhet: eneste innloggingsmåte kan ikke fjernes. Med autentiseringsapp på plass går det.
  await page.goto('/innstillinger/konto')
  const passkeyList = page.getByRole('list', { name: 'Passkeys' })
  const removeBox = page.getByRole('region', { name: 'Fjern passkey' })
  await passkeyList.getByRole('button', { name: /^Fjern/ }).click()
  await removeBox.getByRole('button', { name: 'Fjern passkey' }).click()
  await expect(page.getByText('Dette er den eneste innloggingsmåten din.')).toBeVisible()
  await removeBox.getByRole('button', { name: 'Avbryt' }).click()

  const setup = page.waitForResponse((r) => r.url().endsWith('/security/totp/setup'))
  await page.getByRole('button', { name: 'Sett opp autentiseringsapp' }).click()
  const { secret } = await (await setup).json() as { secret: string }
  const totpForm = page.getByRole('form', { name: 'Sett opp autentiseringsapp' })
  await expect(totpForm.getByRole('img', { name: 'QR-kode for autentiseringsappen' })).toBeVisible()
  if (shots) await page.screenshot({ path: `${shots}/mistet-enhet.png`, fullPage: true })
  await totpForm.getByLabel('Kode fra den nye appen').fill(totp(secret, Math.floor(Date.now() / 30_000)))
  await totpForm.getByRole('button', { name: 'Bekreft appen' }).click()
  await expect(page.getByText('Autentiseringsappen er satt opp.')).toBeVisible()

  await passkeyList.getByRole('button', { name: /^Fjern/ }).click()
  await removeBox.getByRole('button', { name: 'Fjern passkey' }).click()
  await expect(page.getByText('Passkeyen er fjernet. Alle andre enheter er logget ut.')).toBeVisible()
  await expect(passkeyList).toHaveCount(0)

  expect(owner.org).toMatch(/^998/)
  // Bare de to avvisningene testen selv laget for å vise bekreftelsen
  expect([...problems, ...otherProblems].map((p) => p.split(' (på')[0])).toEqual([
    'GET /api/v1/accounting/saft.xml 403', 'PUT /api/v1/invoices/settings 403',
  ])
  await a.close()
  await b.close()
})
