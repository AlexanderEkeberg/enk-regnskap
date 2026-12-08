import { useState, type ReactNode } from 'react'
import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { authApi } from '../api/auth'
import { useAuthStatus } from '../auth/useAuthStatus'
import { operationsApi } from '../api/operations'
import type { AccountAction, EventCategory, FlagState, OperationsCompany, OperationsDashboard, OperationsEvent, OperationsFlag } from '../api/operations'
import { Button, Chip, cx, td, th, Timeline, Toggle, type Tone } from '../app/components/ui'
import { AuthCard, FormError, PasskeyIcon, primary, secondary, textButton } from '../auth/AuthForm'
import { loginWithPasskey, passkeysSupported, registerPasskey } from '../auth/passkey'
import { useAuthAction } from '../auth/useAuthAction'
import { isOpen, Recoveries, RecoveryChip } from './OperationsRecovery'

const flagLabels: Record<FlagState, string> = {
  OFF: 'Av', ONLY_ME: 'Bare meg', SELECTED: 'Utvalgte', ALL: 'Alle',
}

export function OperationsAccountSwitch({ refresh }: { refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  return (
    <AuthCard>
      <h1>Bytt til driftskonto</h1>
      <p>Du er logget inn som vanlig bruker. Logg ut for å åpne innloggingen til drift.</p>
      <div className="auth-stack">
        <button className={primary} disabled={busy} onClick={() => void run(async () => {
          await authApi.logout()
          await refresh()
        })}>Logg ut og fortsett til drift</button>
        <Link className={textButton} to="/">Tilbake til foretaket</Link>
        <FormError message={error} />
      </div>
    </AuthCard>
  )
}

export function OperationsLogin({ setup, refresh }: { setup: boolean; refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  const [showEnrollment, setShowEnrollment] = useState(false)
  const [passkeyCreated, setPasskeyCreated] = useState(false)
  return (
    <AuthCard footer={setup ? undefined : (
      <><span>Ikke driftsansvarlig?</span><Link className={textButton} to="/logg-inn">Til vanlig innlogging</Link></>
    )}>
      <h1>{setup ? 'Opprett passkey for drift' : 'Logg inn i drift'}</h1>
      <p>{setup ? 'Lag passkeyen som driftskontoen skal bruke.' : 'Bare for driftsansvarlig. Driftskontoen er adskilt fra ditt eget foretak.'}</p>
      <div className="auth-stack">
        {setup ? (
          <>
            <button className={primary} disabled={busy || !passkeysSupported()} onClick={() => void run(async () => {
              if (!passkeyCreated) {
                await registerPasskey('Driftskonto')
                setPasskeyCreated(true)
              }
              await loginWithPasskey()
              await refresh()
            })}>{passkeyCreated ? 'Logg inn med ny passkey' : 'Opprett passkey'}</button>
            <button className={textButton} disabled={busy} onClick={() => void run(async () => {
              await authApi.logout()
              await refresh()
            })}>Avbryt oppsett</button>
          </>
        ) : (
          <>
            <p className="auth-hint">Bruk passkeyen til driftskontoen. Første gang bruker du engangskoden fra terminalen under «Sett opp driftskonto».</p>
            <button className={primary} disabled={busy || !passkeysSupported()}
              onClick={() => void run(async () => { await loginWithPasskey(); await refresh() })}><PasskeyIcon />Logg inn med passkey</button>
            {!passkeysSupported() && <p>Passkey er utilgjengelig her. Åpne drift i et vanlig nettleservindu.</p>}
            <button className={textButton} disabled={busy} onClick={() => setShowEnrollment(!showEnrollment)}>
              {showEnrollment ? 'Skjul oppsett' : 'Sett opp driftskonto'}
            </button>
            {showEnrollment && (
              <form className="auth-stack" onSubmit={(event) => {
                event.preventDefault()
                const token = String(new FormData(event.currentTarget).get('token'))
                void run(async () => { await operationsApi.enroll(token); await refresh() })
              }}>
                <label className="auth-field">Engangskode
                  <input name="token" type="password" required autoComplete="off" maxLength={64} />
                </label>
                <button className={secondary} disabled={busy}>Start oppsett</button>
              </form>
            )}
          </>
        )}
        <FormError message={error} />
      </div>
    </AuthCard>
  )
}

/*
 * Driftssiden etter designet. Viser aldri fakturaer, bilag, beløp eller
 * regnskapstall – bare kontoer, status og tellere. Alle handlinger skrives i revisjonssporet på serveren.
 */

type Health = 'ok' | 'warn' | 'error'
type TabId = 'oversikt' | 'kontoer' | 'brytere' | 'jobber' | 'sikkerhet' | 'server'

const healthCls: Record<Health, { box: string; dot: string }> = {
  ok: { box: 'bg-positive-soft border-positive-line', dot: 'bg-positive' },
  warn: { box: 'bg-warn-soft border-warn-line', dot: 'bg-warn' },
  error: { box: 'bg-negative-soft border-negative-line', dot: 'bg-negative' },
}
const levelColor: Record<FlagState, string> = { OFF: 'text-body', ONLY_ME: 'text-brand-dark', SELECTED: 'text-warn-text', ALL: 'text-positive-text' }
const section = 'flex flex-col gap-3 rounded-[18px] bg-white p-5'
const listRow = 'flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3'
const busyCls = 'disabled:cursor-default disabled:opacity-60'
const DAY = 86_400_000

const formatTime = (iso: string | null | undefined) => {
  if (!iso) return '–'
  const date = new Date(iso)
  const time = date.toLocaleTimeString('nb-NO', { hour: '2-digit', minute: '2-digit' })
  const days = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(iso).setHours(0, 0, 0, 0)) / DAY)
  if (days === 0) return `i dag ${time}`
  if (days === 1) return `i går ${time}`
  if (days === -1) return `i morgen ${time}`
  return `${date.toLocaleDateString('nb-NO', { day: '2-digit', month: '2-digit' })} ${time}`
}
const formatDate = (iso: string | null) => iso ? new Date(iso).toLocaleDateString('nb-NO', { day: '2-digit', month: '2-digit' }) : '–'
const daysSince = (iso: string | null) => iso ? Math.floor((Date.now() - new Date(iso).getTime()) / DAY) : null
const formatOrgNr = (org: string) => org.replace(/(\d{3})(\d{3})(\d{3})/, '$1 $2 $3')

function H2({ title, sub, right }: { title: string; sub?: ReactNode; right?: ReactNode }) {
  return (
    <div className="flex flex-wrap items-end justify-between gap-2">
      <div className="flex flex-col gap-0.5">
        <h2 className="m-0 text-base font-semibold">{title}</h2>
        {sub && <span className="text-[13px] text-muted">{sub}</span>}
      </div>
      {right}
    </div>
  )
}

function Tile({ label, value, sub, health }: { label: string; value: string; sub: string; health: Health }) {
  return (
    <div className={cx('flex flex-col gap-1 rounded-2xl border p-4', healthCls[health].box)}>
      <span className="flex items-center gap-2 text-[13px] text-body">
        <span className={cx('size-2 rounded-full', healthCls[health].dot)} />
        {label}
      </span>
      <b className="text-xl">{value}</b>
      <span className="text-xs text-muted">{sub}</span>
    </div>
  )
}

function KeyVal({ rows }: { rows: Array<[string, ReactNode]> }) {
  return (
    <div className="flex flex-col gap-2.5">
      {rows.map(([k, v]) => (
        <div key={k} className="flex justify-between gap-4 text-sm">
          <span className="text-muted">{k}</span>
          <b className="text-right">{v}</b>
        </div>
      ))}
    </div>
  )
}

function Meter({ label, value, max, unit, pct, health }: { label: string; value: string; max: string; unit: string; pct: number; health: Health }) {
  return (
    <div className="flex flex-col gap-1.5">
      <div className="flex justify-between text-sm">
        <span className="text-body">{label}</span>
        <span><b>{value}</b> <span className="text-muted">av {max} {unit}</span></span>
      </div>
      <div className="h-2 overflow-hidden rounded-full bg-line" role="meter" aria-label={label} aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100}>
        <div className={cx('h-full rounded-full', healthCls[health].dot)} style={{ width: `${pct}%` }} />
      </div>
    </div>
  )
}

