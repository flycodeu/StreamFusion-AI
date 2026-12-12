<script setup lang="ts">
import { computed } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckboxButton,
  ElCheckboxGroup,
  ElDatePicker,
  ElInputNumber,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElTag,
  ElTimePicker,
} from 'element-plus'
import { Delete, Plus } from '@element-plus/icons-vue'
import {
  defaultSchedule,
  formatDurationHint,
  nextTimePoint,
  observationConflict,
  observationSummary,
  setObservationMode,
  type LocalTaskConfig,
  type ScheduleConfig,
} from './localTypes'

const config = defineModel<LocalTaskConfig>({ required: true })

const weekDays = [
  { value: 1, label: '周一' },
  { value: 2, label: '周二' },
  { value: 3, label: '周三' },
  { value: 4, label: '周四' },
  { value: 5, label: '周五' },
  { value: 6, label: '周六' },
  { value: 7, label: '周日' },
]

const scheduleMode = computed<ScheduleConfig['mode']>({
  get: () => config.value.schedule.mode,
  set: (value) => {
    if (config.value.schedule.mode === value) return
    const old = config.value.schedule
    config.value.schedule = {
      ...defaultSchedule(value),
      shifts: old.shifts,
      shutdowns: old.shutdowns,
    }
  },
})

const triggerMode = computed<'cycle' | 'times'>({
  get: () => (config.value.schedule.intervalSeconds === null ? 'times' : 'cycle'),
  set: (val) => {
    const isTimes = val === 'times'
    config.value.schedule.intervalSeconds = isTimes ? null : 7200
    config.value.schedule.times = isTimes ? ['09:00'] : []
  },
})

const cutoffMode = computed<'seconds' | 'frames'>({
  get: () => (config.value.schedule.observeFrames == null ? 'seconds' : 'frames'),
  set: (mode) => setObservationMode(config.value.schedule, mode),
})
const conflict = computed(() => observationConflict(config.value.schedule))

function addTimePoint(): void {
  const times = config.value.schedule.times
  const next = nextTimePoint(times)
  if (next) times.push(next)
}

function addShift(): void {
  if (config.value.schedule.shifts.length >= 32) return
  config.value.schedule.shifts.push({ days: [1, 2, 3, 4, 5], start: '08:00', end: '18:00' })
}

function addShiftPreset(days: number[], start: string, end: string): void {
  if (config.value.schedule.shifts.length >= 32) return
  config.value.schedule.shifts.push({ days: [...days], start, end })
}

function addShutdown(): void {
  if (config.value.schedule.shutdowns.length >= 32) return
  config.value.schedule.shutdowns.push({ start: '', end: '' })
}

function isShutdownRangeInvalid(item: { start: string; end: string }): boolean {
  return Boolean(item.start && item.end && item.end <= item.start)
}
</script>

