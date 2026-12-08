import { Link } from 'react-router'
import { ApiError } from '../api/client'
import { buttonClass, cx } from '../app/components/ui'

/**
 * Systemsidene fra designet: fant ikke siden, noe gikk galt og midlertidig utilgjengelig.
 * Alle har en vei videre. Ved serverfeil vises feilkoden som også står i loggen.
 */
export function SystemNotice({ error, retry, busy = false, inline = false, maintenance = false }: {
  error?: Error
  maintenance?: boolean
  retry?: () => void
  busy?: boolean
  inline?: boolean
}) {
  const unavailable = error instanceof ApiError && error.status === 503
  const errorCode = error instanceof ApiError && error.status >= 500 ? error.errorId ?? error.code : undefined
  const notFound = error instanceof ApiError && error.status === 404
  const kind = maintenance || (error instanceof ApiError && error.code === 'MAINTENANCE') ? 'maintenance'
    : unavailable ? 'unavailable' : error && !notFound ? 'error' : 'missing'
  const content = {
    missing: { icon: '?', iconCls: 'bg-subtle text-body', title: 'Fant ikke siden', text: (notFound ? error.message + ' ' : '') + 'Lenken kan være gammel, eller siden er flyttet. Sjekk adressen eller gå tilbake til oversikten.' },
    error: { icon: '!', iconCls: 'bg-negative-tint text-negative-text', title: 'Noe gikk galt', text: error?.message || 'Vi fikk ikke lagret eller hentet det du ba om. Ingenting er sendt eller bokført to ganger. Prøv igjen om litt.' },
    maintenance: { icon: '↻', iconCls: 'bg-brand-tint text-brand', title: 'Vedlikehold pågår', text: 'Vi oppdaterer systemet. Ingen data går tapt, og du kommer inn igjen så snart vi er ferdige.' },
    unavailable: { icon: '↻', iconCls: 'bg-brand-tint text-brand', title: 'Midlertidig utilgjengelig', text: 'Vi oppdaterer eller har en kort stans. Ingen data går tapt. Prøv igjen om litt.' },
  }[kind]

  return (
    <div className={cx('relative box-border flex items-center justify-center p-8 text-ink', inline ? 'min-h-[60vh]' : 'min-h-dvh bg-canvas')}>
      <div className="flex w-full max-w-[400px] flex-col items-center gap-3.5 text-center">
        <div aria-hidden="true" className={cx('flex size-16 items-center justify-center rounded-[18px] text-[26px] font-bold', content.iconCls)}>{content.icon}</div>
        <h1 className="m-0 text-2xl font-bold tracking-[-0.01em]">{content.title}</h1>
        <p className="m-0 text-[15px] leading-normal text-muted">{content.text}</p>
        <div className="mt-1.5 flex flex-wrap justify-center gap-2">
          {retry && !notFound && (
            <button type="button" className={buttonClass('primary', 'md', 'px-[18px]')} disabled={busy} onClick={retry}>
              Prøv igjen
            </button>
          )}
          <Link to="/" className={buttonClass(retry && !notFound ? 'secondary' : 'primary', 'md', 'px-[18px]')}>Til oversikten</Link>
          {kind === 'missing' && (
            <button type="button" className={buttonClass('secondary')} onClick={() => history.back()}>Gå tilbake</button>
          )}
        </div>
      </div>
      {errorCode && (
        <span className="absolute bottom-4 left-5 text-xs text-faint">Feilkode: {errorCode} · oppgi denne hvis du tar kontakt</span>
      )}
    </div>
  )
}
