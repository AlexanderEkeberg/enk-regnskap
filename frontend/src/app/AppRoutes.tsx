import { useMemo, useState, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Route, Routes } from 'react-router'
import { authApi } from '../api/auth'
import type { AuthStatus } from '../api/auth'
import { companyApi } from '../api/company'
import type { Company, SketchPages } from '../api/company'
import { SystemNotice } from '../pages/SystemNotice'
import { AppShell } from './components/AppShell'
import { Card } from './components/ui'
import { SessionContext, type AppSession } from './session'
import Arsoppgjor from './pages/Arsoppgjor'
import Bilag from './pages/Bilag'
import FakturaDetalj from './pages/FakturaDetalj'
import Fakturaer from './pages/Fakturaer'
import FasteFakturaer from './pages/FasteFakturaer'
import Frister from './pages/Frister'
import Innstillinger from './pages/Innstillinger'
import Kjoring from './pages/Kjoring'
import Leverandorer from './pages/Leverandorer'
import Kunder from './pages/Kunder'
import MvaMelding from './pages/MvaMelding'
import NyFaktura from './pages/NyFaktura'
import Oversikt from './pages/Oversikt'
import Regnskap from './pages/Regnskap'
import Timer from './pages/Timer'
import Tjenester from './pages/Tjenester'

/** Sider som bare har eksempeldata ennå. Hver vises bare når bryteren i /drift er på. */
const sketchRoutes: Array<[keyof SketchPages, string, () => ReactNode]> = [
  ['recurringInvoices', '/faste-fakturaer', () => <FasteFakturaer />],
  ['timesheets', '/timer', () => <Timer />],
  ['driving', '/kjoring', () => <Kjoring />],
  ['yearEnd', '/arsoppgjor', () => <Arsoppgjor />],
]

function Activity({ userId }: { userId: string }) {
  const activity = useQuery({ queryKey: ['company', 'activity', userId], queryFn: companyApi.activity })
  return (
    <AppShell active="aktivitet" demo={false}>
      <h1 className="m-0 text-[34px] leading-tight font-bold tracking-[-0.02em]">Aktivitetsoversikt</h1>
      {activity.isError ? (
        <SystemNotice inline error={activity.error} retry={() => void activity.refetch()} />
      ) : (
        <Card>
          <p role="status" className="m-0 text-sm">
            {activity.data ? `${activity.data.events} registrerte hendelser` : 'Henter aktivitet …'}
          </p>
        </Card>
      )}
    </AppShell>
  )
}

function NotFound() {
  return (
    <AppShell demo={false}>
      <SystemNotice inline />
    </AppShell>
  )
}

/** Alt du ser etter innlogging med godkjent foretak */
export function AppRoutes({ status, company, userId, refresh }: {
  status: AuthStatus
  company: Company
  userId: string
  refresh: () => Promise<void>
}) {
  const features = useQuery({ queryKey: ['company', 'features', userId], queryFn: companyApi.features })
  const [loggingOut, setLoggingOut] = useState(false)
  const demoPages = features.data?.demoPages === true
  const activity = features.data?.activity === true
  const setupGuide = features.data?.setupGuide === true
  const customers = features.data?.customers === true
  const suppliers = features.data?.suppliers === true
  const services = features.data?.services === true
  const accounting = features.data?.accounting === true
  const invoices = features.data?.invoices === true
  const vouchers = features.data?.vouchers === true
  const voucherExtraction = features.data?.voucherExtraction === true
  const foreignServices = features.data?.foreignServices === true
  const currencies = features.data?.currencies === true
  const saft = features.data?.saft === true
  const vatReturns = features.data?.vatReturns === true
  const deadlines = features.data?.deadlines === true
  const mail = features.data?.mail === true

  const session = useMemo<AppSession>(() => ({
    fullName: status.user?.fullName ?? '',
    email: status.user?.email ?? '',
    companyName: company.name,
    orgNumber: company.orgNumber,
    demoPages,
    sketches: {
      recurringInvoices: features.data?.recurringInvoices === true,
      timesheets: features.data?.timesheets === true,
      driving: features.data?.driving === true,
      yearEnd: features.data?.yearEnd === true,
      notifications: features.data?.notifications === true,
    },
    activity,
    setupGuide,
    customers,
    suppliers,
    services,
    accounting,
    invoices,
    vouchers,
    voucherExtraction,
    foreignServices,
    currencies,
    saft,
    vatReturns,
    deadlines,
    mail,
    loggingOut,
    logout: () => {
      setLoggingOut(true)
      void authApi.logout().catch(() => undefined).finally(() => {
        setLoggingOut(false)
        void refresh()
      })
    },
  }), [status.user, company, features.data, demoPages, activity, setupGuide, customers, suppliers, services, accounting, invoices, vouchers, voucherExtraction, foreignServices, currencies, saft, vatReturns, deadlines, mail, loggingOut, refresh])

  if (features.isLoading) return <p role="status" className="p-8 text-sm text-muted">Henter …</p>

  return (
    <SessionContext.Provider value={session}>
      <Routes>
        <Route path="/" element={<Oversikt />} />
        <Route path="/innstillinger/*" element={<Innstillinger />} />
        {activity && <Route path="/aktivitet" element={<Activity userId={userId} />} />}
        {suppliers && <Route path="/leverandorer" element={<Leverandorer />} />}
        {customers && <Route path="/kunder" element={<Kunder />} />}
        {services && <Route path="/tjenester" element={<Tjenester />} />}
        {vouchers && <Route path="/bilag/:id?" element={<Bilag />} />}
        {accounting && <Route path="/regnskap" element={<Regnskap />} />}
        {vatReturns && <Route path="/regnskap/mva/:year?/:term?" element={<MvaMelding />} />}
        {deadlines && <Route path="/frister" element={<Frister />} />}
        {invoices && <Route path="/fakturaer" element={<Fakturaer />} />}
        {invoices && <Route path="/fakturaer/ny" element={<NyFaktura />} />}
        {invoices && <Route path="/fakturaer/:id" element={<FakturaDetalj />} />}
        {sketchRoutes.filter(([page]) => session.sketches[page]).map(([, path, render]) => <Route key={path} path={path} element={render()} />)}
        <Route path="*" element={<NotFound />} />
      </Routes>
    </SessionContext.Provider>
  )
}
