<script setup lang="ts">
import { ElButton, ElInput, ElInputNumber, ElSelect, ElOption } from 'element-plus'
import { computed } from 'vue'
import type { ExtraParameter, ExtraValue } from './parameters'

const props = defineProps<{
  definitions: ExtraParameter[]
  task?: boolean
  values?: Record<string, ExtraValue>
}>()
const emit = defineEmits<{
  definitions: [ExtraParameter[]]
  overrides: [Record<string, ExtraValue>]
}>()
const removedKeys = computed(() => {
  const known = new Set(props.definitions.map((d) => d.key))
  return Object.keys(props.values ?? {}).filter((key) => !known.has(key))
})
function clearRemoved(key: string) {
  const updated = { ...props.values }
  delete updated[key]
  emit('overrides', updated)
}
function edit(index: number, values: Partial<ExtraParameter>) {
  emit(
    'definitions',
    props.definitions.map((row, i) => (i === index ? { ...row, ...values } : row)),
  )
}
function setValue(index: number, value: ExtraValue | null | undefined) {
  const key = props.definitions[index].key
  if (!props.task) {
    edit(index, { defaultValue: value ?? null })
    return
  }
  const updated = { ...props.values }
  if (value == null) delete updated[key]
  else updated[key] = value
  emit('overrides', updated)
}
function shown(d: ExtraParameter) {
  return props.task ? (props.values?.[d.key] ?? d.defaultValue) : d.defaultValue
}
</script>
<template>
  <section v-if="!task || definitions.length || removedKeys.length" class="extra-fields">
    <div class="field-heading">
      <strong>扩展参数</strong>
      <ElButton
        v-if="!task"
        link
        type="primary"
        :disabled="definitions.length >= 32"
        @click="
          emit('definitions', [
            ...definitions,
            { key: '', label: '', type: 'NUMBER', defaultValue: null },
          ])
        "
        >添加参数</ElButton
      >
    </div>
    <div v-for="(d, index) in definitions" :key="index" class="extra-row">
      <template v-if="!task">
        <label
          >参数编码<ElInput
            :model-value="d.key"
            maxlength="64"
            @update:model-value="edit(index, { key: $event })"
        /></label>
        <label
          >显示名称<ElInput
            :model-value="d.label"
            maxlength="64"
            @update:model-value="edit(index, { label: $event })"
        /></label>
        <label
          >类型<ElSelect
            :model-value="d.type"
            @update:model-value="
              edit(index, { type: $event, defaultValue: null, min: null, max: null })
            "
          >
            <ElOption label="数值" value="NUMBER" /><ElOption
              label="开关"
              value="BOOLEAN"
            /><ElOption label="文本" value="TEXT" /> </ElSelect
        ></label>
        <template v-if="d.type === 'NUMBER'">
          <label
            >最小值<ElInputNumber
              :model-value="d.min ?? undefined"
              :controls="false"
              @update:model-value="edit(index, { min: $event ?? null })"
          /></label>
          <label
            >最大值<ElInputNumber
              :model-value="d.max ?? undefined"
              :controls="false"
              @update:model-value="edit(index, { max: $event ?? null })"
          /></label>
        </template>
      </template>
      <label
        >{{ task ? d.label : '默认值' }}
        <ElInputNumber
          v-if="d.type === 'NUMBER'"
          :model-value="(shown(d) as number) ?? undefined"
          :controls="false"
          :min="d.min ?? undefined"
          :max="d.max ?? undefined"
          @update:model-value="setValue(index, $event)"
        />
        <ElSelect
          v-else-if="d.type === 'BOOLEAN'"
          clearable
          :model-value="(shown(d) as boolean) ?? undefined"
          @update:model-value="setValue(index, typeof $event === 'boolean' ? $event : null)"
        >
          <ElOption label="开" :value="true" /><ElOption label="关" :value="false" />
        </ElSelect>
        <ElInput
          v-else
          :model-value="(shown(d) as string) ?? ''"
          maxlength="256"
          @update:model-value="setValue(index, $event)"
        />
      </label>
      <ElButton v-if="!task" link @click="setValue(index, null)">使用算法默认</ElButton>
      <ElButton
        v-if="!task"
        link
        type="danger"
        @click="
          emit(
            'definitions',
            definitions.filter((_, i) => i !== index),
          )
        "
        >移除参数</ElButton
      >
      <ElButton
        v-else-if="values && Object.hasOwn(values, d.key)"
        link
        type="primary"
        @click="setValue(index, null)"
        >恢复场景默认</ElButton
      >
    </div>
    <div v-for="key in removedKeys" :key="key" class="extra-row">
      <span>{{ key }} 已从场景移除</span
      ><ElButton link @click="clearRemoved(key)">清除旧覆盖值</ElButton>
    </div>
  </section>
</template>
<style scoped>
.extra-fields {
  display: grid;
  gap: 12px;
}
.field-heading,
.extra-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.field-heading {
  justify-content: space-between;
}
.extra-row {
  border-top: 1px solid var(--el-border-color-lighter);
  padding-top: 10px;
}
.extra-row label {
  display: grid;
  gap: 4px;
  flex: 1 1 120px;
  min-width: 100px;
}
.extra-row :deep(.el-input-number) {
  width: 100%;
}
</style>
