<script setup lang="ts">
import { ElInputNumber, ElSwitch } from 'element-plus'
import { recordingHint, type Evidence } from './model'

const value = defineModel<Evidence>({ required: true })
const durations = [
  { key: 'preRecordSeconds', label: '告警前录像（秒）' },
  { key: 'postRecordSeconds', label: '告警后录像（秒）' },
] as const
</script>

<template>
  <div class="evidence-fields">
    <div class="evidence-toggles">
      <div class="toggle-item">
        <span class="toggle-item__label">保存标注图</span>
        <ElSwitch :model-value="true" disabled />
      </div>

      <div class="toggle-item">
        <span class="toggle-item__label">保存原图</span>
        <ElSwitch v-model="value.saveRawImage" />
      </div>
    </div>

    <div class="durations">
      <label v-for="field in durations" :key="field.key">
        {{ field.label }}
        <ElInputNumber
          v-model="value[field.key]"
          :aria-label="field.label"
          :min="0"
          :max="300"
          :precision="0"
          :value-on-clear="0"
          controls-position="right"
        />
      </label>
    </div>
    <div class="recording-hint">
      {{ recordingHint(value) }}仅告警触发录像，前后各可设 0～300 秒，设为 0 则不录该段。
      <template v-if="value.preRecordSeconds || value.postRecordSeconds">
        点位须单独授权录像才能启动。按帧采样达标后停止推理，已触发的后录可继续，最晚在本轮观察窗或授权结束时停止。
      </template>
    </div>
  </div>
</template>

<style scoped>
.evidence-fields {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.evidence-toggles,
.durations {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(146px, 100%), 1fr));
  gap: 10px;
}

.durations label {
  display: grid;
  gap: 6px;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-regular);
}

.durations :deep(.el-input-number) {
  width: 100%;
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

.recording-hint {
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
  line-height: 1.6;
}
</style>
