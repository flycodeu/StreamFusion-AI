<script setup lang="ts">
import {
  ElAlert,
  ElButton,
  ElIcon,
  ElInput,
  ElRadioButton,
  ElRadioGroup,
  ElSwitch,
  ElTabPane,
  ElTabs,
  ElTag,
} from 'element-plus'
import { ArrowLeft, Check, Plus, UploadFilled, VideoCamera } from '@element-plus/icons-vue'
import LocalPreviewEvidenceTab from './LocalPreviewEvidenceTab.vue'
import LocalScenarioCard from './LocalScenarioCard.vue'
import LocalSchedulePanel from './LocalSchedulePanel.vue'
import RegionCanvas from './RegionCanvas.vue'
import type { CatalogResponse, LocalTaskItem } from './localTypes'
import { useLocalTaskForm } from './useLocalTaskForm'

const props = defineProps<{
  editingTask: LocalTaskItem | null
  catalog: CatalogResponse
}>()

const emit = defineEmits<{
  close: []
  saved: []
}>()

const {
  name,
  autoName,
  sourceMode,
  sourceUrl,
  activeVideoUrl,
  uploadedInfo,
  config,
  probeResult,
  probing,
  uploading,
  saving,
  formError,
  formNotice,
  activeTab,
  expandedId,
  canvasScope,
  fileInputRef,
  scenarioOptions,
  resolutionKey,
  previewResKey,
  sourceReady,
  isFileSourceMode,
  activeRegions,
  referenceRegions,
  scopeOptions,
  canvasReadonlyMessage,
  updateCustomWidth,
  updateCustomHeight,
  addBinding,
  removeBinding,
  setScenarioRegionMode,
  formatBytes,
  triggerFileSelect,
  handleFilePicked,
  runProbe,
  handleCanvasCapture,
  submit,
} = useLocalTaskForm(props, emit)
function bindFileInput(el: unknown): void {
  fileInputRef.value = el as HTMLInputElement | null
}
</script>

