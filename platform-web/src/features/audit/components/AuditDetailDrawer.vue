<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CopyDocument } from '@element-plus/icons-vue'
import {
  ElButton,
  ElDrawer,
  ElEmpty,
  ElMessage,
  ElTable,
  ElTableColumn,
  vLoading,
} from 'element-plus'
import { getAuditDetail } from '../api/api'
import type { AuditDetail, AuditEntry } from '../api/types'
import RequestError from '../../../components/feedback/RequestError.vue'
import DiagnosticLink from '../../diagnostics/DiagnosticLink.vue'
import { usePageScope } from '../../../composables/usePageScope'
import { formatDateTime } from '../../../utils/dateTime'
import { labelOf } from '../../../utils/display'
import AuditReferenceList from './AuditReferenceList.vue'
import { actionNames, moduleNames, resultNames } from '../labels'
import { auditChanges, auditReason, referenceName, traceDiagnostic } from '../presentation'

const open = defineModel<boolean>({ required: true })

const emit = defineEmits<{
  related: [traceId: string]
}>()

const captureScope = usePageScope()
const currentId = ref('')
const detail = ref<AuditDetail | null>(null)
const detailError = ref<unknown>(null)
const detailLoading = ref(false)
let detailSequence = 0

function actorText(row: AuditEntry): string {
  return referenceName(
    row.actor,
    row.nickname || row.username || (row.actorId ? `账号ID ${row.actorId}` : '未登录'),
  )
}

function targetText(row: AuditEntry): string {
  return referenceName(row.target, row.targetId ? `ID ${row.targetId}` : '—')
}

const changes = computed(() => auditChanges(detail.value))
const failureReason = computed(() => {
  const record = detail.value?.record
  if (!record || record.result === 'SUCCESS') return ''
  const reason = auditReason(record.reasonCode).trim()
  return reason === '—' ? '' : reason
})
const detailIdentifiers = computed(() => [
  { key: 'record', label: '记录 ID', value: detail.value?.record.id },
  { key: 'actor', label: '操作者 ID', value: detail.value?.record.actorId },
  { key: 'trace', label: '请求定位', value: detail.value?.record.traceId },
])

async function openDetail(id: string): Promise<void> {
  if (!id) return
  const current = ++detailSequence
  const inScope = captureScope()
  currentId.value = id
  detail.value = null
  detailError.value = null
  detailLoading.value = true
  open.value = true
  try {
    const value = await getAuditDetail(id)
    if (current === detailSequence && inScope()) detail.value = value
  } catch (cause) {
    if (current === detailSequence && inScope()) detailError.value = cause
  } finally {
    if (current === detailSequence && inScope()) detailLoading.value = false
  }
}

watch(open, (nextOpen) => {
  if (!nextOpen) {
    detailSequence++
    currentId.value = ''
    detailLoading.value = false
  }
})

defineExpose({ openDetail })

async function copyDiagnostics(): Promise<void> {
  const value = detail.value
  if (!value) return
  const inScope = captureScope()
  const marker = value.record.traceId ? traceDiagnostic(value.record.traceId) : null
  const text = [
    `时间：${formatDateTime(value.record.createdAt)}`,
    `操作人：${actorText(value.record)}`,
    `操作：${labelOf(actionNames, value.record.action)}`,
    `对象：${targetText(value.record)}`,
    `结果：${labelOf(resultNames, value.record.result)}`,
    `原因：${auditReason(value.record.reasonCode)}`,
    `记录ID：${value.record.id}`,
    marker ? `后端日志检索：${marker}` : '该记录无请求标识',
  ].join('\n')
  try {
    await globalThis.navigator.clipboard.writeText(text)
    if (inScope()) ElMessage.success('排查信息已复制')
  } catch {
    if (inScope()) ElMessage.warning('浏览器未允许复制，可手动选择请求标识')
  }
}

async function copyIdentifier(value: string | null | undefined, label: string): Promise<void> {
  if (!value) return
  const inScope = captureScope()
  try {
    await globalThis.navigator.clipboard.writeText(value)
    if (inScope()) ElMessage.success(`${label}已复制`)
  } catch {
    if (inScope()) ElMessage.warning('浏览器未允许复制，可手动选择对应标识')
  }
}
</script>

