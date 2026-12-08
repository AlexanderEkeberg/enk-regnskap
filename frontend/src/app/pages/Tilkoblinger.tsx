import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { connectionsApi, type FetchMode, type MailConnection, type MailProvider } from '../../api/connections'
import { Button, Card, Chip, Field, Notice, cx } from '../components/ui'
import { useSession } from '../session'

/*
 * Innstillinger → Tilkoblinger. Foretakets egen e-post brukes til to ting:
 * hente fakturaer inn i bilagsinnboksen, og sende PDF-fakturaer fra egen adresse.
 * Brukeren kobler til selv med app-passord; ingenting bokføres av seg selv.
 */

interface ProviderInfo {
  id: MailProvider
  name: string
  short: string
  steps: Array<{ text: string; link?: { href: string; label: string } }>
  passwordLabel: string
}

const providers: ProviderInfo[] = [
  {
    id: 'ONE_COM',
    name: 'one.com',
    short: 'E-postadresse og passord',
    passwordLabel: 'Passord til e-postkontoen',
    steps: [
      { text: 'Bruk e-postadressen og passordet du logger inn i one.com Webmail med.' },
      { text: 'Serverne fylles ut automatisk (imap.one.com og send.one.com).' },
      {
        text: 'Husker du ikke passordet, kan du sette et nytt i kontrollpanelet hos one.com under E-post.',
        link: { href: 'https://www.one.com/admin/', label: 'Åpne kontrollpanelet hos one.com' },
      },
    ],
  },
  {
    id: 'GMAIL',
    name: 'Gmail / Google Workspace',
    short: 'Med app-passord',
    passwordLabel: 'App-passord fra Google (16 tegn)',
    steps: [
      {
        text: 'Slå på totrinnsbekreftelse på Google-kontoen hvis det ikke er på.',
        link: { href: 'https://myaccount.google.com/signinoptions/two-step-verification', label: 'Totrinnsbekreftelse hos Google' },
      },
      {
        text: 'Lag et app-passord. Kall det for eksempel «Regnskap». Google viser et passord på 16 tegn.',
        link: { href: 'https://myaccount.google.com/apppasswords', label: 'Lag app-passord hos Google' },
      },
      { text: 'Lim inn app-passordet her. Bruk ikke det vanlige Google-passordet ditt.' },
    ],
  },
  {
    id: 'ZOHO_EU',
    name: 'Zoho Mail (EU)',
    short: 'Med app-passord',
    passwordLabel: 'App-passord fra Zoho',
    steps: [
      {
        text: 'Slå på IMAP-tilgang i Zoho Mail: Innstillinger → Mail Accounts → IMAP.',
        link: { href: 'https://mail.zoho.eu/zm/#settings/all/mailaccounts', label: 'Åpne innstillinger i Zoho Mail' },
      },
      {
        text: 'Lag et app-passord under Security → App Passwords. Kall det for eksempel «Regnskap».',
        link: { href: 'https://accounts.zoho.eu/home#security/app_password', label: 'Lag app-passord hos Zoho' },
      },
      { text: 'Lim inn app-passordet her. Serverne (zoho.eu) fylles ut automatisk.' },
    ],
  },
  {
    id: 'OTHER',
    name: 'Annen leverandør',
    short: 'IMAP og SMTP',
    passwordLabel: 'Passord eller app-passord',
    steps: [
      { text: 'Finn IMAP- og SMTP-serveren i hjelpesidene til e-postleverandøren din.' },
      { text: 'IMAP bruker port 993. SMTP bruker port 465 eller 587. Forbindelsen må være kryptert.' },
    ],
  },
]

const providerName = (id: MailProvider | null) => providers.find((p) => p.id === id)?.name ?? ''

