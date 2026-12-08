import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useBlocker } from 'react-router'
import { formatOrg } from '../../api/business'
import { companyApi } from '../../api/company'
import { suppliersApi, supplierQueryKey, type Supplier } from '../../api/suppliers'
import { vouchersApi, type ExpenseAccount, type Voucher, type VoucherInput, type VoucherSuggestion } from '../../api/vouchers'
import { Dialog } from '../components/Dialog'
import { Icon } from '../components/Icon'
import { AccountCheck, AccountWarning } from '../leverandorer/AccountWarning'
import { SupplierForm } from '../leverandorer/SupplierForm'
import { Button, Chip, Notice, buttonClass, cx, inputClass } from '../components/ui'
import { accountGroups, isForeign, suggestAccounts, type AccountSuggestion } from '../kontoforslag'
import { useSession } from '../session'
import { currencies as currencyList, foreignText, plainAmount, toKroner } from '../valuta'

/*
 * Gå gjennom et bilag.
 * Systemet leser av bilaget og foreslår; brukeren bekrefter usikre felt. Ingenting bokføres før «Bokfør bilag».
 */

type FieldKey = 'invoiceNumber' | 'invoiceDate' | 'dueDate' | 'bankAccount' | 'kid' | 'grossTotal' | 'currency' | 'foreignTotal'
type Confidence = 'STRUCTURED' | 'VERIFIED' | 'CHECK' | 'UNCERTAIN' | 'MISSING'
interface Line { key: string; description: string; account: string; gross: string; vatRate: number; vatAmount: string; foreignService: boolean; unsure: boolean }

const sourceChip: Record<string, { text: string; tone: 'green' | 'blue' | 'amber' | 'gray' }> = {
  EHF: { text: 'EHF – lest felt for felt', tone: 'green' },
  PDF: { text: 'PDF med tekst – lest med regler', tone: 'blue' },
  OCR: { text: 'Skannet bilde – tekstgjenkjenning', tone: 'amber' },
  IMAGE: { text: 'Bilde – fylles inn manuelt', tone: 'gray' },
  BUSY: { text: 'Avlesing opptatt', tone: 'gray' },
}

const pair = 'grid gap-3.5 sm:grid-cols-2'
/** Når originalen er skjult, er det plass til flere felt i bredden */
const wide3 = 'grid gap-3.5 min-[640px]:grid-cols-2 min-[1100px]:grid-cols-3'
const wide4 = 'grid gap-3.5 min-[640px]:grid-cols-2 min-[1100px]:grid-cols-[2fr_1.5fr_1fr_1fr]'
const labelClass = 'flex flex-col gap-1.5 text-sm font-medium'
const readOnly = 'flex min-h-11 items-center rounded-[10px] bg-canvas px-3.5 font-normal text-body'
const formatDay = (iso: string) => iso.split('-').reverse().join('.')
const today = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Europe/Oslo' }).format(new Date())
const key = () => crypto.randomUUID()

/** «1 234,50» eller «1234.50» → øre. `null` når beløpet ikke kan leses. */
function toOre(value: string): bigint | null {
  const v = value.replace(/[\s ]/g, '').replace(',', '.')
  if (!/^-?\d+(\.\d{1,2})?$/.test(v)) return null
  const [whole, frac = ''] = v.replace('-', '').split('.')
  const ore = BigInt(whole) * 100n + BigInt((frac + '00').slice(0, 2))
  return v.startsWith('-') ? -ore : ore
}
const kr = (ore: bigint) => {
  const neg = ore < 0n
  const a = neg ? -ore : ore
  return (neg ? '−' : '') + (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, ' ') + ',' + (a % 100n).toString().padStart(2, '0')
}
/** MVA-en som ligger i et beløp inkludert MVA, avrundet til nærmeste øre. Tom når beløpet ikke kan leses. */
const vatIn = (gross: string, rate: number) => {
  const ore = toOre(gross)
  if (ore === null) return ''
  const vat = (ore * BigInt(rate) * 2n + BigInt(100 + rate)) / (BigInt(100 + rate) * 2n)
  return kr(vat).replace(/\s/g, '')
}
const vatAccounts: Record<number, string> = { 25: '2710', 15: '2711', 12: '2712' }

/** Om originalen vises ved siden av feltene. Valget huskes i nettleseren. */
function useOriginalShown() {
  const name = 'bilag-original'
  const [shown, setShown] = useState(() => { try { return localStorage.getItem(name) !== 'skjult' } catch { return true } })
  return [shown, (next: boolean) => {
    setShown(next)
    try { localStorage.setItem(name, next ? 'vist' : 'skjult') } catch { /* Uten lagring vises originalen neste gang */ }
  }] as const
}

const digits = (v: string) => v.replace(/[\s.]/g, '')
const mod11 = (v: string, weights: number[]) => {
  const d = digits(v)
  if (d.length !== weights.length + 1 || !/^\d+$/.test(d)) return false
  const sum = weights.reduce((s, w, i) => s + w * Number(d[i]), 0)
  const check = 11 - (sum % 11)
  return (check === 11 ? 0 : check) === Number(d[d.length - 1])
}
const validAccount = (v: string) => mod11(v, [5, 4, 3, 2, 7, 6, 5, 4, 3, 2])
const validKid = (v: string) => {
  const d = digits(v)
  if (!/^\d{2,25}$/.test(d)) return false
  const luhn = [...d].reverse().reduce((s, c, i) => { let n = Number(c); if (i % 2) { n *= 2; if (n > 9) n -= 9 } return s + n }, 0) % 10 === 0
  const body = d.slice(0, -1)
  const sum = [...body].reverse().reduce((s, c, i) => s + Number(c) * (2 + (i % 6)), 0)
  const c11 = 11 - (sum % 11)
  const m11 = d.endsWith(c11 === 11 ? '0' : c11 === 10 ? '-' : String(c11))
  return luhn || m11
}

function StatusLabel({ confidence, confirmed }: { confidence?: Confidence; confirmed: boolean }) {
  if (!confidence) return null
  if ((confidence === 'CHECK' || confidence === 'UNCERTAIN') && !confirmed) return <span className="text-xs font-semibold text-warn-text">Sjekk dette</span>
  if (confidence === 'MISSING') return <span className="text-xs text-muted">Fant ikke</span>
  return (
    <span className="inline-flex items-center gap-1 text-xs font-medium text-positive-text">
      <Icon name="hake" size={13} strokeWidth={2.4} />
      {confidence === 'STRUCTURED' ? 'Lest sikkert' : confidence === 'VERIFIED' ? 'Kontrollert' : 'Bekreftet'}
    </span>
  )
}

function Group({ title, right, children }: { title: string; right?: ReactNode; children: ReactNode }) {
  return (
    <section className="flex flex-col gap-3.5 rounded-[18px] bg-white p-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="m-0 text-base font-semibold">{title}</h2>
        {right}
      </div>
      {children}
    </section>
  )
}

