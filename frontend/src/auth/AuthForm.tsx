import type { ReactNode } from 'react'
import { Icon } from '../app/components/Icon'

export const primary = 'auth-button auth-primary'
export const secondary = 'auth-button auth-secondary'
export const textButton = 'auth-link'

/**
 * Felles ramme for sidene før innlogging, etter designet: logo øverst og kortet under.
 * - `steps`: fremdrift som streker i kortet, eller nummererte steg over kortet med `numbered`
 * - `aside`: punktliste under kortet, eller eget kort til høyre med `numbered`
 * - `footer`: nederst i kortet, under en strek (f.eks. «Ny bruker? Opprett konto»)
 * - `locked`: låst skjerm, sentrert kort over en dempet bakgrunn
 */
export function AuthCard({ children, steps, current = 0, aside, footer, numbered = false, locked = false }: {
  children: ReactNode
  steps?: string[]
  current?: number
  aside?: ReactNode
  footer?: ReactNode
  numbered?: boolean
  locked?: boolean
}) {
  const card = (
    <section className={locked ? 'auth-card auth-card-locked' : 'auth-card'}>
      {steps && !numbered && (
        <ol className="auth-steps" aria-label="Fremdrift">
          {steps.map((step, index) => (
            <li key={step} data-reached={index <= current} aria-current={index === current ? 'step' : undefined}>
              {step}
            </li>
          ))}
        </ol>
      )}
      {children}
      {footer && <div className="auth-footer">{footer}</div>}
    </section>
  )
  if (locked) return <main className="auth-shell auth-locked">{card}</main>
  return (
    <main className="auth-shell">
      <div className="auth-logo"><span aria-hidden="true">AE</span> Regnskap</div>
      {steps && numbered && (
        <ol className="auth-numbered" aria-label="Fremdrift">
          {steps.map((step, index) => (
            <li key={step} data-reached={index <= current} aria-current={index === current ? 'step' : undefined}>
              <span aria-hidden="true">{index + 1}</span>{step}
            </li>
          ))}
        </ol>
      )}
      <div className={numbered && aside ? 'auth-layout auth-layout-wide' : 'auth-layout'}>
        {card}
        {aside && <aside className="auth-aside">{aside}</aside>}
      </div>
    </main>
  )
}

export function FormError({ message }: { message: string }) {
  return message ? <p className="auth-error" role="alert">{message}</p> : null
}

export function CodeInput({ label, recovery = false }: { label: string; recovery?: boolean }) {
  return (
    <label className="auth-field">
      {label}
      <input name="code" required autoComplete={recovery ? 'off' : 'one-time-code'}
        inputMode={recovery ? 'text' : 'numeric'} spellCheck={false}
        pattern={recovery ? undefined : '[0-9]{6}'} maxLength={recovery ? 40 : 6}
        placeholder={recovery ? 'XXXXX-XXXXX-XXXXX' : '000000'}
        className={recovery ? 'auth-recovery' : 'auth-code'} />
    </label>
  )
}

/** Passkey-ikonet fra designet, til knapper */
export const PasskeyIcon = () => <Icon name="passkey" strokeWidth={2} />
