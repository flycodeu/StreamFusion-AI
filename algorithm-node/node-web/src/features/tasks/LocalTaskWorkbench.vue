<script setup lang="ts">
import {
  ElAlert,
  ElButton,
  ElEmpty,
  ElIcon,
  ElInput,
  ElOption,
  ElSelect,
  ElSwitch,
  ElTabPane,
  ElTabs,
  ElTag,
} from 'element-plus'
import { Check, Close, UploadFilled, VideoCamera } from '@element-plus/icons-vue'
import LocalPreviewEvidenceTab from './LocalPreviewEvidenceTab.vue'
import LocalScenarioCard from './LocalScenarioCard.vue'
import LocalSchedulePanel from './LocalSchedulePanel.vue'
import RegionCanvas from './RegionCanvas.vue'
import { scenarioNameOnly, type CatalogResponse, type LocalTaskItem } from './localTypes'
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
  probeError,
  uploading,
  saving,
  formError,
  formNotice,
  activeTab,
  expandedId,
  canvasScope,
  canvasHighlight,
  fileInputRef,
  sourceInputRef,
  scenarioOptions,
  scenarioBindingCounts,
  hasScenarioAlerts,
  resolutionKey,
  previewResKey,
  sourceReady,
  isFileSourceMode,
  activeRegions,
  referenceRegions,
  scopeOptions,
  canvasReadonlyMessage,
  scheduleModeLabel,
  updateCustomWidth,
  updateCustomHeight,
  addScenarioByCode,
  removeBinding,
  setScenarioRegionMode,
  focusScenarioCanvas,
  formatBytes,
  triggerFileSelect,
  handlePickSource,
  handleFilePicked,
  runProbe,
  submit,
} = useLocalTaskForm(props, emit)

function bindFileInput(el: unknown): void {
  fileInputRef.value = el as HTMLInputElement | null
}

function bindSourceInput(el: unknown): void {
  sourceInputRef.value = el as { focus?: () => void } | null
}

function handleAddScenarioSelect(val: unknown): void {
  if (typeof val === 'string' && val) {
    addScenarioByCode(val)
  }
}
</script>

