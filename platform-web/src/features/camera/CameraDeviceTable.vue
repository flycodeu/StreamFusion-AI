<script setup lang="ts">
import { ElButton, ElEmpty, ElTable, ElTableColumn, ElTag, vLoading } from 'element-plus'
import type { CameraDeviceGroup } from '../../api/camera/types'
import TableActions from '../../components/table/TableActions.vue'
import { deviceStatus } from '../camera-status/deviceStatus'
import { sourceBrandLabel } from './form'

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
  createRtsp: []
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
        <ElButton v-else-if="canManage" type="primary" @click="emit('createRtsp')"
          >添加 RTSP 相机</ElButton
        >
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
      min-width="280"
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
      min-width="95"
      show-overflow-tooltip
    >
      <template #default="{ row }">{{ sourceBrandLabel(asDevice(row)) }}</template>
    </ElTableColumn>
    <ElTableColumn
      v-if="columns.includes('model')"
      label="型号"
      min-width="125"
      show-overflow-tooltip
    >
      <template #default="{ row }">{{ row.model || '—' }}</template>
    </ElTableColumn>
    <ElTableColumn label="IP / 主机" min-width="135">
      <template #default="{ row }"
        ><span class="address-host">{{ row.accessAddress?.host || '未获取' }}</span>
        <span v-if="row.accessAddress?.kind === 'PLATFORM'" class="table-secondary">平台地址</span>
      </template>
    </ElTableColumn>
    <ElTableColumn label="端口" width="80"
      ><template #default="{ row }">{{ row.accessAddress?.port ?? '—' }}</template></ElTableColumn
    >
    <ElTableColumn v-if="columns.includes('connection')" label="连接状态" min-width="150">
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
    <ElTableColumn v-if="columns.includes('channels')" label="可见通道" width="110">
      <template #default="{ row }">{{ row.channelCount }} 个</template>
    </ElTableColumn>
    <ElTableColumn v-if="columns.includes('lifecycle')" label="配置状态" min-width="180"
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
      :width="canManage ? 270 : 150"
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
          <ElButton v-if="canManage" link type="primary" @click="emit('move', asDevice(row))"
            >移动分组</ElButton
          >
          <ElButton v-if="canManage" link type="primary" @click="emit('edit', asDevice(row))"
            >编辑</ElButton
          >
          <ElButton
            v-if="canManage"
            link
            type="danger"
            :disabled="deleting"
            @click="emit('remove', asDevice(row))"
            >删除</ElButton
          >
        </TableActions>
      </template>
    </ElTableColumn>
  </ElTable>
</template>
