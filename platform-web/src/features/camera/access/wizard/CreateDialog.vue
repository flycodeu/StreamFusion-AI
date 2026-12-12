<script setup lang="ts">
import { accessJobLabel, accessMethodLabel } from '../model/presentation'
import { computed, ref, watch } from 'vue'
import { getChannelsForDevice } from '../../device/api/api'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElForm,
  ElFormItem,
  ElTable,
  ElTableColumn,
  ElTag,
  ElCheckbox,
} from 'element-plus'
import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'
import CameraDialogFrame from '../../components/CameraDialogFrame.vue'
import RequestError from '../../../../components/feedback/RequestError.vue'
import GroupSelect from '../../groups/GroupSelect.vue'
import ConnectionForm from './ConnectionForm.vue'
import DeviceAddForm from './DeviceAddForm.vue'
import AccessJobDiagnostic from '../jobs/AccessJobDiagnostic.vue'
import CandidateSelection from './CandidateSelection.vue'
import BulkImportPanel from '../jobs/BulkImportPanel.vue'
import PlatformDirectory, { type DirectoryState } from './PlatformDirectory.vue'
import type { AccessJob } from '../api/types'
import type { AccessMode, ExistingCameraTarget } from './useAccessWizard'
import { useAccessWizard } from './useAccessWizard'
import { type DeviceConnectionPreset, accessWarningLabel } from '../model/form'
import { formatDateTime } from '../../../../utils/dateTime'

const props = withDefaults(
  defineProps<{
    embedded?: boolean
    mode?: AccessMode
    initialConnection?: { sourceId: string; sourceVersion: string; method?: string }
    targetCamera?: ExistingCameraTarget
    initialGroupId?: string | null
    canPreview?: boolean
    adding?: boolean
    initialContinue?: boolean
    storageReady?: boolean
    preset?: DeviceConnectionPreset
  }>(),
  { mode: 'device', storageReady: true },
)
const emit = defineEmits<{
  next: [group: string | null]
  close: []
  saved: [cameraIds: string[]]
  preview: [cameraId: string]
  detail: [deviceId: string, channelId: string]
}>()
const addingDevice =
  props.mode === 'device' &&
  !!(props.adding || props.preset) &&
  !props.targetCamera &&
  !props.initialConnection
const deviceForm = ref<InstanceType<typeof DeviceAddForm>>()
const editingConnection = ref(false)
const directoryState = ref<DirectoryState>('loading')
const bulkMode = ref(false)
const {
  pageNumber,
  platformConnection,
  region,
  includeSubRegions,
  selectRegion,
  accumulatedIds,
  changePage,
  options,
  connection,
  job,
  selections,
  groupId,
  impact,
  result,
  error,
  loading,
  busy,
  refreshing,
  paused,
  createFrozen,
  importFrozen,
  running,
  selectable,
  step,
  loadOptions,
  refreshJob,
  start,
  cancelAndReset,
  preview,
  confirmImport,
  reviseSelection,
  restartFromSource,
  detachJob,
} = useAccessWizard(
  () => (accumulatedIds.value.length ? emit('saved', accumulatedIds.value) : emit('close')),
  props.mode,
  props.initialConnection,
  props.targetCamera,
  props.preset,
  addingDevice,
)
const showDeviceForm = computed(
  () => addingDevice && (step.value === 0 || job.value?.status === 'FAILED'),
)
const canBulkImport = computed(
  () =>
    !props.targetCamera &&
    props.mode === 'platform' &&
    selectable.value &&
    job.value?.page?.pageNumber === 1,
)
const { blocked, dismiss } = useCameraDialogDismiss(
  () => busy.value || importFrozen.value || (createFrozen.value && step.value > 0),
)
function finish() {
  emit(
    'saved',
    accumulatedIds.value.length
      ? accumulatedIds.value
      : (result.value?.cameras.map((camera) => camera.channelId) ?? []),
  )
}
function closeDialog() {
  void dismiss(() => {
    if (result.value) finish()
    else if (bulkMode.value && job.value?.kind === 'BULK_IMPORT')
      emit('saved', accumulatedIds.value)
    else void cancelAndReset(true)
  })
}
defineExpose({
  focusAddress: () => deviceForm.value?.focusAddress(),
  showMethods: computed(
    () =>
      (step.value === 0 || showDeviceForm.value) &&
      !editingConnection.value &&
      !platformConnection.value &&
      !deviceForm.value?.saved,
  ),
  methodsLocked: computed(() => busy.value || createFrozen.value || !!deviceForm.value?.locked),
  wide: computed(
    () =>
      step.value > 0 ||
      !!platformConnection.value ||
      bulkMode.value ||
      editingConnection.value ||
      !!deviceForm.value?.placing,
  ),
})
groupId.value = props.initialGroupId ?? null
const addressMode = computed(() => props.mode === 'stream')
const singleDevice = computed(() => {
  const cameras = result.value?.cameras
  return cameras?.length && cameras.every((c) => c.deviceId === cameras[0]!.deviceId)
    ? cameras[0]
    : undefined
})
const playableCamera = ref<string | null>(null)
watch(
  () => (props.canPreview ? singleDevice.value?.deviceId : undefined),
  async (deviceId, _previous, onCleanup) => {
    playableCamera.value = null
    if (!deviceId) return
    let active = true
    onCleanup(() => {
      active = false
    })
    try {
      const enabled = await getChannelsForDevice(deviceId, {
        page: 1,
        size: 1,
        lifecycle: 'ENABLED',
      })
      if (active) playableCamera.value = enabled.items[0]?.channelId ?? null
    } catch {
      // The completed import remains available when the optional preview lookup fails.
    }
  },
)
function retryBulk(value: AccessJob) {
  if (!value.sourceId || !value.sourceVersion) return
  bulkMode.value = false
  void restartFromSource(value)
}
</script>

