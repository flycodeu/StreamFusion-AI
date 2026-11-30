<script setup lang="ts">
import {
  userStatusLabel,
  userStatusTone,
  userStatusOptions,
} from '../../features/user/presentation'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElButton,
  ElDialog,
  ElFormItem,
  ElInput,
  ElMessage,
  ElDropdown,
  ElDropdownMenu,
  ElDropdownItem,
  ElOption,
  ElSelect,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import * as api from '../../api/user/api'
import type { DepartmentOption } from '../../api/departments/types'
import type { RoleOption } from '../../api/roles/types'
import type { UserCredentialResult, UserSummary } from '../../api/user/types'
import { ApiRequestError } from '../../lib/http/error'
import RequestError from '../../components/feedback/RequestError.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import { useColumns } from '../../composables/table/useColumns'
import LoginRecordTable from '../../features/login-records/LoginRecordTable.vue'
import UserEditorDialog from '../../features/user/UserEditorDialog.vue'
import PasswordResultDialog, {
  type PasswordResultItem,
} from '../../features/user/PasswordResultDialog.vue'
import { refreshIdentity } from '../../session/session'
import { sessionState } from '../../session/state'
import { formatDateTime } from '../../utils/dateTime'
import TablePanel from '../../components/table/TablePanel.vue'
import TableActions from '../../components/table/TableActions.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useTableSelection } from '../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { confirmDanger } from '../../utils/confirm'

defineOptions({ name: 'SystemUser' })

