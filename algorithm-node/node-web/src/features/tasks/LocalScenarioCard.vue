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
  ElSlider,
  ElTag,
} from 'element-plus'
import { ArrowDown, ArrowRight, Delete, WarningFilled } from '@element-plus/icons-vue'
import ScenarioAdvancedParams from './ScenarioAdvancedParams.vue'
import {
  formatDurationHint,
  scenarioNameOnly,
  type CatalogModel,
  type EvidenceConfig,
  type LocalScenarioBinding,
  type SamplingConfig,
} from './localTypes'

const item = defineModel<LocalScenarioBinding>('binding', { required: true })

const props = defineProps<{
  index: number
  expanded: boolean
  canvasActive: boolean
  models: CatalogModel[]
  defaultSampling: SamplingConfig
  defaultEvidence: EvidenceConfig
}>()

const emit = defineEmits<{
  toggleExpand: []
  remove: []
  setRegionMode: [mode: LocalScenarioBinding['regionMode']]
  focusCanvas: []
}>()

const compatibleModels = computed(() =>
  props.models.filter((m) => m.scenarios.includes(item.value.scenarioCode)),
)

const activeModelMeta = computed(() => {
  if (item.value.modelCode) {
    return compatibleModels.value.find((m) => m.code === item.value.modelCode) ?? null
  }
  return compatibleModels.value[0] ?? null
})

function updateModelCode(val: string | undefined): void {
  item.value.modelCode = val ? String(val) : null
}

function hitLabel(rule: LocalScenarioBinding['hitRule']): string {
  if (rule === 'CENTER') return '目标中心'
  if (rule === 'OVERLAP') return '面积重合占比'
  return '脚底中心'
}

const showUntrackedHoldWarning = computed(
  () =>
    item.value.scenarioCode === 'helmet_missing' &&
    item.value.trackFps <= 0 &&
    item.value.holdSeconds > 0,
)
</script>

