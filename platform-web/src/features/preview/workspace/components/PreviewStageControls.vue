<!-- Bottom preview stage bar housing capacity indicator, stats toggle, saved views, and layout picker. -->
<script setup lang="ts">
import { Folder, Grid } from '@element-plus/icons-vue'
import { ElButton } from 'element-plus'
import type { PreviewLayout } from '../layouts'
import PreviewCapacity from '../PreviewCapacity.vue'
import PreviewLayoutPicker from '../PreviewLayoutPicker.vue'
import PreviewSavedViews from '../PreviewSavedViews.vue'
import type { SavedView } from '../saved-views'

defineProps<{
  deviceMode: boolean
  catalogOpen: boolean
  showStats: boolean
  openingView: boolean
  layout: PreviewLayout
  currentView: () => Pick<SavedView, 'layout' | 'slots'>
}>()

const emit = defineEmits<{
  toggleCatalog: []
  toggleStats: []
  openView: [view: SavedView]
  selectLayout: [value: PreviewLayout]
}>()
</script>

<template>
  <footer class="stage-controls" aria-label="预览控制">
    <PreviewCapacity />
    <ElButton
      v-if="!deviceMode"
      class="catalog-toggle"
      :icon="Folder"
      :aria-expanded="catalogOpen"
      @click="emit('toggleCatalog')"
      >相机列表</ElButton
    >
    <div class="canvas-options">
      <ElButton
        size="small"
        :type="showStats ? 'primary' : 'default'"
        :aria-pressed="showStats"
        :icon="Grid"
        @click="emit('toggleStats')"
        >码率信息</ElButton
      >
      <PreviewSavedViews
        :busy="openingView"
        :current="currentView"
        @open="emit('openView', $event)"
      />
      <PreviewLayoutPicker
        :model-value="layout"
        @update:model-value="emit('selectLayout', $event)"
      />
    </div>
  </footer>
</template>

<style scoped>
.stage-controls {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-shrink: 0;
  min-width: 0;
  gap: 12px;
  padding: 8px 14px;
  border: 1px solid var(--preview-line);
  border-radius: 10px;
  background: #ffffff;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.03);
}
.canvas-options {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.stage-controls :deep(.el-button) {
  height: 32px;
}
.catalog-toggle {
  display: none;
}
@media (max-width: 1100px) {
  .catalog-toggle {
    display: inline-flex;
    margin-right: auto;
  }
}
@media (max-width: 680px) {
  .stage-controls {
    gap: 6px;
    padding: 8px 10px;
    flex-wrap: wrap;
  }
  .canvas-options {
    margin-left: auto;
    gap: 6px;
  }
  .catalog-toggle {
    padding-inline: 8px;
    font-size: 12px;
  }
}
</style>
