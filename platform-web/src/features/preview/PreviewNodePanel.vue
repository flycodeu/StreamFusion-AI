<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import { RouterLink } from 'vue-router'
import { getMediaRuntime } from '../../api/media-runtime/api'
import type { MediaRuntimeCandidate } from '../../api/media-runtime/types'
import {
  configurePreviewNode,
  createDirectZlmInstance,
  deleteDirectZlmInstance,
  getDirectZlmInstances,
  getOpsPreviewInstances,
  getOpsZlmInstances,
  importOpsPreviewInstance,
  importOpsZlmInstance,
  previewMaintenance,
  previewNodeAction,
  registerPreviewNode,
  rotateDirectZlmSecret,
  saveDirectZlmInstance,
  savePreviewNode,
  type DirectZlmInput,
  type DirectZlmInstance,
  type PreviewMaintenance,
  type PreviewNodeConnectionInput,
  type PreviewNodeStatus,
} from '../../api/preview-node/api'
import RequestError from '../../components/feedback/RequestError.vue'
import PageHeader from '../../components/ui/PageHeader.vue'
import { usePageScope } from '../../composables/usePageScope'
import { sessionState } from '../../session/state'
import DirectZlmSection from './DirectZlmSection.vue'
import { findPreviewPath } from './model'
import { defaultDirectBudget } from './nodePresentation'
import PreviewNodeCatalogPopovers from './PreviewNodeCatalogPopovers.vue'
import PreviewNodeDialogs, {
  type DirectCredentialDraft,
  type DirectEditingDraft,
} from './PreviewNodeDialogs.vue'
import PreviewNodeStatusCard from './PreviewNodeStatusCard.vue'
import PreviewOpsSync from './PreviewOpsSync.vue'
import { usePreviewNodeObservation } from './usePreviewNodeObservation'
import './preview-node.css'

const props = withDefaults(defineProps<{ management?: boolean }>(), { management: false })
const captureScope = usePageScope()
const maintaining = ref<PreviewNodeStatus | null>(null)
const {
  snapshot,
  busy,
  error,
  run,
  reset: resetObservation,
  liveZlmLoad,
} = usePreviewNodeObservation((value) => {
  if (maintaining.value)
    maintaining.value = value.nodes.find((n) => n.nodeId === maintaining.value?.nodeId) ?? null
})
const localZlm = ref<MediaRuntimeCandidate | null>(null)
const directForm = ref<DirectZlmInput | null>(null)
const directEditing = ref<DirectEditingDraft | null>(null)
const directCredential = ref<DirectCredentialDraft | null>(null)
const directRemoving = ref<DirectZlmInstance | null>(null)
const diagnostic = ref<PreviewNodeStatus | null>(null)
const editing = ref<PreviewNodeStatus | null>(null)
const connection = ref<PreviewNodeConnectionInput | null>(null)
const synchronizing = ref<PreviewNodeStatus | null>(null)
const maintenance = ref<PreviewMaintenance | null>(null)
const syncedNodeId = ref<string | null>(null)

const administrator = computed(() => !!sessionState.me?.isSuperAdmin)
const canManage = computed(() => props.management && administrator.value)
const previewPath = computed(() => findPreviewPath(sessionState.me?.routes ?? []))
const configuredConnections = computed(() =>
  (snapshot.value?.registrationOptions ?? []).map((item) => ({
    ...item,
    registered: snapshot.value?.nodes.find((node) => node.nodeId === item.nodeId),
  })),
)
const nodesById = computed(() => new Map(snapshot.value?.nodes.map((node) => [node.nodeId, node])))

function createCatalogResource<T>(fetcher: (signal: globalThis.AbortSignal) => Promise<T>) {
  const data = ref<T | null>(null)
  const loading = ref(false)
  const failure = ref<unknown>(null)
  let controller: globalThis.AbortController | undefined

  function reset() {
    controller?.abort()
    controller = undefined
    loading.value = false
    failure.value = null
    data.value = null
  }

  async function load(replacePending = false) {
    if (!canManage.value || (loading.value && !replacePending)) return
    const active = captureScope()
    controller?.abort()
    const next = new globalThis.AbortController()
    controller = next
    loading.value = true
    failure.value = null
    data.value = null
    try {
      const value = await fetcher(next.signal)
      if (active() && !next.signal.aborted && canManage.value) data.value = value
    } catch (cause) {
      if (active() && !next.signal.aborted && canManage.value) failure.value = cause
    } finally {
      if (controller === next) loading.value = false
    }
  }

  return { data, loading, failure, load, reset, abort: () => controller?.abort() }
}

const opsCatalog = createCatalogResource(getOpsPreviewInstances)
const opsZlmCatalog = createCatalogResource(getOpsZlmInstances)
const directCatalog = createCatalogResource(getDirectZlmInstances)
let runtimeController: globalThis.AbortController | undefined