/** Appen fører bare tjenester uten MVA på fakturaen. Resten må brukeren vite om. */
function AbroadNotice({ vatRegistered, foreignServices }: { vatRegistered: boolean; foreignServices: boolean }) {
  return (
    <Notice tone="amber">
      <div className="flex flex-col gap-2">
        <span>
          {vatRegistered
            ? 'Utenlandsk MVA kan ikke trekkes fra som norsk MVA. Det kan heller ikke norsk MVA som selgeren har lagt på gjennom VOEC-ordningen.'
            : 'Kjøper du digitale tjenester fra utlandet for mer enn 2 000 kr i et kvartal, kan du måtte beregne og betale norsk MVA selv. Appen gjør ikke det ennå, så spør Skatteetaten eller en regnskapsfører.'}
        </span>
        <details>
          <summary className="cursor-pointer font-semibold">Hva gjelder for kjøpet mitt?</summary>
          <ul className="m-0 mt-2 flex flex-col gap-1.5 pl-5">
            <li>
              <b>Programvare, annonser og andre digitale tjenester:</b> Står det MVA på fakturaen, be selgeren om en ny uten MVA, og oppgi org.nr. ved neste kjøp.
              {vatRegistered && foreignServices && ' Er det ingen MVA på fakturaen, velger du «Tjeneste fra utlandet».'}
            </li>
            <li><b>Hotell, restaurant og leiebil i utlandet:</b> Velg «Ingen mva-fradrag».</li>
            <li><b>Varer{vatRegistered && ', eller hvis du ikke har full fradragsrett'}:</b> Appen støtter ikke dette ennå. Spør en regnskapsfører først.</li>
          </ul>
        </details>
      </div>
    </Notice>
  )
}

/** Trinnene øverst: lastet opp → lest av → gå gjennom → bokført */
export function VoucherSteps({ step, chip }: { step: 2 | 3 | 4; chip?: ReactNode }) {
  return (
    <div className="flex flex-wrap items-center gap-3 rounded-[14px] bg-white px-4 py-3">
      <ol className="m-0 flex flex-1 list-none flex-wrap items-center gap-2 p-0 text-[13px]">
        {['Lastet opp', 'Lest av', 'Gå gjennom', 'Bokført'].map((label, i) => {
          const done = i + 1 < step || step === 4
          const current = i + 1 === step && step !== 4
          return (
            <li key={label} className="flex items-center gap-2">
              {i > 0 && <span className="h-px w-5 bg-line-strong" />}
              <span className={cx('flex size-5 items-center justify-center rounded-full text-[11px] font-bold',
                done ? 'bg-positive text-white' : current ? 'bg-brand text-white' : 'bg-subtle text-muted')}>
                {done ? <Icon name="hake" size={12} strokeWidth={3} /> : i + 1}
              </span>
              <span className={current ? 'font-semibold' : 'text-body'}>{label}</span>
            </li>
          )
        })}
      </ol>
      {chip}
    </div>
  )
}

