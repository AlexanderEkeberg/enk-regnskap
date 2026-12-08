import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { formatOrg } from '../../api/business'
import { vouchersApi } from '../../api/vouchers'
import { card, DocCells, DocList, docRowClass, Facts, heading, MoreMenu, Numbers, textLink } from '../components/Register'
import { Button, Chip, cx, Notice } from '../components/ui'
import { addressLine, kr, longDate, ore } from '../register'
import { accountText, bought, hasBooked, isOverdue, lastBought, nextToPay, toPay, voucherDate, voucherName, voucherStatus, type SupplierRow, type VoucherSummary } from './data'
import { AccountWarning } from './AccountWarning'
import { MarkPaid } from './MarkPaid'
import { VoucherPanel } from './VoucherPanel'

function numbers(s: SupplierRow) {
  const owed = toPay(s)
  const next = nextToPay(s)
  const late = next && isOverdue(next) ? next.dueDate : null
  const last = lastBought(s)
  return [
    { label: 'Kjøpt for i år', value: kr(bought(s)) },
    {
      label: 'Å betale',
      value: kr(owed),
      red: !!late,
      note: late ? `Forfalt ${longDate(late)}` : owed ? 'Ikke forfalt ennå' : 'Alt er betalt',
      noteClass: late ? 'text-negative-text' : owed ? 'text-muted' : 'text-positive-text',
    },
    { label: 'Siste kjøp', value: last ? longDate(last) : '–' },
  ]
}

/** Det som skal tastes i nettbanken. Appen betaler ikke selv. */
function PayCard({ s, v }: { s: SupplierRow; v: VoucherSummary }) {
  const late = isOverdue(v)
  const detail = useQuery({ queryKey: ['vouchers', v.id], queryFn: () => vouchersApi.get(v.id) })
  const account = detail.data?.bankAccount ?? s.bankAccount
  const items = [['Beløp', kr(ore(v.grossTotal))], ['Kontonummer', detail.data && accountText(account)], ['KID', detail.data?.kid]].filter(([, value]) => value)
  return (
    <section aria-labelledby="h-betal" className={cx(card, 'flex flex-col gap-3.5 px-[22px] py-[18px]')}>
      <div className="flex flex-col gap-0.5">
        <h3 id="h-betal" className={heading}>Betal i nettbanken</h3>
        <span className={cx('text-[13px]', late ? 'text-negative-text' : 'text-muted')}>{voucherName(v)}{v.dueDate && ` ${late ? 'forfalt' : 'forfaller'} ${longDate(v.dueDate)}`}</span>
      </div>
      {detail.error && <Notice tone="red">{detail.error.message}</Notice>}
      <AccountWarning invoice={detail.data?.bankAccount} saved={s.bankAccount} />
      <div className="flex flex-wrap items-center gap-x-7 gap-y-3.5">
        <dl className="m-0 flex flex-wrap gap-x-7 gap-y-3.5">
          {items.map(([label, value]) => (
            <div key={label} className="flex flex-col gap-0.5">
              <dt className="text-[13px] text-muted">{label}</dt>
              <dd className="tnum m-0 text-base font-semibold whitespace-nowrap">{value}</dd>
            </div>
          ))}
        </dl>
        <MarkPaid v={v} variant="secondary" className="ml-auto" />
      </div>
    </section>
  )
}

function VoucherRow({ v, onOpen }: { v: VoucherSummary; onOpen: () => void }) {
  const status = voucherStatus(v)
  const amount = v.grossTotal === null ? '–' : kr(ore(v.grossTotal))
  const date = longDate(voucherDate(v))
  const due = v.dueDate ? longDate(v.dueDate) : undefined
  return (
    <li className="border-t border-subtle">
      <button type="button" onClick={onOpen} aria-label={`Åpne ${v.postingNumber ? voucherName(v) : 'bilag som må bokføres'}, ${amount}, ${status.text}`} className={docRowClass}>
        <DocCells
          nr={v.postingNumber ? voucherName(v) : 'Ikke bokført'}
          line={v.status === 'DRAFT' ? `Mottatt ${date}` : due ? `${date} · ${status.text === 'Forfalt' ? 'forfalt' : 'forfall'} ${due}` : date}
          date={date}
          due={due}
          amount={amount}
          status={<Chip tone={status.tone}>{status.text}</Chip>}
        />
      </button>
    </li>
  )
}

