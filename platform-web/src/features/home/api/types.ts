import { boolean, integer, object, optionalString, string } from '../../../api/parse'

export type HomeSectionStatus = 'READY' | 'UNAVAILABLE' | 'DENIED'

export interface HomeSection<T> {
  authorized: boolean
  status: HomeSectionStatus
  reasonCode: string | null
  data: T | null
}

export interface HomeCameraSummary {
  visibleDevices: number
  controlFailedChannels: number
}

export interface HomePreviewSummary {
  occupiedSessions: number
  maxSessions: number
  availableSessions: number
}

export interface HomeOnlineUsersSummary {
  onlineCount: number
}

export interface HomeSummary {
  checkedAt: string
  platform: {
    status: string
    checkedAt: string
  }
  camera: HomeSection<HomeCameraSummary>
  preview: HomeSection<HomePreviewSummary>
  onlineUsers: HomeSection<HomeOnlineUsersSummary>
}

function parseSection<T>(value: unknown, parseData: (raw: unknown) => T): HomeSection<T> {
  const row = object(value)
  const status = string(row.status)
  if (status !== 'READY' && status !== 'UNAVAILABLE' && status !== 'DENIED') {
    throw new Error('section status')
  }
  const authorized = boolean(row.authorized)
  return {
    authorized,
    status,
    reasonCode: optionalString(row.reasonCode),
    data: status === 'READY' && row.data != null ? parseData(row.data) : null,
  }
}

export function parseHomeSummary(value: unknown): HomeSummary {
  const row = object(value)
  const platformRow = object(row.platform)
  return {
    checkedAt: string(row.checkedAt),
    platform: {
      status: string(platformRow.status),
      checkedAt: string(platformRow.checkedAt),
    },
    camera: parseSection(row.camera, (raw) => {
      const data = object(raw)
      return {
        visibleDevices: integer(data.visibleDevices),
        controlFailedChannels: integer(data.controlFailedChannels),
      }
    }),
    preview: parseSection(row.preview, (raw) => {
      const data = object(raw)
      return {
        occupiedSessions: integer(data.occupiedSessions),
        maxSessions: integer(data.maxSessions),
        availableSessions: integer(data.availableSessions),
      }
    }),
    onlineUsers: parseSection(row.onlineUsers, (raw) => {
      const data = object(raw)
      return {
        onlineCount: integer(data.onlineCount),
      }
    }),
  }
}
