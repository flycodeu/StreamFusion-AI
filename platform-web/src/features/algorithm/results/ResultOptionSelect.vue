<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElOption, ElSelect } from 'element-plus'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import RequestError from '../../../components/feedback/RequestError.vue'
import { options } from './api'
import { resultType, type Option, type OptionKind } from './model'

const props = defineProps<{ kind: OptionKind; range: [string, string]; label: string }>()
const model = defineModel<string>({ required: true })
const items = ref<Option[]>([])
const { loading, error, run } = useAsyncLoader()
const searchText = ref('')
const selected = ref<Option>()
function rememberSelection(id: string) {
  selected.value = items.value.find((item) => item.id === id)
}
function labelFor(option: Option) {
  if (props.kind !== 'REASON') return option.name
  return resultType(
    option.id,
    option.name === option.id && /^[A-Z0-9_]+$/.test(option.id) ? '其他结果类型' : option.name,
  )
}
function load(keyword = '') {
  const range = props.range
  // The events API searches reason identifiers. Match Chinese labels locally instead.
  const matchLabel = props.kind === 'REASON' && /[\u3400-\u9fff]/u.test(keyword)
  searchText.value = keyword
  items.value = []
  return run(
    () =>
      options(props.kind, {
        dateFrom: range[0],
        dateTo: range[1],
        keyword: matchLabel ? undefined : keyword,
      }),
    (p) => {
      if (props.range !== range) return
      items.value = matchLabel
        ? p.items.filter((o) => labelFor(o).includes(keyword.trim()))
        : p.items
      if (items.value.some((item) => item.id === model.value)) rememberSelection(model.value)
    },
  )
}
watch(
  () => props.range,
  () => {
    items.value = []
  },
)
</script>
<template>
  <ElSelect
    v-model="model"
    :aria-label="label"
    :placeholder="'全部' + label"
    clearable
    filterable
    remote
    :remote-method="load"
    :loading="loading"
    value-on-clear=""
    @change="rememberSelection"
    @visible-change="(open) => open && load()"
  >
    <template v-if="selected && model === selected.id" #label>{{ labelFor(selected) }}</template>
    <template v-if="error" #empty>
      <RequestError
        class="option-error"
        :error="error"
        :action="'加载' + label + '选项'"
        compact
        @retry="load(searchText)"
      />
    </template>
    <ElOption v-for="o in items" :key="o.id" :label="labelFor(o)" :value="o.id">
      <span :title="kind === 'REASON' && labelFor(o) === '其他结果类型' ? o.id : undefined">{{
        labelFor(o)
      }}</span>
    </ElOption>
  </ElSelect>
</template>
<style scoped>
.option-error {
  padding: 6px 14px;
}
</style>
