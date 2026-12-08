import { api } from './client'

export type Stage = 'SECOND_FACTOR' | 'SETUP' | 'RECOVERY' | 'FULL'

export interface AuthStatus {
  authenticated: boolean
  stage: Stage | null
  locked: boolean
  pendingEmailVerification: boolean
  user?: { id: string; email: string; fullName: string; role: string }
  factors?: { totp: boolean; passkeys: number; recoveryCodesLeft: number }
  /** Vedlikeholdsmodus og melding til alle brukere, satt fra drift */
  maintenance?: boolean
  banner?: string
}

export type NextStep = 'VERIFY_EMAIL' | 'SETUP_SECOND_FACTOR' | 'SECOND_FACTOR' | 'DONE'

export interface Next {
  next: NextStep
  methods?: ('TOTP' | 'RECOVERY_CODE')[]
  passkeyAvailable?: boolean
}

export interface SetupResult {
  next: 'DONE'
  recoveryCodes?: string[]
}

/** `link` er sann for lenken til nytt oppsett, usann for statuslenken i den første e-posten */
export interface RecoveryStatus {
  state: 'WAITING' | 'READY' | 'COMPLETED' | 'STOPPED' | 'EXPIRED'
  link: boolean
  readyAt: string | null
  linkExpiresAt: string | null
}

export interface PasskeyInfo {
  id: string
  label: string
  created: string | null
  lastUsed: string | null
}

interface SessionInfo {
  id: string
  current: boolean
  lastActivity: string
  loginAt: string
  /** Når økten utløper uansett aktivitet */
  expiresAt: string
}

export const authApi = {
  sessions: () => api<SessionInfo[]>('/api/v1/security/sessions'),
  passkeys: () => api<PasskeyInfo[]>('/api/v1/security/passkeys'),
  removePasskey: (id: string) => api<void>(`/api/v1/security/passkeys/${id}/remove`, { method: 'POST' }),
  stepUp: (password: string, code: string) => api<void>('/api/v1/security/step-up', { body: { password, code } }),
  changePassword: (newPassword: string) => api<void>('/api/v1/security/password', { body: { newPassword } }),
  regenerateRecoveryCodes: () => api<{ recoveryCodes: string[] }>('/api/v1/security/recovery-codes', { method: 'POST' }),
  logoutOthers: () => api<{ count: number }>('/api/v1/security/sessions/logout-others', { method: 'POST' }),
  status: () => api<AuthStatus>('/api/v1/auth/status'),
  register: (body: { fullName: string; email: string; password: string }) =>
    api<Next>('/api/v1/auth/register', { body }),
  verifyEmail: (code: string) => api<Next>('/api/v1/auth/verify-email', { body: { code } }),
  resendCode: () => api<void>('/api/v1/auth/verify-email/resend', { method: 'POST' }),
  login: (email: string, password: string) => api<Next>('/api/v1/auth/login', { body: { email, password } }),
  secondFactor: (method: 'TOTP' | 'RECOVERY_CODE', code: string) =>
    api<Next>('/api/v1/auth/login/second-factor', { body: { method, code } }),
  unlock: (password: string) => api<Next>('/api/v1/auth/unlock', { body: { password } }),
  logout: () => api<void>('/api/v1/auth/logout', { method: 'POST' }),
  requestRecovery: (email: string) => api<void>('/api/v1/auth/recovery/request', { body: { email } }),
  recoveryStatus: (token: string) => api<RecoveryStatus>('/api/v1/auth/recovery/status', { body: { token } }),
  stopRecovery: (token: string) => api<void>('/api/v1/auth/recovery/stop', { body: { token } }),
  redeemRecovery: (token: string, code: string) => api<void>('/api/v1/auth/recovery/redeem', { body: { token, code } }),
  recoveryPassword: (password: string) => api<void>('/api/v1/auth/recovery/setup/password', { body: { password } }),
  startRecoveryTotp: () => api<{ secret: string; otpauthUri: string }>('/api/v1/auth/recovery/setup/totp', { method: 'POST' }),
  confirmRecoveryTotp: (code: string) => api<SetupResult>('/api/v1/auth/recovery/setup/totp/confirm', { body: { code } }),
  finishRecovery: () => api<SetupResult>('/api/v1/auth/recovery/setup/finish', { method: 'POST' }),
  startTotp: () => api<{ secret: string; otpauthUri: string }>('/api/v1/security/totp/setup', { method: 'POST' }),
  confirmTotp: (code: string) => api<SetupResult>('/api/v1/security/totp/confirm', { body: { code } }),
  completeSetupWithPasskey: () => api<SetupResult>('/api/v1/security/setup/complete', { method: 'POST' }),
}
