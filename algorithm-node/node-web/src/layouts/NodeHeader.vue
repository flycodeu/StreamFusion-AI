<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElBreadcrumb,
  ElBreadcrumbItem,
  ElButton,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElMessage,
  ElTag,
} from 'element-plus'
import { ArrowDown, Download, Expand, Fold } from '@element-plus/icons-vue'
import { sessionState, signOut } from '../session/state'

defineProps<{ collapsed: boolean }>()
const emit = defineEmits<{
  'toggle-sidebar': []
  'open-password': []
}>()

const route = useRoute()
const router = useRouter()
const loggingOut = ref(false)

const breadcrumbs = computed(() => {
  const items = route.meta.breadcrumbs
  return Array.isArray(items) ? items.map(String) : ['节点控制台']
})

const envTagType = computed<'info' | 'warning' | 'danger'>(() => {
  const env = (sessionState.node.environment || '').toLowerCase()
  if (env === 'prod') return 'danger'
  if (env === 'test' || env === 'staging') return 'warning'
  return 'info'
})

const initials = computed(() => {
  const name = sessionState.user?.username ?? 'U'
  return name.slice(0, 1).toUpperCase()
})

function exportDiagnostics(): void {
  const link = document.createElement('a')
  link.href = '/node/api/diagnostics/export/'
  link.rel = 'noopener'
  document.body.appendChild(link)
  link.click()
  link.remove()
}

async function onAccountCommand(command: string): Promise<void> {
  if (command === 'password') {
    emit('open-password')
    return
  }
  if (command === 'logout') {
    if (loggingOut.value) return
    loggingOut.value = true
    try {
      await signOut()
      await router.replace('/login')
    } catch {
      ElMessage.error('退出未完成，请重试')
    } finally {
      loggingOut.value = false
    }
  }
}
</script>

<template>
  <header class="node-topbar">
    <button
      type="button"
      class="toggle-btn"
      :aria-label="collapsed ? '展开侧栏' : '收起侧栏'"
      @click="emit('toggle-sidebar')"
    >
      <Expand v-if="collapsed" />
      <Fold v-else />
    </button>

    <ElBreadcrumb class="breadcrumbs" separator="/">
      <ElBreadcrumbItem v-for="(item, idx) in breadcrumbs" :key="idx">{{ item }}</ElBreadcrumbItem>
    </ElBreadcrumb>

    <div class="topbar-actions">
      <ElTag
        v-if="sessionState.node.platformMode"
        size="small"
        effect="plain"
        :type="sessionState.node.platformMode === '平台同步' ? 'primary' : 'info'"
        class="hide-sm"
      >
        {{ sessionState.node.platformMode }}
      </ElTag>

      <ElTag size="small" :type="envTagType" effect="light" class="hide-sm">
        {{ (sessionState.node.environment || 'local').toUpperCase() }}
      </ElTag>

      <ElButton size="small" :icon="Download" @click="exportDiagnostics">导出诊断</ElButton>

      <ElDropdown trigger="click" @command="onAccountCommand">
        <button type="button" class="account-btn" aria-label="账号菜单">
          <span class="account-avatar">{{ initials }}</span>
          <span class="account-name">{{ sessionState.user?.username || '已登录' }}</span>
          <span class="account-role hide-sm">{{ sessionState.user?.role }}</span>
          <ArrowDown class="chevron" />
        </button>
        <template #dropdown>
          <ElDropdownMenu>
            <ElDropdownItem command="password">修改密码</ElDropdownItem>
            <ElDropdownItem command="logout" divided :disabled="loggingOut">退出登录</ElDropdownItem>
          </ElDropdownMenu>
        </template>
      </ElDropdown>
    </div>
  </header>
</template>

<style scoped>
.node-topbar {
  height: var(--header-height);
  padding: 0 20px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
  display: flex;
  align-items: center;
  gap: 12px;
  position: sticky;
  top: 0;
  z-index: 15;
}

.toggle-btn {
  width: 34px;
  height: 34px;
  padding: 6px;
  border: 0;
  border-radius: var(--sf-radius-sm);
  background: transparent;
  color: var(--sf-text-secondary);
  cursor: pointer;
  display: grid;
  place-items: center;
}

.toggle-btn:hover {
  background: var(--sf-surface-muted);
  color: var(--sf-text-primary);
}

.toggle-btn svg {
  width: 18px;
  height: 18px;
}

.breadcrumbs {
  flex: 1;
  min-width: 0;
  font-size: var(--sf-fs-sub);
}

.breadcrumbs :deep(.el-breadcrumb__item:last-child .el-breadcrumb__inner) {
  color: var(--sf-text-primary);
  font-weight: 600;
}

.topbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.account-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border: 0;
  border-radius: var(--sf-radius-sm);
  background: transparent;
  cursor: pointer;
  color: var(--sf-text-primary);
}

.account-btn:hover {
  background: var(--sf-surface-subtle);
}

.account-avatar {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  font-size: 13px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.account-name {
  font-size: 13.5px;
  font-weight: 600;
}

.account-role {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-muted);
  color: var(--sf-text-secondary);
}

.chevron {
  width: 12px;
  height: 12px;
  color: var(--sf-text-secondary);
}

@media (max-width: 680px) {
  .node-topbar {
    padding: 0 12px;
    gap: 8px;
  }

  .hide-sm {
    display: none;
  }
}
</style>
