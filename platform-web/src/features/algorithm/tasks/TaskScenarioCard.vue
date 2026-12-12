<script setup lang="ts">
import { computed } from 'vue'
import {
  ElAlert,
  ElButton,
  ElIcon,
  ElInputNumber,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTag,
} from 'element-plus'
import { ArrowDown, ArrowRight, Delete, WarningFilled } from '@element-plus/icons-vue'
import ExtraParameterEditor from '../ExtraParameterEditor.vue'
import ParameterFields from '../ParameterFields.vue'
import EvidenceFields from './EvidenceFields.vue'
import {
  recordingHint,
  samplingBounds,
  type Binding,
  type Evidence,
  type Sampling,
  type Scene,
} from './model'
import { trackingWarning, type TrackingRequirement } from './scenarioTracking'
import { advancedOverrideCount, hasScenarioOverrides, scenarioSummary } from './taskEditorHelpers'

const item = defineModel<Binding>('binding', { required: true })

const props = defineProps<{
  index: number
  scene?: Scene
  tracking?: TrackingRequirement
  expanded: boolean
  canvasActive: boolean
  advancedOpen: boolean
  draftSampling: Sampling
  draftEvidence: Evidence
}>()

const emit = defineEmits<{
  toggleExpand: []
  remove: []
  setRegionMode: [mode: Binding['regionMode']]
  focusCanvas: []
  toggleAdvanced: []
}>()

function sceneTitle(): string {
  return props.scene?.name || '检测场景 ' + (props.index + 1)
}

const warning = computed(() => trackingWarning(item.value, props.scene, props.tracking))
</script>

<template>
  <article class="scenario-card" :class="{ 'is-canvas-active': canvasActive }">
    <header class="scenario-card__head" @click="emit('toggleExpand')">
      <div class="scenario-card__title-wrap">
        <span class="scenario-index">{{ index + 1 }}</span>
        <div class="scenario-card__titles">
          <div class="scenario-card__name-row">
            <span class="scenario-card__name">{{ sceneTitle() }}</span>
            <ElTag v-if="scene?.enabled === false" type="info" size="small">已停用</ElTag>
            <ElTag v-if="hasScenarioOverrides(item)" size="small" type="primary" effect="plain">
              已修改设置
            </ElTag>
            <ElTag v-if="canvasActive" size="small" type="primary" effect="light">画区中</ElTag>
            <ElTag
              v-else-if="item.regionMode === 'CUSTOM' && !item.regions.length"
              size="small"
              type="warning"
              effect="plain"
            >
              待画区
            </ElTag>
          </div>
          <span v-if="!expanded" class="scenario-card__summary">
            {{ scenarioSummary(item, scene) }}
          </span>
        </div>
      </div>

      <div class="scenario-card__head-actions">
        <ElButton
          text
          type="danger"
          size="small"
          :icon="Delete"
          aria-label="移除场景"
          @click.stop="emit('remove')"
        />
        <ElIcon class="expand-chevron">
          <ArrowDown v-if="expanded" />
          <ArrowRight v-else />
        </ElIcon>
      </div>
    </header>

    <ElAlert v-if="warning" type="warning" :title="warning" show-icon :closable="false" />

    <div v-if="expanded" class="scenario-card__body">
      <div class="scenario-block">
        <ParameterFields
          :defaults="scene?.defaults"
          :values="item"
          task
          default-label="场景默认"
          @change="Object.assign(item, $event)"
        />
        <ExtraParameterEditor
          task
          :definitions="scene?.defaults?.extras ?? []"
          :values="item.extraOverrides"
          @overrides="item.extraOverrides = $event"
        />
      </div>

      <div class="form-cell scenario-divider">
        <label class="form-cell__label">
          <span>检测范围</span>
        </label>
        <ElRadioGroup
          :model-value="item.regionMode"
          size="small"
          class="region-mode-group"
          @update:model-value="emit('setRegionMode', $event as Binding['regionMode'])"
        >
          <ElRadioButton value="INHERIT">共用区域</ElRadioButton>
          <ElRadioButton value="FULL">全画面</ElRadioButton>
          <ElRadioButton value="CUSTOM">单独画区</ElRadioButton>
        </ElRadioGroup>

        <div v-if="item.regionMode === 'CUSTOM'" class="custom-region-tip">
          <template v-if="item.regions.length">
            <span>已画 {{ item.regions.length }} 个区域</span>
            <ElButton
              v-if="!canvasActive"
              link
              type="primary"
              size="small"
              @click="emit('focusCanvas')"
            >
              去修改
            </ElButton>
          </template>
          <template v-else>
            <span class="is-warn">
              <ElIcon><WarningFilled /></ElIcon>
              请在左侧画面绘制区域
            </span>
            <ElButton
              v-if="!canvasActive"
              link
              type="primary"
              size="small"
              @click="emit('focusCanvas')"
            >
              去画区
            </ElButton>
          </template>
        </div>
      </div>

      <div class="advanced-fold">
        <button type="button" class="advanced-fold__trigger" @click="emit('toggleAdvanced')">
          <span class="advanced-fold__title">
            <span>高级选项</span>
            <ElTag
              v-if="advancedOverrideCount(item) > 0"
              size="small"
              type="primary"
              effect="plain"
            >
              已单独设置 {{ advancedOverrideCount(item) }} 项
            </ElTag>
          </span>
          <ElIcon class="advanced-fold__arrow">
            <ArrowDown v-if="advancedOpen" />
            <ArrowRight v-else />
          </ElIcon>
        </button>

        <div v-if="advancedOpen" class="advanced-fold__body">
          <div class="inline-setting-row">
            <label class="inline-setting-row__label">每秒跟踪帧数</label>
            <ElInputNumber
              v-model="item.trackFps"
              :min="0"
              :max="120"
              controls-position="right"
              class="compact-number-input"
            />
          </div>

          <div class="override-block">
            <div class="override-block__head">
              <span>独立分析频率</span>
              <ElSwitch
                :model-value="!!item.sampling"
                size="small"
                @update:model-value="item.sampling = $event ? { ...draftSampling } : null"
              />
            </div>
            <div v-if="item.sampling" class="override-sampling">
              <ElSelect v-model="item.sampling.mode">
                <ElOption value="FPS" label="每秒帧数" />
                <ElOption value="EVERY_N_SECONDS" label="每 N 秒一帧" />
              </ElSelect>
              <ElInputNumber
                v-model="item.sampling.value"
                v-bind="samplingBounds[item.sampling.mode]"
                controls-position="right"
              />
            </div>
          </div>

          <div class="override-block">
            <div class="override-block__head">
              <span>单独设置图片与录像</span>
              <ElSwitch
                :model-value="!!item.evidence"
                size="small"
                @update:model-value="item.evidence = $event ? { ...draftEvidence } : null"
              />
            </div>
            <EvidenceFields v-if="item.evidence" v-model="item.evidence" />
            <span v-else class="sf-section-sub"
              >沿用任务设置。{{ recordingHint(draftEvidence) }}</span
            >
          </div>
        </div>
      </div>
    </div>
  </article>
