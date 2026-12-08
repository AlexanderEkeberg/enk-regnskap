import { api } from './client'

export type CustomerKind = 'BUSINESS' | 'PERSON'
export type Delivery = 'EHF' | 'EMAIL'

export interface Customer {
  id: string
  kind: CustomerKind
  name: string
  orgNumber: string | null
  email: string | null
  addressLine: string | null
  postalCode: string | null
  city: string | null
  delivery: Delivery
  paymentTermsDays: number
  reference: string | null
  peppolId: string | null
  archived: boolean
  version: number
}

export type CustomerInput = Omit<Customer, 'id' | 'peppolId' | 'archived' | 'version'> & { version?: number }

export type VatCode = '3' | '31' | '33' | '5' | '6'
export type Unit = 'time' | 'stk' | 'km' | 'måned' | 'dag'

export interface Service {
  id: string
  name: string
  unit: Unit
  /** Beløp som tekst fra serveren (aldri flyttall i beregninger) */
  unitPrice: string | number
  vatCode: VatCode
  vatLabel: string
  revenueAccount: string
  archived: boolean
  version: number
}

export interface ServiceInput {
  name: string
  unit: Unit
  unitPrice: string
  vatCode: VatCode
  version?: number
}

export const VAT_OPTIONS: Array<{ code: VatCode; label: string }> = [
  { code: '3', label: '25 %' },
  { code: '31', label: '15 %' },
  { code: '33', label: '12 %' },
  { code: '5', label: '0 % (fritatt)' },
  { code: '6', label: 'Unntatt' },
]

export const UNITS: Unit[] = ['time', 'stk', 'km', 'måned', 'dag']

const PLURAL: Partial<Record<string, string>> = { time: 'timer', måned: 'måneder', dag: 'dager' }
/** «1 time», men «10 timer» og «1,5 timer». Likt i PDF-en (InvoicePdf.unit). */
export const unitText = (quantity: string | number, unit: string) => (Number(quantity) === 1 ? unit : PLURAL[unit] ?? unit)

/** Svaret fra Enhetsregisteret. Adressen kan mangle. */
export interface RegistryEntry {
  orgNumber: string
  name: string
  addressLine: string | null
  postalCode: string | null
  city: string | null
}

export const customersApi = {
  lookup: (orgNumber: string) => api<RegistryEntry>('/api/v1/customers/lookup', { body: { orgNumber } }),
  list: (archived = false) => api<Customer[]>(`/api/v1/customers${archived ? '?archived=true' : ''}`),
  create: (body: CustomerInput) => api<Customer>('/api/v1/customers', { body }),
  update: (id: string, body: CustomerInput) => api<Customer>(`/api/v1/customers/${id}`, { method: 'PUT', body }),
  archive: (id: string) => api<Customer>(`/api/v1/customers/${id}/archive`, { method: 'POST' }),
  restore: (id: string) => api<Customer>(`/api/v1/customers/${id}/restore`, { method: 'POST' }),
}

export const servicesApi = {
  list: () => api<Service[]>('/api/v1/services'),
  create: (body: ServiceInput) => api<Service>('/api/v1/services', { body }),
  update: (id: string, body: ServiceInput) => api<Service>(`/api/v1/services/${id}`, { method: 'PUT', body }),
  archive: (id: string) => api<Service>(`/api/v1/services/${id}/archive`, { method: 'POST' }),
}

const nok = new Intl.NumberFormat('nb-NO', { minimumFractionDigits: 2, maximumFractionDigits: 2 })

/** Viser et beløp fra serveren som «kr 1 200,00». Bare visning – regnes aldri med i nettleseren. */
export function formatKr(value: string | number): string {
  const n = typeof value === 'number' ? value : Number(value)
  // Fortegnet står først («−kr 200»), og null vises aldri som «−0»
  return (n < 0 ? '−' : '') + 'kr ' + nok.format(Math.abs(n)).replace(/,00$/, '')
}

export const formatOrg = (org: string | null) => (org ? org.replace(/(\d{3})(\d{3})(\d{3})/, '$1 $2 $3') : '')
