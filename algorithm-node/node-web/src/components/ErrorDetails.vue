<script setup lang="ts">
import { computed } from 'vue'
import { ElButton } from 'element-plus'
import { ApiError, diagnosticId } from '../api/client'
import { copyValue, fmtDateTime } from '../features/resources/format'

const props = defineProps<{
  error?: unknown
  subject: string
  label?: string
  code?: string | null
  traceId?: string | null
  time?: string | null
  snapshot?: boolean
}>()

const fields = computed(() => {
  const api = props.error instanceof ApiError ? props.error : null
  const time = props.time ?? api?.time
  const subject = /^[\p{L}\p{N} #._·()-]{1,120}$/u.test(props.subject) ? props.subject : ''
  return [
    ['对象', subject],
    [props.snapshot ? '读取时间' : '记录时间', time && Number.isFinite(Date.parse(time)) ? fmtDateTime(time) : ''],
    ['错误码', diagnosticId(props.code ?? api?.code)],
    [props.snapshot ? '读取请求编号' : '请求编号', diagnosticId(props.traceId ?? api?.traceId)],
  ].filter(([, value]) => value)
})

function copyDetails() {
  return copyValue(fields.value.map(([key, value]) => `${key}：${value}`).join('\n'), '已复制排查信息')
}
</script>

<template>
  <details v-if="error || code || traceId || time" class="error-details">
    <summary>{{ label || '排查信息' }}</summary>
    <div v-for="[key, value] in fields" :key="key">{{ key }}：{{ value }}</div>
    <ElButton size="small" @click="copyDetails">复制排查信息</ElButton>
  </details>
</template>

<style scoped>
.error-details {
  margin-top: 6px;
  color: var(--sf-text-primary);
  font-size: 13px;
  line-height: 1.7;
  overflow-wrap: anywhere;
  user-select: text;
}
.error-details summary { width: fit-content; cursor: pointer; }
.error-details .el-button { margin-top: 6px; }
</style>
