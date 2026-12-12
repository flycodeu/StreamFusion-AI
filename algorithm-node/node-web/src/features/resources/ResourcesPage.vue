<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElAlert, ElButton, ElOption, ElSelect, ElTag, vLoading } from 'element-plus'
import { CopyDocument, Refresh } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import { sessionState } from '../../session/state'
import ModelInstances from '../inference/ModelInstances.vue'
import { useInference } from '../inference/monitor'
import CoreHeatmapCard from './CoreHeatmapCard.vue'
import { copyValue, fmtDateTime, fmtGib, fmtKbps, fmtReading, fmtUptime, meterTone } from './format'
import NetworkCard from './NetworkCard.vue'
import ResourceTrendChart from './ResourceTrendChart.vue'
import type { ResourceSnapshot } from './types'

const sample = ref<ResourceSnapshot | null>(null)
const loading = ref(false)
const error = ref('')
const intervalMs = ref<number>(5000)
let timerId: ReturnType<typeof setInterval> | null = null

const gpuSummary = computed(() => sample.value?.gpuSummary)
const inference = computed(() => sample.value?.inference)
const monitor = useInference()
const { snapshot } = monitor

const inferenceDeviceLabel = computed(() => {
  const inf = inference.value
  if (!inf) return '等待检测'
  if (!inf.runtimeOnline) return '检测服务未连接'
  if (inf.activeDevice === 'cuda') return 'GPU 加速'
  if (inf.activeDevice === 'cpu') return 'CPU 推理'
  if (inf.activeDevice === 'unavailable') return 'CUDA 不可用'
  return '未知'
})

const inferenceDeviceTagType = computed<'success' | 'primary' | 'danger' | 'info'>(() => {
  const inf = inference.value
  if (!inf?.runtimeOnline) return 'info'
  if (inf.activeDevice === 'cuda') return 'success'
  if (inf.activeDevice === 'cpu') return 'primary'
  return 'danger'
})

const configuredDeviceLabel = computed(() => {
  const pref = inference.value?.configuredDevice
  if (pref === 'auto') return '自动优先 GPU (auto)'
  if (pref === 'cuda') return '强制 GPU (cuda)'
  if (pref === 'cpu') return '强制 CPU (cpu)'
  return '—'
})

const gpuDotClass = computed(() => {
  const g = gpuSummary.value
  if (!g || g.count <= 0) return ''
  const peak = Math.max(g.gpuPercent ?? 0, g.vramPercent ?? 0)
  if (peak >= 90) return 'is-danger'
  if (peak >= 75) return 'is-warn'
  return 'is-ok'
})

let loadSeq = 0

