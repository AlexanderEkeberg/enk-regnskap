import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Chevron, Icon } from './Icon'
import { CompanyName } from './CompanyName'
import { Button, cx, PageHeader } from './ui'

/* Byggeklosser som er like på Kunder og Leverandører: tall øverst, liste til venstre og kort til høyre. */

export const card = 'rounded-[18px] bg-white shadow-card'
export const heading = 'm-0 text-base font-bold'
export const textLink = 'inline-flex min-h-11 items-center text-sm font-semibold no-underline'

const initials = (name: string) => name.split(/\s+/).filter((w) => /^[\p{L}\d]/u.test(w) && !/^(AS|ENK|ASA)$/i.test(w)).slice(0, 2).map((w) => w[0].toUpperCase()).join('')

/** Tittel med én kort linje om hva siden er til */
export function RegisterHeader({ title, sub, actions }: { title: string; sub: string; actions?: ReactNode }) {
  return <PageHeader eyebrow={<CompanyName />} title={title} sub={<span className="text-[15px] text-body">{sub}</span>} actions={actions} />
}

export function Totals({ items }: { items: Array<{ label: string; value: string; red?: boolean }> }) {
  return (
    <dl className="m-0 grid grid-cols-3 gap-4">
      {items.map((t) => (
        <div key={t.label} className="flex min-w-0 flex-col gap-0.5 rounded-[18px] bg-white px-5 py-3.5 shadow-card">
          <dt className="text-[13px] text-muted">{t.label}</dt>
          <dd className={cx('m-0 text-xl font-bold tracking-[-0.01em]', t.red && 'text-negative-text')}>{t.value}</dd>
        </div>
      ))}
    </dl>
  )
}

export function EmptyRegister({ title, text, action, onAdd }: { title: string; text: string; action: string; onAdd: () => void }) {
  return (
    <section className="flex flex-col items-center gap-2.5 rounded-[18px] bg-white px-6 py-14 text-center shadow-card">
      <h2 className="m-0 text-[22px] font-bold tracking-[-0.01em]">{title}</h2>
      <p className="m-0 mb-3.5 max-w-[420px] text-[15px] leading-normal text-body">{text}</p>
      <Button onClick={onAdd}>{action}</Button>
    </section>
  )
}

/* ---------- Listen ---------- */

export type ListItem = { id: string; name: string; sub: string; amount?: string; late: boolean }
type ListProps<F extends string> = {
  /** «kunder» eller «leverandører» */
  what: string
  className?: string
  /** Søk og filter vises først når det er noe å lete i */
  tools: boolean
  query: string
  onQuery: (q: string) => void
  filters: ReadonlyArray<{ id: F; label: string }>
  filter: F
  onFilter: (id: F) => void
  items: ListItem[]
  selected: string | null
  onPick: (id: string) => void
  /** Teksten når filteret er tomt */
  emptyText: string
}

export function RegisterList<F extends string>({ what, className, tools, query, onQuery, filters, filter, onFilter, items, selected, onPick, emptyText }: ListProps<F>) {
  const q = query.trim()
  return (
    <section aria-label={`Liste over ${what}`} className={cx('w-full min-w-0 shrink-0 overflow-hidden rounded-[18px] bg-white shadow-card lg:w-[300px] xl:w-[340px]', className)}>
      {tools && (
        <div className="flex flex-col gap-2.5 p-3.5">
          <label className="flex min-h-11 items-center gap-2 rounded-[10px] border border-line-strong px-3 text-muted focus-within:border-brand focus-within:ring-3 focus-within:ring-brand/15">
            <Icon name="sok" size={16} strokeWidth={2} className="shrink-0" />
            <span className="sr-only">Søk i {what}</span>
            <input type="search" value={query} onChange={(e) => onQuery(e.target.value)} placeholder="Søk navn eller org.nr." className="min-h-[42px] min-w-0 flex-1 border-0 bg-transparent text-sm text-ink outline-none" />
          </label>
          <div role="group" aria-label={`Filtrer ${what}`} className="flex rounded-[10px] bg-subtle p-1">
            {filters.map((f) => (
              <button key={f.id} type="button" aria-pressed={filter === f.id} onClick={() => onFilter(f.id)} className={cx('min-h-11 flex-auto cursor-pointer rounded-lg px-2 text-sm whitespace-nowrap', filter === f.id ? 'bg-white font-semibold shadow-chip' : 'bg-transparent font-medium')}>
                {f.label}
              </button>
            ))}
          </div>
        </div>
      )}
      {items.map((i) => (
        <button
          key={i.id}
          type="button"
          aria-pressed={i.id === selected}
          onClick={() => onPick(i.id)}
          className={cx('flex min-h-16 w-full cursor-pointer items-center gap-3 border-t border-subtle px-4 py-2.5 text-left', i.id === selected ? 'bg-brand-soft shadow-[inset_3px_0_0_var(--color-brand)]' : 'bg-white hover:bg-canvas')}
        >
          <span aria-hidden="true" className="flex size-10 shrink-0 items-center justify-center rounded-full bg-line text-[13px] font-semibold text-body">{initials(i.name)}</span>
          <span className="flex min-w-0 flex-1 flex-col gap-0.5">
            <span className="text-sm font-semibold wrap-anywhere">{i.name}</span>
            <span className="text-[13px] text-muted">{i.sub}</span>
          </span>
          {i.amount && (
            <span className={cx('flex flex-col items-end whitespace-nowrap', i.late && 'text-negative-text')}>
              <span className="tnum text-sm font-semibold">{i.amount}</span>
              {i.late && <span className="text-xs">Forfalt</span>}
            </span>
          )}
        </button>
      ))}
      <div role="status">
        {items.length === 0 && (
          <div className="flex flex-col items-start gap-1 border-t border-subtle px-4 pt-3 pb-5">
            <b className="text-[15px] wrap-anywhere">{q ? `Ingen treff på «${q}»` : emptyText}</b>
            {q && (
              <>
                <span className="text-sm text-body">Sjekk skrivemåten, eller søk på org.nr.</span>
                <Button variant="secondary" className="mt-2.5" onClick={() => onQuery('')}>Tøm søket</Button>
              </>
            )}
          </div>
        )}
      </div>
    </section>
  )
}

