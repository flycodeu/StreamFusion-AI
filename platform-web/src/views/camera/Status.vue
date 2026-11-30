<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import {
  ElButton,
  ElFormItem,
  ElInput,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  vLoading,
} from 'element-plus'
import type {
  ObservationFilter,
  StatusChannel,
  StatusLayer,
  StatusProfile,
  StatusSearch,
} from '../../api/camera-status/types'
import RequestError from '../../components/feedback/RequestError.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import PlanDialog from '../../features/camera-status/PlanDialog.vue'
import { observationLabels } from '../../features/camera-status/presentation'
import StatusCard from '../../features/camera-status/StatusCard.vue'
import StatusDetailDialog from '../../features/camera-status/StatusDetailDialog.vue'
import StatusOverviewBar from '../../features/camera-status/StatusOverviewBar.vue'
import { useStatusPage } from '../../features/camera-status/useStatusPage'
import { ApiRequestError } from '../../lib/http/error'

defineOptions({ name: 'CameraStatus' })
const route = useRoute()
const name = ref('')
const observation = ref<ObservationFilter | null>(null)
const layer = ref<StatusLayer>('CONTROL')
const query = shallowRef<StatusSearch>({ page: 1, size: 20, layer: 'CONTROL' })
const drawerOpen = ref(false)
const plansOpen = ref(false)
const detailDialog = ref<InstanceType<typeof StatusDetailDialog> | null>(null)

watch(
  () => [route?.query.name, route?.query.observation] as const,
  ([value, result]) => {
    name.value = typeof value === 'string' ? value : ''
    observation.value = result === 'FAILED' ? 'FAILED' : null
    search()
  },
  { immediate: true },
)

const { rows, result, summary, total, loading, error, paused, refresh } = useStatusPage(
  query,
  computed(() => !drawerOpen.value && !plansOpen.value),
)

const capacityHint = computed(() =>
  error.value instanceof ApiRequestError && error.value.code === 'CONFLICT'
    ? '请缩小相机搜索范围；仍失败时提供请求标识给管理员核对码流数量与授权配置。'
    : '',
)

function search(): void {
  query.value = {
    page: 1,
    size: query.value.size,
    layer: layer.value,
    name: name.value.trim() || undefined,
    observation: observation.value || undefined,
  }
}

function reset(): void {
  name.value = ''
  observation.value = null
  search()
}

function changeLayer(value: string | number | boolean | undefined): void {
  if (value !== 'CONTROL' && value !== 'MEDIA') return
  layer.value = value
  observation.value = null
  search()
}

function changePage(page: number, size = query.value.size): void {
  query.value = { ...query.value, page: size === query.value.size ? page : 1, size }
}

function showDiagnostic(channel: StatusChannel, profile: StatusProfile): void {
  detailDialog.value?.selectTarget(channel, profile.streamProfileId)
}
</script>

<template>
  <div class="content-page camera-status-page">
    <FilterBar class="status-search" :loading="loading && !result" @search="search" @reset="reset">
      <ElFormItem label="检查类型">
        <ElRadioGroup :model-value="layer" aria-label="检查类型" @update:model-value="changeLayer">
          <ElRadioButton value="CONTROL">相机连接</ElRadioButton>
          <ElRadioButton value="MEDIA">视频检查</ElRadioButton>
        </ElRadioGroup>
      </ElFormItem>
      <ElFormItem label="相机">
        <ElInput
          v-model="name"
          class="search-field"
          placeholder="搜索相机名称 / IP"
          clearable
          maxlength="128"
        />
      </ElFormItem>
      <ElFormItem label="最近检查结果">
        <ElSelect
          v-model="observation"
          class="observation-field"
          clearable
          placeholder="全部结果（含历史）"
        >
          <ElOption
            v-for="(label, value) in observationLabels"
            :key="value"
            :value="value"
            :label="label"
          />
        </ElSelect>
      </ElFormItem>
    </FilterBar>
    <RequestError :error="error" />
    <p v-if="capacityHint" class="capacity-hint" role="alert">{{ capacityHint }}</p>
    <StatusOverviewBar :layer="layer" :summary="summary" />
    <TablePanel :initial-loading="loading && !result">
      <template #actions
        ><ElButton type="primary" @click="plansOpen = true">巡检任务</ElButton></template
      >
      <template #tools>
        <ElButton :loading="loading && !result" @click="refresh">刷新</ElButton>
      </template>
      <div v-loading="loading && !result" class="camera-card-grid" :aria-busy="loading">
        <StatusCard
          v-for="channel in rows"
          :key="channel.deviceId"
          :channel="channel"
          :layer="query.layer"
          @details="showDiagnostic"
        />
        <p v-if="!rows.length && !loading" class="empty-list">
          {{ error ? '状态未读取，请重试刷新' : result ? '暂无符合条件的相机' : '状态未读取' }}
        </p>
      </div>
      <p v-if="paused" class="read-paused" role="status">已暂停读取检查进度，请点击“刷新”。</p>
      <template #footer>
        <StandardPagination
          :page="query.page"
          :size="query.size"
          :total="total"
          :disabled="!result"
          @update:page="changePage($event)"
          @update:size="changePage(1, $event)"
        />
      </template>
    </TablePanel>
    <PlanDialog v-if="plansOpen" @close="plansOpen = false" @changed="refresh" />
    <StatusDetailDialog ref="detailDialog" v-model="drawerOpen" :layer="query.layer" />
  </div>
</template>

<style scoped>
.camera-status-page {
  min-width: 0;
}
.status-search .observation-field {
  width: 185px;
}
.capacity-hint {
  margin: 8px 0 16px;
  color: var(--text-secondary);
  font-size: 13px;
}
.camera-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 275px), 1fr));
  gap: 14px;
  align-items: stretch;
  min-height: 100px;
}
.empty-list {
  grid-column: 1 / -1;
  margin: 0;
  padding: 28px 16px;
  text-align: center;
  color: var(--text-secondary);
  font-size: 14px;
}
.read-paused {
  margin: 16px 0 0;
  color: var(--text-secondary);
  font-size: 13px;
}
@media (max-width: 520px) {
  .status-search {
    padding: 12px;
    gap: 10px;
  }
  .status-search :deep(.el-form-item) {
    width: 100%;
    margin-right: 0;
    flex: 1 1 100%;
  }
  .status-search :deep(.el-form-item:not(:last-child)) {
    flex-basis: 100%;
  }
  .status-search :deep(.el-form-item__content),
  .status-search :deep(.el-input),
  .status-search :deep(.el-select) {
    width: 100%;
  }
}
</style>