export default function BilagGjennomgang({ data, accounts, suppliers, update, aside }: {
  data: Voucher
  accounts: ExpenseAccount[]
  suppliers: Supplier[]
  update: (result: Voucher) => void
  aside: (checks: ReactNode, onHide: () => void) => ReactNode
}) {
  const voucher = data.voucher
  const [original, showOriginal] = useOriginalShown()
  const { voucherExtraction, foreignServices, currencies } = useSession()
  const client = useQueryClient()
  const company = useQuery({ queryKey: ['company', 'onboarding'], queryFn: companyApi.onboarding })
  const vatRegistered = company.data?.company?.vatRegistered ?? true
  const [values, setValues] = useState<Record<FieldKey, string>>({
    invoiceNumber: voucher.invoiceNumber ?? '', invoiceDate: voucher.invoiceDate ?? '', dueDate: voucher.dueDate ?? '',
    bankAccount: data.bankAccount ?? '', kid: data.kid ?? '', grossTotal: voucher.grossTotal === null ? '' : String(voucher.grossTotal),
    currency: voucher.currency ?? '', foreignTotal: voucher.foreignTotal === null ? '' : String(voucher.foreignTotal),
  })
  const [supplierId, setSupplierId] = useState(voucher.supplierId ?? '')
  const [paid, setPaid] = useState(data.paidAtPurchase)
  /** Tom betyr samme dag som fakturadatoen */
  const [payDate, setPayDate] = useState('')
  /** Det som ble trukket fra kontoen i kroner, når fakturaen er i en annen valuta */
  const [paidAmount, setPaidAmount] = useState('')
  const [accountChecked, setAccountChecked] = useState(false)
  const [notCreditNote, setNotCreditNote] = useState(false)
  const isCreditNote = voucher.kind === 'CREDIT_NOTE' && !notCreditNote
  const [lines, setLines] = useState<Line[]>(() => data.lines.length
    ? data.lines.map((l) => ({ key: key(), description: l.description ?? '', account: l.account ?? '', gross: l.gross === null ? '' : String(l.gross), vatRate: l.vatRate, vatAmount: String(l.vatAmount), foreignService: l.foreignService, unsure: false }))
    : [{ key: key(), description: '', account: '', gross: '', vatRate: 0, vatAmount: '', foreignService: false, unsure: false }])
  /** I et lagret utkast skal felt som er uendret siden avlesingen, fortsatt sjekkes */
  const [confidence, setConfidence] = useState<Partial<Record<FieldKey, Confidence>>>(() => {
    const saved = suppliers.find((row) => row.id === voucher.supplierId)?.bankAccount
    const out: Partial<Record<FieldKey, Confidence>> = {}
    for (const k of Object.keys(values) as FieldKey[]) {
      const cell = data.reading?.fields[k]
      const same = cell?.value && (k === 'grossTotal' || k === 'foreignTotal' ? toOre(cell.value) === toOre(values[k]) : cell.value === values[k])
      if (cell && same) out[k] = k === 'bankAccount' && cell.value === saved ? 'VERIFIED' : cell.confidence
    }
    return out
  })
  const [supplierDialog, setSupplierDialog] = useState<'ny' | 'endre' | null>(null)
  const [confirmed, setConfirmed] = useState<string[]>([])
  const confirm = (k: string) => setConfirmed((c) => c.includes(k) ? c : [...c, k])

  /** Bilaget er vanligvis lest da det kom inn. `true` leser det på nytt. */
  const extract = useMutation({
    mutationFn: async (again: boolean) => (!again && data.reading) || vouchersApi.extract(voucher.id),
    onSuccess: (s) => apply(s),
  })
  const suggestion = extract.data ?? data.reading ?? undefined
  const supplierOrg = suggestion?.fields.supplierOrg?.value ?? null
  const knownSupplier = supplierOrg ? suppliers.find((s) => s.orgNumber === supplierOrg) : undefined
  /** Utenlandske leverandører har ikke norsk org.nr.; da brukes navnet som ble lest av */
  const foreignName = !supplierOrg ? suggestion?.fields.supplierName?.value ?? null : null
  const sameName = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase()
  const knownByName = foreignName ? suppliers.find((s) => sameName(s.name, foreignName)) : undefined

  function apply(s: VoucherSuggestion) {
    const org = s.fields.supplierOrg?.value
    const name = s.fields.supplierName?.value
    const match = org ? suppliers.find((row) => row.orgNumber === org)
      : name ? suppliers.find((row) => row.name.trim().toLowerCase() === name.trim().toLowerCase()) : undefined
    // Samme kontonummer som er lagret på leverandøren: ingenting å sjekke
    const savedAccount = (suppliers.find((row) => row.id === supplierId) ?? match)?.bankAccount
    const conf: Partial<Record<FieldKey, Confidence>> = {}
    setValues((current) => {
      const next = { ...current }
      for (const k of Object.keys(current) as FieldKey[]) {
        const cell = s.fields[k]
        if (!cell || (!currencies && (k === 'currency' || k === 'foreignTotal'))) continue
        if (!current[k] && cell.value) next[k] = cell.value
        if (!current[k]) conf[k] = !cell.value ? 'MISSING' : k === 'bankAccount' && cell.value === savedAccount ? 'VERIFIED' : cell.confidence
      }
      return next
    })
    setConfidence(conf)
    if (match) setSupplierId((current) => current || match.id)
    const total = s.fields.grossTotal?.value
    // Uten MVA-registrering er det ingen grunn til å dele opp etter sats
    const rows = vatRegistered || s.source === 'EHF' ? s.lines : []
    if (!rows.length && total) {
      // Bare summen brukes: den ene linjen får samme beløp
      setLines((current) => current.length === 1 && !current[0].gross ? [{ ...current[0], gross: total, vatAmount: current[0].vatRate ? vatIn(total, current[0].vatRate) : current[0].vatAmount }] : current)
    }
    if (rows.length && rows.length <= 200) {
      setLines((current) => current.some((l) => l.description || l.account || l.gross) ? current : rows.map((l) => ({
        key: key(), description: l.description ?? '', account: '', gross: Number(l.gross).toFixed(2),
        vatRate: vatRegistered ? l.vatRate : 0, vatAmount: vatRegistered ? Number(l.vatAmount).toFixed(2) : '0', foreignService: false, unsure: s.source !== 'EHF' && s.fields.grossTotal?.confidence !== 'VERIFIED',
      })))
    }
  }

  // Les av med en gang et nytt bilag åpnes (ikke hver gang et påbegynt utkast åpnes)
  const started = useRef(false)
  useEffect(() => {
    const untouched = !voucher.invoiceNumber && !voucher.grossTotal && data.lines.length === 0
    // MVA-linjene avhenger av om foretaket er MVA-registrert, så det må være hentet først
    if (voucherExtraction && untouched && !started.current && company.isFetched) {
      started.current = true
      extract.mutate(false)
    }
  }, [voucherExtraction, voucher.invoiceNumber, voucher.grossTotal, data.lines.length, extract, company.isFetched])

  const register = useMutation({
    mutationFn: async (number: string) => {
      const found = await suppliersApi.lookup(number)
      return suppliersApi.create({
        orgNumber: found.orgNumber, name: found.name, email: null, addressLine: found.addressLine, postalCode: found.postalCode, city: found.city,
        bankAccount: null, costAccount: null,
      })
    },
    onSuccess: (supplier) => {
      client.setQueryData<Supplier[]>([...supplierQueryKey, false], (rows) => [...(rows ?? []), supplier])
      void client.invalidateQueries({ queryKey: supplierQueryKey })
      setSupplierId(supplier.id)
    },
  })
  const registerForeign = useMutation({
    mutationFn: (name: string) => suppliersApi.create({
      orgNumber: null, name, email: null, addressLine: null, postalCode: null, city: null, bankAccount: null, costAccount: null,
    }),
    onSuccess: (supplier) => {
      client.setQueryData<Supplier[]>([...supplierQueryKey, false], (rows) => [...(rows ?? []), supplier])
      void client.invalidateQueries({ queryKey: supplierQueryKey })
      setSupplierId(supplier.id)
    },
  })

  const currency = values.currency
  const total = toOre(values.grossTotal)
  const withdrawn = currency ? toOre(paidAmount) : total
  /** Kursforskjell: det som ble trukket, minus det fakturaen er bokført med */
  const difference = paid && withdrawn !== null && total !== null ? withdrawn - total : 0n
  /** Så stor forskjell er ikke kurs. Serveren har samme grense. */
  const tooFar = total !== null && (difference < 0n ? -difference : difference) * 4n > total
  /** Betalt en annen dag eller med en annen kurs: kjøpet bokføres som gjeld, og betalingen som eget bilag rett etter */
  const payLater = paid && ((payDate !== '' && payDate !== values.invoiceDate) || difference !== 0n)
  const save = useMutation({
    mutationFn: async ({ input, posting }: { input: VoucherInput; posting: boolean }) => {
      if (!posting) return vouchersApi.save(voucher.id, input)
      if (!payLater) return vouchersApi.post(voucher.id, input)
      const posted = await vouchersApi.post(voucher.id, { ...input, paidAtPurchase: false })
      try {
        return await vouchersApi.pay(voucher.id, payDate || values.invoiceDate, accountChecked, currency ? plainAmount(paidAmount) : null)
      } catch (e) {
        update(posted)
        throw new Error(`Kjøpet er bokført, men betalingen ble ikke det: ${e instanceof Error ? e.message : 'ukjent feil'} Bruk «Marker som betalt».`)
      }
    },
    onSuccess: update,
  })

  const unsureFields = (Object.keys(confidence) as FieldKey[])
    .filter((k) => k !== 'currency' && (k !== 'foreignTotal' || currency !== '') && (confidence[k] === 'CHECK' || confidence[k] === 'UNCERTAIN') && !confirmed.includes(k))
  const unsureLines = lines.filter((l) => l.unsure && !confirmed.includes(l.key))
  const open = unsureFields.length + unsureLines.length

  const t = (v: string) => v.trim() || null
  const a = (v: string) => t(v)?.replace(/[\s ]/g, '').replace(',', '.') ?? null
  const input = (): VoucherInput => ({
    supplierId: t(supplierId), invoiceNumber: t(values.invoiceNumber), invoiceDate: t(values.invoiceDate), dueDate: t(values.dueDate),
    bankAccount: t(values.bankAccount), kid: t(values.kid), grossTotal: a(values.grossTotal), paidAtPurchase: paid, version: data.version, accountChecked, notCreditNote,
    currency: t(currency), foreignTotal: currency ? a(values.foreignTotal) : null,
    lines: lines.filter((l) => l.description || l.account || l.gross || l.vatRate || l.vatAmount).map((l) => ({
      description: t(l.description), account: t(l.account), gross: a(l.gross), vatRate: l.vatRate, vatAmount: a(l.vatAmount) ?? '0', foreignService: l.foreignService,
    })),
  })

  // Spør før brukeren går ut med endringer som ikke er lagret. Det systemet selv fyller inn, regnes ikke som en endring.
  const now = JSON.stringify([input(), payDate, paidAmount, confirmed])
  const [unchanged, setUnchanged] = useState(now)
  const [readDone, setReadDone] = useState(false)
  const [typed, setTyped] = useState(false)
  const settling = extract.isSuccess && extract.variables === false && !readDone
  if (settling) {
    setReadDone(true)
    if (!typed) setUnchanged(now)
  }
  const dirty = now !== unchanged
  const blocker = useBlocker(({ currentLocation, nextLocation }) => dirty && !save.isPending && currentLocation.pathname !== nextLocation.pathname)
  useEffect(() => {
    if (!dirty) return
    const ask = (event: BeforeUnloadEvent) => event.preventDefault()
    window.addEventListener('beforeunload', ask)
    return () => window.removeEventListener('beforeunload', ask)
  }, [dirty])
  const saveAndLeave = useMutation({
    mutationFn: () => vouchersApi.save(voucher.id, input()),
    onSuccess: (result) => {
      blocker.proceed?.()
      update(result)
    },
  })
  const stay = () => {
    saveAndLeave.reset()
    blocker.reset?.()
  }

  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (save.isPending) return
    const posting = (event.nativeEvent as SubmitEvent).submitter?.getAttribute('value') === 'post'
    if (posting && (open > 0 || isCreditNote)) return
    if (posting && paid && currency && (withdrawn === null || tooFar)) return
    if (posting && !window.confirm('Bokføre bilaget med opplysningene du har kontrollert mot originalen?')) return
    save.mutate({ posting, input: input() })
  }

  // Posteringer og kontroller, regnet ut i øre
  const lineSums = lines.map((l) => ({ l, gross: toOre(l.gross), vat: toOre(l.vatAmount || '0') }))
  const allAmounts = lineSums.every((x) => x.gross !== null && x.vat !== null) && lines.some((l) => l.gross)
  const grossLines = lineSums.reduce((s, x) => s + (x.gross ?? 0n), 0n)
  const vatLines = lineSums.reduce((s, x) => s + (x.vat ?? 0n), 0n)
  // Samme avrunding som på serveren: 25 % av hver linje, halve øre opp
  const foreignVat = lineSums.reduce((s, x) => (x.l.foreignService ? s + ((x.gross ?? 0n) * 25n + 50n) / 100n : s), 0n)
  const accountName = (n: string) => accounts.find((a) => a.number === n)?.name ?? ''
  const byAccount = new Map<string, bigint>()
  for (const x of lineSums) if (x.l.account && x.gross !== null) byAccount.set(x.l.account, (byAccount.get(x.l.account) ?? 0n) + x.gross - (x.vat ?? 0n))
  const vatByRate = [25, 15, 12].map((rate) => [vatAccounts[rate], lineSums.reduce((s, x) => (x.l.vatRate === rate ? s + (x.vat ?? 0n) : s), 0n)] as const).filter(([, sum]) => sum !== 0n)
  const selectedSupplier = suppliers.find((s) => s.id === supplierId)
  const used = useQuery({ queryKey: ['vouchers', 'used-accounts', supplierId], queryFn: () => vouchersApi.usedAccounts(supplierId), enabled: supplierId !== '' })
  const typedAccount = values.bankAccount.replace(/[\s.]/g, '')
  const otherAccount = /^\d{11}$/.test(typedAccount) && Boolean(selectedSupplier?.bankAccount) && selectedSupplier?.bankAccount !== typedAccount
  const supplier = selectedSupplier ?? (foreignName ? { name: foreignName, orgNumber: null } : undefined)
  const suggestionsFor = (l: Line) => suggestAccounts({ description: l.description, supplier, usual: selectedSupplier?.costAccount, used: used.data ?? [], vatRegistered, foreignServices })
    .filter((s) => accounts.some((a) => a.number === s.account))
    // MVA som er lest fra bilaget, skal ikke overstyres av en annen sats. «Ingen mva-fradrag» gjelder likevel.
    .map((s) => (s.vat !== 0 && (toOre(l.vatAmount || '0') ?? 0n) > 0n ? { ...s, vat: undefined } : s))
  const checks: Array<[boolean | null, string]> = [
    [allAmounts && total !== null ? grossLines === total : null, total !== null ? `Linjene stemmer med summen (${kr(total)})` : 'Linjene stemmer med summen'],
    [selectedSupplier?.orgNumber ? mod11(selectedSupplier.orgNumber, [3, 2, 7, 6, 5, 4, 3, 2]) : null, 'Org.nr. har gyldig kontrollsiffer'],
    [values.bankAccount ? validAccount(values.bankAccount) : null, 'Kontonummer har gyldig kontrollsiffer'],
    [values.kid ? validKid(values.kid) : null, 'KID har gyldig kontrollsiffer'],
    [values.invoiceDate ? values.invoiceDate <= today() : null, 'Fakturadatoen er ikke frem i tid'],
    [lines.every((l) => [0, 12, 15, 25].includes(l.vatRate)), 'MVA-satsene er kjente'],
  ]
  const checkList = (
    <section className="flex flex-col gap-2 rounded-[18px] bg-white p-5" aria-label="Kontroller">
      <h2 className="m-0 text-base font-semibold">Kontroller</h2>
      {checks.map(([ok, label]) => (
        <span key={label} className="flex items-center gap-2 text-[13px]">
          {ok === true ? <Icon name="hake" size={15} strokeWidth={2.4} className="text-positive" />
            : ok === false ? <span aria-hidden="true" className="w-[15px] text-center font-bold text-negative-text">!</span>
              : <span aria-hidden="true" className="w-[15px] text-center text-muted">–</span>}
          <span className={ok === false ? 'text-negative-text' : ok === null ? 'text-muted' : undefined}>{label}</span>
          <span className="sr-only">{ok === true ? '(ok)' : ok === false ? '(stemmer ikke)' : '(ikke sjekket)'}</span>
        </span>
      ))}
      {suggestion && suggestion.warnings.length > 0 && (
        <ul className="m-0 mt-1 flex list-none flex-col gap-1 p-0 text-[13px] text-warn-text">
          {suggestion.warnings.map((w) => <li key={w}>{w}</li>)}
        </ul>
      )}
    </section>
  )

  const field = (k: FieldKey, label: string, props: { type?: string; inputMode?: 'numeric' | 'decimal'; max?: string; required?: boolean; maxLength?: number; mono?: boolean } = {}) => {
    const look = (confidence[k] === 'CHECK' || confidence[k] === 'UNCERTAIN') && !confirmed.includes(k)
    return (
      <div className="flex flex-col gap-1.5 text-sm font-medium">
        <span className="flex items-center justify-between gap-2">
          <label htmlFor={`bilag-${k}`}>{label}</label>
          <StatusLabel confidence={confidence[k]} confirmed={confirmed.includes(k)} />
        </span>
        <span className="flex gap-1.5">
          <input id={`bilag-${k}`} name={k} value={values[k]} type={props.type} inputMode={props.inputMode} max={props.max}
            required={props.required} maxLength={props.maxLength}
            onChange={(e) => { if (k === 'grossTotal') followTotal(e.currentTarget.value); const v = e.currentTarget.value; setValues((c) => ({ ...c, [k]: v })); if (confidence[k]) confirm(k) }}
            className={cx(inputClass, 'min-w-0', props.mono && 'tnum', look && 'border-warn bg-warn-soft focus:border-warn')} />
          {look && <Button variant="secondary" size="sm" className="min-h-11 shrink-0" onClick={() => confirm(k)}>Stemmer</Button>}
        </span>
      </div>
    )
  }
  const setLine = (k: string, patch: Partial<Line>) => setLines((ls) => ls.map((l) => l.key === k ? { ...l, ...patch } : l))
  const setGross = (l: Line, gross: string) => setLine(l.key, { gross, ...(l.vatRate ? { vatAmount: vatIn(gross, l.vatRate) } : {}) })
  const setVat = (l: Line, vat: number | 'utland', patch: Partial<Line> = {}) => setLine(l.key, vat === 'utland'
    ? { ...patch, foreignService: true, vatRate: 0, vatAmount: '0' }
    : { ...patch, foreignService: false, vatRate: vat, vatAmount: vat ? vatIn(l.gross, vat) : '0' })
  /** Med én linje er beløpet på linjen det samme som summen, så brukeren slipper å skrive det to ganger */
  const followTotal = (next: string) => {
    if (lines.length !== 1) return
    // Samme beløp skrevet på en annen måte skal ikke endre MVA-beløpet
    const same = toOre(next) !== null && toOre(next) === toOre(lines[0].gross)
    if (same) setLine(lines[0].key, { gross: next })
    else setGross(lines[0], next)
  }

  // Fakturaer i utenlandsk valuta: kronebeløpet foreslås med kursen på fakturadatoen, og brukeren kontrollerer det
  const foreignOre = currency ? toOre(values.foreignTotal) : null
  const rate = useQuery({
    queryKey: ['exchange-rate', currency, values.invoiceDate],
    queryFn: () => vouchersApi.exchangeRate(currency, values.invoiceDate),
    enabled: currencies && currency !== '' && values.invoiceDate !== '' && values.invoiceDate <= today(),
    initialData: data.exchangeRate !== null && data.exchangeDate && currency === voucher.currency && values.invoiceDate === voucher.invoiceDate
      ? { currency, date: data.exchangeDate, rate: data.exchangeRate } : undefined,
    staleTime: Infinity, retry: false,
  })
  const converted = rate.data && foreignOre !== null && foreignOre > 0n ? kr(toKroner(foreignOre, rate.data.rate)).replace(/\s/g, '') : ''
  /** Kronebeløpet som sist ble foreslått. Har brukeren skrevet noe annet, røres det ikke. */
  const [offered, setOffered] = useState(data.exchangeRate !== null && voucher.grossTotal !== null ? String(voucher.grossTotal) : '')
  const [settle, setSettle] = useState(false)
  const fillConverted = () => {
    setValues((c) => ({ ...c, grossTotal: converted }))
    followTotal(converted)
    setConfidence((c) => ({ ...c, grossTotal: converted ? 'CHECK' : undefined }))
    setConfirmed((c) => c.filter((k) => k !== 'grossTotal'))
  }
  if (!settling && !rate.isFetching && toOre(converted) !== toOre(offered)) {
    setOffered(converted)
    if (toOre(values.grossTotal) === toOre(offered)) {
      fillConverted()
      if (!dirty) setSettle(true)
    }
  } else if (settle) {
    setSettle(false)
    setUnchanged(now)
  }
  const vatText = (s: AccountSuggestion) => (s.vat === 'utland' ? 'Tjeneste fra utlandet' : s.vat === 0 ? (vatRegistered ? 'Ingen mva-fradrag' : '') : s.vat ? `${s.vat} % mva.` : '')
  const chip = suggestion && sourceChip[suggestion.source]

  return (
    <div className="flex flex-col gap-5">
      <VoucherSteps step={suggestion || !voucherExtraction ? 3 : 2}
        chip={extract.isPending ? <Chip tone="blue">Leser bilaget …</Chip> : chip ? <Chip tone={chip.tone}>{chip.text}</Chip> : undefined} />
      {!original && (
        <section aria-label="Originalbilag" className="flex flex-wrap items-center gap-3 rounded-[14px] bg-white px-4 py-3">
          <Icon name="bilag" size={18} className="text-muted" />
          <span className="min-w-0 flex-1 truncate text-sm"><b>Originalen</b> <span className="text-muted">{voucher.filename}</span></span>
          <Button variant="secondary" size="sm" onClick={() => showOriginal(true)}>Vis originalen</Button>
        </section>
      )}
      <div className={cx('grid items-start gap-5', original && 'min-[1100px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]')}>
        {original && <div className="flex min-w-0 flex-col gap-5 min-[1100px]:sticky min-[1100px]:top-5">{aside(checkList, () => showOriginal(false))}</div>}

        <form onSubmit={submit} onChange={() => setTyped(true)} aria-label="Gjennomgå bilag" className="flex min-w-0 flex-col gap-5">
          {extract.error && <Notice tone="red">{extract.error.message}</Notice>}
          {voucher.kind === 'CREDIT_NOTE' && (
            <div className="flex flex-col gap-2 rounded-xl border border-warn-line bg-warn-soft px-4 py-3 text-[13px] text-body">
              <span><b>Dette ser ut som en kreditnota.</b> Den kan ikke bokføres som et kjøp, så la den ligge til gjennomgang foreløpig.</span>
              {voucher.contentType !== 'application/xml' && (
                <label className="flex items-center gap-2.5">
                  <input type="checkbox" checked={notCreditNote} onChange={(e) => setNotCreditNote(e.currentTarget.checked)} className="m-0 size-[18px] accent-brand" />
                  Jeg har sjekket originalen. Dette er en faktura eller kvittering.
                </label>
              )}
            </div>
          )}
          {voucher.kind === 'REMINDER' && (
            <div className="rounded-xl border border-warn-line bg-warn-soft px-4 py-3 text-[13px] text-body">
              <b>Dette er en purring.</b>{' '}
              {voucher.originalId
                ? <>Fakturaen den gjelder, <Link to={`/bilag/${voucher.originalId}`}>finnes allerede</Link>. Bokfør bare et eventuelt gebyr.</>
                : 'Sjekk at fakturaen den gjelder, ikke er bokført fra før.'}
            </div>
          )}
          {suggestion && (open > 0 ? (
            <div className="rounded-xl border border-warn-line bg-warn-soft px-4 py-3 text-[13px] text-body">
              <b>Systemet har lest av bilaget.</b> Se på feltene merket «Sjekk dette» og trykk «Stemmer» eller rett dem.
            </div>
          ) : (
            <div className="rounded-xl border border-positive-line bg-positive-soft px-4 py-3 text-[13px] text-body">
              <b>{Object.keys(confidence).length ? 'Alt som ble lest er sikkert eller bekreftet.' : 'Fyll inn bilaget manuelt.'}</b> Les gjennom og bokfør når du er fornøyd.
            </div>
          ))}
          {voucherExtraction && !extract.isPending && (
            <div className="flex flex-wrap items-center gap-2 text-[13px] text-muted">
              <span>{suggestion ? 'Feltene du allerede har fylt inn, endres ikke.' : 'Systemet kan lese av bilaget og fylle inn tomme felt.'}</span>
              <Button variant="link" size="sm" onClick={() => { register.reset(); extract.mutate(true) }}>{suggestion ? 'Les av på nytt' : 'Les av bilaget'}</Button>
            </div>
          )}

          <Group title="Fakturadetaljer" right={(supplierOrg && !knownSupplier) || (foreignName && !knownByName) ? <Chip tone="blue">Ny leverandør</Chip> : undefined}>
            {supplierOrg && !knownSupplier && (
              <div className="flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3">
                <span className="flex min-w-[200px] flex-1 flex-col gap-0.5">
                  <b className="text-sm">{suggestion?.fields.supplierName?.value ?? 'Ukjent navn'}</b>
                  <span className="text-[13px] text-muted">Org.nr. {formatOrg(supplierOrg)} · står ikke i leverandørregisteret</span>
                </span>
                <Button variant="secondary" size="sm" disabled={register.isPending} onClick={() => {
                  if (window.confirm(`Slå opp ${formatOrg(supplierOrg)} og legge foretaket til i leverandørregisteret?`)) register.mutate(supplierOrg)
                }}>{register.isPending ? 'Slår opp …' : 'Legg til fra Enhetsregisteret'}</Button>
              </div>
            )}
            {foreignName && !knownByName && (
              <div className="flex flex-wrap items-center gap-3 rounded-xl bg-canvas p-3">
                <span className="flex min-w-[200px] flex-1 flex-col gap-0.5">
                  <b className="text-sm">{foreignName}</b>
                  <span className="text-[13px] text-muted">Uten norsk org.nr. · står ikke i leverandørregisteret</span>
                </span>
                <Button variant="secondary" size="sm" disabled={registerForeign.isPending} onClick={() => registerForeign.mutate(foreignName)}>
                  {registerForeign.isPending ? 'Legger til …' : 'Legg til som leverandør'}
                </Button>
              </div>
            )}
            {register.error && <Notice tone="red">{register.error.message}</Notice>}
            {registerForeign.error && <Notice tone="red">{registerForeign.error.message}</Notice>}
            <div className="flex flex-col gap-1.5 text-sm font-medium">
              <span className="flex flex-wrap items-center justify-between gap-2">
                <label htmlFor="bilag-leverandor">Leverandør <span className="font-normal text-muted">(hvem har du kjøpt fra?)</span></label>
                <span className="flex gap-4">
                  {selectedSupplier && <Button variant="link" size="sm" onClick={() => setSupplierDialog('endre')}>Endre</Button>}
                  <Button variant="link" size="sm" onClick={() => setSupplierDialog('ny')}>+ Ny leverandør</Button>
                </span>
              </span>
              <select id="bilag-leverandor" aria-label="Leverandør" name="supplierId" required value={supplierId} disabled={save.isPending}
                onChange={(e) => setSupplierId(e.currentTarget.value)} className={inputClass}>
                <option value="">Velg leverandør</option>
                {suppliers.map((row) => <option key={row.id} value={row.id}>{row.name}{row.orgNumber ? ` · ${formatOrg(row.orgNumber)}` : ''}</option>)}
              </select>
              {supplierOrg && selectedSupplier?.orgNumber && selectedSupplier.orgNumber !== supplierOrg && (
                <span role="status" className="text-[13px] font-normal text-warn-text">
                  Fakturaen har org.nr. {formatOrg(supplierOrg)}, men {selectedSupplier.name} har {formatOrg(selectedSupplier.orgNumber)}. Sjekk at du har valgt riktig leverandør.
                </span>
              )}
            </div>
            <div className={original ? pair : wide3}>
              {field('invoiceDate', 'Fakturadato', { type: 'date', max: today(), required: true })}
              {field('dueDate', 'Forfallsdato', { type: 'date' })}
              {field('invoiceNumber', 'Fakturanummer', { maxLength: 100 })}
              {(currencies || currency) && (
                <label className={labelClass}>
                  Valuta på fakturaen
                  <select value={currency} onChange={(e) => { const v = e.currentTarget.value; setValues((c) => ({ ...c, currency: v })) }} className={inputClass}>
                    <option value="">Norske kroner (NOK)</option>
                    {currencyList.map(([code, name]) => <option key={code} value={code}>{code} – {name}</option>)}
                  </select>
                </label>
              )}
              {currency && field('foreignTotal', `Beløp i ${currency}`, { inputMode: 'decimal', required: true, mono: true })}
              {field('grossTotal', currency ? 'Sum i norske kroner' : 'Sum inkludert mva. (kr)', { inputMode: 'decimal', required: true, mono: true })}
              {currency && (
                <div role="status" aria-label="Valutakurs" className="col-span-full flex flex-wrap items-center gap-x-3 gap-y-1 rounded-xl bg-canvas p-3 text-[13px]">
                  {rate.isFetching ? 'Henter kursen fra Norges Bank …'
                    : rate.isError ? 'Kursen kunne ikke hentes. Skriv summen i norske kroner selv.'
                      : !values.invoiceDate ? 'Fyll inn fakturadatoen, så regner appen om til norske kroner.'
                        : rate.data && converted ? (
                          <>
                            <span className="tnum">{foreignText(plainAmount(values.foreignTotal), currency)} × {String(rate.data.rate).replace('.', ',')} = <b>{kr(toOre(converted) ?? 0n)} kr</b></span>
                            <span className="text-muted">Kurs fra Norges Bank {formatDay(rate.data.date)}</span>
                            {toOre(values.grossTotal) !== toOre(converted) && <Button variant="link" size="sm" onClick={fillConverted}>Bruk dette beløpet</Button>}
                          </>
                        ) : 'Fyll inn beløpet på fakturaen, så regner appen om til norske kroner.'}
                </div>
              )}
              {field('bankAccount', 'Kontonummer', { inputMode: 'numeric', maxLength: 20, mono: true })}
              {field('kid', 'KID', { inputMode: 'numeric', maxLength: 30, mono: true })}
            </div>
            {(currency || isForeign(supplier)) && (
              <AbroadNotice vatRegistered={vatRegistered} foreignServices={foreignServices} />
            )}
            {otherAccount && <AccountWarning invoice={typedAccount} saved={selectedSupplier?.bankAccount ?? null} />}
          </Group>

          <Group title="Kostnader" right={lines.length > 1 ? <span className="text-[13px] text-muted">Fakturaen er delt i {lines.length} linjer</span> : undefined}>
            {lines.map((l, i) => {
              const look = l.unsure && !confirmed.includes(l.key)
              return (
                <div key={l.key} aria-label={`Bilagslinje ${i + 1}`} role="group"
                  className={cx('flex flex-col gap-3.5', (lines.length > 1 || look) && 'rounded-xl p-4', look ? 'bg-warn-soft ring-1 ring-warn-line' : lines.length > 1 && 'bg-canvas')}>
                  {(lines.length > 1 || l.unsure) && (
                    <span className="flex items-center justify-between gap-2">
                      <b className="text-[13px]">{lines.length > 1 ? `Linje ${i + 1}` : 'Lest av fra bilaget'}</b>
                      <span className="flex items-center gap-1">
                        {look
                          ? <Button variant="secondary" size="sm" onClick={() => confirm(l.key)}>Stemmer</Button>
                          : l.unsure && <span className="inline-flex items-center gap-1 text-xs font-medium text-positive-text"><Icon name="hake" size={13} strokeWidth={2.4} />Bekreftet</span>}
                        {lines.length > 1 && (
                          <button type="button" aria-label={`Fjern linje ${i + 1}`}
                            onClick={() => setLines((ls) => ls.filter((x) => x.key !== l.key))}
                            className="flex size-9 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-muted hover:bg-white hover:text-negative-text">
                            <Icon name="lukk" size={16} />
                          </button>
                        )}
                      </span>
                    </span>
                  )}
                  <label className={labelClass}>
                    Beskrivelse av det du har kjøpt
                    <input value={l.description} maxLength={200} onChange={(e) => setLine(l.key, { description: e.currentTarget.value })} className={inputClass} />
                  </label>
                  {suggestionsFor(l).length > 0 && (
                    <div role="group" aria-label="Forslag til konto" className="-mt-1 flex flex-wrap items-center gap-2 text-[13px]">
                      <span className="text-muted">Forslag:</span>
                      {suggestionsFor(l).map((s) => {
                        const chosen = l.account === s.account && (s.vat === undefined || (s.vat === 'utland' ? l.foreignService : !l.foreignService && l.vatRate === s.vat))
                        return (
                          <button key={s.account} type="button" aria-pressed={chosen}
                            onClick={() => (s.vat === undefined ? setLine(l.key, { account: s.account }) : setVat(l, s.vat, { account: s.account }))}
                            className={cx('inline-flex min-h-9 cursor-pointer items-center gap-1.5 rounded-full border px-3 text-left', chosen ? 'border-positive-line bg-positive-soft' : 'border-brand-ring bg-brand-wash hover:border-brand')}>
                            {chosen && <Icon name="hake" size={13} strokeWidth={2.6} className="text-positive-text" />}
                            <span><b className="font-semibold">{s.account} {accountName(s.account)}</b>{vatText(s) && ` · ${vatText(s)}`}{s.used && <span className="text-muted"> · brukt før</span>}</span>
                          </button>
                        )
                      })}
                    </div>
                  )}
                  <div className={cx('items-end', original ? pair : l.foreignService ? wide3 : wide4)}>
                    <label className={cx(labelClass, original && 'sm:col-span-2')}>
                      Kostnadskonto
                      <select aria-label="Kostnadskonto" required value={l.account} onChange={(e) => setLine(l.key, { account: e.currentTarget.value })} className={inputClass}>
                        <option value="">Velg konto</option>
                        {accountGroups.map(([label, inGroup]) => (
                          <optgroup key={label} label={label}>
                            {accounts.filter((a) => inGroup(Number(a.number))).map((a) => <option key={a.number} value={a.number}>{a.number} {a.name}</option>)}
                          </optgroup>
                        ))}
                      </select>
                    </label>
                    <label className={cx(labelClass, original && 'sm:col-span-2')}>
                      Mva-kode
                      <select aria-label="Mva-kode" value={l.foreignService ? 'utland' : l.vatRate}
                        onChange={(e) => setVat(l, e.currentTarget.value === 'utland' ? 'utland' : Number(e.currentTarget.value))} className={inputClass}>
                        <option value="0">Ingen mva-fradrag</option>
                        <option value="25">25 % – alminnelig sats</option>
                        <option value="15">15 % – matvarer</option>
                        <option value="12">12 % – lav sats</option>
                        {((foreignServices && vatRegistered) || l.foreignService) && <option value="utland">Tjeneste fra utlandet</option>}
                      </select>
                    </label>
                    <label className={labelClass}>
                      {l.foreignService ? 'Beløp i norske kroner' : 'Beløp inkl. mva. (kr)'}
                      <input value={l.gross} inputMode="decimal" required onChange={(e) => setGross(l, e.currentTarget.value)} className={cx(inputClass, 'tnum text-right')} />
                    </label>
                    {!l.foreignService && <label className={labelClass}>
                      Mva-beløp (kr)
                      <input value={l.vatAmount} inputMode="decimal" onChange={(e) => setLine(l.key, { vatAmount: e.currentTarget.value })} className={cx(inputClass, 'tnum text-right')} />
                    </label>}
                  </div>
                  {l.vatRate > 0 && (currency || isForeign(supplier)) && (
                    <Notice tone="amber">Dette ser ut som et kjøp fra utlandet. Trekk bare fra MVA hvis selgeren har norsk org.nr. med «MVA» på fakturaen. MVA gjennom VOEC-ordningen kan ikke trekkes fra.</Notice>
                  )}
                  {l.foreignService && (
                    <Notice>
                      For tjenester uten MVA på fakturaen, som programvare og annonser fra utlandet. Appen beregner 25 % MVA og trekker fra det samme, så du betaler ikke noe ekstra. Gjelder ikke varer.
                    </Notice>
                  )}
                </div>
              )
            })}
            {!vatRegistered && <p className="m-0 text-xs text-muted">Foretaket er ikke MVA-registrert, så MVA kan ikke trekkes fra. Velg «Ingen mva-fradrag».</p>}
            <div className="flex flex-wrap items-start justify-between gap-3 border-t border-subtle pt-3.5">
              <Button variant="secondary" size="sm" disabled={lines.length >= 200}
                onClick={() => setLines((ls) => [...ls, { key: key(), description: '', account: '', gross: '', vatRate: 0, vatAmount: '', foreignService: false, unsure: false }])}>
                <Icon name="pluss" size={14} strokeWidth={2.4} />{lines.length > 1 ? 'Legg til linje' : 'Del opp fakturaen'}
              </Button>
              <div className="flex w-full max-w-[300px] flex-col gap-1 text-sm">
                <span className="flex justify-between"><span className="text-muted">Sum eks. mva.</span><span className="tnum">{kr(grossLines - vatLines)}</span></span>
                <span className="flex justify-between"><span className="text-muted">Inngående mva.</span><span className="tnum">{kr(vatLines)}</span></span>
                <span className="flex justify-between border-t border-line pt-1 font-bold"><span>Totalt</span><span className="tnum">{kr(grossLines)}</span></span>
              </div>
            </div>
          </Group>

          <Group title="Betaling">
            <div role="radiogroup" aria-label="Er fakturaen betalt?" className="flex flex-col gap-2">
              <span className="text-sm font-medium">Er fakturaen betalt?</span>
              <div className="grid gap-2 sm:grid-cols-2">
                {[
                  { v: false, t: 'Ikke betalt ennå', s: 'Føres som leverandørgjeld. Marker som betalt når du har betalt.' },
                  { v: true, t: 'Allerede betalt', s: 'Betalingen bokføres sammen med kjøpet.' },
                ].map((o) => (
                  <button key={o.t} type="button" role="radio" aria-checked={paid === o.v} onClick={() => setPaid(o.v)}
                    className={cx('flex cursor-pointer flex-col gap-0.5 rounded-xl border-0 p-3 text-left', paid === o.v ? 'bg-brand-wash ring-2 ring-brand' : 'bg-canvas ring-1 ring-line')}>
                    <b className="text-sm">{o.t}</b>
                    <span className="text-xs text-muted">{o.s}</span>
                  </button>
                ))}
              </div>
            </div>
            {paid && (
              <>
                <div className={pair}>
                  <label className={labelClass}>
                    Betalingsdato
                    <input type="date" value={payDate || values.invoiceDate} min={values.invoiceDate || undefined} max={today()}
                      onChange={(e) => setPayDate(e.currentTarget.value)} className={inputClass} />
                  </label>
                  {currency ? (
                    <label className={labelClass}>
                      Trukket fra kontoen (kr)
                      <input value={paidAmount} inputMode="decimal" required onChange={(e) => setPaidAmount(e.currentTarget.value)} className={cx(inputClass, 'tnum text-right')} />
                    </label>
                  ) : (
                    <div className={labelClass}>
                      Beløp (NOK)
                      <span className={readOnly + ' tnum justify-end'}>{total !== null ? kr(total) : '–'}</span>
                    </div>
                  )}
                </div>
                {currency && (tooFar
                  ? <Notice tone="red"><span role="alert">Beløpet er langt unna summen i norske kroner. Skriv det som ble trukket, i norske kroner.</span></Notice>
                  : <span className="text-[13px] text-muted">Se i nettbanken. Forskjellen fra summen føres som valutagevinst eller valutatap.</span>)}
                {otherAccount && <AccountCheck checked={accountChecked} onChange={setAccountChecked} />}
                <div className={labelClass}>
                  Betalt fra
                  <span className={readOnly}>Bedriftskontoen (1920 Bankinnskudd)</span>
                </div>
              </>
            )}
            <div className="flex flex-col gap-1.5 rounded-[10px] bg-canvas p-3.5 text-[13px]" aria-label="Posteringer">
              <span className="font-semibold">Slik bokføres det</span>
              {[...byAccount].map(([acc, sum]) => (
                <span key={acc} className="flex justify-between gap-2"><span>Debet {acc} {accountName(acc)}</span><span className="tnum">{kr(sum)}</span></span>
              ))}
              {vatByRate.map(([acc, sum]) => <span key={acc} className="flex justify-between gap-2"><span>Debet {acc} Inngående MVA</span><span className="tnum">{kr(sum)}</span></span>)}
              {foreignVat !== 0n && (
                <>
                  <span className="flex justify-between gap-2"><span>Debet 2714 Inngående MVA, utlandet</span><span className="tnum">{kr(foreignVat)}</span></span>
                  <span className="flex justify-between gap-2"><span>Kredit 2704 Utgående MVA, utlandet</span><span className="tnum">{kr(foreignVat)}</span></span>
                </>
              )}
              <span className="flex justify-between gap-2">
                <span>{paid && !payLater ? 'Kredit 1920 Bankinnskudd' : 'Kredit 2400 Leverandørgjeld'}</span><span className="tnum">{total !== null ? kr(total) : '–'}</span>
              </span>
              {paid && payLater && (
                <>
                  <span className="text-muted">Betalingen {formatDay(payDate || values.invoiceDate)} føres som eget bilag: debet 2400, kredit 1920.</span>
                  {difference > 0n && <span className="flex justify-between gap-2"><span>Debet 8160 Valutatap</span><span className="tnum">{kr(difference)}</span></span>}
                  {difference < 0n && <span className="flex justify-between gap-2"><span>Kredit 8060 Valutagevinst</span><span className="tnum">{kr(-difference)}</span></span>}
                </>
              )}
              {allAmounts && total !== null && lines.every((l) => l.account) && (grossLines === total
                ? <span className="font-semibold text-positive-text">✓ Balanserer</span>
                : <span className="font-semibold text-negative-text">Linjene ({kr(grossLines)}) stemmer ikke med summen inkludert mva. ({kr(total)})</span>)}
            </div>
          </Group>

          {!original && checkList}

          <div className="flex flex-col gap-2 rounded-[18px] bg-white p-5">
            {save.error && <Notice tone="red">{save.error.message}</Notice>}
            <div className="flex flex-wrap gap-2">
              <Button type="submit" value="post" size="lg" className="flex-1" disabled={save.isPending || isCreditNote || open > 0 || (paid && otherAccount && !accountChecked)}>
                {isCreditNote ? 'Kan ikke bokføres' : open > 0 ? `Se på ${open} felt først` : paid && otherAccount && !accountChecked ? 'Sjekk kontonummeret først' : 'Bokfør bilag'}
              </Button>
              <Button type="submit" value="draft" variant="secondary" size="lg" formNoValidate disabled={save.isPending}>Lagre utkast</Button>
              <Link to="/bilag" className={buttonClass('secondary', 'lg')}>Til innboksen</Link>
            </div>
            <span className="text-xs text-muted">Etter bokføring kan bilaget ikke endres, bare korrigeres med en ny postering. Originalen lagres i 5 år.</span>
          </div>
        </form>
      </div>
      {/* Utenfor skjemaet: et skjema kan ikke ligge inni et annet */}
      {supplierDialog && (
        <Dialog title={supplierDialog === 'ny' ? 'Ny leverandør' : 'Endre leverandør'} sub="Bilaget blir stående som det er." onClose={() => setSupplierDialog(null)}>
          <SupplierForm plain accounts={accounts} supplier={supplierDialog === 'endre' ? selectedSupplier : undefined}
            start={!knownSupplier && !knownByName ? { name: suggestion?.fields.supplierName?.value ?? '', orgNumber: supplierOrg } : undefined}
            onCancel={() => setSupplierDialog(null)} onDone={(saved) => { setSupplierId(saved.id); setSupplierDialog(null) }} />
        </Dialog>
      )}
      {blocker.state === 'blocked' && (
        <Dialog title="Vil du lagre før du går ut?" sub="Du har endringer på bilaget som ikke er lagret. Et utkast bokføres ikke, og du kan fortsette senere." onClose={stay}>
          {saveAndLeave.error && <Notice tone="red"><span role="alert">{saveAndLeave.error.message}</span></Notice>}
          <div className="flex flex-wrap gap-2">
            <Button disabled={saveAndLeave.isPending} onClick={() => saveAndLeave.mutate()}>{saveAndLeave.isPending ? 'Lagrer …' : 'Lagre utkast'}</Button>
            <Button variant="secondary" disabled={saveAndLeave.isPending} onClick={() => blocker.proceed()}>Gå ut uten å lagre</Button>
            <Button variant="secondary" disabled={saveAndLeave.isPending} onClick={stay}>Bli her</Button>
          </div>
        </Dialog>
      )}
    </div>
  )
}
