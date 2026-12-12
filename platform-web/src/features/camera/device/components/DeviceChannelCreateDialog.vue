<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton, ElCheckbox, ElDialog, ElForm, ElFormItem, ElInput } from 'element-plus'
import { addCameraDeviceChannel, getCameraDevice, type DeviceChannelDraft } from '../api/api'
import type { CameraDeviceInfo } from '../api/types'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../../composables/usePageScope'
import { useDeviceAdapters } from '../../model/useDeviceAdapters'
import DeviceConnectionFields from './DeviceConnectionFields.vue'
import { formError, isRequestRejected, useCreateRequest } from '../../model/forms'
import { manualCameraError, manualCameraInput, newManualCamera } from '../manual'

const props = defineProps<{
  deviceId: string
  name: string
  source?: { sourceId: string; sourceVersion: string }
}>()
const emit = defineEmits<{ close: []; saved: [channelId: string] }>()
const form = ref(newManualCamera())
const device = ref<CameraDeviceInfo | null>(null)
const reuse = ref(Boolean(props.source))
const saving = ref(false)
const error = ref<unknown>(null)
const request = useCreateRequest<DeviceChannelDraft>()
const frozen = computed(() => !!request.pending.value)
const captureScope = usePageScope()
const adapters = useDeviceAdapters()

async function load() {
  const active = captureScope()
  try {
    const current = await getCameraDevice(props.deviceId)
    if (active()) {
      if (!device.value) error.value = null
      device.value = current
    }
  } catch (cause) {
    if (active()) error.value = cause
  }
}

async function save() {
  if (!device.value || saving.value) return
  const source = reuse.value ? props.source : undefined
  const validation = !form.value.name.trim()
    ? '请填写通道名称。'
    : source
      ? ''
      : manualCameraError(form.value)
  if (!frozen.value && validation) {
    error.value = formError(validation)
    return
  }
  const active = captureScope()
  const channel = manualCameraInput(form.value)
  const body: DeviceChannelDraft = {
    deviceVersion: device.value.version,
    name: channel.name,
    remark: channel.remark,
    ...(source ?? { connection: channel.connection }),
  }
  saving.value = true
  error.value = null
  try {
    const input = request.capture(body)
    const result = await addCameraDeviceChannel(props.deviceId, input)
    if (active()) {
      request.reset()
      emit('saved', result.channelId)
    }
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (isRequestRejected(cause)) {
        request.reset()
        await load()
      }
    }
  } finally {
    if (active()) saving.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => {
  request.reset()
  form.value.username = ''
  form.value.password = ''
})
</script>

<template>
  <ElDialog
    :model-value="true"
    :title="`添加通道 · ${name}`"
    width="min(640px, calc(100vw - 32px))"
    class="management-dialog"
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @close="emit('close')"
  >
    <RequestError
      :error="error"
      :action="device ? '添加通道' : '读取设备'"
      :advice="frozen ? '暂时无法确认通道是否添加成功，请继续上次保存。' : undefined"
    />
    <ElButton v-if="!device && error" link @click="load">重新读取设备</ElButton>
    <ElForm label-position="top" :disabled="saving || frozen || !device" @submit.prevent="save">
      <ElFormItem label="通道名称" required>
        <ElInput v-model="form.name" maxlength="128" />
      </ElFormItem>
      <ElFormItem v-if="source">
        <ElCheckbox v-model="reuse">使用当前通道的接入连接</ElCheckbox>
      </ElFormItem>
      <DeviceConnectionFields v-if="!reuse" v-model="form" :adapters="adapters" />
      <ElFormItem label="备注">
        <ElInput v-model="form.remark" type="textarea" maxlength="500" />
      </ElFormItem>
    </ElForm>
    <template #footer>
      <ElButton :disabled="saving" @click="emit('close')">取消</ElButton>
      <ElButton type="primary" :loading="saving" :disabled="!device" @click="save">
        {{ frozen ? '继续上次保存' : '添加通道' }}
      </ElButton>
    </template>
  </ElDialog>
</template>
