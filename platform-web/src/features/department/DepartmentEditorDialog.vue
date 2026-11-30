<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import {
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
} from 'element-plus'
import * as api from '../../api/departments/api'
import type { Department } from '../../api/departments/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import { flattenTree, treeIds } from '../../utils/tree'

const props = defineProps<{ allRows: Department[] }>()
const emit = defineEmits<{ saved: [] }>()

const open = ref(false)
const editing = ref<Department | null>(null)
const submitted = ref(false)
const saving = ref(false)
const formError = ref<unknown>(null)
const form = reactive({ parentId: null as string | null, name: '', sortOrder: 0 })
const captureScope = usePageScope()

const parentCandidates = computed(() =>
  flattenTree(props.allRows).filter(
    (item) => !editing.value || !treeIds(editing.value).has(item.id),
  ),
)

function openCreate(parent: Department | null = null): void {
  editing.value = null
  submitted.value = false
  formError.value = null
  Object.assign(form, { parentId: parent?.id || null, name: '', sortOrder: 0 })
  open.value = true
}

function openEdit(node: Department): void {
  editing.value = node
  submitted.value = false
  formError.value = null
  Object.assign(form, { parentId: node.parentId, name: node.name, sortOrder: node.sortOrder })
  open.value = true
}

async function save(): Promise<void> {
  submitted.value = true
  if (!form.name.trim() || saving.value) return
  saving.value = true
  const inScope = captureScope()
  formError.value = null
  try {
    if (editing.value)
      await api.updateDepartment({
        ...editing.value,
        parentId: form.parentId || null,
        name: form.name.trim(),
        sortOrder: form.sortOrder,
      })
    else
      await api.createDepartment({
        parentId: form.parentId || null,
        name: form.name.trim(),
        sortOrder: form.sortOrder,
      })
    if (!inScope()) return
    open.value = false
    emit('saved')
  } catch (cause) {
    if (inScope()) formError.value = cause
  } finally {
    if (inScope()) saving.value = false
  }
}

defineExpose({ openCreate, openEdit })
</script>

<template>
  <ElDialog
    v-model="open"
    :title="editing ? '编辑部门' : '新建部门'"
    width="520px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <RequestError :error="formError" />
    <ElForm label-position="top" :disabled="saving" @submit.prevent="save">
      <ElFormItem
        label="部门名称"
        required
        :error="submitted && !form.name.trim() ? '请输入部门名称' : ''"
        ><ElInput v-model="form.name" maxlength="64"
      /></ElFormItem>
      <ElFormItem label="上级部门"
        ><ElSelect v-model="form.parentId" clearable placeholder="根部门"
          ><ElOption
            v-for="node in parentCandidates"
            :key="node.id"
            :label="node.name"
            :value="node.id" /></ElSelect
      ></ElFormItem>
      <ElFormItem label="排序"
        ><ElInputNumber
          v-model="form.sortOrder"
          :min="0"
          :max="10000"
          :precision="0"
          controls-position="right"
      /></ElFormItem>
    </ElForm>
    <template #footer
      ><ElButton :disabled="saving" @click="open = false">取消</ElButton
      ><ElButton type="primary" :loading="saving" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