async function load(force = false): Promise<void> {
  if (!force && loading.value) return
  const seq = ++loadSeq
  void monitor.sync()
  loading.value = true
  try {
    const data = await requestJson<ResourceSnapshot>('/node/api/resources/snapshot/', {
      params: force ? { force: 1 } : undefined,
    })
    if (seq !== loadSeq) return
    error.value = ''
    sample.value = data
    if (typeof data.runtimeHealthy === 'boolean') {
      sessionState.node.runtimeHealthy = data.runtimeHealthy
    }
  } catch (err) {
    if (seq !== loadSeq) return
    error.value = sample.value ? '更新失败，正在显示上次采集的资源数据。' : errorText(err, '暂时无法读取节点资源，请刷新重试。')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function resetTimer(): void {
  if (timerId !== null) {
    clearInterval(timerId)
    timerId = null
  }
  if (intervalMs.value > 0) {
    timerId = setInterval(() => {
      if (typeof document !== 'undefined' && document.hidden) return
      void load(false)
    }, intervalMs.value)
  }
}

function handleVisibilityChange(): void {
  if (typeof document !== 'undefined' && !document.hidden && intervalMs.value > 0) {
    void load(false)
  }
}

watch(intervalMs, resetTimer)

onMounted(() => {
  void load(false)
  resetTimer()
  document.addEventListener('visibilitychange', handleVisibilityChange)
})

onUnmounted(() => {
  if (timerId !== null) clearInterval(timerId)
  document.removeEventListener('visibilitychange', handleVisibilityChange)
})
</script>

<template>
  <div v-loading="loading && !sample" class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group summary-facts">
        <strong>{{ sample?.host || sessionState.node.host || '—' }}</strong>
        <span v-if="sample?.hostUptimeSeconds != null">已运行 {{ fmtUptime(sample.hostUptimeSeconds) }}</span>
        <template v-if="sample?.loadAvg?.length">
          <span class="sep">·</span>
          <span>负载 {{ sample.loadAvg.join(' / ') }}</span>
        </template>
      </div>

      <div class="sf-toolbar-group">
        <span class="sf-section-sub">更新于 {{ fmtDateTime(sample?.sampledAt) }}</span>
        <ElSelect v-model="intervalMs" size="small" style="width: 102px" aria-label="刷新间隔">
          <ElOption label="5 秒" :value="5000" />
          <ElOption label="10 秒" :value="10000" />
          <ElOption label="30 秒" :value="30000" />
          <ElOption label="暂停" :value="0" />
        </ElSelect>
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load(true)">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error || sample?.samplingError" :title="error || '部分资源数据暂时无法获取，请稍后刷新。'" type="error" show-icon :closable="false" />

    <section class="sf-card capacity-summary" aria-label="检测服务与节点容量">
      <ElTag :type="inferenceDeviceTagType" effect="light">{{inferenceDeviceLabel}}</ElTag>
      <div class="inference-cell">
        <span>节点任务占用</span>
        <div class="inference-cell__main sf-mono">
          <strong>
            {{ snapshot?.occupied ?? '—' }} / {{ snapshot?.maxTasks ?? '—' }}
          </strong>
          <span class="inference-cell__unit">路</span>
        </div>
        <span class="inference-cell__sub">
          {{
            snapshot?.availableSlots != null && !monitor.warning.value
              ? `节点剩余 ${snapshot.availableSlots} 路`
              : '等待节点上报可用名额'
          }}
        </span>
      </div>
    </section>

    <details class="sf-card equipment">
      <summary>设备详情</summary>
      <div class="inference-strip">
        <div class="inference-cell">
          <span class="inference-cell__label">运行环境</span>
          <span>{{ fmtReading(sample?.system) }} · {{ fmtReading(sample?.architecture) }}</span>
          <span>{{sessionState.node.environment}} · {{sessionState.node.platformMode || '—'}}</span>
          <span>Agent :{{ sample?.agentPort ?? '—' }} · Runtime :{{ sample?.runtimePort ?? '—' }}</span>
        </div>
      <div class="inference-cell">
        <span class="inference-cell__label">算法推理设备</span>
        <div class="inference-cell__main">
          <ElTag :type="inferenceDeviceTagType" effect="light" size="small">
            {{ inferenceDeviceLabel }}
          </ElTag>
          <span v-if="inference?.activeProvider" class="sf-mono inference-cell__code">
            {{ inference.activeProvider }}
          </span>
        </div>
        <span class="inference-cell__sub">配置策略：{{ configuredDeviceLabel }}</span>
      </div>

      <div class="inference-cell">
        <span class="inference-cell__label">GPU 驱动与 CUDA（nvidia-smi）</span>
        <div class="inference-cell__main sf-mono">
          <template v-if="gpuSummary?.driverVersion || gpuSummary?.cudaVersion">
            <span>驱动 {{ gpuSummary.driverVersion || '—' }}</span>
            <span class="sep">·</span>
            <span>CUDA {{ gpuSummary.cudaVersion || '—' }}</span>
          </template>
          <span v-else class="inference-cell__muted">未检测到 nvidia-smi</span>
        </div>
        <span class="inference-cell__sub" :title="gpuSummary?.primaryName || ''">
          <template v-if="gpuSummary?.count">
            {{ gpuSummary.primaryName || 'NVIDIA GPU'
            }}<template v-if="gpuSummary.count > 1">（共 {{ gpuSummary.count }} 卡）</template>
          </template>
          <template v-else>未获取显卡信息</template>
        </span>
      </div>

      <div class="inference-cell">
        <span class="inference-cell__label">ONNX Runtime</span>
        <div class="inference-cell__main sf-mono">
          <strong>{{ inference?.onnxruntimeVersion ? `v${inference.onnxruntimeVersion}` : '—' }}</strong>
          <ElTag
            v-if="inference?.cudaAvailable === true"
            type="success"
            effect="plain"
            size="small"
          >
            支持 CUDA
          </ElTag>
          <ElTag
            v-else-if="inference?.runtimeOnline && inference?.cudaAvailable === false"
            type="info"
            effect="plain"
            size="small"
          >
            仅 CPU
          </ElTag>
        </div>
        <span
          class="inference-cell__sub sf-mono"
          :title="(inference?.availableProviders ?? []).join(', ')"
        >
          {{
            inference?.availableProviders?.length
              ? inference.availableProviders
                  .map((p) => p.replace('ExecutionProvider', ''))
                  .join(' / ')
              : '等待 Runtime 上报后端'
          }}
        </span>
      </div>

      </div>
    </details>
    <ModelInstances :monitor="monitor" />

    <section class="kpi-grid" aria-label="主机关键指标">
      <article class="sf-card kpi-card">
        <div class="kpi-head">
          <span class="kpi-label">CPU 使用率</span>
          <span class="kpi-status">
            <span
              class="sf-dot"
              :class="
                sample?.cpuPercent == null
                  ? ''
                  : sample.cpuPercent >= 90
                    ? 'is-danger'
                    : sample.cpuPercent >= 75
                      ? 'is-warn'
                      : 'is-ok'
              "
            />
            <span>
              {{
                sample?.cpuPercent == null
                  ? '等待采样'
                  : sample.cpuPercent >= 90
                    ? '高负载'
                    : sample.cpuPercent >= 75
                      ? '偏高'
                      : '正常'
              }}
            </span>
          </span>
        </div>
        <div class="kpi-value-row">
          <strong class="kpi-value">
            {{ sample?.cpuPercent != null ? `${sample.cpuPercent}%` : '—' }}
          </strong>
          <span v-if="sample?.cpuActiveCores != null && sample?.logical" class="kpi-denom">
            活跃 {{ sample.cpuActiveCores }} / {{ sample.logical }} 核
          </span>
        </div>
        <div class="meter-track">
          <div
            class="meter-fill"
            :style="{
              width: `${sample?.cpuPercent ?? 0}%`,
              background: meterTone(sample?.cpuPercent),
            }"
          />
        </div>
        <p class="kpi-meta" :title="sample?.cpu || ''">
          <template v-if="sample?.physical && sample?.logical">{{ sample.physical }} 核 {{ sample.logical }} 线程 · </template>{{ sample?.cpu }}
          <template v-if="sample?.cpuFreqMhz"> · {{ Math.round(sample.cpuFreqMhz) }} MHz</template>
        </p>
      </article>

      <article class="sf-card kpi-card">
        <div class="kpi-head">
          <span class="kpi-label">内存使用</span>
          <span class="kpi-status">
            <span
              class="sf-dot"
              :class="
                sample?.memoryPercent == null
                  ? ''
                  : sample.memoryPercent >= 90
                    ? 'is-danger'
                    : sample.memoryPercent >= 75
                      ? 'is-warn'
                      : 'is-ok'
              "
            />
            <span>{{ sample?.memoryPercent != null ? `${sample.memoryPercent}%` : '—' }}</span>
          </span>
        </div>
        <div class="kpi-value-row">
          <strong class="kpi-value">{{ fmtGib(sample?.memoryUsedMiB) }}</strong>
          <span class="kpi-denom">/ {{ fmtGib(sample?.memoryTotalMiB) }} GiB</span>
        </div>
        <div class="meter-track">
          <div
            class="meter-fill"
            :style="{
              width: `${sample?.memoryPercent ?? 0}%`,
              background: meterTone(sample?.memoryPercent),
            }"
          />
        </div>
        <p v-if="sample?.memoryAvailableMiB != null" class="kpi-meta">可用 {{ fmtGib(sample.memoryAvailableMiB) }} GiB</p>
      </article>

      <article v-if="gpuSummary?.count || inference?.activeDevice === 'cuda'" class="sf-card kpi-card">
        <div class="kpi-head">
          <span class="kpi-label">GPU 算力与显存</span>
          <span class="kpi-status">
            <span class="sf-dot" :class="gpuDotClass" />
            <span>
              {{
                gpuSummary?.vramPercent != null
                  ? `显存 ${gpuSummary.vramPercent}%`
                  : gpuSummary?.count
                    ? '在位'
                    : '等待采样'
              }}
            </span>
          </span>
        </div>
        <div class="kpi-value-row">
          <strong class="kpi-value">
            {{ gpuSummary?.gpuPercent != null ? `${gpuSummary.gpuPercent}%` : '—' }}
          </strong>
        </div>
        <div class="meter-track">
          <div
            class="meter-fill"
            :style="{
              width: `${gpuSummary?.gpuPercent ?? 0}%`,
              background: meterTone(gpuSummary?.gpuPercent),
            }"
          />
        </div>
        <p class="kpi-meta">
          <template v-if="gpuSummary?.totalMiB">
            显存 {{ fmtGib(gpuSummary.usedMiB) }} / {{ fmtGib(gpuSummary.totalMiB) }} GiB
            <template v-if="gpuSummary.maxTempC != null"> · {{ gpuSummary.maxTempC }}°C</template>
          </template>
          <template v-else-if="gpuSummary?.primaryName">{{ gpuSummary.primaryName }}</template>
          <template v-else>未检测到独立 GPU</template>
        </p>
      </article>

      <article class="sf-card kpi-card">
        <div class="kpi-head">
          <span class="kpi-label">网络与工作卷</span>
          <span class="kpi-status">
            <span
              class="sf-dot"
              :class="
                sample?.diskPercent == null
                  ? ''
                  : sample.diskPercent >= 90
                    ? 'is-danger'
                    : sample.diskPercent >= 80
                      ? 'is-warn'
                      : 'is-ok'
              "
            />
            <span>工作卷 {{ sample?.diskPercent != null ? `${sample.diskPercent}%` : '—' }}</span>
          </span>
        </div>
        <div class="kpi-value-row">
          <strong class="kpi-value kpi-value--net">
            <template v-if="sample?.networkSummary?.rxMbps != null">
              ↓ {{ sample.networkSummary.rxMbps }} · ↑ {{ sample.networkSummary.txMbps }} Mbps
            </template>
            <template v-else-if="sample?.netRxKbps != null || sample?.netTxKbps != null">
              ↓ {{ fmtKbps(sample?.netRxKbps) }} · ↑ {{ fmtKbps(sample?.netTxKbps) }}
            </template>
            <template v-else>等待读取网速</template>
          </strong>
        </div>
        <div class="meter-track">
          <div
            class="meter-fill"
            :style="{
              width: `${sample?.diskPercent ?? 0}%`,
              background: meterTone(sample?.diskPercent, 80),
            }"
          />
        </div>
        <p class="kpi-meta">
          工作卷 {{ fmtGib(sample?.diskUsedMiB) }} / {{ fmtGib(sample?.diskTotalMiB) }} GiB
          <template v-if="sample?.diskReadKbps != null">
            · 读 {{ fmtKbps(sample.diskReadKbps) }} / 写 {{ fmtKbps(sample.diskWriteKbps) }}
          </template>
          <template v-else>（余 {{ fmtGib(sample?.diskFreeMiB) }} GiB）</template>
        </p>
      </article>
    </section>

    <div class="split-7-5">
      <ResourceTrendChart :history="sample?.history ?? []" />

      <section class="sf-card">
        <div class="sf-section-head">
          <div>
            <h2 class="sf-section-title">核心服务与进程</h2>
          </div>
          <ElTag
            size="small"
            effect="plain"
            :type="
              sample?.runtimeHealthy === true
                ? 'success'
                : sample?.runtimeHealthy === false
                  ? 'warning'
                  : 'info'
            "
          >
            {{
              sample?.runtimeHealthy === true
                ? '检测服务在线'
                : sample?.runtimeHealthy === false
                  ? '检测服务未连接'
                  : '待检'
            }}
          </ElTag>
        </div>

        <details v-if="sample?.runtimeHealthy === false" class="offline-hint">
          <summary>服务未连接，请联系管理员。查看启动方式</summary>
          <span>
            Algorithm Runtime (:{{ sample?.runtimePort ?? 8101 }}) 未连接，可在
            <code>runtime</code> 目录执行：
          </span>
          <div class="cmd-row">
            <code class="sf-mono">uv run --locked python -m app</code>
            <ElButton
              link
              size="small"
              :icon="CopyDocument"
              @click="copyValue('uv run --locked python -m app', '已复制启动命令')"
            />
          </div>
        </details>

        <div v-if="sample?.processes?.length" class="proc-list">
          <div v-for="proc in sample.processes" :key="proc.pid" class="proc-row">
            <div class="proc-main">
              <span
                class="sf-dot"
                :class="
                  proc.service === 'Node Agent' || proc.service === 'Algorithm Runtime'
                    ? 'is-ok'
                    : ''
                "
              />
              <strong>{{ proc.service }}</strong>
              <ElTag v-for="port in proc.ports" :key="port" size="small" effect="plain">
                :{{ port }}
              </ElTag>
            </div>
            <div class="proc-metrics sf-mono">
              <span>
                PID {{ proc.pid }}
                <ElButton
                  link
                  size="small"
                  :icon="CopyDocument"
                  @click="copyValue(String(proc.pid), '已复制 PID')"
                />
              </span>
              <span>{{ fmtReading(proc.rssMiB) }} MiB</span>
              <span>CPU {{ fmtReading(proc.cpuPercent) }}%</span>
              <span>{{ fmtUptime(proc.uptimeSeconds) }}</span>
            </div>
          </div>
        </div>
        <p v-else class="empty-note">暂无已采集进程</p>
      </section>
    </div>

    <CoreHeatmapCard
      :cores="sample?.cpuPerCore ?? []"
      :active-cores="sample?.cpuActiveCores"
      :freq-mhz="sample?.cpuFreqMhz"
    />

    <div :class="{ 'split-7-5': sample?.gpus?.length }">
      <section v-if="sample?.gpus?.length" class="sf-card">
        <div class="sf-section-head">
          <div>
            <h2 class="sf-section-title">显卡</h2>
            <span class="sf-section-sub">
              {{ sample?.gpus?.length ?? 0 }} 张设备
              <template v-if="gpuSummary?.driverVersion">
                · 驱动 {{ gpuSummary.driverVersion }}
              </template>
              <template v-if="gpuSummary?.cudaVersion">
                · CUDA {{ gpuSummary.cudaVersion }}
              </template>
            </span>
          </div>
        </div>

        <div class="gpu-list">
          <article v-for="(card, idx) in sample.gpus" :key="card.uuid || idx" class="gpu-slot">
            <div class="gpu-head">
              <div>
                <strong>#{{ idx }} {{ card.name }}</strong>
                <div class="sf-section-sub">
                  驱动 {{ fmtReading(card.driver) }}
                  <template v-if="card.temperatureC != null"> · {{ card.temperatureC }} °C</template>
                </div>
              </div>
              <ElButton
                v-if="card.uuid"
                size="small"
                :icon="CopyDocument"
                @click="copyValue(card.uuid, '已复制 UUID')"
              >
                复制 UUID
              </ElButton>
            </div>
            <div class="gpu-meters">
              <div>
                <div class="meter-label">
                  <span>核心利用率</span>
                  <strong>{{ card.gpuPercent != null ? `${card.gpuPercent}%` : '—' }}</strong>
                </div>
                <div class="meter-track">
                  <div
                    class="meter-fill"
                    :style="{
                      width: `${card.gpuPercent ?? 0}%`,
                      background: meterTone(card.gpuPercent),
                    }"
                  />
                </div>
              </div>
              <div>
                <div class="meter-label">
                  <span>显存占用</span>
                  <strong>{{ fmtGib(card.usedMiB) }} / {{ fmtGib(card.totalMiB) }} GiB</strong>
                </div>
                <div class="meter-track">
                  <div
                    class="meter-fill"
                    :style="{
                      width: `${card.memoryPercent ?? 0}%`,
                      background: meterTone(card.memoryPercent),
                    }"
                  />
                </div>
              </div>
            </div>
          </article>
        </div>
      </section>

      <NetworkCard :summary="sample?.networkSummary" :interfaces="sample?.network ?? []" />
    </div>
  </div>
