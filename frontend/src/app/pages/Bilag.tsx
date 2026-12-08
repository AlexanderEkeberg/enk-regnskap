import { useState, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useParams } from 'react-router'
import { formatDate } from '../../api/accounting'
import { formatKr } from '../../api/business'
import { suppliersApi, supplierQueryKey } from '../../api/suppliers'
import { vouchersApi, type Voucher, type VoucherSummary } from '../../api/vouchers'
import { AppShell } from '../components/AppShell'
import BilagGjennomgang, { VoucherSteps } from './BilagGjennomgang'
import BilagListe from './BilagListe'
import { AccountCheck, AccountWarning } from '../leverandorer/AccountWarning'
import { usePaymentInfo } from '../leverandorer/paymentInfo'
import { Icon } from '../components/Icon'
import { Button, Chip, Field, Notice, PageHeader, buttonClass } from '../components/ui'
import { foreignText, plainAmount } from '../valuta'

const statuses = { DRAFT: 'Til bokføring', POSTED: 'Bokført', PAID: 'Betalt', REVERSED: 'Korrigert', REJECTED: 'Avvist', OTHER: 'Ikke faktura' }
const voucherKey = ['vouchers']
const today = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date())
const text = (data: FormData, name: string) => String(data.get(name) ?? '').trim() || null

const panel = 'flex flex-col gap-4 rounded-[18px] bg-white p-5'

function Original({ voucher, onHide }: { voucher: VoucherSummary; onHide?: () => void }) {
  const url = vouchersApi.fileUrl(voucher.id)
  const xml = voucher.contentType === 'application/xml'
  const image = voucher.contentType.startsWith('image/')
  const pdf = voucher.contentType === 'application/pdf'
  // PDF-en vises som bilder laget på serveren, så leverandørens fil aldri kjøres i appen
  const preview = useQuery({ queryKey: ['voucher-preview', voucher.id], queryFn: () => vouchersApi.preview(voucher.id), enabled: pdf, staleTime: Infinity })
  const pages = preview.data?.pages ?? 0
  const [failed, setFailed] = useState(false)
  /** Forstørrelse av fakturaen i panelet: 100 % er hele bredden */
  const [zoom, setZoom] = useState(1)
  const zoomSteps = [1, 1.5, 2, 3]
  const zoomTo = (direction: 1 | -1) => setZoom((z) => zoomSteps[Math.max(0, Math.min(zoomSteps.length - 1, zoomSteps.indexOf(z) + direction))])
  return (
    <section className={panel} aria-label="Originalbilag">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="m-0 text-base font-semibold">Originalen</h2>
        <span className="flex min-w-0 items-center gap-3">
          <span className="min-w-0 break-all text-[13px] text-muted">{voucher.filename}</span>
          {onHide && <Button variant="secondary" size="sm" className="shrink-0" onClick={onHide}><Icon name="lukk" size={14} />Skjul</Button>}
        </span>
      </div>
      {image ? (
        <img src={url} alt="Opplastet bilag" className="max-h-[560px] w-full rounded-xl bg-canvas object-contain ring-1 ring-line" />
      ) : pdf && pages > 0 && !failed ? (
        <div className="flex flex-col gap-2">
          <div role="toolbar" aria-label="Zoom" className="flex items-center gap-1 self-end">
            <Button variant="secondary" size="sm" aria-label="Zoom ut" disabled={zoom === zoomSteps[0]} onClick={() => zoomTo(-1)}>−</Button>
            <button type="button" onClick={() => setZoom(1)} title="Tilpass bredden"
              className="tnum min-h-9 min-w-14 cursor-pointer rounded-md border-0 bg-transparent text-[13px] font-medium text-muted hover:bg-subtle">{Math.round(zoom * 100)} %</button>
            <Button variant="secondary" size="sm" aria-label="Zoom inn" disabled={zoom === zoomSteps[zoomSteps.length - 1]} onClick={() => zoomTo(1)}>+</Button>
          </div>
          <div className="max-h-[760px] overflow-auto rounded-xl bg-canvas p-3 ring-1 ring-line">
            <div className="flex flex-col gap-3" style={{ width: `${zoom * 100}%` }}>
              {Array.from({ length: pages }, (_, i) => (
                <img key={i} src={vouchersApi.previewPageUrl(voucher.id, i + 1)} alt={`Side ${i + 1} av ${pages}`} loading={i === 0 ? 'eager' : 'lazy'}
                  onError={() => { if (i === 0) setFailed(true) }}
                  className="h-auto w-full max-w-none rounded bg-white shadow-[0_1px_3px_rgba(0,0,0,.12)]" />
              ))}
            </div>
          </div>
        </div>
      ) : pdf && preview.isPending ? (
        <div className="flex items-center justify-center rounded-xl bg-canvas text-sm text-muted" style={{ aspectRatio: '210 / 297' }}>Henter forhåndsvisning …</div>
      ) : (
        <div className="flex flex-col items-center justify-center gap-3 rounded-xl bg-canvas p-8 text-center" style={{ aspectRatio: xml ? undefined : '210 / 200' }}>
          <span className="flex size-14 items-center justify-center rounded-2xl bg-white text-brand ring-1 ring-line"><Icon name={xml ? 'faktura' : 'bilag'} size={26} /></span>
          <span className="flex flex-col gap-1">
            <b className="text-sm">{xml ? 'EHF-faktura' : 'PDF-faktura'}</b>
            <span className="max-w-[300px] text-[13px] text-muted">
              {xml ? 'Feltene er lest rett fra EHF-filen.' : 'Åpne originalen ved siden av og sammenlign med feltene.'}
            </span>
          </span>
        </div>
      )}
      {voucher.source === 'EMAIL' && <span className="text-xs text-muted">Hentet fra e-post{voucher.receivedFrom ? ` (${voucher.receivedFrom})` : ''}</span>}
      <a href={url} target="_blank" rel="noopener noreferrer" className={buttonClass('secondary', 'md', 'self-start')}>
        {xml ? 'Last ned original' : pages > 0 && !failed ? 'Åpne i ny fane' : 'Åpne original i ny fane'}
      </a>
    </section>
  )
}

