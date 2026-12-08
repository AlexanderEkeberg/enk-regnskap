import { card, DocCells, DocList, docRowClass, Facts, heading, MoreMenu, Numbers, textLink } from '../components/Register'
import { Button, buttonClass, Chip, cx, Notice } from '../components/ui'
import { Link } from 'react-router'
import { formatOrg } from '../../api/business'
import type { InvoiceSummary } from '../../api/invoices'
import { invoiceStatus } from '../invoiceStatus'
import { addressLine, kr, longDate, ore } from '../register'
import { billed, firstDue, hasSent, missingText, outstanding, paysAfter, type CustomerRow } from './data'

function numbers(c: CustomerRow) {
  const owed = outstanding(c)
  const late = firstDue(c.invoices.filter((i) => invoiceStatus(i).text === 'Forfalt'))
  const days = paysAfter(c)
  return [
    { label: 'Fakturert i år', value: kr(billed(c)) },
    {
      label: 'Utestående',
      value: kr(owed),
      red: !!late,
      note: late ? `Forfalt ${longDate(late)}` : owed ? 'Ikke forfalt ennå' : 'Alt er betalt',
      noteClass: late ? 'text-negative-text' : owed ? 'text-muted' : 'text-positive-text',
    },
    days === null
      ? { label: 'Betaler vanligvis etter', value: '–', note: 'Vises når en faktura er betalt', noteClass: 'text-muted' }
      : { label: 'Betaler vanligvis etter', value: `${days} ${days === 1 ? 'dag' : 'dager'}` },
  ]
}

/** Går rett til fakturaen. Et utkast åpnes der du kan skrive videre på det. */
function InvoiceRow({ i }: { i: InvoiceSummary }) {
  const status = invoiceStatus(i)
  const draft = i.status === 'DRAFT'
  const date = longDate(i.issueDate)
  const due = draft ? undefined : longDate(i.dueDate)
  const amount = kr(ore(i.total))
  return (
    <li className="border-t border-subtle">
      <Link to={`/fakturaer/${i.id}`} aria-label={`${draft ? 'Fortsett på utkastet' : `Åpne faktura ${i.number}`}, ${amount}, ${status.text}`} className={docRowClass}>
        <DocCells
          nr={i.number ?? 'Ikke sendt'}
          line={due ? `${date} · ${status.text === 'Forfalt' ? 'forfalt' : 'forfall'} ${due}` : `Laget ${date}`}
          date={date}
          due={due}
          amount={amount}
          status={<Chip tone={status.tone}>{status.text}</Chip>}
        />
      </Link>
    </li>
  )
}

type Props = {
  c: CustomerRow
  /** Fakturaer kan være slått av for foretaket */
  invoicing: boolean
  busy: boolean
  error?: string
  onEdit: () => void
  onArchive: () => void
  onRestore: () => void
}

export function CustomerDetails({ c, invoicing, busy, error, onEdit, onArchive, onRestore }: Props) {
  const newInvoice = `/fakturaer/ny?kunde=${c.id}`
  const missing = !c.archived && missingText(c)
  return (
    <>
      <div className={cx(card, 'flex flex-col gap-5 p-[22px]')}>
        <div className="flex flex-wrap items-start justify-between gap-3.5">
          <div className="flex min-w-0 flex-[1_1_220px] flex-col gap-1.5">
            <h2 id="valgt-kunde" tabIndex={-1} className="m-0 text-[22px] leading-tight font-bold tracking-[-0.01em] wrap-anywhere outline-none">{c.name}</h2>
            <span className="flex flex-wrap items-center gap-2 text-[13px] text-muted">
              {c.kind === 'PERSON' ? 'Privatperson' : c.orgNumber ? `Org.nr. ${formatOrg(c.orgNumber)}` : 'Bedrift'}
              <Chip>{c.delivery === 'EHF' ? 'EHF' : 'E-post'}</Chip>
              {c.archived && <Chip>Arkivert</Chip>}
            </span>
          </div>
          <div className="flex flex-wrap gap-2">
            {c.archived ? (
              <Button disabled={busy} onClick={onRestore}>Hent tilbake</Button>
            ) : (
              <>
                {invoicing && c.invoices.length > 0 && <Link to={newInvoice} className={buttonClass()}>Ny faktura</Link>}
                <Button variant="secondary" onClick={onEdit}>Endre</Button>
                <MoreMenu label="Arkiver kunden" disabled={busy} onArchive={onArchive} />
              </>
            )}
          </div>
        </div>
        {error && <Notice tone="red"><span role="alert">{error}</span></Notice>}
        {missing && (
          <div className="flex flex-wrap items-center gap-x-2.5 rounded-[10px] bg-subtle px-3.5 py-0.5 text-sm">
            {missing}
            <button type="button" onClick={onEdit} className={cx(textLink, 'cursor-pointer bg-transparent text-brand-dark')}>Legg til</button>
          </div>
        )}
        {hasSent(c) && <Numbers items={numbers(c)} />}
      </div>

      {c.invoices.length > 0 ? (
        <DocList title="Siste fakturaer" first="Faktura" all={<Link to={`/fakturaer?sok=${encodeURIComponent(c.name)}`} className={textLink}>Se alle</Link>}>
          {c.invoices.slice(0, 5).map((i) => <InvoiceRow key={i.id} i={i} />)}
        </DocList>
      ) : (
        invoicing && !c.archived && (
          <section className={cx(card, 'flex flex-col items-start gap-1.5 p-[22px]')}>
            <h3 className={heading}>Ingen fakturaer ennå</h3>
            <p className="m-0 mb-2.5 text-sm text-body">Opplysningene om kunden blir fylt ut for deg. Du skriver bare hva du har gjort.</p>
            <Link to={newInvoice} className={buttonClass()}>Lag den første fakturaen</Link>
          </section>
        )
      )}
      <Facts
        facts={[
          ['E-post', c.email ?? ''],
          ['Adresse', addressLine(c)],
          ['Betalingsfrist', `${c.paymentTermsDays} dager`],
          ['Fast referanse', c.reference ?? ''],
          ['Leveringsmåte', c.delivery === 'EHF' ? 'EHF' : 'PDF på e-post'],
        ]}
      />
    </>
  )
}
