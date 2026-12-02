<script setup lang="ts">
import {
  ElButton,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import type { CameraDeviceGroup } from '../api/types'
import TableActions from '../../../../components/table/TableActions.vue'
import { deviceStatus } from '../../status/model/deviceStatus'
import { sourceBrandLabel } from '../../model/presentation'

defineProps<{
  rows: CameraDeviceGroup[]
  loading: boolean
  error: unknown
  hasFilters: boolean
  canManage: boolean
  deleting: boolean
  columns: string[]
  canPreview: boolean
}>()

const emit = defineEmits<{
  selectionChange: [rows: CameraDeviceGroup[]]
  reload: []
  reset: []
  create: []
  preview: [device: CameraDeviceGroup]
  detail: [device: CameraDeviceGroup]
  move: [device: CameraDeviceGroup]
  edit: [device: CameraDeviceGroup]
  remove: [device: CameraDeviceGroup]
}>()

const asDevice = (value: unknown): CameraDeviceGroup => value as CameraDeviceGroup
</script>

<template>
  <ElTable
    class="device-table"
    v-loading="loading"
    :data="rows"
    row-key="deviceId"
    border
    empty-text="暂无可访问相机"
    @selection-change="emit('selectionChange', $event)"
  >
    <template #empty>
      <ElEmpty
        :image-size="64"
        :description="
          error ? '相机列表读取失败' : hasFilters ? '未找到符合条件的相机' : '暂无可访问相机'
        "
      >
        <ElButton v-if="error" @click="emit('reload')">重新加载</ElButton>
        <ElButton v-else-if="hasFilters" @click="emit('reset')">重置筛选</ElButton>
        <ElButton v-else-if="canManage" type="primary" @click="emit('create')">添加相机</ElButton>
      </ElEmpty>
    </template>
    <ElTableColumn
      v-if="canManage"
      type="selection"
      width="48"
      align="center"
      :selectable="() => !deleting"
    />
    <ElTableColumn
      v-if="columns.includes('name')"
      label="相机名称"
      min-width="210"
      show-overflow-tooltip
      ><template #default="{ row }">
        <div class="device-name" :title="row.name">
          {{ row.name }}
        </div>
      </template></ElTableColumn
    >
    <ElTableColumn
      v-if="columns.includes('source')"
      label="品牌"
      min-width="90"
      show-overflow-tooltip
    >
      <template #default="{ row }">{{ sourceBrandLabel(asDevice(row)) }}</template>
    </ElTableColumn>
    <ElTableColumn
      v-if="columns.includes('model')"
      label="型号"
      min-width="120"
      show-overflow-tooltip
    >
      <template #default="{ row }">{{ row.model || '—' }}</template>
    </ElTableColumn>
    <ElTableColumn label="接入地址" min-width="165">
      <template #default="{ row }">
        <span v-if="row.accessAddress?.host" class="address-host">
          {{ row.accessAddress.host
          }}<span v-if="row.accessAddress.port != null" class="address-port"
            >:{{ row.accessAddress.port }}</span
          >
        </span>
        <span v-else class="table-secondary">未获取</span>
        <span v-if="row.accessAddress?.kind === 'PLATFORM'" class="table-secondary">平台地址</span>
      </template>
    </ElTableColumn>
    <ElTableColumn v-if="columns.includes('connection')" label="连接状态" min-width="125">
      <template #default="{ row }">
        <div class="device-statuses">
          <ElButton link @click="emit('detail', asDevice(row))">
            <ElTag :type="deviceStatus(asDevice(row)).tone" effect="plain">{{
              deviceStatus(asDevice(row)).label
            }}</ElTag>
          </ElButton>
        </div>
      </template>
    </ElTableColumn>
    <ElTableColumn v-if="columns.includes('channels')" label="可见通道" width="96">
      <template #default="{ row }">{{ row.channelCount }} 路</template>
    </ElTableColumn>
    <ElTableColumn v-if="columns.includes('lifecycle')" label="配置状态" min-width="160"
      ><template #default="{ row }"
        ><div class="device-statuses">
          <ElTag v-if="row.enabledCount" type="success" effect="plain"
            >{{ row.enabledCount }} 启用</ElTag
          >
          <ElTag v-if="row.disabledCount" type="danger" effect="plain"
            >{{ row.disabledCount }} 停用</ElTag
          >
          <ElTag v-if="row.pendingCount" type="warning" effect="plain"
            >{{ row.pendingCount }} 待归档</ElTag
          >
        </div></template
      ></ElTableColumn
    >
    <ElTableColumn
      label="操作"
      :width="canManage ? 240 : 140"
      fixed="right"
      class-name="table-actions-column"
      :resizable="false"
    >
      <template #default="{ row }">
        <TableActions compact>
          <ElButton v-if="canPreview" link type="primary" @click="emit('preview', asDevice(row))"
            >预览</ElButton
          >
          <ElButton link type="primary" @click="emit('detail', asDevice(row))">详情</ElButton>
          <ElButton v-if="canManage" link type="primary" @click="emit('edit', asDevice(row))"
            >编辑</ElButton
          >
          <ElDropdown v-if="canManage" trigger="click"
            ><ElButton link :aria-label="`更多操作：${row.name}`">更多 ▾</ElButton>
            <template #dropdown
              ><ElDropdownMenu>
                <ElDropdownItem @click="emit('move', asDevice(row))">管理分组</ElDropdownItem>
                <ElDropdownItem divided :disabled="deleting" @click="emit('remove', asDevice(row))"
                  >删除</ElDropdownItem
                >
              </ElDropdownMenu></template
            >
          </ElDropdown>
        </TableActions>
      </template>
    </ElTableColumn>
  </ElTable>
</template>
