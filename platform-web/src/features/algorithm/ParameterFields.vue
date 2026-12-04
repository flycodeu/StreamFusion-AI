<script setup lang="ts">
import { computed, useId } from 'vue'
import { ElButton, ElInputNumber, ElOption, ElSelect, ElTooltip } from 'element-plus'
import { RefreshLeft } from '@element-plus/icons-vue'
import {
  emptyParameters,
  hitLabels,
  numericParameters,
  resolveDefaults,
  type HitRule,
  type Parameters,
} from './parameters'

type NumericKey = (typeof numericParameters)[number]['key']

const props = defineProps<{
  values: Parameters
  defaults?: Parameters | null
  task?: boolean
  defaultLabel?: string
  resetAllLabel?: string
}>()

const emit = defineEmits<{ change: [values: Partial<Parameters>] }>()

const fieldId = useId()

const effectiveDefaults = computed<Parameters>(() => resolveDefaults(props.defaults))

const activeHitRule = computed<HitRule>(
  () => props.values.hitRule ?? effectiveDefaults.value.hitRule ?? 'CENTER',
)

const activeOverlap = computed<number>(() => {
  const val =
    props.task && props.values.hitRule == null
      ? effectiveDefaults.value.overlapFraction
      : (props.values.overlapFraction ?? effectiveDefaults.value.overlapFraction)
  return val ?? 0.5
})

const isHitRuleOverridden = computed(() => {
  if (props.task) return props.values.hitRule != null
  if (props.values.hitRule == null) return false
  if (props.values.hitRule !== effectiveDefaults.value.hitRule) return true
  return (
    props.values.hitRule === 'OVERLAP' &&
    props.values.overlapFraction !== effectiveDefaults.value.overlapFraction
  )
})

function isNumericOverridden(key: NumericKey): boolean {
  if (props.task) return props.values[key] != null
  return props.values[key] != null && props.values[key] !== effectiveDefaults.value[key]
}

const hasAnyOverride = computed(
  () => numericParameters.some((f) => isNumericOverridden(f.key)) || isHitRuleOverridden.value,
)

function numericModelValue(key: NumericKey): number | undefined {
  const val = props.values[key] ?? effectiveDefaults.value[key]
  return val ?? undefined
}

function formatNumeric(key: NumericKey, val: number | null | undefined): string {
  if (val == null) return '—'
  return key === 'confidence' ? val.toFixed(2) : String(val)
}

function updateNumeric(key: NumericKey, v: number | null | undefined) {
  const base = effectiveDefaults.value[key]
  if (v == null) {
    emit('change', { [key]: null })
    return
  }
  if (props.task && base != null && v === base) {
    emit('change', { [key]: null })
    return
  }
  emit('change', { [key]: v })
}

function resetNumeric(key: NumericKey) {
  emit('change', { [key]: null })
}

function changeRule(rule: HitRule | null) {
  const base = effectiveDefaults.value
  if (rule == null) {
    emit('change', {
      hitRule: null,
      overlapFraction: null,
    })
    return
  }
  const nextOverlap =
    rule === 'OVERLAP' ? (props.values.overlapFraction ?? base.overlapFraction ?? 0.5) : null
  if (
    props.task &&
    base.hitRule === rule &&
    (rule !== 'OVERLAP' || nextOverlap === base.overlapFraction)
  ) {
    emit('change', { hitRule: null, overlapFraction: null })
    return
  }
  emit('change', { hitRule: rule, overlapFraction: nextOverlap })
}

function updateOverlap(v: number | null | undefined) {
  const base = effectiveDefaults.value
  const fraction = v ?? base.overlapFraction ?? 0.5
  if (base.hitRule === 'OVERLAP' && fraction === base.overlapFraction) {
    emit('change', { hitRule: null, overlapFraction: null })
  } else {
    emit('change', { hitRule: 'OVERLAP', overlapFraction: fraction })
  }
}

function resetAllOverrides() {
  emit('change', emptyParameters())
}
</script>

