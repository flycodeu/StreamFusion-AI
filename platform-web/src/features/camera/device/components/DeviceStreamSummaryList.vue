<script setup lang="ts">
/** 相机通道码流概览卡片列表：展示编码、分辨率、帧率码率与流地址摘要。 */
import { streamLabel } from '../../model/streamLabels'
import { streamAddress } from '../address'
import type { Camera } from '../api/types'

defineProps<{
  camera: Camera
}>()
</script>

<template>
  <div class="stream-summaries" aria-label="当前通道码流">
    <article
      v-for="profile in camera.profiles"
      :key="profile.streamProfileId"
      class="stream-summary"
    >
      <div class="stream-info">
        <div class="stream-title">
          <strong :title="profile.label">{{
            streamLabel(profile, camera.profiles, camera.name)
          }}</strong
          ><span v-if="!profile.enabled" class="stream-state">已停用</span
          ><span
            v-else-if="profile.streamProfileId === camera.defaultPreviewProfileId"
            class="stream-default"
            >默认</span
          >
        </div>
        <p class="stream-parameters">
          {{ profile.videoCodec || '编码未获取'
          }}<template v-if="profile.width && profile.height">
            · {{ profile.width }} × {{ profile.height }}</template
          ><template v-if="profile.frameRate != null"> · {{ profile.frameRate }} fps</template>
        </p>
        <p
          v-if="streamAddress(profile, camera.accessAddress) !== '未获取'"
          class="stream-parameters"
        >
          码流地址 · {{ streamAddress(profile, camera.accessAddress) }}
        </p>
      </div>
      <span class="stream-bitrate">{{
        profile.bitrateKbps == null ? '码率未获取' : `${profile.bitrateKbps} kbps`
      }}</span>
    </article>
  </div>
  <p v-if="!camera.profiles.length" class="empty-note">尚无码流配置</p>
</template>

<style scoped>
.stream-summaries {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.stream-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 14px;
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
}
.stream-info {
  min-width: 0;
}
.stream-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 3px;
}
.stream-title strong {
  font-size: var(--camera-card-text);
  overflow-wrap: anywhere;
}
.stream-default {
  font-size: 12px;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  padding: 1px 6px;
  border-radius: 3px;
}
.stream-state {
  font-size: 12px;
  color: var(--text-secondary);
}
.stream-parameters {
  margin: 0;
  color: var(--text-secondary);
  font-size: var(--camera-card-meta);
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.stream-bitrate {
  flex-shrink: 0;
  color: var(--text-secondary);
  font-size: var(--camera-card-meta);
  font-variant-numeric: tabular-nums;
}
.empty-note {
  color: var(--text-secondary);
  font-size: var(--camera-card-text);
  line-height: 1.7;
  margin: 16px 0;
}
</style>
