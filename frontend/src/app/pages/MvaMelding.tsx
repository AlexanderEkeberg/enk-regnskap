import { useState, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, Navigate, useParams } from 'react-router'
import { accountingApi, formatAmount, formatDate, type VatOverview, type VatPosting, type VatRemark, type VatReturn, type VatReturnLine } from '../../api/accounting'
import { ApiError } from '../../api/client'
import { SystemNotice } from '../../pages/SystemNotice'
import { AppShell } from '../components/AppShell'
import { Icon } from '../components/Icon'
import { Button, buttonClass, cx, Field, inputClass, Notice } from '../components/ui'
import { capital, deadlineText, ended, kr, longDate, MvaChip, MvaStatus, nextTerm, num, payLabel, shortMonths, termHref, termMonths, termName } from '../vat'
import { Quiet, TermChoice, YearSum } from './MvaOversikt'

/*
 * Alt om MVA på én side: terminknapper, beløp og frist, og stegene ved siden av tallene.
 * Bare steget brukeren står på er åpent, og det er aldri mer enn én hovedknapp.
 * Brukeren fører tallene inn hos Skatteetaten selv. Appen sier aldri at noe er sendt.
 * Tallene kommer fra hovedboken og kan ikke redigeres. En levert melding er låst; endringer gir en ny, hel melding.
 */

const SKATTEETATEN = 'https://skatt.skatteetaten.no/web/mva/'

/** 0 % er MVA-pliktig salg med sats null. Unntatt er utenfor MVA-loven. Det er to forskjellige ting. */
const codes: Record<string, { label: string; help: string; why?: string }> = {
  '3': { label: 'Salg med 25 % MVA', help: 'MVA du har fått av kundene' },
  '31': { label: 'Salg med 15 % MVA', help: 'MVA du har fått av kundene' },
  '33': { label: 'Salg med 12 % MVA', help: 'MVA du har fått av kundene' },
  '5': { label: 'Salg med 0 % MVA', help: 'MVA-pliktig, men satsen er 0', why: 'Gjelder for eksempel salg til utlandet. Det er ikke det samme som unntatt MVA.' },
  '6': { label: 'Salg unntatt MVA', help: 'Utenfor MVA-loven', why: 'Gjelder for eksempel undervisning. Det er ikke det samme som 0 % MVA.' },
  '1': { label: 'Kjøp med 25 % MVA', help: 'MVA du har betalt og får trekke fra' },
  '11': { label: 'Kjøp med 15 % MVA', help: 'MVA du har betalt og får trekke fra' },
  '13': { label: 'Kjøp med 12 % MVA', help: 'MVA du har betalt og får trekke fra' },
  '86': { label: 'Tjenester kjøpt fra utlandet', help: 'Går i null: betales og trekkes fra', why: 'Fakturaen har ingen MVA. Appen beregner 25 % og trekker fra det samme.' },
}

const grid = 'grid grid-cols-[minmax(0,1fr)_84px_84px] items-center gap-x-2'

function postingHref(p: VatPosting) {
  if (!p.sourceId) return null
  if (p.sourceType === 'INVOICE' || p.sourceType === 'CREDIT_NOTE') return `/fakturaer/${p.sourceId}`
  return p.sourceType.startsWith('VOUCHER') ? `/bilag/${p.sourceId}` : null
}

function Posting({ p }: { p: VatPosting }) {
  const href = postingHref(p)
  const cls = 'flex min-h-11 min-w-0 flex-col justify-center py-1.5 font-semibold'
  const text = <>{p.description}<span className="text-xs font-normal text-muted">Bilag {p.reference} · {formatDate(p.date)}</span></>
  return href ? <Link to={href} className={cls}>{text}</Link> : <span className={cls}>{text}</span>
}

/* ---------- Tallene ---------- */

