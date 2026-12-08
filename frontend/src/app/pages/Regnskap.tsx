import { useState } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Navigate, useNavigate, useSearchParams } from 'react-router'
import { accountingApi, formatAmount, formatDate, type Balance } from '../../api/accounting'
import { formatKr } from '../../api/business'
import { download, needsStepUp } from '../../api/client'
import { StepUpDialog } from '../components/StepUp'
import { SystemNotice } from '../../pages/SystemNotice'
import { useSession } from '../session'
import { AppShell } from '../components/AppShell'
import { ChartTip } from '../components/ChartTip'
import { CompanyName } from '../components/CompanyName'
import { Button, Card, cx, Notice, PageHeader, PillTabs, td, th } from '../components/ui'

const tabIds = ['res', 'bal', 'hb', 'mva'] as const
type Tab = (typeof tabIds)[number]

const thisYear = new Date().getFullYear()
const years = [thisYear, thisYear - 1, thisYear - 2]
const termMonths = ['jan–feb', 'mar–apr', 'mai–jun', 'jul–aug', 'sep–okt', 'nov–des']
const fullMonths = ['Januar', 'Februar', 'Mars', 'April', 'Mai', 'Juni', 'Juli', 'August', 'September', 'Oktober', 'November', 'Desember']
const monthNames = ['J', 'F', 'M', 'A', 'M', 'J', 'J', 'A', 'S', 'O', 'N', 'D']

/** Saldo med fortegn slik folk leser den: inntekter, gjeld og egenkapital som positive tall */
const shown = (b: Balance) => (b.type === 'ASSET' || b.type === 'EXPENSE' ? Number(b.balance) : -Number(b.balance))

function Rows({ rows }: { rows: Balance[] }) {
  return (
    <>
      {rows.map((b) => (
        <div key={b.account} className="flex justify-between gap-4 text-sm">
          <span>{b.account} {b.name}</span>
          <span className="tnum shrink-0 whitespace-nowrap">{formatKr(shown(b))}</span>
        </div>
      ))}
    </>
  )
}

function SumRow({ label, value }: { label: string; value: string | number }) {
  return (
    <div className="flex justify-between border-t-2 border-ink pt-2.5 text-base font-bold">
      <span>{label}</span>
      <span className="tnum">{formatKr(value)}</span>
    </div>
  )
}

