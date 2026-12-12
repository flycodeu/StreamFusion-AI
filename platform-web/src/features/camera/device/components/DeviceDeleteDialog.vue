<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import { deleteCameraDeviceAsset, getDeviceDeleteImpact } from '../api/api'
import type { CameraDeviceGroup } from '../api/types'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../../composables/usePageScope'
import { ApiRequestError } from '../../../../lib/http/error'

type Impact = Awaited<ReturnType<typeof getDeviceDeleteImpact>>
interface Entry {
  target: CameraDeviceGroup
  stage: 'checking' | 'ready' | 'blocked' | 'deleted' | 'rejected' | 'unconfirmed'
  impact?: Impact
  removedSource?: boolean
  error?: unknown
}

const props = defineProps<{ targets: CameraDeviceGroup[] }>()
const emit = defineEmits<{ close: []; changed: [deviceIds: string[]] }>()
const active = usePageScope()()
const entries = ref<Entry[]>(props.targets.map((target) => ({ target, stage: 'checking' })))
const busy = ref(true)
const submitted = ref(false)
const deleting = computed(() => submitted.value && busy.value)
const readyCount = computed(() => entries.value.filter((entry) => entry.stage === 'ready').length)
const removedCount = computed(
  () => entries.value.filter((entry) => entry.stage === 'deleted').length,
)

async function check(entry: Entry) {
  entry.stage = 'checking'
  entry.error = undefined
  entry.impact = undefined
  try {
    const impact = await getDeviceDeleteImpact(entry.target.deviceId)
    if (!active()) return
    entry.impact = impact
    entry.stage = 'ready'
  } catch (error) {
    if (!active()) return
    entry.error = error
    entry.stage = 'blocked'
  }
}

function stale(entry: Entry) {
  return (
    entry.stage === 'rejected' &&
    entry.error instanceof ApiRequestError &&
    entry.error.status === 412
  )
}
async function recheck(entry: Entry) {
  if (busy.value || !stale(entry)) return
  busy.value = true
  await check(entry)
  if (active()) busy.value = false
}

onMounted(async () => {
  for (let offset = 0; offset < entries.value.length && active(); offset += 4)
    await Promise.all(entries.value.slice(offset, offset + 4).map(check))
  if (active()) busy.value = false
})

async function confirm() {
  if (!active() || busy.value || !readyCount.value) return
  busy.value = true
  submitted.value = true
  const deleted: string[] = []
  for (const entry of entries.value) {
    if (entry.stage !== 'ready' || !entry.impact) continue
    const { deviceId, revision } = entry.impact
    try {
      const removedSource = await deleteCameraDeviceAsset(deviceId, revision)
      if (!active()) return
      entry.removedSource = removedSource
      entry.stage = 'deleted'
      deleted.push(deviceId)
    } catch (error) {
      if (!active()) return
      entry.error = error
      entry.stage =
        error instanceof ApiRequestError &&
        (error.code === 'INVALID_REQUEST' ||
          error.code === 'CSRF_UNAVAILABLE' ||
          (error.status !== undefined && error.status >= 400 && error.status < 500))
          ? 'rejected'
          : 'unconfirmed'
    }
  }
  emit('changed', deleted)
  busy.value = false
}
</script>

<template>
  <ElDialog
    :model-value="true"
    title="删除相机"
    width="min(600px, calc(100vw - 32px))"
    :show-close="!deleting"
    :close-on-click-modal="!deleting"
    :close-on-press-escape="!deleting"
    @update:model-value="emit('close')"
  >
    <p v-if="!submitted">删除相机会同时移除它的全部通道和码流配置。</p>
    <p v-else-if="entries.length > 1" role="status">
      已确认删除 {{ removedCount }} 台，共 {{ entries.length }} 台。
    </p>
    <ul class="device-delete-results" aria-live="polite">
      <li v-for="entry in entries" :key="entry.target.deviceId">
        <strong>{{ entry.target.name }}</strong>
        <small v-if="entry.target.accessAddress"> · {{ entry.target.accessAddress.host }}</small>

        <span v-if="entry.stage === 'checking'">正在核对…</span>
        <span v-else-if="entry.stage === 'ready' && entry.impact">
          {{ entry.impact.channelCount }} 个通道；
          {{ entry.impact.removesSource ? '连接配置一并清理' : '保留连接配置' }}
        </span>
        <span v-else-if="entry.stage === 'deleted'">
          已删除；{{ entry.removedSource ? '已清理连接配置' : '已保留连接配置' }}
        </span>
        <span v-else-if="entry.stage === 'blocked'">未提交删除</span>
        <span v-else-if="entry.stage === 'rejected'">未删除</span>
        <span v-else>删除未确认，请刷新列表核对</span>
        <RequestError
          v-if="entry.stage !== 'unconfirmed'"
          compact
          :error="entry.error"
          :advice="stale(entry) ? '设备资料已变化，请重新核对删除范围。' : undefined"
        />
        <ElButton v-if="stale(entry)" type="primary" link :disabled="busy" @click="recheck(entry)"
          >重新核对</ElButton
        >
      </li>
    </ul>
    <template #footer>
      <ElButton :disabled="deleting" @click="emit('close')">
        {{ submitted ? '关闭' : '取消' }}
      </ElButton>
      <ElButton
        v-if="!submitted || readyCount"
        type="danger"
        :loading="busy"
        :disabled="!readyCount"
        @click="confirm"
        >确认删除 {{ readyCount }} 台</ElButton
      >
    </template>
  </ElDialog>
</template>

<style scoped>
.device-delete-results {
  list-style: none;
  max-height: 55vh;
  overflow-y: auto;
  padding: 0;
}
.device-delete-results li {
  padding: 12px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.device-delete-results span {
  display: block;
  margin-top: 4px;
  color: var(--el-text-color-secondary);
}
</style>
