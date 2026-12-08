import { useState } from 'react'
import { Link } from 'react-router'
import { authApi } from '../api/auth'
import type { Next } from '../api/auth'
import { AuthCard, CodeInput, FormError, PasskeyIcon, primary, secondary, textButton } from '../auth/AuthForm'
import { useAuthAction } from '../auth/useAuthAction'
import { loginWithPasskey, passkeysSupported } from '../auth/passkey'
import { LostEverything } from './Recovery'

const steps = ['Velg metode', 'Passord', 'Kode']

export type LoginAttempt = { result: Next; recovery: boolean }

export function Login({ recovery = false, onPassword, refresh }: {
  recovery?: boolean
  onPassword: (attempt: LoginAttempt) => Promise<void>
  refresh: () => Promise<void>
}) {
  const [view, setView] = useState<'choose' | 'password' | 'lost'>('choose')
  const { busy, error, run } = useAuthAction()
  const password = view === 'password' || recovery
  return (
    <AuthCard steps={recovery ? undefined : steps} current={password ? 1 : 0}
      footer={recovery ? <Link className={textButton} to="/logg-inn">Tilbake til innlogging</Link>
        : <><span>Ny bruker?</span><Link className={textButton} to="/opprett-konto">Opprett konto</Link></>}
      aside={recovery ? undefined : (
        <ul className="auth-checks">
          <li>Passkey, eller passord + kode fra app. Aldri kode på e-post eller SMS.</li>
          <li>Etter 1 time uten aktivitet låses siden.</li>
          <li>Du får e-post hvis noen logger inn fra en ny enhet.</li>
        </ul>
      )}>
      <h1>{recovery ? 'Kom inn igjen' : password ? 'Logg inn med passord' : 'Logg inn'}</h1>
      <p>{recovery ? 'Mistet telefonen eller passkey? Velg det som passer.'
        : password ? 'Neste steg ber om koden fra autentiseringsappen din.'
          : 'Du kommer rett til ditt eget foretak. Ingen andre har tilgang til dine data.'}</p>
      {recovery && (
        <div className="auth-tabs" aria-label="Gjenopprettingsmetode">
          <button type="button" aria-pressed={view !== 'lost'} disabled={busy} onClick={() => setView('password')}>Jeg har en kode</button>
          <button type="button" aria-pressed={view === 'lost'} disabled={busy} onClick={() => setView('lost')}>Jeg har mistet alt</button>
        </div>
      )}
      {recovery && view === 'lost' ? (
        <LostEverything />
      ) : password ? (
        <form className="auth-stack" onSubmit={(event) => {
          event.preventDefault()
          const data = new FormData(event.currentTarget)
          void run(async () => {
            const result = await authApi.login(String(data.get('email')), String(data.get('password')))
            await onPassword({ result, recovery })
          })
        }}>
          {recovery && <p>Logg inn med passordet ditt først. Skriv inn gjenopprettingskoden i neste steg. Hver kode virker én gang, og etterpå ber vi deg legge til en ny passkey.</p>}
          <label className="auth-field">E-post<input name="email" type="email" autoComplete="username" placeholder="navn@eksempel.no" required /></label>
          <label className="auth-field">Passord<input name="password" type="password" autoComplete="current-password" required /></label>
          <FormError message={error} />
          <button className={primary} disabled={busy}>Fortsett</button>
          {!recovery && (
            <div className="auth-actions">
              <button type="button" className={textButton} disabled={busy} onClick={() => setView('choose')}>← Tilbake</button>
              <Link className={textButton} to="/kom-inn-igjen">Glemt passord</Link>
            </div>
          )}
        </form>
      ) : (
        <div className="auth-stack">
          <button className={primary} disabled={busy || !passkeysSupported()}
            onClick={() => void run(async () => { await loginWithPasskey(); await refresh() })}>
            <PasskeyIcon />Logg inn med passkey
          </button>
          <p className="auth-hint auth-center">{passkeysSupported()
            ? 'Face ID, Touch ID eller Windows Hello. Ingen kode nødvendig.'
            : 'Passkey er utilgjengelig i denne nettleseren.'}</p>
          <FormError message={error} />
          <span className="auth-divider">eller</span>
          <button className={secondary} disabled={busy} onClick={() => setView('password')}>Logg inn med passord</button>
        </div>
      )}
    </AuthCard>
  )
}

export function SecondFactor({ attempt, refresh, onTotp }: {
  attempt: LoginAttempt | null
  refresh: () => Promise<void>
  onTotp: () => void
}) {
  const hasTotp = attempt?.result.methods?.includes('TOTP') ?? true
  const [recovery, setRecovery] = useState(attempt?.recovery || !hasTotp)
  const { busy, error, run } = useAuthAction()
  return (
    <AuthCard steps={steps} current={2}>
      <h1>{recovery ? 'Bruk gjenopprettingskode' : 'Bekreft innloggingen'}</h1>
      <p>{recovery ? 'Bruk en av engangskodene du lagret da du sikret kontoen.' : 'Skriv inn koden fra autentiseringsappen din.'}</p>
      <form className="auth-stack" onSubmit={(event) => {
        event.preventDefault()
        const code = String(new FormData(event.currentTarget).get('code')).trim()
        void run(async () => {
          await authApi.secondFactor(recovery ? 'RECOVERY_CODE' : 'TOTP', code)
          if (!recovery) onTotp()
          await refresh()
        })
      }}>
        <CodeInput key={String(recovery)} label={recovery ? 'Gjenopprettingskode' : 'Kode fra autentiseringsapp'} recovery={recovery} />
        <FormError message={error} />
        <button className={primary} disabled={busy}>Logg inn</button>
        {hasTotp && <button type="button" className={textButton} disabled={busy} onClick={() => setRecovery(!recovery)}>
          {recovery ? 'Bruk autentiseringsapp' : 'Har ikke telefonen? Bruk gjenopprettingskode'}
        </button>}
        {(attempt?.result.passkeyAvailable ?? true) && passkeysSupported() && (
          <button type="button" className={secondary} disabled={busy}
            onClick={() => void run(async () => { await loginWithPasskey(); await refresh() })}>Logg inn med passkey</button>
        )}
        <button type="button" className={textButton} disabled={busy}
          onClick={() => void run(async () => { await authApi.logout(); await refresh() })}>Start på nytt</button>
      </form>
    </AuthCard>
  )
}