type Props = {
  s: SupplierRow
  accountName: (number: string | null) => string
  /** Bilag kan være slått av for foretaket */
  purchases: boolean
  busy: boolean
  error?: string
  onEdit: () => void
  onArchive: () => void
  onRestore: () => void
}

export function SupplierDetails({ s, accountName, purchases, busy, error, onEdit, onArchive, onRestore }: Props) {
  const [open, setOpen] = useState<string | null>(null)
  const drafts = s.archived ? [] : s.vouchers.filter((v) => v.status === 'DRAFT')
  const next = s.archived ? undefined : nextToPay(s)
  const shown = s.vouchers.find((v) => v.id === open)
  return (
    <>
      <div className={cx(card, 'flex flex-col gap-5 p-[22px]')}>
        <div className="flex flex-wrap items-start justify-between gap-3.5">
          <div className="flex min-w-0 flex-[1_1_220px] flex-col gap-1.5">
            <h2 id="valgt-leverandor" tabIndex={-1} className="m-0 text-[22px] leading-tight font-bold tracking-[-0.01em] wrap-anywhere outline-none">{s.name}</h2>
            <span className="flex flex-wrap items-center gap-2 text-[13px] text-muted">
              {s.orgNumber ? `Org.nr. ${formatOrg(s.orgNumber)}` : 'Uten norsk org.nr.'}
              {s.archived && <Chip>Arkivert</Chip>}
            </span>
          </div>
          <div className="flex flex-wrap gap-2">
            {s.archived ? (
              <Button disabled={busy} onClick={onRestore}>Hent tilbake</Button>
            ) : (
              <>
                <Button variant="secondary" onClick={onEdit}>Endre</Button>
                <MoreMenu label="Arkiver leverandøren" disabled={busy} onArchive={onArchive} />
              </>
            )}
          </div>
        </div>
        {error && <Notice tone="red"><span role="alert">{error}</span></Notice>}
        {drafts.length > 0 && (
          <div className="flex flex-wrap items-center gap-x-2.5 rounded-[10px] bg-subtle px-3.5 py-0.5 text-sm">
            {drafts.length} bilag må bokføres.
            <Link to={drafts.length === 1 ? `/bilag/${drafts[0].id}` : '/bilag'} className={textLink}>Gå gjennom</Link>
          </div>
        )}
        {hasBooked(s) && <Numbers items={numbers(s)} />}
      </div>

      {next && <PayCard key={next.id} s={s} v={next} />}

      {s.vouchers.length > 0 ? (
        <DocList title="Siste bilag" first="Bilag" all={<Link to="/bilag?fane=alle" className={textLink}>Se alle</Link>}>
          {s.vouchers.slice(0, 5).map((v) => <VoucherRow key={v.id} v={v} onOpen={() => setOpen(v.id)} />)}
        </DocList>
      ) : (
        purchases && !s.archived && (
          <section className={cx(card, 'flex flex-col gap-1.5 px-[22px] py-3.5')}>
            <h3 className={heading}>Ingen bilag ennå</h3>
            <p className="m-0 text-sm leading-normal text-body">
              Bilag fra leverandøren vises her når du har registrert dem i <Link to="/bilag" className="font-semibold">Bilag og kjøp</Link>.
            </p>
          </section>
        )
      )}
      <Facts facts={[['E-post', s.email ?? ''], ['Adresse', addressLine(s)], ['Kontonummer', accountText(s.bankAccount)], ['Vanlig kostnad', accountName(s.costAccount)]]} />
      {shown && <VoucherPanel s={s} v={shown} accountName={accountName} onClose={() => setOpen(null)} />}
    </>
  )
}
