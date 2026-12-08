import { useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { formatKr, servicesApi, UNITS, VAT_OPTIONS, type Service, type ServiceInput, type Unit, type VatCode } from '../../api/business'
import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Button, Card, cx, inputClass, Notice, PageHeader, TableCard, td, th } from '../components/ui'

const KEY = ['services'] as const

const accountName: Record<string, string> = {
  '3000': '3000 Salg avgiftspliktig',
  '3100': '3100 Salg avgiftsfritt',
  '3200': '3200 Salg utenfor MVA',
}

/** Skjema for ny eller endret tjeneste. «Unntatt» og «0 %» er forskjellige valg. */
function ServiceForm({ service, onDone }: { service?: Service; onDone: () => void }) {
  const client = useQueryClient()
  const [vat, setVat] = useState<VatCode>(service?.vatCode ?? '3')
  const save = useMutation({
    mutationFn: (input: ServiceInput) => (service ? servicesApi.update(service.id, { ...input, version: service.version }) : servicesApi.create(input)),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: KEY })
      onDone()
    },
  })
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const f = new FormData(event.currentTarget)
    save.mutate({ name: String(f.get('name') ?? ''), unit: String(f.get('unit')) as Unit, unitPrice: String(f.get('unitPrice') ?? ''), vatCode: vat })
  }
  return (
    <Card className="min-w-0 flex-[1_1_300px]">
      <form onSubmit={submit} aria-label={service ? 'Endre tjeneste' : 'Ny tjeneste'} className="flex flex-col gap-3">
        <h2 className="m-0 text-base font-semibold">{service ? 'Endre tjeneste' : 'Ny tjeneste'}</h2>
        <label className="flex flex-col gap-1.5 text-sm font-medium">
          Navn
          <input name="name" required maxLength={200} defaultValue={service?.name} placeholder="F.eks. Gruppetime" className={inputClass} />
        </label>
        <div className="grid grid-cols-2 gap-3">
          <label className="flex flex-col gap-1.5 text-sm font-medium">
            Pris eks. MVA
            <input name="unitPrice" required inputMode="decimal" placeholder="kr" defaultValue={service ? String(service.unitPrice).replace('.', ',') : ''} className={inputClass} />
          </label>
          <label className="flex flex-col gap-1.5 text-sm font-medium">
            Enhet
            <select aria-label="Enhet" name="unit" defaultValue={service?.unit ?? 'time'} className={cx(inputClass, 'px-2.5')}>
              {UNITS.map((u) => <option key={u}>{u}</option>)}
            </select>
          </label>
        </div>
        <label className="flex flex-col gap-1.5 text-sm font-medium">
          MVA
          <select aria-label="MVA" value={vat} onChange={(e) => setVat(e.target.value as VatCode)} className={cx(inputClass, 'px-2.5')}>
            {VAT_OPTIONS.map((o) => <option key={o.code} value={o.code}>{o.label}</option>)}
          </select>
        </label>
        <span className="text-xs leading-normal text-muted">
          {vat === '6'
            ? 'Unntatt: tjenesten er utenfor MVA-loven, f.eks. helsetjenester. Bokføres på 3200.'
            : vat === '5'
              ? '0 % (fritatt): omsetningen er MVA-pliktig, men med sats null, f.eks. eksport. Bokføres på 3100.'
              : 'Trening som helsetjeneste kan være unntatt MVA. Spør regnskapsfører hvis du er usikker.'}
        </span>
        {save.error && <p role="alert" className="m-0 text-sm text-negative-text">{save.error.message}</p>}
        <div className="flex flex-wrap gap-2">
          <Button type="submit" className="px-[18px]" disabled={save.isPending}>Lagre</Button>
          {service && <Button variant="secondary" onClick={onDone}>Avbryt</Button>}
        </div>
      </form>
    </Card>
  )
}

export default function Tjenester() {
  const client = useQueryClient()
  const services = useQuery({ queryKey: KEY, queryFn: servicesApi.list })
  const [editing, setEditing] = useState<Service | null>(null)
  const [formKey, setFormKey] = useState(0)
  const archive = useMutation({
    mutationFn: (id: string) => servicesApi.archive(id),
    onSuccess: () => client.invalidateQueries({ queryKey: KEY }),
  })

  return (
    <AppShell active="produkter" demo={false}>
      <PageHeader eyebrow={<CompanyName />} title="Mine tjenester"
        actions={<Button className="px-[18px]" onClick={() => { setEditing(null); setFormKey((k) => k + 1) }}>+ Ny tjeneste</Button>} />

      {services.isError && <Notice tone="red">{services.error.message}</Notice>}

      <div className="flex flex-wrap items-start gap-5">
        <div className="flex min-w-0 flex-[999_1_560px] flex-col gap-3">
          <TableCard minWidth={520}>
            <thead>
              <tr className="bg-head">
                <th className={th}>Navn</th>
                <th className={th}>Enhet</th>
                <th className={`${th} text-right`}>Pris eks. MVA</th>
                <th className={th}>MVA</th>
                <th className={th}>Konto</th>
                <th className={th}><span className="sr-only">Handlinger</span></th>
              </tr>
            </thead>
            <tbody>
              {services.isLoading && <tr><td className={td} colSpan={6}>Henter tjenester …</td></tr>}
              {services.data?.length === 0 && (
                <tr><td className={`${td} text-muted`} colSpan={6}>Ingen tjenester ennå. Legg til den første i skjemaet.</td></tr>
              )}
              {services.data?.map((t) => (
                <tr key={t.id} className="border-t border-subtle">
                  <td className={`${td} !whitespace-normal font-semibold`}>{t.name}</td>
                  <td className={td}>{t.unit}</td>
                  <td className={`${td} tnum text-right`}>{formatKr(t.unitPrice)}</td>
                  <td className={td}>{t.vatLabel}</td>
                  <td className={`${td} !whitespace-normal`}>{accountName[t.revenueAccount] ?? t.revenueAccount}</td>
                  <td className={`${td} text-right`}>
                    <span className="inline-flex gap-3">
                      <button type="button" className="cursor-pointer bg-transparent text-sm font-semibold text-brand" onClick={() => setEditing(t)}>
                        Endre<span className="sr-only"> {t.name}</span>
                      </button>
                      <button type="button" className="cursor-pointer bg-transparent text-sm font-semibold text-negative-text" disabled={archive.isPending}
                        onClick={() => { if (confirm(`Arkivere ${t.name}?`)) archive.mutate(t.id) }}>
                        Arkiver<span className="sr-only"> {t.name}</span>
                      </button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </TableCard>
          <p className="m-0 text-[13px] text-muted">
            Dette er tjenestene <b>du</b> fakturerer kundene dine for, med fast pris og MVA. De dukker opp som forslag når du skriver en fakturalinje, så
            du slipper å skrive det samme hver gang.
          </p>
        </div>

        <ServiceForm key={editing?.id ?? `ny-${formKey}`} service={editing ?? undefined} onDone={() => { setEditing(null); setFormKey((k) => k + 1) }} />
      </div>
    </AppShell>
  )
}
