import { ref, type Ref } from 'vue'

const STORAGE_KEY = 'sf.storage.directoryWidth'
const MIN_WIDTH = 180
const MAX_WIDTH = 560

/** Manages draggable + keyboard-accessible folder-tree sidebar width with localStorage persistence. */
export function useDirectoryResizer(
  libraryLayout: Ref<InstanceType<typeof globalThis.HTMLElement> | undefined>,
) {
  const directoryWidth = ref(280)

  try {
    const saved = Number(globalThis.localStorage.getItem(STORAGE_KEY))
    if (saved >= MIN_WIDTH && saved <= MAX_WIDTH) directoryWidth.value = saved
  } catch {
    /* Browser storage can be disabled. */
  }

  let resizePointer: number | null = null

  function resizeWidth(value: number) {
    const max = Math.max(
      MIN_WIDTH,
      Math.min(MAX_WIDTH, (libraryLayout.value?.clientWidth ?? 900) - 320),
    )
    directoryWidth.value = Math.round(Math.min(max, Math.max(MIN_WIDTH, value)))
    try {
      globalThis.localStorage.setItem(STORAGE_KEY, String(directoryWidth.value))
    } catch {
      /* Width remains usable for this visit. */
    }
  }

  function resizeStart(event: InstanceType<typeof globalThis.PointerEvent>) {
    if (event.button !== 0) return
    resizePointer = event.pointerId
    ;(event.currentTarget as InstanceType<typeof globalThis.HTMLElement>).setPointerCapture(
      event.pointerId,
    )
  }

  function resizeMove(event: InstanceType<typeof globalThis.PointerEvent>) {
    if (resizePointer !== event.pointerId || !libraryLayout.value) return
    resizeWidth(event.clientX - libraryLayout.value.getBoundingClientRect().left)
  }

  function resizeEnd() {
    resizePointer = null
  }

  function resizeKey(event: InstanceType<typeof globalThis.KeyboardEvent>) {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
    event.preventDefault()
    resizeWidth(
      event.key === 'Home'
        ? MIN_WIDTH
        : event.key === 'End'
          ? MAX_WIDTH
          : directoryWidth.value + (event.key === 'ArrowLeft' ? -20 : 20),
    )
  }

  return {
    directoryWidth,
    resizeStart,
    resizeMove,
    resizeEnd,
    resizeKey,
  }
}