function formatTime(iso: string) {
  return new Date(iso).toLocaleString('nb-NO', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' })
}

function Radio({ checked, onChange, title, sub }: { checked: boolean; onChange: () => void; title: string; sub: string }) {
  return (
    <button type="button" role="radio" aria-checked={checked} onClick={onChange}
      className={cx('flex min-h-14 cursor-pointer flex-col items-start gap-0.5 rounded-xl px-3 py-2.5 text-left',
        checked ? 'bg-brand-wash ring-2 ring-brand' : 'bg-white ring-1 ring-line hover:bg-canvas')}>
      <b className="text-sm">{title}</b>
      <span className="text-xs text-muted">{sub}</span>
    </button>
  )
}

function MailForm({ current, onDone, onCancel }: { current: MailConnection; onDone: () => void; onCancel?: () => void }) {
  const client = useQueryClient()
  const [provider, setProvider] = useState<MailProvider>(current.provider ?? 'ONE_COM')
  const [email, setEmail] = useState(current.email ?? '')
  const [password, setPassword] = useState('')
  const [imapHost, setImapHost] = useState(current.provider === 'OTHER' ? current.imapHost ?? '' : '')
  const [smtpHost, setSmtpHost] = useState(current.provider === 'OTHER' ? current.smtpHost ?? '' : '')
  const [smtpPort, setSmtpPort] = useState(current.provider === 'OTHER' ? String(current.smtpPort ?? 465) : '465')
  const [fetchEnabled, setFetchEnabled] = useState(current.connected ? current.fetchEnabled : true)
  const [fetchMode, setFetchMode] = useState<FetchMode>(current.fetchMode)
  const [sendEnabled, setSendEnabled] = useState(current.connected ? current.sendEnabled : true)
  const info = providers.find((p) => p.id === provider)!

  const save = useMutation({
    mutationFn: () => connectionsApi.saveMail({
      provider, email, password, fetchEnabled, fetchMode, sendEnabled, version: current.version,
      ...(provider === 'OTHER' ? { imapHost, imapPort: 993, smtpHost, smtpPort: Number(smtpPort) } : {}),
    }),
    onSuccess: (data) => {
      client.setQueryData(['connections', 'mail'], data)
      onDone()
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    save.mutate()
  }

  return (
    <form onSubmit={submit} className="flex flex-col gap-5">
      <div className="flex flex-col gap-2">
        <span className="text-sm font-medium">Hvor har du jobb-e-posten?</span>
        <div role="radiogroup" aria-label="E-postleverandør" className="grid gap-2 sm:grid-cols-2 lg:grid-cols-4">
          {providers.map((p) => (
            <Radio key={p.id} checked={provider === p.id} onChange={() => setProvider(p.id)} title={p.name} sub={p.short} />
          ))}
        </div>
      </div>

      <ol className="m-0 flex flex-col gap-2 rounded-xl bg-canvas p-4 pl-9 text-sm text-body">
        {info.steps.map((s) => (
          <li key={s.text}>
            {s.text}
            {s.link && <> <a href={s.link.href} target="_blank" rel="noopener noreferrer">{s.link.label} ↗</a></>}
          </li>
        ))}
      </ol>

      <div className="grid gap-4 md:grid-cols-2">
        <Field label="E-postadresse" type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
        <Field label={info.passwordLabel} type="password" autoComplete="new-password" required={!current.connected}
          value={password} onChange={(e) => setPassword(e.target.value)}
          hint={current.connected ? 'La stå tomt for å beholde passordet som er lagret.' : 'Lagres kryptert. Vi viser det aldri igjen.'} />
        {provider === 'OTHER' && <>
          <Field label="IMAP-server (henting)" placeholder="imap.firma.no" required value={imapHost} onChange={(e) => setImapHost(e.target.value)} hint="Port 993" />
          <div className="grid grid-cols-[1fr_110px] gap-3">
            <Field label="SMTP-server (sending)" placeholder="smtp.firma.no" required value={smtpHost} onChange={(e) => setSmtpHost(e.target.value)} />
            <Field label="Port" inputMode="numeric" value={smtpPort} onChange={(e) => setSmtpPort(e.target.value)} hint="465 eller 587" />
          </div>
        </>}
      </div>

      <fieldset className="m-0 flex flex-col gap-3 border-0 p-0">
        <legend className="mb-2 text-sm font-medium">Hva skal e-posten brukes til?</legend>
        <label className="flex items-start gap-2.5 text-sm text-body">
          <input type="checkbox" checked={fetchEnabled} onChange={(e) => setFetchEnabled(e.target.checked)} className="m-0 mt-0.5 size-[18px] accent-brand" />
          <span><b>Hent fakturaer til bilag.</b> PDF- og EHF-vedlegg legges i bilagsinnboksen. Du går gjennom og godkjenner hvert bilag selv.</span>
        </label>
        {fetchEnabled && (
          <div role="radiogroup" aria-label="Hvilke fakturaer" className="ml-7 grid gap-2 sm:grid-cols-2">
            <Radio checked={fetchMode === 'KNOWN_SUPPLIERS'} onChange={() => setFetchMode('KNOWN_SUPPLIERS')}
              title="Bare fra mine leverandører" sub="Kjennes igjen på org.nr., kontonummer eller avsender. Andre vedlegg lagres ikke" />
            <Radio checked={fetchMode === 'ALL'} onChange={() => setFetchMode('ALL')}
              title="Alle fakturaer" sub="Også nye leverandører. Vilkår og reklame legges i «Andre vedlegg»" />
          </div>
        )}
        <label className="flex items-start gap-2.5 text-sm text-body">
          <input type="checkbox" checked={sendEnabled} onChange={(e) => setSendEnabled(e.target.checked)} className="m-0 mt-0.5 size-[18px] accent-brand" />
          <span><b>Send PDF-fakturaer fra denne adressen.</b> Kunden ser at fakturaen kommer fra deg, og svar havner i din innboks.</span>
        </label>
      </fieldset>

      <Notice tone="blue">
        Vi logger inn for å teste før noe lagres. Innboksen åpnes bare for lesing: ingenting merkes som lest, flyttes eller slettes.
      </Notice>
      {save.error && <Notice tone="red">{save.error.message}</Notice>}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Tester tilkoblingen …' : 'Test og lagre'}</Button>
        {onCancel && <Button variant="secondary" onClick={onCancel} disabled={save.isPending}>Avbryt</Button>}
      </div>
    </form>
  )
}

function MailStatus({ current, onEdit }: { current: MailConnection; onEdit: () => void }) {
  const client = useQueryClient()
  const fetchNow = useMutation({
    mutationFn: connectionsApi.fetchMail,
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['connections', 'mail'] })
      void client.invalidateQueries({ queryKey: ['vouchers'] })
    },
  })
  const remove = useMutation({
    mutationFn: connectionsApi.removeMail,
    onSuccess: (data) => client.setQueryData(['connections', 'mail'], data),
  })
  return (
    <div className="flex flex-col gap-4">
      <dl className="m-0 grid gap-x-6 gap-y-2 text-sm sm:grid-cols-[180px_1fr]">
        <dt className="text-muted">E-post</dt><dd className="m-0 font-semibold">{current.email} <span className="font-normal text-muted">({providerName(current.provider)})</span></dd>
        <dt className="text-muted">Hent fakturaer</dt>
        <dd className="m-0">{current.fetchEnabled ? (current.fetchMode === 'ALL' ? 'Ja, alle fakturaer' : 'Ja, bare fra mine leverandører') : 'Nei'}</dd>
        <dt className="text-muted">Send PDF-fakturaer</dt><dd className="m-0">{current.sendEnabled ? 'Ja, fra denne adressen' : 'Nei'}</dd>
        {current.fetchEnabled && <>
          <dt className="text-muted">Sist sjekket</dt>
          <dd className="m-0">{current.lastCheckedAt ? `${formatTime(current.lastCheckedAt)} · ${current.lastResult ?? ''}` : 'Ikke ennå. Sjekkes hvert 15. minutt.'}</dd>
        </>}
      </dl>
      {current.lastOk === false && <Notice tone="red">{current.lastResult} Endre tilkoblingen hvis passordet er byttet.</Notice>}
      {fetchNow.data && <Notice tone="green">{fetchNow.data.result}.</Notice>}
      {(fetchNow.error ?? remove.error) && <Notice tone="red">{(fetchNow.error ?? remove.error)!.message}</Notice>}
      <div className="flex flex-wrap gap-2">
        {current.fetchEnabled && <Button onClick={() => fetchNow.mutate()} disabled={fetchNow.isPending}>{fetchNow.isPending ? 'Henter …' : 'Hent nå'}</Button>}
        <Button variant="secondary" onClick={onEdit}>Endre</Button>
        <Button variant="secondary" disabled={remove.isPending}
          onClick={() => { if (window.confirm('Koble fra e-posten? Bilag som allerede er hentet blir liggende.')) remove.mutate() }}>
          Koble fra
        </Button>
      </div>
    </div>
  )
}

