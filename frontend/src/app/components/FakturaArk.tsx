import { useEffect, useState, type ReactNode } from 'react'
import { invoicesApi, type InvoiceLayout, type InvoiceSettings } from '../../api/invoices'

/*
 * Forhåndsvisning av PDF-fakturaen. Plassering, størrelser og eksempeltall er de samme som i InvoicePdf.java og
 * InvoiceSettings.preview() på serveren. Endres den ene, må den andre endres også.
 * Målene er punkter på et A4-ark, med y fra toppen.
 */

const W = 595.28
const H = 841.89
const MARGIN = 50
const RIGHT = W - MARGIN
const COL = 315
const pt = (mm: number) => (mm * 72) / 25.4

const invoiceFonts: Record<InvoiceLayout['font'], string> = {
  SANS: 'Helvetica, "Helvetica Neue", Arial, sans-serif',
  SERIF: '"Times New Roman", Times, serif',
  MONO: '"Courier New", Courier, monospace',
}

/** Andel av fargen blandet med hvitt */
const mix = (hex: string, share: number) =>
  `rgb(${[1, 3, 5].map((i) => Math.round(255 - (255 - parseInt(hex.slice(i, i + 2), 16)) * share)).join(' ')})`
/** Uten valgt farge er fakturaen svart med gul stripe ved betalingsinformasjonen */
export const paymentBand = (accent: string | null) => (accent ? mix(accent, 0.18) : '#fff9c4')

let canvas: CanvasRenderingContext2D | null = null
function measure(text: string, font: string, size: number, bold: boolean) {
  canvas ??= document.createElement('canvas').getContext('2d')
  if (!canvas) return 0
  canvas.font = `${bold ? 'bold ' : ''}${size}px ${font}`
  return canvas.measureText(text).width
}

function wrap(text: string, font: string, size: number, bold: boolean, width: number): string[] {
  const lines: string[] = []
  let line = ''
  for (const word of text.split(' ')) {
    const next = line ? `${line} ${word}` : word
    if (line && measure(next, font, size, bold) > width) {
      lines.push(line)
      line = word
    } else line = next
  }
  return [...lines, line]
}

/** Norsk IBAN: NO, to kontrollsifre (modulus 97) og kontonummeret */
function iban(account: string) {
  const digits = account.replace(/[\s.]/g, '')
  if (!/^\d{11}$/.test(digits)) return null
  return `NO${String(98n - BigInt(`${digits}232400`) % 97n).padStart(2, '0')}${digits}`
}

export interface SheetDetails { addressLine: string; postalCode: string; city: string; bankAccount: string; email: string; phone: string; swift: string; ourReference: string }

const sample = [
  { text: 'Konsulenttimer', price: '1 250,00', quantity: '2 timer', sum: '2 500,00' },
  { text: 'Oppmøte', price: '500,00', quantity: '1 stk', sum: '500,00' },
  { text: 'Skriftlig rapport', price: '1 000,00', quantity: '1 stk', sum: '1 000,00' },
]

