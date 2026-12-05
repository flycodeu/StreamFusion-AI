<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  ElButton,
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
import FilterBar from '../../components/ui/FilterBar.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import TableActions from '../../components/table/TableActions.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import RequestError from '../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { usePageScope } from '../../composables/usePageScope'
import { formatDateTime } from '../../utils/dateTime'
import { labelOf } from '../../utils/display'
import { batchForceLogoutOnlineUsers, forceLogoutOnlineUser, getOnlineUsersPage } from './api/api'
import type { OnlineUserItem } from './api/types'
import { formatSessionDuration, regionTypeLabels } from './labels'

const query = reactive({
  page: 1,
  size: 20,
  keyword: '',
  sourceIp: '',
  regionType: '',
})

const rows = ref<OnlineUserItem[]>([])
const total = ref(0)
const selection = ref<OnlineUserItem[]>([])
const acting = ref(false)
const actionError = ref<unknown>(null)
const { loading, error, run } = useAsyncLoader()
const captureScope = usePageScope()

const displayError = computed(() => actionError.value ?? error.value)
const selectedCount = computed(() => selection.value.length)

const asItem = (value: unknown): OnlineUserItem => value as OnlineUserItem
const selectableRow = (row: unknown): boolean => asItem(row).canForceLogout

function departmentTitle(item: OnlineUserItem): string {
  return item.departments.map((dept) => dept.name).join('、')
}

function departmentSummary(item: OnlineUserItem): string {
  if (!item.departments.length) return '—'
  if (item.departments.length === 1) return item.departments[0].name
  return `${item.departments[0].name} +${item.departments.length - 1}`
}

