import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link as RouterLink, useNavigate, useParams } from 'react-router'
import { formatDate } from '../../api/accounting'
import { formatKr, formatOrg, UNITS, unitText } from '../../api/business'
import { deliveryLabel, invoicesApi, type Invoice } from '../../api/invoices'
import { SystemNotice } from '../../pages/SystemNotice'
import { AppShell } from '../components/AppShell'
import { Button, buttonClass, Card, CardTitle, Chip, cx, Field, inputClass, PageHeader, TableCard, td, th, Timeline } from '../components/ui'
import { invoiceStatus } from '../invoiceStatus'
import { ore } from '../register'
import NyFaktura, { todayOslo } from './NyFaktura'

const decimalText = (v: string | number) => String(v).replace('.', ',')

/** Panel for kreditnota: hele det som gjenstår, eller valgte linjer og antall */
function CreditPanel({ invoice, close }: { invoice: Invoice; close: () => void }) {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const requestId = useRef(crypto.randomUUID())
  const [all, setAll] = useState(true)
  const [reason, setReason] = useState('')
  const open = invoice.lines.filter((l) => Number(l.remainingQuantity) > 0)
  const [quantities, setQuantities] = useState<Record<number, string>>({})
  const credited = Number(invoice.creditedTotal) > 0
  const credit = useMutation({
    mutationFn: () => invoicesApi.credit(invoice.id, {
      requestId: requestId.current,
      reason,
      lines: all ? null : Object.entries(quantities).filter(([, q]) => q.trim() !== '' && q.trim() !== '0').map(([n, q]) => ({ lineNumber: Number(n), quantity: q })),
    }),
    onSuccess: (note) => {
      void queryClient.invalidateQueries({ queryKey: ['invoices'] })
      void queryClient.invalidateQueries({ queryKey: ['invoice', invoice.id] })
      void queryClient.invalidateQueries({ queryKey: ['accounting'] })
      queryClient.setQueryData(['invoice', note.id], note)
      navigate(`/fakturaer/${note.id}`)
    },
  })
  return (
    <Card className="border border-brand-line">
      <h2 className="m-0 text-base font-semibold">Kreditnota</h2>
      <span className="text-[13px] leading-normal text-muted">Fakturaen kan ikke endres etter at den er utstedt. En kreditnota opphever hele eller deler av den, og bokføres som motpostering.</span>
      <div role="radiogroup" aria-label="Hva skal krediteres" className="flex flex-col gap-2 text-sm">
        <label className={cx('flex items-center gap-2.5 rounded-[10px] p-3', all ? 'bg-brand-wash' : 'bg-canvas')}>
          <input type="radio" name="kr" checked={all} onChange={() => setAll(true)} className="accent-brand" />
          {credited ? 'Alt som ikke er kreditert ennå' : `Hele fakturaen · −${formatKr(invoice.total)}`}
        </label>
        <label className={cx('flex items-center gap-2.5 rounded-[10px] p-3', !all ? 'bg-brand-wash' : 'bg-canvas')}>
          <input type="radio" name="kr" checked={!all} onChange={() => setAll(false)} className="accent-brand" /> Velg linjer og antall
        </label>
      </div>
      {!all && (
        <div className="flex flex-col gap-2">
          {open.map((l) => (
            <label key={l.lineNumber} className="flex items-center justify-between gap-3 text-sm">
              <span className="min-w-0 flex-1">{l.description} <span className="text-xs text-muted">(maks {decimalText(l.remainingQuantity)})</span></span>
              <span className="w-24 shrink-0">
                <input aria-label={`Antall å kreditere for ${l.description}`} inputMode="decimal" placeholder="0" value={quantities[l.lineNumber] ?? ''}
                  onChange={(e) => setQuantities((q) => ({ ...q, [l.lineNumber]: e.target.value }))} className={cx(inputClass, 'tnum text-right')} />
              </span>
            </label>
          ))}
        </div>
      )}
      <Field label="Årsak (vises for kunden)" value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="F.eks. feil antall timer" />
      {credit.error && <p role="alert" className="m-0 text-sm text-negative-text">{credit.error.message}</p>}
      <div className="flex flex-wrap gap-2">
        <Button className="flex-1 px-[18px]" disabled={credit.isPending || !reason.trim()}
          onClick={() => { if (window.confirm('Utstede kreditnotaen? Den får nummer og bokføres med en gang.')) credit.mutate() }}>
          {credit.isPending ? 'Utsteder …' : 'Utsted kreditnota'}
        </Button>
        <Button variant="secondary" onClick={close}>Avbryt</Button>
      </div>
    </Card>
  )
}

