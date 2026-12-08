import type { Page } from '@playwright/test'
import { deflateSync } from 'node:zlib'

/** Én PDF-side med et rasterbilde og uten tekstlag, slik at testen går via OCR. */
export async function scannedInvoice(page: Page) {
  const { width, height, pixels } = await page.evaluate(() => {
    const canvas = document.createElement('canvas')
    canvas.width = 1300
    canvas.height = 480
    const ctx = canvas.getContext('2d')!
    ctx.fillStyle = 'white'
    ctx.fillRect(0, 0, canvas.width, canvas.height)
    ctx.fillStyle = 'black'
    ctx.font = '46px sans-serif'
    ctx.fillText('Fakturanummer OCR-73', 70, 105)
    ctx.fillText('Fakturadato 04.12.2026', 70, 200)
    ctx.fillText('Totalbeløp 1250,00 NOK', 70, 295)
    const rgba = ctx.getImageData(0, 0, canvas.width, canvas.height).data
    let gray = ''
    for (let i = 0; i < rgba.length; i += 4) gray += String.fromCharCode(rgba[i]!)
    return { width: canvas.width, height: canvas.height, pixels: btoa(gray) }
  })
  const image = deflateSync(Buffer.from(pixels, 'base64'))
  const content = 'q\n540 0 0 200 25 550 cm\n/Scan Do\nQ'
  const objects = [
    Buffer.from('<< /Type /Catalog /Pages 2 0 R >>'),
    Buffer.from('<< /Type /Pages /Count 1 /Kids [3 0 R] >>'),
    Buffer.from('<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /XObject << /Scan 4 0 R >> >> /Contents 5 0 R >>'),
    Buffer.concat([
      Buffer.from(`<< /Type /XObject /Subtype /Image /Width ${width} /Height ${height} /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode /Length ${image.length} >>\nstream\n`),
      image, Buffer.from('\nendstream'),
    ]),
    Buffer.from(`<< /Length ${Buffer.byteLength(content)} >>\nstream\n${content}\nendstream`),
  ]
  const chunks = [Buffer.from('%PDF-1.4\n')]
  const offsets = ['0000000000 65535 f \n']
  let size = chunks[0]!.length
  for (const [index, object] of objects.entries()) {
    offsets.push(`${String(size).padStart(10, '0')} 00000 n \n`)
    const entry = Buffer.concat([Buffer.from(`${index + 1} 0 obj\n`), object, Buffer.from('\nendobj\n')])
    chunks.push(entry)
    size += entry.length
  }
  chunks.push(Buffer.from(`xref\n0 ${offsets.length}\n${offsets.join('')}trailer\n<< /Size ${offsets.length} /Root 1 0 R >>\nstartxref\n${size}\n%%EOF\n`))
  return Buffer.concat(chunks)
}