/* ---------- Hendelser ---------- */

const jobNames: Record<string, string> = { outbox: 'Send utboks', gjenoppretting: 'Gjenoppretting av innlogging' }

/** Klokkeslett alene når hendelsene står gruppert under en dag */
const clock = (iso: string) => new Date(iso).toLocaleTimeString('nb-NO', { hour: '2-digit', minute: '2-digit' })

function dayLabel(iso: string) {
  const days = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(iso).setHours(0, 0, 0, 0)) / DAY)
  if (days === 0) return 'I dag'
  if (days === 1) return 'I går'
  const label = new Date(iso).toLocaleDateString('nb-NO', { weekday: 'long', day: 'numeric', month: 'long' })
  return label.charAt(0).toUpperCase() + label.slice(1)
}

/** Hendelser gruppert per dag, nyeste først */
function EventLog({ events, flags }: { events: OperationsEvent[]; flags: OperationsFlag[] }) {
  if (events.length === 0) return <span className="text-sm text-muted">Ingen hendelser ennå.</span>
  const groups: Array<{ day: string; events: OperationsEvent[] }> = []
  for (const e of events) {
    const day = dayLabel(e.occurredAt)
    if (groups.at(-1)?.day === day) groups.at(-1)!.events.push(e)
    else groups.push({ day, events: [e] })
  }
  return (
    <div className="flex flex-col gap-4">
      {groups.map((g) => (
        <div key={g.day} className="flex flex-col gap-2.5">
          <h3 className="m-0 text-xs font-semibold tracking-wide text-muted uppercase">{g.day}</h3>
          <Timeline items={g.events.map((e) => eventItem(e, flags, clock(e.occurredAt)))} />
        </div>
      ))}
    </div>
  )
}

function eventItem(e: OperationsEvent, flags: OperationsFlag[], time = formatTime(e.occurredAt)) {
  const firm = e.companyName ?? 'et foretak'
  const flag = (detail: string | null) => {
    const [key, state] = (detail ?? '').split(' → ')
    return { name: flags.find((f) => f.key === key)?.description ?? key, level: flagLabels[state as FlagState] ?? state }
  }
  switch (e.type) {
    case 'COMPANY_REVIEWED':
      return e.detail === 'APPROVED'
        ? { color: 'bg-positive', title: `Godkjente ${firm}`, sub: time }
        : { color: 'bg-negative', title: `Avviste ${firm}`, sub: time }
    case 'FEATURE_FLAG_CHANGED': {
      const f = flag(e.detail)
      return { color: 'bg-brand', title: `Satt «${f.name}» til ${f.level}`, sub: time }
    }
    case 'ACCOUNT_BLOCKED': return { color: 'bg-negative', title: `Sperret ${firm}`, sub: time }
    case 'ACCOUNT_DELETED': return { color: 'bg-negative', title: `Slettet kontoen med org.nr. ${e.detail ?? ''}`, sub: time }
    case 'ACCOUNT_UNBLOCKED': return { color: 'bg-positive', title: `Opphevet sperringen av ${firm}`, sub: time }
    case 'ACCOUNT_UNLOCKED': return { color: 'bg-warn', title: `Låste opp ${firm}`, sub: time }
    case 'SESSIONS_REVOKED': return { color: 'bg-warn', title: `Logget ut ${firm} overalt`, sub: `${time} · ${e.detail ?? 0} økter` }
    case 'MAINTENANCE_CHANGED': return { color: 'bg-warn', title: `Slo vedlikeholdsmodus ${e.detail ?? ''}`, sub: time }
    case 'BANNER_CHANGED': return { color: 'bg-brand', title: 'Endret meldingen til alle brukere', sub: time }
    case 'RECOVERY_REQUESTED': return { color: 'bg-brand', title: 'Ba om hjelp til innlogging', sub: `${time} · ${firm}` }
    case 'RECOVERY_CONFIRMED': return { color: 'bg-warn', title: 'Du bekreftet personen på telefon', sub: `${time} · ${firm} · bekreftet med din passkey · 24 timers ventetid startet` }
    case 'RECOVERY_LINK_SENT': return { color: 'bg-brand', title: 'Lenke til nytt oppsett sendt', sub: `${time} · ${firm}` }
    case 'RECOVERY_COMPLETED': return { color: 'bg-positive', title: 'Ny innlogging laget', sub: `${time} · ${firm} · gamle innloggingsmåter fjernet, andre enheter logget ut` }
    case 'RECOVERY_STOPPED': return { color: 'bg-negative', title: e.detail === 'REJECTED' ? 'Avviste hjelp til innlogging' : 'Gjenoppretting stoppet',
      sub: `${time} · ${firm}${e.detail === 'USER' ? ' · av brukeren' : e.detail === 'ATTEMPTS' ? ' · fem feil koder' : ''}` }
    case 'RECOVERY_EXPIRED': return { color: 'bg-faint', title: 'Gjenoppretting utløpt', sub: `${time} · ${firm}` }
    case 'OUTBOX_RETRIED': return { color: 'bg-brand', title: 'Prøvde utboksen på nytt', sub: `${time} · ${firm}` }
    case 'JOB_RUN_REQUESTED': return { color: 'bg-brand', title: `Kjørte «${jobNames[e.detail ?? ''] ?? e.detail}» manuelt`, sub: time }
    case 'LOGIN_SUCCEEDED': return { color: 'bg-faint', title: 'Logget inn med passkey', sub: time }
    default: return { color: 'bg-faint', title: e.type, sub: time }
  }
}

/* ---------- Trenger deg nå ---------- */

type Todo = { tone: Tone; tag: string; title: string; sub: string; action: string; tab: TabId }

function todos(data: OperationsDashboard): Todo[] {
  const list: Todo[] = []
  data.recoveries.filter((r) => r.status === 'REQUESTED').forEach((r) => list.push({
    tone: 'red', tag: 'Konto', title: `${r.companyName} har mistet all innlogging`,
    sub: `Ba om hjelp ${formatTime(r.requestedAt)} · ring og bekreft personen`, action: 'Hjelp brukeren', tab: 'kontoer',
  }))
  data.companies.filter((c) => c.status === 'PENDING').forEach((c) => list.push({
    tone: 'blue', tag: 'Konto', title: `${c.name} venter på godkjenning`,
    sub: `Registrert ${formatTime(c.applicant?.registeredAt)} · ${c.applicant?.legalForm ?? 'ENK'}`, action: 'Se kontoen', tab: 'kontoer',
  }))
  data.deliveries.failing.filter((d) => !d.nextAttemptAt).forEach((d) => list.push({
    tone: 'red', tag: 'Utboks', title: `${d.channel === 'EHF' ? 'En EHF' : 'En e-post'} kom ikke fram etter ${d.attempts} forsøk`,
    sub: `${d.companyName} · ${formatTime(d.updatedAt)}`, action: 'Se jobben', tab: 'jobber',
  }))
  if (data.outbox.retrying > 0) list.push({
    tone: 'red', tag: 'Utboks', title: `${data.outbox.retrying} hendelser i utboksen feiler`, sub: 'Prøves på nytt automatisk', action: 'Se jobben', tab: 'jobber',
  })
  if (data.backup.configured) {
    const age = daysSince(data.backup.lastSuccess)
    if (age === null || age >= 2) list.push({
      tone: 'red', tag: 'Backup', title: age === null ? 'Ingen vellykket backup ennå' : `Ingen vellykket backup på ${age} dager`,
      sub: 'Skal kjøre hver natt', action: 'Se backup', tab: 'server',
    })
    const test = daysSince(data.backup.lastRestoreTest)
    if (test === null || test > 31) list.push({
      tone: 'amber', tag: 'Backup', title: test === null ? 'Gjenoppretting er ikke testet ennå' : `Gjenoppretting er ikke testet på ${test} dager`,
      sub: 'Mål: én test i måneden', action: 'Se backup', tab: 'server',
    })
  }
  if (data.notice.maintenance) list.push({
    tone: 'amber', tag: 'Vedlikehold', title: 'Vedlikeholdsmodus er på', sub: 'Brukerne kommer ikke inn', action: 'Slå av', tab: 'server',
  })
  return list
}

