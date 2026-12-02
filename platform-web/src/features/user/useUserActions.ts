/**
 * User row lifecycle actions (status toggle, force logout, batch password reset, and hard delete).
 */
import { ref, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiRequestError } from '../../lib/http/error'
import { confirmDanger } from '../../utils/confirm'
import * as api from './api/api'
import type { UserCredentialResult, UserSummary } from './api/types'
import type { PasswordResultItem } from './PasswordResultDialog.vue'

interface UserActionsContext {
  rows: Ref<UserSummary[]>
  page: Ref<number>
  status: Ref<number | null>
  error: Ref<unknown>
  captureScope: () => () => boolean
  revision: () => number
  load: () => Promise<void>
  isProtectedAccount: (row: UserSummary) => boolean
}

export function successfulPasswordResult(user: UserCredentialResult): PasswordResultItem {
  return {
    id: user.id,
    username: user.username,
    success: true,
    temporaryPassword: user.temporaryPassword,
    error: null,
  }
}

export function useUserActions(ctx: UserActionsContext) {
  const deleting = ref(false)
  const forcingLogout = ref<string[]>([])
  const resetting = ref(false)
  const statusChanging = ref<string[]>([])
  const resultDialog = ref(false)
  const resultTitle = ref('密码重置结果')
  const passwordResults = ref<PasswordResultItem[]>([])

  async function changeStatus(row: UserSummary, enabled: boolean): Promise<void> {
    if (ctx.isProtectedAccount(row) || statusChanging.value.includes(row.id) || resetting.value)
      return
    const inScope = ctx.captureScope()
    const current = ctx.revision()
    statusChanging.value.push(row.id)
    ctx.error.value = null
    try {
      const updated = await api.changeUserStatus(row, enabled)
      if (!inScope()) return
      if (
        current === ctx.revision() &&
        typeof ctx.status.value === 'number' &&
        ctx.status.value !== updated.status &&
        ctx.rows.value.length === 1 &&
        ctx.rows.value[0]?.id === row.id &&
        ctx.page.value > 1
      )
        ctx.page.value--
      await ctx.load()
    } catch (cause) {
      if (inScope()) ctx.error.value = cause
    } finally {
      statusChanging.value = statusChanging.value.filter((id) => id !== row.id)
    }
  }

  async function forceLogout(row: UserSummary): Promise<void> {
    if (ctx.isProtectedAccount(row) || forcingLogout.value.includes(row.id)) return
    const inScope = ctx.captureScope()
    forcingLogout.value.push(row.id)
    try {
      const confirmed = await confirmDanger(
        `将结束账号「${row.username}」的当前登录，对方会收到登出提示。账号仍可重新登录。`,
        '强制登出',
        '确认登出',
      )
      if (!confirmed || !inScope()) return
      ctx.error.value = null
      await api.forceLogoutUser(row)
      if (!inScope()) return
      ElMessage.success('已强制登出')
      await ctx.load()
    } catch (cause) {
      if (inScope()) ctx.error.value = cause
    } finally {
      forcingLogout.value = forcingLogout.value.filter((id) => id !== row.id)
    }
  }

  async function resetPasswords(users: UserSummary[]): Promise<void> {
    const targets = users.filter((user) => !ctx.isProtectedAccount(user))
    if (!targets.length || resetting.value) return
    const inScope = ctx.captureScope()
    resetting.value = true
    try {
      const confirmed = await confirmDanger(
        `确认重置 ${targets.length} 个用户的密码？`,
        '重置密码',
        '确认重置',
      )
      if (!confirmed || !inScope()) return
      passwordResults.value = []
      for (const user of targets) {
        if (!inScope()) return
        try {
          const result = await api.resetUserPassword(user)
          if (!inScope()) return
          passwordResults.value.push(successfulPasswordResult(result))
        } catch (cause) {
          if (!inScope()) return
          passwordResults.value.push({
            id: user.id,
            username: user.username,
            success: false,
            temporaryPassword: null,
            error: cause,
          })
          if (cause instanceof ApiRequestError && cause.status === 401) break
        }
      }
      resultTitle.value = '密码重置结果'
      resultDialog.value = true
      await ctx.load()
    } catch (cause) {
      if (inScope()) ctx.error.value = cause
    } finally {
      resetting.value = false
    }
  }

  async function remove(row: UserSummary): Promise<void> {
    if (deleting.value) return
    const inScope = ctx.captureScope()
    const current = ctx.revision()
    deleting.value = true
    try {
      if (!(await confirmDanger(`删除用户“${row.username}”？`, '确认删除')) || !inScope()) return
      await api.deleteUser(row)
      if (!inScope()) return
      if (
        current === ctx.revision() &&
        ctx.rows.value.length === 1 &&
        ctx.rows.value[0]?.id === row.id &&
        ctx.page.value > 1
      )
        ctx.page.value--
      await ctx.load()
    } catch (cause) {
      if (inScope()) ctx.error.value = cause
    } finally {
      deleting.value = false
    }
  }

  return {
    deleting,
    forcingLogout,
    resetting,
    statusChanging,
    resultDialog,
    resultTitle,
    passwordResults,
    changeStatus,
    forceLogout,
    resetPasswords,
    remove,
  }
}
