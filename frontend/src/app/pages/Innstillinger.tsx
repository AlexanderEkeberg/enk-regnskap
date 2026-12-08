import { useRef, useState, type FormEvent } from 'react'
import { NavLink, Navigate, Route, Routes } from 'react-router'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import QRCode from 'qrcode'
import { authApi, type PasskeyInfo } from '../../api/auth'
import { ApiError } from '../../api/client'
import { passkeysSupported, registerPasskey } from '../../auth/passkey'
import { STATUS_KEY, useAuthStatus } from '../../auth/useAuthStatus'
import { AppShell, DemoNotice } from '../components/AppShell'
import { Button, Card, Notice, Row, Toggle, cx, inputClass } from '../components/ui'
import { useSession } from '../session'
import FakturaOppsett from './FakturaOppsett'
import Tilkoblinger from './Tilkoblinger'
import { StepUp } from '../components/StepUp'
import { GettingStarted, GuideSpot } from '../components/Oppsettsguide'

const tabs = [
  { to: 'konto', label: 'Konto og sikkerhet' },
  { to: 'foretak', label: 'Foretak' },
  { to: 'faktura-og-ehf', label: 'Faktura og EHF' },
  { to: 'tilkoblinger', label: 'Tilkoblinger' },
  { to: 'varsler', label: 'Varsler' },
]

/** Faner som lenker, så hver fane har sin egen adresse */
function Tabs() {
  const { setupGuide, mail, sketches } = useSession()
  return (
    <nav aria-label="Innstillinger" className="flex flex-wrap gap-1 self-start rounded-[10px] bg-subtle p-1">
      {tabs.filter((t) => (t.to !== 'tilkoblinger' || setupGuide || mail) && (t.to !== 'varsler' || sketches.notifications)).map((t) => (
        <NavLink
          key={t.to}
          to={`/innstillinger/${t.to}`}
          className={({ isActive }) =>
            cx(
              'flex min-h-9 items-center rounded-lg px-3.5 text-sm no-underline',
              isActive ? 'bg-white font-semibold text-ink shadow-chip hover:text-ink' : 'font-medium text-body hover:text-ink',
            )
          }
        >
          {t.label}
        </NavLink>
      ))}
    </nav>
  )
}

const dateTime = (iso: string) =>
  new Date(iso).toLocaleString('nb-NO', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' })

const message = (e: unknown) => (e instanceof ApiError || e instanceof Error ? e.message : 'Noe gikk galt. Prøv igjen.')

/** Nytt passord skrives to ganger. Serveren sjekker kravene og krever nylig bekreftelse. */
function NewPassword({ email, busy, onSubmit, onCancel }: { email: string; busy: boolean; onSubmit: (password: string) => void; onCancel: () => void }) {
  const [error, setError] = useState('')
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    const password = String(data.get('newPassword'))
    if (password !== String(data.get('repeat'))) return setError('Passordene er ikke like.')
    setError('')
    onSubmit(password)
  }
  return (
    <form aria-label="Bytt passord" onSubmit={submit} className="flex flex-col gap-3 rounded-[10px] border border-line p-4">
      <input type="text" name="username" autoComplete="username" value={email} readOnly hidden />
      <div className="flex flex-wrap gap-3">
        <label className="flex min-w-[200px] flex-1 flex-col gap-1.5 text-sm font-medium">
          Nytt passord
          <input name="newPassword" type="password" autoComplete="new-password" minLength={12} maxLength={128} required className={inputClass} />
        </label>
        <label className="flex min-w-[200px] flex-1 flex-col gap-1.5 text-sm font-medium">
          Gjenta nytt passord
          <input name="repeat" type="password" autoComplete="new-password" minLength={12} maxLength={128} required className={inputClass} />
        </label>
      </div>
      <span className="text-[13px] text-muted">Minst 12 tegn. Alle andre enheter blir logget ut.</span>
      <span className="flex flex-wrap gap-3">
        <Button type="submit" disabled={busy}>Bytt passord</Button>
        <Button variant="secondary" onClick={onCancel} disabled={busy}>Avbryt</Button>
      </span>
      {error && <p role="alert" className="m-0 text-[13px] text-negative-text">{error}</p>}
    </form>
  )
}