function Line({ line }: { line: VatReturnLine }) {
  const { label, help, why } = codes[line.code]
  const outside = line.code === '6'
  // Kjøp trekkes fra, så de vises med minus. Da kan kolonnen summeres nedover.
  // Tjenester fra utlandet vises med både beregnet MVA og fradraget, som er like store.
  const foreign = line.code === '86'
  const signed = (vat: number | string) => (line.sale || foreign ? Number(vat) : -Number(vat))
  return (
    <details className="group border-t border-subtle">
      <summary className={cx(grid, 'min-h-[60px] cursor-pointer list-none px-5 py-2.5 text-sm hover:bg-canvas [&::-webkit-details-marker]:hidden')}>
        <span className="flex min-w-0 items-center gap-2.5">
          <Icon name="ned" size={16} strokeWidth={2.2} className="shrink-0 -rotate-90 text-muted transition-transform group-open:rotate-0" />
          <span className="flex min-w-0 flex-col"><b className="font-semibold">{label}</b><span className="text-xs leading-snug text-muted">{help}</span></span>
        </span>
        <span className="tnum text-right whitespace-nowrap text-body">{num(line.base)}</span>
        <span className={cx('tnum text-right whitespace-nowrap', outside ? 'text-xs text-muted' : 'font-semibold')}>{outside ? 'Ingen MVA' : num(signed(line.vat))}{foreign && <span className="block">{num(-Number(line.vat))}</span>}</span>
      </summary>
      <div className="bg-canvas px-5 py-3">
        {why && <p className="m-0 mb-2 pl-[26px] text-[13px] leading-normal text-body">{why}</p>}
        <ul className="m-0 list-none p-0">
          {line.postings.map((p) => (
            <li key={p.entryId} className={cx(grid, 'border-t border-line pl-[26px] text-[13px] first:border-t-0')}>
              <Posting p={p} />
              <span className="tnum text-right whitespace-nowrap">{formatAmount(p.base) || '0,00'}</span>
              <span className="tnum text-right whitespace-nowrap">{outside ? '–' : formatAmount(signed(p.vat)) || '0,00'}</span>
            </li>
          ))}
        </ul>
        <span className="block pt-1.5 pl-[26px] text-xs text-muted">MVA-kode {line.code}. Er noe feil, retter du det på bilaget eller med en kreditnota.</span>
      </div>
    </details>
  )
}

/** Salg unntatt MVA står etter summen fordi det ikke teller med */
function Numbers({ r }: { r: VatReturn }) {
  const lines = r.lines.filter((l) => l.postings.length > 0)
  const inside = lines.filter((l) => l.code !== '6')
  const outside = lines.filter((l) => l.code === '6')
  const payable = Number(r.amounts.payable)
  return (
    <section aria-labelledby="h-tall" className="min-w-0 overflow-hidden rounded-[18px] bg-white">
      <h2 id="h-tall" className="m-0 px-5 pt-4 pb-3 text-base font-semibold">Tallene
        <span className="block text-[13px] font-normal text-muted">{lines.length > 0 ? 'Trykk på en linje for å se bilagene.' : 'Ingenting er bokført i perioden.'}</span>
      </h2>
      {inside.length > 0 && <div aria-hidden="true" className={cx(grid, 'bg-head px-5 py-2 text-right text-xs text-muted')}><span /><span>Grunnlag</span><span>MVA</span></div>}
      {inside.map((l) => <Line key={l.code} line={l} />)}
      <div className="mx-5 flex items-baseline justify-between gap-4 border-t-2 border-ink py-3.5 font-bold">
        <span>{payLabel(payable)}</span><span className="tnum whitespace-nowrap">{kr(Math.abs(payable))}</span>
      </div>
      {outside.length > 0 && (
        <div className="border-t-4 border-canvas"><p className="m-0 px-5 pt-3 pb-1 text-xs font-semibold text-muted">Ikke med i beløpet</p>{outside.map((l) => <Line key={l.code} line={l} />)}</div>
      )}
    </section>
  )
}

/* ---------- Stegene ---------- */

type StepState = 'done' | 'open' | 'later'

/** @param pay Betalingen skjer utenfor appen og er lett å glemme. Derfor får bare det steget farge. */
function Step({ n, title, state, note, pay, children }: { n: number; title: string; state: StepState; note?: string; pay?: boolean; children?: ReactNode }) {
  return (
    <li aria-current={state === 'open' ? 'step' : undefined} className={cx('relative flex gap-3', pay ? '-mx-5 -mb-5 rounded-b-[18px] border-t border-warn-line bg-warn-soft p-5' : 'pb-5 last:pb-0')}>
      {n < 3 && <span aria-hidden="true" className="absolute top-8 bottom-0 left-[15px] w-0.5 bg-line" />}
      <span className={cx('relative flex size-8 shrink-0 items-center justify-center rounded-full text-sm font-bold', state === 'done' ? 'bg-positive-tint text-positive-text' : state === 'open' ? 'bg-brand text-white' : 'bg-subtle text-muted')}>
        {state === 'done' ? <Icon name="hake" size={15} strokeWidth={3} /> : n}
      </span>
      <div className="flex min-w-0 flex-1 flex-col gap-3.5 pt-1">
        <div className="-mb-2.5 flex flex-col gap-1 last:mb-0">
          <h2 className={cx('m-0 text-base font-semibold', state === 'later' && 'text-muted')}>{title}{state === 'done' && <span className="sr-only"> (ferdig)</span>}</h2>
          {note && <span className="text-[13px] break-words text-muted">{note}</span>}
        </div>
        {children}
      </div>
    </li>
  )
}

