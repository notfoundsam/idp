import { encode } from 'uqr'

/** The standard asks for four light modules around the code, which scanners need to find it. */
const QUIET_ZONE = 4

export interface QrModules {
  /** Modules per side, quiet zone included. */
  size: number
  /** One bar per run of dark modules in a row, as the `d` of an SVG path in module units. */
  path: string
}

/** Drawn as SVG elements, so the page needs no image source beyond what the CSP allows. */
export function qrModules(text: string): QrModules {
  const { size, data } = encode(text, { ecc: 'M', border: QUIET_ZONE })
  return { size, path: data.map(barsOf).join('') }
}

/** Neighbours in one bar, since a printer may leave a hairline between two squares, and a page of many codes has less to draw. */
function barsOf(row: readonly boolean[], y: number): string {
  let bars = ''
  for (let x = 0; x < row.length; x++) {
    if (row[x] !== true) continue
    const from = x
    while (row[x + 1] === true) x++
    const width = x + 1 - from
    bars += `M${from} ${y}h${width}v1h-${width}z`
  }
  return bars
}
