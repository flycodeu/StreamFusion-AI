<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import type { MonitorOverview } from '../api/types'
import { calcPercent } from '../chartOptions'
import { formatBytes } from '../../../utils/formatBytes'

defineOptions({ name: 'OverviewKpiGrid' })

export interface OverviewRouteLinks {
  server: string | null
  cameraStatus: string | null
  cameraManage: string | null
  previewCenter: string | null
  previewNodes: string | null
  storage: string | null
  audit: string | null
  users: string | null
  roles: string | null
}

const props = defineProps<{
  overview: MonitorOverview
  links: OverviewRouteLinks
}>()

interface KpiCardItem {
  key: string
  label: string
  statusText: string
  dotTone: 'ok' | 'warn' | 'danger' | 'neutral'
  primary: string
  denom?: string
  meta: string
  progress?: number | null
  progressTone?: 'normal' | 'warn' | 'danger'
  to: string | null
}

const cards = computed<KpiCardItem[]>(() => {
  const result: KpiCardItem[] = []
  const { system, camera, preview, storage, operations, governance } = props.overview

  if (system.authorized) {
    const data = system.data
    if (!data) {
      result.push({
        key: 'system',
        label: '系统与核心服务',
        statusText: '暂不可用',
        dotTone: 'danger',
        primary: '—',
        meta: '主机资源采集暂不可用',
        to: props.links.server,
      })
    } else {
      const s = data.serviceSummary
      const cpuText = data.host?.cpuPercent == null ? '—' : `${data.host.cpuPercent.toFixed(1)}%`
      const memPct = calcPercent(data.host?.memoryUsedBytes, data.host?.memoryTotalBytes)
      const memText = memPct == null ? '—' : `${memPct.toFixed(1)}%`
      const hasIssue = data.stale || s.unhealthy > 0 || data.state !== 'READY'
      result.push({
        key: 'system',
        label: '系统与核心服务',
        statusText: hasIssue
          ? s.unhealthy > 0
            ? `${s.unhealthy} 项异常`
            : '缓存降级'
          : '运行正常',
        dotTone: s.unhealthy > 0 ? 'danger' : hasIssue ? 'warn' : 'ok',
        primary: String(s.healthy),
        denom: `/ ${s.total}`,
        meta: `CPU ${cpuText} · 内存 ${memText}`,
        to: props.links.server,
      })
    }
  }

  if (camera.authorized) {
    const data = camera.data
    if (!data) {
      result.push({
        key: 'camera',
        label: '最近巡检可访问',
        statusText: '暂不可用',
        dotTone: 'danger',
        primary: '—',
        meta: '相机统计暂不可用',
        to: props.links.cameraStatus || props.links.cameraManage,
      })
    } else {
      const obs = data.observation
      const scopeHint = data.scopedToUser ? '授权范围 · ' : ''
      result.push({
        key: 'camera',
        label: '最近巡检可访问',
        statusText:
          obs.failed > 0
            ? `未通过 ${obs.failed}`
            : !data.channelCount
              ? '暂无通道'
              : obs.neverChecked
                ? '尚未全部检查'
                : obs.unsupported
                  ? '含不支持的通道'
                  : obs.accessible === data.channelCount
                    ? '全部通过'
                    : '待确认',
        dotTone:
          obs.failed > 0
            ? 'warn'
            : obs.accessible === data.channelCount && obs.accessible > 0
              ? 'ok'
              : 'neutral',
        primary: String(obs.accessible),
        denom: `/ ${data.channelCount} 通道`,
        meta: `${scopeHint}设备 ${data.deviceCount} · 分组 ${data.groupCount} · 未检 ${obs.neverChecked}`,
        to: props.links.cameraStatus || props.links.cameraManage,
      })
    }
  }

  if (preview.authorized) {
    const data = preview.data
    if (!data) {
      result.push({
        key: 'preview',
        label: '实时预览会话',
        statusText: '暂不可用',
        dotTone: 'danger',
        primary: '—',
        meta: '预览容量暂不可用',
        to: props.links.previewCenter,
      })
    } else {
      const cap = data.capacity
      const ratio =
        cap.maxSessions > 0 ? Math.min(100, (cap.occupiedSessions / cap.maxSessions) * 100) : 0
      const transText =
        cap.transcodesAvailable && cap.occupiedTranscodes != null
          ? `转码 ${cap.occupiedTranscodes}/${cap.maxTranscodes}`
          : '转码未开启'
      result.push({
        key: 'preview',
        label: '实时预览会话',
        statusText: ratio >= 90 ? '接近上限' : cap.occupiedSessions > 0 ? '播放中' : '空闲',
        dotTone: ratio >= 90 ? 'danger' : ratio >= 70 ? 'warn' : 'ok',
        primary: String(cap.occupiedSessions),
        denom: `/ ${cap.maxSessions} 路`,
        progress: ratio,
        progressTone: ratio >= 90 ? 'danger' : ratio >= 70 ? 'warn' : 'normal',
        meta: `${transText} · 释放中 ${cap.closingSessions}`,
        to: props.links.previewCenter,
      })
    }
  }

  if (governance.data?.onlineUsers || operations.authorized) {
    const online = governance.data?.onlineUsers
    const ops = operations.data
    if (online) {
      const unavailable = online.status === 'UNAVAILABLE'
      const primaryCount = online.distinctUserCount ?? online.activeSessionCount
      const opsPart = ops
        ? `今日操作 ${ops.todayOperations.total} · 登录 ${ops.todayLogins}`
        : `活跃会话 ${online.activeSessionCount ?? '—'}`
      result.push({
        key: 'online',
        label: '在线用户与今日活跃',
        statusText: unavailable ? 'Redis 不可用' : online.truncated ? '已截断采样' : '会话统计',
        dotTone: unavailable ? 'warn' : 'ok',
        primary: unavailable || primaryCount == null ? '—' : String(primaryCount),
        denom: unavailable ? undefined : '在线人',
        meta: unavailable
          ? ops
            ? `今日操作 ${ops.todayOperations.total} · 登录 ${ops.todayLogins}`
            : '会话计数暂不可用'
          : `会话 ${online.activeSessionCount ?? 0} · ${opsPart}`,
        to: props.links.audit,
      })
    } else if (ops) {
      result.push({
        key: 'operations',
        label: '今日操作审计',
        statusText:
          ops.todayOperations.failure + ops.todayOperations.denied > 0 ? '含失败/拒绝' : '正常',
        dotTone: ops.todayOperations.failure + ops.todayOperations.denied > 0 ? 'warn' : 'ok',
        primary: String(ops.todayOperations.total),
        denom: '次',
        meta: `成功 ${ops.todayOperations.success} · 异常 ${ops.todayOperations.failure + ops.todayOperations.denied} · 登录 ${ops.todayLogins}`,
        to: props.links.audit,
      })
    }
  }

  if (preview.authorized && preview.data?.nodeDetailsAuthorized && preview.data.nodeSummary) {
    const ns = preview.data.nodeSummary
    result.push({
      key: 'nodes',
      label: 'ZLM / 预览节点',
      statusText: ns.abnormalCount > 0 ? `${ns.abnormalCount} 节点待核对` : '全部就绪',
      dotTone: ns.abnormalCount > 0 ? 'warn' : ns.total > 0 ? 'ok' : 'neutral',
      primary: String(ns.readyCount),
      denom: `/ ${ns.total} 节点`,
      meta: `本机 ${ns.localCount} · 受管 ${ns.managedCount} · 直连ZLM ${ns.zlmDirectCount}`,
      to: props.links.previewNodes,
    })
  }

  if (storage.authorized) {
    const data = storage.data
    if (!data) {
      result.push({
        key: 'storage',
        label: '图床存储实例',
        statusText: '暂不可用',
        dotTone: 'danger',
        primary: '—',
        meta: '图床汇总暂不可用',
        to: props.links.storage,
      })
    } else {
      const sizeText =
        data.totalLogicalBytes > 0
          ? formatBytes(data.totalLogicalBytes, { unit: 'GiB', empty: '0 GiB' })
          : '未扫描容量'
      result.push({
        key: 'storage',
        label: '图床存储实例',
        statusText:
          data.abnormalCount > 0
            ? `${data.abnormalCount} 实例异常`
            : data.instanceCount > 0
              ? `可写 ${data.writableCount}`
              : '未配置',
        dotTone: data.abnormalCount > 0 ? 'danger' : data.instanceCount > 0 ? 'ok' : 'neutral',
        primary: String(data.instanceCount),
        denom: `/ ${data.scopeCount} 范围`,
        meta: `可达 ${data.accessibleCount} · 未检 ${data.uncheckedCount} · ${sizeText}`,
        to: props.links.storage,
      })
    }
  }

  if (
    governance.authorized &&
    (governance.data?.users || governance.data?.departmentCount != null)
  ) {
    const u = governance.data.users
    const dept = governance.data.departmentCount
    if (u) {
      result.push({
        key: 'users',
        label: '平台用户与组织',
        statusText: u.locked > 0 ? `锁定 ${u.locked}` : `正常 ${u.enabled}`,
        dotTone: u.locked > 0 ? 'warn' : 'ok',
        primary: String(u.total),
        denom: '账号',
        meta: `待改密 ${u.pendingPassword} · 停用 ${u.disabled}${dept != null ? ` · 部门 ${dept}` : ''}`,
        to: props.links.users,
      })
    } else if (dept != null) {
      result.push({
        key: 'departments',
        label: '组织部门',
        statusText: '组织结构',
        dotTone: 'neutral',
        primary: String(dept),
        denom: '个',
        meta: '当前已维护部门总数',
        to: props.links.users,
      })
    }
  }

  if (governance.authorized && governance.data?.permissions) {
    const p = governance.data.permissions
    const parts: string[] = []
    if (p.enabledPageCount != null) parts.push(`启用页面 ${p.enabledPageCount}`)
    if (p.cameraScopeAccountCount != null) parts.push(`相机授权账户 ${p.cameraScopeAccountCount}`)
    const hasRoles = p.roleTotal != null && p.roleEnabled != null
    result.push({
      key: 'permissions',
      label: '角色与权限配置',
      statusText: hasRoles ? `启用 ${p.roleEnabled}` : '权限概览',
      dotTone: 'ok',
      primary: hasRoles
        ? String(p.roleTotal)
        : String(p.enabledPageCount ?? p.cameraScopeAccountCount ?? 0),
      denom: hasRoles ? '角色' : p.enabledPageCount != null ? '页面' : '账户',
      meta: parts.length ? parts.join(' · ') : '按页面菜单与相机范围控制',
      to: props.links.roles,
    })
  }

  return result
})
</script>

