import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { accountingApi, type VatOverview } from '../../api/accounting'
import { formatKr } from '../../api/business'
import { invoicesApi, type InvoiceSummary } from '../../api/invoices'
import { vouchersApi, type VoucherSummary } from '../../api/vouchers'
import { SystemNotice } from '../../pages/SystemNotice'
import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Chevron } from '../components/Icon'
import { Chip, cx, Notice, type Tone } from '../components/ui'
import { useSession } from '../session'
import { capital, deadlineText, ended, kr, termHref, termMonths, termName } from '../vat'
import { invoiceStatus } from '../invoiceStatus'
import { todayOslo } from './NyFaktura'

type Tag = 'MVA' | 'Innbetaling' | 'Betaling'
const tagTone: Record<Tag, Tone> = { MVA: 'blue', Innbetaling: 'green', Betaling: 'amber' }
const months = ['jan', 'feb', 'mar', 'apr', 'mai', 'jun', 'jul', 'aug', 'sep', 'okt', 'nov', 'des']

interface Deadline { key: string; date: string; title: string; tag: Tag; desc: string; to: string }

function vatDeadlines(overviews: VatOverview[], today: string): Deadline[] {
  return overviews.filter((o) => o.vatRegistered).flatMap((o) => o.terms.flatMap((t) => {
    const name = `${termName(t.term)} ${o.year}`
    const row = { date: t.deadline, tag: 'MVA' as const, to: termHref(o.year, t.term) }
    const left = Number(t.payment.outstanding)
    const list: Deadline[] = []
    if (t.changed) list.push({ ...row, key: `${name}-endret`, title: `Lever korrigert MVA-melding for ${name}`, desc: 'Noe er bokført etter at du leverte.' })
    else if (t.status !== 'DELIVERED' && t.status !== 'OUTSIDE' && t.from <= today) {
      const sofar = ended(t, today) ? '' : ' så langt'
      list.push({ ...row, key: `${name}-lever`, title: `Lever MVA-melding for ${name}`,
        desc: `${capital(termMonths(t.term))} · ${Number(t.payable) < 0 ? `${kr(-Number(t.payable))} til gode` : `${kr(t.payable)} å betale`}${sofar}` })
    }
    if (left > 0) list.push({ ...row, key: `${name}-betal`, title: `Betal MVA for ${name}`, desc: `${kr(left)} til Skatteetaten` })
    return list
  }))
}

/** Øre som heltall, så restbeløpet aldri får avrundingsfeil */
const ore = (v: string | number) => Math.round(Number(v) * 100)

const invoiceDeadlines = (invoices: InvoiceSummary[]): Deadline[] => invoices
  .filter((i) => ['Sendt', 'Forfalt'].includes(invoiceStatus(i).text))
  .map((i) => ({ key: i.id, date: i.dueDate, title: `Faktura ${i.number} til ${i.customerName}`, tag: 'Innbetaling', to: `/fakturaer/${i.id}`,
    desc: `${formatKr((ore(i.total) - ore(i.creditedTotal) - ore(i.paidTotal)) / 100)} fra kunden` }))

const voucherDeadlines = (unpaid: VoucherSummary[]): Deadline[] => unpaid
  .filter((v) => v.dueDate !== null)
  .map((v) => ({ key: v.id, date: v.dueDate!, title: `Betal ${v.supplierName ?? v.filename}`, tag: 'Betaling', to: `/bilag/${v.id}`,
    desc: `${formatKr(v.grossTotal ?? 0)}${v.invoiceNumber ? ` · faktura ${v.invoiceNumber}` : ''}` }))

