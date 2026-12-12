<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton, ElDrawer, ElImageViewer } from 'element-plus'
import { scenarioNameOnly } from '../tasks/localTypes'
import {
  IMAGE_STORAGE_STATE,
  imageStateText,
  platformStateLabel,
  recordKind,
  resultSummary,
  type EventRecordItem,
} from './eventStates'

const props = defineProps<{
  item: EventRecordItem | null
  canViewRaw: boolean
  retryingImageId: string | null
  canRetry: boolean
}>()

const emit = defineEmits<{
  close: []
  retryImage: [imageId: string]
}>()

const previewIndex = ref<number | null>(null)

const fields = computed(() => resultSummary(props.item?.output))
const location = computed(() =>
  [...new Set([props.item?.deviceName, props.item?.cameraName].filter(Boolean))].join(' / '),
)
const pictures = computed(() => {
  const item = props.item
  if (!item) return []
  return [
    {
      label: '标注图',
      image: item.annotatedImage,
      enabled: item.saveAnnotatedImage,
      restricted: false,
    },
    {
      label: '原图',
      image: props.canViewRaw ? item.rawImage : null,
      enabled: item.saveRawImage,
      restricted: !props.canViewRaw && item.saveRawImage,
    },
  ].filter(({ enabled, image }) => enabled || image)
})
const previewUrls = computed(() =>
  pictures.value.flatMap(({ image }) => (image?.available && image.url ? [image.url] : [])),
)

function openPreview(url: string | null | undefined) {
  if (!url) return
  const index = previewUrls.value.indexOf(url)
  if (index >= 0) previewIndex.value = index
}

watch(
  () => props.item?.eventId,
  () => {
    previewIndex.value = null
  },
)
</script>

<template>
  <ElDrawer
    :model-value="Boolean(item)"
    :title="`${recordKind(item?.resultKind)}详情 · ${item?.taskName ?? ''}`"
    size="min(760px, 95vw)"
    destroy-on-close
    @close="emit('close')"
  >
    <div v-if="item" class="detail-drawer">
      <div class="event-meta">
        <span>{{ item.sourceType === 'LOCAL' ? '本地任务' : '平台任务' }}</span>
        <span v-if="location">{{ location }}</span>
        <time>{{ item.observedAt }}</time>
      </div>
      <div class="result-facts">
        <div v-if="!fields.length || !item.taskName.includes(scenarioNameOnly(item.scenarioCode))">
          <span>检测场景</span><strong>{{ scenarioNameOnly(item.scenarioCode) }}</strong>
        </div>
        <div v-for="(field, index) in fields" :key="index">
          <span>{{ field.label }}</span
          ><strong>{{ field.value }}</strong>
        </div>
        <div v-if="Number.isFinite(item.confidence)">
          <span>置信度</span><strong>{{ Number((item.confidence * 100).toFixed(1)) }}%</strong>
        </div>
      </div>
      <div v-if="pictures.length" class="img-grid" :class="{ 'has-pictures': pictures.length > 1 }">
        <div
          v-for="{ label, image, enabled, restricted } in pictures"
          :key="label"
          class="img-card"
        >
          <div class="img-head">
            <span>{{ label }}</span>
            <span :class="{ failed: image?.storageState === IMAGE_STORAGE_STATE.FAILED }">
              {{ restricted ? '仅限节点管理员查看' : imageStateText(image, enabled) }}
            </span>
            <ElButton
              v-if="canRetry && image?.storageState === IMAGE_STORAGE_STATE.FAILED"
              link
              type="primary"
              :disabled="Boolean(retryingImageId)"
              :loading="retryingImageId === image.imageId"
              @click="emit('retryImage', image.imageId)"
              >重试上传</ElButton
            >
            <a
              v-if="image?.available && image.url"
              :href="image.url"
              target="_blank"
              rel="noopener"
              class="open-link"
              >新窗口打开</a
            >
          </div>
          <button
            v-if="image?.available && image.url"
            type="button"
            class="open-image"
            :aria-label="'放大查看' + label"
            @click="openPreview(image.url)"
          >
            <img :src="image.url" :alt="label" class="full-img" />
          </button>
        </div>
      </div>
      <div class="img-head"><span>上报状态</span>{{ platformStateLabel(item.platformState) }}</div>
      <slot />
      <details class="diagnostics">
        <summary>排查信息</summary>
        <dl>
          <dt>事件编号</dt>
          <dd>{{ item.eventId }}</dd>
          <dt>任务分配 / 版本</dt>
          <dd>{{ item.assignmentId }} · v{{ item.taskVersion }}</dd>
          <dt>运行编号</dt>
          <dd>{{ item.runId }}</dd>
          <dt>场景编码</dt>
          <dd>{{ item.scenarioCode }}</dd>
          <dt v-if="item.reasonCode">原因码</dt>
          <dd v-if="item.reasonCode">{{ item.reasonCode }}</dd>
          <dt v-if="item.modelDigestShort">模型摘要</dt>
          <dd v-if="item.modelDigestShort">{{ item.modelDigestShort }}</dd>
          <dt>上报状态码</dt>
          <dd>{{ item.platformState }}</dd>
          <template v-for="{ image, label } in pictures" :key="label">
            <template v-if="image?.storageState === IMAGE_STORAGE_STATE.FAILED">
              <dt>{{ label }}编号</dt>
              <dd>{{ image.imageId }}</dd>
            </template>
          </template>
        </dl>
        <pre v-if="item.output" class="result-output">{{
          JSON.stringify(item.output.data, null, 2)
        }}</pre>
      </details>
    </div>
    <ElImageViewer
      v-if="previewIndex !== null && previewUrls.length"
      :url-list="previewUrls"
      :initial-index="previewIndex"
      teleported
      hide-on-click-modal
      @close="previewIndex = null"
    />
  </ElDrawer>
</template>

<style scoped>
.result-output {
  max-height: 240px;
  margin: 0;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.detail-drawer {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.event-meta,
.img-head,
.result-facts {
  display: flex;
  gap: 10px 18px;
  align-items: center;
  flex-wrap: wrap;
}
.event-meta,
.img-head span:first-child,
.result-facts span,
dt {
  font-size: 13px;
  color: var(--sf-text-secondary);
}
.event-meta time {
  margin-left: auto;
}
.result-facts {
  border-block: 1px solid var(--sf-border);
  padding: 16px 0;
  gap: 18px 40px;
}
.result-facts strong {
  display: block;
  font-size: 18px;
  margin-top: 6px;
  font-weight: 600;
}
.img-grid,
.img-card {
  display: grid;
  gap: 12px;
  align-items: start;
}
.has-pictures {
  grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr));
}
.img-head span:first-child {
  width: 62px;
}
.open-image {
  border: 0;
  padding: 0;
  background: transparent;
}
.failed {
  color: var(--sf-danger);
}
.diagnostics {
  padding-top: 14px;
  border-top: 1px solid var(--sf-border);
}
.diagnostics summary {
  cursor: pointer;
  color: var(--sf-primary);
}
dl {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 8px 16px;
}
dd {
  margin: 0;
}
.detail-drawer {
  overflow-wrap: anywhere;
}

.open-link {
  color: var(--sf-primary);
  font-size: 12px;
  font-weight: 500;
}

.full-img {
  width: 100%;
  border-radius: var(--sf-radius-sm);
  border: 1px solid var(--sf-border);
  background: #0f172a;
  cursor: zoom-in;
}
</style>
