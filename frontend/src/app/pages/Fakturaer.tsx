import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link as RouterLink, useSearchParams } from 'react-router'
import { formatKr } from '../../api/business'
import { formatDate } from '../../api/accounting'
import { deliveryLabel, invoicesApi } from '../../api/invoices'
import { invoiceStatus, type InvoiceStatusText } from '../invoiceStatus'
import { SystemNotice } from '../../pages/SystemNotice'
import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Icon } from '../components/Icon'
import { Button, Chip, PageHeader, PillTabs, TableCard, td, th } from '../components/ui'

type Filter = 'alle' | InvoiceStatusText
const filters: Filter[] = ['alle', 'Utkast', 'Sendt', 'Forfalt', 'Betalt', 'Kreditert', 'Kreditnota']

export default function Fakturaer() {
  const [filter, setFilter] = useState<Filter>('alle')
  // Søkeknappen på Oversikt åpner siden med markøren i søkefeltet. Fra en kunde er navnet fylt inn.
  const startSearch = useSearchParams()[0].get('sok')
  const focusSearch = startSearch !== null
  const [search, setSearch] = useState(startSearch ?? '')
  const invoices = useQuery({ queryKey: ['invoices'], queryFn: invoicesApi.list })
  const all = invoices.data ?? []
  const q = search.trim().toLowerCase()
  const rows = all.filter((r) =>
    (filter === 'alle' || invoiceStatus(r).text === filter) &&
    (!q || r.customerName.toLowerCase().includes(q) || (r.number ?? '').includes(q) || Number(r.total).toFixed(2).includes(q.replace(/\s/g, '').replace(',', '.'))))

  return (
    <AppShell active="fakturaer" demo={false}>
      <PageHeader eyebrow={<CompanyName />} title="Fakturaer" actions={<Button to="ny-faktura" className="px-[18px]">+ Ny faktura</Button>} />

      {invoices.isError ? (
        <SystemNotice inline error={invoices.error} retry={() => void invoices.refetch()} />
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <PillTabs label="Filtrer fakturaer" value={filter} onChange={setFilter}
              tabs={filters.map((f) => ({ id: f, label: f === 'alle' ? 'Alle' : f, count: f === 'alle' ? all.length : all.filter((r) => invoiceStatus(r).text === f).length }))} />
            <label className="flex min-h-11 min-w-64 items-center gap-2 rounded-[10px] border border-line-strong bg-white px-3 text-muted">
              <Icon name="sok" size={16} strokeWidth={2} />
              <span className="sr-only">Søk</span>
              <input type="search" autoFocus={focusSearch} value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Søk kunde, nr. eller beløp"
                className="flex-1 border-0 bg-transparent text-sm text-ink outline-0" />
            </label>
          </div>

          <TableCard minWidth={640}>
            <thead>
              <tr className="bg-head">
                <th className={th}>Nr.</th>
                <th className={th}>Kunde</th>
                <th className={`${th} hidden lg:table-cell`}>Fakturadato</th>
                <th className={th}>Forfall</th>
                <th className={`${th} text-right`}>Beløp inkl. MVA</th>
                <th className={th}>Status</th>
                <th className={th}>Levering</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => {
                const st = invoiceStatus(r)
                const lev = deliveryLabel(r.delivery, r.deliveryStatus)
                return (
                  <tr key={r.id} className="border-t border-subtle hover:bg-canvas">
                    <td className={`${td} font-semibold`}>
                      <RouterLink to={`/fakturaer/${r.id}`} className="text-ink no-underline hover:underline">{r.number ?? 'Utkast'}</RouterLink>
                    </td>
                    <td className={`${td} !whitespace-normal wrap-anywhere`}>{r.customerName}</td>
                    <td className={`${td} hidden text-body lg:table-cell`}>{formatDate(r.issueDate)}</td>
                    <td className={`${td} text-body`}>{r.kind === 'CREDIT_NOTE' ? '–' : formatDate(r.dueDate)}</td>
                    <td className={`${td} tnum text-right`}>{r.kind === 'CREDIT_NOTE' ? '−' : ''}{formatKr(r.total)}</td>
                    <td className={td}><Chip tone={st.tone}>{st.text}</Chip></td>
                    <td className={td}>{r.deliveryStatus ? <Chip tone={lev.tone}>{lev.text}</Chip> : <span className="text-muted">–</span>}</td>
                  </tr>
                )
              })}
              {invoices.isLoading && <tr><td colSpan={7} className={`${td} text-muted`} role="status">Henter fakturaer …</td></tr>}
              {!invoices.isLoading && rows.length === 0 && (
                <tr><td colSpan={7} className={`${td} text-muted`}>{all.length === 0 ? 'Ingen fakturaer ennå. Trykk «+ Ny faktura» for å lage den første.' : 'Ingen fakturaer passer filteret.'}</td></tr>
              )}
            </tbody>
          </TableCard>
          <p className="m-0 text-[13px] text-muted">Utstedte fakturaer kan ikke endres. Feil rettes med kreditnota.</p>
        </>
      )}
    </AppShell>
  )
}
