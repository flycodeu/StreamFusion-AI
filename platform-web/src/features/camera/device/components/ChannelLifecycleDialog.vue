<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import { getCamera, updateCamera } from '../api/api'
import type { Camera } from '../api/types'
import { previewCameraLifecycle } from '../../groups/api/api'
import type { Impact } from '../../groups/api/types'
import ImpactSummary from '../../groups/ImpactSummary.vue'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../../composables/usePageScope'

const props = defineProps<{ cameraId: string; action: 'enable' | 'disable' }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const captureScope = usePageScope()
const channel = ref<Camera | null>(null)
const saving = ref(false)
const error = ref<unknown>(null)
const impact = ref<Impact | null>(null)

onMounted(async () => {
  const active = captureScope()
  try {
    const result = await getCamera(props.cameraId)
    if (active()) channel.value = result
  } catch (cause) {
    if (active()) error.value = cause
  }
})

async function save() {
  if (saving.value || !channel.value) return
  const active = captureScope()
  const lifecycle = props.action === 'enable' ? 'ENABLED' : 'DISABLED'
  saving.value = true
  error.value = null
  try {
    if (!impact.value) {
      const result = await previewCameraLifecycle(props.cameraId, channel.value.version, lifecycle)
      if (active()) impact.value = result
      return
    }
    await updateCamera(props.cameraId, {
      version: channel.value.version,
      lifecycle,
      confirmation: impact.value.confirmation,
    })
    if (active()) emit('saved')
  } catch (cause) {
    if (active()) {
      error.value = cause
      impact.value = null
    }
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <ElDialog
    append-to-body
    class="management-dialog"
    align-center
    :model-value="true"
    :title="action === 'enable' ? '启用通道' : '停用通道'"
    width="600px"
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @update:model-value="emit('close')"
  >
    <RequestError :error="error" />
    <p v-if="channel" class="lifecycle-target">{{ channel.name }}</p>
    <ImpactSummary v-if="impact" :impact="impact" />
    <div class="lifecycle-actions">
      <ElButton v-if="impact" :disabled="saving" @click="impact = null">重新预览</ElButton>
      <ElButton :disabled="saving" @click="emit('close')">取消</ElButton>
      <ElButton type="primary" :loading="saving" :disabled="!channel" @click="save">
        {{ impact ? '确认并应用' : '查看影响' }}
      </ElButton>
    </div>
  </ElDialog>
</template>

<style scoped>
.lifecycle-target {
  margin: 0 0 16px;
  padding: 10px 14px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
}
.lifecycle-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 20px;
}
.lifecycle-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
