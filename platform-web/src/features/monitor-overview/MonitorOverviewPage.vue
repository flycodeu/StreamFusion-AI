<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElOption,
  ElSelect,
  ElSkeleton,
  ElSwitch,
  ElTag,
  vLoading,
} from 'element-plus'
import { getMonitorOverview } from './api/api'
import type { MonitorOverview } from './api/types'
import OverviewKpiGrid, { type OverviewRouteLinks } from './components/OverviewKpiGrid.vue'
import SystemHealthSection from './components/SystemHealthSection.vue'
import CameraMediaSection from './components/CameraMediaSection.vue'
import OperationsAuditSection from './components/OperationsAuditSection.vue'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import { useServerAutoRefresh } from '../server/useServerAutoRefresh'
import { findMenuPagePath } from '../../router/menuPath'
import { formatDateTime } from '../../utils/dateTime'
import { sessionState } from '../../session/state'
import './overview.css'

defineOptions({ name: 'MonitorOverview' })

const overview = ref<MonitorOverview | null>(null)
const trendDays = ref<7 | 14>(7)
const loading = ref(false)
const error = ref<unknown>(null)

const captureScope = usePageScope()
const pageActive = captureScope()

const {
  enabled: autoRefresh,
  interval: refreshInterval,
  remaining,
  paused: refreshPaused,
} = useServerAutoRefresh(
  load,
  computed(() => pageActive()),
  loading,
)

const links = computed<OverviewRouteLinks>(() => {
  const routes = sessionState.me?.routes ?? []
  return {
    server: findMenuPagePath(routes, '/monitor/Server'),
    cameraStatus: findMenuPagePath(routes, '/camera/Status'),
    cameraManage: findMenuPagePath(routes, '/camera/Manage'),
    previewCenter: findMenuPagePath(routes, '/preview/Center'),
    previewNodes: findMenuPagePath(routes, '/preview/Nodes'),
    storage: findMenuPagePath(routes, '/storage/Manage'),
    audit: findMenuPagePath(routes, '/monitor/Audit'),
    users: findMenuPagePath(routes, '/system/User'),
    roles: findMenuPagePath(routes, '/system/Role'),
  }
})

const securityAlertsLink = computed(() =>
  sessionState.me?.isSuperAdmin && links.value.audit ? '/monitor/security-alerts' : null,
)

const overallBadge = computed(() => {
  const status = overview.value?.overallStatus
  if (status === 'HEALTHY') return { type: 'success' as const, label: '整体运行正常' }
  if (status === 'DEGRADED') return { type: 'warning' as const, label: '存在关注项' }
  if (status === 'UNAVAILABLE') return { type: 'danger' as const, label: '监控数据暂不可用' }
  return null
})

const hasAnyAuthorizedSection = computed(() => {
  const data = overview.value
  if (!data) return true
  return (
    data.system.authorized ||
    data.preview.authorized ||
    data.storage.authorized ||
    data.camera.authorized ||
    data.operations.authorized ||
    data.governance.authorized
  )
})

async function load(days: 7 | 14 = trendDays.value): Promise<boolean> {
  if (loading.value || !pageActive()) return false
  const inScope = captureScope()
  loading.value = true
  error.value = null
  try {
    const result = await getMonitorOverview(days)
    if (!inScope()) return false
    overview.value = result
    return true
  } catch (cause) {
    if (inScope()) error.value = cause
    return false
  } finally {
    if (inScope()) loading.value = false
  }
}

function handleDaysChange(next: 7 | 14) {
  trendDays.value = next
  void load(next)
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="content-page overview-page">
    <header class="overview-toolbar">
      <div class="overview-toolbar-left">
        <h1 class="overview-title">监控总览</h1>
        <ElTag v-if="overallBadge" :type="overallBadge.type" effect="plain" size="small">
          {{ overallBadge.label }}
        </ElTag>
        <span class="overview-timestamp">
          更新时间：{{ overview?.generatedAt ? formatDateTime(overview.generatedAt) : '等待加载' }}
        </span>
      </div>

      <div class="overview-toolbar-right">
        <span v-if="refreshPaused" class="overview-refresh-paused" role="status">
          自动刷新已暂停
        </span>
        <span v-else-if="autoRefresh" class="overview-refresh-countdown">
          {{ loading ? '刷新中' : `${remaining} 秒后刷新` }}
        </span>
        <ElSwitch v-model="autoRefresh" aria-label="自动刷新监控总览" active-text="自动刷新" />
        <ElSelect
          v-model="refreshInterval"
          class="overview-refresh-select"
          aria-label="自动刷新间隔"
        >
          <ElOption :value="30" label="30 秒" />
          <ElOption :value="60" label="1 分钟" />
          <ElOption :value="120" label="2 分钟" />
        </ElSelect>
        <ElButton :loading="loading" @click="load()">刷新</ElButton>
      </div>
    </header>

    <RequestError :error="error" />

    <ElSkeleton :loading="loading && !overview" :rows="8" animated>
      <div v-if="overview" v-loading="loading" class="overview-page">
        <ElAlert
          v-if="!hasAnyAuthorizedSection"
          title="当前账号仅具备监控总览入口权限，尚未分配主机、相机、图床、审计或用户治理子模块查看权限，请联系管理员配置。"
          type="info"
          :closable="false"
          show-icon
        />

        <OverviewKpiGrid :overview="overview" :links="links" />

        <SystemHealthSection
          :system="overview.system"
          :operations="overview.operations"
          :server-link="links.server"
          :audit-link="links.audit"
          :security-alerts-link="securityAlertsLink"
        />

        <CameraMediaSection
          :camera="overview.camera"
          :preview="overview.preview"
          :storage="overview.storage"
          :camera-status-link="links.cameraStatus"
          :camera-manage-link="links.cameraManage"
          :preview-nodes-link="links.previewNodes"
          :storage-link="links.storage"
        />

        <OperationsAuditSection
          :operations="overview.operations"
          :days="trendDays"
          :loading="loading"
          :audit-link="links.audit"
          @update:days="handleDaysChange"
        />
      </div>
    </ElSkeleton>
  </div>
</template>
