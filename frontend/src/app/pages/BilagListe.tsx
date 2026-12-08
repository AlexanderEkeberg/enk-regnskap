import { useEffect, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link as RouterLink, useNavigate, useSearchParams } from 'react-router'
import { formatDate } from '../../api/accounting'
import { formatKr } from '../../api/business'
import { vouchersApi, type RejectReason, type VoucherSummary } from '../../api/vouchers'
import { AppShell } from '../components/AppShell'
import { AccountCheck, AccountWarning } from '../leverandorer/AccountWarning'
import { usePaymentInfo } from '../leverandorer/paymentInfo'
import { Icon, type IconName } from '../components/Icon'
import { Button, Chip, Field, Notice, PillTabs, buttonClass, cx, inputClass, type Tone } from '../components/ui'
import { foreignText } from '../valuta'

const voucherKey = ['vouchers']
const MAX_BYTES = 10 * 1024 * 1024
const today = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date())

type TabId = 'gjennomgang' | 'ubetalt' | 'betalt' | 'avvist' | 'andre' | 'alle'
const tabFilter: Record<TabId, (v: VoucherSummary) => boolean> = {
  gjennomgang: (v) => v.status === 'DRAFT',
  ubetalt: (v) => v.status === 'POSTED',
  betalt: (v) => v.status === 'PAID',
  avvist: (v) => v.status === 'REJECTED',
  andre: (v) => v.status === 'OTHER',
  alle: (v) => v.status !== 'OTHER',
}

const isOpen = (v: VoucherSummary) => v.status === 'DRAFT'
const isBooked = (v: VoucherSummary) => v.status === 'POSTED' || v.status === 'PAID' || v.status === 'REVERSED'
const needsYou = (v: VoucherSummary) => v.notInvoice || v.duplicate || v.kind === 'UNSURE' || v.kind === 'REMINDER' || v.kind === 'CREDIT_NOTE'
/** Her er «Avvis» det vanligste valget. Usikre vedlegg og kreditnotaer skal brukeren se på først. */
const rejectFirst = (v: VoucherSummary) => v.notInvoice || v.duplicate

const rejectReasons: Record<RejectReason, string> = {
  NOT_INVOICE: 'Ikke en faktura',
  DUPLICATE: 'Duplikat',
  PRIVATE: 'Privat kjøp',
  OTHER: 'Annet',
}

function statusMeta(v: VoucherSummary): { label: string; tone: Tone } {
  switch (v.status) {
    case 'DRAFT':
      return needsYou(v) ? { label: 'Sjekk dette', tone: 'amber' } : { label: 'Til gjennomgang', tone: 'blue' }
    case 'POSTED':
      return { label: 'Bokført', tone: 'gray' }
    case 'PAID':
      return { label: 'Betalt', tone: 'green' }
    case 'REVERSED':
      return { label: 'Korrigert', tone: 'gray' }
    case 'REJECTED':
      return { label: 'Avvist', tone: 'gray' }
    case 'OTHER':
      return { label: 'Ikke faktura', tone: 'gray' }
  }
}

/** «i dag 09:14», «i går» eller dato, i norsk tid */
function received(at: string) {
  const day = (d: Date) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(d)
  const date = new Date(at)
  const yesterday = new Date(Date.now() - 86_400_000)
  if (day(date) === today()) {
    return `i dag ${new Intl.DateTimeFormat('nb-NO', { timeZone: 'Europe/Oslo', hour: '2-digit', minute: '2-digit' }).format(date)}`
  }
  if (day(date) === day(yesterday)) return 'i går'
  return formatDate(day(date))
}

/** Det brukeren har lagret, ellers det som ble lest av */
const nameOf = (v: VoucherSummary) => v.supplierName ?? v.read?.supplierName ?? null
const supplierOf = (v: VoucherSummary) => nameOf(v) ?? (v.status === 'OTHER' ? v.filename : 'Ukjent leverandør')
const numberOf = (v: VoucherSummary) => v.invoiceNumber ?? v.read?.invoiceNumber ?? null
const dateOf = (v: VoucherSummary) => v.invoiceDate ?? v.read?.invoiceDate ?? null
const dueOf = (v: VoucherSummary) => v.dueDate ?? v.read?.dueDate ?? null
const totalOf = (v: VoucherSummary) => v.grossTotal ?? v.read?.grossTotal ?? null
const amountOf = (v: VoucherSummary) => { const total = totalOf(v); 
  if (total !== null) return formatKr(total)
  const currency = v.currency ?? v.read?.currency
  const foreign = v.foreignTotal ?? v.read?.foreignTotal
  return currency && foreign ? foreignText(foreign, currency) : ''
}
const dayOf = (at: string) => formatDate(new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date(at)))
const sourceText = (v: VoucherSummary) => (v.source === 'EMAIL' ? `E-post${v.receivedFrom ? ` fra ${v.receivedFrom}` : ''}` : 'Lastet opp')

/* ---------- Små byggeklosser ---------- */

function IconButton({ label, icon, onClick, tone }: { label: string; icon: IconName; onClick: () => void; tone?: 'danger' }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      onClick={onClick}
      className={cx(
        'flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-[9px] border border-line-strong bg-white',
        tone === 'danger' ? 'text-negative-text hover:bg-negative-wash' : 'text-body hover:bg-canvas',
      )}
    >
      <Icon name={icon} size={16} />
    </button>
  )
}

