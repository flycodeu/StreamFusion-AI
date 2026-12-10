<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ElButton,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
  ElSwitch,
  ElTag,
} from 'element-plus'
import { ArrowDown, ArrowRight, Delete, Plus } from '@element-plus/icons-vue'
import type {
  EvidenceConfig,
  ExtraParamValue,
  LocalScenarioBinding,
  SamplingConfig,
} from './localTypes'

const item = defineModel<LocalScenarioBinding>('binding', { required: true })

defineProps<{
  defaultSampling: SamplingConfig
  defaultEvidence: EvidenceConfig
}>()

const advancedOpen = ref(false)
const newExtraKey = ref('')
const newExtraVal = ref('')

const RESERVED_EXTRA = new Set([
  'constructor',
  'prototype',
  'hitRule',
  'overlapFraction',
  'confidence',
  'holdSeconds',
  'cooldownSeconds',
])

const extraParamSpec = computed<{
  key: 'minBoxPx' | 'minHeight'
  label: string
  defaultVal: number
  min: number
  max: number
} | null>(() => {
  const code = item.value.scenarioCode
  if (code === 'helmet_missing') {
    return { key: 'minHeight', label: '最小人体高度 (px)', defaultVal: 60, min: 16, max: 1080 }
  }
  if (code === 'fire_detect' || code === 'smoke_detect' || code === 'fire_smoke') {
    return { key: 'minBoxPx', label: '最小目标边长 (px)', defaultVal: 16, min: 8, max: 1080 }
  }
  return null
})

const overrideCount = computed(() => {
  let count = 0
  if (item.value.sampling) count += 1
  if (item.value.evidence) count += 1
  if (item.value.trackFps !== 1) count += 1
  if (Object.keys(item.value.extraParams ?? {}).length > 0) count += 1
  return count
})

const customExtraEntries = computed<[string, ExtraParamValue][]>(() => {
  const presetKey = extraParamSpec.value?.key
  return Object.entries(item.value.extraParams ?? {}).filter(([k]) => k !== presetKey)
})

function updateExtraNum(key: string, val: number | null | undefined, fallback: number): void {
  const num = val == null ? fallback : Math.round(val)
  item.value.extraParams = { ...item.value.extraParams, [key]: num }
}

function parseScalarValue(raw: string): ExtraParamValue {
  const trimmed = raw.trim()
  if (trimmed === 'true') return true
  if (trimmed === 'false') return false
  if (trimmed !== '' && !Number.isNaN(Number(trimmed))) return Number(trimmed)
  return trimmed
}

function addCustomExtra(): void {
  const key = newExtraKey.value.trim()
  if (!key || !/^[a-z][a-zA-Z0-9_]{0,63}$/.test(key) || RESERVED_EXTRA.has(key)) return
  if (key === extraParamSpec.value?.key) return
  if (Object.keys(item.value.extraParams ?? {}).length >= 32) return
  item.value.extraParams = {
    ...(item.value.extraParams ?? {}),
    [key]: parseScalarValue(newExtraVal.value),
  }
  newExtraKey.value = ''
  newExtraVal.value = ''
}

function removeCustomExtra(key: string): void {
  const copy = { ...(item.value.extraParams ?? {}) }
  delete copy[key]
  item.value.extraParams = copy
}
</script>

