import { api } from './client'

export type FlagState = 'OFF' | 'ONLY_ME' | 'SELECTED' | 'ALL'
export type Decision = 'APPROVED' | 'REJECTED'
export type OperationsFlag = { key: string; description: string; state: FlagState; orgNumbers: string[]; updatedAt: string | null }
export type AccountAction = 'block' | 'unblock' | 'unlock' | 'logout' | 'delete'

export interface OperationsAccount {
  status: 'ACTIVE' | 'LOCKED' | 'DISABLED'
  lockedUntil: string | null
  lastLoginAt: string | null
  passkey: boolean
  totp: boolean
  sessions: number
  ehfThisMonth: number
}

export interface OperationsCompany {
  orgNumber: string
  name: string
  status: 'PENDING' | Decision
  own: boolean
  account: OperationsAccount | null
  /** Bare mens kontoen venter: for å sjekke at søkeren er innehaver */
  applicant: { fullName: string; email: string; legalForm: string; registeredAt: string } | null
}

export interface OperationsRecovery {
  id: string
  orgNumber: string
  companyName: string
  /** Bare mens personen skal ringes */
  fullName: string | null
  status: 'REQUESTED' | 'WAITING' | 'READY' | 'COMPLETED' | 'STOPPED' | 'EXPIRED'
  requestedAt: string
  confirmedAt: string | null
  readyAt: string | null
  linkExpiresAt: string | null
  finishedAt: string | null
  stoppedBy: 'USER' | 'OPERATOR' | 'REJECTED' | 'ATTEMPTS' | null
}

export interface OperationsEvent {
  id: number
  occurredAt: string
  type: string
  companyName: string | null
  detail: string | null
}

export interface OperationsJob {
  key: string
  name: string
  schedule: string
  lastRun: string | null
  lastResult: string | null
  ok: boolean
  running: boolean
  nextRun: string | null
}

export interface OperationsDashboard {
  recoveries: OperationsRecovery[]
  companies: OperationsCompany[]
  flags: OperationsFlag[]
  events: OperationsEvent[]
  security: { failedLoginsToday: number; lockouts24h: number; lockedNow: number; blockedNow: number; rateLimited: number; rateLimitedAddresses: number }
  notice: { maintenance: boolean; banner: string | null }
  deliveries: {
    sentToday: number; ehfSentMonth: number; emailSentToday: number; queued: number; failed: number; manual: number
    failing: { companyName: string; channel: 'EHF' | 'EMAIL'; attempts: number; updatedAt: string; nextAttemptAt: string | null }[]
  }
  outbox: {
    pending: number; retrying: number; processedToday: number
    items: { id: number; eventType: string; companyName: string | null; createdAt: string; attempts: number; errorReference: string | null; availableAt: string }[]
  }
  jobs: OperationsJob[]
  integrations: { name: string; detail: string; demo: boolean }[]
  demoValues: { name: string; whatToDo: string }[]
  server: {
    version: string; environment: string; java: string; postgres: string; startedAt: string
    heapUsedMb: number; heapMaxMb: number; databaseMb: number; migrations: number; lastMigrationAt: string | null
  }
  backup: { configured: boolean; lastSuccess: string | null; lastRestoreTest: string | null }
}

export type EventCategory = 'accounts' | 'flags' | 'maintenance' | 'jobs' | 'logins'

export const operationsApi = {
  enroll: (token: string) => api('/api/v1/auth/operator-enrollment', { body: { token } }),
  dashboard: () => api<OperationsDashboard>('/api/v1/operations'),
  /** Driftsloggen bakover i tid. {@code before} er id-en til den eldste hendelsen du har. */
  events: (before?: number, category?: EventCategory) => {
    const q = new URLSearchParams()
    if (before !== undefined) q.set('before', String(before))
    if (category) q.set('category', category)
    return api<{ events: OperationsEvent[]; more: boolean }>(`/api/v1/operations/events${q.size ? `?${q}` : ''}`)
  },
  review: (orgNumber: string, decision: Decision) =>
    api<void>('/api/v1/operations/review', { body: { orgNumber, decision } }),
  changeFlag: (key: string, state: FlagState, orgNumbers: string[]) =>
    api<void>('/api/v1/operations/feature', { body: { key, state, orgNumbers } }),
  account: (orgNumber: string, action: AccountAction) =>
    api<void>(`/api/v1/operations/accounts/${orgNumber}/${action}`, { method: 'POST' }),
  /** Krever at driftskontoens passkey nettopp er brukt. Koden kan ikke hentes igjen. */
  confirmRecovery: (id: string) => api<{ code: string; readyAt: string }>(`/api/v1/operations/recoveries/${id}/confirm`, { method: 'POST' }),
  stopRecovery: (id: string) => api<void>(`/api/v1/operations/recoveries/${id}/stop`, { method: 'POST' }),
  maintenance: (maintenance: boolean, banner: string | null) =>
    api<void>('/api/v1/operations/maintenance', { body: { maintenance, banner } }),
  retryOutbox: (id: number) => api<void>(`/api/v1/operations/outbox/${id}/retry`, { method: 'POST' }),
  runJob: (key: string) => api<void>(`/api/v1/operations/jobs/${key}/run`, { method: 'POST' }),
}
