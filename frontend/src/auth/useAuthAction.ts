import { useRef, useState } from 'react'
import { ApiError } from '../api/client'

export function useAuthAction() {
  const active = useRef(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function run(action: () => Promise<void>) {
    if (active.current) return
    active.current = true
    setBusy(true)
    setError('')
    try {
      await action()
    } catch (error) {
      setError(error instanceof ApiError
        ? error.errorId ? `${error.message} Feilkode: ${error.errorId}` : error.message
        : 'Noe gikk galt. Prøv igjen om litt.')
    } finally {
      active.current = false
      setBusy(false)
    }
  }

  return { busy, error, run }
}
