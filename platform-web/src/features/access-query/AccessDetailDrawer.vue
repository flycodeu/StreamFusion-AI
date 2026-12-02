<!-- Read-only drawer showing role-to-user/page or page-to-user/role membership diagnostics. -->
<script setup lang="ts">
import {
  ElButton,
  ElDrawer,
  ElRadioButton,
  ElRadioGroup,
  ElTable,
  ElTableColumn,
  vLoading,
} from 'element-plus'
import type {
  PageOverview,
  PageRole,
  PageUser,
  RoleOverview,
  RolePage,
  UserIdentity,
} from './api/types'
import { eligibilityText, reasonText } from './presentation'
import RequestError from '../../components/feedback/RequestError.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'

defineProps<{
  modelValue: boolean
  detailRole: RoleOverview | null
  detailPage: PageOverview | null
  detailTab: 'users' | 'pages' | 'roles'
  detailCurrent: number
  detailTotal: number
  detailLoading: boolean
  detailError: unknown
  roleUsers: UserIdentity[]
  rolePages: RolePage[]
  pageUsers: PageUser[]
  pageRoles: PageRole[]
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'update:detailTab': [value: 'users' | 'pages' | 'roles']
  'update:detailCurrent': [value: number]
  closed: []
  changeTab: []
  retry: []
  pageChange: []
}>()

const asRolePage = (value: unknown) => value as RolePage
const asPageUser = (value: unknown) => value as PageUser
const asPageRole = (value: unknown) => value as PageRole
const asUser = (value: unknown) => value as UserIdentity
</script>

<template>
  <ElDrawer
    :model-value="modelValue"
    class="management-drawer"
    :title="
      detailRole
        ? `${detailRole.role.name} · 角色明细`
        : `${detailPage?.menu.menuPath ?? ''} · 页面明细`
    "
    size="min(760px, 100vw)"
    @update:model-value="emit('update:modelValue', $event)"
    @closed="emit('closed')"
  >
    <div class="detail-heading">
      <ElRadioGroup
        :model-value="detailTab"
        size="small"
        aria-label="明细类型"
        @update:model-value="emit('update:detailTab', $event as 'users' | 'pages' | 'roles')"
        @change="emit('changeTab')"
      >
        <ElRadioButton value="users">账号</ElRadioButton>
        <ElRadioButton v-if="detailRole" value="pages">页面</ElRadioButton>
        <ElRadioButton v-if="detailPage" value="roles">角色</ElRadioButton>
      </ElRadioGroup>
    </div>
    <RequestError :error="detailError" />
    <ElButton v-if="detailError" :loading="detailLoading" @click="emit('retry')">重试</ElButton>
    <ElTable
      v-if="detailRole && detailTab === 'users'"
      v-loading="detailLoading"
      :data="roleUsers"
      border
      :max-height="460"
      empty-text="没有关联账号"
    >
      <ElTableColumn label="账号 / 昵称" min-width="200"
        ><template #default="{ row }"
          ><div>{{ asUser(row).username }}</div>
          <small>{{ asUser(row).nickname || '—' }}</small></template
        ></ElTableColumn
      >
      <ElTableColumn label="账号状态" min-width="140"
        ><template #default="{ row }">{{
          detailRole?.role.status !== 'ENABLED'
            ? '角色已停用'
            : asUser(row).accountUsable
              ? '当前可用'
              : asUser(row).status === 2
                ? '已停用'
                : '需先改密'
        }}</template></ElTableColumn
      >
      <ElTableColumn label="部门" min-width="160"
        ><template #default="{ row }">{{
          asUser(row)
            .departments.map((department) => department.name)
            .join('、') || '—'
        }}</template></ElTableColumn
      >
    </ElTable>
    <ElTable
      v-else-if="detailRole && detailTab === 'pages'"
      v-loading="detailLoading"
      :data="rolePages"
      border
      :max-height="460"
      empty-text="没有获授页面"
    >
      <ElTableColumn label="页面" min-width="220"
        ><template #default="{ row }"
          ><div>{{ asRolePage(row).menu.menuPath }}</div>
          <small>{{ asRolePage(row).menu.path }}</small></template
        ></ElTableColumn
      >
      <ElTableColumn label="当前授予" min-width="150"
        ><template #default="{ row }">{{
          asRolePage(row).grantEffective
            ? '有效'
            : asRolePage(row).blockers.map(reasonText).join('；')
        }}</template></ElTableColumn
      >
    </ElTable>
    <ElTable
      v-else-if="detailPage && detailTab === 'users'"
      v-loading="detailLoading"
      :data="pageUsers"
      border
      :max-height="460"
      empty-text="没有获授账号"
    >
      <ElTableColumn label="账号 / 昵称" min-width="170"
        ><template #default="{ row }"
          ><div>{{ asPageUser(row).user.username }}</div>
          <small>{{ asPageUser(row).user.nickname || '—' }}</small></template
        ></ElTableColumn
      >
      <ElTableColumn label="当前资格" min-width="120"
        ><template #default="{ row }">{{
          eligibilityText(
            asPageUser(row).grantEffective,
            asPageUser(row).accessEligible,
            asPageUser(row).sourceCount,
          )
        }}</template></ElTableColumn
      >
      <ElTableColumn label="部门" min-width="160"
        ><template #default="{ row }">{{
          asPageUser(row)
            .user.departments.map((department) => department.name)
            .join('、') || '—'
        }}</template></ElTableColumn
      >
      <ElTableColumn label="授予角色" min-width="180"
        ><template #default="{ row }"
          >{{
            asPageUser(row)
              .sourcePreview.map((source) => source.name)
              .join('、')
          }}<span v-if="asPageUser(row).sourceCount > asPageUser(row).sourcePreview.length">
            等 {{ asPageUser(row).sourceCount }} 个</span
          ></template
        ></ElTableColumn
      >
    </ElTable>
    <ElTable
      v-else-if="detailPage"
      v-loading="detailLoading"
      :data="pageRoles"
      border
      :max-height="460"
      empty-text="没有获授角色"
    >
      <ElTableColumn label="角色" min-width="170"
        ><template #default="{ row }"
          ><div>{{ asPageRole(row).role.name }}</div>
          <small>{{ asPageRole(row).role.code }}</small></template
        ></ElTableColumn
      >
      <ElTableColumn label="关联用户" min-width="110"
        ><template #default="{ row }">{{ asPageRole(row).userCount }} 人</template></ElTableColumn
      >
      <ElTableColumn label="当前授予" min-width="120"
        ><template #default="{ row }">{{
          asPageRole(row).grantEffective
            ? '有效'
            : asPageRole(row).blockers.map(reasonText).join('；')
        }}</template></ElTableColumn
      >
    </ElTable>
    <StandardPagination
      :page="detailCurrent"
      :size="20"
      :total="detailTotal"
      small
      layout="total, prev, pager, next"
      class="detail-pagination"
      @update:page="emit('update:detailCurrent', $event)"
      @change="emit('pageChange')"
    />
  </ElDrawer>
</template>

<style scoped>
small {
  display: block;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  line-height: 1.6;
}
.detail-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}
.detail-pagination {
  margin-top: 14px;
}
</style>
