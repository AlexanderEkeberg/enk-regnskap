import { useState, type ReactNode } from 'react'
import { operationsApi } from '../api/operations'
import type { OperationsRecovery } from '../api/operations'
import { Dialog } from '../app/components/Dialog'
import { Icon } from '../app/components/Icon'
import { Button, Chip, cx, Notice, type Tone } from '../app/components/ui'
import { FormError } from '../auth/AuthForm'
import { loginWithPasskey } from '../auth/passkey'
import { useAuthAction } from '../auth/useAuthAction'

/*
 * Hjelp til brukere som har mistet all innlogging.
 * Det finnes ikke noe telefonnummer her med vilje: drift skal bruke et nummer de kjenner fra før.
 */

const at = (iso: string | null) => {
  if (!iso) return '–'
  const d = new Date(iso)
  return `${d.toLocaleDateString('nb-NO', { day: 'numeric', month: 'long' })} kl. ${d.toLocaleTimeString('nb-NO', { hour: '2-digit', minute: '2-digit' }).replace(':', '.')}`
}
const stoppedBy = { USER: 'Stoppet av brukeren fra e-posten', OPERATOR: 'Stoppet av deg', REJECTED: 'Avvist av deg', ATTEMPTS: 'Stoppet etter fem feil koder' }

export const isOpen = (r: OperationsRecovery) => r.status === 'REQUESTED' || r.status === 'WAITING' || r.status === 'READY'

function info(r: OperationsRecovery): { label: string; tone: Tone; sub: string } {
  switch (r.status) {
    case 'REQUESTED': return { label: 'Ny', tone: 'blue', sub: `Ba om hjelp ${at(r.requestedAt)}` }
    case 'WAITING': return { label: `Venter til ${at(r.readyAt)}`, tone: 'amber', sub: `Bekreftet på telefon ${at(r.confirmedAt)}. Brukeren har fått e-post.` }
    case 'READY': return { label: 'Klar', tone: 'blue', sub: `Brukeren har fått lenken. Den virker til ${at(r.linkExpiresAt)}.` }
    case 'COMPLETED': return { label: 'Fullført', tone: 'green', sub: `Ny innlogging ${at(r.finishedAt)}. Gamle innloggingsmåter er fjernet.` }
    case 'STOPPED': return { label: 'Stoppet', tone: 'red', sub: `${r.stoppedBy ? stoppedBy[r.stoppedBy] : 'Stoppet'} ${at(r.finishedAt)}. Innloggingen er som før.` }
    case 'EXPIRED': return { label: 'Utløpt', tone: 'gray', sub: `Utløpt ${at(r.finishedAt)}. Ingenting er endret.` }
  }
}

export function RecoveryChip({ recovery, prefix }: { recovery: OperationsRecovery; prefix?: string }) {
  const i = info(recovery)
  return <Chip tone={i.tone}>{prefix ? `${prefix} ${i.label.toLowerCase()}` : i.label}</Chip>
}

export function Recoveries({ recoveries, refresh }: { recoveries: OperationsRecovery[]; refresh: () => Promise<unknown> }) {
  const [dialog, setDialog] = useState<{ recovery: OperationsRecovery; kind: 'confirm' | 'stop' } | null>(null)
  const open = recoveries.filter(isOpen)
  const earlier = recoveries.filter((r) => !isOpen(r))
  return (
    <section className="flex flex-col gap-3 rounded-[18px] bg-white p-5">
      <div className="flex flex-col gap-0.5">
        <h2 className="m-0 text-base font-semibold">Hjelp til innlogging</h2>
        <span className="text-[13px] text-muted">Brukere som har mistet passkey, kodeapp og gjenopprettingskoder.</span>
      </div>
      {open.length === 0 && <span className="text-sm text-muted">Ingen trenger hjelp nå.</span>}
      {open.map((r) => (
        <div key={r.id} data-recovery={r.orgNumber} className="flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3">
          <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
            <span className="flex flex-wrap items-center gap-2"><b className="text-sm">{r.fullName ? `${r.fullName} · ` : ''}{r.companyName}</b><RecoveryChip recovery={r} /></span>
            <span className="text-[13px] text-muted">{info(r).sub}</span>
          </span>
          <div className="flex gap-1.5">
            {r.status === 'REQUESTED' && <Button size="sm" onClick={() => setDialog({ recovery: r, kind: 'confirm' })}>Hjelp brukeren</Button>}
            <Button variant="dangerOutline" size="sm" onClick={() => setDialog({ recovery: r, kind: 'stop' })}>{r.status === 'REQUESTED' ? 'Avvis' : 'Stopp'}</Button>
          </div>
        </div>
      ))}
      {earlier.length > 0 && (
        <details>
          <summary className="min-h-9 cursor-pointer py-2 text-[13px] font-semibold text-brand">Tidligere forespørsler ({earlier.length})</summary>
          <ul className="m-0 mt-1 list-none p-0">
            {earlier.map((r) => (
              <li key={r.id} className="flex flex-wrap items-center gap-3 border-t border-subtle px-3 py-2.5 text-sm">
                <span className="flex min-w-[220px] flex-1 flex-col"><b className="font-semibold">{r.companyName}</b><span className="text-[13px] text-muted">{info(r).sub}</span></span>
                <RecoveryChip recovery={r} />
              </li>
            ))}
          </ul>
        </details>
      )}
      {dialog?.kind === 'confirm' && <Confirm recovery={dialog.recovery} onClose={() => setDialog(null)} refresh={refresh} />}
      {dialog?.kind === 'stop' && <Stop recovery={dialog.recovery} onClose={() => setDialog(null)} refresh={refresh} />}
    </section>
  )
}

