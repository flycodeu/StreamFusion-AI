<script setup lang="ts">
import { focusCameraField } from '../../components/focusCameraField'
import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'
import CameraDialogFrame from '../../components/CameraDialogFrame.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
} from 'element-plus'
import { createCameraDevice, type DeviceCreate } from '../../device/api/api'
import { usePageScope } from '../../../../composables/usePageScope'
import { ApiRequestError } from '../../../../lib/http/error'
import { operatorErrorMessage } from '../../../../lib/http/feedback'
import GroupSelect from '../../groups/GroupSelect.vue'
import BrandSelect from '../../components/BrandSelect.vue'
import DeviceMoveDialog from '../../device/components/DeviceMoveDialog.vue'
import { formError, isRequestRejected, useCreateRequest } from '../../model/forms'
import {
  deviceConnectionIssue,
  manualDeviceInput,
  type DeviceInputIssue,
} from '../../device/manual'
import ConnectionForm from './ConnectionForm.vue'
import type { AccessJob, AccessOptions } from '../api/types'
import { accessJobMessage } from '../model/presentation'
import type { ConnectionDraft } from '../model/form'

const props = defineProps<{
  active: boolean
  failedJob: AccessJob | null
  options: AccessOptions | null
  storageReady: boolean
  fromSearch: boolean
  initialContinue?: boolean
  reading: boolean
  loading: boolean
  readPending: boolean
  error: unknown
}>()
const connection = defineModel<ConnectionDraft>({ required: true })
const groupId = defineModel<string | null>('groupId', { required: true })
const emit = defineEmits<{
  close: []
  saved: [channelIds: string[]]
  read: []
  next: []
  reload: []
  editing: [value: boolean]
}>()
const captureScope = usePageScope()
const fallbackOptions: AccessOptions = {
  ready: false,
  methods: [],
  adapters: [],
  networkPolicies: [],
  diagnostics: [],
}
const editing = ref(false)
const remark = ref(''),
  vendorHint = ref('')
function editConnection(value: boolean) {
  editing.value = value
  emit('editing', value)
}
const container = ref<globalThis.HTMLElement>()
const issue = ref<DeviceInputIssue | null>(null)
const continueMode = ref(!!props.initialContinue)
const continueAfterSave = ref(false)
async function showIssue(value: DeviceInputIssue) {
  issue.value = value
  await focusCameraField(container.value, value.field)
}
watch(
  () => ({ ...connection.value, vendorHint: vendorHint.value }),
  (current, previous) => {
    const field = issue.value?.field
    if (field && (current[field] !== previous[field] || (field === 'name' && current.host.trim())))
      issue.value = null
  },
  { flush: 'sync' },
)
const saveError = ref<unknown>(null),
  saving = ref(false),
  deviceId = ref<string | null>(null),
  cameraId = ref<string | null>(null),
  placing = ref(false),
  assigned = ref(false)