function MailCard() {
  const query = useQuery({ queryKey: ['connections', 'mail'], queryFn: connectionsApi.mail })
  const [editing, setEditing] = useState(false)
  const current = query.data
  return (
    <Card className="flex flex-col gap-5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex flex-col gap-1">
          <h2 className="m-0 text-lg font-semibold">E-post</h2>
          <p className="m-0 text-sm text-muted">Koble til jobb-e-posten din for å hente fakturaer til bilag og sende PDF-fakturaer fra egen adresse.</p>
        </div>
        {current && (current.connected
          ? <Chip tone={current.lastOk === false ? 'red' : 'green'}>{current.lastOk === false ? 'Trenger tilsyn' : 'Tilkoblet'}</Chip>
          : <Chip>Ikke tilkoblet</Chip>)}
      </div>
      {query.error && <Notice tone="red">{query.error.message}</Notice>}
      {current && (current.connected && !editing
        ? <MailStatus current={current} onEdit={() => setEditing(true)} />
        : <MailForm current={current} onDone={() => setEditing(false)} onCancel={current.connected ? () => setEditing(false) : undefined} />)}
    </Card>
  )
}

function RecommandCard() {
  const { orgNumber } = useSession()
  const client = useQueryClient()
  const query = useQuery({ queryKey: ['connections', 'ehf'], queryFn: connectionsApi.ehf })
  const [editing, setEditing] = useState(false)
  const [apiKey, setApiKey] = useState('')
  const [apiSecret, setApiSecret] = useState('')
  const save = useMutation({
    mutationFn: () => connectionsApi.saveEhf(apiKey, apiSecret),
    onSuccess: (data) => {
      client.setQueryData(['connections', 'ehf'], data)
      setEditing(false)
      setApiKey('')
      setApiSecret('')
    },
  })
  const remove = useMutation({
    mutationFn: connectionsApi.removeEhf,
    onSuccess: (data) => client.setQueryData(['connections', 'ehf'], data),
  })
  const current = query.data
  const submit = (e: FormEvent) => {
    e.preventDefault()
    save.mutate()
  }
  return (
    <Card className="flex flex-col gap-5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex flex-col gap-1">
          <h2 className="m-0 text-lg font-semibold">EHF med Recommand</h2>
          <p className="m-0 text-sm text-muted">
            Send EHF til bedrifter og offentlige kunder med din egen gratis konto hos Recommand (25 dokumenter i måneden).
          </p>
        </div>
        {current && (current.connected
          ? <Chip tone={current.playground ? 'amber' : 'green'}>{current.playground ? 'Testmiljø' : 'Tilkoblet'}</Chip>
          : <Chip>Ikke tilkoblet</Chip>)}
      </div>
      {query.error && <Notice tone="red">{query.error.message}</Notice>}
      {current?.connected && !editing ? (
        <div className="flex flex-col gap-4">
          <dl className="m-0 grid gap-x-6 gap-y-2 text-sm sm:grid-cols-[180px_1fr]">
            <dt className="text-muted">Foretak hos Recommand</dt><dd className="m-0 font-semibold">{current.recommandCompany}</dd>
            <dt className="text-muted">API-nøkkel</dt><dd className="m-0">{current.apiKeyHint}</dd>
            <dt className="text-muted">Verifisert hos Recommand</dt><dd className="m-0">{current.verified ? 'Ja' : 'Nei, fullfør verifiseringen hos Recommand'}</dd>
            <dt className="text-muted">Kvittering</dt>
            <dd className="m-0">{current.webhook ? 'Recommand sier fra med en gang fakturaen er levert eller feilet' : 'Sjekkes hos Recommand hvert 10. minutt'}</dd>
          </dl>
          {!current.playground && <Usage used={current.usedThisMonth} limit={current.monthlyLimit} />}
          {current.playground && (
            <Notice tone="amber">Nøkkelen hører til et testmiljø (playground) hos Recommand. EHF-fakturaer sendes ikke ut til kundene.
              Lag en nøkkel i det vanlige teamet når du er klar.</Notice>
          )}
          {remove.error && <Notice tone="red">{remove.error.message}</Notice>}
          <div className="flex flex-wrap gap-2">
            <Button variant="secondary" onClick={() => setEditing(true)}>Bytt nøkkel</Button>
            <Button variant="secondary" disabled={remove.isPending}
              onClick={() => { if (window.confirm('Koble fra Recommand? EHF sendes da ikke før du kobler til igjen.')) remove.mutate() }}>
              Koble fra
            </Button>
          </div>
        </div>
      ) : current && (
        <form onSubmit={submit} className="flex flex-col gap-5">
          <ol className="m-0 flex flex-col gap-2 rounded-xl bg-canvas p-4 pl-9 text-sm text-body">
            <li>Opprett en gratis konto hos Recommand. <a href="https://app.recommand.eu" target="_blank" rel="noopener noreferrer">Åpne Recommand ↗</a></li>
            <li>Legg til foretaket ditt under <b>Companies</b> med org.nr. <b>{orgNumber}</b> og land Norge, og fullfør verifiseringen.</li>
            <li>Lag en API-nøkkel. Kopier både nøkkelen (key_…) og hemmeligheten (secret_…). Hemmeligheten vises bare én gang.
              {' '}<a href="https://app.recommand.eu/api-keys" target="_blank" rel="noopener noreferrer">Lag API-nøkkel ↗</a></li>
            <li>Lim dem inn her. Vi sjekker at nøkkelen virker og finner foretaket ditt hos Recommand.</li>
          </ol>
          <div className="grid gap-4 md:grid-cols-2">
            <Field label="API-nøkkel" placeholder="key_…" autoComplete="off" required value={apiKey} onChange={(e) => setApiKey(e.target.value)} />
            <Field label="Hemmelighet" placeholder="secret_…" type="password" autoComplete="new-password" required value={apiSecret}
              onChange={(e) => setApiSecret(e.target.value)} hint="Lagres kryptert. Vi viser den aldri igjen." />
          </div>
          {save.error && <Notice tone="red">{save.error.message}</Notice>}
          <div className="flex flex-wrap gap-2">
            <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Sjekker nøkkelen …' : 'Koble til Recommand'}</Button>
            {current.connected && <Button variant="secondary" onClick={() => setEditing(false)}>Avbryt</Button>}
          </div>
        </form>
      )}
    </Card>
  )
}

