import type { UsedAccount } from '../api/vouchers'

/*
 * Forslag til kostnadskonto ut fra det brukeren skriver, leverandøren og tidligere bilag.
 * Faste regler, ingen AI. Et forslag brukes aldri før brukeren trykker på det.
 */

export interface AccountSuggestion {
  account: string
  /** Satsen som følger med forslaget. undefined = MVA-koden på linjen røres ikke. */
  vat?: number | 'utland'
  /** Brukt på et tidligere bilag fra samme leverandør */
  used?: boolean
}

/**
 * Ordene er starten på et ord, så «hosting» også treffer «hostingtjeneste». Første treff er det beste forslaget.
 * `service`: kan være en tjeneste fra utlandet. `noVat`: normalt uten fradrag for MVA (merverdiavgiftsloven §§ 8-3 og 8-4).
 */
const rules: Array<{ account: string; words: string; service?: boolean; noVat?: boolean }> = [
  { account: '6554', service: true, words: 'hosting|webhotell|server|vps|domene|domain|sky|cloud|hetzner|digitalocean|aws|amazon web|azure|cloudflare|vercel|netlify|domeneshop|one.com|linode|ovh' },
  { account: '7320', service: true, words: 'annonse|reklame|markedsføring|google ads|facebook ads|meta ads|meta platforms|profilering|visittkort' },
  { account: '6553', service: true, words: 'programvare|software|app|lisens|saas|abonnement på program|subscription|openai|chatgpt|anthropic|claude|github|figma|adobe|microsoft|office 365|google workspace|notion|slack|canva|dropbox|zoom|jetbrains|regnskapsprogram' },
  { account: '6551', words: 'pc|laptop|macbook|datamaskin|skjerm|tastatur|mus|printer|skriver|ipad|nettbrett|iphone|mobiltelefon|harddisk|ssd|ruter|router|hodetelefon|lader|webkamera' },
  { account: '6907', words: 'internett|bredbånd|fiber' },
  { account: '6900', words: 'telefon|mobilabonnement|telenor|telia|talkmore|onecall' },
  { account: '6705', words: 'regnskapsfører|regnskapsbyrå|årsoppgjør|bokføring' },
  { account: '6725', words: 'advokat|juridisk|jurist' },
  { account: '4500', words: 'underleverandør|innleid|vikar' },
  { account: '6790', service: true, words: 'konsulent|rådgivning|freelance|oversettelse|design' },
  { account: '6860', service: true, words: 'kurs|konferanse|seminar|webinar|opplæring|sertifisering' },
  { account: '6840', words: 'bok|bøker|fagbok|avis|tidsskrift|magasin' },
  { account: '7350', noVat: true, words: 'representasjon|servering|restaurant|lunsj|middag|kafé|kafe' },
  { account: '7420', noVat: true, words: 'gave|blomster' },
  { account: '7500', noVat: true, words: 'forsikring|gjensidige|fremtind|tryg|storebrand' },
  { account: '7770', noVat: true, words: 'gebyr|bankgebyr|kortgebyr|stripe|paypal|vipps' },
  { account: '7400', words: 'kontingent|medlemskap|medlemsavgift' },
  { account: '7000', noVat: true, words: 'drivstoff|bensin|diesel|lading av bil|elbillading|circle k' },
  { account: '7020', noVat: true, words: 'bilverksted|dekk|bilservice|oljeskift|bilvask' },
  { account: '7140', words: 'reise|fly|hotell|tog|taxi|buss|overnatting|vy|norwegian|widerøe|parkering' },
  { account: '6300', words: 'husleie|leie av lokale|leie av sal|kontorleie|kontorplass|coworking' },
  { account: '6400', words: 'leie av utstyr|leie av maskin|utstyrsleie|leasing' },
  { account: '6340', words: 'strøm|nettleie|fjernvarme|oppvarming' },
  { account: '6360', words: 'renhold|vaskehjelp|renovasjon|søppel|avløp' },
  { account: '6510', words: 'verktøy|drill|treningsutstyr|småutstyr' },
  { account: '6540', words: 'møbel|møbler|kontorstol|skrivebord|hylle|lampe|inventar' },
  { account: '6620', words: 'reparasjon|vedlikehold|reservedel' },
  { account: '6820', words: 'trykksak|trykking|brosjyre|flyer|plakat' },
  { account: '6940', words: 'porto|frimerke|posten|bring|postnord' },
  { account: '6100', words: 'frakt|transport' },
  { account: '4300', words: 'varekjøp|videresalg|varelager|varer for' },
  { account: '6800', words: 'papir|penn|kontorrekvisita|rekvisita|blekk|toner|konvolutt|perm' },
]