function Posted({ data, update }: { data: Voucher; update: (result: Voucher) => void }) {
  const voucher = data.voucher
  const [action, setAction] = useState<'pay' | 'reverse' | null>(null)
  const payment = usePaymentInfo(voucher)
  const [checked, setChecked] = useState(false)
  const mustCheck = action === 'pay' && payment.otherAccount
  const accounts = useQuery({ queryKey: [...voucherKey, 'accounts'], queryFn: vouchersApi.accounts })
  const post = useMutation({
    mutationFn: (form: FormData) => action === 'reverse'
      ? vouchersApi.reverse(voucher.id, text(form, 'date') ?? '', text(form, 'reason') ?? '')
      : vouchersApi.pay(voucher.id, text(form, 'date') ?? '', checked, voucher.currency ? plainAmount(text(form, 'amount') ?? '') : null),
    onSuccess: (result) => { setAction(null); update(result) },
  })
  return (
    <section className={panel}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="m-0 text-lg font-bold">Bilag {voucher.postingNumber}</h2>
        <Chip tone={voucher.status === 'REVERSED' ? 'gray' : 'green'}>{statuses[voucher.status]}</Chip>
      </div>
      <dl className="m-0 grid grid-cols-2 gap-2 text-sm">
        <dt>Leverandør</dt><dd className="m-0">{voucher.supplierName}</dd>
        <dt>Bilagsdato</dt><dd className="m-0">{voucher.invoiceDate && formatDate(voucher.invoiceDate)}</dd>
        {voucher.invoiceNumber && <><dt>Fakturanummer</dt><dd className="m-0">{voucher.invoiceNumber}</dd></>}
        {voucher.dueDate && <><dt>Forfall</dt><dd className="m-0">{formatDate(voucher.dueDate)}</dd></>}
        {payment.account && <><dt>Kontonummer</dt><dd className="tnum m-0">{payment.account}</dd></>}
        {payment.kid && <><dt>KID</dt><dd className="tnum m-0">{payment.kid}</dd></>}
        {voucher.currency && voucher.foreignTotal !== null && <><dt>Beløp på fakturaen</dt><dd className="tnum m-0">{foreignText(voucher.foreignTotal, voucher.currency)}</dd></>}
        {data.exchangeRate !== null && data.exchangeDate && <><dt>Kurs</dt><dd className="tnum m-0">{String(data.exchangeRate).replace('.', ',')} (Norges Bank {formatDate(data.exchangeDate)})</dd></>}
        <dt>Totalbeløp</dt><dd className="m-0 font-semibold">{voucher.grossTotal !== null && formatKr(voucher.grossTotal)}</dd>
        {voucher.paidDate && <><dt>Betalingsdato</dt><dd className="m-0">{formatDate(voucher.paidDate)}</dd></>}
      </dl>
      {payment.error && <Notice tone="red">{payment.error.message}</Notice>}
      <AccountWarning invoice={payment.invoice} saved={payment.saved} />
      <div role="group" aria-label="Ført på" className="flex flex-col gap-2 border-t border-subtle pt-3 text-sm">
        <b>Ført på</b>
        {data.lines.map((l, i) => (
          <div key={i} className="flex justify-between gap-4">
            <span className="flex min-w-0 flex-col">
              <span>{l.account} {accounts.data?.find((a) => a.number === l.account)?.name}</span>
              <span className="text-[13px] text-muted">{l.foreignService ? 'Tjeneste fra utlandet' : l.vatRate ? `${l.vatRate} % mva. · ${formatKr(l.vatAmount)}` : 'Ingen mva-fradrag'}</span>
            </span>
            <span className="tnum whitespace-nowrap">{l.gross !== null && formatKr(l.gross)}</span>
          </div>
        ))}
      </div>
      <div className="flex flex-wrap gap-2">
        {voucher.status === 'POSTED' && <Button onClick={() => { post.reset(); setAction('pay') }}>Marker som betalt</Button>}
        {voucher.status !== 'REVERSED' && <Button variant="secondary" onClick={() => { post.reset(); setAction('reverse') }}>Korriger bilag</Button>}
        <Link to="/regnskap?fane=hb" className={buttonClass('secondary')}>Åpne hovedbok</Link>
      </div>
      {action && (
        <form className="flex flex-col gap-3" onSubmit={(event) => {
          event.preventDefault()
          if (!post.isPending) post.mutate(new FormData(event.currentTarget))
        }}>
          {mustCheck && <AccountCheck checked={checked} onChange={setChecked} />}
          <Field label={action === 'pay' ? 'Betalingsdato' : 'Dato for korrigering'} name="date" type="date" required
            min={voucher.paidDate ?? voucher.invoiceDate ?? undefined} max={today()} defaultValue={today()} />
          {action === 'pay' && voucher.currency && (
            <>
              <Field label="Trukket fra kontoen (kr)" name="amount" inputMode="decimal" required />
              <span className="-mt-1 text-[13px] text-muted">Se i nettbanken. Er beløpet et annet enn det bokførte, føres forskjellen som valutagevinst eller valutatap.</span>
            </>
          )}
          {action === 'reverse' && <Field label="Årsak til korrigering" name="reason" required maxLength={180} />}
          {post.error && <Notice tone="red">{post.error.message}</Notice>}
          <div className="flex flex-wrap gap-2">
            <Button type="submit" disabled={post.isPending || (mustCheck && !checked)}>{action === 'pay' ? 'Bokfør betaling' : 'Bokfør motpost'}</Button>
            <Button variant="secondary" disabled={post.isPending} onClick={() => { setChecked(false); setAction(null) }}>Avbryt</Button>
          </div>
        </form>
      )}
    </section>
  )
}

