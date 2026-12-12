<script setup lang="ts">
import { computed } from 'vue'
import { ElInputNumber, ElSwitch } from 'element-plus'
import HelpTip from '../../../components/ui/HelpTip.vue'
import type { Evidence } from './model'

const value = defineModel<Evidence>({ required: true })
const recordingEnabled = computed(
  () => value.value.preRecordSeconds > 0 || value.value.postRecordSeconds > 0,
)
const durations = [
  { key: 'preRecordSeconds', label: '告警前（秒）' },
  { key: 'postRecordSeconds', label: '告警后（秒）' },
] as const

function toggleRecording(enabled: boolean) {
  if (enabled === recordingEnabled.value) return
  value.value = {
    ...value.value,
    preRecordSeconds: 0,
    postRecordSeconds: enabled ? 1 : 0,
  }
}

function setDuration(key: (typeof durations)[number]['key'], seconds?: number | null) {
  value.value = { ...value.value, [key]: seconds ?? 0 }
}
</script>

<template>
  <div class="evidence-fields">
    <div class="evidence-toggles">
      <div class="toggle-item">
        <span class="toggle-item__label">标注图自动保存</span>
      </div>

      <div class="toggle-item">
        <span class="toggle-item__label">保存原图</span>
        <ElSwitch v-model="value.saveRawImage" />
      </div>
    </div>

    <section class="recording-fields" aria-label="告警录像设置">
      <div class="toggle-item">
        <span class="toggle-item__label">
          告警录像
          <HelpTip
            label="录像授权说明"
            content="超级管理员可在「相机管理 → 通道详情 → 基本资料」开启「允许告警录像」。"
          />
        </span>
        <ElSwitch
          :model-value="recordingEnabled"
          aria-label="告警录像"
          @update:model-value="toggleRecording($event === true)"
        />
      </div>
      <div v-if="recordingEnabled" class="durations">
        <label v-for="field in durations" :key="field.key">
          {{ field.label }}
          <ElInputNumber
            :model-value="value[field.key]"
            :aria-label="field.label"
            :min="0"
            :max="300"
            :precision="0"
            :value-on-clear="0"
            @update:model-value="setDuration(field.key, $event)"
          />
        </label>
        <span class="duration-hint">0 秒跳过该段 · 最长各 300 秒</span>
      </div>
    </section>
  </div>
</template>

<style scoped>
.evidence-fields {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.recording-fields {
  display: grid;
  gap: 10px;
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
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.duration-hint {
  grid-column: 1 / -1;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
}
</style>
