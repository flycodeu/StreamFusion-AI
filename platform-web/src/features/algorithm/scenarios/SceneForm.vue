<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElButton, ElDialog, ElForm, ElFormItem, ElInput } from 'element-plus'
import type { Scene } from './types'
import CategorySelect from '../categories/CategorySelect.vue'
import { createScene, editScene, getScene } from './api'
import { ApiRequestError } from '../../../lib/http/error'
import ConflictReview from './ConflictReview.vue'
import { difference } from './compare'
import RequestError from '../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../composables/usePageScope'
import { confirmDanger } from '../../../utils/confirm'

const props = defineProps<{ scene: Scene | null }>()
const emit = defineEmits<{ close: []; saved: [Scene] }>()
const base = ref(props.scene)
function initial(scene: Scene | null) {
  return {
    name: scene?.name ?? '',
    scenarioCode: scene?.scenarioCode ?? '',
    category: scene?.category ?? '',
  }
}
const form = reactive(initial(base.value))
const categoryLabel = ref(base.value?.categoryName ?? '')
const remote = ref<Scene | null>(null)
const differences = computed(() =>
  remote.value
    ? [
        ...difference('场景名称', form.name, remote.value.name),
        ...(form.category === remote.value.category
          ? []
          : difference('分类', categoryLabel.value, remote.value.categoryName)),
      ]
    : [],
)
function resolve(keepLocal: boolean) {
  if (!remote.value) return
  base.value = remote.value
  if (!keepLocal) {
    Object.assign(form, initial(remote.value))
    categoryLabel.value = remote.value.categoryName
  }
  remote.value = null
  error.value = null
  fieldError.value = ''
}
const dirty = computed(() => JSON.stringify(form) !== JSON.stringify(initial(base.value)))
const busy = ref(false),
  error = ref<unknown>(null),
  fieldError = ref('')
const capture = usePageScope()
async function close() {
  const alive = capture()
  if (
    !busy.value &&
    (!dirty.value || (await confirmDanger('放弃尚未保存的基础资料？', '关闭编辑', '放弃修改'))) &&
    alive()
  )
    emit('close')
}
async function reload() {
  if (!base.value || busy.value) return
  const alive = capture()
  busy.value = true
  try {
    const latest = await getScene(base.value.id)
    if (alive()) remote.value = latest
  } catch (e) {
    if (alive()) error.value = e
  } finally {
    busy.value = false
  }
}
async function save() {
  if (busy.value) return
  const name = form.name.trim()
  const scenarioCode = form.scenarioCode.trim()
  fieldError.value =
    !name || [...name].length > 64
      ? '名称须为 1 至 64 个字符。'
      : !base.value && !/^[a-z][a-z0-9_]{0,63}$/.test(scenarioCode)
        ? '编码须以小写字母开头，只能包含小写字母、数字或下划线，最多 64 位。'
        : !form.category
          ? '请选择场景分类。'
          : ''
  if (fieldError.value) return
  const alive = capture()
  busy.value = true
  error.value = null
  try {
    const input = { name, scenarioCode, category: form.category }
    const result = base.value ? await editScene(base.value, input) : await createScene(input)
    if (alive()) emit('saved', result)
  } catch (e) {
    if (alive()) error.value = e
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <ElDialog
    :model-value="true"
    :title="base ? '编辑场景' : '新增场景'"
    width="min(520px, 96vw)"
    :before-close="close"
    append-to-body
  >
    <ElForm label-position="top" :disabled="busy" @submit.prevent="save">
      <ElFormItem label="场景名称" required
        ><ElInput v-model="form.name" placeholder="例如：未戴安全帽"
      /></ElFormItem>
      <ElFormItem label="场景编码" required
        ><ElInput
          v-model="form.scenarioCode"
          :disabled="!!base"
          placeholder="与算法平台一致，例如 helmet_missing"
      /></ElFormItem>
      <ElFormItem label="分类" required
        ><CategorySelect
          v-model="form.category"
          :initial-label="categoryLabel"
          placeholder="请选择分类"
          empty-text="暂无分类，请先在分类管理中添加"
          @selected="categoryLabel = $event"
        />
      </ElFormItem>
    </ElForm>
    <p v-if="fieldError" role="alert">{{ fieldError }}</p>
    <RequestError :error="error" /><ElButton
      v-if="error instanceof ApiRequestError && error.code === 'VERSION_CONFLICT' && base"
      @click="reload"
      >比较最新基础资料</ElButton
    >
    <ConflictReview
      v-if="remote"
      :rows="differences"
      :version="remote.version"
      @cancel="remote = null"
      @apply="resolve"
    />
    <template #footer
      ><ElButton :disabled="busy" @click="close">取消</ElButton
      ><ElButton type="primary" :loading="busy" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
