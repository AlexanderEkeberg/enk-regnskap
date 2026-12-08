import type { InvoiceSummary } from '../api/invoices'
import type { Tone } from './components/ui'

export type InvoiceStatusText = 'Utkast' | 'Sendt' | 'Forfalt' | 'Betalt' | 'Kreditert' | 'Kreditnota'

export function invoiceStatus(i: Pick<InvoiceSummary, 'kind' | 'status' | 'overdue' | 'total' | 'creditedTotal' | 'paidTotal'>): { text: InvoiceStatusText; tone: Tone } {
  if (i.kind === 'CREDIT_NOTE') return { text: 'Kreditnota', tone: 'gray' }
  if (i.status === 'DRAFT') return { text: 'Utkast', tone: 'gray' }
  // Sammenligning av to beløp fra serveren (ingen regning)
  if (Number(i.creditedTotal) > 0 && Number(i.creditedTotal) >= Number(i.total)) return { text: 'Kreditert', tone: 'gray' }
  // Betalt: serveren registrerer alltid hele restbeløpet, så noe betalt betyr ferdig betalt
  if (Number(i.paidTotal) > 0) return { text: 'Betalt', tone: 'green' }
  return i.overdue ? { text: 'Forfalt', tone: 'red' } : { text: 'Sendt', tone: 'blue' }
}
