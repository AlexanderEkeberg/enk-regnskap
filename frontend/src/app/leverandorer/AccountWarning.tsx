import { Notice } from '../components/ui'
import { accountText } from './data'

/** Falske fakturaer har ofte riktig navn, men et nytt kontonummer */
export function AccountWarning({ invoice, saved }: { invoice?: string | null; saved: string | null }) {
  if (!invoice || !saved || invoice === saved) return null
  return (
    <Notice tone="amber">
      <b>Kontonummeret på fakturaen er et annet enn det du har lagret</b> ({accountText(saved)}). Sjekk med leverandøren før du betaler.
    </Notice>
  )
}

/** Må krysses av før betalingen kan bokføres når kontonummeret er et annet enn det lagrede. Serveren krever det samme. */
export function AccountCheck({ checked, onChange }: { checked: boolean; onChange: (checked: boolean) => void }) {
  return (
    <label className="flex min-h-11 w-full cursor-pointer items-center gap-2.5 text-sm font-medium">
      <input type="checkbox" checked={checked} onChange={(e) => onChange(e.target.checked)} className="m-0 size-[18px] shrink-0 accent-brand" />
      Jeg har sjekket kontonummeret med leverandøren
    </label>
  )
}
