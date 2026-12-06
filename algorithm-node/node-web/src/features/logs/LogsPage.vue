<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDatePicker,
  ElEmpty,
  ElInput,
  ElOption,
  ElSelect,
  ElTag,
  vLoading,
} from 'element-plus'
import { Download, Refresh, Search } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'

interface LogRow {
  timestamp: string
  level: string
  message: string
  traceId: string
  exception: string
  taskId: string
  runId: string
  eventId: string
}

interface LogsPayload {
  service: string
  services: Array<{ key: string; label: string }>
  day: string
  today: string
  root: string
  files: Array<{ name: string; size: number }>
  selectedFile: string | null
  missing: boolean
  levels: string[]
  level: string
  search: string
  rows: LogRow[]
  cursor: number | null
}

const service = ref('node-agent')
const day = ref('')
const legacyMode = ref(false)
const selectedFile = ref('')
const level = ref('')
const keyword = ref('')

const payload = ref<LogsPayload | null>(null)
const rows = ref<LogRow[]>([])
const cursor = ref<number | null>(null)
const loading = ref(false)
const loadingMore = ref(false)
const error = ref('')

const downloadHref = computed(() => {
  if (!payload.value?.selectedFile) return ''
  const params = new URLSearchParams({
    service: service.value,
    day: legacyMode.value ? 'legacy' : day.value || payload.value.day,
    file: payload.value.selectedFile,
  })
  return `/node/api/logs/download/?${params.toString()}`
})

function fmtBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function levelType(lvl: string): 'danger' | 'warning' | 'info' | 'primary' {
  if (lvl === 'ERROR' || lvl === 'CRITICAL') return 'danger'
  if (lvl === 'WARNING') return 'warning'
  if (lvl === 'DEBUG') return 'info'
  return 'primary'
}

let loadSeq = 0

