<script setup lang="ts">
import { ElSelect, ElOption } from 'element-plus'
import type { PlatformPreset } from '../api/types'
defineProps<{ method: string; presets: PlatformPreset[]; disabled: boolean }>()
const emit = defineEmits<{ select: [method: string] }>()
</script>
<template>
  <div class="platform-selector">
    <label for="camera-platform-product">平台产品</label>
    <ElSelect
      id="camera-platform-product"
      :model-value="method"
      :disabled="disabled"
      @change="emit('select', $event)"
    >
      <ElOption
        v-for="preset in presets.filter((item) => item.available)"
        :key="preset.type"
        :value="preset.type"
        :label="preset.label"
      />
    </ElSelect>
  </div>
</template>
<style scoped>
.platform-selector {
  display: grid;
  grid-template-columns: var(--camera-label-width, 88px) minmax(0, 1fr);
  align-items: center;
  margin-bottom: 18px;
}
.platform-selector label {
  text-align: right;
  padding-right: 12px;
  color: var(--el-text-color-regular);
  font-size: var(--el-form-label-font-size, 14px);
  white-space: nowrap;
}
.platform-selector :deep(.el-select) {
  width: 100%;
}
</style>