/** Veien tilbake til listen når skjermen bare har plass til én av dem */
export function BackToList({ children, onClick }: { children: string; onClick: () => void }) {
  return (
    <button type="button" onClick={onClick} className="inline-flex min-h-11 cursor-pointer items-center gap-1.5 self-start bg-transparent text-sm font-semibold text-brand-dark lg:hidden">
      <Icon name="venstre" size={18} strokeWidth={2} />
      {children}
    </button>
  )
}

/* ---------- Kortet ---------- */

/** «Arkiver» brukes sjelden og ligger derfor bak tre prikker */
export function MoreMenu({ label, disabled, onArchive }: { label: string; disabled?: boolean; onArchive: () => void }) {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      setOpen(false)
      trigger.current?.focus()
    }
    const onPointer = (e: PointerEvent) => !box.current?.contains(e.target as Node) && setOpen(false)
    window.addEventListener('keydown', onKey)
    window.addEventListener('pointerdown', onPointer)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.removeEventListener('pointerdown', onPointer)
    }
  }, [open])
  return (
    <div ref={box} className="relative">
      <button ref={trigger} type="button" aria-label="Flere handlinger" aria-expanded={open} onClick={() => setOpen(!open)} className="flex size-11 cursor-pointer items-center justify-center rounded-[10px] border border-line-strong bg-white hover:bg-canvas">
        <Icon name="prikker" strokeWidth={3} />
      </button>
      {open && (
        <div className="absolute top-[50px] right-0 z-10 rounded-xl border border-line bg-white p-1.5 shadow-lg">
          <button type="button" disabled={disabled} onClick={onArchive} className="min-h-11 w-[180px] cursor-pointer rounded-lg bg-transparent px-3 text-left text-sm hover:bg-canvas">
            {label}
          </button>
        </div>
      )}
    </div>
  )
}

type NumberItem = { label: string; value: string; red?: boolean; note?: string; noteClass?: string }

/** Tre tall på rad, med en kort forklaring under der det trengs */
export function Numbers({ items }: { items: NumberItem[] }) {
  return (
    <dl className="m-0 grid grid-cols-3 border-t border-line pt-[18px]">
      {items.map((n, i) => (
        <div key={n.label} className={cx('flex min-w-0 flex-col gap-0.5 pr-3.5', i > 0 && 'border-l border-line pl-4')}>
          <dt className="text-[13px] text-muted">{n.label}</dt>
          <dd className={cx('m-0 text-xl font-bold tracking-[-0.01em]', n.red && 'text-negative-text')}>{n.value}</dd>
          {n.note && <dd className={cx('m-0 text-[13px]', n.noteClass)}>{n.note}</dd>}
        </div>
      ))}
    </dl>
  )
}

