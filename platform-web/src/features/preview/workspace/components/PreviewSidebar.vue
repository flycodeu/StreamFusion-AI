<!-- Camera catalog sidebar with search, paginated device/channel tree, and refresh. -->
<script setup lang="ts">
import { Refresh, Search } from '@element-plus/icons-vue'
import { ElButton, ElEmpty, ElInput, vLoading } from 'element-plus'
import type { CameraGroup } from '../../../camera/groups/api/types'
import type { PreviewChannel, PreviewDevice } from '../../api/types'
import type { PreviewChildPage } from '../../catalog/usePreviewCatalog'
import PreviewCameraTree from '../../catalog/PreviewCameraTree.vue'

defineProps<{
  open: boolean
  loading: boolean
  devices: PreviewDevice[]
  childPages: ReadonlyMap<string, PreviewChildPage>
  groups: CameraGroup[]
  searching: boolean
  hasMore: boolean
  loadedDeviceCount: number
  total: number
  search: string
}>()

const emit = defineEmits<{
  'update:search': [value: string]
  refresh: []
  loadMore: []
  expandDevice: [deviceId: string]
  moreChannels: [deviceId: string]
  channel: [channel: PreviewChannel]
}>()
</script>

<template>
  <aside class="preview-sidebar" :class="{ 'is-open': open }" aria-label="可见相机">
    <header class="preview-sidebar-heading">
      <div><h1>相机列表</h1></div>
      <ElButton
        :icon="Refresh"
        text
        circle
        :loading="loading"
        aria-label="刷新相机"
        @click="emit('refresh')"
      />
    </header>
    <ElInput
      :model-value="search"
      :prefix-icon="Search"
      clearable
      placeholder="搜索相机"
      class="camera-search"
      @update:model-value="emit('update:search', $event)"
    />
    <div v-loading="loading" class="camera-list">
      <PreviewCameraTree
        v-if="devices.length"
        :devices="devices"
        :pages="childPages"
        :groups="groups"
        :searching="searching"
        @expand-device="emit('expandDevice', $event)"
        @more-channels="emit('moreChannels', $event)"
        @channel="emit('channel', $event)"
      />
      <ElEmpty v-if="!loading && !devices.length" :image-size="66" description="暂无可见相机" />
      <ElButton v-if="hasMore" text :loading="loading" class="load-more" @click="emit('loadMore')"
        >加载更多</ElButton
      >
    </div>
    <footer class="preview-sidebar-footer">
      <span>已加载 {{ loadedDeviceCount }} 台</span><span>共 {{ total }} 台</span>
    </footer>
  </aside>
</template>

<style scoped>
.preview-sidebar {
  display: flex;
  flex-direction: column;
  width: clamp(256px, 20vw, 312px);
  flex-shrink: 0;
  min-height: 0;
  background: #ffffff;
  border-right: 1px solid var(--preview-line);
}
.preview-sidebar-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 16px 10px;
  gap: 10px;
}
.preview-sidebar-heading h1 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: #0f172a;
  letter-spacing: -0.01em;
}
.preview-sidebar-heading :deep(.el-button) {
  color: var(--preview-muted);
}
.camera-search {
  width: auto;
  margin: 0 14px 12px;
}
.camera-search :deep(.el-input__wrapper) {
  background: #f8fafc;
  border-radius: 8px;
}
.camera-list {
  min-height: 0;
  flex: 1;
  overflow: auto;
  padding: 0 10px 14px;
}
.preview-sidebar-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  border-top: 1px solid var(--preview-line);
  background: #f8fafc;
  color: var(--preview-muted);
  font-size: 12px;
}
.preview-sidebar-footer > span {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #ffffff;
  color: #475569;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}
.load-more {
  width: 100%;
  margin-top: 10px;
}
@media (max-width: 1100px) {
  .preview-sidebar {
    position: absolute;
    inset: 0 auto 0 0;
    z-index: 20;
    width: min(300px, calc(100% - 40px));
    visibility: hidden;
    transform: translateX(-100%);
    box-shadow: 8px 0 24px #273b5224;
    transition: transform 160ms ease;
  }
  .preview-sidebar.is-open {
    visibility: visible;
    transform: translateX(0);
  }
}
@media (prefers-reduced-motion: reduce) {
  .preview-sidebar {
    transition: none;
  }
}
</style>