<template>
  <div class="workbench">
    <header class="workbench__header">
      <div class="workbench__title-group">
        <ElButton :disabled="saving" :icon="Close" text @click="emit('close')">关闭</ElButton>
        <span class="header-sep" aria-hidden="true" />
        <h2 class="workbench__title">
          {{ editingTask ? '编辑任务' : '新增任务' }}
        </h2>
        <ElTag
          v-if="editingTask"
          size="small"
          :type="editingTask.desiredState === 'RUNNING' ? 'success' : 'info'"
          effect="plain"
        >
          {{ editingTask.desiredState === 'RUNNING' ? '期望运行' : '已停止' }}
        </ElTag>
        <ElTag v-else size="small" type="warning" effect="plain">草稿</ElTag>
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
        <label class="auto-name-switch">
          <ElSwitch v-model="autoName" size="small" />
          <span>自动命名</span>
        </label>
      </div>

      <div class="workbench__actions">
        <div class="readiness-pills">
          <span class="readiness-pill" :class="{ 'is-ready': sourceReady }">
            <ElIcon v-if="sourceReady"><Check /></ElIcon>
            <span>{{ sourceReady ? '源已就绪' : '未选视频源' }}</span>
          </span>
          <span class="readiness-pill" :class="{ 'is-ready': config.scenarios.length > 0 }">
            <span>场景 {{ config.scenarios.length }}</span>
          </span>
        </div>
        <ElButton :loading="saving" @click="submit(false)">
          {{ editingTask ? '保存修改' : '保存草稿' }}
        </ElButton>
        <ElButton type="primary" :loading="saving" @click="submit(true)">保存并启动</ElButton>
      </div>
    </header>

    <div class="workbench__body">
      <section class="workbench__canvas-pane">
        <div class="source-card">
          <div class="source-row">
            <div class="source-field source-field--type">
              <span class="source-field__label">视频来源</span>
              <ElSelect v-model="sourceMode" class="source-type-select" aria-label="视频来源类型">
                <ElOption value="RTSP" label="RTSP 视频流" />
                <ElOption value="UPLOAD" label="上传视频文件" />
                <ElOption value="PATH" label="节点本地路径" />
              </ElSelect>
            </div>

            <div v-if="sourceMode === 'UPLOAD'" class="source-field source-field--input">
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
                :icon="UploadFilled"
                :loading="uploading"
                @click="triggerFileSelect"
              >
                {{ uploading ? '上传并探测中…' : uploadedInfo ? '更换视频' : '选择本地视频上传' }}
              </ElButton>
              <span v-if="uploadedInfo" class="upload-meta sf-mono" :title="uploadedInfo.fileName">
                {{ uploadedInfo.fileName }}（{{ formatBytes(uploadedInfo.sizeBytes) }}）
              </span>
              <span
                v-else-if="editingTask && editingTask.sourceType === 'FILE'"
                class="upload-meta sf-mono"
                :title="editingTask.sourceDisplay"
              >
                当前：{{ editingTask.sourceDisplay }}
              </span>
              <span v-else class="upload-hint">支持 MP4 / MKV / AVI / MOV / WEBM，最大 512 MB</span>
            </div>

            <div v-else class="source-field source-field--input">
              <ElInput
                :ref="bindSourceInput"
                v-model="sourceUrl"
                maxlength="2048"
                clearable
                :placeholder="
                  editingTask
                    ? `留空保持当前源（${editingTask.sourceDisplay}）`
                    : sourceMode === 'RTSP'
                      ? '输入 RTSP 地址，如 rtsp://用户:密码@192.168.1.10:554/stream'
                      : '输入算法节点本地文件路径，如 D:\\videos\\test.mp4'
                "
                @keyup.enter="runProbe()"
              />
            </div>

            <div class="source-row__actions">
              <ElButton :icon="VideoCamera" :loading="probing" @click="runProbe()">
                {{ probeResult ? '重新抓帧' : '测试并抓帧' }}
              </ElButton>
              <label v-if="isFileSourceMode" class="loop-toggle" title="视频文件播放结束后自动从头循环">
                <ElSwitch v-model="config.loopPlayback" size="small" />
                <span>播完循环</span>
              </label>
            </div>
          </div>
        </div>

        <RegionCanvas
          :video-url="activeVideoUrl"
          :image-data-url="probeResult?.imageDataUrl ?? null"
          :model-value="activeRegions"
          :scope-options="scopeOptions"
          :scope="canvasScope"
          :readonly-message="canvasReadonlyMessage"
          :reference-regions="referenceRegions"
          :frame-resolution="config.sourceResolution ?? config.referenceFrame"
          :source-ready="sourceReady"
          :source-mode="sourceMode"
          :probing="probing"
          :probe-error="probeError"
          :highlight="canvasHighlight"
          @update:model-value="(v) => (activeRegions = v)"
          @update:scope="(s) => (canvasScope = s)"
          @probe-request="runProbe()"
          @pick-source="handlePickSource"
        />
      </section>

      <aside class="workbench__config-pane">
        <div class="config-tabs-wrap">
          <ElTabs v-model="activeTab" class="workbench-tabs">
            <ElTabPane name="scenarios">
              <template #label>
                <span class="tab-label">
                  <span>检测场景</span>
                  <span v-if="config.scenarios.length" class="tab-count">
                    {{ config.scenarios.length }}
                  </span>
                  <span v-if="hasScenarioAlerts" class="tab-alert-dot" title="存在待画区场景" />
                </span>
              </template>

              <div class="tab-content">
                <div class="add-scene-row">
                  <ElSelect
                    :model-value="undefined"
                    placeholder="搜索并添加场景"
                    filterable
                    class="scene-picker-select"
                    @change="handleAddScenarioSelect"
                  >
                    <ElOption
                      v-for="sc in scenarioOptions"
                      :key="sc"
                      :value="sc"
                      :label="scenarioNameOnly(sc)"
                    >
                      <div class="scene-option">
                        <span class="scene-option__name">{{ scenarioNameOnly(sc) }}</span>
                        <div class="scene-option__right">
                          <ElTag
                            v-if="scenarioBindingCounts[sc]"
                            size="small"
                            type="info"
                            effect="plain"
                          >
                            已添加{{
                              scenarioBindingCounts[sc] > 1 ? ` ×${scenarioBindingCounts[sc]}` : ''
                            }}
                          </ElTag>
                          <span class="scene-option__code sf-mono">{{ sc }}</span>
                        </div>
                      </div>
                    </ElOption>
                  </ElSelect>
                </div>

                <ElAlert
                  v-if="!catalog.scenarios.length"
                  :title="
                    catalog.runtimeOnline
                      ? 'Runtime 未发现可用模型，可先保存草稿，启动前请安装对应模型。'
                      : 'Runtime 离线，可先保存草稿，启动前请确认模型可用。'
                  "
                  type="info"
                  :closable="false"
                  class="catalog-alert"
                />

                <div v-if="!config.scenarios.length" class="empty-scenes-guide">
                  <ElEmpty :image-size="48" description="暂未添加检测场景，请在上方选择添加" />
                </div>

                <div v-else class="scenario-list">
                  <LocalScenarioCard
                    v-for="(item, idx) in config.scenarios"
                    :key="item.taskScenarioId"
                    v-model:binding="config.scenarios[idx]"
                    :index="idx"
                    :expanded="expandedId === item.taskScenarioId"
                    :canvas-active="canvasScope === item.taskScenarioId"
                    :models="catalog.models"
                    :default-sampling="config.sampling"
                    :default-evidence="config.evidence"
                    @toggle-expand="
                      expandedId = expandedId === item.taskScenarioId ? null : item.taskScenarioId
                    "
                    @set-region-mode="(mode) => setScenarioRegionMode(item, mode)"
                    @focus-canvas="focusScenarioCanvas(item)"
                    @remove="removeBinding(idx)"
                  />
                </div>
              </div>
            </ElTabPane>

            <ElTabPane name="schedule">
              <template #label>
                <span class="tab-label">
                  <span>巡检与抽帧</span>
                  <ElTag
                    v-if="config.schedule.mode !== 'CONTINUOUS'"
                    size="small"
                    effect="plain"
                    type="info"
                  >
                    {{ scheduleModeLabel(config.schedule.mode) }}
                  </ElTag>
                </span>
              </template>
              <div class="tab-content">
                <LocalSchedulePanel v-model="config" />
              </div>
            </ElTabPane>

            <ElTabPane name="more">
              <template #label>
                <span class="tab-label">
                  <span>取证与运行</span>
                  <ElTag v-if="config.runMode === 'SHADOW'" size="small" effect="plain" type="info">
                    试运行
                  </ElTag>
                </span>
              </template>
              <div class="tab-content">
                <LocalPreviewEvidenceTab
                  v-model:config="config"
                  v-model:resolution-key="resolutionKey"
                  v-model:preview-res-key="previewResKey"
                  @update-custom-width="updateCustomWidth"
                  @update-custom-height="updateCustomHeight"
                />
              </div>
            </ElTabPane>
          </ElTabs>
        </div>

        <div v-if="formError || formNotice" class="config-alerts">
          <ElAlert
            v-if="formError"
            :title="formError"
            type="error"
            show-icon
            closable
            @close="formError = ''"
          />
          <ElAlert
            v-if="formNotice"
            :title="formNotice"
            type="warning"
            show-icon
            closable
            @close="formNotice = ''"
          />
        </div>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.workbench {
  display: flex;
  flex-direction: column;
  height: 100%;
  width: 100%;
  min-height: 0;
  overflow: hidden;
  background: var(--sf-bg-canvas);
}