/** Det brukeren skal gjøre i steget */
function Lead({ title, children }: { title?: string; children: ReactNode }) {
  return <div className="flex flex-col gap-1">{title && <b className="text-[15px]">{title}</b>}<span className="text-sm leading-normal text-body">{children}</span></div>
}

const box = 'rounded-xl border border-line bg-white px-4 py-1 text-sm'

/* ---------- Steg 1: kontroll ---------- */

/** Beløp med ord, siden et negativt beløp er til gode */
const amountText = (value: number | string) => `${kr(Math.abs(Number(value)))}${Number(value) < 0 ? ' til gode' : ''}`

function Changed({ r }: { r: VatReturn }) {
  return (
    <div className={box}>
      {r.late.map((p) => (
        <div key={p.entryId} className="flex items-center justify-between gap-3 border-b border-subtle py-1">
          <span className="min-w-0"><Posting p={p} /></span><span className="tnum whitespace-nowrap">MVA {formatAmount(p.vat) || '0,00'}</span>
        </div>
      ))}
      <div className="flex justify-between gap-3 py-2.5"><span>Du leverte</span><span className="tnum whitespace-nowrap">{amountText(r.delivered.at(-1)!.amounts.payable)}</span></div>
      <div className="flex justify-between gap-3 border-t border-subtle py-2.5 font-bold"><span>Riktig beløp nå</span><span className="tnum whitespace-nowrap">{amountText(r.amounts.payable)}</span></div>
    </div>
  )
}

const warnBox = 'flex flex-col rounded-xl border border-warn-line bg-warn-soft px-4 py-3 text-sm leading-normal'

/** Skatteetatens egne ord, så brukeren finner igjen det samme valget der */
const remarkNames: Record<VatRemark, string> = {
  CREDIT_NOTE: 'Kreditnota', ACCRUAL: 'Periodisering', WRONG_CODE: 'Feil MVA-kode brukt tidligere',
  SOFTWARE_ERROR: 'Feil i regnskapsprogram', IRREGULAR_INVOICING: 'Avvikende fakturering',
}
type Remarks = Partial<Record<string, VatRemark>>
const remarkOf = (l: VatReturnLine, remarks: Remarks) => remarks[l.code] ?? l.suggestedRemark ?? undefined

