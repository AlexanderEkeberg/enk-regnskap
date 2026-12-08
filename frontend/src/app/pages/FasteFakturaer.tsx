import { useState } from 'react'
import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Button, cx, PageHeader, Select } from '../components/ui'

type Plan = { id: string; name: string; rule: string; source: string; channel: string; mode: string; auto: boolean; next: string; amount: string }

const plans: Plan[] = [
  { id: 'a', name: 'Frogn kommune – treningstimer', rule: 'Hver måned, siste dag', source: 'Fra timeliste', channel: 'EHF', mode: 'Utkast til godkjenning', auto: false, next: '31. des', amount: 'ca. kr 7 200' },
  { id: 'b', name: 'Kunde Nordby AS – månedsavtale', rule: 'Hver måned, den 1.', source: 'Fast beløp', channel: 'E-post (PDF)', mode: 'Sendes automatisk', auto: true, next: '1. jan', amount: 'kr 4 500' },
  { id: 'c', name: 'Idrettslaget – hall-leie', rule: 'Hvert kvartal, den 15.', source: 'Fast beløp', channel: 'EHF', mode: 'Sendes automatisk', auto: true, next: '15. jan', amount: 'kr 2 000' },
]

const tag = 'rounded-md bg-subtle px-2 py-0.5 text-xs'

export default function FasteFakturaer() {
  const [off, setOff] = useState<Record<string, boolean>>({})
  const [mode, setMode] = useState<'utkast' | 'auto'>('utkast')

  return (
    <AppShell active="faste">
      <PageHeader
        eyebrow={<><CompanyName /></>}
        title="Faste fakturaer"
        sub={<span className="text-sm">Sett opp én gang. Systemet lager fakturaen selv på riktig dag.</span>}
        actions={<Button className="px-[18px]">+ Ny fast faktura</Button>}
      />

      <div className="flex flex-wrap items-start gap-5">
        <section aria-label="Oppsatte faste fakturaer" className="flex min-w-0 flex-[999_1_480px] flex-col gap-3">
          {plans.map((p) => {
            const on = !off[p.id]
            return (
              <article key={p.id} className={cx('flex flex-wrap items-center gap-4 rounded-[18px] bg-white px-5 py-[18px]', !on && 'opacity-60')}>
                <div className="flex min-w-[220px] flex-1 flex-col gap-1">
                  <span className="text-[15px] font-semibold">{p.name}</span>
                  <span className="text-[13px] text-muted">{p.rule}</span>
                  <span className="mt-1 flex flex-wrap gap-1.5">
                    <span className={tag}>{p.source}</span>
                    <span className={tag}>{p.channel}</span>
                    <span className={cx('rounded-md px-2 py-0.5 text-xs font-semibold', p.auto ? 'bg-positive-tint text-positive-text' : 'bg-brand-tint text-brand-dark')}>{p.mode}</span>
                  </span>
                </div>
                <div className="flex min-w-[120px] flex-col items-end gap-0.5">
                  <span className="text-xs text-muted">Neste</span>
                  <span className="text-[15px] font-semibold">{p.next}</span>
                  <span className="text-[13px] text-body">{p.amount}</span>
                </div>
                <button
                  type="button"
                  role="switch"
                  aria-checked={on}
                  aria-label={`Aktiv: ${p.name}`}
                  onClick={() => setOff({ ...off, [p.id]: on })}
                  className={cx('relative h-7 w-12 shrink-0 cursor-pointer rounded-full p-0', on ? 'bg-brand' : 'bg-[#CBD0D8]')}
                >
                  <span className={cx('absolute top-[3px] size-[22px] rounded-full bg-white transition-[left]', on ? 'left-[23px]' : 'left-[3px]')} />
                </button>
              </article>
            )
          })}
        </section>

        <aside aria-labelledby="h-oppsett" className="flex min-w-0 flex-[1_1_340px] flex-col gap-3.5 rounded-[18px] bg-white p-5">
          <h2 id="h-oppsett" className="m-0 text-base font-semibold">
            Oppsett: Frogn kommune – treningstimer
          </h2>
          <Select label="Hvor ofte" options={['Hver måned', 'Hver uke', 'Hvert kvartal', 'Hvert år']} />
          <Select label="Dag" options={['Siste dag i måneden', '1. i måneden', '15. i måneden']} />
          <Select label="Innhold" options={['Timer fra kalenderen i perioden', 'Faste linjer']} />
          <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
            <legend className="mb-1.5 text-sm font-medium">Når fakturaen lages</legend>
            {(
              [
                ['utkast', 'Lag utkast og varsle meg', 'Jeg godkjenner med ett trykk'],
                ['auto', 'Utsted og send automatisk', 'Kun for faste beløp'],
              ] as const
            ).map(([id, title, sub]) => (
              <label key={id} className={cx('flex gap-2.5 rounded-[10px] p-3 text-sm', mode === id ? 'border-2 border-brand' : 'border border-line-strong')}>
                <input type="radio" name="mode" checked={mode === id} onChange={() => setMode(id)} className="mt-0.5 accent-brand" />
                <span>
                  <b>{title}</b>
                  <br />
                  <span className="text-[13px] text-muted">{sub}</span>
                </span>
              </label>
            ))}
          </fieldset>
          <Select label="Påminnelse" options={['2 dager før, på e-post og i appen', 'Samme dag', 'Ingen']} />
          <div className="flex flex-wrap gap-2">
            <Button className="flex-1">Lagre</Button>
            <Button variant="secondary" className="flex-1">
              Forhåndsvis
            </Button>
          </div>
        </aside>
      </div>
    </AppShell>
  )
}
