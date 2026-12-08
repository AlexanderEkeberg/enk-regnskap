import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearchParams } from 'react-router'
import { formatOrg } from '../../api/business'
import { supplierQueryKey, suppliersApi } from '../../api/suppliers'
import { vouchersApi, type ExpenseAccount } from '../../api/vouchers'
import { AppShell } from '../components/AppShell'
import { BackToList, EmptyRegister, RegisterHeader, RegisterList, Totals } from '../components/Register'
import { Button, cx, Notice } from '../components/ui'
import { byImportance, hasBooked, overdue, toPay, withVouchers, type SupplierRow } from '../leverandorer/data'
import { SupplierDetails } from '../leverandorer/SupplierDetails'
import { SupplierForm } from '../leverandorer/SupplierForm'
import { kr, squash } from '../register'
import { useSession } from '../session'

type Filter = 'alle' | 'betales' | 'arkiverte'
/** `form`: «ny», «endre» eller lukket. `open`: kortet er valgt på smal skjerm. */
type View = { selected: string | null; filter: Filter; query: string; open: boolean; form: 'ny' | 'endre' | null }

const filters: Array<{ id: Filter; label: string; test: (s: SupplierRow) => boolean }> = [
  { id: 'alle', label: 'Alle', test: (s) => !s.archived },
  { id: 'betales', label: 'Må betales', test: (s) => !s.archived && toPay(s) > 0 },
  { id: 'arkiverte', label: 'Arkiverte', test: (s) => s.archived },
]
const inFilter = (list: SupplierRow[], id: Filter) => list.filter(filters.find((f) => f.id === id)!.test).sort(byImportance)