const letter = 'a-zæøåé0-9'
/** Korte ord må stå alene («pc», «app»), lengre kan være starten på et ord */
const compiled = rules.map((r) => ({
  ...r,
  pattern: new RegExp(r.words.split('|').map((w) => `(?<![${letter}])${w.replace('.', '\\.')}${w.length <= 4 ? `(?![${letter}])` : ''}`).join('|'), 'i'),
}))

const foreignName = /(?<![a-z])(gmbh|ltd|limited|inc|llc|b\.?v|s\.?l|s\.?a\.?r\.?l|aps|oy|plc|pty|corp|pbc|hetzner|openai|anthropic|github|digitalocean|cloudflare|vercel|netlify|figma|adobe|notion|canva|dropbox|jetbrains|google ireland|microsoft ireland|meta platforms|amazon web services|linode|ovh)(?![a-z])/i

/** Leverandør uten norsk org.nr., med et navn eller en selskapsform som viser at den er utenlandsk */
export const isForeign = (supplier: { name: string; orgNumber: string | null } | undefined) =>
  Boolean(supplier && !supplier.orgNumber && foreignName.test(supplier.name))

export function suggestAccounts({ description, supplier, usual, used, vatRegistered, foreignServices }: {
  description: string
  supplier?: { name: string; orgNumber: string | null }
  /** «Vanlig kostnad» på leverandøren */
  usual?: string | null
  used: UsedAccount[]
  vatRegistered: boolean
  foreignServices: boolean
}): AccountSuggestion[] {
  const foreign = vatRegistered && foreignServices && isForeign(supplier)
  const match = (text: string): AccountSuggestion[] => (text.trim().length < 2 ? [] : compiled.filter((r) => r.pattern.test(text)).map((r) => ({
    account: r.account, vat: foreign && r.service ? 'utland' : r.noVat || !vatRegistered ? 0 : undefined,
  })))
  const earlier = used.map((u): AccountSuggestion => ({
    account: u.account, used: true, vat: !vatRegistered ? 0 : u.foreignService ? (foreignServices ? 'utland' : undefined) : u.vatRate,
  }))
  const usually: AccountSuggestion[] = usual ? [{ account: usual, vat: foreign && rules.some((r) => r.account === usual && r.service) ? 'utland' : vatRegistered ? undefined : 0 }] : []
  // Det brukeren skriver veier tyngst, så tidligere bilag, vanlig kostnad og til slutt navnet på leverandøren
  const all = [...match(description), ...earlier, ...usually, ...match(supplier?.name ?? '')]
  return all.filter((s, i) => all.findIndex((x) => x.account === s.account) === i).slice(0, 3)
}

/** Kontoene gruppert, så listen er lett å lete i */
export const accountGroups: Array<[string, (n: number) => boolean]> = [
  ['Varer og innleid hjelp', (n) => n < 6000],
  ['Lokaler, strøm og frakt', (n) => n >= 6000 && n < 6400],
  ['Utstyr, data og programvare', (n) => n >= 6400 && n < 6700],
  ['Regnskap og rådgivning', (n) => n >= 6700 && n < 6800],
  ['Kontor, telefon og kurs', (n) => n >= 6800 && n < 7000],
  ['Bil og reise', (n) => n >= 7000 && n < 7300],
  ['Reklame, gaver og kontingent', (n) => n >= 7300 && n < 7500],
  ['Forsikring, gebyrer og annet', (n) => n >= 7500],
]
