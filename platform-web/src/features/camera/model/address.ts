export function validOctet(value: string): boolean {
  return /^(0|[1-9]\d{0,2})$/.test(value) && Number(value) <= 255
}
export function ipv4Number(value: string): number | null {
  const octets = value.trim().split('.')
  if (octets.length !== 4 || !octets.every(validOctet)) return null
  return octets.reduce((address, octet) => address * 256 + Number(octet), 0)
}

export function validCameraHost(value: string) {
  if (value.includes(':')) {
    try {
      return !/[/%?#@\\]/.test(value) && new URL('http://[' + value + ']').hostname.length > 2
    } catch {
      return false
    }
  }
  if (/^\d+(?:\.\d+){3}$/.test(value)) return ipv4Number(value) !== null
  return (
    value.length <= 253 &&
    value.split('.').every((part) => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i.test(part))
  )
}