const creation = useCreateRequest<Omit<DeviceCreate, 'clientRequestId'>>()
const frozen = computed(() => !!creation.pending.value)
const locked = computed(() => saving.value || frozen.value)
function focusAddress() {
  container.value?.querySelector?.<globalThis.HTMLElement>('[data-field="host"] input')?.focus()
}
defineExpose({ saved: computed(() => !!deviceId.value), locked, placing, focusAddress })
const deviceType = ref<NonNullable<DeviceCreate['deviceType']>>('UNKNOWN')
const fieldCause = ref<unknown>(null)
const notice = computed(() => {
  const cause = saveError.value || props.error
  if (issue.value || !cause || fieldCause.value === cause || frozen.value || props.readPending)
    return ''
  return operatorErrorMessage(cause, saveError.value ? '保存设备资料' : '读取设备信息')
})
const hasAlerts = computed(
  () =>
    !!deviceId.value ||
    !!notice.value ||
    (!!props.failedJob &&
      !props.error &&
      !saveError.value &&
      !issue.value &&
      props.failedJob.diagnostic?.reasonCode !== 'AUTHENTICATION_FAILED') ||
    frozen.value ||
    props.readPending ||
    !!(props.options && !props.options.ready),
)
function serverIssue(error: unknown) {
  if (!(error instanceof ApiRequestError) || error.code !== 'VALIDATION_ERROR') return
  const data = error.data as { fieldErrors?: { field?: string }[] } | null
  const key = Array.isArray(data?.fieldErrors) ? data.fieldErrors[0]?.field?.split('.').pop() : null
  if (key && ['networkPolicyKey', 'host', 'port'].includes(key)) fieldCause.value = error
  if (key === 'networkPolicyKey')
    return showIssue({
      field: 'host',
      message: '请核对设备地址。地址正确时，请联系管理员检查允许接入的网段或域名。',
    })
  if (key === 'host') return showIssue({ field: 'host', message: '请填写有效的设备IP。' })
  if (key === 'port') return showIssue({ field: 'port', message: '管理端口应在 1～65535 之间。' })
}
watch(() => props.error, serverIssue)
watch(
  () => props.failedJob,
  (job) => {
    if (job?.diagnostic?.reasonCode === 'AUTHENTICATION_FAILED')
      void showIssue({ field: 'password', message: '认证失败，请核对用户名并重新填写密码。' })
  },
)
function readDevice() {
  if (locked.value || props.reading) return
  issue.value = null
  saveError.value = null
  if (!props.readPending) {
    const problem: DeviceInputIssue | null = connection.value.reuse
      ? !connection.value.sourceId || !connection.value.sourceVersion
        ? { field: 'sourceId', message: '请选择已保存的连接。' }
        : null
      : deviceConnectionIssue(connection.value)
    if (problem) return showIssue(problem)
  }
  emit('read')
}
async function save(next = false) {
  if (
    saving.value ||
    deviceId.value ||
    props.reading ||
    props.readPending ||
    connection.value.reuse
  )
    return
  saveError.value = null
  const { host, port, scheme, username, password, method, rtspPort } = connection.value
  const name = connection.value.name.trim() || host.trim()
  const draft = {
    name,
    host,
    port,
    scheme,
    username,
    password,
    rtspPort,
    adapterType: method === 'AUTO' ? '' : method,
    vendorHint: vendorHint.value,
    remark: remark.value,
  }
  if (!frozen.value) {
    issue.value = null
    if (!name) return showIssue({ field: 'name', message: '请填写相机名称，或输入设备地址。' })
    if (!host.trim() && (username || password || vendorHint.value))
      return showIssue({ field: 'host', message: '请填写设备IP。' })
    const problem = host.trim() ? deviceConnectionIssue(connection.value) : null
    if (problem) return showIssue(problem)
    if (!props.storageReady) {
      saveError.value = formError('暂时无法保存设备资料，请联系管理员。')
      return
    }
    continueAfterSave.value = next
  }
  const active = captureScope()
  saving.value = true
  try {
    const command = host.trim()
      ? manualDeviceInput(draft)
      : { localName: name, remark: remark.value.trim() || null, deviceType: deviceType.value }
    const result = await createCameraDevice(creation.capture(command))
    if (!active()) return
    if (host.trim() && !result.channelId) throw new Error('保存结果缺少首路通道编号')
    deviceId.value = result.deviceId
    cameraId.value = result.channelId
    creation.reset()
    connection.value.username = ''
    connection.value.password = ''
    placing.value = !!groupId.value
    if (continueAfterSave.value && !placing.value) emit('next')
  } catch (cause) {
    if (active()) {
      saveError.value = cause
      void serverIssue(cause)
      if (isRequestRejected(cause)) creation.reset()
    }
  } finally {
    if (active()) saving.value = false
  }
}
useCameraDialogDismiss(() => saving.value)
function close() {
  if (deviceId.value) emit('saved', cameraId.value ? [cameraId.value] : [])
  else emit('close')
}
function cancelPlacement() {
  placing.value = false
  continueAfterSave.value = false
  if (!assigned.value) groupId.value = null
}
function placed(groups: string[]) {
  groupId.value =
    groups.length === 1 ? groups[0]! : groups.includes(groupId.value ?? '') ? groupId.value : null
  placing.value = false
  assigned.value = true
  if (continueAfterSave.value) emit('next')
}
onBeforeUnmount(() => {
  creation.reset()
  connection.value.username = ''
  connection.value.password = ''
})
</script>
<template>
  <div
    v-if="active"
    ref="container"
    class="device-add-form"
    :class="{ 'entry-actions': !deviceId && !connection.reuse && !fromSearch }"
  >
    <DeviceMoveDialog
      v-if="deviceId && placing"
      embedded
      :device-id="deviceId"
      :name="connection.name.trim() || connection.host"
      :initial-group-id="groupId ?? undefined"
      @close="cancelPlacement"
      @saved="placed"
    />
    <CameraDialogFrame v-else embedded>
      <div class="device-form-stage">
        <div v-if="hasAlerts" class="device-alerts">
          <p v-if="!deviceId && notice" class="form-notice" role="alert">{{ notice }}</p>
          <template v-if="failedJob && !deviceId && !props.error && !saveError && !issue">
            <p
              v-if="failedJob.diagnostic?.reasonCode !== 'AUTHENTICATION_FAILED'"
              class="form-notice"
              role="alert"
            >
              {{ accessJobMessage(failedJob) }}
            </p>
          </template>
          <ElAlert
            v-if="deviceId"
            type="success"
            :closable="false"
            :title="assigned ? '已保存并归档' : '已保存为待归档'"
          />
          <template v-else>
            <ElAlert
              v-if="(frozen || readPending) && !saving && !reading"
              type="warning"
              :closable="false"
              :title="
                frozen
                  ? '暂时无法确认资料是否保存，请继续上次保存。'
                  : '暂时没收到设备信息，请继续上次读取。'
              "
            />
            <ElAlert
              v-if="options && !options.ready"
              type="warning"
              :closable="false"
              :title="
                storageReady
                  ? '暂时无法读取设备，可以直接保存资料。'
                  : '相机接入配置未就绪，请联系管理员。'
              "
            />
          </template>
        </div>
        <template v-if="!deviceId">
          <ConnectionForm
            v-model="connection"
            adding-device
            :issue="issue"
            :options="options ?? fallbackOptions"
            :disabled="locked || reading || readPending"
            @editing="editConnection"
          >
            <template #brand>
              <ElFormItem label="相机品牌"
                ><BrandSelect v-model="vendorHint" :adapters="options?.adapters"
              /></ElFormItem>
            </template>
            <template #group>
              <ElFormItem label="视频分组"
                ><GroupSelect v-model="groupId" compact clearable
              /></ElFormItem>
            </template>
            <template #extras>
              <ElFormItem v-if="!connection.host.trim()" label="设备类型">
                <ElSelect v-model="deviceType">
                  <ElOption label="未知" value="UNKNOWN" /><ElOption label="IPC" value="IPC" />
                  <ElOption label="NVR" value="NVR" /><ElOption label="DVR" value="DVR" />
                  <ElOption label="编码器" value="ENCODER" />
                </ElSelect>
              </ElFormItem>
              <ElFormItem label="备注"
                ><ElInput
                  v-model="remark"
                  type="textarea"
                  :autosize="{ minRows: 2, maxRows: 3 }"
                  maxlength="500"
                  placeholder="选填，记录安装点位或维护说明"
              /></ElFormItem>
            </template>
          </ConnectionForm>
          <p v-if="!editing && !connection.reuse && !frozen && !readPending" class="save-hint">
            连接后可选择要添加的通道。直接保存资料不会检查画面。
          </p>
        </template>
      </div>
      <template
        v-if="!editing && !deviceId && !connection.reuse && !frozen && !fromSearch"
        #footer-left
      >
        <ElCheckbox
          v-model="continueMode"
          class="continue-next-check"
          :disabled="saving || reading || readPending"
          >保存后继续录入下一台</ElCheckbox
        >
      </template>
      <template v-if="!editing" #footer>
        <ElButton :disabled="saving || reading" @click="close">{{
          deviceId ? '完成' : fromSearch ? '返回搜索结果' : '关闭'
        }}</ElButton>
        <ElButton v-if="deviceId && !assigned" type="primary" @click="placing = true"
          >选择分组并归档</ElButton
        >
        <ElButton v-if="deviceId" @click="emit('next')">{{
          fromSearch ? '返回搜索结果' : '录入下一台'
        }}</ElButton>
        <template v-if="!deviceId">
          <ElButton
            v-if="!connection.reuse"
            :disabled="reading || readPending"
            :loading="saving"
            @click="save(continueMode)"
            >{{ frozen ? '继续上次保存' : '直接保存资料' }}</ElButton
          >
          <ElButton
            v-if="!options?.ready"
            :loading="loading"
            :disabled="locked"
            @click="emit('reload')"
            >重新检查</ElButton
          >
          <ElButton
            v-else
            type="primary"
            :loading="reading"
            :disabled="locked || loading || !options.methods.includes(connection.method)"
            @click="readDevice"
            >{{ readPending ? '继续上次读取' : '连接并读取信息' }}</ElButton
          >
        </template>
      </template>
    </CameraDialogFrame>
  </div>