<template>
  <CameraDialogFrame
    :embedded="embedded"
    :model-value="true"
    :title="
      adding
        ? '添加相机'
        : mode === 'platform'
          ? '平台目录导入'
          : addressMode
            ? '按视频流地址登记'
            : '读取设备信息'
    "
    :width="
      platformConnection || step > 0 || bulkMode
        ? mode === 'platform'
          ? 'min(1120px, calc(100vw - 32px))'
          : 'min(1040px, calc(100vw - 32px))'
        : 'min(920px, calc(100vw - 32px))'
    "
    top="6vh"
    destroy-on-close
    :close-on-click-modal="!blocked"
    :close-on-press-escape="!blocked"
    :show-close="!blocked"
    :before-close="closeDialog"
    class="camera-access-dialog"
  >
    <DeviceAddForm
      v-if="addingDevice"
      :active="showDeviceForm"
      :failed-job="job?.status === 'FAILED' ? job : null"
      ref="deviceForm"
      v-model="connection"
      v-model:group-id="groupId"
      :options="options"
      :reading="busy"
      :loading="loading"
      :read-pending="createFrozen"
      :error="error"
      :from-search="!!preset"
      :initial-continue="initialContinue"
      :storage-ready="storageReady"
      @editing="editingConnection = $event"
      @read="start()"
      @next="emit('next', groupId)"
      @reload="loadOptions"
      @close="emit('close')"
      @saved="emit('saved', $event)"
    />
    <BulkImportPanel
      v-if="bulkMode && job"
      :initial-job="job"
      :group-id="groupId"
      @job="job = $event"
      @back="bulkMode = false"
      @close="emit('saved', [])"
      @retry="retryBulk"
      @starting="detachJob"
    />
    <template v-else-if="!showDeviceForm">
      <div
        class="access-layout"
        :class="{
          'with-directory': !!platformConnection && !impact && !result,
          'is-centered-stage': step === 0 && !platformConnection && !editingConnection,
        }"
      >
        <PlatformDirectory
          v-if="platformConnection && !impact && !result"
          :connection="platformConnection"
          :disabled="busy || running || createFrozen || importFrozen"
          :selected="region?.indexCode"
          @select="selectRegion"
          @state="directoryState = $event"
        />
        <div class="access-content">
          <ol v-if="step > 0 || !adding" class="wizard-steps" aria-label="添加进度">
            <li :class="{ current: step === 0, complete: step > 0 }">
              <span class="step-index" aria-hidden="true">{{ step > 0 ? '✓' : '1' }}</span>
              <span>{{
                mode === 'platform' ? '连接平台' : addressMode ? '填写地址' : '连接设备'
              }}</span>
            </li>
            <li class="step-divider" aria-hidden="true" />
            <li :class="{ current: step === 1, complete: step > 1 }">
              <span class="step-index" aria-hidden="true">{{ step > 1 ? '✓' : '2' }}</span>
              <span>{{ addressMode ? '确认码流' : '选择通道' }}</span>
            </li>
            <li class="step-divider" aria-hidden="true" />
            <li :class="{ current: step >= 2 }">
              <span class="step-index" aria-hidden="true">3</span>
              <span>确认导入</span>
            </li>
          </ol>
          <RequestError
            v-if="!createFrozen && !importFrozen"
            :compact="adding || !!preset"
            :error="error"
            :action="region && step === 0 ? '加载本页相机' : '读取相机信息'"
          />
          <ElAlert
            v-if="targetCamera"
            type="info"
            :closable="false"
            :title="`为“${targetCamera.name}”选择一个对应通道。`"
          />
          <p v-if="loading" role="status">正在加载可用的添加方式…</p>
          <template v-else-if="options && !options.ready">
            <ElAlert
              type="warning"
              :closable="false"
              :title="
                options.networkPolicies.length
                  ? '暂时无法保存相机连接，请联系管理员。'
                  : '尚未配置接入网络，请联系系统管理员。'
              "
            />
            <details class="operations-note">
              <summary>配置诊断</summary>
              <ul>
                <li v-for="item in options.diagnostics" :key="item">{{ item }}</li>
              </ul>
            </details>
          </template>
          <p v-else-if="options && !options.methods.length" role="status">
            当前服务没有可用的此类接入方式。
          </p>
          <template v-else-if="step === 0 && options">
            <ElAlert
              v-if="createFrozen && !region && !busy"
              type="warning"
              :closable="false"
              :title="
                mode === 'platform'
                  ? '暂时无法确认连接是否已保存，请继续上次操作。'
                  : '暂时没收到读取结果，请继续上次操作。'
              "
            />
            <ConnectionForm
              v-if="!platformConnection"
              v-model="connection"
              :options="options"
              :disabled="busy || createFrozen"
              @editing="editingConnection = $event"
            />
            <p v-else-if="region" class="directory-empty" role="status">
              {{ region.name }}{{ includeSubRegions ? '（包含下级区域）' : '' }} · 第
              {{ pageNumber }} 页
              <span v-if="busy"> · 正在读取目录…</span>
              <span v-else-if="createFrozen"> · 暂时没收到本页相机列表。</span>
            </p>
            <p v-else-if="directoryState === 'ready'" class="directory-empty">
              选择左侧区域后查看相机
            </p>
          </template>
          <template v-else-if="result">
            <div class="import-result">
              <ElTag type="success" effect="plain">导入已完成</ElTag>
              <h3>
                新增 {{ result.createdDeviceCount }} 台设备，复用 {{ result.reusedDeviceCount }} 台
              </h3>
              <p>新增 {{ result.createdCount }} 路通道，复用 {{ result.existingCount }} 路</p>
            </div>
            <ElTable :data="result.cameras" border row-key="channelId"
              ><ElTableColumn label="通道 ID" prop="channelId" min-width="200" /><ElTableColumn
                label="结果"
                min-width="140"
                ><template #default="{ row }">{{
                  row.status === 'CREATED' ? '新增通道' : '复用通道'
                }}</template></ElTableColumn
              ></ElTable
            >
          </template>
          <template v-else-if="impact">
            <div class="import-review">
              <h3>确认导入 {{ impact.deviceCount }} 台相机</h3>
              <p>已选 {{ impact.selectedChannelCount }} 路通道</p>
              <dl>
                <dt>新设备分组</dt>
                <dd>{{ impact.groupPath || '待归档' }}</dd>
                <dt>授权影响</dt>
                <dd>{{ impact.affectedUserCount }} 个账户</dd>
              </dl>
            </div>
            <ElAlert
              v-if="importFrozen && !busy"
              type="warning"
              :closable="false"
              title="暂时无法确认导入结果，请继续上次导入。"
            />
          </template>
          <template v-else-if="job">
            <header v-if="region" class="region-heading">
              <strong>{{ region.name }}</strong>
              <ElCheckbox
                :model-value="includeSubRegions"
                :disabled="busy || running || createFrozen || importFrozen"
                @change="changePage(1, region, $event === true)"
                >包含下级区域</ElCheckbox
              >
            </header>
            <div class="job-heading">
              <strong>{{ accessMethodLabel(job.method, options?.adapters) }}</strong
              ><ElTag
                :type="
                  job.status === 'FAILED' ? 'danger' : job.status === 'PARTIAL' ? 'warning' : 'info'
                "
                effect="plain"
                >{{ accessJobLabel(job) }}</ElTag
              ><span>有效至 {{ formatDateTime(job.expiresAt) }}</span>
            </div>
            <AccessJobDiagnostic :job="job" :compact="adding || !!preset" />
            <ElAlert
              v-for="warning in job.warnings.filter(
                (code) =>
                  ![
                    'RTSP_CONFIGURATION_ONLY',
                    'STREAM_CONFIGURATION_ONLY',
                    'PLATFORM_DIRECTORY_ONLY',
                  ].includes(code),
              )"
              :key="warning"
              type="warning"
              :closable="false"
              :title="accessWarningLabel(warning)"
            />
            <ElAlert
              v-if="job.status === 'PARTIAL'"
              type="warning"
              :closable="false"
              title="目录不完整，可导入当前已获取的通道。"
            />
            <p v-if="running" role="status">正在读取目录…</p>
            <p v-if="paused && !error">自动更新已暂停，请点击“刷新状态”。</p>
            <ElDescriptions v-if="job.device" border :column="2" class="device-summary"
              ><ElDescriptionsItem label="设备名称">{{
                job.device.name || '未获取'
              }}</ElDescriptionsItem
              ><ElDescriptionsItem label="厂商">{{
                job.device.manufacturer || '未获取'
              }}</ElDescriptionsItem
              ><ElDescriptionsItem label="型号">{{
                job.device.model || '未获取'
              }}</ElDescriptionsItem
              ><ElDescriptionsItem label="固件版本">{{
                job.device.firmware || '未获取'
              }}</ElDescriptionsItem
              ><ElDescriptionsItem label="序列号">{{
                job.device.serialNumber || '未获取'
              }}</ElDescriptionsItem></ElDescriptions
            >
            <template v-if="selectable"
              ><CandidateSelection
                v-model="selections"
                :candidates="job.candidates"
                :disabled="busy"
                :single="!!targetCamera"
                :allow-mapping="!!targetCamera?.deviceId"
                :address-only="addressMode"
                :collapse-profiles="mode === 'device'"
                :compact="mode === 'platform'" /><ElForm
                v-if="!targetCamera"
                label-position="right"
                label-width="var(--camera-label-width, 88px)"
                class="destination-form"
              >
                <ElFormItem label="保存到分组">
                  <div class="destination-control">
                    <GroupSelect
                      v-model="groupId"
                      :compact="adding || !!preset"
                      clearable
                      :disabled="busy"
                    />
                  </div> </ElFormItem></ElForm
            ></template>
          </template>
          <div
            v-if="mode === 'platform' && job?.page && !running && !impact"
            class="catalog-pagination"
          >
            <span>
              第 {{ job.page.pageNumber }} 页
              <template v-if="job.page.total != null">· 共 {{ job.page.total }} 个资源</template>
            </span>
            <ElButton
              :disabled="busy || createFrozen || importFrozen || pageNumber <= 1"
              @click="changePage(pageNumber - 1)"
              >上一页</ElButton
            >
            <ElButton
              :disabled="busy || createFrozen || importFrozen || !job.page.hasMore"
              @click="changePage(pageNumber + 1)"
              >下一页</ElButton
            >
            <span
              v-if="selections.length && !result && (pageNumber > 1 || job.page.hasMore)"
              role="status"
            >
              翻页会清空已选的 {{ selections.length }} 项
            </span>
          </div>
        </div>
      </div>
    </template>
    <template v-if="!showDeviceForm && !editingConnection && !bulkMode" #footer>
      <ElButton v-if="region && step === 0 && !busy" type="primary" @click="start()"
        >重新加载本页相机</ElButton
      >
      <template v-if="result">
        <ElButton
          v-if="(adding || preset) && singleDevice"
          @click="emit('detail', singleDevice.deviceId, singleDevice.channelId)"
          >查看设备</ElButton
        >
        <ElButton v-if="playableCamera" :disabled="busy" @click="emit('preview', playableCamera)">
          预览
        </ElButton>
        <ElButton
          :type="adding || preset ? undefined : 'primary'"
          :disabled="busy || createFrozen"
          @click="finish"
          >完成</ElButton
        >
        <ElButton
          v-if="adding || preset"
          type="primary"
          :disabled="busy || createFrozen"
          @click="emit('next', groupId)"
          >{{ preset ? '返回搜索结果' : '录入下一台' }}</ElButton
        >
      </template>
      <template v-else>
        <ElButton
          :disabled="busy || importFrozen || (createFrozen && step > 0)"
          @click="cancelAndReset(true)"
          >{{ running ? '取消读取并关闭' : preset ? '返回搜索结果' : '关闭' }}</ElButton
        >
        <ElButton v-if="!options || !options.ready" :loading="loading" @click="loadOptions"
          >重新检查</ElButton
        >
        <ElButton
          v-else-if="step === 0 && !platformConnection"
          type="primary"
          :loading="busy"
          :disabled="loading || !options.methods.includes(connection.method)"
          @click="start()"
          >{{
            createFrozen
              ? '继续上次操作'
              : addressMode
                ? '解析视频地址'
                : mode === 'platform'
                  ? connection.reuse
                    ? '打开平台目录'
                    : '保存密钥并打开目录'
                  : '读取设备信息'
          }}</ElButton
        >
        <template v-else-if="impact"
          ><ElButton :disabled="busy || importFrozen" @click="reviseSelection">返回选择</ElButton
          ><ElButton type="primary" :loading="busy" @click="confirmImport">{{
            importFrozen ? '继续上次导入' : '确认导入'
          }}</ElButton></template
        >
        <template v-else
          ><ElButton :disabled="busy || createFrozen" @click="cancelAndReset()">{{
            addingDevice
              ? '返回设备资料'
              : platformConnection && !region
                ? '返回连接设置'
                : '重新连接'
          }}</ElButton
          ><ElButton
            v-if="running || paused"
            :loading="refreshing"
            :disabled="busy"
            @click="refreshJob"
            >刷新状态</ElButton
          ><ElButton
            v-if="canBulkImport"
            type="primary"
            plain
            :disabled="busy || createFrozen"
            @click="bulkMode = canBulkImport && !busy && !createFrozen"
            >导入当前区域全部相机</ElButton
          ><ElButton
            v-if="selectable"
            type="primary"
            :loading="busy"
            :disabled="createFrozen || !selections.length"
            @click="preview"
            >查看导入影响</ElButton
          ></template
        >
      </template>
    </template>
  </CameraDialogFrame>
