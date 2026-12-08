import { api } from './client'
import type { Delivery, Unit, VatCode } from './business'

type Amount = string | number

export type InvoiceStatus = 'DRAFT' | 'ISSUED'
/** SENT = levert til e-post eller felles transport. Med egen Recommand-konto: AWAITING_RECEIPT til kvitteringen kommer. */
export type DeliveryStatus = 'QUEUED' | 'SENT' | 'AWAITING_RECEIPT' | 'DELIVERED' | 'NOT_DELIVERED' | 'FAILED' | 'MANUAL' | null

export type InvoiceKind = 'INVOICE' | 'CREDIT_NOTE'

export interface InvoiceSummary {
  id: string
  kind: InvoiceKind
  status: InvoiceStatus
  number: string | null
  customerId: string
  customerName: string
  issueDate: string
  dueDate: string
  total: Amount
  creditedTotal: Amount
  delivery: Delivery
  deliveryStatus: DeliveryStatus
  overdue: boolean
  /** Betalt (ikke angret). 0 når ubetalt. */
  paidTotal: Amount
  paidOn: string | null
}

export interface InvoiceLine {
  id: string
  lineNumber: number
  serviceId: string | null
  description: string
  quantity: Amount
  unit: Unit
  unitPrice: Amount
  vatCode: VatCode
  vatLabel: string
  netAmount: Amount
  vatAmount: Amount
  /** Det som ennå ikke er kreditert (utstedte fakturaer) */
  remainingQuantity: Amount
  /** Rabatt i prosent, 0 uten rabatt */
  discountPercent: Amount
}

export interface Invoice {
  id: string
  kind: InvoiceKind
  status: InvoiceStatus
  number: string | null
  creditsInvoiceId: string | null
  creditsNumber: string | null
  creditReason: string | null
  creditNotes: Array<{ id: string; number: string; issueDate: string; total: Amount }>
  creditedTotal: Amount
  customerId: string
  customerName: string
  customerOrgNumber: string | null
  customerEmail: string | null
  customerAddress: string | null
  issueDate: string
  dueDate: string
  deliveryDate: string | null
  /** Hvor tjenesten ble levert; `null` betyr kundens adresse */
  deliveryPlace: string | null
  delivery: Delivery
  buyerReference: string | null
  note: string | null
  subtotal: Amount
  vatTotal: Amount
  total: Amount
  lines: InvoiceLine[]
  vat: Array<{ vatCode: VatCode; label: string; base: Amount; vat: Amount }>
  deliveryStatus: DeliveryStatus
  journalReference: string | null
  issuedAt: string | null
  overdue: boolean
  version: number
  /** Sendingen med hvert forsøk. `null` for utkast. */
  sending: Sending | null
  paidTotal: Amount
  paidOn: string | null
}

export interface Sending {
  channel: Delivery
  status: DeliveryStatus
  attempts: number
  /** Melding til brukeren når sendingen feilet */
  lastError: string | null
  nextAttemptAt: string | null
  sentAt: string | null
  transportReference: string | null
  history: Array<{ outcome: 'SENT' | 'FAILED' | 'MANUAL'; transportReference: string | null; error: string | null; at: string }>
  /** Kvittering fra Recommand: PENDING, DELIVERED eller FAILED. `null` når den ikke spores. */
  confirmation: 'PENDING' | 'DELIVERED' | 'FAILED' | null
  confirmationAt: string | null
  confirmationError: string | null
}

/** Antall og pris sendes som tekst, slik brukeren skrev dem */
export interface LineInput {
  serviceId: string | null
  description: string
  quantity: string
  unit: Unit
  unitPrice: string
  vatCode: VatCode
  /** Rabatt i prosent, tom eller «0» uten rabatt */
  discountPercent: string
}

export interface DraftInput {
  requestId?: string
  customerId: string
  issueDate: string
  dueDate: string
  deliveryDate: string | null
  deliveryPlace: string | null
  delivery: Delivery
  buyerReference: string
  note: string
  lines: LineInput[]
  version?: number
}

export interface InvoiceLayout {
  template: 'CLASSIC' | 'MODERN' | 'COMPACT' | 'LETTERHEAD'
  font: 'SANS' | 'SERIF' | 'MONO'
  logoRight: boolean
  top: number
  bottom: number
  left: number
  right: number
}

export interface InvoiceSettings {
  companyName: string
  orgNumber: string
  vatRegistered: boolean
  addressLine: string | null
  postalCode: string | null
  city: string | null
  bankAccount: string | null
  email: string | null
  phone: string | null
  hasLogo: boolean
  accentColor: string | null
  layout: InvoiceLayout
  layoutsEnabled: boolean
  letterheadFilename: string | null
  swift: string | null
  ourReference: string | null
  /** Regnes ut fra kontonummeret */
  iban: string | null
  /** Fakturaer kan utstedes */
  complete: boolean
  version: number
}

export type InvoiceSettingsInput = Pick<InvoiceSettings, 'addressLine' | 'postalCode' | 'city' | 'bankAccount' | 'email' | 'phone' | 'version' | 'accentColor' | 'swift' | 'ourReference'> & { layout?: InvoiceLayout }

export const formatAccount = (a: string | null) => (a && a.length === 11 ? `${a.slice(0, 4)}.${a.slice(4, 6)}.${a.slice(6)}` : a ?? '')

