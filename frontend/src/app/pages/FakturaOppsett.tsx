import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useLocation } from 'react-router'
import { formatOrg } from '../../api/business'
import { formatAccount, invoicesApi, type InvoiceLayout, type InvoiceSettings } from '../../api/invoices'
import { StepUpDialog } from '../components/StepUp'
import { needsStepUp } from '../../api/client'
import { FakturaArk } from '../components/FakturaArk'
import { Icon } from '../components/Icon'
import { GuideSpot } from '../components/Oppsettsguide'
import { Button, Chip, Field, Notice, Row, buttonClass, cx, inputClass } from '../components/ui'

/*
 * Innstillinger → Faktura og EHF.
 * Opplysningene som må stå på fakturaen, og utseendet på PDF-fakturaene med forhåndsvisning som oppdateres
 * mens man endrer. EHF påvirkes ikke av utseendet.
 */

const settingsKey = ['invoice-settings']
type Template = InvoiceLayout['template']
const templates: ReadonlyArray<readonly [Template, string, string]> = [
  ['CLASSIC', 'Klassisk', 'Farge i tittel og streker'],
  ['MODERN', 'Moderne', 'Farget felt bak overskrifter'],
  ['COMPACT', 'Kompakt', 'Tettere linjer'],
  ['LETTERHEAD', 'Eget brevark', 'Last opp din PDF'],
]

const margins = [
  ['top', 'Topp', 60], ['bottom', 'Bunn', 45], ['left', 'Venstre', 35], ['right', 'Høyre', 35],
] as const

const colors = [
  ['Blå', '#3E63DD'], ['Grønn', '#1F9D63'], ['Turkis', '#0F766E'],
  ['Lilla', '#7C3AED'], ['Rust', '#C2410C'], ['Mørk', '#111827'],
] as const
/** Uten valgt farge skrives fakturaen i svart */
const noColor = '#111827'

const fonts: ReadonlyArray<readonly [InvoiceLayout['font'], string]> = [['SANS', 'Helvetica'], ['SERIF', 'Times'], ['MONO', 'Courier']]

const required = ['Selger, adresse og org.nr.', '«MVA» etter org.nr. når du er registrert', 'Fakturanummer og datoer',
  'Kunde og leveringssted', 'Beløp og MVA per sats', 'Kontonummer og forfallsdato']

/** Innstillinger → Faktura og EHF */
export default function FakturaOppsett() {
  const settings = useQuery({ queryKey: settingsKey, queryFn: invoicesApi.settings })
  if (settings.isError) return <Notice tone="red">{settings.error.message}</Notice>
  if (!settings.data) return <p role="status" className="m-0 text-sm text-muted">Henter …</p>
  return <Form settings={settings.data} />
}

function Section({ title, sub, id, right, children }: { title: string; sub?: ReactNode; id?: string; right?: ReactNode; children: ReactNode }) {
  return (
    <section className="flex flex-col gap-3.5 rounded-[18px] bg-white p-5">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="flex flex-col gap-0.5">
          <h2 id={id} tabIndex={id ? -1 : undefined} className="m-0 scroll-mt-6 text-base font-semibold">{title}</h2>
          {sub && <span className="text-[13px] text-muted">{sub}</span>}
        </div>
        {right}
      </div>
      {children}
    </section>
  )
}

