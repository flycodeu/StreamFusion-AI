<script setup lang="ts">
import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'
import CameraDialogFrame from '../../components/CameraDialogFrame.vue'
import { computed, onBeforeUnmount, ref } from 'vue'
import {
  ElButton,
  ElCheckbox,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
} from 'element-plus'
import { createCameraDevice, type DeviceCreate } from '../../device/api/api'
import type { ScanHost, AccessAdapter } from '../api/types'
import { usePageScope } from '../../../../composables/usePageScope'
import RequestError from '../../../../components/feedback/RequestError.vue'
import GroupSelect from '../../groups/GroupSelect.vue'
import DeviceConnectionFields from '../../device/components/DeviceConnectionFields.vue'
import DeviceMoveDialog from '../../device/components/DeviceMoveDialog.vue'
import { newManualCamera, manualCameraError, manualDeviceInput } from '../../device/manual'
import { formError, isRequestRejected } from '../../model/forms'
interface ScanRow {
  candidateId: string
  host: string
  openPorts: number[]
  port: number
  name: string
  selected: boolean
  cameraId: string | null
  deviceId: string | null
  assigned: boolean
  pending: DeviceCreate | null
  error: unknown
}
const emit = defineEmits<{ close: []; saved: [cameraIds: string[]] }>()

const props = defineProps<{
  hosts: (ScanHost & { port: number })[]
  storageReady: boolean
  initialGroupId?: string | null
  adapters: AccessAdapter[]
}>()
const captureScope = usePageScope()
const form = ref(newManualCamera())
const rows = ref<ScanRow[]>(
  props.hosts.map((host) => ({
    ...host,
    name: '',
    selected: false,
    cameraId: null,
    deviceId: null,
    assigned: false,
    pending: null,
    error: null,
  })),
)
const saving = ref(false),
  error = ref<unknown>(null),
  groupId = ref(props.initialGroupId ?? null),
  placementId = ref<string | null>(null)
const placementDevice = computed(() => rows.value.find((row) => row.cameraId === placementId.value))
const savedIds = computed(() => rows.value.flatMap((row) => (row.cameraId ? [row.cameraId] : [])))
async function saveSelected() {
  if (saving.value) return
  const selected = rows.value.filter((row) => row.selected && !row.cameraId)
  if (!selected.length) {
    error.value = formError('请勾选需要登记的目标。')
    return
  }
  if (!props.storageReady && selected.some((row) => !row.pending)) {
    error.value = formError('暂时无法保存连接资料，请联系管理员。')
    return
  }
  error.value = null
  const active = captureScope()
  saving.value = true
  try {
    for (const row of selected) {
      if (!active()) return
      row.error = null
      const draft = { ...form.value, name: row.name, host: row.host, port: row.port }
      const validation = row.pending ? '' : manualCameraError(draft)
      if (validation) {
        row.error = formError(validation)
        continue
      }
      if (!row.pending)
        row.pending = {
          ...manualDeviceInput(draft),
          clientRequestId: `${Date.now()}-${crypto.randomUUID()}`,
        }
      try {
        const result = await createCameraDevice(row.pending)
        if (active()) {
          if (!result.channelId) throw new Error('保存结果缺少首路通道编号')
          row.cameraId = result.channelId
          row.deviceId = result.deviceId
          row.pending = null
        }
      } catch (cause) {
        if (active()) {
          row.error = cause
          if (isRequestRejected(cause)) row.pending = null
        }
      }
    }
    if (active() && groupId.value)
      placementId.value = rows.value.find((row) => row.cameraId && !row.assigned)?.cameraId ?? null
  } finally {
    if (active()) saving.value = false
  }
}
function placed() {
  const current = rows.value.find((row) => row.cameraId === placementId.value)
  if (current) current.assigned = true
  placementId.value = rows.value.find((row) => row.cameraId && !row.assigned)?.cameraId ?? null
}
useCameraDialogDismiss(() => saving.value)
function close() {
  if (savedIds.value.length) emit('saved', savedIds.value)
  else emit('close')
}
onBeforeUnmount(() => {
  form.value.username = ''
  form.value.password = ''
  rows.value.forEach((row) => (row.pending = null))
})
</script>
<template>
  <DeviceMoveDialog
    embedded
    v-if="placementDevice?.deviceId"
    :key="placementDevice.deviceId"
    :device-id="placementDevice.deviceId"
    :name="placementDevice.name"
    :initial-group-id="groupId ?? undefined"
    @close="placementId = null"
    @saved="placed"
  />
  <CameraDialogFrame v-else embedded>
    <h3>批量添加设备</h3>
    <RequestError compact :error="error" />
    <ElTable :data="rows" row-key="candidateId" border max-height="45dvh">
      <ElTableColumn label="选择" width="66"
        ><template #default="{ row }"
          ><ElCheckbox v-model="row.selected" :disabled="saving || !!row.cameraId" /></template
      ></ElTableColumn>
      <ElTableColumn label="设备地址" prop="host" min-width="145" />
      <ElTableColumn label="管理端口" width="125"
        ><template #default="{ row }"
          ><ElSelect v-model="row.port" :disabled="saving || !!row.cameraId || !!row.pending"
            ><ElOption
              v-for="port in row.openPorts"
              :key="port"
              :value="port"
              :label="String(port)" /></ElSelect></template
      ></ElTableColumn>
      <ElTableColumn label="相机名称" min-width="190"
        ><template #default="{ row }"
          ><ElInput
            v-model="row.name"
            maxlength="128"
            placeholder="确认是相机后填写名称"
            :disabled="saving || !!row.cameraId || !!row.pending" /></template
      ></ElTableColumn>
      <ElTableColumn label="登记结果" min-width="240"
        ><template #default="{ row }"
          ><span>{{
            row.cameraId
              ? row.assigned
                ? '已保存并归档'
                : '已保存，待归档'
              : row.pending
                ? row.error
                  ? '暂时无法确认结果，请再次保存勾选的相机'
                  : '保存中…'
                : '端口可达，未识别设备'
          }}</span
          ><RequestError
            v-if="!row.pending"
            compact
            :error="row.error"
            action="保存相机资料"
          /><ElButton
            v-if="row.cameraId && !row.assigned"
            link
            type="primary"
            :disabled="saving"
            @click="placementId = row.cameraId"
            >归档</ElButton
          ></template
        ></ElTableColumn
      >
    </ElTable>
    <ElForm
      class="scan-save-form"
      label-position="right"
      label-width="var(--camera-label-width, 88px)"
      :disabled="saving"
    >
      <DeviceConnectionFields v-model="form" hide-host :adapters="adapters" />
      <ElFormItem label="视频分组"><GroupSelect v-model="groupId" clearable /></ElFormItem>
    </ElForm>

    <template #footer>
      <ElButton :disabled="saving" @click="close">{{
        savedIds.length ? '完成' : '返回搜索结果'
      }}</ElButton>
      <ElButton type="primary" :loading="saving" @click="saveSelected">保存勾选的相机</ElButton>
    </template>
  </CameraDialogFrame>
</template>
<style scoped>
.scan-save-form {
  margin-top: 16px;
}
</style>
