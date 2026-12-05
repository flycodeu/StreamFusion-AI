<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { ElAlert, ElTag } from 'element-plus'
import EChartBox from '../../../components/charts/EChartBox.vue'
import { currentTheme } from '../../../styles/theme'
import type { OperationsOverview, OverviewSection, SystemOverview } from '../api/types'
import { buildGaugeOption, buildResourceTrendOption, calcPercent } from '../chartOptions'
import { formatSectionReason, formatServiceStatus, serviceStatusTagType } from '../labels'
import { formatBytes } from '../../../utils/formatBytes'

defineOptions({ name: 'SystemHealthSection' })

const props = defineProps<{
  system: OverviewSection<SystemOverview>
  operations: OverviewSection<OperationsOverview>
  serverLink: string | null
  auditLink: string | null
  securityAlertsLink: string | null
}>()

const firstGpu = computed(() => {
  const data = props.system.data
  if (!data || data.gpuStatus !== 'AVAILABLE' || !data.gpus.length) return null
  return data.gpus[0]
})

const hostCpuGauge = computed(() =>
  buildGaugeOption('主机 CPU', props.system.data?.host?.cpuPercent ?? null, currentTheme.value),
)
const hostMemGauge = computed(() =>
  buildGaugeOption(
    '主机内存',
    calcPercent(
      props.system.data?.host?.memoryUsedBytes,
      props.system.data?.host?.memoryTotalBytes,
    ),
    currentTheme.value,
  ),
)
const jvmHeapGauge = computed(() =>
  buildGaugeOption(
    'JVM 堆内存',
    calcPercent(props.system.data?.jvm?.heapUsedBytes, props.system.data?.jvm?.heapMaxBytes),
    currentTheme.value,
  ),
)
const gpuGauge = computed(() =>
  firstGpu.value
    ? buildGaugeOption('GPU 利用率', firstGpu.value.utilizationPercent, currentTheme.value)
    : null,
)
const trendOption = computed(() =>
  buildResourceTrendOption(props.system.data?.resourceTrend ?? [], currentTheme.value),
)

const sortedServices = computed(() => {
  const list = props.system.data?.services ?? []
  const rank = (status: string) => {
    if (status === 'UNREACHABLE' || status === 'UNAVAILABLE') return 0
    if (status === 'RUNNING' || status === 'REACHABLE') return 1
    return 2
  }
  return [...list].sort((a, b) => rank(a.status) - rank(b.status))
})
</script>

