import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Chevron, Icon, type IconName } from '../components/Icon'
import { buttonClass, cx } from '../components/ui'
import { Link } from '../router'
import { useSession } from '../session'
import { GettingStarted } from '../components/Oppsettsguide'
import OversiktEkte from './OversiktEkte'

type Kpi = {
  label: string
  value: string
  delta: string
  to: string
  card: string
  pill: string
  icon?: { name: IconName; box: string }
}

const kpis: Kpi[] = [
  { label: 'Inntekter', value: 'kr 412 650', delta: '▲ 8,2 % fra i fjor', to: 'regnskap', card: 'bg-positive-soft border-positive-line', pill: 'bg-positive-line text-positive-deep' },
  { label: 'Kostnader', value: 'kr 58 930', delta: '▼ 3,1 % fra i fjor', to: 'bilag', card: 'bg-negative-soft border-negative-line', pill: 'bg-negative-line text-negative-deep' },
  { label: 'Resultat', value: 'kr 353 720', delta: '▲ 10,4 % fra i fjor', to: 'regnskap', card: 'bg-brand-soft border-brand-line', pill: 'bg-brand-line text-brand-dark' },
  {
    label: 'Sendte fakturaer',
    value: '44',
    delta: '5 venter på betaling',
    to: 'fakturaer',
    card: 'bg-white border-line',
    pill: 'bg-subtle text-body',
    icon: { name: 'faktura', box: 'bg-subtle text-body' },
  },
]

// Per måned, i tusen kroner
const months = ['jan', 'feb', 'mar', 'apr', 'mai', 'jun', 'jul', 'aug', 'sep', 'okt', 'nov']
const inn = [28, 34, 41, 38, 30, 18, 12, 36, 44, 47, 39]
const kost = [5, 4, 7, 5, 6, 3, 2, 6, 8, 7, 6]
const res = [23, 30, 34, 33, 24, 15, 10, 30, 36, 40, 33]
const MAX = 50
const ticks = [0, 10, 20, 30, 40, 50]

const statusParts = [
  { label: 'Betalt', count: 38, amount: 'kr 351 200', color: 'bg-positive', width: '82.6%' },
  { label: 'Sendt, ikke betalt', count: 5, amount: 'kr 38 400', color: 'bg-brand', width: '10.9%' },
  { label: 'Forfalt', count: 1, amount: 'kr 6 200', color: 'bg-negative', width: '2.2%', red: true },
  { label: 'Utkast', count: 2, amount: 'kr 11 700', color: 'bg-line-strong', width: '4.3%' },
]

const todo = [
  { title: 'Godkjenn 2 fakturautkast', sub: 'Fra faste fakturaer', to: 'faste-fakturaer', dot: 'bg-brand' },
  { title: 'Purr faktura 2026-041', sub: '4 dager over forfall', to: 'faktura', dot: 'bg-negative' },
]

const card = 'rounded-[20px] bg-white shadow-card'

