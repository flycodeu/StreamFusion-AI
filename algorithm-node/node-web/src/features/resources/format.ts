import { ElMessage } from 'element-plus'

const shanghaiDateFormatter = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

const shanghaiTimeFormatter = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Shanghai',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

export function fmtDateTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (!Number.isFinite(date.getTime())) return value
  return shanghaiDateFormatter.format(date)
}

export function fmtShortTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (!Number.isFinite(date.getTime())) return value
  return shanghaiTimeFormatter.format(date)
}

export function fmtGib(mib: number | null | undefined): string {
  if (mib === null || mib === undefined || Number.isNaN(Number(mib))) return '—'
  return (Number(mib) / 1024).toFixed(1)
}

export function fmtKbps(kbps: number | null | undefined): string {
  if (kbps === null || kbps === undefined || Number.isNaN(Number(kbps))) return '—'
  const num = Number(kbps)
  return num >= 1024 ? `${(num / 1024).toFixed(2)} MB/s` : `${num.toFixed(1)} KB/s`
}

export function fmtUptime(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || Number.isNaN(Number(seconds))) return '—'
  const secs = Math.max(0, Math.floor(Number(seconds)))
  const days = Math.floor(secs / 86400)
  const hours = Math.floor((secs % 86400) / 3600)
  const mins = Math.floor((secs % 3600) / 60)
  const rem = secs % 60
  if (days > 0) return `${days}d ${hours}h`
  if (hours > 0) return `${hours}h ${mins}m`
  if (mins > 0) return `${mins}m ${rem}s`
  return `${rem}s`
}

export function meterTone(percent: number | null | undefined, warnAt = 75): string {
  if (percent === null || percent === undefined) return 'var(--sf-primary)'
  if (percent >= 90) return 'var(--sf-danger)'
  if (percent >= warnAt) return 'var(--sf-warning)'
  return 'var(--sf-success)'
}

export function fmtReading(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—'
  if (Array.isArray(value)) return value.join(' · ') || '—'
  return String(value)
}

export async function copyValue(value: string, label = '已复制到剪贴板'): Promise<void> {
  try {
    await navigator.clipboard.writeText(value)
    ElMessage.success(label)
  } catch {
    ElMessage.warning('当前环境不支持自动复制，请手动选择复制')
  }
}
