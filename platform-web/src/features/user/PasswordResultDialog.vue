<script setup lang="ts">
import { ElButton, ElDialog, ElMessage, ElTable, ElTableColumn, ElTag } from 'element-plus'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'

export interface PasswordResultItem {
  id: string
  username: string
  success: boolean
  temporaryPassword: string | null
  error: unknown
}

const open = defineModel<boolean>({ required: true })

defineProps<{
  title: string
  results: PasswordResultItem[]
}>()

const emit = defineEmits<{
  closed: []
}>()

const captureScope = usePageScope()

async function copyPassword(password: string | null): Promise<void> {
  if (!password) return
  const inScope = captureScope()
  try {
    await globalThis.navigator.clipboard.writeText(password)
    if (inScope()) ElMessage.success('已复制初始密码')
  } catch {
    if (inScope()) ElMessage.warning('复制失败，请选中密码手动复制')
  }
}
</script>

<template>
  <ElDialog
    v-model="open"
    :title="title"
    width="760px"
    class="management-dialog"
    align-center
    destroy-on-close
    @closed="emit('closed')"
  >
    <ElTable :data="results" row-key="id" border :max-height="380">
      <ElTableColumn prop="username" label="账号" min-width="140" />
      <ElTableColumn label="结果" width="90">
        <template #default="{ row }"
          ><ElTag :type="row.success ? 'success' : 'danger'" effect="plain">{{
            row.success ? '成功' : '失败'
          }}</ElTag></template
        >
      </ElTableColumn>
      <ElTableColumn label="初始密码" min-width="220">
        <template #default="{ row }"
          ><div v-if="row.success" class="password-cell">
            <code class="temporary-password">{{ row.temporaryPassword }}</code>
            <ElButton
              link
              type="primary"
              :disabled="!row.temporaryPassword"
              :aria-label="`复制 ${row.username} 的初始密码`"
              @click="copyPassword(row.temporaryPassword)"
              >复制</ElButton
            >
          </div>
          <span v-else>—</span></template
        >
      </ElTableColumn>
      <ElTableColumn label="错误信息" min-width="200">
        <template #default="{ row }"
          ><RequestError v-if="!row.success" :error="row.error" /><span v-else>—</span></template
        >
      </ElTableColumn>
    </ElTable>
    <template #footer><ElButton type="primary" @click="open = false">关闭</ElButton></template>
  </ElDialog>
</template>

<style scoped>
.temporary-password {
  user-select: all;
  overflow-wrap: anywhere;
  padding: 2px 8px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-muted);
  color: var(--sf-text-primary);
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-sub);
}
.password-cell {
  display: flex;
  align-items: center;
  gap: 12px;
}
.password-cell code {
  min-width: 0;
}
</style>
