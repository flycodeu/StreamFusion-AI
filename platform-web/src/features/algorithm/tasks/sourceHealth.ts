import type { TagTone, Task } from './model'

const reasons: Record<string, string> = {
  SOURCE_OPEN_FAILED: '无法连接视频源',
  SOURCE_NO_PACKET: '未收到视频数据',
  SOURCE_NO_FRAME: '未取得有效画面',
  SOURCE_DECODE_FAILED: '视频解码失败',
  SOURCE_DISCONNECTED: '视频连接中断',
}

// The platform serializes local timestamps in Asia/Shanghai.
export function sourceTime(stamp?: string | null): string | null {
  if (!stamp) return null
  return /(?:Z|[+-]\d{2}:\d{2})$/i.test(stamp) ? stamp : stamp + '+08:00'
}

function elapsed(start: string | null, end: string | null): string {
  const from = sourceTime(start)
  const to = sourceTime(end)
  if (!from) return ''
  const ms = (to ? Date.parse(to) : Date.now()) - Date.parse(from)
  if (!Number.isFinite(ms) || ms < 0) return ''
  const seconds = Math.floor(ms / 1000)
  if (seconds === 0) return '不足 1 秒'
  if (seconds < 60) return `${seconds} 秒`
  return `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒`
}

interface SourceDisplay {
  label: string
  tone: TagTone
  duration?: string
  reason?: string
  fault?: boolean
}

export function sourceDisplay(task: Task): SourceDisplay | undefined {
  const health = task.sourceHealth
  if (
    task.desiredState !== 'RUNNING' ||
    (task.actualState !== 'RUNNING' && !(task.actualState === 'STARTING' && health))
  )
    return
  switch (health?.sourceState) {
    case 'HEALTHY': {
      const last = sourceTime(health.lastObservedAt)
      const restored = sourceTime(health.recoveredAt)
      const waiting = !last || (restored && Date.parse(last) < Date.parse(restored))
      return {
        label: waiting ? (restored ? '画面已恢复，等待检测' : '画面正常，等待检测') : '画面正常',
        tone: waiting ? 'info' : 'success',
        duration: restored ? elapsed(health.interruptedAt, restored) : '',
      }
    }
    case 'FAILED':
    case 'RECONNECTING': {
      const failed = health.sourceState === 'FAILED'
      return {
        label: failed ? '视频源异常' : '视频断流 · 重连中',
        tone: failed ? 'danger' : 'warning',
        fault: true,
        duration: elapsed(health.interruptedAt ?? health.changedAt, null),
        reason: health.reasonCode ? reasons[health.reasonCode] : undefined,
      }
    }
    case 'CONNECTING':
      return { label: '视频源连接中', tone: 'info' }
    default:
      return { label: '视频源状态未知', tone: 'info' }
  }
}
