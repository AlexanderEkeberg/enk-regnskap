import { useEffect, useState } from 'react'
import { createBrowserRouter, Navigate, useLocation } from 'react-router'
import { RouterProvider } from 'react-router/dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ApiError, onSessionProblem } from './api/client'
import { AuthCard } from './auth/AuthForm'
import { STATUS_KEY, useAuthStatus, useRefreshStatus } from './auth/useAuthStatus'
import { Login, SecondFactor } from './pages/Login'
import type { LoginAttempt } from './pages/Login'
import { RecoveryCodes, Register, SetupSecurity, VerifyEmail } from './pages/Registration'
import { Operations, OperationsAccountSwitch, OperationsLogin } from './pages/Operations'
import { CompanyOnboarding } from './pages/CompanyOnboarding'
import { LockedSession, SignedIn } from './pages/Session'
import { RecoveryDone, RecoveryLink, RecoverySetup } from './pages/Recovery'
import { SystemNotice } from './pages/SystemNotice'

// Svar som 404 eller 403 blir ikke annerledes av å spørre igjen. Bare nettverksfeil og 5xx prøves på nytt.
const queryClient = new QueryClient({
  defaultOptions: {
    queries: { retry: (failures, error) => failures < 3 && !(error instanceof ApiError && error.status < 500) },
  },
})

function AuthRoutes() {
  const { pathname } = useLocation()
  const status = useAuthStatus()
  const refresh = useRefreshStatus()
  const [attempt, setAttempt] = useState<LoginAttempt | null>(null)
  const [totpUser, setTotpUser] = useState<string>()
  const [newLogin, setNewLogin] = useState<{ userId: string; codes: string[] }>()
  const [recovery, setRecovery] = useState<{ userId: string; codes: string[] }>()

  useEffect(() => onSessionProblem(() => {
    void queryClient.invalidateQueries({ queryKey: STATUS_KEY })
  }), [])

  if (status.isError) {
    return <SystemNotice error={status.error} busy={status.isFetching} retry={() => void status.refetch()} />
  }
  if (!status.data) return <AuthCard><p role="status">Henter innloggingsstatus …</p></AuthCard>

  const current = status.data
  const userId = current.user?.id
  // Lenkene fra e-postene virker uansett hvem som er innlogget, også under vedlikehold. Å stoppe skal alltid gå.
  if (['/kom-inn-igjen/status', '/kom-inn-igjen/stopp', '/kom-inn-igjen/ny-innlogging'].includes(pathname)) {
    return <RecoveryLink refresh={refresh} />
  }
  // Vedlikehold: alle unntatt driftskontoen ser vedlikeholdssiden. /drift er åpen så drift kan logge inn og slå det av.
  if (current.maintenance && current.user?.role !== 'OPERATOR' && pathname !== '/drift') {
    return <SystemNotice maintenance busy={status.isFetching} retry={() => void status.refetch()} />
  }
  if (current.locked) {
    if (pathname !== '/last') return <Navigate to="/last" replace />
    return <LockedSession status={current} refresh={refresh} />
  }

  if (current.stage === 'RECOVERY' || (newLogin && newLogin.userId === userId && current.authenticated)) {
    if (pathname !== '/kom-inn-igjen/oppsett') return <Navigate to="/kom-inn-igjen/oppsett" replace />
    if (newLogin && current.authenticated) return <RecoveryDone codes={newLogin.codes} onContinue={() => setNewLogin(undefined)} />
    return <RecoverySetup refresh={refresh} onComplete={async (result) => {
      if (userId) setNewLogin({ userId, codes: result.recoveryCodes ?? [] })
      await refresh()
    }} />
  }

  if (current.user?.role === 'OPERATOR' && userId) {
    if (pathname !== '/drift') return <Navigate to="/drift" replace />
    return current.authenticated
      ? <Operations key={userId} userId={userId} />
      : <OperationsLogin setup={current.stage === 'SETUP'} refresh={refresh} />
  }

  if (pathname === '/drift' && current.authenticated) {
    return <OperationsAccountSwitch refresh={refresh} />
  }

  if (current.pendingEmailVerification || current.stage === 'SETUP' || (recovery && recovery.userId === userId)) {
    if (pathname !== '/opprett-konto') return <Navigate to="/opprett-konto" replace />
    if (current.pendingEmailVerification) return <VerifyEmail refresh={refresh} />
    if (recovery && recovery.userId === userId && current.authenticated) {
      return <RecoveryCodes codes={recovery.codes} onContinue={() => setRecovery(undefined)} />
    }
    return <SetupSecurity hasPasskey={Boolean(current.factors?.passkeys)} onComplete={async (result) => {
      if (userId && result.recoveryCodes?.length) setRecovery({ userId, codes: result.recoveryCodes })
      await refresh()
    }} />
  }

  if (current.stage === 'SECOND_FACTOR') {
    if (pathname !== '/logg-inn/kode') return <Navigate to="/logg-inn/kode" replace />
    return <SecondFactor key={userId} attempt={attempt} refresh={refresh} onTotp={() => setTotpUser(userId)} />
  }

  if (current.authenticated && userId) {
    if (['/logg-inn', '/logg-inn/kode', '/opprett-konto', '/last', '/kom-inn-igjen', '/kom-inn-igjen/oppsett'].includes(pathname)) {
      return <Navigate to="/" replace />
    }
    return (
      <SignedIn key={userId} offerPasskey={Boolean(totpUser === userId && !current.factors?.passkeys)} refresh={refresh}>
        <CompanyOnboarding userId={userId} authStatus={current} refresh={refresh} />
      </SignedIn>
    )
  }

  if (pathname === '/drift') return <OperationsLogin setup={false} refresh={refresh} />
  if (pathname === '/opprett-konto') return <Register refresh={refresh} />
  if (pathname === '/logg-inn' || pathname === '/kom-inn-igjen') {
    return <Login key={pathname} recovery={pathname === '/kom-inn-igjen'} refresh={refresh}
      onPassword={async (next) => {
        setAttempt(next)
        setTotpUser(undefined)
        setRecovery(undefined)
        await refresh()
      }} />
  }
  return <Navigate to="/logg-inn" replace />
}

function Crashed() {
  return <SystemNotice error={new Error('Siden kunne ikke vises. Last den inn på nytt.')} retry={() => window.location.reload()} />
}

// Denne typen ruter kan stoppe brukeren som går ut med ulagrede endringer (useBlocker). Sidene velges fortsatt i AuthRoutes.
const router = createBrowserRouter([{ path: '*', element: <AuthRoutes />, errorElement: <Crashed /> }])

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  )
}