function Suppliers({ list, accountName, accounts }: { list: SupplierRow[]; accountName: (number: string | null) => string; accounts: ExpenseAccount[] }) {
  const client = useQueryClient()
  const session = useSession()
  // Gjøremålet på Oversikt åpner skjemaet med en gang
  const openNew = useSearchParams()[0].has('ny')
  // Valget låses ved åpning, så kortet ikke bytter når rekkefølgen endres
  const [view, setView] = useState<View>(() => ({ selected: inFilter(list, 'alle')[0]?.id ?? null, filter: 'alle', query: '', open: false, form: openNew ? 'ny' : null }))
  const { filter, query, form } = view
  const change = (v: Partial<View>) => setView((old) => ({ ...old, ...v }))

  const inView = inFilter(list, filter)
  const rows = inView.filter((s) => squash(s.name).includes(squash(query)) || (s.orgNumber ?? '').includes(squash(query)))
  const current = list.find((s) => s.id === view.selected) ?? inView[0]
  // Under 1024 px vises enten listen eller leverandøren
  const showRight = view.open || form !== null

  // På smal skjerm byttes hele innholdet, så fokus flyttes til leverandøren
  useEffect(() => {
    if (!view.open || form || window.matchMedia('(min-width: 1024px)').matches) return
    window.scrollTo(0, 0)
    document.getElementById('valgt-leverandor')?.focus()
  }, [view.open, form, view.selected])

  const pickFilter = (id: Filter) => {
    const next = inFilter(list, id)
    change({ filter: id, query: '', form: null, open: false, selected: next.some((s) => s.id === current?.id) ? current.id : (next[0]?.id ?? view.selected) })
  }
  const archive = useMutation({
    mutationFn: ({ id, archived }: { id: string; archived: boolean }) => (archived ? suppliersApi.archive(id) : suppliersApi.restore(id)),
    onSuccess: async (saved) => {
      await client.invalidateQueries({ queryKey: supplierQueryKey })
      change({ selected: saved.id, filter: saved.archived ? 'arkiverte' : 'alle', query: '' })
    },
  })
  const openForm = (next: 'ny' | 'endre') => {
    archive.reset()
    change({ form: next })
  }

  const formView = form && (
    <SupplierForm key={form === 'ny' ? 'ny' : current?.id} supplier={form === 'endre' ? current : undefined} accounts={accounts}
      onDone={(saved) => change({ selected: saved.id, form: null, filter: 'alle', query: '', open: true })} onCancel={() => change({ form: null })} />
  )
  const empty = list.length === 0
  const active = list.filter((s) => !s.archived)
  const late = active.reduce((n, s) => n + overdue(s), 0)
  const totals = [
    { label: 'Leverandører', value: String(active.length) },
    { label: 'Å betale', value: kr(active.reduce((n, s) => n + toPay(s), 0)) },
    { label: 'Forfalt', value: kr(late), red: late > 0 },
  ]

  return (
    <>
      <div className={cx('flex flex-col gap-5', showRight && !empty && 'max-lg:hidden')}>
        <RegisterHeader title="Leverandører" sub="Bedrifter du kjøper fra og får regninger av" actions={!empty && !form && <Button className="px-[18px]" onClick={() => openForm('ny')}>+ Ny leverandør</Button>} />
        {list.some(hasBooked) && <Totals items={totals} />}
      </div>

      {empty ? (
        formView || (
          <EmptyRegister
            title="Ingen leverandører ennå"
            text="Du ser hva du skal betale, og når det forfaller. Nye leverandører kan også legges til når du registrerer et bilag."
            action="Legg til din første leverandør"
            onAdd={() => openForm('ny')}
          />
        )
      ) : (
        <div className="flex items-start gap-5">
          <RegisterList
            what="leverandører"
            className={showRight ? 'max-lg:hidden' : undefined}
            tools={list.length > 1}
            query={query}
            onQuery={(q) => change({ query: q })}
            filters={filters}
            filter={filter}
            onFilter={pickFilter}
            items={rows.map((s) => ({ id: s.id, name: s.name, sub: accountName(s.costAccount) || (s.orgNumber ? `Org.nr. ${formatOrg(s.orgNumber)}` : 'Uten norsk org.nr.'), amount: toPay(s) ? kr(toPay(s)) : undefined, late: overdue(s) > 0 }))}
            selected={form ? null : (current?.id ?? null)}
            onPick={(id) => { archive.reset(); change({ selected: id, form: null, open: true }) }}
            emptyText={filter === 'betales' ? 'Alt er betalt' : filter === 'arkiverte' ? 'Ingen arkiverte leverandører' : 'Ingen aktive leverandører'}
          />

          <section aria-label="Valgt leverandør" className={cx('flex min-w-0 flex-1 flex-col gap-4', !showRight && 'max-lg:hidden')}>
            <BackToList onClick={() => change({ open: false, form: null })}>Alle leverandører</BackToList>
            {formView ||
              (current && (
                <SupplierDetails
                  key={current.id}
                  s={current}
                  accountName={accountName}
                  purchases={session.vouchers}
                  busy={archive.isPending}
                  error={archive.error?.message}
                  onEdit={() => openForm('endre')}
                  onArchive={() => archive.mutate({ id: current.id, archived: true })}
                  onRestore={() => archive.mutate({ id: current.id, archived: false })}
                />
              ))}
          </section>
        </div>
      )}
    </>
  )
}

export default function Leverandorer() {
  const session = useSession()
  const suppliers = useQuery({ queryKey: [...supplierQueryKey, true], queryFn: () => suppliersApi.list(true) })
  const vouchers = useQuery({ queryKey: ['vouchers'], queryFn: vouchersApi.list, enabled: session.vouchers })
  const accounts = useQuery({ queryKey: ['vouchers', 'accounts'], queryFn: vouchersApi.accounts, enabled: session.vouchers })
  const error = suppliers.error ?? vouchers.error ?? accounts.error
  const ready = suppliers.data && ((vouchers.data && accounts.data) || !session.vouchers)
  const accountName = (number: string | null) => accounts.data?.find((a) => a.number === number)?.name ?? ''
  return (
    <AppShell active="leverandorer" demo={false}>
      {ready
        ? <Suppliers list={withVouchers(suppliers.data, vouchers.data ?? [])} accountName={accountName} accounts={accounts.data ?? []} />
        : <RegisterHeader title="Leverandører" sub="Bedrifter du kjøper fra og får regninger av" />}
      {error ? <Notice tone="red"><span role="alert">{error.message}</span></Notice> : !ready && <p role="status" className="m-0 text-sm text-muted">Henter leverandører …</p>}
    </AppShell>
  )
}
