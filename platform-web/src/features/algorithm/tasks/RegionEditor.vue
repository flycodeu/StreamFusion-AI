<script setup lang="ts">
/* global HTMLVideoElement, HTMLElement, SVGSVGElement, ResizeObserver, PointerEvent, KeyboardEvent, window */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ElButton,
  ElCheckbox,
  ElIcon,
  ElOption,
  ElPopconfirm,
  ElSelect,
  ElTooltip,
} from 'element-plus'
import {
  Check,
  Close,
  Delete,
  Pointer,
  Refresh,
  RefreshLeft,
  Switch,
  VideoCamera,
  VideoPause,
  VideoPlay,
} from '@element-plus/icons-vue'
import { previewReason } from '../../../lib/media/previewReason'
import { createPreviewPlayer, type PreviewPlayer } from '../../preview/player/player'
import {
  clampPoint,
  contentRect,
  isAxisAlignedRectangle,
  moveVertex,
  polygonCentroid,
  polygonValid,
  rectanglePoints,
  regionShapeLabel,
  regionTypeLabel,
  resizeRectangle,
  translatePolygon,
  type Frame,
  type Point,
  type Region,
} from './model'

export interface ScopeOption {
  value: string
  label: string
}

const props = defineProps<{
  cameraId: string
  profileId: string | null
  regions: Region[]
  referenceRegions?: Region[]
  scope: string
  scopeOptions?: ScopeOption[]
  emptyHint?: string
  canPickSource?: boolean
  highlight?: boolean
}>()

const emit = defineEmits<{
  update: [regions: Region[], frame?: Frame]
  'update:scope': [value: string]
  clear: []
  pickSource: []
}>()

type DrawTool = 'SELECT' | 'RECT' | 'POLYGON'
type EditSession =
  | { kind: 'rect-draw'; start: Point }
  | { kind: 'vertex'; regionIndex: number; vertexIndex: number; isRect: boolean; orig: Point[] }
  | { kind: 'move'; regionIndex: number; start: Point; orig: Point[] }

const video = ref<HTMLVideoElement>()
const stage = ref<HTMLElement>()
const overlay = ref<SVGSVGElement>()

const pixels = ref({ w: 0, h: 0 })
const box = ref({ w: 0, h: 0 })
const paused = ref(false)
const streamState = ref<'idle' | 'connecting' | 'playing' | 'error'>('idle')
const streamError = ref('')
const drawError = ref('')

const tool = ref<DrawTool>('RECT')
const kind = ref<Region['type']>('INCLUDE')
const showReference = ref(true)
const selectedIndex = ref<number | null>(null)
const draftPoints = ref<Point[]>([])
const hoverPoint = ref<Point | null>(null)
const liveEdit = ref<{ index: number; points: Point[] } | null>(null)

let observer: ResizeObserver | undefined
let player: PreviewPlayer | undefined
let session: EditSession | null = null

const rect = computed(() =>
  pixels.value.w && box.value.w && box.value.h
    ? contentRect(box.value.w, box.value.h, pixels.value.w, pixels.value.h)
    : null,
)

const overlayStyle = computed(() =>
  rect.value
    ? {
        left: `${rect.value.left}px`,
        top: `${rect.value.top}px`,
        width: `${rect.value.width}px`,
        height: `${rect.value.height}px`,
      }
    : {},
)

const canDraw = computed(() => Boolean(rect.value && props.cameraId && props.profileId))

const showScopeSelect = computed(() => (props.scopeOptions?.length ?? 0) > 1)
const activeScopeLabel = computed(
  () => props.scopeOptions?.find((o) => o.value === props.scope)?.label || '共用区域',
)

const isNearFirstVertex = computed(() => {
  if (tool.value !== 'POLYGON' || draftPoints.value.length < 3 || !hoverPoint.value || !rect.value)
    return false
  const first = draftPoints.value[0]
  const dx = (hoverPoint.value.x - first.x) * rect.value.width
  const dy = (hoverPoint.value.y - first.y) * rect.value.height
  return Math.hypot(dx, dy) <= 14
})

const statusHint = computed(() => {
  if (!props.cameraId) return ''
  if (tool.value === 'POLYGON' && draftPoints.value.length > 0) {
    return draftPoints.value.length < 3
      ? `已标 ${draftPoints.value.length} 点（至少 3 点，右键退一步）`
      : '点击起点、双击或点「完成」闭合，右键退一步'
  }
  if (!props.regions.length && props.emptyHint) return props.emptyHint
  if (tool.value === 'SELECT') return '点击选中区域，拖拽顶点微调或拖动平移'
  if (tool.value === 'POLYGON') return '单击落点绘制多边形，右键退一步'
  return '按住左键拖拽画矩形，点击标签可选中微调'
})

