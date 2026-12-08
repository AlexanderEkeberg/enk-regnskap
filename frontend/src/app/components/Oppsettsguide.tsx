import type { ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from 'react-router'
import { api } from '../../api/client'
import { useSession } from '../session'
import { Icon } from './Icon'
import { Button, Notice, cx } from './ui'

/*
 * Oppsettsguiden «Kom i gang med regnskapet».
 * Tre stopp som tar brukeren til de faktiske sidene og markerer området det gjelder.
 * Fremdriften lagres på serveren, så guiden kan lukkes og fortsettes senere.
 */

const guideUrl = '/api/v1/company/setup-guide'
const guideSteps = [
  {
    title: 'Sjekk foretaket',
    short: 'Adresse og kontonummer',
    text: 'Fyll inn adresse og kontonummer for innbetaling. De står på hver faktura du sender.',
    path: '/innstillinger/faktura-og-ehf#fakturaopplysninger',
    place: 'Innstillinger → Faktura og EHF → På fakturaen',
  },
  {
    title: 'Velg fakturaoppsett',
    short: 'Logo, farge og mal',
    text: 'Velg hvordan PDF-fakturaene dine skal se ut. Forhåndsvisningen viser resultatet med en gang.',
    path: '/innstillinger/faktura-og-ehf#fakturautseende',
    place: 'Innstillinger → Faktura og EHF → Utseende',
  },
  {
    title: 'Sett opp tilkoblinger',
    short: 'Motta bilag og send fakturaer',
    text: 'Velg hvordan du vil motta bilag og sende fakturaer. Du kan hoppe over dette – faktura og bilag virker uten.',
    path: '/innstillinger/tilkoblinger',
    place: 'Innstillinger → Tilkoblinger',
  },
] as const

type Status = 'NEW' | 'ACTIVE' | 'PAUSED' | 'HIDDEN' | 'DONE'
interface Guide { status: Status; step: number; version: number }

function useGuide() {
  const { orgNumber, setupGuide } = useSession()
  const queryKey = ['setup-guide', orgNumber]
  const client = useQueryClient()
  const navigate = useNavigate()
  const query = useQuery({ queryKey, queryFn: () => api<Guide>(guideUrl), enabled: setupGuide })
  const update = useMutation({
    mutationFn: ({ guide }: { guide: Guide; destination?: string }) => api<Guide>(guideUrl, { method: 'PUT', body: guide }),
    onSuccess: (data, { destination }) => {
      client.setQueryData(queryKey, data)
      if (destination) void navigate(destination)
    },
    onError: () => void client.invalidateQueries({ queryKey }),
  })
  const change = (status: Status, step: number, destination?: string) => {
    if (!query.data || update.isPending) return
    update.mutate({ guide: { ...query.data, status, step }, destination })
  }
  const guide = setupGuide ? query.data : undefined
  /** Stegene før det aktive regnes som gjort; alle når guiden er fullført */
  const done = (n: number) => !!guide && (guide.status === 'DONE' || n < guide.step)
  return { guide, done, loading: setupGuide && query.isPending, error: update.error ?? query.error, busy: update.isPending, change }
}

/** Tre streker som viser hvor langt man har kommet */
function Progress({ step, done, className }: { step: number; done: (n: number) => boolean; className?: string }) {
  return (
    <div aria-hidden="true" className={cx('flex gap-1', className)}>
      {guideSteps.map((s, i) => (
        <span key={s.title} className={cx('h-1.5 flex-1 rounded-full', done(i + 1) ? 'bg-positive' : i + 1 === step ? 'bg-brand' : 'bg-line')} />
      ))}
    </div>
  )
}

/** Kortet på Oversikt (og under Tilkoblinger for å starte på nytt) */
export function GettingStarted({ fromSettings = false }: { fromSettings?: boolean }) {
  const { guide, done, busy, error, loading, change } = useGuide()
  if (error && !guide) return <Notice tone="red">{error.message}</Notice>
  if (!guide || (!fromSettings && ['ACTIVE', 'HIDDEN', 'DONE'].includes(guide.status))) return null
  const step = guide.status === 'DONE' ? 1 : guide.step
  const start = () => change('ACTIVE', step, guideSteps[step - 1]?.path)

  if (fromSettings) {
    return (
      <section aria-label="Oppsettsguide" className="flex flex-wrap items-center gap-4 rounded-[20px] bg-white px-5 py-4">
        <span className="flex size-10 items-center justify-center rounded-xl bg-brand-soft text-brand"><Icon name="sjekkliste" /></span>
        <span className="flex min-w-[220px] flex-1 flex-col gap-0.5">
          <b className="text-[15px]">Kom i gang med regnskapet</b>
          <span className="text-[13px] text-muted">
            {guide.status === 'DONE' ? 'Oppsettsguiden er fullført. Du kan gå gjennom den igjen.' : `Steg ${step} av ${guideSteps.length}: ${guideSteps[step - 1].title.toLowerCase()}.`}
          </span>
        </span>
        <Button variant="secondary" disabled={busy || loading} onClick={start}>
          {guide.status === 'DONE' ? 'Start guiden på nytt' : guide.status === 'NEW' ? 'Start oppsett' : 'Fortsett oppsett'}
        </Button>
        {error && <Notice tone="red" className="w-full">{error.message}</Notice>}
      </section>
    )
  }

  if (guide.status === 'PAUSED') {
    return (
      <section aria-label="Kom i gang med regnskapet" className="flex flex-wrap items-center gap-4 rounded-[20px] bg-white px-5 py-4 shadow-card">
        <span className="flex size-10 items-center justify-center rounded-xl bg-brand-soft text-brand"><Icon name="sjekkliste" /></span>
        <span className="flex min-w-[220px] flex-1 flex-col gap-1">
          <b className="text-[15px]">Kom i gang med regnskapet</b>
          <span className="text-[13px] text-muted">
            Satt på pause ved steg {step} av {guideSteps.length}: {guideSteps[step - 1].title.toLowerCase()}.
          </span>
          <Progress step={step} done={done} className="max-w-[240px]" />
        </span>
        <Button disabled={busy} onClick={start}>Fortsett oppsett</Button>
        <Button variant="link" disabled={busy} onClick={() => change('HIDDEN', step)}>Skjul guiden</Button>
        {error && <Notice tone="red" className="w-full">{error.message}</Notice>}
      </section>
    )
  }

  const finished = guideSteps.filter((_, i) => done(i + 1)).length
  return (
    <section aria-labelledby="kom-i-gang" className="flex flex-col gap-5 rounded-[20px] bg-white p-6 shadow-card">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex flex-col gap-1">
          <span className="text-[13px] font-semibold text-brand-dark">Kontoen din er godkjent</span>
          <h2 id="kom-i-gang" className="m-0 text-[22px] font-bold tracking-[-0.01em]">Kom i gang med regnskapet</h2>
          <span className="text-sm text-body">Tre korte steg, rundt fem minutter. Du kan stoppe når som helst og fortsette senere.</span>
        </div>
        <span className="text-[13px] text-muted">{finished} av {guideSteps.length} fullført</span>
      </div>
      <ol className="m-0 grid list-none gap-3 p-0 md:grid-cols-3">
        {guideSteps.map((s, i) => {
          const ok = done(i + 1)
          return (
            <li key={s.title} className={cx('flex gap-3 rounded-xl p-3.5', ok ? 'bg-positive-soft' : 'bg-canvas')}>
              <span className={cx('flex size-7 shrink-0 items-center justify-center rounded-full text-[13px] font-bold',
                ok ? 'bg-positive text-white' : 'bg-white text-brand ring-1 ring-brand-line')}>
                {ok ? <Icon name="hake" size={14} strokeWidth={3} /> : i + 1}
              </span>
              <span className="flex flex-col gap-0.5">
                <b className="text-sm">{s.title}</b>
                <span className="text-[13px] text-muted">{s.short}</span>
              </span>
            </li>
          )
        })}
      </ol>
      {error && <Notice tone="red">{error.message}</Notice>}
      <div className="flex flex-wrap items-center gap-2">
        <Button disabled={busy || loading} onClick={start}>
          {guide.step > 1 ? 'Fortsett oppsett' : 'Start oppsett'}
          <Icon name="hoyre" size={16} strokeWidth={2.2} />
        </Button>
        <Button variant="secondary" disabled={busy} onClick={() => change('PAUSED', step)}>Fortsett senere</Button>
        <span className="flex-1" />
        <Button variant="link" disabled={busy} onClick={() => change('HIDDEN', step)}>Skjul guiden</Button>
      </div>
      <span className="text-xs text-muted">Skjuler du guiden, kan du åpne den igjen fra Innstillinger → Tilkoblinger.</span>
    </section>
  )
}

/** Panelet nederst til høyre mens guiden er i gang. Vises av AppShell på alle sider. */
export function GuideBar() {
  const { guide, done, busy, error, change } = useGuide()
  if (guide?.status !== 'ACTIVE') return null
  const step = guide.step
  const current = guideSteps[step - 1]
  if (!current) return null
  const last = step === guideSteps.length
  return (
    <aside aria-label="Oppsettsguide"
      className="fixed inset-x-3 bottom-3 z-30 flex flex-col gap-3 rounded-2xl bg-white p-4 shadow-[0_12px_40px_rgb(17_24_39/0.22)] ring-1 ring-line sm:inset-x-auto sm:right-5 sm:bottom-5 sm:w-[380px]">
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-semibold text-brand-dark">Steg {step} av {guideSteps.length}</span>
        <button type="button" onClick={() => change('PAUSED', step)} disabled={busy} aria-label="Lukk guiden og fortsett senere"
          className="flex size-8 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-muted hover:bg-canvas hover:text-ink">
          <Icon name="lukk" size={16} />
        </button>
      </div>
      <Progress step={step} done={done} />
      <div className="flex flex-col gap-1" aria-live="polite">
        <b className="text-[15px]">{current.title}</b>
        <span className="text-[13px] leading-normal text-body">{current.text}</span>
        <span className="text-xs text-muted">Du er her: {current.place}</span>
      </div>
      {error && <Notice tone="red">{error.message}</Notice>}
      <div className="flex flex-wrap items-center gap-2">
        <Button variant="secondary" size="sm" disabled={busy || step === 1} onClick={() => change('ACTIVE', step - 1, guideSteps[step - 2]?.path)}>Tilbake</Button>
        <Button variant="link" size="sm" disabled={busy} onClick={() => change('PAUSED', step)}>Fortsett senere</Button>
        <span className="flex-1" />
        <Button size="sm" disabled={busy} onClick={() => last ? change('DONE', step, '/') : change('ACTIVE', step + 1, guideSteps[step]?.path)}>
          {last ? 'Ferdig' : 'Neste'}
          {!last && <Icon name="hoyre" size={14} strokeWidth={2.2} />}
        </Button>
      </div>
    </aside>
  )
}

/** Markerer området på siden som guiden snakker om i dette steget */
export function GuideSpot({ step, children, className }: { step: number; children: ReactNode; className?: string }) {
  const { guide } = useGuide()
  const on = guide?.status === 'ACTIVE' && guide.step === step
  return (
    <div className={cx('relative flex flex-col gap-5 rounded-[20px] transition-shadow', on && 'ring-3 ring-brand ring-offset-4 ring-offset-canvas', className)}>
      {on && (
        <span className="absolute -top-3 left-4 z-10 rounded-full bg-brand px-2.5 py-0.5 text-[11px] font-semibold text-white">
          Steg {step} av {guideSteps.length}
        </span>
      )}
      {children}
    </div>
  )
}
