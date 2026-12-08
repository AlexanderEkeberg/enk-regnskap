import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link as RouterLink } from 'react-router'
import { accountingApi, type JournalEntry, type TrialBalance } from '../../api/accounting'
import { customersApi, formatKr } from '../../api/business'
import { invoicesApi, type InvoiceSummary } from '../../api/invoices'
import { supplierQueryKey, suppliersApi } from '../../api/suppliers'
import { vouchersApi } from '../../api/vouchers'
import { SystemNotice } from '../../pages/SystemNotice'
import { AppShell } from '../components/AppShell'
import { ChartTip } from '../components/ChartTip'
import { CompanyName } from '../components/CompanyName'
import { Chevron, Icon, type IconName } from '../components/Icon'
import { ReminderBell, ReminderTodo, useMvaReminder } from '../components/MvaPaminnelse'
import { GettingStarted } from '../components/Oppsettsguide'
import { buttonClass, cx } from '../components/ui'
import { useSession } from '../session'
import { invoiceStatus } from '../invoiceStatus'
import { todayOslo } from './NyFaktura'

/**
 * Oversikten med ekte tall: nøkkeltall og diagram fra hovedboken,
 * fakturastatus og gjøremål.
 * En faktura er betalt når brukeren har trykket «Marker som betalt».
 */

const card = 'rounded-[20px] bg-white shadow-card'
const fullMonths = ['Januar', 'Februar', 'Mars', 'April', 'Mai', 'Juni', 'Juli', 'August', 'September', 'Oktober', 'November', 'Desember']
const monthNames = ['jan', 'feb', 'mar', 'apr', 'mai', 'jun', 'jul', 'aug', 'sep', 'okt', 'nov', 'des']

/** Øre som heltall, så summene blir nøyaktige. Beløpene kommer fra hovedboken på serveren. */
const ore = (v: string | number) => Math.round(Number(v) * 100)

const periods = [['ar', 'Hittil i år'], ['mnd', 'Denne måneden'], ['fjor', 'Forrige år']] as const
type Period = (typeof periods)[number][0]

/** Én bokføring med det den ga av inntekt og kostnad, i øre */
type Post = { date: string; income: number; expense: number }

function posts(entries: JournalEntry[] = [], trial?: TrialBalance): Post[] {
  const types = new Map(trial?.accounts.map((b) => [b.account, b.type]))
  return entries.map((e) => {
    const post: Post = { date: e.date, income: 0, expense: 0 }
    for (const l of e.lines) {
      const t = types.get(l.account)
      if (t === 'INCOME') post.income += ore(l.credit) - ore(l.debit)
      if (t === 'EXPENSE') post.expense += ore(l.debit) - ore(l.credit)
    }
    return post
  })
}

const total = (list: Post[]) => {
  const income = list.reduce((sum, x) => sum + x.income, 0)
  const expense = list.reduce((sum, x) => sum + x.expense, 0)
  return { income, expense, result: income - expense }
}

/** «▲ 8,2 % fra i fjor». Uten et positivt tall å sammenligne med gir prosenten ingen mening. */
function change(now: number, before: number, compared: string) {
  if (before <= 0) return undefined
  const pct = ((now - before) / before) * 100
  const text = Math.abs(pct).toLocaleString('nb-NO', { maximumFractionDigits: 1 })
  return text === '0' ? `Likt ${compared}` : `${pct > 0 ? '▲' : '▼'} ${text} % fra ${compared.replace('som ', '')}`
}

/** Aksen i diagrammet: runde trinn i øre som dekker alle søylene, også et negativt resultat */
function axis(values: number[]) {
  const high = Math.max(0, ...values)
  const low = Math.min(0, ...values)
  const rough = (high - low || 5_000_000) / 5
  const pow = 10 ** Math.floor(Math.log10(rough))
  const step = [1, 2, 5, 10].map((n) => n * pow).find((n) => n >= rough)!
  const from = Math.floor(low / step)
  const to = high === low ? 5 : Math.ceil(high / step)
  return { min: from * step, max: to * step, ticks: Array.from({ length: to - from + 1 }, (_, i) => (from + i) * step) }
}

