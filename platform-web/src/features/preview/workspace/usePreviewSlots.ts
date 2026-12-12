/**
 * Reactive playback slot pool managing leases, WebRTC players, stats sampling, and snapshots.
 */
import { formatWatermarkTimestamp, markFrame } from '../../watermark/tile'
import { watermarkText } from '../../../session/monitor'
import { ApiRequestError } from '../../../lib/http/error'
import { markRaw, onBeforeUnmount, reactive } from 'vue'
import type { PreviewChannel, PreviewLease, PreviewProfile, PreviewStats } from '../api/types'
import { createPreviewPlayer } from '../player/player'
import type { PreviewPlayer } from '../player/player'
import { selectProfile } from '../model'
import type { StreamUsage } from '../model'
import { previewFailure } from '../player/failure'
import type { PreviewFailure } from '../player/failure'
import { layoutCount, MAX_PREVIEW_SLOTS, type PreviewLayout } from './layouts'
import { useSlotAudio } from './model/useSlotAudio'
import { useSlotStartQueue } from './model/useSlotStartQueue'

const capacityErrors = new Set([
  'RATE_LIMITED',
  'PREVIEW_CAPACITY',
  'PREVIEW_CAPACITY_EXCEEDED',
  'TRANSCODE_CAPACITY',
  'TRANSCODE_CAPACITY_EXCEEDED',
  'NODE_NO_CAPACITY',
  'NODE_SOURCE_CAPACITY',
  'NODE_EGRESS_CAPACITY',
  'NODE_INGRESS_CAPACITY',
])

export interface PreviewSlot {
  channel: PreviewChannel | null
  profile: PreviewProfile | null
  usage: StreamUsage
  lease: PreviewLease | null
  player: PreviewPlayer | null
  stats: PreviewStats | null
  state: 'EMPTY' | 'CONNECTING' | 'PLAYING' | 'ERROR'
  error: PreviewFailure | null
  muted: boolean
  audio: 'UNKNOWN' | 'AVAILABLE' | 'BLOCKED'
  savedProfileId?: string
}

