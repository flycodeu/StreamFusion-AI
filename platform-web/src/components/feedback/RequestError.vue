<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import DiagnosticLink from '../../features/diagnostics/DiagnosticLink.vue'
import { diagnosticSummary, fieldFeedback, operatorErrorMessage } from '../../lib/http/feedback'

const props = defineProps<{
  error: unknown
  compact?: boolean
  action?: string
  advice?: string
  diagnosticLink?: boolean
  fieldLabels?: Readonly<Record<string, string>>
  onRetry?: () => void
  retryLabel?: string
}>()

const message = computed(
  () =>
    props.advice ||
    fieldFeedback(props.error, props.fieldLabels).join(' ') ||
    operatorErrorMessage(props.error, props.action),
)
const diagnostic = computed(() =>
  props.compact ? null : diagnosticSummary(props.error, props.action),
)
const copied = ref('')
watch(diagnostic, () => {
  copied.value = ''
})
async function copyDiagnostic() {
  const current = diagnostic.value
  if (!current) return
  try {
    await globalThis.navigator.clipboard.writeText(current.text)
    if (current === diagnostic.value) copied.value = '已复制'
  } catch {
    if (current === diagnostic.value) copied.value = '复制失败，请选中上方信息手动复制'
  }
}
</script>

<template>
  <div v-if="error" class="request-error" :class="{ 'is-compact': compact }">
    <span role="alert">{{ message }}</span>
    <button v-if="onRetry" type="button" class="request-retry" @click="onRetry()">
      {{ retryLabel || '重新加载' }}
    </button>
    <details v-if="diagnostic" :key="diagnostic.text" class="error-diagnostics">
      <summary>排查信息</summary>
      <div class="diagnostic-text">{{ diagnostic.text }}</div>
      <button type="button" @click="copyDiagnostic">复制排查信息</button>
      <span role="status">{{ copied }}</span>
      <DiagnosticLink
        v-if="diagnosticLink !== false && diagnostic.traceId"
        :trace-id="diagnostic.traceId"
        :time="diagnostic.time"
      />
    </details>
  </div>
</template>

<style scoped>
.request-error {
  margin: 6px 0 10px;
  color: var(--el-color-danger-dark-2, #b42318);
  font-size: var(--sf-fs-body, 14px);
  line-height: 1.6;
  overflow-wrap: anywhere;
  text-align: start;
}
.request-error.is-compact {
  font-size: var(--sf-fs-sub, 13px);
}
.request-error button {
  border: 0;
  padding: 4px 0;
  background: transparent;
  color: var(--sf-primary);
  cursor: pointer;
  font: inherit;
  font-weight: 500;
  margin-inline-end: 10px;
}
.request-error button:hover {
  text-decoration: underline;
}
.request-retry {
  margin-inline-start: 10px;
}
.error-diagnostics {
  display: inline-block;
  vertical-align: top;
  margin-inline-start: 8px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub, 13px);
}
.error-diagnostics summary {
  cursor: pointer;
  width: fit-content;
}
.error-diagnostics[open] {
  display: block;
  margin: 4px 0 0;
}
.diagnostic-text {
  user-select: all;
}
</style>
