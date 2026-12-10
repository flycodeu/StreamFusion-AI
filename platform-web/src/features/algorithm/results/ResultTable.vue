<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElButton, ElEmpty, ElTable, ElTableColumn, vLoading } from 'element-plus'
import { formatDateTime } from '../../../utils/dateTime'
import { evidenceLabels, resultType, score, type ResultTableRow } from './model'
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

watch(
  () => props.rows,
  () => failures.value.clear(),
)
</script>

<template>
  <ElTable v-loading="loading" :data="rows" row-key="eventId" border>
    <template #empty>
      <ElEmpty :image-size="54" :description="emptyText" />
    </template>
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
      </template>
    </ElTableColumn>
    <ElTableColumn label="发生时间" min-width="156">
      <template #default="{ row }">{{ formatDateTime(row.observedAt) }}</template>
    </ElTableColumn>
    <ElTableColumn prop="cameraName" label="相机" min-width="112" show-overflow-tooltip />
    <ElTableColumn prop="taskName" label="任务" min-width="132" show-overflow-tooltip />
    <ElTableColumn label="异常类型" min-width="110" show-overflow-tooltip>
      <template #default="{ row }">{{ resultType(row.reasonCode, row.scenarioName) }}</template>
    </ElTableColumn>
    <ElTableColumn label="置信度" width="90">
      <template #default="{ row }">{{ score(row.confidence) }}</template>
    </ElTableColumn>
    <ElTableColumn v-if="showDetails" label="操作" fixed="right" width="72">
      <template #default="{ row }">
        <ElButton link type="primary" @click="emit('open-detail', row as ResultTableRow)">
          详情
        </ElButton>
      </template>
    </ElTableColumn>
  </ElTable>
</template>

<style scoped>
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