<template>
  <div class="advanced-fold">
    <button type="button" class="advanced-fold__trigger" @click="advancedOpen = !advancedOpen">
      <span class="advanced-fold__title">
        <span>高级选项</span>
        <ElTag v-if="overrideCount > 0" size="small" type="primary" effect="plain">
          已设 {{ overrideCount }} 项
        </ElTag>
      </span>
      <ElIcon>
        <ArrowDown v-if="advancedOpen" />
        <ArrowRight v-else />
      </ElIcon>
    </button>

    <div v-if="advancedOpen" class="advanced-fold__body">
      <div class="adv-grid-2">
        <div class="adv-cell">
          <label class="adv-cell__label">跟踪帧率 (FPS)</label>
          <ElInputNumber
            v-model="item.trackFps"
            :min="0"
            :max="120"
            :step="0.5"
            controls-position="right"
          />
        </div>

        <div v-if="extraParamSpec" class="adv-cell">
          <label class="adv-cell__label">{{ extraParamSpec.label }}</label>
          <ElInputNumber
            :model-value="
              Number(item.extraParams?.[extraParamSpec.key] ?? extraParamSpec.defaultVal)
            "
            :min="extraParamSpec.min"
            :max="extraParamSpec.max"
            :step="4"
            :precision="0"
            controls-position="right"
            @update:model-value="
              (v) => updateExtraNum(extraParamSpec!.key, v, extraParamSpec!.defaultVal)
            "
          />
        </div>
      </div>

      <div class="override-block">
        <div class="override-block__head">
          <span>独立分析频率</span>
          <ElSwitch
            :model-value="Boolean(item.sampling)"
            size="small"
            @update:model-value="(on) => (item.sampling = on ? { ...defaultSampling } : null)"
          />
        </div>
        <div v-if="item.sampling" class="adv-grid-2">
          <ElSelect v-model="item.sampling.mode">
            <ElOption label="每秒帧数" value="FPS" />
            <ElOption label="每隔 N 秒 1 帧" value="EVERY_N_SECONDS" />
          </ElSelect>
          <ElInputNumber
            v-model="item.sampling.value"
            :min="0.01"
            :max="item.sampling.mode === 'FPS' ? 60 : 3600"
            :step="0.5"
            controls-position="right"
          />
        </div>
      </div>

      <div class="override-block">
        <div class="override-block__head">
          <span>单独取证设置</span>
          <ElSwitch
            :model-value="Boolean(item.evidence)"
            size="small"
            @update:model-value="(on) => (item.evidence = on ? { ...defaultEvidence } : null)"
          />
        </div>
        <div v-if="item.evidence" class="evidence-grid">
          <div class="switch-row">
            <span>保存标注图</span>
            <ElSwitch :model-value="true" size="small" disabled />
          </div>
          <div class="switch-row">
            <span>保存原图</span>
            <ElSwitch v-model="item.evidence.saveRawImage" size="small" />
          </div>
          <div class="adv-cell">
            <label class="adv-cell__label">前录像秒 (占位)</label>
            <ElInputNumber
              v-model="item.evidence.preRecordSeconds"
              :min="0"
              :max="300"
              :step="5"
              :precision="0"
              controls-position="right"
              size="small"
            />
          </div>
          <div class="adv-cell">
            <label class="adv-cell__label">后录像秒 (占位)</label>
            <ElInputNumber
              v-model="item.evidence.postRecordSeconds"
              :min="0"
              :max="300"
              :step="5"
              :precision="0"
              controls-position="right"
              size="small"
            />
          </div>
        </div>
      </div>

      <div class="override-block">
        <div class="override-block__head">
          <span>自定义扩展参数 (extraParams)</span>
          <span class="adv-hint">{{ customExtraEntries.length }} 项</span>
        </div>
        <div v-for="[k, v] in customExtraEntries" :key="k" class="extra-kv-row">
          <span class="extra-kv-key sf-mono">{{ k }}</span>
          <span class="extra-kv-val sf-mono">{{ String(v) }}</span>
          <ElButton
            link
            type="danger"
            size="small"
            :icon="Delete"
            @click="removeCustomExtra(k)"
          />
        </div>
        <div class="extra-add-row">
          <ElInput v-model="newExtraKey" size="small" placeholder="键名（如 iouThreshold）" />
          <ElInput
            v-model="newExtraVal"
            size="small"
            placeholder="值（数字 / 布尔 / 文本）"
            @keyup.enter="addCustomExtra"
          />
          <ElButton size="small" :icon="Plus" @click="addCustomExtra">添加</ElButton>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.advanced-fold {
  border-top: 1px solid var(--sf-border-light);
  padding-top: 10px;
}

.advanced-fold__trigger {
  width: 100%;
  border: 0;
  background: transparent;
  padding: 4px 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-secondary);
  cursor: pointer;
}

.advanced-fold__trigger:hover {
  color: var(--sf-primary);
}

.advanced-fold__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.advanced-fold__body {
  margin-top: 10px;
  padding: 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.adv-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 14px;
}

.adv-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.adv-cell__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--sf-text-regular);
}

.adv-cell :deep(.el-select),
.adv-cell :deep(.el-input-number) {
  width: 100%;
}

.adv-hint {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.extra-kv-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border-radius: 6px;
  background: var(--sf-surface-subtle);
  font-size: 12px;
}

.extra-kv-key {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
}

.extra-kv-val {
  color: var(--sf-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
}

.extra-add-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  gap: 6px;
  align-items: center;
}

.override-block {
  background: var(--sf-surface);
  border: 1px solid var(--sf-border-light);
  border-radius: var(--sf-radius-sm);
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.override-block__head,
.switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--sf-text-regular);
}

.evidence-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 10px;
}
</style>
