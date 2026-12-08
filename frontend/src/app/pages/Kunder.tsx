import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearchParams } from 'react-router'
import { customersApi } from '../../api/business'
import { invoicesApi } from '../../api/invoices'
import { AppShell } from '../components/AppShell'
import { BackToList, EmptyRegister, RegisterHeader, RegisterList, Totals } from '../components/Register'
import { Button, cx, Notice } from '../components/ui'
import { CustomerDetails } from '../kunder/CustomerDetails'
import { CustomerForm } from '../kunder/CustomerForm'
import { byImportance, hasSent, outstanding, overdue, withInvoices, type CustomerRow } from '../kunder/data'
import { kr, squash } from '../register'
import { useSession } from '../session'

type Filter = 'alle' | 'skylder' | 'arkiverte'
/** `form`: «ny», «endre» eller lukket. `open`: kortet er valgt på smal skjerm. */
type View = { selected: string | null; filter: Filter; query: string; open: boolean; form: 'ny' | 'endre' | null }

const filters: Array<{ id: Filter; label: string; test: (c: CustomerRow) => boolean }> = [
  { id: 'alle', label: 'Alle', test: (c) => !c.archived },
  { id: 'skylder', label: 'Skylder penger', test: (c) => !c.archived && outstanding(c) > 0 },
  { id: 'arkiverte', label: 'Arkiverte', test: (c) => c.archived },
]
const inFilter = (list: CustomerRow[], id: Filter) => list.filter(filters.find((f) => f.id === id)!.test).sort(byImportance)

function Customers({ list }: { list: CustomerRow[] }) {
  const client = useQueryClient()
  const session = useSession()
  // Gjøremålet på Oversikt åpner skjemaet med en gang
  const openNew = useSearchParams()[0].has('ny')
  // Valget låses ved åpning, så kortet ikke bytter når rekkefølgen endres
  const [view, setView] = useState<View>(() => ({ selected: inFilter(list, 'alle')[0]?.id ?? null, filter: 'alle', query: '', open: false, form: openNew ? 'ny' : null }))
  const { filter, query, form } = view
  const change = (v: Partial<View>) => setView((old) => ({ ...old, ...v }))

  const inView = inFilter(list, filter)
  const rows = inView.filter((c) => squash(c.name).includes(squash(query)) || (c.orgNumber ?? '').includes(squash(query)))
  const current = list.find((c) => c.id === view.selected) ?? inView[0]
  // Under 1024 px vises enten listen eller kunden
  const showRight = view.open || form !== null

  // På smal skjerm byttes hele innholdet, så fokus flyttes til kunden
  useEffect(() => {
    if (!view.open || form || window.matchMedia('(min-width: 1024px)').matches) return
    window.scrollTo(0, 0)
    document.getElementById('valgt-kunde')?.focus()
  }, [view.open, form, view.selected])

  const pickFilter = (id: Filter) => {
    const next = inFilter(list, id)
    change({ filter: id, query: '', form: null, open: false, selected: next.some((c) => c.id === current?.id) ? current.id : (next[0]?.id ?? view.selected) })
  }
  const archive = useMutation({
    mutationFn: ({ id, archived }: { id: string; archived: boolean }) => (archived ? customersApi.archive(id) : customersApi.restore(id)),
    onSuccess: async (saved) => {
      await client.invalidateQueries({ queryKey: ['customers'] })
      change({ selected: saved.id, filter: saved.archived ? 'arkiverte' : 'alle', query: '' })
    },
  })
  const openForm = (next: 'ny' | 'endre') => {
    archive.reset()
    change({ form: next })
  }

  const formView = form && (
    <CustomerForm key={form === 'ny' ? 'ny' : current?.id} customer={form === 'endre' ? current : undefined}
      onDone={(saved) => change({ selected: saved.id, form: null, filter: 'alle', query: '', open: true })} onCancel={() => change({ form: null })} />
  )
  const empty = list.length === 0
  const active = list.filter((c) => !c.archived)
  const late = active.reduce((n, c) => n + overdue(c), 0)
  const totals = [
    { label: 'Kunder', value: String(active.length) },
    { label: 'Utestående', value: kr(active.reduce((n, c) => n + outstanding(c), 0)) },
    { label: 'Forfalt', value: kr(late), red: late > 0 },
  ]

  return (
    <>
      <div className={cx('flex flex-col gap-5', showRight && !empty && 'max-lg:hidden')}>
        <RegisterHeader title="Kunder" sub="Personer og bedrifter du sender faktura til" actions={!empty && !form && <Button className="px-[18px]" onClick={() => openForm('ny')}>+ Ny kunde</Button>} />
        {list.some(hasSent) && <Totals items={totals} />}
      </div>

      {empty ? (
        formView || (
          <EmptyRegister
            title="Ingen kunder ennå"
            text="Legg inn en kunde én gang. Så er alt klart når du skal sende faktura, og du ser hvem som skylder deg penger."
            action="Legg til din første kunde"
            onAdd={() => openForm('ny')}
          />
        )
      ) : (
        <div className="flex items-start gap-5">
          <RegisterList
            what="kunder"
            className={showRight ? 'max-lg:hidden' : undefined}
            tools={list.length > 1}
            query={query}
            onQuery={(q) => change({ query: q })}
            filters={filters}
            filter={filter}
            onFilter={pickFilter}
            items={rows.map((c) => ({ id: c.id, name: c.name, sub: c.kind === 'BUSINESS' ? 'Bedrift' : 'Privatperson', amount: outstanding(c) ? kr(outstanding(c)) : undefined, late: overdue(c) > 0 }))}
            selected={form ? null : (current?.id ?? null)}
            onPick={(id) => { archive.reset(); change({ selected: id, form: null, open: true }) }}
            emptyText={filter === 'skylder' ? 'Ingen skylder deg penger' : filter === 'arkiverte' ? 'Ingen arkiverte kunder' : 'Ingen aktive kunder'}
          />

          <section aria-label="Valgt kunde" className={cx('flex min-w-0 flex-1 flex-col gap-4', !showRight && 'max-lg:hidden')}>
            <BackToList onClick={() => change({ open: false, form: null })}>Alle kunder</BackToList>
            {formView ||
              (current && (
                <CustomerDetails
                  key={current.id}
                  c={current}
                  invoicing={session.invoices}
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

export default function Kunder() {
  const session = useSession()
  const customers = useQuery({ queryKey: ['customers', true], queryFn: () => customersApi.list(true) })
  const invoices = useQuery({ queryKey: ['invoices'], queryFn: invoicesApi.list, enabled: session.invoices })
  const error = customers.error ?? invoices.error
  const ready = customers.data && (invoices.data || !session.invoices)
  return (
    <AppShell active="kunder" demo={false}>
      {ready
        ? <Customers list={withInvoices(customers.data, invoices.data ?? [])} />
        : <RegisterHeader title="Kunder" sub="Personer og bedrifter du sender faktura til" />}
      {error ? <Notice tone="red"><span role="alert">{error.message}</span></Notice> : !ready && <p role="status" className="m-0 text-sm text-muted">Henter kunder …</p>}
    </AppShell>
  )
}