function clearManagementState() {
  opsCatalog.reset()
  opsZlmCatalog.reset()
  directCatalog.reset()
  directForm.value = null
  directEditing.value = null
  directCredential.value = null
  directRemoving.value = null
  editing.value = null
  connection.value = null
  maintaining.value = null
  maintenance.value = null
  synchronizing.value = null
  syncedNodeId.value = null
}

onBeforeUnmount(() => {
  runtimeController?.abort()
  opsCatalog.abort()
  opsZlmCatalog.abort()
  directCatalog.abort()
})

onMounted(() => void loadLocalZlm())

watch(
  canManage,
  (enabled) => {
    if (enabled) loadManagementCatalogs()
    else clearManagementState()
  },
  { immediate: true },
)

watch(
  [() => sessionState.me?.user.id, () => sessionState.epoch],
  ([userId], [previousUserId]) => {
    runtimeController?.abort()
    runtimeController = undefined
    resetObservation()
    localZlm.value = null
    diagnostic.value = null
    clearManagementState()
    if (!userId || userId === previousUserId) return
    const active = captureScope()
    globalThis.queueMicrotask(() => {
      if (!active()) return
      void run()
      void loadLocalZlm()
      if (canManage.value) loadManagementCatalogs()
    })
  },
  { flush: 'sync' },
)

function loadManagementCatalogs() {
  void opsCatalog.load()
  void opsZlmCatalog.load()
  void directCatalog.load()
}

function openDirectForm() {
  directForm.value = {
    name: '',
    apiHost: '',
    apiPort: 80,
    mediaAddress: '',
    installPath: null,
    secret: '',
    priority: 100,
    budget: { ...defaultDirectBudget },
  }
}

function saveDirectForm(submitted: DirectZlmInput) {
  if (busy.value || !directForm.value) return
  const draft = directForm.value
  const input = {
    ...submitted,
    mediaAddress: submitted.mediaAddress || submitted.apiHost,
    installPath: submitted.installPath?.trim() || null,
    budget: { ...submitted.budget },
  }
  void run(
    () => createDirectZlmInstance(input),
    () => {
      if (directForm.value === draft) directForm.value = null
      void directCatalog.load(true)
    },
  )
}

function updateDirect(
  instance: DirectZlmInstance,
  changes: Partial<Pick<DirectZlmInstance, 'mode' | 'priority' | 'budget' | 'installPath'>>,
) {
  const draft = directEditing.value
  void run(
    () => saveDirectZlmInstance(instance, changes),
    () => {
      if (draft?.instance === instance && directEditing.value === draft) directEditing.value = null
      void directCatalog.load(true)
    },
  )
}

function saveDirectEditingDraft(submitted: DirectEditingDraft) {
  updateDirect(submitted.instance, {
    priority: submitted.priority,
    budget: submitted.budget,
    installPath: submitted.installPath.trim(),
  })
}

function saveDirectCredential(submitted: DirectCredentialDraft) {
  if (busy.value || !directCredential.value || !submitted.secret) return
  const draft = directCredential.value
  void run(
    () => rotateDirectZlmSecret(submitted.instance, submitted.secret),
    () => {
      if (directCredential.value === draft) directCredential.value = null
      void directCatalog.load(true)
    },
  )
}

function removeDirect() {
  if (!directRemoving.value) return
  const instance = directRemoving.value
  void run(
    () => deleteDirectZlmInstance(instance),
    () => {
      if (directRemoving.value === instance) directRemoving.value = null
      void directCatalog.load(true)
    },
  )
}

function importZlmFromOps(instanceId: string, releaseId: string) {
  void run(
    () => importOpsZlmInstance(instanceId, releaseId),
    () => {
      void directCatalog.load(true)
      void opsZlmCatalog.load(true)
    },
  )
}

function importFromOps(instanceId: string, releaseId: string) {
  void run(() => importOpsPreviewInstance(instanceId, releaseId))
}

async function loadLocalZlm() {
  const active = captureScope()
  const nextController = new globalThis.AbortController()
  runtimeController = nextController
  try {
    const runtime = await getMediaRuntime(nextController.signal)
    if (active() && !nextController.signal.aborted)
      localZlm.value =
        runtime.candidates.find((candidate) => candidate.id === runtime.selected.zlmId) ?? null
  } catch {
    // Node status remains available when local software inspection fails.
  }
}

function edit(node: PreviewNodeStatus) {
  editing.value = { ...node, budget: { ...node.budget } }
}

function openConnection(node?: PreviewNodeStatus) {
  connection.value = {
    nodeId: node?.nodeId ?? '',
    name: node?.name ?? '',
    controlUri: node?.controlUri ?? 'https://',
    certificateSha256: node?.certificateSha256 ?? '',
    mediaAddress: node?.mediaAddress ?? '',
    version: node?.version ?? null,
  }
}

