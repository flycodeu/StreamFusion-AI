<!-- Modal dialog for managing preview node maintenance permits and Ops sync transitions. -->
<script setup lang="ts">
import { ElButton, ElDialog } from 'element-plus'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { formatDateTime } from '../../../../utils/dateTime'
import { labelOf } from '../../../../utils/display'
import type { PreviewMaintenance, PreviewNodeStatus } from '../api/api'
import {
  previewMaintenanceLabels as maintenanceNames,
  previewNodeLabels as names,
} from '../nodePresentation'

defineProps<{
  busy: boolean
  error: unknown
  maintaining: PreviewNodeStatus | null
  maintenance: PreviewMaintenance | null
}>()

const emit = defineEmits<{
  close: []
  syncMaintaining: []
  maintain: [action?: 'PREPARE' | 'RELEASE']
}>()
</script>

<template>
  <ElDialog
    :model-value="!!maintaining"
    class="management-dialog"
    title="预览节点维护"
    width="min(680px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('close')"
  >
    <div v-if="maintaining" class="maintenance-body">
      <p class="maintenance-target">
        <strong>{{ maintaining.name }}</strong> · {{ labelOf(names, maintaining.mode) }}
      </p>
      <ol>
        <li>停止接新预览，等待已有观看关闭及资源释放。</li>
        <li>获取维护许可，在 Ops 对应预览实例的升级或回退计划中填写许可编号。</li>
        <li>
          Ops 作业确认完成后核对发布版本，<template v-if="maintaining.opsSource"
            >同步 Ops 配置，</template
          >再解除维护并参与调度。最后打开一路相机确认首帧。
        </li>
      </ol>
      <p v-if="maintaining.opsSource">
        对应 Ops 实例：<code>{{ maintaining.opsSource.instanceId }}</code>
      </p>
      <RequestError
        :error="error"
        advice="未决 Ops 作业须先核对或恢复。许可过期不会自动解除维护。"
      />
      <p v-if="maintenance" class="maintenance-state">
        维护状态：<strong>{{ labelOf(maintenanceNames, maintenance.state) }}</strong>
      </p>
      <template v-if="maintenance?.permitId">
        <label
          >维护许可编号<input :value="maintenance.permitId" readonly aria-label="维护许可编号"
        /></label>
        <p>领取期限：{{ formatDateTime(new Date(maintenance.expiresAt).toISOString()) }}</p>
        <p v-if="maintenance.jobId">
          Ops 作业：<code>{{ maintenance.jobId }}</code>
        </p>
      </template>
      <div class="node-actions maintenance-actions">
        <ElButton :disabled="busy" @click="emit('maintain')">刷新维护状态</ElButton>
        <ElButton
          v-if="maintaining.opsSource && maintenance?.state === 'COMPLETE'"
          :disabled="busy"
          @click="emit('syncMaintaining')"
          >核对 Ops 发布</ElButton
        >
        <ElButton
          type="primary"
          plain
          :disabled="busy || maintaining.mode !== 'DRAINING' || maintenance?.state === 'CLAIMED'"
          @click="emit('maintain', 'PREPARE')"
          >获取维护许可</ElButton
        >
        <ElButton
          type="primary"
          :disabled="
            busy ||
            maintaining.mode !== 'DRAINING' ||
            !maintenance?.permitId ||
            maintenance.state === 'CLAIMED'
          "
          @click="emit('maintain', 'RELEASE')"
          >解除维护</ElButton
        >
      </div>
    </div>
  </ElDialog>
</template>
