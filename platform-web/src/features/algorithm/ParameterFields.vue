<script setup lang="ts">
import { computed, useId } from 'vue'
import {
  ElButton,
  ElInputNumber,
  ElRadioButton,
  ElRadioGroup,
  ElSlider,
  ElTooltip,
} from 'element-plus'
import { RefreshLeft } from '@element-plus/icons-vue'
import {
  emptyParameters,
  formatDurationHint,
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

const confidenceField = numericParameters[0]
const timeFields = computed(() => numericParameters.slice(1))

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

const overlapPercent = computed<number>(() => Math.round(activeOverlap.value * 10000) / 100)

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

function durationText(key: NumericKey): string {
  if (key === 'confidence') return ''
  return formatDurationHint(numericModelValue(key))
}

function updateNumeric(key: NumericKey, v: number | null | undefined) {
  const base = effectiveDefaults.value[key]
  if (v == null) {
    emit('change', { [key]: null })
    return
  }
  const normalized = key === 'confidence' ? Math.round(v * 100) / 100 : Math.round(v)
  if (props.task && base != null && normalized === base) {
    emit('change', { [key]: null })
    return
  }
  emit('change', { [key]: normalized })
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

function updateOverlapPercent(v: number | number[] | null | undefined) {
  const raw = Array.isArray(v) ? v[0] : v
  const base = effectiveDefaults.value
  const fraction =
    raw == null
      ? (base.overlapFraction ?? 0.5)
      : Math.min(1, Math.max(0.0001, Math.round(raw * 100) / 10000))
  if (props.task && base.hitRule === 'OVERLAP' && fraction === base.overlapFraction) {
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
      <!-- Row 1: 置信度 (Slider + Compact InputNumber) -->
      <div
        class="parameter parameter--full"
        :class="{ 'is-overridden': isNumericOverridden(confidenceField.key) }"
      >
        <div class="parameter__head">
          <label :for="fieldId + confidenceField.key" class="parameter__label">
            <span>{{ confidenceField.label }}</span>
            <span
              v-if="isNumericOverridden(confidenceField.key)"
              class="override-dot"
              title="已自定义调整"
            />
          </label>
          <ElTooltip
            v-if="isNumericOverridden(confidenceField.key)"
            :content="`恢复默认：${formatNumeric(confidenceField.key, effectiveDefaults[confidenceField.key])}`"
            placement="top"
          >
            <button type="button" class="reset-inline" @click="resetNumeric(confidenceField.key)">
              恢复默认
            </button>
          </ElTooltip>
          <span v-else class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>

        <div class="slider-control">
          <ElSlider
            :model-value="numericModelValue(confidenceField.key)"
            :min="confidenceField.min"
            :max="confidenceField.max"
            :step="confidenceField.step"
            :show-tooltip="false"
            class="slider-control__slider"
            @update:model-value="
              (v) => updateNumeric(confidenceField.key, Array.isArray(v) ? v[0] : v)
            "
          />
          <ElInputNumber
            :id="fieldId + confidenceField.key"
            :model-value="numericModelValue(confidenceField.key)"
            :value-on-clear="effectiveDefaults[confidenceField.key] ?? null"
            :min="confidenceField.min"
            :max="confidenceField.max"
            :step="confidenceField.step"
            :precision="2"
            controls-position="right"
            class="slider-control__number"
            @update:model-value="(v) => updateNumeric(confidenceField.key, v)"
          />
        </div>
        <div class="slider-scale">
          <span>灵敏（防漏报）</span>
          <span>严格（防误报）</span>
        </div>
      </div>

      <!-- Row 2: 持续判定 & 告警冷却 -->
      <div
        v-for="field in timeFields"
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
          :precision="0"
          controls-position="right"
          @update:model-value="(v) => updateNumeric(field.key, v)"
        />
        <span v-if="durationText(field.key)" class="duration-hint">
          ≈ {{ durationText(field.key) }}
        </span>
      </div>

      <!-- Row 3: 区域命中方式 (Segmented Radio Group + 说明) -->
      <div class="parameter parameter--full" :class="{ 'is-overridden': isHitRuleOverridden }">
        <div class="parameter__head">
          <span :id="fieldId + 'hitRuleLabel'" class="parameter__label">
            <span>区域命中方式</span>
            <span v-if="isHitRuleOverridden" class="override-dot" title="已自定义调整" />
          </span>
          <ElTooltip
            v-if="isHitRuleOverridden"
            :content="`恢复默认：${effectiveDefaults.hitRule ? hitLabels[effectiveDefaults.hitRule] : '—'}`"
            placement="top"
          >
            <button type="button" class="reset-inline" @click="changeRule(null)">恢复默认</button>
          </ElTooltip>
          <span v-else class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>
        <ElRadioGroup
          :aria-labelledby="fieldId + 'hitRuleLabel'"
          :model-value="activeHitRule"
          size="small"
          class="hit-rule-group"
          @update:model-value="(v) => changeRule(v as HitRule)"
        >
          <ElRadioButton v-for="(label, key) in hitLabels" :key="key" :value="key">
            {{ label }}
          </ElRadioButton>
        </ElRadioGroup>
      </div>

      <!-- Row 4: 条件展示 最小重合占比 (百分比) -->
      <div
        v-if="activeHitRule === 'OVERLAP'"
        class="parameter parameter--full parameter--overlap"
        :class="{ 'is-overridden': isHitRuleOverridden }"
      >
        <div class="parameter__head">
          <label :for="fieldId + 'overlap'" class="parameter__label">
            <span>最小重合占比</span>
            <span v-if="isHitRuleOverridden" class="override-dot" title="已自定义调整" />
          </label>
          <span v-if="!isHitRuleOverridden" class="default-hint">{{ defaultLabel || '默认' }}</span>
        </div>
        <div class="slider-control">
          <ElSlider
            :model-value="overlapPercent"
            :min="1"
            :max="100"
            :step="5"
            :show-tooltip="false"
            class="slider-control__slider"
            @update:model-value="updateOverlapPercent"
          />
          <div class="percent-input-wrap">
            <ElInputNumber
              :id="fieldId + 'overlap'"
              aria-label="最小重合占比"
              :model-value="overlapPercent"
              :value-on-clear="
                effectiveDefaults.overlapFraction != null
                  ? Math.round(effectiveDefaults.overlapFraction * 10000) / 100
                  : 50
              "
              :min="0.01"
              :max="100"
              :step="5"
              :precision="2"
              controls-position="right"
              class="slider-control__number"
              @update:model-value="updateOverlapPercent"
            />
            <span class="percent-unit">%</span>
          </div>
        </div>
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

.parameter--full {
  grid-column: 1 / -1;
}

.parameter--overlap {
  padding: 10px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border-light);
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

.slider-control {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.slider-control__slider {
  flex: 1;
  min-width: 0;
  padding: 0 4px;
}

.slider-control__number {
  width: 110px !important;
  flex-shrink: 0;
}

.percent-input-wrap {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.percent-unit {
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.slider-scale {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--sf-text-muted);
  line-height: 1.2;
}

.duration-hint {
  font-size: 11px;
  color: var(--sf-text-secondary);
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
}

.hit-rule-group {
  display: flex;
  width: 100%;
}

.hit-rule-group :deep(.el-radio-button) {
  flex: 1;
}

.hit-rule-group :deep(.el-radio-button__inner) {
  width: 100%;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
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

.parameter :deep(.el-input-number) {
  width: 100%;
}

.parameter.is-overridden :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 1px var(--sf-primary-border) inset;
  background: var(--sf-primary-soft);
}

.parameter.is-overridden
  .hit-rule-group
  :deep(.el-radio-button__original-radio:checked + .el-radio-button__inner) {
  box-shadow: -1px 0 0 0 var(--sf-primary);
}

@media (max-width: 520px) {
  .parameter-fields {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