type TodoKind = 'Kom i gang' | 'Sending' | 'Forfalte fakturaer' | 'Bilag' | 'Utkast'
type Todo = { kind: TodoKind; title: string; sub: string; to: string; dot: string }

function todos(invoices: InvoiceSummary[], settingsComplete: boolean | undefined, vouchers: number): Todo[] {
  const list: Todo[] = []
  if (settingsComplete === false) {
    list.push({ kind: 'Kom i gang', title: 'Fullfør fakturaoppsettet', sub: 'Adresse og kontonummer trengs før du kan utstede', to: '/innstillinger/faktura-og-ehf', dot: 'bg-brand' })
  }
  for (const i of invoices.filter((i) => i.deliveryStatus === 'FAILED')) {
    list.push({ kind: 'Sending', title: `Sending feilet: faktura ${i.number}`, sub: i.customerName, to: `/fakturaer/${i.id}`, dot: 'bg-negative' })
  }
  for (const i of invoices.filter((i) => i.deliveryStatus === 'MANUAL')) {
    list.push({ kind: 'Sending', title: `Send faktura ${i.number} selv`, sub: `${i.customerName} · last ned PDF eller EHF`, to: `/fakturaer/${i.id}`, dot: 'bg-warn' })
  }
  for (const i of invoices.filter((i) => invoiceStatus(i).text === 'Forfalt')) {
    const days = Math.round((Date.parse(todayOslo()) - Date.parse(i.dueDate)) / 86_400_000)
    list.push({ kind: 'Forfalte fakturaer', title: `Følg opp faktura ${i.number}`, sub: `${i.customerName} · ${days} ${days === 1 ? 'dag' : 'dager'} over forfall`, to: `/fakturaer/${i.id}`, dot: 'bg-negative' })
  }
  if (vouchers > 0) list.push({ kind: 'Bilag', title: `Bokfør ${vouchers} bilag`, sub: 'Klare til gjennomgang', to: '/bilag', dot: 'bg-positive' })
  const drafts = invoices.filter((i) => i.status === 'DRAFT')
  if (drafts.length === 1) list.push({ kind: 'Utkast', title: 'Fullfør fakturautkastet', sub: drafts[0].customerName, to: `/fakturaer/${drafts[0].id}`, dot: 'bg-line-strong' })
  if (drafts.length > 1) list.push({ kind: 'Utkast', title: `Fullfør ${drafts.length} fakturautkast`, sub: 'Utkast er ikke sendt eller bokført', to: '/fakturaer', dot: 'bg-line-strong' })
  return list
}

