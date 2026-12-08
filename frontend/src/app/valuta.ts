/** Samme liste som på serveren (ExchangeRates.java) */
export const currencies = [
  ['USD', 'amerikanske dollar'], ['EUR', 'euro'], ['SEK', 'svenske kroner'], ['DKK', 'danske kroner'], ['GBP', 'britiske pund'], ['CHF', 'sveitsiske franc'],
] as const

/** «1 234,50» → «1234.50», slik serveren vil ha det */
export const plainAmount = (value: string) => value.replace(/\s/g, '').replace(',', '.')

/** Beløp × kurs i øre, med samme avrunding som på serveren (halve øre opp) */
export function toKroner(foreignOre: bigint, rate: string | number): bigint {
  const [whole, frac = ''] = String(rate).split('.')
  const scaled = BigInt(whole + frac.padEnd(8, '0').slice(0, 8))
  return (foreignOre * scaled + 50_000_000n) / 100_000_000n
}

export const foreignText = (amount: string | number, currency: string) =>
  `${Number(amount).toLocaleString('nb-NO', { minimumFractionDigits: 2, maximumFractionDigits: 2 })} ${currency}`