function Form({ settings }: { settings: InvoiceSettings }) {
  const { hash } = useLocation()
  useEffect(() => {
    if (hash === '#fakturaopplysninger' || hash === '#fakturautseende') {
      const target = document.getElementById(hash.slice(1))
      target?.scrollIntoView({ block: 'start', behavior: 'smooth' })
      target?.focus({ preventScroll: true })
    }
  }, [hash])
  const queryClient = useQueryClient()
  const [saved, setSaved] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const [address, setAddress] = useState({ addressLine: settings.addressLine ?? '', postalCode: settings.postalCode ?? '',
    city: settings.city ?? '', bankAccount: formatAccount(settings.bankAccount), email: settings.email ?? '', phone: settings.phone ?? '',
    swift: settings.swift ?? '', ourReference: settings.ourReference ?? '' })
  const [accentColor, setAccentColor] = useState(settings.accentColor ?? '')
  const [layout, setLayout] = useState<InvoiceLayout>(settings.layout)
  const [fileError, setFileError] = useState('')
  const [dragging, setDragging] = useState(false)
  const changed = () => setSaved(false)
  const changeLogo = useMutation({
    mutationFn: (file: File | null) => file ? invoicesApi.uploadLogo(file) : invoicesApi.removeLogo(),
    onSuccess: (data) => queryClient.setQueryData(settingsKey, data),
  })
  const changeLetterhead = useMutation({
    mutationFn: (file: File | null) => file ? invoicesApi.uploadLetterhead(file) : invoicesApi.removeLetterhead(),
    onSuccess: (data) => {
      if (!data.letterheadFilename) setLayout((current) => current.template === 'LETTERHEAD' ? { ...current, template: 'CLASSIC' } : current)
      queryClient.setQueryData(settingsKey, data)
    },
  })
  const save = useMutation({
    mutationFn: () => invoicesApi.saveSettings({
      ...address,
      swift: address.swift.trim() || null,
      ourReference: address.ourReference.trim() || null,
      version: settings.version,
      accentColor: accentColor || null,
      layout: settings.layoutsEnabled ? layout : undefined,
    }),
    onSuccess: (data) => {
      queryClient.setQueryData(settingsKey, data)
      setSaved(true)
    },
    onError: (e) => { if (needsStepUp(e)) setConfirming(true) },
  })
  const busy = save.isPending || changeLogo.isPending || changeLetterhead.isPending
  const letterhead = layout.template === 'LETTERHEAD'
  const missingLetterhead = letterhead && !settings.letterheadFilename
  const upload = (file?: File) => {
    if (!file || busy || !settings.complete) return
    changeLogo.reset()
    setFileError('')
    if (file.size > 2 * 1024 * 1024) {
      setFileError('Logoen kan være opptil 2 MB.')
      return
    }
    changeLogo.mutate(file)
  }
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    if (busy || missingLetterhead) return
    setSaved(false)
    save.mutate()
  }
  const set = (key: keyof typeof address) => (e: { currentTarget: { value: string } }) => {
    const value = e.currentTarget.value
    setAddress((a) => ({ ...a, [key]: value }))
    changed()
  }
  const color = accentColor || noColor

  return (
    <>
    {confirming && <StepUpDialog action="bytte kontonummer" onConfirmed={() => save.mutateAsync()} onClose={() => setConfirming(false)} />}
    <form onSubmit={submit} className="flex flex-col gap-5">
      {!settings.complete && (
        <Notice tone="amber">Fyll inn adresse og kontonummer før du utsteder den første fakturaen. Opplysningene står på hver faktura.</Notice>
      )}

      <GuideSpot step={1}>
        <Section id="fakturaopplysninger" title="På fakturaen" sub="Navn og org.nr. hentes fra Enhetsregisteret. Resten fyller du inn selv.">
          <div className="grid gap-x-6 gap-y-1 rounded-xl bg-canvas px-4 py-2 sm:grid-cols-2">
            <Row label="Navn" value={settings.companyName} />
            <Row label="Org.nr." value={formatOrg(settings.orgNumber) + (settings.vatRegistered ? ' MVA' : '')} />
          </div>
          {!settings.vatRegistered && (
            <p className="m-0 text-xs text-muted">Foretaket er ikke i Merverdiavgiftsregisteret, så fakturaene kan ikke ha MVA. Alle linjer blir «Unntatt».</p>
          )}
          <div className="grid grid-cols-[repeat(auto-fit,minmax(280px,1fr))] gap-4">
            <Field label="Adresse" name="addressLine" required maxLength={200} value={address.addressLine} onChange={set('addressLine')} autoComplete="street-address" />
            <div className="grid grid-cols-[120px_1fr] gap-4">
              <Field label="Postnr." name="postalCode" required inputMode="numeric" maxLength={4} value={address.postalCode} onChange={set('postalCode')} autoComplete="postal-code" />
              <Field label="Sted" name="city" required maxLength={100} value={address.city} onChange={set('city')} autoComplete="address-level2" />
            </div>
          </div>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(220px,1fr))] items-start gap-4">
            <Field label="Kontonummer for innbetaling" name="bankAccount" required inputMode="numeric" placeholder="1234.56.78903"
              value={address.bankAccount} onChange={set('bankAccount')} hint="Kundene betaler hit. Sjekkes mot kontrollsifferet." />
            <Field label="E-post på fakturaen (valgfritt)" name="email" type="email" maxLength={254} value={address.email} onChange={set('email')} />
            <Field label="Telefon (valgfritt)" name="phone" type="tel" maxLength={30} value={address.phone} onChange={set('phone')} />
          </div>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(220px,1fr))] items-start gap-4">
            <Field label="Vår referanse (valgfritt)" name="ourReference" maxLength={100} value={address.ourReference} onChange={set('ourReference')}
              placeholder="Navnet ditt" hint="Kontaktperson som står på fakturaen." />
            <Field label="SWIFT/BIC (valgfritt)" name="swift" maxLength={14} value={address.swift} onChange={set('swift')}
              placeholder="F.eks. DNBANOKK" hint="For betaling fra utlandet. Står i nettbanken din." />
            <div className="flex flex-col gap-1.5 text-sm font-medium">
              <span>IBAN</span>
              <span className="tnum flex min-h-11 items-center rounded-[10px] bg-subtle px-3 font-normal">{settings.iban ?? 'Regnes ut fra kontonummeret'}</span>
              <span className="text-xs font-normal text-muted">Regnes ut fra kontonummeret når du lagrer.</span>
            </div>
          </div>
        </Section>
      </GuideSpot>

      <GuideSpot step={2}>
        <div className="grid items-start gap-5 min-[1100px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
          <div className="flex min-w-0 flex-col gap-5">
            {settings.layoutsEnabled && (
              <Section id="fakturautseende" title="Mal" sub="Velg et ferdig oppsett, eller bruk ditt eget brevark. Gjelder PDF-fakturaer; EHF vises i kundens eget system.">
                <div role="radiogroup" aria-label="Mal" className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
                  {templates.map(([id, name, sub]) => {
                    const on = layout.template === id
                    return (
                      <button key={id} type="button" role="radio" aria-checked={on} disabled={busy}
                        onClick={() => { setLayout((l) => ({ ...l, template: id })); changed() }}
                        className={cx('flex cursor-pointer flex-col gap-2 rounded-xl border-0 p-2.5 text-left', on ? 'bg-brand-wash ring-2 ring-brand' : 'bg-canvas ring-1 ring-line hover:ring-line-strong')}>
                        <Thumb id={id} color={color} />
                        <span className="flex flex-col">
                          <b className="text-[13px]">{name}</b>
                          <span className="text-[11px] text-muted">{sub}</span>
                        </span>
                      </button>
                    )
                  })}
                </div>
              </Section>
            )}

            {letterhead ? (
              <Section title="Eget brevark" sub="Én stående A4-side i PDF. Fakturaen skrives oppå, innenfor margene.">
                {settings.letterheadFilename ? (
                  <div className="flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3">
                    <span className="flex size-10 items-center justify-center rounded-[10px] bg-white text-brand ring-1 ring-line"><Icon name="binders" /></span>
                    <span className="flex min-w-[160px] flex-1 flex-col gap-0.5">
                      <b className="text-sm break-all">{settings.letterheadFilename}</b>
                      <span className="text-xs text-muted">PDF i A4</span>
                    </span>
                    <UploadButton label="Bytt brevark" accept="application/pdf" disabled={busy || !settings.complete} onFile={(f) => changeLetterhead.mutate(f)} />
                    <Button variant="dangerOutline" size="sm" disabled={busy} onClick={() => changeLetterhead.mutate(null)}>Fjern brevark</Button>
                  </div>
                ) : (
                  <DropZone title="Last opp brevark" sub={settings.complete ? 'PDF i A4 · maks 10 MB' : 'Lagre fakturaopplysningene først.'}
                    accept="application/pdf" disabled={busy || !settings.complete} onFile={(f) => changeLetterhead.mutate(f)} />
                )}
                <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
                  {margins.map(([key, label, max]) => (
                    <label key={key} className="flex flex-col gap-1.5 text-sm font-medium">
                      {label}
                      <span className="relative">
                        <input type="number" min={12} max={max} required value={layout[key]} aria-label={`${label} (mm)`}
                          onChange={(e) => { const v = Number(e.currentTarget.value); setLayout((l) => ({ ...l, [key]: v })); changed() }}
                          className={cx(inputClass, 'tnum pr-10')} />
                        <span className="absolute top-1/2 right-3 -translate-y-1/2 text-[13px] text-muted">mm</span>
                      </span>
                    </label>
                  ))}
                </div>
                <span className="text-xs text-muted">Den stiplede rammen i forhåndsvisningen viser hvor fakturainnholdet havner.</span>
                {changeLetterhead.isPending && <p role="status" className="m-0 text-sm">Oppdaterer brevark …</p>}
                {changeLetterhead.error && <p role="alert" className="m-0 text-sm text-negative-text">{changeLetterhead.error.message}</p>}
              </Section>
            ) : (
              <Section id={settings.layoutsEnabled ? undefined : 'fakturautseende'} title="Logo" sub="PNG eller JPEG, maks 2 MB.">
                {settings.hasLogo ? (
                  <div className="flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3">
                    <img className="max-h-12 max-w-40 object-contain" src={invoicesApi.logoUrl(settings.version)} alt="Lagret fakturalogo" />
                    <span className="flex-1" />
                    <UploadButton label="Bytt logo" accept="image/png,image/jpeg" disabled={busy} onFile={upload} />
                    <Button variant="dangerOutline" size="sm" disabled={busy} onClick={() => { setFileError(''); changeLogo.mutate(null) }}>Fjern logo</Button>
                  </div>
                ) : (
                  <div onDragOver={(e) => { e.preventDefault(); if (!busy) setDragging(true) }} onDragLeave={() => setDragging(false)}
                    onDrop={(e) => { e.preventDefault(); setDragging(false); upload(e.dataTransfer.files[0]) }}>
                    <DropZone title="Last opp logo" active={dragging} accept="image/png,image/jpeg" disabled={busy || !settings.complete} onFile={upload}
                      sub={settings.complete ? 'Dra inn en fil, eller klikk for å velge. PNG eller JPEG, maks 2 MB.' : 'Lagre fakturaopplysningene før du laster opp logo.'} />
                  </div>
                )}
                {settings.layoutsEnabled && (
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="text-sm font-medium">Plassering</span>
                    <Segmented label="Plassering av logo" value={layout.logoRight ? 'right' : 'left'}
                      onChange={(v) => { setLayout((l) => ({ ...l, logoRight: v === 'right' })); changed() }}
                      options={[['left', 'Øverst til venstre'], ['right', 'Øverst til høyre']]} />
                  </div>
                )}
                {changeLogo.isPending && <p role="status" className="m-0 text-sm">Oppdaterer logo …</p>}
                {(fileError || changeLogo.error) && <p role="alert" className="m-0 text-sm text-negative-text">{fileError || changeLogo.error?.message}</p>}
              </Section>
            )}

            <Section title="Farge og skrift">
              <fieldset className="m-0 flex flex-col gap-2 border-0 p-0" disabled={busy}>
                <legend className="mb-2 text-sm font-medium">Farge for overskrifter og streker</legend>
                <div className="flex flex-wrap items-center gap-2">
                  <button type="button" aria-pressed={!accentColor} onClick={() => { setAccentColor(''); changed() }}
                    className={cx('min-h-9 cursor-pointer rounded-full border-0 bg-white px-3 text-[13px] font-medium ring-offset-2', accentColor ? 'ring-1 ring-line' : 'ring-2 ring-ink')}>Ingen</button>
                  {colors.map(([name, hex]) => (
                    <button key={hex} type="button" aria-label={name} aria-pressed={accentColor.toUpperCase() === hex} title={name}
                      style={{ backgroundColor: hex }} onClick={() => { setAccentColor(hex); changed() }}
                      className={cx('size-9 cursor-pointer rounded-full border-0 ring-offset-2', accentColor.toUpperCase() === hex ? 'ring-2 ring-ink' : 'ring-1 ring-line')} />
                  ))}
                  <label className="flex items-center gap-2 text-[13px] text-muted">
                    Egen
                    <input type="color" value={color} onChange={(e) => { setAccentColor(e.currentTarget.value); changed() }}
                      className="h-9 w-12 cursor-pointer rounded-lg border border-line bg-white p-1" />
                  </label>
                </div>
              </fieldset>
              {settings.layoutsEnabled && (
                <label className="flex flex-col gap-1.5 text-sm font-medium">
                  Skrift
                  <select value={layout.font} disabled={busy} onChange={(e) => { const v = e.currentTarget.value as InvoiceLayout['font']; setLayout((l) => ({ ...l, font: v })); changed() }}
                    className={inputClass}>
                    {fonts.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
                  </select>
                </label>
              )}
            </Section>

            <Section title="Dette står alltid på fakturaen" sub="Lovpålagt. Kan ikke fjernes eller skjules, uansett mal.">
              <ul className="m-0 grid list-none gap-1.5 p-0 text-[13px] sm:grid-cols-2">
                {required.map((r) => (
                  <li key={r} className="flex items-center gap-2"><Icon name="skjold" size={14} className="shrink-0 text-muted" />{r}</li>
                ))}
              </ul>
              <div className="rounded-[10px] bg-canvas p-3 text-[13px] text-body">
                <b>Utstedte fakturaer beholder utseendet sitt.</b> Endrer du oppsettet nå, gjelder det bare nye fakturaer.
              </div>
            </Section>
          </div>

          <aside aria-label="Forhåndsvisning" className="flex flex-col gap-3 min-[1100px]:sticky min-[1100px]:top-5">
            <div className="flex items-center justify-between gap-2">
              <h2 className="m-0 text-base font-semibold">Forhåndsvisning</h2>
              <Chip tone="gray">A4 · eksempelkunde</Chip>
            </div>
            <div className="mx-auto w-full max-w-[560px]">
              <FakturaArk settings={settings} address={address} layout={settings.layoutsEnabled ? layout : { ...layout, template: 'CLASSIC' }} accent={accentColor || null} />
            </div>
            <span className="text-xs text-muted">Slik blir fakturaen kunden får. Endringene vises med en gang, men gjelder først når du lagrer.</span>
            {settings.complete && <a className={buttonClass('secondary', 'md', 'self-start')} href={invoicesApi.settingsPreviewUrl}
              target="_blank" rel="noopener noreferrer"><Icon name="lastNed" size={18} />Åpne PDF i ny fane</a>}
          </aside>
        </div>
      </GuideSpot>

      <div className="sticky bottom-3 z-20 flex flex-wrap items-center gap-3 self-start rounded-[14px] bg-white px-4 py-3 shadow-[0_6px_24px_rgb(17_24_39/0.12)] ring-1 ring-line">
        <Button type="submit" disabled={busy || missingLetterhead}>{save.isPending ? 'Lagrer …' : 'Lagre'}</Button>
        {missingLetterhead && <span className="text-sm text-warn-text">Last opp brevarket før du lagrer.</span>}
        {save.error && !needsStepUp(save.error) && <span role="alert" className="text-sm text-negative-text">{save.error.message}</span>}
        {saved && <span role="status" className="text-sm text-positive-text">Lagret.</span>}
      </div>

      <Section title="EHF" sub="Elektronisk faktura til bedrifter og offentlige kunder">
        <Row label="Avsender (Peppol-ID)" value={`0192:${settings.orgNumber}`} />
        <Row label="Format" value="EHF Billing 3.0 (Peppol BIS)" />
        <p className="m-0 text-sm text-body">
          Fakturaer og kreditnotaer til kunder med leveringsmåte EHF sendes automatisk når de utstedes. Kjøperreferanse må fylles inn.
          Du ser status på fakturaen. Koble til din egen Recommand-konto under Tilkoblinger.
        </p>
      </Section>
    </form>
    </>
  )
}