export function FakturaArk({ settings, address, layout, accent }: { settings: InvoiceSettings; address: SheetDetails; layout: InvoiceLayout; accent: string | null }) {
  const letterhead = layout.template === 'LETTERHEAD'
  const modern = layout.template === 'MODERN'
  const compact = layout.template === 'COMPACT'
  const vat = settings.vatRegistered
  const font = invoiceFonts[layout.font]
  const [today] = useState(() => new Date())
  const date = (days: number) => new Date(today.getTime() + days * 86_400_000).toLocaleDateString('nb-NO', { day: '2-digit', month: '2-digit', year: 'numeric', timeZone: 'Europe/Oslo' })

  // Logoen er høyst 200 x 75 punkter og beholder formen sin
  const logoUrl = settings.hasLogo && !letterhead ? invoicesApi.logoUrl(settings.version) : null
  const [size, setSize] = useState<{ url: string; w: number; h: number } | null>(null)
  useEffect(() => {
    if (!logoUrl) return
    const img = new Image()
    img.onload = () => setSize({ url: logoUrl, w: img.naturalWidth, h: img.naturalHeight })
    img.src = logoUrl
    return () => { img.onload = null }
  }, [logoUrl])
  const scale = size ? Math.min(200 / size.w, 75 / size.h) : 1
  const logo = logoUrl && size?.url === logoUrl ? { w: size.w * scale, h: size.h * scale } : null

  const ink = accent ?? '#000'
  const line = accent ?? '#8c8c8c'
  const tint = accent ? mix(accent, 0.12) : '#f2f2f2'
  const parts: ReactNode[] = []
  const add = (node: (key: number) => ReactNode) => parts.push(node(parts.length))
  const text = (x: number, y: number, size: number, value: string, o: { bold?: boolean; end?: boolean; fill?: string; italic?: boolean } = {}) =>
    add((key) => <text key={key} x={x} y={y} fontSize={size} fontWeight={o.bold ? 700 : 400} fontStyle={o.italic ? 'italic' : undefined} textAnchor={o.end ? 'end' : undefined} fill={o.fill ?? '#000'}>{value}</text>)
  const rule = (x1: number, x2: number, y: number, stroke: string, width = 0.75) => add((key) => <line key={key} x1={x1} x2={x2} y1={y} y2={y} stroke={stroke} strokeWidth={width} />)
  const rect = (x: number, y: number, width: number, height: number, fill: string) => add((key) => <rect key={key} x={x} y={y} width={width} height={height} fill={fill} />)

  // Topp: logo eller navn og kunden til venstre
  const top = letterhead ? pt(layout.top) + 26 : MARGIN
  const bottom = letterhead ? pt(layout.bottom) : 0
  let left = top
  let r = top
  if (modern) rect(COL - 6, top - 23, RIGHT - COL + 6, 32, tint)
  if (logo && logoUrl) {
    const x = layout.logoRight ? RIGHT - logo.w : MARGIN
    add((key) => <image key={key} href={logoUrl} x={x} y={top - 14} width={logo.w} height={logo.h} />)
    if (layout.logoRight) {
      r = top + logo.h + 10
      text(MARGIN, top, 14, settings.companyName, { bold: true })
      left = top + 34
    } else left = top + logo.h + 26
  } else {
    for (const l of wrap(settings.companyName, font, 14, true, COL - MARGIN - 20)) {
      text(MARGIN, left, 14, l, { bold: true })
      left += 17
    }
    left += 22
  }
  text(MARGIN, left, 11, 'Eksempelkunde AS', { bold: true })
  text(MARGIN, left + 14, 9.5, 'Storgata 1, 0155 Oslo')
  text(MARGIN, left + 27, 9.5, 'Org.nr. 999 000 029')
  left += 40

  // Tittel, avsender, referanser og datoer til høyre
  text(COL, r, 8.5, 'Side 1 av 1')
  text(RIGHT, r, 20, 'FAKTURA', { bold: true, end: true, fill: ink })
  rule(COL, RIGHT, r + 7, '#8c8c8c')
  r += 24
  for (const l of wrap(settings.companyName, font, 11, true, RIGHT - COL)) {
    text(COL, r, 11, l, { bold: true })
    r += 14
  }
  text(COL, r, 9.5, address.addressLine || 'Adresse mangler', address.addressLine ? {} : { fill: '#6b7280' })
  text(COL, r + 13, 9.5, `${address.postalCode} ${address.city.toUpperCase()}`.trim())
  r += 26
  rule(COL, RIGHT, r - 4, '#bfbfbf')
  r += 12
  for (const ref of [address.ourReference.trim() && `Vår ref.: ${address.ourReference.trim()}`, 'Deres ref.: Ola Nordmann', `Leveringsdato: ${date(0)}`, 'Leveringssted: Storgata 1, 0155 Oslo']) {
    if (!ref) continue
    for (const l of wrap(ref, font, 9, false, RIGHT - COL)) {
      text(COL, r, 9, l)
      r += 12
    }
  }
  rule(COL, RIGHT, r - 3, '#bfbfbf')
  r += 14
  for (const [label, value, bold] of [['Fakturanr.:', 'EKS-001', true], ['Fakturadato:', date(0), false], ['Forfallsdato:', date(14), true]] as const) {
    text(COL, r, 10, label)
    text(COL + 90, r, 10, value, { bold })
    r += 14
  }
  let y = Math.max(left, r) + 22

  text(MARGIN, y, 9.5, 'Dette er en eksempelfaktura. Den er ikke utstedt.')
  y += 25

  // Linjene: beskrivelsen til venstre, tallene til høyre
  const qty = vat ? 436 : 470
  const price = qty - 74
  const step = compact ? 13 : 16
  const ruleAbove = compact ? 9.5 : 11
  if (modern) rect(MARGIN, y - 12, RIGHT - MARGIN, 18, tint)
  text(MARGIN, y, 8.5, 'BESKRIVELSE', { bold: true })
  text(price, y, 8.5, 'PRIS', { bold: true, end: true })
  text(qty, y, 8.5, 'ANTALL', { bold: true, end: true })
  if (vat) text(448, y, 8.5, 'MVA', { bold: true })
  text(RIGHT, y, 8.5, 'BELØP', { bold: true, end: true })
  rule(MARGIN, RIGHT, y + 6, line, 1)
  y += 19
  for (const l of sample) {
    if (l !== sample[0]) rule(MARGIN, RIGHT, y - ruleAbove, '#e0e0e0')
    text(MARGIN, y, 9.5, l.text)
    text(price, y, 9.5, l.price, { end: true })
    text(qty, y, 9.5, l.quantity, { end: true })
    if (vat) text(448, y, 9.5, '25 %')
    text(RIGHT, y, 9.5, l.sum, { end: true })
    y += step
  }

  // Summer
  rule(MARGIN, RIGHT, y - ruleAbove + 1, '#8c8c8c')
  y += 6
  if (vat) {
    text(MARGIN, y, 8.5, 'MVA-sats', { bold: true })
    text(215, y, 8.5, 'Grunnlag', { bold: true, end: true })
    text(280, y, 8.5, 'MVA', { bold: true, end: true })
    text(MARGIN, y + 13, 9, 'MVA 25 %')
    text(215, y + 13, 9, '4 000,00', { end: true })
    text(280, y + 13, 9, '1 000,00', { end: true })
  } else text(MARGIN, y, 8.5, 'Selger er ikke registrert i Merverdiavgiftsregisteret.')
  text(COL, y, 9.5, 'Nettobeløp')
  text(RIGHT, y, 9.5, '4 000,00', { end: true })
  y += 13
  if (vat) {
    text(COL, y, 9.5, 'Merverdiavgift')
    text(RIGHT, y, 9.5, '1 000,00', { end: true })
    y += 13
  }
  rule(COL, RIGHT, y - 3, line, 1)
  const total = vat ? '5 000,00' : '4 000,00'
  text(COL, y + 16, 12, 'Å BETALE', { bold: true })
  text(RIGHT, y + 16, 12, `kr ${total}`, { bold: true, end: true })

  // Betalingsinformasjon nederst
  let p = H - 196 - bottom
  text(MARGIN, p, 7.5, 'Ved betaling etter forfall kan det påløpe forsinkelsesrente etter forsinkelsesrenteloven og purregebyr.', { italic: true })
  text(MARGIN, p + 10, 7.5, 'Ved innsigelse vil kravet kunne bli sendt til forliksrådet, jf. tvisteloven § 5-2.', { italic: true })
  p += 36
  text(MARGIN, p, 12, 'BETALINGSINFORMASJON', { bold: true })
  const bandX = MARGIN + measure('BETALINGSINFORMASJON', font, 12, true) + 14
  rect(bandX, p - 10, RIGHT - bandX, 12, paymentBand(accent))
  p += 24
  const pay = (x: number, at: number, label: string, value: string) => { text(x, at, 10, label); text(x + 95, at, 10, value) }
  pay(MARGIN, p, 'Fakturanummer:', 'EKS-001')
  pay(MARGIN, p + 14, 'Beløp:', `kr ${total}`)
  if (address.swift.trim()) pay(MARGIN, p + 28, 'SWIFT:', address.swift.trim().toUpperCase())
  const col2 = MARGIN + 210
  text(col2, p, 10, 'Husk å merke betalingen med fakturanummer!', { bold: true })
  pay(col2, p + 14, 'Bankkonto:', address.bankAccount || '–')
  pay(col2, p + 28, 'IBAN:', iban(address.bankAccount) ?? '–')
  pay(col2, p + 42, 'Forfallsdato:', date(14))

  const foot = H - 34 - bottom
  rule(MARGIN, RIGHT, foot - 14, '#8c8c8c')
  const details = [`ORG.NR. ${settings.orgNumber}${vat ? ' MVA' : ''}`, address.phone && `TELEFON: ${address.phone}`, address.email && `E-POST: ${address.email}`].filter(Boolean)
  add((key) => (
    <text key={key} x={MARGIN} y={foot} fontSize={7.5} fill="#595959"><tspan fontWeight={700} fill="#000">{settings.companyName.toUpperCase()}</tspan>{details.map((d) => ` // ${d}`).join('')}</text>
  ))

  const x0 = pt(layout.left)
  const width = W - x0 - pt(layout.right)
  const squeeze = width / (RIGHT - MARGIN)
  return (
    <svg role="img" aria-label="Eksempelfaktura med ditt oppsett" viewBox={`0 0 ${W} ${H}`} fontFamily={font}
      className="block w-full bg-white shadow-[0_6px_28px_rgb(17_24_39/0.14)] ring-1 ring-line">
      {letterhead && (
        <>
          <defs><pattern id="brevark" width="16" height="16" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><rect width="8" height="16" fill="#f3f4f6" /></pattern></defs>
          <rect width={W} height={H} fill="url(#brevark)" />
          <text x={W / 2} y={pt(layout.top) / 2} textAnchor="middle" fontSize={10} fill="#6b7280">{settings.letterheadFilename ?? 'Brevarket ditt'}</text>
          <rect x={x0} y={pt(layout.top)} width={width} height={H - pt(layout.top) - bottom} fill="#fff" stroke="#3e63dd" strokeDasharray="4 3" />
        </>
      )}
      <g transform={letterhead ? `matrix(${squeeze} 0 0 1 ${x0 - MARGIN * squeeze} 0)` : undefined}>{parts}</g>
    </svg>
  )
}
