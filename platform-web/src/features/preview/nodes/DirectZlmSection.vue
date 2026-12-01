<script setup lang="ts">
import { computed } from 'vue'
import { ElButton, ElTag } from 'element-plus'
import { RouterLink } from 'vue-router'
import type { DirectZlmInstance, DirectZlmInstances, PreviewNodeStatus } from './api/api'
import RequestError from '../../../components/feedback/RequestError.vue'
import HelpTip from '../../../components/ui/HelpTip.vue'
import { ApiRequestError } from '../../../lib/http/error'
import { formatDateTime } from '../../../utils/dateTime'
import { labelOf } from '../../../utils/display'
import { previewReason } from '../../../lib/media/previewReason'
import { previewNodeLabels as names } from './nodePresentation'
import type { DirectCredentialDraft, DirectEditingDraft } from './PreviewNodeDialogs.vue'
import ZlmNetworkLoad from './ZlmNetworkLoad.vue'

const props = defineProps<{
  directInstances: DirectZlmInstances | null
  directBusy: boolean
  directError: unknown
  busy: boolean
  nodesById: ReadonlyMap<string, PreviewNodeStatus>
  syncedNodeId: string | null
  previewPath: string | null
  liveZlmLoad: (node?: PreviewNodeStatus) => PreviewNodeStatus['zlmLoad']
}>()

const emit = defineEmits<{
  openCreate: []
  refresh: []
  changeMode: [instance: DirectZlmInstance, mode: 'REMOTE' | 'DRAINING']
  syncOps: [nodeId: string]
  editBudget: [draft: DirectEditingDraft]
  rotateSecret: [draft: DirectCredentialDraft]
  remove: [instance: DirectZlmInstance]
}>()

const directAdvice = computed(() => {
  const failure = props.directError
  if (!(failure instanceof ApiRequestError)) return undefined
  if (failure.status === 403) return '请核对超级管理员权限及当前 Platform 服务版本。'
  if (failure.code === 'NODE_CREDENTIAL_DIRECTORY_MISSING')
    return '平台无法保存 ZLM 密钥，请检查服务账号的私有存储权限。'
  if (failure.code === 'ZLM_UNAVAILABLE')
    return '请检查 ZLM 地址、端口及 Platform 的实际出口 IP 是否被允许访问。'
  if (failure.code === 'ZLM_REQUEST_FAILED' || failure.code === 'ZLM_UNAUTHORIZED')
    return '请核对 ZLM secret 及 ZLM 的 API 访问策略。'
  if (failure.code === 'NODE_MEDIA_CONFIGURATION_INVALID')
    return '请核对 ZLM 的 rtc.externIP 与媒体地址一致、rtc.port 和 rtsp.port 可用、rtsp.directProxy=0、空闲保留至少 20 秒，并限制 API 调试和访问 IP 范围。'
  return undefined
})

function directIdle(instance: DirectZlmInstance) {
  return (
    instance.usage.sources === 0 && instance.usage.viewers === 0 && instance.usage.starting === 0
  )
}

function directZlmLoad(nodeId: string) {
  return props.liveZlmLoad(props.nodesById.get(nodeId))
}
</script>

