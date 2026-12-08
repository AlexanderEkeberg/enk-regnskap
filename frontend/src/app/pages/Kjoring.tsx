import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Button, Card, Checkbox, cx, Field, PageHeader, TableCard, td, th } from '../components/ui'

const turer = [
  { date: '03.12.2026', route: 'Drøbak → Frogn rådhus', purpose: 'Seniortrim', km: '14 km', rebill: 'Frogn kommune', deduction: 'kr 49' },
  { date: '01.12.2026', route: 'Drøbak → Ås', purpose: 'Kunde Nordby AS', km: '36 km', rebill: '–', deduction: 'kr 126' },
  { date: '28.11.2026', route: 'Drøbak → Oslo', purpose: 'Innkjøp utstyr', km: '74 km', rebill: '–', deduction: 'kr 259' },
  { date: '26.11.2026', route: 'Drøbak → Frogn rådhus', purpose: 'Styrke 60+', km: '14 km', rebill: 'Frogn kommune', deduction: 'kr 49' },
]

const stats = [
  { label: 'Kjørt i år', value: '2 418 km', sub: '112 turer', cls: 'bg-brand-soft border-brand-line' },
  { label: 'Fradrag i år', value: 'kr 8 463', sub: 'Føres i næringsspesifikasjonen', cls: 'bg-positive-soft border-positive-line' },
  { label: 'Kan faktureres', value: 'kr 98', sub: '2 turer ikke fakturert', cls: 'bg-white border-line' },
]

export default function Kjoring() {
  return (
    <AppShell active="kjoring">
      <PageHeader
        eyebrow={<><CompanyName /></>}
        title="Kjøring"
        actions={
          <>
            <Button variant="secondary">Eksporter kjørebok</Button>
            <Button className="px-[18px]">+ Registrer tur</Button>
          </>
        }
      />

      <div className="flex flex-wrap gap-4">
        {stats.map((s) => (
          <div key={s.label} className={cx('flex flex-[1_1_200px] flex-col gap-1.5 rounded-[18px] border p-5', s.cls)}>
            <span className="text-sm font-medium text-body">{s.label}</span>
            <span className="text-[28px] font-bold tracking-[-0.02em]">{s.value}</span>
            <span className="text-[13px] text-muted">{s.sub}</span>
          </div>
        ))}
      </div>

      <div className="flex flex-wrap items-start gap-5">
        <div className="min-w-0 flex-[999_1_560px]">
          <TableCard minWidth={640}>
            <thead>
              <tr className="bg-head">
                <th className={th}>Dato</th>
                <th className={th}>Strekning</th>
                <th className={th}>Formål</th>
                <th className={`${th} text-right`}>Km</th>
                <th className={th}>Viderefaktureres</th>
                <th className={`${th} text-right`}>Fradrag</th>
              </tr>
            </thead>
            <tbody>
              {turer.map((t) => (
                <tr key={t.date + t.route} className="border-t border-subtle">
                  <td className={`${td} font-semibold`}>{t.date}</td>
                  <td className={td}>{t.route}</td>
                  <td className={td}>{t.purpose}</td>
                  <td className={`${td} tnum text-right`}>{t.km}</td>
                  <td className={td}>{t.rebill}</td>
                  <td className={`${td} tnum text-right`}>{t.deduction}</td>
                </tr>
              ))}
            </tbody>
          </TableCard>
        </div>

        <Card className="min-w-0 flex-[1_1_300px]">
          <h2 className="m-0 text-base font-semibold">Registrer tur</h2>
          <Field label="Dato" defaultValue="05.12.2026" />
          <div className="grid grid-cols-2 gap-3">
            <Field label="Fra" defaultValue="Drøbak" />
            <Field label="Til" placeholder="Sted" />
          </div>
          <Field label="Formål" placeholder="Kunde eller oppdrag" />
          <div className="grid grid-cols-2 items-end gap-3">
            <Field label="Km" placeholder="0" inputMode="numeric" />
            <div className="flex min-h-11 items-center [&_label]:text-ink">
              <Checkbox label="Tur-retur" />
            </div>
          </div>
          <div className="[&_label]:text-ink">
            <Checkbox label="Legg på neste faktura til kunden" />
          </div>
          <span className="text-xs text-muted">Satsen per km hentes fra Skatteetaten hvert år. Bare kjøring i næringen gir fradrag.</span>
          <Button className="px-[18px]">Lagre tur</Button>
        </Card>
      </div>
    </AppShell>
  )
}
