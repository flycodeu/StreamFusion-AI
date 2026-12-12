<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElDialog, ElMessage } from 'element-plus'
import AccessMethodPicker from './AccessMethodPicker.vue'
import CreateDialog from './CreateDialog.vue'
import ScanPanel from '../scan/ScanPanel.vue'
import type { AccessEntry } from './useAccessWizard'

import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'

const { blocked, dismiss } = useCameraDialogDismiss()
const props = defineProps<{
  initialMethod: AccessEntry
  initialGroupId: string | null
  storageReady: boolean
  canPreview: boolean
}>()
const emit = defineEmits<{
  changed: []
  close: []
  saved: [channelIds: string[]]
  detail: [deviceId: string, channelId: string]
  preview: [channelId: string]
}>()
const draftNumber = ref(0)
const nextGroup = ref(props.initialGroupId)
const keepAdding = ref(false)
async function nextDevice(group: string | null) {
  nextGroup.value = group
  keepAdding.value = true
  draftNumber.value++
  emit('changed')
  ElMessage.success('已保存，可以录入下一台。')
  await nextTick()
  form.value?.focusAddress?.()
}
const method = ref(props.initialMethod)
watch(
  () => props.initialMethod,
  (next) => {
    if (next === method.value) return
    keepAdding.value = false
    method.value = next
  },
)
const form = ref<{
  showMethods: boolean
  methodsLocked: boolean
  wide?: boolean
  focusAddress?: () => void
} | null>(null)
function choose(entry: AccessEntry) {
  if (!form.value?.showMethods || form.value.methodsLocked || entry === method.value) return
  keepAdding.value = false
  method.value = entry
}
const dialogWidth = computed(() => {
  if (!form.value?.wide) return 'min(920px, calc(100vw - 32px))'
  return method.value === 'platform'
    ? 'min(1120px, calc(100vw - 32px))'
    : 'min(1040px, calc(100vw - 32px))'
})
</script>

<template>
  <ElDialog
    :model-value="true"
    title="添加相机"
    class="management-dialog camera-add-dialog"
    :class="{ 'is-tabbed': !!form?.showMethods }"
    :width="dialogWidth"
    align-center
    append-to-body
    destroy-on-close
    :close-on-click-modal="!blocked"
    :close-on-press-escape="!blocked"
    :show-close="!blocked"
    :before-close="() => dismiss(() => emit('close'))"
    @update:model-value="
      (visible: boolean) => {
        if (!visible) dismiss(() => emit('close'))
      }
    "
  >
    <AccessMethodPicker
      v-if="form?.showMethods"
      :active="method"
      :disabled="form.methodsLocked"
      @choose="choose"
    />
    <ScanPanel
      v-if="method === 'scan'"
      ref="form"
      :initial-group-id="nextGroup"
      :storage-ready="storageReady"
      :can-preview="canPreview"
      @close="emit('close')"
      @changed="emit('changed')"
      @saved="emit('saved', $event)"
      @detail="(id, ch) => emit('detail', id, ch)"
      @preview="emit('preview', $event)"
    />
    <CreateDialog
      v-else
      :key="method + draftNumber"
      ref="form"
      embedded
      adding
      :initial-continue="keepAdding"
      :storage-ready="storageReady"
      :mode="method"
      :initial-group-id="nextGroup"
      :can-preview="canPreview"
      @close="emit('close')"
      @next="nextDevice"
      @saved="emit('saved', $event)"
      @detail="(id, ch) => emit('detail', id, ch)"
      @preview="emit('preview', $event)"
    />
  </ElDialog>
</template>

<style>
.el-dialog.management-dialog.camera-add-dialog {
  --camera-label-width: 88px;
  min-height: min(540px, calc(100dvh - 48px));
  max-height: calc(100dvh - 32px);
  transition: width 180ms ease;
}
.el-dialog.management-dialog.camera-add-dialog.is-tabbed > .el-dialog__header {
  border-bottom: 0;
  padding-bottom: 8px;
}
.camera-add-dialog .el-form-item__content {
  min-width: 0;
}
.camera-add-dialog .el-form-item__label {
  white-space: nowrap;
}
.camera-add-dialog .access-picker {
  flex-shrink: 0;
}
.camera-add-dialog .camera-inline-body {
  display: flex;
  flex-direction: column;
  padding: 28px 36px;
}
.camera-add-dialog .camera-inline-body:has(> .device-add-form),
.camera-add-dialog .camera-inline-body:has(> .camera-inline-panel) {
  display: flex;
  flex-direction: column;
  padding: 0;
  overflow: hidden;
}
.camera-add-dialog .camera-inline-actions {
  margin-top: 0;
  padding: 14px 28px;
  background: var(--sf-surface);
  border-top: 1px solid var(--sf-border);
}
@media (max-width: 680px) {
  .el-dialog.management-dialog.camera-add-dialog {
    min-height: auto;
  }
  .camera-add-dialog .camera-inline-body {
    padding: 16px;
  }
  .camera-add-dialog .camera-inline-actions {
    padding: 12px 16px;
  }
}
@media (max-width: 640px) {
  .el-dialog.management-dialog.camera-add-dialog {
    --camera-label-width: 82px;
    max-height: calc(100dvh - 16px);
  }
}
.camera-add-dialog > .el-dialog__body {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  padding: 0;
  overflow: hidden;
}
</style>
