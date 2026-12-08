import { useQuery } from '@tanstack/react-query'
import { supplierQueryKey, suppliersApi } from '../../api/suppliers'
import { vouchersApi, type VoucherSummary } from '../../api/vouchers'
import { useSession } from '../session'
import { accountText, isUnpaid } from './data'

/**
 * Kontonummer og KID for et bokført bilag, likt på Leverandører og Bilag og kjøp.
 * Står det ikke noe kontonummer på fakturaen, brukes det som er lagret på leverandøren, men bare til den er betalt.
 */
export function usePaymentInfo(v: VoucherSummary) {
  const session = useSession()
  const unpaid = isUnpaid(v)
  const booked = unpaid || v.status === 'PAID' || v.status === 'REVERSED'
  const detail = useQuery({ queryKey: ['vouchers', v.id], queryFn: () => vouchersApi.get(v.id), enabled: booked })
  const suppliers = useQuery({ queryKey: [...supplierQueryKey, true], queryFn: () => suppliersApi.list(true), enabled: session.suppliers && unpaid })
  const saved = (unpaid && suppliers.data?.find((s) => s.id === v.supplierId)?.bankAccount) || null
  const invoice = detail.data?.bankAccount ?? null
  const account = detail.data ? invoice ?? saved : null
  return { error: detail.error ?? suppliers.error, invoice, saved, otherAccount: Boolean(invoice && saved && invoice !== saved), account: account && accountText(account), kid: detail.data?.kid ?? null }
}
