<script setup lang="ts">
import { ElAlert, ElButton, ElDescriptions, ElDescriptionsItem, ElDrawer, ElTag } from 'element-plus'
import { CopyDocument, VideoPlay } from '@element-plus/icons-vue'
import { copyValue } from '../resources/format'
import { failureAdvice, runStateLabel, runStateTone, type UnifiedRow } from './taskStates'

defineProps<{
  row: UnifiedRow | null
  canPreview: boolean
}>()

const emit = defineEmits<{
  close: []
  openPreview: [row: UnifiedRow]
}>()
</script>

<template>
  <ElDrawer
    :model-value="Boolean(row)"
    :title="`任务配置与运行状态 · ${row?.name ?? ''}`"
    size="min(660px, 94vw)"
    destroy-on-close
    @close="emit('close')"
  >
    <div v-if="row" class="spec-drawer">
      <ElAlert
        v-if="row.reasonCode"
        type="error"
        show-icon
        :closable="false"
        :title="`运行异常（${row.reasonCode}）`"
        :description="`${row.message ? `${row.message}。` : ''}${failureAdvice(row.reasonCode)}`"
      />
      <ElDescriptions :column="2" border size="small">
        <ElDescriptionsItem label="来源">
          {{ row.origin === 'LOCAL' ? '节点本地任务' : '平台下发任务' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="任务版本">
          <span class="sf-mono">{{ row.taskId }} · v{{ row.version }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="视频源" :span="2">
          <span class="sf-mono">{{ row.sourceDisplay }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="期望状态">{{ row.desiredState }}</ElDescriptionsItem>
        <ElDescriptionsItem label="运行状态">
          <ElTag size="small" :type="runStateTone(row.actualState)" effect="plain">
            {{ runStateLabel(row.actualState, row.phase) }}
          </ElTag>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="运行阶段 / PID">
          <span class="sf-mono">
            {{ row.phase || '—' }}
            <template v-if="row.workerPid"> · PID {{ row.workerPid }}</template>
          </span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="运行 ID">
          <span class="sf-mono">{{ row.runId || '—' }}</span>
        </ElDescriptionsItem>
      </ElDescriptions>
      <div class="spec-meta">
        <span>配置摘要：<strong class="sf-mono">{{ row.digestShort }}</strong></span>
        <div style="display: flex; gap: 8px; align-items: center;">
          <ElButton
            v-if="canPreview"
            size="small"
            type="primary"
            :icon="VideoPlay"
            @click="emit('openPreview', row)"
          >
            实时预览
          </ElButton>
          <ElButton
            size="small"
            :icon="CopyDocument"
            @click="copyValue(row.specJson, '已复制脱敏配置')"
          >
            复制 JSON
          </ElButton>
        </div>
      </div>
      <pre class="sf-code-pre">{{ row.specJson }}</pre>
    </div>
  </ElDrawer>
</template>

<style scoped>
.spec-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.spec-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
}
</style>
