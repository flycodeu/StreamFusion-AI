<script setup lang="ts">
/** 相机管理工作区顶部操作栏：展示当前分组视图路径、设备计数及新增/导入/巡检入口。 */
import { ElButton, ElDropdown, ElDropdownItem, ElDropdownMenu, ElIcon } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import type { AccessEntry } from '../access/wizard/useAccessWizard'

defineProps<{
  focusGroups: boolean
  groupPath: string
  total: number | null
  canManage: boolean
}>()

const emit = defineEmits<{
  createGroup: []
  openEntry: [entry: AccessEntry]
  openImportTasks: []
  openPlans: []
}>()
</script>

<template>
  <div class="workspace-header-bar">
    <div class="scope-indicator">
      <span class="scope-label">{{ focusGroups ? '分组视图' : '当前视图' }}</span>
      <span class="scope-name" :title="groupPath">{{ groupPath }}</span>
      <span v-if="total !== null" class="sf-count-pill">共 {{ total }} 台</span>
    </div>
    <div class="workspace-primary-actions">
      <template v-if="canManage">
        <ElButton v-if="focusGroups" type="primary" plain @click="emit('createGroup')"
          >新建分组</ElButton
        >
        <div class="add-camera-split">
          <ElButton
            type="primary"
            class="add-camera-split__main"
            @click="emit('openEntry', 'device')"
            >添加相机</ElButton
          >
          <ElDropdown
            trigger="click"
            placement="bottom-end"
            @command="(entry: AccessEntry) => emit('openEntry', entry)"
          >
            <ElButton type="primary" class="add-camera-split__more" aria-label="选择添加相机方式">
              <ElIcon aria-hidden="true"><ArrowDown /></ElIcon>
            </ElButton>
            <template #dropdown>
              <ElDropdownMenu>
                <ElDropdownItem command="device">按 IP 添加</ElDropdownItem>
                <ElDropdownItem command="scan">网段搜索</ElDropdownItem>
                <ElDropdownItem command="platform">从平台导入</ElDropdownItem>
                <ElDropdownItem command="stream">使用视频流地址</ElDropdownItem>
              </ElDropdownMenu>
            </template>
          </ElDropdown>
        </div>
        <ElButton @click="emit('openImportTasks')">导入任务</ElButton>
      </template>
      <ElButton @click="emit('openPlans')">巡检任务</ElButton>
    </div>
  </div>
</template>
