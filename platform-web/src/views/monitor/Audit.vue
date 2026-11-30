<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  ElButton,
  ElDatePicker,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTabPane,
  ElTabs,
  ElTag,
  vLoading,
} from 'element-plus'
import { getAuditPage } from '../../api/audit/api'
import type { AuditEntry } from '../../api/audit/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { moduleNames, actionNames, resultNames } from '../../features/audit/labels'
import TablePanel from '../../components/table/TablePanel.vue'
import TableActions from '../../components/table/TableActions.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useColumns } from '../../composables/table/useColumns'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { formatDateTime } from '../../utils/dateTime'
import { labelOf } from '../../utils/display'
import IpBlockPanel from '../../features/security/IpBlockPanel.vue'
import { sessionState } from '../../session/state'
import AuditDetailDrawer from '../../features/audit/AuditDetailDrawer.vue'
import RetentionDialog from '../../features/audit/RetentionDialog.vue'
import ExportDialog from '../../features/audit/ExportDialog.vue'
import { normalizedTraceId, referenceName } from '../../features/audit/presentation'

defineOptions({ name: 'SystemAudit' })
const activeTab = ref('log')
const retentionOpen = ref(false)
const exportOpen = ref(false)
const query = reactive({
  page: 1,
  size: 20,
  user: '',
  action: '',
  module: '',
  result: '',
  traceId: '',
})
const traceError = ref('')
const timeRange = ref<string[]>([])
const rows = ref<AuditEntry[]>([])
const total = ref(0)
const { loading, error, run: runLoad } = useAsyncLoader()
const drawer = ref(false)
const detailDrawer = ref<InstanceType<typeof AuditDetailDrawer> | null>(null)

const exportFilter = computed(() => ({
  ...query,
  startTime: utc(timeRange.value?.[0]),
  endTime: utc(timeRange.value?.[1]),
}))

const columnOptions = [
  { key: 'user', label: '操作人' },
  { key: 'module', label: '模块' },
  { key: 'action', label: '动作' },
  { key: 'target', label: '操作对象' },
  { key: 'result', label: '结果' },
  { key: 'time', label: '操作时间' },
  { key: 'trace', label: '请求标识' },
]
const columns = useColumns(
  'audit',
  ['user', 'module', 'action', 'target', 'result', 'time'],
  columnOptions.map((item) => item.key),
)

function actor(row: AuditEntry): string {
  return referenceName(
    row.actor,
    row.nickname || row.username || (row.actorId ? `账号ID ${row.actorId}` : '未登录'),
  )
}
function target(row: AuditEntry): string {
  return referenceName(row.target, row.targetId ? `ID ${row.targetId}` : '—')
}
const asEntry = (value: unknown): AuditEntry => value as AuditEntry
function utc(value?: string): string | undefined {
  return value ? new Date(`${value.replace(' ', 'T')}+08:00`).toISOString() : undefined
}

async function load(): Promise<void> {
  traceError.value =
    query.traceId && !normalizedTraceId(query.traceId) ? '请输入完整的32位请求标识' : ''
  if (traceError.value) return
  await runLoad(
    () =>
      getAuditPage({
        page: query.page,
        size: query.size,
        user: query.user.trim() || undefined,
        action: query.action.trim().toUpperCase() || undefined,
        module: query.module || undefined,
        result: query.result || undefined,
        traceId: normalizedTraceId(query.traceId) || undefined,
        startTime: utc(timeRange.value?.[0]),
        endTime: utc(timeRange.value?.[1]),
      }),
    (result) => {
      rows.value = result.items
      total.value = result.total
    },
  )
}

function search(): void {
  query.page = 1
  void load()
}
function reset(): void {
  Object.assign(query, { user: '', action: '', module: '', result: '', traceId: '' })
  traceError.value = ''
  timeRange.value = []
  search()
}
async function showDetail(id: string): Promise<void> {
  await detailDrawer.value?.openDetail(id)
}
function relatedOperations(traceId: string): void {
  const normalized = normalizedTraceId(traceId)
  if (!normalized) return
  Object.assign(query, {
    page: 1,
    user: '',
    action: '',
    module: '',
    result: '',
    traceId: normalized,
  })
  timeRange.value = []
  drawer.value = false
  void load()
}

onMounted(load)
watch(activeTab, (value) => {
  drawer.value = false
  if (value === 'log') void load()
})
watch(
  () => sessionState.me?.isSuperAdmin,
  (allowed) => {
    if (!allowed) activeTab.value = 'log'
  },
)
</script>

