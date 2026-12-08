import { useEffect, useState, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link, useLocation, useNavigate } from 'react-router'
import QRCode from 'qrcode'
import { authApi } from '../api/auth'
import type { SetupResult } from '../api/auth'
import { ApiError } from '../api/client'
import { Icon, type IconName } from '../app/components/Icon'
import { cx, Notice } from '../app/components/ui'
import { AuthCard, CodeInput, FormError, PasskeyIcon, primary, secondary, textButton } from '../auth/AuthForm'
import { useAuthAction } from '../auth/useAuthAction'
import { passkeysSupported, registerPasskey } from '../auth/passkey'

/*
 * Når passkey, kodeapp og gjenopprettingskoder er mistet.
 * Hemmeligheten fra e-posten står etter # i adressen og sendes bare i innholdet, aldri i adressen til serveren.
 */

const danger = 'auth-button auth-danger'
const when = (iso: string) => {
  const d = new Date(iso)
  return `${d.toLocaleDateString('nb-NO', { weekday: 'long', day: 'numeric', month: 'long' })} kl. ${d.toLocaleTimeString('nb-NO', { hour: '2-digit', minute: '2-digit' }).replace(':', '.')}`
}

const tones = {
  blue: 'bg-brand-tint text-brand',
  green: 'bg-positive-tint text-positive-text',
  amber: 'bg-warn-soft text-warn-text',
}

function Head({ icon, tone = 'blue', title, children }: { icon: IconName; tone?: keyof typeof tones; title: string; children?: ReactNode }) {
  return (
    <div className="flex flex-col gap-3">
      <span className={cx('flex size-12 items-center justify-center rounded-[14px]', tones[tone])}><Icon name={icon} size={24} /></span>
      <div className="flex flex-col gap-1.5">
        <h1 className="m-0 text-2xl leading-tight font-bold">{title}</h1>
        {children && <p>{children}</p>}
      </div>
    </div>
  )
}

function Steps({ title, items }: { title: string; items: string[] }) {
  return (
    <div className="flex flex-col gap-3">
      <h2 className="m-0 text-[15px] font-semibold">{title}</h2>
      <ol className="m-0 flex list-none flex-col gap-3 p-0 text-sm leading-normal text-body">
        {items.map((item, i) => (
          <li key={item} className="flex gap-3">
            <span className="flex size-6 shrink-0 items-center justify-center rounded-full bg-subtle text-xs font-bold">{i + 1}</span>
            <span className="pt-0.5">{item}</span>
          </li>
        ))}
      </ol>
    </div>
  )
}

const toLogin = <Link className={textButton} to="/logg-inn">Tilbake til innlogging</Link>

/** Fanen «Jeg har mistet alt» */
export function LostEverything() {
  const { busy, error, run } = useAuthAction()
  const [sent, setSent] = useState(false)
  if (sent) {
    return (
      <div role="status" className="flex flex-col gap-5">
        <div className="flex flex-col gap-1.5">
          <h2 className="m-0 text-lg font-bold">Takk, vi har mottatt forespørselen</h2>
          <p>Finnes kontoen, har vi gitt beskjed til driftsansvarlig.</p>
        </div>
        <Steps title="Dette skjer nå" items={[
          'Driftsansvarlig ringer et nummer de kjenner fra før.',
          'Skriv ned engangskoden du får i samtalen. Du trenger den om 24 timer.',
          'Etter samtalen får du e-post om at ventetiden har startet.',
        ]} />
        <Notice>Vi sender aldri engangskoden på e-post eller SMS, og vi spør aldri etter passordet ditt.</Notice>
      </div>
    )
  }
  return (
    <form className="auth-stack" onSubmit={(event) => {
      event.preventDefault()
      const email = String(new FormData(event.currentTarget).get('email')).trim()
      void run(async () => { await authApi.requestRecovery(email); setSent(true) })
    }}>
      <p>Bruk denne når du verken har passkey, kodeapp eller gjenopprettingskoder.</p>
      <label className="auth-field">E-posten du logger inn med<input name="email" type="email" autoComplete="username" placeholder="navn@eksempel.no" maxLength={254} required /></label>
      <FormError message={error} />
      <button className={primary} disabled={busy}>Be om hjelp</button>
      <div className="border-t border-subtle pt-4">
        <Steps title="Slik foregår det" items={[
          'Driftsansvarlig ringer deg på et nummer de kjenner fra før. Du får en engangskode i samtalen.',
          'Vi venter 24 timer. Du får e-post, så du kan stoppe det hvis det ikke var deg.',
          'Du får en lenke på e-post og lager ny innlogging med lenken og engangskoden.',
        ]} />
      </div>
    </form>
  )
}