function BarChart() {
  return (
    <div className="flex min-h-60 flex-1 gap-2.5">
      {/* Y-akse */}
      <div aria-hidden="true" className="relative mb-[26px] w-6 text-xs text-faint">
        {ticks.map((t) => (
          <span key={t} className="absolute right-0 translate-y-1/2" style={{ bottom: `${(t / MAX) * 100}%` }}>
            {t}
          </span>
        ))}
      </div>
      <div className="flex min-w-0 flex-1 flex-col gap-2">
        <div
          role="img"
          aria-label="Søylediagram januar til november: inntektene er høyest i oktober med 47 tusen, kostnadene ligger mellom 2 og 8 tusen, resultatet er høyest i oktober med 40 tusen"
          className="relative min-h-[220px] flex-1"
        >
          {ticks.map((t) => (
            <span
              key={t}
              className={cx('absolute inset-x-0 border-t', t === 0 ? 'border-line' : 'border-dashed border-subtle')}
              style={{ bottom: `${(t / MAX) * 100}%` }}
            />
          ))}
          <div className="absolute inset-0 flex">
            {months.map((m, i) => (
              <div
                key={m}
                title={`${m}: inntekter ${inn[i]}, kostnader ${kost[i]}, resultat ${res[i]} tusen`}
                className="flex h-full flex-1 items-end justify-center gap-[3px]"
              >
                <span className="w-2.5 rounded-t bg-positive" style={{ height: `${(inn[i] / MAX) * 100}%` }} />
                <span className="w-2.5 rounded-t bg-negative" style={{ height: `${(kost[i] / MAX) * 100}%` }} />
                <span className="w-2.5 rounded-t bg-brand" style={{ height: `${(res[i] / MAX) * 100}%` }} />
              </div>
            ))}
          </div>
        </div>
        <div aria-hidden="true" className="flex h-[18px] text-xs leading-[18px] text-faint">
          {months.map((m) => (
            <span key={m} className="flex-1 text-center">
              {m}
            </span>
          ))}
        </div>
      </div>
    </div>
  )
}

function Ring({ pct, color, track, label }: { pct: number; color: string; track: string; label: string }) {
  const c = 2 * Math.PI * 26
  return (
    <svg role="img" aria-label={label} viewBox="0 0 64 64" className="size-14 flex-none">
      <circle cx="32" cy="32" r="26" fill="none" stroke={track} strokeWidth="8" />
      <circle
        cx="32"
        cy="32"
        r="26"
        fill="none"
        stroke={color}
        strokeWidth="8"
        strokeLinecap="round"
        strokeDasharray={pct >= 100 ? undefined : `${(c * pct) / 100} ${c}`}
        transform="rotate(-90 32 32)"
      />
    </svg>
  )
}

/**
 * Hilsen etter norsk tid (Europe/Oslo), uansett hvor nettleseren står.
 * 05–10 god morgen, 10–17 god dag, 17–23 god kveld. Om natten bare «Hei» («God natt» sier man når man går).
 */
export const greeting = (now = new Date()) => {
  const hour = Number(new Intl.DateTimeFormat('nb-NO', { hour: '2-digit', hourCycle: 'h23', timeZone: 'Europe/Oslo' }).format(now))
  return hour >= 5 && hour < 10 ? 'God morgen' : hour >= 10 && hour < 17 ? 'God dag' : hour >= 17 && hour < 23 ? 'God kveld' : 'Hei'
}