/** Miniatyr av første side. PDF-en tegnes som bilde på serveren, så leverandørens fil aldri kjøres i appen. */
function Thumb({ v, className }: { v: VoucherSummary; className?: string }) {
  const [failed, setFailed] = useState(false)
  const base = cx('relative flex shrink-0 items-center justify-center overflow-hidden rounded-md bg-white ring-1 ring-line', className)
  const src = v.contentType === 'application/pdf' ? vouchersApi.previewPageUrl(v.id, 1, true)
    : v.contentType.startsWith('image/') ? vouchersApi.fileUrl(v.id) : null
  if (!src || failed) {
    return (
      <span aria-hidden="true" className={cx(base, 'bg-canvas text-muted')}>
        <Icon name={v.contentType === 'application/xml' ? 'faktura' : 'bilag'} size={18} />
      </span>
    )
  }
  return (
    <span aria-hidden="true" className={base}>
      <img src={src} alt="" loading="lazy" onError={() => setFailed(true)} className="size-full object-cover object-top" />
    </span>
  )
}

function SourceLine({ v }: { v: VoucherSummary }) {
  return (
    <span className="flex min-w-0 items-center gap-1.5 text-xs text-muted">
      <Icon name={v.source === 'EMAIL' ? 'epost' : 'lastOpp'} size={13} className="shrink-0" />
      <span className="truncate">
        {sourceText(v)} · {received(v.receivedAt)}
      </span>
    </span>
  )
}

function FlagChips({ v }: { v: VoucherSummary }) {
  if (!isOpen(v)) return null
  const out: ReactNode[] = []
  if (v.notInvoice) out.push(<Chip key="ikke" tone="red">Trolig ikke en faktura</Chip>)
  if (v.kind === 'REMINDER') out.push(<Chip key="purring" tone="amber">Purring</Chip>)
  else if (v.duplicate) out.push(<Chip key="dup" tone="amber">Mulig duplikat</Chip>)
  if (v.kind === 'CREDIT_NOTE') out.push(<Chip key="kredit" tone="amber">Kreditnota</Chip>)
  return out.length ? <span className="flex flex-wrap gap-1.5">{out}</span> : null
}

function Warn({ tone, title, children }: { tone: 'amber' | 'red'; title: string; children: ReactNode }) {
  return (
    <div className={cx('flex gap-2.5 rounded-xl p-3 text-[13px] leading-normal', tone === 'red' ? 'bg-negative-wash text-body ring-1 ring-negative-line' : 'bg-warn-soft text-body ring-1 ring-warn-line')}>
      <Icon name="varsel" size={16} className={cx('mt-px shrink-0', tone === 'red' ? 'text-negative-text' : 'text-warn-text')} />
      <span className="flex flex-col gap-0.5">
        <b className="text-ink">{title}</b>
        {children}
      </span>
    </div>
  )
}

/* ---------- Forhåndsvisning ---------- */

function Original({ v }: { v: VoucherSummary }) {
  const pdf = v.contentType === 'application/pdf'
  const image = v.contentType.startsWith('image/')
  const xml = v.contentType === 'application/xml'
  const preview = useQuery({ queryKey: ['voucher-preview', v.id], queryFn: () => vouchersApi.preview(v.id), enabled: pdf, staleTime: Infinity })
  const pages = preview.data?.pages ?? 0
  const [zoom, setZoom] = useState(100)
  const [page, setPage] = useState(1)
  const [failed, setFailed] = useState(false)
  const pagesRef = useRef<HTMLDivElement>(null)
  const url = vouchersApi.fileUrl(v.id)

  const goPage = (n: number) => {
    setPage(n)
    pagesRef.current?.querySelector(`[data-page="${n}"]`)?.scrollIntoView({ block: 'start', behavior: 'smooth' })
  }
  const openLink = (
    <a href={url} target="_blank" rel="noopener noreferrer" className="ml-auto inline-flex items-center gap-1 px-2 text-[13px] font-semibold">
      {xml ? 'Last ned original' : 'Åpne i ny fane'}
      <Icon name={xml ? 'lastNed' : 'ekstern'} size={13} strokeWidth={2} />
    </a>
  )
  const showPages = pdf && pages > 0 && !failed

  return (
    <>
      {(showPages || image) && (
        <div className="flex flex-wrap items-center gap-2 rounded-xl bg-canvas p-1.5">
          {showPages && (
            <span className="flex items-center gap-1">
              <IconButton label="Forrige side" icon="venstre" onClick={() => goPage(Math.max(1, page - 1))} />
              <span className="tnum min-w-[84px] text-center text-[13px]" aria-live="polite">
                Side {page} av {pages}
              </span>
              <IconButton label="Neste side" icon="hoyre" onClick={() => goPage(Math.min(pages, page + 1))} />
            </span>
          )}
          <span className="flex items-center gap-1">
            <IconButton label="Zoom ut" icon="minus" onClick={() => setZoom(Math.max(100, zoom - 50))} />
            <span className="tnum min-w-[48px] text-center text-[13px]">{zoom} %</span>
            <IconButton label="Zoom inn" icon="pluss" onClick={() => setZoom(Math.min(300, zoom + 50))} />
          </span>
          {openLink}
        </div>
      )}

      {showPages || image ? (
        <div ref={pagesRef} tabIndex={0} aria-label="Originalen" className={cx('overflow-auto rounded-xl bg-subtle p-4', isBooked(v) ? 'max-h-[min(620px,32dvh)]' : 'max-h-[min(620px,52dvh)]')}>
          <div className="flex flex-col items-center gap-4" style={{ width: zoom > 100 ? `${zoom}%` : undefined }}>
            {image ? (
              <img src={url} alt="Opplastet bilag" className="h-auto w-full max-w-none rounded bg-white shadow-[0_1px_3px_rgba(0,0,0,.12)]" />
            ) : (
              Array.from({ length: pages }, (_, i) => (
                <img
                  key={i}
                  data-page={i + 1}
                  src={vouchersApi.previewPageUrl(v.id, i + 1)}
                  alt={`Side ${i + 1} av ${pages}`}
                  loading={i === 0 ? 'eager' : 'lazy'}
                  onError={() => i === 0 && setFailed(true)}
                  className="h-auto w-full max-w-none rounded bg-white shadow-[0_1px_3px_rgba(0,0,0,.12)]"
                />
              ))
            )}
          </div>
        </div>
      ) : pdf && preview.isPending ? (
        <div className="flex items-center justify-center rounded-xl bg-canvas text-sm text-muted" style={{ aspectRatio: '210 / 240' }}>
          Henter forhåndsvisning …
        </div>
      ) : (
        <div className="flex flex-col items-center gap-3 rounded-xl bg-canvas px-6 py-10 text-center">
          <span className="flex size-12 items-center justify-center rounded-full bg-white text-muted ring-1 ring-line">
            <Icon name={xml ? 'faktura' : 'nokkel'} size={22} />
          </span>
          <b className="text-[15px]">{xml ? 'EHF-faktura' : 'Kan ikke vises her'}</b>
          <span className="max-w-[340px] text-[13px] text-body">
            {xml
              ? 'Feltene leses rett fra EHF-filen når du går gjennom bilaget.'
              : 'PDF-en er passordbeskyttet, skadet eller for stor til forhåndsvisning. Åpne den i en ny fane.'}
          </span>
          <a href={url} target="_blank" rel="noopener noreferrer" className={buttonClass('secondary', 'sm')}>
            <Icon name={xml ? 'lastNed' : 'ekstern'} size={15} />
            {xml ? 'Last ned original' : 'Åpne i ny fane'}
          </a>
        </div>
      )}
      {v.status !== 'OTHER' && <span className="-mt-2 text-xs text-muted">Originalen lagres som den kom inn og endres aldri.</span>}
    </>
  )
}