<template>
  <div class="parameter-section">
    <div v-if="hasAnyOverride" class="parameter-section__bar">
      <ElButton link type="primary" size="small" :icon="RefreshLeft" @click="resetAllOverrides">
        {{ resetAllLabel || (task ? '全部恢复默认' : '恢复推荐默认') }}
      </ElButton>
    </div>

    <div class="parameter-fields">
      <div
        v-for="field in numericParameters"
        :key="field.key"
        class="parameter"
        :class="{ 'is-overridden': isNumericOverridden(field.key) }"
      >
        <div class="parameter__head">
          <label :for="fieldId + field.key" class="parameter__label">
            <span>{{ field.label }}</span>
            <span v-if="isNumericOverridden(field.key)" class="override-dot" title="已自定义调整" />
          </label>
          <ElTooltip
            v-if="isNumericOverridden(field.key)"
            :content="`恢复默认：${formatNumeric(field.key, effectiveDefaults[field.key])}`"
            placement="top"
          >
            <button type="button" class="reset-inline" @click="resetNumeric(field.key)">
              恢复默认
            </button>
          </ElTooltip>
          <span v-else class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>
        <ElInputNumber
          :id="fieldId + field.key"
          :model-value="numericModelValue(field.key)"
          :value-on-clear="effectiveDefaults[field.key] ?? null"
          :min="field.min"
          :max="field.max"
          :step="field.step"
          :precision="field.key === 'confidence' ? 2 : 0"
          controls-position="right"
          @update:model-value="(v) => updateNumeric(field.key, v)"
        />
      </div>

      <div class="parameter" :class="{ 'is-overridden': isHitRuleOverridden }">
        <div class="parameter__head">
          <label :for="fieldId + 'hitRule'" class="parameter__label">
            <span>区域命中方式</span>
            <span v-if="isHitRuleOverridden" class="override-dot" title="已自定义调整" />
          </label>
          <ElTooltip
            v-if="isHitRuleOverridden"
            :content="`恢复默认：${effectiveDefaults.hitRule ? hitLabels[effectiveDefaults.hitRule] : '—'}`"
            placement="top"
          >
            <button type="button" class="reset-inline" @click="changeRule(null)">恢复默认</button>
          </ElTooltip>
          <span v-else class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>
        <ElSelect
          :id="fieldId + 'hitRule'"
          aria-label="区域命中方式"
          :model-value="activeHitRule"
          @update:model-value="(v) => changeRule(v as HitRule)"
        >
          <ElOption v-for="(label, key) in hitLabels" :key="key" :label="label" :value="key" />
        </ElSelect>
      </div>

      <div
        v-if="activeHitRule === 'OVERLAP'"
        class="parameter parameter--inline"
        :class="{ 'is-overridden': isHitRuleOverridden }"
      >
        <div class="parameter__inline-meta">
          <label :for="fieldId + 'overlap'" class="parameter__label">
            <span>最小重合占比</span>
          </label>
          <span v-if="!isHitRuleOverridden" class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>
        <ElInputNumber
          :id="fieldId + 'overlap'"
          aria-label="最小重合占比"
          :model-value="activeOverlap"
          :value-on-clear="effectiveDefaults.overlapFraction ?? 0.5"
          :min="0.0001"
          :max="1"
          :step="0.05"
          controls-position="right"
          class="parameter__compact-number"
          @update:model-value="updateOverlap"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.parameter-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 100%;
}

.parameter-section__bar {
  display: flex;
  align-items: center;
  justify-content: flex-end;
}

.parameter-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 14px;
  width: 100%;
}

.parameter {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.parameter--inline {
  grid-column: 1 / -1;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 4px;
}

.parameter__inline-meta {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.parameter__compact-number {
  width: 136px !important;
  flex-shrink: 0;
}

.parameter__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 20px;
}

.parameter__label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
  line-height: 1.3;
}

.parameter__sub {
  font-size: var(--sf-fs-caption);
  font-weight: 400;
  color: var(--sf-text-muted);
}

.override-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--sf-primary);
  flex-shrink: 0;
}

.default-hint {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--sf-text-muted);
  white-space: nowrap;
}

.reset-inline {
  flex-shrink: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--sf-primary);
  font-size: var(--sf-fs-caption);
  line-height: 1.2;
  white-space: nowrap;
  cursor: pointer;
}

.reset-inline:hover {
  color: var(--sf-primary-active);
  text-decoration: underline;
}

.parameter :deep(.el-input-number),
.parameter :deep(.el-select) {
  width: 100%;
}

.parameter.is-overridden :deep(.el-input__wrapper),
.parameter.is-overridden :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--sf-primary-border) inset;
  background: #fafcff;
}

@media (max-width: 520px) {
  .parameter-fields {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