<template>
  <div class="workbench">
    <header class="workbench__header">
      <div class="workbench__title-group">
        <ElButton :disabled="saving" :icon="ArrowLeft" text @click="emit('close')">返回任务列表</ElButton>
        <span class="header-sep" />
        <h2 class="workbench__title">
          {{ editingTask ? `编辑本地任务 · ${editingTask.name}` : '新建本地分析任务' }}
        </h2>
        <ElTag
          v-if="editingTask"
          size="small"
          :type="editingTask.desiredState === 'RUNNING' ? 'success' : 'info'"
          effect="plain"
        >
          {{ editingTask.desiredState === 'RUNNING' ? '期望运行' : '已停止' }}
        </ElTag>
      </div>

      <div class="workbench__name-bar">
        <span class="workbench__name-label">任务名称</span>
        <ElInput
          v-model="name"
          maxlength="128"
          placeholder="输入任务名称"
          class="workbench__name-input"
          @input="autoName = false"
        />
        <span class="auto-name-wrap">
          <span>自动命名</span>
          <ElSwitch v-model="autoName" size="small" />
        </span>
      </div>

      <div class="workbench__actions">
        <span class="readiness-pill" :class="{ 'is-ready': sourceReady }">
          <ElIcon v-if="sourceReady"><Check /></ElIcon>
          <span>{{ sourceReady ? '源已就绪' : '待填视频源' }}</span>
        </span>
        <span class="readiness-pill is-ready">场景 {{ config.scenarios.length }}</span>
        <ElButton :disabled="saving" @click="emit('close')">取消</ElButton>
        <ElButton :loading="saving" @click="submit(false)">仅保存</ElButton>
        <ElButton type="primary" :loading="saving" @click="submit(true)">保存并启动</ElButton>
      </div>
    </header>

    <ElAlert
      v-if="formError"
      :title="formError"
      type="error"
      show-icon
      :closable="false"
      class="workbench__banner"
    />
    <ElAlert
      v-if="formNotice"
      :title="formNotice"
      type="warning"
      show-icon
      :closable="false"
      class="workbench__banner"
    />

    <div class="workbench__body">
      <section class="workbench__canvas-pane">
        <div class="source-bar">
          <div class="source-bar__top">
            <ElRadioGroup v-model="sourceMode" size="small">
              <ElRadioButton value="RTSP">RTSP 视频流</ElRadioButton>
              <ElRadioButton value="UPLOAD">上传视频文件</ElRadioButton>
              <ElRadioButton value="PATH">节点本地路径</ElRadioButton>
            </ElRadioGroup>
            <div class="source-bar__meta">
              <span v-if="probeResult" class="probe-badge">
                <ElTag size="small" type="success" effect="plain">连通正常</ElTag>
                <span class="sf-mono">
                  {{ probeResult.width }}×{{ probeResult.height }} · {{ probeResult.codec }}
                  <template v-if="probeResult.fps"> · {{ probeResult.fps }} FPS</template>
                </span>
              </span>
              <div v-if="isFileSourceMode" class="file-loop-inline">
                <span>播完循环</span>
                <ElSwitch v-model="config.loopPlayback" size="small" />
              </div>
            </div>
          </div>

          <div v-if="sourceMode === 'UPLOAD'" class="source-input-row">
            <input
              :ref="bindFileInput"
              type="file"
              accept=".mp4,.mkv,.avi,.mov,.flv,.ts,.webm"
              style="display: none"
              @change="handleFilePicked"
            />
            <ElButton
              type="primary"
              plain
              size="small"
              :icon="UploadFilled"
              :loading="uploading"
              @click="triggerFileSelect"
            >
              {{ uploading ? '正在上传并探测...' : '选择本地视频上传' }}
            </ElButton>
            <span v-if="uploadedInfo" class="upload-meta sf-mono" :title="uploadedInfo.fileName">
              {{ uploadedInfo.fileName }}（{{ formatBytes(uploadedInfo.sizeBytes) }}）
            </span>
            <span
              v-else-if="editingTask && editingTask.sourceType === 'FILE'"
              class="upload-meta sf-mono"
              :title="editingTask.sourceDisplay"
            >
              当前文件：{{ editingTask.sourceDisplay }}（重新上传可替换）
            </span>
            <span v-else class="upload-hint">支持 MP4 / MKV / AVI / MOV / WEBM，最大 512 MB</span>
            <ElButton
              v-if="sourceReady"
              size="small"
              :icon="VideoCamera"
              :loading="probing"
              @click="runProbe"
            >
              抓帧底图
            </ElButton>
          </div>

          <div v-else class="source-input-row">
            <ElInput
              v-model="sourceUrl"
              size="small"
              maxlength="2048"
              :placeholder="
                editingTask
                  ? `留空保持当前源（${editingTask.sourceDisplay}）`
                  : sourceMode === 'RTSP'
                    ? 'rtsp://用户名:密码@192.168.1.10:554/Streaming/Channels/101'
                    : '输入算法节点服务器上的视频路径，例如 D:\\videos\\test.mp4'
              "
            />
            <ElButton size="small" :icon="VideoCamera" :loading="probing" @click="runProbe">
              测试并抓帧
            </ElButton>
          </div>
        </div>

        <div class="canvas-stage-wrap">
          <RegionCanvas
            :video-url="activeVideoUrl"
            :image-data-url="probeResult?.imageDataUrl ?? null"
            :model-value="activeRegions"
            :scope-options="scopeOptions"
            :scope="canvasScope"
            :readonly-message="canvasReadonlyMessage"
            :reference-regions="referenceRegions"
            :frame-resolution="config.sourceResolution ?? config.referenceFrame"
            @update:model-value="(v) => (activeRegions = v)"
            @update:scope="(s) => (canvasScope = s)"
            @capture-frame="handleCanvasCapture"
            @probe-request="runProbe"
          />
        </div>
      </section>

      <aside class="workbench__config-pane">
        <ElTabs v-model="activeTab" class="workbench-tabs">
          <ElTabPane name="scenarios">
            <template #label>
              <span>检测场景（{{ config.scenarios.length }}）</span>
            </template>
            <div class="tab-stack">
              <ElAlert
                v-if="!catalog.scenarios.length"
                :title="catalog.runtimeOnline
                  ? 'Runtime 未发现可用模型，可先保存草稿，启动前请安装对应模型。'
                  : 'Runtime 离线，可先保存草稿，启动前请确认模型可用。'"
                type="info"
                :closable="false"
              />
              <div class="tab-toolbar tab-toolbar--end">
                <ElButton size="small" :icon="Plus" @click="addBinding">添加场景</ElButton>
              </div>
              <LocalScenarioCard
                v-for="(item, idx) in config.scenarios"
                :key="item.taskScenarioId"
                v-model:binding="config.scenarios[idx]"
                :index="idx"
                :expanded="expandedId === item.taskScenarioId"
                :canvas-active="canvasScope === item.taskScenarioId"
                :can-remove="config.scenarios.length > 1"
                :scenario-options="scenarioOptions"
                :models="catalog.models"
                :default-sampling="config.sampling"
                :default-evidence="config.evidence"
                @toggle-expand="
                  expandedId = expandedId === item.taskScenarioId ? null : item.taskScenarioId
                "
                @set-region-mode="(mode) => setScenarioRegionMode(item, mode)"
                @focus-canvas="canvasScope = item.taskScenarioId"
                @remove="removeBinding(idx)"
              />
            </div>
          </ElTabPane>

          <ElTabPane name="schedule" label="采样与计划">
            <LocalSchedulePanel v-model="config" />
          </ElTabPane>

          <ElTabPane name="more" label="取证与实时预览">
            <LocalPreviewEvidenceTab
              v-model:config="config"
              v-model:resolution-key="resolutionKey"
              v-model:preview-res-key="previewResKey"
              @update-custom-width="updateCustomWidth"
              @update-custom-height="updateCustomHeight"
            />
          </ElTabPane>
        </ElTabs>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.workbench {
  height: 100%;
  width: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--sf-bg);
}

