import { api } from './client'

type Amount = string | number
export type VoucherStatus = 'DRAFT' | 'POSTED' | 'PAID' | 'REVERSED' | 'REJECTED' | 'OTHER'
/** Hva appen mener vedlegget er. `null` når brukeren selv har flyttet det til gjennomgang. */
export type VoucherKind = 'INVOICE' | 'RECEIPT' | 'CREDIT_NOTE' | 'REMINDER' | 'UNSURE' | 'OTHER'
export type RejectReason = 'NOT_INVOICE' | 'DUPLICATE' | 'PRIVATE' | 'OTHER'

export interface VoucherSummary {
  id: string
  filename: string
  contentType: string
  supplierId: string | null
  supplierName: string | null
  invoiceNumber: string | null
  invoiceDate: string | null
  dueDate: string | null
  grossTotal: Amount | null
  status: VoucherStatus
  postingNumber: string | null
  paidDate: string | null
  /** UPLOAD = lastet opp, EMAIL = hentet fra foretakets e-post */
  source?: 'UPLOAD' | 'EMAIL'
  receivedFrom?: string | null
  /** Når bilaget kom inn */
  receivedAt: string
  rejectedAt: string | null
  rejectReason: RejectReason | null
  /** Vedlegget ser ikke ut som en faktura eller kvittering (datablad, vilkår, logo …) */
  notInvoice: boolean
  /** Samme fil eller samme leverandør og fakturanummer som et eldre bilag */
  duplicate: boolean
  kind: VoucherKind | null
  /** Lest av da bilaget kom inn. Brukeren har ikke kontrollert det ennå. */
  read: { supplierName: string | null; invoiceNumber: string | null; invoiceDate: string | null; dueDate: string | null; grossTotal: string | null; currency: string | null; foreignTotal: string | null } | null
  /** Bilaget dette er en kopi av eller en purring på */
  originalId: string | null
  /** Når et vedlegg i «Andre vedlegg» slettes */
  deletesAt: string | null
  /** Valutaen på fakturaen når den ikke er i norske kroner */
  currency: string | null
  foreignTotal: Amount | null
}

export interface VoucherLine {
  description: string | null
  /** `null` i et utkast der kontoen ikke er valgt ennå */
  account: string | null
  gross: Amount | null
  vatRate: number
  vatAmount: Amount
  /** Tjeneste fra utlandet uten MVA på fakturaen. Sats og MVA-beløp er da 0, og appen beregner MVA-en. */
  foreignService: boolean
}

export interface Voucher {
  voucher: VoucherSummary
  bankAccount: string | null
  kid: string | null
  paidAtPurchase: boolean
  version: number
  lines: VoucherLine[]
  /** Avlesingen fra da bilaget kom inn */
  reading: VoucherSuggestion | null
  /** Satt når kronebeløpet er regnet ut med kursen fra Norges Bank */
  exchangeRate: Amount | null
  exchangeDate: string | null
}

export interface VoucherInput {
  supplierId: string | null
  invoiceNumber: string | null
  invoiceDate: string | null
  dueDate: string | null
  bankAccount: string | null
  kid: string | null
  grossTotal: Amount | null
  paidAtPurchase: boolean
  version: number
  lines: VoucherLine[]
  /** Brukeren har sjekket et kontonummer som er et annet enn det lagrede. Kreves når kjøpet er betalt. */
  accountChecked?: boolean
  /** Brukeren har sett at bilaget ikke er en kreditnota, selv om appen trodde det */
  notCreditNote?: boolean
  currency?: string | null
  foreignTotal?: Amount | null
}

/** Kroner for én enhet. Datoen er siste dag med kurs, for det er ingen kurser i helger. */
export interface ExchangeRate {
  currency: string
  date: string
  rate: Amount
}

export interface ExpenseAccount {
  number: string
  name: string
}

/** Konto og MVA brukt på et tidligere bilag fra samme leverandør */
export interface UsedAccount {
  account: string
  vatRate: number
  foreignService: boolean
}

export interface VoucherSuggestion {
  source: 'EHF' | 'PDF' | 'IMAGE' | 'OCR' | 'BUSY'
  fields: Partial<Record<'supplierName' | 'supplierOrg' | 'invoiceNumber' | 'invoiceDate' | 'dueDate' | 'bankAccount' | 'kid' | 'grossTotal' | 'currency' | 'foreignTotal',
    { value: string | null; confidence: 'STRUCTURED' | 'VERIFIED' | 'CHECK' | 'UNCERTAIN' | 'MISSING' }>>
  lines: Array<{ description: string | null; net: Amount; gross: Amount; vatRate: number; vatAmount: Amount }>
  warnings: string[]
}

const root = '/api/v1/vouchers'

export const vouchersApi = {
  list: () => api<VoucherSummary[]>(root),
  get: (id: string) => api<Voucher>(`${root}/${id}`),
  accounts: () => api<ExpenseAccount[]>(`${root}/accounts`),
  usedAccounts: (supplierId: string) => api<UsedAccount[]>(`${root}/used-accounts?supplierId=${supplierId}`),
  upload: (file: File) => {
    const body = new FormData()
    body.set('file', file)
    return api<Voucher>(root, { body })
  },
  fileUrl: (id: string) => `${root}/${id}/file`,
  /** Sider av PDF-originalen som kan vises som bilder (0 = må åpnes i egen fane) */
  preview: (id: string) => api<{ pages: number }>(`${root}/${id}/preview`),
  previewPageUrl: (id: string, page: number, small = false) => `${root}/${id}/preview/${page}${small ? '?small=true' : ''}`,
  reject: (ids: string[], reason: RejectReason) => api<VoucherSummary[]>(`${root}/reject`, { body: { ids, reason } }),
  restore: (ids: string[]) => api<VoucherSummary[]>(`${root}/restore`, { body: { ids } }),
  extract: (id: string) => api<VoucherSuggestion>(`${root}/${id}/extract`, { method: 'POST' }),
  save: (id: string, body: VoucherInput) => api<Voucher>(`${root}/${id}`, { method: 'PUT', body }),
  post: (id: string, body: VoucherInput) => api<Voucher>(`${root}/${id}/post`, { body }),
  /** `amount` er det som ble trukket i kroner, og brukes bare for fakturaer i utenlandsk valuta */
  pay: (id: string, date: string, accountChecked: boolean, amount?: string | null) => api<Voucher>(`${root}/${id}/pay`, { body: { date, accountChecked, amount } }),
  exchangeRate: (currency: string, date: string) => api<ExchangeRate>(`${root}/exchange-rate?${new URLSearchParams({ currency, date })}`),
  reverse: (id: string, date: string, reason: string) => api<Voucher>(`${root}/${id}/reverse`, { body: { date, reason } }),
}
