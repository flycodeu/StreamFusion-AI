import { ipv4Number } from '../../model/address'
export const minScanPrefix = 24
export const maxScanAddresses = 2 ** (32 - minScanPrefix)

export function scanRangeError(mode: string, cidr: string, start: string, end: string): string {
  if (mode === 'cidr') {
    const parts = cidr.trim().split('/')
    if (
      parts.length !== 2 ||
      ipv4Number(parts[0]!) === null ||
      !/^\d{2}$/.test(parts[1]!) ||
      Number(parts[1]) < minScanPrefix ||
      Number(parts[1]) > 32
    )
      return `请填写 /${minScanPrefix}～/32 的 IPv4 网段，单次最多 ${maxScanAddresses} 个地址。`
    return ''
  }
  const first = ipv4Number(start),
    last = ipv4Number(end)
  if (first === null || last === null) return '请填写有效的起始和结束 IPv4 地址。'
  if (last < first) return '结束 IP 应大于或等于起始 IP。'
  return last - first + 1 > maxScanAddresses
    ? `单次最多搜索 ${maxScanAddresses} 个 IPv4 地址，请缩小范围。`
    : ''
}