</template>

<style scoped>
.equipment summary, .offline-hint summary {cursor:pointer;color:var(--sf-primary)}
.capacity-summary, .capacity-summary .inference-cell {
  display: flex;
  flex-flow: row wrap;
  align-items: center;
  gap:12px;
}
.capacity-summary {padding:12px 18px}
.equipment {padding-block:12px;}
.equipment .inference-strip {padding:14px 0 0; overflow-wrap:anywhere}
.summary-facts {
  font-size: 13px;
  color: var(--sf-text-regular);
  font-variant-numeric: tabular-nums;
}

.summary-facts strong {
  color: var(--sf-text-primary);
}

.sep {
  color: var(--sf-text-muted);
}

.inference-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  padding: 14px 18px;
}

.inference-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  padding-right: 12px;
  border-right: 1px solid var(--sf-border-light);
}

.inference-cell:last-child {
  padding-right: 0;
  border-right: 0;
}

.inference-cell__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.inference-cell__main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--sf-text-primary);
  min-height: 24px;
}

.inference-cell__code {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.inference-cell__muted {
  font-size: 13px;
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.inference-cell__unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--sf-text-secondary);
}

.inference-cell__sub {
  font-size: 12px;
  color: var(--sf-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%,215px), 1fr));
  gap: 14px;
}

