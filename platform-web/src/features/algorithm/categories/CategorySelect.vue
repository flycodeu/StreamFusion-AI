<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElOption, ElSelect } from 'element-plus'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import RequestError from '../../../components/feedback/RequestError.vue'
import { categoryOptions } from './api/api'

interface Choice {
  value: string
  label: string
}
const props = defineProps<{
  modelValue: string
  initialLabel?: string
  placeholder: string
  emptyText: string
  clearable?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [string]; selected: [string] }>()
const { run, loading, error } = useAsyncLoader()
const rows = ref<Choice[]>([]),
  selected = ref<Choice | null>(null)
const query = ref(''),
  page = ref(0),
  hasMore = ref(false)
const selectedLabel = computed(
  () =>
    rows.value.find((r) => r.value === props.modelValue)?.label ??
    (selected.value?.value === props.modelValue
      ? selected.value.label
      : props.initialLabel || props.modelValue),
)
function fetchPage(keyword: string, n: number) {
  if (n === 1) {
    rows.value = []
    page.value = 0
    hasMore.value = false
  }
  query.value = keyword
  return run(
    () => categoryOptions(keyword, n),
    (result) => {
      const existing = new Set(rows.value.map((item) => item.value))
      rows.value.push(...result.items.filter((item) => !existing.has(item.value)))
      hasMore.value = n * result.size < result.total
      page.value = n
    },
  )
}
function change(value?: string) {
  selected.value = rows.value.find((item) => item.value === value) ?? null
  emit('update:modelValue', value || '')
  emit('selected', selected.value?.label ?? '')
}
</script>
<template>
  <ElSelect
    :model-value="modelValue"
    :placeholder="placeholder"
    :aria-label="placeholder"
    :clearable="clearable"
    filterable
    remote
    :remote-method="(text: string) => fetchPage(text, 1)"
    :loading="loading && page === 0"
    @update:model-value="change"
  >
    <template #label>{{ selectedLabel }}</template>
    <template #empty>
      <RequestError v-if="error" :error="error" />
      <span v-else>{{ loading ? '读取中…' : query ? '未找到匹配项' : emptyText }}</span>
    </template>
    <ElOption v-for="row in rows" :key="row.value" :value="row.value" :label="row.label" />
    <template v-if="error || hasMore" #footer>
      <RequestError v-if="error && rows.length" :error="error" />
      <ElButton link type="primary" :loading="loading" @click="fetchPage(query, page + 1)">{{
        error ? '重试' : '加载更多'
      }}</ElButton>
    </template>
  </ElSelect>
</template>
