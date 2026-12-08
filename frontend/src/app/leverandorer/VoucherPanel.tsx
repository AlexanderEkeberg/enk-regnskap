import { useEffect, useRef, useState, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { vouchersApi, type Voucher } from '../../api/vouchers'
import { CompanyName } from '../components/CompanyName'
import { Icon } from '../components/Icon'
import { buttonClass, Chip, Notice } from '../components/ui'
import { kr, longDate, ore } from '../register'
import { accountText, isUnpaid, voucherDate, voucherName, voucherStatus, type SupplierRow, type VoucherSummary } from './data'
import { AccountWarning } from './AccountWarning'
import { MarkPaid } from './MarkPaid'

/** Første side av originalen som bilde laget på serveren. Uten bilde (EHF) vises innholdet som et ark. */
function Preview({ s, v, data, costs }: { s: SupplierRow; v: VoucherSummary; data?: Voucher; costs: string }) {
  const [failed, setFailed] = useState(false)
  const pdf = v.contentType === 'application/pdf'
  const pages = useQuery({ queryKey: ['voucher-preview', v.id], queryFn: () => vouchersApi.preview(v.id), enabled: pdf, staleTime: Infinity })
  const src = v.contentType.startsWith('image/') ? vouchersApi.fileUrl(v.id) : pages.data?.pages ? vouchersApi.previewPageUrl(v.id, 1) : null
  let content: ReactNode
  if (pdf && pages.isPending) content = <p role="status" className="m-0 text-center text-[13px] text-muted">Henter bilaget …</p>
  else if (src && !failed) content = <img src={src} alt="Forhåndsvisning av bilaget" onError={() => setFailed(true)} className="block h-auto w-full bg-white shadow-md" />
  else {
    const total = v.grossTotal === null ? '–' : kr(ore(v.grossTotal))
    const lines = data?.lines.length ? data.lines.map((l) => [l.description || costs || 'Kjøp', l.gross === null ? '–' : kr(ore(l.gross))]) : [[costs || 'Kjøp', total]]
    content = (
      <div role="group" aria-label="Innholdet i bilaget" className="flex flex-col gap-[18px] bg-white p-6 text-[13px] shadow-md">
        <div className="flex justify-between gap-3"><b className="text-[15px]">{s.name}</b><span className="text-muted">Faktura</span></div>
        <div className="flex flex-col gap-1 text-body"><span>Til: <CompanyName /></span><span>Dato: {longDate(voucherDate(v))}</span></div>
        <div className="flex flex-col gap-2 border-y border-line py-3">
          {lines.map(([text, amount], i) => <div key={i} className="flex justify-between gap-3"><span className="wrap-anywhere">{text}</span><span className="whitespace-nowrap">{amount}</span></div>)}
        </div>
        <div className="flex justify-between gap-3 text-[15px] font-bold"><span>Sum</span><span>{total}</span></div>
      </div>
    )
  }
  return <div className="rounded-xl bg-subtle p-5">{content}</div>
}

type Props = { s: SupplierRow; v: VoucherSummary; accountName: (number: string | null) => string; onClose: () => void }

/** Bilaget i et panel fra høyre. Krysset, Escape og et klikk utenfor lukker det. */
export function VoucherPanel({ s, v, accountName, onClose }: Props) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const el = ref.current
    if (el && !el.open) el.showModal()
    return () => el?.close()
  }, [])
  const detail = useQuery({ queryKey: ['vouchers', v.id], queryFn: () => vouchersApi.get(v.id) })
  const status = voucherStatus(v)
  const unpaid = isUnpaid(v)
  const costs = [...new Set(detail.data?.lines.map((l) => accountName(l.account)))].filter(Boolean).join(', ')
  const facts = [
    ['Beløp', v.grossTotal !== null && kr(ore(v.grossTotal))],
    ['Kostnad', costs],
    ['Dato', longDate(voucherDate(v))],
    ['Forfall', v.dueDate && longDate(v.dueDate)],
    ['Betalt', v.paidDate && longDate(v.paidDate)],
    ['Kontonummer', unpaid && detail.data && accountText(detail.data.bankAccount ?? s.bankAccount)],
    ['KID', unpaid && detail.data?.kid],
  ].filter(([, value]) => value)
  return (
    <dialog
      ref={ref}
      aria-labelledby="bilag-tittel"
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
      onClick={(e) => e.target === e.currentTarget && onClose()}
      className="m-0 ml-auto h-dvh max-h-none w-[min(480px,100vw)] max-w-none overflow-y-auto border-0 bg-white p-0 text-ink shadow-xl backdrop:bg-ink/30"
    >
      <div className="flex min-h-full flex-col gap-5 p-6">
        <div className="flex items-start gap-3">
          <div className="flex min-w-0 flex-1 flex-col items-start gap-1.5">
            <h2 id="bilag-tittel" className="m-0 text-[22px] font-bold tracking-[-0.01em]">{v.postingNumber ? voucherName(v) : 'Nytt bilag'}</h2>
            <Chip tone={status.tone}>{status.text}</Chip>
          </div>
          <button type="button" aria-label="Lukk" onClick={onClose} className="-mt-2 -mr-2 flex size-11 cursor-pointer items-center justify-center rounded-[10px] bg-transparent text-body hover:bg-canvas">
            <Icon name="lukk" size={18} strokeWidth={2} />
          </button>
        </div>

        <Preview s={s} v={v} data={detail.data} costs={costs} />
        {detail.error && <Notice tone="red">{detail.error.message}</Notice>}

        <dl className="m-0 grid grid-cols-2 gap-x-5 gap-y-3.5 text-sm">
          {facts.map(([label, value]) => (
            <div key={String(label)} className="flex min-w-0 flex-col gap-0.5">
              <dt className="text-[13px] text-muted">{label}</dt>
              <dd className="m-0 wrap-anywhere">{value}</dd>
            </div>
          ))}
        </dl>

        {unpaid && <AccountWarning invoice={detail.data?.bankAccount} saved={s.bankAccount} />}
        <div className="flex flex-wrap gap-2">
          {unpaid && <MarkPaid v={v} />}
          <Link to={`/bilag/${v.id}`} className={buttonClass('secondary')}>{v.status === 'DRAFT' ? 'Gå gjennom og bokfør' : 'Åpne i Bilag og kjøp'}</Link>
        </div>
      </div>
    </dialog>
  )
}