function saveConnection(submitted: PreviewNodeConnectionInput) {
  if (!connection.value) return
  const draft = connection.value
  const value = { ...submitted }
  void run(
    () => configurePreviewNode(value),
    () => {
      if (connection.value === draft) connection.value = null
    },
  )
}

function mode(node: PreviewNodeStatus, value: string) {
  void run(() => savePreviewNode({ ...node, mode: value }))
}

function save(submitted: PreviewNodeStatus) {
  if (editing.value) {
    const marker = editing.value
    const value = { ...submitted, budget: { ...submitted.budget } }
    void run(
      () => savePreviewNode(value),
      () => {
        if (editing.value === marker) editing.value = null
      },
    )
  }
}

function openMaintenance(node: PreviewNodeStatus) {
  maintaining.value = node
  maintenance.value = null
  void maintain()
}

function syncFromMaintenance() {
  const node = maintaining.value
  if (!node || !node.opsSource || busy.value || node.mode !== 'DRAINING') return
  maintaining.value = null
  synchronizing.value = node
}

function syncDirectZlm(nodeId: string) {
  const node = nodesById.value.get(nodeId)
  if (node?.mode === 'DRAINING') synchronizing.value = node
}

function synchronizedOps() {
  syncedNodeId.value = synchronizing.value?.nodeId ?? null
  synchronizing.value = null
  void run()
  void directCatalog.load()
}

function maintain(action?: 'PREPARE' | 'RELEASE') {
  const node = maintaining.value
  if (!node) return
  const active = captureScope()
  void run(async () => {
    const value = await previewMaintenance(
      node,
      action,
      action === 'PREPARE'
        ? globalThis.crypto.randomUUID()
        : (maintenance.value?.permitId ?? undefined),
    )
    if (active() && maintaining.value?.nodeId === node.nodeId) maintenance.value = value
  })
}
</script>

