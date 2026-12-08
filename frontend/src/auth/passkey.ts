import { browserSupportsWebAuthn, startAuthentication, startRegistration } from '@simplewebauthn/browser'
import type {
  PublicKeyCredentialCreationOptionsJSON,
  PublicKeyCredentialRequestOptionsJSON,
} from '@simplewebauthn/browser'
import { api, ApiError } from '../api/client'

/**
 * Passkey mot Spring Securitys WebAuthn-endepunkter. Formatet på det som sendes, følger
 * Spring Securitys egen JavaScript (spring-security-webauthn.js) felt for felt.
 */
export const passkeysSupported = () => browserSupportsWebAuthn()

export async function loginWithPasskey(): Promise<void> {
  const options = await api<PublicKeyCredentialRequestOptionsJSON>('/webauthn/authenticate/options', { method: 'POST' })
  const credential = await runCeremony(() => startAuthentication({ optionsJSON: options }))
  await api('/login/webauthn', {
    body: {
      id: credential.id,
      rawId: credential.rawId,
      response: {
        authenticatorData: credential.response.authenticatorData,
        clientDataJSON: credential.response.clientDataJSON,
        signature: credential.response.signature,
        userHandle: credential.response.userHandle,
      },
      credType: credential.type,
      clientExtensionResults: credential.clientExtensionResults,
      authenticatorAttachment: credential.authenticatorAttachment,
    },
  })
}

export async function registerPasskey(label = defaultLabel()): Promise<void> {
  const options = await api<PublicKeyCredentialCreationOptionsJSON>('/webauthn/register/options', { method: 'POST' })
  const credential = await runCeremony(() => startRegistration({ optionsJSON: options }))
  await api('/webauthn/register', {
    body: {
      publicKey: {
        credential: {
          id: credential.id,
          rawId: credential.rawId,
          response: {
            attestationObject: credential.response.attestationObject,
            clientDataJSON: credential.response.clientDataJSON,
            transports: credential.response.transports ?? [],
          },
          type: credential.type,
          clientExtensionResults: credential.clientExtensionResults,
          authenticatorAttachment: credential.authenticatorAttachment,
        },
        label,
      },
    },
  })
}

/** Gjør nettleserens feil om til norske meldinger. Avbrutt av brukeren er ikke en feil som trenger forklaring. */
async function runCeremony<T>(ceremony: () => Promise<T>): Promise<T> {
  try {
    return await ceremony()
  } catch (e) {
    const name = e instanceof Error ? e.name : ''
    if (name === 'NotAllowedError' || name === 'AbortError') {
      throw new ApiError(0, 'PASSKEY_CANCELLED', 'Avbrutt. Prøv igjen når du er klar.')
    }
    if (name === 'InvalidStateError') {
      throw new ApiError(0, 'PASSKEY_EXISTS', 'Denne enheten har allerede en passkey for kontoen din.')
    }
    throw new ApiError(0, 'PASSKEY_FAILED', 'Passkey virket ikke i denne nettleseren. Bruk passord og kode i stedet.')
  }
}

function defaultLabel(): string {
  const ua = navigator.userAgent
  const device = /iPad/.test(ua) ? 'iPad' : /iPhone/.test(ua) ? 'iPhone' : /Mac/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : 'Enhet'
  return `${device} – ${new Date().toLocaleDateString('nb-NO')}`
}
