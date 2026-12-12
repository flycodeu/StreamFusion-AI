<script setup lang="ts">
import type { AccessEntry } from './useAccessWizard'

defineProps<{ active: AccessEntry; disabled: boolean }>()
const emit = defineEmits<{ choose: [entry: AccessEntry] }>()

const methods = [
  ['device', '按 IP 添加'],
  ['scan', '网段搜索'],
  ['platform', '从平台导入'],
  ['stream', '使用视频流地址'],
] as const
</script>
<template>
  <nav class="access-picker" aria-label="添加相机方式">
    <button
      v-for="[entry, label] in methods"
      :key="entry"
      type="button"
      class="access-tab"
      :class="{ 'is-active': entry === active }"
      :disabled="disabled"
      :aria-pressed="entry === active"
      @click="emit('choose', entry)"
    >
      {{ label }}
    </button>
  </nav>
</template>
<style scoped>
.access-picker {
  display: flex;
  align-items: stretch;
  justify-content: center;
  gap: 40px;
  padding: 0 28px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
  overflow-x: auto;
  scrollbar-width: none;
}
.access-picker::-webkit-scrollbar {
  display: none;
}
.access-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  height: 44px;
  padding: 0 4px;
  margin-bottom: -1px;
  border: 0;
  background: transparent;
  color: var(--sf-text-secondary);
  font: inherit;
  font-size: var(--sf-fs-body);
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: color 140ms ease;
}
.access-tab:hover:not(:disabled) {
  color: var(--sf-text-primary);
}
.access-tab.is-active {
  color: var(--sf-primary);
  font-weight: 600;
}
.access-tab.is-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  background: var(--sf-primary);
}
.access-tab:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}
.access-tab:focus-visible {
  outline: 2px solid var(--sf-primary);
  outline-offset: -2px;
  border-radius: 3px;
}
@media (max-width: 680px) {
  .access-picker {
    justify-content: flex-start;
    gap: 18px;
    padding: 0 16px;
  }
  .access-tab {
    font-size: var(--sf-fs-sub);
  }
}
@media (max-width: 450px) {
  .access-picker {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 0 12px;
  }
  .access-tab {
    justify-content: center;
    height: 38px;
  }
}
</style>
