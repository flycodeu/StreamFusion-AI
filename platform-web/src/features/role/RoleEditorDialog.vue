<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElButton, ElDialog, ElForm, ElFormItem, ElInput } from 'element-plus'
import * as api from '../../api/roles/api'
import type { Role } from '../../api/roles/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'

const emit = defineEmits<{ saved: [] }>()

const open = ref(false)
const editing = ref<Role | null>(null)
const form = reactive({ code: '', name: '', description: '' })
const submitted = ref(false)
const saving = ref(false)
const formError = ref<unknown>(null)
const captureScope = usePageScope()

const codeError = computed(() => {
  if (editing.value) return ''
  const code = form.code.trim()
  if (!code) return '请输入角色编码'
  if (!/^[A-Z][A-Z0-9_]{1,63}$/.test(code))
    return '请输入 2～64 位编码，以大写字母开头，仅支持大写字母、数字和下划线'
  return code === 'SUPER_ADMIN' ? '该编码为系统保留编码' : ''
})

function openCreate(): void {
  editing.value = null
  submitted.value = false
  formError.value = null
  Object.assign(form, { code: '', name: '', description: '' })
  open.value = true
}

function openEdit(role: Role): void {
  editing.value = role
  submitted.value = false
  formError.value = null
  Object.assign(form, { code: role.code, name: role.name, description: role.description || '' })
  open.value = true
}

async function save(): Promise<void> {
  submitted.value = true
  if (!form.name.trim() || codeError.value || saving.value) return
  saving.value = true
  const inScope = captureScope()
  formError.value = null
  try {
    if (editing.value)
      await api.updateRole({
        ...editing.value,
        name: form.name.trim(),
        description: form.description.trim() || null,
      })
    else
      await api.createRole({
        code: form.code.trim(),
        name: form.name.trim(),
        description: form.description.trim() || null,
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
    :title="editing ? '编辑角色' : '新建角色'"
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
      <ElFormItem label="角色编码" required :error="submitted ? codeError : ''"
        ><ElInput v-model="form.code" :disabled="!!editing" maxlength="64"
      /></ElFormItem>
      <ElFormItem
        label="角色名称"
        required
        :error="submitted && !form.name.trim() ? '请输入角色名称' : ''"
        ><ElInput v-model="form.name" maxlength="64"
      /></ElFormItem>
      <ElFormItem label="说明"
        ><ElInput v-model="form.description" type="textarea" maxlength="255"
      /></ElFormItem>
    </ElForm>
    <template #footer
      ><ElButton :disabled="saving" @click="open = false">取消</ElButton
      ><ElButton type="primary" :loading="saving" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
