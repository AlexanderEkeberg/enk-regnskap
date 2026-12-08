import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Button, Card, cx, PageHeader } from '../components/ui'

type Kind = 'planlagt' | 'ekstra' | 'avlyst'

const events: Record<number, [string, Kind]> = {
  1: ['Seniortrim 10–11', 'planlagt'],
  3: ['Styrke 60+ 12–13', 'planlagt'],
  8: ['Seniortrim 10–11', 'planlagt'],
  10: ['Styrke 60+ 12–13', 'planlagt'],
  15: ['Seniortrim – avlyst', 'avlyst'],
  16: ['Ekstra økt 10–11', 'ekstra'],
  17: ['Styrke 60+ 12–13', 'planlagt'],
  22: ['Seniortrim 10–11', 'planlagt'],
  29: ['Seniortrim 10–11', 'planlagt'],
  31: ['Styrke 60+ 12–13', 'planlagt'],
}

const kindCls: Record<Kind, string> = {
  planlagt: 'bg-[#DFE7FD] text-brand-dark',
  ekstra: 'bg-[#D2EFDD] text-positive-text',
  avlyst: 'bg-[#FBDADA] text-negative-text line-through',
}

const weekdays = ['Man', 'Tir', 'Ons', 'Tor', 'Fre', 'Lør', 'Søn']
const TODAY = 5

// Desember 2026 starter på en tirsdag: første rute er 30. november
const cells = Array.from({ length: 35 }, (_, i) => {
  const inMonth = i >= 1 && i <= 31
  return { i, label: i === 0 ? '30' : i <= 31 ? String(i) : String(i - 31), inMonth, ev: inMonth ? events[i] : undefined }
})

export default function Timer() {
  return (
    <AppShell active="timer">
      <PageHeader
        eyebrow={<><CompanyName /></>}
        title="Timer og kalender"
        actions={
          <>
            <button type="button" aria-label="Forrige måned" className="size-11 cursor-pointer rounded-[10px] border border-line-strong bg-white text-lg">
              ‹
            </button>
            <span className="min-w-[140px] text-center text-base font-semibold">Desember 2026</span>
            <button type="button" aria-label="Neste måned" className="size-11 cursor-pointer rounded-[10px] border border-line-strong bg-white text-lg">
              ›
            </button>
            <Button className="px-[18px]">+ Registrer time</Button>
          </>
        }
      />

      <div className="flex flex-wrap items-start gap-5">
        <section aria-label="Kalender desember 2026" className="min-w-0 flex-[999_1_560px] overflow-x-auto rounded-[18px] bg-white">
          <div className="grid min-w-[600px] grid-cols-7">
            {weekdays.map((w) => (
              <div key={w} className="border-b border-line px-3 py-2.5 text-xs font-medium text-muted">
                {w}
              </div>
            ))}
            {cells.map((c) => (
              <div
                key={c.i}
                className={cx('flex min-h-[92px] flex-col gap-1.5 border-r border-b border-subtle p-2', c.i === TODAY && 'bg-brand-wash')}
              >
                <span
                  className={cx(
                    'text-[13px]',
                    c.i === TODAY ? 'font-bold text-brand-dark' : cx('font-medium', c.inMonth ? 'text-ink' : 'text-faint'),
                  )}
                >
                  {c.label}
                </span>
                {c.ev && <span className={cx('block rounded-md px-1.5 py-1 text-xs leading-[1.3] font-medium', kindCls[c.ev[1]])}>{c.ev[0]}</span>}
              </div>
            ))}
          </div>
        </section>

        <aside className="flex min-w-0 flex-[1_1_300px] flex-col gap-4">
          <Card>
            <h2 className="m-0 text-base font-semibold">Frogn kommune – desember</h2>
            <div className="flex flex-col gap-2 text-sm">
              <div className="flex justify-between">
                <span className="text-muted">Planlagt</span>
                <span>8 timer</span>
              </div>
              <div className="flex justify-between">
                <span className="text-muted">Avlyst</span>
                <span>−1 time</span>
              </div>
              <div className="flex justify-between">
                <span className="text-muted">Ekstra</span>
                <span>+1 time</span>
              </div>
              <div className="flex justify-between border-t border-subtle pt-2 font-bold">
                <span>Til faktura</span>
                <span>8 timer · kr 7 200</span>
              </div>
            </div>
            <Button to="ny-faktura">Lag fakturautkast med timeliste</Button>
            <p className="m-0 text-xs text-muted">Lages også automatisk 31. desember via faste fakturaer.</p>
          </Card>

          <Card className="gap-2.5">
            <h2 className="m-0 text-base font-semibold">Gjentakende timer</h2>
            {[
              ['Seniortrim', 'Tirsdag 10:00–11:00 · Frogn kommune · kr 900/t'],
              ['Styrke 60+', 'Torsdag 12:00–13:00 · Frogn kommune · kr 900/t'],
            ].map(([t, s]) => (
              <div key={t} className="flex flex-col gap-0.5 rounded-[10px] bg-canvas px-3 py-2.5">
                <span className="text-sm font-semibold">{t}</span>
                <span className="text-[13px] text-muted">{s}</span>
              </div>
            ))}
            <Button variant="link" className="min-h-10 self-start">
              + Ny gjentakende time
            </Button>
          </Card>

          <div className="flex flex-wrap gap-3 text-xs text-body">
            {(
              [
                ['Planlagt', 'bg-[#DFE7FD]'],
                ['Ekstra', 'bg-[#D2EFDD]'],
                ['Avlyst', 'bg-[#FBDADA]'],
              ] as const
            ).map(([l, c]) => (
              <span key={l} className="flex items-center gap-1.5">
                <span className={cx('size-2.5 rounded-[3px]', c)} />
                {l}
              </span>
            ))}
          </div>
        </aside>
      </div>
    </AppShell>
  )
}
