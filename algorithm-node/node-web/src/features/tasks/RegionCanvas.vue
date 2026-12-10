<script setup lang="ts">
import { computed, ref, watch } from 'vue'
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
import {
  isAxisAlignedRectangle,
  regionShapeLabel,
  regionTypeLabel,
  type Region,
} from './localTypes'
import { useRegionDrawing, type SvgOverlayLike } from './useRegionDrawing'

const props = defineProps<{
  videoUrl: string | null
  imageDataUrl: string | null
  modelValue: Region[]
  scopeOptions?: { value: string; label: string }[]
  scope?: string
  readonlyMessage?: string
  referenceRegions?: Region[]
  frameResolution?: { width: number; height: number } | null
  sourceReady?: boolean
  sourceMode?: 'RTSP' | 'UPLOAD' | 'PATH'
  probing?: boolean
  probeError?: string
  highlight?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [regions: Region[]]
  'update:scope': [value: string]
  'probeRequest': []
  'pickSource': []
}>()

const videoRef = ref<HTMLVideoElement | null>(null)
const videoErrored = ref(false)
const videoReady = ref(false)
const paused = ref(false)
const showReference = ref(true)
const blankCanvasEnabled = ref(false)

watch(
  () => props.videoUrl,
  () => {
    videoErrored.value = false
    videoReady.value = false
    paused.value = false
  },
)

const hasVideo = computed(() => Boolean(props.videoUrl && !videoErrored.value))
const hasMedia = computed(() => hasVideo.value || Boolean(props.imageDataUrl))

watch(hasMedia, (ready) => {
  if (ready) {
    blankCanvasEnabled.value = false
  }
})

const drawable = computed(
  () => hasMedia.value || blankCanvasEnabled.value || props.modelValue.length > 0,
)

const {
  tool,
  regionType,
  selectedIdx,
  draftPoints,
  hoverPoint,
  drawError,
  stageRef,
  overlayRef,
  naturalSize,
  mediaBox,
  canDraw,
  svgBoxStyle,
  isNearFirstVertex,
  statusHint,
  toPx,
  toSvgPoints,
  displayPoints,
  badgePosition,
  resetDraft,
  selectTool,
  undoDraftPoint,
  finishDraftPolygon,
  onSvgPointerDown,
  onPolygonPointerDown,
  onHandlePointerDown,
  onSvgPointerMove,
  onSvgPointerUp,
  onSvgDoubleClick,
  onSvgContextMenu,
  toggleRegionType,
  removeRegion,
  clearAll,
} = useRegionDrawing({
  modelValue: () => props.modelValue,
  readonlyMessage: () => props.readonlyMessage,
  drawable,
  frameResolution: () => props.frameResolution,
  scope: () => props.scope,
  onUpdate: (regions) => emit('update:modelValue', regions),
})

const showScopeSelect = computed(() => (props.scopeOptions?.length ?? 0) > 1)
const activeScopeLabel = computed(() => {
  const matched = props.scopeOptions?.find((opt) => opt.value === (props.scope ?? ''))
  return matched?.label || '共用区域'
})

const showHud = computed(() => Boolean(props.sourceReady || hasMedia.value || blankCanvasEnabled.value))

function bindStage(el: unknown): void {
  stageRef.value = el as HTMLElement | null
}

function bindOverlay(el: unknown): void {
  overlayRef.value = el as SvgOverlayLike | null
}

function onImageLoad(ev: { target: unknown }): void {
  const img = ev.target as { naturalWidth?: number; naturalHeight?: number } | null
  if (img && img.naturalWidth && img.naturalHeight) {
    naturalSize.value = { width: img.naturalWidth, height: img.naturalHeight }
  }
}

function onVideoLoadedMeta(): void {
  const v = videoRef.value
  if (v && v.videoWidth > 0 && v.videoHeight > 0) {
    naturalSize.value = { width: v.videoWidth, height: v.videoHeight }
    videoReady.value = true
  }
}

function onVideoError(): void {
  videoErrored.value = true
  videoReady.value = false
  if (!props.imageDataUrl && props.sourceReady) {
    emit('probeRequest')
  }
}