export const invoicesApi = {
  settings: () => api<InvoiceSettings>('/api/v1/invoices/settings'),
  saveSettings: (body: InvoiceSettingsInput) => api<InvoiceSettings>('/api/v1/invoices/settings', { method: 'PUT', body }),
  uploadLogo: (file: File) => {
    const body = new FormData()
    body.set('file', file)
    return api<InvoiceSettings>('/api/v1/invoices/settings/logo', { body })
  },
  removeLogo: () => api<InvoiceSettings>('/api/v1/invoices/settings/logo/remove', { method: 'POST' }),
  uploadLetterhead: (file: File) => {
    const body = new FormData()
    body.set('file', file)
    return api<InvoiceSettings>('/api/v1/invoices/settings/letterhead', { body })
  },
  removeLetterhead: () => api<InvoiceSettings>('/api/v1/invoices/settings/letterhead/remove', { method: 'POST' }),
  logoUrl: (version: number) => `/api/v1/invoices/settings/logo?v=${version}`,
  settingsPreviewUrl: '/api/v1/invoices/settings/preview',
  pdfUrl: (id: string) => `/api/v1/invoices/${id}/pdf`,
  ehfUrl: (id: string) => `/api/v1/invoices/${id}/ehf`,
  resend: (id: string) => api<Invoice>(`/api/v1/invoices/${id}/resend`, { method: 'POST' }),
  /** «Marker som betalt»: hele restbeløpet, bokført som innbetaling */
  markPaid: (id: string, paidOn: string) => api<Invoice>(`/api/v1/invoices/${id}/paid`, { body: { paidOn } }),
  undoPaid: (id: string) => api<Invoice>(`/api/v1/invoices/${id}/paid/undo`, { method: 'POST' }),
  list: () => api<InvoiceSummary[]>('/api/v1/invoices'),
  get: (id: string) => api<Invoice>(`/api/v1/invoices/${id}`),
  create: (body: DraftInput) => api<Invoice>('/api/v1/invoices', { body }),
  update: (id: string, body: DraftInput) => api<Invoice>(`/api/v1/invoices/${id}`, { method: 'PUT', body }),
  remove: (id: string) => api<void>(`/api/v1/invoices/${id}`, { method: 'DELETE' }),
  issue: (id: string, version: number) => api<Invoice>(`/api/v1/invoices/${id}/issue`, { body: { version } }),
  /** lines = null krediterer alt som gjenstår */
  credit: (id: string, body: { requestId: string; reason: string; lines: Array<{ lineNumber: number; quantity: string }> | null }) =>
    api<Invoice>(`/api/v1/invoices/${id}/credit`, { body }),
}

/**
 * Eksakt forhåndsvisning av beløp i nettleseren med heltall (BigInt), aldri flyttall.
 * Serveren regner det endelige beløpet; dette er bare det brukeren ser mens hun skriver.
 */
function toUnits(text: string, scale: number): bigint | null {
  const s = text.replace(/[\s ]/g, '').replace(',', '.')
  const m = /^(\d{1,9})(?:\.(\d+))?$/.exec(s)
  if (!m) return null
  const frac = (m[2] ?? '').replace(/0+$/, '')
  if (frac.length > scale) return null
  return BigInt(m[1]) * 10n ** BigInt(scale) + BigInt((frac + '0'.repeat(scale)).slice(0, scale) || '0')
}

const RATES: Record<VatCode, bigint> = { '3': 25n, '31': 15n, '33': 12n, '5': 0n, '6': 0n }

/** a / b avrundet «half up» (for positive tall) */
const divHalfUp = (a: bigint, b: bigint) => (a * 2n + b) / (2n * b)

/** Returnerer netto og MVA i øre, eller null hvis antall/pris ikke er gyldige ennå */
export function previewLine(quantity: string, price: string, vat: VatCode, discount = ''): { net: bigint; vat: bigint } | null {
  const q = toUnits(quantity, 3) // tusendeler
  const p = toUnits(price, 2) // øre
  const d = String(discount).trim() ? toUnits(discount, 2) : 0n // hundredeler av en prosent
  if (q === null || p === null || d === null || d >= 10000n) return null
  // Som på serveren: antall × pris × (1 − rabatt/100), avrundet én gang til øre
  const net = divHalfUp(q * p * (10000n - d), 1000n * 10000n)
  return { net, vat: divHalfUp(net * RATES[vat], 100n) }
}

const nok2 = new Intl.NumberFormat('nb-NO', { minimumFractionDigits: 2, maximumFractionDigits: 2 })

/** Øre (BigInt) → «kr 1 234,50» */
export function formatOre(ore: bigint): string {
  const kr = ore / 100n
  const rest = (ore % 100n).toString().padStart(2, '0')
  return 'kr ' + nok2.format(Number(kr)).replace(/,00$/, '') + ',' + rest
}

export const deliveryLabel = (delivery: Delivery, status: DeliveryStatus): { text: string; tone: 'green' | 'blue' | 'red' | 'amber' | 'gray' } => {
  const what = delivery === 'EHF' ? 'EHF' : 'E-post'
  switch (status) {
    case 'SENT': return { text: `${what} sendt`, tone: 'green' }
    case 'AWAITING_RECEIPT': return { text: `${what} sendt, venter på kvittering`, tone: 'blue' }
    case 'DELIVERED': return { text: `${what} levert`, tone: 'green' }
    case 'NOT_DELIVERED': return { text: `${what} ikke levert`, tone: 'red' }
    case 'QUEUED': return { text: `${what} i kø`, tone: 'blue' }
    case 'FAILED': return { text: `${what} feilet`, tone: 'red' }
    case 'MANUAL': return { text: 'Send selv', tone: 'amber' }
    default: return { text: '–', tone: 'gray' }
  }
}
