<script setup lang="ts">
import { ElAlert, ElButton, ElDialog, ElTable, ElTableColumn } from 'element-plus'
import type { DefaultChangeNotice } from './taskEditorHelpers'

defineProps<{
  notices: DefaultChangeNotice[] | null
  busy: boolean
}>()

const emit = defineEmits<{
  close: []
  confirm: []
}>()
</script>

<template>
  <ElDialog
    :model-value="Boolean(notices)"
    title="确认场景默认参数变化"
    width="min(720px, 95vw)"
    class="management-dialog"
    append-to-body
    @close="emit('close')"
  >
    <div v-if="notices" class="publish-notice-body">
      <ElAlert
        type="info"
        show-icon
        :closable="false"
        title="以下未单独覆盖的默认参数当前生效值与编辑时或上一版本不同，确认按当前最新值发布启动？"
      />
      <ElTable :data="notices" border max-height="320">
        <ElTableColumn prop="target" label="场景 / 参数项" min-width="180" />
        <ElTableColumn prop="before" label="原值 / 编辑时" min-width="140" />
        <ElTableColumn label="当前生效值" min-width="140">
          <template #default="{ row }">
            <strong class="notice-after">{{ row.after }}</strong>
          </template>
        </ElTableColumn>
      </ElTable>
    </div>
    <template #footer>
      <ElButton @click="emit('close')">返回草稿</ElButton>
      <ElButton type="primary" :loading="busy" @click="emit('confirm')">按当前值发布</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.publish-notice-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.notice-after {
  color: var(--sf-primary-active);
}
</style>