function UploadButton({ label, accept, disabled, onFile }: { label: string; accept: string; disabled?: boolean; onFile: (f: File) => void }) {
  return (
    <label className={cx(buttonClass('secondary', 'sm'), disabled ? 'pointer-events-none opacity-50' : 'cursor-pointer')}>
      {label}
      <input type="file" accept={accept} disabled={disabled} aria-label={label} className="sr-only" onChange={(e) => {
        const file = e.currentTarget.files?.[0]
        if (file) onFile(file)
        e.currentTarget.value = ''
      }} />
    </label>
  )
}

function DropZone({ title, sub, accept, disabled, active, onFile }: { title: string; sub: string; accept: string; disabled?: boolean; active?: boolean; onFile: (f: File) => void }) {
  return (
    <label className={cx('flex flex-wrap items-center gap-3 rounded-xl border-2 border-dashed bg-white p-4',
      active ? 'border-brand' : 'border-[#CBD0D8]', disabled ? 'cursor-not-allowed opacity-60' : 'cursor-pointer hover:border-brand')}>
      <Icon name="lastOpp" size={22} strokeWidth={2} className="text-brand" />
      <span className="flex flex-col gap-0.5">
        <b className="text-sm">{title}</b>
        <span className="text-xs text-muted">{sub}</span>
      </span>
      <input type="file" accept={accept} disabled={disabled} aria-label={title} aria-describedby={undefined} className="sr-only" onChange={(e) => {
        const file = e.currentTarget.files?.[0]
        if (file) onFile(file)
        e.currentTarget.value = ''
      }} />
    </label>
  )
}

