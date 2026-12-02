<script setup lang="ts">
/** 相机设备详情顶部概览卡片：展示名称、品牌型号、接入地址/方式与设备级编辑/分组操作。 */
import { ElButton } from 'element-plus'
import type { AccessAdapter } from '../../access/api/types'
import { connectionLabel } from '../../access/model/presentation'
import { addressLabel, addressText } from '../address'
import type { CameraDeviceHeader } from '../api/types'

defineProps<{
  device: CameraDeviceHeader
  deviceName: string
  resolvedBrand: string | null
  canManage: boolean
  busy: boolean
  accessAdapters: AccessAdapter[]
}>()

const emit = defineEmits<{
  edit: []
  move: []
}>()
</script>

<template>
  <div class="device-top-card">
    <header class="device-summary">
      <div class="device-symbol" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
          <rect x="3" y="6" width="12" height="12" rx="3" />
          <path d="m15 10 6-3v10l-6-3" />
        </svg>
      </div>
      <div class="device-title-wrap">
        <div class="device-title-row">
          <h2>{{ deviceName }}</h2>
        </div>
        <p>
          {{ [resolvedBrand, device.model].filter(Boolean).join(' · ') || '设备资料未获取' }}
        </p>
      </div>
      <div v-if="canManage" class="device-actions">
        <ElButton :disabled="busy" @click="emit('edit')">编辑相机</ElButton>
        <ElButton :disabled="busy" @click="emit('move')">管理分组</ElButton>
      </div>
    </header>
    <dl
      class="device-facts"
      :class="{
        'is-two-col': !device.sourceDisplayName || device.sourceDisplayName === deviceName,
      }"
    >
      <div>
        <dt>{{ addressLabel(device.accessAddress) }}</dt>
        <dd>{{ addressText(device.accessAddress) }}</dd>
      </div>
      <div>
        <dt>接入方式</dt>
        <dd>
          {{ connectionLabel(device.sourceType, device.connectionCategory, accessAdapters) }}
        </dd>
      </div>
      <div v-if="device.sourceDisplayName && device.sourceDisplayName !== deviceName">
        <dt>接入来源</dt>
        <dd>{{ device.sourceDisplayName }}</dd>
      </div>
    </dl>
  </div>
</template>

<style scoped>
.device-top-card {
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  padding: 14px 16px;
  margin-bottom: var(--camera-card-section-gap);
}
.device-summary {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}
.device-title-wrap {
  flex: 1;
  min-width: 180px;
}
.device-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 4px;
}
.device-symbol {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  flex-shrink: 0;
  border-radius: 8px;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.device-symbol svg {
  width: 55%;
  height: 55%;
}
.device-summary h2 {
  margin: 0;
  font-size: clamp(1.05rem, 0.85rem + 0.3vw, 1.3rem);
  line-height: 1.35;
  overflow-wrap: anywhere;
  color: var(--text-primary);
}
.device-summary p {
  margin: 0;
  color: var(--text-secondary);
  font-size: var(--camera-card-meta);
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.device-facts {
  margin: 14px 0 0;
  padding-top: 12px;
  border-top: 1px solid var(--sf-border);
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.device-facts.is-two-col {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.device-facts > div {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: var(--camera-card-meta);
  line-height: 1.5;
}
.device-facts dt {
  color: var(--text-secondary);
  font-size: 12px;
}
.device-facts dd {
  margin: 0;
  font-weight: 500;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  font-variant-numeric: tabular-nums;
}
.device-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  flex-shrink: 0;
}
.device-actions .el-button {
  margin-left: 0;
}
@media (max-width: 680px) {
  .device-facts {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
