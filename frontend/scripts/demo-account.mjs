import { randomBytes, randomUUID } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'
import { request } from '@playwright/test'

const appUrl = 'https://localhost'
const mailUrl = 'http://localhost:8025'
const email = `test-${randomUUID().slice(0, 12)}@example.test`
const password = randomBytes(18).toString('base64url')
const browser = await request.newContext({ baseURL: appUrl, ignoreHTTPSErrors: true })

async function post(path, data) {
  await browser.get('/api/v1/auth/csrf')
  const { cookies } = await browser.storageState()
  const csrf = cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')?.value
  if (!csrf) throw new Error('Fikk ikke sikkerhetscookie fra den lokale appen.')
  const response = await browser.post(path, { headers: { 'X-XSRF-TOKEN': decodeURIComponent(csrf) }, data })
  if (!response.ok()) throw new Error(`Den lokale appen svarte med HTTP ${response.status()}.`)
}

async function verificationCode() {
  for (let attempt = 0; attempt < 20; attempt++) {
    const response = await browser.get(`${mailUrl}/api/v1/search`, { params: { query: `to:${email}` } })
    if (!response.ok()) throw new Error('Fikk ikke lest e-posten i lokal Mailpit.')
    const { messages } = await response.json()
    const code = messages?.find(({ Subject }) => Subject.startsWith('Bekreftelseskode: '))
      ?.Subject.match(/[0-9]{6}$/)?.[0]
    if (code) return code
    await delay(500)
  }
  throw new Error('Fant ingen e-postkode i Mailpit.')
}

try {
  // Bekreft at den lokale Mailpit-tjenesten kjører før kontoen opprettes.
  if (!(await browser.get(`${mailUrl}/api/v1/messages`)).ok()) {
    throw new Error('Start den lokale Docker-stakken med Mailpit først.')
  }
  await post('/api/v1/auth/register', { fullName: 'Testbruker Regnskap', email, password })
  await post('/api/v1/auth/verify-email', { code: await verificationCode() })
  console.log(JSON.stringify({ url: appUrl, email, password }, null, 2))
} catch (error) {
  if (error instanceof Error && /HTTP [1-5][0-9]{2}|lokal|Mailpit/.test(error.message)) {
    console.error(error.message)
  } else {
    console.error('Start den lokale Docker-stakken og prøv igjen.')
  }
  process.exitCode = 1
} finally {
  await browser.dispose()
}