const router = useRouter()
const route = useRoute()
const columns = useColumns('users', [
  'username',
  'nickname',
  'status',
  'loginRestriction',
  'departments',
  'roles',
])
const rows = ref<UserSummary[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const keyword = ref('')
const status = ref<number | null>(null)
const deleting = ref(false)
const forcingLogout = ref<string[]>([])
const { loading, error, captureScope, revision, run: runLoad } = useAsyncLoader()
const editorDialog = ref<InstanceType<typeof UserEditorDialog> | null>(null)
const loginRecordsUser = ref<UserSummary | null>(null)
const loginRecordsDialog = ref(false)
const roleOptions = ref<RoleOption[]>([])
const departmentOptions = ref<DepartmentOption[]>([])
const asUser = (row: unknown): UserSummary => row as UserSummary
const { selectedRows, singleSelected, setSelection, clearSelection } =
  useTableSelection<UserSummary>()
const resetCandidates = computed(() =>
  selectedRows.value.filter((user) => !isProtectedAccount(user)),
)
const resetting = ref(false)
const statusChanging = ref<string[]>([])
const resultDialog = ref(false)
const resultTitle = ref('密码重置结果')
const passwordResults = ref<PasswordResultItem[]>([])

let detailSequence = 0
let optionsLoaded = false

function isProtectedAccount(row: UserSummary): boolean {
  return (
    row.id === sessionState.me?.user.id || row.roles.some((role) => role.code === 'SUPER_ADMIN')
  )
}

function canManageRelations(row: UserSummary): boolean {
  return !!sessionState.me?.isSuperAdmin || !row.roles.some((role) => role.code === 'SUPER_ADMIN')
}

function canEdit(row: UserSummary): boolean {
  return canManageRelations(row)
}

async function load(): Promise<void> {
  await runLoad(
    () =>
      api.getUsers({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        status: typeof status.value === 'number' ? status.value : undefined,
      }),
    (result) => {
      rows.value = result.items
      clearSelection()
      total.value = result.total
    },
  )
}

function search(): void {
  page.value = 1
  void load()
}

function resetSearch(): void {
  keyword.value = ''
  status.value = null
  search()
}

function refresh(): void {
  optionsLoaded = false
  void load()
}

async function ensureOptions(): Promise<void> {
  if (optionsLoaded) return
  const [options, roles] = await Promise.all([api.getDepartmentOptions(), api.getRoleOptions()])
  departmentOptions.value = options
  roleOptions.value = roles
  optionsLoaded = true
}

function editSelected(): void {
  if (singleSelected.value && canEdit(singleSelected.value)) void openEdit(singleSelected.value)
}

async function openCreate(): Promise<void> {
  const current = ++detailSequence
  const inScope = captureScope()
  error.value = null
  try {
    await ensureOptions()
    if (current !== detailSequence || !inScope()) return
  } catch (cause) {
    if (current === detailSequence && inScope()) error.value = cause
    return
  }
  editorDialog.value?.openEditor(null)
}

async function openEdit(row: UserSummary): Promise<void> {
  const current = ++detailSequence
  const inScope = captureScope()
  error.value = null
  try {
    const [user] = await Promise.all([api.getUser(row.id), ensureOptions()])
    if (current !== detailSequence || !inScope()) return
    editorDialog.value?.openEditor(user)
  } catch (cause) {
    if (current === detailSequence && inScope()) error.value = cause
  }
}

async function onUserSaved(payload: {
  created: UserCredentialResult | null
  editsOwnRoles: boolean
}): Promise<void> {
  const inScope = captureScope()
  if (payload.created) {
    resultTitle.value = '用户创建成功'
    passwordResults.value = [successfulPasswordResult(payload.created)]
    resultDialog.value = true
  }
  if (payload.editsOwnRoles) {
    await refreshIdentity()
    if (inScope()) {
      await router.replace({
        path: route.path,
        query: route.query,
        hash: route.hash,
        force: true,
      })
    }
  }
  if (inScope()) await load()
}

async function changeStatus(row: UserSummary, enabled: boolean): Promise<void> {
  if (isProtectedAccount(row) || statusChanging.value.includes(row.id) || resetting.value) return
  const inScope = captureScope()
  const current = revision()
  statusChanging.value.push(row.id)
  error.value = null
  try {
    const updated = await api.changeUserStatus(row, enabled)
    if (!inScope()) return
    if (
      current === revision() &&
      typeof status.value === 'number' &&
      status.value !== updated.status &&
      rows.value.length === 1 &&
      rows.value[0]?.id === row.id &&
      page.value > 1
    )
      page.value--
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    statusChanging.value = statusChanging.value.filter((id) => id !== row.id)
  }
}

async function forceLogout(row: UserSummary): Promise<void> {
  if (isProtectedAccount(row) || forcingLogout.value.includes(row.id)) return
  const inScope = captureScope()
  forcingLogout.value.push(row.id)
  try {
    const confirmed = await confirmDanger(
      `将结束账号「${row.username}」的当前登录，对方会收到登出提示。账号仍可重新登录。`,
      '强制登出',
      '确认登出',
    )
    if (!confirmed || !inScope()) return
    error.value = null
    await api.forceLogoutUser(row)
    if (!inScope()) return
    ElMessage.success('已强制登出')
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    forcingLogout.value = forcingLogout.value.filter((id) => id !== row.id)
  }
}

function successfulPasswordResult(user: UserCredentialResult): PasswordResultItem {
  return {
    id: user.id,
    username: user.username,
    success: true,
    temporaryPassword: user.temporaryPassword,
    error: null,
  }
}

async function resetPasswords(users: UserSummary[]): Promise<void> {
  const targets = users.filter((user) => !isProtectedAccount(user))
  if (!targets.length || resetting.value) return
  const inScope = captureScope()
  resetting.value = true
  try {
    const confirmed = await confirmDanger(
      `确认重置 ${targets.length} 个用户的密码？`,
      '重置密码',
      '确认重置',
    )
    if (!confirmed || !inScope()) return
    passwordResults.value = []
    for (const user of targets) {
      if (!inScope()) return
      try {
        const result = await api.resetUserPassword(user)
        if (!inScope()) return
        passwordResults.value.push(successfulPasswordResult(result))
      } catch (cause) {
        if (!inScope()) return
        passwordResults.value.push({
          id: user.id,
          username: user.username,
          success: false,
          temporaryPassword: null,
          error: cause,
        })
        if (cause instanceof ApiRequestError && cause.status === 401) break
      }
    }
    resultTitle.value = '密码重置结果'
    resultDialog.value = true
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    resetting.value = false
  }
}

async function remove(row: UserSummary): Promise<void> {
  if (deleting.value) return
  const inScope = captureScope()
  const current = revision()
  deleting.value = true
  try {
    if (!(await confirmDanger(`删除用户“${row.username}”？`, '确认删除')) || !inScope()) return
    await api.deleteUser(row)
    if (!inScope()) return
    if (
      current === revision() &&
      rows.value.length === 1 &&
      rows.value[0]?.id === row.id &&
      page.value > 1
    )
      page.value--
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    deleting.value = false
  }
}

function showLoginRecords(row: UserSummary): void {
  loginRecordsUser.value = row
  loginRecordsDialog.value = true
}

onMounted(load)
</script>

<template>
  <div class="content-page">
    <FilterBar :loading="loading" @search="search" @reset="resetSearch">
      <ElFormItem label="用户"
        ><ElInput v-model="keyword" class="search-field" placeholder="请输入账号或昵称" clearable
      /></ElFormItem>
      <ElFormItem label="状态"
        ><ElSelect v-model="status" class="status-field" placeholder="全部状态" clearable
          ><ElOption
            v-for="option in userStatusOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value" /></ElSelect
      ></ElFormItem>
    </FilterBar>
    <RequestError :error="error" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" :disabled="resetting" @click="openCreate">新建用户</ElButton>
        <ElButton
          :disabled="!resetCandidates.length || loading"
          :loading="resetting"
          @click="resetPasswords(resetCandidates)"
          >批量重置密码</ElButton
        >
        <ElButton
          :disabled="!singleSelected || !canEdit(singleSelected) || loading || resetting"
          @click="editSelected"
          >编辑</ElButton
        >
      </template>
      <template #tools>
        <ElButton :loading="loading" @click="refresh">刷新</ElButton>
        <ColumnPicker
          v-model="columns"
          :options="[
            { key: 'username', label: '账号' },
            { key: 'nickname', label: '昵称' },
            { key: 'status', label: '状态' },
            { key: 'loginRestriction', label: '登录限制' },
            { key: 'departments', label: '部门' },
            { key: 'roles', label: '角色' },
          ]"
        />
      </template>
      <ElTable
        v-loading="loading"
        border
        :data="rows"
        row-key="id"
        style="width: 100%"
        empty-text="暂无用户"
        @selection-change="setSelection"
      >
        <template #empty>
          <ElEmpty
            :image-size="64"
            :description="
              error
                ? '用户列表读取失败'
                : keyword || status !== null
                  ? '未找到符合条件的用户'
                  : '暂无用户'
            "
          >
            <ElButton v-if="error" @click="load">重新加载</ElButton>
            <ElButton v-else-if="keyword || status !== null" @click="resetSearch"
              >重置筛选</ElButton
            >
            <ElButton v-else type="primary" @click="openCreate">新建用户</ElButton>
          </ElEmpty>
        </template>
        <ElTableColumn
          type="selection"
          width="48"
          align="center"
          :selectable="(row: UserSummary) => !isProtectedAccount(row) && !resetting"
        />
        <ElTableColumn
          v-if="columns.includes('username')"
          prop="username"
          label="账号"
          min-width="145"
        />
        <ElTableColumn
          v-if="columns.includes('nickname')"
          prop="nickname"
          label="昵称"
          min-width="130"
        />
        <ElTableColumn v-if="columns.includes('status')" label="状态" width="100"
          ><template #default="{ row }"
            ><ElTag :type="userStatusTone(row.status)" effect="plain">{{
              userStatusLabel(row.status)
            }}</ElTag></template
          ></ElTableColumn
        >
        <ElTableColumn v-if="columns.includes('loginRestriction')" label="登录限制" min-width="195">
          <template #default="{ row }">
            <div v-if="row.loginRestricted" class="restriction-cell">
              <ElTag type="warning" effect="plain">登录受限</ElTag>
              <span>至 {{ formatDateTime(row.lockedUntil) }}</span>
            </div>
            <span v-else>—</span>
          </template>
        </ElTableColumn>
        <ElTableColumn
          v-if="columns.includes('departments')"
          label="部门"
          min-width="160"
          show-overflow-tooltip
          ><template #default="{ row }">{{
            asUser(row)
              .departments.map((item) => item.name)
              .join('、') || '—'
          }}</template></ElTableColumn
        >
        <ElTableColumn
          v-if="columns.includes('roles')"
          label="角色"
          min-width="160"
          show-overflow-tooltip
          ><template #default="{ row }">{{
            row.roles.map((item: RoleOption) => item.name).join('、') || '—'
          }}</template></ElTableColumn
        >
        <ElTableColumn
          label="操作"
          width="150"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
          ><template #default="{ row }"
            ><TableActions compact>
              <ElButton
                link
                type="primary"
                :disabled="!canEdit(asUser(row)) || resetting"
                @click="openEdit(asUser(row))"
                >编辑</ElButton
              >
              <ElDropdown trigger="click" class="table-action-end">
                <ElButton
                  link
                  type="primary"
                  :disabled="resetting || deleting || forcingLogout.includes(row.id)"
                  >更多 ▾</ElButton
                >
                <template #dropdown>
                  <ElDropdownMenu>
                    <ElDropdownItem
                      :disabled="!canManageRelations(asUser(row)) || resetting"
                      @click="showLoginRecords(asUser(row))"
                      >登录记录</ElDropdownItem
                    >
                    <ElDropdownItem
                      :disabled="
                        isProtectedAccount(asUser(row)) ||
                        resetting ||
                        statusChanging.includes(row.id)
                      "
                      @click="changeStatus(asUser(row), row.status === 2)"
                    >
                      {{ row.status === 2 ? '启用账号' : '停用账号' }}
                    </ElDropdownItem>
                    <ElDropdownItem
                      :disabled="isProtectedAccount(asUser(row)) || forcingLogout.includes(row.id)"
                      @click="forceLogout(asUser(row))"
                      >强制登出</ElDropdownItem
                    >
                    <ElDropdownItem
                      divided
                      :disabled="isProtectedAccount(asUser(row)) || deleting"
                      @click="remove(asUser(row))"
                      ><span class="danger-action">删除用户</span></ElDropdownItem
                    >
                  </ElDropdownMenu>
                </template>
              </ElDropdown>
            </TableActions></template
          ></ElTableColumn
        >
      </ElTable>
      <template #footer>
        <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
      </template>
    </TablePanel>
    <ElDialog
      v-model="loginRecordsDialog"
      :title="`${loginRecordsUser?.nickname || loginRecordsUser?.username || ''} · 登录记录`"
      width="1120px"
      class="management-dialog"
      align-center
      destroy-on-close
    >
      <LoginRecordTable
        v-if="loginRecordsDialog && loginRecordsUser"
        :user-id="loginRecordsUser.id"
      />
    </ElDialog>
    <UserEditorDialog
      ref="editorDialog"
      :department-options="departmentOptions"
      :role-options="roleOptions"
      @saved="onUserSaved"
    />
    <PasswordResultDialog
      v-model="resultDialog"
      :title="resultTitle"
      :results="passwordResults"
      @closed="passwordResults = []"
    />
  </div>
</template>

<style scoped>
.restriction-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
}
.danger-action {
  color: var(--el-color-danger);
}
</style>
