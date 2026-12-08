import { execFile } from 'node:child_process'
import { randomInt, randomUUID } from 'node:crypto'
import { promisify } from 'node:util'
import { deflateSync } from 'node:zlib'
import { expect, test } from '@playwright/test'
import type { APIRequestContext, Browser, Page } from '@playwright/test'

/*
 * Sikkerhetsprøver mot den kjørende appen, utenfra som en angriper ville gjort:
 * uten innlogging, uten CSRF-token, med et annet foretaks id-er, med falske filer og med felt som ikke skal kunne settes.
 */

const run = promisify(execFile)
const mailpit = process.env.MAILPIT_URL ?? 'http://localhost:8025'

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

async function newOwner(browser: Browser, request: APIRequestContext): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true })
  const page = await context.newPage()
  const cdp = await context.newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true },
  })
  const email = `sikkerhet-${randomUUID()}@example.test`
  await page.goto('/opprett-konto')
  await page.getByLabel('Fullt navn').fill('Sikker Testesen')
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
  const sql = `UPDATE companies SET approval_status = 'APPROVED', vat_registered = true WHERE org_number = '${org}'`
  await run('docker', ['compose', '-f', '../infra/docker-compose.yml', 'exec', '-T', 'db', 'sh', '-c',
    `psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "${sql}"`])
  await page.reload()
  await expect(page.getByRole('heading', { name: /, Sikker$/ })).toBeVisible()
  return page
}

interface Reply { status: number; text: string }

/** Kaller API-et fra innsiden av siden, med brukerens økt. `csrf: false` sender ikke CSRF-tokenet. */
async function call(page: Page, method: string, url: string, body?: unknown, csrf = true): Promise<Reply> {
  return page.evaluate(async ({ method, url, body, csrf }) => {
    const cookie = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.slice(11)
    const headers: Record<string, string> = {}
    if (csrf && cookie) headers['X-XSRF-TOKEN'] = decodeURIComponent(cookie)
    let payload: BodyInit | undefined
    if (body instanceof Array && body[0] === 'FILE') {
      const form = new FormData()
      form.append('file', new Blob([body[2] as string], { type: body[3] as string }), body[1] as string)
      payload = form
    } else if (body !== undefined) {
      headers['Content-Type'] = 'application/json'
      payload = typeof body === 'string' ? body : JSON.stringify(body)
    }
    const res = await fetch(url, { method, headers, body: payload, credentials: 'same-origin' })
    return { status: res.status, text: await res.text() }
  }, { method, url, body, csrf })
}

/** PDF med én side. Med stort innhold blir filen liten, men enorm når den pakkes ut. */
function pdf(content: Buffer) {
  const packed = deflateSync(content, { level: 9 })
  return Buffer.concat([
    Buffer.from(`%PDF-1.4
1 0 obj
<< /Type /Catalog /Pages 2 0 R >>
endobj
2 0 obj
<< /Type /Pages /Kids [3 0 R] /Count 1 >>
endobj
3 0 obj
<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>
endobj
5 0 obj
<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>
endobj
4 0 obj
<< /Length ${packed.length} /Filter /FlateDecode >>
stream
`), packed, Buffer.from('\nendstream\nendobj\ntrailer\n<< /Size 6 /Root 1 0 R >>\n%%EOF')])
}

const leaks = (text: string) => /Exception|\bat no\.aeregnskap|org\.springframework|SQLState|PSQLException|stack/i.test(text)

