import { useRef, useState, type FormEvent } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { formatOrg } from '../../api/business'
import { supplierQueryKey, suppliersApi, type Supplier, type SupplierInput } from '../../api/suppliers'
import type { ExpenseAccount } from '../../api/vouchers'
import { Icon } from '../components/Icon'
import { LookupMessage } from '../components/Register'
import { Button, cx, Field, inputClass, Notice } from '../components/ui'
import { accountGroups } from '../kontoforslag'
import { typeOrg, useRegistryLookup } from '../register'
import { accountText } from './data'

type Props = { supplier?: Supplier; /** Lest fra fakturaen, til en ny leverandør */ start?: { name: string; orgNumber: string | null }; /** Vises i en dialog, som har egen ramme og tittel */ plain?: boolean; accounts: ExpenseAccount[]; onDone: (saved: Supplier) => void; onCancel: () => void }

/** Ny eller endret leverandør. Org.nr. er første felt, men kan hoppes over. */
export function SupplierForm({ supplier, start, plain, accounts, onDone, onCancel }: Props) {
  const client = useQueryClient()
  const [fields, setFields] = useState({
    name: supplier?.name ?? start?.name ?? '', org: formatOrg(supplier?.orgNumber ?? start?.orgNumber ?? null), email: supplier?.email ?? '', address: supplier?.addressLine ?? '',
    zip: supplier?.postalCode ?? '', city: supplier?.city ?? '', account: accountText(supplier?.bankAccount ?? null), cost: supplier?.costAccount ?? '',
  })
  const [more, setMore] = useState(false)
  const [error, setError] = useState(false)
  const nameRef = useRef<HTMLInputElement>(null)

  type Fields = typeof fields
  const set = (change: Partial<Fields>) => setFields((f) => ({ ...f, ...change }))
  const text = (key: keyof Fields) => ({
    value: fields[key],
    onChange: (e: { target: { value: string } }) => set({ [key]: e.target.value }),
  })
  const registry = useRegistryLookup(suppliersApi.lookup, (found) =>
    setFields((f) => ({ ...f, name: found.name, ...(found.addressLine || found.city ? { address: found.addressLine ?? '', zip: found.postalCode ?? '', city: found.city ?? '' } : {}) })))
  const changeOrg = (value: string) => {
    const org = typeOrg(value)
    set({ org })
    if (org !== fields.org) registry.run(org)
  }

  const save = useMutation({
    mutationFn: (input: SupplierInput) => (supplier ? suppliersApi.update(supplier.id, { ...input, version: supplier.version }) : suppliersApi.create(input)),
    onSuccess: async (saved) => {
      await client.invalidateQueries({ queryKey: supplierQueryKey })
      onDone(saved)
    },
  })
  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (save.isPending) return
    if (!fields.name.trim()) {
      setError(true)
      nameRef.current?.focus()
      return
    }
    const value = (v: string) => v.trim() || null
    save.mutate({
      name: fields.name.trim(), orgNumber: value(fields.org), email: value(fields.email), addressLine: value(fields.address),
      postalCode: value(fields.zip), city: value(fields.city), bankAccount: value(fields.account), costAccount: value(fields.cost),
    })
  }

  const title = supplier ? 'Endre leverandør' : 'Ny leverandør'
  const nameError = error && !fields.name.trim()
  return (
    <form onSubmit={submit} noValidate aria-label={title} className={cx('box-border flex w-full flex-col gap-[18px]', !plain && 'max-w-[720px] rounded-[18px] bg-white p-[22px] shadow-card')}>
      {!plain && <h2 className="m-0 text-[22px] font-bold tracking-[-0.01em]">{title}</h2>}

      <div className="flex flex-col gap-2.5">
        <div className="max-w-[260px]">
          <Field label="Organisasjonsnummer" inputMode="numeric" placeholder="9 siffer" value={fields.org} onChange={(e) => changeOrg(e.target.value)} />
        </div>
        {!fields.org && <span className="text-[13px] text-muted">Utenlandsk leverandør uten norsk org.nr.? Hopp over dette og skriv inn navnet.</span>}
        <LookupMessage lookup={registry.state} />
      </div>

      <div className="grid grid-cols-2 gap-4">
        <label className="col-span-2 flex flex-col gap-1.5 text-sm font-medium">
          Navn
          <input
            ref={nameRef}
            {...text('name')}
            aria-invalid={nameError}
            aria-describedby={nameError ? 'navn-feil' : undefined}
            className="box-border min-h-11 w-full rounded-[10px] border border-line-strong bg-white px-3 text-sm font-normal outline-none focus:border-brand focus:ring-3 focus:ring-brand/15 aria-invalid:border-negative"
          />
          {nameError && <span id="navn-feil" role="alert" className="text-[13px] font-normal text-negative-text">Skriv inn navnet på leverandøren.</span>}
        </label>
        <div className="col-span-2"><Field label="E-post" type="email" {...text('email')} /></div>
        <Field label="Adresse" {...text('address')} />
        <div className="grid grid-cols-[90px_minmax(0,1fr)] gap-3">
          <Field label="Postnr." inputMode="numeric" maxLength={10} {...text('zip')} />
          <Field label="Sted" {...text('city')} />
        </div>
      </div>

      <div className="border-t border-line pt-1.5">
        <button type="button" aria-expanded={more} onClick={() => setMore(!more)} className="flex min-h-12 w-full cursor-pointer items-center gap-2.5 bg-transparent text-left text-sm">
          <b className="font-semibold">Flere valg</b>
          <span className="flex-1 text-muted">Kontonummer og vanlig kostnad</span>
          <Icon name="ned" size={18} strokeWidth={2} className={more ? 'rotate-180' : undefined} />
        </button>
        {more && (
          <div className="grid grid-cols-2 gap-4 pt-2">
            <Field label="Kontonummer" inputMode="numeric" placeholder="11 siffer" {...text('account')} />
            {(accounts.length > 0 || fields.cost) && (
              <label className="flex flex-col gap-1.5 text-sm font-medium">
                Vanlig kostnad
                <select {...text('cost')} className={cx(inputClass, 'px-2.5')}>
                  <option value="">Ikke valgt</option>
                  {fields.cost && !accounts.some((a) => a.number === fields.cost) && <option value={fields.cost}>{fields.cost}</option>}
                  {accountGroups.map(([label, inGroup]) => (
                    <optgroup key={label} label={label}>
                      {accounts.filter((a) => inGroup(Number(a.number))).map((a) => <option key={a.number} value={a.number}>{a.name}</option>)}
                    </optgroup>
                  ))}
                </select>
              </label>
            )}
          </div>
        )}
      </div>

      {save.error && <Notice tone="red"><span role="alert">{save.error.message}</span></Notice>}
      <div className="flex gap-2">
        <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Lagrer …' : 'Lagre leverandør'}</Button>
        <Button variant="secondary" disabled={save.isPending} onClick={onCancel}>Avbryt</Button>
      </div>
    </form>
  )
}
