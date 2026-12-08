import { useState } from 'react'
import type { ReactNode } from 'react'
import { authApi } from '../api/auth'
import type { AuthStatus } from '../api/auth'
import { AuthCard, FormError, PasskeyIcon, primary, textButton } from '../auth/AuthForm'
import { useAuthAction } from '../auth/useAuthAction'
import { loginWithPasskey, passkeysSupported, registerPasskey } from '../auth/passkey'

export function LockedSession({ status, refresh }: { status: AuthStatus; refresh: () => Promise<void> }) {
  const { busy, error, run } = useAuthAction()
  const initials = status.user?.fullName.trim().split(/\s+/).slice(0, 2).map((part) => part[0]).join('').toUpperCase()
  const usePasskey = Boolean(status.factors?.passkeys) && passkeysSupported()
  return (
    <AuthCard locked>
        {initials && <div className="auth-avatar" aria-hidden="true">{initials}</div>}
        <h1>Siden er låst</h1>
        <p>Du har vært borte i over en time. Ingenting er borte, du fortsetter der du var.</p>
        <div className="auth-stack">
          {usePasskey ? (
            <button className={primary} disabled={busy}
              onClick={() => void run(async () => { await loginWithPasskey(); await refresh() })}><PasskeyIcon />Lås opp med passkey</button>
          ) : (
            <form className="auth-stack" onSubmit={(event) => {
              event.preventDefault()
              const password = String(new FormData(event.currentTarget).get('password'))
              void run(async () => { await authApi.unlock(password); await refresh() })
            }}>
              <label className="auth-field">Passord<input name="password" type="password" autoComplete="current-password" required /></label>
              <button className={primary} disabled={busy}>Lås opp</button>
            </form>
          )}
          <FormError message={error} />
          <button className={textButton} disabled={busy}
            onClick={() => void run(async () => { await authApi.logout(); await refresh() })}>Logg ut</button>
        </div>
    </AuthCard>
  )
}

export function SignedIn({ offerPasskey, refresh, children }: {
  offerPasskey: boolean
  refresh: () => Promise<void>
  children: ReactNode
}) {
  const { busy, error, run } = useAuthAction()
  const [dismissed, setDismissed] = useState(false)
  if (!offerPasskey || dismissed || !passkeysSupported()) return children

  return (
    <AuthCard>
      <h1>Logg inn raskere neste gang</h1>
      <p>Lag en passkey på denne enheten. Da holder det med Face ID eller Touch ID, uten passord og kode.</p>
      <div className="auth-stack">
        <FormError message={error} />
        <button className={primary} disabled={busy} onClick={() => void run(async () => {
          await registerPasskey()
          setDismissed(true)
          await refresh()
        })}><PasskeyIcon />Lag passkey</button>
        <button className={textButton} disabled={busy} onClick={() => setDismissed(true)}>Ikke nå</button>
      </div>
    </AuthCard>
  )
}
