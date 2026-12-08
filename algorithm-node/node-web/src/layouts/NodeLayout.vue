<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import NodeHeader from './NodeHeader.vue'
import NodeSidebar from './NodeSidebar.vue'
import PasswordDialog from './PasswordDialog.vue'

const route = useRoute()
const collapsed = ref(typeof window !== 'undefined' && window.innerWidth <= 768)
const passwordOpen = ref(false)

watch(
  () => route.fullPath,
  () => {
    if (typeof window !== 'undefined' && window.innerWidth <= 768) {
      collapsed.value = true
    }
  },
)
</script>

<template>
  <div class="node-shell">
    <NodeSidebar :collapsed="collapsed" />
    <button
      v-if="!collapsed"
      type="button"
      class="node-backdrop"
      aria-label="关闭侧栏"
      @click="collapsed = true"
    />
    <div class="node-workspace">
      <NodeHeader
        :collapsed="collapsed"
        @toggle-sidebar="collapsed = !collapsed"
        @open-password="passwordOpen = true"
      />
      <main id="main-content" class="node-main" tabindex="-1">
        <slot />
      </main>
    </div>
    <PasswordDialog v-if="passwordOpen" @close="passwordOpen = false" />
  </div>
</template>

<style scoped>
.node-shell {
  --header-height: 56px;
  display: flex;
  width: 100%;
  min-height: 100dvh;
  overflow-x: clip;
}

.node-workspace {
  flex: 1;
  min-width: 0;
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
  background: var(--sf-bg-canvas);
}

.node-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.node-backdrop {
  display: none;
}

@media (max-width: 768px) {
  .node-backdrop {
    display: block;
    position: fixed;
    inset: 0 0 0 220px;
    z-index: 19;
    border: 0;
    background: rgba(15, 23, 42, 0.25);
  }
}
</style>