function Review({ r, remarks, onRemark, onNext }: { r: VatReturn; remarks: Remarks; onRemark: (code: string, remark: VatRemark) => void; onNext: () => void }) {
  const { unposted, ratesMatch, ledgerMatches } = r.controls
  const ok = unposted.length === 0 && ratesMatch && ledgerMatches
  const last = r.delivered.at(-1)
  return (
    <>
      {last && <><Lead title="Lever en ny melding">Noe ble bokført etter at du leverte {longDate(last.deliveredOn)}. Den nye meldingen erstatter den gamle.</Lead><Changed r={r} /></>}
      {unposted.length > 0 && (
        <>
          <Lead title={`Bokfør ${unposted.length} bilag først`}>Da får du trukket fra MVA-en, og beløpet kan bli lavere.</Lead>
          <div className={warnBox}>{unposted.slice(0, 5).map((u) => <Link key={u.id} to={`/bilag/${u.id}`} className="flex min-h-11 items-center font-semibold break-all">{u.name}, {u.date ? formatDate(u.date) : 'uten dato'}</Link>)}</div>
        </>
      )}
      {!ratesMatch && <div className={warnBox}><b>MVA stemmer ikke med grunnlag og sats</b>Avviket er over 10 kroner. Åpne linjene i «Tallene» og se etter feil i bilagene.</div>}
      {!ledgerMatches && <div className={warnBox}><b>Tallene stemmer ikke med hovedboken</b>Noe er ført på en MVA-konto uten MVA-kode. Kontakt driftsansvarlig før du leverer.</div>}
      {ok && !last && (r.status === 'OVERDUE'
        ? <Lead title="Lever så snart du kan">Skatteetaten kan gi tvangsmulkt for hver dag meldingen mangler.</Lead>
        : Number(r.amounts.payable) < 0
          ? <Lead title="Du får penger tilbake">Lever meldingen, så betaler Skatteetaten deg.</Lead>
          : <Lead>Vi har regnet ut alt fra fakturaene og bilagene dine. Alle bilag er bokført.</Lead>)}
      <form className="flex flex-col gap-3.5" onSubmit={(e) => { e.preventDefault(); onNext() }}>
        {r.lines.filter((l) => l.remarkRequired).map((l) => (
          <label key={l.code} className="flex flex-col gap-1.5 text-sm font-medium">
            Hvorfor er «{codes[l.code].label}» negativt?
            <select required value={remarkOf(l, remarks) ?? ''} onChange={(e) => onRemark(l.code, e.currentTarget.value as VatRemark)} className={inputClass}>
              <option value="" disabled>Velg forklaring</option>
              {Object.entries(remarkNames).map(([value, name]) => <option key={value} value={value}>{name}</option>)}
            </select>
            <span className="text-xs font-normal text-muted">Skatteetaten krever en forklaring.{l.suggestedRemark && ' Vi foreslår «Kreditnota» fordi du har laget en i perioden.'}</span>
          </label>
        ))}
        <div className="flex flex-wrap gap-2">
          {unposted.length > 0 && <Link to="/bilag" className={buttonClass('primary', 'lg')}>Bokfør bilagene</Link>}
          <Button size="lg" type="submit" variant={ok ? 'primary' : 'secondary'}>{ok && <Icon name="hake" size={17} strokeWidth={2.2} />}{unposted.length > 0 ? 'Fortsett uten dem' : ok ? 'Tallene er riktige' : 'Fortsett likevel'}</Button>
        </div>
      </form>
    </>
  )
}

/* ---------- Steg 2: levering ---------- */

function CopyRow({ label, value, shown = num(value) }: { label: string; value: number | string; shown?: string }) {
  const [copied, setCopied] = useState(false)
  return (
    <div className="flex items-center gap-3 border-t border-subtle py-2 first:border-t-0">
      <span className="flex min-w-0 flex-1 flex-col"><span className="text-xs text-muted">{label}</span><b className="tnum text-base whitespace-nowrap">{shown}</b></span>
      <Button variant="secondary" size="sm" className="min-h-11 min-w-[104px]" onClick={() => void navigator.clipboard.writeText(String(value)).then(() => {
        setCopied(true)
        window.setTimeout(() => setCopied(false), 2000)
      }, () => undefined)}>
        <Icon name={copied ? 'hake' : 'kopier'} size={15} strokeWidth={2} /><span aria-live="polite">{copied ? 'Kopiert' : 'Kopier'}</span><span className="sr-only"> {label}</span>
      </Button>
    </div>
  )
}

