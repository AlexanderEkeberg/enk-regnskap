import { useEffect, useRef, useState } from 'react'
import { ApiError } from '../api/client'
import { formatKr, type RegistryEntry } from '../api/business'
import type { Lookup } from './components/Register'

/* Felles for Kunder og Leverandører */

/** Beløp fra serveren som hele øre, så summer blir nøyaktige */
export const ore = (value: string | number | null) => Math.round(Number(value ?? 0) * 100)
/** «kr 12 500» med harde mellomrom, så beløpet aldri deles over to linjer */
export const kr = (amount: number) => formatKr(amount / 100).replace(/\s/g, ' ')

export const today = () => new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })
export const thisYear = () => today().slice(0, 4)

/** «17. november», med årstall når det ikke er i år */
export const longDate = (iso: string) => new Intl.DateTimeFormat('nb-NO', {
  day: 'numeric', month: 'long', year: iso.startsWith(thisYear()) ? undefined : 'numeric', timeZone: 'UTC',
}).format(new Date(`${iso.slice(0, 10)}T12:00:00Z`))

export const addressLine = (c: { addressLine: string | null; postalCode: string | null; city: string | null }) =>
  [c.addressLine, [c.postalCode, c.city].filter(Boolean).join(' ')].filter(Boolean).join(', ')

export const squash = (s: string) => s.toLocaleLowerCase('nb-NO').replace(/\s/g, '')

/** Mellomrom settes inn mens man skriver: «964 948 798» */
export const typeOrg = (value: string) => value.replace(/\D/g, '').slice(0, 9).replace(/(\d{3})(?=\d)/g, '$1 ')

/** Slår opp i Enhetsregisteret når alle ni sifrene er skrevet inn. Et gammelt svar brukes aldri på et nytt nummer. */
export function useRegistryLookup(lookup: (org: string) => Promise<RegistryEntry>, onFound: (entry: RegistryEntry) => void, onMissing?: () => void) {
  const [state, setState] = useState<Lookup>('ingen')
  const request = useRef(0)
  useEffect(() => () => { request.current = -1 }, [])
  const reset = () => { request.current++; setState('ingen') }
  const run = (org: string) => {
    const digits = org.replace(/\D/g, '')
    const id = ++request.current
    if (digits.length < 9) return setState('ingen')
    setState('henter')
    lookup(digits).then((entry) => {
      if (id !== request.current) return
      setState('funnet')
      onFound(entry)
    }, (error: unknown) => {
      if (id !== request.current) return
      const missing = error instanceof ApiError && (error.status === 404 || error.status === 400)
      setState(missing ? 'ikke-funnet' : 'nede')
      if (missing) onMissing?.()
    })
  }
  return { state, run, reset }
}
