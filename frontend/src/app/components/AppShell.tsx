import { useEffect, useState, type ReactNode } from 'react'
import { Link } from '../router'
import { initials, useSession } from '../session'
import { Icon, type IconName } from './Icon'
import { cx, Notice } from './ui'
import { GuideBar } from './Oppsettsguide'
import { useAuthStatus } from '../../auth/useAuthStatus'

export type NavId =
  | 'oversikt'
  | 'fakturaer'
  | 'faste'
  | 'kunder'
  | 'leverandorer'
  | 'produkter'
  | 'frister'
  | 'timer'
  | 'bilag'
  | 'kjoring'
  | 'regnskap'
  | 'arsoppgjor'
  | 'innstillinger'
  | 'aktivitet'

type NavItem = { id: NavId; label: string; to: string; icon: IconName; badge?: string }

const mainNav: NavItem[] = [
  { id: 'oversikt', label: 'Oversikt', to: 'oversikt', icon: 'oversikt' },
  { id: 'fakturaer', label: 'Fakturaer', to: 'fakturaer', icon: 'faktura' },
  { id: 'faste', label: 'Faste fakturaer', to: 'faste-fakturaer', icon: 'faste' },
  { id: 'kunder', label: 'Kunder', to: 'kunder', icon: 'kunde' },
  { id: 'produkter', label: 'Mine tjenester', to: 'tjenester', icon: 'tjenester' },
  { id: 'frister', label: 'Frister', to: 'frister', icon: 'bjelle' },
]

const bookNav: NavItem[] = [
  { id: 'timer', label: 'Timer og kalender', to: 'timer', icon: 'kalender' },
  { id: 'leverandorer', label: 'Leverandører', to: 'leverandorer', icon: 'kunde' },
  { id: 'bilag', label: 'Bilag og kjøp', to: 'bilag', icon: 'bilag' },
  { id: 'kjoring', label: 'Kjøring', to: 'kjoring', icon: 'bil' },
  { id: 'regnskap', label: 'Regnskap', to: 'regnskap', icon: 'stolper' },
  { id: 'arsoppgjor', label: 'Årsoppgjør', to: 'arsoppgjor', icon: 'sjekkliste' },
]

const shortcuts = [
  { page: 'fakturaer', label: 'Ny faktura', to: 'ny-faktura', color: 'bg-brand' },
  { page: 'bilag', label: 'Registrer bilag', to: 'bilag', color: 'bg-positive' },
  { page: 'regnskap', label: 'MVA-oversikt', to: 'mva', color: 'bg-negative' },
] as const

/**
 * Hvordan menyen vises:
 * - 'auto': full meny fra 1024 px (laptop, iPad liggende), ikonstripe under (iPad stående)
 * - 'rail': alltid ikonstripe
 * - 'full': alltid full meny (i skuffen som glir inn på iPad)
 */
type Mode = 'auto' | 'rail' | 'full'

/** Tekst som skjules når menyen er en ikonstripe */
const labelCls = (mode: Mode) => (mode === 'auto' ? 'hidden lg:inline' : mode === 'rail' ? 'sr-only' : '')
const fullOnly = (mode: Mode) => (mode === 'auto' ? 'hidden lg:flex' : mode === 'rail' ? 'hidden' : 'flex')
const railOnly = (mode: Mode) => (mode === 'auto' ? 'flex lg:hidden' : mode === 'rail' ? 'flex' : 'hidden')
const itemAlign = (mode: Mode) =>
  mode === 'auto' ? 'justify-center lg:justify-start' : mode === 'rail' ? 'justify-center' : 'justify-start'

function NavLink({ item, active, mode }: { item: NavItem; active: boolean; mode: Mode }) {
  return (
    <Link
      to={item.to}
      aria-current={active ? 'page' : undefined}
      title={item.label}
      className={cx(
        'relative flex min-h-[34px] items-center gap-3 rounded-[9px] px-3 text-[13.5px] no-underline',
        itemAlign(mode),
        active ? 'bg-subtle font-semibold text-ink hover:text-ink' : 'font-normal text-body hover:bg-canvas hover:text-ink',
      )}
    >
      <Icon name={item.icon} size={18} strokeWidth={1.7} className="shrink-0" />
      <span className={cx('flex-1', labelCls(mode))}>{item.label}</span>
      {item.badge && (
        <span
          className={cx(
            'inline-flex h-5 min-w-5 items-center justify-center rounded-full bg-negative px-1.5 text-xs font-semibold text-white',
            mode === 'full' ? '' : mode === 'rail' ? 'absolute top-0.5 right-1.5 h-4 min-w-4 px-1 text-[10px]' : 'max-lg:absolute max-lg:top-0.5 max-lg:right-1.5 max-lg:h-4 max-lg:min-w-4 max-lg:px-1 max-lg:text-[10px]',
          )}
        >
          {item.badge}
        </span>
      )}
    </Link>
  )
}

