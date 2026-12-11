<script setup lang="ts">
import { ref, watch } from 'vue'
import {
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElDrawer,
  ElImageViewer,
  ElSkeleton,
} from 'element-plus'
import JsonInspector from '../../../components/feedback/JsonInspector.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { formatDateTime } from '../../../utils/dateTime'
import { getResult } from './api'
import { evidenceLabels, resultType, score, type ResultDetail } from './model'

const props = defineProps<{ eventId: string }>()
const emit = defineEmits<{ close: [] }>()
const data = ref<ResultDetail | null>(null)
const imageFailed = ref(false)
const imageKey = ref(0)
const previewOpen = ref(false)
const { loading, error, run } = useAsyncLoader()
function load() {
  data.value = null
  imageFailed.value = false
  previewOpen.value = false
  imageKey.value++
  return run(
    () => getResult(props.eventId),
    (r) => {
      data.value = r
    },
  )
}
watch(() => props.eventId, load, { immediate: true })
</script>
<template>
  <ElDrawer
    :key="eventId"
    :model-value="true"
    title="识别结果详情"
    size="min(850px, 96vw)"
    @update:model-value="(open) => !open && emit('close')"
  >
    <RequestError v-if="error" :error="error" /><ElButton v-if="error" @click="load"
      >重新加载</ElButton
    >
    <ElSkeleton v-if="loading" animated :rows="4" />
    <template v-if="data">
      <div class="detail-image">
        <img
          v-if="data.annotatedImageUrl && !imageFailed"
          :key="imageKey"
          :src="data.annotatedImageUrl"
          alt="事件标注大图"
          class="detail-image__zoomable"
          @click="previewOpen = true"
          @error="imageFailed = true"
        />
        <span v-else>{{
          imageFailed ? '标注图读取失败' : (evidenceLabels[data.annotatedState] ?? '标注图不可用')
        }}</span>
        <ElButton
          v-if="imageFailed || data.annotatedState === 'PENDING'"
          link
          type="primary"
          @click="load"
          >重新查看</ElButton
        >
      </div>
      <ElDescriptions border :column="2">
        <ElDescriptionsItem :label="data.resultKind === 'RECOGNITION' ? '识别类型' : '异常类型'">{{
          resultType(data.reasonCode, data.scenarioName)
        }}</ElDescriptionsItem>
        <ElDescriptionsItem label="置信度">{{ score(data.confidence) }}</ElDescriptionsItem>
        <ElDescriptionsItem label="发生时间">{{
          formatDateTime(data.observedAt)
        }}</ElDescriptionsItem>
        <ElDescriptionsItem label="相机">{{ data.cameraName }}</ElDescriptionsItem>
        <ElDescriptionsItem label="任务">{{ data.taskName }}</ElDescriptionsItem>
        <ElDescriptionsItem v-if="data.output" label="识别内容" :span="2">
          <JsonInspector :value="data.output.data" />
        </ElDescriptionsItem>
      </ElDescriptions>
      <details class="advanced-info">
        <summary>高级信息</summary>
        <JsonInspector :value="data" :initially-expanded="false" />
      </details>
    </template>
    <ElImageViewer
      v-if="previewOpen && data?.annotatedImageUrl && !imageFailed"
      :url-list="[data.annotatedImageUrl]"
      teleported
      hide-on-click-modal
      @close="previewOpen = false"
    />
  </ElDrawer>
</template>
<style scoped>
.detail-image {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 96px;
  gap: 8px;
  margin-bottom: 16px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-muted);
}
.detail-image img {
  display: block;
  max-width: 100%;
  max-height: 50vh;
  object-fit: contain;
}
.detail-image__zoomable {
  cursor: zoom-in;
}
:deep(.el-descriptions__content) {
  overflow-wrap: anywhere;
}
.advanced-info {
  margin-top: 16px;
}
.advanced-info summary {
  padding: 8px 0;
  cursor: pointer;
  font-weight: 600;
}
</style>