export default function OversiktEkte({ greeting, firstName }: { greeting: string; firstName: string }) {
  const session = useSession()
  const [hover, setHover] = useState<number | null>(null)
  const [period, setPeriod] = useState<Period>('ar')
  const today = todayOslo()
  const thisYear = Number(today.slice(0, 4))
  const year = period === 'fjor' ? thisYear - 1 : thisYear
  const trial = useQuery({ queryKey: ['accounting', 'trial', year], queryFn: () => accountingApi.trialBalance(year), enabled: session.accounting })
  const journal = useQuery({ queryKey: ['accounting', 'journal', year], queryFn: () => accountingApi.journal(year), enabled: session.accounting })
  // Året før brukes bare til å sammenligne
  const trialBefore = useQuery({ queryKey: ['accounting', 'trial', year - 1], queryFn: () => accountingApi.trialBalance(year - 1), enabled: session.accounting })
  const journalBefore = useQuery({ queryKey: ['accounting', 'journal', year - 1], queryFn: () => accountingApi.journal(year - 1), enabled: session.accounting })
  const invoices = useQuery({ queryKey: ['invoices'], queryFn: invoicesApi.list, enabled: session.invoices })
  const settings = useQuery({ queryKey: ['invoice-settings'], queryFn: invoicesApi.settings, enabled: session.invoices })
  const vouchers = useQuery({ queryKey: ['vouchers'], queryFn: vouchersApi.list, enabled: session.vouchers })

  const error = trial.error ?? journal.error ?? invoices.error
  const all = invoices.data ?? []
  const issued = all.filter((i) => i.kind === 'INVOICE' && i.status === 'ISSUED')

  const ledger = posts(journal.data, trial.data)
  const month = today.slice(5, 7)
  const inPeriod = (date: string) => date.startsWith(period === 'mnd' ? `${year}-${month}` : String(year))
  const now = total(ledger.filter((x) => inPeriod(x.date)))
  // Hittil i år sammenlignes med samme dato i fjor, og denne måneden til og med samme dag
  const until = period === 'fjor' ? `${year - 1}-12-31` : `${year - 1}${today.slice(4)}`
  const before = total(posts(journalBefore.data, trialBefore.data).filter((x) => x.date <= until && (period !== 'mnd' || x.date.startsWith(`${year - 1}-${month}`))))
  const compared = period === 'fjor' ? `som i ${year - 1}` : 'som i fjor'
  const noteText = period === 'mnd' ? 'Denne måneden' : `Bokført i ${year}`
  const loaded = Boolean(trial.data && journal.data)

  const shownMonths = year < thisYear ? 12 : Number(month)
  const monthly = monthNames.slice(0, shownMonths).map((_, i) => total(ledger.filter((x) => Number(x.date.slice(5, 7)) === i + 1)))
  const hasNumbers = monthly.some((m) => m.income !== 0 || m.expense !== 0)
  const scale = axis(monthly.flatMap((m) => [m.income, m.expense, m.result]))
  const at = (v: number) => ((v - scale.min) / (scale.max - scale.min)) * 100

  const groups = (['Betalt', 'Sendt', 'Forfalt', 'Utkast', 'Kreditert'] as const).map((label) => {
    const rows = all.filter((i) => i.kind === 'INVOICE' && invoiceStatus(i).text === label)
    return {
      label,
      count: rows.length,
      amount: rows.reduce((s, i) => s + ore(i.total) - ore(i.creditedTotal), 0),
      color: { Sendt: 'bg-brand', Forfalt: 'bg-negative', Betalt: 'bg-positive', Utkast: 'bg-line-strong', Kreditert: 'bg-faint' }[label],
    }
  }).filter((g) => g.label !== 'Kreditert' || g.count > 0)
  const totalCount = groups.reduce((s, g) => s + g.count, 0)
  const sentCount = issued.filter((i) => inPeriod(i.issueDate)).length
  const waiting = groups[1].count + groups[2].count
  const ehf = issued.filter((i) => i.delivery === 'EHF')
  const ehfSent = ehf.filter((i) => i.deliveryStatus === 'SENT').length
  // Betalt i tide regnes av fakturaene som er betalt eller har passert forfall
  const paid = all.filter((i) => i.kind === 'INVOICE' && invoiceStatus(i).text === 'Betalt')
  const due = paid.length + groups[2].count
  const rings = [
    { label: 'Betalt i tide', part: paid.filter((i) => i.paidOn !== null && i.paidOn <= i.dueDate).length, of: due, color: 'var(--color-positive)', track: 'var(--color-positive-tint)' },
    { label: 'EHF levert', part: ehfSent, of: ehf.length, color: 'var(--color-brand)', track: 'var(--color-brand-tint)' },
  ]
  const vat = useMvaReminder(thisYear)
  // MVA-påminnelsen sier allerede at bilagene må bokføres
  const openVouchers = vat.reminder?.to === '/bilag' ? 0 : (vouchers.data ?? []).filter((v) => v.status === 'DRAFT').length
  const todo = todos(all, settings.data?.complete, openVouchers)
  // De første stegene for en ny bruker. Leverandøren er valgfri, så den forsvinner når første bilag eller faktura er laget.
  const noInvoices = session.invoices && invoices.isSuccess && all.length === 0
  const customers = useQuery({ queryKey: ['customers', false], queryFn: () => customersApi.list(), enabled: session.customers && noInvoices })
  const noVouchers = session.vouchers && vouchers.data?.length === 0
  const suppliers = useQuery({ queryKey: [...supplierQueryKey, false], queryFn: () => suppliersApi.list(), enabled: session.suppliers && noInvoices && noVouchers })
  if (noInvoices && customers.data?.length === 0) {
    todo.push({ kind: 'Kom i gang', title: 'Legg til din første kunde', sub: 'Den du skal sende faktura til', to: '/kunder?ny', dot: 'bg-brand' })
  }
  if (noInvoices) {
    todo.push({ kind: 'Kom i gang', title: 'Lag din første faktura', sub: 'Utkast kan lagres og sendes senere', to: '/fakturaer/ny', dot: 'bg-brand' })
  }
  if (noInvoices && noVouchers && suppliers.data?.length === 0) {
    todo.push({ kind: 'Kom i gang', title: 'Legg til din første leverandør', sub: 'En du kjøper fra og får regning av', to: '/leverandorer?ny', dot: 'bg-positive' })
  }

  return (
    <AppShell active="oversikt" demo={false} mainClassName="gap-7 pt-9 pb-14">
      <header className="flex flex-wrap items-start justify-between gap-4">
        <div className="flex min-w-0 flex-col gap-1.5">
          <h1 className="m-0 text-[34px] leading-[1.15] font-light tracking-[-0.02em] text-soft-ink">
            {greeting}, <b className="font-bold text-ink">{firstName}</b>
          </h1>
          <span className="text-base text-muted">Slik går det med <CompanyName /> {period === 'ar' ? 'i år' : period === 'mnd' ? 'denne måneden' : `i ${year}`}</span>
        </div>
        <div className="flex shrink-0 items-center gap-2.5">
          <select aria-label="Periode" value={period} onChange={(e) => { setPeriod(e.target.value as Period); setHover(null) }}
            className="min-h-11 rounded-[10px] border border-line bg-white pr-9 pl-3.5 text-sm text-ink">
            {periods.map(([id, label]) => <option key={id} value={id}>{label}</option>)}
          </select>
          {session.invoices && (
            <RouterLink to="/fakturaer?sok" aria-label="Søk i fakturaer" title="Søk i fakturaer" className="flex size-11 items-center justify-center rounded-[10px] text-body hover:bg-white">
              <Icon name="sok" />
            </RouterLink>
          )}
          <ReminderBell r={vat.reminder} beside={session.invoices} />
          {session.invoices && (
            <RouterLink to="/fakturaer/ny" className={buttonClass('primary', 'md', 'px-[18px]')}>
              <Icon name="pluss" size={16} strokeWidth={2.2} />
              Ny faktura
            </RouterLink>
          )}
        </div>
      </header>

      {session.setupGuide && <GettingStarted />}

      <hr className="m-0 w-full border-0 border-t border-line" />

      {error ? (
        <SystemNotice inline error={error} retry={() => { void trial.refetch(); void journal.refetch(); void invoices.refetch() }} />
      ) : (
        <>
          {session.accounting && (
            <section aria-label="Nøkkeltall" className="grid grid-cols-2 gap-4 min-[1280px]:grid-cols-4">
              <Kpi label="Inntekter" value={loaded ? formatKr(now.income / 100) : undefined} to="/regnskap" className="bg-positive-soft border-positive-line" pill="bg-positive-line text-positive-deep" note={change(now.income, before.income, compared) ?? noteText} />
              <Kpi label="Kostnader" value={loaded ? formatKr(now.expense / 100) : undefined} to="/regnskap" className="bg-negative-soft border-negative-line" pill="bg-negative-line text-negative-deep" note={change(now.expense, before.expense, compared) ?? noteText} />
              <Kpi label="Resultat" value={loaded ? formatKr(now.result / 100) : undefined} to="/regnskap" className="bg-brand-soft border-brand-line" pill="bg-brand-line text-brand-dark" note={change(now.result, before.result, compared) ?? 'Før skatt'} />
              {session.invoices && (
                <Kpi label="Sendte fakturaer" icon="faktura" value={invoices.data ? String(sentCount) : undefined} to="/fakturaer" className="bg-white border-line" pill="bg-subtle text-body"
                  note={waiting > 0 ? `${waiting} venter på betaling` : 'Ingen venter på betaling'} />
              )}
            </section>
          )}

          <div className="flex flex-wrap items-stretch gap-5">
            {session.accounting && (
              <section aria-labelledby="h-chart" className={cx(card, 'box-border flex min-w-0 flex-[999_1_520px] flex-col gap-[18px] px-7 py-6')}>
                <div className="flex flex-wrap justify-between gap-3">
                  <div className="flex flex-col gap-1">
                    <h2 id="h-chart" className="m-0 text-lg font-semibold">Inntekter, kostnader og resultat</h2>
                    <span className="text-sm text-muted">Per måned i {year}, i tusen kroner</span>
                  </div>
                  <div className="flex flex-wrap gap-4 text-[13px] text-body">
                    {[['Inntekter', 'bg-positive'], ['Kostnader', 'bg-negative'], ['Resultat', 'bg-brand']].map(([l, c]) => (
                      <span key={l} className="flex items-center gap-1.5"><span className={cx('size-2.5 rounded-[3px]', c)} />{l}</span>
                    ))}
                  </div>
                </div>
                <div className="flex min-h-60 flex-1 gap-2.5">
                <div aria-hidden="true" className="relative mb-[26px] w-7 text-xs text-faint">
                  {scale.ticks.map((t) => <span key={t} className="tnum absolute right-0 translate-y-1/2" style={{ bottom: `${at(t)}%` }}>{(t / 100_000).toLocaleString('nb-NO')}</span>)}
                </div>
                <div className="flex min-w-0 flex-1 flex-col gap-2" onMouseLeave={() => setHover(null)}>
                  <div aria-label={`Inntekter, kostnader og resultat per måned i ${year}.${hasNumbers ? ' Velg en måned for å se tallene.' : ''}`} role="group"
                    className="relative flex min-h-[220px] flex-1">
                    {scale.ticks.map((t) => <span key={t} className={cx('pointer-events-none absolute inset-x-0 border-t', t === 0 ? 'border-line' : 'border-dashed border-subtle')} style={{ bottom: `${at(t)}%` }} />)}
                    {hasNumbers && monthNames.slice(0, shownMonths).map((m, i) => (
                      <button key={m} type="button"
                        aria-label={`${fullMonths[i]}: inntekter ${formatKr(monthly[i].income / 100)}, kostnader ${formatKr(monthly[i].expense / 100)}, resultat ${formatKr(monthly[i].result / 100)}`}
                        onMouseEnter={() => setHover(i)} onFocus={() => setHover(i)} onBlur={() => setHover(null)}
                        className={cx('relative flex flex-1 cursor-default justify-center gap-[3px] rounded-t-md border-0 bg-transparent p-0 transition-[opacity,filter] duration-150',
                          hover !== null && hover !== i && 'opacity-35 blur-[1.5px]', hover === i && 'bg-canvas/60')}>
                        {([['income', 'bg-positive'], ['expense', 'bg-negative'], ['result', 'bg-brand']] as const).map(([key, color]) => {
                          const v = monthly[i][key]
                          return (
                            <span key={key} className="relative h-full w-2.5 max-w-[26%]">
                              <span className={cx('absolute inset-x-0', v < 0 ? 'rounded-b' : 'rounded-t', color)} style={{ bottom: `${at(Math.min(0, v))}%`, height: `${at(Math.abs(v)) - at(0)}%` }} />
                            </span>
                          )
                        })}
                      </button>
                    ))}
                    {loaded && !hasNumbers && (
                      <p className="pointer-events-none absolute inset-0 m-0 flex items-center justify-center px-6 text-center text-sm text-muted">{year < thisYear ? `Ingen inntekter eller kostnader i ${year}.` : 'Tallene kommer når du sender en faktura eller bokfører et bilag.'}</p>
                    )}
                    {hasNumbers && hover !== null && (
                      <ChartTip title={`${fullMonths[hover]} ${year}`} center={((hover + 0.5) / shownMonths) * 100} rows={[
                        { label: 'Inntekter', value: formatKr(monthly[hover].income / 100), color: 'bg-positive' },
                        { label: 'Kostnader', value: formatKr(monthly[hover].expense / 100), color: 'bg-negative' },
                        { label: 'Resultat', value: formatKr(monthly[hover].result / 100), color: 'bg-brand', sum: true },
                      ]} />
                    )}
                  </div>
                  <div aria-hidden="true" className="flex h-[18px] text-xs leading-[18px] text-faint">
                    {monthNames.slice(0, shownMonths).map((m, i) => <span key={m} className={cx('flex-1 text-center', hover === i && 'font-semibold text-ink')}>{m}</span>)}
                  </div>
                </div>
                </div>
              </section>
            )}

            <Todos todo={todo} vat={vat} />
          </div>

          {session.invoices && (
            <div className="flex flex-wrap items-start gap-5">
              <section aria-labelledby="h-status" className={cx(card, 'box-border flex min-w-0 flex-[999_1_520px] flex-col gap-[18px] px-7 py-6')}>
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <h2 id="h-status" className="m-0 text-lg font-semibold">Fakturastatus</h2>
                  <RouterLink to="/fakturaer" className="text-sm font-medium no-underline">Alle fakturaer →</RouterLink>
                </div>
                  <div role="img" aria-label={`${totalCount} fakturaer: ${groups.map((g) => `${g.count} ${g.label.toLowerCase()}`).join(', ')}`}
                    className="flex h-3 gap-[3px] overflow-hidden rounded-full bg-subtle">
                    {groups.filter((g) => g.count > 0).map((g) => (
                      <span key={g.label} className={g.color} style={{ flexGrow: g.count }} />
                    ))}
                  </div>
                <div className="flex flex-wrap gap-x-6 gap-y-4">
                  {groups.map((g) => (
                    <div key={g.label} className="flex flex-auto basis-20 flex-col gap-1 whitespace-nowrap">
                      <span className="flex items-center gap-2 text-sm text-muted">
                        <span className={cx('size-2 rounded-full', g.color)} />
                        {g.label === 'Sendt' ? 'Sendt, ikke betalt' : g.label}
                      </span>
                      <span className="text-[22px] font-bold">{g.count}</span>
                      {g.label !== 'Kreditert' && (
                        <span className={cx('text-[13px] tnum', g.label === 'Forfalt' && g.count > 0 ? 'text-negative-text' : 'text-muted')}>
                          {formatKr(g.amount / 100)}
                        </span>
                      )}
                    </div>
                  ))}
                </div>
              </section>
              <section aria-label="Betaling og levering" className={cx(card, 'grid min-w-0 flex-[1_1_300px] grid-cols-[repeat(auto-fit,minmax(120px,1fr))] items-center gap-4 px-6 py-[22px]')}>
                {rings.map((r) => <Ring key={r.label} {...r} />)}
              </section>
            </div>
          )}
        </>
      )}
    </AppShell>
  )
}

