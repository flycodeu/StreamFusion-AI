<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import { routeLocationKey, useRouter } from 'vue-router'
import { ArrowDown } from '@element-plus/icons-vue'
import {
  ElBreadcrumb,
  ElBreadcrumbItem,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElMessage,
} from 'element-plus'
import { signOut } from '../../session/session'
import { sessionState } from '../../session/state'
import UserAvatar from '../../components/avatar/UserAvatar.vue'
import ThemePickerDialog from './ThemePickerDialog.vue'

defineProps<{ collapsed: boolean; displayName?: string }>()
const emit = defineEmits<{ 'toggle-sidebar': [] }>()
const route = inject(routeLocationKey, null)
const router = useRouter()
const breadcrumbs = computed(() => {
  const items = route?.meta.breadcrumbs
  return Array.isArray(items) ? items.map(String) : [String(route?.meta.title || '首页')]
})
const busy = ref(false)
const themeDialogOpen = ref(false)
async function command(value: string): Promise<void> {
  if (value !== 'logout') {
    await router.push(value)
    return
  }
  if (busy.value) return
  busy.value = true
  try {
    await signOut()
    await router.replace('/login')
  } catch {
    ElMessage.error('退出未完成，请重试')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <header class="topbar">
    <button
      class="icon-button"
      type="button"
      :aria-label="collapsed ? '展开菜单' : '收起菜单'"
      :aria-expanded="!collapsed"
      aria-controls="primary-sidebar"
      @click="emit('toggle-sidebar')"
    >
      <svg
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="1.6"
        aria-hidden="true"
      >
        <rect x="3" y="4" width="18" height="16" rx="2" />
        <path d="M9 4v16M13 9h4M13 13h4" />
      </svg>
    </button>
    <ElBreadcrumb class="breadcrumbs" separator="/" :title="breadcrumbs.join(' / ')">
      <ElBreadcrumbItem v-for="(item, index) in breadcrumbs" :key="index" :title="item">{{
        item
      }}</ElBreadcrumbItem>
    </ElBreadcrumb>
    <div class="header-actions">
      <button
        class="icon-button"
        type="button"
        title="切换主题"
        aria-label="切换主题"
        @click="themeDialogOpen = true"
      >
        <svg
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="1.6"
          aria-hidden="true"
        >
          <path
            d="M12 3a9 9 0 1 0 0 18h1.5a2 2 0 0 0 2-2c0-.6-.2-1.1-.6-1.5-.4-.4-.6-.9-.6-1.5a2 2 0 0 1 2-2H18a3 3 0 0 0 3-3c0-4.97-4.03-9-9-9Z"
          />
          <circle cx="8" cy="10" r="1" fill="currentColor" />
          <circle cx="12" cy="7.5" r="1" fill="currentColor" />
          <circle cx="15.5" cy="10" r="1" fill="currentColor" />
        </svg>
      </button>
      <ElDropdown class="account" trigger="click" @command="command">
        <button class="account-trigger" type="button" aria-label="账户菜单">
          <UserAvatar
            :avatar-key="sessionState.me?.user.avatarKey"
            :name="displayName || '访'"
            :size="32"
          />
          <span class="account-name" :title="displayName || '未登录'">{{
            displayName || '未登录'
          }}</span>
          <ArrowDown class="account-chevron" aria-hidden="true" />
        </button>
        <template #dropdown
          ><ElDropdownMenu>
            <ElDropdownItem command="/profile">个人信息</ElDropdownItem>
            <ElDropdownItem command="/profile?tab=password">修改密码</ElDropdownItem>
            <ElDropdownItem command="logout" divided :disabled="busy">退出登录</ElDropdownItem>
          </ElDropdownMenu></template
        >
      </ElDropdown>
    </div>
    <ThemePickerDialog v-model="themeDialogOpen" />
  </header>
</template>

<style scoped>
.topbar {
  height: var(--header-height);
  padding: 0 20px;
  background: var(--sf-topbar-bg);
  border-bottom: 1px solid var(--sf-topbar-border);
  display: flex;
  align-items: center;
  gap: 14px;
}
.icon-button {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  flex-shrink: 0;
  padding: 4px;
  border: 0;
  border-radius: var(--sf-radius-sm);
  background: transparent;
  color: var(--sf-topbar-muted);
  cursor: pointer;
  transition:
    background-color 0.15s ease,
    color 0.15s ease;
}
.icon-button:hover {
  background: var(--sf-topbar-hover-bg);
  color: var(--sf-topbar-text);
}
.icon-button svg {
  width: 20px;
  height: 20px;
}
.breadcrumbs {
  display: flex;
  overflow: hidden;
  flex: 1;
  min-width: 0;
  font-size: var(--sf-fs-sub);
  line-height: 1.5;
}
.breadcrumbs :deep(.el-breadcrumb__item) {
  display: flex;
  align-items: center;
  min-width: 0;
}
.breadcrumbs :deep(.el-breadcrumb__inner) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--sf-topbar-muted);
  font-weight: 500;
}
.breadcrumbs :deep(.el-breadcrumb__item:last-child .el-breadcrumb__inner) {
  color: var(--sf-topbar-text);
  font-weight: 600;
}
.breadcrumbs :deep(.el-breadcrumb__separator) {
  flex-shrink: 0;
  color: var(--sf-topbar-sep);
}
.header-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.account {
  max-width: 240px;
  min-width: 0;
}
.account-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  border: 0;
  border-radius: var(--sf-radius-sm);
  padding: 4px 8px;
  background: transparent;
  cursor: pointer;
  color: var(--sf-topbar-text);
  font-size: var(--sf-fs-body);
  min-width: 0;
  transition: background-color 0.15s ease;
}
.account-trigger:hover {
  background: var(--sf-topbar-account-hover-bg);
}
.account-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.account-chevron {
  width: 12px;
  height: 12px;
  flex-shrink: 0;
}
@media (max-width: 680px) {
  .topbar {
    padding: 0 12px;
    gap: 8px;
  }
  .account-name {
    max-width: 80px;
  }
  .breadcrumbs {
    font-size: 12px;
  }
}
</style>
