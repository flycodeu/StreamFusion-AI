export const isTraceId = (value: unknown): value is string =>
  typeof value === 'string' && /^[a-f0-9]{32}$/.test(value)

export function normalizedTraceId(value: string): string | null {
  const normalized = value.trim().toLowerCase()
  return isTraceId(normalized) ? normalized : null
}