.workbench__header {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  height: 60px;
  padding: 0 20px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
}

.workbench__title-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.header-sep {
  width: 1px;
  height: 16px;
  background: var(--sf-border);
}

.workbench__title {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.workbench__name-bar {
  flex: 1;
  min-width: 0;
  max-width: 460px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.workbench__name-label {
  flex-shrink: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.workbench__name-input {
  flex: 1;
  min-width: 140px;
}

.auto-name-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  white-space: nowrap;
  cursor: pointer;
}

.workbench__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.workbench__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.readiness-pills {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-right: 4px;
}

.readiness-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  color: var(--sf-text-secondary);
  font-size: 11px;
  font-weight: 500;
  white-space: nowrap;
}

.readiness-pill.is-ready {
  background: var(--sf-success-soft);
  border-color: var(--sf-success-border);
  color: var(--sf-success);
}

.workbench__body {
  flex: 1 1 0;
  min-height: 0;
  overflow: hidden;
  display: grid;
  grid-template-columns: minmax(0, 1fr) clamp(420px, 32vw, 520px);
}

.workbench__canvas-pane {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 20px;
}

.source-card {
  flex-shrink: 0;
  padding: 10px 14px;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
}

.source-row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}

.source-field {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.source-field--type {
  flex-shrink: 0;
}

.source-field--input {
  flex: 1 1 240px;
}

.source-field__label {
  flex-shrink: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
  white-space: nowrap;
}

.source-type-select {
  width: 132px;
}

.source-row__actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.loop-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  white-space: nowrap;
  cursor: pointer;
}