<template>
  <div class="tab-stack">
    <section class="panel-card">
      <h4 class="panel-card__title">分析采样频率</h4>
      <div class="form-grid-2">
        <div class="form-cell">
          <label class="form-cell__label">采样方式</label>
          <ElSelect v-model="config.sampling.mode">
            <ElOption label="每秒帧数 (FPS)" value="FPS" />
            <ElOption label="每隔 N 秒 1 帧" value="EVERY_N_SECONDS" />
          </ElSelect>
        </div>
        <div class="form-cell">
          <label class="form-cell__label">
            {{ config.sampling.mode === 'FPS' ? '每秒分析帧数' : '采样间隔（秒）' }}
          </label>
          <ElInputNumber
            v-model="config.sampling.value"
            :min="0.01"
            :max="config.sampling.mode === 'FPS' ? 60 : 3600"
            :step="config.sampling.mode === 'FPS' ? 0.5 : 1"
            controls-position="right"
          />
        </div>
      </div>
    </section>

    <section class="panel-card">
      <h4 class="panel-card__title">监控计划模式</h4>
      <div class="form-cell">
        <ElRadioGroup v-model="scheduleMode" size="small">
          <ElRadioButton value="CONTINUOUS">实时监控</ElRadioButton>
          <ElRadioButton value="PATROL">定时轮巡</ElRadioButton>
          <ElRadioButton value="INTERVAL">定点巡检</ElRadioButton>
        </ElRadioGroup>
      </div>

      <div v-if="config.schedule.mode !== 'CONTINUOUS'" class="mode-block">
        <div v-if="config.schedule.mode === 'INTERVAL'" class="form-cell">
          <label class="form-cell__label">触发方式</label>
          <ElRadioGroup v-model="triggerMode" size="small">
            <ElRadioButton value="cycle">固定周期</ElRadioButton>
            <ElRadioButton value="times">固定时刻</ElRadioButton>
          </ElRadioGroup>
        </div>

        <div v-if="config.schedule.intervalSeconds !== null" class="form-cell">
          <label class="form-cell__label">
            检查间隔（秒）
            <span v-if="formatDurationHint(config.schedule.intervalSeconds)" class="inline-hint">
              ≈ {{ formatDurationHint(config.schedule.intervalSeconds) }}
            </span>
          </label>
          <ElInputNumber
            v-model="config.schedule.intervalSeconds"
            :min="config.schedule.mode === 'PATROL' ? 10 : 1"
            :max="604800"
            :precision="0"
            value-on-clear="min"
            controls-position="right"
          />
        </div>

        <div v-else class="form-cell">
          <div class="row-head">
            <label class="form-cell__label">每日巡检时刻</label>
            <ElButton
              size="small"
              :icon="Plus"
              :disabled="config.schedule.times.length >= 48"
              @click="addTimePoint"
            >
              添加时刻
            </ElButton>
          </div>
          <div class="time-chips">
            <div v-for="(_, idx) in config.schedule.times" :key="idx" class="time-chip">
              <ElTimePicker
                v-model="config.schedule.times[idx]"
                format="HH:mm"
                value-format="HH:mm"
                :clearable="false"
                placeholder="时刻"
                class="time-picker-sm"
              />
              <ElButton
                text
                type="danger"
                size="small"
                :icon="Delete"
                aria-label="删除时刻"
                :disabled="config.schedule.times.length === 1"
                @click="config.schedule.times.splice(idx, 1)"
              />
            </div>
          </div>
        </div>

        <div v-if="config.schedule.mode === 'INTERVAL'" class="form-cell">
          <label class="form-cell__label">单次截止方式</label>
          <ElRadioGroup v-model="cutoffMode" size="small">
            <ElRadioButton value="seconds" :disabled="cutoffMode === 'frames' && !!conflict">
              按时长
            </ElRadioButton>
            <ElRadioButton value="frames">按帧数</ElRadioButton>
          </ElRadioGroup>
        </div>
        <template v-if="cutoffMode === 'frames'">
          <div class="form-grid-2">
            <div class="form-cell">
              <label class="form-cell__label">每个场景的有效帧数</label>
              <ElInputNumber
                v-model="config.schedule.observeFrames"
                :min="1"
                :max="10000"
                :precision="0"
                value-on-clear="min"
                controls-position="right"
              />
            </div>
            <div class="form-cell">
              <label class="form-cell__label">取帧超时（秒）</label>
              <ElInputNumber
                v-model="config.schedule.timeoutSeconds"
                :min="1"
                :max="86400"
                :precision="0"
                value-on-clear="min"
                controls-position="right"
              />
            </div>
          </div>
          <ElAlert
            type="info"
            :closable="false"
            :title="observationSummary(config.schedule)"
            description="仅跟踪、分析失败和过期的帧不计入。所有场景达标或观察窗口结束后，本次巡检停止。"
          />
        </template>
        <div v-else class="form-cell">
          <label class="form-cell__label">
            单次时长（秒）
            <span v-if="formatDurationHint(config.schedule.observeSeconds)" class="inline-hint">
              ≈ {{ formatDurationHint(config.schedule.observeSeconds) }}
            </span>
          </label>
          <ElInputNumber
            v-model="config.schedule.observeSeconds"
            :min="config.schedule.mode === 'PATROL' ? 5 : 1"
            :max="86400"
            :precision="0"
            value-on-clear="min"
            controls-position="right"
          />
        </div>
        <ElAlert v-if="conflict" type="warning" :closable="false" :title="conflict" />
      </div>
    </section>

    <section class="panel-card">
      <div class="row-head">
        <h4 class="panel-card__title">生效班次（上海时间）</h4>
        <span class="inline-hint">
          {{ config.schedule.shifts.length ? `${config.schedule.shifts.length} 组` : '默认全天' }}
        </span>
      </div>

      <div v-if="config.schedule.shifts.length" class="list-stack">
        <div v-for="(s, i) in config.schedule.shifts" :key="i" class="sub-item-card">
          <div class="row-head">
            <ElCheckboxGroup v-model="s.days" size="small" class="weekday-group">
              <ElCheckboxButton v-for="d in weekDays" :key="d.value" :value="d.value">
                {{ d.label }}
              </ElCheckboxButton>
            </ElCheckboxGroup>
            <ElButton
              text
              type="danger"
              size="small"
              :icon="Delete"
              aria-label="删除班次"
              @click="config.schedule.shifts.splice(i, 1)"
            />
          </div>
          <div class="shift-time-row">
            <ElTimePicker
              v-model="s.start"
              format="HH:mm"
              value-format="HH:mm"
              :clearable="false"
              class="time-picker-sm"
            />
            <span class="inline-hint">至</span>
            <ElTimePicker
              v-model="s.end"
              format="HH:mm"
              value-format="HH:mm"
              :clearable="false"
              class="time-picker-sm"
            />
            <ElTag v-if="s.end <= s.start" size="small" type="warning" effect="plain">跨午夜</ElTag>
          </div>
        </div>
      </div>

      <div class="preset-row">
        <ElButton
          size="small"
          :icon="Plus"
          :disabled="config.schedule.shifts.length >= 32"
          @click="addShift"
        >
          添加班次
        </ElButton>
        <ElButton
          size="small"
          plain
          :disabled="config.schedule.shifts.length >= 32"
          @click="addShiftPreset([1, 2, 3, 4, 5], '08:00', '18:00')"
        >
          + 工作日白班
        </ElButton>
        <ElButton
          size="small"
          plain
          :disabled="config.schedule.shifts.length >= 32"
          @click="addShiftPreset([1, 2, 3, 4, 5, 6, 7], '22:00', '06:00')"
        >
          + 每日晚班
        </ElButton>
      </div>
    </section>

    <section class="panel-card">
      <div class="row-head">
        <h4 class="panel-card__title">停工排除时间（不进行分析）</h4>
        <ElButton
          size="small"
          :icon="Plus"
          :disabled="config.schedule.shutdowns.length >= 32"
          @click="addShutdown"
        >
          添加排除时段
        </ElButton>
      </div>

      <div v-if="config.schedule.shutdowns.length" class="list-stack">
        <div v-for="(sd, idx) in config.schedule.shutdowns" :key="idx" class="sub-item-card">
          <div class="shutdown-grid">
            <ElDatePicker
              v-model="sd.start"
              type="datetime"
              format="YYYY-MM-DD HH:mm"
              value-format="YYYY-MM-DDTHH:mm"
              placeholder="开始时间"
              size="small"
            />
            <ElDatePicker
              v-model="sd.end"
              type="datetime"
              format="YYYY-MM-DD HH:mm"
              value-format="YYYY-MM-DDTHH:mm"
              placeholder="结束时间"
              size="small"
            />
            <ElButton
              text
              type="danger"
              size="small"
              :icon="Delete"
              aria-label="删除排除时段"
              @click="config.schedule.shutdowns.splice(idx, 1)"
            />
          </div>
          <span v-if="isShutdownRangeInvalid(sd)" class="err-hint">
            结束时间必须晚于开始时间
          </span>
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
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: var(--sf-surface-subtle);
}

.panel-card__title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--sf-text-primary);
}

.mode-block,
.list-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.sub-item-card {
  background: var(--sf-surface);
  border: 1px solid var(--sf-border-light);
  border-radius: var(--sf-radius-sm);
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.row-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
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
  display: flex;
  align-items: center;
  gap: 6px;
}

.form-cell :deep(.el-select),
.form-cell :deep(.el-input-number) {
  width: 100%;
}

.inline-hint {
  font-size: 11.5px;
  color: var(--sf-text-secondary);
}

.err-hint {
  font-size: 11.5px;
  color: var(--sf-danger);
}

.time-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.time-chip,
.shift-time-row,
.preset-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.time-picker-sm {
  width: 108px !important;
}

.weekday-group {
  display: flex;
  flex-wrap: wrap;
}

.shutdown-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  gap: 6px;
  align-items: center;
}

.shutdown-grid :deep(.el-date-editor) {
  width: 100%;
}
</style>