<template>
  <ElDrawer
    v-model="open"
    class="management-drawer"
    title="操作详情"
    size="min(760px, 100vw)"
    destroy-on-close
  >
    <div v-loading="detailLoading" class="audit-detail">
      <RequestError :error="detailError" />
      <ElButton
        v-if="detailError && currentId"
        :loading="detailLoading"
        @click="openDetail(currentId)"
        >重新加载详情</ElButton
      >
      <template v-if="detail">
        <section class="audit-summary" aria-label="操作摘要">
          <div class="audit-summary-heading">
            <span class="audit-module">{{ labelOf(moduleNames, detail.record.module) }}</span>
            <h3>{{ labelOf(actionNames, detail.record.action) }}</h3>
            <span
              class="audit-result"
              :class="{
                'is-success': detail.record.result === 'SUCCESS',
                'is-failure': ['FAILURE', 'DENIED'].includes(detail.record.result),
              }"
              >{{ labelOf(resultNames, detail.record.result) }}</span
            >
          </div>
          <p v-if="failureReason" class="audit-summary-reason">
            <span>原因</span>{{ failureReason }}
          </p>
          <ul class="audit-summary-meta">
            <li>操作人：{{ actorText(detail.record) }}</li>
            <li>来源 IP：{{ detail.sourceIp || '—' }}</li>
            <li>时间：{{ formatDateTime(detail.record.createdAt) }}</li>
          </ul>
        </section>

        <section aria-label="操作对象">
          <dl class="audit-object-info">
            <div>
              <dt>操作对象</dt>
              <dd class="audit-object-name" :title="targetText(detail.record)">
                {{ targetText(detail.record) }}
              </dd>
            </div>
            <div>
              <dt>对象快照 ID</dt>
              <dd class="audit-identifier">
                <code>{{ detail.record.targetId || '—' }}</code>
                <button
                  v-if="detail.record.targetId"
                  type="button"
                  class="audit-copy"
                  title="复制对象快照 ID"
                  aria-label="复制对象快照 ID"
                  @click="copyIdentifier(detail.record.targetId, '对象快照 ID')"
                >
                  <CopyDocument aria-hidden="true" />
                </button>
              </dd>
            </div>
          </dl>
        </section>

        <section aria-labelledby="audit-changes-title">
          <h3 id="audit-changes-title" class="detail-section-title">变更内容</h3>
          <div v-if="changes.length" class="audit-changes">
            <ElTable :data="changes" border>
              <ElTableColumn prop="name" label="字段" width="140" />
              <ElTableColumn label="内容" min-width="180">
                <template #default="{ row }">
                  <AuditReferenceList v-if="row.references.length" :references="row.references" />
                  <span v-else class="change-content">{{ row.value }}</span>
                </template>
              </ElTableColumn>
            </ElTable>
          </div>
          <ElEmpty v-else class="audit-changes-empty" description="无变更摘要" :image-size="48" />
        </section>

        <details class="audit-technical">
          <summary>
            <span>技术排查</span>
          </summary>
          <div class="audit-technical-content">
            <dl class="audit-technical-fields">
              <div
                v-for="item in detailIdentifiers"
                :key="item.key"
                class="audit-technical-field"
                :class="{ 'is-wide': item.key === 'trace' }"
              >
                <dt>{{ item.label }}</dt>
                <dd class="audit-identifier">
                  <code>{{ item.value || '—' }}</code>
                  <button
                    v-if="item.value"
                    type="button"
                    class="audit-copy"
                    :title="`复制${item.label}`"
                    :aria-label="`复制${item.label}`"
                    @click="copyIdentifier(item.value, item.label)"
                  >
                    <CopyDocument aria-hidden="true" />
                  </button>
                </dd>
              </div>
            </dl>
            <details class="diagnostic-json">
              <summary>查看排查 JSON</summary>
              <pre tabindex="0" aria-label="审计排查 JSON">{{
                JSON.stringify(detail, null, 2)
              }}</pre>
            </details>
          </div>
        </details>
      </template>
    </div>
    <template v-if="detail" #footer>
      <div class="audit-detail-actions">
        <DiagnosticLink
          :trace-id="detail.record.traceId"
          :time="detail.record.createdAt"
          :plan-id="detail.record.module === 'CAMERA_STATUS_PLAN' ? detail.record.targetId : null"
          button-style="secondary"
        />
        <ElButton size="small" @click="copyDiagnostics">复制排查信息</ElButton>
        <ElButton
          v-if="detail.record.traceId"
          size="small"
          @click="emit('related', detail.record.traceId)"
          >查看关联操作</ElButton
        >
      </div>
    </template>
  </ElDrawer>
</template>

