<script setup lang="ts">
import { ElButton, ElDropdown, ElDropdownItem, ElDropdownMenu, ElTag, vLoading } from 'element-plus'
import type { CameraDeviceGroup } from '../api/types'
import TableActions from '../../../../components/table/TableActions.vue'
import { deviceStatus } from '../../status/model/deviceStatus'
import { addressLabel, addressText } from '../address'
import { sourceBrandLabel } from '../../model/presentation'

defineProps<{
  rows: CameraDeviceGroup[]
  loading: boolean
  canManage: boolean
  canPreview: boolean
}>()

const emit = defineEmits<{
  preview: [device: CameraDeviceGroup]
  detail: [device: CameraDeviceGroup]
  move: [device: CameraDeviceGroup]
  edit: [device: CameraDeviceGroup]
  remove: [device: CameraDeviceGroup]
}>()
</script>

<template>
  <div v-loading="loading" class="mobile-device-list">
    <article v-for="row in rows" :key="row.deviceId" class="mobile-device">
      <h3>{{ row.name }}</h3>
      <p>
        {{ [sourceBrandLabel(row), row.model].filter(Boolean).join(' · ') }}
      </p>
      <dl>
        <div>
          <dt>{{ addressLabel(row.accessAddress) }}</dt>
          <dd>{{ addressText(row.accessAddress) }}</dd>
        </div>
        <div>
          <dt>可见通道</dt>
          <dd>{{ row.channelCount }} 路</dd>
        </div>
        <div>
          <dt>连接状态</dt>
          <dd class="device-statuses">
            <ElButton link @click="emit('detail', row)"
              ><ElTag :type="deviceStatus(row).tone">{{ deviceStatus(row).label }}</ElTag></ElButton
            >
          </dd>
        </div>
        <div>
          <dt>分组</dt>
          <dd>
            {{
              row.groupCount == null
                ? '未获取'
                : row.groupCount > 1
                  ? `多个分组（${row.groupCount}）`
                  : row.groupPath || '待归档'
            }}
          </dd>
        </div>
      </dl>
      <TableActions compact>
        <ElButton v-if="canPreview" type="primary" @click="emit('preview', row)">预览</ElButton>
        <ElButton @click="emit('detail', row)">详情</ElButton>
        <ElDropdown v-if="canManage" trigger="click">
          <ElButton :aria-label="`更多操作：${row.name}`">更多 ▾</ElButton>
          <template #dropdown
            ><ElDropdownMenu>
              <ElDropdownItem @click="emit('move', row)">管理分组</ElDropdownItem>
              <ElDropdownItem @click="emit('edit', row)">编辑</ElDropdownItem>
              <ElDropdownItem divided @click="emit('remove', row)">删除</ElDropdownItem>
            </ElDropdownMenu></template
          >
        </ElDropdown>
      </TableActions>
    </article>
    <p v-if="!loading && !rows.length" class="mobile-empty">暂无可访问相机</p>
  </div>
</template>
