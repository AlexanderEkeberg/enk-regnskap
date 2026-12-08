/// <reference lib="dom" />

import { execFile } from 'node:child_process'
import { randomInt, randomUUID } from 'node:crypto'
import { writeFileSync } from 'node:fs'
import { promisify } from 'node:util'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'
import { scannedInvoice } from './ocr-fixture.js'

/**
 * Hele løpet for en ny bruker: registrering med passkey, foretak, godkjenning, fakturaoppsett, kunde, tjeneste,
 * faktura med MVA, PDF, e-post med PDF, kreditnota og regnskapet. Godkjenningen gjøres direkte i
 * testdatabasen (driftssiden er testet i auth.spec.ts).
 */

const mailpit = process.env.MAILPIT_URL ?? 'http://localhost:8025'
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

/** Godkjenner foretaket og registrerer det i MVA-registeret i testdatabasen */
async function approve(org: string) {
  const sql = `UPDATE companies SET approval_status = 'APPROVED', vat_registered = true WHERE org_number = '${org}'`
  await run('docker', ['compose', '-f', '../infra/docker-compose.yml', 'exec', '-T', 'db', 'sh', '-c',
    `psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "${sql}"`])
}

async function newOwner(page: Page, request: APIRequestContext) {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true },
  })
  const email = `faktura-${randomUUID()}@example.test`
  await page.goto('/opprett-konto')
  await page.getByLabel('Fullt navn').fill('Kari Fakturasen')
  await page.getByLabel('E-post').fill(email)
  await page.getByLabel('Passord', { exact: true }).fill(`Test-${randomUUID()}`)
  await page.getByRole('button', { name: 'Fortsett' }).click()
  await page.getByLabel('Kode fra e-post').fill(await verificationCode(request, email))
  await page.getByRole('button', { name: 'Bekreft e-post' }).click()
  await page.getByRole('button', { name: 'Lag passkey (anbefalt)' }).click()
  await expect(page.getByRole('list', { name: 'Gjenopprettingskoder' }).getByRole('listitem')).toHaveCount(10)
  await page.getByRole('button', { name: 'Jeg har lagret kodene' }).click()
  const org = demoOrgNumber()
  await page.getByLabel('Organisasjonsnummer').fill(org)
  await page.getByRole('button', { name: 'Finn foretak' }).click()
  await page.getByRole('button', { name: 'Send til godkjenning' }).click()
  await expect(page.getByRole('heading', { name: 'Venter på godkjenning' })).toBeVisible()
  await approve(org)
  await page.reload()
  await expect(page.getByRole('heading', { name: /, Kari$/ })).toBeVisible()
}

test('fra ny bruker til utstedt faktura, PDF på e-post, kreditnota og regnskap', async ({ page, request }) => {
  test.setTimeout(120_000)
  page.on('dialog', (dialog) => void dialog.accept())
  await newOwner(page, request)
  await page.getByRole('button', { name: 'Start oppsett', exact: true }).click()
  const guide = page.getByRole('complementary', { name: 'Oppsettsguide' })
  await expect(guide.getByText('Steg 1 av 3')).toBeVisible()
  await guide.getByRole('button', { name: 'Neste' }).click()
  await expect(guide.getByText('Steg 2 av 3')).toBeVisible()
  await guide.getByRole('button', { name: 'Fortsett senere', exact: true }).click()
  await page.reload()
  await expect(guide).toHaveCount(0)
  await page.goto('/')
  await page.getByRole('button', { name: 'Fortsett oppsett' }).click()
  await expect(guide.getByText('Steg 2 av 3')).toBeVisible()
  await guide.getByRole('button', { name: 'Neste' }).click()
  await expect(page.getByRole('heading', { name: 'E-post', exact: true })).toBeVisible()
  await expect(page.getByRole('radio', { name: /Zoho Mail/ })).toBeVisible()
  await guide.getByRole('button', { name: 'Ferdig' }).click()
  await expect(guide).toHaveCount(0)
  await expect(page).toHaveURL('/')

  const year = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).slice(0, 4)

  await page.getByRole('link', { name: 'Leverandører' }).click()
  await page.getByRole('button', { name: 'Legg til din første leverandør' }).click()
  const supplier = page.getByRole('form', { name: 'Ny leverandør' })
  await supplier.getByLabel('Organisasjonsnummer').fill('999000029')
  await expect(supplier.getByText('Funnet i Enhetsregisteret. Navn og adresse er fylt ut.')).toBeVisible()
  await expect(supplier.getByLabel('Adresse')).toHaveValue('Eksempelveien 1')
  await expect(supplier.getByLabel('Navn', { exact: true })).toHaveValue('Eksempel ENK')
  await supplier.getByRole('button', { name: 'Lagre leverandør' }).click()
  await expect(page.getByRole('heading', { name: 'Eksempel ENK' })).toBeVisible()

  // Fakturaoppsett
  await page.getByRole('link', { name: 'Innstillinger' }).click()
  await page.getByRole('link', { name: 'Faktura og EHF' }).click()
  await page.getByLabel('Adresse').fill('Storgata 1')
  await page.getByLabel('Postnr.').fill('1440')
  await page.getByLabel('Sted').fill('Drøbak')
  await page.getByLabel('Kontonummer for innbetaling').fill('1234.56.78903')
  await page.getByRole('button', { name: 'Lilla' }).click()
  await page.getByRole('button', { name: 'Lagre', exact: true }).click()
  await expect(page.getByText('Lagret.', { exact: true })).toBeVisible()

  const logo = await page.evaluate(() => {
    const canvas = document.createElement('canvas')
    canvas.width = 80
    canvas.height = 40
    const ctx = canvas.getContext('2d')!
    ctx.fillStyle = '#7C3AED'
    ctx.fillRect(0, 0, canvas.width, canvas.height)
    return canvas.toDataURL('image/png').split(',')[1]!
  })
  const file = { name: 'logo.png', mimeType: 'image/png', buffer: Buffer.from(logo, 'base64') }
  await expect(page.getByLabel('Last opp logo')).toBeEnabled()
  await page.getByLabel('Last opp logo').setInputFiles(file)
  try {
    await expect(page.getByAltText('Lagret fakturalogo')).toBeVisible()
  } catch (e) {
    throw new Error(`Logo vises ikke. Varsler: ${(await page.getByRole('alert').allTextContents()).join(' | ')}\n${await page.locator('main').ariaSnapshot()}`, { cause: e })
  }
  await expect.poll(() => page.getByAltText('Lagret fakturalogo').evaluate((img) => (img as HTMLImageElement).naturalWidth))
    .toBe(80)

  const previewLink = page.getByRole('link', { name: 'Åpne PDF i ny fane' })
  await expect(previewLink).toHaveAttribute('target', '_blank')
  const preview = await page.request.get((await previewLink.getAttribute('href'))!)
  expect(preview.ok()).toBeTruthy()
  expect(preview.headers()['content-type']).toContain('application/pdf')
  expect((await preview.body()).subarray(0, 5).toString()).toBe('%PDF-')

  await page.reload()
  await expect(page.getByAltText('Lagret fakturalogo')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Lilla' })).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', { name: 'Fjern logo' }).click()
  await expect(page.getByAltText('Lagret fakturalogo')).toHaveCount(0)
  await page.getByLabel('Last opp logo').setInputFiles(file)
  await expect(page.getByAltText('Lagret fakturalogo')).toBeVisible()

  // Kunde som får faktura på e-post
  const customerEmail = `kunde-${randomUUID()}@example.test`
  await page.getByRole('link', { name: 'Kunder' }).click()
  await page.getByRole('button', { name: 'Legg til din første kunde' }).click()
  const form = page.getByRole('form', { name: 'Ny kunde' })
  await form.getByLabel('Organisasjonsnummer').fill('964 948 798')
  await expect(form.getByText(/^Vi fant ikke nummeret/)).toBeVisible()
  await form.getByLabel('Navn').fill('Frogn kommune')
  await form.getByRole('button', { name: /^Flere valg/ }).click()
  await form.getByLabel('E-post for faktura').fill(customerEmail)
  await form.getByLabel('Leveringsmåte').selectOption('EMAIL')
  await form.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('heading', { name: 'Frogn kommune' })).toBeVisible()

  // Tjeneste med 25 % MVA
  await page.getByRole('link', { name: 'Mine tjenester' }).click()
  await page.getByLabel('Navn').fill('Personlig trening')
  await page.getByLabel('Pris eks. MVA').fill('620')
  await page.getByLabel('MVA', { exact: true }).selectOption('3')
  await page.getByRole('button', { name: 'Lagre' }).click()
  await expect(page.getByRole('cell', { name: 'Personlig trening', exact: true })).toBeVisible()

  // Faktura: 8 timer à 620 + 25 % = 6 200
  await page.getByRole('link', { name: 'Fakturaer' }).first().click()
  await page.getByRole('link', { name: '+ Ny faktura' }).click()
  await page.getByLabel('Kunde', { exact: true }).selectOption({ label: 'Frogn kommune' })
  await page.getByLabel('Beskrivelse linje 1').fill('Personlig trening')
  await page.getByLabel('Antall linje 1').fill('8')
  await expect(page.getByText('kr 6 200,00').first()).toBeVisible()
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('heading', { name: `Faktura ${year}-001` })).toBeVisible()
  const invoiceUrl = page.url()

  const pdf = await page.request.get(invoiceUrl.replace('/fakturaer/', '/api/v1/invoices/') + '/pdf')
  expect(pdf.status()).toBe(200)
  expect(pdf.headers()['content-type']).toBe('application/pdf')
  expect((await pdf.body()).subarray(0, 5).toString()).toBe('%PDF-')

  // Outbox-jobben sender fakturaen med PDF til kunden
  await expect.poll(async () => {
    const response = await request.get(mailpit + '/api/v1/search', { params: { query: 'to:' + customerEmail } })
    const { messages } = await response.json() as { messages: { Subject: string; Attachments: number }[] | null }
    return messages?.map((m) => `${m.Subject} (${m.Attachments})`)
  }, { timeout: 30_000 }).toEqual([`Faktura ${year}-001 fra Demoforetak ENK (1)`])
  await page.reload()
  await expect(page.getByText('E-post sendt', { exact: true })).toBeVisible()

  // Marker som betalt, og angre
  await page.getByRole('button', { name: 'Marker som betalt' }).click()
  await page.getByRole('button', { name: 'Lagre som betalt' }).click()
  await expect(page.getByText(/^Betalt \d{2}\.\d{2}\.\d{4}$/)).toBeVisible()
  await expect(page.getByText('Betalt', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Angre betalt' }).click()
  await expect(page.getByRole('button', { name: 'Marker som betalt' })).toBeVisible()

  // Kreditnota for hele fakturaen
  await page.getByRole('button', { name: 'Lag kreditnota' }).click()
  await page.getByLabel('Årsak (vises for kunden)').fill('Feil måned')
  await page.getByRole('button', { name: 'Utsted kreditnota' }).click()
  await expect(page.getByRole('heading', { name: `Kreditnota K${year}-001` })).toBeVisible()

  // Regnskapet: salg og kreditnota nuller hverandre
  await page.getByRole('link', { name: 'Regnskap' }).first().click()
  await expect(page.getByText('Resultat hittil i år')).toBeVisible()
  await page.getByRole('button', { name: 'Hovedbok' }).or(page.getByRole('tab', { name: 'Hovedbok' })).first().click()
  await expect(page.getByText(`Faktura ${year}-001 Frogn kommune`).first()).toBeVisible()
  await expect(page.getByText(`Kreditnota K${year}-001 til faktura ${year}-001 Frogn kommune`).first()).toBeVisible()

  await page.getByRole('link', { name: 'Bilag og kjøp' }).click()
  await page.getByLabel('Last opp bilag').setInputFiles({ ...file, name: 'kvittering.png' })
  await expect(page.getByRole('img', { name: 'Opplastet bilag' })).toBeVisible()
  const review = page.getByRole('form', { name: 'Gjennomgå bilag' })
  await expect(review).toBeVisible()
  await review.getByRole('combobox', { name: 'Leverandør', exact: true }).selectOption({ label: 'Eksempel ENK · 999 000 029' })
  await review.getByLabel('Fakturanummer', { exact: true }).fill('KV-101')
  await review.getByLabel('Fakturadato', { exact: true }).fill(new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date()))
  await review.getByLabel('Sum inkludert mva. (kr)', { exact: true }).fill('125,00')
  await review.getByLabel('Kostnadskonto', { exact: true }).selectOption('6800')
  await review.getByLabel('Beløp inkl. mva. (kr)', { exact: true }).fill('125,00')
  await review.getByLabel('Mva-kode', { exact: true }).selectOption('25')
  await review.getByLabel('Mva-beløp (kr)', { exact: true }).fill('25,00')
  await review.getByRole('button', { name: 'Lagre utkast' }).click()
  await expect(page.getByText('Utkastet er lagret.')).toBeVisible()
  await page.reload()
  await expect(review.getByLabel('Fakturanummer', { exact: true })).toHaveValue('KV-101')
  await review.getByRole('button', { name: 'Bokfør bilag' }).click()
  await expect(page.getByRole('heading', { name: /^Bilag \d{4}-\d+$/ })).toBeVisible()
  await page.getByRole('button', { name: 'Marker som betalt' }).click()
  await page.getByRole('button', { name: 'Bokfør betaling' }).click()
  await expect(page.getByText('Betalingsdato', { exact: true })).toBeVisible()
  await page.getByRole('link', { name: 'Åpne hovedbok' }).click()
  await page.getByRole('button', { name: 'Hovedbok' }).or(page.getByRole('tab', { name: 'Hovedbok' })).first().click()
  await expect(page.getByText('Betaling av bilag Eksempel ENK · KV-101').first()).toBeVisible()
  const thisMonth = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).slice(5, 7)
  await page.getByLabel('Måned').selectOption(thisMonth === '01' ? '02' : '01')
  await expect(page.getByText('som passer valgene')).toBeVisible()
  await page.getByLabel('Måned').selectOption(thisMonth)
  await expect(page.getByText('Betaling av bilag Eksempel ENK · KV-101').first()).toBeVisible()

  await page.getByRole('link', { name: 'Bilag og kjøp' }).click()
  const invoiceXml = `<ubl:Invoice xmlns:ubl="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
      xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
      xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
      <cbc:ID>XML-102</cbc:ID><cbc:DocumentCurrencyCode>NOK</cbc:DocumentCurrencyCode>
      <cac:AccountingSupplierParty><cac:Party><cbc:EndpointID schemeID="0192">999000053</cbc:EndpointID></cac:Party></cac:AccountingSupplierParty>
      <cac:TaxTotal><cbc:TaxAmount currencyID="NOK">25.00</cbc:TaxAmount></cac:TaxTotal>
      <cac:LegalMonetaryTotal><cbc:TaxExclusiveAmount currencyID="NOK">100.00</cbc:TaxExclusiveAmount>
        <cbc:TaxInclusiveAmount currencyID="NOK">125.00</cbc:TaxInclusiveAmount>
        <cbc:PayableAmount currencyID="NOK">125.00</cbc:PayableAmount></cac:LegalMonetaryTotal>
      <cac:InvoiceLine><cbc:LineExtensionAmount currencyID="NOK">100.00</cbc:LineExtensionAmount>
        <cac:Item><cbc:Name>Papir</cbc:Name><cac:ClassifiedTaxCategory><cbc:ID>S</cbc:ID><cbc:Percent>25</cbc:Percent>
        </cac:ClassifiedTaxCategory></cac:Item></cac:InvoiceLine>
    </ubl:Invoice>`
  await page.getByLabel('Last opp bilag').setInputFiles({
    name: 'faktura.xml', mimeType: 'application/xml', buffer: Buffer.from(invoiceXml),
  })
  // Et nytt bilag leses av med en gang, og tomme felt fylles inn
  await expect(page.getByText('EHF – lest felt for felt', { exact: true })).toBeVisible()
  await expect(review.getByLabel('Fakturanummer')).toHaveValue('XML-102')
  await expect(review.getByText('Lest sikkert').first()).toBeVisible()
  await review.getByRole('button', { name: 'Legg til fra Enhetsregisteret' }).click()
  await expect(review.getByRole('combobox', { name: 'Leverandør', exact: true }).locator('option:checked'))
    .toHaveText('Eksempel AS · 999 000 053')
  await expect(review.getByLabel('Sum inkludert mva. (kr)')).toHaveValue('125.00')
  await expect(review.getByLabel('Beskrivelse')).toHaveValue('Papir')
  await expect(review.getByLabel('Kostnadskonto')).toHaveValue('')
  // Betalt en annen dag enn fakturadatoen: kjøpet og betalingen bokføres hver for seg
  const day = (offset: number) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date(Date.now() - offset * 86_400_000))
  await review.getByLabel('Fakturadato', { exact: true }).fill(day(2))
  await review.getByLabel('Kostnadskonto').selectOption('6800')
  await review.getByRole('radio', { name: /Allerede betalt/ }).click()
  await review.getByLabel('Betalingsdato').fill(day(0))
  await expect(review.getByText(/føres som eget bilag/)).toBeVisible()
  await review.getByRole('button', { name: 'Bokfør bilag' }).click()
  await expect(page.getByRole('heading', { name: /^Bilag \d{4}-\d+$/ })).toBeVisible()
  await expect(page.getByText('Betalt', { exact: true }).first()).toBeVisible()

  if (process.env.E2E_VOUCHER_OCR === '1') {
    await page.getByRole('link', { name: 'Bilag og kjøp' }).first().click()
    await page.getByLabel('Last opp bilag').setInputFiles({
      name: 'skannet-faktura.pdf', mimeType: 'application/pdf', buffer: await scannedInvoice(page),
    })
    await expect(page.getByText('Skannet bilde – tekstgjenkjenning', { exact: true })).toBeVisible({ timeout: 30_000 })
    await expect(review.getByLabel('Fakturanummer')).toHaveValue('OCR-73')
    await expect(review.getByLabel('Sum inkludert mva. (kr)')).toHaveValue('1250.00')
    // Originalen vises som bilde ved siden av feltene, laget på serveren
    const original = page.getByRole('img', { name: 'Side 1 av 1' })
    await expect(original).toBeVisible()
    await expect.poll(() => original.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth)).toBeGreaterThan(500)
  }



})

