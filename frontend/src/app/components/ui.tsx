import type { ButtonHTMLAttributes, InputHTMLAttributes, ReactNode, SelectHTMLAttributes } from 'react'
import { Link } from '../router'

/** Slår sammen klassenavn og hopper over tomme verdier */
export const cx = (...parts: Array<string | false | null | undefined>) => parts.filter(Boolean).join(' ')

/* ---------- Logo ---------- */

export function Logo({ size = 'md', dark = false }: { size?: 'sm' | 'md'; dark?: boolean }) {
  return (
    <div className="flex items-center gap-2.5">
      <div
        className={cx(
          'flex items-center justify-center rounded-[9px] bg-brand font-bold text-white',
          size === 'sm' ? 'size-8 text-[13px]' : 'size-9 text-base',
        )}
      >
        AE
      </div>
      <span className={cx('font-bold tracking-[-0.01em]', size === 'sm' ? 'text-[17px]' : 'text-lg', dark && 'text-white')}>
        Regnskap
      </span>
    </div>
  )
}

/* ---------- Knapper ---------- */

type Variant = 'primary' | 'secondary' | 'soft' | 'danger' | 'success' | 'link' | 'dangerOutline'
type Size = 'sm' | 'md' | 'lg'

const variants: Record<Variant, string> = {
  primary: 'bg-brand text-white hover:bg-brand-dark hover:text-white',
  secondary: 'border border-line-strong bg-white text-ink hover:bg-canvas hover:text-ink',
  soft: 'border border-brand-ring bg-brand-wash text-brand hover:bg-brand-tint',
  danger: 'bg-negative text-white hover:bg-negative-text hover:text-white',
  success: 'bg-positive text-white hover:bg-positive-text hover:text-white',
  dangerOutline: 'border border-line-strong bg-white text-negative-text hover:bg-negative-wash',
  link: 'bg-transparent !px-0 text-brand hover:text-brand-dark',
}
const sizes: Record<Size, string> = {
  sm: 'min-h-9 px-3.5 text-[13px] rounded-[9px]',
  md: 'min-h-11 px-4 text-sm rounded-[10px]',
  lg: 'min-h-12 px-5 text-[15px] rounded-[10px]',
}

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: Variant
  size?: Size
  /** Gjør knappen til en lenke til en annen side i designet */
  to?: string
}

export function buttonClass(variant: Variant = 'primary', size: Size = 'md', extra?: string) {
  return cx(
    'inline-flex cursor-pointer items-center justify-center gap-2 font-semibold no-underline transition-colors disabled:cursor-not-allowed disabled:opacity-50',
    variants[variant],
    sizes[size],
    extra,
  )
}

export function Button({ variant = 'primary', size = 'md', to, className, children, type = 'button', ...rest }: ButtonProps) {
  const cls = buttonClass(variant, size, className)
  if (to) {
    return (
      <Link to={to} className={cls}>
        {children}
      </Link>
    )
  }
  return (
    <button type={type} className={cls} {...rest}>
      {children}
    </button>
  )
}

/* ---------- Kort og overskrifter ---------- */

export function Card({ className, children, as: Tag = 'section' }: { className?: string; children: ReactNode; as?: 'section' | 'div' | 'aside' }) {
  return <Tag className={cx('flex flex-col gap-3 rounded-[18px] bg-white p-5', className)}>{children}</Tag>
}

export function CardTitle({ children, sub, id }: { children: ReactNode; sub?: ReactNode; id?: string }) {
  return (
    <div className="flex flex-col gap-0.5">
      <h2 id={id} className="m-0 text-base font-semibold">
        {children}
      </h2>
      {sub && <span className="text-[13px] text-muted">{sub}</span>}
    </div>
  )
}

type PageHeaderProps = {
  title: ReactNode
  eyebrow?: ReactNode
  back?: { to: string; label: string }
  sub?: ReactNode
  actions?: ReactNode
}

