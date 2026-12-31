import { describe, expect, test } from 'vitest'
import { otpauthUri } from './otpauth'
import { qrModules } from './qr'

const barsOf = (path: string) =>
  [...path.matchAll(/M(\d+) (\d+)h(\d+)v1h-\3z/g)].map(([, x, y, width]) => ({ x: Number(x), y: Number(y), width: Number(width) }))

const squaresOf = (path: string) => barsOf(path).flatMap(({ x, y, width }) => Array.from({ length: width }, (_, i) => ({ x: x + i, y })))

describe('the QR code', () => {
  const uri = otpauthUri('JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP', 'acme.idp.test', 'someone.with.a.long.name@acme.test')
  const { size, path } = qrModules(uri)
  const squares = squaresOf(path)

  test('is a code of a standard version with four light modules around it', () => {
    const version = (size - 8 - 17) / 4
    expect(Number.isInteger(version)).toBe(true)
    expect(version).toBeGreaterThan(1)
    expect(squares.length).toBeGreaterThan(0)
    for (const { x, y } of squares) {
      expect(Math.min(x, y)).toBeGreaterThanOrEqual(4)
      expect(Math.max(x, y)).toBeLessThan(size - 4)
    }
  })

  test('draws only whole bars, each module once and no two bars side by side', () => {
    expect(path).toBe(barsOf(path).map(({ x, y, width }) => `M${x} ${y}h${width}v1h-${width}z`).join(''))
    const dark = new Set(squares.map(({ x, y }) => `${x},${y}`))
    expect(barsOf(path).filter(({ x, y, width }) => dark.has(`${x - 1},${y}`) || dark.has(`${x + width},${y}`))).toEqual([])
    expect(new Set(squares.map(({ x, y }) => `${x},${y}`)).size).toBe(squares.length)
  })

  test('has the finder patterns in three corners, a dark ring around a light one around a dark centre', () => {
    const dark = new Set(squares.map(({ x, y }) => `${x},${y}`))
    const last = size - 5
    for (const [left, top] of [
      [4, 4],
      [last - 6, 4],
      [4, last - 6],
    ] as const) {
      expect(dark.has(`${left},${top}`)).toBe(true)
      expect(dark.has(`${left + 6},${top + 6}`)).toBe(true)
      expect(dark.has(`${left + 1},${top + 1}`)).toBe(false)
      expect(dark.has(`${left + 3},${top + 3}`)).toBe(true)
    }
  })

  test('differs for another secret and stays the same for the same one', () => {
    expect(qrModules(uri).path).toBe(path)
    expect(qrModules(otpauthUri('KRSXG5CTMVRXEZLU', 'acme.idp.test', null)).path).not.toBe(path)
  })
})
