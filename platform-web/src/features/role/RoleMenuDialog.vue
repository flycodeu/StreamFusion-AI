<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { ElButton, ElDialog, ElTag, ElTree } from 'element-plus'
import * as api from './api/api'
import type { Role, RoleMenuNode, RoleMenus } from './api/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'

const emit = defineEmits<{ saved: []; loadError: [cause: unknown] }>()

const open = ref(false)
const roleMenus = ref<RoleMenus | null>(null)
const menuRole = ref<Role | null>(null)
const saving = ref(false)
const formError = ref<unknown>(null)
const treeRef = ref<InstanceType<typeof ElTree> | null>(null)
const captureScope = usePageScope()
let menuSequence = 0

interface MenuCheckboxNode extends Omit<RoleMenuNode, 'children'> {
  disabled: boolean
  children: MenuCheckboxNode[]
}

function pageIds(nodes: RoleMenuNode[]): string[] {
  return nodes.flatMap((node) => [
    ...(node.type === 'PAGE' && !node.superAdminOnly ? [node.id] : []),
    ...pageIds(node.children),
  ])
}

function menuTree(nodes: RoleMenuNode[], ancestorsEnabled = true): MenuCheckboxNode[] {
  return nodes.map((node) => {
    const effectiveEnabled = ancestorsEnabled && node.enabled
    const children = menuTree(node.children, effectiveEnabled)
    const superAdminOnly = !!node.superAdminOnly
    return {
      ...node,
      superAdminOnly,
      disabled:
        node.type === 'PAGE'
          ? superAdminOnly ||
            (!effectiveEnabled && !roleMenus.value?.selectedPageIds.includes(node.id))
          : children.every((child) => child.disabled),
      children,
    }
  })
}

async function openMenus(role: Role): Promise<void> {
  const current = ++menuSequence
  const inScope = captureScope()
  formError.value = null
  emit('loadError', null)
  try {
    const menus = await api.getRoleMenus(role.id)
    if (current !== menuSequence || !inScope()) return
    menuRole.value = role
    roleMenus.value = menus
    open.value = true
    await nextTick()
    if (current === menuSequence && inScope()) treeRef.value?.setCheckedKeys(menus.selectedPageIds)
  } catch (cause) {
    if (current === menuSequence && inScope()) emit('loadError', cause)
  }
}

async function saveMenus(): Promise<void> {
  if (!roleMenus.value || !menuRole.value || saving.value) return
  saving.value = true
  const inScope = captureScope()
  formError.value = null
  try {
    const allowed = new Set(pageIds(roleMenus.value.tree))
    const selected = (treeRef.value?.getCheckedKeys() ?? [])
      .map(String)
      .filter((id) => allowed.has(id))
    await api.setRoleMenus(menuRole.value.id, roleMenus.value.version, selected)
    if (!inScope()) return
    open.value = false
    emit('saved')
  } catch (cause) {
    if (inScope()) formError.value = cause
  } finally {
    if (inScope()) saving.value = false
  }
}

defineExpose({ openMenus })
</script>

<template>
  <ElDialog
    v-model="open"
    :title="`配置页面 · ${menuRole?.name || ''}`"
    width="600px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <RequestError :error="formError" />
    <div v-if="roleMenus" class="role-menu-tree-box">
      <ElTree
        ref="treeRef"
        :data="menuTree(roleMenus.tree)"
        node-key="id"
        :props="{ label: 'name', children: 'children', disabled: 'disabled' }"
        show-checkbox
        default-expand-all
      >
        <template #default="{ data }">
          <span class="role-menu-node">
            <span class="role-menu-node__name" :class="{ 'is-super-only': data.superAdminOnly }">{{
              data.name
            }}</span>
            <ElTag v-if="data.superAdminOnly" size="small" type="info" effect="plain">仅超管</ElTag>
          </span>
        </template>
      </ElTree>
    </div>
    <template #footer
      ><ElButton :disabled="saving" @click="open = false">取消</ElButton
      ><ElButton type="primary" :loading="saving" @click="saveMenus">保存</ElButton></template
    >
  </ElDialog>
</template>

<style scoped>
.role-menu-tree-box {
  max-height: 400px;
  overflow-y: auto;
  padding: 10px 12px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
}
.role-menu-tree-box :deep(.el-tree) {
  background: transparent;
}
.role-menu-node {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.role-menu-node__name.is-super-only {
  color: var(--sf-text-muted);
}
</style>