<template>
  <section v-if="cards.length" class="overview-kpi-grid" aria-label="关键运行指标">
    <component
      :is="card.to ? RouterLink : 'div'"
      v-for="card in cards"
      :key="card.key"
      :to="card.to || undefined"
      class="overview-kpi-card"
      :class="{ 'is-link': Boolean(card.to) }"
    >
      <div class="overview-kpi-head">
        <span class="overview-kpi-label">{{ card.label }}</span>
        <span class="overview-kpi-status">
          <span class="overview-dot" :class="`is-${card.dotTone}`" aria-hidden="true" />
          {{ card.statusText }}
        </span>
      </div>

      <div class="overview-kpi-value-row">
        <span class="overview-kpi-value">{{ card.primary }}</span>
        <span v-if="card.denom" class="overview-kpi-denom">{{ card.denom }}</span>
      </div>

      <div v-if="card.progress != null" class="overview-kpi-bar" aria-hidden="true">
        <div
          class="overview-kpi-bar-fill"
          :class="
            card.progressTone && card.progressTone !== 'normal' ? `is-${card.progressTone}` : ''
          "
          :style="{ width: `${card.progress}%` }"
        />
      </div>

      <div class="overview-kpi-foot">
        <span class="overview-kpi-meta" :title="card.meta">{{ card.meta }}</span>
        <span v-if="card.to" class="overview-kpi-arrow" aria-hidden="true">查看 →</span>
      </div>
    </component>
  </section>
</template>