function Deliver({ r, remarks, onDone }: { r: VatReturn; remarks: Remarks; onDone: () => void }) {
  const client = useQueryClient()
  const corrected = r.delivered.length > 0
  const needRemark = r.lines.filter((l) => l.remarkRequired)
  const deliver = useMutation({
    mutationFn: (body: { deliveredOn: string; reference: string }) =>
      accountingApi.markVatDelivered(r.year, r.term, {
        ...body, fingerprint: r.fingerprint, version: r.delivered.length + 1,
        remarks: Object.fromEntries(needRemark.map((l) => [l.code, remarkOf(l, remarks)])),
      }),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: ['accounting'] })
      onDone()
    },
  })
  const used = r.lines.filter((l) => Number(l.base) !== 0 || Number(l.vat) !== 0)
  const payable = Number(r.amounts.payable)
  const stale = deliver.error instanceof ApiError && (deliver.error.code === 'NUMBERS_CHANGED' || deliver.error.code === 'ALREADY_DELIVERED')
  return (
    <>
      <Lead title="Lever selv hos Skatteetaten">{corrected ? 'Skriv inn alle tallene på nytt.' : 'Åpne Skatteetaten, velg perioden og skriv inn tallene.'} Appen sender ingenting for deg.</Lead>
      <dl className={cx(box, 'm-0 [&_dd]:m-0 [&_dd]:text-right [&_dd]:font-semibold [&_dt]:text-muted [&>div]:flex [&>div]:justify-between [&>div]:gap-4 [&>div]:border-t [&>div]:border-subtle [&>div]:py-2.5 [&>div:first-child]:border-t-0')}>
        <div><dt>Periode</dt><dd>{capital(termName(r.term))} {r.year}</dd></div>
        <div><dt>{payLabel(payable)}</dt><dd className="tnum">{kr(Math.abs(payable))}</dd></div>
        {needRemark.map((l) => <div key={l.code}><dt>Merknad på kode {l.code}</dt><dd>{remarkNames[remarkOf(l, remarks)!]}</dd></div>)}
      </dl>
      <a href={SKATTEETATEN} target="_blank" rel="noopener noreferrer" className={buttonClass('primary', 'lg', 'self-start')}><Icon name="ekstern" size={17} strokeWidth={2.2} />Åpne Skatteetaten</a>
      {used.length > 0 && (
        <Quiet title="Kopier tallene">
          <div className={box}>
            {used.flatMap((l) => {
              const row = (what: string, value: number | string) => <CopyRow key={`${l.code}-${what}`} label={`${codes[l.code].label}, ${what} · kode ${l.code}`} value={value} />
              if (l.code === '86') return [row('grunnlag', l.base), row('MVA', l.vat), row('fradrag', l.vat)]
              if (!l.sale) return [row('fradrag', l.vat)]
              return l.code === '5' || l.code === '6' ? [row('grunnlag', l.base)] : [row('grunnlag', l.base), row('MVA', l.vat)]
            })}
          </div>
        </Quiet>
      )}
      <form className="flex flex-col gap-3 border-t border-subtle pt-4" onSubmit={(e) => {
        e.preventDefault()
        const data = new FormData(e.currentTarget)
        if (!window.confirm('Har du fått kvittering fra Skatteetaten? Meldingen låses her, og det kan ikke angres.')) return
        deliver.mutate({ deliveredOn: String(data.get('date')), reference: String(data.get('reference')) })
      }}>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Levert dato" name="date" type="date" required defaultValue={r.today} max={r.today} />
          <Field label="Referanse (valgfritt)" name="reference" maxLength={100} placeholder="Fra kvitteringen" />
        </div>
        {deliver.isError && (
          <div role="alert" className="flex flex-col items-start gap-2 rounded-[10px] bg-negative-tint p-3 text-sm text-negative-text">
            {deliver.error.message}
            {stale && <Button size="sm" variant="secondary" onClick={() => void client.invalidateQueries({ queryKey: ['accounting'] }).then(onDone)}>Vis nye tall</Button>}
          </div>
        )}
        <div className="flex flex-wrap gap-2">
          <Button type="submit" variant="secondary" disabled={deliver.isPending}>Marker som levert</Button>
          <Button variant="link" className="px-2!" onClick={onDone}>Tilbake</Button>
        </div>
        <span className="text-[13px] leading-normal text-muted">Trykk når du har fått kvittering fra Skatteetaten.</span>
      </form>
    </>
  )
}

/* ---------- Steg 3: betaling ---------- */

function PayInfo({ label, children }: { label: string; children: ReactNode }) {
  return <div className="flex min-h-[52px] flex-col justify-center border-t border-subtle py-2"><span className="text-xs text-muted">{label}</span><b className="text-base leading-snug">{children}</b></div>
}

