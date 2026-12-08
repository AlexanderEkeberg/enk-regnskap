import type { Supplier } from '../../api/suppliers'
import type { VoucherSummary } from '../../api/vouchers'
import type { Tone } from '../components/ui'
import { formatAccount } from '../../api/invoices'
import { ore, thisYear, today } from '../register'

export type { VoucherSummary }

/** Leverandøren med bilagene sine, nyeste først. Avviste bilag er ikke med. */
export type SupplierRow = Supplier & { vouchers: VoucherSummary[] }

/** Fakturadatoen, eller dagen bilaget kom inn når datoen ikke er fylt ut */
export const voucherDate = (v: VoucherSummary) => v.invoiceDate ?? new Date(v.receivedAt).toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })

export const withVouchers = (suppliers: Supplier[], vouchers: VoucherSummary[]): SupplierRow[] => suppliers.map((s) => ({
  ...s,
  vouchers: vouchers.filter((v) => v.supplierId === s.id && v.status !== 'REJECTED' && v.status !== 'OTHER')
    .sort((a, b) => voucherDate(b).localeCompare(voucherDate(a)) || b.receivedAt.localeCompare(a.receivedAt)),
}))

export const isUnpaid = (v: VoucherSummary) => v.status === 'POSTED'
export const isOverdue = (v: VoucherSummary) => isUnpaid(v) && v.dueDate !== null && v.dueDate < today()
const isBooked = (v: VoucherSummary) => v.status === 'POSTED' || v.status === 'PAID'

export function voucherStatus(v: VoucherSummary): { text: string; tone: Tone } {
  if (v.status === 'DRAFT') return { text: 'Må bokføres', tone: 'gray' }
  if (v.status === 'PAID') return { text: 'Betalt', tone: 'green' }
  if (v.status === 'REVERSED') return { text: 'Korrigert', tone: 'gray' }
  return isOverdue(v) ? { text: 'Forfalt', tone: 'red' } : { text: 'Må betales', tone: 'blue' }
}
export const voucherName = (v: VoucherSummary) => `Bilag ${v.postingNumber}`
/** «1234 56 78903» */
export const accountText = (account: string | null) => formatAccount(account).replaceAll('.', ' ')

const sum = (vouchers: VoucherSummary[]) => vouchers.reduce((n, v) => n + ore(v.grossTotal), 0)
export const toPay = (s: SupplierRow) => sum(s.vouchers.filter(isUnpaid))
export const overdue = (s: SupplierRow) => sum(s.vouchers.filter(isOverdue))
export const hasBooked = (s: SupplierRow) => s.vouchers.some(isBooked)
/** Kjøpt for i år, uten bilag som ikke er bokført eller er korrigert */
export const bought = (s: SupplierRow) => sum(s.vouchers.filter((v) => isBooked(v) && voucherDate(v).startsWith(thisYear())))
export const lastBought = (s: SupplierRow) => s.vouchers.filter(isBooked).map(voucherDate)[0]
/** Regningen som haster mest: den med tidligst forfall. Uten forfall kommer den sist. */
export const nextToPay = (s: SupplierRow) => s.vouchers.filter(isUnpaid)
  .sort((a, b) => (a.dueDate ?? '9999').localeCompare(b.dueDate ?? '9999') || voucherDate(a).localeCompare(voucherDate(b)))[0] as VoucherSummary | undefined

/** Forfalt først, så andre som må betales, så resten etter navn */
const rank = (s: SupplierRow) => (overdue(s) ? 0 : toPay(s) ? 1 : 2)
export const byImportance = (a: SupplierRow, b: SupplierRow) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'nb')
