import { useState } from 'react'
import { Link } from 'react-router'
import QRCode from 'qrcode'
import { authApi } from '../api/auth'
import type { SetupResult } from '../api/auth'
import { AuthCard, CodeInput, FormError, primary, secondary, textButton } from '../auth/AuthForm'
import { useAuthAction } from '../auth/useAuthAction'
import { passkeysSupported, registerPasskey } from '../auth/passkey'

const steps = ['Konto', 'Bekreft e-post', 'Sikkerhet', 'Ditt foretak']

function RegistrationCard({ step, children }: { step: number; children: React.ReactNode }) {
  return (
    <AuthCard steps={steps} current={step} numbered aside={(
      <div className="auth-privacy">
        <h2>Dine data er bare dine</h2>
        <ul>
          <li>Hver konto har sitt eget, helt adskilte foretak.</li>
          <li>Ingen kan invitere seg inn eller bytte til ditt foretak.</li>
          <li>Serveren sjekker eierskap på hver eneste forespørsel, og databasen stopper alt annet.</li>
          <li>All trafikk er kryptert, og sikkerhetskopier krypteres.</li>
        </ul>
      </div>
    )}>
      {children}
    </AuthCard>
  )
}

export function Register({ refresh }: { refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  return (
    <RegistrationCard step={0}>
      <h1>Opprett din konto</h1>
      <form className="auth-stack" onSubmit={(event) => {
        event.preventDefault()
        const data = new FormData(event.currentTarget)
        void run(async () => {
          await authApi.register({
            fullName: String(data.get('name')).trim(),
            email: String(data.get('email')).trim(),
            password: String(data.get('password')),
          })
          await refresh()
        })
      }}>
        <label className="auth-field">Fullt navn<input name="name" autoComplete="name" required /></label>
        <label className="auth-field">E-post<input name="email" type="email" autoComplete="username" required /></label>
        <label className="auth-field">
          Passord
          <input name="password" type="password" minLength={12} autoComplete="new-password" required aria-describedby="password-hint" />
        </label>
        <p id="password-hint" className="auth-hint">Minst 12 tegn. Sjekkes mot kjente lekkede passord. Tips: la Safari eller Chrome foreslå et sterkt passord når du klikker i feltet, så husker nettleseren det for deg.</p>
        <FormError message={error} />
        <button className={primary} disabled={busy}>Fortsett</button>
        <Link className={textButton} to="/logg-inn">Tilbake til innlogging</Link>
      </form>
    </RegistrationCard>
  )
}

export function VerifyEmail({ refresh }: { refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  const [resent, setResent] = useState(false)
  return (
    <RegistrationCard step={1}>
      <h1>Bekreft e-post</h1>
      <p>Vi sendte deg en kode på e-post. Koden varer i 15 minutter.</p>
      <form className="auth-stack" onSubmit={(event) => {
        event.preventDefault()
        const code = String(new FormData(event.currentTarget).get('code'))
        void run(async () => { await authApi.verifyEmail(code); await refresh() })
      }}>
        <CodeInput label="Kode fra e-post" />
        <FormError message={error} />
        <button className={primary} disabled={busy}>Bekreft e-post</button>
        <button type="button" className={textButton} disabled={busy} onClick={() => void run(async () => {
          setResent(false)
          await authApi.resendCode()
          setResent(true)
        })}>Send ny kode</button>
        {resent && <p className="auth-hint" role="status">Ny kode sendt.</p>}
        <button type="button" className={textButton} disabled={busy} onClick={() => void run(async () => {
          await authApi.logout()
          await refresh()
        })}>Tilbake til innlogging</button>
      </form>
    </RegistrationCard>
  )
}

export function SetupSecurity({ hasPasskey, onComplete }: {
  hasPasskey: boolean
  onComplete: (result: SetupResult) => Promise<void>
}) {
  const { busy, error, run } = useAuthAction()
  const [registered, setRegistered] = useState(hasPasskey)
  const [totp, setTotp] = useState<{ secret: string; qr: string } | null>(null)

  return (
    <RegistrationCard step={2}>
      <h1>Sikre kontoen</h1>
      <p>Velg hvordan du vil bekrefte identiteten din når du logger inn.</p>
      <div className="auth-stack">
        {totp ? (
          <form className="auth-stack" onSubmit={(event) => {
            event.preventDefault()
            const code = String(new FormData(event.currentTarget).get('code'))
            void run(async () => { await onComplete(await authApi.confirmTotp(code)) })
          }}>
            <p>Skann QR-koden med autentiseringsappen din, eller legg inn nøkkelen manuelt.</p>
            <img className="auth-qr" src={totp.qr} width="180" height="180" alt="QR-kode for autentiseringsappen" />
            <code className="auth-secret">{totp.secret}</code>
            <CodeInput label="Kode fra autentiseringsapp" />
            <FormError message={error} />
            <button className={primary} disabled={busy}>Bekreft oppsett</button>
            <button type="button" className={textButton} disabled={busy} onClick={() => setTotp(null)}>← Tilbake</button>
          </form>
        ) : (
          <>
            <button className={primary} disabled={busy || (!registered && !passkeysSupported())}
              onClick={() => void run(async () => {
                if (!registered) {
                  await registerPasskey()
                  setRegistered(true)
                }
                await onComplete(await authApi.completeSetupWithPasskey())
              })}>{registered ? 'Fullfør passkey-oppsett' : 'Lag passkey (anbefalt)'}</button>
            <button className={secondary} disabled={busy} onClick={() => void run(async () => {
              const setup = await authApi.startTotp()
              setTotp({ secret: setup.secret, qr: await QRCode.toDataURL(setup.otpauthUri, { width: 180 }) })
            })}>Bruk autentiseringsapp</button>
            <FormError message={error} />
          </>
        )}
      </div>
    </RegistrationCard>
  )
}

export function RecoveryCodes({ codes, onContinue }: { codes: string[]; onContinue: () => void }) {
  function download() {
    const url = URL.createObjectURL(new Blob([codes.join('\n') + '\n'], { type: 'text/plain' }))
    const link = document.createElement('a')
    link.href = url
    link.download = 'regnskap-gjenopprettingskoder.txt'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  return (
    <RegistrationCard step={2}>
      <h1>Lagre gjenopprettingskodene</h1>
      <p>Kodene vises én gang. Lagre dem et trygt sted. Hver kode kan brukes én gang.</p>
      <ul className="auth-codes" aria-label="Gjenopprettingskoder">
        {codes.map((code) => <li key={code}><code>{code}</code></li>)}
      </ul>
      <div className="auth-stack">
        <button className={secondary} onClick={download}>Last ned koder</button>
        <button className={primary} onClick={onContinue}>Jeg har lagret kodene</button>
      </div>
    </RegistrationCard>
  )
}
