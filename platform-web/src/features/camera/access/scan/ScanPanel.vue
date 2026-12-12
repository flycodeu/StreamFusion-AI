<script setup lang="ts">
/** 网段扫描工作区面板，负责有界 IPv4 扫描任务发起、状态轮询与批量或单机入库跳转。 */
import { ipv4Number } from '../../model/address'
import { focusCameraField } from '../../components/focusCameraField'
import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'
import CameraDialogFrame from '../../components/CameraDialogFrame.vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElAlert, ElButton, ElForm, ElFormItem } from 'element-plus'
import * as api from '../api/api'
import CreateDialog from '../wizard/CreateDialog.vue'
import AccessJobDiagnostic from '../jobs/AccessJobDiagnostic.vue'
import ScanArchivePanel from './ScanArchivePanel.vue'
import ScanCandidateList, { type ScanCandidateRow } from './ScanCandidateList.vue'
import { COMMON_SCAN_PORTS, useScanPorts, type ScanIssue } from './useScanPorts'
import type { DeviceConnectionPreset } from '../model/form'
import Ipv4AddressInput from './Ipv4AddressInput.vue'
import { minScanPrefix, maxScanAddresses, scanRangeError } from './scanRange'
import type { AccessJob, AccessOptions, ScanInput } from '../api/types'
import { usePageScope } from '../../../../composables/usePageScope'
import { sessionState } from '../../../../session/state'
import { accessWarningLabel } from '../model/form'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { isRequestRejected, useCreateRequest } from '../../model/forms'

const emit = defineEmits<{
  changed: []
  close: []
  saved: [cameraIds: string[]]
  detail: [deviceId: string, channelId: string]
  preview: [channelId: string]
}>()
const props = withDefaults(
  defineProps<{ storageReady?: boolean; initialGroupId?: string | null; canPreview?: boolean }>(),
  { storageReady: true },
)
const candidate = ref<DeviceConnectionPreset | null>(null)
const archive = ref(false)
const selectedCandidateId = ref<string>()
function nextCandidate() {
  candidate.value = null
  emit('changed')
}
function readCandidate(row: ScanCandidateRow) {
  selectedCandidateId.value = row.candidateId
  candidate.value = {
    host: row.host,
    port: row.port,
    scheme: row.port === 443 ? 'https' : 'http',
  }
}
const captureScope = usePageScope(),
  options = ref<AccessOptions | null>(null),
  job = ref<AccessJob | null>(null),
  jobId = ref<string | null>(null)
const error = ref<unknown>(null),
  busy = ref(false),
  rows = ref<ScanCandidateRow[]>([])
const rangeMode = ref('range'),
  networkAddress = ref(''),
  prefixLength = ref(minScanPrefix),
  startAddress = ref(''),
  endAddress = ref('')
const portInput = ref<globalThis.HTMLInputElement>()
const commonPorts = COMMON_SCAN_PORTS
const scanForm = ref<InstanceType<typeof ElForm>>()
const issue = ref<ScanIssue | null>(null)
const creation = useCreateRequest<Omit<ScanInput, 'clientRequestId'>>()
const running = computed(
  () => !!jobId.value && (!job.value || ['QUEUED', 'RUNNING'].includes(job.value.status)),
)
const frozen = computed(() => !!creation.pending.value)
const formDisabled = computed(() => busy.value || running.value || frozen.value)
const {
  ports,
  portDraft,
  commitPortDraft,
  addCommonPort,
  removePort,
  focusPortInput,
  onPortKeydown,
  onPortPaste,
} = useScanPorts(formDisabled, issue, portInput)
watch(
  [rangeMode, networkAddress, prefixLength, startAddress, endAddress, ports, portDraft],
  () => {
    issue.value = null
  },
  { deep: true },
)
const cidr = computed(() => networkAddress.value + '/' + prefixLength.value)
const paused = ref(false)
const refreshing = ref(false)
let timer: ReturnType<typeof globalThis.setTimeout> | undefined,
  sequence = 0,
  reads = 0,
  ownerEpoch = sessionState.epoch