/** Sidene e-postene lenker til: /kom-inn-igjen/status, /stopp og /ny-innlogging */
export function RecoveryLink({ refresh }: { refresh: () => Promise<void> }) {
  const { pathname, hash } = useLocation()
  const navigate = useNavigate()
  const token = hash.slice(1)
  const page = pathname.split('/').at(-1)
  const { busy, error, run } = useAuthAction()
  const [codeFailed, setCodeFailed] = useState(false)
  const status = useQuery({
    queryKey: ['recovery', token],
    queryFn: () => authApi.recoveryStatus(token),
    staleTime: 0,
    gcTime: 0,
  })

  if (status.isPending) return <AuthCard><p role="status">Henter status …</p></AuthCard>
  if (status.isError && !(status.error instanceof ApiError && status.error.code === 'RECOVERY_INVALID')) {
    return (
      <AuthCard footer={toLogin}>
        <FormError message={status.error.message} />
        <button className={secondary} onClick={() => void status.refetch()}>Prøv igjen</button>
      </AuthCard>
    )
  }
  const r = status.data

  if (r?.state === 'STOPPED') {
    return (
      <AuthCard footer={toLogin}>
        <Head icon="hake" tone="green" title="Gjenopprettingen er stoppet">Lenken og engangskoden virker ikke lenger. Innloggingen din er som før.</Head>
        <Notice>Var det ikke deg som ba om dette? Bytt passordet på e-posten din. Den som ba om det, kan ha tilgang til den.</Notice>
        <Link className={secondary} to="/kom-inn-igjen">Be om hjelp på nytt</Link>
      </AuthCard>
    )
  }
  if (r?.state === 'COMPLETED') {
    return (
      <AuthCard footer={toLogin}>
        <Head icon="hake" tone="green" title="Kontoen har fått ny innlogging">Lenken er brukt og virker ikke lenger.</Head>
        <Notice tone="amber">Var det ikke deg? Ring driftsansvarlig med en gang, så sperrer de kontoen.</Notice>
      </AuthCard>
    )
  }
  if (!r || r.state === 'EXPIRED') {
    return (
      <AuthCard footer={toLogin}>
        <Head icon="klokke" tone="amber" title={r ? 'Lenken er utløpt' : 'Lenken virker ikke'}>
          {r ? 'Lenken virker i 24 timer, og bare én gang. Ingenting er endret på kontoen.' : 'Sjekk at du åpnet hele lenken fra den nyeste e-posten.'}
        </Head>
        <Link className={primary} to="/kom-inn-igjen">Be om hjelp på nytt</Link>
        <p className="auth-hint">Du får en ny telefonsamtale, ny kode og ny ventetid på 24 timer.</p>
      </AuthCard>
    )
  }

  if (page === 'stopp') {
    // Må bekreftes her, så et e-postprogram som åpner lenker ikke stopper noe
    return (
      <AuthCard footer={toLogin}>
        <Head icon="skjold" tone="amber" title="Vil du stoppe gjenopprettingen?">Noen har bedt om å lage ny innlogging til kontoen din. Var det ikke deg, bør du stoppe det.</Head>
        <FormError message={error} />
        <div className="auth-stack">
          <button className={danger} disabled={busy} onClick={() => void run(async () => {
            await authApi.stopRecovery(token)
            await status.refetch()
          })}>Ja, stopp den</button>
          <Link className={secondary} to={`/kom-inn-igjen/${r.link ? 'ny-innlogging' : 'status'}#${token}`}>Nei, det var meg</Link>
        </div>
      </AuthCard>
    )
  }

  if (r.link && r.linkExpiresAt) {
    return (
      <AuthCard footer={toLogin}>
        <Head icon="nokkel" title="Skriv inn engangskoden">Du fikk den på telefon av driftsansvarlig. Lenken og koden trengs sammen.</Head>
        <form className="auth-stack" onSubmit={(event) => {
          event.preventDefault()
          const code = String(new FormData(event.currentTarget).get('code'))
          setCodeFailed(false)
          void run(async () => {
            try {
              await authApi.redeemRecovery(token, code)
            } catch (e) {
              setCodeFailed(true)
              if (e instanceof ApiError && e.code !== 'INVALID_CODE') await status.refetch()
              throw e
            }
            await refresh()
            void navigate('/kom-inn-igjen/oppsett', { replace: true })
          })
        }}>
          <label className="auth-field">Engangskode
            <input name="code" required autoComplete="off" autoCapitalize="characters" spellCheck={false} maxLength={12} placeholder="XXXX-XXXX"
              aria-invalid={codeFailed} className="auth-onetime" />
          </label>
          <FormError message={error} />
          <button className={primary} disabled={busy}>Fortsett</button>
        </form>
        <p className="auth-hint">Lenken virker til {when(r.linkExpiresAt)}. Har du mistet koden, må du stoppe denne og be om hjelp på nytt.</p>
        <Link className={textButton} to={`/kom-inn-igjen/stopp#${token}`}>Stopp gjenopprettingen</Link>
      </AuthCard>
    )
  }

  const sent = r.state === 'READY'
  return (
    <AuthCard footer={toLogin}>
      <Head icon="klokke" title={sent ? 'Du kan lage ny innlogging nå' : 'Vi venter 24 timer'}>
        {sent ? 'Vi har sendt deg en ny e-post med en lenke.' : 'Driftsansvarlig har bekreftet at det er deg. Vi venter for sikkerhets skyld.'}
      </Head>
      {!sent && r.readyAt && (
        <div className="flex flex-col gap-0.5 rounded-xl bg-canvas p-4">
          <span className="text-[13px] text-muted">Klar fra</span>
          <b className="text-lg">{when(r.readyAt)}</b>
          <span className="text-[13px] text-body">Da får du en lenke på e-post.</span>
        </div>
      )}
      <p>Ta vare på engangskoden du fikk på telefon. Du trenger både lenken og koden.</p>
      <div className="flex flex-col gap-2 border-t border-subtle pt-4">
        <span className="text-sm">Var det ikke deg som ba om dette?</span>
        <Link className={cx(secondary, '!text-negative-text')} to={`/kom-inn-igjen/stopp#${token}`}>Stopp gjenopprettingen</Link>
      </div>
    </AuthCard>
  )
}

