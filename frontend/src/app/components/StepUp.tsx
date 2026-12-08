import { useState, type FormEvent } from 'react'
import { authApi } from '../../api/auth'
import { ApiError } from '../../api/client'
import { loginWithPasskey, passkeysSupported } from '../../auth/passkey'
import { useAuthStatus } from '../../auth/useAuthStatus'
import { Dialog } from './Dialog'
import { Button, cx, inputClass } from './ui'

const message = (e: unknown) => (e instanceof ApiError || e instanceof Error ? e.message : 'Noe gikk galt. Prøv igjen.')

/**
 * Sensitive endringer (ny passkey, nye gjenopprettingskoder) krever at du bekrefter at det er deg.
 * Med autentiseringsapp: passord + kode. Har du passkey, kan du bruke den (f.eks. når telefonen med kodeappen er borte).
 */
export function StepUp({ hasTotp, hasPasskey, onConfirmed, onCancel, action }: { hasTotp: boolean; hasPasskey: boolean; onConfirmed: () => Promise<void>; onCancel: () => void; action: string }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const run = async (confirm: () => Promise<unknown>) => {
    setBusy(true)
    setError('')
    try {
      await confirm()
      await onConfirmed()
    } catch (e) {
      setError(message(e))
    } finally {
      setBusy(false)
    }
  }
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    void run(() => authApi.stepUp(String(data.get('password')), String(data.get('code'))))
  }
  return (
    <section aria-label="Bekreft at det er deg" className="flex flex-col gap-3 rounded-[10px] border border-brand-line bg-brand-soft p-4">
      <b className="text-sm">Bekreft at det er deg for å {action}</b>
      {hasTotp ? (
        <form onSubmit={submit} className="flex flex-wrap items-end gap-3">
          <label className="flex min-w-[200px] flex-1 flex-col gap-1.5 text-sm font-medium">
            Passord
            <input name="password" type="password" autoComplete="current-password" required className={inputClass} />
          </label>
          <label className="flex w-40 flex-col gap-1.5 text-sm font-medium">
            Kode fra appen
            <input name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} required className={cx(inputClass, 'tnum tracking-[0.3em]')} />
          </label>
          <Button type="submit" disabled={busy}>Bekreft</Button>
          {hasPasskey && passkeysSupported() && <Button variant="secondary" disabled={busy} onClick={() => void run(loginWithPasskey)}>Bruk passkey</Button>}
          <Button variant="secondary" onClick={onCancel} disabled={busy}>Avbryt</Button>
        </form>
      ) : (
        <div className="flex flex-wrap gap-3">
          <Button disabled={busy} onClick={() => void run(loginWithPasskey)}>Bekreft med passkey</Button>
          <Button variant="secondary" onClick={onCancel} disabled={busy}>Avbryt</Button>
        </div>
      )}
      {error && <p role="alert" className="m-0 text-[13px] text-negative-text">{error}</p>}
    </section>
  )
}

/** Samme bekreftelse i en dialog. Vises når serveren svarer STEP_UP_REQUIRED. Handlingen kjøres når brukeren har bekreftet. */
export function StepUpDialog({ action, onConfirmed, onClose }: { action: string; onConfirmed: () => Promise<unknown>; onClose: () => void }) {
  const factors = useAuthStatus().data?.factors
  return (
    <Dialog title="Er det deg?" sub="Vi spør for å beskytte regnskapet ditt." onClose={onClose}>
      <StepUp hasTotp={Boolean(factors?.totp)} hasPasskey={Boolean(factors?.passkeys)} action={action} onCancel={onClose}
        onConfirmed={async () => { await onConfirmed(); onClose() }} />
    </Dialog>
  )
}