export default function Oversikt() {
  const session = useSession()
  const firstName = session.fullName.trim().split(/\s+/)[0]
  // Ekte tall så snart fakturaer eller regnskap er slått på. Eksempeldata bare når ingen av dem er det.
  if (session.invoices || session.accounting) return <OversiktEkte greeting={greeting()} firstName={firstName} />
  if (!session.demoPages) return <EmptyOverview greeting={greeting()} firstName={firstName} />

  return (
    <AppShell active="oversikt" mainClassName="gap-7 pt-9 pb-14">
      <header className="flex flex-wrap items-start justify-between gap-4">
        <div className="flex flex-col gap-1.5">
          <h1 className="m-0 text-[34px] leading-[1.15] font-light tracking-[-0.02em] text-soft-ink">
            {greeting()}, <b className="font-bold text-ink">{firstName}</b>
          </h1>
          <span className="text-base text-muted">Slik går det med <CompanyName /> i år</span>
        </div>
        <div className="flex flex-wrap items-center gap-2.5">
          <Link to="frister" aria-label="Varsler, 2 nye" className="relative flex size-11 items-center justify-center rounded-[10px] text-body hover:bg-white">
            <Icon name="bjelle" />
            <span className="absolute top-2.5 right-[11px] size-2 rounded-full border-2 border-canvas bg-negative" />
          </Link>
          <Link to="ny-faktura" className={buttonClass('primary', 'md', 'px-[18px]')}>
            <Icon name="pluss" size={16} strokeWidth={2.2} />
            Ny faktura
          </Link>
        </div>
      </header>
      {session.setupGuide && <GettingStarted />}

      {/* Nøkkeltall: 4 i bredden på laptop, 2 × 2 på iPad */}
      <section aria-label="Nøkkeltall" className="grid grid-cols-2 gap-4 min-[1280px]:grid-cols-4">
        {kpis.map((k) => (
          <Link key={k.label} to={k.to} className={cx('flex flex-col gap-2.5 rounded-[18px] border px-[22px] py-5 no-underline', k.card)}>
            <span className="flex min-h-9 items-center justify-between gap-2">
              <span className="text-[15px] font-medium text-body">{k.label}</span>
              {k.icon && (
                <span className={cx('flex size-9 items-center justify-center rounded-[10px]', k.icon.box)}>
                  <Icon name={k.icon.name} size={18} strokeWidth={2} />
                </span>
              )}
            </span>
            <span className="text-[30px] leading-[1.1] font-bold tracking-[-0.02em] text-ink">{k.value}</span>
            <span className={cx('self-start rounded-full px-2.5 py-[3px] text-[13px] font-semibold', k.pill)}>{k.delta}</span>
          </Link>
        ))}
      </section>

      <div className="flex flex-wrap items-stretch gap-5">
        <section aria-labelledby="h-chart" className={cx(card, 'box-border flex min-w-0 flex-[999_1_520px] flex-col gap-[18px] px-7 py-6')}>
          <div className="flex flex-wrap justify-between gap-3">
            <div className="flex flex-col gap-1">
              <h2 id="h-chart" className="m-0 text-lg font-semibold">
                Inntekter, kostnader og resultat
              </h2>
              <span className="text-sm text-muted">Per måned, i tusen kroner</span>
            </div>
            <div className="flex flex-wrap gap-4 text-[13px] text-body">
              {[
                ['Inntekter', 'bg-positive'],
                ['Kostnader', 'bg-negative'],
                ['Resultat', 'bg-brand'],
              ].map(([l, c]) => (
                <span key={l} className="flex items-center gap-1.5">
                  <span className={cx('size-2.5 rounded-[3px]', c)} />
                  {l}
                </span>
              ))}
            </div>
          </div>
          <BarChart />
        </section>

        <div className="flex min-w-0 flex-[1_1_300px] flex-col gap-5">
          <section aria-labelledby="h-res" className="flex flex-col gap-2 rounded-[20px] bg-brand px-7 py-6 text-white">
            <div className="flex items-center justify-between gap-3">
              <h2 id="h-res" className="m-0 text-base font-semibold text-brand-pale">
                Resultat i år
              </h2>
              <span className="rounded-full bg-white/16 px-2.5 py-1 text-[13px] font-semibold">▲ 10,4 %</span>
            </div>
            <span className="text-[36px] leading-[1.1] font-bold tracking-[-0.02em] whitespace-nowrap">kr 353 720</span>
            <span className="text-sm text-brand-pale">Etter kostnader · 86 % av inntektene</span>
            <svg aria-hidden="true" viewBox="0 0 300 60" preserveAspectRatio="none" className="mt-1 block h-14 w-full">
              <path
                d="M2 40 C30 30 50 22 80 25 S125 48 150 52 S200 18 230 12 S275 22 298 20"
                fill="none"
                stroke="#8EE4B4"
                strokeWidth="3"
                strokeLinecap="round"
                vectorEffect="non-scaling-stroke"
              />
            </svg>
          </section>
          <section aria-label="Betaling og levering" className={cx(card, 'grid flex-1 grid-cols-[repeat(auto-fit,minmax(120px,1fr))] items-center gap-4 px-6 py-[22px]')}>
            <div className="flex items-center gap-3">
              <Ring pct={86} color="#1F9D63" track="#E8F6EE" label="86 prosent betalt i tide" />
              <span className="flex flex-col">
                <span className="text-[13px] text-muted">Betalt i tide</span>
                <span className="text-[22px] font-bold">86 %</span>
              </span>
            </div>
            <div className="flex items-center gap-3">
              <Ring pct={100} color="#3E63DD" track="#3E63DD" label="100 prosent av EHF levert" />
              <span className="flex flex-col">
                <span className="text-[13px] text-muted">EHF levert</span>
                <span className="text-[22px] font-bold">100 %</span>
              </span>
            </div>
          </section>
        </div>
      </div>

      <div className="flex flex-wrap items-start gap-5">
        <section aria-labelledby="h-status" className={cx(card, 'box-border flex min-w-0 flex-[999_1_520px] flex-col gap-[18px] px-7 py-6')}>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 id="h-status" className="m-0 text-lg font-semibold">
              Fakturastatus
            </h2>
            <Link to="fakturaer" className="text-sm font-medium no-underline">
              Alle fakturaer →
            </Link>
          </div>
          <div role="img" aria-label="46 fakturaer: 38 betalt, 5 sendt, 1 forfalt, 2 utkast" className="flex h-3 gap-[3px] overflow-hidden rounded-full">
            {statusParts.map((p) => (
              <span key={p.label} className={p.color} style={{ width: p.width }} />
            ))}
          </div>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(130px,1fr))] gap-4">
            {statusParts.map((p) => (
              <div key={p.label} className="flex flex-col gap-1">
                <span className="flex items-center gap-2 text-sm text-muted">
                  <span className={cx('size-2 rounded-full', p.color)} />
                  {p.label}
                </span>
                <span className="text-[22px] font-bold">{p.count}</span>
                <span className={cx('text-[13px]', p.red ? 'text-negative-text' : 'text-muted')}>{p.amount}</span>
              </div>
            ))}
          </div>
        </section>

        <section aria-labelledby="h-todo" className={cx(card, 'flex min-w-0 flex-[1_1_300px] flex-col gap-2 p-6')}>
          <h2 id="h-todo" className="m-0 mb-1.5 text-lg font-semibold">
            Gjøremål
          </h2>
          {todo.map((t) => (
            <Link key={t.title} to={t.to} className="flex min-h-[52px] items-center gap-3 border-t border-subtle text-ink no-underline hover:text-ink">
              <span className={cx('size-2.5 flex-[0_0_10px] rounded-[3px]', t.dot)} />
              <span className="flex flex-1 flex-col">
                <span className="text-sm font-medium">{t.title}</span>
                <span className="text-[13px] text-muted">{t.sub}</span>
              </span>
              <Chevron />
            </Link>
          ))}
        </section>
      </div>
    </AppShell>
  )
}

