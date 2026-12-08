import { useMemo, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useSearchParams } from 'react-router'
import { customersApi, formatOrg, servicesApi, UNITS, VAT_OPTIONS, type Delivery, type Unit, type VatCode } from '../../api/business'
import { connectionsApi } from '../../api/connections'
import { formatAccount, formatOre, invoicesApi, previewLine, type DraftInput, type Invoice, type LineInput } from '../../api/invoices'
import { AppShell } from '../components/AppShell'
import { useSession } from '../session'
import { paymentBand } from '../components/FakturaArk'
import { Icon } from '../components/Icon'
import { Button, cx, inputClass, Notice, PageHeader } from '../components/ui'
import { CustomerForm } from '../kunder/CustomerForm'

/** Felt som ser ut som en linje på et ark, som i Conta: bare en strek under */
const sheetInput = 'box-border w-full min-h-9 border-0 border-b border-line bg-transparent px-1 text-sm text-ink outline-none placeholder:text-muted focus:border-brand'
const lth = 'px-1.5 pb-2 text-left text-[11px] font-bold tracking-wide text-ink uppercase'
const ltd = 'p-0 align-top'
/** Felt i en varelinje. Streken under linjen er nok, så feltet får bare ramme når det er i bruk. */
const lineInput = 'box-border block min-h-9 rounded-[3px] border-0 bg-transparent px-1.5 text-sm text-ink outline-none placeholder:text-muted hover:bg-canvas focus:bg-white focus:ring-2 focus:ring-brand focus:ring-inset'

export const todayOslo = () => new Date().toLocaleDateString('sv-SE', { timeZone: 'Europe/Oslo' })
const addDays = (iso: string, days: number) => {
  const d = new Date(iso + 'T12:00:00Z')
  d.setUTCDate(d.getUTCDate() + days)
  return d.toISOString().slice(0, 10)
}
const daysBetween = (from: string, to: string) => Math.round((Date.parse(to + 'T12:00:00Z') - Date.parse(from + 'T12:00:00Z')) / 86400000)
const norDate = (iso: string) => iso.split('-').reverse().join('.')
/** «kr 1 234,50» → «1 234,50», som tallene på en faktura */
const plain = (ore: bigint) => formatOre(ore).replace(/^kr /, '')

type EditLine = LineInput & { key: number }

const emptyLine = (key: number): EditLine => ({ key, serviceId: null, description: '', quantity: '1', unit: 'stk', unitPrice: '', vatCode: '3', discountPercent: '' })