async function load(): Promise<void> {
  actionError.value = null
  selection.value = []
  await run(
    () =>
      getOnlineUsersPage({
        page: query.page,
        size: query.size,
        keyword: query.keyword.trim() || undefined,
        sourceIp: query.sourceIp.trim() || undefined,
        regionType: query.regionType || undefined,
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
  Object.assign(query, { keyword: '', sourceIp: '', regionType: '' })
  search()
}

function handleSelectionChange(items: unknown[]): void {
  selection.value = items.map(asItem).filter((item) => item.canForceLogout)
}

async function forceLogoutOne(item: OnlineUserItem): Promise<void> {
  if (!item.canForceLogout || acting.value) return
  try {
    await ElMessageBox.confirm(
      `确认强制下线账号「${item.username}」（来源 IP：${item.sourceIp}）？下线后该会话需重新登录。`,
      '强制下线确认',
      {
        type: 'warning',
        confirmButtonText: '确认强退',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }

  acting.value = true
  actionError.value = null
  const inScope = captureScope()
  try {
    await forceLogoutOnlineUser(item)
    if (!inScope()) return
    ElMessage.success(`已强制下线 ${item.username}`)
    await load()
  } catch (cause) {
    if (inScope()) actionError.value = cause
  } finally {
    if (inScope()) acting.value = false
  }
}

async function batchForceLogout(): Promise<void> {
  if (!selection.value.length || acting.value) return
  const targets = selection.value.slice(0, 50)
  try {
    await ElMessageBox.confirm(
      `确认批量强制下线选中的 ${targets.length} 个在线账号？下线后相应会话将立即失效。`,
      '批量强制下线确认',
      {
        type: 'warning',
        confirmButtonText: '确认强退',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }

  acting.value = true
  actionError.value = null
  const inScope = captureScope()
  try {
    const result = await batchForceLogoutOnlineUsers(
      targets.map((item) => ({ userId: item.userId, version: item.userVersion })),
    )
    if (!inScope()) return
    const okCount = result.succeededUserIds.length
    const failCount = result.failedItems.length
    if (failCount === 0) {
      ElMessage.success(`已成功强制下线 ${okCount} 个账号`)
    } else if (okCount > 0) {
      ElMessage.warning(
        `成功强退 ${okCount} 个，${failCount} 个失败（${result.failedItems[0].message}）`,
      )
    } else {
      ElMessage.error(result.failedItems[0]?.message || '批量强退失败，请刷新后重试')
    }
    await load()
  } catch (cause) {
    if (inScope()) actionError.value = cause
  } finally {
    if (inScope()) acting.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="content-page">
    <FilterBar :loading="loading" @search="search" @reset="reset">
      <ElFormItem label="账号/昵称">
        <ElInput v-model="query.keyword" class="search-field" placeholder="账号或昵称" clearable />
      </ElFormItem>
      <ElFormItem label="登录 IP">
        <ElInput
          v-model="query.sourceIp"
          class="search-field"
          placeholder="来源 IP 地址"
          clearable
        />
      </ElFormItem>
      <ElFormItem label="来源区域">
        <ElSelect v-model="query.regionType" class="status-field" placeholder="全部区域" clearable>
          <ElOption
            v-for="(label, key) in regionTypeLabels"
            :key="key"
            :label="label"
            :value="key"
          />
        </ElSelect>
      </ElFormItem>
    </FilterBar>

    <RequestError :error="displayError" />

    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton
          type="danger"
          plain
          :disabled="!selectedCount || acting"
          :loading="acting"
          @click="batchForceLogout"
        >
          批量强退{{ selectedCount ? ` (${selectedCount})` : '' }}
        </ElButton>
      </template>
      <template #tools>
        <span class="sf-count-pill">当前在线 {{ total }} 人</span>
        <ElButton :loading="loading" :disabled="acting" @click="load">刷新</ElButton>
      </template>

      <ElTable
        v-loading="loading"
        :data="rows"
        row-key="sessionRecordId"
        border
        empty-text="暂无在线用户"
        @selection-change="handleSelectionChange"
      >
        <ElTableColumn type="selection" width="46" :selectable="selectableRow" />
        <ElTableColumn label="会话编号" width="185" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ asItem(row).sessionRecordId }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="登录账号" min-width="190">
          <template #default="{ row }">
            <div class="online-user-cell">
              <span class="online-user-cell__name" :title="asItem(row).username">{{
                asItem(row).username
              }}</span>
              <span v-if="asItem(row).nickname" class="online-user-cell__nick">{{
                asItem(row).nickname
              }}</span>
              <ElTag v-if="asItem(row).isCurrentUser" size="small" type="primary" effect="plain">
                当前会话
              </ElTag>
              <ElTag v-if="asItem(row).isSuperAdmin" size="small" type="warning" effect="plain">
                超管
              </ElTag>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="所属部门" min-width="140">
          <template #default="{ row }">
            <ElTooltip
              v-if="asItem(row).departments.length > 1"
              :content="departmentTitle(asItem(row))"
              placement="top"
            >
              <span>{{ departmentSummary(asItem(row)) }}</span>
            </ElTooltip>
            <span v-else>{{ departmentSummary(asItem(row)) }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="登录 IP" width="145" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ asItem(row).sourceIp }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="来源位置" min-width="145" show-overflow-tooltip>
          <template #default="{ row }">{{
            asItem(row).region || labelOf(regionTypeLabels, asItem(row).regionType)
          }}</template>
        </ElTableColumn>
        <ElTableColumn prop="browser" label="浏览器" width="115" show-overflow-tooltip />
        <ElTableColumn prop="os" label="操作系统" width="120" show-overflow-tooltip />
        <ElTableColumn label="状态" width="82" align="center">
          <template #default>
            <ElTag size="small" type="success" effect="plain">在线</ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="登录时间" min-width="165">
          <template #default="{ row }">{{ formatDateTime(asItem(row).loginAt) }}</template>
        </ElTableColumn>
        <ElTableColumn label="最后活跃 / 在线时长" min-width="180">
          <template #default="{ row }">
            <div class="activity-cell">
              <span>{{ formatDateTime(asItem(row).lastActivityAt) }}</span>
              <span class="activity-cell__dur">{{
                formatSessionDuration(asItem(row).durationSeconds)
              }}</span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          width="88"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
        >
          <template #default="{ row }">
            <TableActions compact>
              <ElButton
                link
                type="danger"
                :disabled="!asItem(row).canForceLogout || acting"
                @click="forceLogoutOne(asItem(row))"
              >
                强退
              </ElButton>
            </TableActions>
          </template>
        </ElTableColumn>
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
  </div>
</template>

<style scoped>
.online-user-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.online-user-cell__name {
  font-weight: 600;
  color: var(--sf-text-primary);
}

.online-user-cell__nick {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.activity-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.activity-cell__dur {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}
</style>