/** Nytt passord og ny passkey eller kodeapp. Gammel innlogging fjernes på serveren i det øyeblikket den nye er lagret. */
export function RecoverySetup({ onComplete, refresh }: { onComplete: (result: SetupResult) => Promise<void>; refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  const [method, setMethod] = useState<'passkey' | 'totp'>(passkeysSupported() ? 'passkey' : 'totp')
  const [registered, setRegistered] = useState(false)
  const [totp, setTotp] = useState<{ secret: string; qr: string } | null>(null)
  const [password, setPassword] = useState('')

  useEffect(() => {
    if (method !== 'totp' || totp) return
    let active = true
    void run(async () => {
      const setup = await authApi.startRecoveryTotp()
      const qr = await QRCode.toDataURL(setup.otpauthUri, { width: 180 })
      if (active) setTotp({ secret: setup.secret, qr })
    })
    return () => { active = false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [method])

  return (
    <AuthCard>
      <span className="text-[13px] font-semibold text-muted">Steg 1 av 2</span>
      <Head icon={method === 'passkey' ? 'passkey' : 'nokkel'} title="Lag ny innlogging">
        {method === 'passkey'
          ? 'Med passkey logger du inn med fingeravtrykk, ansikt eller kode på enheten din. Passordet trenger du sammen med gjenopprettingskodene.'
          : 'Du trenger både passordet og kodeappen når du logger inn.'}
      </Head>
      <form className="auth-stack" onSubmit={(event) => {
        event.preventDefault()
        const code = String(new FormData(event.currentTarget).get('code') ?? '')
        void run(async () => {
          if (!registered) await authApi.recoveryPassword(password)
          if (method === 'totp') {
            await onComplete(await authApi.confirmRecoveryTotp(code))
            return
          }
          if (!registered) {
            await registerPasskey()
            setRegistered(true)
          }
          await onComplete(await authApi.finishRecovery())
        })
      }}>
        <label className="auth-field">Nytt passord
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} minLength={12} autoComplete="new-password"
            required disabled={registered} aria-describedby="nytt-passord" />
        </label>
        <p id="nytt-passord" className="auth-hint">Minst 12 tegn. Sjekkes mot kjente lekkede passord.</p>
        {method === 'totp' && totp && (
          <>
            <p>Skann QR-koden med kodeappen, eller legg inn nøkkelen manuelt.</p>
            <img className="auth-qr" src={totp.qr} width="180" height="180" alt="QR-kode for kodeappen" />
            <code className="auth-secret">{totp.secret}</code>
            <CodeInput label="Kode fra kodeappen" />
          </>
        )}
        <FormError message={error} />
        <button className={primary} disabled={busy || (method === 'totp' && !totp)}>
          {method === 'passkey' ? <><PasskeyIcon />{registered ? 'Fullfør' : 'Lag passkey'}</> : 'Fortsett'}
        </button>
        {!registered && (method === 'totp' ? passkeysSupported() : true) && (
          <button type="button" className={secondary} disabled={busy} onClick={() => setMethod(method === 'passkey' ? 'totp' : 'passkey')}>
            {method === 'passkey' ? 'Bruk kodeapp i stedet' : 'Bruk passkey i stedet'}
          </button>
        )}
      </form>
      <Notice>Når du er ferdig, fjerner vi de gamle innloggingsmåtene og logger ut alle andre enheter.</Notice>
      {!registered && <button type="button" className={textButton} disabled={busy} onClick={() => void run(async () => { await authApi.logout(); await refresh() })}>Avbryt</button>}
    </AuthCard>
  )
}

/** Nye koder, og så bekreftelse på at alt er byttet */
export function RecoveryDone({ codes, onContinue }: { codes: string[]; onContinue: () => void }) {
  const [saved, setSaved] = useState(false)
  const [copied, setCopied] = useState(false)
  const [done, setDone] = useState(false)

  function download() {
    const url = URL.createObjectURL(new Blob([codes.join('\n') + '\n'], { type: 'text/plain' }))
    const link = document.createElement('a')
    link.href = url
    link.download = 'regnskap-gjenopprettingskoder.txt'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  if (done) {
    return (
      <AuthCard>
        <Head icon="hake" tone="green" title="Du har fått ny innlogging">Kontoen og regnskapet er som før.</Head>
        <ul className="m-0 flex list-none flex-col gap-2.5 p-0 text-sm text-body">
          {['Gamle innloggingsmåter og gjenopprettingskoder er fjernet', 'Alle andre enheter er logget ut', 'Du får e-post om at innloggingen er endret'].map((t) => (
            <li key={t} className="flex gap-2.5"><Icon name="hake" size={18} strokeWidth={2.6} className="shrink-0 text-positive" />{t}</li>
          ))}
        </ul>
        <button className={primary} onClick={onContinue}>Gå til oversikten</button>
      </AuthCard>
    )
  }
  return (
    <AuthCard>
      <span className="text-[13px] font-semibold text-muted">Steg 2 av 2</span>
      <Head icon="skjold" title="Lagre de nye kodene dine">Mister du innloggingen igjen, kommer du inn med passordet og en av disse. Hver kode virker én gang. De vises bare nå.</Head>
      <ul className="auth-codes" aria-label="Gjenopprettingskoder">{codes.map((code) => <li key={code}><code>{code}</code></li>)}</ul>
      <div className="flex flex-wrap gap-2">
        <button type="button" className={cx(secondary, 'flex-1')} onClick={download}><Icon name="lastNed" size={16} />Last ned</button>
        <button type="button" className={cx(secondary, 'flex-1')} onClick={() => void navigator.clipboard.writeText(codes.join('\n')).then(() => setCopied(true), () => undefined)}>
          <Icon name={copied ? 'hake' : 'kopier'} size={16} /><span aria-live="polite">{copied ? 'Kopiert' : 'Kopier alle'}</span>
        </button>
      </div>
      <label className="flex min-h-11 items-center gap-2.5 text-sm">
        <input type="checkbox" checked={saved} onChange={(e) => setSaved(e.target.checked)} className="m-0 size-[18px] accent-brand" />
        Jeg har lagret kodene et trygt sted
      </label>
      <button className={primary} disabled={!saved} onClick={() => setDone(true)}>Fullfør</button>
    </AuthCard>
  )
}
