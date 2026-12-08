import { useEffect, useRef, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { accountingApi, type VatReturnTerm } from '../../api/accounting'
import { useSession } from '../session'
import { deadlineText, ended, kr, longDate, termHref, termMonths } from '../vat'
import { Chevron, Icon } from './Icon'
import { buttonClass, cx } from './ui'

/*
 * MVA-påminnelsen på Oversikt vises to steder: en liten pop-up fra bjellen og øverst i Gjøremål.
 * Pop-upen kan lukkes. Punktet i Gjøremål står til brukeren ikke har mer å gjøre med MVA-en.
 */

/** Blå når det er god tid, oransje når det haster, rød når fristen er passert */
type Tone = 'blue' | 'amber' | 'red'
export interface Reminder { key: string; tone: Tone; title: string; text: string; left?: string; amount: string; amountLabel: string; action: string; to: string }

const SOON_DAYS = 7

/** Hardt mellomrom og ordskjøt, så «16 dager igjen» og «september–oktober» ikke deles på to linjer */
const keep = (s: string) => s.replaceAll(' ', ' ').replaceAll('–', '⁠–⁠')

type Term = VatReturnTerm & { year: number }

/** undefined når brukeren ikke trenger å gjøre noe. En periode som ikke er over, kan ikke leveres og gir ingen påminnelse. */
function reminderFor(terms: Term[], today: string): Reminder | undefined {
  const undelivered = terms.find((t) => ended(t, today) && t.status !== 'DELIVERED' && t.status !== 'OUTSIDE')
  const changed = terms.find((t) => t.changed)
  const t = undelivered ?? changed ?? terms.find((x) => Number(x.payment.outstanding) > 0)
  if (!t) return undefined

  const thisYear = Number(today.slice(0, 4))
  // I januar er «november–desember» tydelig nok. Eldre perioder får med året.
  const period = keep(t.term === 0 ? String(t.year) : termMonths(t.term) + (t.year !== thisYear && t.term !== 6 ? ` ${t.year}` : ''))
  const date = keep(Number(t.deadline.slice(0, 4)) === thisYear ? longDate(t.deadline).slice(0, -5) : longDate(t.deadline))
  const late = t.deadline < today
  const soon = Date.parse(t.deadline) - Date.parse(today) <= SOON_DAYS * 86_400_000
  const reminder = (state: string, amount: number, r: Partial<Reminder> = {}): Reminder => {
    const tone = r.tone ?? (late ? 'red' : soon ? 'amber' : 'blue')
    return {
      key: `${t.year}-${t.term}-${state}-${tone}`, tone, title: `Lever MVA for ${period}`, text: late ? `Fristen var ${date}` : `Frist ${date}`,
      left: keep(deadlineText(t.deadline, today)), amount: kr(Math.abs(amount)), amountLabel: amount < 0 ? 'til gode' : 'å betale',
      action: 'Se over tallene', to: termHref(t.year, t.term), ...r,
    }
  }

  const payable = Number(t.payable)
  if (undelivered) {
    if (late) return reminder('lever', payable)
    if (t.unposted > 0) return reminder('mangler', payable, { title: `Bokfør ${keep(`${t.unposted} bilag`)} før du leverer MVA`, action: 'Se bilagene', to: '/bilag' })
    if (payable < 0) return reminder('lever', payable, { title: 'Du får penger tilbake', text: `Lever innen ${date}` })
    return reminder('lever', payable)
  }
  // Det som alt er betalt eller mottatt, trekkes fra, så bare forskjellen vises
  if (changed) return reminder('endret', payable - Number(t.payment.paid), { tone: 'amber', title: 'Lever MVA på nytt', text: `Tallene for ${period} er endret`, left: undefined })
  return reminder('betal', Number(t.payment.outstanding), { tone: late ? 'red' : 'amber', title: 'Husk å betale MVA', action: 'Se betalingen' })
}

/** I januar og februar er det forrige års siste termin som gjelder, så begge årene hentes. */
export function useMvaReminder(year: number) {
  const enabled = useSession().vatReturns
  const current = useQuery({ queryKey: ['accounting', 'vat-returns', year], queryFn: () => accountingApi.vatReturns(year), enabled })
  const previous = useQuery({ queryKey: ['accounting', 'vat-returns', year - 1], queryFn: () => accountingApi.vatReturns(year - 1), enabled })
  const ready = current.data && previous.data
  return {
    loading: current.isLoading || previous.isLoading,
    failed: !ready && (current.isError || previous.isError),
    reminder: ready && current.data.vatRegistered
      ? reminderFor([previous.data, current.data].flatMap((o) => o.terms.map((t) => ({ ...t, year: o.year }))), current.data.today)
      : undefined,
  }
}

const leftText: Record<Tone, string> = { blue: '', amber: 'font-semibold text-warn-text', red: 'font-semibold text-negative-text' }

/** På én linje i pop-upen, på to linjer i Gjøremål */
function Deadline({ r, stacked }: { r: Reminder; stacked?: boolean }) {
  return (
    <span className="text-[13px] leading-snug text-body">
      {r.text}
      {r.left && !stacked && ' · '}
      {r.left && <span className={cx(leftText[r.tone], stacked && 'block')}>{r.left}</span>}
    </span>
  )
}

function Sum({ r }: { r: Reminder }) {
  return <><b className="tnum text-lg whitespace-nowrap text-ink">{r.amount}</b> {r.amountLabel}</>
}

/** Husker i nettleseren hvilken påminnelse som er lukket, så den ikke kommer igjen før noe endrer seg. Ingen beløp lagres. */
function useClosed(orgNumber: string) {
  const name = `mva-paminnelse-${orgNumber}`
  const [closed, setClosed] = useState(() => { try { return localStorage.getItem(name) } catch { return null } })
  return [closed, (key: string) => {
    setClosed(key)
    try { localStorage.setItem(name, key) } catch { /* Uten lagring kommer pop-upen igjen ved neste besøk */ }
  }] as const
}

/** Bjellen til Frister, med pop-up under når MVA-en trenger brukeren. `beside` er sann når «Ny faktura» står til høyre for bjellen. */
export function ReminderBell({ r, beside }: { r?: Reminder; beside: boolean }) {
  const { deadlines, orgNumber } = useSession()
  const bell = useRef<HTMLAnchorElement>(null)
  const [closed, close] = useClosed(orgNumber)
  const open = r !== undefined && closed !== r.key
  const onClose = () => {
    if (r) close(r.key)
    bell.current?.focus()
  }
  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !e.defaultPrevented && !document.querySelector('dialog[open]')) onClose() }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  })
  if (!deadlines && !r) return null
  return (
    <div className="relative">
      <Link ref={bell} to={deadlines ? '/frister' : r!.to} aria-label={r ? 'Frister, MVA venter på deg' : 'Frister'}
        className="relative flex size-11 items-center justify-center rounded-[10px] text-body hover:bg-white">
        <Icon name="bjelle" />
        {r && <span className="absolute top-2.5 right-[11px] size-2 rounded-full border-2 border-canvas bg-negative" />}
      </Link>
      {open && (
        <section aria-label="Påminnelse om MVA"
          className={cx('absolute top-[calc(100%+10px)] z-20 flex w-[316px] flex-col gap-2 rounded-2xl border border-line bg-white py-3 pr-3 pl-4 shadow-[0_16px_40px_-8px_rgb(17_24_39/0.28)]', beside ? '-right-[141px]' : 'right-0')}>
          <span aria-hidden="true" className={cx('absolute -top-[7px] size-3 rotate-45 border-t border-l border-line bg-white', beside ? 'right-[156px]' : 'right-[15px]')} />
          <div className="flex flex-col gap-0.5">
            <b className="pr-8 text-[15px] leading-snug">{r.title}</b>
            <Deadline r={r} />
          </div>
          <div className="flex items-center justify-between gap-3">
            <span className="text-[13px] text-body"><Sum r={r} /></span>
            <Link to={r.to} className={buttonClass('primary', 'md', 'px-3.5 whitespace-nowrap')}>{r.action}</Link>
          </div>
          <button type="button" aria-label="Lukk påminnelsen" onClick={onClose} className="absolute top-0 right-0 flex size-11 cursor-pointer items-center justify-center rounded-2xl border-0 bg-transparent text-body hover:text-ink">
            <Icon name="lukk" size={16} />
          </button>
        </section>
      )}
    </div>
  )
}

const box: Record<Tone, string> = {
  blue: 'border-brand-ring bg-brand-pale hover:border-brand',
  amber: 'border-warn-line bg-warn-soft hover:border-warn',
  red: 'border-negative-ring bg-negative-tint hover:border-negative',
}
const iconBox: Record<Tone, string> = { blue: 'bg-brand', amber: 'bg-warn-text', red: 'bg-negative-text' }

/** Første punkt i Gjøremål. Hele punktet er lenken. */
export function ReminderTodo({ r }: { r: Reminder }) {
  return (
    <Link to={r.to} className={cx('mb-2 flex shrink-0 items-center gap-3 rounded-xl border px-3.5 py-3.5 text-ink no-underline hover:text-ink', box[r.tone])}>
      <span className={cx('flex size-9 shrink-0 items-center justify-center self-start rounded-[10px] text-white', iconBox[r.tone])}>
        <Icon name={r.tone === 'blue' ? 'kalender' : 'varsel'} size={18} strokeWidth={2} />
      </span>
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <b className="text-[15px] leading-snug font-semibold">{r.title}</b>
        <Deadline r={r} stacked />
        <span className="mt-1 text-[13px] text-body"><Sum r={r} /></span>
      </span>
      <Chevron />
    </Link>
  )
}