async function load(append = false): Promise<void> {
  if (append && (loading.value || loadingMore.value)) return
  const seq = ++loadSeq
  if (append) loadingMore.value = true
  else loading.value = true
  error.value = ''

  try {
    const activeDay = legacyMode.value ? 'legacy' : day.value
    const res = await requestJson<LogsPayload>('/node/api/logs/', {
      params: {
        service: service.value,
        day: activeDay || undefined,
        file: selectedFile.value || undefined,
        level: level.value || undefined,
        q: keyword.value.trim() || undefined,
        before: append && cursor.value != null ? cursor.value : undefined,
      },
    })
    if (seq !== loadSeq) return
    payload.value = res
    if (!legacyMode.value && !day.value) day.value = res.day
    selectedFile.value = res.selectedFile ?? ''
    rows.value = append ? [...rows.value, ...res.rows] : res.rows
    cursor.value = res.cursor
  } catch (err) {
    if (seq !== loadSeq) return
    error.value = errorText(err, '读取日志失败')
  } finally {
    if (seq === loadSeq) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

function onServiceOrDayChange(): void {
  selectedFile.value = ''
  void load(false)
}

function filterByTrace(traceId: string): void {
  keyword.value = traceId
  void load(false)
}

function downloadFile(): void {
  if (!downloadHref.value) return
  const link = document.createElement('a')
  link.href = downloadHref.value
  link.rel = 'noopener'
  document.body.appendChild(link)
  link.click()
  link.remove()
}

onMounted(() => void load(false))
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <ElSelect
          v-model="service"
          size="small"
          style="width: 156px"
          @change="onServiceOrDayChange"
        >
          <ElOption label="Node Agent" value="node-agent" />
          <ElOption label="Algorithm Runtime" value="algorithm-runtime" />
        </ElSelect>

        <ElDatePicker
          v-model="day"
          type="date"
          size="small"
          value-format="YYYY-MM-DD"
          placeholder="选择日期"
          :disabled="legacyMode"
          :clearable="false"
          style="width: 142px"
          @change="onServiceOrDayChange"
        />

        <ElCheckbox v-model="legacyMode" size="small" @change="onServiceOrDayChange">
          旧版日志
        </ElCheckbox>

        <ElSelect
          v-model="selectedFile"
          size="small"
          placeholder="无可用分卷"
          :disabled="!payload?.files.length"
          style="width: 220px"
          @change="load(false)"
        >
          <ElOption
            v-for="file in payload?.files ?? []"
            :key="file.name"
            :label="`${file.name} (${fmtBytes(file.size)})`"
            :value="file.name"
          />
        </ElSelect>
      </div>

      <div class="sf-toolbar-group">
        <ElSelect
          v-model="level"
          size="small"
          placeholder="全部级别"
          clearable
          style="width: 118px"
          @change="load(false)"
        >
          <ElOption label="DEBUG" value="DEBUG" />
          <ElOption label="INFO" value="INFO" />
          <ElOption label="WARNING" value="WARNING" />
          <ElOption label="ERROR" value="ERROR" />
          <ElOption label="CRITICAL" value="CRITICAL" />
        </ElSelect>

        <ElInput
          v-model="keyword"
          size="small"
          placeholder="关键词或 traceId"
          clearable
          style="width: 200px"
          @keyup.enter="load(false)"
          @clear="load(false)"
        />

        <ElButton size="small" type="primary" :icon="Search" @click="load(false)">筛选</ElButton>
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load(false)">刷新</ElButton>
        <ElButton
          size="small"
          :icon="Download"
          :disabled="!downloadHref"
          @click="downloadFile"
        >
          下载完整文件
        </ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <ElAlert
      v-if="payload?.missing"
      title="所选日志文件已轮换或不存在，已切换到当前最新分卷"
      type="warning"
      show-icon
      :closable="false"
    />

    <section v-loading="loading" class="sf-card log-viewer">
      <div class="sf-section-head">
        <span class="sf-section-sub sf-mono">{{ payload?.root || '—' }}</span>
        <span class="sf-count-pill">已加载 {{ rows.length }} 条</span>
      </div>

      <ElEmpty
        v-if="!loading && !rows.length"
        :image-size="56"
        description="当前筛选条件下暂无日志记录"
      />

      <div v-else class="log-rows">
        <article
          v-for="(row, idx) in rows"
          :key="`${row.timestamp}-${idx}`"
          class="log-row"
          :class="{ 'is-error': row.level === 'ERROR' || row.level === 'CRITICAL' }"
        >
          <div class="log-main">
            <time class="log-ts sf-mono">{{ row.timestamp || '—' }}</time>
            <ElTag size="small" effect="plain" :type="levelType(row.level || 'INFO')">
              {{ row.level || 'INFO' }}
            </ElTag>
            <button
              v-if="row.traceId && row.traceId !== '-'"
              type="button"
              class="trace-pill sf-mono"
              title="按此 traceId 筛选"
              @click="filterByTrace(row.traceId)"
            >
              {{ row.traceId }}
            </button>
            <span class="log-msg sf-mono">{{ row.message }}</span>
            <span
              v-if="row.taskId || row.runId || row.eventId"
              class="log-ctx sf-mono"
            >
              <template v-if="row.taskId">taskId={{ row.taskId }} </template>
              <template v-if="row.runId">runId={{ row.runId }} </template>
              <template v-if="row.eventId">eventId={{ row.eventId }}</template>
            </span>
          </div>
          <details v-if="row.exception" class="log-exc">
            <summary>查看异常堆栈</summary>
            <pre class="sf-code-pre">{{ row.exception }}</pre>
          </details>
        </article>
      </div>

      <div v-if="cursor != null" class="load-more">
        <ElButton size="small" :loading="loadingMore" @click="load(true)">加载更早日志</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.log-viewer {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.log-rows {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  overflow: hidden;
}

.log-row {
  padding: 8px 12px;
  border-bottom: 1px solid var(--sf-border-light);
  background: var(--sf-surface);
}

.log-row:last-child {
  border-bottom: 0;
}

.log-row.is-error {
  background: #fffafa;
}

.log-main {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  line-height: 1.55;
}

.log-ts {
  color: var(--sf-text-secondary);
  white-space: nowrap;
}

.trace-pill {
  border: 1px solid var(--sf-primary-border);
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  border-radius: var(--sf-radius-sm);
  padding: 0 6px;
  font-size: 11.5px;
  cursor: pointer;
}

.log-msg {
  color: var(--sf-text-primary);
  word-break: break-word;
}

.log-ctx {
  color: var(--sf-text-secondary);
}

.log-exc {
  margin-top: 6px;
}

.log-exc summary {
  font-size: 12px;
  color: var(--sf-danger);
  cursor: pointer;
  width: fit-content;
}

.log-exc pre {
  margin-top: 6px;
}

.load-more {
  display: flex;
  justify-content: center;
  padding-top: 8px;
}
</style>