export function PageHeader({ title, eyebrow, back, sub, actions }: PageHeaderProps) {
  return (
    <header className="flex flex-wrap items-end justify-between gap-4">
      <div className="flex flex-col gap-1">
        {back && (
          <Link to={back.to} className="text-[13px] no-underline">
            ← {back.label}
          </Link>
        )}
        {eyebrow && <div className="text-[13px] text-muted">{eyebrow}</div>}
        <h1 className="m-0 text-[34px] leading-tight font-bold tracking-[-0.02em]">{title}</h1>
        {sub && <div className="text-[13px] text-muted">{sub}</div>}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </header>
  )
}

/* ---------- Merkelapper ---------- */

export type Tone = 'gray' | 'blue' | 'green' | 'red' | 'amber'

const tones: Record<Tone, string> = {
  gray: 'bg-subtle text-body',
  blue: 'bg-brand-tint text-brand-dark',
  green: 'bg-positive-tint text-positive-text',
  red: 'bg-negative-tint text-negative-text',
  amber: 'bg-warn-soft text-warn-text',
}

export function Chip({ tone = 'gray', children, className }: { tone?: Tone; children: ReactNode; className?: string }) {
  return (
    <span className={cx('inline-flex items-center rounded-full px-2.5 py-[3px] text-xs font-semibold whitespace-nowrap', tones[tone], className)}>
      {children}
    </span>
  )
}

export function Dot({ className }: { className: string }) {
  return <span aria-hidden="true" className={cx('inline-block size-2 shrink-0 rounded-full', className)} />
}

/* ---------- Skjemafelter ---------- */

export const inputClass =
  'box-border min-h-11 w-full rounded-[10px] border border-line-strong bg-white px-3 text-sm font-normal text-ink outline-none focus:border-brand focus:ring-3 focus:ring-brand/15'

type FieldProps = InputHTMLAttributes<HTMLInputElement> & { label: ReactNode; hint?: ReactNode; srOnlyLabel?: boolean }

export function Field({ label, hint, srOnlyLabel, className, ...rest }: FieldProps) {
  return (
    <label className="flex flex-col gap-1.5 text-sm font-medium">
      <span className={srOnlyLabel ? 'sr-only' : undefined}>{label}</span>
      <input className={cx(inputClass, className)} {...rest} />
      {hint && <span className="text-xs font-normal text-muted">{hint}</span>}
    </label>
  )
}

type SelectProps = SelectHTMLAttributes<HTMLSelectElement> & { label?: ReactNode; options: string[]; hint?: ReactNode }

export function Select({ label, options, hint, className, ...rest }: SelectProps) {
  const select = (
    <select className={cx(inputClass, 'px-2.5', className)} {...rest}>
      {options.map((o) => (
        <option key={o}>{o}</option>
      ))}
    </select>
  )
  if (!label) return select
  return (
    <label className="flex flex-col gap-1.5 text-sm font-medium">
      {label}
      {select}
      {hint}
    </label>
  )
}

export function Checkbox({ label, defaultChecked }: { label: ReactNode; defaultChecked?: boolean }) {
  return (
    <label className="flex items-center gap-2.5 text-sm text-body">
      <input type="checkbox" defaultChecked={defaultChecked} className="m-0 size-[18px] accent-brand" />
      {label}
    </label>
  )
}

/** Av/på-bryter */
export function Toggle({ checked, onChange, label }: { checked: boolean; onChange: (v: boolean) => void; label: string }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      onClick={() => onChange(!checked)}
      className={cx(
        'relative h-[26px] w-11 shrink-0 cursor-pointer rounded-full transition-colors',
        checked ? 'bg-positive' : 'bg-line-strong',
      )}
    >
      <span
        className={cx(
          'absolute top-[3px] size-5 rounded-full bg-white shadow-[0_1px_2px_rgb(16_24_40/0.2)] transition-[left]',
          checked ? 'left-[21px]' : 'left-[3px]',
        )}
      />
    </button>
  )
}

/* ---------- Faner ---------- */