test('EHF til kommunen: kjøperreferanse kreves, sendes og kan lastes ned', async ({ page, request }) => {
  test.setTimeout(120_000)
  page.on('dialog', (dialog) => void dialog.accept())
  await newOwner(page, request)
  const year = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).slice(0, 4)

  await page.goto('/innstillinger/faktura-og-ehf')
  await page.getByLabel('Adresse').fill('Storgata 1')
  await page.getByLabel('Postnr.').fill('1440')
  await page.getByLabel('Sted').fill('Drøbak')
  await page.getByLabel('Kontonummer for innbetaling').fill('1234.56.78903')
  await page.getByRole('button', { name: 'Lagre' }).click()
  await expect(page.getByText('Lagret.', { exact: true })).toBeVisible()
  await expect(page.getByText(/^0192:\d{9}$/)).toBeVisible()

  await page.goto('/kunder')
  await page.getByRole('button', { name: 'Legg til din første kunde' }).click()
  const form = page.getByRole('form', { name: 'Ny kunde' })
  await form.getByLabel('Organisasjonsnummer').fill('964 948 798')
  await expect(form.getByText(/^Vi fant ikke nummeret/)).toBeVisible()
  await form.getByLabel('Navn').fill('Frogn kommune')
  await form.getByRole('button', { name: /^Flere valg/ }).click()
  await form.getByLabel('Leveringsmåte').selectOption('EHF')
  await form.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('heading', { name: 'Frogn kommune' })).toBeVisible()

  await page.goto('/fakturaer/ny')
  await page.getByLabel('Kunde', { exact: true }).selectOption({ label: 'Frogn kommune' })
  await page.getByLabel('Beskrivelse linje 1').fill('Seniortrim november')
  await page.getByLabel('Pris linje 1').fill('900')
  await page.getByLabel('Antall linje 1').fill('6')
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('alert')).toContainText('kjøperreferanse')
  await page.getByLabel('Kjøperreferanse (påkrevd for EHF)').fill('Ressurs 4711')
  await page.getByRole('button', { name: 'Utsted og send' }).click()
  await expect(page.getByRole('heading', { name: `Faktura ${year}-001` })).toBeVisible()

  // Outbox-jobben sender via (demo-)aksesspunktet
  await expect.poll(async () => {
    await page.reload()
    await page.getByRole('heading', { name: /^Faktura / }).waitFor()
    return page.getByText(/EHF sendt/).count()
  }, { timeout: 30_000 }).toBeGreaterThan(0)
  await expect(page.getByText(/Referanse demo-/)).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('ehf-faktura.png'), fullPage: true })

  const ehf = await page.request.get(page.url().replace('/fakturaer/', '/api/v1/invoices/') + '/ehf')
  expect(ehf.status()).toBe(200)
  const xml = await ehf.text()
  expect(xml).toContain('<cbc:EndpointID schemeID="0192">964948798</cbc:EndpointID>')
  expect(xml).toContain('<cbc:BuyerReference>Ressurs 4711</cbc:BuyerReference>')
})

test('Bilag og kjøp: flere filer, duplikat og vedlegg som ikke er faktura kan avvises og hentes tilbake', async ({ page, request }) => {
  test.setTimeout(120_000)
  await newOwner(page, request)
  const pdfPage = await page.context().newPage()
  await pdfPage.setContent('<h1>Kettlebell 16 kg</h1><p>Stål, pulverlakkert. Garanti 2 år.</p>')
  const spec = await pdfPage.pdf()
  await pdfPage.close()
  const xml = `<ubl:Invoice xmlns:ubl="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
      xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
      xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
      <cbc:ID>DUP-1</cbc:ID><cbc:DocumentCurrencyCode>NOK</cbc:DocumentCurrencyCode>
      <cac:LegalMonetaryTotal><cbc:PayableAmount currencyID="NOK">125.00</cbc:PayableAmount></cac:LegalMonetaryTotal>
    </ubl:Invoice>`

  await page.goto('/bilag')
  await expect(page.getByRole('heading', { name: 'Ingen bilag ennå' })).toBeVisible()
  await page.getByLabel('Last opp bilag').setInputFiles([
    { name: 'Produktdatablad.pdf', mimeType: 'application/pdf', buffer: spec },
    { name: 'faktura.xml', mimeType: 'application/xml', buffer: Buffer.from(xml) },
    { name: 'faktura-kopi.xml', mimeType: 'application/xml', buffer: Buffer.from(xml) },
  ])
  await expect(page.getByText('3 bilag er lastet opp.')).toBeVisible()
  await expect(page.getByRole('tab', { name: 'Til gjennomgang 3' })).toBeVisible()
  await expect(page.getByText('1 vedlegg ser ikke ut som en faktura')).toBeVisible()
  await expect(page.getByText('Trolig ikke en faktura', { exact: true })).toBeVisible()
  await expect(page.getByText('Mulig duplikat', { exact: true })).toHaveCount(1)
  // Forhåndsvisningen av PDF-en lages på serveren
  await page.getByRole('button', { name: /^Ukjent leverandør Produktdatablad\.pdf/ }).click()
  const preview = page.getByRole('complementary', { name: 'Forhåndsvisning' })
  await expect(preview.getByText('Ser ikke ut som en faktura')).toBeVisible()

  await page.getByRole('button', { name: 'Avvis Produktdatablad.pdf' }).click()
  const dialog = page.getByRole('alertdialog')
  await expect(dialog.getByLabel('Grunn')).toHaveValue('NOT_INVOICE')
  await dialog.getByRole('button', { name: 'Avvis bilaget' }).click()
  await expect(page.getByText('Bilaget er avvist.')).toBeVisible()
  await expect(page.getByRole('tab', { name: 'Avvist 1' })).toBeVisible()
  await page.getByRole('button', { name: 'Angre' }).click()
  await expect(page.getByRole('tab', { name: 'Til gjennomgang 3' })).toBeVisible()

  // Flere på en gang, og hent tilbake fra «Avvist»
  await page.getByRole('checkbox', { name: /Produktdatablad\.pdf/ }).check()
  await page.getByRole('checkbox', { name: /faktura-kopi\.xml/ }).check()
  await page.getByRole('button', { name: 'Avvis valgte' }).click()
  await page.getByRole('alertdialog').getByRole('button', { name: 'Avvis 2 bilag' }).click()
  await expect(page.getByRole('tab', { name: 'Avvist 2' })).toBeVisible()
  await page.getByRole('tab', { name: 'Avvist 2' }).click()
  await page.getByRole('button', { name: /Faktura DUP-1.*Avvist/ }).click()
  await preview.getByRole('button', { name: 'Hent tilbake til gjennomgang' }).click()
  await expect(page.getByRole('tab', { name: 'Avvist 1' })).toBeVisible()
  await expect(page.getByRole('tab', { name: 'Til gjennomgang 2' })).toBeVisible()
})