</template>
<style scoped>
.device-add-form {
  display: flex;
  flex-direction: column;
  min-height: 0;
  flex: 1;
}
.device-form-stage {
  width: 100%;
  margin: auto 0;
}
.save-hint {
  margin: 6px auto 0;
  max-width: 640px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  text-align: center;
}
.device-alerts {
  width: 100%;
  max-width: 640px;
  margin: 0 auto 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.form-notice {
  margin: 0;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  border: 1px solid var(--sf-danger-border);
  background: var(--sf-danger-soft);
  color: var(--sf-danger);
  font-size: var(--sf-fs-sub);
  line-height: 1.5;
}
.continue-next-check {
  height: auto;
  color: var(--sf-text-secondary);
}
.continue-next-check :deep(.el-checkbox__label) {
  font-size: var(--sf-fs-sub);
}
.device-add-form :deep(.el-select),
.device-add-form :deep(.el-input-number) {
  width: 100%;
}
.device-add-form :deep(.el-form-item__label) {
  color: var(--sf-text-regular);
  white-space: nowrap;
}
.device-add-form :deep(.el-form-item__error) {
  position: static;
  line-height: 1.4;
}
.device-add-form :deep(.el-form-item__content) {
  align-content: flex-start;
  min-width: 0;
}
.device-add-form :deep(.el-form-item) {
  margin-bottom: 18px;
}
</style>
