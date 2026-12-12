<!-- Main container for preview cluster status, direct ZLM management, and maintenance. -->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton } from 'element-plus'
import { RouterLink } from 'vue-router'
import {
  configurePreviewNode,
  createDirectZlmInstance,
  deleteDirectZlmInstance,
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
} from './api/api'
import RequestError from '../../../components/feedback/RequestError.vue'
import { ApiRequestError } from '../../../lib/http/error'
import { previewReason } from '../../../lib/media/previewReason'
import PageHeader from '../../../components/ui/PageHeader.vue'
import { usePageScope } from '../../../composables/usePageScope'
import { sessionState } from '../../../session/state'
import DirectZlmSection from './DirectZlmSection.vue'
import { findPreviewPath } from '../../../router/menuPath'
import { defaultDirectBudget } from './nodePresentation'
import PreviewNodeCatalogPopovers from './PreviewNodeCatalogPopovers.vue'
import PreviewNodeCardActions from './components/PreviewNodeCardActions.vue'
import PreviewNodeDialogs, {
  type DirectCredentialDraft,
  type DirectEditingDraft,
} from './PreviewNodeDialogs.vue'
import PreviewNodeStatusCard from './PreviewNodeStatusCard.vue'
import PreviewOpsSync from './PreviewOpsSync.vue'
import { usePreviewNodeCatalogs } from './model/usePreviewNodeCatalogs'
import { usePreviewNodeObservation } from './usePreviewNodeObservation'
import './styles/node-cards.css'
import './styles/node-dialogs.css'

const props = withDefaults(defineProps<{ management?: boolean }>(), { management: false })
const captureScope = usePageScope()
const maintaining = ref<PreviewNodeStatus | null>(null)
const {
  snapshot,
  busy,
  error,
  failedStep,
  run,
  reset: resetObservation,
  liveZlmLoad,
} = usePreviewNodeObservation((value) => {
  if (maintaining.value)
    maintaining.value = value.nodes.find((n) => n.nodeId === maintaining.value?.nodeId) ?? null
})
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
const nodeAdvice = computed(() => {
  if (failedStep.value === 'reload') return '操作已完成，暂时无法更新节点状态。请刷新查看最新结果。'
  if (failedStep.value === 'load') return '暂时无法读取预览节点状态，请稍后刷新。'
  const failure = error.value
  if (!(failure instanceof ApiRequestError)) return '暂时无法确认操作结果，请先刷新节点状态。'
  if (failure.code === 'ZLM_UNAVAILABLE') return '无法连接媒体服务，请检查 ZLM 地址、端口和网络。'
  if (/^(NODE_|OPS_|MAINTENANCE_|ZLM_)/.test(failure.code))
    return previewReason(failure.code, '暂时无法完成节点操作，请查看排查信息。')
  if (failure.code === 'NETWORK_ERROR' || failure.code === 'REQUEST_TIMEOUT')
    return '暂时无法确认操作结果，请先刷新节点状态。'
  return undefined
})
const previewPath = computed(() => findPreviewPath(sessionState.me?.routes ?? []))
const configuredConnections = computed(() =>
  (snapshot.value?.registrationOptions ?? []).map((item) => ({
    ...item,
    registered: snapshot.value?.nodes.find((node) => node.nodeId === item.nodeId),
  })),
)
const nodesById = computed(() => new Map(snapshot.value?.nodes.map((node) => [node.nodeId, node])))

const {
  localZlm,
  opsCatalog,
  opsZlmCatalog,
  directCatalog,
  loadLocalZlm,
  loadManagementCatalogs,
  resetCatalogs,
  abortRuntime,
} = usePreviewNodeCatalogs(canManage, captureScope)

function clearManagementState() {
  resetCatalogs()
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

watch(canManage, (enabled) => {
  if (!enabled) clearManagementState()
})

watch(
  [() => sessionState.me?.user.id, () => sessionState.epoch],
  ([userId], [previousUserId]) => {
    abortRuntime()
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
    <RequestError :error="error" action="更新预览节点状态" :advice="nodeAdvice" />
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
          <PreviewNodeCardActions
            :node="node"
            :can-manage="canManage"
            :busy="busy"
            :synced-node-id="syncedNodeId"
            :preview-path="previewPath"
            @diagnose="diagnostic = $event"
            @edit="edit"
            @sync-ops="synchronizing = $event"
            @open-maintenance="openMaintenance"
            @change-mode="mode"
            @open-connection="openConnection"
          />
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
