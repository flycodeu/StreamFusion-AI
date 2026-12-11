<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElDrawer,
  ElImageViewer,
} from 'element-plus'
import { scenarioLabel } from '../tasks/localTypes'
import {
  IMAGE_STORAGE_STATE,
  imageStateText,
  platformStateLabel,
  type EventRecordItem,
} from './eventStates'

const props = defineProps<{
  item: EventRecordItem | null
  canViewRaw: boolean
  retryingImageId: string | null
}>()

const emit = defineEmits<{
  close: []
  retryImage: [imageId: string]
}>()

const previewIndex = ref<number | null>(null)

const previewUrls = computed(() => {
  const urls: string[] = []
  if (props.item?.annotatedImage?.available && props.item.annotatedImage.url) {
    urls.push(props.item.annotatedImage.url)
  }
  if (props.canViewRaw && props.item?.rawImage?.available && props.item.rawImage.url) {
    urls.push(props.item.rawImage.url)
  }
  return urls
})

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
    :title="`${item?.resultKind === 'RECOGNITION' ? '识别详情' : '告警详情'} · ${item?.taskName ?? ''}`"
    size="min(760px, 95vw)"
    destroy-on-close
    @close="emit('close')"
  >
    <div v-if="item" class="detail-drawer">
      <ElDescriptions :column="2" border size="small">
        <ElDescriptionsItem label="事件 ID" :span="2">
          <span class="sf-mono">{{ item.eventId }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="来源">
          {{ item.sourceType === 'LOCAL' ? '节点本地任务' : '平台下发任务' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="触发时间">
          <span class="sf-mono">{{ item.observedAt }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="任务名称">
          {{ item.taskName }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="设备 / 相机">
          {{
            [item.deviceName, item.cameraName]
              .filter((v, i, arr) => Boolean(v) && arr.indexOf(v) === i)
              .join(' / ') || '—'
          }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="任务标识 / 版本">
          <span class="sf-mono">{{ item.assignmentId }} · v{{ item.taskVersion }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="运行 ID">
          <span class="sf-mono">{{ item.runId }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="分析场景">
          {{ scenarioLabel(item.scenarioCode) }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="原因 / 置信度">
          <span class="sf-mono">
            {{ item.reasonCode || '—' }} · {{ (item.confidence * 100).toFixed(1) }}%
          </span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="模型摘要">
          <span class="sf-mono">{{ item.modelDigestShort || '—' }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="留存 / 上报">
          {{ platformStateLabel(item.platformState) }}
        </ElDescriptionsItem>
        <ElDescriptionsItem v-if="item.output" label="识别内容" :span="2">
          <pre class="result-output">{{ JSON.stringify(item.output.data, null, 2) }}</pre>
        </ElDescriptionsItem>
      </ElDescriptions>

      <div class="img-grid">
        <div class="img-card">
          <div class="img-head">
            <span>标注图（{{ imageStateText(item.annotatedImage, item.saveAnnotatedImage) }}）</span>
            <div class="img-head-actions">
              <ElButton
                v-if="item.annotatedImage?.storageState === IMAGE_STORAGE_STATE.FAILED"
                link
                type="primary"
                size="small"
                :loading="retryingImageId === item.annotatedImage.imageId"
                @click="emit('retryImage', item.annotatedImage.imageId)"
              >
                重试上传
              </ElButton>
              <a
                v-if="item.annotatedImage?.available && item.annotatedImage.url"
                :href="item.annotatedImage.url"
                target="_blank"
                rel="noopener"
                class="open-link"
              >
                新窗口打开
              </a>
            </div>
          </div>
          <p v-if="item.annotatedImage?.lastError" class="img-error-note sf-mono">
            {{ item.annotatedImage.lastError }}
          </p>
          <img
            v-if="item.annotatedImage?.available && item.annotatedImage.url"
            :src="item.annotatedImage.url"
            alt="标注图"
            title="点击放大查看"
            class="full-img"
            @click="openPreview(item.annotatedImage.url)"
          />
          <div v-else class="img-placeholder">
            {{ imageStateText(item.annotatedImage, item.saveAnnotatedImage) }}
            <span v-if="item.annotatedImage?.lastError" class="sf-mono">
              （{{ item.annotatedImage.lastError }}）
            </span>
          </div>
        </div>

        <div class="img-card">
          <div class="img-head">
            <span>原图（{{ imageStateText(item.rawImage, item.saveRawImage) }}）</span>
            <div class="img-head-actions">
              <ElButton
                v-if="canViewRaw && item.rawImage?.storageState === IMAGE_STORAGE_STATE.FAILED"
                link
                type="primary"
                size="small"
                :loading="retryingImageId === item.rawImage.imageId"
                @click="emit('retryImage', item.rawImage.imageId)"
              >
                重试上传
              </ElButton>
              <a
                v-if="canViewRaw && item.rawImage?.available && item.rawImage.url"
                :href="item.rawImage.url"
                target="_blank"
                rel="noopener"
                class="open-link"
              >
                新窗口打开
              </a>
            </div>
          </div>
          <p v-if="canViewRaw && item.rawImage?.lastError" class="img-error-note sf-mono">
            {{ item.rawImage.lastError }}
          </p>
          <img
            v-if="canViewRaw && item.rawImage?.available && item.rawImage.url"
            :src="item.rawImage.url"
            alt="触发原图"
            title="点击放大查看"
            class="full-img"
            @click="openPreview(item.rawImage.url)"
          />
          <div v-else class="img-placeholder">
            <template v-if="!canViewRaw && item.saveRawImage">原图仅限节点管理员查看</template>
            <template v-else>
              {{ imageStateText(item.rawImage, item.saveRawImage) }}
              <span v-if="item.rawImage?.lastError" class="sf-mono">
                （{{ item.rawImage.lastError }}）
              </span>
            </template>
          </div>
        </div>
      </div>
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

.img-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: 12px;
}

.img-card {
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.img-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
  font-weight: 600;
}

.img-head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.img-error-note {
  margin: 0;
  font-size: 11.5px;
  color: var(--sf-danger);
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

.img-placeholder {
  min-height: 140px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--sf-text-secondary);
  font-size: 13px;
  border: 1px dashed var(--sf-border-strong);
  border-radius: var(--sf-radius-sm);
  padding: 12px;
  text-align: center;
}
</style>
