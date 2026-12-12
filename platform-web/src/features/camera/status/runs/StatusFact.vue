<script setup lang="ts">
import { computed } from 'vue'
import type { LayerStatus } from '../api/types'
import { formatDateTime } from '../../../../utils/dateTime'
import { factPresentation, reasonLabel } from '../model/model'
import { observationSpan, stateSinceLabel } from '../model/timeline'

const props = defineProps<{ profile: LayerStatus | null }>()
const display = computed(() => factPresentation(props.profile))
</script>

<template>
  <div class="status-fact" aria-live="polite">
    <div class="fact-heading">
      <span>{{
        profile?.layer === 'UPSTREAM'
          ? '平台状态'
          : profile?.layer === 'MEDIA'
            ? '视频检查结果'
            : '连接检查结果'
      }}</span>
      <span class="fact-status" :class="`tone-${display.tone}`">{{ display.label }}</span>
    </div>
    <template v-if="profile?.observation">
      <p
        v-if="display.historical || profile.observation.value !== 'ACCESSIBLE'"
        class="fact-reason"
      >
        {{ display.historical ? '上次结果：' : ''
        }}{{ reasonLabel(profile.observation.reasonCode) }}
      </p>
      <dl class="fact-grid">
        <div>
          <dt>检查时间</dt>
          <dd>{{ formatDateTime(profile.observation.observedAt) }}</dd>
        </div>
        <div v-if="!display.historical && profile.observation.value === 'ACCESSIBLE'">
          <dt>结果说明</dt>
          <dd>{{ reasonLabel(profile.observation.reasonCode) || display.label }}</dd>
        </div>
        <template v-if="profile.configurationCurrent && profile.timeline">
          <div>
            <dt>{{ stateSinceLabel(profile) }}</dt>
            <dd>{{ formatDateTime(profile.timeline.stateSince) }}</dd>
          </div>
          <div>
            <dt>最近成功</dt>
            <dd>
              {{
                profile.timeline.lastAccessibleAt
                  ? formatDateTime(profile.timeline.lastAccessibleAt)
                  : '暂无记录'
              }}
            </dd>
          </div>
          <div>
            <dt>最近失败</dt>
            <dd class="fact-muted">
              {{
                profile.timeline.lastFailedAt
                  ? formatDateTime(profile.timeline.lastFailedAt)
                  : '暂无记录'
              }}
            </dd>
          </div>
          <div v-if="observationSpan(profile)" class="fact-wide">
            <dt>首次到最近一次异常的间隔</dt>
            <dd>{{ observationSpan(profile) }}</dd>
          </div>
        </template>
        <template v-if="profile.observation.mediaEvidence">
          <div>
            <dt>检查时长</dt>
            <dd>
              {{
                (
                  (Date.parse(profile.observation.mediaEvidence.windowEndedAt) -
                    Date.parse(profile.observation.mediaEvidence.windowStartedAt)) /
                  1000
                ).toFixed(1)
              }}
              秒
            </dd>
          </div>
          <div>
            <dt>检查期间收到的视频帧</dt>
            <dd>
              {{
                profile.observation.mediaEvidence.lastFrames -
                profile.observation.mediaEvidence.firstFrames
              }}
              帧
            </dd>
          </div>
          <div>
            <dt>采样次数</dt>
            <dd>{{ profile.observation.mediaEvidence.sampleCount }} 次</dd>
          </div>
        </template>
      </dl>
    </template>
    <dl v-else class="fact-grid">
      <div>
        <dt>检查时间</dt>
        <dd class="fact-muted">暂无检查记录</dd>
      </div>
      <div>
        <dt>检查条件</dt>
        <dd>
          {{
            profile?.canCheck
              ? '支持手动与定时巡检'
              : reasonLabel(profile?.blockingReasonCode ?? null) || '当前不可执行检查'
          }}
        </dd>
      </div>
    </dl>
  </div>
</template>

<style scoped>
.status-fact {
  min-width: 0;
  padding: 16px 18px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  background: var(--sf-surface);
  font-size: var(--sf-fs-sub);
}
.fact-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--sf-border-light);
}
.fact-heading > span:first-child {
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-body);
  font-weight: 600;
}
.fact-status {
  padding: 2px 10px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-muted);
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  font-weight: 600;
}
.fact-status.tone-success {
  border-color: var(--sf-success-border);
  background: var(--sf-success-soft);
  color: var(--sf-success);
}
.fact-status.tone-warning {
  border-color: var(--sf-danger-border);
  background: var(--sf-danger-soft);
  color: var(--el-color-danger-dark-2);
}
.fact-reason {
  margin: 12px 0 0;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
  border-left: 3px solid var(--sf-border-strong);
  color: var(--sf-text-regular);
  overflow-wrap: anywhere;
}
.fact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
  margin: 14px 0 0;
}
.fact-grid > div {
  min-width: 0;
  padding: 10px 12px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border-light);
}
.fact-grid dt {
  margin-bottom: 4px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
}
.fact-grid dd {
  margin: 0;
  color: var(--sf-text-primary);
  font-weight: 500;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.fact-grid .fact-muted {
  color: var(--sf-text-muted);
  font-weight: 400;
}
.fact-wide {
  grid-column: 1 / -1;
}
@media (max-width: 420px) {
  .fact-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }
}
</style>