export function usePreviewSlots() {
  const slots = reactive<PreviewSlot[]>(
    Array.from({ length: MAX_PREVIEW_SLOTS }, () => ({
      channel: null,
      profile: null,
      usage: 'MAIN',
      lease: null,
      player: null,
      stats: null,
      state: 'EMPTY',
      error: null,
      muted: true,
      audio: 'UNKNOWN',
    })),
  )
  const videoRefs = new Map<number, HTMLVideoElement>()
  const streams = new Map<number, MediaStream>()
  const revisions = new Map<number, number>()
  const frameTimers = new Map<number, ReturnType<typeof setTimeout>>()
  const videoErrors = new Map<number, { video: HTMLVideoElement; listener: () => void }>()
  const recovering = new Map<number, number>()
  const videoFrames = new Map<number, { video: HTMLVideoElement; handle: number }>()
  // A retired viewer only owns its own lease. Capacity recovery may wait on that release.
  const releases = new Map<number, Promise<boolean>>()
  let active = true,
    statsBusy = false
  const current = (index: number, revision: number) => active && revisions.get(index) === revision

  const { startWhenReady, cancelStart } = useSlotStartQueue(current)
  const { muteAll, toggleAudio } = useSlotAudio(slots, videoRefs, streams, revisions, current)

  function fail(index: number, revision: number, cause: unknown, code?: string) {
    if (!current(index, revision)) return
    const slot = slots[index]!
    slot.state = 'ERROR'
    slot.error = previewFailure(cause, {
      code,
      cameraId: slot.channel?.channelId,
      cameraName: slot.channel?.name,
      streamProfileId: slot.profile?.streamProfileId ?? slot.savedProfileId,
      profileName: slot.profile?.label,
      leaseId: slot.lease?.leaseId,
    })
  }

  function bindVideo(video: HTMLVideoElement, stream: MediaStream | null) {
    // Function refs run on each render; reassigning even the same stream resets playback.
    if (video.srcObject !== stream) video.srcObject = stream
  }

  function cancelVideoFrame(index: number) {
    const pending = videoFrames.get(index)
    pending?.video.cancelVideoFrameCallback?.(pending.handle)
    videoFrames.delete(index)
  }

  function observeVideoFrame(index: number) {
    const video = videoRefs.get(index),
      stream = streams.get(index),
      revision = revisions.get(index) || 0
    if (!video || !stream || !video.requestVideoFrameCallback || videoFrames.has(index)) return
    const handle = video.requestVideoFrameCallback(() => {
      videoFrames.delete(index)
      if (
        current(index, revision) &&
        videoRefs.get(index) === video &&
        video.srcObject === stream
      ) {
        firstFrame(index, true)
        if (slots[index]!.state === 'CONNECTING') observeVideoFrame(index)
      }
    })
    videoFrames.set(index, { video, handle })
  }

  function setVideoRef(index: number, value: unknown) {
    const previous = videoErrors.get(index)
    if (previous?.video === value) return
    if (previous) previous.video.removeEventListener('error', previous.listener)
    videoErrors.delete(index)
    cancelVideoFrame(index)
    if (value instanceof HTMLVideoElement) {
      videoRefs.set(index, value)
      bindVideo(value, streams.get(index) || null)
      value.muted = slots[index]!.muted
      observeVideoFrame(index)
      const listener = () => void videoError(index, value)
      value.addEventListener('error', listener)
      videoErrors.set(index, { video: value, listener })
    } else videoRefs.delete(index)
  }

  function stop(index: number, clear = true): number {
    const slot = slots[index]
    if (!slot) return -1
    const revision = (revisions.get(index) || 0) + 1
    cancelVideoFrame(index)
    slot.muted = true
    slot.audio = 'UNKNOWN'
    revisions.set(index, revision)
    cancelStart(index)
    clearTimeout(frameTimers.get(index))
    frameTimers.delete(index)
    const player = slot.player
    // A rejected request with no lease cannot free capacity on close.
    const mayReleaseCapacity = slot.state !== 'ERROR' || !!slot.lease?.leaseId
    slot.stats = null
    streams.delete(index)
    const video = videoRefs.get(index)
    if (video) {
      video.muted = true
      video.srcObject = null
    }
    slot.player = null
    slot.lease = null
    if (player) {
      const released = player.close().then(
        () => mayReleaseCapacity,
        () => false,
      )
      releases.set(index, released)
      void released.then(() => {
        if (releases.get(index) === released) releases.delete(index)
      })
    }
    if (clear) {
      slot.channel = null
      slot.profile = null
      slot.savedProfileId = undefined
      slot.state = 'EMPTY'
      slot.error = null
    }
    return revision
  }

  function armFrameTimeout(index: number, revision: number, player: PreviewPlayer) {
    clearTimeout(frameTimers.get(index))
    if (slots[index]!.state === 'PLAYING') return
    frameTimers.set(
      index,
      setTimeout(() => {
        if (!current(index, revision) || slots[index]!.state === 'PLAYING') return
        fail(index, revision, 'FIRST_FRAME_TIMEOUT')
        void player.close().catch(() => {})
      }, 20000),
    )
  }

  async function videoError(index: number, video: HTMLVideoElement): Promise<void> {
    const slot = slots[index]!,
      player = slot.player,
      revision = revisions.get(index) || 0,
      stream = streams.get(index)
    if (
      !current(index, revision) ||
      !player ||
      !stream ||
      videoRefs.get(index) !== video ||
      video.srcObject !== stream ||
      !video.error ||
      recovering.get(index) === revision
    )
      return
    const errorCode = video.error.code
    recovering.set(index, revision)
    cancelVideoFrame(index)
    slot.muted = true
    video.muted = true
    slot.audio = 'UNKNOWN'
    clearTimeout(frameTimers.get(index))
    streams.delete(index)
    bindVideo(video, null)
    slot.stats = null
    slot.state = 'CONNECTING'
    slot.error = null
    let releaseStart: (() => void) | null = null
    try {
      releaseStart = await startWhenReady(index, revision)
      if (!releaseStart || !current(index, revision)) return
      const lease = await player.recoverVideoError(errorCode)
      if (!current(index, revision)) return
      if (!lease) throw new Error(errorCode === 3 ? 'VIDEO_DECODE_FAILED' : 'VIDEO_PLAYBACK_FAILED')
      slot.lease = lease
      armFrameTimeout(index, revision, player)
    } catch (cause) {
      fail(index, revision, cause)
      void player.close().catch(() => {})
    } finally {
      releaseStart?.()
      if (recovering.get(index) === revision) recovering.delete(index)
    }
  }

  function play(index: number) {
    const revision = stop(index, false)
    return startPlayback(index, revision, releases.get(index))
  }

  async function startPlayback(
    index: number,
    revision: number,
    previousRelease?: Promise<boolean>,
  ): Promise<void> {
    const slot = slots[index]!
    if (!slot.channel || !slot.profile || !current(index, revision)) return
    slot.state = 'CONNECTING'
    slot.error = null
    const releaseStart = await startWhenReady(index, revision)
    if (!releaseStart) return
    if (!current(index, revision)) {
      releaseStart()
      return
    }
    const player = markRaw(
      createPreviewPlayer({
        stream(stream) {
          if (current(index, revision)) {
            streams.set(index, stream)
            const video = videoRefs.get(index)
            if (video) bindVideo(video, stream)
            if (stream.getAudioTracks?.().some((track) => track.readyState !== 'ended')) {
              if (slot.audio !== 'BLOCKED') slot.audio = 'AVAILABLE'
            } else {
              slot.audio = 'UNKNOWN'
              slot.muted = true
              if (video) video.muted = true
            }
            observeVideoFrame(index)
          }
        },
        lease(lease) {
          if (current(index, revision)) slot.lease = lease
        },
        state(state) {
          if (current(index, revision)) {
            slot.state = state
            slot.error = null
          }
        },
        failed(code, cause) {
          if (current(index, revision)) {
            clearTimeout(frameTimers.get(index))
            streams.delete(index)
            cancelVideoFrame(index)
            slot.muted = true
            slot.audio = 'UNKNOWN'
            const video = videoRefs.get(index)
            if (video) {
              video.muted = true
              bindVideo(video, null)
            }
            fail(index, revision, cause ?? code, code)
          }
        },
      }),
    )
    slot.player = player
    try {
      const lease = await player.connect({
        channelId: slot.channel.channelId,
        profileId: slot.profile.streamProfileId,
        usage: slot.usage,
      })
      if (!current(index, revision)) return
      slot.lease = lease
      armFrameTimeout(index, revision, player)
    } catch (cause) {
      if (!current(index, revision)) return
      // At full capacity the retiring viewer may briefly occupy the last place.
      // Retry once, after that specific release, unless the user has moved on.
      if (previousRelease && cause instanceof ApiRequestError && capacityErrors.has(cause.code)) {
        releaseStart()
        const released = await previousRelease
        if (!current(index, revision)) return
        if (released) {
          await startPlayback(index, stop(index, false))
          return
        }
      }
      fail(index, revision, cause)
      void player.close().catch(() => {})
    } finally {
      releaseStart?.()
    }
  }

  function firstFrame(index: number, rendered = false) {
    const slot = slots[index],
      video = videoRefs.get(index),
      stream = streams.get(index)
    if (
      slot.player &&
      video &&
      stream &&
      video.srcObject === stream &&
      video.readyState >= 2 &&
      video.videoWidth > 0 &&
      video.videoHeight > 0 &&
      stream.getVideoTracks?.().some((track) => track.readyState !== 'ended') &&
      (rendered || !video.requestVideoFrameCallback) &&
      slot.state === 'CONNECTING'
    ) {
      clearTimeout(frameTimers.get(index))
      frameTimers.delete(index)
      slot.state = 'PLAYING'
    }
  }

  async function assign(
    index: number,
    channel: PreviewChannel,
    usage: StreamUsage,
    profileId?: string,
  ): Promise<void> {
    const slot = slots[index],
      revision = stop(index)
    if (!current(index, revision)) return
    slot.channel = channel
    slot.usage = usage
    slot.savedProfileId = profileId
    slot.profile = profileId
      ? channel.profiles.find(
          (profile) =>
            profile.streamProfileId === profileId && profile.enabled && profile.configured,
        ) || null
      : selectProfile(channel, usage)
    if (!channel.deviceId) {
      fail(index, revision, 'CAMERA_DISABLED')
      return
    }
    if (!slot.profile) {
      fail(
        index,
        revision,
        profileId ? 'PROFILE_UNAVAILABLE' : usage === 'MAIN' ? 'NO_MAIN_PROFILE' : 'NO_SUB_PROFILE',
      )
      return
    }
    if (profileId && (slot.profile.usage === 'MAIN' || slot.profile.usage === 'SUB'))
      slot.usage = slot.profile.usage
    await startPlayback(index, revision, releases.get(index))
  }

  async function switchProfile(index: number, profileId: string): Promise<void> {
    const slot = slots[index],
      profile = slot.channel?.profiles.find(
        (item) => item.streamProfileId === profileId && item.enabled && item.configured,
      )
    if (!profile || !slot.channel) return
    if (profile.streamProfileId === slot.profile?.streamProfileId && slot.state !== 'ERROR') return
    await assign(index, slot.channel, slot.usage, profileId)
  }

  async function sampleStats(): Promise<void> {
    if (!active || statsBusy) return
    statsBusy = true
    try {
      await Promise.allSettled(
        slots.map(async (slot, index) => {
          const player = slot.player,
            revision = revisions.get(index) || 0
          if (!player) return
          const stats = await player.stats()
          if (current(index, revision)) slot.stats = stats
        }),
      )
    } finally {
      statsBusy = false
    }
  }

  function trim(layout: PreviewLayout) {
    for (let index = layoutCount(layout); index < MAX_PREVIEW_SLOTS; index++) stop(index)
  }

  async function snapshot(index: number): Promise<boolean> {
    const video = videoRefs.get(index),
      stream = streams.get(index),
      revision = revisions.get(index) || 0
    if (!video || !stream || video.readyState < 2 || !video.videoWidth || !current(index, revision))
      return false
    const canvas = document.createElement('canvas')
    canvas.width = video.videoWidth
    canvas.height = video.videoHeight
    const context = canvas.getContext('2d')
    const channel = slots[index]?.channel
    if (!context || !channel) return false
    context.drawImage(video, 0, 0)
    if (watermarkText.value) {
      markFrame(context, watermarkText.value, formatWatermarkTimestamp(new Date(), true))
    }
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'))
    if (
      !blob ||
      !current(index, revision) ||
      videoRefs.get(index) !== video ||
      streams.get(index) !== stream
    )
      return false
    const url = URL.createObjectURL(blob),
      link = document.createElement('a')
    link.download = `${slots[index].channel?.name || 'camera'}-${Date.now()}.png`
    link.href = url
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
    return true
  }

  function clearIdentity() {
    muteAll()
    for (let index = 0; index < slots.length; index++) stop(index)
    releases.clear()
  }

  onBeforeUnmount(() => {
    active = false
    for (const { video, listener } of videoErrors.values())
      video.removeEventListener('error', listener)
    videoErrors.clear()
    muteAll()
    for (let index = 0; index < slots.length; index++) void stop(index)
  })

  return {
    slots,
    setVideoRef,
    assign,
    play,
    stop,
    switchProfile,
    sampleStats,
    snapshot,
    firstFrame,
    trim,
    muteAll,
    toggleAudio,
    clearIdentity,
    slotRevision(index: number) {
      return revisions.get(index) || 0
    },
    unavailable(index: number, channel: PreviewChannel, profileId: string, cause: unknown) {
      const slot = slots[index]!
      if (slot.player) return
      slot.channel = channel
      slot.profile = null
      slot.savedProfileId = profileId
      fail(index, revisions.get(index) || 0, cause)
    },
  }
}
