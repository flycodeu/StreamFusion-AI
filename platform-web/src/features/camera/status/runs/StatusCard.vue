<script setup lang="ts">
import { computed } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { VideoCamera } from '@element-plus/icons-vue'
import type { StatusChannel, StatusLayer, StatusProfile } from '../api/types'
import { addressLabel, addressText } from '../../device/address'
import { formatDateTime } from '../../../../utils/dateTime'
import {
  connectionLabels,
  mediaLabels,
  representativeConnection,
  representativeLayer,
  representativeProfile,
  upstreamLabels,
} from '../model/health'

const props = withDefaults(defineProps<{ channel: StatusChannel; layer?: StatusLayer }>(), {
  layer: 'CONTROL',
})
const emit = defineEmits<{ details: [channel: StatusChannel, profile: StatusProfile] }>()
const profile = computed(() => representativeProfile(props.channel))
const displayName = computed(() => props.channel.deviceName || props.channel.name)
const state = computed(() => representativeConnection(props.channel, props.layer))
const fact = computed(() => representativeLayer(props.channel, props.layer))
const canCheck = computed(
  () => props.channel.lifecycle === 'ENABLED' && fact.value?.canCheck && state.value !== 'checking',
)
const platform = computed(() => fact.value?.layer === 'UPSTREAM')
const checkedAt = computed(() =>
  props.channel.lifecycle === 'ENABLED' ? fact.value?.observation?.observedAt : null,
)
const labels = computed(() =>
  platform.value ? upstreamLabels : props.layer === 'CONTROL' ? connectionLabels : mediaLabels,
)
const statusLabel = computed(() => {
  if (props.channel.lifecycle === 'DISABLED') return '已停用'
  if (props.channel.lifecycle === 'PENDING_ASSIGNMENT') return '待归档'
  if (!profile.value) return '无可用码流'
  if (state.value === 'unknown' && fact.value?.observation?.value === 'UNSUPPORTED')
    return '暂不支持此项检查'
  return labels.value[state.value]
})
</script>

<template>
  <article class="camera-card" :class="`state-${state}`">
    <header class="camera-card-heading">
      <div class="camera-symbol-wrap" aria-hidden="true">
        <ElIcon class="camera-symbol"><VideoCamera /></ElIcon>
      </div>
      <div class="camera-identity">
        <h3 :title="displayName">{{ displayName }}</h3>
        <p
          class="camera-address"
          :title="`${addressLabel(channel.accessAddress)}：${addressText(channel.accessAddress)}`"
        >
          {{ addressLabel(channel.accessAddress) }} · {{ addressText(channel.accessAddress) }}
        </p>
      </div>
    </header>
    <footer class="camera-card-footer">
      <div class="video-state">
        <strong><i class="state-dot" aria-hidden="true" />{{ statusLabel }}</strong>
        <span v-if="checkedAt">
          {{ platform ? '上次查询' : '上次检查' }}
          <time :datetime="checkedAt">{{ formatDateTime(checkedAt) }}</time>
        </span>
      </div>
      <ElButton v-if="profile" link type="primary" @click="emit('details', channel, profile)">{{
        canCheck ? '详情与检查' : '详情'
      }}</ElButton>
    </footer>
  </article>
</template>

<style scoped>
.camera-card {
  --state-soft-bg: var(--sf-info-soft);
  display: flex;
  flex-direction: column;
  min-width: 0;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-lg);
  overflow: hidden;
  transition:
    border-color 0.16s ease,
    box-shadow 0.16s ease,
    transform 0.16s ease;
}
.camera-card.state-accessible {
  --state-color: var(--sf-success);
  --state-soft-bg: var(--sf-success-soft);
}
.camera-card.state-failed {
  --state-color: var(--sf-danger);
  --state-soft-bg: var(--sf-danger-soft);
  border-color: var(--sf-danger-border);
}
.camera-card.state-checking {
  --state-color: var(--sf-primary);
  --state-soft-bg: var(--sf-primary-soft);
}
.camera-card.state-stale {
  --state-color: var(--sf-warning);
  --state-soft-bg: var(--sf-warning-soft);
}
.camera-card:hover {
  border-color: var(--sf-border-strong);
  box-shadow: var(--sf-shadow-sm);
}
.camera-card-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
}
.camera-symbol-wrap {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border-radius: 8px;
  background: var(--state-soft-bg);
  color: var(--state-color);
  flex-shrink: 0;
}
.camera-symbol {
  font-size: 18px;
}
.camera-identity {
  flex: 1;
  min-width: 0;
}
.camera-identity h3 {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin: 0;
  color: #0f172a;
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
}
.camera-identity p {
  margin: 3px 0 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #64748b;
  font-size: 12px;
  line-height: 18px;
  font-variant-numeric: tabular-nums;
}
.camera-card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: auto;
  padding: 9px 16px;
  background: #f8fafc;
  border-top: 1px solid #f1f5f9;
}
.video-state {
  display: inline-flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  min-width: 0;
}
.video-state span {
  color: var(--sf-text-secondary);
  font-variant-numeric: tabular-nums;
  font-size: 12px;
}
.video-state strong {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--state-soft-bg);
  color: var(--state-color, var(--sf-text-regular));
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}
.state-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  flex-shrink: 0;
}
.camera-card-footer > .el-button {
  flex-shrink: 0;
  font-weight: 500;
}
</style>
