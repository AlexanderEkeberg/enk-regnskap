import type { Customer } from '../../api/business'
import type { InvoiceSummary } from '../../api/invoices'
import { invoiceStatus } from '../invoiceStatus'
import { addressLine, ore, thisYear } from '../register'

/** Kunden med fakturaene sine, nyeste først. Kreditnotaer er trukket fra fakturaen de gjelder. */
export type CustomerRow = Customer & { invoices: InvoiceSummary[] }

export const withInvoices = (customers: Customer[], invoices: InvoiceSummary[]): CustomerRow[] => customers.map((c) => ({
  ...c,
  invoices: invoices.filter((i) => i.customerId === c.id && i.kind === 'INVOICE')
    .sort((a, b) => b.issueDate.localeCompare(a.issueDate) || (b.number ?? '~').localeCompare(a.number ?? '~')),
}))

const rest = (i: InvoiceSummary) => ore(i.total) - ore(i.creditedTotal)
const sum = (c: CustomerRow, statuses: string[]) =>
  c.invoices.filter((i) => statuses.includes(invoiceStatus(i).text)).reduce((n, i) => n + rest(i), 0)
export const outstanding = (c: CustomerRow) => sum(c, ['Sendt', 'Forfalt'])
export const overdue = (c: CustomerRow) => sum(c, ['Forfalt'])
export const hasSent = (c: CustomerRow) => c.invoices.some((i) => i.status !== 'DRAFT')
/** Fakturert i år, uten utkast og det som er kreditert */
export const billed = (c: CustomerRow) =>
  c.invoices.filter((i) => i.status !== 'DRAFT' && i.issueDate.startsWith(thisYear())).reduce((n, i) => n + rest(i), 0)
export const firstDue = (invoices: InvoiceSummary[]) => invoices.map((i) => i.dueDate).sort()[0]

/** Midterste antall dager fra fakturadato til betaling. null når ingen faktura er betalt. */
export function paysAfter(c: CustomerRow): number | null {
  const days = c.invoices.filter((i) => i.paidOn && invoiceStatus(i).text === 'Betalt')
    .map((i) => Math.max(0, Math.round((Date.parse(i.paidOn!) - Date.parse(i.issueDate)) / 86_400_000))).sort((a, b) => a - b)
  if (!days.length) return null
  const middle = days.length / 2
  return days.length % 2 ? days[Math.floor(middle)] : Math.round((days[middle - 1] + days[middle]) / 2)
}

/** Hva som mangler før kunden kan få faktura, som én kort setning */
export function missingText(c: Customer) {
  const missing = [c.delivery === 'EMAIL' && !c.email && 'e-post', !addressLine(c) && 'adresse'].filter(Boolean).join(' og ')
  return missing && `${missing[0].toUpperCase()}${missing.slice(1)} mangler for å sende faktura.`
}

/** Forfalt først, så andre som skylder penger, så resten etter navn */
const rank = (c: CustomerRow) => (overdue(c) ? 0 : outstanding(c) ? 1 : 2)
export const byImportance = (a: CustomerRow, b: CustomerRow) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'nb')