function SectionLabel({ children, mode }: { children: string; mode: Mode }) {
  return (
    <>
      <span className={cx('px-3 pb-1.5 text-[11px] font-semibold tracking-[0.08em] text-muted', fullOnly(mode))}>{children}</span>
      <span aria-hidden="true" className={cx('mx-3 mb-1 h-px bg-subtle', railOnly(mode))} />
    </>
  )
}

type SidebarProps = {
  /** Tom på sider som ikke hører til menyen, f.eks. «Fant ikke siden» */
  active?: NavId
  mode: Mode
  onToggle: () => void
  toggleLabel: string
  toggleIcon: 'skjulMeny' | 'visMeny' | 'lukk'
}

export function Sidebar({ active, mode, onToggle, toggleLabel, toggleIcon }: SidebarProps) {
  const session = useSession()
  // Alle sider styres av brytere i /drift. Skissesidene er av til de slås på der.
  const { sketches } = session
  const on: Partial<Record<NavId, boolean>> = { faste: sketches.recurringInvoices, frister: session.deadlines, timer: sketches.timesheets, kjoring: sketches.driving, arsoppgjor: sketches.yearEnd, oversikt: true, kunder: session.customers, leverandorer: session.suppliers, produkter: session.services, regnskap: session.accounting, fakturaer: session.invoices, bilag: session.vouchers }
  const shown = (n: NavItem) => on[n.id] === true
  const main = [
    ...mainNav.filter(shown),
    ...(session.activity ? [{ id: 'aktivitet' as const, label: 'Aktivitetsoversikt', to: 'aktivitet', icon: 'stolper' as const }] : []),
  ]
  const book = bookNav.filter(shown)
  const quick = shortcuts.filter((s) => on[s.page])
  return (
    <nav aria-label="Hovedmeny" className="box-border flex h-full w-full flex-col gap-2.5 overflow-y-auto px-4 py-5 max-lg:px-3 [@media(max-height:820px)]:py-3">
      {/* Logo og knapp for å skjule/vise menyen. Luft under, så menyen ikke står tett oppi logoen */}
      <div className={cx('mb-6 flex items-center gap-2.5 px-1 [@media(max-height:820px)]:mb-3', mode === 'rail' ? 'flex-col' : mode === 'auto' ? 'max-lg:flex-col' : '')}>
        <div className="flex size-8 shrink-0 items-center justify-center rounded-[9px] bg-brand text-[13px] font-bold text-white">AE</div>
        <span className={cx('min-w-0 flex-1 text-[17px] font-bold tracking-[-0.01em]', labelCls(mode))}>Regnskap</span>
        <button
          type="button"
          aria-label={toggleLabel}
          title={toggleLabel}
          onClick={onToggle}
          className="flex size-8 shrink-0 cursor-pointer items-center justify-center rounded-lg border border-line bg-white text-muted hover:text-ink"
        >
          {mode === 'auto' ? (
            <>
              <Icon name="skjulMeny" size={14} strokeWidth={2} className="hidden lg:block" />
              <Icon name="visMeny" size={14} strokeWidth={2} className="lg:hidden" />
            </>
          ) : (
            <Icon name={toggleIcon} size={14} strokeWidth={2} />
          )}
        </button>
      </div>

      {/* Tydelig luft mellom gruppene: hovedmeny, regnskap og snarveier */}
      <div className="flex flex-col gap-6 [@media(max-height:820px)]:gap-4">
      <div className="flex flex-col gap-px">
        {main.map((n) => (
          <NavLink key={n.id} item={n} active={n.id === active} mode={mode} />
        ))}
      </div>

      {book.length > 0 && (
      <div className="flex flex-col gap-px">
        <SectionLabel mode={mode}>REGNSKAP</SectionLabel>
        {book.map((n) => (
          <NavLink key={n.id} item={n} active={n.id === active} mode={mode} />
        ))}
      </div>
      )}

      {quick.length > 0 && (
      <div className={cx('flex-col gap-px', fullOnly(mode))}>
        <SectionLabel mode="full">SNARVEIER</SectionLabel>
        {quick.map((s) => (
          <Link key={s.label} to={s.to} className="flex min-h-[32px] items-center gap-3 rounded-[9px] px-3 text-[13.5px] text-body no-underline hover:bg-canvas hover:text-ink">
            <span className={cx('size-2.5 rounded-[3px]', s.color)} />
            {s.label}
          </Link>
        ))}
      </div>
      )}
      </div>

      <div className="mt-auto flex flex-col gap-0.5 border-t border-subtle pt-2">
        <NavLink item={{ id: 'innstillinger', label: 'Innstillinger', to: 'innstillinger', icon: 'tannhjul' }} active={active === 'innstillinger'} mode={mode} />

        {/* Profil */}
        {/* Avataren står midt over ikonkolonnen og navnet på linje med menytekstene (px-3 + ikon 18 + gap 12) */}
        <div className={cx('flex items-center gap-[5px] pr-1 pl-[5px] pt-1.5', mode === 'rail' ? 'flex-col !px-0' : mode === 'auto' ? 'max-lg:flex-col max-lg:!px-0' : '')}>
          <div className="flex size-8 shrink-0 items-center justify-center rounded-full bg-brand-tint text-[13px] font-semibold text-brand" title={session.fullName}>
            {initials(session.fullName)}
          </div>
          <span className={cx('min-w-0 flex-1 flex-col', fullOnly(mode))}>
            <span className="truncate text-[13px] font-medium">{session.fullName}</span>
            <span className="truncate text-xs text-muted">{session.companyName}</span>
          </span>
          <button type="button" onClick={session.logout} disabled={session.loggingOut} aria-label="Logg ut" title="Logg ut"
            className="flex size-9 cursor-pointer items-center justify-center rounded-lg bg-transparent text-muted hover:bg-canvas disabled:opacity-50">
            <Icon name="loggUt" size={17} strokeWidth={2} />
          </button>
        </div>
      </div>
    </nav>
  )
}

