<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElEmpty,
  ElInput,
  ElMessage,
  ElMessageBox,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { Plus, Refresh, Search } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import AccountDialog, { type NodeAccountItem } from './AccountDialog.vue'

const items = ref<NodeAccountItem[]>([])
const total = ref(0)
const loading = ref(false)
const actionBusy = ref(false)
const error = ref('')
const lastSuccess = ref('')

const keyword = ref('')
const roleFilter = ref('')
const statusFilter = ref('')
const selectedRows = ref<NodeAccountItem[]>([])

const dialogMode = ref<'create' | 'edit' | 'password' | null>(null)
const dialogAccount = ref<NodeAccountItem | null>(null)

const revokeTargets = computed(() =>
  selectedRows.value.filter((row) => !row.isSelf).map((row) => row.id),
)
const unlockTargets = computed(() =>
  selectedRows.value.filter((row) => row.status === 'locked').map((row) => row.id),
)

function asAccount(row: unknown): NodeAccountItem {
  return row as NodeAccountItem
}

function statusLabel(status: string): string {
  if (status === 'locked') return '已锁定'
  if (status === 'disabled') return '已禁用'
  return '正常'
}

function statusTone(status: string): 'success' | 'danger' | 'warning' {
  if (status === 'locked') return 'danger'
  if (status === 'disabled') return 'warning'
  return 'success'
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const res = await requestJson<{ items: NodeAccountItem[]; total: number }>(
      '/node/api/accounts/',
      {
        params: {
          q: keyword.value.trim() || undefined,
          role: roleFilter.value || undefined,
          status: statusFilter.value || undefined,
        },
      },
    )
    lastSuccess.value = new Date().toLocaleTimeString("zh-CN", {hour12:false})
    items.value = res.items
    total.value = res.total
    selectedRows.value = []
  } catch (err) {
    error.value = lastSuccess.value ? '更新失败，当前显示 ' + lastSuccess.value + ' 的查询结果。' : errorText(err, '暂时无法读取账号，请刷新重试。')
  } finally {
    loading.value = false
  }
}

function openCreate(): void {
  dialogAccount.value = null
  dialogMode.value = 'create'
}

function openEdit(row: NodeAccountItem): void {
  dialogAccount.value = row
  dialogMode.value = 'edit'
}

function openResetPassword(row: NodeAccountItem): void {
  dialogAccount.value = row
  dialogMode.value = 'password'
}