<template>
  <section class="node-guide direct-guide" aria-label="直连 ZLM">
    <div class="connection-heading">
      <div class="connection-title-group">
        <h3>直连 ZLM</h3>
        <HelpTip
          content="手工接入与 Ops 引入互不依赖；接入后需手动参与调度。"
          label="直连 ZLM 说明"
        />
      </div>
      <div class="node-actions">
        <ElButton popovertarget="preview-ops-zlm-panel">从 Ops 引入 ZLM</ElButton>
        <ElButton
          :disabled="busy || directBusy || !directInstances?.registrationAvailable"
          type="primary"
          @click="emit('openCreate')"
          >+ 接入 ZLM</ElButton
        >
        <ElButton :loading="directBusy" @click="emit('refresh')">刷新</ElButton>
      </div>
    </div>
    <RequestError :error="directError" :advice="directAdvice" />
    <p v-if="directBusy && !directInstances" class="connection-empty">正在读取 ZLM 实例…</p>
    <p
      v-else-if="directInstances && !directInstances.registrationAvailable"
      class="connection-empty"
    >
      平台密钥存储不可用，请检查服务账号权限。
    </p>
    <div v-if="directInstances && !directInstances.items.length" class="direct-empty">
      <svg
        aria-hidden="true"
        viewBox="0 0 40 40"
        fill="none"
        stroke="currentColor"
        stroke-width="1.5"
      >
        <rect x="8" y="7" width="24" height="11" rx="3" />
        <rect x="8" y="22" width="24" height="11" rx="3" />
        <path d="M13 12.5h2m-2 15h2m5-15h7m-7 15h7" />
      </svg>
      <strong>尚未接入 ZLM 实例</strong><span>手工接入或从 Ops 引入后，即可在此管理</span>
    </div>
    <div v-if="directInstances?.items.length" class="connection-list">
      <article
        v-for="item in directInstances.items"
        :key="item.nodeId"
        class="connection-row direct-row"
      >
        <div class="connection-detail">
          <div class="connection-name">
            <strong>{{ item.name }}</strong>
            <ElTag effect="plain">{{ labelOf(names, item.mode) }}</ElTag>
          </div>
          <div class="connection-meta">
            <span>服务地址：{{ item.apiHost }}</span>
            <span>ZLM HTTP：{{ item.apiHost }}:{{ item.apiPort }}</span>
            <span>媒体地址：{{ item.mediaAddress }}</span>
            <span>安装位置：{{ item.installPath || '未登记' }}</span>
            <span>ZLM 版本：{{ item.zlmVersion || '未检测' }}</span>
            <span>节点检查：{{ labelOf(names, item.state) }}</span>
          </div>
          <div class="connection-meta">
            <span
              >RTC 端口：{{
                item.portsObservedAt && item.rtcPort != null ? item.rtcPort : '未核对'
              }}</span
            >
            <span
              >RTSP 端口：{{
                item.portsObservedAt && item.rtspPort != null ? item.rtspPort : '未核对'
              }}</span
            >
            <span
              >端口最近核对：{{
                item.portsObservedAt ? formatDateTime(item.portsObservedAt) : '未核对'
              }}</span
            >
          </div>
          <div class="connection-meta">
            <span>源流 {{ item.usage.sources }} / {{ item.budget.maxSources }}</span>
            <span>观看 {{ item.usage.viewers }} / {{ item.budget.maxViewers }}</span>
            <span>转码 {{ item.usage.transcodes }} / {{ item.budget.maxTranscodes }}</span>
          </div>
          <ZlmNetworkLoad :load="directZlmLoad(item.nodeId)" />
          <p v-if="item.reasonCode" class="node-reason">
            {{ previewReason(item.reasonCode) }} <code>{{ item.reasonCode }}</code>
          </p>
          <p
            v-if="syncedNodeId === item.nodeId && item.mode !== 'LOCAL'"
            class="node-reason"
            role="status"
          >
            <template v-if="item.mode === 'DRAINING'">
              Ops 配置已同步。恢复参与调度后，打开一路相机确认首帧。
            </template>
            <template v-else>
              已设置参与调度。<template v-if="previewPath">
                <RouterLink :to="previewPath">打开预览</RouterLink>，确认本节点承载的相机已出画。
              </template>
              <template v-else>请确认本节点承载的相机已出画。</template>
            </template>
          </p>
        </div>
        <div class="node-actions direct-actions">
          <ElButton
            v-if="item.mode !== 'REMOTE'"
            :disabled="busy || !directIdle(item)"
            @click="emit('changeMode', item, 'REMOTE')"
            >参与调度</ElButton
          >
          <ElButton v-else :disabled="busy" @click="emit('changeMode', item, 'DRAINING')"
            >停止接新预览</ElButton
          >
          <ElButton
            v-if="item.mode === 'DRAINING' && nodesById.has(item.nodeId)"
            :disabled="busy || !directIdle(item)"
            @click="emit('syncOps', item.nodeId)"
            >{{
              nodesById.get(item.nodeId)?.opsSource ? '核对 Ops 发布' : '关联 Ops 实例'
            }}</ElButton
          >
          <ElButton
            :disabled="busy || item.mode === 'REMOTE'"
            @click="
              emit('editBudget', {
                instance: item,
                priority: item.priority,
                budget: { ...item.budget },
                installPath: item.installPath || '',
              })
            "
            >预算</ElButton
          >
          <ElButton
            :disabled="
              busy ||
              !directInstances.registrationAvailable ||
              !!nodesById.get(item.nodeId)?.opsSource ||
              item.mode === 'REMOTE' ||
              !directIdle(item)
            "
            @click="emit('rotateSecret', { instance: item, secret: '' })"
            >密钥</ElButton
          >
          <ElButton
            type="danger"
            plain
            :disabled="busy || item.mode === 'REMOTE' || !directIdle(item)"
            @click="emit('remove', item)"
            >移除</ElButton
          >
        </div>
      </article>
    </div>
  </section>
</template>
