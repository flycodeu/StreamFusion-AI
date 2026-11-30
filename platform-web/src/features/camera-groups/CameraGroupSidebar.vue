<script setup lang="ts">
import { ElButton, ElDrawer, vLoading } from 'element-plus'
import type { CameraGroup } from '../../api/camera-groups/types'
import RequestError from '../../components/feedback/RequestError.vue'
import GroupTree from './GroupTree.vue'

const open = defineModel<boolean>('open', { required: true })

defineProps<{
  groups: CameraGroup[]
  groupId: string | null
  pendingOnly: boolean
  groupPath: string
  focusGroups: boolean
  canManage: boolean
  loading: boolean
  deleting: boolean
  error: unknown
}>()

const emit = defineEmits<{
  reload: []
  selectGroup: [groupId: string | null]
  selectPending: []
  createRoot: []
  action: [action: 'create' | 'edit' | 'delete', group: CameraGroup]
}>()
</script>

<template>
  <ElButton class="mobile-group-toggle" :aria-expanded="open" @click="open = !open"
    >分组：{{ groupPath }}</ElButton
  >
  <aside
    v-loading="loading"
    class="camera-group-pane"
    :class="{ 'is-group-focused': focusGroups }"
    aria-label="视频分组"
  >
    <header class="group-pane-header">
      <h2>视频分组</h2>
      <span v-if="focusGroups" class="group-count-badge">{{ groups.length }} 组</span>
      <ElButton v-if="canManage" link type="primary" @click="emit('createRoot')">新建</ElButton>
    </header>
    <RequestError :error="error" />
    <ElButton v-if="error" link @click="emit('reload')">重新加载分组</ElButton>
    <GroupTree
      :model-value="groupId"
      :groups="groups"
      show-pending
      :pending="pendingOnly"
      :manageable="canManage"
      :disabled="deleting"
      @action="(action, group) => emit('action', action, group)"
      @update:model-value="emit('selectGroup', $event)"
      @pending="emit('selectPending')"
      @all="emit('selectGroup', null)"
    />
  </aside>
  <ElDrawer
    v-model="open"
    title="视频分组"
    direction="ltr"
    size="min(360px, 90vw)"
    destroy-on-close
  >
    <template #header>
      <header class="group-pane-header">
        <h2>视频分组</h2>
        <ElButton v-if="canManage" link type="primary" @click="emit('createRoot')">新建</ElButton>
      </header>
    </template>
    <div v-loading="loading">
      <RequestError :error="error" />
      <ElButton v-if="error" link @click="emit('reload')">重新加载分组</ElButton>
      <GroupTree
        :model-value="groupId"
        :groups="groups"
        show-pending
        :pending="pendingOnly"
        :manageable="canManage"
        :disabled="deleting"
        @action="(action, group) => emit('action', action, group)"
        @update:model-value="emit('selectGroup', $event)"
        @pending="emit('selectPending')"
        @all="emit('selectGroup', null)"
      />
    </div>
  </ElDrawer>
</template>