async function revokeSessions(ids: number[]): Promise<void> {
  if (!ids.length || actionBusy.value) return
  try {
    await ElMessageBox.confirm(`确认撤销选中的 ${ids.length} 个账号登录会话吗？`, '撤销会话', {
      confirmButtonText: '确认撤销',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  actionBusy.value = true
  try {
    const res = await requestJson<{ count: number }>(
      '/node/api/accounts/actions/revoke-sessions/',
      {
        method: 'POST',
        body: { ids },
      },
    )
    ElMessage.success(`已撤销 ${res.count} 个账号的会话`)
    await load()
  } catch (err) {
    error.value = errorText(err, '撤销会话失败', 'write')
  } finally {
    actionBusy.value = false
  }
}

async function unlockAccounts(ids: number[]): Promise<void> {
  if (!ids.length || actionBusy.value) return
  actionBusy.value = true
  try {
    const res = await requestJson<{ count: number }>('/node/api/accounts/actions/unlock/', {
      method: 'POST',
      body: { ids },
    })
    ElMessage.success(`已解除 ${res.count} 个账号的登录锁定`)
    await load()
  } catch (err) {
    error.value = errorText(err, '解除锁定失败', 'write')
  } finally {
    actionBusy.value = false
  }
}

function onDialogSaved(): void {
  dialogMode.value = null
  dialogAccount.value = null
  void load()
}

onMounted(() => void load())
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <ElInput
          v-model="keyword"
          size="small"
          placeholder="搜索账号名"
          clearable
          style="width: 176px"
          @keyup.enter="load"
          @clear="load"
        />
        <ElSelect
          v-model="roleFilter"
          size="small"
          placeholder="全部角色"
          clearable
          style="width: 120px"
          @change="load"
        >
          <ElOption label="管理员" value="admin" />
          <ElOption label="只读" value="viewer" />
        </ElSelect>
        <ElSelect
          v-model="statusFilter"
          size="small"
          placeholder="全部状态"
          clearable
          style="width: 120px"
          @change="load"
        >
          <ElOption label="正常" value="active" />
          <ElOption label="已锁定" value="locked" />
          <ElOption label="已禁用" value="disabled" />
        </ElSelect>
        <ElButton size="small" :icon="Search" @click="load">查询</ElButton>
      </div>

      <div class="sf-toolbar-group">
        <span v-if="lastSuccess" class="sf-count-pill">共 {{ total }} 个账号</span>
        <ElButton size="small" type="primary" :icon="Plus" @click="openCreate">新增账号</ElButton>
        <ElButton
          size="small"
          :disabled="!revokeTargets.length || actionBusy"
          @click="revokeSessions(revokeTargets)"
        >
          撤销会话
        </ElButton>
        <ElButton
          size="small"
          :disabled="!unlockTargets.length || actionBusy"
          @click="unlockAccounts(unlockTargets)"
        >
          解除锁定
        </ElButton>
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section v-if="lastSuccess || !error" class="sf-card">
      <ElTable
        v-loading="loading"
        :data="items"
        border
        row-key="id"
        style="width: 100%"
        @selection-change="(rows: NodeAccountItem[]) => (selectedRows = rows)"
      >
        <template #empty>
          <ElEmpty v-if="!loading" :image-size="56" description="暂无符合条件的节点账号" />
        </template>
        <ElTableColumn
          type="selection"
          width="46"
          align="center"
          :selectable="(row: NodeAccountItem) => !row.isSelf"
        />
        <ElTableColumn label="账号" min-width="140">
          <template #default="{ row }">
            <span class="sf-mono">{{ asAccount(row).username }}</span>
            <ElTag v-if="asAccount(row).isSelf" size="small" effect="plain" class="self-tag">
              当前
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="角色" width="104" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              effect="plain"
              :type="asAccount(row).isSuperuser ? 'primary' : 'info'"
            >
              {{ asAccount(row).role }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="账号状态" width="104" align="center">
          <template #default="{ row }">
            <ElTag size="small" effect="plain" :type="statusTone(asAccount(row).status)">
              {{ statusLabel(asAccount(row).status) }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="会话状态" width="104" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              effect="plain"
              :type="asAccount(row).online ? 'success' : 'info'"
            >
              {{ asAccount(row).online ? '在线' : '离线' }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="最近登录" width="172">
          <template #default="{ row }">{{ asAccount(row).lastLogin || '—' }}</template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <ElButton
                link
                type="primary"
                :disabled="asAccount(row).isSelf"
                @click="openEdit(asAccount(row))"
              >
                编辑
              </ElButton>
              <ElButton
                link
                type="primary"
                :disabled="asAccount(row).isSelf"
                @click="openResetPassword(asAccount(row))"
              >
                重置密码
              </ElButton>
              <ElButton
                v-if="asAccount(row).status === 'locked'"
                link
                type="warning"
                @click="unlockAccounts([asAccount(row).id])"
              >
                解锁
              </ElButton>
            </div>
          </template>
        </ElTableColumn>
      </ElTable>
    </section>

    <AccountDialog
      v-if="dialogMode"
      :mode="dialogMode"
      :account="dialogAccount"
      @close="dialogMode = null"
      @saved="onDialogSaved"
    />
  </div>
</template>

<style scoped>
.self-tag {
  margin-left: 6px;
}

.row-actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}
</style>