.workbench__header {
  height: 60px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 20px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
}

.workbench__title-group {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.header-sep {
  width: 1px;
  height: 18px;
  background: var(--sf-border);
}

.workbench__title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--sf-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.workbench__name-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 1 1 320px;
  max-width: 460px;
  min-width: 0;
}

.workbench__name-label {
  font-size: 12.5px;
  color: var(--sf-text-secondary);
  white-space: nowrap;
}

.workbench__name-input {
  flex: 1;
  min-width: 120px;
}

.auto-name-wrap {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--sf-text-secondary);
  white-space: nowrap;
}

.workbench__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.readiness-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 12px;
  background: var(--sf-surface-subtle);
  color: var(--sf-text-secondary);
  border: 1px solid var(--sf-border);
}

.readiness-pill.is-ready {
  color: var(--sf-primary);
  border-color: var(--sf-primary-soft);
  background: var(--sf-primary-soft);
}

.workbench__banner {
  flex-shrink: 0;
  border-radius: 0;
}

.workbench__body {
  flex: 1 1 0;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) clamp(420px, 34vw, 500px);
  overflow: hidden;
}

.workbench__canvas-pane {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 18px;
  min-height: 0;
  min-width: 0;
  overflow: hidden;
  background: var(--sf-surface-subtle);
}

.source-bar {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 14px;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
}

.source-bar__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.source-bar__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.probe-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.file-loop-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--sf-text-regular);
}

.source-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.upload-meta {
  font-size: 12px;
  color: var(--sf-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
}

.upload-hint {
  font-size: 12px;
  color: var(--sf-text-secondary);
  flex: 1;
}

.canvas-stage-wrap {
  flex: 1 1 0;
  min-height: 0;
  display: flex;
}

.workbench__config-pane {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
  overflow: hidden;
  background: var(--sf-surface);
  border-left: 1px solid var(--sf-border);
}

.workbench-tabs {
  flex: 1 1 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.workbench-tabs :deep(.el-tabs__header) {
  flex-shrink: 0;
  margin: 0;
  padding: 0 22px;
  border-bottom: 1px solid var(--sf-border-light);
}

.workbench-tabs :deep(.el-tabs__content) {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 18px 22px 28px;
}

.tab-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.tab-toolbar--end {
  justify-content: flex-end;
}

@media (max-width: 1120px) {
  .workbench__header {
    height: auto;
    flex-wrap: wrap;
    padding: 10px 14px;
  }

  .workbench__body {
    grid-template-columns: 1fr;
    grid-template-rows: minmax(360px, 52vh) minmax(0, 1fr);
  }

  .workbench__config-pane {
    border-left: 0;
    border-top: 1px solid var(--sf-border);
  }
}
</style>
