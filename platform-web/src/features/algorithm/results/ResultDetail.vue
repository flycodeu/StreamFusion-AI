<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton, ElDrawer, ElImageViewer, ElSkeleton } from 'element-plus'
import JsonInspector from '../../../components/feedback/JsonInspector.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { formatDateTime } from '../../../utils/dateTime'
import { getResult } from './api'
import AlarmVideoPlayer from './AlarmVideoPlayer.vue'
import { resultFields } from './output'
import { evidenceLabels, resultKindLabel, resultType, score, type ResultDetail } from './model'

const props = defineProps<{ eventId: string }>()
const emit = defineEmits<{ close: [] }>()
const data = ref<ResultDetail | null>(null)
const fields = computed(() => resultFields(data.value?.output ?? null))
const showAllFields = ref(false)
const imageFailed = ref(false)
const imageKey = ref(0)
const previewOpen = ref(false)
const { loading, error, run } = useAsyncLoader()
function load() {
  data.value = null
  showAllFields.value = false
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
    <RequestError v-if="error" :error="error" action="加载结果详情" @retry="load" />
    <ElSkeleton v-if="loading" animated :rows="4" />
    <template v-if="data">
      <div class="result-heading">
        <h2>{{ resultType(data.reasonCode, data.scenarioName) }}</h2>
        <span :class="data.resultKind === 'ALARM' ? 'alarm' : 'kind'">{{
          resultKindLabel(data.resultKind)
        }}</span>
        <span v-if="data.runMode === 'SHADOW'" class="trial">试运行</span>
      </div>
      <div class="result-context">
        <span>{{ data.cameraName }}</span>
        <time :datetime="data.observedAt">{{ formatDateTime(data.observedAt) }}</time>
      </div>
      <section v-if="fields.length" aria-label="识别内容" class="output">
        <dl>
          <div v-for="(field, index) in showAllFields ? fields : fields.slice(0, 8)" :key="index">
            <dt>{{ field.label }}</dt>
            <dd>{{ field.value }}</dd>
          </div>
        </dl>
        <ElButton
          v-if="fields.length > 8"
          link
          type="primary"
          :aria-expanded="showAllFields"
          @click="showAllFields = !showAllFields"
        >
          {{ showAllFields ? '收起' : `查看全部 ${fields.length} 项` }}
        </ElButton>
      </section>
      <p v-else-if="data.resultKind === 'RECOGNITION'">这条记录暂无识别内容。</p>
      <div class="detail-image">
        <button
          v-if="data.annotatedImageUrl && !imageFailed"
          type="button"
          aria-label="放大标注图"
          class="detail-image__zoomable"
          @click="previewOpen = true"
        >
          <img
            :key="imageKey"
            :src="data.annotatedImageUrl"
            alt="事件标注大图"
            @error="imageFailed = true"
          />
        </button>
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
      <div class="result-context">
        <span>任务 {{ data.taskName }}</span
        ><span>置信度 {{ score(data.confidence) }}</span>
      </div>
      <AlarmVideoPlayer v-if="data.video" :key="data.eventId" :video="data.video" @refresh="load" />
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
.result-heading,
.result-context {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
  overflow-wrap: anywhere;
  margin-bottom: 12px;
}
.result-heading h2 {
  color: var(--sf-text-primary);
  margin: 0;
  font-size: var(--sf-fs-page);
}
.result-heading span {
  border-radius: 5px;
  padding: 3px 9px;
  font-size: var(--sf-fs-sub);
  font-weight: 600;
}
.kind {
  color: var(--sf-primary-active);
  background: var(--sf-primary-soft);
}
.alarm {
  color: var(--sf-danger);
  background: var(--sf-danger-soft);
}
.trial {
  color: #8c470b;
  background: var(--sf-warning-soft);
}
.result-context {
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-body);
}
.output {
  padding: 14px 18px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  margin-bottom: 16px;
}
.output dl {
  margin: 0;
  display: grid;
  gap: 12px;
  grid-template-columns: repeat(auto-fit, minmax(min(180px, 100%), 1fr));
  overflow-wrap: anywhere;
}
.output dt {
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
}
.output dd {
  margin: 4px 0 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
  white-space: pre-wrap;
}
.output button {
  margin-top: 12px;
}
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
  background: transparent;
  border: none;
  padding: 0;
  max-width: 100%;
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
