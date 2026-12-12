<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElAlert, ElButton, ElProgress, ElTag, vLoading } from 'element-plus'
import { Refresh, Setting } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import { fmtDateTime } from '../resources/format'
import EffectiveConfigDrawer, { type EffectiveConfigItem } from './EffectiveConfigDrawer.vue'
import { formatDetailLabel, formatDetailValue, GROUP_LABELS } from './labels'

interface EnvServiceItem {
  key: string
  name: string
  state: string
  source: string
  category: string
  level: 'ok' | 'warn' | 'error' | 'muted' | string
  latencyMs: number | null
  impact: string
  advice: string
  versionShort: string
  endpoint: string
  envKeys: string[]
  details: Record<string, unknown>
  sampledAt?: string
}

interface EnvReport {
  environment: string
  sampledAt: string
  summary: { total: number; ok: number; warn: number; error: number; muted: number }
  services: EnvServiceItem[]
  effectiveConfig: EffectiveConfigItem[]
}

const report = ref<EnvReport | null>(null)
const loading = ref(false)
const probingKey = ref<string | null>(null)
const error = ref('')
const configDrawer = ref(false)

const readyPct = computed(() => {
  const s = report.value?.summary
  if (!s || !s.total) return 0
  return Math.round((s.ok * 100) / s.total)
})

const showReady = ref(false)
const groupedServices = computed(() => {
  const all = report.value?.services ?? []
  const knownKeys = new Set(GROUP_LABELS.map((g) => g.key))
  const groups = GROUP_LABELS.map((group) => {
    const services = all.filter((s) => s.category === group.key)
    const okCount = services.filter((s) => s.level === 'ok').length
    return { ...group, okCount, services }
  }).filter((g) => g.services.length > 0)
  const extra = all.filter((s) => !knownKeys.has(s.category))
  if (extra.length > 0) {
    groups.push({
      key: 'other',
      label: '其他组件',
      okCount: extra.filter((s) => s.level === 'ok').length,
      services: extra,
    })
  }
  return groups
    .map((group) => ({
      ...group,
      total: group.services.length,
      services: group.services
        .filter((s) => showReady.value || s.level !== 'ok')
        .sort((a, b) => priority(a.level) - priority(b.level)),
    }))
    .filter((group) => group.services.length > 0)
    .sort((a, b) => priority(a.services[0].level) - priority(b.services[0].level))
})

function priority(level: string) {
  return level === 'error' ? 0 : level === 'warn' ? 1 : level === 'ok' ? 3 : 2
}

function levelTagType(level: string): 'success' | 'warning' | 'danger' | 'info' {
  if (level === 'ok') return 'success'
  if (level === 'warn') return 'warning'
  if (level === 'error') return 'danger'
  return 'info'
}

let loadSeq = 0

async function load(force = false, service?: string): Promise<void> {
  const seq = ++loadSeq
  if (service) probingKey.value = service
  else loading.value = true
  error.value = ''
  try {
    const params: Record<string, string | number> = {}
    if (force) params.force = 1
    if (service) params.service = service
    const res = await requestJson<EnvReport>('/node/api/environment/probe/', { params })
    if (seq !== loadSeq) return
    report.value = res
  } catch (err) {
    if (seq !== loadSeq) return
    error.value = report.value
      ? '本次检测未完成，正在显示上次检测结果。'
      : errorText(err, '暂时无法检测运行环境，请稍后重试。')
  } finally {
    if (seq === loadSeq) {
      loading.value = false
      probingKey.value = null
    }
  }
}

onMounted(() => void load(false))
</script>

