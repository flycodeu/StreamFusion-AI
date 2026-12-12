<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElMessage,
  ElSwitch,
} from 'element-plus'
import { errorText, requestJson } from '../../api/client'

export interface NodeAccountItem {
  id: number
  username: string
  isActive: boolean
  isSuperuser: boolean
  role: string
  status: 'active' | 'locked' | 'disabled' | string
  online: boolean
  failedCount: number
  lockedUntil: string | null
  lastLogin: string | null
  dateJoined: string | null
  isSelf: boolean
}

const props = defineProps<{
  mode: 'create' | 'edit' | 'password'
  account: NodeAccountItem | null
}>()

const emit = defineEmits<{
  close: []
  saved: []
}>()

const form = ref({
  username: props.account?.username ?? '',
  isActive: props.account?.isActive ?? true,
  isSuperuser: props.account?.isSuperuser ?? false,
  password: '',
  confirmPassword: '',
})
const submitted = ref(false)
const busy = ref(false)
const error = ref('')

const title = computed(() => {
  if (props.mode === 'create') return '新建节点账号'
  if (props.mode === 'edit') return `编辑账号 · ${props.account?.username ?? ''}`
  return `重置密码 · ${props.account?.username ?? ''}`
})

const usernameError = computed(() => {
  if (props.mode === 'password') return ''
  const v = form.value.username.trim()
  if (!v) return '请输入账号名'
  if (!/^[A-Za-z0-9][A-Za-z0-9_.-]{3,7}$/.test(v)) {
    return '账号须为 4–8 位，以字母或数字开头，支持 _ . -'
  }
  return ''
})

const passwordError = computed(() => {
  if (props.mode === 'edit') return ''
  const p = form.value.password
  if (!p) return '请输入密码'
  if (p.length < 8 || p.length > 12) return '密码长度须为 8–12 位'
  return ''
})

const confirmError = computed(() => {
  if (props.mode === 'edit') return ''
  if (!form.value.confirmPassword) return '请再次输入密码'
  if (form.value.confirmPassword !== form.value.password) return '两次输入的密码不一致'
  return ''
})

async function submit(): Promise<void> {
  submitted.value = true
  error.value = ''
  if (busy.value || usernameError.value || passwordError.value || confirmError.value) return
  busy.value = true
  try {
    if (props.mode === 'create') {
      await requestJson('/node/api/accounts/', {
        method: 'POST',
        body: {
          username: form.value.username.trim(),
          password: form.value.password,
          confirmPassword: form.value.confirmPassword,
          isSuperuser: form.value.isSuperuser,
        },
      })
      ElMessage.success('账号已创建')
    } else if (props.mode === 'edit' && props.account) {
      await requestJson(`/node/api/accounts/${props.account.id}/`, {
        method: 'PATCH',
        body: {
          username: form.value.username.trim(),
          isActive: form.value.isActive,
          isSuperuser: form.value.isSuperuser,
        },
      })
      ElMessage.success('账号信息已保存')
    } else if (props.mode === 'password' && props.account) {
      await requestJson(`/node/api/accounts/${props.account.id}/password/`, {
        method: 'POST',
        body: {
          password: form.value.password,
          confirmPassword: form.value.confirmPassword,
        },
      })
      ElMessage.success('账号密码已重置')
    }
    emit('saved')
  } catch (err) {
    error.value = errorText(err, '保存失败', 'write')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    :title="title"
    width="460px"
    align-center
    :close-on-click-modal="!busy"
    @close="emit('close')"
  >
    <ElAlert
      v-if="error"
      :title="error"
      type="error"
      show-icon
      :closable="false"
      class="dialog-alert"
    />

    <ElForm label-position="top" :disabled="busy" @submit.prevent="submit">
      <ElFormItem
        v-if="mode !== 'password'"
        label="账号（4–8 位字母或数字开头）"
        required
        :error="submitted ? usernameError : ''"
      >
        <ElInput v-model="form.username" maxlength="8" autocomplete="off" />
      </ElFormItem>

      <template v-if="mode !== 'edit'">
        <ElFormItem
          label="密码（8–12 位）"
          required
          :error="submitted ? passwordError : ''"
        >
          <ElInput
            v-model="form.password"
            type="password"
            show-password
            maxlength="12"
            autocomplete="new-password"
          />
        </ElFormItem>
        <ElFormItem
          label="确认密码"
          required
          :error="submitted ? confirmError : ''"
        >
          <ElInput
            v-model="form.confirmPassword"
            type="password"
            show-password
            maxlength="12"
            autocomplete="new-password"
          />
        </ElFormItem>
      </template>

      <ElFormItem v-if="mode === 'edit'" label="账号启用状态">
        <ElSwitch v-model="form.isActive" active-text="启用" inactive-text="禁用" />
      </ElFormItem>

      <ElFormItem v-if="mode !== 'password'" label="节点管理员权限">
        <ElSwitch
          v-model="form.isSuperuser"
          active-text="管理员（可管理账号）"
          inactive-text="只读观察"
        />
      </ElFormItem>
    </ElForm>

    <template #footer>
      <ElButton :disabled="busy" @click="emit('close')">取消</ElButton>
      <ElButton type="primary" :loading="busy" @click="submit">保存</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.dialog-alert {
  margin-bottom: 14px;
}
</style>