<template>
  <article class="scenario-card" :class="{ 'is-canvas-active': canvasActive }">
    <header class="scenario-card__head" @click="emit('toggleExpand')">
      <div class="scenario-card__title-wrap">
        <span class="scenario-index">{{ index + 1 }}</span>
        <div class="scenario-card__titles">
          <div class="scenario-card__name-row">
            <span class="scenario-card__name">{{ scenarioNameOnly(item.scenarioCode) }}</span>
            <ElTag v-if="item.modelCode" size="small" type="primary" effect="plain">
              {{ item.modelCode }}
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
            置信度 {{ item.confidence.toFixed(2) }} · 持续 {{ item.holdSeconds }}s · 冷却
            {{ item.cooldownSeconds }}s · {{ hitLabel(item.hitRule) }}
          </span>
          <span v-else class="scenario-card__code sf-mono">
            {{ item.scenarioCode }}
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

    <div v-if="expanded" class="scenario-card__body">
      <div class="form-cell">
        <div class="form-cell__head">
          <label class="form-cell__label">置信度</label>
          <span class="form-cell__meta">{{ item.confidence.toFixed(2) }}</span>
        </div>
        <div class="slider-row">
          <ElSlider
            v-model="item.confidence"
            :min="0.05"
            :max="0.99"
            :step="0.05"
            :show-tooltip="false"
          />
          <ElInputNumber
            v-model="item.confidence"
            :min="0.05"
            :max="0.99"
            :step="0.05"
            :precision="2"
            controls-position="right"
            size="small"
            class="compact-num"
          />
        </div>
        <div class="slider-scale">
          <span>灵敏（防漏报）</span>
          <span>严格（防误报）</span>
        </div>
      </div>

      <div class="form-grid-2">
        <div class="form-cell">
          <label class="form-cell__label">持续判定（秒）</label>
          <ElInputNumber
            v-model="item.holdSeconds"
            :min="0"
            :max="86400"
            :step="1"
            :precision="0"
            controls-position="right"
          />
          <span v-if="formatDurationHint(item.holdSeconds)" class="duration-hint">
            ≈ {{ formatDurationHint(item.holdSeconds) }}
          </span>
        </div>

        <div class="form-cell">
          <label class="form-cell__label">告警冷却（秒）</label>
          <ElInputNumber
            v-model="item.cooldownSeconds"
            :min="0"
            :max="86400"
            :step="10"
            :precision="0"
            controls-position="right"
          />
          <span v-if="formatDurationHint(item.cooldownSeconds)" class="duration-hint">
            ≈ {{ formatDurationHint(item.cooldownSeconds) }}
          </span>
        </div>
      </div>

      <ElAlert
        v-if="showUntrackedHoldWarning"
        type="warning"
        show-icon
        :closable="false"
        title="当前已关闭跟踪（trackFps=0）且持续时长 > 0 秒：为防止不同人员串计时，系统仅画框不跨帧累计告警；如需按持续时长报警，请在高级选项中设置跟踪帧率 > 0，或将持续时长改为 0 秒单帧触发。"
      />

      <div class="form-cell">
        <label class="form-cell__label">区域命中方式</label>
        <ElRadioGroup v-model="item.hitRule" size="small" class="segmented-group">
          <ElRadioButton value="BOTTOM_CENTER">脚底中心</ElRadioButton>
          <ElRadioButton value="CENTER">目标中心</ElRadioButton>
          <ElRadioButton value="OVERLAP">面积重合占比</ElRadioButton>
        </ElRadioGroup>
      </div>

      <div v-if="item.hitRule === 'OVERLAP'" class="form-cell">
        <label class="form-cell__label">
          最小重合占比（{{ Math.round((item.overlapFraction ?? 0.5) * 100) }}%）
        </label>
        <div class="slider-row">
          <ElSlider
            :model-value="Math.round((item.overlapFraction ?? 0.5) * 100)"
            :min="5"
            :max="100"
            :step="5"
            :show-tooltip="false"
            @update:model-value="(v) => (item.overlapFraction = Number(v) / 100)"
          />
          <ElInputNumber
            :model-value="Math.round((item.overlapFraction ?? 0.5) * 100)"
            :min="5"
            :max="100"
            :step="5"
            :precision="0"
            controls-position="right"
            size="small"
            class="compact-num"
            @update:model-value="(v) => (item.overlapFraction = Number(v ?? 50) / 100)"
          />
        </div>
      </div>

      <div class="form-cell">
        <label class="form-cell__label">推理模型</label>
        <ElSelect
          :model-value="item.modelCode ?? undefined"
          clearable
          placeholder="自动匹配已部署最新模型"
          @update:model-value="updateModelCode"
        >
          <ElOption
            v-for="m in compatibleModels"
            :key="m.code"
            :label="`${m.name} (${m.code}${m.version ? ` v${m.version}` : ''})`"
            :value="m.code"
          />
        </ElSelect>
        <div v-if="activeModelMeta?.labels?.length" class="labels-row">
          <span class="labels-row__label">支持标签：</span>
          <ElTag
            v-for="lbl in activeModelMeta.labels"
            :key="lbl"
            size="small"
            type="info"
            effect="plain"
          >
            {{ lbl }}
          </ElTag>
        </div>
      </div>

      <div class="form-cell scenario-divider">
        <label class="form-cell__label">检测范围</label>
        <ElRadioGroup
          :model-value="item.regionMode"
          size="small"
          class="segmented-group"
          @update:model-value="(m) => emit('setRegionMode', m as LocalScenarioBinding['regionMode'])"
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

      <ScenarioAdvancedParams
        v-model:binding="item"
        :default-sampling="defaultSampling"
        :default-evidence="defaultEvidence"
      />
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

.scenario-card__summary,
.scenario-card__code {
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

.scenario-divider {
  padding-top: 12px;
  border-top: 1px solid var(--sf-border-light);
}

.form-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 14px;
}

.form-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.form-cell__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.form-cell__label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.form-cell__meta {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
  font-variant-numeric: tabular-nums;
}

.form-cell :deep(.el-select),
.form-cell :deep(.el-input-number) {
  width: 100%;
}

.form-cell :deep(.el-select__selected-item) {
  overflow: hidden;
  text-overflow: ellipsis;
}

.slider-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.slider-row :deep(.el-slider) {
  flex: 1;
}

.compact-num {
  width: 96px !important;
  flex-shrink: 0;
}

.slider-scale {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--sf-text-muted);
}

.duration-hint {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.labels-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  margin-top: 2px;
}

.labels-row__label {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.segmented-group {
  display: flex;
  width: 100%;
}

.segmented-group :deep(.el-radio-button) {
  flex: 1;
}

.segmented-group :deep(.el-radio-button__inner) {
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
</style>
