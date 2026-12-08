import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { vouchersApi } from '../../api/vouchers'
import { Button, cx, Field, Notice } from '../components/ui'
import { today } from '../register'
import { AccountCheck } from './AccountWarning'
import type { VoucherSummary } from './data'
import { usePaymentInfo } from './paymentInfo'
import { plainAmount } from '../valuta'

/** Betalingen bokføres og kan ikke endres etterpå, så datoen må bekreftes først */
export function MarkPaid({ v, variant, className }: { v: VoucherSummary; variant?: 'secondary'; className?: string }) {
  const client = useQueryClient()
  const [asking, setAsking] = useState(false)
  const [date, setDate] = useState(today)
  const [checked, setChecked] = useState(false)
  const [amount, setAmount] = useState('')
  const { otherAccount } = usePaymentInfo(v)
  const pay = useMutation({
    mutationFn: () => vouchersApi.pay(v.id, date, checked, v.currency ? plainAmount(amount) : null),
    onSuccess: (result) => {
      client.setQueryData(['vouchers', v.id], result)
      void client.invalidateQueries({ queryKey: ['vouchers'], exact: true })
      void client.invalidateQueries({ queryKey: ['accounting'] })
    },
  })
  if (!asking) return <Button variant={variant} className={className} onClick={() => setAsking(true)}>Marker som betalt</Button>
  return (
    <div role="group" aria-label="Marker som betalt" className={cx('flex flex-wrap items-end gap-2', className)}>
      {otherAccount && <AccountCheck checked={checked} onChange={setChecked} />}
      <Field label="Når betalte du?" type="date" autoFocus min={v.invoiceDate ?? undefined} max={today()} value={date} onChange={(e) => setDate(e.target.value)} />
      {v.currency && <Field label="Trukket fra kontoen (kr)" inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} />}
      <Button disabled={pay.isPending || !date || (Boolean(v.currency) && !amount.trim()) || (otherAccount && !checked)} onClick={() => pay.mutate()}>{pay.isPending ? 'Lagrer …' : 'Bokfør betaling'}</Button>
      <Button variant="secondary" disabled={pay.isPending} onClick={() => { pay.reset(); setChecked(false); setAsking(false) }}>Avbryt</Button>
      {pay.error && <Notice tone="red" className="w-full"><span role="alert">{pay.error.message}</span></Notice>}
    </div>
  )
}