test('Bilag leses når de kommer inn: beløp i listen, purring, kreditnota og andre vedlegg', async ({ page, request }) => {
  test.setTimeout(120_000)
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  const pdfPage = await page.context().newPage()
  const pdf = async (title: string, rows: [string, string][]) => {
    await pdfPage.setContent(`<p>Fjelltele AS</p><h1>${title}</h1><table cellpadding="6">${rows.map(([a, b]) => `<tr><td width="220">${a}</td><td>${b}</td></tr>`).join('')}</table>`)
    return pdfPage.pdf()
  }
  const org: [string, string] = ['Org.nr.', '999 000 029 MVA']
  const files = [
    { name: 'a.pdf', mimeType: 'application/pdf', buffer: await pdf('Faktura', [org, ['Fakturanr.', '1004213'], ['Fakturadato', '01.12.2026'],
      ['Forfallsdato', '19.12.2026'], ['Kontonummer', '1234.56.78903'], ['KID', '18'], ['Sum eks. mva', '399,20'], ['MVA 25 %', '99,80'], ['Å betale', '499,00']]) },
    { name: 'b.pdf', mimeType: 'application/pdf', buffer: await pdf('Purring', [org, ['Fakturanr.', '1004213'], ['Å betale', '534,00']]) },
    { name: 'c.pdf', mimeType: 'application/pdf', buffer: await pdf('Kreditnota', [org, ['Kreditnotanr.', '77'], ['Totalt', '100,00']]) },
  ]
  await pdfPage.close()
  await page.goto('/bilag')
  // Én om gangen, så fakturaen er inne før purringen
  for (const file of files) {
    await page.goto('/bilag')
    await page.getByLabel('Last opp bilag').setInputFiles(file)
    await expect(page.getByRole('form', { name: 'Gjennomgå bilag' })).toBeVisible()
  }
  // Kreditnotaen kan ikke bokføres uten at brukeren sier at den er noe annet
  await expect(page.getByRole('button', { name: 'Kan ikke bokføres' })).toBeDisabled()
  await shot('autopilot-kreditnota')
  await page.getByRole('checkbox', { name: /Dette er en faktura eller kvittering/ }).check()
  await expect(page.getByRole('button', { name: 'Kan ikke bokføres' })).toHaveCount(0)

  await page.goto('/bilag')
  await expect(page.getByText('Purring', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('Kreditnota', { exact: true }).first()).toBeVisible()
  const invoice = page.getByRole('button', { name: /499.*Faktura 1004213 · forfall 19\.12\.2026/ })
  await expect(invoice).toBeVisible()
  await invoice.click()
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 900 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    await shot(`autopilot-liste-${width}`)
  }
  await page.setViewportSize({ width: 1440, height: 900 })

  // Gjennomgangen bruker avlesingen som alt er lagret, og summen er kontrollert mot mva
  const id = await page.evaluate(async () => ((await (await fetch('/api/v1/vouchers')).json()) as { id: string; filename: string }[]).find((v) => v.filename === 'a.pdf')!.id)
  let extracted = 0
  page.on('request', (r) => { if (r.url().endsWith('/extract')) extracted++ })
  await page.goto(`/bilag/${id}`)
  const form = page.getByRole('form', { name: 'Gjennomgå bilag' })
  await expect(form.getByLabel('Fakturanummer', { exact: true })).toHaveValue('1004213')
  await expect(form.getByLabel('Sum inkludert mva. (kr)')).toHaveValue('499.00')
  await expect(form.getByText('Kontrollert').first()).toBeVisible()
  expect(extracted).toBe(0)
  await shot('autopilot-gjennomgang')

  // «Andre vedlegg» kommer bare fra e-post, så listen får ett slikt her
  await page.route('**/api/v1/vouchers', async (route) => {
    const response = await route.fetch()
    const rows = (await response.json()) as Record<string, unknown>[]
    const other = { ...rows.find((v) => v.filename === 'b.pdf'), filename: 'Vilkar.pdf', status: 'OTHER', kind: 'OTHER', read: null, supplierName: null,
      duplicate: false, originalId: null, notInvoice: true, deletesAt: '2027-01-07T10:00:00Z' }
    await route.fulfill({ response, json: [...rows.filter((v) => v.filename !== 'b.pdf'), other] })
  })
  await page.goto('/bilag')
  await expect(page.getByRole('tab', { name: 'Til gjennomgang 2' })).toBeVisible()
  await page.getByRole('tab', { name: 'Andre vedlegg 1' }).click()
  await expect(page.getByText('De slettes etter 30 dager.')).toBeVisible()
  await page.getByRole('button', { name: /Vilkar\.pdf/ }).first().click()
  await expect(page.getByRole('button', { name: 'Flytt til gjennomgang' })).toBeVisible()
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 900 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    await shot(`autopilot-andre-${width}`)
  }
})

test('Bilag i dollar: kursen foreslår kronebeløpet, og forskjellen føres ved betaling', async ({ page, request }) => {
  test.setTimeout(90_000)
  await newOwner(page, request)
  // Testen skal ikke være avhengig av Norges Bank
  let asked = ''
  await page.route('**/api/v1/vouchers/exchange-rate?*', (route) => {
    asked = new URL(route.request().url()).search
    return route.fulfill({ json: { currency: 'USD', date: '2026-01-05', rate: 10.0577 } })
  })
  const pdfPage = await page.context().newPage()
  await pdfPage.setContent(`<p>Cloudpad Inc.</p><h1>Invoice</h1><table cellpadding="6">${[['Invoice number', 'INV-2044'], ['Invoice date', 'January 5, 2026'], ['Amount due', '$18.00 USD']]
    .map(([a, b]) => `<tr><td width="220">${a}</td><td>${b}</td></tr>`).join('')}</table>`)
  const buffer = await pdfPage.pdf()
  await pdfPage.close()
  await page.goto('/bilag')
  await page.getByLabel('Last opp bilag').setInputFiles({ name: 'usd.pdf', mimeType: 'application/pdf', buffer })
  const form = page.getByRole('form', { name: 'Gjennomgå bilag' })
  await expect(form.getByLabel('Valuta på fakturaen')).toHaveValue('USD')
  await expect(form.getByLabel('Beløp i USD')).toHaveValue('18.00')
  const sum = form.getByLabel('Sum i norske kroner')
  await expect(sum).toHaveValue('181,04')
  expect(asked).toBe('?currency=USD&date=2026-01-05')

  // Det appen fylte inn, er ikke en ulagret endring
  const url = page.url()
  await page.getByRole('link', { name: 'Til innboksen' }).click()
  await expect(page).toHaveURL(/\/bilag$/)
  await page.goto(url)
  await expect(sum).toHaveValue('181,04')

  // Et beløp brukeren har skrevet selv, blir ikke overskrevet
  await sum.fill('190')
  await form.getByLabel('Beløp i USD').fill('20')
  await expect(form.getByRole('button', { name: 'Bruk dette beløpet' })).toBeVisible()
  await expect(sum).toHaveValue('190')
  await form.getByLabel('Beløp i USD').fill('18')
  await form.getByRole('button', { name: 'Bruk dette beløpet' }).click()
  await expect(sum).toHaveValue('181,04')

  await form.getByRole('button', { name: 'Legg til som leverandør' }).click()
  await expect(form.getByLabel('Leverandør', { exact: true }).locator('option:checked')).toHaveText('Cloudpad Inc.')
  await form.getByLabel('Beskrivelse').fill('Programvare')
  await form.getByLabel('Kostnadskonto').selectOption('6800')
  for (let i = await form.getByRole('button', { name: 'Stemmer' }).count(); i > 0; i--) await form.getByRole('button', { name: 'Stemmer' }).first().click()
  await expect(form.getByText('Hotell, restaurant og leiebil i utlandet:')).toBeHidden()
  await form.getByText('Hva gjelder for kjøpet mitt?').click()
  await expect(form.getByText('Hotell, restaurant og leiebil i utlandet:')).toBeVisible()
  await form.getByRole('radio', { name: /Allerede betalt/ }).click()
  const withdrawn = form.getByLabel('Trukket fra kontoen (kr)')
  await withdrawn.fill('18')
  await expect(form.getByRole('alert')).toContainText('langt unna')
  await withdrawn.fill('185,50')
  await expect(form.getByLabel('Posteringer')).toContainText('Debet 8160 Valutatap4,46')
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 1000 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/valuta-${width}.png`, fullPage: true })
  }
  page.once('dialog', (dialog) => dialog.accept())
  await form.getByRole('button', { name: 'Bokfør bilag' }).click()
  await expect(form).toHaveCount(0)
  await expect(page.getByText('18,00 USD', { exact: true })).toBeVisible()
  await expect(page.getByText('Betalt', { exact: true }).first()).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/valuta-bokfort.png`, fullPage: true })
})