.kpi-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.kpi-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kpi-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.kpi-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--sf-text-regular);
}

.kpi-value-row {
  display: flex;
  align-items: baseline;
  gap: 6px;
  min-height: 30px;
}

.kpi-value {
  font-size: var(--sf-fs-kpi);
  font-weight: 700;
  color: var(--sf-text-primary);
  font-variant-numeric: tabular-nums;
}

.kpi-value--net {
  font-size: 17px;
}

.kpi-denom {
  font-size: 12.5px;
  color: var(--sf-text-secondary);
}

.meter-track {
  height: 6px;
  border-radius: 999px;
  background: var(--sf-surface-muted);
  overflow: hidden;
}

.meter-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 0.25s ease;
}

.kpi-meta {
  margin: 0;
  font-size: 12px;
  color: var(--sf-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.split-7-5 {
  display: grid;
  grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
  gap: 14px;
  align-items: start;
}

.offline-hint {
  margin-bottom: 12px;
  padding: 10px 12px;
  border-radius: var(--sf-radius-md);
  border: 1px solid #fde68a;
  background: var(--sf-warning-soft);
  font-size: 12.5px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.cmd-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.proc-list,
.gpu-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.proc-row,
.gpu-slot {
  padding: 10px 12px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
}

.proc-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.proc-main {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.proc-metrics {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  color: var(--sf-text-secondary);
}

.gpu-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.gpu-meters {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.meter-label {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--sf-text-secondary);
  margin-bottom: 5px;
}

.meter-label strong {
  color: var(--sf-text-primary);
}

.empty-note {
  margin: 0;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}

@media (max-width: 1120px) {
  .inference-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .inference-cell {
    padding-right: 0;
    border-right: 0;
  }

  .split-7-5 {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 600px) {
  .inference-strip,
  .kpi-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .gpu-meters {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
