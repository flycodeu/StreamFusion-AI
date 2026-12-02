<script setup lang="ts">
import { ElButton } from 'element-plus'
import { FolderAdd, Grid, List, Refresh, Upload } from '@element-plus/icons-vue'

defineOptions({ name: 'StorageLibraryToolbar' })

export interface BreadcrumbItem {
  name: string
  prefix: string
}

defineProps<{
  rootLabel: string
  breadcrumbs: BreadcrumbItem[]
  layout: 'grid' | 'list'
  busy: boolean
  mutating: boolean
  hasAccessError: boolean
}>()

const emit = defineEmits<{
  upload: []
  createFolder: []
  refresh: []
  'update:layout': [value: 'grid' | 'list']
  navigate: [prefix: string]
}>()
</script>

<template>
  <div class="file-toolbar">
    <ElButton
      type="primary"
      :icon="Upload"
      :disabled="busy || mutating || hasAccessError"
      @click="emit('upload')"
      >上传文件</ElButton
    ><ElButton
      :icon="FolderAdd"
      :disabled="busy || mutating || hasAccessError"
      @click="emit('createFolder')"
      >新建文件夹</ElButton
    >
    <div class="spacer" />
    <ElButton
      :icon="Refresh"
      :disabled="busy || mutating"
      aria-label="刷新文件"
      @click="emit('refresh')"
    />
    <div class="view-toggle">
      <ElButton
        :icon="Grid"
        :type="layout === 'grid' ? 'primary' : undefined"
        :plain="layout === 'grid'"
        aria-label="网格视图"
        :aria-pressed="layout === 'grid'"
        @click="emit('update:layout', 'grid')"
      /><ElButton
        :icon="List"
        :type="layout === 'list' ? 'primary' : undefined"
        :plain="layout === 'list'"
        aria-label="列表视图"
        :aria-pressed="layout === 'list'"
        @click="emit('update:layout', 'list')"
      />
    </div>
  </div>
  <nav class="breadcrumbs" aria-label="文件路径">
    <button type="button" :disabled="mutating" @click="emit('navigate', '')">
      {{ rootLabel }}</button
    ><template v-for="crumb in breadcrumbs" :key="crumb.prefix"
      ><span>/</span
      ><button type="button" :disabled="mutating" @click="emit('navigate', crumb.prefix)">
        {{ crumb.name }}
      </button></template
    >
  </nav>
</template>