test('Bilag: ny leverandør uten å forlate bilaget, og spørsmål før ulagrede endringer går tapt', async ({ page, request }) => {
  test.setTimeout(90_000)
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png` }) : undefined)
  const pdfPage = await page.context().newPage()
  await pdfPage.setContent(`<p>Fjelltele AS</p><h1>Faktura</h1><table cellpadding="6">${[['Org.nr.', '999 000 029'], ['Fakturanr.', '55'], ['Å betale', '499,00']]
    .map(([a, b]) => `<tr><td width="220">${a}</td><td>${b}</td></tr>`).join('')}</table>`)
  const buffer = await pdfPage.pdf()
  await pdfPage.close()
  await page.goto('/bilag')
  await page.getByLabel('Last opp bilag').setInputFiles({ name: 'a.pdf', mimeType: 'application/pdf', buffer })
  const form = page.getByRole('form', { name: 'Gjennomgå bilag' })
  const number = form.getByLabel('Fakturanummer', { exact: true })
  await expect(number).toHaveValue('55')
  const url = page.url()
  const ask = page.getByRole('dialog', { name: 'Vil du lagre før du går ut?' })

  // Det systemet leste av, er ikke en endring brukeren må lagre
  await page.getByRole('link', { name: 'Til innboksen' }).click()
  await expect(page).toHaveURL(/\/bilag$/)
  await page.goto(url)
  await expect(number).toHaveValue('55')

  // Ny leverandør i et vindu: skjemaet er fylt ut fra fakturaen, og det som er skrevet på bilaget, står der fortsatt
  await form.getByLabel('Beskrivelse').fill('Mobil')
  await form.getByRole('button', { name: '+ Ny leverandør' }).click()
  const dialog = page.getByRole('dialog', { name: 'Ny leverandør' })
  await expect(dialog.getByLabel('Navn')).toHaveValue('Fjelltele AS')
  await expect(dialog.getByLabel('Organisasjonsnummer')).toHaveValue('999 000 029')
  for (const width of [1440, 820]) {
    await page.setViewportSize({ width, height: 900 })
    await shot(`leverandor-dialog-${width}`)
  }
  await dialog.getByRole('button', { name: 'Lagre leverandør' }).click()
  await expect(dialog).toHaveCount(0)
  const supplier = form.getByRole('combobox', { name: 'Leverandør', exact: true })
  await expect(supplier.locator('option:checked')).toHaveText('Fjelltele AS · 999 000 029')
  await expect(form.getByLabel('Beskrivelse')).toHaveValue('Mobil')
  expect(page.url()).toBe(url)

  // Bli, gå uten å lagre, og lagre
  await page.getByRole('link', { name: 'Til innboksen' }).click()
  await expect(ask).toBeVisible()
  await shot('ga-ut-820')
  await page.setViewportSize({ width: 1440, height: 900 })
  await shot('ga-ut-1440')
  await ask.getByRole('button', { name: 'Bli her' }).click()
  await expect(ask).toHaveCount(0)
  await expect(form.getByLabel('Beskrivelse')).toHaveValue('Mobil')
  await page.getByRole('link', { name: 'Kunder', exact: true }).click()
  await ask.getByRole('button', { name: 'Lagre utkast' }).click()
  await expect(page).toHaveURL(/\/kunder$/)
  await page.goto(url)
  await expect(supplier.locator('option:checked')).toHaveText('Fjelltele AS · 999 000 029')
  await expect(number).toHaveValue('55')
  // Feltene som ikke er bekreftet, må fortsatt sjekkes i det lagrede utkastet
  await expect(form.getByRole('button', { name: /^Se på \d felt først$/ })).toBeDisabled()
  await number.fill('56')
  await page.getByRole('link', { name: 'Til innboksen' }).click()
  await ask.getByRole('button', { name: 'Gå ut uten å lagre' }).click()
  await expect(page).toHaveURL(/\/bilag$/)
  await page.goto(url)
  await expect(number).toHaveValue('55')

  // Feil leverandør valgt: appen sier fra
  await form.getByRole('button', { name: '+ Ny leverandør' }).click()
  await dialog.getByRole('button', { name: 'Avbryt' }).click()
  await expect(dialog).toHaveCount(0)
  await expect(supplier.locator('option:checked')).toHaveText('Fjelltele AS · 999 000 029')
  await form.getByRole('button', { name: '+ Ny leverandør' }).click()
  await dialog.getByLabel('Organisasjonsnummer').fill('999000053')
  await expect(dialog.getByLabel('Navn')).toHaveValue('Eksempel AS')
  await dialog.getByRole('button', { name: 'Lagre leverandør' }).click()
  await expect(form.getByText(/Sjekk at du har valgt riktig leverandør/)).toBeVisible()
  await shot('feil-leverandor')
})

test('MVA-melding: se over, marker som levert og lever korrigert melding', async ({ page, request }) => {
  test.setTimeout(120_000)
  await newOwner(page, request)

  // Siste termin som er over, etter norsk tid
  const [y, m] = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).split('-').map(Number)
  const current = Math.ceil(m / 2)
  const [year, term] = current === 1 ? [y - 1, 6] : [y, current - 1]
  const date = `${year}-${String(term * 2).padStart(2, '0')}-15`

  const send = async (url: string, body: unknown) => {
    const result = await page.evaluate(async ([url, body]) => {
      const csrf = decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1] ?? '')
      const init: RequestInit = { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf } }
      if (url === '/api/v1/vouchers') {
        const form = new FormData()
        form.append('file', new File([String(body)], 'kvittering.xml', { type: 'application/xml' }))
        init.body = form
      } else {
        init.headers = { ...init.headers, 'Content-Type': 'application/json' }
        init.body = JSON.stringify(body)
      }
      const response = await fetch(url, init)
      return { ok: response.ok, text: await response.text() }
    }, [url, body] as [string, unknown])
    expect(result.ok, result.text).toBe(true)
    return JSON.parse(result.text || '{}') as { id?: string; voucher?: { id: string } }
  }
  const supplier = await send('/api/v1/suppliers', { name: 'Kontorkompaniet AS' })
  const purchase = async (number: string, gross: string, vat: string) => {
    const { voucher } = await send('/api/v1/vouchers', `<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>${number}</ID></Invoice>`)
    await send(`/api/v1/vouchers/${voucher!.id}/post`, {
      supplierId: supplier.id, invoiceDate: date, invoiceNumber: number, grossTotal: gross, paidAtPurchase: true, version: 0,
      lines: [{ account: '6800', gross, vatRate: 25, vatAmount: vat }],
    })
  }
  await purchase('A-1', '1250.00', '250.00')

  await page.goto('/regnskap?fane=mva')
  // Siden åpner selv terminen som skal leveres
  await expect(page).toHaveURL(new RegExp(`/regnskap/mva/${year}/${term}$`))
  const terms = page.getByRole('navigation', { name: `Terminer i ${year}` })
  await expect(terms.getByRole('link')).toHaveCount(6)
  await expect(page.getByRole('region', { name: 'Beløp og frist' })).toContainText(/250.*til gode/)
  await expect(page.getByText('Du får penger tilbake')).toBeVisible()
  await page.getByText('Kjøp med 25 % MVA').click()
  await expect(page.getByText(/Kontorkompaniet AS/)).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/mva-1.png`, fullPage: true })

  async function deliver() {
    await page.getByRole('button', { name: 'Tallene er riktige' }).click()
    await expect(page.getByRole('link', { name: 'Åpne Skatteetaten' })).toHaveAttribute('href', /^https:\/\/skatt\.skatteetaten\.no\//)
    await page.getByLabel('Referanse (valgfritt)').fill('AR-1')
    page.once('dialog', (d) => void d.accept())
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/mva-2.png`, fullPage: true })
    await page.getByRole('button', { name: 'Marker som levert' }).click()
  }
  await deliver()
  await expect(page.getByText(/^Levert av deg .* · referanse AR-1$/)).toBeVisible()
  await expect(terms.locator('[aria-current=page]')).toContainText('Levert')
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/mva-2b.png`, fullPage: true })

  // 250 kr til gode: marker som mottatt, angre og marker igjen
  await page.getByRole('button', { name: 'Marker som mottatt' }).click()
  await expect(page.getByText(/^Sist registrert .* mottatt/)).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/opp-1.png`, fullPage: true })
  await page.getByRole('button', { name: 'Angre siste' }).click()
  await page.getByRole('button', { name: 'Ja, angre' }).click()
  await expect(page.getByText(/^Skatteetaten betaler/)).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/opp-2.png`, fullPage: true })
  await page.getByRole('button', { name: 'Marker som mottatt' }).click()
  await expect(page.getByText(/^Sist registrert .* mottatt/)).toBeVisible()

  await page.goto('/frister')
  await expect(page.getByRole('heading', { name: 'Frister', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: `Lever MVA-melding for ${term}. termin ${year}` })).toHaveCount(0)
  await page.goBack()

  // Et bilag som bokføres etterpå, endrer ikke den leverte meldingen
  await purchase('A-2', '125.00', '25.00')
  await page.reload()
  await expect(page.getByText('Lever en ny melding')).toBeVisible()
  await expect(page.getByRole('list', { name: 'Steg' })).toContainText(/Du leverte.*250.*Riktig beløp nå.*275/)
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/mva-3.png`, fullPage: true })
  await page.setViewportSize({ width: 820, height: 1180 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(820)
  await deliver()
  await expect(page.getByText(/^Levert av deg/)).toBeVisible()
  await expect(page.getByText('Tidligere leverte meldinger')).toBeVisible()
  await page.getByText(`Summen for hele ${year}`).click()
  await expect(page.getByRole('listitem').filter({ hasText: `Hele ${year}` })).toContainText(/275.*til gode/)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(820)
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/mva-4.png`, fullPage: true })
  // En annen termin og et annet år
  await terms.getByRole('link').last().click()
  await expect(page).toHaveURL(new RegExp(`/regnskap/mva/${year}/6$`))
  await page.getByRole('link', { name: `Vis ${year - 1}` }).click()
  await expect(page.getByRole('navigation', { name: `Terminer i ${year - 1}` })).toBeVisible()
  // Levert, og ingenting å betale: ingen påminnelse i Oversikt
  await page.goto('/')
  await expect(page.getByRole('link', { name: 'Frister', exact: true }).first()).toBeVisible()
  await page.waitForLoadState('networkidle')
  await expect(page.getByRole('region', { name: 'Påminnelse om MVA' })).toHaveCount(0)
  await expect(page.getByRole('link', { name: /MVA for|på nytt|betale MVA/ })).toHaveCount(0)
})

test('Ny bruker ser hele oversikten, og forhåndsvisningen er lik PDF-en', async ({ page, request }) => {
  await newOwner(page, request)
  await page.goto('/')
  await expect(page.getByRole('region', { name: 'Nøkkeltall' })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Fakturastatus' })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Gjøremål' }).getByRole('link', { name: /^Lag din første faktura/ })).toHaveAttribute('href', '/fakturaer/ny')
  // Et tomt diagram har ingenting å holde over
  await expect(page.getByText('Tallene kommer når du sender en faktura')).toBeVisible()
  await expect(page.getByRole('button', { name: /: inntekter/ })).toHaveCount(0)
  await expect(page.getByRole('link', { name: /^Legg til din første leverandør/ })).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/start-ny-bruker.png`, fullPage: true })
  // Gjøremålene åpner skjemaet, og kundepunktet forsvinner når kunden er lagret
  await page.getByRole('link', { name: /^Legg til din første leverandør/ }).click()
  await expect(page.getByRole('heading', { name: 'Ny leverandør' })).toBeVisible()
  await page.goto('/')
  await page.getByRole('link', { name: /^Legg til din første kunde/ }).click()
  await page.getByRole('button', { name: 'Privatperson' }).click()
  await page.getByLabel('Navn').fill('Ola Nordmann')
  await page.getByLabel('E-post for faktura').fill('ola@eksempel.no')
  await page.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('heading', { name: 'Ola Nordmann' })).toBeVisible()
  await page.goto('/')
  await expect(page.getByRole('link', { name: /^Lag din første faktura/ })).toBeVisible()
  await expect(page.getByRole('link', { name: /^Legg til din første leverandør/ })).toBeVisible()
  await expect(page.getByRole('link', { name: /^Legg til din første kunde/ })).toHaveCount(0)

  await page.goto('/innstillinger/faktura-og-ehf')
  const sheet = page.getByRole('img', { name: 'Eksempelfaktura med ditt oppsett' })
  await page.getByLabel('Adresse').fill('Storgata 1')
  await page.getByLabel('Postnr.').fill('1440')
  await page.getByLabel('Sted').fill('Drøbak')
  await page.getByLabel('Kontonummer for innbetaling').fill('1234.56.78903')
  await page.getByLabel('Vår referanse (valgfritt)').fill('Kari Fakturasen')
  for (const text of ['BETALINGSINFORMASJON', 'Vår ref.: Kari Fakturasen', '1440 DRØBAK', '1234.56.78903', 'Husk å merke betalingen med fakturanummer!']) await expect(sheet).toContainText(text)
  await expect(sheet).not.toContainText('KID')
  await expect(page.getByRole('button', { name: 'Ingen', exact: true })).toHaveAttribute('aria-pressed', 'true')

  for (const [template, color] of [['Klassisk', 'Ingen'], ['Moderne', 'Lilla'], ['Kompakt', 'Grønn']]) {
    await page.getByRole('radio', { name: new RegExp(`^${template}`) }).click()
    await page.getByRole('button', { name: color, exact: true }).click()
    await page.getByRole('button', { name: 'Lagre', exact: true }).click()
    await expect(page.getByText('Lagret.', { exact: true })).toBeVisible()
    const pdf = await page.request.get('/api/v1/invoices/settings/preview')
    expect(pdf.ok()).toBe(true)
    if (process.env.SHOTS) {
      writeFileSync(`${process.env.SHOTS}/ark-${template}.pdf`, await pdf.body())
      await sheet.screenshot({ path: `${process.env.SHOTS}/ark-${template}.png` })
    }
  }
  // IBAN regnes ut likt i nettleseren og på serveren
  const iban = (await (await page.request.get('/api/v1/invoices/settings')).json()).iban as string
  await expect(sheet).toContainText(iban)
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/oppsett.png`, fullPage: true })
  for (const width of [1180, 820]) {
    await page.setViewportSize({ width, height: 1000 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
  }
})

