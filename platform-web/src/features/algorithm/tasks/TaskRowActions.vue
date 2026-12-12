<script setup lang="ts">
import { ElButton, ElDropdown, ElDropdownItem, ElDropdownMenu } from 'element-plus'
import type { Task } from './model'
defineProps<{ task: Task; busy: boolean; previewLabel?: string }>()
defineEmits<{
  toggleRun: [op: 'start' | 'stop']
  inspect: []
  edit: []
  preview: []
  results: []
  remove: []
}>()
</script>
<template>
  <div class="task-actions" role="group" aria-label="任务操作">
    <ElButton
      v-if="task.desiredState === 'RUNNING'"
      link
      type="warning"
      :disabled="busy"
      @click="$emit('toggleRun', 'stop')"
      >{{ task.actualState === 'WAITING_NODE' ? '取消启动' : '停止' }}</ElButton
    >
    <ElButton
      v-else-if="task.publishedVersion !== '0'"
      link
      type="success"
      :disabled="busy"
      @click="$emit('toggleRun', 'start')"
      >启动已发布设置</ElButton
    >
    <ElButton v-else link type="primary" :disabled="busy" @click="$emit('edit')">编辑草稿</ElButton>
    <ElButton link type="primary" :disabled="busy" @click="$emit('inspect')">详情</ElButton>
    <ElDropdown trigger="click" :disabled="busy">
      <ElButton link :disabled="busy">更多 ▾</ElButton>
      <template #dropdown
        ><ElDropdownMenu>
          <ElDropdownItem
            v-if="task.publishedVersion !== '0' || task.desiredState === 'RUNNING'"
            @click="$emit('edit')"
            >编辑</ElDropdownItem
          >
          <ElDropdownItem v-if="previewLabel" @click="$emit('preview')">{{
            previewLabel
          }}</ElDropdownItem>
          <ElDropdownItem @click="$emit('results')">检测结果</ElDropdownItem>
          <ElDropdownItem divided @click="$emit('remove')"
            ><span class="remove-task">删除任务</span></ElDropdownItem
          >
        </ElDropdownMenu></template
      ></ElDropdown
    >
  </div>
</template>
<style scoped>
.task-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  width: 100%;
}
.task-actions :deep(.el-button.is-link) {
  margin: 0;
  padding: 4px 0;
  min-height: 30px;
  font-size: var(--sf-fs-sub);
}
.remove-task {
  color: var(--sf-danger);
}
</style>
