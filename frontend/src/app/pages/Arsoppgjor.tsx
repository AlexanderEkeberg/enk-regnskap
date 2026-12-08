import { AppShell } from '../components/AppShell'
import { CompanyName } from '../components/CompanyName'
import { Button, Card, cx, PageHeader } from '../components/ui'
import { Link } from '../router'

const steg = [
  { title: 'Alle fakturaer er sendt', sub: 'Ingen utkast igjen for 2026', done: true },
  { title: 'Bilag registrert', sub: '214 bilag · ingen mangler kvittering', done: true },
  { title: 'Kjørebok ført', sub: '2 418 km', done: true },
  { title: 'Siste MVA-melding levert', sub: '6. termin, frist 10.02.2027', to: 'mva' },
  { title: 'Gå gjennom næringsspesifikasjonen', sub: 'Kontroller tallene til høyre' },
  { title: 'Lås regnskapsåret', sub: 'Etter at skattemeldingen er levert' },
]

const spesifikasjon = [
  ['Salgsinntekt', 'kr 612 400'],
  ['Varekostnad og utstyr', '−kr 48 300'],
  ['Andre driftskostnader', '−kr 201 917'],
  ['Kjøring (fradrag)', '−kr 8 463'],
]

export default function Arsoppgjor() {
  const ferdig = steg.filter((s) => s.done).length

  return (
    <AppShell active="arsoppgjor">
      <PageHeader
        eyebrow={<><CompanyName /></>}
        title="Årsoppgjør"
        actions={
          <select aria-label="År" className="min-h-11 min-w-[120px] rounded-[10px] border border-line-strong bg-white px-3 text-sm">
            <option>2026</option>
            <option>2025</option>
          </select>
        }
      />

      <section className="flex flex-wrap items-center gap-4 rounded-[18px] border border-brand-line bg-brand-soft p-5">
        <span className="flex min-w-60 flex-1 flex-col gap-1">
          <b className="text-base">Årsoppgjør 2026</b>
          <span className="text-sm text-body">Skattemeldingen med næringsspesifikasjon leveres innen 31. mai 2027.</span>
        </span>
        <span className="flex flex-col items-end gap-1.5">
          <span className="text-[13px] text-body">
            {ferdig} av {steg.length} steg ferdig
          </span>
          <span
            role="progressbar"
            aria-valuemin={0}
            aria-valuemax={steg.length}
            aria-valuenow={ferdig}
            aria-label="Fremdrift årsoppgjør"
            className="h-2 w-[200px] overflow-hidden rounded-full bg-white"
          >
            <span className="block h-full bg-brand" style={{ width: `${(ferdig / steg.length) * 100}%` }} />
          </span>
        </span>
      </section>

      <div className="flex flex-wrap items-start gap-5">
        <Card className="min-w-0 flex-[999_1_520px]">
          <h2 className="m-0 text-base font-semibold">Sjekkliste</h2>
          {steg.map((s) => (
            <div key={s.title} className="flex items-center gap-3 rounded-[10px] bg-canvas p-3">
              {s.done ? (
                <span className="flex size-6 flex-none items-center justify-center rounded-full bg-positive text-[13px] font-bold text-white">✓</span>
              ) : (
                <span className="size-6 flex-none rounded-full border-2 border-line-strong" />
              )}
              <span className="flex flex-1 flex-col">
                <b className={cx('text-sm', s.done && 'text-muted line-through')}>{s.title}</b>
                <span className="text-[13px] text-muted">{s.sub}</span>
              </span>
              {s.to && (
                <Link to={s.to} className="text-sm font-semibold no-underline">
                  Gå til
                </Link>
              )}
            </div>
          ))}
        </Card>

        <aside className="flex min-w-0 flex-[1_1_340px] flex-col gap-4">
          <Card>
            <h2 className="m-0 text-base font-semibold">Næringsspesifikasjon (utkast)</h2>
            {spesifikasjon.map(([k, v]) => (
              <div key={k} className="flex justify-between gap-3 text-sm">
                <span className="text-muted">{k}</span>
                <span className="tnum">{v}</span>
              </div>
            ))}
            <div className="flex justify-between gap-3 border-t-2 border-ink pt-2.5 text-base font-bold">
              <span>Næringsresultat</span>
              <span className="tnum">kr 353 720</span>
            </div>
            <span className="text-xs leading-normal text-muted">
              Tallene føres inn i skattemeldingen hos Skatteetaten. Vi viser hvilken post hvert tall hører til.
            </span>
            <Button className="px-[18px]">Last ned som PDF</Button>
          </Card>
          <Card>
            <h2 className="m-0 text-base font-semibold">Dokumentasjon</h2>
            <Button variant="secondary" className="justify-start">
              Eksporter SAF-T for 2026
            </Button>
            <Button variant="secondary" className="justify-start">
              Pakke til regnskapsfører
            </Button>
            <span className="text-xs text-muted">Regnskap og bilag oppbevares i 5 år.</span>
          </Card>
        </aside>
      </div>
    </AppShell>
  )
}
