import { api } from './client'

export type MailProvider = 'ONE_COM' | 'GMAIL' | 'ZOHO_EU' | 'OTHER'
export type FetchMode = 'ALL' | 'KNOWN_SUPPLIERS'

export interface MailConnection {
  connected: boolean
  provider: MailProvider | null
  email: string | null
  username: string | null
  imapHost: string | null
  imapPort: number | null
  smtpHost: string | null
  smtpPort: number | null
  fetchEnabled: boolean
  fetchMode: FetchMode
  sendEnabled: boolean
  lastCheckedAt: string | null
  lastResult: string | null
  lastOk: boolean | null
  version: number | null
}

export interface MailConnectionInput {
  provider: MailProvider
  email: string
  username?: string
  /** Tomt ved endring = behold lagret passord */
  password: string
  imapHost?: string
  imapPort?: number
  smtpHost?: string
  smtpPort?: number
  fetchEnabled: boolean
  fetchMode: FetchMode
  sendEnabled: boolean
  version: number | null
}

export interface EhfConnection {
  connected: boolean
  apiKeyHint: string | null
  recommandCompany: string | null
  playground: boolean | null
  verified: boolean | null
  connectedAt: string | null
  version: number | null
  /** EHF sendt via egen konto denne måneden (testmiljø teller ikke) */
  usedThisMonth: number
  monthlyLimit: number
  /** Recommand sender kvittering direkte; ellers sjekkes det hvert 10. minutt */
  webhook: boolean
}

export const connectionsApi = {
  ehf: () => api<EhfConnection>('/api/v1/connections/ehf'),
  saveEhf: (apiKey: string, apiSecret: string) => api<EhfConnection>('/api/v1/connections/ehf', { method: 'PUT', body: { apiKey, apiSecret } }),
  setEhfLimit: (monthlyLimit: number) => api<EhfConnection>('/api/v1/connections/ehf/limit', { method: 'POST', body: { monthlyLimit } }),
  removeEhf: () => api<EhfConnection>('/api/v1/connections/ehf/remove', { method: 'POST' }),
  mail: () => api<MailConnection>('/api/v1/connections/mail'),
  saveMail: (input: MailConnectionInput) => api<MailConnection>('/api/v1/connections/mail', { method: 'PUT', body: input }),
  removeMail: () => api<MailConnection>('/api/v1/connections/mail/remove', { method: 'POST' }),
  fetchMail: () => api<{ messages: number; vouchers: number; result: string }>('/api/v1/connections/mail/fetch', { method: 'POST' }),
}
