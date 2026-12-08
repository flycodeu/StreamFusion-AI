<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { ElIcon, ElMenu, ElMenuItem, ElSubMenu } from 'element-plus'
import {
  Bell,
  Connection,
  Document,
  Link,
  List,
  Monitor,
  Setting,
  Tickets,
  Tools,
  User,
} from '@element-plus/icons-vue'
import { sessionState } from '../session/state'
import brandLogo from '../assets/favicon.svg'

defineProps<{ collapsed: boolean }>()

const route = useRoute()
const activePath = computed(() => route.path)
const runtimeHealthy = computed(() => sessionState.node.runtimeHealthy)
const runtimeStatusText = computed(() => {
  if (runtimeHealthy.value === true) return 'Runtime 在线'
  if (runtimeHealthy.value === false) return 'Runtime 未连接'
  return 'Runtime 待检'
})
</script>

<template>
  <aside
    class="node-sidebar"
    :class="{ 'is-collapsed': collapsed }"
    aria-label="节点主导航"
  >
    <RouterLink class="sidebar-brand" to="/" aria-label="StreamFusion 节点控制台首页">
      <img :src="brandLogo" alt="" width="30" height="30" />
      <div class="brand-text">
        <span class="brand-name">StreamFusion</span>
        <span class="brand-sub">算法节点</span>
      </div>
    </RouterLink>

    <nav class="sidebar-nav" aria-label="功能菜单">
      <ElMenu
        :default-active="activePath"
        :collapse="collapsed"
        :collapse-transition="false"
        router
      >
        <ElMenuItem index="/">
          <ElIcon><Monitor /></ElIcon>
          <template #title><span>资源总览</span></template>
        </ElMenuItem>

        <ElMenuItem index="/tasks">
          <ElIcon><Tickets /></ElIcon>
          <template #title><span>节点任务</span></template>
        </ElMenuItem>

        <ElMenuItem index="/events">
          <ElIcon><Bell /></ElIcon>
          <template #title><span>告警记录</span></template>
        </ElMenuItem>

        <ElSubMenu index="node-group">
          <template #title>
            <ElIcon><Connection /></ElIcon>
            <span>节点管理</span>
          </template>
          <ElMenuItem index="/registry">
            <ElIcon><Link /></ElIcon>
            <span>平台接入</span>
          </ElMenuItem>
          <ElMenuItem index="/history">
            <ElIcon><List /></ElIcon>
            <span>任务记录</span>
          </ElMenuItem>
        </ElSubMenu>

        <ElSubMenu index="system-group">
          <template #title>
            <ElIcon><Setting /></ElIcon>
            <span>系统管理</span>
          </template>
          <ElMenuItem index="/environment">
            <ElIcon><Tools /></ElIcon>
            <span>环境配置</span>
          </ElMenuItem>
          <ElMenuItem index="/logs">
            <ElIcon><Document /></ElIcon>
            <span>运行日志</span>
          </ElMenuItem>
          <ElMenuItem v-if="sessionState.user?.isSuperuser" index="/accounts">
            <ElIcon><User /></ElIcon>
            <span>账号管理</span>
          </ElMenuItem>
        </ElSubMenu>
      </ElMenu>
    </nav>

    <div v-if="!collapsed" class="sidebar-footer">
      <div class="runtime-pill">
        <span
          class="sf-dot"
          :class="
            runtimeHealthy === true
              ? 'is-ok'
              : runtimeHealthy === false
                ? 'is-warn'
                : ''
          "
        />
        <span class="runtime-pill__text">{{ runtimeStatusText }}</span>
      </div>
      <div class="port-hint sf-mono">
        Agent :{{ sessionState.node.agentPort ?? 8100 }} · Runtime :{{
          sessionState.node.runtimePort ?? 8101
        }}
      </div>
    </div>
  </aside>
</template>

<style scoped>
.node-sidebar {
  width: 220px;
  flex-shrink: 0;
  position: sticky;
  top: 0;
  height: 100dvh;
  display: flex;
  flex-direction: column;
  background: var(--sf-surface);
  border-right: 1px solid var(--sf-border);
  transition: width 0.2s ease;
  z-index: 20;
}

.node-sidebar.is-collapsed {
  width: 64px;
}

.sidebar-brand {
  height: var(--header-height);
  flex-shrink: 0;
  padding: 0 16px;
  border-bottom: 1px solid var(--sf-border);
  display: flex;
  align-items: center;
  gap: 10px;
  overflow: hidden;
  white-space: nowrap;
}

.sidebar-brand img {
  flex-shrink: 0;
}

.node-sidebar.is-collapsed .sidebar-brand {
  padding: 0 17px;
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
  transition: opacity 0.15s ease;
}

.brand-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--sf-text-primary);
  letter-spacing: -0.01em;
}

.brand-sub {
  font-size: 11px;
  font-weight: 500;
  color: var(--sf-primary);
}

.is-collapsed .brand-text {
  opacity: 0;
  visibility: hidden;
}

.sidebar-nav {
  flex: 1;
  padding: 10px 0;
  overflow-y: auto;
  overflow-x: hidden;
}

.sidebar-nav :deep(.el-menu) {
  border-right: 0;
  --el-menu-item-height: 44px;
  --el-menu-sub-item-height: 40px;
  --el-menu-text-color: var(--sf-text-regular);
  --el-menu-hover-bg-color: var(--sf-surface-subtle);
  --el-menu-active-color: var(--sf-primary);
}

.sidebar-nav :deep(.el-menu-item.is-active) {
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  border-right: 3px solid var(--sf-primary);
  font-weight: 600;
}

.sidebar-nav :deep(.el-sub-menu .el-menu-item) {
  font-size: var(--sf-fs-sub);
}

.sidebar-nav :deep(.el-sub-menu .el-menu-item .el-icon) {
  font-size: 15px;
}

.sidebar-footer {
  padding: 12px 14px;
  border-top: 1px solid var(--sf-border-light);
  background: var(--sf-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.runtime-pill {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 12px;
  font-weight: 600;
  color: var(--sf-text-primary);
}

.port-hint {
  font-size: 11px;
  color: var(--sf-text-secondary);
}

@media (max-width: 768px) {
  .node-sidebar {
    position: fixed;
    left: 0;
    box-shadow: var(--sf-shadow-sm);
  }

  .node-sidebar.is-collapsed {
    display: none;
  }
}
</style>
