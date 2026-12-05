<script setup lang="ts">
import { computed, useId } from 'vue'
import {
  ElButton,
  ElInput,
  ElInputNumber,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElTag,
  ElTooltip,
} from 'element-plus'
import { Delete, Plus, RefreshLeft } from '@element-plus/icons-vue'
import { formatExtraValue, type ExtraParameter, type ExtraValue } from './parameters'

const props = defineProps<{
  definitions: ExtraParameter[]
  task?: boolean
  values?: Record<string, ExtraValue>
  rowErrors?: Record<number, string>
  hideHeader?: boolean
}>()

const emit = defineEmits<{
  definitions: [ExtraParameter[]]
  overrides: [Record<string, ExtraValue>]
}>()

const fieldId = useId()

const typeLabelMap: Record<ExtraParameter['type'], string> = {
  NUMBER: '数值',
  BOOLEAN: '开关',
  TEXT: '文本',
}

const removedKeys = computed(() => {
  const known = new Set(props.definitions.map((d) => d.key))
  return Object.keys(props.values ?? {}).filter((key) => !known.has(key))
})

const hasTaskOverrides = computed(() => {
  if (!props.task || !props.values) return false
  return props.definitions.some((d) => Object.hasOwn(props.values!, d.key))
})

function clearRemoved(key: string) {
  const updated = { ...props.values }
  delete updated[key]
  emit('overrides', updated)
}

function addDefinition() {
  if (props.definitions.length >= 32) return
  emit('definitions', [
    ...props.definitions,
    { key: '', label: '', type: 'NUMBER', defaultValue: null, min: null, max: null },
  ])
}

function removeDefinition(index: number) {
  emit(
    'definitions',
    props.definitions.filter((_, i) => i !== index),
  )
}

function edit(index: number, values: Partial<ExtraParameter>) {
  emit(
    'definitions',
    props.definitions.map((row, i) => (i === index ? { ...row, ...values } : row)),
  )
}

function setValue(index: number, value: ExtraValue | null | undefined) {
  const def = props.definitions[index]
  if (!props.task) {
    const normalized = def.type === 'TEXT' && value === '' ? null : (value ?? null)
    edit(index, { defaultValue: normalized })
    return
  }
  const updated = { ...props.values }
  if (value == null || (def.type === 'TEXT' && value === '' && def.defaultValue == null)) {
    delete updated[def.key]
  } else {
    updated[def.key] = value
  }
  emit('overrides', updated)
}

function clearAllTaskOverrides() {
  if (!props.values) return
  const known = new Set(props.definitions.map((d) => d.key))
  const next = Object.fromEntries(Object.entries(props.values).filter(([key]) => !known.has(key)))
  emit('overrides', next)
}

function isTaskOverridden(d: ExtraParameter): boolean {
  return Boolean(props.task && props.values && Object.hasOwn(props.values, d.key))
}

function shown(d: ExtraParameter) {
  return props.task ? (props.values?.[d.key] ?? d.defaultValue) : d.defaultValue
}

function booleanRadioValue(d: ExtraParameter): 'DEFAULT' | 'TRUE' | 'FALSE' {
  const val = shown(d)
  if (val === true) return 'TRUE'
  if (val === false) return 'FALSE'
  return 'DEFAULT'
}

function updateBooleanRadio(index: number, v: string | number | boolean | undefined) {
  if (v === 'TRUE') setValue(index, true)
  else if (v === 'FALSE') setValue(index, false)
  else setValue(index, null)
}

function numberRangeHint(d: ExtraParameter): string {
  if (d.min != null && d.max != null) return `范围 ${d.min} ～ ${d.max}`
  if (d.min != null) return `最小 ${d.min}`
  if (d.max != null) return `最大 ${d.max}`
  return ''
}
</script>