function Segmented<T extends string>({ value, onChange, options, label }: { value: T; onChange: (v: T) => void; options: Array<[T, string]>; label: string }) {
  return (
    <div role="radiogroup" aria-label={label} className="flex gap-0.5 self-start rounded-[10px] bg-subtle p-[3px]">
      {options.map(([v, l]) => (
        <button key={v} type="button" role="radio" aria-checked={value === v} onClick={() => onChange(v)}
          className={cx('min-h-9 cursor-pointer rounded-lg border-0 px-3.5 text-[13px]', value === v ? 'bg-white font-semibold shadow-chip' : 'bg-transparent font-medium text-body')}>
          {l}
        </button>
      ))}
    </div>
  )
}

/** Lite miniatyrbilde av hver mal, med samme oppsett som fakturaen */
function Thumb({ id, color }: { id: Template; color: string }) {
  const bar = 'absolute h-[4%] rounded-full bg-line'
  const rows = id === 'COMPACT' ? [56, 62, 68, 74] : [58, 68, 78]
  return (
    <span aria-hidden="true" className="relative block w-full overflow-hidden rounded-md bg-white ring-1 ring-line" style={{ aspectRatio: '210 / 190' }}>
      {id === 'LETTERHEAD' ? (
        <>
          <span className="absolute inset-x-0 top-0 h-[18%] bg-[#F3EFE6]" />
          <span className="absolute inset-x-0 bottom-0 h-[7%] bg-[#6B4F2A]" />
          <span className="absolute inset-x-[10%] top-[26%] bottom-[14%] rounded-sm border border-dashed border-brand/70" />
        </>
      ) : (
        <>
          {id === 'MODERN' && <><span className="absolute top-[6%] right-[8%] left-[50%] h-[13%] opacity-20" style={{ background: color }} /><span className="absolute inset-x-[8%] top-[44%] h-[9%] opacity-20" style={{ background: color }} /></>}
          <span className="absolute top-[10%] left-[10%] h-[6%] w-[26%] rounded-sm bg-line-strong" />
          <span className="absolute top-[9%] right-[10%] h-[7%] w-[24%] rounded-sm" style={{ background: color }} />
          <span className={bar} style={{ top: '24%', left: '10%', width: '22%' }} />
          <span className={bar} style={{ top: '24%', left: '54%', width: '36%' }} />
          <span className={bar} style={{ top: '32%', left: '54%', width: '28%' }} />
          <span className="absolute inset-x-[8%] top-[53%] h-px" style={{ background: color }} />
          {rows.map((top) => <span key={top} className={bar} style={{ top: `${top}%`, left: '10%', right: '10%' }} />)}
          <span className="absolute right-[10%] bottom-[6%] left-[46%] h-[5%] opacity-20" style={{ background: color }} />
        </>
      )}
    </span>
  )
}