/** Ny faktura, eller endring av et lagret utkast. Skjemaet ser ut som fakturaen kunden får. */
export default function NyFaktura({ invoice }: { invoice?: Invoice }) {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const customers = useQuery({ queryKey: ['customers', false], queryFn: () => customersApi.list() })
  // «Mine tjenester» kan slås av med funksjonsbryter i drift. Da skrives linjene fritt.
  const servicesOn = useSession().services
  const services = useQuery({ queryKey: ['services'], queryFn: servicesApi.list, enabled: servicesOn })
  const settings = useQuery({ queryKey: ['invoice-settings'], queryFn: invoicesApi.settings })
  const s = settings.data
  /** Ikke MVA-registrert: alle linjer er «Unntatt» (kode 6) */
  const noVat = s?.vatRegistered === false
  const requestId = useRef(crypto.randomUUID())
  /** Utkastet som ble lagret da utstedelsen feilet. Neste forsøk oppdaterer det i stedet for å lage et nytt. */
  const [created, setCreated] = useState<Invoice | null>(null)
  const draft = invoice ?? created
  const nextKey = useRef(100)
  const [newCustomer, setNewCustomer] = useState(false)
  const [discountOn, setDiscountOn] = useState(false)

  // Fra kundekortet er kunden allerede valgt
  const fromCustomer = useSearchParams()[0].get('kunde')
  const [customerId, setCustomerId] = useState(invoice?.customerId ?? fromCustomer ?? '')
  const [issueDate, setIssueDate] = useState(invoice?.issueDate ?? todayOslo())
  const [deliveryDate, setDeliveryDate] = useState(invoice?.deliveryDate ?? '')
  const [deliveryPlace, setDeliveryPlace] = useState(invoice?.deliveryPlace ?? '')
  const [terms, setTerms] = useState<number | null>(invoice ? daysBetween(invoice.issueDate, invoice.dueDate) : null)
  const [delivery, setDelivery] = useState<Delivery | null>(invoice?.delivery ?? null)
  const [buyerReference, setBuyerReference] = useState(invoice?.buyerReference ?? '')
  const [note, setNote] = useState(invoice?.note ?? '')
  const [lines, setLines] = useState<EditLine[]>(() => invoice?.lines.length
    ? invoice.lines.map((l, i) => ({ key: i, serviceId: l.serviceId, description: l.description, quantity: String(l.quantity).replace('.', ','),
        unit: l.unit, unitPrice: String(l.unitPrice).replace('.', ','), vatCode: l.vatCode,
        discountPercent: Number(l.discountPercent) ? String(l.discountPercent).replace('.', ',') : '' }))
    : [emptyLine(0)])

  // Som på fakturaen: rabattkolonnen vises bare når den er i bruk
  const showDiscount = discountOn || lines.some((l) => l.discountPercent.trim())
  const accentLine = s?.accentColor ? { borderColor: s.accentColor } : undefined

  const customer = customers.data?.find((c) => c.id === customerId)
  const days = terms ?? customer?.paymentTermsDays ?? 14
  const dueDate = addDays(issueDate, days)
  const chosenDelivery: Delivery = delivery ?? customer?.delivery ?? 'EMAIL'

  const preview = useMemo(() => {
    let net = 0n, vat = 0n, ok = true
    const byCode = new Map<VatCode, { net: bigint; vat: bigint }>()
    for (const l of lines) {
      // En linje som ikke er fylt ut ennå, er ikke en feil
      if (!String(l.unitPrice).trim() || !String(l.quantity).trim()) continue
      const code = noVat ? '6' : l.vatCode
      const p = previewLine(l.quantity, l.unitPrice, code, l.discountPercent)
      if (!p) { ok = false; continue }
      net += p.net; vat += p.vat
      const sum = byCode.get(code) ?? { net: 0n, vat: 0n }
      byCode.set(code, { net: sum.net + p.net, vat: sum.vat + p.vat })
    }
    return { net, vat, ok, byCode: [...byCode.entries()] }
  }, [lines, noVat])

  const body = (): DraftInput => ({
    requestId: draft ? undefined : requestId.current,
    customerId, issueDate, dueDate, deliveryDate: deliveryDate || null, deliveryPlace: deliveryPlace.trim() || null, delivery: chosenDelivery, buyerReference, note,
    lines: lines.filter((l) => l.description.trim() || l.serviceId).map(({ key: _key, ...l }) => (noVat ? { ...l, vatCode: '6' as VatCode } : l)),
    version: draft?.version,
  })

  const save = useMutation({
    mutationFn: async (issue: boolean) => {
      const saved = draft ? await invoicesApi.update(draft.id, body()) : await invoicesApi.create(body())
      if (!invoice) setCreated(saved)
      return issue ? invoicesApi.issue(saved.id, saved.version) : saved
    },
    onSuccess: (saved) => {
      void queryClient.invalidateQueries({ queryKey: ['invoices'] })
      void queryClient.invalidateQueries({ queryKey: ['accounting'] })
      queryClient.setQueryData(['invoice', saved.id], saved)
      navigate(`/fakturaer/${saved.id}`, { replace: !invoice })
    },
  })
  const remove = useMutation({
    mutationFn: () => invoicesApi.remove(invoice!.id),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['invoices'] })
      navigate('/fakturaer')
    },
  })

  const update = (key: number, change: Partial<LineInput>) => setLines((all) => all.map((l) => (l.key === key ? { ...l, ...change } : l)))
  /** Skriver brukeren (eller velger) navnet på en tjeneste, fylles enhet, pris og MVA inn fra tjenesten */
  const describe = (key: number, text: string) => {
    const x = services.data?.find((y) => y.name === text)
    if (x) return update(key, { serviceId: x.id, description: x.name, unit: x.unit, unitPrice: String(x.unitPrice).replace('.', ','), vatCode: x.vatCode })
    update(key, text.trim() ? { description: text } : { description: text, serviceId: null })
  }

  const noCustomers = customers.data?.length === 0
  const ehfPossible = Boolean(customer?.orgNumber)
  const busy = save.isPending || remove.isPending
  const settingsLink = '/innstillinger/faktura-og-ehf'

  return (
    <AppShell active="fakturaer" demo={false}>
      <PageHeader back={{ to: 'fakturaer', label: 'Fakturaer' }} title={invoice ? 'Utkast til faktura' : 'Ny faktura'} sub="Utkast · fakturanummer tildeles når du utsteder" />

      {s && !s.complete && (
        <Notice tone="amber">Før du kan utstede fakturaer må du fylle inn adresse og kontonummer under <a href={settingsLink} className="font-semibold text-ink">Innstillinger → Faktura og EHF</a>. Du kan lagre utkast så lenge.</Notice>
      )}

      {newCustomer && (
        <div role="dialog" aria-modal="true" aria-label="Legg inn en ny kunde" className="fixed inset-0 z-50 flex items-start justify-center overflow-y-auto bg-black/30 p-6"
          onKeyDown={(e) => { if (e.key === 'Escape') setNewCustomer(false) }}>
          <div className="w-full max-w-[640px]">
            <CustomerForm onCancel={() => setNewCustomer(false)} onDone={(c) => { setNewCustomer(false); setCustomerId(c.id); setDelivery(null); setTerms(null) }} />
          </div>
        </div>
      )}

      <form className="flex flex-wrap items-start gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(false) }}>
        {/* Arket */}
        <div className="flex min-w-0 flex-[999_1_620px] flex-col rounded-[4px] bg-white px-[clamp(32px,3vw,40px)] py-10 shadow-[0_1px_3px_rgba(0,0,0,.08),0_8px_24px_rgba(0,0,0,.05)]">
          {/* Topp: logo og kunde til venstre, avsender og datoer til høyre */}
          <div className="grid grid-cols-[repeat(auto-fit,minmax(260px,1fr))] gap-x-10 gap-y-6">
            <div className="flex min-w-0 flex-col gap-5">
              {s?.hasLogo
                ? <img src={invoicesApi.logoUrl(s.version)} alt={s.companyName} className="max-h-[90px] max-w-[220px] self-start object-contain" />
                : <a href={settingsLink} className="self-start text-lg font-bold text-ink no-underline">{s?.companyName}<span className="block text-xs font-normal text-muted">Legg til logo</span></a>}

              <div className="flex flex-col gap-2">
                <select aria-label="Kunde" required value={customerId} onChange={(e) => { setCustomerId(e.target.value); setDelivery(null); setTerms(null) }}
                  className={cx(inputClass, 'rounded-[3px] px-2.5', !customerId && 'text-muted')}>
                  <option value="">Velg en eksisterende kunde …</option>
                  {customers.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
                </select>
                {customer ? (
                  <div className="flex flex-col px-1 text-sm leading-relaxed">
                    <strong className="text-[15px]">{customer.name}</strong>
                    {customer.addressLine && <span>{customer.addressLine}</span>}
                    {(customer.postalCode || customer.city) && <span>{customer.postalCode} {customer.city?.toUpperCase()}</span>}
                    {customer.orgNumber && <span>Org.nr. {formatOrg(customer.orgNumber)}</span>}
                    <span className={cx('mt-1 flex items-center gap-1.5 text-xs font-medium', ehfPossible ? 'text-positive-text' : 'text-muted')}>
                      {ehfPossible ? <><Icon name="hake" size={14} strokeWidth={2.5} /> Kan motta EHF</> : 'Privatperson eller uten org.nr. · sendes på e-post'}
                    </span>
                  </div>
                ) : (
                  <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2">
                    <span className="text-sm text-muted">{noCustomers ? 'Du har ingen kunder ennå' : 'eller'}</span>
                    <Button className="whitespace-nowrap" onClick={() => setNewCustomer(true)}>Legg inn en ny kunde</Button>
                  </div>
                )}
              </div>
            </div>

            <div className="flex min-w-0 flex-col text-sm">
              <div className="flex items-end justify-between border-b border-line-strong pb-1">
                <span className="text-xs text-muted">Side 1 av 1</span>
                <span className="text-[28px] leading-none font-extrabold tracking-tight" style={s?.accentColor ? { color: s.accentColor } : undefined}>FAKTURA</span>
              </div>
              <div className="flex flex-col border-b border-line py-2.5 leading-relaxed">
                <strong className="text-base">{s?.companyName}</strong>
                {s?.addressLine ? <><span>{s.addressLine}</span><span>{s.postalCode} {s.city?.toUpperCase()}</span></>
                  : <a href={settingsLink} className="text-brand">Legg til adresse</a>}
              </div>
              <div className="flex flex-col gap-0.5 border-b border-line py-2">
                <div className="flex min-h-8 items-center gap-2">
                  <span className="w-24 shrink-0">Vår ref.:</span>
                  {s?.ourReference ? <span className="px-1">{s.ourReference}</span> : <a href={settingsLink} className="px-1 text-muted">Legg til vår referanse</a>}
                </div>
                <label className="flex items-center gap-2">
                  <span className="w-24 shrink-0">Deres ref.:</span>
                  <input aria-label={chosenDelivery === 'EHF' ? 'Kjøperreferanse (påkrevd for EHF)' : 'Kjøperreferanse'} value={buyerReference} maxLength={100}
                    onChange={(e) => setBuyerReference(e.target.value)} placeholder={customer?.reference ?? (chosenDelivery === 'EHF' ? 'Påkrevd for EHF' : 'Legg til deres referanse')} className={sheetInput} />
                </label>
                <label className="flex items-center gap-2">
                  <span className="w-24 shrink-0">Leveringsdato:</span>
                  <input aria-label="Leveringsdato" type="date" value={deliveryDate} onChange={(e) => setDeliveryDate(e.target.value)} className={cx(sheetInput, !deliveryDate && 'text-muted')} />
                </label>
                <label className="flex items-center gap-2">
                  <span className="w-24 shrink-0">Leveringssted:</span>
                  <input aria-label="Leveringssted" value={deliveryPlace} maxLength={120} onChange={(e) => setDeliveryPlace(e.target.value)} placeholder="Kundens adresse" title="Tom betyr kundens adresse" className={cx(sheetInput, 'border-transparent hover:border-line')} />
                </label>
              </div>
              <div className="grid grid-cols-[6rem_minmax(8.75rem,1fr)] items-center gap-x-2 gap-y-1 pt-2.5">
                <span>Fakturanr.:</span>
                <span className="px-1 text-muted">Ved utstedelse</span>
                <span>Fakturadato:</span>
                <input aria-label="Fakturadato" type="date" required value={issueDate} onChange={(e) => setIssueDate(e.target.value)} className={cx(sheetInput, 'min-w-[8.75rem] border-transparent hover:border-line')} />
                <span>Forfallsdato:</span>
                <span className="tnum px-1 font-bold">{norDate(dueDate)}</span>
                <span className="text-xs text-muted">Betalingsfrist:</span>
                <select aria-label="Betalingsfrist" value={terms ?? ''} onChange={(e) => setTerms(e.target.value === '' ? null : Number(e.target.value))}
                  className="min-h-8 cursor-pointer justify-self-start rounded-md border border-line bg-white px-1.5 text-xs text-muted">
                  <option value="">{customer ? `${customer.paymentTermsDays} dager (kundens standard)` : '14 dager'}</option>
                  {[0, 10, 14, 20, 30, 45, 60].filter((d) => d !== (customer?.paymentTermsDays ?? 14)).map((d) => <option key={d} value={d}>{d} dager</option>)}
                </select>
              </div>
            </div>
          </div>

          <input aria-label="Beskjed til mottakeren" value={note} maxLength={1000} onChange={(e) => setNote(e.target.value)} placeholder="Beskjed til mottakeren" className={cx(sheetInput, 'mt-10 min-h-10 pl-0')} />

          {/* Linjene */}
          <datalist id="tjenester">
            {services.data?.map((x) => <option key={x.id} value={x.name} />)}
          </datalist>
          {/* Én rad per linje, som på fakturaen */}
          <div className="mt-6">
            <table className="w-full table-fixed border-collapse text-sm">
              <colgroup>
                <col /><col className="w-[78px]" /><col className="w-[58px]" /><col className="w-[78px]" />
                {showDiscount && <col className="w-[66px]" />}
                {!noVat && <col className="w-[74px]" />}
                <col className="w-[84px]" />
              </colgroup>
              <thead>
                <tr className="border-b border-line-strong" style={accentLine}>
                  <th className={cx(lth, 'pl-0')}>Beskrivelse</th>
                  <th className={cx(lth, 'text-right')}>Pris</th>
                  <th className={cx(lth, 'text-right')}>Antall</th>
                  <th className={lth}>Enhet</th>
                  {showDiscount && <th className={cx(lth, 'text-right')}>Rabatt</th>}
                  {!noVat && <th className={lth}>MVA</th>}
                  <th className={cx(lth, 'pr-0 text-right')}>Beløp</th>
                </tr>
              </thead>
              <tbody>
                {lines.map((l, i) => {
                  const p = previewLine(l.quantity, l.unitPrice, noVat ? '6' : l.vatCode, l.discountPercent)
                  return (
                    <tr key={l.key} className="border-b border-line last:border-line-strong">
                      <td className={ltd}>
                        {/* Et felt kan ikke vise tekst over flere linjer. Når det ikke er i bruk, vises hele teksten over det, brutt som i PDF-en. */}
                        <span className="-ml-1.5 grid">
                        <input aria-label={`Beskrivelse linje ${i + 1}`} list={servicesOn ? 'tjenester' : undefined} value={l.description} maxLength={300}
                          placeholder={servicesOn ? 'Søk eller skriv tekst' : 'Beskriv det du fakturerer'}
                          onChange={(e) => describe(l.key, e.target.value)} className={cx(lineInput, 'peer col-start-1 row-start-1 w-full min-w-0 not-focus:text-transparent')} />
                        <span aria-hidden="true" className="pointer-events-none col-start-1 row-start-1 min-w-0 px-1.5 py-2 leading-5 wrap-anywhere peer-focus:invisible">{l.description}</span>
                        </span>
                      </td>
                      <td className={ltd}><input aria-label={`Pris linje ${i + 1}`} inputMode="decimal" value={l.unitPrice} onChange={(e) => update(l.key, { unitPrice: e.target.value })} placeholder="0,00" className={cx(lineInput, 'tnum w-full text-right')} /></td>
                      <td className={ltd}><input aria-label={`Antall linje ${i + 1}`} inputMode="decimal" value={l.quantity} onChange={(e) => update(l.key, { quantity: e.target.value })} className={cx(lineInput, 'tnum w-full text-right')} /></td>
                      <td className={ltd}>
                        <select aria-label={`Enhet linje ${i + 1}`} value={l.unit} onChange={(e) => update(l.key, { unit: e.target.value as Unit })} className={cx(lineInput, 'select-compact w-full cursor-pointer')}>
                          {UNITS.map((u) => <option key={u}>{u}</option>)}
                        </select>
                      </td>
                      {showDiscount && (
                        <td className={ltd}>
                          <span className="flex items-center">
                            <input aria-label={`Rabatt linje ${i + 1}`} inputMode="decimal" value={l.discountPercent} onChange={(e) => update(l.key, { discountPercent: e.target.value })} placeholder="0" className={cx(lineInput, 'tnum w-full min-w-0 pr-0.5 text-right')} />
                            <span className="pr-1.5">%</span>
                          </span>
                        </td>
                      )}
                      {!noVat && (
                        <td className={ltd}>
                          <select aria-label={`MVA linje ${i + 1}`} value={l.vatCode} onChange={(e) => update(l.key, { vatCode: e.target.value as VatCode })} className={cx(lineInput, 'select-compact w-full cursor-pointer')}>
                            {VAT_OPTIONS.map((o) => <option key={o.code} value={o.code}>{o.label}</option>)}
                          </select>
                        </td>
                      )}
                      <td className={cx(ltd, 'tnum relative py-2 text-right leading-5 whitespace-nowrap')}>
                        {p ? plain(p.net) : '–'}
                        {/* Utenfor arkets kant, så beløpene står rett over summene */}
                        <button type="button" aria-label={`Fjern linje ${i + 1}`} onClick={() => setLines((all) => all.filter((x) => x.key !== l.key))}
                          className="absolute top-0 left-full flex h-9 w-7 cursor-pointer items-center justify-center rounded-md border-0 bg-transparent p-0 text-muted hover:bg-subtle hover:text-negative-text">✕</button>
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          <div className="mt-2 flex gap-5">
            <Button variant="link" className="min-h-9 text-xs" onClick={() => setLines((all) => [...all, emptyLine(nextKey.current++)])}>⊕ Ny linje</Button>
            {!showDiscount && <Button variant="link" className="min-h-9 text-xs" onClick={() => setDiscountOn(true)}>⊕ Rabatt</Button>}
            {servicesOn && <a href="/tjenester" className="flex min-h-9 items-center text-xs font-medium text-brand no-underline">⊕ Ny tjeneste</a>}
          </div>
          {!preview.ok && <span className="text-xs text-negative-text">Sjekk antall, pris og rabatt: bruk tall med maks tre, to og to desimaler, og rabatt under 100 %.</span>}

          {/* Summer */}
          <div className="mt-4 grid grid-cols-2 gap-x-10 text-sm">
            <table className="self-start border-collapse text-xs">
              <thead><tr><th className="pb-1 text-left font-bold">MVA-sats</th><th className="pb-1 text-right font-bold">Grunnlag</th><th className="pb-1 text-right font-bold">MVA</th></tr></thead>
              <tbody>
                {noVat
                  ? <tr><td colSpan={3} className="text-muted">Selger er ikke registrert i Merverdiavgiftsregisteret.</td></tr>
                  : preview.byCode.map(([code, sum]) => (
                    <tr key={code}>
                      <td>{code === '5' ? 'Fritatt MVA (0 %)' : code === '6' ? 'Unntatt MVA' : `MVA ${VAT_OPTIONS.find((o) => o.code === code)?.label}`}</td>
                      <td className="tnum text-right">{plain(sum.net)}</td>
                      <td className="tnum text-right">{plain(sum.vat)}</td>
                    </tr>
                  ))}
              </tbody>
            </table>
            <div className="flex flex-col gap-1">
              <div className="flex justify-between"><span>Nettobeløp</span><span className="tnum">{plain(preview.net)}</span></div>
              {!noVat && <div className="flex justify-between"><span>Merverdiavgift</span><span className="tnum">{plain(preview.vat)}</span></div>}
              <div className="mt-2 flex justify-between border-t border-line-strong pt-3 text-base font-bold" style={accentLine}><span>Å BETALE</span><span className="tnum">{formatOre(preview.net + preview.vat)}</span></div>
            </div>
          </div>

          {/* Betalingsinformasjon, slik den står nederst på fakturaen */}
          <div className="mt-16 flex flex-col gap-3 text-sm">
            <p className="m-0 text-[11px] leading-normal text-muted italic">
              Ved betaling etter forfall kan det påløpe forsinkelsesrente etter forsinkelsesrenteloven og purregebyr.<br />
              Ved innsigelse vil kravet kunne bli sendt til forliksrådet, jf. tvisteloven § 5-2.
            </p>
            <div className="flex items-center gap-4">
              <strong className="text-base tracking-wide">BETALINGSINFORMASJON</strong>
              <span className="h-3 flex-1" style={{ background: paymentBand(s?.accentColor ?? null) }} />
            </div>
            <div className="grid grid-cols-[repeat(auto-fit,minmax(240px,1fr))] gap-x-10 gap-y-3">
              <dl className="m-0 grid grid-cols-[120px_1fr] content-start gap-y-1">
                <dt>Fakturanummer:</dt><dd className="m-0 text-muted">Ved utstedelse</dd>
                <dt>Beløp:</dt><dd className="tnum m-0">{formatOre(preview.net + preview.vat)}</dd>
                <dt>SWIFT:</dt><dd className="m-0">{s?.swift ?? <a href={settingsLink} className="text-xs text-muted">Legg til</a>}</dd>
              </dl>
              <dl className="m-0 grid grid-cols-[120px_1fr] content-start gap-y-1">
                <dt className="col-span-2 font-bold">Husk å merke betalingen med fakturanummer!</dt>
                <dt>Bankkonto:</dt><dd className="tnum m-0">{formatAccount(s?.bankAccount ?? null) || '–'}</dd>
                <dt>IBAN:</dt><dd className="tnum m-0">{s?.iban ?? '–'}</dd>
                <dt>Forfallsdato:</dt><dd className="tnum m-0">{norDate(dueDate)}</dd>
              </dl>
            </div>
            <p className="m-0 border-t border-line-strong pt-2 text-[11px] text-muted">
              <strong className="text-ink">{s?.companyName?.toUpperCase()}</strong> // ORG.NR. {s?.orgNumber}{s?.vatRegistered ? ' MVA' : ''}
              {s?.phone && <> // TELEFON: {s.phone}</>}{s?.email && <> // E-POST: {s.email}</>}
            </p>
          </div>
        </div>

        <aside className="flex min-w-0 flex-[1_1_230px] flex-col gap-4 rounded-[18px] bg-white p-5 lg:sticky lg:top-6">
          <div className="flex items-baseline justify-between">
            <span className="text-sm text-muted">Å betale</span>
            <span className="tnum text-xl font-bold">{formatOre(preview.net + preview.vat)}</span>
          </div>
          <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
            <legend className="mb-2 text-sm font-semibold">Sendes som</legend>
            <label className={cx('flex min-h-11 items-center gap-2.5 rounded-[10px] border border-line-strong px-3 text-sm has-[:checked]:border-2 has-[:checked]:border-brand', !ehfPossible && 'opacity-50')}>
              <input type="radio" name="lev" disabled={!ehfPossible} checked={chosenDelivery === 'EHF'} onChange={() => setDelivery('EHF')} className="accent-brand" /> EHF (anbefalt)
            </label>
            <label className="flex min-h-11 items-center gap-2.5 rounded-[10px] border border-line-strong px-3 text-sm has-[:checked]:border-2 has-[:checked]:border-brand">
              <input type="radio" name="lev" checked={chosenDelivery === 'EMAIL'} onChange={() => setDelivery('EMAIL')} className="accent-brand" /> E-post med PDF
            </label>
          </fieldset>
          {chosenDelivery === 'EHF' && <EhfQuotaWarning />}
          {save.error && <p role="alert" className="m-0 text-sm text-negative-text">{save.error.message}</p>}
          {remove.error && <p role="alert" className="m-0 text-sm text-negative-text">{remove.error.message}</p>}
          <Button size="lg" disabled={busy || !customerId || s?.complete === false} onClick={() => {
            if (window.confirm('Utstede fakturaen? Den får nummer og bokføres, og kan etterpå bare rettes med kreditnota.')) save.mutate(true)
          }}>{save.isPending && save.variables ? 'Utsteder …' : 'Utsted og send'}</Button>
          <Button type="submit" variant="secondary" disabled={busy || !customerId}>{save.isPending && !save.variables ? 'Lagrer …' : 'Lagre utkast'}</Button>
          {invoice && (
            <Button variant="link" className="text-negative-text" disabled={busy} onClick={() => { if (window.confirm('Slette utkastet?')) remove.mutate() }}>Slett utkast</Button>
          )}
          {noVat && <p className="m-0 text-xs text-muted">Foretaket er ikke registrert i Merverdiavgiftsregisteret, så alle linjer er «Unntatt».</p>}
          <p className="m-0 text-xs leading-normal text-muted">«Unntatt» og «0 %» behandles ulikt i EHF og MVA-meldingen. Ved utstedelse får fakturaen nummer, bokføres og legges i sendekøen i én operasjon.</p>
        </aside>
      </form>
    </AppShell>
  )
}

/** Varsel når foretaket nærmer seg grensen i Recommand-planen sin denne måneden */
function EhfQuotaWarning() {
  const ehf = useQuery({ queryKey: ['connections', 'ehf'], queryFn: connectionsApi.ehf, retry: false })
  const c = ehf.data
  if (!c?.connected || c.playground) return null
  const left = c.monthlyLimit - c.usedThisMonth
  if (left > Math.max(2, Math.floor(c.monthlyLimit * 0.2))) return null
  return (
    <Notice tone={left <= 0 ? 'red' : 'amber'}>
      {left <= 0
        ? `Du har sendt ${c.usedThisMonth} av ${c.monthlyLimit} EHF denne måneden. Flere kan koste penger eller bli avvist hos Recommand.`
        : `Du har ${left} EHF igjen av ${c.monthlyLimit} denne måneden i Recommand-planen din.`}
    </Notice>
  )
}