/* ---------- Oversikt ---------- */

function Oversikt({ data, go }: { data: OperationsDashboard; go: (t: TabId) => void }) {
  const tasks = todos(data)
  const approved = data.companies.filter((c) => c.status === 'APPROVED')
  const recent = approved.filter((c) => (daysSince(c.account?.lastLoginAt ?? null) ?? 99) < 7).length
  const backupAge = daysSince(data.backup.lastSuccess)
  const heap = data.server.heapMaxMb ? data.server.heapUsedMb / data.server.heapMaxMb : 0
  const failedOut = data.outbox.retrying + data.deliveries.failed
  return (
    <>
      <section className={section}>
        <H2 title="Trenger deg nå" sub="Det som venter på en handling fra deg. Tomt betyr at alt går av seg selv." />
        {tasks.length === 0 && <p className="m-0 text-sm text-positive-text">Ingenting venter. Alt går av seg selv.</p>}
        {tasks.map((t, i) => (
          <div key={i} className={listRow}>
            <Chip tone={t.tone} className="min-w-16 justify-center">{t.tag}</Chip>
            <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
              <b className="text-sm">{t.title}</b>
              <span className="text-[13px] text-muted">{t.sub}</span>
            </span>
            <Button variant="secondary" size="sm" onClick={() => go(t.tab)}>{t.action}</Button>
          </div>
        ))}
      </section>

      <section aria-label="Status" className="flex flex-col gap-3">
        <H2 title="Status nå" sub="Det appen selv kan se. Overvåking utenfra varsler deg på telefonen hvis appen ikke svarer." />
        <div className="grid grid-cols-3 gap-3 min-[1280px]:grid-cols-6">
          <Tile label="Appen" value="Oppe" health="ok" sub={`startet ${formatTime(data.server.startedAt)}`} />
          <Tile label="Database" value="OK" health="ok" sub={`${data.server.databaseMb} MB`} />
          <Tile label="Siste backup" value={data.backup.configured ? formatTime(data.backup.lastSuccess) : 'Ikke satt opp'}
            health={!data.backup.configured ? 'warn' : backupAge !== null && backupAge < 2 ? 'ok' : 'error'}
            sub={data.backup.configured ? 'kryptert, utenfor serveren' : 'kjøres av skript på serveren'} />
          <Tile label="Utboks" value={failedOut ? `${failedOut} feilet` : `${data.outbox.pending} venter`} health={failedOut ? 'warn' : 'ok'}
            sub={`${data.outbox.processedToday} behandlet i dag`} />
          <Tile label="Utsending" value={`${data.deliveries.sentToday} sendt`} health={data.deliveries.failed ? 'warn' : 'ok'}
            sub={`i dag · ${data.deliveries.ehfSentMonth} EHF denne måneden`} />
          <Tile label="Minne, appen" value={`${Math.round(heap * 100)} %`} health={heap > 0.9 ? 'error' : heap > 0.75 ? 'warn' : 'ok'}
            sub={`${data.server.heapUsedMb} av ${data.server.heapMaxMb} MB`} />
        </div>
      </section>

      <div className="grid gap-5 lg:grid-cols-[1.4fr_1fr]">
        <section className={section}>
          <H2 title="Siste hendelser" right={<button type="button" onClick={() => go('sikkerhet')} className="cursor-pointer bg-transparent text-[13px] font-semibold text-brand">Hele loggen</button>} />
          {/* Fyller høyden ved siden av nøkkeltallene og ruller inne i boksen, i stedet for å gjøre raden høyere */}
          <div className="relative min-h-[240px] flex-1">
            <div tabIndex={0} aria-label="Siste hendelser, rull for flere" className="absolute inset-0 -mr-2 overflow-y-auto pr-2 pb-6 [scrollbar-width:thin] focus-visible:outline-2 focus-visible:outline-brand">
              <EventLog events={data.events.slice(0, 15)} flags={data.flags} />
            </div>
            <span aria-hidden="true" className="pointer-events-none absolute inset-x-0 bottom-0 h-8 bg-gradient-to-t from-white to-transparent" />
          </div>
        </section>
        <div className="flex flex-col gap-5">
          <section className={section}>
            <H2 title="Nøkkeltall" />
            <KeyVal rows={[
              ['Aktive kontoer', approved.length],
              ['Venter på godkjenning', data.companies.filter((c) => c.status === 'PENDING').length],
              ['Innlogget siste 7 dager', `${recent} av ${approved.length}`],
              ['EHF sendt denne måneden', data.deliveries.ehfSentMonth],
              ['Mislykkede innlogginger i dag', data.security.failedLoginsToday],
            ]} />
          </section>
          <Alerts connected={!data.integrations.find((i) => i.name === 'Overvåking utenfra')?.demo} />
        </div>
      </div>
    </>
  )
}

/** Varslene overvåkingstjenesten bør sende. Appen sender ikke disse selv. */
const alerts: Array<[string, string]> = [
  ['Appen svarer ikke', 'Helsesiden svarer ikke to minutter på rad'],
  ['EHF feiler', 'En sending har gitt opp etter alle forsøk'],
  ['Backup uteblir', 'Ingen vellykket backup siste døgn'],
  ['Disk over 80 %', 'Serveren holder på å bli full'],
  ['Mange mislykkede innlogginger', 'Mer enn 20 i løpet av en time'],
  ['Sertifikat utløper snart', 'HTTPS-sertifikatet fornyes ikke, 14 dager igjen'],
]

function Alerts({ connected }: { connected: boolean }) {
  return (
    <section className={section}>
      <H2 title="Varsler til deg" right={<Chip tone={connected ? 'green' : 'amber'}>{connected ? 'Koblet til' : 'Ikke koblet til'}</Chip>}
        sub={connected
          ? 'Overvåkingstjenesten sender disse på e-post og som varsel på telefonen.'
          : 'Disse bør settes opp i overvåkingstjenesten når serveren er på plass. Appen sender dem ikke selv.'} />
      <ul className="m-0 flex list-none flex-col gap-2 p-0">
        {alerts.map(([title, sub]) => (
          <li key={title} className="flex items-start gap-2.5 text-sm">
            <span aria-hidden="true" className={cx('mt-1.5 size-2 shrink-0 rounded-full', connected ? 'bg-positive' : 'bg-line-strong')} />
            <span className="flex flex-col"><b className="font-semibold">{title}</b><span className="text-xs text-muted">{sub}</span></span>
          </li>
        ))}
      </ul>
    </section>
  )
}

/* ---------- Kontoer ---------- */

function accountState(c: OperationsCompany): { tone: Tone; label: string } {
  if (c.status === 'PENDING') return { tone: 'blue', label: 'Venter' }
  if (c.status === 'REJECTED') return { tone: 'gray', label: 'Avvist' }
  if (c.account?.status === 'DISABLED') return { tone: 'red', label: 'Sperret' }
  if (c.account?.lockedUntil) return { tone: 'amber', label: `Låst til ${new Date(c.account.lockedUntil).toLocaleTimeString('nb-NO', { hour: '2-digit', minute: '2-digit' })}` }
  return { tone: 'green', label: 'Aktiv' }
}

type Bulk = 'APPROVED' | 'REJECTED' | AccountAction
const bulkInfo: Record<Bulk, { label: string; fits: (c: OperationsCompany) => boolean; confirm?: string }> = {
  APPROVED: { label: 'Godkjenn', fits: (c) => c.status === 'PENDING' },
  REJECTED: { label: 'Avvis', fits: (c) => c.status === 'PENDING', confirm: 'Avvise' },
  logout: { label: 'Logg ut overalt', fits: (c) => (c.account?.sessions ?? 0) > 0 && c.account?.status !== 'DISABLED', confirm: 'Logge ut på alle enheter for' },
  unlock: { label: 'Lås opp', fits: (c) => !!c.account?.lockedUntil },
  block: { label: 'Sperr', fits: (c) => c.status !== 'PENDING' && !c.own && !!c.account && c.account.status !== 'DISABLED', confirm: 'Sperre' },
  unblock: { label: 'Opphev sperring', fits: (c) => c.account?.status === 'DISABLED' },
  delete: { label: 'Slett konto', fits: (c) => !c.own },
}