export default function Bilag() {
  const { id } = useParams()
  return id ? <BilagDetalj id={id} /> : <BilagListe />
}

/** Et avvist bilag: kan bare hentes tilbake til gjennomgang */
function Rejected({ data, update }: { data: Voucher; update: (result: Voucher) => void }) {
  const other = data.voucher.status === 'OTHER'
  const client = useQueryClient()
  const restore = useMutation({
    mutationFn: () => vouchersApi.restore([data.voucher.id]),
    onSuccess: async () => update(await client.fetchQuery({ queryKey: [...voucherKey, data.voucher.id], queryFn: () => vouchersApi.get(data.voucher.id) })),
  })
  return (
    <section className={panel}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="m-0 text-lg font-bold">{other ? 'Annet vedlegg' : 'Avvist bilag'}</h2>
        <Chip>{statuses[data.voucher.status]}</Chip>
      </div>
      <p className="m-0 text-sm text-body">{other
        ? 'Vedlegget ser ikke ut som en faktura, og slettes etter 30 dager. Er det et bilag, flytter du det til gjennomgang.'
        : 'Bilaget er avvist og aldri bokført. Henter du det tilbake, kan du gå gjennom og bokføre det.'}</p>
      {restore.error && <Notice tone="red">{restore.error.message}</Notice>}
      <Button variant="secondary" className="self-start" disabled={restore.isPending} onClick={() => restore.mutate()}>{other ? 'Flytt til gjennomgang' : 'Hent tilbake til gjennomgang'}</Button>
    </section>
  )
}