function Facts({ v }: { v: VoucherSummary }) {
  const payment = usePaymentInfo(v)
  const rows: Array<[string, ReactNode]> = []
  const [number, date, due] = [numberOf(v), dateOf(v), dueOf(v)]
  if (number) rows.push(['Fakturanummer', number])
  if (date) rows.push(['Bilagsdato', formatDate(date)])
  if (due) rows.push(['Forfall', formatDate(due)])
  if (amountOf(v)) rows.push(['Totalbeløp', <b key="a" className="tnum">{amountOf(v)}</b>])
  if (payment.account) rows.push(['Kontonummer', <span key="n" className="tnum">{payment.account}</span>])
  if (payment.kid) rows.push(['KID', <span key="i" className="tnum">{payment.kid}</span>])
  rows.push(['Kilde', <span key="k" className="block truncate" title={sourceText(v)}>{sourceText(v)}</span>])
  rows.push(['Mottatt', received(v.receivedAt)])
  if (v.postingNumber) rows.push(['Bokført som', `Bilag ${v.postingNumber}`])
  if (v.paidDate) rows.push(['Betalt', formatDate(v.paidDate)])
  if (v.deletesAt) rows.push(['Slettes', dayOf(v.deletesAt)])
  if (v.rejectedAt) rows.push(['Avvist', `${received(v.rejectedAt)}${v.rejectReason ? ` · ${rejectReasons[v.rejectReason]}` : ''}`])

  return (
    <div className="flex flex-col gap-3">
      {isOpen(v) && v.notInvoice && (
        <Warn tone="red" title="Ser ikke ut som en faktura">
          Vi fant verken ordet faktura, kvittering eller et beløp å betale. Datablad, vilkår og logoer fra e-posten havner ofte her.
        </Warn>
      )}
      {isOpen(v) && v.kind === 'UNSURE' && (
        <Warn tone="amber" title="Vi er ikke sikre på hva dette er">
          Se på originalen. Er det en faktura eller kvittering, går du gjennom den. Hvis ikke, avviser du den.
        </Warn>
      )}
      {isOpen(v) && v.kind === 'CREDIT_NOTE' && (
        <Warn tone="amber" title="Dette er en kreditnota">
          Du får penger tilbake eller trekk på en faktura. Den kan ikke bokføres som et kjøp, så la den ligge her foreløpig.
        </Warn>
      )}
      {isOpen(v) && v.kind === 'REMINDER' && (
        <Warn tone="amber" title="Dette er en purring">
          {v.originalId
            ? <span>Fakturaen den gjelder, finnes allerede. <RouterLink to={`/bilag/${v.originalId}`}>Se fakturaen</RouterLink>. Bokfør bare et eventuelt gebyr.</span>
            : 'Vi fant ikke fakturaen den gjelder. Sjekk at den ikke er bokført fra før.'}
        </Warn>
      )}
      {isOpen(v) && v.duplicate && v.kind !== 'REMINDER' && (
        <Warn tone="amber" title="Ser ut som et duplikat">
          Samme fil, eller samme leverandør og fakturanummer, finnes allerede. Avvis det ene, så bokføres det ikke to ganger.
          {v.originalId && <RouterLink to={`/bilag/${v.originalId}`}>Se det andre bilaget</RouterLink>}
        </Warn>
      )}
      {payment.error && <Notice tone="red">{payment.error.message}</Notice>}
      <AccountWarning invoice={payment.invoice} saved={payment.saved} />
      <dl className="m-0 grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2 text-[13px]">
        {rows.map(([k, val]) => (
          <div key={k} className="contents">
            <dt className="text-muted">{k}</dt>
            <dd className="m-0 min-w-0 text-right break-words">{val}</dd>
          </div>
        ))}
      </dl>
    </div>
  )
}

function PayForm({ v, onDone }: { v: VoucherSummary; onDone: () => void }) {
  const client = useQueryClient()
  const [checked, setChecked] = useState(false)
  const { otherAccount } = usePaymentInfo(v)
  const pay = useMutation({
    mutationFn: (date: string) => vouchersApi.pay(v.id, date, checked),
    onSuccess: (result) => {
      client.setQueryData([...voucherKey, v.id], result)
      void client.invalidateQueries({ queryKey: voucherKey, exact: true })
      void client.invalidateQueries({ queryKey: ['accounting'] })
      onDone()
    },
  })
  return (
    <form
      className="flex flex-col gap-3"
      onSubmit={(e) => {
        e.preventDefault()
        if (!pay.isPending) pay.mutate(String(new FormData(e.currentTarget).get('date') ?? ''))
      }}
    >
      {otherAccount && <AccountCheck checked={checked} onChange={setChecked} />}
      <Field label="Betalingsdato" name="date" type="date" required min={v.invoiceDate ?? undefined} max={today()} defaultValue={today()} />
      {pay.error && <Notice tone="red">{pay.error.message}</Notice>}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" variant="success" disabled={pay.isPending || (otherAccount && !checked)}>
          Bokfør betaling
        </Button>
        <Button variant="secondary" disabled={pay.isPending} onClick={onDone}>
          Avbryt
        </Button>
      </div>
    </form>
  )
}

