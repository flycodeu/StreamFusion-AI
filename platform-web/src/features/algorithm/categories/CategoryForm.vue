<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElDialog, ElForm, ElFormItem, ElInput } from 'element-plus'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { confirmDanger } from '../../../utils/confirm'
import { ApiRequestError } from '../../../lib/http/error'
import {
  codePattern,
  createCategory,
  getCategory,
  updateCategory,
  type ScenarioCategory,
} from './api/api'
import ConflictReview from '../scenarios/ConflictReview.vue'
import { difference } from '../scenarios/compare'
const props = defineProps<{ category: ScenarioCategory | null }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const base = ref(props.category),
  remote = ref<ScenarioCategory | null>(null),
  name = ref(base.value?.name ?? ''),
  code = ref(base.value?.code ?? ''),
  validation = ref('')
const { loading, error, run, captureScope } = useAsyncLoader()
const dirty = computed(
  () => name.value !== (base.value?.name ?? '') || code.value !== (base.value?.code ?? ''),
)
async function close() {
  if (loading.value) return
  const alive = captureScope()
  if (
    (!dirty.value || (await confirmDanger('放弃尚未保存的分类修改？', '关闭编辑', '放弃修改'))) &&
    alive()
  )
    emit('close')
}
async function save() {
  if (loading.value) return
  const text = name.value.trim(),
    key = code.value.trim()
  validation.value =
    !text || [...text].length > 64
      ? '分类名称须为 1 至 64 个字符。'
      : !codePattern.test(key)
        ? '编码须以大写字母开头，可包含大写字母、数字及下划线，最多 32 位。'
        : ''
  if (validation.value) return
  await run(
    () => (base.value ? updateCategory(base.value, text) : createCategory(key, text)),
    () => emit('saved'),
  )
}
async function compare() {
  const category = base.value
  if (!category) return
  await run(
    () => getCategory(category.id),
    (row) => {
      remote.value = row
    },
  )
}
function resolve(keepLocal: boolean) {
  if (!remote.value) return
  base.value = remote.value
  if (!keepLocal) name.value = remote.value.name
  remote.value = null
  error.value = null
}
</script>
<template>
  <ElDialog
    :model-value="true"
    :title="base ? '编辑分类' : '新增分类'"
    width="min(470px,96vw)"
    append-to-body
    :before-close="close"
  >
    <ElForm label-position="top" :disabled="loading" @submit.prevent="save">
      <ElFormItem label="分类名称" required
        ><ElInput v-model="name" placeholder="例如：设备运行"
      /></ElFormItem>
      <ElFormItem label="分类编码" required
        ><ElInput v-model="code" :disabled="!!base" maxlength="32" placeholder="例如：EQUIPMENT"
      /></ElFormItem>
    </ElForm>
    <p v-if="validation" role="alert">{{ validation }}</p>
    <RequestError :error="error" />
    <ElButton
      v-if="base && error instanceof ApiRequestError && error.code === 'VERSION_CONFLICT'"
      @click="compare"
      >比较最新分类</ElButton
    >
    <ConflictReview
      v-if="remote"
      :rows="difference('分类名称', name, remote.name)"
      :version="remote.version"
      @cancel="remote = null"
      @apply="resolve"
    />
    <template #footer
      ><ElButton :disabled="loading" @click="close">取消</ElButton
      ><ElButton type="primary" :loading="loading" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
