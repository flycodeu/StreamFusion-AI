<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
} from 'element-plus'
import { createCameraDevice, type DeviceCreate } from '../../api/camera/api'
import { usePageScope } from '../../composables/usePageScope'
import RequestError from '../../components/feedback/RequestError.vue'
import GroupSelect from '../camera-groups/GroupSelect.vue'
import DeviceConnectionFields from './DeviceConnectionFields.vue'
import DeviceMoveDialog from './DeviceMoveDialog.vue'
import { formError, isRequestRejected, useCreateRequest } from './form'
import { manualCameraError, manualDeviceInput, newManualCamera } from './manual'
import { useDeviceAdapters } from '../camera-access/useDeviceAdapters'

const props = withDefaults(
  defineProps<{ storageReady?: boolean; initialGroupId?: string | null }>(),
  { storageReady: true },
)
const adapters = useDeviceAdapters()
const emit = defineEmits<{ close: []; saved: [cameraIds: string[]]; rtsp: [] }>()
const captureScope = usePageScope(),
  form = ref(newManualCamera()),
  groupId = ref<string | null>(props.initialGroupId ?? null)
const error = ref<unknown>(null),
  saving = ref(false),
  deviceId = ref<string | null>(null),
  cameraId = ref<string | null>(null),
  placing = ref(false),
  assigned = ref(false)
const creation = useCreateRequest<Omit<DeviceCreate, 'clientRequestId'>>()
const frozen = computed(() => !!creation.pending.value)
const emptyDevice = ref(false)
const deviceType = ref<NonNullable<DeviceCreate['deviceType']>>('UNKNOWN')
async function save() {
  if (saving.value || deviceId.value) return
  error.value = null
  const message = frozen.value
    ? ''
    : emptyDevice.value
      ? form.value.name.trim()
        ? ''
        : '请填写相机名称。'
      : manualCameraError(form.value)
  if (message) {
    error.value = formError(message)
    return
  }
  if (!frozen.value && !props.storageReady) {
    error.value = formError('部署密钥尚未配置，请联系系统管理员。')
    return
  }
  const active = captureScope()
  saving.value = true
  try {
    const command = emptyDevice.value
      ? {
          localName: form.value.name.trim(),
          remark: form.value.remark.trim() || null,
          deviceType: deviceType.value,
        }
      : manualDeviceInput(form.value)
    const result = await createCameraDevice(creation.capture(command))
    if (!active()) return
    if (!emptyDevice.value && !result.channelId) throw new Error('设备建档回执缺少首路通道编号')
    deviceId.value = result.deviceId
    cameraId.value = result.channelId
    creation.reset()
    form.value.username = ''
    form.value.password = ''
    placing.value = !!groupId.value
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (isRequestRejected(cause)) creation.reset()
    }
  } finally {
    if (active()) saving.value = false
  }
}
function close() {
  if (deviceId.value) emit('saved', cameraId.value ? [cameraId.value] : [])
  else emit('close')
}
function placed() {
  placing.value = false
  assigned.value = true
}
onBeforeUnmount(() => {
  creation.reset()
  form.value.username = ''
  form.value.password = ''
})
</script>
<template>
  <DeviceMoveDialog
    v-if="deviceId && placing"
    :device-id="deviceId"
    :name="form.name.trim()"
    :initial-group-id="groupId ?? undefined"
    @close="placing = false"
    @saved="placed"
  />
  <ElDialog
    v-else
    class="management-dialog"
    align-center
    :model-value="true"
    title="手动添加相机"
    width="min(680px, calc(100vw - 32px))"
    :close-on-click-modal="false"
    :show-close="!saving && !placing"
    :close-on-press-escape="!saving && !placing"
    @update:model-value="close"
  >
    <template>
      <RequestError :error="error" />
      <template v-if="deviceId">
        <ElAlert
          type="success"
          :closable="false"
          :title="assigned ? '已保存并归档' : '已保存为待归档'"
        />
      </template>
      <template v-else>
        <ElAlert v-if="frozen" type="warning" :closable="false" title="保存结果未确认，请重试。" />
        <ElForm label-position="top" :disabled="saving || frozen" @submit.prevent="save">
          <ElFormItem label="相机名称" required
            ><ElInput v-model="form.name" maxlength="128" placeholder="例如：高炉东侧"
          /></ElFormItem>
          <ElFormItem
            ><ElCheckbox v-model="emptyDevice">先登记设备，稍后添加通道</ElCheckbox></ElFormItem
          >
          <ElFormItem v-if="emptyDevice" label="设备类型">
            <ElSelect v-model="deviceType">
              <ElOption label="未知" value="UNKNOWN" />
              <ElOption label="IPC" value="IPC" />
              <ElOption label="NVR" value="NVR" />
              <ElOption label="DVR" value="DVR" />
              <ElOption label="编码器" value="ENCODER" />
            </ElSelect>
          </ElFormItem>
          <DeviceConnectionFields v-if="!emptyDevice" v-model="form" :adapters="adapters" />
          <ElFormItem v-if="!emptyDevice" label="视频分组"
            ><GroupSelect v-model="groupId" clearable
          /></ElFormItem>
          <ElFormItem label="备注"
            ><ElInput v-model="form.remark" type="textarea" maxlength="500"
          /></ElFormItem>
        </ElForm>
        <ElButton link type="primary" :disabled="saving || frozen" @click="emit('rtsp')"
          >已有完整视频流地址？按地址登记</ElButton
        >
      </template>
    </template>
    <template v-if="!placing" #footer>
      <ElButton :disabled="saving || placing" @click="close">{{
        deviceId ? '完成' : '关闭'
      }}</ElButton>
      <ElButton v-if="deviceId && !assigned" type="primary" @click="placing = true"
        >选择分组并归档</ElButton
      >
      <ElButton v-else-if="!deviceId" type="primary" :loading="saving" @click="save">{{
        frozen ? '重试原保存' : '保存相机档案'
      }}</ElButton>
    </template>
  </ElDialog>
</template>