<template>
  <div class="content-page">
    <ElTabs v-if="sessionState.me?.isSuperAdmin" v-model="activeTab">
      <ElTabPane label="操作记录" name="log" />
      <ElTabPane label="IP封禁" name="ip" />
    </ElTabs>
    <IpBlockPanel v-if="activeTab === 'ip' && sessionState.me?.isSuperAdmin" />
    <template v-else>
      <RetentionDialog
        v-if="retentionOpen && sessionState.me?.isSuperAdmin"
        @close="retentionOpen = false"
      />
      <ExportDialog v-if="exportOpen" :filter="exportFilter" @close="exportOpen = false" />
      <FilterBar :loading="loading" @search="search" @reset="reset">
        <ElFormItem label="操作人"
          ><ElInput
            v-model="query.user"
            class="search-field"
            placeholder="当前账号/昵称或ID"
            clearable
        /></ElFormItem>
        <ElFormItem label="动作"
          ><ElSelect
            v-model="query.action"
            class="search-field"
            placeholder="选择或输入动作"
            filterable
            allow-create
            default-first-option
            clearable
            ><ElOption
              v-for="(name, key) in actionNames"
              :key="key"
              :label="name"
              :value="key" /></ElSelect
        ></ElFormItem>
        <ElFormItem label="模块"
          ><ElSelect v-model="query.module" class="status-field" placeholder="全部模块" clearable
            ><ElOption
              v-for="(name, key) in moduleNames"
              :key="key"
              :label="name"
              :value="key" /></ElSelect
        ></ElFormItem>
        <ElFormItem label="结果"
          ><ElSelect v-model="query.result" class="status-field" placeholder="全部结果" clearable
            ><ElOption
              v-for="(name, key) in resultNames"
              :key="key"
              :label="name"
              :value="key" /></ElSelect
        ></ElFormItem>
        <ElFormItem label="操作时间（UTC+8）"
          ><ElDatePicker
            v-model="timeRange"
            type="datetimerange"
            value-format="YYYY-MM-DD HH:mm:ss"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
        /></ElFormItem>
        <ElFormItem label="请求标识" :error="traceError"
          ><ElInput
            v-model="query.traceId"
            class="search-field"
            placeholder="完整请求标识"
            maxlength="32"
            clearable
        /></ElFormItem>
      </FilterBar>
      <RequestError :error="error" />
      <TablePanel :initial-loading="loading && !rows.length">
        <template #actions>
          <ElButton @click="exportOpen = true">导出与记录</ElButton>
          <ElButton v-if="sessionState.me?.isSuperAdmin" @click="retentionOpen = true"
            >保留策略</ElButton
          >
        </template>
        <template #tools
          ><ElButton :loading="loading" @click="load">刷新</ElButton
          ><ColumnPicker v-model="columns" :options="columnOptions"
        /></template>
        <ElTable v-loading="loading" :data="rows" row-key="id" border empty-text="暂无操作记录">
          <ElTableColumn
            v-if="columns.includes('user')"
            label="操作人"
            min-width="150"
            show-overflow-tooltip
            ><template #default="{ row }">{{ actor(asEntry(row)) }}</template></ElTableColumn
          >
          <ElTableColumn v-if="columns.includes('module')" label="模块" min-width="95"
            ><template #default="{ row }">{{
              labelOf(moduleNames, row.module)
            }}</template></ElTableColumn
          >
          <ElTableColumn
            v-if="columns.includes('action')"
            label="动作"
            min-width="150"
            show-overflow-tooltip
            ><template #default="{ row }">{{
              labelOf(actionNames, row.action)
            }}</template></ElTableColumn
          >
          <ElTableColumn
            v-if="columns.includes('target')"
            label="操作对象"
            min-width="200"
            show-overflow-tooltip
            ><template #default="{ row }">{{ target(asEntry(row)) }}</template></ElTableColumn
          >
          <ElTableColumn v-if="columns.includes('result')" label="结果" width="90"
            ><template #default="{ row }"
              ><ElTag
                :type="
                  row.result === 'SUCCESS'
                    ? 'success'
                    : row.result === 'DENIED'
                      ? 'warning'
                      : 'danger'
                "
                effect="plain"
                >{{ labelOf(resultNames, row.result) }}</ElTag
              ></template
            ></ElTableColumn
          >
          <ElTableColumn v-if="columns.includes('time')" label="操作时间" min-width="175"
            ><template #default="{ row }">{{
              formatDateTime(row.createdAt)
            }}</template></ElTableColumn
          >
          <ElTableColumn
            v-if="columns.includes('trace')"
            prop="traceId"
            label="请求标识"
            min-width="220"
            show-overflow-tooltip
          />
          <ElTableColumn
            label="操作"
            width="80"
            fixed="right"
            class-name="table-actions-column"
            :resizable="false"
            ><template #default="{ row }"
              ><TableActions compact
                ><ElButton link type="primary" @click="showDetail(row.id)"
                  >详情</ElButton
                ></TableActions
              ></template
            ></ElTableColumn
          >
        </ElTable>
        <template #footer>
          <StandardPagination
            v-model:page="query.page"
            v-model:size="query.size"
            :total="total"
            @change="load"
          />
        </template>
      </TablePanel>
      <AuditDetailDrawer ref="detailDrawer" v-model="drawer" @related="relatedOperations" />
    </template>
  </div>
</template>
