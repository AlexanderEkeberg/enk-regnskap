import { useRef, useState, type FormEvent } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { customersApi, formatOrg, type Customer, type CustomerInput, type Delivery } from '../../api/business'
import { Icon } from '../components/Icon'
import { LookupMessage } from '../components/Register'
import { Button, cx, Field, inputClass, Notice } from '../components/ui'
import { typeOrg, useRegistryLookup } from '../register'

type Props = { customer?: Customer; onDone: (saved: Customer) => void; onCancel: () => void }

/** Ny eller endret kunde. For bedrifter er org.nr. første felt, og resten kan alltid skrives inn for hånd. */
export function CustomerForm({ customer, onDone, onCancel }: Props) {
  const client = useQueryClient()
  const [fields, setFields] = useState({
    business: customer?.kind !== 'PERSON', name: customer?.name ?? '', org: formatOrg(customer?.orgNumber ?? null), email: customer?.email ?? '',
    address: customer?.addressLine ?? '', zip: customer?.postalCode ?? '', city: customer?.city ?? '', reference: customer?.reference ?? '',
  })
  const [wanted, setWanted] = useState<Delivery>(customer?.delivery ?? 'EHF')
  const [days, setDays] = useState(String(customer?.paymentTermsDays ?? 14))
  const [more, setMore] = useState(false)
  const [error, setError] = useState(false)
  const chosen = useRef(Boolean(customer))
  const nameRef = useRef<HTMLInputElement>(null)

  type Fields = typeof fields
  const set = (change: Partial<Fields>) => setFields((f) => ({ ...f, ...change }))
  const text = (key: Exclude<keyof Fields, 'business' | 'org'>) => ({
    value: fields[key],
    onChange: (e: { target: { value: string } }) => set({ [key]: e.target.value }),
  })
  // EHF krever org.nr., så uten det sendes fakturaen på e-post
  const ehfPossible = fields.business && fields.org.length === 11
  const delivery: Delivery = ehfPossible ? wanted : 'EMAIL'

  const registry = useRegistryLookup(customersApi.lookup, (found) => {
    setFields((f) => ({ ...f, name: found.name, ...(found.addressLine || found.city ? { address: found.addressLine ?? '', zip: found.postalCode ?? '', city: found.city ?? '' } : {}) }))
    if (!chosen.current) setWanted('EHF')
  }, () => { if (!chosen.current) setWanted('EMAIL') })
  const changeOrg = (value: string) => {
    const org = typeOrg(value)
    set({ org })
    if (org !== fields.org) registry.run(org)
  }
  const changeKind = (business: boolean) => {
    registry.reset()
    set({ business })
  }

  const save = useMutation({
    mutationFn: (input: CustomerInput) => (customer ? customersApi.update(customer.id, { ...input, version: customer.version }) : customersApi.create(input)),
    onSuccess: async (saved) => {
      await client.invalidateQueries({ queryKey: ['customers'] })
      onDone(saved)
    },
  })
  const submit = (e: FormEvent) => {
    e.preventDefault()
    // Skjemaet kan ligge i en dialog på «Ny faktura»
    e.stopPropagation()
    if (save.isPending) return
    if (!fields.name.trim()) {
      setError(true)
      nameRef.current?.focus()
      return
    }
    const value = (v: string) => v.trim() || null
    save.mutate({
      kind: fields.business ? 'BUSINESS' : 'PERSON', name: fields.name.trim(), orgNumber: fields.business ? value(fields.org) : null, email: value(fields.email),
      addressLine: value(fields.address), postalCode: value(fields.zip), city: value(fields.city), delivery,
      paymentTermsDays: days.trim() === '' ? 14 : Number(days), reference: value(fields.reference),
    })
  }

  const title = customer ? 'Endre kunde' : 'Ny kunde'
  return (
    <form onSubmit={submit} noValidate aria-label={title} className="box-border flex w-full max-w-[720px] flex-col gap-[18px] rounded-[18px] bg-white p-[22px] shadow-card">
      <h2 className="m-0 text-[22px] font-bold tracking-[-0.01em]">{title}</h2>

      <div role="group" aria-label="Type kunde" className="flex self-start rounded-[10px] bg-subtle p-1">
        {[true, false].map((business) => (
          <button
            key={String(business)}
            type="button"
            aria-pressed={fields.business === business}
            onClick={() => fields.business !== business && changeKind(business)}
            className={cx('min-h-11 cursor-pointer rounded-lg px-[18px] text-sm', fields.business === business ? 'bg-white font-semibold shadow-chip' : 'bg-transparent font-medium')}
          >
            {business ? 'Bedrift' : 'Privatperson'}
          </button>
        ))}
      </div>

      {fields.business && (
        <div className="flex flex-col gap-2.5">
          <div className="max-w-[260px]">
            <Field label="Organisasjonsnummer" inputMode="numeric" placeholder="9 siffer" value={fields.org} onChange={(e) => changeOrg(e.target.value)} />
          </div>
          <LookupMessage lookup={registry.state} />
        </div>
      )}

      <div className="grid grid-cols-2 gap-4">
        <label className="col-span-2 flex flex-col gap-1.5 text-sm font-medium">
          Navn
          <input
            ref={nameRef}
            {...text('name')}
            aria-invalid={error && !fields.name.trim()}
            aria-describedby={error ? 'navn-feil' : undefined}
            className="box-border min-h-11 w-full rounded-[10px] border border-line-strong bg-white px-3 text-sm font-normal outline-none focus:border-brand focus:ring-3 focus:ring-brand/15 aria-invalid:border-negative"
          />
          {error && !fields.name.trim() && <span id="navn-feil" role="alert" className="text-[13px] font-normal text-negative-text">Skriv inn navnet på kunden.</span>}
        </label>
        <div className="col-span-2"><Field label="E-post for faktura" type="email" {...text('email')} /></div>
        <Field label="Adresse" {...text('address')} />
        <div className="grid grid-cols-[90px_minmax(0,1fr)] gap-3">
          <Field label="Postnr." inputMode="numeric" maxLength={10} {...text('zip')} />
          <Field label="Sted" {...text('city')} />
        </div>
      </div>

      <div className="border-t border-line pt-1.5">
        <button type="button" aria-expanded={more} onClick={() => setMore(!more)} className="flex min-h-12 w-full cursor-pointer items-center gap-2.5 bg-transparent text-left text-sm">
          <b className="font-semibold">Flere valg</b>
          <span className="flex-1 text-muted">{days || 14} dagers frist · {delivery === 'EHF' ? 'EHF' : 'PDF på e-post'}</span>
          <Icon name="ned" size={18} strokeWidth={2} className={more ? 'rotate-180' : undefined} />
        </button>
        {more && (
          <div className="grid grid-cols-2 gap-4 pt-2">
            <Field label="Betalingsfrist i dager" inputMode="numeric" value={days} onChange={(e) => setDays(e.target.value.replace(/\D/g, '').slice(0, 3))} />
            <Field label="Fast referanse" placeholder="For eksempel bestillingsnummer" {...text('reference')} />
            {fields.business && (
              <label className="flex flex-col gap-1.5 text-sm font-medium">
                Leveringsmåte
                <select value={delivery} onChange={(e) => { chosen.current = true; setWanted(e.target.value as Delivery) }} className={cx(inputClass, 'px-2.5')}>
                  <option value="EHF" disabled={!ehfPossible}>EHF{ehfPossible ? '' : ' (krever org.nr.)'}</option>
                  <option value="EMAIL">E-post</option>
                </select>
              </label>
            )}
          </div>
        )}
      </div>

      {save.error && <Notice tone="red"><span role="alert">{save.error.message}</span></Notice>}
      <div className="flex gap-2">
        <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Lagrer …' : 'Lagre kunde'}</Button>
        <Button variant="secondary" disabled={save.isPending} onClick={onCancel}>Avbryt</Button>
      </div>
    </form>
  )
}
