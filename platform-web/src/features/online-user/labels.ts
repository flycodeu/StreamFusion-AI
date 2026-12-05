export const regionTypeLabels: Record<string, string> = {
  LOOPBACK: '本机回环',
  PRIVATE: '内网地址',
  LINK_LOCAL: '链路本地',
  LOCAL_NETWORK: '局域网络',
  PUBLIC: '公网地址',
  UNKNOWN: '未知来源',
}

export function formatSessionDuration(seconds: number): string {
  const safe = Math.max(0, Math.floor(seconds))
  if (safe < 60) return `${safe}秒`
  const minutes = Math.floor(safe / 60)
  const remainSeconds = safe % 60
  if (minutes < 60) return remainSeconds > 0 ? `${minutes}分${remainSeconds}秒` : `${minutes}分`
  const hours = Math.floor(minutes / 60)
  const remainMinutes = minutes % 60
  if (hours < 24) return remainMinutes > 0 ? `${hours}小时${remainMinutes}分` : `${hours}小时`
  const days = Math.floor(hours / 24)
  const remainHours = hours % 24
  return remainHours > 0 ? `${days}天${remainHours}小时` : `${days}天`
}
