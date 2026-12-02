/**
 * Single-active-channel audio controller with browser autoplay-policy fallback to muted playback.
 */
import type { PreviewSlot } from '../usePreviewSlots'

export function useSlotAudio(
  slots: PreviewSlot[],
  videoRefs: Map<number, HTMLVideoElement>,
  streams: Map<number, MediaStream>,
  revisions: Map<number, number>,
  current: (index: number, revision: number) => boolean,
) {
  let soundSequence = 0

  function muteAll() {
    soundSequence++
    for (let index = 0; index < slots.length; index++) {
      slots[index]!.muted = true
      const video = videoRefs.get(index)
      if (video) video.muted = true
    }
  }

  async function toggleAudio(index: number): Promise<void> {
    const slot = slots[index],
      video = videoRefs.get(index)
    if (!slot || !video || slot.state !== 'PLAYING') return
    if (!slot.muted) {
      muteAll()
      return
    }
    if (
      !streams
        .get(index)
        ?.getAudioTracks?.()
        .some((track) => track.readyState !== 'ended')
    )
      return
    muteAll()
    const sequence = soundSequence,
      revision = revisions.get(index) || 0
    slot.muted = false
    video.muted = false
    try {
      await video.play()
      if (sequence === soundSequence && current(index, revision)) slot.audio = 'AVAILABLE'
    } catch {
      if (!current(index, revision)) return
      if (sequence === soundSequence) {
        slot.muted = true
        video.muted = true
        slot.audio = 'BLOCKED'
      }
      // Some browsers pause a playing element when unmuting is denied. Resume only
      // this still-current, now-muted video; an audio policy error must not kill it.
      if (slot.muted && slot.state === 'PLAYING' && videoRefs.get(index) === video)
        void video.play().catch(() => {})
    }
  }

  return { muteAll, toggleAudio }
}