/** Oppgjøret med Skatteetaten. Brukeren betaler i nettbanken, og appen bokfører det som er betalt eller mottatt. */
function Settlement({ r, main }: { r: VatReturn; main: boolean }) {
  const client = useQueryClient()
  const [undoing, setUndoing] = useState(false)
  const done = async () => {
    setUndoing(false)
    await client.invalidateQueries({ queryKey: ['accounting'] })
  }
  const pay = useMutation({ mutationFn: (paidOn: string) => accountingApi.markVatPaid(r.year, r.term, { paidOn, outstanding: r.payment.outstanding }), onSuccess: done })
  const undo = useMutation({ mutationFn: () => accountingApi.undoVatPaid(r.year, r.term), onSuccess: done })
  const left = Number(r.payment.outstanding)
  const { paidOn } = r.payment
  const error = pay.error ?? undo.error
  return (
    <>
      {left > 0 && (
        <>
          <Lead>{main ? 'Du har levert meldingen. Nå må du betale selv. Appen betaler ikke for deg.' : 'Dette gjelder meldingen du allerede har levert.'}</Lead>
          <div className={box}>
            <CopyRow label="Beløp" value={left} shown={kr(left)} />
            <PayInfo label="Kontonummer og KID">Står på kvitteringen hos Skatteetaten</PayInfo>
            <PayInfo label="Betal innen">{longDate(r.deadline)}</PayInfo>
          </div>
        </>
      )}
      {left < 0 && <Lead title={main ? 'Nå venter du på pengene' : undefined}>Skatteetaten betaler <b className="whitespace-nowrap">{kr(-left)}</b> til kontoen de har registrert på foretaket.</Lead>}
      {left !== 0 && (
        <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); pay.mutate(String(new FormData(e.currentTarget).get('paidOn'))) }}>
          <Field label={left > 0 ? 'Betalt dato' : 'Mottatt dato'} name="paidOn" type="date" required defaultValue={r.today} max={r.today} />
          <Button type="submit" variant={main ? 'primary' : 'secondary'} disabled={pay.isPending}><Icon name="hake" size={17} strokeWidth={2.2} />{left > 0 ? 'Marker som betalt' : 'Marker som mottatt'}</Button>
          <span className="basis-full text-[13px] text-muted">{left > 0 ? 'Trykk når du har betalt i nettbanken.' : 'Trykk når pengene er kommet.'}</span>
        </form>
      )}
      {paidOn && (
        <div className="flex flex-wrap items-center justify-between gap-3 text-sm">
          <span>Sist registrert {longDate(paidOn)}. {Number(r.payment.paid) === 0 ? '' : `Til sammen ${Number(r.payment.paid) > 0 ? 'betalt' : 'mottatt'} ${kr(Math.abs(Number(r.payment.paid)))}.`}</span>
          {undoing
            ? <span className="flex gap-2"><Button size="sm" variant="dangerOutline" disabled={undo.isPending} onClick={() => undo.mutate()}>Ja, angre</Button><Button size="sm" variant="secondary" onClick={() => setUndoing(false)}>Avbryt</Button></span>
            : <Button size="sm" variant="secondary" onClick={() => { pay.reset(); setUndoing(true) }}>Angre siste</Button>}
        </div>
      )}
      {error && <Notice tone="red">{error.message}</Notice>}
    </>
  )
}

/* ---------- Siden ---------- */

const thisYear = new Date().getFullYear()
const arrow = 'flex size-11 items-center justify-center rounded-[10px] border border-line-strong bg-white text-ink hover:bg-canvas'

function YearPicker({ year }: { year: number }) {
  const step = (to: number, icon: 'venstre' | 'hoyre') => (to > thisYear || to < thisYear - 2
    ? <span aria-hidden="true" className={cx(arrow, 'opacity-35')}><Icon name={icon} size={18} /></span>
    : <Link to={`/regnskap/mva/${to}`} aria-label={`Vis ${to}`} className={arrow}><Icon name={icon} size={18} /></Link>)
  return <div className="flex items-center gap-1">{step(year - 1, 'venstre')}<b className="tnum min-w-14 text-center text-lg">{year}</b>{step(year + 1, 'hoyre')}</div>
}

function TermPicker({ overview, term }: { overview: VatOverview; term: number }) {
  return (
    <nav aria-label={`Terminer i ${overview.year}`} className="grid grid-cols-3 gap-2 md:grid-cols-6">
      {overview.terms.map((t) => (
        <Link key={t.term} to={termHref(overview.year, t.term)} aria-current={t.term === term ? 'page' : undefined}
          className={cx('flex min-h-[60px] flex-col items-center justify-center gap-0.5 rounded-xl border bg-white px-1 text-ink no-underline hover:text-ink', t.term === term ? 'border-brand ring-1 ring-brand' : 'border-line hover:border-line-strong')}>
          <b className="text-sm whitespace-nowrap">{shortMonths(t.term)}</b>
          {(overview.vatRegistered || t.status === 'DELIVERED') && <MvaStatus of={t} />}
        </Link>
      ))}
    </nav>
  )
}

