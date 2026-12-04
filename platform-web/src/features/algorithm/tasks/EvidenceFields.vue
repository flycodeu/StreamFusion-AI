<script setup lang="ts">
import { ElInputNumber, ElSwitch } from 'element-plus'
import type { Evidence } from './model'

const value = defineModel<Evidence>({ required: true })
</script>

<template>
  <div class="evidence-fields">
    <div class="evidence-toggles">
      <div class="toggle-item">
        <span class="toggle-item__label">保存原图</span>
        <ElSwitch v-model="value.saveRawImage" />
      </div>

      <div class="toggle-item">
        <span class="toggle-item__label">保存标注图</span>
        <ElSwitch v-model="value.saveAnnotatedImage" />
      </div>
    </div>

    <div class="evidence-recordings">
      <div class="field-item">
        <label class="field-item__label">告警前录像（秒）</label>
        <ElInputNumber
          v-model="value.preRecordSeconds"
          :min="0"
          :max="300"
          :step="5"
          controls-position="right"
        />
      </div>

      <div class="field-item">
        <label class="field-item__label">告警后录像（秒）</label>
        <ElInputNumber
          v-model="value.postRecordSeconds"
          :min="0"
          :max="300"
          :step="5"
          controls-position="right"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.evidence-fields {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.evidence-toggles {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.toggle-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border-light);
}

.toggle-item__label {
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.evidence-recordings {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.field-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-item__label {
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.field-item :deep(.el-input-number) {
  width: 100%;
}

@media (max-width: 560px) {
  .evidence-toggles,
  .evidence-recordings {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