test('sikkerhet: innlogging, CSRF, skille mellom foretak, filer og feilmeldinger', async ({ browser, request }) => {
  test.setTimeout(180_000)

  // 1. Uten innlogging er alt stengt
  for (const url of ['/api/v1/vouchers', '/api/v1/customers', '/api/v1/suppliers', '/api/v1/invoices', '/api/v1/services',
    '/api/v1/accounting/journal', '/api/v1/accounting/journal.csv', '/api/v1/accounting/vat', '/api/v1/company', '/api/v1/connections/mail', '/api/v1/operations']) {
    const res = await request.get(url)
    expect(res.status(), url).toBeGreaterThanOrEqual(401)
    expect(res.status(), url).toBeLessThanOrEqual(403)
    expect(leaks(await res.text()), url).toBe(false)
  }
  const unknown = await request.get('/api/v1/finnes-ikke')
  expect([401, 403, 404]).toContain(unknown.status())

  const a = await newOwner(browser, request)
  const b = await newOwner(browser, request)

  // Økt-cookien kan ikke leses av JavaScript og sendes ikke på tvers av nettsteder
  const session = (await a.context().cookies()).find((c) => c.name === 'regnskap_session')
  expect(session?.httpOnly).toBe(true)
  expect(session?.secure).toBe(true)
  expect(session?.sameSite).toBe('Strict')

  // 2. Data i foretak A
  const service = JSON.parse((await call(a, 'POST', '/api/v1/services', { name: 'Hemmelig tjeneste', unit: 'time', unitPrice: '1000.00', vatCode: '3' })).text)
  const supplierRes = await call(a, 'POST', '/api/v1/suppliers', { orgNumber: null, name: 'Hemmelig leverandør', email: null, addressLine: null, postalCode: null, city: null })
  expect([200, 201]).toContain(supplierRes.status)
  const supplier = JSON.parse(supplierRes.text)
  const upload = await call(a, 'POST', '/api/v1/vouchers', ['FILE', 'faktura.xml', '<Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>X</ID></Invoice>', 'application/xml'])
  expect([200, 201]).toContain(upload.status)
  const voucher = JSON.parse(upload.text).voucher.id as string

  // 3. CSRF: endringer uten token avvises
  expect((await call(a, 'POST', '/api/v1/services', { name: 'Uten token', unit: 'time', unitPrice: '1', vatCode: '3' }, false)).status).toBe(403)
  expect((await call(a, 'POST', '/api/v1/vouchers/reject', { ids: [voucher], reason: 'OTHER' }, false)).status).toBe(403)

  // 4. Foretak B kan verken se, endre eller avvise A sine data
  const attempts: Array<[string, string, unknown?]> = [
    ['GET', `/api/v1/vouchers/${voucher}`], ['GET', `/api/v1/vouchers/${voucher}/file`],
    ['GET', `/api/v1/vouchers/${voucher}/preview`], ['GET', `/api/v1/vouchers/${voucher}/preview/1`],
    ['POST', `/api/v1/vouchers/${voucher}/extract`], ['PUT', `/api/v1/vouchers/${voucher}`, { version: 0, lines: [], paidAtPurchase: false }],
    ['POST', '/api/v1/vouchers/reject', { ids: [voucher], reason: 'OTHER' }], ['POST', '/api/v1/vouchers/restore', { ids: [voucher] }],
    ['GET', `/api/v1/services/${service.id}`], ['PUT', `/api/v1/services/${service.id}`, { name: 'Overtatt', unit: 'time', unitPrice: '1', vatCode: '3', version: service.version }],
    ['POST', `/api/v1/services/${service.id}/archive`],
    ['GET', `/api/v1/suppliers/${supplier.id}`], ['POST', `/api/v1/suppliers/${supplier.id}/archive`], ['POST', `/api/v1/suppliers/${supplier.id}/restore`],
  ]
  for (const [method, url, body] of attempts) {
    const res = await call(b, method, url, body)
    expect([403, 404, 405], `${method} ${url} → ${res.status}`).toContain(res.status)
    expect(res.text, url).not.toContain('Hemmelig')
    expect(leaks(res.text), url).toBe(false)
  }
  for (const url of ['/api/v1/vouchers', '/api/v1/services', '/api/v1/suppliers', '/api/v1/accounting/journal', '/api/v1/company/activity']) {
    const res = await call(b, 'GET', url)
    expect([200, 404], url).toContain(res.status)
    expect(res.text, url).not.toContain('Hemmelig')
    expect(res.text, url).not.toContain(voucher)
  }
  // A ser fortsatt sitt eget, uendret
  expect(JSON.parse((await call(a, 'GET', `/api/v1/vouchers/${voucher}`)).text).voucher.status).toBe('DRAFT')

  // 5. Foretaks-id fra klienten ignoreres
  const sneaky = await call(b, 'POST', '/api/v1/services', { name: 'Sniker inn', unit: 'time', unitPrice: '1.00', vatCode: '3', companyId: randomUUID(), company_id: randomUUID() })
  expect([200, 201, 400]).toContain(sneaky.status)
  expect((await call(a, 'GET', '/api/v1/services')).text).not.toContain('Sniker inn')

  // 6. En vanlig bruker når aldri driftssidene
  for (const url of ['/api/v1/operations', '/api/v1/operations/events']) {
    expect((await call(a, 'GET', url)).status, url).toBe(403)
  }
  expect((await call(a, 'POST', '/api/v1/operations/feature', { key: 'bilag', state: 'ALL' })).status).toBe(403)

  // 7. Filer: HTML forkledd som PDF avvises, og filnavn kan ikke inneholde mapper
  const html = await call(a, 'POST', '/api/v1/vouchers', ['FILE', 'faktura.pdf', '<html><script>alert(1)</script></html>', 'application/pdf'])
  expect(html.status).toBe(400)
  const svg = await call(a, 'POST', '/api/v1/vouchers', ['FILE', 'logo.svg', '<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>', 'image/svg+xml'])
  expect(svg.status).toBe(400)
  const xxe = await call(a, 'POST', '/api/v1/vouchers', ['FILE', '../../etc/passwd.xml',
    '<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"><ID>&e;</ID></Invoice>', 'application/xml'])
  if (xxe.status < 300) {
    const created = JSON.parse(xxe.text).voucher
    expect(created.filename).not.toContain('/')
    const read = await call(a, 'POST', `/api/v1/vouchers/${created.id}/extract`)
    expect(read.text).not.toContain('root:')
    const file = await a.request.get(`/api/v1/vouchers/${created.id}/file`)
    expect(file.headers()['content-disposition']).toMatch(/^attachment/)
    expect(file.headers()['x-content-type-options']).toBe('nosniff')
  } else {
    expect(xxe.status).toBe(400)
  }

  // En vanlig PDF leses i egen prosess. En som pakkes ut til 400 MB tekst, stoppes uten at appen går ned.
  const token = (await a.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? ''
  const uploadPdf = async (name: string, buffer: Buffer) => {
    const res = await a.request.post('/api/v1/vouchers', {
      headers: { 'X-XSRF-TOKEN': decodeURIComponent(token) }, multipart: { file: { name, mimeType: 'application/pdf', buffer } }, timeout: 60_000,
    })
    expect([200, 201], name).toContain(res.status())
    return (await res.json() as { voucher: { id: string } }).voucher.id
  }
  const normal = await uploadPdf('vedlegg.pdf', pdf(Buffer.from('BT /F1 12 Tf 50 700 Td (Fakturanummer: 4711) Tj ET')))
  expect(JSON.parse((await call(a, 'GET', `/api/v1/vouchers/${normal}/preview`)).text).pages).toBe(1)
  expect((await call(a, 'POST', `/api/v1/vouchers/${normal}/extract`)).text).toContain('4711')
  const started = (await run('docker', ['inspect', 'regnskap-app-1', '--format', '{{.State.StartedAt}} {{.RestartCount}}'])).stdout
  const bomb = await uploadPdf('vedlegg2.pdf', pdf(Buffer.alloc(400 * 1024 * 1024, 'BT /F1 12 Tf (AAAAAAAAAAAAAAAA) Tj ET ')))
  expect((await call(a, 'POST', `/api/v1/vouchers/${bomb}/extract`)).status).toBe(200)
  expect((await call(a, 'GET', '/api/v1/vouchers')).status).toBe(200)
  expect((await run('docker', ['inspect', 'regnskap-app-1', '--format', '{{.State.StartedAt}} {{.RestartCount}}'])).stdout).toBe(started)

  // 8. Ugyldige data gir 400 uten interne detaljer, aldri 500
  const bad: Array<[string, string, unknown]> = [
    ['POST', '/api/v1/services', '{"name": '],
    ['POST', '/api/v1/services', { name: 'x', unit: 'time', unitPrice: '-5', vatCode: '3' }],
    ['POST', '/api/v1/services', { name: 'x', unit: 'time', unitPrice: '1e400', vatCode: '3' }],
    ['POST', '/api/v1/services', { name: 'x'.repeat(5000), unit: 'time', unitPrice: '1', vatCode: '3' }],
    ['POST', '/api/v1/services', { name: 'x', unit: 'lysår', unitPrice: '1', vatCode: '99' }],
    ['GET', '/api/v1/vouchers/ikke-en-uuid', undefined],
    ['GET', `/api/v1/invoices/${randomUUID()}`, undefined],
    ['POST', '/api/v1/vouchers/reject', { ids: Array.from({ length: 500 }, () => randomUUID()) }],
    ['POST', '/api/v1/vouchers/reject', { ids: ["'; DROP TABLE vouchers; --"] }],
  ]
  for (const [method, url, body] of bad) {
    const res = await call(a, method, url, body)
    expect(res.status, `${method} ${url} ${String(JSON.stringify(body)).slice(0, 60)}`).toBeGreaterThanOrEqual(400)
    expect(res.status, `${method} ${url} ${String(JSON.stringify(body)).slice(0, 60)}`).toBeLessThan(500)
    expect(leaks(res.text), url).toBe(false)
  }

  // 9. Sikkerhetsheadere på siden
  const home = await a.request.get('/')
  const headers = home.headers()
  expect(headers['content-security-policy']).toContain("frame-ancestors 'none'")
  expect(headers['x-frame-options']).toBe('DENY')
  expect(headers['strict-transport-security']).toContain('max-age=')
})
