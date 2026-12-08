import { useState, type ReactNode } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { accountingApi, type VatOverview } from '../../api/accounting'
import { Dialog } from '../components/Dialog'
import { Icon } from '../components/Icon'
import { Button, cx, inputClass, Notice } from '../components/ui'
import { kr, MvaStatus, shortMonths } from '../vat'

/** Valg brukeren sjelden trenger. Lukket til noen åpner det. */
export function Quiet({ title, children }: { title: string; children: ReactNode }) {
  return (
    <details className="group text-sm">
      <summary className="flex min-h-11 cursor-pointer list-none items-center gap-2 font-medium text-body hover:text-ink [&::-webkit-details-marker]:hidden">
        <Icon name="ned" size={15} strokeWidth={2.2} className="shrink-0 -rotate-90 text-muted transition-transform group-open:rotate-0" />{title}
      </summary>
      <div className="flex max-w-[640px] flex-col gap-3 pt-1 pb-4 pl-[23px]">{children}</div>
    </details>
  )
}

function Amount({ value }: { value: number | string }) {
  return <span className="tnum min-w-[92px] text-right whitespace-nowrap">{kr(Math.abs(Number(value)))}{Number(value) < 0 && <span className="block text-xs text-positive-text">til gode</span>}</span>
}

export function YearSum({ overview }: { overview: VatOverview }) {
  if (overview.annual) return null
  return (
    <Quiet title={`Summen for hele ${overview.year}`}>
      <ul className="m-0 list-none rounded-xl border border-line bg-white px-4 py-1">
        {overview.terms.map((t) => (
          <li key={t.term} className="flex items-center gap-3 border-t border-subtle py-2.5 first:border-t-0">
            <span className="min-w-0 flex-1">{shortMonths(t.term)}</span>
            {(overview.vatRegistered || t.status === 'DELIVERED') && <MvaStatus of={t} />}
            <Amount value={t.payable} />
          </li>
        ))}
        {([['Utgående MVA', overview.outputVat], ['Inngående MVA', -Number(overview.inputVat)]] as const).map(([label, value], i) => (
          <li key={label} className={cx('flex justify-between gap-3 pt-2.5', i === 0 ? 'border-t-2 border-ink' : 'pb-2.5')}><span>{label}</span><span className="tnum whitespace-nowrap">{kr(value)}</span></li>
        ))}
        <li className="flex justify-between gap-3 border-t border-subtle py-3 font-bold"><span>Hele {overview.year}</span><Amount value={overview.payable} /></li>
      </ul>
    </Quiet>
  )
}

/** Hvor ofte foretaket leverer. Skatteetaten bestemmer, så brukeren må ha fått innvilget årstermin først. */
export function TermChoice({ overview }: { overview: VatOverview }) {
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const thisYear = Number(overview.today.slice(0, 4))
  const annual = !overview.annual
  const save = useMutation({
    mutationFn: (fromYear: number) => accountingApi.chooseVatTerms({ annual, fromYear }),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: ['accounting'] })
      setOpen(false)
    },
  })
  return (
    <Quiet title={overview.annual ? 'Du leverer én gang i året. Vil du bytte?' : 'Du leverer annenhver måned. Vil du bytte?'}>
      <span className="leading-normal text-body">{annual ? 'Skatteetaten må ha godkjent at du leverer én gang i året. Da er fristen 10. mars året etter.' : 'Da leverer du seks meldinger i året i stedet for én.'}</span>
      <Button variant="secondary" className="self-start" onClick={() => { save.reset(); setOpen(true) }}>{annual ? 'Bytt til årstermin' : 'Bytt til annenhver måned'}</Button>
      {open && (
        <Dialog title={annual ? 'Bytt til årstermin' : 'Bytt til annenhver måned'} onClose={() => setOpen(false)}
          sub={annual ? 'Bytt bare hvis Skatteetaten har innvilget årstermin. Da leverer du én melding for hele året, med frist 10. mars.' : 'Da leverer du seks meldinger i året.'}>
          <form className="flex flex-col gap-4" onSubmit={(e) => { e.preventDefault(); save.mutate(Number(new FormData(e.currentTarget).get('fromYear'))) }}>
            <label className="flex flex-col gap-1.5 text-sm font-medium">Fra og med
              <select name="fromYear" defaultValue={Math.min(Math.max(overview.year, thisYear - 1), thisYear + 1)} className={inputClass}>
                {[thisYear - 1, thisYear, thisYear + 1].map((y) => <option key={y} value={y}>{y}</option>)}
              </select>
            </label>
            {save.isError && <Notice tone="red">{save.error.message}</Notice>}
            <div className="flex flex-wrap gap-2"><Button type="submit" disabled={save.isPending}>Lagre</Button><Button variant="secondary" onClick={() => setOpen(false)}>Avbryt</Button></div>
          </form>
        </Dialog>
      )}
    </Quiet>
  )
}
