import { api } from './client'

/** Beløp kommer fra serveren. De vises bare; alle beregninger skjer på serveren med BigDecimal. */
type Amount = string | number

export interface Balance {
  account: string
  name: string
  type: 'ASSET' | 'LIABILITY' | 'EQUITY' | 'INCOME' | 'EXPENSE'
  debit: Amount
  credit: Amount
  balance: Amount
}

export interface TrialBalance {
  year: number
  accounts: Balance[]
  totalDebit: Amount
  totalCredit: Amount
}

export interface Summary {
  year: number
  income: Amount
  expenses: Amount
  result: Amount
  assets: Amount
  liabilities: Amount
  equity: Amount
  outputVat: Amount
}

export interface VatTerm {
  term: number
  from: string
  to: string
  deadline: string
  outputVat: Amount
  inputVat: Amount
  /** Utgående minus inngående. Negativt betyr til gode. */
  payable: Amount
}

export interface VatReport {
  year: number
  terms: VatTerm[]
  outputVat: Amount
  inputVat: Amount
  payable: Amount
}

export type VatReturnStatus = 'NOT_STARTED' | 'OUTSIDE' | 'IN_PROGRESS' | 'READY' | 'OVERDUE' | 'DELIVERED'

/** Det som står igjen på oppgjørskontoen. Positivt skal betales, negativt er til gode. */
export interface VatPayment {
  outstanding: Amount
  paid: Amount
  paidOn: string | null
}

/** Én termin i MVA-oversikten. Beløp i hele kroner, slik de føres i meldingen. */
export interface VatReturnTerm {
  term: number
  from: string
  to: string
  deadline: string
  status: VatReturnStatus
  deliveredOn: string | null
  /** Tallene i hovedboken er andre enn i den leverte meldingen */
  changed: boolean
  unposted: number
  outputVat: Amount
  inputVat: Amount
  payable: Amount
  payment: VatPayment
}

export interface VatOverview {
  year: number
  today: string
  vatRegistered: boolean
  /** Årstermin: én melding for hele året, med termin 0 */
  annual: boolean
  terms: VatReturnTerm[]
  outputVat: Amount
  inputVat: Amount
  payable: Amount
}

export interface VatPosting {
  entryId: string
  reference: string
  date: string
  description: string
  sourceType: JournalEntry['sourceType']
  sourceId: string | null
  base: Amount
  vat: Amount
}

export interface VatReturnLine {
  code: string
  sale: boolean
  base: Amount
  vat: Amount
  postings: VatPosting[]
  /** Skatteetaten krever en merknad fordi beløpet er negativt */
  remarkRequired: boolean
  suggestedRemark: VatRemark | null
}

export type VatRemark = 'CREDIT_NOTE' | 'ACCRUAL' | 'WRONG_CODE' | 'SOFTWARE_ERROR' | 'IRREGULAR_INVOICING'

interface VatAmounts {
  outputVat: Amount
  inputVat: Amount
  payable: Amount
}

export interface VatReturn {
  year: number
  term: number
  from: string
  to: string
  deadline: string
  today: string
  status: VatReturnStatus
  vatRegistered: boolean
  lines: VatReturnLine[]
  amounts: VatAmounts
  /** Sendes tilbake ved levering, så serveren kan avvise hvis tallene er endret i mellomtiden */
  fingerprint: string
  controls: { unposted: Array<{ id: string; name: string; date: string | null }>; ratesMatch: boolean; ledgerMatches: boolean }
  delivered: Array<{ version: number; deliveredOn: string; reference: string | null; amounts: VatAmounts }>
  changed: boolean
  late: VatPosting[]
  payment: VatPayment
}

export interface JournalLine {
  lineNumber: number
  account: string
  accountName: string
  debit: Amount
  credit: Amount
  vatCode: string | null
  description: string | null
}

export interface JournalEntry {
  id: string
  reference: string
  date: string
  description: string
  sourceType: 'INVOICE' | 'CREDIT_NOTE' | 'MANUAL' | 'PAYMENT' | 'VOUCHER' | 'VOUCHER_PAYMENT' | 'VOUCHER_REVERSAL' | 'VOUCHER_PAYMENT_REVERSAL' | 'VAT_SETTLEMENT' | 'VAT_PAYMENT'
  sourceId: string | null
  lines: JournalLine[]
}

export const accountingApi = {
  trialBalance: (year: number) => api<TrialBalance>(`/api/v1/accounting/trial-balance?year=${year}`),
  summary: (year: number) => api<Summary>(`/api/v1/accounting/summary?year=${year}`),
  vat: (year: number) => api<VatReport>(`/api/v1/accounting/vat?year=${year}`),
  vatReturns: (year: number) => api<VatOverview>(`/api/v1/accounting/vat-returns?year=${year}`),
  vatReturn: (year: number, term: number) => api<VatReturn>(`/api/v1/accounting/vat-returns/${year}/${term}`),
  markVatPaid: (year: number, term: number, body: { paidOn: string; outstanding: Amount }) =>
    api<VatReturn>(`/api/v1/accounting/vat-returns/${year}/${term}/paid`, { body }),
  undoVatPaid: (year: number, term: number) => api<VatReturn>(`/api/v1/accounting/vat-returns/${year}/${term}/paid/undo`, { method: 'POST' }),
  chooseVatTerms: (body: { annual: boolean; fromYear: number }) => api<void>('/api/v1/accounting/vat-terms', { method: 'PUT', body }),
  markVatDelivered: (year: number, term: number, body: { deliveredOn: string; reference: string; fingerprint: string; version: number; remarks: Partial<Record<string, VatRemark>> }) =>
    api<VatReturn>(`/api/v1/accounting/vat-returns/${year}/${term}/delivered`, { body }),
  journal: (year: number, account?: string) =>
    api<JournalEntry[]>(`/api/v1/accounting/journal?year=${year}${account ? `&account=${account}` : ''}`),
  saftUrl: (year: number) => `/api/v1/accounting/saft.xml?year=${year}`,
  csvUrl: (year: number) => `/api/v1/accounting/journal.csv?year=${year}`,
}

/** Til visning: 1234.5 → «1 234,50» (uten kr) */
const nok2 = new Intl.NumberFormat('nb-NO', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
export const formatAmount = (value: Amount) => (Number(value) === 0 ? '' : nok2.format(Number(value)))

/** 2026-03-01 → 01.03.2026 */
export const formatDate = (iso: string) => iso.split('-').reverse().join('.')
