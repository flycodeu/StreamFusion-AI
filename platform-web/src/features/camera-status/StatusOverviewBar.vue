<script setup lang="ts">
import { computed } from 'vue'
import { ElIcon } from 'element-plus'
import { CircleCheck, Clock, QuestionFilled, SwitchButton, Warning } from '@element-plus/icons-vue'
import type { StatusLayer, StatusSummary } from '../../api/camera-status/types'
import type { ConnectionState } from './health'
import { summaryLabels as stateLabels } from './presentation'

const props = defineProps<{
  layer: StatusLayer
  summary: StatusSummary | null | undefined
}>()

const stateIcons = {
  accessible: CircleCheck,
  failed: Warning,
  checking: Clock,
  stale: Clock,
  unknown: QuestionFilled,
  disabled: SwitchButton,
}

const stateOrder: ConnectionState[] = [
  'accessible',
  'failed',
  'checking',
  'stale',
  'unknown',
  'disabled',
]

const summaryLabel = computed(() =>
  props.summary
    ? stateOrder.map((state) => `${stateLabels[state]} ${props.summary![state]}`).join('，')
    : '状态尚未读取',
)
</script>

<template>
  <section class="status-overview" aria-label="当前页相机检查总览">
    <div class="overview-top">
      <header class="overview-heading">
        <div>
          <h3>{{ layer === 'CONTROL' ? '连接检查' : '视频检查' }}</h3>
          <span>当前页 {{ summary?.total ?? '—' }} 台相机</span>
        </div>
      </header>
      <div class="status-metrics">
        <div
          v-for="state in stateOrder"
          :key="state"
          class="status-metric"
          :class="[`state-${state}`, { 'is-active': (summary?.[state] ?? 0) > 0 }]"
        >
          <span class="metric-label">
            <ElIcon class="metric-icon" aria-hidden="true"
              ><component :is="stateIcons[state]"
            /></ElIcon>
            <span>{{ stateLabels[state] }}</span>
          </span>
          <strong>{{ summary?.[state] ?? '—' }}</strong>
        </div>
      </div>
    </div>
    <div class="status-distribution" role="img" :aria-label="summaryLabel">
      <template v-if="summary?.total">
        <span
          v-for="state in stateOrder"
          :key="state"
          :class="`state-${state}`"
          :style="{ width: `${(summary[state] / summary.total) * 100}%` }"
        />
      </template>
    </div>
  </section>
</template>

<style scoped>
.status-overview {
  margin-bottom: 14px;
  padding: 14px var(--sf-card-padding-x);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  background: var(--sf-surface);
  box-shadow: var(--sf-shadow-xs);
}
.overview-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 20px;
}
.overview-heading {
  display: flex;
  align-items: center;
  flex-shrink: 0;
}
.overview-heading > div:first-child {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.overview-heading h3 {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}
.overview-heading > div:first-child > span {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  font-weight: 600;
}
.status-metrics {
  display: grid;
  grid-template-columns: repeat(6, minmax(112px, 1fr));
  gap: 8px;
  flex: 1 1 700px;
}
.status-metric {
  --state-soft-bg: var(--sf-surface-subtle);
  --state-soft-border: var(--sf-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
  padding: 7px 12px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  transition:
    background-color 0.15s ease,
    border-color 0.15s ease;
}
.status-metric.is-active {
  background: var(--state-soft-bg);
  border-color: var(--state-soft-border);
}
.metric-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
  white-space: nowrap;
}
.metric-icon {
  flex-shrink: 0;
  color: var(--state-color);
  font-size: 14px;
}
.status-metric strong {
  font-size: var(--sf-fs-section);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  line-height: 1;
  color: var(--sf-text-primary);
}
.status-metric.is-active strong {
  color: var(--state-color);
}
.state-accessible {
  --state-color: var(--sf-success);
  --state-soft-bg: var(--sf-success-soft);
  --state-soft-border: var(--sf-success-border);
}
.state-failed {
  --state-color: var(--sf-danger);
  --state-soft-bg: var(--sf-danger-soft);
  --state-soft-border: var(--sf-danger-border);
}
.state-checking {
  --state-color: var(--sf-primary);
  --state-soft-bg: var(--sf-primary-soft);
  --state-soft-border: var(--sf-primary-border);
}
.state-stale {
  --state-color: var(--sf-warning);
  --state-soft-bg: var(--sf-warning-soft);
  --state-soft-border: var(--sf-warning-border);
}
.state-unknown,
.state-disabled {
  --state-color: var(--sf-info);
  --state-soft-bg: var(--sf-info-soft);
  --state-soft-border: var(--sf-info-border);
}
.status-distribution {
  display: flex;
  height: 5px;
  margin-top: 10px;
  border-radius: var(--sf-radius-pill);
  overflow: hidden;
  background: var(--sf-surface-muted);
}
.status-distribution > span {
  background: var(--state-color);
}
@media (max-width: 960px) {
  .status-metrics {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 520px) {
  .overview-heading {
    align-items: flex-start;
  }
  .status-overview {
    padding: 12px;
  }
  .status-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }
}
</style>
