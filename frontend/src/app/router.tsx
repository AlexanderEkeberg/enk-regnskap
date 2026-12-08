import type { AnchorHTMLAttributes, ReactNode } from 'react'
import { Link as RouterLink } from 'react-router'

/**
 * Sidene er skrevet med side-id-er fra designet (f.eks. «ny-faktura»).
 * Her oversettes de til ekte adresser i appen.
 */
export const routes: Record<string, string> = {
  oversikt: '/',
  fakturaer: '/fakturaer',
  'ny-faktura': '/fakturaer/ny',
  faktura: '/fakturaer/2026-014',
  'faste-fakturaer': '/faste-fakturaer',
  kunder: '/kunder',
  leverandorer: '/leverandorer',
  tjenester: '/tjenester',
  frister: '/frister',
  timer: '/timer',
  bilag: '/bilag',
  kjoring: '/kjoring',
  regnskap: '/regnskap',
  mva: '/regnskap?fane=mva',
  arsoppgjor: '/arsoppgjor',
  innstillinger: '/innstillinger',
  aktivitet: '/aktivitet',
  login: '/logg-inn',
  registrering: '/opprett-konto',
  gjenoppretting: '/kom-inn-igjen',
}

export const pageHref = (id: string) => routes[id] ?? '/'

type LinkProps = AnchorHTMLAttributes<HTMLAnchorElement> & { to: string; children: ReactNode }

/** Lenke til en annen side i appen, med side-id fra designet */
export function Link({ to, children, ...rest }: LinkProps) {
  return (
    <RouterLink to={pageHref(to)} {...rest}>
      {children}
    </RouterLink>
  )
}
