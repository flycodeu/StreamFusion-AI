import type { PreviewChannel, PreviewProfile } from './api/types'
export { usageLabels } from '../camera/model/streamLabels'

export type StreamUsage = 'MAIN' | 'SUB'
export type PreviewMenuAction = 'snapshot' | 'maximize' | 'reconnect' | 'close' | 'diagnostics'
export function selectProfile(channel: PreviewChannel, usage: StreamUsage): PreviewProfile | null {
  return (
    channel.profiles.find(
      (profile) => profile.enabled && profile.configured && profile.usage === usage,
    ) ??
    // A manually registered RTSP stream has no MAIN/SUB classification. It remains playable
    // from the default device view without silently substituting a known main for a missing sub.
    channel.profiles.find(
      (profile) => profile.enabled && profile.configured && profile.usage === 'UNKNOWN',
    ) ??
    null
  )
}
export function defaultPlaybackProfile(channel: PreviewChannel): PreviewProfile | undefined {
  const available = channel.profiles.filter((profile) => profile.enabled && profile.configured)
  return (
    available.find((profile) => profile.streamProfileId === channel.defaultPreviewProfileId) ??
    available.find((profile) => profile.usage === 'MAIN') ??
    available[0]
  )
}