test('Ny faktura: hver varelinje står på én rad, med tallene til høyre', async ({ page, request }) => {
  await newOwner(page, request)
  await page.goto('/fakturaer/ny')
  const rows = [['Personlig trening, 60 minutter', '620', '8'], ['Skriftlig treningsplan for tolv uker med oppfølging', '1250', '1'], ['Oppmøte', '350,50', '2']]
  for (const [i, [text, price, quantity]] of rows.entries()) {
    if (i > 0) await page.getByRole('button', { name: '⊕ Ny linje' }).click()
    await page.getByLabel(`Beskrivelse linje ${i + 1}`).fill(text)
    await page.getByLabel(`Pris linje ${i + 1}`).fill(price)
    await page.getByLabel(`Antall linje ${i + 1}`).fill(quantity)
  }
  await page.getByLabel('Beskjed til mottakeren').click()
  for (const width of [1440, 1280, 1180, 820]) {
    await page.setViewportSize({ width, height: 1000 })
    const [text, price, quantity] = await Promise.all(['Beskrivelse', 'Pris', 'Antall'].map(async (f) => (await page.getByLabel(`${f} linje 2`).boundingBox())!))
    expect(Math.abs(text.y - price.y)).toBeLessThan(2)
    expect(text.x + text.width).toBeLessThanOrEqual(price.x + 1)
    expect(price.x).toBeLessThan(quantity.x)
    expect(text.width).toBeGreaterThan(170)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/nyfaktura-${width}.png`, fullPage: true })
  }
  // Rabatt vises bare når den er i bruk, som på fakturaen
  await expect(page.getByLabel('Rabatt linje 1')).toHaveCount(0)
  await page.getByRole('button', { name: '⊕ Rabatt' }).click()
  await page.getByLabel('Rabatt linje 1').fill('10')
  await expect(page.getByText('4 464,00')).toBeVisible()
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/nyfaktura-rabatt.png`, fullPage: true })
  await page.getByRole('button', { name: 'Fjern linje 2' }).click()
  await expect(page.getByLabel('Beskrivelse linje 2')).toHaveValue('Oppmøte')
})

test('Oversikt som i designet: periode, endring fra i fjor og diagram', async ({ page, request }) => {
  await newOwner(page, request)
  const year = new Date().getFullYear()
  const income = [28, 34, 41, 38, 30, 18, 12, 36, 44, 47, 39, 0]
  const expense = [5, 4, 7, 5, 6, 3, 2, 6, 8, 7, 6, 3]
  const line = (account: string, debit: number, credit: number) => ({ lineNumber: 1, account, accountName: 'x', debit, credit, vatCode: null, description: null })
  const entries = (y: number, share: number) => income.flatMap((v, i) => {
    const date = `${y}-${String(i + 1).padStart(2, '0')}-01`
    return [['salg', [line('3000', 0, v * 1000 * share)]], ['kjøp', [line('6800', expense[i] * 1000, 0)]]].map(([text, lines], n) =>
      ({ id: `${y}-${i}-${n}`, reference: `${y}-${i * 2 + n + 1}`, date, description: `Eksempel ${text}`, sourceType: 'X', sourceId: 'x', lines }))
  }).filter((e) => e.date <= `${y}${new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).slice(4)}`)
  const yearOf = (url: string) => Number(new URL(url).searchParams.get('year'))
  await page.route('**/api/v1/accounting/journal?*', (r) => { const y = yearOf(r.request().url()); return r.fulfill({ json: y === year ? entries(y, 1) : y === year - 1 ? entries(y, 0.5) : [] }) })
  await page.route('**/api/v1/accounting/trial-balance?*', (r) => r.fulfill({ json: { year: yearOf(r.request().url()), totalDebit: 0, totalCredit: 0,
    accounts: [{ account: '3000', name: 'Salg', type: 'INCOME', debit: 0, credit: 0, balance: 0 }, { account: '6800', name: 'Kontor', type: 'EXPENSE', debit: 0, credit: 0, balance: 0 }] } }))
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: Array.from({ length: 12 }, (_, n) => ({ id: `0000000${n}-0000-4000-8000-000000000000`, kind: 'INVOICE', status: n === 11 ? 'DRAFT' : 'ISSUED', number: n === 11 ? null : `${year}-0${n + 10}`,
    customerId: 'k', customerName: 'Nordby AS', issueDate: `${year}-01-01`, dueDate: `${year}-01-15`, total: 1000, creditedTotal: 0, delivery: 'EHF', deliveryStatus: n === 11 ? null : 'SENT', overdue: n === 10, paidTotal: n < 8 ? 1000 : 0, paidOn: n < 8 ? `${year}-01-${n === 0 ? 20 : 10}` : null })) }))
  await page.goto('/')
  const kpi = page.getByRole('region', { name: 'Nøkkeltall' })
  await expect(kpi.getByRole('link', { name: /^Inntekter/ })).toContainText('▲ 100 % fra i fjor')
  await expect(kpi.getByRole('link', { name: /^Kostnader/ })).toContainText('Likt som i fjor')
  await expect(kpi.getByRole('link', { name: /^Sendte fakturaer/ })).toContainText(/11\s*3 venter på betaling/)
  await page.waitForLoadState('networkidle')
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 1000 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/oversikt-${width}.png`, fullPage: true })
  }
  await expect(page.getByRole('tab')).toHaveCount(0)
  await page.getByLabel('Periode').selectOption('fjor')
  await expect(kpi.getByRole('link', { name: /^Sendte fakturaer/ })).toContainText(/fakturaer\s*0/)
  await page.getByRole('link', { name: 'Søk i fakturaer' }).click()
  await expect(page.getByPlaceholder('Søk kunde, nr. eller beløp')).toBeFocused()
})

test('Oversikt: MVA-påminnelsen vises bare når brukeren har noe å gjøre', async ({ page, request }) => {
  await newOwner(page, request)
  const year = new Date().getFullYear()
  type Term = Record<string, unknown>
  const term: Term = { term: 5, from: `${year}-09-01`, to: `${year}-10-31`, deadline: `${year}-12-10`, status: 'READY', deliveredOn: null, changed: false, unposted: 0,
    outputVat: 7684, inputVat: 474, payable: 7210, payment: { outstanding: 0, paid: 0, paidOn: null } }
  const delivered: Term = { ...term, status: 'DELIVERED', deliveredOn: `${year}-12-05` }
  const invoice = (n: number, more: object) => ({ id: `0000000${n}-0000-4000-8000-000000000000`, kind: 'INVOICE', status: 'ISSUED', number: `${year}-00${n}`, customerId: 'k', customerName: 'Nordby AS',
    issueDate: `${year}-01-02`, dueDate: `${year}-01-16`, total: 1000, creditedTotal: 0, delivery: 'EHF', deliveryStatus: 'SENT', overdue: false, paidTotal: 1000, paidOn: `${year}-01-10`, ...more })
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: [invoice(1, {}), invoice(2, { paidOn: `${year}-02-01` })] }))
  let today = ''
  let terms: Term[] = []
  await page.route('**/api/v1/accounting/vat-returns?*', (r) => {
    const y = Number(new URL(r.request().url()).searchParams.get('year'))
    return r.fulfill({ json: { year: y, today, vatRegistered: true, annual: false, terms: y === year ? terms : [], outputVat: 0, inputVat: 0, payable: 0 } })
  })
  const popup = page.getByRole('region', { name: 'Påminnelse om MVA' })
  const todo = page.getByRole('region', { name: 'Gjøremål' })
  const show = async (name: string, date: string, t: Term, year2 = year) => {
    today = `${year2}-${date}`
    terms = [t]
    await page.goto('/')
    await expect(todo).toBeVisible()
    await page.waitForLoadState('networkidle')
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/paminnelse-${name}.png`, fullPage: true })
  }
  // Mellomrom og bindestrek er harde, så teksten ikke deles på to linjer
  const says = async (...parts: RegExp[]) => {
    for (const part of parts) {
      await expect(popup).toContainText(part)
      await expect(todo).toContainText(part)
    }
  }

  await show('1-pagar', '10-20', { ...term, status: 'NOT_STARTED' })
  await expect(popup).toHaveCount(0)
  await expect(todo).not.toContainText('MVA')
  await expect(page.getByRole('region', { name: 'Betaling og levering' })).toContainText(/Betalt i tide\s*50 %.*EHF levert\s*100 %/)

  await show('2-klar', '11-24', term)
  await says(/Lever MVA for\sseptember.*oktober/, /Frist 10\.\sdesember/, /16\sdager\sigjen/, /kr\s7\s210.*å betale/)
  await expect(popup.getByRole('link', { name: 'Se over tallene' })).toHaveAttribute('href', `/regnskap/mva/${year}/5`)
  // Escape lukker, fokus går til bjellen, og pop-upen kommer ikke igjen ved neste besøk
  await page.keyboard.press('Escape')
  await expect(popup).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'Frister, MVA venter på deg' })).toBeFocused()
  await show('2-klar-lukket', '11-25', term)
  await expect(popup).toHaveCount(0)
  await expect(todo).toContainText(/Lever MVA for/)

  // Når det haster, kommer den tilbake
  await show('3-snart', '12-03', term)
  await says(/7\sdager\sigjen/)
  await popup.getByRole('button', { name: 'Lukk påminnelsen' }).click()
  await expect(popup).toHaveCount(0)

  await show('4-mangler', '11-24', { ...term, status: 'IN_PROGRESS', unposted: 2 })
  await says(/Bokfør 2\sbilag før du leverer MVA/)
  await expect(popup.getByRole('link', { name: 'Se bilagene' })).toHaveAttribute('href', '/bilag')
  await show('5-forsent', '12-14', { ...term, status: 'OVERDUE' })
  await says(/Fristen var 10\.\sdesember/, /4\sdager\sfor\ssent/)
  await show('6-betal', '12-05', { ...delivered, payment: { outstanding: 7210, paid: 0, paidOn: null } })
  await says(/Husk å betale MVA/, /5\sdager\sigjen/, /kr\s7\s210.*å betale/)
  await show('7-tilgode', '11-24', { ...term, payable: -1450 })
  await says(/Du får penger tilbake/, /Lever innen 10\.\sdesember/, /kr\s1\s450.*til gode/)
  // 7 210 er betalt og riktig beløp er 7 010, så bare forskjellen vises
  await show('8-endret', '12-20', { ...delivered, changed: true, payable: 7010, payment: { outstanding: 0, paid: 7210, paidOn: `${year}-12-07` } })
  await says(/Lever MVA på nytt/, /kr\s200.*til gode/)
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 1000 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    const box = (await popup.boundingBox())!
    expect(box.x).toBeGreaterThanOrEqual(0)
    expect(box.x + box.width).toBeLessThanOrEqual(width)
    if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/paminnelse-8-endret-${width}.png`, fullPage: true })
  }
  await show('9-ferdig', '12-08', { ...delivered, payment: { outstanding: 0, paid: 7210, paidOn: `${year}-12-07` } })
  await expect(popup).toHaveCount(0)
  await expect(todo).not.toContainText('MVA')

  await show('arstermin', '02-10', { ...term, term: 0, from: `${year}-01-01`, to: `${year}-12-31`, deadline: `${year + 1}-03-10` }, year + 1)
  await says(new RegExp(`Lever MVA for ${year}`), /Frist 10\.\smars/)
})

test('MVA-melding: bilag som mangler, betaling og frist som er passert', async ({ page, request }) => {
  await newOwner(page, request)
  // Svaret byttes ut her, så alle tilstandene kan vises uten å vente på en ny termin
  const posting = (id: string, description: string, base: string, vat: string) => ({ entryId: id, reference: `2025-${id}`, date: '2025-09-15', description, sourceType: 'MANUAL', sourceId: null, base, vat })
  const amounts = { outputVat: 7684, inputVat: 474, payable: 7210 }
  const base = {
    year: 2025, term: 5, from: '2025-09-01', to: '2025-10-31', deadline: '2025-12-10', today: '2025-12-05', status: 'IN_PROGRESS', vatRegistered: true, amounts, fingerprint: 'x',
    lines: [
      { code: '3', sale: true, base: 30064, vat: 7516, remarkRequired: false, suggestedRemark: null as string | null, postings: [posting('1', 'Faktura til Nordby AS', '30064.00', '7516.00')] },
      { code: '5', sale: true, base: 4200, vat: 0, remarkRequired: false, suggestedRemark: null as string | null, postings: [posting('2', 'Faktura til Öresund Event AB', '4200.00', '0.00')] },
      { code: '6', sale: true, base: 51300, vat: 0, remarkRequired: false, suggestedRemark: null as string | null, postings: [posting('3', 'Faktura til kommunen', '51300.00', '0.00')] },
      { code: '86', sale: false, base: 675, vat: 168, remarkRequired: false, suggestedRemark: null as string | null, postings: [posting('5', 'Cloud Tools Ltd', '675.00', '168.75')] },
      { code: '1', sale: false, base: 1225, vat: 306, remarkRequired: false, suggestedRemark: null as string | null, postings: [posting('4', 'Kontorkompaniet AS', '1225.00', '306.25')] },
    ],
    controls: { unposted: [{ id: 'b1', name: 'kvittering.pdf', date: '2025-10-12' }], ratesMatch: true, ledgerMatches: true },
    delivered: [] as unknown[], changed: false, late: [], payment: { outstanding: 0, paid: 0, paidOn: null as string | null },
  }
  let answer = base
  await page.route('**/api/v1/accounting/vat-returns/2025/5', (r) => r.fulfill({ json: answer }))
  const steps = page.getByRole('list', { name: 'Steg' })
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)

  await page.goto('/regnskap/mva/2025/5')
  await expect(steps.getByText('Bokfør 1 bilag først')).toBeVisible()
  await expect(page.getByText('Ikke med i beløpet')).toBeVisible()
  await shot('ny-1-mangler')
  await steps.getByRole('button', { name: 'Fortsett uten dem' }).click()
  await expect(steps.getByRole('button', { name: 'Marker som levert' })).toBeVisible()
  await shot('ny-2-lever')

  answer = { ...base, status: 'DELIVERED', controls: { ...base.controls, unposted: [] }, delivered: [{ version: 1, deliveredOn: '2025-12-05', reference: 'AR-1', amounts }], payment: { outstanding: 7210, paid: 0, paidOn: null } }
  await page.reload()
  await expect(steps.locator('[aria-current=step]')).toContainText(/Betal i nettbanken.*7.210.*10\. desember 2025/)
  await expect(steps.getByRole('button', { name: 'Marker som betalt' })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Beløp og frist' })).toContainText('Skal betales')
  await shot('ny-3-betal')
  await page.setViewportSize({ width: 820, height: 1180 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(820)
  await shot('ny-3-betal-820')
  await page.setViewportSize({ width: 1280, height: 800 })

  answer = { ...answer, payment: { outstanding: 0, paid: 7210, paidOn: '2025-12-07' } }
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Alt er ferdig' })).toBeVisible()
  await shot('ny-4-ferdig')

  answer = { ...base, status: 'OVERDUE', today: '2025-12-14', controls: { ...base.controls, unposted: [] } }
  await page.reload()
  await expect(page.getByRole('region', { name: 'Beløp og frist' })).toContainText('4 dager for sent')
  await shot('ny-5-sent')
  answer = { ...answer, status: 'READY', today: '2025-12-05' }
  await page.reload()
  await expect(steps.getByRole('button', { name: 'Tallene er riktige' })).toBeVisible()
  await shot('ny-0-klar')

  // Negativt salg: brukeren må velge en forklaring før levering
  answer = { ...answer, amounts: { outputVat: -250, inputVat: 0, payable: -250 }, lines: [{ ...base.lines[0], base: -1000, vat: -250, remarkRequired: true, suggestedRemark: null }] }
  await page.reload()
  await steps.getByRole('button', { name: 'Tallene er riktige' }).click()
  await expect(steps.getByRole('link', { name: 'Åpne Skatteetaten' })).toHaveCount(0)
  await steps.getByLabel(/Hvorfor er «Salg med 25 % MVA» negativt/).selectOption('Kreditnota')
  await shot('ny-6-merknad')
  await steps.getByRole('button', { name: 'Tallene er riktige' }).click()
  await expect(steps.getByText('Merknad på kode 3')).toBeVisible()
  await shot('ny-7-merknad')
})

test('Tjeneste fra utlandet: bokføres fra bilaget og vises i MVA-meldingen', async ({ page, request }) => {
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  const id = await page.evaluate(async () => {
    const csrf = decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1] ?? '')
    await fetch('/api/v1/suppliers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf, 'Content-Type': 'application/json' }, body: JSON.stringify({ name: 'Cloud Tools Ltd' }) })
    const form = new FormData()
    form.append('file', new File(['<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>C-1</ID></Invoice>'], 'cloud.xml', { type: 'application/xml' }))
    const response = await fetch('/api/v1/vouchers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf }, body: form })
    return ((await response.json()) as { voucher: { id: string } }).voucher.id
  })
  const day = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })
  const [year, month] = day.split('-').map(Number)
  await page.goto(`/bilag/${id}`)
  await page.locator('select', { has: page.locator('option', { hasText: 'Cloud Tools Ltd' }) }).selectOption({ label: 'Cloud Tools Ltd' })
  await page.locator('#bilag-invoiceNumber').fill('C-1')
  await page.locator('#bilag-invoiceDate').fill(day)
  await page.locator('#bilag-grossTotal').fill('1000')
  const line = page.getByRole('group', { name: 'Bilagslinje 1' })
  await line.getByLabel('Beløp inkl. mva. (kr)').fill('1000')
  await line.getByLabel('Kostnadskonto').selectOption('7320')
  await line.getByLabel('Mva-kode').selectOption('utland')
  await expect(line.getByText(/Appen beregner 25 % MVA/)).toBeVisible()
  await expect(line.getByLabel('Mva-beløp (kr)')).toHaveCount(0)
  await expect(page.getByLabel('Posteringer')).toContainText(/Debet 2714.*250,00.*Kredit 2704.*250,00/)
  await shot('utland-1-bilag')
  page.once('dialog', (d) => void d.accept())
  await page.locator('button[value=post]').first().click()
  await expect(page.locator('button[value=post]')).toHaveCount(0)

  await page.goto(`/regnskap/mva/${year}/${Math.ceil(month / 2)}`)
  await expect(page.getByRole('region', { name: 'Beløp og frist' })).toContainText(/kr\s0/)
  await page.getByText('Tjenester kjøpt fra utlandet').click()
  await expect(page.getByText('−250', { exact: true })).toBeVisible()
  await shot('utland-2-mva')
})

test('MVA-melding: bytte til årstermin og tilbake', async ({ page, request }) => {
  await newOwner(page, request)
  const year = new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' }).slice(0, 4)
  await page.goto('/regnskap?fane=mva')
  await page.getByText('Du leverer annenhver måned. Vil du bytte?').click()
  await page.getByRole('button', { name: 'Bytt til årstermin' }).click()
  const dialog = page.getByRole('dialog', { name: 'Bytt til årstermin' })
  await expect(dialog.getByLabel('Fra og med')).toHaveValue(year)
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/aar-1.png` })
  await dialog.getByRole('button', { name: 'Lagre' }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByText('Du leverer én gang i året. Vil du bytte?')).toBeVisible()
  const terms = page.getByRole('navigation', { name: /^Terminer i/ })
  await expect(terms).toHaveCount(0)
  await expect(page.getByRole('region', { name: 'Beløp og frist' }).getByText(`Hele ${year}`)).toBeVisible()
  await page.setViewportSize({ width: 820, height: 1180 })
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/aar-2.png`, fullPage: true })
  await page.getByText('Du leverer én gang i året. Vil du bytte?').click()
  await page.getByRole('button', { name: 'Bytt til annenhver måned' }).click()
  await page.getByRole('button', { name: 'Lagre' }).click()
  await expect(terms.getByRole('link')).toHaveCount(6)
})

test('Frister: MVA, kundefaktura og kjøp vises til de er gjort', async ({ page, request }) => {
  await newOwner(page, request)
  const day = (offset: number) => new Date(Date.now() + offset * 86_400_000).toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })
  // Svarene byttes ut her, så alle datoer og beløp er kjent. Siden henter dem fra de samme adressene som ellers.
  const invoice = { id: 'f1', kind: 'INVOICE', status: 'ISSUED', number: '2026-1', customerId: 'k', customerName: 'Fjord AS', issueDate: day(-30), dueDate: day(-3),
    total: '1000.10', creditedTotal: '200.05', delivery: 'EMAIL', deliveryStatus: 'SENT', overdue: true, paidTotal: '0', paidOn: null }
  const voucher = { id: 'b1', filename: 'a.pdf', contentType: 'application/pdf', supplierId: 's', supplierName: 'Sportsutstyr AS', invoiceNumber: '77', invoiceDate: day(-5),
    dueDate: day(5), grossTotal: '250.00', status: 'POSTED', postingNumber: '1', paidDate: null, receivedAt: new Date().toISOString(), rejectedAt: null, rejectReason: null, notInvoice: false, duplicate: false }
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: [invoice, { ...invoice, id: 'f2', number: '2026-2', overdue: false, paidTotal: '800.05', paidOn: day(0) }] }))
  await page.route('**/api/v1/vouchers', (r) => r.fulfill({ json: [voucher, { ...voucher, id: 'b2', status: 'PAID' }, { ...voucher, id: 'b3', dueDate: null }] }))
  await page.goto('/')
  await page.getByRole('navigation', { name: 'Hovedmeny' }).getByRole('link', { name: 'Frister' }).click()
  const late = page.getByRole('region', { name: 'Fristen er passert' })
  await expect(late.getByRole('listitem')).toHaveCount(1)
  await expect(late).toContainText(/Faktura 2026-1 til Fjord AS.*800,05.*3 dager for sent/)
  const next = page.getByRole('region', { name: 'Kommende' })
  await expect(next).toContainText(/Betal Sportsutstyr AS.*kr.250 .*5 dager igjen/)
  await expect(next.getByRole('link', { name: /^Lever MVA-melding for/ }).first()).toBeVisible()
  await expect(page.getByText('Ett ubetalt kjøp mangler forfallsdato')).toBeVisible()
  // En gruppe kan lukkes. Antallet står igjen, og valget huskes.
  await late.getByRole('button', { name: 'Fristen er passert 1' }).click()
  await expect(late.getByRole('listitem')).toHaveCount(0)
  await page.reload()
  await expect(late.getByRole('button', { name: 'Fristen er passert 1' })).toHaveAttribute('aria-expanded', 'false')
  await expect(next.getByRole('listitem').first()).toBeVisible()
  await late.getByRole('button').click()
  await expect(late.getByRole('listitem')).toHaveCount(1)
  await page.setViewportSize({ width: 820, height: 1180 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(820)
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/frister.png`, fullPage: true })
})

