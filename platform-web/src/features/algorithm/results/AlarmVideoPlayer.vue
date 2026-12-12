<script setup lang="ts">
/* global HTMLVideoElement */
import { onBeforeUnmount, ref } from 'vue'
import { ElButton } from 'element-plus'
import type { AlarmVideo } from './model'

defineProps<{ video: AlarmVideo }>()
defineEmits<{ refresh: [] }>()
const player = ref<HTMLVideoElement | null>(null)
const failed = ref(false)
onBeforeUnmount(() => player.value?.pause())
</script>

<template>
  <section class="alarm-video" aria-label="告警录像">
    <header>
      <strong>告警录像</strong>
      <span v-if="video.state === 'PARTIAL'" class="warning">仅录得部分片段</span>
      <span v-if="video.url"
        >告警前 {{ video.preMs / 1000 }} 秒 · 告警后 {{ video.postMs / 1000 }} 秒</span
      >
    </header>
    <video
      v-if="video.url && !failed"
      ref="player"
      controls
      playsinline
      preload="none"
      aria-label="播放告警录像"
      :src="video.url"
      @error="failed = true"
    />
    <div v-else role="status">
      {{
        failed
          ? '录像播放失败，请检查访问权限和浏览器格式支持。'
          : '录像缺失，请核对节点取证和上传状态。'
      }}
      <ElButton type="primary" link @click="$emit('refresh')">重新查看</ElButton>
    </div>
  </section>
</template>

<style scoped>
.alarm-video {
  display: grid;
  gap: 8px;
  font-size: var(--sf-fs-body);
  color: var(--sf-text-regular);
}
header {
  display: flex;
  align-items: center;
  gap: 6px 14px;
  flex-wrap: wrap;
}
.warning {
  color: var(--el-color-warning-dark-2);
}
video {
  width: 100%;
  max-height: 50vh;
  aspect-ratio: 16 / 9;
  border-radius: var(--sf-radius-md);
  background: #111;
}
</style>