function Preview({ v, onClose, onReject, onRestore }: { v: VoucherSummary; onClose: () => void; onReject: () => void; onRestore: () => void }) {
  const [paying, setPaying] = useState(false)
  const meta = statusMeta(v)
  const review = `/bilag/${v.id}`
  return (
    <div className="flex flex-col gap-4">
      <div className="flex items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-1">
          <span className="flex flex-wrap items-center gap-2">
            <h2 className={cx('m-0 text-lg font-bold break-words', !nameOf(v) && 'text-muted')}>{supplierOf(v)}</h2>
            <Chip tone={meta.tone}>{meta.label}</Chip>
          </span>
          <span className="truncate text-xs text-muted" title={v.filename}>{v.filename}</span>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label="Lukk forhåndsvisningen"
          className="flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-lg text-muted hover:bg-canvas hover:text-ink xl:hidden"
        >
          <Icon name="lukk" size={18} />
        </button>
      </div>

      <Original key={v.id} v={v} />
      <Facts v={v} />

      {isOpen(v) && (
        <div className="flex flex-wrap gap-2 border-t border-subtle pt-4">
          {rejectFirst(v) ? (
            <>
              <Button variant="danger" onClick={onReject}>
                <Icon name="soppel" size={16} />
                Avvis
              </Button>
              <RouterLink to={review} className={buttonClass('secondary')}>
                Det er et bilag – gå gjennom
              </RouterLink>
            </>
          ) : (
            <>
              <RouterLink to={review} className={buttonClass('primary')}>
                Gå gjennom
                <Icon name="hoyre" size={16} strokeWidth={2.2} />
              </RouterLink>
              <Button variant="dangerOutline" onClick={onReject}>
                <Icon name="soppel" size={16} />
                Avvis
              </Button>
            </>
          )}
        </div>
      )}

      {isBooked(v) && (
        <div className="flex flex-col gap-3 border-t border-subtle pt-4">
          {paying ? (
            <PayForm key={v.id} v={v} onDone={() => setPaying(false)} />
          ) : (
            <div className="flex flex-wrap gap-2">
              {v.status === 'POSTED' && (
                <Button variant="success" onClick={() => setPaying(true)}>
                  <Icon name="hake" size={16} strokeWidth={2.4} />
                  Marker som betalt
                </Button>
              )}
              {v.status !== 'REVERSED' && (
                <RouterLink to={review} className={buttonClass('secondary')}>
                  Korriger bilag
                </RouterLink>
              )}
              <RouterLink to="/regnskap?fane=hb" className={buttonClass('secondary')}>
                Åpne hovedbok
              </RouterLink>
            </div>
          )}
          <span className="flex gap-2 text-xs leading-normal text-muted">
            <Icon name="skjold" size={14} className="mt-px shrink-0" />
            Bokførte bilag kan ikke slettes eller endres. Er noe feil, bruker du «Korriger bilag». Da lages en motpostering, og begge bilagene blir liggende.
          </span>
        </div>
      )}

      {v.status === 'OTHER' && (
        <div className="flex flex-col gap-3 border-t border-subtle pt-4">
          <Button variant="secondary" className="self-start" onClick={onRestore}>
            Flytt til gjennomgang
          </Button>
          <span className="text-xs text-muted">Er dette en faktura eller kvittering, flytter du den. Hvis ikke, trenger du ikke gjøre noe.</span>
        </div>
      )}

      {v.status === 'REJECTED' && (
        <div className="flex flex-wrap items-center gap-3 border-t border-subtle pt-4">
          <Button variant="secondary" onClick={onRestore}>
            Hent tilbake til gjennomgang
          </Button>
          <span className="text-xs text-muted">Avvist – aldri bokført.</span>
        </div>
      )}
    </div>
  )
}

/* ---------- Rad i listen ---------- */