test('Bilag: mva regnes ut, konto foreslås og originalen kan skjules', async ({ page, request }) => {
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  const id = await page.evaluate(async () => {
    const csrf = decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1] ?? '')
    for (const name of ['Hetzner Online GmbH', 'Papirhuset']) {
      await fetch('/api/v1/suppliers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf, 'Content-Type': 'application/json' }, body: JSON.stringify({ name }) })
    }
    const form = new FormData()
    form.append('file', new File(['<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>H-1</ID></Invoice>'], 'hetzner.xml', { type: 'application/xml' }))
    const response = await fetch('/api/v1/vouchers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf }, body: form })
    return ((await response.json()) as { voucher: { id: string } }).voucher.id
  })
  await page.goto(`/bilag/${id}`)
  const form = page.getByRole('form', { name: 'Gjennomgå bilag' })
  const line = page.getByRole('group', { name: 'Bilagslinje 1' })
  const vat = line.getByLabel('Mva-beløp (kr)')
  const supplier = form.getByRole('combobox', { name: 'Leverandør', exact: true })
  await supplier.selectOption({ label: 'Papirhuset' })

  // Satsen kan velges før beløpet, og mva-beløpet følger både sats og beløp
  await line.getByLabel('Mva-kode').selectOption('25')
  await form.getByLabel('Sum inkludert mva. (kr)').fill('1250,50')
  await expect(line.getByLabel('Beløp inkl. mva. (kr)')).toHaveValue('1250,50')
  await expect(vat).toHaveValue('250,10')
  await line.getByLabel('Mva-kode').selectOption('15')
  await expect(vat).toHaveValue('163,11')
  await expect(page.getByLabel('Posteringer')).toContainText('Debet 2711')
  await line.getByLabel('Mva-kode').selectOption('0')
  await expect(vat).toHaveValue('0')

  // Forslag mens man skriver: norsk leverandør gir konto, utenlandsk gir også mva-kode
  const suggestions = line.getByRole('group', { name: 'Forslag til konto' })
  await line.getByLabel('Beskrivelse').fill('hosting server')
  await expect(suggestions.getByRole('button', { name: /6554/ })).not.toContainText('utlandet')
  await supplier.selectOption({ label: 'Hetzner Online GmbH' })
  await expect(line.getByLabel('Kostnadskonto')).toHaveValue('')
  await suggestions.getByRole('button', { name: /6554.*Tjeneste fra utlandet/ }).click()
  await expect(line.getByLabel('Kostnadskonto')).toHaveValue('6554')
  await expect(line.getByLabel('Mva-kode')).toHaveValue('utland')

  // Originalen kan skjules og vises igjen, og det som er skrevet inn beholdes
  await shot('bilag-original-vist')
  const original = page.getByRole('region', { name: 'Originalbilag' })
  await original.getByRole('button', { name: 'Skjul' }).click()
  await expect(page.getByText('EHF-faktura', { exact: true })).toHaveCount(0)
  for (const width of [1440, 1180, 820]) {
    await page.setViewportSize({ width, height: 900 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    // På laptop står konto, mva-kode og beløp på samme rad
    const top = async (label: string) => (await line.getByLabel(label).boundingBox())!.y
    if (width >= 1180) expect(Math.abs(await top('Kostnadskonto') - await top('Beløp i norske kroner'))).toBeLessThan(2)
    await shot(`bilag-original-skjult-${width}`)
  }
  await page.setViewportSize({ width: 1440, height: 900 })
  await line.getByLabel('Mva-kode').selectOption('25')
  await expect(line.getByText('Dette ser ut som et kjøp fra utlandet.')).toBeVisible()
  await shot('bilag-original-skjult-25')
  await page.reload()
  await original.getByRole('button', { name: 'Vis originalen' }).click()
  await expect(page.getByText('EHF-faktura', { exact: true })).toBeVisible()
})

/* Oppdiktede kunder, leverandører og beløp */
test('Kunder og Leverandører viser tallene som i designet', async ({ page, request }) => {
  await newOwner(page, request)
  await page.clock.setFixedTime(new Date('2026-12-05T12:00:00+01:00'))
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  const noScroll = async () => expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)

  const customer = (id: string, name: string, more: object = {}) => ({ id, kind: 'BUSINESS', name, orgNumber: '999000029', email: 'faktura@hansen.example', addressLine: 'Industriveien 4',
    postalCode: '0000', city: 'Nordby', delivery: 'EHF', paymentTermsDays: 14, reference: null, peppolId: null, archived: false, version: 0, ...more })
  let n = 0
  const invoice = (customerId: string, number: string | null, issueDate: string, dueDate: string, total: string, more: object = {}) => ({ id: `i${++n}`, kind: 'INVOICE', status: number ? 'ISSUED' : 'DRAFT', number, customerId,
    customerName: customerId, issueDate, dueDate, total, creditedTotal: '0', delivery: 'EHF', deliveryStatus: 'SENT', overdue: false, paidTotal: '0', paidOn: null, ...more })
  const paid = (total: string, paidOn: string) => ({ paidTotal: total, paidOn })
  await page.route('**/api/v1/customers?archived=true', (r) => r.fulfill({ json: [
    customer('nordby', 'Nordby Eiendom AS', { delivery: 'EMAIL' }), customer('hansen', 'Hansen Treningssenter'), customer('fjordvik', 'Fjordvik kommune', { paymentTermsDays: 30, reference: 'Ansvar 4120' }),
    customer('ostby', 'Østby Bedrift AS'), customer('mona', 'Mona Vik', { kind: 'PERSON', orgNumber: null, email: null, delivery: 'EMAIL' }), customer('strand', 'Strand Yoga', { archived: true }),
  ] }))
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: [
    invoice('hansen', '2026-041', '2026-11-17', '2026-12-01', '6200.00', { overdue: true }),
    invoice('hansen', '2026-033', '2026-09-14', '2026-09-28', '6200.00', paid('6200.00', '2026-10-02')),
    invoice('hansen', '2026-019', '2026-05-18', '2026-06-01', '6200.00', paid('6200.00', '2026-06-05')),
    invoice('hansen', '2025-050', '2025-11-18', '2025-12-02', '999.00', paid('999.00', '2025-12-06')),
    invoice('fjordvik', '2026-046', '2026-11-30', '2026-12-30', '7200.50'),
    invoice('ostby', '2026-043', '2026-11-25', '2026-12-09', '3750.00', { creditedTotal: '1000.10' }),
    invoice('ostby', '2026-042', '2026-11-20', '2026-12-04', '1250.00', { creditedTotal: '1250.00', overdue: false }),
    invoice('ostby', 'K2026-001', '2026-11-26', '2026-11-26', '1250.00', { kind: 'CREDIT_NOTE' }),
    invoice('nordby', null, '2026-12-05', '2026-12-19', '4500.00'),
  ] }))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/kunder')
  const list = page.getByRole('region', { name: 'Liste over kunder' })
  const card = page.getByRole('region', { name: 'Valgt kunde' })
  // Forfalt først, så de som skylder penger, så resten etter navn
  await expect(list.getByRole('button', { name: /Bedrift|Privatperson/ })).toHaveText([/Hansen.*kr.6.200Forfalt/, /Fjordvik.*kr.7.200,50/, /Østby.*kr.2.749,90/, /Mona Vik/, /Nordby/])
  await expect(page.getByRole('main')).toContainText(/Kunder5Utestående.?kr.16.150,40Forfalt.?kr.6.200/)
  await expect(card).toContainText(/Fakturert i år.?kr.18.600Utestående.?kr.6.200Forfalt 1\. desember.*Betaler vanligvis etter18 dager/)
  await expect(card.getByRole('link', { name: 'Ny faktura' })).toHaveAttribute('href', '/fakturaer/ny?kunde=hansen')
  await shot('kunder-flere-1440')
  await list.getByRole('button', { name: /Østby/ }).click()
  await expect(card.getByRole('listitem')).toHaveCount(2)
  await list.getByRole('button', { name: /Mona Vik/ }).click()
  await expect(card.getByText('E-post mangler for å sende faktura.')).toBeVisible()
  await expect(card.getByText('Fakturert i år')).toHaveCount(0)
  await page.getByRole('button', { name: 'Skylder penger' }).click()
  await expect(list.getByRole('button', { name: /Bedrift|Privatperson/ })).toHaveCount(3)
  await page.getByRole('button', { name: 'Alle', exact: true }).click()
  await page.getByLabel('Søk i kunder').fill('Bjørk')
  await expect(list.getByText('Ingen treff på «Bjørk»')).toBeVisible()
  await shot('kunder-sok-1440')
  await page.getByRole('button', { name: 'Tøm søket' }).click()
  await page.setViewportSize({ width: 1180, height: 820 })
  await noScroll()
  await shot('kunder-flere-1180')
  // Under 1024 px vises enten listen eller kunden
  await page.setViewportSize({ width: 820, height: 1180 })
  await page.reload()
  await expect(list).toBeVisible()
  await expect(card).toBeHidden()
  await shot('kunder-flere-820')
  await list.getByRole('button', { name: /Hansen/ }).click()
  await expect(list).toBeHidden()
  await expect(page.getByRole('heading', { name: 'Hansen Treningssenter' })).toBeFocused()
  await noScroll()
  await shot('kunder-kunde-820')
  await page.getByRole('button', { name: 'Alle kunder' }).click()
  await expect(list).toBeVisible()

  const supplier = (id: string, name: string, more: object = {}) => ({ id, name, orgNumber: '999000029', email: 'kunde@fjelltele.example', addressLine: 'Mastveien 3', postalCode: '0000', city: 'Fjordvik',
    bankAccount: '12345678903', costAccount: '6900', archived: false, version: 0, ...more })
  const voucher = (id: string, supplierId: string, postingNumber: string | null, invoiceDate: string, dueDate: string | null, grossTotal: string, status: string) => ({ id, filename: 'a.xml', contentType: 'application/xml',
    supplierId, supplierName: supplierId, invoiceNumber: id, invoiceDate, dueDate, grossTotal, status, postingNumber, paidDate: null, receivedAt: `${invoiceDate}T10:00:00Z`, rejectedAt: null, rejectReason: null, notInvoice: false, duplicate: false })
  const vouchers = [
    voucher('v118', 'fjell', '2026-118', '2026-11-20', '2026-12-04', '499.00', 'POSTED'), voucher('v109', 'fjell', '2026-109', '2026-10-20', '2026-11-03', '499.00', 'PAID'),
    voucher('v100', 'fjell', '2026-100', '2026-10-01', '2026-11-03', '8000.00', 'REVERSED'), voucher('v124', 'solvik', '2026-124', '2026-12-01', '2026-12-15', '3500.00', 'POSTED'),
    voucher('vny', 'cloud', null, '2026-12-05', null, '199.00', 'DRAFT'), voucher('v112', 'cloud', '2026-112', '2026-11-05', null, '199.00', 'PAID'),
  ]
  await page.route('**/api/v1/suppliers?archived=true', (r) => r.fulfill({ json: [
    supplier('cloud', 'Cloudpad Ltd', { orgNumber: null, bankAccount: null, costAccount: '6553' }), supplier('fjell', 'Fjelltele AS'), supplier('solvik', 'Solvik Lokaler AS', { costAccount: '6300' }),
  ] }))
  await page.route('**/api/v1/vouchers', (r) => r.fulfill({ json: vouchers }))
  await page.route(/\/api\/v1\/vouchers\/v[a-z0-9]+$/, (r) => {
    const v = vouchers.find((x) => r.request().url().endsWith(`/${x.id}`))!
    return r.fulfill({ json: { voucher: v, bankAccount: v.id === 'v124' ? '12345678911' : '12345678903', kid: '000118200', paidAtPurchase: false, version: 1,
      lines: [{ description: 'Mobil og bredbånd', account: '6900', gross: v.grossTotal, vatRate: 25, vatAmount: '99.80', foreignService: false }] } })
  })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/leverandorer')
  const suppliers = page.getByRole('region', { name: 'Liste over leverandører' })
  const chosen = page.getByRole('region', { name: 'Valgt leverandør' })
  await expect(page.getByRole('main')).toContainText(/Leverandører3Å betale.?kr.3.999Forfalt.?kr.499/)
  await expect(chosen).toContainText(/Kjøpt for i år.?kr.998Å betale.?kr.499Forfalt 4\. desember.*Siste kjøp.?20\. november/)
  const pay = page.getByRole('region', { name: 'Betal i nettbanken' })
  await expect(pay).toContainText(/Bilag 2026-118 forfalt 4\. desember.*1234 56 78903.*000118200/)
  await expect(pay).not.toContainText('Sjekk med leverandøren')
  await shot('lev-flere-1440')
  await chosen.getByRole('button', { name: /^Åpne Bilag 2026-118/ }).click()
  const panel = page.getByRole('dialog', { name: 'Bilag 2026-118' })
  await expect(panel).toContainText('Mobil og bredbånd')
  await shot('lev-bilag-1440')
  await page.keyboard.press('Escape')
  await expect(panel).toHaveCount(0)
  // Nytt kontonummer på fakturaen kan være svindel
  await suppliers.getByRole('button', { name: /Solvik/ }).click()
  await expect(pay).toContainText(/annet enn det du har lagret.*Sjekk med leverandøren/)
  await shot('lev-annet-kontonummer')
  await pay.getByRole('button', { name: 'Marker som betalt' }).click()
  await expect(pay.getByRole('button', { name: 'Bokfør betaling' })).toBeDisabled()
  await shot('lev-bekreft-konto')
  await pay.getByLabel('Jeg har sjekket kontonummeret med leverandøren').check()
  await expect(pay.getByRole('button', { name: 'Bokfør betaling' })).toBeEnabled()
  await pay.getByRole('button', { name: 'Avbryt' }).click()
  await chosen.getByRole('button', { name: /^Åpne Bilag 2026-124/ }).click()
  await expect(page.getByRole('dialog', { name: 'Bilag 2026-124' })).toContainText('Sjekk med leverandøren før du betaler')
  await page.getByRole('button', { name: 'Lukk' }).click()
  await suppliers.getByRole('button', { name: /Cloudpad/ }).click()
  await expect(chosen.getByText('1 bilag må bokføres.')).toBeVisible()
  await expect(chosen.getByRole('link', { name: 'Gå gjennom' })).toHaveAttribute('href', '/bilag/vny')
  await page.setViewportSize({ width: 820, height: 1180 })
  await page.reload()
  await expect(suppliers).toBeVisible()
  await shot('lev-flere-820')
  await suppliers.getByRole('button', { name: /Fjelltele/ }).click()
  await noScroll()
  await shot('lev-leverandor-820')
})

