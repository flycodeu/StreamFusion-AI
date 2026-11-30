<script setup lang="ts">
import { accessJobLabel, accessMethodLabel } from '../camera-access/presentation'
import { computed, ref } from 'vue'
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
import CameraDialogFrame from './CameraDialogFrame.vue'
import RequestError from '../../components/feedback/RequestError.vue'
import HelpTip from '../../components/ui/HelpTip.vue'
import GroupSelect from '../camera-groups/GroupSelect.vue'
import ConnectionForm from '../camera-access/ConnectionForm.vue'
import CandidateSelection from '../camera-access/CandidateSelection.vue'
import BulkImportPanel from '../camera-access/BulkImportPanel.vue'
import PlatformDirectory from '../camera-access/PlatformDirectory.vue'
import type { AccessJob } from '../../api/camera-access/types'
import type { AccessMode, ExistingCameraTarget } from '../camera-access/useAccessWizard'
import { useAccessWizard } from '../camera-access/useAccessWizard'
import { accessWarningLabel } from '../camera-access/form'
import { formatDateTime } from '../../utils/dateTime'

const props = withDefaults(
  defineProps<{
    embedded?: boolean
    mode?: AccessMode
    initialConnection?: { sourceId: string; sourceVersion: string; method?: string }
    targetCamera?: ExistingCameraTarget
    initialGroupId?: string | null
    canPreview?: boolean
  }>(),
  { mode: 'device' },
)
const emit = defineEmits<{ close: []; saved: [cameraIds: string[]]; preview: [cameraId: string] }>()
const editingConnection = ref(false)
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
)
groupId.value = props.initialGroupId ?? null
const playableCamera = computed(() =>
  props.mode === 'rtsp' && props.canPreview && groupId.value && result.value?.cameras.length === 1
    ? result.value.cameras[0]?.channelId
    : null,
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
      mode === 'platform' ? '平台目录导入' : mode === 'rtsp' ? '按视频流地址登记' : '读取设备资料'
    "
    :width="
      mode === 'platform' ? 'min(1200px, calc(100vw - 32px))' : 'min(820px, calc(100vw - 32px))'
    "
    top="6vh"
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :show-close="false"
    class="camera-access-dialog"
  >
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
    <template v-else>
      <div
        class="access-layout"
        :class="{ 'with-directory': !!platformConnection && !impact && !result }"
      >
        <PlatformDirectory
          v-if="platformConnection && !impact && !result"
          :connection="platformConnection"
          :disabled="busy || running || createFrozen || importFrozen"
          :selected="region?.indexCode"
          @select="selectRegion"
        />
        <div class="access-content">
          <ol class="wizard-steps" aria-label="添加进度">
            <li :class="{ current: step === 0, complete: step > 0 }">
              1 {{ mode === 'platform' ? '连接平台' : mode === 'rtsp' ? '填写地址' : '连接设备' }}
            </li>
            <li :class="{ current: step === 1, complete: step > 1 }">
              2 {{ mode === 'rtsp' ? '确认码流' : '选择通道' }}
            </li>
            <li :class="{ current: step >= 2 }">3 确认导入</li>
          </ol>
          <RequestError :error="error" />
          <ElAlert
            v-if="targetCamera"
            type="info"
            :closable="false"
            :title="`为“${targetCamera.name}”选择一个对应通道。`"
          />
          <p v-if="loading" role="status">正在读取接入能力…</p>
          <template v-else-if="options && !options.ready">
            <ElAlert type="warning" :closable="false" title="接入配置未就绪，请联系系统管理员。" />
            <details class="operations-note">
              <summary>配置诊断</summary>
              <ul>
                <li v-for="item in options.diagnostics" :key="item">{{ item }}</li>
              </ul>
            </details>
          </template>
          <template v-else-if="step === 0 && options">
            <ElAlert
              v-if="createFrozen"
              type="warning"
              :closable="false"
              title="读取结果未确认，请重试。"
            />
            <ConnectionForm
              v-if="!platformConnection"
              v-model="connection"
              :options="options"
              :disabled="busy || createFrozen"
              @editing="editingConnection = $event"
            />
            <p v-else class="directory-empty">选择左侧区域后查看相机</p>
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
                  row.status === 'CREATED' ? '新建完成' : '匹配已有相机'
                }}</template></ElTableColumn
              ></ElTable
            >
          </template>
          <template v-else-if="impact">
            <div class="import-review">
              <h3>确认导入 {{ impact.cameraCount }} 个通道</h3>
              <dl>
                <dt>保存位置</dt>
                <dd>{{ impact.groupPath || '待归档' }}</dd>
                <dt>授权影响</dt>
                <dd>{{ impact.affectedUserCount }} 个账户</dd>
              </dl>
            </div>
            <ElAlert
              v-if="importFrozen"
              type="warning"
              :closable="false"
              title="导入结果未确认，请重试。"
            />
          </template>
          <template v-else-if="job">
            <header v-if="region" class="region-heading">
              <strong>{{ region.name }}</strong>
              <ElCheckbox
                v-model="includeSubRegions"
                :disabled="busy || running || createFrozen || importFrozen"
                @change="changePage(1)"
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
            <ElAlert
              v-if="job.diagnostic"
              type="error"
              :closable="false"
              :title="job.diagnostic.actionHint"
              :description="`诊断代码：${job.diagnostic.reasonCode} · 任务 ${job.jobId}`"
            />
            <p v-if="job.diagnostic" class="field-note">
              {{ job.diagnostic.occurredAt ? formatDateTime(job.diagnostic.occurredAt) : '' }}
              <span v-if="job.diagnostic.originTraceId"
                >请求标识：{{ job.diagnostic.originTraceId }}</span
              >
            </p>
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
            <p v-if="paused">自动刷新已暂停。</p>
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
                :address-only="mode === 'rtsp'"
                :compact="mode === 'platform'" /><ElForm
                v-if="!targetCamera"
                label-position="top"
                class="destination-form"
              >
                <ElFormItem label="保存到分组">
                  <div class="destination-control">
                    <GroupSelect v-model="groupId" clearable :disabled="busy" />
                    <HelpTip v-if="mode === 'rtsp'" content="保存后可预览视频。" label="预览说明" />
                  </div> </ElFormItem></ElForm
            ></template>
          </template>
          <div
            v-if="mode === 'platform' && job?.page && !running && !impact"
            class="catalog-pagination"
          >
            <span
              >第 {{ job.page.pageNumber }} 页<span v-if="job.page.total != null">
                · 共 {{ job.page.total }} 个资源</span
              >；选择仅对当前页生效。</span
            >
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
            <p v-if="selections.length && !result">翻页后清空本页选择。</p>
          </div>
        </div>
      </div>
    </template>
    <template v-if="!editingConnection && !bulkMode" #footer>
      <ElButton v-if="createFrozen && step > 0" type="primary" :loading="busy" @click="start()"
        >重试本页读取请求</ElButton
      >
      <template v-if="result">
        <ElButton v-if="playableCamera" :disabled="busy" @click="emit('preview', playableCamera)">
          试播
        </ElButton>
        <ElButton
          type="primary"
          :disabled="busy || createFrozen"
          @click="
            emit(
              'saved',
              accumulatedIds.length
                ? accumulatedIds
                : result.cameras.map((camera) => camera.channelId),
            )
          "
          >完成</ElButton
        ></template
      >
      <template v-else>
        <ElButton
          :disabled="busy || importFrozen || (createFrozen && step > 0)"
          @click="cancelAndReset(true)"
          >{{ running ? '取消读取并关闭' : '关闭' }}</ElButton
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
              ? '重试原读取请求'
              : mode === 'rtsp'
                ? '解析视频地址'
                : mode === 'platform'
                  ? connection.reuse
                    ? '打开平台目录'
                    : '保存密钥并打开目录'
                  : '读取设备'
          }}</ElButton
        >
        <template v-else-if="impact"
          ><ElButton :disabled="busy || importFrozen" @click="reviseSelection">返回选择</ElButton
          ><ElButton type="primary" :loading="busy" @click="confirmImport">{{
            importFrozen ? '重试原导入' : '确认导入'
          }}</ElButton></template
        >
        <template v-else
          ><ElButton :disabled="busy || createFrozen" @click="cancelAndReset()">重新连接</ElButton
          ><ElButton
            v-if="running || paused"
            :loading="refreshing"
            :disabled="busy"
            @click="refreshJob"
            >刷新状态</ElButton
          ><ElButton
            v-if="selectable"
            type="primary"
            :loading="busy"
            :disabled="createFrozen"
            @click="preview"
            >查看导入影响</ElButton
          ><ElButton
            v-if="!targetCamera && mode === 'platform' && selectable && job?.page?.pageNumber === 1"
            type="primary"
            :disabled="busy || createFrozen"
            @click="bulkMode = true"
            >导入当前区域全部相机</ElButton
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
.access-content {
  min-width: 0;
  min-height: min(320px, 50dvh);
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
  margin: 18px 0;
  color: var(--el-text-color-secondary);
}
.wizard-steps {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  padding: 0 0 14px;
  margin: 0 0 18px;
  list-style: none;
  border-bottom: 1px solid var(--sf-border-light);
  font-size: var(--sf-fs-sub);
}
.wizard-steps li {
  color: var(--sf-text-muted);
}
.wizard-steps .current {
  color: var(--sf-primary);
  font-weight: 600;
}
.wizard-steps .complete {
  color: var(--sf-text-regular);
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
