<script setup lang="ts">
import { ElAlert, ElButton, ElDialog, ElTable, ElTableColumn } from 'element-plus'
import type { PublishReview } from './taskEditorHelpers'

defineProps<{
  review: PublishReview | null
  busy: boolean
}>()

const emit = defineEmits<{
  close: []
  confirm: []
}>()
</script>

<template>
  <ElDialog
    :model-value="Boolean(review)"
    title="确认场景设置"
    width="min(720px, 95vw)"
    class="management-dialog"
    append-to-body
    @close="emit('close')"
  >
    <div v-if="review" class="publish-notice-body">
      <ElAlert
        v-if="review.trackingWarning"
        type="warning"
        show-icon
        :closable="false"
        :title="review.trackingWarning"
      />
      <ElAlert
        v-if="review.notices.length"
        type="info"
        show-icon
        :closable="false"
        title="以下场景的默认设置有变化。确认后，任务将使用新设置启动。"
      />
      <ElTable v-if="review.notices.length" :data="review.notices" border max-height="320">
        <ElTableColumn prop="target" label="场景 / 参数项" min-width="180" />
        <ElTableColumn prop="before" label="原设置" min-width="140" />
        <ElTableColumn label="新设置" min-width="140">
          <template #default="{ row }">
            <strong class="notice-after">{{ row.after }}</strong>
          </template>
        </ElTableColumn>
      </ElTable>
    </div>
    <template #footer>
      <ElButton @click="emit('close')">返回草稿</ElButton>
      <ElButton type="primary" :loading="busy" @click="emit('confirm')">确认并启动</ElButton>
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
