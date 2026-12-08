import { createContext, useContext } from 'react'
import type { SketchPages } from '../api/company'

/** Det innloggede skallet trenger: hvem du er, foretaket, utlogging og hvilke sider som er på. */
export interface AppSession {
  fullName: string
  email: string
  companyName: string
  orgNumber: string
  /** Serveren tillater eksempeldata (aldri i produksjon) */
  demoPages: boolean
  /** Skissesidene som er slått på for foretaket (egne brytere i /drift) */
  sketches: SketchPages
  /** Aktivitetsoversikten er slått på for foretaket (funksjonsbryter i /drift) */
  activity: boolean
  setupGuide: boolean
  /** Ekte sider (fase B) som er slått på for foretaket */
  customers: boolean
  suppliers: boolean
  services: boolean
  accounting: boolean
  invoices: boolean
  vouchers: boolean
  voucherExtraction: boolean
  foreignServices: boolean
  /** Bilag i utenlandsk valuta, med kurs fra Norges Bank */
  currencies: boolean
  /** Egen e-post kan kobles til under Innstillinger → Tilkoblinger */
  mail: boolean
  /** Regnskapet kan lastes ned i SAF-T-format */
  saft: boolean
  /** MVA-meldingen kan gjennomgås og markeres som levert */
  vatReturns: boolean
  /** Fristene samlet: MVA, fakturaer og kjøp */
  deadlines: boolean
  logout: () => void
  loggingOut: boolean
}

export const SessionContext = createContext<AppSession | null>(null)

export function useSession(): AppSession {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession brukt utenfor innlogget skall')
  return session
}

export const initials = (name: string) =>
  name.trim().split(/\s+/).filter(Boolean).map((part) => part[0]).filter((_, i, all) => i === 0 || i === all.length - 1).join('').toUpperCase()