function VoucherRow({ v, selected, checked, onSelect, onCheck, onReject }: {
  v: VoucherSummary
  selected: boolean
  checked: boolean
  onSelect: () => void
  onCheck: (c: boolean) => void
  onReject: () => void
}) {
  const open = isOpen(v)
  const meta = statusMeta(v)
  return (
    <li
      className={cx(
        'group flex items-center gap-3 border-t border-subtle px-3 py-3 first:border-t-0 lg:px-4',
        selected ? 'bg-brand-wash shadow-[inset_3px_0_0_var(--color-brand)]' : checked ? 'bg-canvas' : 'bg-white hover:bg-canvas',
      )}
    >
      <span className="flex w-5 shrink-0 justify-center">
        {open ? (
          <input
            type="checkbox"
            checked={checked}
            onChange={(e) => onCheck(e.target.checked)}
            aria-label={`Velg ${supplierOf(v)}, ${v.filename}`}
            className="m-0 size-[18px] cursor-pointer accent-brand"
          />
        ) : isBooked(v) ? (
          <span title="Bokført – kan ikke slettes" className="text-faint">
            <Icon name="las" size={14} />
          </span>
        ) : null}
      </span>

      <button
        type="button"
        data-voucher={v.id}
        onClick={onSelect}
        aria-current={selected ? 'true' : undefined}
        className="flex min-w-0 flex-1 cursor-pointer items-center gap-3 bg-transparent text-left"
      >
        <Thumb v={v} className="h-[60px] w-[44px]" />
        <span className="flex min-w-0 flex-1 flex-col gap-1">
          <span className="flex min-w-0 items-baseline justify-between gap-3">
            <b className={cx('truncate text-sm', !nameOf(v) && 'text-muted')}>{supplierOf(v)}</b>
            <span className="tnum shrink-0 text-sm font-semibold">{amountOf(v)}</span>
          </span>
          <span className="flex min-w-0 items-center justify-between gap-3 text-xs text-body">
            <span className="truncate">
              {v.deletesAt ? `Slettes ${dayOf(v.deletesAt)}` : numberOf(v) ? `Faktura ${numberOf(v)}` : v.filename}
              {v.status === 'DRAFT' && dueOf(v) ? ` · forfall ${formatDate(dueOf(v)!)}` : dateOf(v) && ` · ${formatDate(dateOf(v)!)}`}
            </span>
            <Chip tone={meta.tone} className="shrink-0 !py-px">
              {meta.label}
            </Chip>
          </span>
          <SourceLine v={v} />
          <FlagChips v={v} />
        </span>
      </button>

      {open && (
        <span className="flex shrink-0 items-center gap-1.5">
          <RouterLink to={`/bilag/${v.id}`} className={buttonClass('secondary', 'sm', 'max-lg:hidden')}>
            Gå gjennom
          </RouterLink>
          <IconButton label={`Avvis ${v.filename}`} icon="soppel" tone="danger" onClick={onReject} />
        </span>
      )}
    </li>
  )
}

/* ---------- Dialog og angre ---------- */

function ConfirmReject({ items, pending, error, onCancel, onConfirm }: {
  items: VoucherSummary[]
  pending: boolean
  error?: string
  onCancel: () => void
  onConfirm: (reason: RejectReason) => void
}) {
  const first = useRef<HTMLButtonElement>(null)
  const [reason, setReason] = useState<RejectReason>(
    items.every((v) => v.notInvoice) ? 'NOT_INVOICE' : items.every((v) => v.duplicate) ? 'DUPLICATE' : 'OTHER',
  )
  useEffect(() => {
    first.current?.focus()
    const onKey = (e: globalThis.KeyboardEvent) => e.key === 'Escape' && onCancel()
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onCancel])
  const n = items.length
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
      <button type="button" aria-label="Avbryt" onClick={onCancel} className="absolute inset-0 cursor-default bg-ink/30" />
      <div role="alertdialog" aria-modal="true" aria-labelledby="avvis-tittel" className="relative flex w-full max-w-[460px] flex-col gap-4 rounded-[20px] bg-white p-6 shadow-xl">
        <h2 id="avvis-tittel" className="m-0 text-lg font-bold">
          {n === 1 ? 'Avvise dette bilaget?' : `Avvise ${n} bilag?`}
        </h2>
        <ul className="m-0 flex max-h-40 list-none flex-col gap-1.5 overflow-auto p-0 text-[13px]">
          {items.map((v) => (
            <li key={v.id} className="flex items-center gap-2 rounded-lg bg-canvas px-2.5 py-1.5">
              <Thumb v={v} className="h-7 w-5" />
              <span className="min-w-0 flex-1 truncate">
                <b>{supplierOf(v)}</b> · {v.filename}
              </span>
            </li>
          ))}
        </ul>
        <label className="flex flex-col gap-1.5 text-sm font-medium">
          Grunn
          <select value={reason} onChange={(e) => setReason(e.target.value as RejectReason)} className={cx(inputClass, 'px-2.5')}>
            {(Object.keys(rejectReasons) as RejectReason[]).map((r) => (
              <option key={r} value={r}>
                {rejectReasons[r]}
              </option>
            ))}
          </select>
        </label>
        <span className="text-[13px] leading-normal text-body">
          {n === 1 ? 'Bilaget' : 'Bilagene'} er ikke bokført, så ingenting i regnskapet endres. Du finner {n === 1 ? 'det' : 'dem'} under «Avvist» og kan hente {n === 1 ? 'det' : 'dem'} tilbake.
        </span>
        {error && <Notice tone="red">{error}</Notice>}
        <div className="flex flex-wrap justify-end gap-2">
          <Button variant="secondary" onClick={onCancel}>
            Avbryt
          </Button>
          <button
            ref={first}
            type="button"
            disabled={pending}
            onClick={() => onConfirm(reason)}
            className="inline-flex min-h-11 cursor-pointer items-center justify-center gap-2 rounded-[10px] bg-negative px-4 text-sm font-semibold text-white hover:bg-negative-text disabled:opacity-60"
          >
            <Icon name="soppel" size={16} />
            {n === 1 ? 'Avvis bilaget' : `Avvis ${n} bilag`}
          </button>
        </div>
      </div>
    </div>
  )
}

function UndoToast({ text, onUndo, onDone }: { text: string; onUndo?: () => void; onDone: () => void }) {
  const [go, setGo] = useState(false)
  const done = useRef(onDone)
  useEffect(() => {
    done.current = onDone
  })
  useEffect(() => {
    const r = requestAnimationFrame(() => setGo(true))
    const t = window.setTimeout(() => done.current(), 8000)
    return () => {
      cancelAnimationFrame(r)
      window.clearTimeout(t)
    }
  }, [])
  return (
    <div role="status" className="fixed bottom-5 left-1/2 z-50 flex w-[min(460px,calc(100vw-32px))] -translate-x-1/2 flex-col overflow-hidden rounded-[14px] bg-ink text-white shadow-xl">
      <div className="flex items-center gap-3 px-4 py-3">
        <Icon name="hake" size={18} strokeWidth={2.4} className="shrink-0 text-positive" />
        <span className="flex-1 text-sm">{text}</span>
        {onUndo && (
          <button type="button" onClick={onUndo} className="min-h-9 cursor-pointer rounded-lg px-3 text-sm font-semibold text-brand-pale hover:bg-white/10">
            Angre
          </button>
        )}
      </div>
      <span className="h-1 bg-white/15">
        <span className="block h-full bg-brand-pale transition-[width] ease-linear" style={{ width: go ? '0%' : '100%', transitionDuration: '8000ms' }} />
      </span>
    </div>
  )
}