</template>

<style scoped>
.access-layout.with-directory {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 20px;
}
.access-layout.is-centered-stage {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
}
.access-layout.is-centered-stage > .access-content {
  width: 100%;
  margin: auto 0;
}
.access-content {
  min-width: 0;
}
.region-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.directory-empty {
  padding: 80px 16px;
  text-align: center;
  color: var(--el-text-color-secondary);
}
@media (max-width: 760px) {
  .access-layout.with-directory {
    grid-template-columns: 1fr;
  }
}
.catalog-pagination {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin: 18px 0;
  color: var(--el-text-color-secondary);
}
.catalog-pagination :deep(.el-button + .el-button) {
  margin-left: 0;
}
.catalog-pagination [role='status'] {
  color: var(--sf-text-regular);
}
.wizard-steps {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 0 0 14px;
  margin: 0 0 18px;
  list-style: none;
  border-bottom: 1px solid var(--sf-border);
  font-size: var(--sf-fs-sub);
}
.wizard-steps li:not(.step-divider) {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--sf-text-muted);
}
.step-index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--sf-surface-muted);
  color: var(--sf-text-muted);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.step-divider {
  width: 24px;
  height: 1px;
  background: var(--sf-border-strong);
}
.wizard-steps .current {
  color: var(--sf-primary);
  font-weight: 600;
}
.wizard-steps .current .step-index {
  background: var(--sf-primary);
  color: #ffffff;
}
.wizard-steps .complete {
  color: var(--sf-text-regular);
}
.wizard-steps .complete .step-index {
  background: var(--sf-success-soft);
  color: var(--sf-success);
}
.operations-note {
  margin-top: 16px;
  color: var(--sf-text-secondary);
}
.job-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 16px;
}
.job-heading > span:last-child,
.field-note {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.device-summary,
.destination-form {
  margin: 18px 0;
}
.destination-control {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}
.destination-control > :first-child {
  flex: 1;
  min-width: 0;
}
.import-review,
.import-result {
  line-height: 1.7;
}
.import-review dl {
  display: grid;
  grid-template-columns: 100px 1fr;
  gap: 10px;
  padding: 16px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
}
.import-review dd {
  margin: 0;
}
.import-result {
  margin-bottom: 20px;
}
</style>