test('Leverandør og kunde: skjema, betaling, arkiver og hent tilbake', async ({ page, request }) => {
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/leverandorer')
  await expect(page.getByText('Ingen leverandører ennå')).toBeVisible()
  await shot('lev-ingen-1440')
  await page.getByRole('button', { name: 'Legg til din første leverandør' }).click()
  const form = page.getByRole('form', { name: 'Ny leverandør' })
  await form.getByRole('button', { name: 'Lagre leverandør' }).click()
  await expect(form.getByRole('alert')).toHaveText('Skriv inn navnet på leverandøren.')
  await form.getByLabel('Organisasjonsnummer').fill('999000053')
  await expect(form.getByLabel('Navn')).toHaveValue('Eksempel AS')
  await form.getByRole('button', { name: /^Flere valg/ }).click()
  await form.getByLabel('Kontonummer').fill('1234 56 78901')
  await form.getByLabel('Vanlig kostnad').selectOption('6900')
  await shot('lev-skjema-1440')
  await form.getByRole('button', { name: 'Lagre leverandør' }).click()
  await expect(form.getByRole('alert')).toContainText('Kontonummeret er ikke gyldig')
  await form.getByLabel('Kontonummer').fill('1234 56 78903')
  await form.getByRole('button', { name: 'Lagre leverandør' }).click()
  const card = page.getByRole('region', { name: 'Valgt leverandør' })
  await expect(card).toContainText(/Ingen bilag ennå.*1234 56 78903.*Telefon/)
  await shot('lev-en-1440')

  // Et bokført bilag vises med det som skal betales, og betalingen bokføres herfra
  const day = (offset: number) => new Date(Date.now() + offset * 86_400_000).toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })
  const draft = await page.evaluate(async ([date, due]) => {
    const csrf = decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1] ?? '')
    const supplierId = ((await (await fetch('/api/v1/suppliers')).json()) as { id: string }[])[0].id
    const upload = async (number: string) => {
      const file = new FormData()
      file.append('file', new File([`<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>${number}</ID></Invoice>`], `${number}.xml`, { type: 'application/xml' }))
      return ((await (await fetch('/api/v1/vouchers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf }, body: file })).json()) as { voucher: { id: string } }).voucher.id
    }
    const id = await upload('T-1')
    const response = await fetch(`/api/v1/vouchers/${id}/post`, { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf, 'Content-Type': 'application/json' }, body: JSON.stringify({
      supplierId, invoiceDate: date, dueDate: due, invoiceNumber: 'T-1', bankAccount: '12345678903', grossTotal: '1250.50', paidAtPurchase: false, version: 0,
      lines: [{ description: 'Mobil', account: '6900', gross: '1250.50', vatRate: 25, vatAmount: '250.10' }] }) })
    if (!response.ok) throw new Error(await response.text())
    return upload('T-2')
  }, [day(-20), day(-2)])
  await page.reload()
  const pay = page.getByRole('region', { name: 'Betal i nettbanken' })
  await expect(pay).toContainText(/kr.1.250,50/)
  await pay.getByRole('button', { name: 'Marker som betalt' }).click()
  await shot('lev-betal-1440')
  await pay.getByRole('button', { name: 'Bokfør betaling' }).click()
  await expect(pay).toHaveCount(0)
  await expect(card).toContainText('Alt er betalt')
  await expect(card.getByRole('listitem')).toContainText('Betalt')

  // Betalingen vises med samme dato og kontonummer på bilaget, uten å laste siden på nytt
  const paidText = day(0).split('-').reverse().join('.')
  await card.getByRole('listitem').getByRole('button').click()
  await expect(page.getByRole('dialog')).toContainText('Betalt')
  await page.getByRole('dialog').getByRole('link', { name: 'Åpne i Bilag og kjøp' }).click()
  const main = page.getByRole('main')
  await expect(main).toContainText(new RegExp(`Fakturanummer.?T-1.*Kontonummer.?1234 56 78903.*Betalingsdato.?${paidText}`))
  await expect(main.getByRole('group', { name: 'Ført på' })).toContainText(/6900 .*25 % mva\. · kr.250,10.*kr.1.250,50/)
  await shot('bilag-betalt-1440')
  await page.getByRole('link', { name: '← Bilag og kjøp' }).click()
  await page.getByRole('tab', { name: /^Betalt/ }).click()
  await expect(main).toContainText(new RegExp(`Kontonummer.?1234 56 78903.*Betalt.?${paidText}`))
  await shot('bilagsliste-betalt-1440')
  await page.goto('/leverandorer')

  // Arkivert kan hentes tilbake
  await card.getByRole('button', { name: 'Flere handlinger' }).click()
  await page.getByRole('button', { name: 'Arkiver leverandøren' }).click()
  await expect(card.getByText('Arkivert', { exact: true })).toBeVisible()
  await card.getByRole('button', { name: 'Hent tilbake' }).click()
  await expect(card.getByRole('button', { name: 'Endre' })).toBeVisible()

  await page.goto('/kunder')
  await expect(page.getByText('Ingen kunder ennå')).toBeVisible()
  await shot('kunder-ingen-1440')
  await page.getByRole('button', { name: 'Legg til din første kunde' }).click()
  const customer = page.getByRole('form', { name: 'Ny kunde' })
  await customer.getByLabel('Organisasjonsnummer').fill('999000053')
  await expect(customer.getByText('Funnet i Enhetsregisteret. Navn og adresse er fylt ut.')).toBeVisible()
  await expect(customer.getByRole('button', { name: /^Flere valg/ })).toContainText('14 dagers frist · EHF')
  await shot('kunder-funnet-1440')
  await customer.getByRole('button', { name: 'Lagre kunde' }).click()
  await expect(page.getByRole('link', { name: 'Lag den første fakturaen' })).toBeVisible()
  await shot('kunder-en-1440')
  await page.getByRole('link', { name: 'Lag den første fakturaen' }).click()
  await expect(page.getByLabel('Kunde', { exact: true }).locator('option:checked')).toHaveText('Eksempel AS')

  // «Vanlig kostnad» og tidligere bilag foreslås på neste bilag fra leverandøren
  await page.goto(`/bilag/${draft}`)
  await page.getByRole('combobox', { name: 'Leverandør', exact: true }).selectOption({ index: 1 })
  await expect(page.getByRole('group', { name: 'Forslag til konto' }).getByRole('button', { name: /6900/ })).toBeVisible()
})