/** QR-kode og bekreftelse for ny autentiseringsapp. Den gamle virker til den nye er bekreftet. */
function NewTotp({ setup, replacing, busy, onSubmit, onCancel }: { setup: { secret: string; qr: string }; replacing: boolean; busy: boolean; onSubmit: (code: string) => void; onCancel: () => void }) {
  return (
    <form aria-label="Sett opp autentiseringsapp" className="flex flex-wrap items-start gap-5 rounded-[10px] border border-line p-4"
      onSubmit={(event) => { event.preventDefault(); onSubmit(String(new FormData(event.currentTarget).get('code'))) }}>
      <img src={setup.qr} width="160" height="160" alt="QR-kode for autentiseringsappen" />
      <div className="flex min-w-[240px] flex-1 flex-col gap-3">
        <span className="text-sm text-body">
          Skann QR-koden med autentiseringsappen, eller legg inn nøkkelen. {replacing && 'Den gamle appen virker til du har bekreftet den nye. Da logges alle andre enheter ut.'}
        </span>
        <code className="text-[13px] break-all">{setup.secret}</code>
        <label className="flex w-44 flex-col gap-1.5 text-sm font-medium">
          Kode fra den nye appen
          <input name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} required className={cx(inputClass, 'tnum tracking-[0.3em]')} />
        </label>
        <span className="flex flex-wrap gap-3">
          <Button type="submit" disabled={busy}>Bekreft appen</Button>
          <Button variant="secondary" onClick={onCancel} disabled={busy}>Avbryt</Button>
        </span>
      </div>
    </form>
  )
}

function SettingRow({ title, sub, children }: { title: string; sub: string; children?: React.ReactNode }) {
  return (
    <div className="flex flex-wrap items-center gap-3 rounded-[10px] bg-canvas p-3">
      <span className="flex min-w-[200px] flex-1 flex-col">
        <b className="text-sm">{title}</b>
        <span className="text-[13px] text-muted">{sub}</span>
      </span>
      {children}
    </div>
  )
}

/** Endringer som kan kreve ny bekreftelse */
type Action = 'passkey' | 'codes' | 'password' | 'totp' | 'removePasskey'

