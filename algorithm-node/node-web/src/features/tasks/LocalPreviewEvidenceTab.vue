<script setup lang="ts">
import {
  ElInputNumber,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTag,
} from 'element-plus'
import {
  previewResolutionPresets,
  resolutionPresets,
  type LocalTaskConfig,
} from './localTypes'

const config = defineModel<LocalTaskConfig>('config', { required: true })
const resolutionKey = defineModel<string>('resolutionKey', { required: true })
const previewResKey = defineModel<string>('previewResKey', { required: true })

const emit = defineEmits<{
  updateCustomWidth: [val: number | null | undefined]
  updateCustomHeight: [val: number | null | undefined]
}>()
</script>

<template>
  <div class="tab-stack">
    <section class="panel-card">
      <h4 class="panel-card__title">实时预览</h4>
      <div class="form-cell">
        <label class="form-cell__label">预览策略</label>
        <ElRadioGroup v-model="config.preview.annotatedMode" size="small">
          <ElRadioButton value="OFF">关闭</ElRadioButton>
          <ElRadioButton value="ON_DEMAND">按需</ElRadioButton>
          <ElRadioButton value="ALWAYS">常开</ElRadioButton>
        </ElRadioGroup>
      </div>
      <template v-if="config.preview.annotatedMode !== 'OFF'">
        <div class="runtime-pair">
          <div class="form-cell">
            <label class="form-cell__label">预览分辨率</label>
            <ElSelect v-model="previewResKey">
              <ElOption
                v-for="p in previewResolutionPresets"
                :key="p.key"
                :label="p.label"
                :value="p.key"
              />
            </ElSelect>
          </div>
          <div class="form-cell">
            <label class="form-cell__label">输出帧率 (FPS)</label>
            <ElInputNumber
              v-model="config.preview.outputFps"
              :min="0.5"
              :max="30"
              :step="1"
              controls-position="right"
            />
          </div>
        </div>
        <div class="toggle-item">
          <span class="toggle-item__label">无标注原流</span>
          <ElSwitch v-model="config.preview.rawEnabled" />
        </div>
      </template>
    </section>

    <section class="panel-card">
      <h4 class="panel-card__title">运行与画质</h4>
      <div class="form-cell">
        <label class="form-cell__label">运行模式</label>
        <ElRadioGroup v-model="config.runMode" size="small">
          <ElRadioButton value="PRODUCTION">正式运行</ElRadioButton>
          <ElRadioButton value="SHADOW">试运行</ElRadioButton>
        </ElRadioGroup>
      </div>
      <div class="form-cell">
        <label class="form-cell__label">推理分辨率</label>
        <ElSelect v-model="resolutionKey">
          <ElOption
            v-for="preset in resolutionPresets"
            :key="preset.key"
            :label="preset.label"
            :value="preset.key"
          />
          <ElOption label="自定义宽高" value="CUSTOM" />
        </ElSelect>
      </div>
      <div v-if="resolutionKey === 'CUSTOM' && config.inferenceResolution" class="runtime-pair">
        <div class="form-cell">
          <label class="form-cell__label">宽度 (160~7680)</label>
          <ElInputNumber
            :model-value="config.inferenceResolution.width"
            :min="160"
            :max="7680"
            :precision="0"
            controls-position="right"
            @update:model-value="emit('updateCustomWidth', $event)"
          />
        </div>
        <div class="form-cell">
          <label class="form-cell__label">高度 (90~4320)</label>
          <ElInputNumber
            :model-value="config.inferenceResolution.height"
            :min="90"
            :max="4320"
            :precision="0"
            controls-position="right"
            @update:model-value="emit('updateCustomHeight', $event)"
          />
        </div>
      </div>
    </section>

    <section class="panel-card">
      <h4 class="panel-card__title">证据留存</h4>
      <div class="evidence-toggles">
        <div class="toggle-item">
          <span class="toggle-item__label">保存标注图</span>
          <ElSwitch v-model="config.evidence.saveAnnotatedImage" />
        </div>
        <div class="toggle-item">
          <span class="toggle-item__label">保存原图</span>
          <ElSwitch v-model="config.evidence.saveRawImage" />
        </div>
      </div>
      <div class="runtime-pair">
        <div class="form-cell">
          <label class="form-cell__label">
            告警前录像（秒）
            <ElTag size="small" type="info" effect="plain">占位</ElTag>
          </label>
          <ElInputNumber
            v-model="config.evidence.preRecordSeconds"
            :min="0"
            :max="300"
            :step="5"
            :precision="0"
            controls-position="right"
          />
        </div>
        <div class="form-cell">
          <label class="form-cell__label">
            告警后录像（秒）
            <ElTag size="small" type="info" effect="plain">占位</ElTag>
          </label>
          <ElInputNumber
            v-model="config.evidence.postRecordSeconds"
            :min="0"
            :max="300"
            :step="5"
            :precision="0"
            controls-position="right"
          />
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.tab-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.panel-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border-light);
  background: var(--sf-surface-subtle);
}

.panel-card__title {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--sf-text-primary);
  display: flex;
  align-items: center;
  gap: 6px;
}

.runtime-pair {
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

.form-cell__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--sf-text-regular);
  display: flex;
  align-items: center;
  gap: 6px;
}

.form-cell :deep(.el-select),
.form-cell :deep(.el-input-number) {
  width: 100%;
}

.evidence-toggles {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 14px;
}

.toggle-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border-light);
}

.toggle-item__label {
  font-size: 12.5px;
  color: var(--sf-text-primary);
}
</style>