/** Opplysninger. Bare felt som er fylt ut vises. */
export function Facts({ facts }: { facts: Array<[label: string, value: string]> }) {
  return (
    <section aria-labelledby="h-opplysninger" className={cx(card, 'flex flex-col gap-3.5 p-[22px]')}>
      <h3 id="h-opplysninger" className={heading}>Opplysninger</h3>
      <dl className="m-0 grid grid-cols-[repeat(auto-fit,minmax(170px,1fr))] gap-x-5 gap-y-3.5 text-sm">
        {facts.filter(([, value]) => value).map(([label, value]) => (
          <div key={label} className="flex min-w-0 flex-col gap-0.5">
            <dt className="text-[13px] text-muted">{label}</dt>
            <dd className="m-0 wrap-anywhere">{value}</dd>
          </div>
        ))}
      </dl>
    </section>
  )
}

/* ---------- Siste fakturaer og siste bilag ---------- */

const columns = '@min-[560px]:grid @min-[560px]:grid-cols-[1fr_1.2fr_1.2fr_.9fr_108px_8px] @min-[560px]:gap-3'

/** Hele raden kan trykkes på. Brukes på lenken eller knappen rundt DocCells. */
export const docRowClass = cx('flex min-h-[60px] w-full cursor-pointer items-center gap-3 bg-transparent text-left text-sm text-ink no-underline hover:bg-canvas hover:text-ink @min-[560px]:min-h-12', columns)

/** Kolonner når kortet er bredt nok, ellers to linjer */
export function DocCells({ nr, line, date, due, amount, status }: { nr: string; line: string; date: string; due?: string; amount: string; status: ReactNode }) {
  return (
    <>
      <span className="flex min-w-0 flex-1 flex-col gap-0.5 @min-[560px]:contents">
        <b className="font-semibold">{nr}</b>
        <span className="text-[13px] text-muted @min-[560px]:hidden">{line}</span>
      </span>
      <span className="hidden @min-[560px]:block">{date}</span>
      <span className="hidden @min-[560px]:block">{due ?? '–'}</span>
      <span className="flex flex-col items-end gap-1 @min-[560px]:contents">
        <span className="tnum font-semibold whitespace-nowrap @min-[560px]:text-right">{amount}</span>
        <span className="@min-[560px]:pl-2">{status}</span>
      </span>
      <span className="text-muted [&>svg]:text-inherit"><Chevron /></span>
    </>
  )
}

export function DocList({ title, first, all, children }: { title: string; first: string; all: ReactNode; children: ReactNode }) {
  return (
    <section aria-labelledby="h-siste" className={cx(card, 'px-[22px] py-3.5')}>
      <div className="flex items-center justify-between gap-3">
        <h3 id="h-siste" className={heading}>{title}</h3>
        {all}
      </div>
      <div className="@container">
        <div aria-hidden="true" className={cx('hidden min-h-8 items-center text-xs text-muted', columns)}>
          <span>{first}</span><span>Dato</span><span>Forfall</span><span className="text-right">Beløp</span><span className="pl-2">Status</span>
        </div>
        <ul className="m-0 list-none p-0">{children}</ul>
      </div>
    </section>
  )
}

/* ---------- Skjemaet ---------- */

export type Lookup = 'ingen' | 'henter' | 'funnet' | 'ikke-funnet' | 'nede'
const message = 'flex items-center gap-2.5 rounded-[10px] px-3.5 py-3 text-sm'

/** Svaret fra Enhetsregisteret */
export function LookupMessage({ lookup }: { lookup: Lookup }) {
  return (
    <div role="status">
      {lookup === 'henter' && (
        <div className={cx(message, 'bg-subtle text-body')}>
          <span aria-hidden="true" className="size-[18px] shrink-0 animate-spin rounded-full border-2 border-line-strong border-t-brand motion-reduce:animate-none" />
          Henter fra Enhetsregisteret …
        </div>
      )}
      {lookup === 'funnet' && (
        <div className={cx(message, 'bg-positive-tint text-positive-text')}>
          <Icon name="hake" size={18} strokeWidth={2} className="shrink-0" />
          Funnet i Enhetsregisteret. Navn og adresse er fylt ut.
        </div>
      )}
      {lookup === 'ikke-funnet' && (
        <div className={cx(message, 'bg-subtle')}>
          <Icon name="hjelp" size={18} strokeWidth={2} className="shrink-0" />
          Vi fant ikke nummeret. Sjekk tallene, eller skriv inn navn og adresse selv.
        </div>
      )}
      {lookup === 'nede' && (
        <div className={cx(message, 'bg-subtle')}>
          <Icon name="hjelp" size={18} strokeWidth={2} className="shrink-0" />
          Får ikke kontakt med Enhetsregisteret nå. Skriv inn navn og adresse selv.
        </div>
      )}
    </div>
  )
}