function Usage({ used, limit }: { used: number; limit: number }) {
  const client = useQueryClient()
  const [editing, setEditing] = useState(false)
  const [value, setValue] = useState(String(limit))
  const save = useMutation({
    mutationFn: () => connectionsApi.setEhfLimit(Number(value)),
    onSuccess: (data) => {
      client.setQueryData(['connections', 'ehf'], data)
      setEditing(false)
    },
  })
  const share = Math.min(1, used / limit)
  const tone = used >= limit ? 'bg-negative' : share >= 0.8 ? 'bg-warn' : 'bg-brand'
  const month = new Date().toLocaleString('nb-NO', { month: 'long' })
  return (
    <div className="flex flex-col gap-2 rounded-xl bg-canvas p-4">
      <div className="flex items-baseline justify-between gap-3 text-sm">
        <b>{used} av {limit} EHF brukt i {month}</b>
        {!editing && <button type="button" onClick={() => { setValue(String(limit)); setEditing(true) }}
          className="cursor-pointer border-0 bg-transparent p-0 text-xs text-brand underline">Endre grense</button>}
      </div>
      <div className="h-2 overflow-hidden rounded-full bg-line" role="progressbar" aria-valuemin={0} aria-valuemax={limit} aria-valuenow={used}
        aria-label="EHF brukt denne måneden">
        <div className={cx('h-full rounded-full', tone)} style={{ width: `${share * 100}%` }} />
      </div>
      {used >= limit && <span className="text-xs text-negative-text">Grensen er nådd. Flere EHF denne måneden kan koste penger eller bli avvist hos Recommand.</span>}
      {used < limit && share >= 0.8 && <span className="text-xs text-muted">Du nærmer deg grensen i planen din.</span>}
      {editing && (
        <form className="flex flex-wrap items-end gap-2" onSubmit={(e) => { e.preventDefault(); save.mutate() }}>
          <Field label="Dokumenter per måned i planen" inputMode="numeric" value={value} onChange={(e) => setValue(e.target.value)}
            hint="Gratisplanen hos Recommand har 25." className="w-32" />
          <Button type="submit" size="sm" disabled={save.isPending}>Lagre</Button>
          <Button size="sm" variant="secondary" onClick={() => setEditing(false)}>Avbryt</Button>
        </form>
      )}
      {save.error && <Notice tone="red">{save.error.message}</Notice>}
    </div>
  )
}

export default function Tilkoblinger() {
  const session = useSession()
  return (
    <div className="flex flex-col gap-4">
      {session.mail ? <MailCard /> : null}
      <RecommandCard />
    </div>
  )
}
