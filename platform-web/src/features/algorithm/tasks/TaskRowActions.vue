<script setup lang="ts">
import { ElButton } from 'element-plus'
import type { Task } from './model'

defineProps<{ task: Task; busy?: boolean; canPreview?: boolean }>()
defineEmits<{
  toggleRun: [op: 'start' | 'stop']
  edit: []
  preview: []
  results: []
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
      title="使用上次发布的配置启动。应用草稿请先编辑，再选择「保存并启动」。"
      @click="$emit('toggleRun', 'start')"
      >启动</ElButton
    >
    <ElButton link type="primary" :disabled="busy" @click="$emit('edit')">编辑</ElButton>
    <ElButton v-if="canPreview" link type="primary" :disabled="busy" @click="$emit('preview')"
      >预览</ElButton
    >
    <ElButton link type="primary" :disabled="busy" @click="$emit('results')">结果</ElButton>
  </div>
</template>
<style scoped>
.task-actions {
  display: flex;
  align-items: center;
  gap: 2px 14px;
  flex-wrap: wrap;
}
.task-actions :deep(.el-button.is-link) {
  margin: 0;
  padding: 4px 0;
  min-height: 30px;
  font-size: var(--sf-fs-sub);
}
</style>