function toggleFreeze(): void {
  const v = videoRef.value
  if (!v) return
  if (v.paused) {
    void v.play().catch(() => {})
    paused.value = false
  } else {
    v.pause()
    paused.value = true
  }
}

function refreshMedia(): void {
  if (hasVideo.value && videoRef.value) {
    videoRef.value.currentTime = 0
    void videoRef.value.play().catch(() => {})
    paused.value = false
    return
  }
  emit('probeRequest')
}

function enableBlankCanvas(): void {
  blankCanvasEnabled.value = true
}
</script>

<template>
  <section class="roi-studio">
    <div class="roi-toolbar">
      <div class="roi-toolbar__left">
        <ElSelect
          v-if="showScopeSelect"
          :model-value="scope ?? ''"
          size="small"
          class="scope-select"
          :class="{ 'is-custom': Boolean(scope) }"
          aria-label="绘制对象"
          @update:model-value="(v) => emit('update:scope', String(v ?? ''))"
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
            :class="{ 'is-active': regionType === 'INCLUDE' }"
            @click="regionType = 'INCLUDE'"
          >
            <span class="kind-dot kind-dot--include" />
            <span>检测区</span>
          </button>
          <button
            type="button"
            class="kind-btn kind-btn--exclude"
            :class="{ 'is-active': regionType === 'EXCLUDE' }"
            @click="regionType = 'EXCLUDE'"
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
            @click="finishDraftPolygon"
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
              <ElButton
                size="small"
                :disabled="!modelValue.length || Boolean(readonlyMessage)"
                :icon="Delete"
              >
                清空
              </ElButton>
            </template>
          </ElPopconfirm>
        </template>
      </div>
    </div>

    <div
      :ref="bindStage"
      class="roi-stage"
      :class="{ 'is-custom-scope': Boolean(scope), 'is-highlighted': highlight }"
    >
      <video
        v-if="hasVideo"
        ref="videoRef"
        :src="videoUrl ?? undefined"
        autoplay
        muted
        loop
        playsinline
        preload="auto"
        class="roi-media"
        @loadedmetadata="onVideoLoadedMeta"
        @resize="onVideoLoadedMeta"
        @play="paused = false"
        @pause="paused = true"
        @error="onVideoError"
      />

      <img
        v-else-if="imageDataUrl"
        :src="imageDataUrl"
        alt="参考画面"
        draggable="false"
        class="roi-media"
        @load="onImageLoad"
      />

      <div v-else-if="drawable" class="roi-grid-backdrop" :style="svgBoxStyle" />

      <!-- Top-right floating media HUD -->
      <div v-if="showHud" class="stage-hud">
        <span class="stage-hud__status">
          <span
            class="stage-hud__dot"
            :class="{
              'is-live': (hasVideo && !paused) || Boolean(imageDataUrl),
              'is-paused': (hasVideo && paused) || (!hasMedia && drawable && !probeError && !probing),
              'is-error': Boolean(probeError && !hasMedia),
            }"
          />
          <template v-if="hasVideo">
            {{ paused ? '已定格' : '实时' }} · {{ naturalSize.width }}×{{ naturalSize.height }}
          </template>
          <template v-else-if="imageDataUrl">
            参考帧 · {{ naturalSize.width }}×{{ naturalSize.height }}
          </template>
          <template v-else-if="probing">抓帧中…</template>
          <template v-else-if="probeError">抓帧失败</template>
          <template v-else-if="drawable">
            参考画布 · {{ naturalSize.width }}×{{ naturalSize.height }}
          </template>
          <template v-else>待抓帧</template>
        </span>

        <div class="stage-hud__buttons">
          <button
            v-if="hasVideo"
            type="button"
            class="hud-btn"
            :disabled="!videoReady && !hasVideo"
            @click="toggleFreeze"
          >
            <ElIcon>
              <VideoPlay v-if="paused" />
              <VideoPause v-else />
            </ElIcon>
            <span>{{ paused ? '继续' : '定格' }}</span>
          </button>
          <button
            v-if="sourceReady"
            type="button"
            class="hud-btn"
            :disabled="probing"
            @click="refreshMedia"
          >
            <ElIcon><Refresh /></ElIcon>
            <span>{{ hasVideo ? '重播' : imageDataUrl ? '刷新' : '抓帧' }}</span>
          </button>
        </div>
      </div>

      <!-- Empty / Connecting / Error overlays (only when canvas is not active yet) -->
      <div v-if="!drawable && !sourceReady" class="stage-overlay">
        <div class="stage-empty">
          <ElIcon :size="32" class="stage-empty__icon"><VideoCamera /></ElIcon>
          <span class="stage-empty__title">未配置视频源</span>
          <div class="stage-empty__actions">
            <ElButton type="primary" size="small" @mousedown.stop @click="emit('pickSource')">
              {{ sourceMode === 'UPLOAD' ? '上传视频' : '填写视频源' }}
            </ElButton>
            <ElButton size="small" text class="stage-empty__ghost" @click="enableBlankCanvas">
              先在空白画布画区
            </ElButton>
          </div>
        </div>
      </div>

      <div v-else-if="!drawable && probing" class="stage-overlay stage-overlay--soft">
        <div class="stage-connecting">正在连接并抓取参考画面…</div>
      </div>

      <div v-else-if="!drawable && probeError" class="stage-overlay">
        <div class="stage-empty">
          <span class="stage-empty__title">无法获取参考画面</span>
          <span class="stage-empty__desc">{{ probeError }}</span>
          <div class="stage-empty__actions">
            <ElButton type="primary" size="small" :icon="Refresh" @click="emit('probeRequest')">
              重新抓帧
            </ElButton>
            <ElButton size="small" text class="stage-empty__ghost" @click="enableBlankCanvas">
              空白画布画区
            </ElButton>
          </div>
        </div>
      </div>

      <div v-else-if="!drawable && sourceReady" class="stage-overlay">
        <div class="stage-empty">
          <ElIcon :size="32" class="stage-empty__icon"><VideoCamera /></ElIcon>
          <span class="stage-empty__title">点击获取参考画面后即可实时画区</span>
          <span class="stage-empty__desc">未画区域时任务默认分析全画面</span>
          <div class="stage-empty__actions">
            <ElButton type="primary" size="small" :icon="Refresh" @click="emit('probeRequest')">
              测试并抓帧
            </ElButton>
            <ElButton size="small" text class="stage-empty__ghost" @click="enableBlankCanvas">
              先在空白画布画区
            </ElButton>
          </div>
        </div>
      </div>

      <!-- Interactive pixel-space SVG canvas directly over video/image/backdrop -->
      <svg
        v-if="drawable && mediaBox.width > 0 && mediaBox.height > 0"
        :ref="bindOverlay"
        class="roi-svg"
        :class="[`is-tool-${tool.toLowerCase()}`, { 'is-readonly': Boolean(readonlyMessage) }]"
        :style="svgBoxStyle"
        :viewBox="`0 0 ${Math.max(1, mediaBox.width)} ${Math.max(1, mediaBox.height)}`"
        @pointerdown="onSvgPointerDown"
        @pointermove="onSvgPointerMove"
        @pointerup="onSvgPointerUp"
        @pointercancel="resetDraft"
        @pointerleave="hoverPoint = null"
        @dblclick.prevent="onSvgDoubleClick"
        @contextmenu.prevent="onSvgContextMenu"
      >
        <g v-if="scope && showReference && referenceRegions?.length" class="ref-layer">
          <polygon
            v-for="(refReg, ri) in referenceRegions"
            :key="`ref-${ri}`"
            :points="toSvgPoints(refReg.points)"
            class="roi-ref-poly"
          />
        </g>

        <g v-for="(r, i) in modelValue" :key="`reg-${i}`">
          <polygon
            :points="toSvgPoints(displayPoints(i, r.points))"
            class="roi-poly"
            :class="{
              'is-exclude': r.type === 'EXCLUDE',
              'is-selected': selectedIdx === i,
              'is-draggable': canDraw && (tool === 'SELECT' || selectedIdx === i),
            }"
            @pointerdown="onPolygonPointerDown(i, $event)"
          />

          <g
            v-if="r.points.length >= 3"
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

          <template v-if="selectedIdx === i && canDraw">
            <template v-if="isAxisAlignedRectangle(displayPoints(i, r.points))">
              <rect
                v-for="(pt, vi) in displayPoints(i, r.points)"
                :key="`rect-h-${i}-${vi}`"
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
                :key="`poly-h-${i}-${vi}`"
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
            :class="{ 'is-exclude': regionType === 'EXCLUDE' }"
          />
          <template v-else>
            <polyline
              :points="toSvgPoints(draftPoints)"
              class="roi-draft-line"
              :class="{ 'is-exclude': regionType === 'EXCLUDE' }"
            />
            <line
              v-if="hoverPoint"
              :x1="toPx(draftPoints[draftPoints.length - 1]).x"
              :y1="toPx(draftPoints[draftPoints.length - 1]).y"
              :x2="toPx(isNearFirstVertex ? draftPoints[0] : hoverPoint).x"
              :y2="toPx(isNearFirstVertex ? draftPoints[0] : hoverPoint).y"
              class="roi-rubber-line"
              :class="{ 'is-exclude': regionType === 'EXCLUDE' }"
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
              :key="`draft-v-${di}`"
              :cx="toPx(pt).x"
              :cy="toPx(pt).y"
              :r="di === 0 && isNearFirstVertex ? 9 : 5.5"
              class="roi-draft-vertex"
              :class="{
                'is-exclude': regionType === 'EXCLUDE',
                'is-close-target': di === 0 && isNearFirstVertex,
              }"
            />
          </template>
        </g>
      </svg>
    </div>

    <p v-if="drawError" class="roi-error" role="alert">{{ drawError }}</p>

    <div class="roi-footer">
      <div v-if="modelValue.length" class="region-chips">
        <div
          v-for="(r, i) in modelValue"
          :key="`chip-${i}`"
          class="region-chip"
          :class="[
            r.type === 'EXCLUDE' ? 'is-exclude' : 'is-include',
            { 'is-selected': selectedIdx === i },
          ]"
          @click="selectedIdx = i"
        >
          <span
            class="kind-dot"
            :class="r.type === 'EXCLUDE' ? 'kind-dot--exclude' : 'kind-dot--include'"
          />
          <span class="region-chip__title">
            #{{ i + 1 }} {{ regionTypeLabel(r.type) }} · {{ regionShapeLabel(r.points) }}
          </span>
          <ElTooltip
            v-if="!readonlyMessage"
            :content="r.type === 'INCLUDE' ? '改为屏蔽区' : '改为检测区'"
            placement="top"
          >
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
            v-if="!readonlyMessage"
            type="button"
            class="region-chip__action region-chip__action--danger"
            aria-label="删除区域"
            @click.stop="removeRegion(i)"
          >
            <ElIcon><Close /></ElIcon>
          </button>
        </div>
      </div>

      <div v-if="drawable || readonlyMessage" class="roi-helper-bar">
        <span>{{ statusHint }}</span>
        <span class="roi-helper-bar__count">{{ modelValue.length }} / 16</span>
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

.roi-media {
  position: absolute;
  inset: 0;
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.roi-grid-backdrop {
  position: absolute;
  background-color: #111c33;
  background-image:
    linear-gradient(rgba(148, 163, 184, 0.08) 1px, transparent 1px),
    linear-gradient(90deg, rgba(148, 163, 184, 0.08) 1px, transparent 1px);
  background-size: 32px 32px;
  border: 1px dashed rgba(148, 163, 184, 0.22);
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
  max-width: 340px;
  font-size: var(--sf-fs-caption);
  color: #94a3b8;
  line-height: 1.5;
}

.stage-empty__actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 2px;
}

.stage-empty__ghost {
  color: #cbd5e1;
}

.stage-empty__ghost:hover {
  color: #ffffff;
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

.roi-svg.is-tool-select,
.roi-svg.is-readonly {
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