const qty = (q: string | number, unit: string) => `${String(q).replace('.', ',')} ${UNITS.includes(unit as never) && unit !== 'stk' ? unitText(q, unit) : ''}`.trim()

export default function FakturaDetalj() {
  const { id = '' } = useParams()
  const invoice = useQuery({ queryKey: ['invoice', id], queryFn: () => invoicesApi.get(id) })
  const [crediting, setCrediting] = useState(false)

  if (invoice.isError) {
    return <AppShell active="fakturaer" demo={false}><SystemNotice inline error={invoice.error} retry={() => void invoice.refetch()} /></AppShell>
  }
  if (!invoice.data) {
    return <AppShell active="fakturaer" demo={false}><p role="status" className="m-0 text-sm text-muted">Henter fakturaen …</p></AppShell>
  }
  const inv = invoice.data
  if (inv.status === 'DRAFT') return <NyFaktura key={`${inv.id}-${inv.version}`} invoice={inv} />

  const st = invoiceStatus(inv)
  const isCredit = inv.kind === 'CREDIT_NOTE'
  const canCredit = !isCredit && inv.lines.some((l) => Number(l.remainingQuantity) > 0)
  const minus = isCredit ? '−' : ''
  // Etter en kreditnota skylder kunden bare det som er igjen
  const credited = ore(inv.creditedTotal)
  const toPay = (ore(inv.total) - credited) / 100
  const lev = deliveryLabel(inv.delivery, inv.deliveryStatus)
  const late = Math.round((Date.parse(todayOslo()) - Date.parse(inv.dueDate)) / 86400000)

  return (
    <AppShell active="fakturaer" demo={false}>
      <PageHeader eyebrow="Fakturaer" title={`${isCredit ? 'Kreditnota' : 'Faktura'} ${inv.number}`}
        actions={<>
          <Chip tone={st.tone}>{st.text}</Chip>
          <a className={buttonClass('secondary')} href={invoicesApi.pdfUrl(inv.id)} target="_blank" rel="noopener">Last ned PDF</a>
          {inv.delivery === 'EHF' && inv.customerOrgNumber && (
            <a className={buttonClass('secondary')} href={invoicesApi.ehfUrl(inv.id)} download>Last ned EHF</a>
          )}
          <Button variant="secondary" to="fakturaer">Tilbake</Button>
        </>} />

      <div className="flex flex-wrap items-start gap-5">
        <div className="flex min-w-0 flex-[999_1_520px] flex-col gap-4">
          {isCredit && inv.creditsInvoiceId && (
            <section className="flex flex-col gap-1 rounded-[18px] bg-white px-5 py-4 text-sm">
              <span>Krediterer <RouterLink to={`/fakturaer/${inv.creditsInvoiceId}`} className="font-semibold text-brand">faktura {inv.creditsNumber}</RouterLink></span>
              <span className="text-body">Årsak: {inv.creditReason}</span>
            </section>
          )}
          {!isCredit && Number(inv.paidTotal) > 0 && (
            <section className="flex flex-wrap items-center gap-3 rounded-[18px] border border-positive-line bg-positive-soft px-5 py-4">
              <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
                <b className="text-[15px] text-positive-text">Betalt {inv.paidOn ? formatDate(inv.paidOn) : ''}</b>
                <span className="text-[13px] text-body">{formatKr(inv.paidTotal)} er bokført som innbetaling</span>
              </span>
            </section>
          )}
          {inv.overdue && (
            <section className="flex flex-wrap items-center gap-3 rounded-[18px] border border-negative-line bg-negative-soft px-5 py-4">
              <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
                <b className="text-[15px] text-negative-deep">Forfalt for {late} {late === 1 ? 'dag' : 'dager'} siden</b>
                <span className="text-[13px] text-body">Forfall {formatDate(inv.dueDate)} · {formatKr(toPay)}</span>
              </span>
            </section>
          )}

          <Card>
            <div className="flex flex-wrap justify-between gap-4">
              <div className="flex flex-col gap-1 text-sm">
                <span className="text-muted">Kunde</span>
                <b>{inv.customerName}</b>
                {inv.customerOrgNumber && <span className="text-body">Org.nr. {formatOrg(inv.customerOrgNumber)}</span>}
                {inv.customerAddress && <span className="text-body">{inv.customerAddress}</span>}
                {inv.buyerReference && <span className="text-body">Deres ref.: {inv.buyerReference}</span>}
                {inv.deliveryPlace && <span className="text-body">Leveringssted: {inv.deliveryPlace}</span>}
              </div>
              <div className="flex flex-col gap-1 text-right text-sm">
                <span className="text-muted">Fakturadato {formatDate(inv.issueDate)}</span>
                <span className="text-muted">Leveringsdato {formatDate(inv.deliveryDate ?? inv.issueDate)}</span>
                {!isCredit && <span className="text-muted">Forfall {formatDate(inv.dueDate)}</span>}
                <span><Chip tone={lev.tone}>{lev.text}</Chip></span>
              </div>
            </div>
          </Card>

          <TableCard minWidth={540}>
            <thead>
              <tr className="bg-head">
                <th className={th}>Beskrivelse</th>
                <th className={`${th} text-right`}>Antall</th>
                <th className={`${th} text-right`}>Pris</th>
                {inv.lines.some((l) => Number(l.discountPercent) > 0) && <th className={`${th} text-right`}>Rabatt</th>}
                <th className={th}>MVA</th>
                <th className={`${th} text-right`}>Sum eks. MVA</th>
              </tr>
            </thead>
            <tbody>
              {inv.lines.map((l) => (
                <tr key={l.lineNumber} className="border-t border-subtle">
                  <td className={`${td} font-semibold whitespace-normal`}>{l.description}</td>
                  <td className={`${td} tnum text-right`}>{qty(l.quantity, l.unit)}</td>
                  <td className={`${td} tnum text-right`}>{formatKr(l.unitPrice)}</td>
                  {inv.lines.some((x) => Number(x.discountPercent) > 0) && (
                    <td className={`${td} tnum text-right`}>{Number(l.discountPercent) > 0 ? `${String(l.discountPercent).replace('.', ',')} %` : ''}</td>
                  )}
                  <td className={td}>{l.vatLabel}</td>
                  <td className={`${td} tnum text-right`}>{minus}{formatKr(l.netAmount)}</td>
                </tr>
              ))}
            </tbody>
          </TableCard>

          <section className="box-border flex w-full max-w-[360px] flex-col gap-3 self-end rounded-[18px] bg-white p-5">
            <div className="flex justify-between gap-3 text-sm"><span className="text-muted">Sum eks. MVA</span><span className="tnum">{minus}{formatKr(inv.subtotal)}</span></div>
            {inv.vat.filter((v) => Number(v.vat) > 0).map((v) => (
              <div key={v.vatCode} className="flex justify-between gap-3 text-sm"><span className="text-muted">MVA {v.label}</span><span className="tnum">{minus}{formatKr(v.vat)}</span></div>
            ))}
            {credited > 0 && (
              <>
                <div className="flex justify-between gap-3 text-sm"><span className="text-muted">Fakturert</span><span className="tnum">{formatKr(inv.total)}</span></div>
                <div className="flex justify-between gap-3 text-sm"><span className="text-muted">Kreditert</span><span className="tnum">−{formatKr(credited / 100)}</span></div>
              </>
            )}
            <div className="flex justify-between gap-3 border-t-2 border-ink pt-2.5 text-base font-bold"><span>{isCredit ? 'Til gode' : 'Å betale'}</span><span className="tnum">{minus}{formatKr(toPay)}</span></div>
          </section>
          {inv.note && <p className="m-0 text-sm text-body">Merknad: {inv.note}</p>}
        </div>

        <aside className="flex min-w-0 flex-[1_1_320px] flex-col gap-4">
          {crediting && canCredit && <CreditPanel invoice={inv} close={() => setCrediting(false)} />}
          {!isCredit && (
            <Card>
              <h2 className="m-0 text-base font-semibold">Handlinger</h2>
              <PaidAction invoice={inv} />
              <Button variant="secondary" className="justify-start" disabled={!canCredit || crediting} onClick={() => setCrediting(true)}>Lag kreditnota</Button>
              {inv.creditNotes.length > 0 && (
                <div className="flex flex-col gap-1 text-sm">
                  <span className="text-muted">Kreditnotaer</span>
                  {inv.creditNotes.map((c) => (
                    <RouterLink key={c.id} to={`/fakturaer/${c.id}`} className="flex justify-between text-brand">
                      <span>{c.number}</span><span className="tnum">−{formatKr(c.total)}</span>
                    </RouterLink>
                  ))}
                </div>
              )}
            </Card>
          )}
          {inv.sending && <SendingCard invoice={inv} />}
          <Card>
            <CardTitle>Historikk</CardTitle>
            <Timeline items={[
              ...[...(inv.sending?.history ?? [])].reverse().map((h) => ({
                color: h.outcome === 'SENT' ? 'bg-positive' : h.outcome === 'FAILED' ? 'bg-negative' : 'bg-warn',
                title: h.outcome === 'SENT' ? `${inv.delivery === 'EHF' ? 'EHF' : 'E-post'} sendt til kunden`
                  : h.outcome === 'FAILED' ? 'Sending feilet' : 'Må sendes manuelt',
                sub: `${dateTime(h.at)}${h.transportReference ? ` · ref. ${h.transportReference}` : ''}`,
              })),
              ...inv.creditNotes.map((c) => ({ color: 'bg-muted', title: `Kreditnota ${c.number}`, sub: `${formatDate(c.issueDate)} · −${formatKr(c.total)}` })),
              { color: 'bg-brand', title: 'Utstedt og bokført', sub: `${inv.issuedAt ? dateTime(inv.issuedAt) : ''} · bilag ${inv.journalReference ?? ''}` },
            ]} />
            <RouterLink to="/regnskap?fane=hb" className="text-sm font-semibold text-brand">Se bokføringen i hovedboken</RouterLink>
          </Card>
        </aside>
      </div>
    </AppShell>
  )
}

