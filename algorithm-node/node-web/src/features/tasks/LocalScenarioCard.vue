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
import { ArrowDown, ArrowRight, Delete } from '@element-plus/icons-vue'
import ScenarioAdvancedParams from './ScenarioAdvancedParams.vue'
import {
  defaultHitRule,
  formatDurationHint,
  scenarioLabel,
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
  canRemove: boolean
  scenarioOptions: string[]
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

function onScenarioChange(code: string): void {
  if (item.value.hitRule === defaultHitRule(item.value.scenarioCode)) {
    item.value.hitRule = defaultHitRule(code)
  }
  item.value.scenarioCode = code
  item.value.scenarioName = scenarioLabel(code)
  if (
    item.value.modelCode &&
    !compatibleModels.value.some((m) => m.code === item.value.modelCode)
  ) {
    item.value.modelCode = null
  }
}

function updateModelCode(val: string | undefined): void {
  item.value.modelCode = val ? String(val) : null
}

function hitLabel(rule: LocalScenarioBinding['hitRule']): string {
  if (rule === 'CENTER') return '目标中心'
  if (rule === 'OVERLAP') return '重合占比'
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
            <span class="scenario-card__name">{{ scenarioLabel(item.scenarioCode) }}</span>
            <ElTag v-if="item.modelCode" size="small" type="primary" effect="plain">
              {{ item.modelCode }}
            </ElTag>
            <ElTag v-else size="small" type="info" effect="plain">自动选模</ElTag>
            <ElTag v-if="canvasActive" size="small" type="primary" effect="light">画区中</ElTag>
          </div>
          <span v-if="!expanded" class="scenario-card__summary">
            置信度 {{ item.confidence }} · 持续 {{ item.holdSeconds }}s · 冷却 {{ item.cooldownSeconds }}s · {{ hitLabel(item.hitRule) }}
          </span>
        </div>
      </div>

      <div class="scenario-card__actions">
        <ElButton
          v-if="canRemove"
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
      <div class="form-grid-2">
        <div class="form-cell">
          <label class="form-cell__label">分析场景</label>
          <ElSelect
            :model-value="item.scenarioCode"
            placeholder="选择分析场景"
            @update:model-value="onScenarioChange"
          >
            <ElOption
              v-for="sc in scenarioOptions"
              :key="sc"
              :label="scenarioLabel(sc)"
              :value="sc"
            />
          </ElSelect>
        </div>

        <div class="form-cell">
          <label class="form-cell__label">推理模型</label>
          <ElSelect
            :model-value="item.modelCode ?? undefined"
            clearable
            placeholder="自动匹配已部署最新"
            @update:model-value="updateModelCode"
          >
            <ElOption
              v-for="m in compatibleModels"
              :key="m.code"
              :label="`${m.name} (${m.code}${m.version ? ` v${m.version}` : ''})`"
              :value="m.code"
            />
          </ElSelect>
        </div>
      </div>

      <div v-if="activeModelMeta?.labels?.length" class="labels-row">
        <span class="labels-row__label">模型标签：</span>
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

      <div class="form-cell">
        <label class="form-cell__label">置信度阈值（{{ item.confidence.toFixed(2) }}）</label>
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
            {{ formatDurationHint(item.holdSeconds) }}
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
            {{ formatDurationHint(item.cooldownSeconds) }}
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
        <label class="form-cell__label">区域命中规则</label>
        <ElRadioGroup v-model="item.hitRule" size="small">
          <ElRadioButton value="BOTTOM_CENTER">脚底中心</ElRadioButton>
          <ElRadioButton value="CENTER">目标中心</ElRadioButton>
          <ElRadioButton value="OVERLAP">面积重合</ElRadioButton>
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
        <div class="region-mode-head">
          <label class="form-cell__label">检测范围</label>
          <ElButton
            v-if="item.regionMode === 'CUSTOM' && !canvasActive"
            link
            type="primary"
            size="small"
            @click="emit('focusCanvas')"
          >
            {{ item.regions.length ? `已画 ${item.regions.length} 区 · 去修改` : '去左侧画区' }}
          </ElButton>
        </div>
        <ElRadioGroup
          :model-value="item.regionMode"
          size="small"
          @update:model-value="(m) => emit('setRegionMode', m as LocalScenarioBinding['regionMode'])"
        >
          <ElRadioButton value="INHERIT">共用区域</ElRadioButton>
          <ElRadioButton value="FULL">全画面</ElRadioButton>
          <ElRadioButton value="CUSTOM">单独画区</ElRadioButton>
        </ElRadioGroup>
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
}

.scenario-card.is-canvas-active {
  border-color: var(--sf-primary);
}

.scenario-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  background: var(--sf-surface-subtle);
  border-radius: var(--sf-radius-md);
  cursor: pointer;
  user-select: none;
}

.scenario-card__title-wrap {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.scenario-index {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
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
  gap: 6px;
  flex-wrap: wrap;
}

.scenario-card__name {
  font-size: 13px;
  font-weight: 600;
  color: var(--sf-text-primary);
}

.scenario-card__summary {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.scenario-card__actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.expand-chevron {
  color: var(--sf-text-secondary);
}

.scenario-card__body {
  padding: 14px 16px 16px;
  border-top: 1px solid var(--sf-border-light);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.slider-scale {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--sf-text-secondary);
}

.duration-hint {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.labels-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.labels-row__label {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.slider-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.slider-row :deep(.el-slider) {
  flex: 1;
}

.compact-num {
  width: 96px !important;
  flex-shrink: 0;
}

.form-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 14px;
}

.form-cell {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.form-cell__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--sf-text-regular);
}

.form-cell :deep(.el-select),
.form-cell :deep(.el-input-number) {
  width: 100%;
}

.form-cell :deep(.el-select__selected-item) {
  overflow: hidden;
  text-overflow: ellipsis;
}

.region-mode-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
</style>