<template>
  <section v-if="!task || definitions.length || removedKeys.length" class="extra-fields">
    <!-- 场景定义态 -->
    <template v-if="!task">
      <div v-if="!hideHeader" class="extra-head">
        <div class="extra-head__title">
          <strong>扩展参数</strong>
          <span class="sf-count-pill">{{ definitions.length }} / 32</span>
        </div>
        <ElButton
          type="primary"
          plain
          size="small"
          :icon="Plus"
          :disabled="definitions.length >= 32"
          @click="addDefinition"
        >
          添加参数
        </ElButton>
      </div>

      <div v-if="!definitions.length" class="extra-empty">
        <ElButton size="small" :icon="Plus" @click="addDefinition">添加扩展参数</ElButton>
      </div>

      <div v-else class="extra-card-list">
        <article
          v-for="(d, index) in definitions"
          :key="index"
          class="extra-card"
          :class="{ 'is-invalid': Boolean(rowErrors?.[index]) }"
        >
          <header class="extra-card__head">
            <div class="extra-card__badge">
              <span class="extra-card__index">#{{ index + 1 }}</span>
              <ElTag size="small" effect="plain" type="info">{{ typeLabelMap[d.type] }}</ElTag>
            </div>
            <div class="extra-card__actions">
              <ElButton
                v-if="d.defaultValue != null"
                link
                size="small"
                @click="setValue(index, null)"
              >
                使用算法默认
              </ElButton>
              <ElButton
                link
                type="danger"
                size="small"
                :icon="Delete"
                @click="removeDefinition(index)"
              >
                移除参数
              </ElButton>
            </div>
          </header>

          <div class="extra-card__row-identity">
            <div class="extra-cell">
              <label :for="`${fieldId}-label-${index}`" class="extra-cell__label">
                <span>显示名称</span>
                <span class="extra-cell__req">*</span>
              </label>
              <ElInput
                :id="`${fieldId}-label-${index}`"
                :model-value="d.label"
                maxlength="64"
                placeholder="例如：最小人数"
                @update:model-value="edit(index, { label: $event })"
              />
            </div>

            <div class="extra-cell">
              <label :for="`${fieldId}-key-${index}`" class="extra-cell__label">
                <span>参数编码</span>
                <span class="extra-cell__req">*</span>
              </label>
              <ElInput
                :id="`${fieldId}-key-${index}`"
                :model-value="d.key"
                maxlength="64"
                placeholder="例如：min_count"
                class="extra-mono-input"
                @update:model-value="edit(index, { key: $event })"
              />
            </div>

            <div class="extra-cell">
              <label :for="`${fieldId}-type-${index}`" class="extra-cell__label">
                <span>类型</span>
              </label>
              <ElSelect
                :id="`${fieldId}-type-${index}`"
                :model-value="d.type"
                @update:model-value="
                  edit(index, { type: $event, defaultValue: null, min: null, max: null })
                "
              >
                <ElOption label="数值" value="NUMBER" />
                <ElOption label="开关" value="BOOLEAN" />
                <ElOption label="文本" value="TEXT" />
              </ElSelect>
            </div>
          </div>

          <div class="extra-card__row-value" :class="{ 'is-number': d.type === 'NUMBER' }">
            <template v-if="d.type === 'NUMBER'">
              <div class="extra-cell">
                <label :for="`${fieldId}-min-${index}`" class="extra-cell__label">
                  <span>最小值</span>
                </label>
                <ElInputNumber
                  :id="`${fieldId}-min-${index}`"
                  :model-value="d.min ?? undefined"
                  controls-position="right"
                  placeholder="不限"
                  @update:model-value="edit(index, { min: $event ?? null })"
                />
              </div>
              <div class="extra-cell">
                <label :for="`${fieldId}-max-${index}`" class="extra-cell__label">
                  <span>最大值</span>
                </label>
                <ElInputNumber
                  :id="`${fieldId}-max-${index}`"
                  :model-value="d.max ?? undefined"
                  controls-position="right"
                  placeholder="不限"
                  @update:model-value="edit(index, { max: $event ?? null })"
                />
              </div>
              <div class="extra-cell">
                <label :for="`${fieldId}-def-${index}`" class="extra-cell__label">
                  <span>默认值</span>
                </label>
                <ElInputNumber
                  :id="`${fieldId}-def-${index}`"
                  :model-value="(shown(d) as number) ?? undefined"
                  controls-position="right"
                  :min="d.min ?? undefined"
                  :max="d.max ?? undefined"
                  placeholder="算法默认"
                  @update:model-value="setValue(index, $event)"
                />
              </div>
            </template>

            <div v-else-if="d.type === 'BOOLEAN'" class="extra-cell">
              <span class="extra-cell__label">默认值</span>
              <ElRadioGroup
                :model-value="booleanRadioValue(d)"
                size="small"
                class="extra-bool-group"
                @update:model-value="updateBooleanRadio(index, $event)"
              >
                <ElRadioButton value="DEFAULT">算法默认</ElRadioButton>
                <ElRadioButton value="TRUE">开</ElRadioButton>
                <ElRadioButton value="FALSE">关</ElRadioButton>
              </ElRadioGroup>
            </div>

            <div v-else class="extra-cell">
              <label :for="`${fieldId}-def-${index}`" class="extra-cell__label">
                <span>默认值</span>
              </label>
              <ElInput
                :id="`${fieldId}-def-${index}`"
                :model-value="(shown(d) as string) ?? ''"
                maxlength="256"
                clearable
                placeholder="留空则使用算法默认"
                @update:model-value="setValue(index, $event)"
              />
            </div>
          </div>

          <p v-if="rowErrors?.[index]" class="extra-card__error" role="alert">
            {{ rowErrors[index] }}
          </p>
        </article>
      </div>
    </template>

    <!-- 任务覆盖态 -->
    <template v-else>
      <div v-if="definitions.length" class="extra-task-wrap">
        <div class="extra-head">
          <div class="extra-head__title">
            <strong>扩展参数</strong>
          </div>
          <ElButton
            v-if="hasTaskOverrides"
            link
            type="primary"
            size="small"
            :icon="RefreshLeft"
            @click="clearAllTaskOverrides"
          >
            恢复场景默认
          </ElButton>
        </div>

        <div class="extra-task-grid">
          <div
            v-for="(d, index) in definitions"
            :key="d.key || index"
            class="extra-task-item"
            :class="{
              'is-overridden': isTaskOverridden(d),
              'is-full': d.type === 'TEXT',
            }"
          >
            <div class="extra-task-item__head">
              <label :for="`${fieldId}-task-${index}`" class="extra-task-item__label">
                <span>{{ d.label || d.key }}</span>
                <span v-if="isTaskOverridden(d)" class="override-dot" title="已自定义调整" />
              </label>
              <ElTooltip
                v-if="isTaskOverridden(d)"
                :content="`恢复场景默认：${formatExtraValue(d.type, d.defaultValue)}`"
                placement="top"
              >
                <button type="button" class="reset-inline" @click="setValue(index, null)">
                  恢复场景默认
                </button>
              </ElTooltip>
              <span v-else class="default-hint">
                {{ d.defaultValue == null ? '算法默认' : '场景默认' }}
              </span>
            </div>

            <template v-if="d.type === 'NUMBER'">
              <ElInputNumber
                :id="`${fieldId}-task-${index}`"
                :model-value="(shown(d) as number) ?? undefined"
                controls-position="right"
                :min="d.min ?? undefined"
                :max="d.max ?? undefined"
                placeholder="算法默认"
                @update:model-value="setValue(index, $event)"
              />
              <span v-if="numberRangeHint(d)" class="extra-task-item__hint">
                {{ numberRangeHint(d) }}
              </span>
            </template>

            <template v-else-if="d.type === 'BOOLEAN'">
              <ElRadioGroup
                v-if="d.defaultValue == null"
                :model-value="booleanRadioValue(d)"
                size="small"
                class="extra-bool-group"
                @update:model-value="updateBooleanRadio(index, $event)"
              >
                <ElRadioButton value="DEFAULT">算法默认</ElRadioButton>
                <ElRadioButton value="TRUE">开</ElRadioButton>
                <ElRadioButton value="FALSE">关</ElRadioButton>
              </ElRadioGroup>
              <ElSelect
                v-else
                :id="`${fieldId}-task-${index}`"
                clearable
                :model-value="(shown(d) as boolean) ?? undefined"
                @update:model-value="setValue(index, typeof $event === 'boolean' ? $event : null)"
              >
                <ElOption label="开" :value="true" />
                <ElOption label="关" :value="false" />
              </ElSelect>
            </template>

            <ElInput
              v-else
              :id="`${fieldId}-task-${index}`"
              :model-value="(shown(d) as string) ?? ''"
              maxlength="256"
              clearable
              placeholder="留空则使用默认"
              @update:model-value="setValue(index, $event)"
            />
          </div>
        </div>
      </div>

      <div v-for="key in removedKeys" :key="key" class="removed-extra-row">
        <span class="removed-extra-row__text">{{ key }} 已从场景移除</span>
        <ElButton link type="primary" size="small" @click="clearRemoved(key)"
          >清除旧覆盖值</ElButton
        >
      </div>
    </template>
  </section>