function Kontoer({ data, refresh }: { data: OperationsDashboard; refresh: () => Promise<unknown> }) {
  const { busy, error, run } = useAuthAction()
  const [selected, setSelected] = useState<string[]>([])
  const [result, setResult] = useState('')
  const pending = data.companies.filter((c) => c.status === 'PENDING')
  const order = { PENDING: 2, APPROVED: 0, REJECTED: 3 }
  const all = [...data.companies].sort((a, b) => order[a.status] - order[b.status] || Number(b.own) - Number(a.own))
  const chosen = all.filter((c) => selected.includes(c.orgNumber))
  const allChosen = all.length > 0 && chosen.length === all.length

  const perform = (action: Bulk, companies: OperationsCompany[]) => {
    const targets = companies.filter(bulkInfo[action].fits)
    if (targets.length === 0) return
    const info = bulkInfo[action]
    const names = targets.map((c) => c.name).join(', ')
    if (action === 'delete') {
      const text = targets.length === 1
        ? `Slette kontoen til ${names} for godt? Innloggingen, foretaket og alt som ikke er bokført slettes og kan ikke hentes tilbake. `
          + 'Kontoer med bokført regnskap kan ikke slettes, bare sperres.\n\nSkriv org.nr. for å bekrefte:'
        : `Slette ${targets.length} kontoer for godt (${names})? Kontoer med bokført regnskap kan ikke slettes, og slettingen stopper der.\n\nSkriv SLETT for å bekrefte:`
      const answer = window.prompt(text)?.replace(/\s/g, '')
      if (answer !== (targets.length === 1 ? targets[0].orgNumber : 'SLETT')) return
    } else if (info.confirm && !window.confirm(`${info.confirm} ${targets.length === 1 ? names : `${targets.length} kontoer (${names})`}?`
      + (action === 'block' ? ' Innlogging og sending stoppes til du opphever sperringen. Ingen data slettes.' : ''))) return
    setResult('')
    void run(async () => {
      let done = 0
      try {
        for (const c of targets) {
          if (action === 'APPROVED' || action === 'REJECTED') await operationsApi.review(c.orgNumber, action)
          else await operationsApi.account(c.orgNumber, action)
          done++
        }
      } finally {
        if (companies.length > 1) {
          const skipped = companies.length - targets.length
          setResult(`${info.label}: ${done} av ${targets.length} utført${skipped ? ` · ${skipped} hoppet over fordi handlingen ikke passer` : ''}.`)
          setSelected([])
        }
        await refresh()
      }
    })
  }

  return (
    <>
      <Recoveries recoveries={data.recoveries} refresh={refresh} />
      <section className={section}>
        <H2 title="Venter på godkjenning" sub="Godkjenn når du har sjekket at personen er innehaver av foretaket." />
        {pending.length === 0 && <span className="text-sm text-muted">Ingen kontoer venter.</span>}
        {pending.map((c) => (
          <div key={c.orgNumber} className={listRow} data-pending={c.orgNumber}>
            <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
              <b className="text-sm">{c.applicant?.fullName ?? 'Ukjent'} · {c.name}</b>
              <span className="text-[13px] text-muted">{c.applicant?.email} · org.nr. {formatOrgNr(c.orgNumber)} · {formatTime(c.applicant?.registeredAt)}</span>
            </span>
            <Chip tone="green">{c.applicant?.legalForm ?? 'ENK'} i Enhetsregisteret</Chip>
            <div className="flex gap-1.5">
              <Button variant="success" size="sm" className={busyCls} disabled={busy} onClick={() => perform('APPROVED', [c])}>Godkjenn</Button>
              <Button variant="dangerOutline" size="sm" className={busyCls} disabled={busy} onClick={() => perform('REJECTED', [c])}>Avvis</Button>
            </div>
          </div>
        ))}
      </section>

      <section className="overflow-x-auto rounded-[18px] bg-white">
        <div className="flex flex-col gap-3 px-5 pt-5 pb-2">
          <H2 title="Alle kontoer" sub="Bare navn, status og tellere. Du kan aldri logge inn som en bruker eller se regnskapet deres. Kryss av for å gjøre det samme med flere kontoer." />
          {chosen.length > 0 && (
            <div role="toolbar" aria-label="Valgte kontoer" className="flex flex-wrap items-center gap-2 rounded-xl border border-brand-line bg-brand-soft p-2.5">
              <b className="px-1 text-sm">{chosen.length} valgt</b>
              {(Object.keys(bulkInfo) as Bulk[]).map((action) => {
                const count = chosen.filter(bulkInfo[action].fits).length
                if (count === 0) return null
                return (
                  <Button key={action} size="sm" className={busyCls} disabled={busy}
                    variant={action === 'block' || action === 'REJECTED' ? 'dangerOutline' : action === 'APPROVED' ? 'success' : 'secondary'}
                    onClick={() => perform(action, chosen)}>
                    {bulkInfo[action].label}{count < chosen.length ? ` (${count})` : ''}
                  </Button>
                )
              })}
              <span className="flex-1" />
              <button type="button" className="cursor-pointer bg-transparent text-[13px] font-semibold text-brand" onClick={() => setSelected([])}>Fjern valg</button>
            </div>
          )}
          {result && <p role="status" className="m-0 text-sm text-body">{result}</p>}
          <FormError message={error} />
        </div>
        <table className="w-full min-w-[860px] border-collapse text-sm">
          <thead>
            <tr className="border-b border-line">
              <th className={cx(th, 'w-10')}>
                <input type="checkbox" aria-label="Velg alle kontoer" checked={allChosen} disabled={all.length === 0}
                  onChange={() => setSelected(allChosen ? [] : all.map((c) => c.orgNumber))} />
              </th>
              <th className={th}>Foretak</th>
              <th className={th}>Status</th>
              <th className={th}>Innlogging</th>
              <th className={th}>Sist innlogget</th>
              <th className={cx(th, 'text-right')}>Økter</th>
              <th className={cx(th, 'text-right')}>EHF i mnd.</th>
              <th className={cx(th, 'text-right')}>Handling</th>
            </tr>
          </thead>
          <tbody>
            {all.length === 0 && <tr><td className={cx(td, 'text-muted')} colSpan={8}>Ingen foretak er registrert.</td></tr>}
            {all.map((c) => {
              const a = c.account
              const state = accountState(c)
              const on = selected.includes(c.orgNumber)
              const recovery = data.recoveries.find((r) => r.orgNumber === c.orgNumber && isOpen(r))
              return (
                <tr key={c.orgNumber} data-org={c.orgNumber} className={cx('border-b border-line last:border-0', on && 'bg-brand-soft')}>
                  <td className={td}>
                    <input type="checkbox" aria-label={`Velg ${c.name}`} checked={on}
                      onChange={() => setSelected(on ? selected.filter((o) => o !== c.orgNumber) : [...selected, c.orgNumber])} />
                  </td>
                  <td className={td}>
                    <span className="inline-flex items-center gap-2"><b>{c.name}</b>{c.own && <Chip tone="blue">Ditt eget</Chip>}</span>
                    {recovery && <span className="mt-1 block"><RecoveryChip recovery={recovery} prefix="Gjenoppretting:" /></span>}
                  </td>
                  <td className={td}><Chip tone={state.tone}>{state.label}</Chip></td>
                  <td className={td}>{!a || c.status === 'PENDING' ? '–' : a.passkey ? 'Passkey' : a.totp ? 'Passord + TOTP' : 'Ikke satt opp'}</td>
                  <td className={cx(td, 'text-muted')}>{formatTime(a?.lastLoginAt)}</td>
                  <td className={cx(td, 'tnum text-right')}>{c.status === 'PENDING' ? '–' : a?.sessions ?? 0}</td>
                  <td className={cx(td, 'tnum text-right')}>{c.status === 'PENDING' ? '–' : a?.ehfThisMonth ?? 0}</td>
                  <td className={cx(td, 'text-right')}>
                    {c.status === 'PENDING' ? (
                      <div className="inline-flex items-center gap-1.5">
                        <span className="text-[13px] text-muted">Se over</span>
                        {bulkInfo.delete.fits(c) && <Button variant="dangerOutline" size="sm" className={busyCls} disabled={busy} onClick={() => perform('delete', [c])}>Slett</Button>}
                      </div>
                    ) : (
                      <div className="inline-flex gap-1.5">
                        {bulkInfo.unlock.fits(c) && <Button variant="secondary" size="sm" className={busyCls} disabled={busy} onClick={() => perform('unlock', [c])}>Lås opp nå</Button>}
                        {bulkInfo.logout.fits(c) && <Button variant="secondary" size="sm" className={busyCls} disabled={busy} onClick={() => perform('logout', [c])}>Logg ut overalt</Button>}
                        {bulkInfo.block.fits(c) && <Button variant="dangerOutline" size="sm" className={busyCls} disabled={busy} onClick={() => perform('block', [c])}>Sperr</Button>}
                        {bulkInfo.unblock.fits(c) && <Button variant="secondary" size="sm" className={busyCls} disabled={busy} onClick={() => perform('unblock', [c])}>Opphev sperring</Button>}
                        {bulkInfo.delete.fits(c) && <Button variant="dangerOutline" size="sm" className={busyCls} disabled={busy} onClick={() => perform('delete', [c])}>Slett</Button>}
                      </div>
                    )}
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
      </section>
      <p className="m-0 text-[13px] text-muted">
        «Sperr» stopper innlogging og logger ut alle økter til du opphever den. Data slettes ikke.
        «Slett» fjerner innloggingen og foretaket for godt, men bare når ingenting er bokført; regnskap må oppbevares i fem år. Hver handling her skrives i revisjonssporet.
      </p>
    </>
  )
}

/* ---------- Funksjonsbrytere ---------- */

function FlagRow({ flag, companies, refresh }: { flag: OperationsFlag; companies: OperationsCompany[]; refresh: () => Promise<unknown> }) {
  const { busy, error, run } = useAuthAction()
  const [choosing, setChoosing] = useState(false)
  const [selected, setSelected] = useState(flag.orgNumbers)
  const save = (state: FlagState, orgs: string[]) => void run(async () => {
    await operationsApi.changeFlag(flag.key, state, orgs)
    setChoosing(false)
    await refresh()
  })
  const level = choosing ? 'SELECTED' : flag.state
  return (
    <div role="group" aria-label={flag.description} className={cx(listRow, 'flex-col items-stretch')}>
      <div className="flex flex-wrap items-center gap-3">
        <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
          <b className="text-sm">{flag.description}</b>
          <span className="text-xs text-muted">
            {flag.key}{flag.state === 'SELECTED' && ` · på for ${flag.orgNumbers.length} foretak`} · endret {formatDate(flag.updatedAt)}
          </span>
        </span>
        <div role="radiogroup" aria-label={flag.description} className="flex gap-0.5 rounded-[10px] bg-line p-[3px]">
          {(Object.keys(flagLabels) as FlagState[]).map((v) => {
            const on = level === v
            return (
              <button key={v} type="button" role="radio" aria-checked={on} disabled={busy}
                onClick={() => {
                  if (v === 'SELECTED') { setSelected(flag.orgNumbers); setChoosing(true) } else if (v !== flag.state || choosing) { setChoosing(false); save(v, []) }
                }}
                className={cx('min-h-8 cursor-pointer rounded-lg px-3 text-[13px]', busyCls,
                  on ? cx('bg-white font-semibold shadow-[0_1px_2px_rgb(16_24_40/0.1)]', levelColor[v]) : 'bg-transparent font-medium text-muted')}>
                {flagLabels[v]}
              </button>
            )
          })}
        </div>
      </div>
      {(choosing || flag.state === 'SELECTED') && (
        <fieldset className="m-0 flex min-w-0 flex-col gap-3 rounded-xl border border-line bg-white p-4">
          <legend className="sr-only">Utvalgte foretak</legend>
          <div className="flex flex-wrap items-baseline justify-between gap-2">
            <b className="text-sm">Hvem skal få funksjonen?</b>
            <span className="text-[13px] text-muted">{(choosing ? selected : flag.orgNumbers).length} av {companies.length} valgt</span>
          </div>
          {companies.length === 0 && <span className="text-sm text-muted">Ingen godkjente foretak ennå.</span>}
          <div className="grid gap-2 sm:grid-cols-2">
            {companies.map((c) => {
              const checked = (choosing ? selected : flag.orgNumbers).includes(c.orgNumber)
              return (
                <label key={c.orgNumber} className={cx('relative flex cursor-pointer items-center gap-3 rounded-[10px] border px-3 py-2.5 transition-colors',
                  checked ? 'border-brand bg-brand-soft' : 'border-line hover:border-line-strong', busy && 'cursor-default opacity-60')}>
                  <input type="checkbox" disabled={busy} checked={checked} className="absolute inset-0 m-0 cursor-pointer opacity-0"
                    onChange={(e) => {
                      const base = choosing ? selected : flag.orgNumbers
                      setChoosing(true)
                      setSelected(e.target.checked ? [...base, c.orgNumber] : base.filter((o) => o !== c.orgNumber))
                    }} />
                  <span aria-hidden="true" className={cx('flex size-5 shrink-0 items-center justify-center rounded-md border',
                    checked ? 'border-brand bg-brand text-white' : 'border-line-strong bg-white')}>
                    {checked && <svg viewBox="0 0 16 16" className="size-3.5" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round"><path d="M3.5 8.5l3 3 6-7" /></svg>}
                  </span>
                  <span className="flex min-w-0 flex-col">
                    <span className="truncate text-sm font-semibold">{c.name}{c.own && <span className="font-normal text-muted"> · ditt eget</span>}</span>
                    <span className="text-xs text-muted">org.nr. {formatOrgNr(c.orgNumber)}</span>
                  </span>
                </label>
              )
            })}
          </div>
          {choosing && (
            <div className="flex flex-wrap items-center gap-1.5 border-t border-line pt-3">
              <Button size="sm" className={busyCls} disabled={busy || selected.length === 0} onClick={() => save('SELECTED', selected)}>Lagre utvalg</Button>
              <Button variant="secondary" size="sm" disabled={busy} onClick={() => setChoosing(false)}>Avbryt</Button>
              {selected.length === 0 && <span className="text-[13px] text-muted">Velg minst ett foretak.</span>}
            </div>
          )}
        </fieldset>
      )}
      <FormError message={error} />
    </div>
  )
}

function Brytere({ data, refresh }: { data: OperationsDashboard; refresh: () => Promise<unknown> }) {
  return (
    <section className={section}>
      <H2 title="Funksjonsbrytere" sub="Ny kode kan ligge i produksjon uten at noen ser den. Slå på for deg selv først, så for utvalgte, så for alle." />
      {data.flags.map((f) => (
        <FlagRow key={`${f.key}-${f.state}-${f.orgNumbers.join()}`} flag={f} refresh={refresh}
          companies={data.companies.filter((c) => c.status === 'APPROVED')} />
      ))}
      <span className="text-xs text-muted">Endringer gjelder med en gang og skrives i revisjonssporet. Sett en bryter til «Av» for å trekke en funksjon tilbake.</span>
    </section>
  )
}

/* ---------- Jobber og integrasjoner ---------- */

function Jobber({ data, refresh }: { data: OperationsDashboard; refresh: () => Promise<unknown> }) {
  const { busy, error, run } = useAuthAction()
  const gaveUp = data.deliveries.failing.filter((d) => !d.nextAttemptAt)
  const retrying = data.deliveries.failing.filter((d) => d.nextAttemptAt)
  const problems = gaveUp.length + retrying.length + data.outbox.items.length
  return (
    <>
      <section className={cx('flex flex-col gap-3 rounded-[18px] bg-white p-5', problems > 0 && 'border border-negative-line')}>
        <H2 title="Utboks" sub="Alt som sendes ut går via utboksen og prøves på nytt automatisk."
          right={<span className="text-[13px] text-muted">{data.outbox.pending} venter · {data.deliveries.sentToday} sendt i dag</span>} />
        <FormError message={error} />
        {problems === 0 && <span className="text-sm text-positive-text">Ingenting feiler.</span>}
        {[...gaveUp, ...retrying].map((d, i) => (
          <div key={`d${i}`} className={listRow}>
            <Chip tone={d.nextAttemptAt ? 'amber' : 'red'}>{d.nextAttemptAt ? 'Prøves igjen' : 'Feilet'}</Chip>
            <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
              <b className="text-sm">{d.channel === 'EHF' ? 'EHF' : 'E-post'} fra {d.companyName}</b>
              <span className="text-[13px] text-muted">{formatTime(d.updatedAt)} · prøvd {d.attempts} ganger{d.nextAttemptAt ? ` · neste ${formatTime(d.nextAttemptAt)}` : ''}</span>
            </span>
            {!d.nextAttemptAt && <span className="text-[13px] text-muted">Eieren ser feilen på fakturaen og kan sende på nytt</span>}
          </div>
        ))}
        {data.outbox.items.map((item) => (
          <div key={item.id} className={listRow}>
            <Chip tone="amber">Prøves igjen</Chip>
            <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
              <b className="text-sm">{item.eventType === 'INVOICE_ISSUED' ? 'Fakturasending' : item.eventType}{item.companyName ? ` fra ${item.companyName}` : ''}</b>
              <span className="text-[13px] text-muted">prøvd {item.attempts} ganger · neste {formatTime(item.availableAt)}{item.errorReference ? ` · feilkode ${item.errorReference}` : ''}</span>
            </span>
            <Button size="sm" className={busyCls} disabled={busy} onClick={() => void run(async () => { await operationsApi.retryOutbox(item.id); await refresh() })}>Prøv nå</Button>
          </div>
        ))}
      </section>

      <section className="overflow-x-auto rounded-[18px] bg-white">
        <div className="px-5 pt-5 pb-2">
          <H2 title="Planlagte jobber" sub="Kjører av seg selv. «Kjør nå» er for når du har rettet noe og ikke vil vente." />
        </div>
        <table className="w-full min-w-[760px] border-collapse text-sm">
          <thead>
            <tr className="border-b border-line">
              <th className={th}>Jobb</th><th className={th}>Når</th><th className={th}>Sist</th>
              <th className={th}>Resultat</th><th className={th}>Neste</th>
              <th className={cx(th, 'text-right')}><span className="sr-only">Handling</span></th>
            </tr>
          </thead>
          <tbody>
            {data.jobs.map((j) => (
              <tr key={j.key} className="border-b border-line last:border-0">
                <td className={cx(td, 'font-semibold')}>{j.name}</td>
                <td className={cx(td, 'text-muted')}>{j.schedule}</td>
                <td className={td}>{formatTime(j.lastRun)}</td>
                <td className={td}>
                  <span className="inline-flex items-center gap-2">
                    <span className={cx('size-2 rounded-full', j.running ? 'bg-brand' : j.ok ? 'bg-positive' : 'bg-negative')} />
                    {j.running ? 'Kjører' : j.lastResult ?? '–'}
                  </span>
                </td>
                <td className={cx(td, 'text-muted')}>{formatTime(j.nextRun)}</td>
                <td className={cx(td, 'text-right')}>
                  <Button variant="secondary" size="sm" className={busyCls} disabled={busy || j.running}
                    onClick={() => void run(async () => { await operationsApi.runJob(j.key); await refresh() })}>Kjør nå</Button>
                </td>
              </tr>
            ))}
            <tr className="border-b border-line last:border-0">
              <td className={cx(td, 'font-semibold')}>Backup</td>
              <td className={cx(td, 'text-muted')}>daglig, på serveren</td>
              <td className={td}>{data.backup.configured ? formatTime(data.backup.lastSuccess) : '–'}</td>
              <td className={td}>
                <span className="inline-flex items-center gap-2">
                  <span className={cx('size-2 rounded-full', !data.backup.configured ? 'bg-warn' : data.backup.lastSuccess ? 'bg-positive' : 'bg-negative')} />
                  {!data.backup.configured ? 'Ikke satt opp' : data.backup.lastSuccess ? 'OK' : 'Ikke kjørt'}
                </span>
              </td>
              <td className={cx(td, 'text-muted')}>i natt</td>
              <td className={cx(td, 'text-right text-[13px] text-muted')}>kjøres av skript</td>
            </tr>
          </tbody>
        </table>
      </section>

      <div className="grid gap-5 lg:grid-cols-[1.4fr_1fr]">
        <section className={section}>
          <H2 title="Integrasjoner" sub="Tjenester utenfor appen." />
          {data.integrations.map((i) => (
            <div key={i.name} className={listRow}>
              <span className={cx('size-2.5 rounded-full', i.demo ? 'bg-warn' : 'bg-positive')} />
              <span className="flex min-w-[200px] flex-1 flex-col gap-0.5">
                <b className="text-sm">{i.name}</b>
                <span className="text-[13px] text-muted">{i.detail}</span>
              </span>
              {i.demo && <Chip tone="amber">Demo</Chip>}
            </div>
          ))}
        </section>
        <section className={cx('flex flex-col gap-3 rounded-[18px] p-5', data.demoValues.length ? 'border border-warn-line bg-warn-soft' : 'bg-white')}>
          <H2 title={`Demo-verdier aktive: ${data.demoValues.length}`} sub="Appen nekter å starte i produksjon så lenge én av disse er på." />
          <ul className="m-0 flex list-none flex-col gap-1.5 p-0 text-sm">
            {data.demoValues.map((d) => (
              <li key={d.name} className="flex items-start gap-2" title={d.whatToDo}>
                <span className="mt-1.5 size-1.5 shrink-0 rounded-full bg-warn" />
                <span className="flex flex-col"><code className="text-[13px]">{d.name}</code><span className="text-xs text-muted">{d.whatToDo}</span></span>
              </li>
            ))}
          </ul>
          <span className="text-xs text-muted">Listen og hva som må byttes står i docs/demo-verdier.md.</span>
        </section>
      </div>
    </>
  )
}

/* ---------- Sikkerhet ---------- */

const logFilters: Array<{ id: EventCategory | 'all'; label: string }> = [
  { id: 'all', label: 'Alle' },
  { id: 'accounts', label: 'Kontoer' },
  { id: 'flags', label: 'Brytere' },
  { id: 'maintenance', label: 'Vedlikehold' },
  { id: 'jobs', label: 'Jobber' },
  { id: 'logins', label: 'Innlogging' },
]

/** Hele driftsloggen: filter per kategori og eldre hendelser i sider på 50 */
function OperationsLog({ flags }: { flags: OperationsFlag[] }) {
  const [filter, setFilter] = useState<EventCategory | 'all'>('all')
  const category = filter === 'all' ? undefined : filter
  const log = useInfiniteQuery({
    queryKey: ['operations-events', filter],
    queryFn: ({ pageParam }) => operationsApi.events(pageParam, category),
    initialPageParam: undefined as number | undefined,
    getNextPageParam: (last) => last.more ? last.events.at(-1)?.id : undefined,
    refetchInterval: 30_000,
  })
  const events = log.data?.pages.flatMap((p) => p.events) ?? []
  return (
    <section className={section}>
      <H2 title="Driftslogg" sub="Det som er gjort med kontoer og drift. Ligger i revisjonssporet og kan ikke endres eller slettes."
        right={<span className="text-[13px] text-muted">{log.data ? `${events.length}${log.hasNextPage ? '+' : ''} hendelser` : ''}</span>} />
      <div role="radiogroup" aria-label="Vis hendelser" className="flex flex-wrap gap-1.5">
        {logFilters.map((f) => {
          const on = filter === f.id
          return (
            <button key={f.id} type="button" role="radio" aria-checked={on} onClick={() => setFilter(f.id)}
              className={cx('min-h-8 cursor-pointer rounded-full border px-3 text-[13px] transition-colors',
                on ? 'border-ink bg-ink font-semibold text-white' : 'border-line bg-white font-medium text-body hover:border-line-strong')}>
              {f.label}
            </button>
          )
        })}
      </div>
      {/* Så høy som vinduet tillater (minst 360 px), ruller inne i boksen */}
      <div className="relative">
        <div tabIndex={0} aria-label="Driftslogg, rull for flere" className="-mr-2 flex max-h-[max(360px,calc(100dvh-480px))] flex-col gap-4 overflow-y-auto pr-2 pb-6 [scrollbar-width:thin] focus-visible:outline-2 focus-visible:outline-brand">
          {log.isLoading ? <span role="status" className="text-sm text-muted">Henter hendelser …</span>
            : log.isError ? <FormError message={log.error.message} />
            : <EventLog events={events} flags={flags} />}
          {log.hasNextPage && (
            <Button variant="secondary" size="sm" className={cx('self-start', busyCls)} disabled={log.isFetchingNextPage}
              onClick={() => void log.fetchNextPage()}>{log.isFetchingNextPage ? 'Henter …' : 'Vis eldre'}</Button>
          )}
        </div>
        <span aria-hidden="true" className="pointer-events-none absolute inset-x-0 bottom-0 h-8 bg-gradient-to-t from-white to-transparent" />
      </div>
    </section>
  )
}

function Sikkerhet({ data }: { data: OperationsDashboard }) {
  const s = data.security
  const status = useAuthStatus()
  const sessions = useQuery({ queryKey: ['operator-sessions'], queryFn: authApi.sessions })
  const { busy, error, run } = useAuthAction()
  const others = sessions.data?.filter((x) => !x.current).length ?? 0
  const current = sessions.data?.find((x) => x.current)
  const [added, setAdded] = useState(false)
  return (
    <>
      <div className="grid grid-cols-2 gap-3 min-[1280px]:grid-cols-4">
        <Tile label="Mislykkede innlogginger" value={`${s.failedLoginsToday} i dag`} health={s.failedLoginsToday > 20 ? 'warn' : 'ok'}
          sub={`${s.lockouts24h} ${s.lockouts24h === 1 ? 'konto' : 'kontoer'} låst siste døgn`} />
        <Tile label="Låste kontoer" value={`${s.lockedNow}`} health={s.lockedNow ? 'warn' : 'ok'} sub="låses opp selv etter 15 min" />
        <Tile label="Stoppet av fartsgrense" value={`${s.rateLimited}`} health={s.rateLimited > 50 ? 'warn' : 'ok'}
          sub={`siste døgn · fra ${s.rateLimitedAddresses} ${s.rateLimitedAddresses === 1 ? 'adresse' : 'adresser'}`} />
        <Tile label="Sperrede kontoer" value={`${s.blockedNow}`} health={s.blockedNow ? 'error' : 'ok'} sub="sperret av deg" />
      </div>

      <div className="grid items-start gap-5 lg:grid-cols-[1.4fr_1fr]">
        <OperationsLog flags={data.flags} />
        <section className={section}>
          <H2 title="Driftskontoen" />
          <KeyVal rows={[
            ['Innlogget med', 'Passkey'],
            ['Økten utløper', current ? formatTime(current.expiresAt) : '…'],
            ['Andre aktive økter', sessions.data ? others : '…'],
            ['Passkeys', status.data?.factors?.passkeys ?? '…'],
          ]} />
          {added && <p role="status" className="m-0 text-sm text-positive-text">Ny passkey er lagt til.</p>}
          <FormError message={error} />
          <div className="flex flex-wrap gap-1.5 pt-1">
            {passkeysSupported() && (
              <Button variant="secondary" size="sm" className={busyCls} disabled={busy} onClick={() => {
                setAdded(false)
                void run(async () => {
                  // Bekreft med en passkey du har (gir ny bekreftelse i økten), lag så den nye
                  await loginWithPasskey()
                  await registerPasskey()
                  await status.refetch()
                  setAdded(true)
                })
              }}>Legg til passkey</Button>
            )}
            <Button variant="dangerOutline" size="sm" className={busyCls} disabled={busy || others === 0}
              onClick={() => void run(async () => { await authApi.logoutOthers(); await sessions.refetch() })}>Logg ut alle andre økter</Button>
          </div>
          <span className="text-xs text-muted">
            Ha minst to passkeys, for eksempel én på maskinen og én sikkerhetsnøkkel, så du ikke låser deg ute av drift.
            Du bekrefter først med en passkey du har, og lager så den nye. Økten varer i maks 24 timer og låses etter 1 time uten aktivitet.
          </span>
        </section>
      </div>
    </>
  )
}

/* ---------- Server og backup ---------- */

function Vedlikehold({ data, refresh }: { data: OperationsDashboard; refresh: () => Promise<unknown> }) {
  const { busy, error, run } = useAuthAction()
  const [text, setText] = useState(data.notice.banner ?? 'Oppdatering søndag kl. 22–23. Appen kan være utilgjengelig i noen minutter.')
  const bannerOn = !!data.notice.banner
  const save = (maintenance: boolean, banner: string | null) =>
    void run(async () => { await operationsApi.maintenance(maintenance, banner); await refresh() })
  return (
    <section className={section}>
      <H2 title="Vedlikehold" sub="Det brukerne ser når du jobber med systemet." />
      <div className="flex items-center gap-3">
        <span className="flex flex-1 flex-col gap-0.5">
          <b className="text-sm">Vedlikeholdsmodus</b>
          <span className="text-xs text-muted">Brukerne ser vedlikeholdssiden. Du kommer fortsatt inn her.</span>
        </span>
        <Toggle checked={data.notice.maintenance} label="Vedlikeholdsmodus" onChange={(on) => {
          if (busy || (on && !window.confirm('Slå på vedlikeholdsmodus? Alle brukere stenges ute til du slår den av.'))) return
          save(on, data.notice.banner)
        }} />
      </div>
      <div className="flex items-center gap-3">
        <span className="flex flex-1 flex-col gap-0.5">
          <b className="text-sm">Melding til alle brukere</b>
          <span className="text-xs text-muted">Vises øverst i appen til du slår den av.</span>
        </span>
        <Toggle checked={bannerOn} label="Melding til alle brukere" onChange={(on) => {
          if (busy || (on && !text.trim())) return
          save(data.notice.maintenance, on ? text.trim() : null)
        }} />
      </div>
      <label className="flex flex-col gap-1 text-[13px] font-medium text-body">
        Meldingstekst
        <textarea rows={2} maxLength={300} value={text} onChange={(e) => setText(e.target.value)}
          className="resize-y rounded-[10px] border border-line-strong bg-white px-3 py-2 text-sm font-normal text-ink outline-none focus:border-brand focus:ring-3 focus:ring-brand-ring" />
      </label>
      {bannerOn && text.trim() !== data.notice.banner && (
        <Button size="sm" className={cx('self-start', busyCls)} disabled={busy || !text.trim()} onClick={() => save(data.notice.maintenance, text.trim())}>Oppdater meldingen</Button>
      )}
      <FormError message={error} />
    </section>
  )
}

function Server({ data, refresh }: { data: OperationsDashboard; refresh: () => Promise<unknown> }) {
  const s = data.server
  const b = data.backup
  const heap = s.heapMaxMb ? Math.round((s.heapUsedMb / s.heapMaxMb) * 100) : 0
  const test = daysSince(b.lastRestoreTest)
  return (
    <>
      <div className="grid gap-5 lg:grid-cols-2">
        <section className={section}>
          <H2 title="Ressurser" sub="Én VPS med 2 GB minne i EU." />
          <Meter label="Minne, appen" value={`${s.heapUsedMb}`} max={`${s.heapMaxMb}`} unit="MB" pct={heap} health={heap > 90 ? 'error' : heap > 75 ? 'warn' : 'ok'} />
          <KeyVal rows={[['Database', `${s.databaseMb} MB`], ['Startet', formatTime(s.startedAt)]]} />
          <span className="text-xs text-muted">Disk, minne for hele serveren og prosessor vises av overvåkingstjenesten. Appen ser ikke serveren den kjører på.</span>
        </section>

        <section className={section}>
          <H2 title="Backup" sub="Kryptert og lagret utenfor serveren. Tas og testes av skript på serveren, ikke herfra." />
          {b.configured ? (
            <KeyVal rows={[
              ['Siste backup', formatTime(b.lastSuccess)],
              ['Sist testet gjenoppretting', <span key="t" className={test === null || test > 31 ? 'text-warn-text' : ''}>
                {b.lastRestoreTest ? `${formatDate(b.lastRestoreTest)} · ${test} dager siden` : 'aldri'}</span>],
            ]} />
          ) : <span className="text-sm text-muted">Ikke satt opp her. Statusen fylles inn når backup-skriptene kjører på serveren.</span>}
          <span className="text-xs text-muted">Test gjenoppretting med infra/backup/restore-test.sh. Den henter siste backup inn i en egen database og rører ikke den ekte.</span>
        </section>
      </div>

      <div className="grid gap-5 lg:grid-cols-2">
        <section className={section}>
          <H2 title="Versjon og oppdateringer" />
          <KeyVal rows={[
            ['Appen', `${s.version} · ${s.environment === 'prod' ? 'produksjon' : s.environment}`],
            ['Java / PostgreSQL', `${s.java} / ${s.postgres}`],
            ['Databaseendringer', `${s.migrations} kjørt${s.lastMigrationAt ? ` · sist ${formatDate(s.lastMigrationAt)}` : ''}`],
            ['Sikkerhetsoppdateringer', 'vises av overvåkingstjenesten'],
          ]} />
        </section>
        <Vedlikehold key={`${data.notice.maintenance}-${data.notice.banner}`} data={data} refresh={refresh} />
      </div>
    </>
  )
}

/* ---------- Siden ---------- */

export function Operations({ userId }: { userId: string }) {
  const dashboard = useQuery({ queryKey: ['operations', userId], queryFn: operationsApi.dashboard, refetchInterval: 30_000 })
  const { busy, error, run } = useAuthAction()
  const [tab, setTab] = useState<TabId>('oversikt')
  const data = dashboard.data
  const refresh = () => dashboard.refetch()
  const go = (t: TabId) => {
    setTab(t)
    window.scrollTo(0, 0)
  }
  const tasks = data ? todos(data) : []
  const count = (t: TabId) => tasks.filter((x) => x.tab === t).length
  const tabs: Array<{ id: TabId; label: string; short?: string; badge?: number }> = [
    { id: 'oversikt', label: 'Oversikt' },
    { id: 'kontoer', label: 'Kontoer', badge: count('kontoer') },
    { id: 'brytere', label: 'Funksjonsbrytere', short: 'Brytere' },
    { id: 'jobber', label: 'Jobber og integrasjoner', short: 'Jobber', badge: count('jobber') },
    { id: 'sikkerhet', label: 'Sikkerhet' },
    { id: 'server', label: 'Server og backup', short: 'Server', badge: count('server') },
  ]

  return (
    <div className="box-border min-h-dvh bg-canvas text-ink">
      <header className="bg-ink text-white">
        <div className="mx-auto box-border flex w-full max-w-[1240px] flex-wrap items-center gap-3 px-[clamp(16px,3vw,40px)] py-4">
          <div className="flex size-8 items-center justify-center rounded-[9px] bg-brand text-[13px] font-bold" aria-hidden="true">AE</div>
          <h1 className="m-0 text-[17px] font-bold">Regnskap · Drift</h1>
          <span className="rounded-full bg-white/12 px-2.5 py-0.5 text-xs font-semibold">Bare for driftsansvarlig</span>
          {data?.notice.maintenance && <span className="rounded-full bg-warn px-2.5 py-0.5 text-xs font-semibold">Vedlikeholdsmodus på</span>}
          <span className="flex-1" />
          {data && (
            <span className="flex items-center gap-2 text-[13px] text-[#CBD0D8]">
              <span className={cx('size-2 rounded-full', tasks.length ? 'bg-warn' : 'bg-positive')} />
              {tasks.length ? `${tasks.length} ting trenger deg` : 'Ingenting venter'} · versjon {data.server.version}
            </span>
          )}
          <button type="button" aria-label="Logg ut og gå til vanlig innlogging" title="Logg ut og gå til vanlig innlogging" disabled={busy}
            className="inline-flex min-h-9 cursor-pointer items-center gap-2 rounded-[9px] border border-white/20 bg-white/5 px-3.5 text-[13px] font-semibold text-white transition-colors hover:border-white/40 hover:bg-white/10 disabled:opacity-60"
            onClick={() => void run(async () => {
              await authApi.logout()
              // Full innlasting: tømmer all driftsdata i minnet og viser vanlig innlogging
              window.location.assign('/logg-inn')
            })}>
            <svg aria-hidden="true" viewBox="0 0 20 20" className="size-4" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
              <path d="M8 4H5a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h3M13 14l4-4-4-4M17 10H8" />
            </svg>
            Logg ut
          </button>
        </div>
        <nav role="tablist" aria-label="Driftsområder" className="mx-auto box-border flex w-full max-w-[1240px] gap-1 overflow-x-auto px-[clamp(8px,3vw,32px)]">
          {tabs.map((t) => {
            const on = tab === t.id
            return (
              <button key={t.id} type="button" role="tab" aria-selected={on} aria-label={t.label} onClick={() => go(t.id)}
                className={cx('flex min-h-11 shrink-0 cursor-pointer items-center gap-2 rounded-t-[10px] px-3.5 text-sm whitespace-nowrap',
                  on ? 'bg-canvas font-semibold text-ink' : 'bg-transparent font-medium text-[#CBD0D8] hover:text-white')}>
                {t.short ? <><span className="lg:hidden">{t.short}</span><span className="hidden lg:inline">{t.label}</span></> : t.label}
                {!!t.badge && <span className={cx('rounded-full px-1.5 text-[11px] leading-[18px] font-bold text-white', on ? 'bg-warn' : 'bg-warn/90')}>{t.badge}</span>}
              </button>
            )
          })}
        </nav>
      </header>

      <main role="tabpanel" aria-label={tabs.find((t) => t.id === tab)?.label} className="mx-auto box-border flex w-full max-w-[1240px] flex-col gap-5 px-[clamp(16px,3vw,40px)] pt-7 pb-12">
        <FormError message={error} />
        {tab === 'oversikt' && (
          <div className="rounded-xl border border-brand-line bg-brand-soft px-4 py-3 text-[13px] text-body">
            Her ser du bare drift og kontoer. Fakturaer, bilag, beløp og regnskapstall til brukerne er aldri synlige her.
          </div>
        )}
        {dashboard.isLoading && <p role="status" className="m-0 text-sm text-muted">Henter driftsstatus …</p>}
        {dashboard.isError && (
          <div className="flex flex-col items-start gap-2">
            <FormError message={dashboard.error.message} />
            <Button variant="secondary" size="sm" onClick={() => void dashboard.refetch()}>Prøv igjen</Button>
          </div>
        )}
        {data && !dashboard.isError && <>
          {tab === 'oversikt' && <Oversikt data={data} go={go} />}
          {tab === 'kontoer' && <Kontoer data={data} refresh={refresh} />}
          {tab === 'brytere' && <Brytere data={data} refresh={refresh} />}
          {tab === 'jobber' && <Jobber data={data} refresh={refresh} />}
          {tab === 'sikkerhet' && <Sikkerhet data={data} />}
          {tab === 'server' && <Server data={data} refresh={refresh} />}
        </>}
      </main>
    </div>
  )
}
