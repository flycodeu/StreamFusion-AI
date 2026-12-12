<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElButton,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElFormItem,
  ElInput,
  ElMessage,
  ElMessageBox,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  vLoading,
} from 'element-plus'
import RequestError from '../../components/feedback/RequestError.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import TableActions from '../../components/table/TableActions.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { formatDateTime } from '../../utils/dateTime'
import {
  deleteNode,
  loadNodes,
  probeNode,
  rotateNodeToken,
  type NodeProvision,
  type NodeRow,
} from './api'
import NodeDetail from './NodeDetail.vue'
import NodeEditor from './NodeEditor.vue'
import NodeTokenDialog from './NodeTokenDialog.vue'
import {
  admissionLabel,
  admissionTone,
  connectionLabel,
  connectionTone,
  formatAddress,
  lastProbeLabel,
  probeFeedback,
  formatResourceSummary,
  resourceTooltipText,
  runtimeLabel,
  runtimeTone,
  schedulableLabel,
  reportLabel,
  schedulableTone,
  taskLoadText,
} from './presentation'

defineOptions({ name: 'NodeRegistry' })

const items = ref<NodeRow[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const loadedAt = ref('')
const filtered = ref(false)
const attempted = ref({ page: 1, size: 20 })
const keyword = ref('')
const stateFilter = ref('')

const { run, error, loading } = useAsyncLoader()
const actionError = ref<unknown>(null)
const edit = ref<NodeRow | null>(null)
const showForm = ref(false)
const detail = ref<NodeRow | null>(null)
const provision = ref<NodeProvision | null>(null)
const probingId = ref<string | null>(null)
const rotatingId = ref<string | null>(null)
const deletingId = ref<string | null>(null)
const rowActionBusy = computed(
  () => probingId.value !== null || rotatingId.value !== null || deletingId.value !== null,
)

function asNode(row: unknown): NodeRow {
  return row as NodeRow
}

function capabilitySummary(row: NodeRow): string {
  if (row.connectionState === 'PENDING' && !row.models) return '待接入'
  const modelCount = row.models == null ? '—' : String(row.models.length)
  return `模型 ${modelCount} · 场景 ${row.scenarios.length}`
}

async function load(nextPage = page.value, nextSize = size.value): Promise<void> {
  actionError.value = null
  attempted.value = { page: nextPage, size: nextSize }
  const hasFilter = Boolean(keyword.value.trim() || stateFilter.value)
  await run(
    () =>
      loadNodes({
        page: nextPage,
        size: nextSize,
        keyword: keyword.value.trim() || undefined,
        state: stateFilter.value || undefined,
      }),
    (result) => {
      items.value = result.items
      page.value = nextPage
      size.value = nextSize
      total.value = result.total
      filtered.value = hasFilter
      loadedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
      if (detail.value) {
        detail.value = result.items.find((n) => n.nodeId === detail.value?.nodeId) ?? detail.value
      }
    },
  )
}

function search(): void {
  void load(1, size.value)
}

function resetSearch(): void {
  keyword.value = ''
  stateFilter.value = ''
  void load(1, size.value)
}

function open(row: NodeRow | null): void {
  edit.value = row
  showForm.value = true
}

function onCreated(result: NodeProvision): void {
  showForm.value = false
  edit.value = null
  provision.value = result
  void load(1, size.value)
}

function onUpdated(updated: NodeRow): void {
  showForm.value = false
  edit.value = null
  if (detail.value?.nodeId === updated.nodeId) detail.value = updated
  ElMessage.success('节点信息已更新')
  void load(page.value, size.value)
}

async function handleProbe(nodeId: string): Promise<void> {
  if (probingId.value) return
  probingId.value = nodeId
  actionError.value = null
  try {
    const res = await probeNode(nodeId)
    items.value = items.value.map((n) => (n.nodeId === nodeId ? res.node : n))
    if (detail.value?.nodeId === nodeId) detail.value = res.node
    if (res.probe.reachable) {
      ElMessage.success(probeFeedback(res.probe))
    } else {
      ElMessage.warning(probeFeedback(res.probe))
    }
  } catch (e) {
    actionError.value = e
  } finally {
    probingId.value = null
  }
}

async function handleRotateToken(nodeId: string): Promise<void> {
  if (rotatingId.value) return
  try {
    await ElMessageBox.confirm(
      `重置后原接入凭据立即失效，需在节点 ${nodeId} 更新配置后重新接入。确认继续？`,
      '重置接入凭据',
      { type: 'warning', confirmButtonText: '确认重置', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  rotatingId.value = nodeId
  actionError.value = null
  try {
    const res = await rotateNodeToken(nodeId)
    items.value = items.value.map((n) => (n.nodeId === nodeId ? res.node : n))
    if (detail.value?.nodeId === nodeId) detail.value = res.node
    provision.value = res
  } catch (e) {
    actionError.value = e
  } finally {
    rotatingId.value = null
  }
}

async function handleDelete(row: NodeRow): Promise<void> {
  if (deletingId.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除算法节点「${row.name}」（${row.nodeId}）吗？若存在未停止任务将无法删除。`,
      '删除节点',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  deletingId.value = row.nodeId
  actionError.value = null
  try {
    await deleteNode(row.nodeId)
    if (detail.value?.nodeId === row.nodeId) detail.value = null
    ElMessage.success('节点已删除')
    const nextPage = items.value.length === 1 && page.value > 1 ? page.value - 1 : page.value
    await load(nextPage, size.value)
  } catch (e) {
    actionError.value = e
  } finally {
    deletingId.value = null
  }
}

onMounted(() => void load(1, size.value))
</script>

<template>
  <div class="content-page">
    <FilterBar @search="search" @reset="resetSearch">
      <ElFormItem label="节点">
        <ElInput
          v-model="keyword"
          placeholder="名称、节点 ID 或主机地址"
          clearable
          style="width: 220px"
        />
      </ElFormItem>
      <ElFormItem label="状态">
        <ElSelect v-model="stateFilter" placeholder="全部状态" clearable style="width: 140px">
          <ElOption label="全部状态" value="" />
          <ElOption label="在线" value="ONLINE" />
          <ElOption label="离线" value="OFFLINE" />
          <ElOption label="待接入" value="PENDING" />
        </ElSelect>
      </ElFormItem>
    </FilterBar>

    <RequestError
      v-if="actionError"
      :error="actionError"
      advice="请刷新节点信息，确认当前状态后再操作。"
    />

    <TablePanel>
      <template #actions>
        <ElButton type="primary" @click="open(null)">登记节点</ElButton>
        <span v-if="loadedAt && total > 0" class="sf-count-pill">共 {{ total }} 个节点</span>
      </template>
      <template #tools>
        <ElButton v-if="!error" :loading="loading" @click="load()">刷新</ElButton>
      </template>

      <RequestError
        v-if="error"
        :error="error"
        action="读取算法节点"
        :advice="
          loadedAt ? '更新失败，当前显示 ' + loadedAt + ' 的查询结果。' : '暂时无法读取算法节点。'
        "
        @retry="load(attempted.page, attempted.size)"
      />
      <ElTable
        v-if="!error || items.length"
        v-loading="loading"
        :data="items"
        row-key="nodeId"
        border
        style="width: 100%"
      >
        <template #empty>
          <ElEmpty
            v-if="!loading"
            :image-size="64"
            :description="filtered ? '未找到符合条件的节点' : '尚无已登记的算法节点'"
          >
            <ElButton v-if="filtered" @click="resetSearch">清空筛选</ElButton>
          </ElEmpty>
        </template>

        <ElTableColumn label="节点" min-width="145" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="node-cell">
              <div class="node-cell__head">
                <button
                  type="button"
                  class="node-cell__name-btn"
                  :title="asNode(row).name"
                  @click="detail = asNode(row)"
                >
                  {{ asNode(row).name }}
                </button>
                <ElTag
                  v-if="asNode(row).schedulable !== 'ACTIVE'"
                  :type="schedulableTone(asNode(row).schedulable)"
                  size="small"
                  effect="plain"
                >
                  {{ schedulableLabel(asNode(row).schedulable) }}
                </ElTag>
              </div>
              <span class="table-secondary sf-mono">{{
                asNode(row).host ? formatAddress(asNode(row)) : asNode(row).nodeId
              }}</span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="状态" min-width="128">
          <template #default="{ row }">
            <div class="node-cell">
              <div class="status-row">
                <ElTag
                  :type="connectionTone(asNode(row).connectionState)"
                  effect="plain"
                  size="small"
                >
                  {{ connectionLabel(asNode(row).connectionState) }}
                </ElTag>
                <ElTag
                  :type="asNode(row).reportStatus === 'CURRENT' ? 'success' : 'info'"
                  effect="plain"
                  size="small"
                >
                  {{ reportLabel(asNode(row).reportStatus) }}
                </ElTag>
              </div>
              <span
                v-if="asNode(row).runtime"
                class="table-secondary"
                :class="runtimeTone(asNode(row).runtime) === 'warning' ? 'text-warn' : ''"
              >
                {{ runtimeLabel(asNode(row).runtime) }}
              </span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="连通检测 / 最近心跳" min-width="144">
          <template #default="{ row }">
            <ElTooltip
              v-if="asNode(row).lastProbeOk !== null"
              :content="lastProbeLabel(asNode(row))"
              placement="top"
            >
              <ElTag
                :type="asNode(row).lastProbeOk ? 'success' : 'danger'"
                effect="plain"
                size="small"
              >
                {{ asNode(row).lastProbeOk ? '通过' : '未通过' }}
              </ElTag>
            </ElTooltip>
            <span v-else class="table-secondary">未检测</span>
            <div class="table-secondary">{{ formatDateTime(asNode(row).lastHeartbeatAt) }}</div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="运行负载" min-width="148">
          <template #default="{ row }">
            <div class="node-cell">
              <div class="status-row">
                <span class="sf-mono load-main">{{ taskLoadText(asNode(row)) }}</span>
                <ElTag
                  v-if="
                    asNode(row).connectionState === 'ONLINE' &&
                    !asNode(row).capabilityStale &&
                    asNode(row).admissionStatus
                  "
                  :type="admissionTone(asNode(row).admissionStatus)"
                  effect="plain"
                  size="small"
                >
                  {{ admissionLabel(asNode(row).admissionStatus) }}
                </ElTag>
              </div>
              <span class="table-secondary">{{ capabilitySummary(asNode(row)) }}</span>
              <ElTooltip :content="resourceTooltipText(asNode(row).resources)" placement="top">
                <span class="table-secondary sf-mono load-sub">
                  {{ formatResourceSummary(asNode(row).resources) }}
                </span>
              </ElTooltip>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn
          label="操作"
          width="156"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
        >
          <template #default="{ row }">
            <TableActions compact>
              <ElButton link type="primary" @click="detail = asNode(row)">详情</ElButton>
              <ElButton
                link
                type="primary"
                :disabled="!asNode(row).host || (rowActionBusy && probingId !== asNode(row).nodeId)"
                :loading="probingId === asNode(row).nodeId"
                @click="handleProbe(asNode(row).nodeId)"
                >检测</ElButton
              >
              <ElDropdown trigger="click" class="table-action-end">
                <ElButton link type="primary" :disabled="rowActionBusy">更多 ▾</ElButton>
                <template #dropdown>
                  <ElDropdownMenu>
                    <ElDropdownItem :disabled="rowActionBusy" @click="open(asNode(row))">{{
                      asNode(row).version ? '编辑' : '补录'
                    }}</ElDropdownItem>
                    <ElDropdownItem
                      :disabled="!asNode(row).version || rowActionBusy"
                      @click="handleRotateToken(asNode(row).nodeId)"
                      >重置凭据</ElDropdownItem
                    >
                    <ElDropdownItem
                      divided
                      :disabled="rowActionBusy"
                      @click="handleDelete(asNode(row))"
                      ><span class="danger-action">删除节点</span></ElDropdownItem
                    >
                  </ElDropdownMenu>
                </template>
              </ElDropdown>
            </TableActions>
          </template>
        </ElTableColumn>
      </ElTable>

      <template v-if="total > 0" #footer>
        <StandardPagination :page="page" :size="size" :total="total" @change="load" />
      </template>
    </TablePanel>

    <NodeEditor
      v-if="showForm"
      :row="edit"
      @close="showForm = false"
      @created="onCreated"
      @updated="onUpdated"
    />

    <NodeTokenDialog v-if="provision" :provision="provision" @close="provision = null" />

    <NodeDetail
      v-if="detail"
      :node="detail"
      :probing="probingId === detail.nodeId"
      :rotating="rotatingId === detail.nodeId"
      @close="detail = null"
      @probe="handleProbe"
      @rotate-token="handleRotateToken"
    />
  </div>
</template>

<style scoped>
.node-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.node-cell__head,
.status-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.node-cell__name-btn {
  padding: 0;
  border: 0;
  background: transparent;
  font-weight: 500;
  color: var(--sf-text-primary);
  text-align: left;
  cursor: pointer;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-cell__name-btn:hover {
  color: var(--sf-primary);
}

.load-main {
  font-size: 12px;
  color: var(--sf-text-primary);
}

.load-sub {
  font-size: 11px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.text-warn {
  color: var(--el-color-warning);
}

.danger-action {
  color: var(--el-color-danger);
}
</style>
