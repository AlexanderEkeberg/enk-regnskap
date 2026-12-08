import type { VatReturnStatus, VatReturnTerm } from '../api/accounting'
import { Icon, type IconName } from './components/Icon'
import { Chip, type Tone } from './components/ui'

/* Felles ord og statuser for MVA-meldingen, brukt på MVA-siden, i Frister og i Oversikt */

type Status = { label: string; tone: Tone; icon: IconName }
const statuses: Record<VatReturnStatus, Status> = {
  NOT_STARTED: { label: 'Ikke slutt', tone: 'gray', icon: 'klokke' },
  OUTSIDE: { label: 'Før appen', tone: 'gray', icon: 'minus' },
  IN_PROGRESS: { label: 'Bilag mangler', tone: 'amber', icon: 'varsel' },
  READY: { label: 'Skal leveres', tone: 'blue', icon: 'send' },
  DELIVERED: { label: 'Levert', tone: 'green', icon: 'hake' },
  OVERDUE: { label: 'For sent', tone: 'red', icon: 'varsel' },
}

type StatusOf = Pick<VatReturnTerm, 'status' | 'changed' | 'payment'>
function statusOf(t: StatusOf): Status {
  if (t.changed) return { label: 'Endret', tone: 'amber', icon: 'varsel' }
  if (t.status === 'DELIVERED' && Number(t.payment.outstanding) > 0) return { label: 'Skal betales', tone: 'amber', icon: 'bank' }
  return statuses[t.status]
}

export function MvaChip({ of }: { of: StatusOf }) {
  const s = statusOf(of)
  return <Chip tone={s.tone} className="gap-1.5"><Icon name={s.icon} size={13} strokeWidth={2.4} />{s.label}</Chip>
}

const tones: Record<Tone, string> = { gray: 'text-muted', blue: 'text-brand-dark', green: 'text-positive-text', red: 'text-negative-text', amber: 'text-warn-text' }

/** Ikon og ord sammen, så statusen aldri vises bare med farge */
export function MvaStatus({ of }: { of: StatusOf }) {
  const s = statusOf(of)
  return <span className={`inline-flex items-center gap-1 text-xs font-semibold whitespace-nowrap ${tones[s.tone]}`}><Icon name={s.icon} size={13} strokeWidth={2.4} className="shrink-0" />{s.label}</span>
}

const months = ['januar', 'februar', 'mars', 'april', 'mai', 'juni', 'juli', 'august', 'september', 'oktober', 'november', 'desember']
/** Termin 0 er årstermin */
export const termMonths = (term: number) => (term === 0 ? 'januar–desember' : `${months[term * 2 - 2]}–${months[term * 2 - 1]}`)
/** «Sep–okt», til knappene */
export const shortMonths = (term: number) => (term === 0 ? 'Hele året' : capital(`${months[term * 2 - 2].slice(0, 3)}–${months[term * 2 - 1].slice(0, 3)}`))
export const termName = (term: number) => (term === 0 ? 'årstermin' : `${term}. termin`)
export const capital = (text: string) => text[0].toUpperCase() + text.slice(1)

/** 2026-12-10 → «10. desember 2026» */
export const longDate = (iso: string) => `${Number(iso.slice(8, 10))}. ${months[Number(iso.slice(5, 7)) - 1]} ${iso.slice(0, 4)}`

/** Hele kroner med hardt mellomrom, så beløpet aldri brytes */
export const num = (value: number | string) => {
  const n = Number(value)
  return (n < 0 ? '−' : '') + String(Math.abs(n)).replace(/\B(?=(\d{3})+$)/g, ' ')
}
export const kr = (value: number | string) => (Number(value) < 0 ? '−' : '') + `kr ${num(Math.abs(Number(value)))}`

export const payLabel = (value: number | string) => (Number(value) > 0 ? 'Å betale' : Number(value) < 0 ? 'Til gode' : 'Ingenting å betale')

export function deadlineText(deadline: string, today: string) {
  const days = Math.round((Date.parse(deadline) - Date.parse(today)) / 86_400_000)
  if (days === 0) return 'i dag'
  const n = Math.abs(days)
  return `${n} ${n === 1 ? 'dag' : 'dager'} ${days > 0 ? 'igjen' : 'for sent'}`
}

export const ended = (t: VatReturnTerm, today: string) => t.to < today

/** Terminen som trenger brukeren først: eldste som ikke er levert, så endret etter levering, så ubetalt, så den som pågår */
export function nextTerm<T extends VatReturnTerm>(terms: T[], today: string): T | undefined {
  return terms.find((t) => ended(t, today) && t.status !== 'DELIVERED' && t.status !== 'OUTSIDE')
    ?? terms.find((t) => t.changed)
    ?? terms.find((t) => Number(t.payment.outstanding) > 0)
    ?? terms.find((t) => t.status === 'NOT_STARTED')
}

export const termHref = (year: number, term: number) => `/regnskap/mva/${year}/${term}`
