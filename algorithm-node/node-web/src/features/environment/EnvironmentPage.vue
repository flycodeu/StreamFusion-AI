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
})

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
    error.value = errorText(err, '探测环境依赖失败')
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
        <span class="sf-section-title">节点运行环境与依赖自检</span>
        <span v-if="report" class="sf-section-sub">
          检测于 {{ fmtDateTime(report.sampledAt) }}
        </span>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Setting" @click="configDrawer = true">查看 .env</ElButton>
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
          type="circle"
          :percentage="readyPct"
          :width="76"
          :status="
            report.summary.error > 0 ? 'exception' : report.summary.ok === report.summary.total ? 'success' : undefined
          "
        />
        <div>
          <h2 class="hero-title">
            {{
              report.summary.error > 0
                ? '存在异常依赖'
                : report.summary.ok === report.summary.total
                  ? '节点全部就绪'
                  : '节点部分就绪'
            }}
          </h2>
          <div class="hero-stats">
            <ElTag size="small" type="success" effect="plain">正常 {{ report.summary.ok }}</ElTag>
            <ElTag size="small" type="warning" effect="plain">待确认 {{ report.summary.warn }}</ElTag>
            <ElTag size="small" type="danger" effect="plain">异常 {{ report.summary.error }}</ElTag>
            <ElTag size="small" type="info" effect="plain">未配置 {{ report.summary.muted }}</ElTag>
          </div>
        </div>
      </div>
    </section>

    <section v-for="group in groupedServices" :key="group.key" class="sf-card">
      <div class="sf-section-head">
        <h2 class="sf-section-title">{{ group.label }}</h2>
        <span class="sf-count-pill">{{ group.okCount }} / {{ group.services.length }} 就绪</span>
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
                {{ svc.state }}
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

          <dl v-if="Object.keys(svc.details || {}).length" class="svc-details">
            <div v-for="(val, key) in svc.details" :key="key" class="detail-row">
              <dt>{{ formatDetailLabel(String(key)) }}</dt>
              <dd class="sf-mono">{{ formatDetailValue(val) }}</dd>
            </div>
          </dl>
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
.hero-card {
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