function currentFrame(): Frame | undefined {
  if (!props.cameraId || !props.profileId || !pixels.value.w || !pixels.value.h) return undefined
  return {
    cameraId: props.cameraId,
    streamProfileId: props.profileId,
    width: pixels.value.w,
    height: pixels.value.h,
  }
}

function toPx(p: Point): { x: number; y: number } {
  const w = rect.value?.width ?? 1
  const h = rect.value?.height ?? 1
  return { x: p.x * w, y: p.y * h }
}

function toSvgPoints(points: Point[]): string {
  return points
    .map((p) => {
      const px = toPx(p)
      return `${px.x.toFixed(1)},${px.y.toFixed(1)}`
    })
    .join(' ')
}

function displayPoints(index: number, fallback: Point[]): Point[] {
  return liveEdit.value?.index === index ? liveEdit.value.points : fallback
}

function badgePosition(points: Point[]): { x: number; y: number } {
  const c = polygonCentroid(points)
  const px = toPx(c)
  const w = rect.value?.width ?? 1
  const h = rect.value?.height ?? 1
  return {
    x: Math.min(Math.max(px.x, 44), Math.max(44, w - 44)),
    y: Math.min(Math.max(px.y, 18), Math.max(18, h - 14)),
  }
}

function pointerToNorm(e: PointerEvent): Point {
  const bounds = overlay.value!.getBoundingClientRect()
  return clampPoint({
    x: (e.clientX - bounds.left) / bounds.width,
    y: (e.clientY - bounds.top) / bounds.height,
  })
}

function resetDraft() {
  session = null
  draftPoints.value = []
  hoverPoint.value = null
  liveEdit.value = null
}

function selectTool(next: DrawTool) {
  tool.value = next
  draftPoints.value = []
  hoverPoint.value = null
  drawError.value = ''
}

function undoDraftPoint() {
  if (draftPoints.value.length) {
    draftPoints.value = draftPoints.value.slice(0, -1)
    drawError.value = ''
  }
}

function commitNewRegion(points: Point[]) {
  if (!polygonValid(points)) {
    drawError.value = '区域需 3～16 个顶点且边界不能交叉'
    return false
  }
  if (props.regions.length >= 16) {
    drawError.value = '最多绘制 16 个区域'
    return false
  }
  const frame = currentFrame()
  if (!frame) return false
  const nextRegions: Region[] = [...props.regions, { type: kind.value, points: points.slice() }]
  emit('update', nextRegions, frame)
  selectedIndex.value = nextRegions.length - 1
  resetDraft()
  drawError.value = ''
  return true
}

function finishPolygon() {
  commitNewRegion(draftPoints.value)
}

function onStagePointerDown(e: PointerEvent) {
  if (e.button !== 0 || !canDraw.value) return
  drawError.value = ''
  const pt = pointerToNorm(e)

  if (tool.value === 'SELECT') {
    selectedIndex.value = null
    return
  }

  if (tool.value === 'POLYGON') {
    if (draftPoints.value.length >= 3 && isNearFirstVertex.value) {
      finishPolygon()
      return
    }
    if (draftPoints.value.length >= 16) {
      drawError.value = '单个多边形最多 16 个顶点'
      return
    }
    const prev = draftPoints.value[draftPoints.value.length - 1]
    if (prev && rect.value) {
      const dist = Math.hypot(
        (pt.x - prev.x) * rect.value.width,
        (pt.y - prev.y) * rect.value.height,
      )
      if (dist < 4) return
    }
    draftPoints.value = [...draftPoints.value, pt]
    return
  }

  selectedIndex.value = null
  session = { kind: 'rect-draw', start: pt }
  overlay.value?.setPointerCapture(e.pointerId)
  draftPoints.value = rectanglePoints(pt, pt)
}

function onPolygonPointerDown(index: number, e: PointerEvent, forceSelect = false) {
  if (e.button !== 0 || !canDraw.value) return
  if (tool.value === 'POLYGON' && draftPoints.value.length > 0) return
  if (!forceSelect && tool.value !== 'SELECT' && selectedIndex.value !== index) return
  e.stopPropagation()
  drawError.value = ''
  selectedIndex.value = index
  const pt = pointerToNorm(e)
  const orig = props.regions[index].points.map((p) => ({ ...p }))
  session = { kind: 'move', regionIndex: index, start: pt, orig }
  overlay.value?.setPointerCapture(e.pointerId)
}

function onHandlePointerDown(regionIndex: number, vertexIndex: number, e: PointerEvent) {
  if (e.button !== 0 || !canDraw.value) return
  e.stopPropagation()
  drawError.value = ''
  selectedIndex.value = regionIndex
  const orig = props.regions[regionIndex].points.map((p) => ({ ...p }))
  session = {
    kind: 'vertex',
    regionIndex,
    vertexIndex,
    isRect: isAxisAlignedRectangle(orig),
    orig,
  }
  overlay.value?.setPointerCapture(e.pointerId)
}

