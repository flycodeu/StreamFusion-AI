<script setup lang="ts">
import { computed } from 'vue'
import {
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
import HelpTip from '../../../components/ui/HelpTip.vue'
import { formatDurationHint } from '../parameters'
import { schedule, type Draft, type Schedule } from './model'

const draft = defineModel<Draft>({ required: true })

const weekDays = [
  { value: 1, label: '周一' },
  { value: 2, label: '周二' },
  { value: 3, label: '周三' },
  { value: 4, label: '周四' },
  { value: 5, label: '周五' },
  { value: 6, label: '周六' },
  { value: 7, label: '周日' },
]

const scheduleMode = computed<Schedule['mode']>({
  get: () => draft.value.schedule.mode,
  set: (value) => {
    if (draft.value.schedule.mode === value) return
    const old = draft.value.schedule
    draft.value.schedule = {
      ...schedule(value),
      shifts: old.shifts,
      shutdowns: old.shutdowns,
    }
  },
})

const triggerMode = computed<'cycle' | 'times'>({
  get: () => (draft.value.schedule.intervalSeconds === null ? 'times' : 'cycle'),
  set: (v) => {
    const isTimes = v === 'times'
    draft.value.schedule.intervalSeconds = isTimes ? null : 7200
    draft.value.schedule.times = isTimes ? ['09:00'] : []
  },
})

const cutoffMode = computed<'time' | 'frames'>({
  get: () => (draft.value.schedule.observeFrames === null ? 'time' : 'frames'),
  set: (v) => {
    const isFrames = v === 'frames'
    draft.value.schedule.observeFrames = isFrames ? 3 : null
    draft.value.schedule.observeSeconds = isFrames ? null : 30
  },
})

function addTimePoint() {
  if (draft.value.schedule.times.length >= 48) return
  const candidates = ['09:00', '12:00', '15:00', '18:00', '21:00']
  const next = candidates.find((t) => !draft.value.schedule.times.includes(t)) ?? '15:00'
  draft.value.schedule.times.push(next)
}

function addShift() {
  if (draft.value.schedule.shifts.length >= 32) return
  draft.value.schedule.shifts.push({
    days: [1, 2, 3, 4, 5],
    start: '08:00',
    end: '18:00',
  })
}

function addShiftPreset(days: number[], start: string, end: string) {
  if (draft.value.schedule.shifts.length >= 32) return
  draft.value.schedule.shifts.push({ days: [...days], start, end })
}

function isShutdownRangeInvalid(b: { start: string; end: string }): boolean {
  return Boolean(b.start && b.end && b.end <= b.start)
}

function addShutdown() {
  if (draft.value.schedule.shutdowns.length >= 32) return
  draft.value.schedule.shutdowns.push({ start: '', end: '' })
}
</script>

<template>
  <div class="schedule-pane">
    <section class="config-section">
      <div class="config-section__head">
        <h4>监控方式</h4>
      </div>

      <ElRadioGroup v-model="scheduleMode" size="small">
        <ElRadioButton value="CONTINUOUS">实时监控</ElRadioButton>
        <ElRadioButton value="PATROL">定时轮巡</ElRadioButton>
        <ElRadioButton value="INTERVAL">定点巡检</ElRadioButton>
      </ElRadioGroup>

      <div v-if="draft.schedule.mode !== 'CONTINUOUS'" class="mode-params">
        <div v-if="draft.schedule.mode === 'INTERVAL'" class="param-row param-row--full">
          <span class="param-label">触发方式</span>
          <ElRadioGroup v-model="triggerMode" size="small">
            <ElRadioButton value="cycle">固定周期</ElRadioButton>
            <ElRadioButton value="times">固定时刻</ElRadioButton>
          </ElRadioGroup>
        </div>

        <div v-if="draft.schedule.intervalSeconds !== null" class="param-row">
          <label class="param-label">
            <span>检查间隔（秒）</span>
          </label>
          <ElInputNumber
            v-model="draft.schedule.intervalSeconds"
            :min="1"
            :max="604800"
            controls-position="right"
          />
          <span v-if="formatDurationHint(draft.schedule.intervalSeconds)" class="duration-hint">
            ≈ {{ formatDurationHint(draft.schedule.intervalSeconds) }}
          </span>
        </div>

        <div v-else class="param-row param-row--full">
          <div class="times-head">
            <span class="param-label">巡检时刻</span>
            <ElButton
              size="small"
              :icon="Plus"
              :disabled="draft.schedule.times.length >= 48"
              @click="addTimePoint"
            >
              添加时刻
            </ElButton>
          </div>
          <div class="time-chips">
            <div v-for="(_, i) in draft.schedule.times" :key="i" class="time-chip">
              <ElTimePicker
                v-model="draft.schedule.times[i]"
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
                @click="draft.schedule.times.splice(i, 1)"
              />
            </div>
          </div>
        </div>

        <div v-if="draft.schedule.mode === 'INTERVAL'" class="param-row param-row--full">
          <span class="param-label">单次截止</span>
          <ElRadioGroup v-model="cutoffMode" size="small">
            <ElRadioButton value="time">按时长</ElRadioButton>
            <ElRadioButton value="frames">按帧数</ElRadioButton>
          </ElRadioGroup>
        </div>

        <div v-if="draft.schedule.observeSeconds !== null" class="param-row">
          <label class="param-label">
            <span>单次时长（秒）</span>
            <HelpTip content="轮巡模式下须小于检查间隔" />
          </label>
          <ElInputNumber
            v-model="draft.schedule.observeSeconds"
            :min="1"
            :max="86400"
            controls-position="right"
          />
          <span v-if="formatDurationHint(draft.schedule.observeSeconds)" class="duration-hint">
            ≈ {{ formatDurationHint(draft.schedule.observeSeconds) }}
          </span>
        </div>

        <div v-if="draft.schedule.observeFrames !== null" class="param-row">
          <label class="param-label">
            <span>单次帧数</span>
          </label>
          <ElInputNumber
            v-model="draft.schedule.observeFrames"
            :min="1"
            :max="10000"
            controls-position="right"
          />
        </div>

        <div class="param-row">
          <label class="param-label">
            <span>{{
              draft.schedule.observeFrames === null ? '首帧超时（秒）' : '取帧超时（秒）'
            }}</span>
          </label>
          <ElInputNumber
            v-model="draft.schedule.timeoutSeconds"
            :min="1"
            :max="86400"
            controls-position="right"
          />
        </div>
      </div>
    </section>

    <section class="config-section">
      <div class="config-section__head">
        <h4>分析频率</h4>
      </div>

      <div class="sampling-row">
        <ElSelect v-model="draft.sampling.mode" class="sampling-mode">
          <ElOption value="FPS" label="每秒帧数" />
          <ElOption value="EVERY_N_SECONDS" label="每 N 秒一帧" />
        </ElSelect>
        <ElInputNumber
          v-model="draft.sampling.value"
          :min="0.01"
          :max="60"
          :step="draft.sampling.mode === 'FPS' ? 0.5 : 1"
          controls-position="right"
          class="sampling-value"
        />
      </div>
    </section>

    <section class="config-section">
      <div class="config-section__head">
        <h4>生效班次（上海时间）</h4>
        <span class="config-section__sub">
          {{ draft.schedule.shifts.length ? `${draft.schedule.shifts.length} 组` : '全天生效' }}
        </span>
      </div>

      <div v-if="draft.schedule.shifts.length" class="list-stack">
        <div v-for="(s, i) in draft.schedule.shifts" :key="i" class="item-card">
          <div class="item-card__top">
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
              aria-label="移除班次"
              @click="draft.schedule.shifts.splice(i, 1)"
            />
          </div>

          <div class="item-card__range">
            <ElTimePicker
              v-model="s.start"
              format="HH:mm"
              value-format="HH:mm"
              :clearable="false"
              placeholder="开始"
              class="time-picker-md"
            />
            <span class="range-sep">至</span>
            <ElTimePicker
              v-model="s.end"
              format="HH:mm"
              value-format="HH:mm"
              :clearable="false"
              placeholder="结束"
              class="time-picker-md"
            />
            <ElTag
              v-if="s.start && s.end && s.end < s.start"
              size="small"
              type="warning"
              effect="plain"
            >
              次日
            </ElTag>
          </div>
          <p v-if="!s.days.length" class="inline-warn-hint">请至少选择 1 天，否则该班次不会生效</p>
        </div>
      </div>

      <div class="shift-actions">
        <ElButton
          size="small"
          :icon="Plus"
          :disabled="draft.schedule.shifts.length >= 32"
          @click="addShift"
        >
          添加班次
        </ElButton>
        <ElButton
          size="small"
          plain
          :disabled="draft.schedule.shifts.length >= 32"
          @click="addShiftPreset([1, 2, 3, 4, 5], '08:00', '18:00')"
        >
          + 工作日白班
        </ElButton>
        <ElButton
          size="small"
          plain
          :disabled="draft.schedule.shifts.length >= 32"
          @click="addShiftPreset([1, 2, 3, 4, 5, 6, 7], '22:00', '06:00')"
        >
          + 每日晚班
        </ElButton>
        <ElButton
          size="small"
          plain
          :disabled="draft.schedule.shifts.length >= 32"
          @click="addShiftPreset([1, 2, 3, 4, 5, 6, 7], '00:00', '23:59')"
        >
          + 全天班次
        </ElButton>
      </div>
    </section>

    <section class="config-section">
      <div class="config-section__head">
        <h4>停工时段</h4>
      </div>

      <div v-if="draft.schedule.shutdowns.length" class="list-stack">
        <div v-for="(b, i) in draft.schedule.shutdowns" :key="i" class="item-card">
          <div class="item-card__shutdown">
            <ElDatePicker
              v-model="b.start"
              type="datetime"
              format="YYYY-MM-DD HH:mm"
              value-format="YYYY-MM-DDTHH:mm:ss"
              placeholder="开始时间"
              class="datetime-picker"
            />
            <span class="range-sep">至</span>
            <ElDatePicker
              v-model="b.end"
              type="datetime"
              format="YYYY-MM-DD HH:mm"
              value-format="YYYY-MM-DDTHH:mm:ss"
              placeholder="结束时间"
              class="datetime-picker"
            />
            <ElButton
              text
              type="danger"
              size="small"
              :icon="Delete"
              aria-label="移除停工时段"
              @click="draft.schedule.shutdowns.splice(i, 1)"
            />
          </div>
          <p v-if="isShutdownRangeInvalid(b)" class="inline-warn-hint">结束时间须晚于开始时间</p>
        </div>
      </div>

      <div>
        <ElButton size="small" :icon="Plus" @click="addShutdown">添加停工时段</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.schedule-pane {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.config-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.config-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.config-section__head h4 {
  margin: 0;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.config-section__sub {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.mode-params {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

.param-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.param-row--full {
  grid-column: 1 / -1;
}

.param-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.param-row :deep(.el-input-number) {
  width: 100%;
}

.times-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.time-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.time-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 6px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
}

.time-picker-sm {
  width: 100px;
}

.sampling-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 136px;
  gap: 10px;
}

.sampling-mode,
.sampling-value {
  width: 100%;
}

.list-stack {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.item-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
}

.item-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.weekday-group {
  display: flex;
  flex-wrap: wrap;
}

.item-card__range {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.time-picker-md {
  width: 118px;
}

.item-card__shutdown {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.datetime-picker {
  flex: 1 1 165px;
  min-width: 0;
}

.range-sep {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.duration-hint {
  font-size: 11px;
  color: var(--sf-text-secondary);
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
}

.shift-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.shift-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.inline-warn-hint {
  margin: 0;
  font-size: var(--sf-fs-caption);
  color: var(--sf-warning);
  line-height: 1.4;
}

@media (max-width: 640px) {
  .mode-params,
  .sampling-row {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