/** Gjøremålene har fast største høyde og ruller, så diagrammet ved siden av ikke strekkes når listen blir lang */
function Todos({ todo, vat }: { todo: Todo[]; vat: ReturnType<typeof useMvaReminder> }) {
  const [chosen, setChosen] = useState('')
  const count = todo.length + (vat.reminder ? 1 : 0)
  const kinds = [...(vat.reminder ? ['MVA'] : []), ...new Set(todo.map((t) => t.kind))]
  const canFilter = count > 4 && kinds.length > 1
  // Er det siste av den valgte typen gjort, vises alt igjen
  const filter = canFilter && kinds.includes(chosen) ? chosen : ''
  return (
    <section aria-labelledby="h-todo" className={cx(card, 'box-border flex max-h-[400px] min-w-0 flex-[1_1_300px] flex-col gap-3 pt-6 max-[1160px]:order-first')}>
      <div className="flex min-h-9 shrink-0 items-center justify-between gap-3 px-6">
        <h2 id="h-todo" className="m-0 text-lg font-semibold">Gjøremål</h2>
        {canFilter && (
          <select aria-label="Vis gjøremål" value={filter} onChange={(e) => setChosen(e.target.value)} className="min-h-9 min-w-0 rounded-[10px] border border-line bg-white pr-8 pl-3 text-[13px] text-ink">
            <option value="">Alle ({count})</option>
            {kinds.map((k) => <option key={k} value={k}>{k} ({k === 'MVA' ? 1 : todo.filter((t) => t.kind === k).length})</option>)}
          </select>
        )}
      </div>
      <div className="flex min-h-0 flex-col overflow-y-auto overscroll-contain px-6">
        {vat.reminder && (!filter || filter === 'MVA') && <ReminderTodo r={vat.reminder} />}
        {vat.failed && <p className="m-0 border-t border-subtle py-3 text-sm text-muted">Vi fikk ikke hentet MVA-fristen. <RouterLink to="/regnskap/mva">Se MVA-meldingen</RouterLink></p>}
        {count === 0 && !vat.loading && !vat.failed && <p className="m-0 border-t border-subtle pt-3 text-sm text-muted">Ingenting venter på deg nå.</p>}
        {todo.filter((t) => !filter || t.kind === filter).map((t) => (
          <RouterLink key={t.title} to={t.to} className="flex min-h-[52px] shrink-0 items-center gap-3 border-t border-subtle py-2 text-ink no-underline hover:text-ink">
            <span className={cx('size-2.5 flex-[0_0_10px] rounded-[3px]', t.dot)} />
            <span className="flex flex-1 flex-col">
              <span className="text-sm font-medium">{t.title}</span>
              <span className="text-[13px] text-muted">{t.sub}</span>
            </span>
            <Chevron />
          </RouterLink>
        ))}
        {/* Toner ut det siste punktet, så man ser at listen fortsetter */}
        <span aria-hidden="true" className="pointer-events-none sticky bottom-0 h-6 shrink-0 bg-linear-to-t from-white to-transparent" />
      </div>
    </section>
  )
}