function onStagePointerMove(e: PointerEvent) {
  if (!canDraw.value) return
  const pt = pointerToNorm(e)
  hoverPoint.value = pt

  if (!session) return
  if (session.kind === 'rect-draw') {
    draftPoints.value = rectanglePoints(session.start, pt)
    return
  }
  if (session.kind === 'vertex') {
    const updated = session.isRect
      ? resizeRectangle(session.orig, session.vertexIndex, pt)
      : moveVertex(session.orig, session.vertexIndex, pt)
    liveEdit.value = { index: session.regionIndex, points: updated }
    return
  }
  if (session.kind === 'move') {
    const dx = pt.x - session.start.x
    const dy = pt.y - session.start.y
    liveEdit.value = {
      index: session.regionIndex,
      points: translatePolygon(session.orig, dx, dy),
    }
  }
}

function onStagePointerUp(e: PointerEvent) {
  if (!session) return
  const active = session
  session = null
  if (overlay.value?.hasPointerCapture(e.pointerId)) {
    overlay.value.releasePointerCapture(e.pointerId)
  }

  if (active.kind === 'rect-draw') {
    const finalPoints = rectanglePoints(active.start, pointerToNorm(e))
    const widthSpan = Math.abs(finalPoints[1].x - finalPoints[0].x)
    const heightSpan = Math.abs(finalPoints[2].y - finalPoints[0].y)
    if (widthSpan < 0.01 || heightSpan < 0.01) {
      resetDraft()
      return
    }
    commitNewRegion(finalPoints)
    return
  }

  if (liveEdit.value) {
    const edited = liveEdit.value
    liveEdit.value = null
    if (!polygonValid(edited.points)) {
      drawError.value = '边界不能交叉，已恢复原位置'
      return
    }
    const next = props.regions.map((r, i) =>
      i === edited.index ? { ...r, points: edited.points } : r,
    )
    emit('update', next, currentFrame())
  }
}

function onStageDoubleClick() {
  if (tool.value === 'POLYGON' && draftPoints.value.length >= 3) {
    finishPolygon()
  }
}

function onStageContextMenu() {
  if (tool.value === 'POLYGON' && draftPoints.value.length > 0) {
    undoDraftPoint()
  }
}

function onKeyDown(e: KeyboardEvent) {
  if (tool.value === 'POLYGON' && draftPoints.value.length > 0) {
    if (e.key === 'Escape') {
      resetDraft()
      drawError.value = ''
    } else if (e.key === 'Backspace') {
      undoDraftPoint()
    } else if (e.key === 'Enter' && draftPoints.value.length >= 3) {
      finishPolygon()
    }
  }
}

function toggleRegionType(index: number) {
  const next = props.regions.map((r, i) =>
    i === index
      ? { ...r, type: r.type === 'INCLUDE' ? ('EXCLUDE' as const) : ('INCLUDE' as const) }
      : r,
  )
  emit('update', next, currentFrame())
  selectedIndex.value = index
}

function removeRegion(index: number) {
  const next = props.regions.filter((_, i) => i !== index)
  if (selectedIndex.value === index) selectedIndex.value = null
  else if (selectedIndex.value !== null && selectedIndex.value > index) selectedIndex.value -= 1
  if (!next.length) {
    emit('clear')
  } else {
    emit('update', next, currentFrame())
  }
}

function clearAll() {
  resetDraft()
  selectedIndex.value = null
  drawError.value = ''
  emit('clear')
}

function updateDimensions() {
  const w = video.value?.videoWidth ?? 0
  const h = video.value?.videoHeight ?? 0
  pixels.value = { w, h }
  if (w > 0 && h > 0) {
    streamState.value = 'playing'
    streamError.value = ''
  }
}

async function play() {
  const old = player
  player = undefined
  void old?.close().catch(() => {})
  resetDraft()
  streamError.value = ''
  drawError.value = ''
  paused.value = false
  pixels.value = { w: 0, h: 0 }
  if (video.value) video.value.srcObject = null
  if (!props.cameraId || !props.profileId) {
    streamState.value = 'idle'
    return
  }
  streamState.value = 'connecting'
  const current = createPreviewPlayer({
    state: () => {},
    stream: (stream) => {
      if (current === player && video.value) {
        video.value.srcObject = stream
        void video.value.play().catch(() => {})
      }
    },
    failed: (code) => {
      if (current === player) {
        streamState.value = 'error'
        streamError.value = previewReason(code)
        pixels.value = { w: 0, h: 0 }
      }
    },
  })
  player = current
  try {
    await current.connect({ channelId: props.cameraId, profileId: props.profileId })
  } catch (e) {
    if (current === player) {
      streamState.value = 'error'
      streamError.value = e instanceof Error ? e.message : '无法连接视频流'
      pixels.value = { w: 0, h: 0 }
    }
  }
}

