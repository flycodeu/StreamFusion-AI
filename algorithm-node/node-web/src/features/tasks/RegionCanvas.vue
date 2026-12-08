<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ElButton,
  ElButtonGroup,
  ElCheckbox,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElTag,
} from 'element-plus'
import { Camera, VideoCamera } from '@element-plus/icons-vue'
import {
  polygonCentroid,
  regionShapeLabel,
  regionTypeLabel,
  type Region,
} from './localTypes'
import { useRegionDrawing } from './useRegionDrawing'

const props = defineProps<{
  videoUrl: string | null
  imageDataUrl: string | null
  modelValue: Region[]
  scopeOptions?: { value: string; label: string }[]
  scope?: string
  readonlyMessage?: string
  referenceRegions?: Region[]
  frameResolution?: { width: number; height: number } | null
}>()

const emit = defineEmits<{
  'update:modelValue': [regions: Region[]]
  'update:scope': [value: string]
  'captureFrame': [payload: { dataUrl: string; width: number; height: number }]
  'probeRequest': []
}>()

const viewMode = ref<'PREVIEW' | 'ANNOTATE'>('ANNOTATE')
const videoErrored = ref(false)
const videoRef = ref<HTMLVideoElement | null>(null)
const videoPlaying = ref(false)
const showReference = ref(true)

watch(
  () => props.videoUrl,
  (next) => {
    videoErrored.value = false
    videoPlaying.value = false
    if (next && !props.imageDataUrl) {
      viewMode.value = 'PREVIEW'
    } else if (!next) {
      viewMode.value = 'ANNOTATE'
    }
  },
  { immediate: true },
)

watch(
  () => props.imageDataUrl,
  (next, prev) => {
    if (next && next !== prev) {
      viewMode.value = 'ANNOTATE'
    }
  },
)

const hasBackdrop = computed(() => {
  if (viewMode.value === 'PREVIEW') {
    return Boolean(props.videoUrl && !videoErrored.value) || Boolean(props.imageDataUrl)
  }
  return Boolean(props.imageDataUrl)
})

const {
  tool,
  regionType,
  selectedIdx,
  draftPoly,
  hoverPt,
  drawWarning,
  stageRef,
  naturalSize,
  mediaBox,
  canDraw,
  svgBoxStyle,
  previewRectPoints,
  hudText,
  pxX,
  pxY,
  pxAttr,
  finishDraftPolygon,
  cancelDrawing,
  onStagePointerDown,
  onVertexPointerDown,
  onStagePointerMove,
  onStagePointerUp,
  onStageContextMenu,
  removeRegion,
  clearAll,
} = useRegionDrawing({
  modelValue: () => props.modelValue,
  readonlyMessage: () => props.readonlyMessage,
  viewMode,
  hasBackdrop,
  frameResolution: () => props.frameResolution,
  scope: () => props.scope,
  onUpdate: (regions) => emit('update:modelValue', regions),
})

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
  }
}

function captureFromVideoElement(): void {
  const v = videoRef.value
  if (!v || v.videoWidth <= 0 || v.videoHeight <= 0) {
    emit('probeRequest')
    return
  }
  try {
    const canvas = document.createElement('canvas')
    canvas.width = v.videoWidth
    canvas.height = v.videoHeight
    const ctx = canvas.getContext('2d')
    if (!ctx) {
      emit('probeRequest')
      return
    }
    ctx.drawImage(v, 0, 0, canvas.width, canvas.height)
    const dataUrl = canvas.toDataURL('image/jpeg', 0.9)
    naturalSize.value = { width: v.videoWidth, height: v.videoHeight }
    viewMode.value = 'ANNOTATE'
    emit('captureFrame', { dataUrl, width: v.videoWidth, height: v.videoHeight })
  } catch {
    emit('probeRequest')
  }
}

const strokeColor = (type: Region['type'], selected: boolean) => {
  if (selected) return '#fbbf24'
  return type === 'EXCLUDE' ? '#94a3b8' : '#3b82f6'
}