function BilagDetalj({ id }: { id: string }) {
  const client = useQueryClient()
  const detail = useQuery({ queryKey: [...voucherKey, id], queryFn: () => vouchersApi.get(id), })
  const isDraft = detail.data?.voucher.status === 'DRAFT'
  const accounts = useQuery({ queryKey: [...voucherKey, 'accounts'], queryFn: vouchersApi.accounts, enabled: isDraft })
  const suppliers = useQuery({ queryKey: [...supplierQueryKey, false], queryFn: () => suppliersApi.list(), enabled: isDraft })
  const error = detail.error ?? accounts.error ?? suppliers.error
  const [feedback, setFeedback] = useState('')
  const update = (result: Voucher) => {
    client.setQueryData([...voucherKey, result.voucher.id], result)
    void client.invalidateQueries({ queryKey: voucherKey, exact: true })
    void client.invalidateQueries({ queryKey: ['accounting'] })
    setFeedback(result.voucher.status === 'DRAFT' ? 'Utkastet er lagret.' : statuses[result.voucher.status] + '.')
  }

  const draft = detail.data && isDraft
  const aside = (extra?: ReactNode, onHide?: () => void) => detail.data && <><Original voucher={detail.data.voucher} onHide={onHide} />{extra}</>

  return (
    <AppShell active="bilag" demo={false} mainClassName="max-w-[1400px]">
      <PageHeader back={{ to: 'bilag', label: 'Bilag og kjøp' }} title={draft ? 'Gå gjennom bilaget' : 'Bilag'}
        sub={draft ? 'Kontroller forslaget mot originalen. Ingenting bokføres før du trykker «Bokfør bilag».' : undefined} />
      {feedback && <p role="status" className="m-0 text-sm text-positive-text">{feedback}</p>}
      {error && <Notice tone="red">{error.message}</Notice>}
      {(detail.isLoading || accounts.isLoading || suppliers.isLoading) &&
        <p role="status" className="m-0 text-sm text-muted">Henter bilag …</p>}
      {detail.data && (draft
        ? accounts.data && suppliers.data && <BilagGjennomgang key={`${id}:${detail.data.version}`} data={detail.data}
          accounts={accounts.data} suppliers={suppliers.data} update={update} aside={aside} />
        : (
          <div className="flex flex-col gap-5">
            <VoucherSteps step={4} />
            <div className="grid items-start gap-5 min-[1100px]:grid-cols-[minmax(0,5fr)_minmax(0,7fr)]">
              <div className="flex min-w-0 flex-col gap-5">{aside()}</div>
              {detail.data.voucher.status === 'REJECTED' || detail.data.voucher.status === 'OTHER'
                ? <Rejected data={detail.data} update={update} />
                : <Posted key={id} data={detail.data} update={update} />}
            </div>
          </div>
        ))}
    </AppShell>
  )
}