type DialogProps = { recovery: OperationsRecovery; onClose: () => void; refresh: () => Promise<unknown> }

function Stop({ recovery, onClose, refresh }: DialogProps) {
  const { busy, error, run } = useAuthAction()
  const reject = recovery.status === 'REQUESTED'
  return (
    <Dialog title={reject ? 'Avvis forespørselen?' : 'Stopp gjenopprettingen?'} sub={recovery.companyName} onClose={onClose}>
      <p className="m-0 text-sm leading-normal text-body">
        {reject ? 'Bruk denne når du ikke får tak i personen, eller ikke er sikker på at det er dem. Innloggingen blir som før.'
          : 'Lenken og engangskoden slutter å virke med en gang. Innloggingen blir som før, og brukeren får e-post.'}
      </p>
      <FormError message={error} />
      <div className="flex flex-wrap justify-end gap-2">
        <Button variant="secondary" disabled={busy} onClick={onClose}>Avbryt</Button>
        <Button variant="danger" disabled={busy} onClick={() => void run(async () => {
          await operationsApi.stopRecovery(recovery.id)
          await refresh()
          onClose()
        })}>{reject ? 'Avvis' : 'Stopp'}</Button>
      </div>
    </Dialog>
  )
}

function Tick({ checked, onChange, children }: { checked: boolean; onChange: (v: boolean) => void; children: ReactNode }) {
  return (
    <label className={cx('flex cursor-pointer items-start gap-3 rounded-xl border p-3.5 text-sm leading-normal', checked ? 'border-brand bg-brand-wash' : 'border-line-strong')}>
      <input type="checkbox" checked={checked} onChange={(e) => onChange(e.target.checked)} className="m-0 mt-0.5 size-[18px] shrink-0 accent-brand" />
      <span>{children}</span>
    </label>
  )
}

/** Bekreft personen → egen passkey → koden vises én gang */
function Confirm({ recovery, onClose, refresh }: DialogProps) {
  const { busy, error, run } = useAuthAction()
  const [called, setCalled] = useState(false)
  const [sure, setSure] = useState(false)
  const [result, setResult] = useState<{ code: string; readyAt: string } | null>(null)

  if (result) {
    return (
      // Escape lukker ikke her, så koden ikke forsvinner før den er lest opp
      <Dialog key="kode" title="Les opp engangskoden" sub={`${recovery.companyName} · vises bare denne ene gangen`} onClose={() => undefined}>
        <div className="flex justify-center rounded-2xl bg-canvas px-4 py-6">
          <b data-testid="engangskode" className="font-mono text-[32px] leading-tight tracking-[0.12em] whitespace-nowrap">{result.code}</b>
        </div>
        <div className="rounded-[10px] border border-warn-line bg-warn-soft p-3 text-sm leading-normal">
          <b>Les koden opp i samtalen. Send den aldri på e-post, SMS eller chat.</b> Be personen skrive den ned og lese den tilbake.
        </div>
        <p className="m-0 text-sm leading-normal text-body">
          Ventetiden varer til <b>{at(result.readyAt)}</b>. Da får brukeren en lenke på e-post. De trenger både lenken og koden.
        </p>
        <Button onClick={() => { onClose(); void refresh() }}>Jeg har lest opp koden</Button>
      </Dialog>
    )
  }
  return (
    <Dialog key="ring" title="Hjelp brukeren inn igjen" sub={`${recovery.fullName ? `${recovery.fullName} · ` : ''}${recovery.companyName} · ba om hjelp ${at(recovery.requestedAt)}`} onClose={onClose}>
      <p className="m-0 flex gap-2.5 text-sm leading-normal text-body">
        <Icon name="telefon" size={18} className="mt-0.5 shrink-0 text-brand" />
        Ring et nummer du kjenner fra før. Bruk aldri et nummer du har fått på e-post, eller fra noen som ringer deg. Bli i samtalen til du har lest opp koden.
      </p>
      <div className="flex flex-col gap-2">
        <Tick checked={called} onChange={setCalled}>Jeg har ringt et nummer jeg kjenner fra før</Tick>
        <Tick checked={sure} onChange={setSure}>Jeg har bekreftet at det er innehaveren jeg snakker med</Tick>
      </div>
      <FormError message={error} />
      <div className="flex flex-col gap-2">
        <Button disabled={busy || !called || !sure} onClick={() => void run(async () => {
          await loginWithPasskey()
          setResult(await operationsApi.confirmRecovery(recovery.id))
        })}><Icon name="passkey" size={18} />Bekreft med din passkey</Button>
        <Button variant="secondary" disabled={busy} onClick={onClose}>Avbryt</Button>
      </div>
      <Notice>Etterpå vises engangskoden, og ventetiden på 24 timer starter.</Notice>
    </Dialog>
  )
}