async function toggleFreeze() {
  if (!video.value) return
  if (paused.value) await video.value.play()
  else video.value.pause()
  paused.value = !paused.value
}

async function recoverVideo() {
  const current = player
  const code = video.value?.error?.code
  if (!current || !code) return
  try {
    if (!(await current.recoverVideoError(code)) && current === player) {
      streamState.value = 'error'
      streamError.value = '浏览器无法解码当前码流，请切换其他码流'
    }
  } catch (e) {
    if (current === player) {
      streamState.value = 'error'
      streamError.value = e instanceof Error ? e.message : '视频解码异常'
    }
  }
}

watch(
  () => props.scope,
  () => {
    resetDraft()
    selectedIndex.value = null
    drawError.value = ''
  },
)

watch(
  () => props.regions.length,
  (len) => {
    if (selectedIndex.value !== null && selectedIndex.value >= len) {
      selectedIndex.value = len ? len - 1 : null
    }
  },
)

watch([() => props.cameraId, () => props.profileId], play, { flush: 'post' })

onMounted(() => {
  observer = new ResizeObserver((entries) => {
    const r = entries[0].contentRect
    box.value = { w: r.width, h: r.height }
  })
  if (stage.value) observer.observe(stage.value)
  window.addEventListener('keydown', onKeyDown)
  void play()
})

onBeforeUnmount(() => {
  const old = player
  player = undefined
  observer?.disconnect()
  window.removeEventListener('keydown', onKeyDown)
  void old?.close().catch(() => {})
})
</script>

