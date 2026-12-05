<script setup lang="ts">
/* global document, Element, HTMLElement, MutationObserver */
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { formatWatermarkTimestamp, watermarkTileAsset } from './tile'

const props = defineProps<{ text: string }>()

const target = shallowRef<Element | string>('body')
const overlayRef = shallowRef<HTMLElement | null>(null)
const timestamp = ref(formatWatermarkTimestamp())
const guardVersion = ref(0)

let minuteTimer: ReturnType<typeof globalThis.setInterval> | undefined
let observer: MutationObserver | undefined
let resetting = false

function syncTarget() {
  const fs = document.fullscreenElement
  // Native <video>/<img>/<iframe> elements cannot render teleported children in fullscreen.
  const canHostChildren =
    fs != null && !['VIDEO', 'IMG', 'IFRAME', 'CANVAS'].includes(fs.tagName.toUpperCase())
  target.value = canHostChildren ? fs : 'body'
}

const tileStyle = computed(() => {
  if (!props.text) return null
  const { canvas, width, height } = watermarkTileAsset(props.text, timestamp.value)
  return {
    backgroundImage: `url("${canvas.toDataURL()}")`,
    backgroundSize: `${width}px ${height}px`,
  }
})

function attachObserver() {
  observer?.disconnect()
  observer = undefined
  if (typeof MutationObserver === 'undefined' || !tileStyle.value) return
  const el = overlayRef.value
  const host = el?.parentElement
  if (!el || !host) return

  observer = new MutationObserver((records) => {
    if (resetting || !tileStyle.value) return
    const tampered = records.some(
      (record) =>
        (record.type === 'childList' && Array.from(record.removedNodes).includes(el)) ||
        (record.type === 'attributes' && record.target === el),
    )
    if (tampered) {
      resetting = true
      guardVersion.value += 1
      void nextTick(() => {
        resetting = false
        attachObserver()
      })
    }
  })

  observer.observe(host, { childList: true })
  observer.observe(el, { attributes: true, attributeFilter: ['style', 'class', 'hidden'] })
}

watch(
  [tileStyle, target, overlayRef],
  () => {
    void nextTick(attachObserver)
  },
  { flush: 'post' },
)

onMounted(() => {
  syncTarget()
  document.addEventListener('fullscreenchange', syncTarget)
  minuteTimer = globalThis.setInterval(() => {
    timestamp.value = formatWatermarkTimestamp()
  }, 60_000)
  void nextTick(attachObserver)
})

onUnmounted(() => {
  document.removeEventListener('fullscreenchange', syncTarget)
  globalThis.clearInterval(minuteTimer)
  observer?.disconnect()
})
</script>

<template>
  <Teleport :to="target">
    <div
      v-if="tileStyle"
      :key="guardVersion"
      ref="overlayRef"
      class="sf-watermark"
      aria-hidden="true"
      :style="tileStyle"
    />
  </Teleport>
</template>

<style scoped>
.sf-watermark {
  pointer-events: none;
  user-select: none;
  position: fixed;
  inset: 0;
  z-index: 2147483647;
  background-repeat: repeat;
}
</style>