/** Oversikten før det finnes fakturaer og tall */
function EmptyOverview({ greeting, firstName }: { greeting: string; firstName: string }) {
  const session = useSession()
  return (
    <AppShell active="oversikt" demo={false} mainClassName="gap-7 pt-9 pb-14">
      <header className="flex flex-col gap-1.5">
        <h1 className="m-0 text-[34px] leading-[1.15] font-light tracking-[-0.02em] text-soft-ink">
          {greeting}, <b className="font-bold text-ink">{firstName}</b>
        </h1>
        <span className="text-base text-muted">
          Oversikt for <CompanyName />
        </span>
      </header>
      {session.setupGuide && <GettingStarted />}
      <section aria-labelledby="h-first" className="flex flex-col items-center gap-3 rounded-[22px] bg-white px-6 py-14 text-center">
        <div className="flex size-14 items-center justify-center rounded-2xl bg-brand-tint text-brand">
          <Icon name="faktura" size={24} />
        </div>
        <h2 id="h-first" className="m-0 text-xl font-bold">Lag din første faktura</h2>
        <p className="m-0 max-w-[440px] text-sm leading-relaxed text-muted">
          Når du har sendt fakturaer, ser du inntekter, kostnader og hva som venter på betaling her.
        </p>
      </section>
    </AppShell>
  )
}