<template>
  <section class="roi-studio">
    <div class="roi-toolbar">
      <div class="roi-toolbar__left">
        <ElSelect
          v-if="showScopeSelect"
          :model-value="scope"
          size="small"
          class="scope-select"
          :class="{ 'is-custom': Boolean(scope) }"
          aria-label="绘制对象"
          @update:model-value="emit('update:scope', $event)"
        >
          <ElOption
            v-for="opt in scopeOptions"
            :key="opt.value"
            :value="opt.value"
            :label="opt.label"
          />
        </ElSelect>
        <span
          v-else
          class="scope-pill"
          :class="{ 'is-custom': Boolean(scope) }"
          title="当前画布绘制范围"
        >
          <span class="scope-pill__dot" />
          <span>{{ activeScopeLabel }}</span>
        </span>

        <div class="roi-toolbar__group" role="group" aria-label="绘制工具">
          <button
            type="button"
            class="tool-btn"
            :class="{ 'is-active': tool === 'SELECT' }"
            @click="selectTool('SELECT')"
          >
            <ElIcon><Pointer /></ElIcon>
            <span>选择</span>
          </button>
          <button
            type="button"
            class="tool-btn"
            :class="{ 'is-active': tool === 'RECT' }"
            @click="selectTool('RECT')"
          >
            <span class="shape-glyph shape-glyph--rect" aria-hidden="true" />
            <span>矩形</span>
          </button>
          <button
            type="button"
            class="tool-btn"
            :class="{ 'is-active': tool === 'POLYGON' }"
            @click="selectTool('POLYGON')"
          >
            <span class="shape-glyph shape-glyph--poly" aria-hidden="true" />
            <span>多边形</span>
          </button>
        </div>

        <div class="roi-toolbar__group" role="group" aria-label="区域类型">
          <button
            type="button"
            class="kind-btn kind-btn--include"
            :class="{ 'is-active': kind === 'INCLUDE' }"
            @click="kind = 'INCLUDE'"
          >
            <span class="kind-dot kind-dot--include" />
            <span>检测区</span>
          </button>
          <button
            type="button"
            class="kind-btn kind-btn--exclude"
            :class="{ 'is-active': kind === 'EXCLUDE' }"
            @click="kind = 'EXCLUDE'"
          >
            <span class="kind-dot kind-dot--exclude" />
            <span>屏蔽区</span>
          </button>
        </div>
      </div>

      <div class="roi-toolbar__actions">
        <template v-if="tool === 'POLYGON' && draftPoints.length">
          <ElButton
            type="success"
            size="small"
            :icon="Check"
            :disabled="draftPoints.length < 3"
            @click="finishPolygon"
          >
            完成
          </ElButton>
          <ElButton size="small" :icon="RefreshLeft" @click="undoDraftPoint">撤销</ElButton>
          <ElButton size="small" :icon="Close" @click="resetDraft">取消</ElButton>
        </template>

        <template v-else>
          <ElCheckbox
            v-if="scope && referenceRegions?.length"
            v-model="showReference"
            size="small"
            class="ref-toggle"
          >
            参考共用区
          </ElCheckbox>
          <ElPopconfirm
            title="清空当前已画区域？"
            confirm-button-text="清空"
            cancel-button-text="取消"
            @confirm="clearAll"
          >
            <template #reference>
              <ElButton size="small" :disabled="!regions.length" :icon="Delete">清空</ElButton>
            </template>
          </ElPopconfirm>
        </template>
      </div>
    </div>

    <div
      ref="stage"
      class="roi-stage"
      :class="{ 'is-custom-scope': Boolean(scope), 'is-highlighted': highlight }"
    >
      <video
        ref="video"
        autoplay
        muted
        playsinline
        @resize="updateDimensions"
        @loadedmetadata="updateDimensions"
        @error="recoverVideo"
      />

      <!-- Top-right floating stream HUD -->
      <div v-if="cameraId" class="stage-hud">
        <span class="stage-hud__status">
          <span
            class="stage-hud__dot"
            :class="{
              'is-live': streamState === 'playing' && !paused,
              'is-paused': paused,
              'is-error': streamState === 'error',
            }"
          />
          <template v-if="streamState === 'playing'">
            {{ paused ? '已定格' : '实时' }} · {{ pixels.w }}×{{ pixels.h }}
          </template>
          <template v-else-if="streamState === 'connecting'">连接中…</template>
          <template v-else-if="streamState === 'error'">连接失败</template>
          <template v-else>未选码流</template>
        </span>

        <div class="stage-hud__buttons">
          <button type="button" class="hud-btn" :disabled="!rect" @click="toggleFreeze">
            <ElIcon>
              <VideoPlay v-if="paused" />
              <VideoPause v-else />
            </ElIcon>
            <span>{{ paused ? '继续' : '定格' }}</span>
          </button>
          <button type="button" class="hud-btn" :disabled="!profileId" @click="play">
            <ElIcon><Refresh /></ElIcon>
            <span>重连</span>
          </button>
        </div>
      </div>

      <!-- Empty / Error overlays -->
      <div v-if="!cameraId" class="stage-overlay">
        <div class="stage-empty">
          <ElIcon :size="32" class="stage-empty__icon"><VideoCamera /></ElIcon>
          <span class="stage-empty__title">未选择监控通道</span>
          <ElButton
            v-if="canPickSource"
            type="primary"
            size="small"
            @mousedown.stop
            @click="emit('pickSource')"
          >
            选择通道
          </ElButton>
        </div>
      </div>

      <div v-else-if="streamState === 'error'" class="stage-overlay">
        <div class="stage-empty">
          <span class="stage-empty__title">无法获取视频画面</span>
          <span class="stage-empty__desc">{{ streamError || '请检查网络或切换码流' }}</span>
          <ElButton type="primary" size="small" :icon="Refresh" @click="play">重新连接</ElButton>
        </div>
      </div>

      <div
        v-else-if="streamState === 'connecting' && !rect"
        class="stage-overlay stage-overlay--soft"
      >
        <div class="stage-connecting">正在连接画面…</div>
      </div>

      <!-- Interactive pixel-space SVG canvas -->
      <svg
        v-if="rect"
        ref="overlay"
        class="roi-svg"
        :class="`is-tool-${tool.toLowerCase()}`"
        :style="overlayStyle"
        :viewBox="`0 0 ${rect.width} ${rect.height}`"
        @pointerdown="onStagePointerDown"
        @pointermove="onStagePointerMove"
        @pointerup="onStagePointerUp"
        @pointercancel="resetDraft"
        @pointerleave="hoverPoint = null"
        @dblclick.prevent="onStageDoubleClick"
        @contextmenu.prevent="onStageContextMenu"
      >
        <g v-if="scope && showReference && referenceRegions?.length" class="ref-layer">
          <polygon
            v-for="(refReg, ri) in referenceRegions"
            :key="'ref-' + ri"
            :points="toSvgPoints(refReg.points)"
            class="roi-ref-poly"
          />
        </g>

        <g v-for="(r, i) in regions" :key="i">
          <polygon
            :points="toSvgPoints(displayPoints(i, r.points))"
            class="roi-poly"
            :class="{
              'is-exclude': r.type === 'EXCLUDE',
              'is-selected': selectedIndex === i,
              'is-draggable': tool === 'SELECT' || selectedIndex === i,
            }"
            @pointerdown="onPolygonPointerDown(i, $event)"
          />

          <g
            class="roi-badge"
            :transform="`translate(${badgePosition(displayPoints(i, r.points)).x}, ${badgePosition(displayPoints(i, r.points)).y})`"
            @pointerdown="onPolygonPointerDown(i, $event, true)"
          >
            <rect
              x="-38"
              y="-12"
              width="76"
              height="24"
              rx="12"
              :class="r.type === 'EXCLUDE' ? 'roi-badge__bg--exclude' : 'roi-badge__bg--include'"
            />
            <text text-anchor="middle" dominant-baseline="central" class="roi-badge__text">
              #{{ i + 1 }} {{ regionTypeLabel(r.type) }}
            </text>
          </g>

          <template v-if="selectedIndex === i">
            <template v-if="isAxisAlignedRectangle(displayPoints(i, r.points))">
              <rect
                v-for="(pt, vi) in displayPoints(i, r.points)"
                :key="'rect-h-' + vi"
                :x="toPx(pt).x - 6"
                :y="toPx(pt).y - 6"
                width="12"
                height="12"
                rx="2"
                class="roi-handle roi-handle--rect"
                :class="{ 'is-exclude': r.type === 'EXCLUDE' }"
                @pointerdown="onHandlePointerDown(i, vi, $event)"
              />
            </template>
            <template v-else>
              <circle
                v-for="(pt, vi) in displayPoints(i, r.points)"
                :key="'poly-h-' + vi"
                :cx="toPx(pt).x"
                :cy="toPx(pt).y"
                r="6.5"
                class="roi-handle"
                :class="{ 'is-exclude': r.type === 'EXCLUDE' }"
                @pointerdown="onHandlePointerDown(i, vi, $event)"
              />
            </template>
          </template>
        </g>

        <g v-if="draftPoints.length" class="draft-layer">
          <polygon
            v-if="tool === 'RECT'"
            :points="toSvgPoints(draftPoints)"
            class="roi-draft-poly"
            :class="{ 'is-exclude': kind === 'EXCLUDE' }"
          />
          <template v-else>
            <polyline
              :points="toSvgPoints(draftPoints)"
              class="roi-draft-line"
              :class="{ 'is-exclude': kind === 'EXCLUDE' }"
            />
            <line
              v-if="hoverPoint"
              :x1="toPx(draftPoints[draftPoints.length - 1]).x"
              :y1="toPx(draftPoints[draftPoints.length - 1]).y"
              :x2="toPx(isNearFirstVertex ? draftPoints[0] : hoverPoint).x"
              :y2="toPx(isNearFirstVertex ? draftPoints[0] : hoverPoint).y"
              class="roi-rubber-line"
              :class="{ 'is-exclude': kind === 'EXCLUDE' }"
            />
            <line
              v-if="hoverPoint && draftPoints.length >= 2 && !isNearFirstVertex"
              :x1="toPx(hoverPoint).x"
              :y1="toPx(hoverPoint).y"
              :x2="toPx(draftPoints[0]).x"
              :y2="toPx(draftPoints[0]).y"
              class="roi-rubber-close"
            />
            <circle
              v-for="(pt, di) in draftPoints"
              :key="'draft-v-' + di"
              :cx="toPx(pt).x"
              :cy="toPx(pt).y"
              :r="di === 0 && isNearFirstVertex ? 9 : 5.5"
              class="roi-draft-vertex"
              :class="{
                'is-exclude': kind === 'EXCLUDE',
                'is-close-target': di === 0 && isNearFirstVertex,
              }"
            />
          </template>
        </g>
      </svg>
    </div>

    <p v-if="drawError" class="roi-error" role="alert">{{ drawError }}</p>

    <div class="roi-footer">
      <div v-if="regions.length" class="region-chips">
        <div
          v-for="(r, i) in regions"
          :key="i"
          class="region-chip"
          :class="[
            r.type === 'EXCLUDE' ? 'is-exclude' : 'is-include',
            { 'is-selected': selectedIndex === i },
          ]"
          @click="selectedIndex = i"
        >
          <span
            class="kind-dot"
            :class="r.type === 'EXCLUDE' ? 'kind-dot--exclude' : 'kind-dot--include'"
          />
          <span class="region-chip__title">
            #{{ i + 1 }} {{ regionTypeLabel(r.type) }} · {{ regionShapeLabel(r.points) }}
          </span>
          <ElTooltip :content="r.type === 'INCLUDE' ? '改为屏蔽区' : '改为检测区'" placement="top">
            <button
              type="button"
              class="region-chip__action"
              aria-label="切换区域类型"
              @click.stop="toggleRegionType(i)"
            >
              <ElIcon><Switch /></ElIcon>
            </button>
          </ElTooltip>
          <button
            type="button"
            class="region-chip__action region-chip__action--danger"
            aria-label="删除区域"
            @click.stop="removeRegion(i)"
          >
            <ElIcon><Close /></ElIcon>
          </button>
        </div>
      </div>

      <div v-if="cameraId" class="roi-helper-bar">
        <span>{{ statusHint }}</span>
        <span class="roi-helper-bar__count">{{ regions.length }} / 16</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.roi-studio {
  flex: 1 1 0;
  min-height: 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.roi-toolbar {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 8px 12px;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
}

.roi-toolbar__left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.scope-select {
  width: 170px;
}

.scope-select.is-custom :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--sf-primary) inset;
  background: var(--sf-primary-soft);
}