<style scoped>
.audit-detail {
  min-height: 120px;
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-body);
  line-height: 1.6;
}
.audit-summary {
  padding: 16px;
  margin-bottom: 20px;
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
}
.audit-summary-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}
.audit-summary-heading h3 {
  flex: 1;
  min-width: 120px;
  margin: 0;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-section);
  font-weight: 600;
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.audit-module {
  padding: 2px 7px;
  border: 1px solid var(--sf-border);
  border-radius: 4px;
  background: var(--sf-surface);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
  font-weight: 500;
  overflow-wrap: anywhere;
}
.audit-result {
  flex-shrink: 0;
  padding: 2px 10px;
  margin-left: auto;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-muted);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
  font-weight: 500;
}
.audit-result.is-success {
  background: var(--sf-success-soft);
  border-color: var(--sf-success-border);
  color: var(--sf-success);
}
.audit-result.is-failure {
  background: var(--sf-danger-soft);
  border-color: var(--sf-danger-border);
  color: var(--el-color-danger-dark-2);
}
.audit-summary-reason {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 12px 0 0;
  padding: 8px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-danger-soft);
  color: var(--el-color-danger-dark-2);
  font-size: var(--sf-fs-sub);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.audit-summary-reason > span {
  flex-shrink: 0;
  font-weight: 600;
}
.audit-summary-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 0;
  padding: 0;
  margin: 12px 0 0;
  list-style: none;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.audit-summary-meta li {
  display: flex;
  align-items: baseline;
  overflow-wrap: anywhere;
}
.audit-summary-meta li + li::before {
  content: '';
  height: 10px;
  margin: 0 10px;
  border-left: 1px solid var(--sf-border-strong);
}
.audit-object-info,
.audit-technical-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px 24px;
  margin: 0;
}
.audit-object-info > div {
  min-width: 0;
}
.audit-object-info {
  padding-bottom: 16px;
  border-bottom: 1px dashed var(--sf-border);
}
.audit-object-info dt {
  margin-bottom: 4px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.audit-object-info dd {
  margin: 0;
  color: var(--sf-text-primary);
  line-height: 24px;
  overflow-wrap: anywhere;
}
.audit-object-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.audit-identifier {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  min-width: 0;
}
.audit-identifier code {
  min-width: 0;
  color: var(--sf-text-secondary);
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-caption);
  line-height: 24px;
  overflow-wrap: anywhere;
  user-select: all;
}
.audit-copy {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 4px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--sf-text-muted);
  cursor: pointer;
  transition:
    background 0.15s ease,
    color 0.15s ease;
}
.audit-copy svg {
  width: 14px;
  height: 14px;
}
.audit-copy:hover {
  background: var(--sf-border);
  color: var(--sf-text-regular);
}
.audit-copy:focus-visible,
.audit-technical summary:focus-visible {
  outline: 2px solid var(--sf-primary);
  outline-offset: 3px;
}
.detail-section-title {
  margin: 20px 0 10px;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-body);
  font-weight: 600;
}
.audit-changes {
  overflow: hidden;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
}
.audit-changes :deep(.el-table) {
  --el-table-border-color: var(--sf-border-light);
  --el-table-header-bg-color: var(--sf-surface-subtle);
  --el-table-header-text-color: var(--sf-text-regular);
  --el-table-row-hover-bg-color: var(--sf-surface-subtle);
  font-size: var(--sf-fs-sub);
}
.audit-changes :deep(.el-table__inner-wrapper::before) {
  display: none;
}
.audit-changes :deep(.el-table .cell) {
  padding: 0 14px;
}
.audit-changes-empty {
  padding: 16px 0;
}
.change-content {
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}
.audit-technical {
  margin-top: 20px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  font-size: var(--sf-fs-sub);
}
.audit-technical > summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  color: var(--sf-text-regular);
  font-weight: 500;
  cursor: pointer;
  list-style: none;
}
.audit-technical > summary::-webkit-details-marker {
  display: none;
}
.audit-technical > summary::after {
  content: '';
  flex-shrink: 0;
  width: 6px;
  height: 6px;
  margin-right: 3px;
  border-right: 1px solid var(--sf-text-muted);
  border-bottom: 1px solid var(--sf-text-muted);
  transform: rotate(45deg);
}
.audit-technical[open] > summary::after {
  transform: rotate(225deg);
}
.audit-technical-content {
  padding: 0 14px 14px;
}
.audit-technical-fields {
  gap: 12px 20px;
}
.audit-technical-field {
  display: grid;
  grid-template-columns: 80px minmax(0, 1fr);
  align-items: baseline;
  min-width: 0;
}
.audit-technical-field.is-wide {
  grid-column: 1 / -1;
}
.audit-technical-field dt {
  color: var(--sf-text-secondary);
}
.audit-technical-field dd {
  margin: 0;
}
.diagnostic-json {
  margin-top: 14px;
}
.diagnostic-json summary {
  width: fit-content;
  cursor: pointer;
  color: var(--sf-text-regular);
}
.diagnostic-json pre {
  max-height: 240px;
  margin: 10px 0 0;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  padding: 12px;
  border-radius: var(--sf-radius-sm);
  background: #0f172a;
  color: #e2e8f0;
  scrollbar-width: thin;
  scrollbar-color: #475569 #0f172a;
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-caption);
  line-height: 1.7;
}
.audit-detail-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}
.audit-detail-actions :deep(.el-button) {
  height: 28px;
  margin: 0;
  padding: 0 12px;
  border-color: var(--sf-border);
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
}
.audit-detail-actions :deep(.el-button:hover) {
  border-color: var(--sf-border-strong);
  background: var(--sf-surface-subtle);
  color: var(--sf-text-primary);
}
@media (max-width: 640px) {
  .audit-object-info,
  .audit-technical-fields {
    grid-template-columns: minmax(0, 1fr);
  }
  .audit-summary-meta {
    display: grid;
    gap: 4px;
  }
  .audit-summary-meta li + li::before {
    display: none;
  }
}
</style>