</template>

<style scoped>
.extra-fields {
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 100%;
}

.extra-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.extra-head__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-primary);
}

.extra-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 18px 16px;
  border-radius: var(--sf-radius-md);
  border: 1px dashed var(--sf-border-strong);
  background: var(--sf-surface);
  text-align: center;
}

.extra-card-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.extra-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px 14px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
}

.extra-card.is-invalid {
  border-color: var(--sf-danger);
  background: var(--sf-danger-soft);
}

.extra-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.extra-card__badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.extra-card__index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 20px;
  padding: 0 6px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-muted);
  color: var(--sf-text-secondary);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.extra-card__actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.extra-card__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.extra-card__row-identity {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1.15fr) 112px;
  gap: 10px 12px;
}

.extra-card__row-value {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px 12px;
}

.extra-card__row-value.is-number {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.extra-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.extra-cell__label {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: var(--sf-fs-caption);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.extra-cell__req {
  color: var(--sf-danger);
}

.extra-cell :deep(.el-input-number),
.extra-cell :deep(.el-select) {
  width: 100%;
}

.extra-mono-input :deep(.el-input__inner) {
  font-family: var(--sf-font-mono);
}

.extra-bool-group {
  display: flex;
  width: 100%;
}

.extra-bool-group :deep(.el-radio-button) {
  flex: 1;
}

.extra-bool-group :deep(.el-radio-button__inner) {
  width: 100%;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.extra-card__error {
  margin: 0;
  font-size: var(--sf-fs-caption);
  color: var(--sf-danger);
  line-height: 1.4;
}

/* Task override mode */
.extra-task-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

.extra-task-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 14px;
}

.extra-task-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.extra-task-item.is-full {
  grid-column: 1 / -1;
}

.extra-task-item__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 20px;
}

.extra-task-item__label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.extra-task-item__hint {
  font-size: 11px;
  color: var(--sf-text-muted);
}

.extra-task-item :deep(.el-input-number),
.extra-task-item :deep(.el-select) {
  width: 100%;
}

.extra-task-item.is-overridden :deep(.el-input__wrapper),
.extra-task-item.is-overridden :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--sf-primary-border) inset;
  background: #fafcff;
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

.removed-extra-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-warning-soft);
  border: 1px solid var(--sf-warning-border);
  font-size: var(--sf-fs-caption);
  color: var(--sf-warning);
}

@media (max-width: 620px) {
  .extra-card__row-identity,
  .extra-card__row-value.is-number,
  .extra-task-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
