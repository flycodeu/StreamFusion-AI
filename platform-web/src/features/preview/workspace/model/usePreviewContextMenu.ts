/**
 * Context-menu positioning, focus restoration, and Escape dismissal for preview tiles.
 */
import { computed, nextTick, ref, type Ref } from 'vue'
import type { PreviewChannel } from '../../api/types'
import type { PreviewSlot } from '../usePreviewSlots'

export function usePreviewContextMenu(
  slots: PreviewSlot[],
  channels: Ref<PreviewChannel[]>,
  activeSlot: Ref<number>,
  catalogOpen: Ref<boolean>,
  maximizedSlot: Ref<number | null>,
  loadDeviceChannels: (deviceId: string) => Promise<void>,
) {
  const context = ref<{ x: number; y: number; slot: number } | null>(null)
  let menuTrigger: globalThis.HTMLElement | null = null
  let menuTile: globalThis.HTMLElement | null = null

  const contextSlot = computed(() => (context.value ? slots[context.value.slot] : null))
  const contextChannels = computed(() =>
    channels.value.filter(
      (channel) =>
        channel.deviceId !== null && channel.deviceId === contextSlot.value?.channel?.deviceId,
    ),
  )
  const contextProfiles = computed(
    () =>
      contextSlot.value?.channel?.profiles.filter(
        (profile) => profile.enabled && profile.configured,
      ) || [],
  )

  function rememberFocus(target: globalThis.EventTarget | null) {
    menuTrigger = target instanceof globalThis.HTMLElement ? target : null
    menuTile = menuTrigger?.closest<globalThis.HTMLElement>('.preview-tile') ?? null
  }

  function restoreFocus() {
    void nextTick(() => (menuTrigger?.isConnected ? menuTrigger : menuTile)?.focus())
  }

  function closeContext(restore = true) {
    context.value = null
    if (restore) restoreFocus()
  }

  function openContext(event: globalThis.MouseEvent, index: number) {
    event.preventDefault()
    const channel = slots[index].channel
    if (!channel) return
    if (channel.deviceId) void loadDeviceChannels(channel.deviceId)
    rememberFocus(event.currentTarget)
    activeSlot.value = index
    context.value = {
      x: Math.max(8, Math.min(event.clientX, globalThis.innerWidth - 232)),
      y: Math.max(8, Math.min(event.clientY, globalThis.innerHeight - 375)),
      slot: index,
    }
  }

  function openMore(event: globalThis.MouseEvent | globalThis.KeyboardEvent, index: number) {
    const channel = slots[index].channel
    if (!channel) return
    if (channel.deviceId) void loadDeviceChannels(channel.deviceId)
    rememberFocus(event.currentTarget)
    if (!menuTrigger) return
    const box = menuTrigger.getBoundingClientRect()
    activeSlot.value = index
    context.value = { x: box.right - 224, y: box.bottom + 6, slot: index }
  }

  function dismissContext(event: globalThis.KeyboardEvent) {
    if (event.key === 'Escape') {
      if (context.value) closeContext()
      catalogOpen.value = false
      maximizedSlot.value = null
    }
  }

  return {
    context,
    contextSlot,
    contextChannels,
    contextProfiles,
    rememberFocus,
    restoreFocus,
    openContext,
    openMore,
    closeContext,
    dismissContext,
  }
}
