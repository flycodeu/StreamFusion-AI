<!-- Dialog rendering detailed trace, request/response summaries, stack frames, and copy/related actions for one diagnostic event. -->
<script setup lang="ts">
import { ElButton, ElDialog, ElMessage, ElTag } from 'element-plus'
import { formatDateTime } from '../../utils/dateTime'
import type { DiagnosticEvent } from './api/api'
import { eventReason, eventResult } from './presentation'

const props = defineProps<{
  modelValue: boolean
  selected: DiagnosticEvent | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  relatedPlan: []
}>()

async function copy() {
  if (!props.selected) return
  try {
    await globalThis.navigator.clipboard.writeText(JSON.stringify(props.selected, null, 2))
    ElMessage.success('排查信息已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择请求标识')
  }
}
</script>

<template>
  <ElDialog
    :model-value="modelValue"
    title="诊断详情"
    width="min(820px, calc(100vw - 32px))"
    class="management-dialog"
    align-center
    append-to-body
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template v-if="selected">
      <div class="detail-heading">
        <ElTag
          :type="
            selected.level === 'ERROR'
              ? 'danger'
              : selected.level === 'INFO'
                ? 'success'
                : 'warning'
          "
          >{{ eventResult(selected) }}</ElTag
        ><span>{{ formatDateTime(selected.occurredAt) }}</span>
      </div>
      <dl class="event-detail">
        <div>
          <dt>请求标识</dt>
          <dd>{{ selected.traceId || '—' }}</dd>
        </div>
        <div v-if="selected.route">
          <dt>接口</dt>
          <dd>{{ selected.method }} {{ selected.route }}</dd>
        </div>
        <div v-if="selected.status">
          <dt>HTTP 状态</dt>
          <dd>{{ selected.status }}</dd>
        </div>
        <div v-if="selected.planId">
          <dt>巡检任务</dt>
          <dd>{{ selected.planId }}</dd>
        </div>
        <div v-if="selected.checkId">
          <dt>检查编号</dt>
          <dd>{{ selected.checkId }}</dd>
        </div>
        <div v-if="selected.cameraId">
          <dt>通道 / 码流编号</dt>
          <dd>{{ selected.cameraId }} / {{ selected.profileId }}</dd>
        </div>
        <div>
          <dt>原因</dt>
          <dd>{{ eventReason(selected) }}</dd>
        </div>
        <div v-if="selected.errorCode || selected.reasonCode">
          <dt>诊断代码</dt>
          <dd>{{ [selected.errorCode, selected.reasonCode].filter(Boolean).join(' / ') }}</dd>
        </div>
        <div>
          <dt>耗时</dt>
          <dd>{{ selected.durationMs == null ? '—' : `${selected.durationMs} ms` }}</dd>
        </div>
      </dl>
      <div class="detail-actions">
        <ElButton type="primary" plain @click="copy">复制排查信息</ElButton
        ><ElButton v-if="selected.planId" @click="emit('relatedPlan')">查看同任务检查</ElButton>
      </div>
      <details class="exception-detail">
        <summary>查看完整诊断 JSON</summary>
        <pre tabindex="0" aria-label="完整诊断 JSON">{{ JSON.stringify(selected, null, 2) }}</pre>
      </details>
      <details v-if="selected.exceptionType" open class="exception-detail">
        <summary>技术堆栈</summary>
        <pre
          >{{ selected.exceptionType
          }}{{
            selected.rootExceptionType && selected.rootExceptionType !== selected.exceptionType
              ? `\n根因：${selected.rootExceptionType}`
              : ''
          }}{{ '\n' }}{{ selected.stack.join('\n') }}</pre>
      </details>
      <details v-if="selected.request" open class="exception-detail">
        <summary>请求参数（已脱敏）</summary>
        <pre>{{ JSON.stringify(selected.request, null, 2) }}</pre>
      </details>
      <details v-if="selected.response" open class="exception-detail">
        <summary>返回内容（已脱敏）</summary>
        <pre>{{ JSON.stringify(selected.response, null, 2) }}</pre>
      </details>
      <p v-if="!selected.request && !selected.response" class="last-read">
        未采集请求参数或返回内容。
      </p>
    </template>
  </ElDialog>
</template>

<style scoped>
.last-read {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  font-variant-numeric: tabular-nums;
}
.detail-heading,
.detail-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.detail-heading {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.event-detail {
  margin: 20px 0;
}
.event-detail > div {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  padding: 12px 0;
  gap: 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  font-size: 13px;
}
.event-detail dt {
  color: var(--el-text-color-secondary);
}
.event-detail dd {
  margin: 0;
  overflow-wrap: anywhere;
  user-select: text;
}
.exception-detail {
  margin-top: 24px;
  font-size: 13px;
}
.exception-detail summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
.exception-detail pre {
  max-height: 480px;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  padding: 14px;
  background: var(--el-fill-color-light);
  line-height: 1.7;
  font-size: 12px;
}
@media (max-width: 560px) {
  .event-detail > div {
    grid-template-columns: 90px minmax(0, 1fr);
  }
}
</style>