export default function MvaMelding() {
  const params = useParams()
  const year = params.year === undefined ? thisYear : Number(params.year)
  const valid = Number.isInteger(year) && year >= 2000 && year <= 2100
  const overview = useQuery({ queryKey: ['accounting', 'vat-returns', year], queryFn: () => accountingApi.vatReturns(year), enabled: valid })
  // Uten år i adressen kan det være forrige års siste termin som venter
  const previous = useQuery({ queryKey: ['accounting', 'vat-returns', year - 1], queryFn: () => accountingApi.vatReturns(year - 1), enabled: valid && params.year === undefined })
  if (!valid) return <AppShell active="regnskap" demo={false}><SystemNotice inline /></AppShell>
  const failed = overview.isError ? overview : previous.isError ? previous : null
  const o = overview.data
  if (failed || !o || (params.year === undefined && !previous.data)) {
    return <AppShell active="regnskap" demo={false}>{failed ? <SystemNotice inline error={failed.error} retry={() => void failed.refetch()} /> : <p role="status" className="m-0 text-sm text-muted">Henter MVA …</p>}</AppShell>
  }
  const term = o.terms.find((t) => String(t.term) === params.term)
  if (!term) {
    // Velger terminen som trenger brukeren først. Ellers den siste som er over.
    const waiting = previous.data?.vatRegistered && previous.data.terms.find((t) => t.changed || Number(t.payment.outstanding) > 0 || (t.status !== 'DELIVERED' && t.status !== 'OUTSIDE'))
    const chosen = nextTerm(o.terms, o.today) ?? o.terms.findLast((t) => ended(t, o.today)) ?? o.terms[0]
    return <Navigate replace to={params.year === undefined && waiting ? termHref(year - 1, waiting.term) : termHref(year, chosen.term)} />
  }
  return (
    <AppShell active="regnskap" demo={false}>
      <div className="flex w-full max-w-[1120px] flex-col gap-4">
        <header className="flex flex-wrap items-end justify-between gap-3">
          <h1 className="m-0 text-[30px] leading-tight font-bold tracking-[-0.02em]">MVA-melding</h1>
          <YearPicker year={year} />
        </header>
        {!o.annual && <TermPicker overview={o} term={term.term} />}
        {/* Ny termin starter alltid på første steg */}
        <Melding key={`${year}-${term.term}`} year={year} term={term.term} />
        <div className="flex flex-col border-t border-line pt-2">
          <YearSum overview={o} />
          {o.vatRegistered && <TermChoice overview={o} />}
        </div>
      </div>
    </AppShell>
  )
}