<template>
  <div v-if="system.authorized" class="overview-row overview-row--7-5">
    <section class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">运行环境与资源走势</h2>
          <span v-if="system.data?.host" class="overview-panel-note">
            {{ system.data.host.os }} · {{ system.data.host.processors }} 核
          </span>
        </div>
        <RouterLink v-if="serverLink" :to="serverLink" class="overview-link">节点详情 →</RouterLink>
      </div>

      <ElAlert
        v-if="system.status !== 'READY' && system.reasonCode"
        :title="formatSectionReason(system.reasonCode)"
        :type="system.status === 'UNAVAILABLE' ? 'error' : 'warning'"
        :closable="false"
        show-icon
      />

      <template v-if="system.data">
        <div class="overview-gauges" :class="{ 'has-gpu': Boolean(firstGpu) }">
          <div class="overview-gauge-item">
            <EChartBox :option="hostCpuGauge" height="118px" label="主机 CPU 使用率仪表盘" />
            <span class="overview-gauge-caption">
              JVM CPU
              {{
                system.data.jvm?.cpuPercent == null
                  ? '—'
                  : `${system.data.jvm.cpuPercent.toFixed(1)}%`
              }}
            </span>
          </div>
          <div class="overview-gauge-item">
            <EChartBox :option="hostMemGauge" height="118px" label="主机内存使用率仪表盘" />
            <span class="overview-gauge-caption">
              {{ formatBytes(system.data.host?.memoryUsedBytes, { unit: 'GiB', empty: '—' }) }} /
              {{ formatBytes(system.data.host?.memoryTotalBytes, { unit: 'GiB', empty: '—' }) }}
            </span>
          </div>
          <div class="overview-gauge-item">
            <EChartBox :option="jvmHeapGauge" height="118px" label="JVM 堆内存使用率仪表盘" />
            <span class="overview-gauge-caption">
              {{ formatBytes(system.data.jvm?.heapUsedBytes, { unit: 'MiB', empty: '—' }) }} /
              {{ formatBytes(system.data.jvm?.heapMaxBytes, { unit: 'MiB', empty: '—' }) }}
            </span>
          </div>
          <div v-if="firstGpu && gpuGauge" class="overview-gauge-item">
            <EChartBox :option="gpuGauge" height="118px" label="GPU 利用率仪表盘" />
            <span class="overview-gauge-caption">
              {{ firstGpu.memoryUsedMiB ?? '—' }} / {{ firstGpu.memoryTotalMiB ?? '—' }} MiB
            </span>
          </div>
        </div>

        <div class="overview-subhead">
          <span>近 30 分钟资源趋势</span>
          <span class="overview-panel-note">
            {{
              system.data.resourceTrend.length
                ? `已采样 ${system.data.resourceTrend.length} 个点（内存中自动滚动保留）`
                : '等待首次资源样本'
            }}
          </span>
        </div>
        <EChartBox
          :option="trendOption"
          height="196px"
          label="近 30 分钟 CPU 与内存使用率走势"
          empty-text="等待采样生成近 30 分钟资源曲线"
        />
      </template>

      <div v-else class="overview-empty-block">当前未能获取主机与 JVM 采集快照</div>
    </section>

    <section class="overview-panel">
      <div class="overview-panel-head">
        <div class="overview-panel-title-group">
          <h2 class="overview-panel-title">核心服务状态</h2>
          <span v-if="system.data" class="overview-panel-note">
            正常 {{ system.data.serviceSummary.healthy }} / {{ system.data.serviceSummary.total }}
          </span>
        </div>
        <RouterLink v-if="serverLink" :to="serverLink" class="overview-link">服务配置 →</RouterLink>
      </div>

      <div v-if="sortedServices.length" class="overview-list">
        <div v-for="svc in sortedServices" :key="svc.key" class="overview-list-row">
          <div class="overview-list-main">
            <span class="overview-list-name">{{ svc.name }}</span>
            <span class="overview-list-sub">
              {{
                svc.host ? `${svc.host}${svc.port != null ? `:${svc.port}` : ''}` : '未配置连接地址'
              }}
            </span>
          </div>
          <div class="overview-list-right">
            <ElTag :type="serviceStatusTagType(svc.status)" size="small" effect="plain">
              {{ formatServiceStatus(svc.status) }}
            </ElTag>
          </div>
        </div>
      </div>
      <div v-else class="overview-empty-block">暂无已探测的项目服务</div>

      <div v-if="operations.authorized && operations.data" class="overview-security-strip">
        <component
          :is="auditLink ? RouterLink : 'div'"
          :to="auditLink || undefined"
          class="overview-security-item"
        >
          <span>生效 IP 封禁</span>
          <span
            class="overview-security-num"
            :class="{ 'is-alert': operations.data.activeIpBlocks > 0 }"
          >
            {{ operations.data.activeIpBlocks }}
          </span>
        </component>

        <component
          :is="securityAlertsLink ? RouterLink : 'div'"
          v-if="operations.data.securityAlertCount != null"
          :to="securityAlertsLink || undefined"
          class="overview-security-item"
        >
          <span>留存安全告警</span>
          <span
            class="overview-security-num"
            :class="{ 'is-alert': operations.data.securityAlertCount > 0 }"
          >
            {{ operations.data.securityAlertCount }}
          </span>
        </component>
      </div>
    </section>
  </div>
</template>
