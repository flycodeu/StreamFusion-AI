<script setup lang="ts">
import { inject, ref, watch } from 'vue'
import { routeLocationKey } from 'vue-router'
import AdminHeader from './components/AdminHeader.vue'
import AdminSidebar from './components/AdminSidebar.vue'
import AdminContent from './components/AdminContent.vue'

defineProps<{ displayName?: string }>()
const collapsed = ref(typeof globalThis.innerWidth === 'number' && globalThis.innerWidth <= 680)
const route = inject(routeLocationKey, null)
watch(
  () => route?.fullPath,
  () => {
    if (typeof globalThis.innerWidth === 'number' && globalThis.innerWidth <= 680)
      collapsed.value = true
  },
)
</script>

<template>
  <div class="admin-layout">
    <a class="skip-link" href="#main-content">跳转到内容</a>
    <AdminSidebar :collapsed="collapsed" />
    <button
      v-if="!collapsed"
      class="sidebar-backdrop"
      aria-label="关闭侧栏"
      @click="collapsed = true"
    />
    <div class="workspace">
      <AdminHeader
        :collapsed="collapsed"
        :display-name="displayName"
        @toggle-sidebar="collapsed = !collapsed"
      />
      <AdminContent>
        <slot />
      </AdminContent>
    </div>
  </div>
</template>

<style scoped>
.skip-link {
  position: fixed;
  top: -64px;
  left: 16px;
  z-index: 10;
  padding: 10px 14px;
  background: var(--sf-surface);
  color: var(--sf-primary);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
  box-shadow: var(--sf-shadow-sm);
}
.skip-link:focus {
  top: 8px;
}
.admin-layout {
  --header-height: 56px;
  display: flex;
  min-height: 100dvh;
}
.workspace {
  flex: 1;
  min-width: 0;
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
  background: var(--sf-bg-canvas);
}
.sidebar-backdrop {
  display: none;
}
@media (max-width: 680px) {
  .sidebar-backdrop {
    display: block;
    position: fixed;
    inset: 0 0 0 216px;
    z-index: 19;
    border: 0;
    background: #00000030;
  }
}
</style>