<template>
  <section class="preview-node-panel" :aria-label="management ? '预览节点管理' : '预览节点总览'">
    <PageHeader
      title="预览节点"
      :count="`${snapshot?.nodes.length ?? '—'} 台已登记`"
      heading-tag="h2"
    >
      <template #actions>
        <ElButton v-if="!snapshot" :loading="busy" @click="run()">重新加载</ElButton>
        <ElButton v-else :loading="busy" @click="run(() => previewNodeAction('check'))"
          >检查节点</ElButton
        >
        <ElButton
          v-if="snapshot && canManage"
          :disabled="busy"
          @click="run(() => previewNodeAction('reconcile'))"
          >重新核对资源</ElButton
        >
        <ElButton v-if="snapshot && canManage" type="primary" popovertarget="preview-package-panel">
          接入节点包
        </ElButton>
        <RouterLink
          v-if="snapshot && !management && administrator"
          class="node-nav-link"
          to="/monitor/PreviewServiceNodes"
          >节点配置与接入</RouterLink
        >
        <RouterLink v-if="snapshot && management" class="node-nav-link" to="/monitor/Server"
          >主机与媒体状态</RouterLink
        >
        <RouterLink
          v-if="snapshot && !management && previewPath"
          class="node-nav-link"
          :to="previewPath"
          >前往预览</RouterLink
        >
      </template>
    </PageHeader>
    <RequestError
      :error="error"
      advice="核对节点原因和预算；连接异常时检查证书、凭据与节点日志，资源未确认关闭前保留占用。"
    />
    <div v-if="snapshot" class="node-content">
      <div class="node-list">
        <PreviewNodeStatusCard
          v-for="node in management
            ? snapshot.nodes.filter((item) => item.kind !== 'ZLM_DIRECT')
            : snapshot.nodes"
          :key="node.nodeId"
          :node="node"
          :local-zlm="localZlm"
          :zlm-load="liveZlmLoad(node)"
        >
          <p
            v-if="canManage && syncedNodeId === node.nodeId && node.mode !== 'LOCAL'"
            class="node-reason"
            role="status"
          >
            <template v-if="node.mode === 'DRAINING'">
              Ops 配置已同步。<template v-if="node.kind !== 'ZLM_DIRECT'"
                >在「维护许可」中核对并解除维护，再参与调度。</template
              ><template v-else>恢复参与调度后，打开一路相机确认首帧。</template>
            </template>
            <template v-else-if="node.mode === 'REMOTE'">
              已设置参与调度。<template v-if="previewPath">
                <RouterLink :to="previewPath">打开预览</RouterLink>，确认本节点承载的相机已出画。
              </template>
              <template v-else>请确认本节点承载的相机已出画。</template>
            </template>
          </p>
          <div class="node-actions node-footer">
            <ElButton text @click="diagnostic = node">诊断 JSON</ElButton>
            <template v-if="canManage">
              <ElButton text :disabled="busy" @click="edit(node)">预算与优先级</ElButton>
              <ElButton
                v-if="node.opsSource"
                :disabled="busy || node.mode !== 'DRAINING'"
                @click="synchronizing = node"
                >同步 Ops 配置</ElButton
              >
              <ElButton
                v-if="node.kind !== 'ZLM_DIRECT' && node.nodeId !== 'local'"
                :disabled="busy"
                @click="openMaintenance(node)"
                >维护许可</ElButton
              >
              <ElButton
                v-if="node.mode !== 'REMOTE'"
                class="node-mode-action"
                :disabled="busy"
                @click="mode(node, 'REMOTE')"
                >参与调度</ElButton
              >
              <ElButton
                v-else
                text
                class="node-mode-action drain-action"
                :disabled="busy"
                @click="mode(node, 'DRAINING')"
                >停止接新预览</ElButton
              >
            </template>
          </div>
          <details v-if="canManage && node.nodeId !== 'local'" class="node-advanced">
            <summary>高级连接配置</summary>
            <ElButton
              v-if="node.kind !== 'ZLM_DIRECT' && !node.opsSource"
              :disabled="busy || node.mode === 'REMOTE'"
              @click="openConnection(node)"
              >手工修改连接</ElButton
            >
            <ElButton
              v-if="!node.opsSource"
              :disabled="busy || node.mode !== 'DRAINING'"
              @click="synchronizing = node"
              >关联现有 Ops 实例</ElButton
            >
            <p v-else class="connection-empty">连接由 Ops 来源维护；修改配置请使用同步入口。</p>
          </details>
        </PreviewNodeStatusCard>
      </div>

      <DirectZlmSection
        v-if="canManage"
        :direct-instances="directCatalog.data.value"
        :direct-busy="directCatalog.loading.value"
        :direct-error="directCatalog.failure.value"
        :busy="busy"
        :nodes-by-id="nodesById"
        :synced-node-id="syncedNodeId"
        :preview-path="previewPath"
        :live-zlm-load="liveZlmLoad"
        @open-create="openDirectForm()"
        @refresh="directCatalog.load()"
        @change-mode="(item, nextMode) => updateDirect(item, { mode: nextMode })"
        @sync-ops="syncDirectZlm"
        @edit-budget="directEditing = $event"
        @rotate-secret="directCredential = $event"
        @remove="directRemoving = $event"
      />

      <PreviewNodeCatalogPopovers
        v-if="canManage"
        :snapshot="snapshot"
        :ops-instances="opsCatalog.data.value"
        :ops-busy="opsCatalog.loading.value"
        :ops-error="opsCatalog.failure.value"
        :ops-zlm-instances="opsZlmCatalog.data.value"
        :ops-zlm-busy="opsZlmCatalog.loading.value"
        :ops-zlm-error="opsZlmCatalog.failure.value"
        :direct-instances="directCatalog.data.value"
        :busy="busy"
        :configured-connections="configuredConnections"
        @refresh-ops-instances="opsCatalog.load()"
        @import-ops-instance="importFromOps"
        @register-node="(nodeId) => run(() => registerPreviewNode(nodeId))"
        @open-connection="openConnection()"
        @refresh-ops-zlm-instances="opsZlmCatalog.load()"
        @import-ops-zlm="importZlmFromOps"
      />
    </div>

    <PreviewOpsSync
      v-if="synchronizing && canManage"
      :key="synchronizing.nodeId"
      :node="synchronizing"
      @close="synchronizing = null"
      @applied="synchronizedOps"
    />

    <PreviewNodeDialogs
      :busy="busy"
      :error="error"
      :direct-form="directForm"
      :direct-editing="directEditing"
      :direct-credential="directCredential"
      :direct-removing="directRemoving"
      :connection="connection"
      :maintaining="maintaining"
      :maintenance="maintenance"
      :diagnostic="diagnostic"
      :editing="editing"
      @close-direct-form="directForm = null"
      @save-direct-form="saveDirectForm"
      @close-direct-editing="directEditing = null"
      @save-direct-editing="saveDirectEditingDraft"
      @close-direct-credential="directCredential = null"
      @save-direct-credential="saveDirectCredential"
      @close-direct-removing="directRemoving = null"
      @confirm-remove-direct="removeDirect"
      @close-connection="connection = null"
      @save-connection="saveConnection"
      @close-maintaining="maintaining = null"
      @sync-maintaining="syncFromMaintenance"
      @maintain="maintain"
      @close-diagnostic="diagnostic = null"
      @close-editing="editing = null"
      @save-editing="save"
    />
  </section>
</template>
