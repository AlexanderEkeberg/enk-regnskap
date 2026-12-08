import { api } from './client'

export interface Company {
  orgNumber: string
  name: string
  legalForm: string
  vatRegistered: boolean
}

type CompanyStatus = 'PENDING' | 'APPROVED' | 'REJECTED'

export type Onboarding = { status: 'MISSING'; company: null } |
  { status: CompanyStatus; company: Company }

/** Sider som bare har eksempeldata ennå. Hver slås på med egen bryter i /drift. */
export interface SketchPages {
  recurringInvoices: boolean
  timesheets: boolean
  driving: boolean
  yearEnd: boolean
  notifications: boolean
}

export const companyApi = {
  features: () => api<{ activity: boolean; setupGuide: boolean; demoPages: boolean; customers: boolean; suppliers: boolean; services: boolean; accounting: boolean; invoices: boolean; vouchers: boolean; voucherExtraction: boolean; foreignServices: boolean; currencies: boolean; mail: boolean; saft: boolean; vatReturns: boolean; deadlines: boolean } & SketchPages>('/api/v1/company/features'),
  activity: () => api<{ events: number }>('/api/v1/company/activity'),
  onboarding: () => api<Onboarding>('/api/v1/company/onboarding'),
  lookup: (orgNumber: string) => api<Company & { source: string }>('/api/v1/company/lookup', { body: { orgNumber } }),
  register: (orgNumber: string) => api<Company & { status: CompanyStatus }>('/api/v1/company/onboarding', { body: { orgNumber } }),
}
