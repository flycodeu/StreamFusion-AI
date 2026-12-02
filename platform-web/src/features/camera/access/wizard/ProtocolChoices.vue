<script setup lang="ts">
import type { AccessOptions } from '../api/types'
import { accessMethodLabel } from '../model/presentation'
defineProps<{ options: AccessOptions; selected: string; disabled: boolean; label?: string }>()
const emit = defineEmits<{ select: [method: string] }>()
</script>
<template>
  <div role="group" class="protocol-pills" :aria-label="label ?? '接入方式'">
    <button
      v-for="method in options.methods"
      :key="method"
      type="button"
      class="protocol-pill"
      :class="{ selected: selected === method }"
      :aria-pressed="selected === method"
      :disabled="disabled"
      @click="emit('select', method)"
    >
      {{ accessMethodLabel(method, options.adapters) }}
    </button>
  </div>
</template>
<style scoped>
.protocol-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: 32px;
}
.protocol-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 32px;
  padding: 0 14px;
  color: var(--sf-text-regular);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-pill);
  cursor: pointer;
  font: inherit;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  line-height: 1;
  transition:
    background-color 140ms ease,
    border-color 140ms ease,
    color 140ms ease;
}
.protocol-pill:hover:not(:disabled):not(.selected) {
  border-color: var(--sf-border-strong);
  color: var(--sf-text-primary);
}
.protocol-pill.selected {
  color: var(--sf-primary);
  border-color: var(--sf-primary);
  background: var(--sf-primary-soft);
  font-weight: 600;
}
.protocol-pill:focus-visible {
  outline: 2px solid var(--sf-primary);
  outline-offset: 2px;
}
.protocol-pill:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}
</style>
