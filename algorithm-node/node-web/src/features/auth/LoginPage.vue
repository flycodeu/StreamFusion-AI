<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElAlert, ElButton, ElForm, ElFormItem, ElInput, ElTag } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'
import { errorText } from '../../api/client'
import { sessionState, signIn } from '../../session/state'
import brandLogo from '../../assets/favicon.svg'

const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const busy = ref(false)
const submitted = ref(false)
const error = ref('')

const userError = computed(() => (username.value.trim() ? '' : '请输入账号'))
const pwdError = computed(() => (password.value ? '' : '请输入密码'))

async function submit(): Promise<void> {
  submitted.value = true
  error.value = ''
  if (busy.value || userError.value || pwdError.value) return
  busy.value = true
  try {
    await signIn(username.value.trim(), password.value)
    const next =
      typeof route.query.next === 'string' &&
      route.query.next.startsWith('/') &&
      !route.query.next.startsWith('//')
        ? route.query.next
        : '/'
    await router.replace(next === '/login' ? '/' : next)
  } catch (err) {
    error.value = errorText(err, '登录失败，请检查账号和密码', 'login')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-card sf-card">
      <header class="login-head">
        <div class="login-brand">
          <img :src="brandLogo" alt="" width="36" height="36" />
          <div>
            <h1>StreamFusion 节点控制台</h1>
            <p>边缘算法节点运行状态与任务接入管理</p>
          </div>
        </div>
        <ElTag size="small" effect="plain" type="info">
          {{ (sessionState.node.environment || 'local').toUpperCase() }}
        </ElTag>
      </header>

      <ElAlert
        v-if="error"
        :title="error"
        type="error"
        show-icon
        :closable="false"
        class="login-alert"
      />

      <ElForm label-position="top" :disabled="busy" @submit.prevent="submit">
        <ElFormItem label="节点账号" :error="submitted ? userError : ''">
          <ElInput
            v-model="username"
            :prefix-icon="User"
            placeholder="请输入账号"
            autocomplete="username"
            maxlength="32"
          />
        </ElFormItem>
        <ElFormItem label="登录密码" :error="submitted ? pwdError : ''">
          <ElInput
            v-model="password"
            type="password"
            :prefix-icon="Lock"
            placeholder="请输入密码"
            show-password
            autocomplete="current-password"
          />
        </ElFormItem>
        <ElButton
          type="primary"
          native-type="submit"
          size="large"
          :loading="busy"
          class="login-submit"
        >
          登录控制台
        </ElButton>
      </ElForm>
    </section>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100dvh;
  display: grid;
  place-items: center;
  padding: 24px 16px;
  background: radial-gradient(circle at top right, #dbeafe 0%, #f4f6f9 48%);
}

.login-card {
  width: 100%;
  max-width: 420px;
  padding: 28px 28px 24px;
  box-shadow: var(--sf-shadow-md);
}

.login-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 22px;
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.login-brand h1 {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--sf-text-primary);
}

.login-brand p {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--sf-text-secondary);
}

.login-alert {
  margin-bottom: 16px;
}

.login-submit {
  width: 100%;
  margin-top: 8px;
}
</style>