const desktop = () => window.matchMedia('(min-width: 1024px)').matches

type ShellProps = {
  /** Tom på sider som ikke hører til menyen, f.eks. «Fant ikke siden» */
  active?: NavId
  children: ReactNode
  /** Ekstra klasser på <main>, f.eks. annen avstand mellom seksjonene */
  mainClassName?: string
  /** Siden viser eksempeldata (ikke ekte tall ennå). Standard: ja, unntatt innstillinger. */
  demo?: boolean
}

/** Tydelig merke på sider som ennå ikke har ekte data. Se docs/demo-verdier.md. */
export function DemoNotice() {
  return (
    <div role="note" className="flex flex-wrap items-center gap-2 rounded-[10px] border border-warn-line bg-warn-soft px-3 py-2 text-[13px] text-body">
      <b className="text-warn-text">Eksempeldata</b>
      <span>Tallene på denne siden er ikke dine. Siden kobles til ekte data i en senere fase.</span>
    </div>
  )
}

/**
 * Rammen rundt alle innloggede sider: sidemeny til venstre, innhold til høyre.
 * Laptop og iPad liggende (≥ 1024 px): full meny som kan skjules til en ikonstripe.
 * iPad stående (820–1023 px): ikonstripe; knappen åpner full meny som en skuff.
 */
export function AppShell({ active, children, mainClassName, demo = active !== 'innstillinger' }: ShellProps) {
  const session = useSession()
  const banner = useAuthStatus().data?.banner
  const [pinnedRail, setPinnedRail] = useState(false)
  const [drawer, setDrawer] = useState(false)

  // Lukk skuffen med Escape, og når skjermen blir bred nok
  useEffect(() => {
    if (!drawer) return
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && setDrawer(false)
    const mq = window.matchMedia('(min-width: 1024px)')
    const onMq = () => mq.matches && setDrawer(false)
    window.addEventListener('keydown', onKey)
    mq.addEventListener('change', onMq)
    return () => {
      window.removeEventListener('keydown', onKey)
      mq.removeEventListener('change', onMq)
    }
  }, [drawer])

  const mode: Mode = pinnedRail ? 'rail' : 'auto'
  const onToggle = () => {
    if (pinnedRail) {
      if (desktop()) setPinnedRail(false)
      else setDrawer(true)
    } else if (desktop()) {
      setPinnedRail(true)
    } else {
      setDrawer(true)
    }
  }

  return (
    <div className="flex min-h-dvh bg-canvas text-ink">
      <aside
        className={cx(
          'sticky top-0 h-dvh shrink-0 border-r border-line bg-white',
          pinnedRail ? 'w-[76px]' : 'w-[76px] lg:w-[260px]',
        )}
      >
        <Sidebar
          active={active}
          mode={mode}
          onToggle={onToggle}
          toggleLabel={pinnedRail ? 'Vis meny' : 'Skjul eller vis meny'}
          toggleIcon={pinnedRail ? 'visMeny' : 'skjulMeny'}
        />
      </aside>

      {drawer && (
        <div className="fixed inset-0 z-40 lg:hidden">
          <button type="button" aria-label="Lukk meny" onClick={() => setDrawer(false)} className="absolute inset-0 cursor-default bg-ink/30" />
          <aside className="absolute inset-y-0 left-0 w-[280px] bg-white shadow-xl">
            <Sidebar active={active} mode="full" onToggle={() => setDrawer(false)} toggleLabel="Lukk meny" toggleIcon="lukk" />
          </aside>
        </div>
      )}

      <main
        className={cx(
          'box-border flex w-full max-w-[1240px] min-w-0 flex-1 flex-col gap-5 px-[clamp(16px,3vw,40px)] pt-8 pb-12',
          mainClassName,
        )}
      >
        {banner && <Notice tone="blue"><span role="status">{banner}</span></Notice>}
        {demo && session.demoPages && <DemoNotice />}
        {children}
        {session.setupGuide && <GuideBar />}
      </main>
    </div>
  )
}