function Sikkerhet() {
  const status = useAuthStatus().data
  const client = useQueryClient()
  const sessions = useQuery({ queryKey: ['security', 'sessions'], queryFn: authApi.sessions })
  const [pending, setPending] = useState<Action | null>(null)
  const [changing, setChanging] = useState(false)
  const newPassword = useRef('')
  const passkeys = useQuery({ queryKey: ['security', 'passkeys'], queryFn: authApi.passkeys })
  const [removing, setRemoving] = useState<PasskeyInfo | null>(null)
  const [totpSetup, setTotpSetup] = useState<{ secret: string; qr: string } | null>(null)
  const [codes, setCodes] = useState<string[]>()
  const [feedback, setFeedback] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const factors = status?.factors
  const refreshStatus = () => client.invalidateQueries({ queryKey: STATUS_KEY })

  const doAction = async (kind: Action) => {
    if (kind === 'passkey') {
      await registerPasskey()
      setFeedback('Passkey lagt til.')
      await passkeys.refetch()
    } else if (kind === 'password') {
      await authApi.changePassword(newPassword.current)
      newPassword.current = ''
      setChanging(false)
      setFeedback('Passordet er byttet. Alle andre enheter er logget ut.')
      await sessions.refetch()
    } else if (kind === 'totp') {
      const setup = await authApi.startTotp()
      setTotpSetup({ secret: setup.secret, qr: await QRCode.toDataURL(setup.otpauthUri, { width: 160 }) })
    } else if (kind === 'removePasskey') {
      if (!removing) return
      await authApi.removePasskey(removing.id)
      setRemoving(null)
      setFeedback('Passkeyen er fjernet. Alle andre enheter er logget ut.')
      await Promise.all([passkeys.refetch(), sessions.refetch()])
    } else {
      const result = await authApi.regenerateRecoveryCodes()
      setCodes(result.recoveryCodes)
      setFeedback('')
    }
    setPending(null)
    await refreshStatus()
  }

  /** Prøv først uten ny bekreftelse (gjelder i 5 minutter etter forrige). Krever serveren det, spør vi. */
  const start = async (kind: Action) => {
    setBusy(true)
    setError('')
    setFeedback('')
    try {
      await doAction(kind)
    } catch (e) {
      if (e instanceof ApiError && (e.code === 'STEP_UP_REQUIRED' || e.status === 401 || e.status === 403)) setPending(kind)
      else setError(message(e))
    } finally {
      setBusy(false)
    }
  }

  const confirmTotp = async (code: string) => {
    setBusy(true)
    setError('')
    try {
      const replaced = Boolean(factors?.totp)
      await authApi.confirmTotp(code)
      setTotpSetup(null)
      setFeedback(replaced ? 'Autentiseringsappen er byttet. Alle andre enheter er logget ut.' : 'Autentiseringsappen er satt opp.')
      await Promise.all([refreshStatus(), sessions.refetch()])
    } catch (e) {
      // Bekreftelsen gjelder i 5 minutter. Er den gått ut, bekrefter du på nytt og får en ny QR-kode.
      if (e instanceof ApiError && e.code === 'STEP_UP_REQUIRED') {
        setTotpSetup(null)
        setPending('totp')
      } else setError(message(e))
    } finally {
      setBusy(false)
    }
  }

  const logoutOthers = async () => {
    setBusy(true)
    setError('')
    try {
      const result = await authApi.logoutOthers()
      setFeedback(result.count === 1 ? '1 annen økt er logget ut.' : `${result.count} andre økter er logget ut.`)
      await sessions.refetch()
    } catch (e) {
      setError(message(e))
    } finally {
      setBusy(false)
    }
  }

  const downloadCodes = () => {
    if (!codes) return
    const blob = new Blob([`Gjenopprettingskoder for AE Regnskap\n${status?.user?.email ?? ''}\n\n${codes.join('\n')}\n`], { type: 'text/plain' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = 'regnskap-gjenopprettingskoder.txt'
    a.click()
    URL.revokeObjectURL(url)
  }

  const others = sessions.data?.filter((s) => !s.current) ?? []
  return (
    <div className="flex flex-col gap-4">
      <Card>
        <h2 className="m-0 text-base font-semibold">Kontoinformasjon</h2>
        <Row label="Navn" value={status?.user?.fullName ?? ''} />
        <Row label="E-post" value={status?.user?.email ?? ''} />
      </Card>

      <Card>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="m-0 text-base font-semibold">Innloggingsmetoder</h2>
          {passkeysSupported() && (
            <Button variant="secondary" className="min-h-10 px-3.5" disabled={busy} onClick={() => void start('passkey')}>
              + Legg til passkey
            </Button>
          )}
        </div>
        <SettingRow
          title="Passkey"
          sub={factors?.passkeys ? (factors.passkeys === 1 ? '1 passkey registrert' : `${factors.passkeys} passkeys registrert`) : 'Ingen passkey ennå. Legg til for å logge inn med Face ID eller Touch ID.'}
        />
        {passkeys.isError && <p role="alert" className="m-0 text-sm text-negative-text">{message(passkeys.error)}</p>}
        {(passkeys.data?.length ?? 0) > 0 && (
          <ul aria-label="Passkeys" className="m-0 flex list-none flex-col p-0 pl-3">
            {passkeys.data?.map((p) => (
              <li key={p.id} className="flex flex-wrap items-center gap-3 border-b border-subtle py-1.5 text-sm">
                <span className="flex min-w-[200px] flex-1 flex-col">
                  <span className="font-medium">{p.label}</span>
                  <span className="text-[13px] text-muted">{p.lastUsed ? `Sist brukt ${dateTime(p.lastUsed)}` : 'Ikke brukt ennå'}</span>
                </span>
                <Button variant="link" className="min-h-10" aria-label={`Fjern ${p.label}`} disabled={busy} onClick={() => { setRemoving(p); setPending(null); setFeedback(''); setError('') }}>
                  Fjern
                </Button>
              </li>
            ))}
          </ul>
        )}
        {removing && pending !== 'removePasskey' && (
          <section aria-label="Fjern passkey" className="flex flex-col gap-3 rounded-[10px] border border-line p-4 text-sm">
            <span>Fjerne <b>{removing.label}</b>? Den kan ikke lenger brukes til å logge inn, og alle andre enheter logges ut.</span>
            <span className="flex flex-wrap gap-3">
              <Button disabled={busy} onClick={() => void start('removePasskey')}>Fjern passkey</Button>
              <Button variant="secondary" disabled={busy} onClick={() => setRemoving(null)}>Avbryt</Button>
            </span>
          </section>
        )}
        <SettingRow title="Passord" sub="Brukes sammen med autentiseringsapp eller gjenopprettingskode">
          <Button variant="link" className="min-h-10" disabled={busy || changing} onClick={() => { setChanging(true); setFeedback(''); setError('') }}>
            Bytt passord
          </Button>
        </SettingRow>
        {changing && pending !== 'password' && (
          <NewPassword email={status?.user?.email ?? ''} busy={busy} onCancel={() => { setChanging(false); setError('') }}
            onSubmit={(password) => { newPassword.current = password; void start('password') }} />
        )}
        <SettingRow title="Autentiseringsapp (TOTP)" sub={factors?.totp ? 'Aktiv' : 'Ikke satt opp'}>
          <Button variant="link" className="min-h-10" aria-label={factors?.totp ? 'Bytt autentiseringsapp' : 'Sett opp autentiseringsapp'} disabled={busy || totpSetup !== null} onClick={() => void start('totp')}>
            {factors?.totp ? 'Bytt app' : 'Sett opp'}
          </Button>
        </SettingRow>
        {totpSetup && (
          <NewTotp setup={totpSetup} replacing={Boolean(factors?.totp)} busy={busy} onSubmit={(code) => void confirmTotp(code)}
            onCancel={() => { setTotpSetup(null); setError('') }} />
        )}
        <SettingRow title="Gjenopprettingskoder" sub={`${factors?.recoveryCodesLeft ?? 0} av 10 ubrukt`}>
          <Button variant="link" className="min-h-10" disabled={busy} onClick={() => void start('codes')}>
            Lag nye
          </Button>
        </SettingRow>
        {pending && (
          <StepUp
            hasTotp={Boolean(factors?.totp)}
            hasPasskey={Boolean(factors?.passkeys)}
            action={{ passkey: 'legge til en passkey', codes: 'lage nye gjenopprettingskoder', password: 'bytte passord', totp: factors?.totp ? 'bytte autentiseringsapp' : 'sette opp autentiseringsapp', removePasskey: 'fjerne en passkey' }[pending]}
            onCancel={() => { newPassword.current = ''; setRemoving(null); setPending(null) }}
            onConfirmed={() => doAction(pending)}
          />
        )}
        {codes && (
          <Notice tone="red" className="flex flex-col gap-3">
            <b>Nye gjenopprettingskoder. De gamle virker ikke lenger.</b>
            <ol aria-label="Gjenopprettingskoder" className="m-0 grid list-none grid-cols-2 gap-1.5 p-0 font-mono text-sm text-ink">
              {codes.map((c) => <li key={c}>{c}</li>)}
            </ol>
            <span className="flex flex-wrap gap-2">
              <Button variant="secondary" size="sm" onClick={downloadCodes}>Last ned</Button>
              <Button variant="secondary" size="sm" onClick={() => setCodes(undefined)}>Jeg har lagret dem</Button>
            </span>
          </Notice>
        )}
        {feedback && <p role="status" className="m-0 text-sm text-positive-text">{feedback}</p>}
        {error && <p role="alert" className="m-0 text-sm text-negative-text">{error}</p>}
      </Card>

      <Card>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="m-0 text-base font-semibold">Aktive økter</h2>
          <Button variant="secondary" className="min-h-10 px-3.5" disabled={busy || others.length === 0} onClick={() => void logoutOthers()}>
            Logg ut alle andre
          </Button>
        </div>
        {sessions.isLoading && <p role="status" className="m-0 text-sm text-muted">Henter økter …</p>}
        {sessions.isError && <p role="alert" className="m-0 text-sm text-negative-text">{message(sessions.error)}</p>}
        <ul className="m-0 flex list-none flex-col p-0">
          {sessions.data?.map((s, i) => (
            <li key={s.id} className={cx('flex justify-between gap-3 py-2 text-sm', i > 0 && 'border-t border-subtle')}>
              <b>{s.current ? 'Denne økten' : 'Annen økt'}</b>
              {s.current ? (
                <span className="font-semibold text-positive-text">Denne enheten</span>
              ) : (
                <time dateTime={s.lastActivity} className="text-muted">Sist aktiv {dateTime(s.lastActivity)}</time>
              )}
            </li>
          ))}
        </ul>
      </Card>

      <Card className="gap-2">
        <h2 className="m-0 text-base font-semibold">Sikkerhetsvarsler</h2>
        <span className="text-sm text-body">
          Du får e-post til {status?.user?.email ?? 'kontoens adresse'} når kontoen brukes fra en ny enhet, når noen bruker en gjenopprettingskode, og når passord, passkey, autentiseringsapp eller koder endres.
        </span>
      </Card>
    </div>
  )
}

function Foretak() {
  const session = useSession()
  return (
    <div className="flex flex-col gap-4">
      <Card>
        <h2 className="m-0 text-base font-semibold">Foretaksopplysninger</h2>
        <Row label="Foretaksnavn" value={session.companyName} />
        <Row label="Organisasjonsnummer" value={session.orgNumber.replace(/(\d{3})(\d{3})(\d{3})/, '$1 $2 $3')} />
        <Row label="Organisasjonsform" value="Enkeltpersonforetak (ENK)" />
        <Row label="Status" value="Godkjent" />
        <span className="text-[13px] text-muted">Hentet fra Enhetsregisteret. Endringer gjøres i Brønnøysundregistrene.</span>
      </Card>
      <Card>
        <h2 className="m-0 text-base font-semibold">Faktura og betaling</h2>
        <span className="text-sm text-body">Adresse, kontonummer, logo og fakturamal setter du opp under <NavLink to="/innstillinger/faktura-og-ehf" className="font-semibold">Faktura og EHF</NavLink>.</span>
      </Card>
    </div>
  )
}

/** Av/på-bryter som husker sin egen tilstand (eksempel, lagres ikke ennå) */
function SwitchRow({ title, sub, on = true }: { title: string; sub: string; on?: boolean }) {
  const [checked, setChecked] = useState(on)
  return (
    <SettingRow title={title} sub={sub}>
      <Toggle checked={checked} onChange={setChecked} label={title} />
    </SettingRow>
  )
}

function Ehf() {
  return (
    <section className="flex flex-col gap-3.5 rounded-[18px] bg-white p-5">
      <div className="flex items-center gap-2.5">
        <span className="size-2.5 rounded-full bg-positive" />
        <b className="text-[15px]">Tilkoblet Peppol via Recommand</b>
      </div>
      <Row label="Avsender-ID" value="0192:[org.nr.]" />
      <Row label="Mottak av EHF" value="På" />
      <Row label="Brukt denne måneden" value="6 av 25 gratis" />
      <Row label="Modus" value="Produksjon" />
      <Button variant="secondary" className="min-h-10 self-start px-3.5">
        Send testfaktura
      </Button>
    </section>
  )
}

function Varsler() {
  return (
    <div className="flex flex-col gap-4">
      <Card>
        <h2 className="m-0 text-base font-semibold">Frister</h2>
        <SwitchRow title="MVA-melding" sub="Varsel 7 og 2 dager før fristen" />
        <SwitchRow title="Skattemelding og næringsspesifikasjon" sub="Varsel 30 og 7 dager før 31. mai" />
        <SwitchRow title="Forskuddsskatt" sub="Varsel 3 dager før hver termin" />
      </Card>
      <Card>
        <h2 className="m-0 text-base font-semibold">Fakturaer</h2>
        <SwitchRow title="Faktura forfalt" sub="Dagen etter forfall, med forslag til purring" />
        <SwitchRow title="Faktura betalt" sub="Når du har markert fakturaen som betalt" on={false} />
        <SwitchRow title="Faste fakturaer laget" sub="Når et utkast er klart til å sendes" />
        <SwitchRow title="EHF feilet" sub="Straks, hvis mottaker ikke tar imot" />
      </Card>
      <Card>
        <h2 className="m-0 text-base font-semibold">Hvor vil du få varsler?</h2>
        <SwitchRow title="I appen" sub="Bjella øverst og «Frister og varsler»" />
        <SwitchRow title="E-post" sub="Til kontoens e-postadresse" />
        <SwitchRow title="Ukentlig oppsummering" sub="Mandag kl. 08:00" on={false} />
      </Card>
    </div>
  )
}

export default function Innstillinger() {
  const session = useSession()
  return (
    <AppShell active="innstillinger" mainClassName="max-w-[1040px]">
      <header className="flex flex-col gap-1">
        <h1 className="m-0 text-[34px] leading-tight font-bold tracking-[-0.02em]">Innstillinger</h1>
      </header>
      <Tabs />
      <Routes>
        <Route index element={<Navigate to="konto" replace />} />
        <Route path="konto" element={<Sikkerhet />} />
        <Route path="foretak" element={<Foretak />} />
        <Route path="faktura-og-ehf" element={session.invoices ? <FakturaOppsett /> : <Demo on={session.demoPages}><Ehf /></Demo>} />
        {(session.setupGuide || session.mail) && <Route path="tilkoblinger" element={<>{session.setupGuide && <GettingStarted fromSettings />}<GuideSpot step={3}><Tilkoblinger /></GuideSpot></>} />}
        {session.sketches.notifications && <Route path="varsler" element={<Demo on><Varsler /></Demo>} />}
        <Route path="*" element={<Navigate to="konto" replace />} />
      </Routes>
    </AppShell>
  )
}

function Demo({ on, children }: { on: boolean; children: React.ReactNode }) {
  if (!on) {
    return (
      <Card>
        <span className="text-sm text-body">Kommer i en senere versjon.</span>
      </Card>
    )
  }
  return (
    <div className="flex flex-col gap-4">
      <DemoNotice />
      {children}
    </div>
  )
}