.upload-meta {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.upload-hint {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.workbench__config-pane {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  background: var(--sf-surface);
  border-left: 1px solid var(--sf-border);
}

.config-tabs-wrap {
  flex: 1 1 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.workbench-tabs {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.workbench-tabs :deep(.el-tabs__header) {
  flex-shrink: 0;
  margin: 0;
  padding: 4px 20px 0;
  background: var(--sf-surface);
}

.workbench-tabs :deep(.el-tabs__content) {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  font-size: 11px;
  font-weight: 600;
}

.tab-alert-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--sf-warning);
}

.tab-content {
  padding: 18px 20px 24px;
}

.add-scene-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.scene-picker-select {
  flex: 1;
  min-width: 0;
}

.scene-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.scene-option__name {
  color: var(--sf-text-primary);
}

.scene-option__right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.scene-option__code {
  color: var(--sf-text-muted);
}

.catalog-alert {
  margin-bottom: 14px;
}

.empty-scenes-guide {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 20px 12px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px dashed var(--sf-border);
}

.scenario-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.config-alerts {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 20px 14px;
  border-top: 1px solid var(--sf-border);
  background: var(--sf-surface);
}

@media (max-width: 1320px) {
  .workbench__header {
    gap: 12px;
    padding: 0 16px;
  }

  .workbench__name-bar {
    max-width: 380px;
  }
}

@media (max-width: 1240px) {
  .readiness-pills {
    display: none;
  }
}

@media (max-width: 1120px) {
  .workbench__header {
    height: auto;
    flex-wrap: wrap;
    padding: 12px 16px;
  }

  .workbench__name-bar {
    order: 3;
    max-width: none;
    width: 100%;
  }

  .workbench__body {
    grid-template-columns: minmax(0, 1fr);
    overflow-y: auto;
  }

  .workbench__canvas-pane {
    overflow: visible;
    padding: 14px 16px;
  }

  .workbench__config-pane {
    overflow: visible;
    border-left: 0;
    border-top: 1px solid var(--sf-border);
  }

  .workbench-tabs :deep(.el-tabs__content) {
    overflow: visible;
  }
}
</style>