test('Delvis kreditert faktura viser det som gjenstår, og listene får plass på iPad', async ({ page, request }) => {
  await newOwner(page, request)
  const id = '00000001-0000-4000-8000-000000000000'
  const summary = { id, kind: 'INVOICE', status: 'ISSUED', number: '2026-045', customerId: 'k', customerName: 'Fjordvik kommune, avdeling for kultur og oppvekst', issueDate: '2026-01-02', dueDate: '2026-01-16',
    total: 11875.5, creditedTotal: 2375, delivery: 'EMAIL', deliveryStatus: 'SENT', overdue: true, paidTotal: 0, paidOn: null }
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: [summary] }))
  await page.route(`**/api/v1/invoices/${id}`, (r) => r.fulfill({ json: { ...summary, creditsInvoiceId: null, creditsNumber: null, creditReason: null,
    creditNotes: [{ id: 'n', number: 'K2026-002', issueDate: '2026-01-05', total: 2375 }], customerOrgNumber: null, customerEmail: null, customerAddress: null, deliveryDate: null, deliveryPlace: null,
    buyerReference: null, note: null, subtotal: 9500.4, vatTotal: 2375.1, lines: [], vat: [], journalReference: '2026-1', issuedAt: null, version: 1, sending: null } }))
  await page.route('**/api/v1/services', (r) => r.fulfill({ json: [{ id: 's', name: 'Drift og vedlikehold, per måned', unit: 'måned', unitPrice: 690, vatCode: '6', vatLabel: 'Unntatt', revenueAccount: '3200', archived: false, version: 0 }] }))
  await page.goto(`/fakturaer/${id}`)
  await expect(page.getByText(/^Forfall 16\.01\.2026 · kr.9.500,50$/)).toBeVisible()
  await expect(page.getByRole('main')).toContainText(/Kreditert.?−kr.2.375Å betale.?kr.9.500,50/)
  await expect(page.getByRole('link', { name: 'Se bokføringen i hovedboken' })).toHaveAttribute('href', '/regnskap?fane=hb')

  await page.setViewportSize({ width: 820, height: 1180 })
  const fits = async () => expect(await page.locator('section:has(> table)').evaluate((e) => e.scrollWidth - e.clientWidth)).toBeLessThanOrEqual(0)
  await page.goto('/fakturaer')
  await page.getByPlaceholder('Søk kunde, nr. eller beløp').fill('11 875,50')
  await expect(page.getByRole('link', { name: '2026-045' })).toBeVisible()
  await fits()
  await page.goto('/tjenester')
  await expect(page.getByRole('button', { name: /^Arkiver/ })).toBeVisible()
  await fits()
})

test('Oversikt med mange gjøremål blir ikke høy, og summen på bilaget følger med til linjen', async ({ page, request }) => {
  await newOwner(page, request)
  const shot = (name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png`, fullPage: true }) : undefined)
  const invoice = { kind: 'INVOICE', status: 'ISSUED', customerId: 'k', customerName: 'Fjord AS', issueDate: '2026-01-02', dueDate: '2026-01-16', total: 1000, creditedTotal: 0, delivery: 'EMAIL', deliveryStatus: 'SENT', overdue: true, paidTotal: 0, paidOn: null }
  await page.route('**/api/v1/invoices', (r) => r.fulfill({ json: [...Array.from({ length: 12 }, (_, i) => ({ ...invoice, id: `f${i}`, number: `2026-${i + 1}` })),
    { ...invoice, id: 'u', number: null, status: 'DRAFT', overdue: false, deliveryStatus: null }] }))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/')
  const todo = page.getByRole('region', { name: 'Gjøremål' })
  await expect(todo.getByRole('link', { name: /^Følg opp faktura/ })).toHaveCount(12)
  for (const name of ['Gjøremål', 'Inntekter, kostnader og resultat']) expect((await page.getByRole('region', { name }).boundingBox())!.height).toBeLessThanOrEqual(400)
  await todo.getByRole('link', { name: /^Fullfør fakturautkastet/ }).scrollIntoViewIfNeeded()
  await expect(todo.getByRole('link', { name: /^Fullfør fakturautkastet/ })).toBeInViewport()
  await shot('oversikt-mange-gjoremal')
  await todo.getByLabel('Vis gjøremål').selectOption('Utkast')
  await expect(todo.getByRole('link')).toHaveCount(1)

  // Avlesingen kan ha funnet et annet beløp på linjen enn det brukeren skriver som sum
  const id = await page.evaluate(async () => {
    const csrf = decodeURIComponent(document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1] ?? '')
    const file = new FormData()
    file.append('file', new File(['<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>U-1</ID></Invoice>'], 'u.xml', { type: 'application/xml' }))
    return ((await (await fetch('/api/v1/vouchers', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrf }, body: file })).json()) as { voucher: { id: string } }).voucher.id
  })
  // Bilaget mangler lagret avlesing, som bilag fra før, og leses når det åpnes
  await page.route(`**/api/v1/vouchers/${id}`, async (r) => {
    const response = await r.fetch()
    await r.fulfill({ response, json: { ...(await response.json()), reading: null } })
  })
  await page.route('**/api/v1/vouchers/*/extract', (r) => r.fulfill({ json: { source: 'PDF', fields: { supplierName: { value: 'Cloudpad Ltd', confidence: 'CHECK' } },
    lines: [{ description: 'Subscription', net: '29.00', gross: '29.00', vatRate: 0, vatAmount: '0' }], warnings: [] } }))
  await page.goto(`/bilag/${id}`)
  const line = page.getByRole('group', { name: 'Bilagslinje 1' })
  await expect(line.getByLabel('Beløp inkl. mva. (kr)')).toHaveValue('29.00')
  await line.getByLabel('Mva-kode').selectOption('utland')
  await page.getByLabel('Sum inkludert mva. (kr)').fill('312,40')
  await expect(line.getByLabel('Beløp i norske kroner')).toHaveValue('312,40')
})