const dateTime = (iso: string) => new Date(iso).toLocaleString('nb-NO', { dateStyle: 'short', timeStyle: 'short' })

/** Status for sendingen, med «Send på nytt» når den har feilet eller må sendes manuelt */
/**
 * «Marker som betalt»: hele restbeløpet bokføres som innbetaling (1920 mot 1500) på valgt dato.
 * Angre lager en motpost; ingenting slettes.
 */
function PaidAction({ invoice }: { invoice: Invoice }) {
  const queryClient = useQueryClient()
  const [choosing, setChoosing] = useState(false)
  const [paidOn, setPaidOn] = useState(todayOslo())
  const done = (data: Invoice) => {
    queryClient.setQueryData(['invoice', invoice.id], data)
    // Fakturalisten, oversikten og regnskapet viser nå andre tall
    void queryClient.invalidateQueries({ predicate: (q) => q.queryKey[0] !== 'invoice' })
    setChoosing(false)
  }
  const pay = useMutation({ mutationFn: () => invoicesApi.markPaid(invoice.id, paidOn), onSuccess: done })
  const undo = useMutation({ mutationFn: () => invoicesApi.undoPaid(invoice.id), onSuccess: done })
  const error = pay.error ?? undo.error
  const paid = Number(invoice.paidTotal) > 0
  const outstanding = Number(invoice.total) - Number(invoice.creditedTotal)
  if (!paid && outstanding <= 0) return null
  return (
    <div className="flex flex-col gap-2">
      {paid ? (
        <Button variant="secondary" className="justify-start" disabled={undo.isPending} onClick={() => {
          if (window.confirm('Angre betalingen? Det bokføres en motpost med dagens dato, og fakturaen blir ubetalt igjen.')) undo.mutate()
        }}>{undo.isPending ? 'Angrer …' : 'Angre betalt'}</Button>
      ) : choosing ? (
        <div className="flex flex-col gap-2 rounded-xl border border-line p-3">
          <Field label="Betalt dato" type="date" value={paidOn} max={todayOslo()} onChange={(e) => setPaidOn(e.target.value)} />
          <span className="text-xs text-muted">Hele beløpet som står igjen bokføres som innbetalt til bankkontoen.</span>
          <div className="flex gap-2">
            <Button className="flex-1" disabled={pay.isPending || !paidOn} onClick={() => pay.mutate()}>{pay.isPending ? 'Lagrer …' : 'Lagre som betalt'}</Button>
            <Button variant="secondary" onClick={() => setChoosing(false)}>Avbryt</Button>
          </div>
        </div>
      ) : (
        <Button variant="success" className="justify-start" onClick={() => { setPaidOn(todayOslo()); setChoosing(true) }}>Marker som betalt</Button>
      )}
      {error && <p role="alert" className="m-0 text-sm text-negative-text">{error.message}</p>}
    </div>
  )
}