const fillColor = (type: Region['type'], selected: boolean) => {
  if (selected) return 'rgba(251, 191, 36, 0.24)'
  return type === 'EXCLUDE' ? 'rgba(148, 163, 184, 0.22)' : 'rgba(59, 130, 246, 0.22)'
}
function bindStage(el: unknown): void {
  stageRef.value = el as HTMLElement | null
}
</script>

<template>
  <div class="roi-studio">
    <div class="roi-toolbar">
      <div class="roi-toolbar__group">
        <ElRadioGroup v-if="videoUrl" v-model="viewMode" size="small">
          <ElRadioButton value="PREVIEW">视频预览</ElRadioButton>
          <ElRadioButton value="ANNOTATE">区域标注</ElRadioButton>
        </ElRadioGroup>

        <template v-if="viewMode === 'ANNOTATE'">
          <ElButtonGroup size="small">
            <ElButton
              :type="tool === 'RECT' ? 'primary' : 'default'"
              :disabled="!canDraw"
              @click="tool = 'RECT'; cancelDrawing()"
            >
              矩形
            </ElButton>
            <ElButton
              :type="tool === 'POLY' ? 'primary' : 'default'"
              :disabled="!canDraw"
              @click="tool = 'POLY'; cancelDrawing()"
            >
              多边形
            </ElButton>
            <ElButton
              :type="tool === 'SELECT' ? 'primary' : 'default'"
              :disabled="!canDraw"
              @click="tool = 'SELECT'; cancelDrawing()"
            >
              调整
            </ElButton>
          </ElButtonGroup>

          <ElRadioGroup v-model="regionType" size="small" :disabled="!canDraw">
            <ElRadioButton value="INCLUDE">检测区</ElRadioButton>
            <ElRadioButton value="EXCLUDE">排除区</ElRadioButton>
          </ElRadioGroup>

          <ElButton
            v-if="tool === 'POLY' && draftPoly.length >= 3"
            size="small"
            type="success"
            @click="finishDraftPolygon"
          >
            闭合多边形
          </ElButton>
        </template>

        <ElButton
          v-else-if="videoUrl && !videoErrored"
          size="small"
          type="primary"
          plain
          :icon="Camera"
          @click="captureFromVideoElement"
        >
          截取当前帧标注
        </ElButton>
      </div>

      <div class="roi-toolbar__group">
        <ElCheckbox
          v-if="viewMode === 'ANNOTATE' && referenceRegions?.length"
          v-model="showReference"
          size="small"
        >
          显示共用参考区
        </ElCheckbox>

        <ElSelect
          v-if="scopeOptions && scopeOptions.length > 1"
          :model-value="scope ?? ''"
          size="small"
          class="scope-select"
          @update:model-value="(v) => emit('update:scope', String(v ?? ''))"
        >
          <ElOption
            v-for="opt in scopeOptions"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </ElSelect>

        <ElTag size="small" effect="plain">{{ modelValue.length }} 区</ElTag>

        <ElButton
          v-if="modelValue.length > 0 && !readonlyMessage && viewMode === 'ANNOTATE'"
          size="small"
          type="danger"
          plain
          @click="clearAll"
        >
          清空
        </ElButton>
      </div>
    </div>

    <div v-if="readonlyMessage && viewMode === 'ANNOTATE'" class="roi-readonly-bar">
      {{ readonlyMessage }}
    </div>
    <div v-if="drawWarning && viewMode === 'ANNOTATE'" class="roi-warning-bar">
      {{ drawWarning }}
    </div>

    <div
      :ref="bindStage"
      class="roi-stage"
      @pointerdown="onStagePointerDown"
      @pointermove="onStagePointerMove"
      @pointerup="onStagePointerUp"
      @contextmenu="onStageContextMenu"
      @dblclick="tool === 'POLY' && draftPoly.length >= 3 ? finishDraftPolygon() : undefined"
    >
      <video
        v-if="viewMode === 'PREVIEW' && videoUrl && !videoErrored"
        ref="videoRef"
        :src="videoUrl"
        controls
        playsinline
        preload="metadata"
        class="roi-media"
        @loadedmetadata="onVideoLoadedMeta"
        @play="videoPlaying = true"
        @pause="videoPlaying = false"
        @error="videoErrored = true"
      />

      <img
        v-else-if="imageDataUrl"
        :src="imageDataUrl"
        alt="参考画面"
        draggable="false"
        class="roi-media"
        @load="onImageLoad"
      />

      <div v-else class="roi-empty">
        <VideoCamera class="roi-empty__icon" />
        <p class="roi-empty__title">
          {{ videoUrl && viewMode === 'ANNOTATE' ? '暂无标注参考帧' : '暂无参考画面' }}
        </p>
        <p class="roi-empty__desc">
          {{
            videoUrl && viewMode === 'ANNOTATE'
              ? '未画区时分析全画面，点击「抓帧底图」即可标注。'
              : '未画区时分析全画面，探测视频源后即可标注。'
          }}
        </p>
      </div>

      <svg
        v-if="viewMode === 'ANNOTATE' && hasBackdrop && mediaBox.width > 0 && mediaBox.height > 0"
        class="roi-svg"
        :style="svgBoxStyle"
        :viewBox="`0 0 ${Math.max(1, mediaBox.width)} ${Math.max(1, mediaBox.height)}`"
      >
        <!-- Reference regions from shared defaultRegions (dashed) -->
        <template v-if="showReference && referenceRegions?.length">
          <polygon
            v-for="(refReg, rIdx) in referenceRegions"
            :key="`ref-${rIdx}`"
            :points="pxAttr(refReg.points)"
            fill="rgba(148, 163, 184, 0.08)"
            stroke="rgba(226, 232, 240, 0.55)"
            stroke-width="1.5"
            stroke-dasharray="5 4"
            class="roi-svg__ref"
          />
        </template>

        <!-- Saved regions -->
        <g v-for="(reg, idx) in modelValue" :key="`reg-${idx}`">
          <polygon
            :points="pxAttr(reg.points)"
            :fill="fillColor(reg.type, selectedIdx === idx)"
            :stroke="strokeColor(reg.type, selectedIdx === idx)"
            :stroke-width="selectedIdx === idx ? 2.5 : 2"
            :stroke-dasharray="reg.type === 'EXCLUDE' ? '6 4' : undefined"
          />
          <g v-if="reg.points.length >= 3" class="roi-center-badge">
            <circle
              :cx="pxX(polygonCentroid(reg.points).x)"
              :cy="pxY(polygonCentroid(reg.points).y)"
              r="11"
              :fill="strokeColor(reg.type, selectedIdx === idx)"
              opacity="0.92"
            />
            <text
              :x="pxX(polygonCentroid(reg.points).x)"
              :y="pxY(polygonCentroid(reg.points).y) + 4"
              text-anchor="middle"
              fill="#ffffff"
              font-size="11"
              font-weight="700"
            >
              {{ idx + 1 }}
            </text>
          </g>
          <template v-if="selectedIdx === idx && canDraw && tool === 'SELECT'">
            <circle
              v-for="(pt, vIdx) in reg.points"
              :key="`v-${idx}-${vIdx}`"
              :cx="pxX(pt.x)"
              :cy="pxY(pt.y)"
              r="5.5"
              fill="#ffffff"
              stroke="#f59e0b"
              stroke-width="2"
              class="roi-handle"
              @pointerdown="onVertexPointerDown($event, idx, vIdx)"
            />
          </template>
        </g>

        <!-- Draft rectangle -->
        <polygon
          v-if="previewRectPoints"
          :points="pxAttr(previewRectPoints)"
          :fill="fillColor(regionType, false)"
          :stroke="strokeColor(regionType, false)"
          stroke-width="2"
          stroke-dasharray="5 3"
        />

        <!-- Draft polygon -->
        <template v-if="draftPoly.length">
          <polyline
            :points="pxAttr(hoverPt ? [...draftPoly, hoverPt] : draftPoly)"
            fill="none"
            :stroke="strokeColor(regionType, false)"
            stroke-width="2"
            stroke-dasharray="5 3"
          />
          <circle
            v-for="(pt, idx) in draftPoly"
            :key="`dp-${idx}`"
            :cx="pxX(pt.x)"
            :cy="pxY(pt.y)"
            :r="idx === 0 && draftPoly.length >= 3 ? 6 : 4"
            fill="#ffffff"
            :stroke="strokeColor(regionType, false)"
            stroke-width="2"
          />
        </template>
      </svg>

      <div v-if="hasBackdrop && viewMode === 'ANNOTATE'" class="stage-hud">
        {{ hudText }}
      </div>
    </div>

    <div v-if="modelValue.length > 0 && viewMode === 'ANNOTATE'" class="roi-chips">
      <div
        v-for="(reg, idx) in modelValue"
        :key="`chip-${idx}`"
        class="roi-chip"
        :class="{ 'is-selected': selectedIdx === idx, 'is-exclude': reg.type === 'EXCLUDE' }"
        @click="selectedIdx = selectedIdx === idx ? null : idx"
      >
        <span class="roi-chip__idx">{{ idx + 1 }}</span>
        <span>{{ regionTypeLabel(reg.type) }} · {{ regionShapeLabel(reg.points) }}</span>
        <button
          v-if="!readonlyMessage"
          type="button"
          class="roi-chip__del"
          title="删除此区域"
          @click.stop="removeRegion(idx)"
        >
          ×
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.roi-studio {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
  width: 100%;
  min-height: 0;
}