export default function Regnskap() {
  const { saft, vatReturns } = useSession()
  // Fanen står i adressen, så snarveien til MVA åpner riktig fane
  const [params, setParams] = useSearchParams()
  const tab = tabIds.find((t) => t === params.get('fane')) ?? 'res'
  const navigate = useNavigate()
  const [year, setYear] = useState(thisYear)
  // MVA har sin egen side
  const setTab = (t: Tab) => (t === 'mva' && vatReturns ? void navigate(year === thisYear ? '/regnskap/mva' : `/regnskap/mva/${year}`) : setParams(t === 'res' ? {} : { fane: t }, { replace: true }))
  const [account, setAccount] = useState('')
  const [search, setSearch] = useState('')
  const [month, setMonth] = useState('')
  const [hover, setHover] = useState<number | null>(null)
  const [confirming, setConfirming] = useState('')
  const exportFile = useMutation({ mutationFn: download, onError: (e, url) => { if (needsStepUp(e)) setConfirming(url) } })

  const trial = useQuery({ queryKey: ['accounting', 'trial', year], queryFn: () => accountingApi.trialBalance(year) })
  const summary = useQuery({ queryKey: ['accounting', 'summary', year], queryFn: () => accountingApi.summary(year) })
  const vat = useQuery({ queryKey: ['accounting', 'vat', year], queryFn: () => accountingApi.vat(year), enabled: !vatReturns })
  const journal = useQuery({ queryKey: ['accounting', 'journal', year], queryFn: () => accountingApi.journal(year) })

  const error = trial.error ?? summary.error ?? journal.error ?? vat.error
  const accounts = trial.data?.accounts ?? []
  const of = (...types: Balance['type'][]) => accounts.filter((b) => types.includes(b.type))
  const incomeAccounts = new Set(of('INCOME').map((b) => b.account))

  // Inntekter per måned, regnet i øre (heltall) bare for søylene
  const monthly = Array.from({ length: 12 }, () => 0)
  for (const e of journal.data ?? []) {
    const m = Number(e.date.slice(5, 7)) - 1
    for (const l of e.lines) {
      if (incomeAccounts.has(l.account)) monthly[m] += Math.round(Number(l.credit) * 100) - Math.round(Number(l.debit) * 100)
    }
  }
  const maxMonth = Math.max(1, ...monthly)

  const q = search.trim().toLowerCase()
  const entries = (journal.data ?? []).filter((e) =>
    (!month || e.date.slice(5, 7) === month) &&
    (!account || e.lines.some((l) => l.account === account)) &&
    (!q || e.reference.includes(q) || e.description.toLowerCase().includes(q)))

  const empty = journal.data?.length === 0

  if (tab === 'mva' && vatReturns) return <Navigate to="/regnskap/mva" replace />

  return (
    <AppShell active="regnskap" demo={false}>
      <PageHeader
        eyebrow={<><CompanyName /> · Regnskapsår {year}</>}
        title="Regnskap"
        actions={
          <>
            <label className="flex items-center gap-2 text-sm">
              <span className="text-muted">År</span>
              <select aria-label="Regnskapsår" value={year} onChange={(e) => setYear(Number(e.target.value))}
                className="min-h-10 rounded-[10px] border border-line-strong bg-white px-2.5 text-sm">
                {years.map((y) => <option key={y} value={y}>{y}</option>)}
              </select>
            </label>
            <Button variant="secondary" disabled={exportFile.isPending} onClick={() => exportFile.mutate(accountingApi.csvUrl(year))}>Eksporter CSV</Button>
            {saft && journal.data && !empty && (
              <Button variant="secondary" disabled={exportFile.isPending} onClick={() => exportFile.mutate(accountingApi.saftUrl(year))} title="Standardformat for regnskapsfører og Skatteetaten">Eksporter SAF-T</Button>
            )}
          </>
        }
      />

      {confirming && <StepUpDialog action="eksportere regnskapet" onConfirmed={() => exportFile.mutateAsync(confirming)} onClose={() => setConfirming('')} />}
      {exportFile.error && !needsStepUp(exportFile.error) && <Notice tone="red">{exportFile.error.message}</Notice>}

      <div className="self-start">
        <PillTabs label="Rapporter" value={tab} onChange={setTab}
          tabs={[{ id: 'res', label: 'Resultat' }, { id: 'bal', label: 'Balanse' }, { id: 'hb', label: 'Hovedbok' }, { id: 'mva', label: 'MVA' }]} />
      </div>

      {error ? (
        <SystemNotice inline error={error} retry={() => { void trial.refetch(); void summary.refetch(); void journal.refetch() }} />
      ) : !trial.data || !summary.data || !journal.data ? (
        <p role="status" className="m-0 text-sm text-muted">Henter regnskapet …</p>
      ) : (
        <>
          {empty && (
            <Notice tone="blue">Ingen bokførte poster i {year} ennå. Når du utsteder en faktura, bokføres den automatisk her.</Notice>
          )}

          {tab === 'res' && (
            <div className="flex flex-wrap items-start gap-5">
              <section className="flex min-w-0 flex-[999_1_460px] flex-col gap-4 rounded-[18px] bg-white p-5">
                <h2 className="m-0 text-base font-semibold">Driftsinntekter per måned</h2>
                <div role="group" aria-label={`Inntekter per måned i ${year}. Velg en måned for å se tallet.`} onMouseLeave={() => setHover(null)} className="relative flex h-[180px] border-b border-line">
                  {monthly.map((v, i) => (
                    <button key={i} type="button" aria-label={`${fullMonths[i]}: ${formatKr(v / 100)}`} onMouseEnter={() => setHover(i)} onFocus={() => setHover(i)} onBlur={() => setHover(null)}
                      className={cx('flex flex-1 cursor-default flex-col items-center justify-end gap-1.5 border-0 bg-transparent px-1 pb-1 transition-opacity duration-150', hover !== null && hover !== i && 'opacity-40')}>
                      <span className={cx('w-full max-w-9 rounded-t', v > 0 ? 'bg-brand' : 'bg-line')} style={{ height: Math.max(2, Math.round((Math.max(0, v) / maxMonth) * 150)) }} />
                      <span className={cx('text-[11px]', hover === i ? 'font-semibold text-ink' : 'text-muted')}>{monthNames[i]}</span>
                    </button>
                  ))}
                  {hover !== null && <ChartTip title={`${fullMonths[hover]} ${year}`} center={((hover + 0.5) / 12) * 100} rows={[{ label: 'Inntekter', value: formatKr(monthly[hover] / 100) }]} />}
                </div>
                <Rows rows={of('INCOME')} />
                <Rows rows={of('EXPENSE')} />
                <SumRow label={year === thisYear ? 'Resultat hittil i år' : `Resultat ${year}`} value={summary.data.result} />
              </section>
              <Card as="aside" className="min-w-0 flex-[1_1_280px]">
                <h2 className="m-0 text-base font-semibold">Nøkkeltall</h2>
                {([['Inntekter', summary.data.income], ['Kostnader', summary.data.expenses], ['Utgående MVA', summary.data.outputVat]] as const).map(([k, v]) => (
                  <div key={k} className="flex justify-between text-sm"><span>{k}</span><span className="tnum">{formatKr(v)}</span></div>
                ))}
                <p className="m-0 text-xs leading-normal text-muted">Bokførte poster kan ikke endres. Feil rettes med en ny postering eller kreditnota.</p>
              </Card>
            </div>
          )}

          {tab === 'bal' && (
            <div className="grid grid-cols-[repeat(auto-fit,minmax(300px,1fr))] gap-5">
              <Card>
                <h2 className="m-0 text-base font-semibold">Eiendeler</h2>
                <Rows rows={of('ASSET')} />
                <SumRow label="Sum" value={summary.data.assets} />
              </Card>
              <Card>
                <h2 className="m-0 text-base font-semibold">Egenkapital og gjeld</h2>
                <Rows rows={of('EQUITY', 'LIABILITY')} />
                <div className="flex justify-between gap-4 text-sm"><span>Årets resultat</span><span className="tnum">{formatKr(summary.data.result)}</span></div>
                <SumRow label="Sum" value={Number(summary.data.equity) + Number(summary.data.liabilities) + Number(summary.data.result)} />
              </Card>
              <p className="col-span-full m-0 text-xs text-muted">
                Saldobalanse: debet {formatKr(trial.data.totalDebit)} = kredit {formatKr(trial.data.totalCredit)}. Hver postering går i null, så balansen går alltid opp.
              </p>
            </div>
          )}

          {tab === 'hb' && (
            <section className="overflow-x-auto rounded-[18px] bg-white">
              <div className="flex flex-wrap gap-3 border-b border-subtle p-4">
                <input type="search" aria-label="Søk i hovedboken" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Søk tekst eller bilagsnr."
                  className="min-h-10 min-w-56 flex-1 rounded-[10px] border border-line-strong px-3 text-sm" />
                <select aria-label="Måned" value={month} onChange={(e) => setMonth(e.target.value)}
                  className="min-h-10 rounded-[10px] border border-line-strong bg-white px-2.5 text-sm">
                  <option value="">Hele {year}</option>
                  {fullMonths.map((m, i) => <option key={m} value={String(i + 1).padStart(2, '0')}>{m}</option>)}
                </select>
                <select aria-label="Konto" value={account} onChange={(e) => setAccount(e.target.value)}
                  className="min-h-10 rounded-[10px] border border-line-strong bg-white px-2.5 text-sm">
                  <option value="">Alle kontoer</option>
                  {accounts.map((b) => <option key={b.account} value={b.account}>{b.account} {b.name}</option>)}
                </select>
              </div>
              <table className="w-full min-w-[640px] border-collapse text-sm">
                <thead>
                  <tr className="bg-head text-left text-xs text-muted">
                    {['Bilag', 'Dato', 'Tekst', 'Konto', 'Debet', 'Kredit'].map((h) => (
                      <th key={h} className={cx('px-4 py-3 font-medium', (h === 'Debet' || h === 'Kredit') && 'text-right')}>{h}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {entries.flatMap((e) => e.lines.map((l, i) => (
                    <tr key={`${e.id}-${l.lineNumber}`} className={cx('border-t', i === 0 ? 'border-line' : 'border-subtle')}>
                      <td className="px-4 py-3 font-semibold whitespace-nowrap">{i === 0 ? e.reference : ''}</td>
                      <td className="px-4 py-3 text-body whitespace-nowrap">{i === 0 ? formatDate(e.date) : ''}</td>
                      <td className="px-4 py-3">
                        {i === 0 ? e.description : <span className="sr-only">{e.description}: </span>}
                        {l.description && <span className="block text-xs text-muted">{l.description}</span>}
                      </td>
                      <td className="px-4 py-3" title={l.accountName}>{l.account}</td>
                      <td className="tnum px-4 py-3 text-right">{formatAmount(l.debit)}</td>
                      <td className="tnum px-4 py-3 text-right">{formatAmount(l.credit)}</td>
                    </tr>
                  )))}
                  {entries.length === 0 && (
                    <tr><td colSpan={6} className="px-4 py-6 text-center text-muted">Ingen posteringer {q || account || month ? 'som passer valgene' : `i ${year}`}.</td></tr>
                  )}
                </tbody>
              </table>
            </section>
          )}

          {tab === 'mva' && vat.data && (
            <div className="flex flex-col gap-5">
              <section aria-label="MVA per termin" className="overflow-x-auto rounded-[18px] bg-white">
                <table className="w-full min-w-[640px] border-collapse text-sm">
                  <thead>
                    <tr className="border-b border-subtle bg-head">
                      <th className={th}>Termin</th>
                      <th className={cx(th, 'text-right')}>Utgående MVA</th>
                      <th className={cx(th, 'text-right')}>Inngående MVA</th>
                      <th className={cx(th, 'text-right')}>Å betale</th>
                      <th className={th}>Frist</th>
                    </tr>
                  </thead>
                  <tbody>
                    {vat.data.terms.map((t) => (
                      <tr key={t.term} className="border-b border-subtle">
                        <td className={td}><b>{t.term}. termin</b> <span className="text-muted">{termMonths[t.term - 1]}</span></td>
                        <td className={cx(td, 'tnum text-right')}>{formatKr(t.outputVat)}</td>
                        <td className={cx(td, 'tnum text-right')}>{formatKr(t.inputVat)}</td>
                        <td className={cx(td, 'tnum text-right font-semibold')}>{formatKr(t.payable)}</td>
                        <td className={td}>{formatDate(t.deadline)}</td>
                      </tr>
                    ))}
                    <tr className="font-bold">
                      <td className={td}>Hele {year}</td>
                      <td className={cx(td, 'tnum text-right')}>{formatKr(vat.data.outputVat)}</td>
                      <td className={cx(td, 'tnum text-right')}>{formatKr(vat.data.inputVat)}</td>
                      <td className={cx(td, 'tnum text-right')}>{formatKr(vat.data.payable)}</td>
                      <td className={td} />
                    </tr>
                  </tbody>
                </table>
              </section>
              {of('INCOME').some((b) => b.account === '3100' || b.account === '3200') && (
                <section className="flex max-w-[640px] flex-col gap-3 rounded-[18px] bg-white p-5">
                  <h2 className="m-0 text-base font-semibold">Omsetning uten MVA {year}</h2>
                  {of('INCOME').filter((b) => b.account === '3100' || b.account === '3200').map((b) => (
                    <div key={b.account} className="flex justify-between text-sm"><span>{b.account === '3100' ? 'Fritatt (0 %)' : 'Unntatt MVA'}</span><span className="tnum shrink-0 whitespace-nowrap">{formatKr(shown(b))}</span></div>
                  ))}
                </section>
              )}
              <p className="m-0 text-[13px] text-muted">
                Tallene er hentet fra hovedboken etter bilagsdato. Minus betyr penger til gode. Har du årstermin, bruker du summen for hele året. Kontroller fristen i Altinn, der du leverer MVA-meldingen.
              </p>
            </div>
          )}
        </>
      )}
    </AppShell>
  )
}