function SendingCard({ invoice }: { invoice: Invoice }) {
  const queryClient = useQueryClient()
  const sending = invoice.sending!
  const resend = useMutation({
    mutationFn: () => invoicesApi.resend(invoice.id),
    onSuccess: (data) => {
      queryClient.setQueryData(['invoice', invoice.id], data)
      void queryClient.invalidateQueries({ queryKey: ['invoices'] })
    },
  })
  const what = sending.channel === 'EHF' ? 'EHF' : 'E-post'
  return (
    <Card>
      <h2 className="m-0 text-base font-semibold">Sending</h2>
      <span className="text-sm">
        {sending.status === 'SENT' && sending.confirmation === 'DELIVERED' ? `${what} levert til kunden ${sending.confirmationAt ? dateTime(sending.confirmationAt) : ''}.`
          : sending.status === 'SENT' && sending.confirmation === 'FAILED' ? `${what} ble ikke levert: ${sending.confirmationError ?? 'mottakeren tok ikke imot dokumentet'}. Send fakturaen på e-post eller kontakt kunden.`
          : sending.status === 'SENT' && sending.confirmation === 'PENDING' ? `${what} sendt ${sending.sentAt ? dateTime(sending.sentAt) : ''}. Venter på kvittering fra kundens system.`
          : sending.status === 'SENT' ? `${what} sendt ${sending.sentAt ? dateTime(sending.sentAt) : ''}.`
          : sending.status === 'QUEUED' ? 'Fakturaen ligger i sendekøen.'
          : sending.status === 'FAILED' ? (sending.lastError ?? 'Sendingen feilet.')
          : (sending.lastError ?? 'Send fakturaen til kunden selv.')}
      </span>
      {sending.status === 'FAILED' && sending.nextAttemptAt && (
        <p className="m-0 text-xs text-muted">Prøver igjen automatisk {dateTime(sending.nextAttemptAt)} (forsøk {sending.attempts}).</p>
      )}
      {sending.status === 'SENT' && sending.transportReference && (
        <p className="m-0 text-xs text-muted">Referanse {sending.transportReference}</p>
      )}
      {(sending.status === 'FAILED' || sending.status === 'MANUAL') && (
        <Button variant="secondary" className="self-start" disabled={resend.isPending} onClick={() => resend.mutate()}>
          {resend.isPending ? 'Sender …' : 'Send på nytt'}
        </Button>
      )}
      {resend.error && <p role="alert" className="m-0 text-sm text-negative-text">{resend.error.message}</p>}
    </Card>
  )
}
