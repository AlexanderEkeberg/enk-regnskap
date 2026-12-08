import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { authApi } from '../api/auth'
import type { AuthStatus } from '../api/auth'
import { companyApi } from '../api/company'
import { ApiError } from '../api/client'
import { AuthCard, FormError, primary, secondary, textButton } from '../auth/AuthForm'
import { useAuthAction } from '../auth/useAuthAction'
import { AppRoutes } from '../app/AppRoutes'

const steps = ['Konto', 'Bekreft e-post', 'Sikkerhet', 'Ditt foretak']

export function CompanyOnboarding({ userId, authStatus, refresh }: {
  userId: string
  authStatus: AuthStatus
  refresh: () => Promise<void>
}) {
  const status = useQuery({
    queryKey: ['company', 'onboarding', userId],
    queryFn: companyApi.onboarding,
    refetchInterval: 60_000,
  })
  const { busy, error, run } = useAuthAction()
  const [preview, setPreview] = useState<Awaited<ReturnType<typeof companyApi.lookup>>>()
  const [orgNumber, setOrgNumber] = useState('')
  const logout = (
    <button className={textButton} disabled={busy} onClick={() => void run(async () => {
      await authApi.logout()
      await refresh()
    })}>Logg ut</button>
  )

  if (status.isError || !status.data) {
    return (
      <AuthCard>
        {status.isError ? (
          <>
            <h1>Får ikke hentet foretaksstatus</h1>
            <p>Prøv igjen om litt.</p>
            <div className="auth-stack">
              <button className={primary} disabled={status.isFetching} onClick={() => void status.refetch()}>Prøv igjen</button>
              <FormError message={error} />
              {logout}
            </div>
          </>
        ) : <p role="status">Henter foretaksstatus …</p>}
      </AuthCard>
    )
  }

  const onboarding = status.data
  if (onboarding.status === 'APPROVED') {
    return <AppRoutes status={authStatus} company={onboarding.company} userId={userId} refresh={refresh} />
  }
  if (onboarding.status !== 'MISSING') {
    const waiting = onboarding.status === 'PENDING'
    return (
      <AuthCard>
        <h1>{waiting ? 'Venter på godkjenning' : 'Foretaket er ikke godkjent'}</h1>
        <p>{onboarding.company.name} · {onboarding.company.orgNumber}</p>
        {waiting && <p>Driftsansvarlig må godkjenne foretaket før du får tilgang til regnskapet.</p>}
        {!waiting && <p>Kontakt driftsansvarlig hvis du har spørsmål om søknaden.</p>}
        <div className="auth-stack">
          {waiting && <button className={secondary} disabled={status.isFetching}
            onClick={() => void status.refetch()}>Sjekk godkjenning</button>}
          {waiting && <Link className={textButton} to="/drift">Bytt til driftskonto</Link>}
          <FormError message={error} />
          {logout}
        </div>
      </AuthCard>
    )
  }

  return (
    <AuthCard steps={steps} current={3} numbered>
      <h1>Ditt foretak</h1>
      <p>Finn enkeltpersonforetaket ditt med organisasjonsnummeret.</p>
      {preview ? (
        <div className="auth-stack">
          <dl>
            <dt className="auth-hint">Foretak</dt>
            <dd>{preview.name}</dd>
            <dt className="auth-hint">Organisasjonsnummer</dt>
            <dd>{preview.orgNumber}</dd>
          </dl>
          <p className="auth-hint">Kilde: {preview.source}</p>
          <FormError message={error} />
          <button className={primary} disabled={busy} onClick={() => void run(async () => {
            try {
              await companyApi.register(preview.orgNumber)
            } catch (error) {
              if (!(error instanceof ApiError) || error.code !== 'COMPANY_ALREADY_REGISTERED') throw error
            }
            await status.refetch()
          })}>Send til godkjenning</button>
          <button className={textButton} disabled={busy} onClick={() => setPreview(undefined)}>Endre organisasjonsnummer</button>
          {logout}
        </div>
      ) : (
        <form className="auth-stack" onSubmit={(event) => {
          event.preventDefault()
          void run(async () => { setPreview(await companyApi.lookup(orgNumber)) })
        }}>
          <label className="auth-field">Organisasjonsnummer
            <input name="orgNumber" inputMode="numeric" autoComplete="off" maxLength={13} required value={orgNumber}
              onChange={(event) => setOrgNumber(event.target.value)} />
          </label>
          <FormError message={error} />
          <button className={primary} disabled={busy}>Finn foretak</button>
          {logout}
        </form>
      )}
    </AuthCard>
  )
}
