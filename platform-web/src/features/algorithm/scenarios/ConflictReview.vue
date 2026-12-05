<script setup lang="ts">
import { ElAlert, ElButton, ElDialog, ElTable, ElTableColumn } from 'element-plus'
import type { Difference } from './compare'

defineProps<{ rows: Difference[]; version: string }>()
const emit = defineEmits<{ cancel: []; apply: [keepLocal: boolean] }>()
</script>

<template>
  <ElDialog
    :model-value="true"
    title="比较最新版本"
    width="min(760px, 96vw)"
    class="management-dialog"
    append-to-body
    @close="emit('cancel')"
  >
    <div class="conflict-body">
      <ElAlert
        type="warning"
        show-icon
        :closable="false"
        :title="`服务器当前版本为 v${version}，请核对以下字段差异后决定保留本地输入或覆盖为服务器最新内容。选用本地输入后仍需手动保存。`"
      />

      <ElTable v-if="rows.length" :data="rows" border class="conflict-table">
        <ElTableColumn prop="label" label="变更字段" width="160" />
        <ElTableColumn label="本地输入" min-width="220">
          <template #default="{ row }">
            <div class="diff-cell diff-cell--local">{{ row.local }}</div>
          </template>
        </ElTableColumn>
        <ElTableColumn :label="`服务器最新 (v${version})`" min-width="220">
          <template #default="{ row }">
            <div class="diff-cell diff-cell--remote">{{ row.remote }}</div>
          </template>
        </ElTableColumn>
      </ElTable>

      <p v-else class="conflict-same">两边的编辑内容相同，可直接保留本地输入并重新保存。</p>
    </div>

    <template #footer>
      <div class="actions">
        <ElButton @click="emit('cancel')">取消</ElButton>
        <ElButton @click="emit('apply', false)">使用服务器内容</ElButton>
        <ElButton type="primary" @click="emit('apply', true)">保留本地输入</ElButton>
      </div>
    </template>
  </ElDialog>
</template>

<style scoped>
.conflict-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.conflict-table {
  max-height: 48vh;
}

.diff-cell {
  padding: 4px 8px;
  border-radius: var(--sf-radius-sm);
  font-size: var(--sf-fs-sub);
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.diff-cell--local {
  background: var(--sf-primary-soft);
  color: var(--sf-primary-active);
}

.diff-cell--remote {
  background: var(--sf-warning-soft);
  color: #92400e;
}

.conflict-same {
  margin: 0;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.actions :deep(.el-button) {
  margin: 0;
}
</style>