/* ---------- Tom side ---------- */

function EmptyState() {
  return (
    <section className="flex flex-col gap-6 rounded-[20px] bg-white p-8">
      <div className="flex flex-col items-center gap-2 text-center">
        <span className="flex size-14 items-center justify-center rounded-2xl bg-brand-soft text-brand">
          <Icon name="bilag" size={28} />
        </span>
        <h2 className="m-0 text-[22px] font-bold">Ingen bilag ennå</h2>
        <span className="max-w-[520px] text-sm text-body">
          Her havner alle kjøp: fakturaer og kvitteringer du laster opp, og vedlegg fra e-posten. Du går gjennom hvert bilag før noe bokføres. Bruk «Last opp bilag» øverst til høyre.
        </span>
      </div>
      <div className="grid gap-3 md:grid-cols-2">
        <RouterLink to="/innstillinger/tilkoblinger" className="flex items-start gap-3 rounded-[14px] bg-canvas p-4 text-ink no-underline ring-1 ring-line hover:ring-brand-ring">
          <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-white text-brand ring-1 ring-line">
            <Icon name="epost" size={20} />
          </span>
          <span className="flex flex-1 flex-col gap-0.5">
            <b className="text-sm">Hent bilag fra e-posten</b>
            <span className="text-[13px] text-muted">Koble til e-posten din under Tilkoblinger, så hentes fakturaer fra leverandørene hit av seg selv.</span>
          </span>
          <Icon name="hoyre" size={16} className="mt-3 text-chevron" />
        </RouterLink>
        <RouterLink to="/leverandorer" className="flex items-start gap-3 rounded-[14px] bg-canvas p-4 text-ink no-underline ring-1 ring-line hover:ring-brand-ring">
          <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-white text-positive ring-1 ring-line">
            <Icon name="kunde" size={20} />
          </span>
          <span className="flex flex-1 flex-col gap-0.5">
            <b className="text-sm">Legg inn leverandørene dine</b>
            <span className="text-[13px] text-muted">Da kjenner vi igjen fakturaene deres og foreslår konto og MVA.</span>
          </span>
          <Icon name="hoyre" size={16} className="mt-3 text-chevron" />
        </RouterLink>
      </div>
    </section>
  )
}

/* ---------- Opplasting ---------- */

function UploadButton({ onUploaded }: { onUploaded: (ids: string[], errors: string[]) => void }) {
  const [busy, setBusy] = useState(false)
  const upload = async (files: File[]) => {
    if (!files.length || busy) return
    setBusy(true)
    const ids: string[] = []
    const errors: string[] = []
    for (const file of files) {
      if (file.size > MAX_BYTES) {
        errors.push(`${file.name}: filen er større enn 10 MB.`)
        continue
      }
      try {
        ids.push((await vouchersApi.upload(file)).voucher.id)
      } catch (e) {
        errors.push(`${file.name}: ${e instanceof Error ? e.message : 'kunne ikke lastes opp.'}`)
      }
    }
    setBusy(false)
    onUploaded(ids, errors)
  }
  return (
    <label
      className={cx(
        'inline-flex min-h-11 cursor-pointer items-center gap-2 rounded-[10px] bg-brand px-4 text-sm font-semibold text-white hover:bg-brand-dark',
        'focus-within:outline-2 focus-within:outline-offset-2 focus-within:outline-brand',
        busy && 'pointer-events-none opacity-70',
      )}
    >
      <Icon name="lastOpp" size={18} strokeWidth={2} />
      {busy ? 'Laster opp …' : 'Last opp bilag'}
      <input
        aria-label="Last opp bilag"
        type="file"
        multiple
        disabled={busy}
        accept="application/pdf,image/jpeg,image/png,application/xml,text/xml,.xml"
        className="sr-only"
        onChange={(e) => {
          const files = Array.from(e.currentTarget.files ?? [])
          e.currentTarget.value = ''
          void upload(files)
        }}
      />
    </label>
  )
}

/* ---------- Siden ---------- */

