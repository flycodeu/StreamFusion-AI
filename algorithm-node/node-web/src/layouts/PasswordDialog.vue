<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElAlert, ElButton, ElDialog, ElForm, ElFormItem, ElInput, ElMessage } from 'element-plus'
import { errorText } from '../api/client'
import { changeOwnPassword } from '../session/state'

const emit = defineEmits<{ close: [] }>()

const form = ref({
  currentPassword: '',
  newPassword: '',
  confirmPassword: '',
})
const submitted = ref(false)
const busy = ref(false)
const error = ref('')

const currentError = computed(() => (form.value.currentPassword ? '' : '请输入当前密码'))
const newError = computed(() => {
  const len = form.value.newPassword.length
  if (!len) return '请输入新密码'
  if (len < 8 || len > 12) return '密码长度须为 8–12 位'
  return ''
})
const confirmError = computed(() => {
  if (!form.value.confirmPassword) return '请再次输入新密码'
  if (form.value.confirmPassword !== form.value.newPassword) return '两次输入的新密码不一致'
  return ''
})

async function submit(): Promise<void> {
  submitted.value = true
  if (busy.value || currentError.value || newError.value || confirmError.value) return
  busy.value = true
  error.value = ''
  try {
    await changeOwnPassword(
      form.value.currentPassword,
      form.value.newPassword,
      form.value.confirmPassword,
    )
    ElMessage.success('密码已更新')
    emit('close')
  } catch (err) {
    error.value = errorText(err, '修改密码失败', 'write')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    title="修改密码"
    width="440px"
    align-center
    :close-on-click-modal="!busy"
    @close="emit('close')"
  >
    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" class="pwd-alert" />
    <ElForm label-position="top" :disabled="busy" @submit.prevent="submit">
      <ElFormItem label="当前密码" required :error="submitted ? currentError : ''">
        <ElInput
          v-model="form.currentPassword"
          type="password"
          show-password
          autocomplete="current-password"
        />
      </ElFormItem>
      <ElFormItem label="新密码（8–12 位）" required :error="submitted ? newError : ''">
        <ElInput
          v-model="form.newPassword"
          type="password"
          show-password
          maxlength="12"
          autocomplete="new-password"
        />
      </ElFormItem>
      <ElFormItem label="确认新密码" required :error="submitted ? confirmError : ''">
        <ElInput
          v-model="form.confirmPassword"
          type="password"
          show-password
          maxlength="12"
          autocomplete="new-password"
        />
      </ElFormItem>
    </ElForm>
    <template #footer>
      <ElButton :disabled="busy" @click="emit('close')">取消</ElButton>
      <ElButton type="primary" :loading="busy" @click="submit">保存密码</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.pwd-alert {
  margin-bottom: 14px;
}
</style>