</template>

<style scoped>
.scenario-card {
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface);
  overflow: hidden;
}

.scenario-card.is-canvas-active {
  border-color: var(--sf-primary);
}

.scenario-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  background: var(--sf-surface-subtle);
  cursor: pointer;
  user-select: none;
}

.scenario-card.is-canvas-active .scenario-card__head {
  background: var(--sf-primary-soft);
}

.scenario-card__title-wrap {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.scenario-index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 22px;
  padding: 0 6px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  font-size: 11px;
  font-weight: 600;
  color: var(--sf-text-secondary);
  flex-shrink: 0;
}

.scenario-card__titles {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.scenario-card__name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.scenario-card__name {
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.scenario-card__summary {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.scenario-card__head-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.expand-chevron {
  color: var(--sf-text-secondary);
}

.scenario-card__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  border-top: 1px solid var(--sf-border-light);
}

.scenario-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.scenario-divider {
  padding-top: 12px;
  border-top: 1px solid var(--sf-border-light);
}

.form-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.form-cell__label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.region-mode-group {
  display: flex;
  width: 100%;
}

.region-mode-group :deep(.el-radio-button) {
  flex: 1;
}

.region-mode-group :deep(.el-radio-button__inner) {
  width: 100%;
}

.custom-region-tip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
  padding: 7px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.custom-region-tip .is-warn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--sf-warning);
  font-weight: 500;
}

.advanced-fold {
  border-top: 1px solid var(--sf-border-light);
  padding-top: 10px;
}

.advanced-fold__trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  cursor: pointer;
}

.advanced-fold__trigger:hover {
  color: var(--sf-primary);
}

.advanced-fold__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.advanced-fold__body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 10px;
  padding: 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
}

.inline-setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.inline-setting-row__label {
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.compact-number-input {
  width: 132px;
  flex-shrink: 0;
}

.override-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

.override-block__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.override-sampling {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 132px;
  gap: 10px;
}

.override-sampling :deep(.el-input-number) {
  width: 100%;
}
</style>
