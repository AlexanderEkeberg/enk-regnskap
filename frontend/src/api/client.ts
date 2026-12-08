/**
 * Felles fetch mot API-et. Sender CSRF-token (fra cookien XSRF-TOKEN) på alt som endrer noe,
 * og gjør feil om til {@link ApiError} med fast kode og norsk melding fra serveren.
 */
export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly errorId?: string

  constructor(status: number, code: string, message: string, errorId?: string) {
    super(message)
    this.status = status
    this.code = code
    this.errorId = errorId
  }
}

/** Serveren krever at brukeren bekrefter at det er hen (gjelder i 5 minutter) */
export const needsStepUp = (e: unknown) => e instanceof ApiError && e.code === 'STEP_UP_REQUIRED'

function readCookie(name: string): string | undefined {
  return document.cookie
    .split('; ')
    .find((c) => c.startsWith(name + '='))
    ?.slice(name.length + 1)
}

async function csrfToken(): Promise<string> {
  let token = readCookie('XSRF-TOKEN')
  if (!token) {
    await fetch('/api/v1/auth/csrf', { credentials: 'same-origin' })
    token = readCookie('XSRF-TOKEN')
  }
  return token ? decodeURIComponent(token) : ''
}

/** Lyttere som får beskjed når økten er låst eller utløpt (brukes av appen for å vise låseskjerm). */
type SessionListener = (code: 'SESSION_LOCKED' | 'SESSION_EXPIRED') => void
const sessionListeners = new Set<SessionListener>()
export function onSessionProblem(listener: SessionListener): () => void {
  sessionListeners.add(listener)
  return () => sessionListeners.delete(listener)
}

export async function api<T>(path: string, options: { method?: 'GET' | 'POST' | 'PUT' | 'DELETE'; body?: unknown } = {}): Promise<T> {
  const method = options.method ?? (options.body === undefined ? 'GET' : 'POST')
  const headers: Record<string, string> = { Accept: 'application/json' }
  const multipart = options.body instanceof FormData
  if (options.body !== undefined && !multipart) {
    headers['Content-Type'] = 'application/json'
  }
  if (method !== 'GET') {
    headers['X-XSRF-TOKEN'] = await csrfToken()
  }
  let response: Response
  try {
    response = await fetch(path, {
      method,
      headers,
      credentials: 'same-origin',
      body: multipart ? options.body as FormData : JSON.stringify(options.body),
    })
  } catch {
    throw new ApiError(0, 'NETWORK', 'Får ikke kontakt med serveren. Sjekk nettforbindelsen og prøv igjen.')
  }
  const text = await response.text()
  if (!response.ok) throw failure(response.status, text)
  return (text ? safeParse(text) : undefined) as T
}

/** Laster ned en fil, men gir {@link ApiError} i stedet for en feilside når serveren avviser. */
export async function download(path: string): Promise<void> {
  let response: Response
  try {
    response = await fetch(path, { credentials: 'same-origin' })
  } catch {
    throw new ApiError(0, 'NETWORK', 'Får ikke kontakt med serveren. Sjekk nettforbindelsen og prøv igjen.')
  }
  if (!response.ok) throw failure(response.status, await response.text())
  const url = URL.createObjectURL(await response.blob())
  const link = document.createElement('a')
  link.href = url
  link.download = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1] ?? 'eksport'
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 60_000)
}

function failure(status: number, text: string): ApiError {
  const json = text ? safeParse(text) : undefined
  const code = typeof json?.code === 'string' ? json.code : 'HTTP_' + status
  const message = typeof json?.message === 'string' ? json.message : 'Noe gikk galt. Prøv igjen om litt.'
  if (code === 'SESSION_LOCKED' || code === 'SESSION_EXPIRED') {
    sessionListeners.forEach((l) => l(code))
  }
  return new ApiError(status, code, message, typeof json?.errorId === 'string' ? json.errorId : undefined)
}

function safeParse(text: string): Record<string, unknown> | undefined {
  try {
    return JSON.parse(text) as Record<string, unknown>
  } catch {
    return undefined
  }
}