function Melding({ year, term }: { year: number; term: number }) {
  const [confirmed, setConfirmed] = useState(false)
  const [remarks, setRemarks] = useState<Remarks>({})
  const query = useQuery({ queryKey: ['accounting', 'vat-return', year, term], queryFn: () => accountingApi.vatReturn(year, term) })
  const r = query.data
  if (!r) return query.isError ? <SystemNotice inline error={query.error} retry={() => void query.refetch()} /> : <p role="status" className="m-0 text-sm text-muted">Henter MVA-meldingen …</p>
  const running = r.today <= r.to
  // Hentes nye tall, kan en linje ha blitt negativ. Da må brukeren tilbake og velge forklaring.
  const reviewed = confirmed && r.lines.every((l) => !l.remarkRequired || remarkOf(l, remarks))
  const last = r.delivered.at(-1)
  const delivered = last !== undefined && !r.changed
  const payable = Number(r.amounts.payable)
  const left = Number(r.payment.outstanding)
  const settled = delivered && left === 0
  const steps = (r.vatRegistered && !running) || last !== undefined
  // Kode 6 er utenfor MVA-loven og teller ikke med i grensen
  const overLimit = term === 0 && r.lines.reduce((sum, l) => (l.sale && l.code !== '6' ? sum + Number(l.base) : sum), 0) > 1_000_000
  const late = r.status === 'OVERDUE' && r.vatRegistered
  const refund = last && left !== 0 ? left < 0 : payable < 0
  const nothing = payable === 0 && left === 0 && !r.payment.paidOn
  const months = termMonths(term)
  const amountLabel = settled && payable !== 0 && r.payment.paidOn ? (payable < 0 ? 'mottatt' : 'betalt') : payLabel(payable).toLowerCase()
  return (
    <>
      <section aria-label="Beløp og frist" className={cx('flex flex-wrap items-center justify-between gap-x-8 gap-y-3 rounded-[18px] bg-white px-6 py-5', late && 'ring-2 ring-negative-line')}>
        <div className="flex flex-col">
          <span className="flex flex-wrap items-center gap-2 text-[15px] font-semibold">{term === 0 ? `Hele ${year}` : `${capital(months)} ${year}`}{(r.vatRegistered || last) && <MvaChip of={r} />}</span>
          <span className="flex flex-wrap items-baseline gap-x-2.5">
            <b className="tnum text-[40px] leading-tight tracking-[-0.02em] whitespace-nowrap">{kr(Math.abs(payable))}</b>
            <span className="text-[15px] text-body">{amountLabel}{running && ' så langt'}</span>
          </span>
        </div>
        {r.vatRegistered && (
          <div className="flex flex-col gap-0.5 text-[15px] text-body min-[640px]:text-right">
            <span>Frist <b className="text-ink">{longDate(r.deadline)}</b></span>
            {!settled && r.status !== 'OUTSIDE' && <span className={cx(r.deadline < r.today && 'font-semibold text-negative-text')}>{capital(deadlineText(r.deadline, r.today))}</span>}
          </div>
        )}
      </section>

      {!r.vatRegistered && <Notice>Foretaket er ikke registrert i MVA-registeret, så du skal ikke levere MVA-melding.</Notice>}
      {overLimit && <Notice tone="amber">Du har solgt for mer enn 1 million kroner med MVA-plikt i {year}. Grensen for årstermin er 1 million. Ta kontakt med Skatteetaten.</Notice>}
      {r.status === 'OUTSIDE' && r.vatRegistered && <Notice>Perioden var over før du begynte å bruke appen. Har du levert den et annet sted, trenger du ikke gjøre noe her.</Notice>}

      <div className="grid items-start gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.1fr)]">
        <div className="flex min-w-0 flex-col gap-4 empty:hidden">
          {r.vatRegistered && running && <Calm icon="klokke" title="Du trenger ikke gjøre noe nå">Beløpet endrer seg til perioden er slutt. Du kan levere når {months.split('–')[1]} er over.</Calm>}
          {settled && <Calm icon="hake" title="Alt er ferdig">{nothing ? 'Meldingen er levert, og det var ingenting å betale.' : 'Meldingen er levert, og oppgjøret er ferdig. Du trenger ikke gjøre noe mer.'}</Calm>}
          {steps && (
            <ol aria-label="Steg" className="m-0 flex list-none flex-col rounded-[18px] bg-white p-5">
              <Step n={1} title="Se over tallene" state={delivered || reviewed ? 'done' : 'open'} note={delivered || reviewed ? 'Tallene er klare' : undefined}>
                {!delivered && !reviewed && <Review r={r} remarks={remarks} onRemark={(code, remark) => setRemarks((m) => ({ ...m, [code]: remark }))} onNext={() => setConfirmed(true)} />}
              </Step>
              <Step n={2} title={last && !delivered ? 'Lever korrigert melding' : 'Lever til Skatteetaten'} state={delivered ? 'done' : reviewed ? 'open' : 'later'}
                note={delivered ? `Levert av deg ${longDate(last.deliveredOn)}${last.reference ? ` · referanse ${last.reference}` : ''}` : undefined}>
                {!delivered && reviewed && <Deliver r={r} remarks={remarks} onDone={() => setConfirmed(false)} />}
                {r.delivered.length > 1 && delivered && (
                  <details className="text-sm"><summary className="cursor-pointer font-semibold text-brand">Tidligere leverte meldinger</summary>
                    <ul className="m-0 mt-2 flex list-none flex-col gap-1 p-0">{r.delivered.slice(0, -1).map((d) => <li key={d.version}>{longDate(d.deliveredOn)} · {payLabel(d.amounts.payable).toLowerCase()} {kr(Math.abs(Number(d.amounts.payable)))}{d.reference && ` · ${d.reference}`}</li>)}</ul>
                  </details>
                )}
              </Step>
              <Step n={3} title={nothing ? 'Ingenting å betale' : refund ? 'Få pengene' : 'Betal i nettbanken'} state={settled ? 'done' : delivered ? 'open' : 'later'} pay={delivered && left > 0}>
                {last && (left !== 0 || r.payment.paidOn) && <Settlement r={r} main={delivered} />}
              </Step>
            </ol>
          )}
        </div>
        <Numbers r={r} />
      </div>
    </>
  )
}

function Calm({ icon, title, children }: { icon: 'klokke' | 'hake'; title: string; children: ReactNode }) {
  return (
    <section className="flex gap-3 rounded-[18px] bg-white p-5">
      <Icon name={icon} size={22} className={cx('mt-0.5 shrink-0', icon === 'hake' ? 'text-positive-text' : 'text-muted')} />
      <span className="flex flex-col gap-1"><h2 className="m-0 text-base font-semibold">{title}</h2><span className="text-sm leading-normal text-body">{children}</span></span>
    </section>
  )
}