.scope-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 10px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-success-soft);
  border: 1px solid var(--sf-success-border);
  color: var(--sf-success);
  font-size: var(--sf-fs-caption);
  font-weight: 500;
  white-space: nowrap;
}

.scope-pill.is-custom {
  background: var(--sf-primary-soft);
  border-color: var(--sf-primary-border);
  color: var(--sf-primary-active);
}

.scope-pill__dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: currentColor;
}

.roi-toolbar__group {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px;
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
}

.tool-btn,
.kind-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 0.15s ease,
    color 0.15s ease,
    border-color 0.15s ease;
}

.tool-btn:hover,
.kind-btn:hover {
  color: var(--sf-text-primary);
  background: var(--sf-surface);
}

.tool-btn.is-active {
  background: var(--sf-primary);
  color: #ffffff;
}

.kind-btn--include.is-active {
  background: var(--sf-success-soft);
  border-color: var(--sf-success-border);
  color: var(--sf-success);
}

.kind-btn--exclude.is-active {
  background: #fff7ed;
  border-color: #fed7aa;
  color: #c2410c;
}

.shape-glyph {
  display: inline-block;
  width: 12px;
  height: 10px;
  border: 1.7px solid currentColor;
}

.shape-glyph--rect {
  border-radius: 2px;
}

