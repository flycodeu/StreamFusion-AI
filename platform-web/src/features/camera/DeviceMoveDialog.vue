<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElDialog, ElTreeSelect } from 'element-plus'
import {
  getDevicePlacements,
  getGroupTree,
  moveDevice,
  previewDeviceMove,
} from '../../api/camera-groups/api'
import type { CameraGroup } from '../../api/camera-groups/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import { groupTree, type GroupNode } from '../camera-groups/tree'

const props = defineProps<{ deviceId: string; name: string; initialGroupId?: string }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const groups = ref<CameraGroup[]>([])
const placement = ref<Awaited<ReturnType<typeof getDevicePlacements>> | null>(null)
const selected = ref<string[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref<unknown>(null)
const preview = ref<Awaited<ReturnType<typeof previewDeviceMove>> | null>(null)
const captureScope = usePageScope()
const choices = computed(() => groupTree(groups.value))
const paths = computed(() => {
  const result = new Map<string, string>()
  function visit(nodes: GroupNode[]) {
    for (const node of nodes) {
      result.set(node.groupId, node.path)
      visit(node.children)
    }
  }
  visit(choices.value)
  return result
})
const unchanged = computed(() => {
  const before = placement.value?.groupIds ?? []
  return (
    before.length === selected.value.length && before.every((id) => selected.value.includes(id))
  )
})

async function load() {
  const active = captureScope()
  loading.value = true
  error.value = null
  placement.value = null
  preview.value = null
  try {
    const [tree, current] = await Promise.all([getGroupTree(), getDevicePlacements(props.deviceId)])
    if (!active()) return
    groups.value = tree
    placement.value = current
    selected.value = [
      ...new Set([...current.groupIds, ...(props.initialGroupId ? [props.initialGroupId] : [])]),
    ]
  } catch (cause) {
    if (active()) error.value = cause
  } finally {
    if (active()) loading.value = false
  }
}

async function save() {
  if (!placement.value || !selected.value.length || unchanged.value || saving.value) return
  const active = captureScope()
  const id = props.deviceId
  saving.value = true
  error.value = null
  try {
    const proposed = preview.value
    if (proposed) {
      await moveDevice(id, {
        version: proposed.current.version,
        groupIds: proposed.groupIds,
        confirmation: proposed.confirmation,
      })
      if (active()) emit('saved')
    } else {
      const result = await previewDeviceMove(id, {
        version: placement.value.version,
        groupIds: [...selected.value],
      })
      if (active()) preview.value = result
    }
  } catch (cause) {
    if (active()) {
      error.value = cause
      preview.value = null
    }
  } finally {
    if (active()) saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <ElDialog
    :model-value="true"
    title="编辑设备分组"
    class="management-dialog"
    align-center
    width="min(640px, calc(100vw - 32px))"
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @close="emit('close')"
  >
    <strong>{{ name }}</strong>
    <RequestError :error="error" />
    <div v-if="placement" class="placement-fields">
      <div>
        <h3>当前分组</h3>
        <ul v-if="placement.groupIds.length">
          <li v-for="id in placement.groupIds" :key="id">{{ paths.get(id) ?? id }}</li>
        </ul>
        <p v-else>待归档</p>
      </div>
      <div v-if="preview">
        <h3>保存后的分组</h3>
        <ul>
          <li v-for="id in preview.groupIds" :key="id">{{ paths.get(id) ?? id }}</li>
        </ul>
        <p>
          影响 {{ preview.affectedDeviceCount }} 台设备，新增访问
          {{ preview.gainedUserCount }} 人，失去访问 {{ preview.lostUserCount }} 人
        </p>
      </div>
      <ElTreeSelect
        v-else
        v-model="selected"
        :data="choices"
        :props="{ label: 'path', children: 'children' }"
        node-key="groupId"
        aria-label="设备分组"
        multiple
        show-checkbox
        check-strictly
        filterable
        placeholder="选择设备所属分组"
        :disabled="saving"
      />
    </div>
    <ElButton v-if="error" link :disabled="saving || loading" @click="load">重新读取分组</ElButton>
    <template #footer>
      <ElButton v-if="preview" :disabled="saving" @click="preview = null">重新选择</ElButton>
      <ElButton :disabled="saving" @click="emit('close')">取消</ElButton>
      <ElButton
        type="primary"
        :loading="saving"
        :disabled="loading || !placement || !selected.length || unchanged"
        @click="save"
        >{{ preview ? '保存设备分组' : '下一步：确认影响' }}</ElButton
      >
    </template>
  </ElDialog>
</template>

<style scoped>
.placement-fields {
  display: grid;
  gap: 16px;
  margin: 12px 0;
}
.placement-fields h3 {
  font-size: 14px;
  margin: 0 0 8px;
}
.placement-fields ul {
  margin: 0;
  padding-left: 20px;
}
.placement-fields li {
  overflow-wrap: anywhere;
}
</style>