function stop() {
  if (timer) globalThis.clearTimeout(timer)
  timer = undefined
}
function receive(value: AccessJob) {
  job.value = value
  if (!['QUEUED', 'RUNNING'].includes(value.status))
    rows.value = value.hosts
      .filter((host) => host.openPorts.length)
      .map((host) => ({ ...host, port: host.openPorts[0]! }))
}
async function loadOptions() {
  const active = captureScope()
  error.value = null
  try {
    const value = await api.getAccessOptions()
    if (active()) options.value = value
  } catch (cause) {
    if (active()) error.value = cause
  }
}
async function refresh() {
  if (!jobId.value || refreshing.value) return
  stop()
  const active = captureScope(),
    current = sequence
  refreshing.value = true
  paused.value = false
  error.value = null
  try {
    const value = await api.getAccessJob(jobId.value)
    if (!active() || current !== sequence) return
    receive(value)
    if (['QUEUED', 'RUNNING'].includes(value.status)) {
      if (++reads < 90)
        timer = globalThis.setTimeout(() => {
          if (active() && current === sequence) void refresh()
        }, 1500)
      else paused.value = true
    }
  } catch (cause) {
    if (active() && current === sequence) {
      error.value = cause
      paused.value = true
    }
  } finally {
    if (active() && current === sequence) refreshing.value = false
  }
}
async function start() {
  if (busy.value || running.value || !options.value?.ready) return
  error.value = null
  if (!frozen.value && portDraft.value.trim()) {
    if (!commitPortDraft()) {
      await focusCameraField(scanForm.value?.$el, 'ports')
      return
    }
  }
  const values = ports.value.map(Number)
  if (!frozen.value) {
    const message = scanRangeError(
      rangeMode.value,
      cidr.value,
      startAddress.value,
      endAddress.value,
    )
    const invalidPort = values.findIndex(
      (port, index) =>
        !Number.isInteger(port) || port < 1 || port > 65535 || values.indexOf(port) !== index,
    )
    if (message || invalidPort !== -1 || values.length < 1 || values.length > 4) {
      const field = !message
        ? 'ports'
        : rangeMode.value === 'cidr'
          ? 'cidr'
          : ipv4Number(startAddress.value) === null
            ? 'start'
            : 'end'
      issue.value = {
        field,
        message: message || '请填写 1～4 个不同的端口，取值 1～65535。',
      }
      await focusCameraField(scanForm.value?.$el, field)
      return
    }
  }
  const active = captureScope()
  busy.value = true
  if (!frozen.value) {
    rows.value = []
    job.value = null
    jobId.value = null
    selectedCandidateId.value = undefined
    paused.value = false
  }
  try {
    const created = await api.createScanJob(
      creation.capture({
        ports: values,
        ...(rangeMode.value === 'cidr'
          ? { cidr: cidr.value.trim() }
          : { startAddress: startAddress.value.trim(), endAddress: endAddress.value.trim() }),
      }),
    )
    if (!active()) return
    sequence++
    ownerEpoch = sessionState.epoch
    jobId.value = created.jobId
    reads = 0
    creation.reset()
    await refresh()
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (isRequestRejected(cause)) creation.reset()
    }
  } finally {
    if (active()) busy.value = false
  }
}
async function cancel() {
  if (!jobId.value || busy.value) return
  const active = captureScope()
  busy.value = true
  sequence++
  refreshing.value = false
  stop()
  try {
    const value = await api.cancelAccessJob(jobId.value)
    if (active()) {
      receive(value)
    }
  } catch (cause) {
    if (active()) {
      error.value = cause
      paused.value = true
    }
  } finally {
    if (active()) busy.value = false
  }
}
useCameraDialogDismiss(() => busy.value)
defineExpose({
  showMethods: computed(() => !candidate.value && !archive.value),
  methodsLocked: computed(() => busy.value || running.value || frozen.value || refreshing.value),
  wide: computed(() => !!candidate.value || archive.value || rows.value.length > 0),
})
onMounted(loadOptions)
onBeforeUnmount(() => {
  sequence++
  stop()
  creation.reset()
  if (running.value && jobId.value && ownerEpoch === sessionState.epoch)
    void api.cancelAccessJob(jobId.value).catch(() => {
      /* Bounded server jobs also expire. */
    })
})
</script>
<template>
  <CreateDialog
    v-if="candidate"
    :storage-ready="storageReady"
    embedded
    mode="device"
    :preset="candidate"
    :initial-group-id="initialGroupId"
    :can-preview="canPreview"
    @next="nextCandidate"
    @close="candidate = null"
    @saved="emit('saved', $event)"
    @detail="(id, ch) => emit('detail', id, ch)"
    @preview="emit('preview', $event)"
  />
  <ScanArchivePanel
    v-else-if="archive && options"
    :hosts="rows"
    :adapters="options.adapters"
    :storage-ready="props.storageReady"
    :initial-group-id="initialGroupId"
    @close="archive = false"
    @saved="emit('saved', $event)"
  />
  <CameraDialogFrame v-else embedded>
    <template #default>
      <div class="scan-form-centered" :class="{ 'has-results': rows.length > 0 }">
        <RequestError
          v-if="!frozen"
          compact
          :error="error"
          :action="jobId ? '更新搜索结果' : '搜索设备'"
        />
        <ElButton v-if="!options && error" @click="loadOptions">重新检查</ElButton>
        <ElAlert
          v-if="options && !options.networkPolicies.length"
          type="warning"
          :closable="false"
          title="未配置可搜索的网络，请联系管理员。"
        />
        <ElAlert
          v-if="options && !options.ready && options.networkPolicies.length"
          type="warning"
          :closable="false"
          title="暂时无法添加设备，请联系管理员。"
        />
        <ElAlert
          v-if="frozen && !busy"
          type="warning"
          :closable="false"
          title="暂时没收到搜索结果，请继续上次搜索。"
        />
        <ElForm
          ref="scanForm"
          class="scan-form"
          label-position="right"
          label-width="var(--camera-label-width, 88px)"
          :disabled="formDisabled"
          @submit.prevent
        >
          <ElFormItem label="范围格式" class="scan-mode">
            <div class="scan-mode-row">
              <div class="sf-segmented" role="group" aria-label="范围格式">
                <button
                  type="button"
                  class="sf-segmented__btn"
                  :class="{ 'is-active': rangeMode === 'range' }"
                  :aria-pressed="rangeMode === 'range'"
                  :disabled="formDisabled"
                  @click="rangeMode = 'range'"
                >
                  起止 IP
                </button>
                <button
                  type="button"
                  class="sf-segmented__btn"
                  :class="{ 'is-active': rangeMode === 'cidr' }"
                  :aria-pressed="rangeMode === 'cidr'"
                  :disabled="formDisabled"
                  @click="rangeMode = 'cidr'"
                >
                  CIDR 网段
                </button>
              </div>
              <span class="range-limit">最多 {{ maxScanAddresses }} 个 IPv4 地址</span>
            </div>
          </ElFormItem>
          <ElFormItem
            v-if="rangeMode === 'cidr'"
            label="IPv4 网段"
            class="scan-cidr"
            data-field="cidr"
            :error="issue?.field === 'cidr' ? issue.message : undefined"
          >
            <Ipv4AddressInput
              label="IPv4 网段"
              v-model="networkAddress"
              v-model:prefix="prefixLength"
              :disabled="formDisabled"
            />
          </ElFormItem>
          <template v-else>
            <ElFormItem
              label="起始 IP"
              data-field="start"
              :error="issue?.field === 'start' ? issue.message : undefined"
              ><Ipv4AddressInput label="起始 IP" v-model="startAddress" :disabled="formDisabled"
            /></ElFormItem>
            <ElFormItem
              label="结束 IP"
              data-field="end"
              :error="issue?.field === 'end' ? issue.message : undefined"
              ><Ipv4AddressInput label="结束 IP" v-model="endAddress" :disabled="formDisabled"
            /></ElFormItem>
          </template>
          <ElFormItem
            class="scan-ports"
            label="管理端口"
            data-field="ports"
            :error="issue?.field === 'ports' ? issue.message : undefined"
          >
            <div class="port-editor">
              <div
                class="port-tag-input"
                :class="{ 'is-disabled': formDisabled, 'is-invalid': issue?.field === 'ports' }"
                role="group"
                aria-label="搜索端口"
                @click="focusPortInput"
              >
                <span v-for="(port, index) in ports" :key="`${port}-${index}`" class="port-tag">
                  <span class="port-tag__num">{{ port }}</span>
                  <button
                    type="button"
                    class="port-tag__close"
                    :disabled="formDisabled"
                    :aria-label="`移除端口 ${port}`"
                    @click.stop="removePort(index)"
                  >
                    ×
                  </button>
                </span>
                <input
                  v-if="ports.length < 4"
                  ref="portInput"
                  :value="portDraft"
                  type="text"
                  inputmode="numeric"
                  class="port-tag-input__field"
                  :disabled="formDisabled"
                  aria-label="输入管理端口"
                  :placeholder="ports.length ? '输入端口后回车' : '输入端口（1～65535）后回车'"
                  @input="portDraft = ($event.target as HTMLInputElement).value"
                  @keydown="onPortKeydown"
                  @blur="commitPortDraft()"
                  @paste="onPortPaste"
                />
              </div>
              <div class="port-presets">
                <span class="port-presets__label">常用端口：</span>
                <button
                  v-for="presetPort in commonPorts"
                  :key="presetPort"
                  type="button"
                  class="port-preset-chip"
                  :disabled="formDisabled || ports.includes(presetPort) || ports.length >= 4"
                  @click="addCommonPort(presetPort)"
                >
                  + {{ presetPort }}
                </button>
                <span class="port-presets__limit">已添加 {{ ports.length }}/4</span>
              </div>
            </div>
          </ElFormItem>
        </ElForm>
        <p v-if="running && !paused" class="scan-note" role="status">正在搜索设备…</p>
        <p
          v-else-if="job && ['SUCCEEDED', 'PARTIAL'].includes(job.status)"
          class="scan-note"
          role="status"
        >
          已检查 {{ job.scannedTargets }} / {{ job.totalTargets }} 个地址，{{ rows.length }}
          个地址端口可达
        </p>
        <AccessJobDiagnostic v-if="job?.diagnostic" :job="job" compact />
        <ElAlert
          v-for="warning in job?.warnings"
          :key="warning"
          type="warning"
          :closable="false"
          :title="accessWarningLabel(warning)"
        />
        <p v-if="paused && !error" class="scan-note">自动更新已暂停，请点击“刷新搜索状态”。</p>
        <p v-if="job?.status === 'SUCCEEDED' && !rows.length" class="scan-note">
          未发现开放端口，请检查地址范围和端口。
        </p>
        <p v-if="job?.status === 'CANCELLED'" class="scan-note" role="status">搜索已取消。</p>
      </div>
      <ScanCandidateList
        :rows="rows"
        :selected-candidate-id="selectedCandidateId"
        @select="readCandidate"
      />
    </template>
    <template #footer>
      <ElButton :disabled="busy" @click="emit('close')">关闭</ElButton>
      <ElButton v-if="rows.length && !running" @click="archive = true">批量添加设备</ElButton>
      <ElButton v-if="running" :loading="busy" @click="cancel">取消搜索</ElButton>
      <ElButton
        v-if="(paused || refreshing) && running"
        :loading="refreshing"
        :disabled="busy || refreshing"
        @click="refresh"
        >刷新搜索状态</ElButton
      >
      <ElButton
        v-else-if="!running"
        type="primary"
        :loading="busy"
        :disabled="!options?.ready || !options.networkPolicies.length"
        @click="start"
        >{{ frozen ? '继续上次搜索' : job ? '重新搜索' : '开始搜索' }}</ElButton
      >
    </template>
  </CameraDialogFrame>