.shape-glyph--poly {
  border: 0;
  background: currentColor;
  clip-path: polygon(50% 0%, 100% 38%, 82% 100%, 18% 100%, 0% 38%);
}

.kind-dot {
  width: 8px;
  height: 8px;
  border-radius: 999px;
  flex-shrink: 0;
}

.kind-dot--include {
  background: #10b981;
}

.kind-dot--exclude {
  background: #f97316;
}

.roi-toolbar__actions {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-left: auto;
}

.roi-toolbar__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.ref-toggle {
  margin-right: 4px;
}

.roi-stage {
  position: relative;
  flex: 1 1 0;
  width: 100%;
  min-height: 240px;
  background: #0f172a;
  border-radius: var(--sf-radius-lg);
  overflow: hidden;
  border: 2px solid #1e293b;
  transition:
    border-color 0.2s ease,
    box-shadow 0.2s ease;
}

.roi-stage.is-custom-scope {
  border-color: var(--sf-primary);
}

.roi-stage.is-highlighted {
  border-color: var(--sf-primary-hover);
  box-shadow: 0 0 0 4px rgba(37, 99, 235, 0.25);
}

.roi-stage video {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.stage-hud {
  position: absolute;
  top: 10px;
  right: 10px;
  z-index: 6;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 5px 10px;
  border-radius: var(--sf-radius-pill);
  background: rgba(15, 23, 42, 0.78);
  backdrop-filter: blur(8px);
  border: 1px solid rgba(255, 255, 255, 0.14);
  color: #f8fafc;
  font-size: var(--sf-fs-caption);
}

.stage-hud__status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.stage-hud__dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: #94a3b8;
}

.stage-hud__dot.is-live {
  background: #22c55e;
}

.stage-hud__dot.is-paused {
  background: #f59e0b;
}

.stage-hud__dot.is-error {
  background: #ef4444;
}

.stage-hud__buttons {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding-left: 8px;
  border-left: 1px solid rgba(255, 255, 255, 0.18);
}

.hud-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 7px;
  border: 0;
  border-radius: var(--sf-radius-pill);
  background: transparent;
  color: #e2e8f0;
  font-size: var(--sf-fs-caption);
  cursor: pointer;
}

.hud-btn:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.16);
  color: #ffffff;
}

.hud-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.stage-overlay {
  position: absolute;
  inset: 0;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(15, 23, 42, 0.85);
}

.stage-overlay--soft {
  background: rgba(15, 23, 42, 0.55);
}

.stage-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  color: #e2e8f0;
  text-align: center;
}

.stage-empty__icon {
  color: #64748b;
}

.stage-empty__title {
  font-size: var(--sf-fs-body);
  font-weight: 500;
}

.stage-empty__desc {
  max-width: 320px;
  font-size: var(--sf-fs-caption);
  color: #94a3b8;
  line-height: 1.5;
}

