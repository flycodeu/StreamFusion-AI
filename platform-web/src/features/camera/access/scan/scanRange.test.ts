import { describe, expect, it } from 'vitest'
import { scanRangeError } from './scanRange'

describe('IPv4 search range', () => {
  it.each([
    ['range', '', '192.0.2.0', '192.0.2.255'],
    ['range', '', '192.0.2.253', '192.0.3.252'],
    ['range', '', '255.255.255.255', '255.255.255.255'],
    ['cidr', '192.0.2.0/24', '', ''],
    ['cidr', '192.0.2.255/32', '', ''],
  ])('accepts %s %s %s %s', (mode, subnet, first, last) =>
    expect(scanRangeError(mode, subnet, first, last)).toBe(''),
  )
  it.each([
    ['range', '', '192.0.2.0', '192.0.3.0'],
    ['range', '', '192.0.2.255', '192.0.2.0'],
    ['range', '', '192..2.0', '192.0.2.1'],
    ['range', '', '192.0.2.256', '192.0.3.1'],
    ['cidr', '192.0.2.0/23', '', ''],
    ['cidr', '192.0.2.0/33', '', ''],
  ])('rejects %s %s %s %s', (mode, subnet, first, last) =>
    expect(scanRangeError(mode, subnet, first, last)).not.toBe(''),
  )
})