/** Faner med strek under (brukes på oversikten og innstillinger) */
export function UnderlineTabs<T extends string>({ tabs, value, onChange, label }: { tabs: readonly T[]; value: T; onChange: (t: T) => void; label: string }) {
  return (
    <div role="tablist" aria-label={label} className="flex flex-wrap">
      {tabs.map((t) => (
        <button
          key={t}
          type="button"
          role="tab"
          aria-selected={value === t}
          onClick={() => onChange(t)}
          className={cx(
            '-mb-px min-h-11 cursor-pointer bg-transparent px-4 text-[15px]',
            value === t ? 'font-semibold text-brand shadow-[inset_0_-2px_0_var(--color-brand)]' : 'text-body',
          )}
        >
          {t}
        </button>
      ))}
    </div>
  )
}

/** Faner som piller i en grå boks (brukes på fakturalister) */
export function PillTabs<T extends string>({
  tabs,
  value,
  onChange,
  label,
}: {
  tabs: ReadonlyArray<{ id: T; label: string; count?: number }>
  value: T
  onChange: (t: T) => void
  label: string
}) {
  return (
    <div role="tablist" aria-label={label} className="flex flex-wrap gap-1 rounded-[10px] bg-subtle p-1">
      {tabs.map((t) => (
        <button
          key={t.id}
          type="button"
          role="tab"
          aria-selected={value === t.id}
          onClick={() => onChange(t.id)}
          className={cx(
            'min-h-9 cursor-pointer rounded-lg px-3.5 text-sm',
            value === t.id ? 'bg-white font-semibold shadow-chip' : 'bg-transparent font-medium text-body',
          )}
        >
          {t.label}
          {t.count !== undefined && <>{' '}<span className="font-medium text-muted">{t.count}</span></>}
        </button>
      ))}
    </div>
  )
}

/* ---------- Lister og tabeller ---------- */

export function Row({ label, value, strong }: { label: ReactNode; value: ReactNode; strong?: boolean }) {
  return (
    <div className="flex justify-between gap-3 text-sm">
      <span className="text-muted">{label}</span>
      {strong ? <b>{value}</b> : <span className="tnum">{value}</span>}
    </div>
  )
}

export const th = 'px-3 py-3 text-left text-xs font-medium whitespace-nowrap text-muted lg:px-4'
export const td = 'px-3 py-3.5 whitespace-nowrap lg:px-4'

export function TableCard({ children, minWidth = 760 }: { children: ReactNode; minWidth?: number }) {
  return (
    <section className="overflow-x-auto rounded-[18px] bg-white">
      <table className="w-full border-collapse text-sm" style={{ minWidth }}>
        {children}
      </table>
    </section>
  )
}

export type TimelineItem = { color: string; title: ReactNode; sub: ReactNode }

/** Hendelseslogg med fargede prikker */
export function Timeline({ items }: { items: TimelineItem[] }) {
  return (
    <ol className="m-0 flex list-none flex-col gap-2.5 p-0 text-sm">
      {items.map((it, i) => (
        <li key={i} className="flex gap-2.5">
          <span className={cx('mt-1.5 size-2 flex-none rounded-full', it.color)} />
          <span>
            <b>{it.title}</b>
            <br />
            <span className="text-muted">{it.sub}</span>
          </span>
        </li>
      ))}
    </ol>
  )
}

export function Notice({ tone = 'gray', children, className }: { tone?: 'gray' | 'blue' | 'green' | 'red' | 'amber'; children: ReactNode; className?: string }) {
  const t = {
    gray: 'bg-canvas text-body',
    blue: 'border border-brand-line bg-brand-soft text-body',
    green: 'bg-positive-tint text-positive-text',
    red: 'bg-negative-wash text-negative-deep',
    amber: 'border border-warn-line bg-warn-soft text-body',
  }[tone]
  return <div className={cx('rounded-[10px] p-3 text-[13px] leading-normal', t, className)}>{children}</div>
}
