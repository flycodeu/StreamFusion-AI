<script setup lang="ts">
import DiagnosticLink from '../../features/diagnostics/DiagnosticLink.vue'
import { computed } from 'vue'
import { ApiRequestError } from '../../lib/http/error'
import { formatDateTime } from '../../utils/dateTime'
import { validationFieldLabel } from '../../lib/http/presentation'

const props = defineProps<{
  error: unknown
  compact?: boolean
  advice?: string
  diagnosticLink?: boolean
  fieldLabels?: Readonly<Record<string, string>>
}>()
const detail = computed(() => (props.error instanceof ApiRequestError ? props.error : null))
const fieldErrors = computed(() => {
  const error = detail.value
  if (error?.code !== 'VALIDATION_ERROR' || !error.data || typeof error.data !== 'object') return []
  const fields: unknown = 'fieldErrors' in error.data ? error.data.fieldErrors : null
  if (!Array.isArray(fields) || fields.length > 20) return []
  return fields.flatMap((field: unknown) => {
    if (
      !field ||
      typeof field !== 'object' ||
      !('field' in field) ||
      !('code' in field) ||
      typeof field.field !== 'string' ||
      !/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(field.field) ||
      field.code !== 'INVALID'
    )
      return []
    if (field.field === 'networkPolicyKey')
      return ['请核对设备地址或搜索范围。地址正确时，请联系管理员检查允许接入的网段或域名。']
    if (field.field === 'moduleKey')
      return ['业务模块：新建页面的唯一标识须对应已实现的模块，请核对菜单配置。']
    if (field.field === 'componentKey') return ['页面文件：请核对页面路径与已发布的页面文件。']
    return [`${validationFieldLabel(field.field, props.fieldLabels)}：格式不正确，请检查后重试。`]
  })
})
const advice = computed(() => {
  if (props.advice) return props.advice
  const error = detail.value
  if (!error) return ''
  if (error.code === 'INVALID_REQUEST') return '请求未发出，请刷新页面后重试。'
  if (error.code === 'INITIAL_PASSWORD_UNAVAILABLE')
    return '请配置有效的 SF_AUTH_INITIAL_PASSWORD，并重启后端服务。'
  if (error.code === 'CSRF_INVALID') return '请求凭证已失效，请稍后重试；仍失败时刷新页面。'
  if (error.code === 'USERNAME_TAKEN') return '请更换账号后重试。'
  if (error.code === 'PROTECTED_ACCOUNT')
    return '请通过个人中心修改本人资料；受保护账号由超级管理员处理。'
  if (error.code === 'VERSION_EXHAUSTED') return '请联系管理员维护，不能通过刷新或重置版本解决。'
  if (error.code === 'IP_BLOCKED') return '请由超级管理员在操作记录的 IP 封禁列表中解除限制。'
  if (error.code === 'NETWORK_ERROR') return '请检查网络连接，并确认平台服务已启动后重试。'
  if (error.code === 'REQUEST_TIMEOUT') return '服务响应时间较长，请稍后重试。'
  if (error.status === 429)
    return error.retryAfter
      ? `请求过于频繁，请在 ${error.retryAfter} 秒后重试。`
      : '请求过于频繁，请稍后重试。'
  if (error.status === 401) return '会话已失效，请重新登录。'
  if (error.status === 403) return '请联系管理员检查页面授权。'
  if (error.code === 'VERSION_CONFLICT' || error.status === 412)
    return '数据已变化，请刷新列表后重试。'
  if (error.status === 409) return '请检查名称、引用关系或对象状态后重试。'
  if (error.status === 503 || error.code === 'DEPENDENCY_UNAVAILABLE')
    return '服务暂不可用，请稍后重试。'
  return ''
})
const message = computed(() => {
  if (fieldErrors.value.length) return fieldErrors.value.join(' ')
  const error = detail.value
  if (!error) return props.advice || '操作未完成，请重试。'
  if (error.code === 'INVALID_REQUEST') return advice.value
  if (error.code === 'INVALID_RESPONSE') return props.advice || '未能读取操作结果，请刷新页面核对。'
  if (error.code === 'VALIDATION_ERROR') return props.advice || error.message
  if (!advice.value || error.message.includes(advice.value)) return error.message
  return error.message + (/[。！？]$/.test(error.message) ? '' : '。') + advice.value
})
const showDetails = computed(
  () =>
    !props.compact &&
    !!detail.value?.traceId &&
    !['VALIDATION_ERROR', 'INVALID_REQUEST'].includes(detail.value.code),
)
</script>
<template>
  <div v-if="error" class="request-error" role="alert">
    <span>{{ message }}</span>
    <details v-if="showDetails && detail" class="error-diagnostics">
      <summary>查看详情</summary>
      <div>
        {{ detail.code }} · {{ formatDateTime(new Date(detail.timestamp || detail.receivedAt)) }}
      </div>
      <div>请求标识 {{ detail.traceId }}</div>
      <DiagnosticLink
        v-if="diagnosticLink !== false"
        :trace-id="detail.traceId"
        :time="detail.timestamp || detail.receivedAt"
      />
    </details>
  </div>
</template>
<style scoped>
.request-error {
  margin: 6px 0 10px;
  color: var(--el-color-danger);
  font-size: var(--sf-fs-sub, 13px);
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.error-diagnostics {
  display: inline-block;
  vertical-align: top;
  margin-inline-start: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.error-diagnostics summary {
  cursor: pointer;
  width: fit-content;
}
.error-diagnostics[open] {
  display: block;
  margin: 4px 0 0;
}
</style>