function Ring({ label, part, of, color, track }: { label: string; part: number; of: number; color: string; track: string }) {
  const length = 2 * Math.PI * 26
  return (
    <div className="flex items-center gap-3">
      <svg aria-hidden="true" viewBox="0 0 64 64" className="size-14 flex-none">
        <circle cx="32" cy="32" r="26" fill="none" stroke={track} strokeWidth="8" />
        {part > 0 && <circle cx="32" cy="32" r="26" fill="none" stroke={color} strokeWidth="8" strokeLinecap="round" transform="rotate(-90 32 32)"
          strokeDasharray={part === of ? undefined : `${(length * part) / of} ${length}`} />}
      </svg>
      <span className="flex flex-col">
        <span className="text-[13px] text-muted">{label}</span>
        <span className="text-[22px] leading-tight font-bold">{of > 0 ? `${Math.floor((part / of) * 100)} %` : '–'}</span>
        <span className="text-xs text-muted">{of > 0 ? `${part} av ${of}` : 'Ingen ennå'}</span>
      </span>
    </div>
  )
}

function Kpi({ label, value, to, className, pill, note, icon }: { label: string; value: string | undefined; to: string; className: string; pill: string; note: string; icon?: IconName }) {
  return (
    <RouterLink to={to} className={cx('flex flex-col gap-1.5 rounded-2xl border px-5 py-3.5 no-underline', className)}>
      <span className="flex min-h-6 items-center justify-between gap-2">
        <span className="text-sm font-medium text-body">{label}</span>
        {icon && (
          <span className="flex size-6 items-center justify-center text-muted">
            <Icon name={icon} size={18} strokeWidth={2} />
          </span>
        )}
      </span>
      <span className="tnum text-[26px] leading-[1.1] font-bold tracking-[-0.02em] text-ink">{value ?? '…'}</span>
      <span className={cx('self-start rounded-full px-2 py-0.5 text-xs font-semibold', pill)}>{note}</span>
    </RouterLink>
  )
}