.stage-connecting {
  padding: 8px 16px;
  border-radius: var(--sf-radius-pill);
  background: rgba(15, 23, 42, 0.88);
  color: #e2e8f0;
  font-size: var(--sf-fs-sub);
}

.roi-svg {
  position: absolute;
  z-index: 3;
  touch-action: none;
  user-select: none;
}

.roi-svg.is-tool-rect,
.roi-svg.is-tool-polygon {
  cursor: crosshair;
}

.roi-svg.is-tool-select {
  cursor: default;
}

.roi-ref-poly {
  fill: rgba(148, 163, 184, 0.12);
  stroke: rgba(226, 232, 240, 0.65);
  stroke-width: 1.5;
  stroke-dasharray: 6 5;
  pointer-events: none;
}

.roi-poly {
  fill: rgba(16, 185, 129, 0.22);
  stroke: #34d399;
  stroke-width: 2.2;
}

.roi-poly.is-draggable {
  cursor: move;
}

.roi-poly.is-exclude {
  fill: rgba(249, 115, 22, 0.22);
  stroke: #fb923c;
}

.roi-poly.is-selected {
  fill: rgba(16, 185, 129, 0.34);
  stroke: #ffffff;
  stroke-width: 2.8;
}

.roi-poly.is-exclude.is-selected {
  fill: rgba(249, 115, 22, 0.34);
  stroke: #ffffff;
}

.roi-badge {
  cursor: pointer;
}

.roi-badge__bg--include {
  fill: rgba(5, 150, 105, 0.9);
  stroke: rgba(255, 255, 255, 0.45);
  stroke-width: 1;
}

.roi-badge__bg--exclude {
  fill: rgba(234, 88, 12, 0.92);
  stroke: rgba(255, 255, 255, 0.45);
  stroke-width: 1;
}

.roi-badge__text {
  fill: #ffffff;
  font-size: 11px;
  font-weight: 600;
  pointer-events: none;
}

.roi-handle {
  fill: #ffffff;
  stroke: #059669;
  stroke-width: 2.4;
  cursor: grab;
}

.roi-handle.is-exclude {
  stroke: #ea580c;
}

.roi-handle:active {
  cursor: grabbing;
}

.roi-draft-poly {
  fill: rgba(16, 185, 129, 0.25);
  stroke: #34d399;
  stroke-width: 2;
  stroke-dasharray: 6 4;
  pointer-events: none;
}

.roi-draft-poly.is-exclude {
  fill: rgba(249, 115, 22, 0.25);
  stroke: #fb923c;
}

.roi-draft-line {
  fill: none;
  stroke: #34d399;
  stroke-width: 2.2;
  pointer-events: none;
}

.roi-draft-line.is-exclude {
  stroke: #fb923c;
}

.roi-rubber-line {
  stroke: #6ee7b7;
  stroke-width: 2;
  stroke-dasharray: 6 4;
  pointer-events: none;
}

.roi-rubber-line.is-exclude {
  stroke: #fdba74;
}

.roi-rubber-close {
  stroke: rgba(255, 255, 255, 0.45);
  stroke-width: 1.5;
  stroke-dasharray: 4 4;
  pointer-events: none;
}

.roi-draft-vertex {
  fill: #ffffff;
  stroke: #059669;
  stroke-width: 2;
  pointer-events: none;
}

.roi-draft-vertex.is-exclude {
  stroke: #ea580c;
}

.roi-draft-vertex.is-close-target {
  fill: #dcfce7;
  stroke-width: 3;
}

.roi-error {
  flex-shrink: 0;
  margin: 0;
  padding: 7px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-danger-soft);
  border: 1px solid var(--sf-danger-border);
  color: var(--sf-danger);
  font-size: var(--sf-fs-sub);
}

.roi-footer {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.region-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 74px;
  overflow: auto;
}

.region-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px 4px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-primary);
  cursor: pointer;
}

.region-chip:hover {
  border-color: var(--sf-border-strong);
}

.region-chip.is-selected.is-include {
  background: var(--sf-success-soft);
  border-color: var(--sf-success);
}

.region-chip.is-selected.is-exclude {
  background: #fff7ed;
  border-color: #f97316;
}

.region-chip__title {
  font-weight: 500;
  white-space: nowrap;
}

.region-chip__action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--sf-text-secondary);
  cursor: pointer;
}

.region-chip__action:hover {
  background: rgba(15, 23, 42, 0.08);
  color: var(--sf-text-primary);
}

.region-chip__action--danger:hover {
  background: var(--sf-danger-soft);
  color: var(--sf-danger);
}

.roi-helper-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.roi-helper-bar__count {
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
}

@media (max-width: 1120px) {
  .roi-stage {
    flex: none;
    aspect-ratio: 16 / 9;
  }
}
</style>
