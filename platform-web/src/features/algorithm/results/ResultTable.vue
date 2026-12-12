<script setup lang="ts">
/* global ResizeObserver, HTMLDivElement */
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { ElButton, ElEmpty, ElTable, ElTableColumn, vLoading } from 'element-plus'
import { formatDateTime } from '../../../utils/dateTime'
import { evidenceLabels, resultKindLabel, resultType, score, type ResultTableRow } from './model'
import { useThumbnailDirective } from './thumbnail'

const props = defineProps<{
  rows: ResultTableRow[]
  loading: boolean
  emptyText: string
  showDetails?: boolean
}>()
const emit = defineEmits<{
  'open-image': [row: ResultTableRow]
  'open-detail': [row: ResultTableRow]
}>()
const failures = ref(new Set<string>())
const vThumbnail = useThumbnailDirective()

// The results view and the task drawer share this table but have different available widths.
const container = ref<HTMLDivElement>()
const compact = ref(false)
let observer: ResizeObserver | undefined
onMounted(() => {
  if (!container.value || typeof ResizeObserver === 'undefined') return
  observer = new ResizeObserver(([entry]) => {
    if (entry && entry.contentRect.width > 0) compact.value = entry.contentRect.width < 710
  })
  observer.observe(container.value)
})
onBeforeUnmount(() => observer?.disconnect())

watch(
  () => props.rows,
  () => failures.value.clear(),
)
</script>

<template>
  <div ref="container" class="results-container">
    <ElTable v-loading="loading" :data="rows" row-key="eventId" border>
      <template #empty>
        <span v-if="loading">正在加载结果…</span>
        <slot v-else name="empty"><ElEmpty :image-size="54" :description="emptyText" /></slot>
      </template>
      <ElTableColumn :label="compact ? '检测结果' : '结果类型'" min-width="132">
        <template #default="{ row }">
          <div class="result-tags">
            <span v-if="row.resultKind" :class="{ 'alarm-label': row.resultKind === 'ALARM' }">{{
              resultKindLabel(row.resultKind)
            }}</span>
            <span v-if="row.runMode === 'SHADOW'" class="trial-label">试运行</span>
          </div>
          <strong>{{ resultType(row.reasonCode, row.scenarioName) }}</strong>
          <div v-if="compact" class="compact-context">
            <span>{{ row.cameraName }} · {{ row.taskName }}</span>
            <time :datetime="row.observedAt">{{ formatDateTime(row.observedAt) }}</time>
            <span>置信度 {{ score(row.confidence) }}</span>
          </div>
        </template>
      </ElTableColumn>
      <ElTableColumn label="标注图" width="104">
        <template #default="{ row }">
          <button
            v-if="row.annotatedImageUrl && !failures.has(row.eventId)"
            class="result-thumb"
            type="button"
            :aria-label="'查看标注图 ' + row.cameraName"
            @click="emit('open-image', row as ResultTableRow)"
          >
            <img
              v-thumbnail="row.annotatedImageUrl"
              alt="标注图"
              @error="failures.add(row.eventId)"
            />
          </button>
          <span v-else class="image-status">{{
            failures.has(row.eventId)
              ? '读取失败'
              : (evidenceLabels[row.annotatedState] ?? '标注图不可用')
          }}</span>
          <ElButton
            v-if="compact && showDetails"
            type="primary"
            plain
            class="detail-action"
            @click="emit('open-detail', row as ResultTableRow)"
            >详情</ElButton
          >
        </template>
      </ElTableColumn>
      <ElTableColumn v-if="!compact" label="发生时间" min-width="156">
        <template #default="{ row }">{{ formatDateTime(row.observedAt) }}</template>
      </ElTableColumn>
      <ElTableColumn
        v-if="!compact"
        prop="cameraName"
        label="相机"
        min-width="112"
        show-overflow-tooltip
      />
      <ElTableColumn
        v-if="!compact"
        prop="taskName"
        label="任务"
        min-width="132"
        show-overflow-tooltip
      />
      <ElTableColumn v-if="!compact" label="置信度" width="90">
        <template #default="{ row }">{{ score(row.confidence) }}</template>
      </ElTableColumn>
      <ElTableColumn v-if="!compact && showDetails" label="操作" fixed="right" width="72">
        <template #default="{ row }">
          <ElButton link type="primary" @click="emit('open-detail', row as ResultTableRow)">
            详情
          </ElButton>
        </template>
      </ElTableColumn>
    </ElTable>
  </div>
</template>

<style scoped>
.results-container {
  min-width: 0;
  width: 100%;
}
.compact-context {
  display: grid;
  overflow-wrap: anywhere;
  margin-top: 4px;
  color: var(--sf-text-secondary);
}
.detail-action {
  width: 100%;
  margin-top: 8px;
}

.result-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.alarm-label {
  color: var(--sf-danger);
  font-weight: 600;
}
.trial-label {
  padding: 0 6px;
  color: #8c470b;
  border-radius: 4px;
  background: var(--sf-warning-soft);
  font-weight: 600;
}
.result-thumb {
  display: block;
  width: 80px;
  height: 50px;
  padding: 0;
  overflow: hidden;
  border: 0;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-muted);
  cursor: zoom-in;
}

.result-thumb img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.image-status {
  color: var(--el-text-color-secondary);
  font-size: var(--sf-fs-sub);
}
</style>
