import { cx } from './ui'

interface Row { label: string; value: string; color?: string; sum?: boolean }

/**
 * Boksen med tall over et søylediagram, som frostet glass. `center` er midten av søylen i prosent av bredden.
 * Boksen står ved siden av søylen, aldri over den: til høyre i venstre halvdel, til venstre i høyre.
 */
export function ChartTip({ title, rows, center }: { title: string; rows: Row[]; center: number }) {
  return (
    <div role="status" style={center > 50 ? { right: `calc(${100 - center}% + 18px)` } : { left: `calc(${center}% + 18px)` }}
      className="pointer-events-none absolute top-2 z-10 flex w-[210px] flex-col gap-1.5 rounded-2xl border border-white/80 bg-white/35 px-4 py-3 text-[13px] text-ink shadow-[0_12px_32px_-8px_rgb(17_24_39/0.25),inset_0_1px_0_rgb(255_255_255/0.9)] ring-1 ring-ink/5 backdrop-blur-md backdrop-saturate-200">
      <span className="font-semibold">{title}</span>
      {rows.map((r) => (
        <span key={r.label} className={cx('flex justify-between gap-3', r.sum && 'border-t border-ink/10 pt-1.5 font-semibold')}>
          <span className="flex items-center gap-1.5">{r.color && <span className={cx('size-2 rounded-[2px]', r.color)} />}{r.label}</span>
          <span className="tnum whitespace-nowrap">{r.value}</span>
        </span>
      ))}
    </div>
  )
}
