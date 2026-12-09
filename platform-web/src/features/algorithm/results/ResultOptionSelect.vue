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
function load(keyword = '') {
  return run(
    () => options(props.kind, { dateFrom: props.range[0], dateTo: props.range[1], keyword }),
    (p) => {
      items.value = p.items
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
    @visible-change="(open) => open && load()"
  >
    <ElOption
      v-for="o in items"
      :key="o.id"
      :label="kind === 'REASON' ? resultType(o.name, o.name) : o.name"
      :value="o.id"
    />
  </ElSelect>
  <RequestError v-if="error" :error="error" compact />
</template>
