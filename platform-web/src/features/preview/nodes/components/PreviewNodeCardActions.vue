<!-- Footer actions, Ops sync status notice, and advanced connection links for a node card. -->
<script setup lang="ts">
import { ElButton } from 'element-plus'
import { RouterLink } from 'vue-router'
import type { PreviewNodeStatus } from '../api/api'

defineProps<{
  node: PreviewNodeStatus
  canManage: boolean
  busy: boolean
  syncedNodeId: string | null
  previewPath?: string | null
}>()

const emit = defineEmits<{
  diagnose: [node: PreviewNodeStatus]
  edit: [node: PreviewNodeStatus]
  syncOps: [node: PreviewNodeStatus]
  openMaintenance: [node: PreviewNodeStatus]
  changeMode: [node: PreviewNodeStatus, nextMode: 'REMOTE' | 'DRAINING']
  openConnection: [node: PreviewNodeStatus]
}>()
</script>

<template>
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
    <ElButton text @click="emit('diagnose', node)">诊断 JSON</ElButton>
    <template v-if="canManage">
      <ElButton text :disabled="busy" @click="emit('edit', node)">预算与优先级</ElButton>
      <ElButton
        v-if="node.opsSource"
        :disabled="busy || node.mode !== 'DRAINING'"
        @click="emit('syncOps', node)"
        >同步 Ops 配置</ElButton
      >
      <ElButton
        v-if="node.kind !== 'ZLM_DIRECT' && node.nodeId !== 'local'"
        :disabled="busy"
        @click="emit('openMaintenance', node)"
        >维护许可</ElButton
      >
      <ElButton
        v-if="node.mode !== 'REMOTE'"
        class="node-mode-action"
        :disabled="busy"
        @click="emit('changeMode', node, 'REMOTE')"
        >参与调度</ElButton
      >
      <ElButton
        v-else
        text
        class="node-mode-action drain-action"
        :disabled="busy"
        @click="emit('changeMode', node, 'DRAINING')"
        >停止接新预览</ElButton
      >
    </template>
  </div>
  <details v-if="canManage && node.nodeId !== 'local'" class="node-advanced">
    <summary>高级连接配置</summary>
    <ElButton
      v-if="node.kind !== 'ZLM_DIRECT' && !node.opsSource"
      :disabled="busy || node.mode === 'REMOTE'"
      @click="emit('openConnection', node)"
      >手工修改连接</ElButton
    >
    <ElButton
      v-if="!node.opsSource"
      :disabled="busy || node.mode !== 'DRAINING'"
      @click="emit('syncOps', node)"
      >关联现有 Ops 实例</ElButton
    >
    <p v-else class="connection-empty">连接由 Ops 来源维护；修改配置请使用同步入口。</p>
  </details>
</template>