<template>
  <div v-loading="loading && !report" class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">运行环境</span>
        <span v-if="report" class="sf-section-sub">
          检测于 {{ fmtDateTime(report.sampledAt) }}
        </span>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Setting" @click="configDrawer = true">查看配置</ElButton>
        <ElButton
          size="small"
          type="primary"
          :icon="Refresh"
          :loading="loading"
          @click="load(true)"
        >
          全部检测
        </ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section v-if="report" v-loading="loading" class="sf-card hero-card">
      <div class="hero-left">
        <ElProgress
          v-if="report.summary.total"
          type="circle"
          :percentage="readyPct"
          :width="76"
          :status="
            report.summary.error > 0
              ? 'exception'
              : report.summary.ok === report.summary.total
                ? 'success'
                : undefined
          "
        />
        <div>
          <h2 class="hero-title">
            {{
              report.summary.error > 0
                ? '有服务需要检查'
                : !report.summary.total
                  ? '暂无检测结果'
                  : report.summary.ok === report.summary.total
                    ? '节点全部就绪'
                    : '节点部分就绪'
            }}
          </h2>
          <div class="hero-stats">
            <ElTag size="small" type="success" effect="plain">正常 {{ report.summary.ok }}</ElTag>
            <ElTag v-if="report.summary.warn" size="small" type="warning" effect="plain"
              >待确认 {{ report.summary.warn }}</ElTag
            >
            <ElTag v-if="report.summary.error" size="small" type="danger" effect="plain"
              >异常 {{ report.summary.error }}</ElTag
            >
            <ElTag v-if="report.summary.muted" size="small" type="info" effect="plain"
              >未配置 {{ report.summary.muted }}</ElTag
            >
          </div>
        </div>
      </div>
      <ElButton
        v-if="report.summary.ok"
        size="small"
        :aria-expanded="showReady"
        @click="showReady = !showReady"
      >
        {{ showReady ? '收起正常项' : '查看正常项' }}
      </ElButton>
    </section>

    <section v-for="group in groupedServices" :key="group.key" class="sf-card">
      <div class="sf-section-head">
        <h2 class="sf-section-title">{{ group.label }}</h2>
        <span class="sf-count-pill">{{ group.okCount }} / {{ group.total }} 就绪</span>
      </div>

      <div class="service-grid">
        <article v-for="svc in group.services" :key="svc.key" class="svc-card">
          <div class="svc-head">
            <div class="svc-head__meta">
              <strong class="svc-name">{{ svc.key === 'node' ? '本机环境' : svc.name }}</strong>
              <div v-if="svc.endpoint || svc.versionShort" class="svc-sub sf-mono">
                {{ [svc.endpoint, svc.versionShort].filter(Boolean).join(' · ') }}
              </div>
            </div>
            <div class="svc-actions">
              <ElTag size="small" effect="plain" :type="levelTagType(svc.level)">
                {{
                  svc.level === 'ok'
                    ? '正常'
                    : svc.level === 'warn'
                      ? '待确认'
                      : svc.level === 'error'
                        ? '异常'
                        : svc.level === 'muted'
                          ? '未配置'
                          : '待确认'
                }}
              </ElTag>
              <ElButton
                size="small"
                :icon="Refresh"
                :loading="probingKey === svc.key"
                @click="load(true, svc.key)"
              >
                检测
              </ElButton>
            </div>
          </div>

          <p v-if="svc.impact || svc.advice" class="svc-note">
            {{ [svc.impact, svc.advice].filter(Boolean).join('；') }}
          </p>

          <details v-if="Object.keys(svc.details || {}).length || svc.state">
            <summary>检测详情</summary>
            <dl class="svc-details">
              <div v-if="svc.state" class="detail-row">
                <dt>检测状态</dt>
                <dd>{{ svc.state }}</dd>
              </div>
              <div v-for="(val, key) in svc.details" :key="key" class="detail-row">
                <dt>{{ formatDetailLabel(String(key)) }}</dt>
                <dd class="sf-mono">{{ formatDetailValue(val) }}</dd>
              </div>
            </dl>
          </details>
        </article>
      </div>
    </section>

    <EffectiveConfigDrawer
      :visible="configDrawer"
      :items="report?.effectiveConfig ?? []"
      @close="configDrawer = false"
    />
  </div>
</template>

<style scoped>
summary {
  cursor: pointer;
  color: var(--sf-primary);
  font-size: 13px;
}
.hero-card {
  flex-wrap: wrap;
  gap: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.hero-left {
  display: flex;
  align-items: center;
  gap: 18px;
}

.hero-title {
  margin: 0 0 8px;
  font-size: 17px;
  font-weight: 600;
}

.hero-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.service-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.svc-card {
  min-width: 0;
  padding: 12px 14px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.svc-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
}

.svc-head__meta {
  min-width: 0;
  flex: 1;
}

.svc-name {
  font-size: 14px;
  color: var(--sf-text-primary);
}

.svc-sub {
  margin-top: 2px;
  color: var(--sf-text-secondary);
  font-size: 12px;
  overflow-wrap: anywhere;
  word-break: break-all;
}

.svc-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.svc-note {
  margin: 0;
  font-size: 12.5px;
  color: var(--sf-text-regular);
  line-height: 1.5;
}

.svc-details {
  margin: 0;
  padding-top: 8px;
  border-top: 1px solid var(--sf-border);
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 12px;
}

.detail-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.detail-row dt {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.detail-row dd {
  margin: 0;
  color: var(--sf-text-primary);
  word-break: break-word;
}

@media (max-width: 960px) {
  .service-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