.roi-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  flex-shrink: 0;
}

.roi-toolbar__group {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.scope-select {
  width: 170px;
}

.roi-readonly-bar {
  flex-shrink: 0;
  padding: 7px 12px;
  border-radius: 8px;
  background: var(--sf-surface-subtle);
  border: 1px dashed var(--sf-border);
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.roi-warning-bar {
  flex-shrink: 0;
  padding: 6px 12px;
  border-radius: 8px;
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.35);
  font-size: 12px;
  color: #dc2626;
}

.roi-stage {
  position: relative;
  flex: 1 1 0;
  width: 100%;
  min-height: 280px;
  border-radius: 10px;
  background: #0f172a;
  overflow: hidden;
  user-select: none;
  border: 1px solid rgba(148, 163, 184, 0.25);
}

.roi-media {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

.roi-svg {
  position: absolute;
  pointer-events: none;
}

.roi-svg__ref {
  pointer-events: none;
}

.roi-center-badge {
  pointer-events: none;
}

.roi-handle {
  pointer-events: all;
  cursor: move;
}

.stage-hud {
  position: absolute;
  top: 10px;
  right: 12px;
  padding: 5px 10px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.78);
  color: #e2e8f0;
  font-size: 11.5px;
  backdrop-filter: blur(6px);
  pointer-events: none;
  max-width: calc(100% - 24px);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.roi-empty {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 24px;
  text-align: center;
  color: #cbd5e1;
  gap: 8px;
}

.roi-empty__icon {
  width: 36px;
  height: 36px;
  color: #64748b;
}

.roi-empty__title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: #e2e8f0;
}

.roi-empty__desc {
  margin: 0;
  max-width: 420px;
  font-size: 12.5px;
  line-height: 1.5;
  color: #94a3b8;
}

.roi-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  flex-shrink: 0;
}

.roi-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 9px;
  border-radius: 999px;
  border: 1px solid var(--sf-border);
  background: var(--sf-surface);
  font-size: 12px;
  cursor: pointer;
}

.roi-chip.is-selected {
  border-color: #f59e0b;
  background: rgba(251, 191, 36, 0.14);
}

.roi-chip.is-exclude {
  border-style: dashed;
}

.roi-chip__idx {
  font-weight: 700;
  color: var(--sf-primary);
}

.roi-chip__del {
  border: 0;
  background: transparent;
  color: var(--sf-text-secondary);
  cursor: pointer;
  padding: 0 2px;
  font-size: 14px;
  line-height: 1;
}

.roi-chip__del:hover {
  color: var(--sf-danger);
}
</style>