/** Alt som har en frist, hentet fra MVA-meldingene, fakturaene og bilagene. Det forsvinner når det er gjort. */
export default function Frister() {
  const session = useSession()
  const today = todayOslo()
  const year = Number(today.slice(0, 4))
  const vat = { enabled: session.vatReturns }
  const current = useQuery({ queryKey: ['accounting', 'vat-returns', year], queryFn: () => accountingApi.vatReturns(year), ...vat })
  const previous = useQuery({ queryKey: ['accounting', 'vat-returns', year - 1], queryFn: () => accountingApi.vatReturns(year - 1), ...vat })
  const invoices = useQuery({ queryKey: ['invoices'], queryFn: invoicesApi.list, enabled: session.invoices })
  const vouchers = useQuery({ queryKey: ['vouchers'], queryFn: vouchersApi.list, enabled: session.vouchers })
  const queries = [current, previous, invoices, vouchers]
  const failed = queries.find((q) => q.isError)
  // En liste som mangler noe, kan få brukeren til å tro at alt er gjort. Derfor vises den først når alt er hentet.
  const loading = queries.some((q) => q.isLoading)

  const unpaid = (vouchers.data ?? []).filter((v) => v.status === 'POSTED')
  const undated = unpaid.filter((v) => v.dueDate === null).length
  const all = [
    ...vatDeadlines([previous.data, current.data].filter((o) => o !== undefined), today),
    ...invoiceDeadlines(invoices.data ?? []),
    ...voucherDeadlines(unpaid),
  ].sort((a, b) => a.date.localeCompare(b.date))
  const groups: Array<[string, Deadline[]]> = [['Fristen er passert', all.filter((d) => d.date < today)], ['Kommende', all.filter((d) => d.date >= today)]]

  return (
    <AppShell active="frister" demo={false}>
      <header className="flex flex-col gap-1">
        <div className="text-[13px] text-muted"><CompanyName /></div>
        <h1 className="m-0 text-[34px] leading-tight font-bold tracking-[-0.02em]">Frister</h1>
      </header>
      {failed ? <SystemNotice inline error={failed.error} retry={() => queries.filter((q) => q.isError).forEach((q) => void q.refetch())} />
        : loading ? <p role="status" className="m-0 text-sm text-muted">Henter fristene …</p> : (
          <>
            {all.length === 0 && <Notice tone="green">Du har ingen frister nå.</Notice>}
            {undated > 0 && <Notice tone="amber">{undated === 1 ? 'Ett ubetalt kjøp' : `${undated} ubetalte kjøp`} mangler forfallsdato og vises ikke her. <Link to="/bilag">Se bilagene</Link></Notice>}
            {groups.filter(([, list]) => list.length > 0).map(([title, list]) => (
              <Group key={title} title={title} list={list} today={today} orgNumber={session.orgNumber} />
            ))}
            <p className="m-0 text-[13px] leading-normal text-muted">
              {session.vatReturns && 'MVA-frister på helg eller helligdag er flyttet til neste virkedag. '}Frister for skattemelding og forskuddsskatt er ikke med. Dem finner du hos Skatteetaten.
            </p>
          </>
        )}
    </AppShell>
  )
}

/** En gruppe kan lukkes, og valget huskes i nettleseren. Antallet står alltid, så ingen frister blir glemt. */
function Group({ title, list, today, orgNumber }: { title: string; list: Deadline[]; today: string; orgNumber: string }) {
  const name = `frister-lukket-${orgNumber}-${title}`
  const [open, setOpen] = useState(() => { try { return localStorage.getItem(name) === null } catch { return true } })
  const toggle = () => {
    setOpen(!open)
    try {
      if (open) localStorage.setItem(name, '1')
      else localStorage.removeItem(name)
    } catch { /* Uten lagring er gruppen åpen igjen ved neste besøk */ }
  }
  return (
    <section aria-label={title} className="flex flex-col gap-2">
      <h2 className="m-0 text-base font-semibold">
        <button type="button" aria-expanded={open} onClick={toggle} className="flex min-h-11 w-full cursor-pointer items-center gap-2.5 border-0 bg-transparent p-0 text-left text-ink">
          <span className={cx('flex w-3.5 justify-center transition-transform', open && 'rotate-90')}><Chevron /></span>
          {title}
          <Chip tone={list[0].date < today ? 'red' : 'gray'} className="tnum px-2 py-0.5">{list.length}</Chip>
        </button>
      </h2>
      {open && <ul className="m-0 flex list-none flex-col gap-3 p-0">{list.map((d) => <Item key={d.key} d={d} today={today} />)}</ul>}
    </section>
  )
}

function Item({ d, today }: { d: Deadline; today: string }) {
  const late = d.date < today
  const soon = !late && Date.parse(d.date) - Date.parse(today) <= 7 * 86_400_000
  return (
    <li className={cx('flex flex-wrap items-center gap-4 rounded-[18px] border bg-white px-5 py-4', late ? 'border-negative-ring shadow-[inset_4px_0_0_var(--color-negative)]' : 'border-line')}>
      <div className="flex w-14 flex-[0_0_56px] flex-col text-center">
        <span className="text-[22px] font-bold">{Number(d.date.slice(8, 10))}</span>
        <span className="text-xs text-muted">{months[Number(d.date.slice(5, 7)) - 1]} {d.date.slice(0, 4) !== today.slice(0, 4) && d.date.slice(0, 4)}</span>
      </div>
      <div className="flex min-w-[200px] flex-1 flex-col gap-1">
        <span className="flex flex-wrap items-center gap-2"><Link to={d.to} className="text-[15px] font-semibold">{d.title}</Link><Chip tone={tagTone[d.tag]} className="px-2 py-0.5">{d.tag}</Chip></span>
        <span className="text-[13px] text-body">{d.desc}</span>
      </div>
      <span className={cx('text-[13px] font-semibold', late ? 'text-negative-text' : soon ? 'text-warn-text' : 'text-muted')}>{capital(deadlineText(d.date, today))}</span>
    </li>
  )
}