export default function BilagListe() {
  const client = useQueryClient()
  const navigate = useNavigate()
  const query = useQuery({ queryKey: voucherKey, queryFn: vouchersApi.list })
  const list = useMemo(() => query.data ?? [], [query.data])
  const startTab = useSearchParams()[0].get('fane')
  const [tab, setTab] = useState<TabId>(startTab === 'alle' ? 'alle' : 'gjennomgang')
  const [selId, setSelId] = useState<string | null>(null)
  const [panelOpen, setPanelOpen] = useState(false)
  const [checked, setChecked] = useState<string[]>([])
  const [confirm, setConfirm] = useState<string[] | null>(null)
  const [toast, setToast] = useState<{ text: string; undo?: string[]; key: number } | null>(null)
  const [uploadErrors, setUploadErrors] = useState<string[]>([])
  const listRef = useRef<HTMLUListElement>(null)

  const refresh = (rows: VoucherSummary[]) => {
    client.setQueryData<VoucherSummary[]>(voucherKey, (old) => old?.map((v) => rows.find((r) => r.id === v.id) ?? v))
    void client.invalidateQueries({ queryKey: voucherKey, exact: true })
  }
  const reject = useMutation({
    mutationFn: ({ ids, reason }: { ids: string[]; reason: RejectReason }) => vouchersApi.reject(ids, reason),
    onSuccess: (rows, { ids }) => {
      refresh(rows)
      setChecked((c) => c.filter((x) => !ids.includes(x)))
      setConfirm(null)
      setToast({ text: ids.length === 1 ? 'Bilaget er avvist.' : `${ids.length} bilag er avvist.`, undo: ids, key: Date.now() })
    },
  })
  const restore = useMutation({
    mutationFn: (ids: string[]) => vouchersApi.restore(ids),
    onSuccess: (rows) => {
      refresh(rows)
      setToast({ text: rows.length === 1 ? 'Bilaget ligger til gjennomgang.' : `${rows.length} bilag er hentet tilbake.`, key: Date.now() })
    },
  })

  const counts = useMemo(
    () => Object.fromEntries((Object.keys(tabFilter) as TabId[]).map((t) => [t, list.filter(tabFilter[t]).length])) as Record<TabId, number>,
    [list],
  )
  const visible = list.filter(tabFilter[tab])

  // I «Til gjennomgang» deles listen i det som trenger deg og det som er klart
  const groups: Array<{ title?: string; sub?: string; items: VoucherSummary[] }> =
    tab === 'gjennomgang'
      ? [
          { title: 'Trenger deg', sub: 'Purringer, duplikater og vedlegg vi er usikre på', items: visible.filter(needsYou) },
          { title: 'Klare til gjennomgang', sub: 'Sjekk mot originalen og bokfør', items: visible.filter((v) => !needsYou(v)) },
        ].filter((g) => g.items.length)
      : [{ items: visible }]
  const ordered = groups.flatMap((g) => g.items)

  const selected = ordered.find((v) => v.id === selId) ?? ordered[0]
  const notInvoices = list.filter((v) => isOpen(v) && v.notInvoice)
  const openVisible = visible.filter(isOpen)
  const allChecked = openVisible.length > 0 && openVisible.every((v) => checked.includes(v.id))

  const select = (id: string) => {
    setSelId(id)
    setPanelOpen(true)
  }

  const onListKey = (e: KeyboardEvent) => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return
    e.preventDefault()
    const i = ordered.findIndex((v) => v.id === selected?.id)
    const next = ordered[Math.min(ordered.length - 1, Math.max(0, i + (e.key === 'ArrowDown' ? 1 : -1)))]
    if (!next) return
    setSelId(next.id)
    listRef.current?.querySelector<HTMLButtonElement>(`[data-voucher="${next.id}"]`)?.focus()
  }

  const uploaded = (ids: string[], errors: string[]) => {
    setUploadErrors(errors)
    void client.invalidateQueries({ queryKey: voucherKey, exact: true })
    if (ids.length === 1 && errors.length === 0) {
      // Ett bilag: rett til gjennomgangen, slik som før
      void navigate(`/bilag/${ids[0]}`)
      return
    }
    if (ids.length) {
      setTab('gjennomgang')
      setToast({ text: ids.length === 1 ? 'Bilaget er lastet opp.' : `${ids.length} bilag er lastet opp.`, key: Date.now() })
    }
  }

  return (
    <AppShell active="bilag" demo={false} mainClassName="max-w-[1400px]">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div className="flex flex-col gap-1">
          <h1 className="m-0 text-[34px] leading-tight font-bold tracking-[-0.02em]">Bilag og kjøp</h1>
          <span className="text-[13px] text-muted">
            {list.length === 0 ? 'Alle kjøp samles her.' : counts.gjennomgang === 0 ? 'Alt er gått gjennom.' : `${counts.gjennomgang} venter på deg`}
          </span>
        </div>
        <span className="flex flex-wrap items-center gap-2">
          <Button variant="secondary" to="leverandorer">
            Leverandørregister
          </Button>
          <UploadButton onUploaded={uploaded} />
        </span>
      </header>

      {uploadErrors.length > 0 && (
        <Notice tone="red">
          {uploadErrors.map((e) => (
            <span key={e} className="block">
              {e}
            </span>
          ))}
        </Notice>
      )}
      {query.error && <Notice tone="red">{query.error.message}</Notice>}
      {query.isLoading && (
        <p role="status" className="m-0 text-sm text-muted">
          Henter bilag …
        </p>
      )}

      {query.isSuccess && list.length === 0 ? (
        <EmptyState />
      ) : query.isSuccess ? (
        <>
          <PillTabs
            label="Bilag etter status"
            value={tab}
            onChange={(t) => {
              setTab(t)
              setChecked([])
            }}
            tabs={[
              { id: 'gjennomgang', label: 'Til gjennomgang', count: counts.gjennomgang },
              { id: 'ubetalt', label: 'Bokført, ikke betalt', count: counts.ubetalt },
              { id: 'betalt', label: 'Betalt', count: counts.betalt },
              { id: 'avvist', label: 'Avvist', count: counts.avvist },
              { id: 'alle', label: 'Alle', count: counts.alle },
              ...(counts.andre > 0 || tab === 'andre' ? [{ id: 'andre' as const, label: 'Andre vedlegg', count: counts.andre }] : []),
            ]}
          />

          <div className="grid items-start gap-5 xl:grid-cols-[minmax(0,1fr)_440px]">
            <div className="flex min-w-0 flex-col gap-3">
              {tab === 'gjennomgang' && notInvoices.length > 0 && (
                <div className="flex flex-wrap items-center gap-3 rounded-[14px] bg-white p-3.5 ring-1 ring-negative-line">
                  <Icon name="varsel" size={18} className="shrink-0 text-negative-text" />
                  <span className="min-w-[220px] flex-1 text-[13px] text-body">
                    <b className="text-ink">
                      {notInvoices.length === 1 ? '1 vedlegg ser ikke ut som en faktura' : `${notInvoices.length} vedlegg ser ikke ut som fakturaer`}
                    </b>{' '}
                    – datablad, vilkår og lignende. Se over og avvis {notInvoices.length === 1 ? 'det' : 'dem'}.
                  </span>
                  <Button size="sm" variant="secondary" onClick={() => setChecked(notInvoices.map((v) => v.id))}>
                    {notInvoices.length === 1 ? 'Velg det' : `Velg alle ${notInvoices.length}`}
                  </Button>
                </div>
              )}

              {tab === 'andre' && (
                <span className="px-1 text-[13px] text-body">
                  Vedlegg fra e-posten som ikke ser ut som fakturaer. De slettes etter 30 dager. Flytt det som er et bilag, til gjennomgang.
                </span>
              )}

              <section aria-label="Bilag" className="overflow-hidden rounded-[18px] bg-white">
                {visible.length === 0 ? (
                  <div className="flex flex-col items-center gap-1 px-6 py-12 text-center">
                    <b className="text-[15px]">{tab === 'gjennomgang' ? 'Alt er gått gjennom' : tab === 'andre' ? 'Ingen andre vedlegg' : 'Ingen bilag her'}</b>
                    <span className="text-[13px] text-muted">Nye bilag dukker opp her.</span>
                  </div>
                ) : (
                  <>
                    <div className="flex min-h-12 items-center gap-3 border-b border-subtle bg-head px-3 lg:px-4">
                      {checked.length > 0 ? (
                        <>
                          <span className="flex w-5 justify-center">
                            <input
                              type="checkbox"
                              checked={allChecked}
                              onChange={(e) => setChecked(e.target.checked ? openVisible.map((v) => v.id) : [])}
                              aria-label="Velg alle"
                              className="m-0 size-[18px] cursor-pointer accent-brand"
                            />
                          </span>
                          <b className="text-sm">{checked.length} valgt</b>
                          <span className="flex-1" />
                          <Button size="sm" variant="link" onClick={() => setChecked([])}>
                            Fjern valg
                          </Button>
                          <Button size="sm" variant="danger" onClick={() => setConfirm(checked)}>
                            <Icon name="soppel" size={15} />
                            Avvis valgte
                          </Button>
                        </>
                      ) : (
                        <>
                          <span className="flex w-5 justify-center">
                            {openVisible.length > 0 && (
                              <input
                                type="checkbox"
                                checked={false}
                                onChange={() => setChecked(openVisible.map((v) => v.id))}
                                aria-label="Velg alle"
                                className="m-0 size-[18px] cursor-pointer accent-brand"
                              />
                            )}
                          </span>
                          <span className="text-xs text-muted">
                            {visible.length} {tab === 'andre' ? 'vedlegg' : 'bilag'} · <kbd className="font-sans">↑</kbd> <kbd className="font-sans">↓</kbd> blar mellom bilagene
                          </span>
                        </>
                      )}
                    </div>
                    <ul ref={listRef} onKeyDown={onListKey} className="m-0 list-none p-0">
                      {groups.map((g) => (
                        <li key={g.title ?? 'alle'}>
                          {g.title && (
                            <div className="flex items-baseline gap-2 border-t border-subtle bg-canvas px-4 py-2 first:border-t-0">
                              <b className="text-xs tracking-wide text-body uppercase">{g.title}</b>
                              <span className="text-xs text-muted">
                                {g.items.length} · {g.sub}
                              </span>
                            </div>
                          )}
                          <ul className="m-0 list-none p-0">
                            {g.items.map((v) => (
                              <VoucherRow
                                key={v.id}
                                v={v}
                                selected={v.id === selected?.id}
                                checked={checked.includes(v.id)}
                                onSelect={() => select(v.id)}
                                onCheck={(c) => setChecked(c ? [...checked, v.id] : checked.filter((x) => x !== v.id))}
                                onReject={() => setConfirm([v.id])}
                              />
                            ))}
                          </ul>
                        </li>
                      ))}
                    </ul>
                  </>
                )}
              </section>

              {(tab === 'ubetalt' || tab === 'betalt' || tab === 'alle') && (
                <span className="flex gap-2 px-1 text-xs text-muted">
                  <Icon name="las" size={14} className="mt-px shrink-0" />
                  Bokførte bilag har ingen slett-knapp. De rettes med «Korriger bilag», som lager en motpostering.
                </span>
              )}
            </div>

            {/* Forhåndsvisning: fast kolonne på laptop, panel som skyves inn på iPad */}
            {selected && (
              <>
                {panelOpen && (
                  <button type="button" aria-label="Lukk forhåndsvisningen" onClick={() => setPanelOpen(false)} className="fixed inset-0 z-30 cursor-default bg-ink/30 xl:hidden" />
                )}
                <aside
                  aria-label="Forhåndsvisning"
                  className={cx(
                    'rounded-[18px] bg-white p-5',
                    'xl:sticky xl:top-6 xl:max-h-[calc(100dvh-48px)] xl:overflow-auto',
                    'max-xl:fixed max-xl:inset-y-0 max-xl:right-0 max-xl:z-40 max-xl:w-[min(560px,92vw)] max-xl:overflow-auto max-xl:rounded-none max-xl:shadow-xl',
                    !panelOpen && 'max-xl:hidden',
                  )}
                >
                  <Preview
                    key={selected.id}
                    v={selected}
                    onClose={() => setPanelOpen(false)}
                    onReject={() => setConfirm([selected.id])}
                    onRestore={() => restore.mutate([selected.id])}
                  />
                </aside>
              </>
            )}
          </div>
        </>
      ) : null}

      {confirm && (
        <ConfirmReject
          items={list.filter((v) => confirm.includes(v.id))}
          pending={reject.isPending}
          error={reject.error?.message}
          onCancel={() => {
            reject.reset()
            setConfirm(null)
          }}
          onConfirm={(reason) => reject.mutate({ ids: confirm, reason })}
        />
      )}
      {restore.error && <Notice tone="red">{restore.error.message}</Notice>}
      {toast && (
        <UndoToast
          key={toast.key}
          text={toast.text}
          onUndo={
            toast.undo
              ? () => {
                  restore.mutate(toast.undo!)
                  setToast(null)
                }
              : undefined
          }
          onDone={() => setToast(null)}
        />
      )}
    </AppShell>
  )
}