</template>
<style scoped>
.scan-form-centered {
  width: 100%;
  max-width: 640px;
  margin: auto;
}
.scan-form-centered.has-results {
  margin: 0 auto;
}
.scan-form-centered > .el-alert {
  margin-bottom: 16px;
}
.scan-form :deep(.el-form-item) {
  margin-bottom: 18px;
}
.scan-form :deep(.el-form-item__label) {
  color: var(--sf-text-regular);
  font-weight: 400;
  white-space: nowrap;
}
.scan-mode-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  width: 100%;
}
.sf-segmented {
  display: inline-grid;
  grid-template-columns: repeat(2, minmax(0, auto));
  align-items: center;
  box-sizing: border-box;
  height: 32px;
  gap: 2px;
  padding: 2px;
  background: var(--sf-surface-muted);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
}
.sf-segmented__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 26px;
  border: 0;
  background: transparent;
  color: var(--sf-text-secondary);
  font: inherit;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  padding: 0 14px;
  border-radius: 4px;
  cursor: pointer;
  white-space: nowrap;
  transition:
    background-color 140ms ease,
    color 140ms ease,
    box-shadow 140ms ease;
}
.sf-segmented__btn:hover:not(:disabled):not(.is-active) {
  color: var(--sf-text-primary);
}
.sf-segmented__btn.is-active {
  background: var(--sf-surface);
  color: var(--sf-primary);
  font-weight: 600;
  box-shadow: var(--sf-shadow-xs);
}
.sf-segmented__btn:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}
.range-limit {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}
.port-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.port-tag-input {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 34px;
  padding: 4px 8px;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
  background: var(--sf-surface);
  cursor: text;
  transition:
    border-color 140ms ease,
    box-shadow 140ms ease;
}
.port-tag-input:hover:not(.is-disabled) {
  border-color: var(--el-border-color-hover);
}
.port-tag-input:focus-within:not(.is-disabled) {
  border-color: var(--sf-primary);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.12);
}
.port-tag-input.is-invalid {
  border-color: var(--el-color-danger);
}
.port-tag-input.is-disabled {
  background: var(--el-disabled-bg-color);
  cursor: not-allowed;
}
.port-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 5px 0 8px;
  border: 1px solid var(--sf-border);
  border-radius: 4px;
  background: var(--sf-surface-muted);
  color: var(--sf-text-primary);
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-sub);
  font-variant-numeric: tabular-nums;
  line-height: 1;
}
.port-tag__num {
  line-height: 1;
}
.port-tag__close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  padding: 0;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: var(--sf-text-secondary);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}
.port-tag__close:hover:not(:disabled) {
  background: var(--sf-border);
  color: var(--sf-text-primary);
}
.port-tag__close:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
.port-tag-input__field {
  flex: 1 1 120px;
  min-width: 110px;
  height: 24px;
  padding: 0 2px;
  border: 0;
  background: transparent;
  color: var(--sf-text-primary);
  font: inherit;
  font-size: var(--sf-fs-sub);
  font-variant-numeric: tabular-nums;
}
.port-tag-input__field:focus {
  outline: 0;
}
.port-tag-input__field::placeholder {
  color: var(--el-text-color-placeholder);
  font-family: var(--sf-font-sans);
}
.port-presets {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}
.port-presets__label {
  color: var(--sf-text-muted);
}
.port-preset-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 24px;
  padding: 0 8px;
  border: 1px solid var(--sf-border);
  border-radius: 4px;
  background: var(--sf-surface-subtle);
  color: var(--sf-text-regular);
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-caption);
  line-height: 1;
  cursor: pointer;
  transition:
    border-color 140ms ease,
    background-color 140ms ease,
    color 140ms ease;
}
.port-preset-chip:hover:not(:disabled) {
  border-color: var(--sf-primary-border);
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
}
.port-preset-chip:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}
.port-presets__limit {
  margin-left: auto;
  color: var(--sf-text-muted);
  font-variant-numeric: tabular-nums;
}
.scan-form :deep(.el-form-item__error) {
  position: static;
  line-height: 1.4;
}
.scan-form :deep(.is-error .ipv4-address) {
  border-color: var(--el-color-danger);
}
.scan-note {
  margin: 6px 0 12px var(--camera-label-width, 88px);
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
@media (max-width: 700px) {
  .scan-note {
    margin-left: 0;
  }
}
</style>
