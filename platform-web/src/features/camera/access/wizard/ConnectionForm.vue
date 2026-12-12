<script setup lang="ts">
import type { DeviceInputIssue } from '../../device/manual'
import { computed, onMounted, ref, watch } from 'vue'
import { ElButton, ElForm, ElFormItem, ElOption, ElSelect } from 'element-plus'
import type { AccessMethod, AccessOptions } from '../api/types'
import * as sourceApi from '../../source/api/api'
import StreamAddressFields from './StreamAddressFields.vue'
import ProtocolChoices from './ProtocolChoices.vue'
import PlatformProductSelect from './PlatformProductSelect.vue'
import SourceEditor from '../../source/SourceEditor.vue'
import type { Source } from '../../source/api/types'
import { usePageScope } from '../../../../composables/usePageScope'
import RequestError from '../../../../components/feedback/RequestError.vue'
import ConnectionCredentials from './ConnectionCredentials.vue'
import LoginConnectionFields from './LoginConnectionFields.vue'
import { isIngressMethod, isStreamMethod, type ConnectionDraft } from '../model/form'
import { getPlatformConnection } from '../../model/platformConnection'

const props = defineProps<{
  options: AccessOptions
  disabled: boolean
  addingDevice?: boolean
  issue?: DeviceInputIssue | null
}>()
const emit = defineEmits<{ editing: [value: boolean] }>()
const model = defineModel<ConnectionDraft>({ required: true })
const editingSource = ref(false)
watch(editingSource, (value) => emit('editing', value))
const descriptor = computed(() =>
  props.options.adapters?.find((item) => item.type === model.value.method),
)
const platformMode = computed(() =>
  props.options.methods.some((method) =>
    props.options.adapters?.some(
      (adapter) => adapter.type === method && adapter.category === 'PLATFORM',
    ),
  ),
)
const platformPresets = computed(
  () =>
    props.options.platformPresets ??
    props.options.adapters
      .filter((adapter) => adapter.category === 'PLATFORM')
      .map((adapter) => ({
        type: adapter.type,
        label: adapter.label,
        apiFamily: '目录接口',
        available: true,
        status: '',
      })),
)
const selectedPreset = computed(() =>
  platformPresets.value.find((item) => item.type === model.value.method),
)
const unavailable = computed(() => platformMode.value && selectedPreset.value?.available === false)
const streamMode = computed(
  () =>
    isStreamMethod(model.value.method) ||
    ['RTSP_URL', 'STREAM_URL'].includes(descriptor.value?.inputKind ?? ''),
)
const passive = computed(() => isIngressMethod(model.value.method))
const platform = computed(() => getPlatformConnection(model.value.method))
const isPlatform = computed(() => descriptor.value?.category === 'PLATFORM' || !!platform.value)
const sources = ref<Source[]>([]),
  selectedSource = ref<Source | null>(null),
  searching = ref(false),
  loadingDetail = ref(false),
  error = ref<unknown>(null),
  sourceTotal = ref(0)
const captureScope = usePageScope()
const loading = computed(() => searching.value || loadingDetail.value)
let searchSequence = 0,
  detailSequence = 0
function mergeSelected(items: Source[]) {
  const selected = selectedSource.value
  if (!selected || selected.sourceId !== model.value.sourceId) return items
  return [selected, ...items.filter((item) => item.sourceId !== selected.sourceId)]
}
function sourceLabel(source: Source) {
  const endpoint = source.endpoints.find((item) => item.purpose === 'PLATFORM_HTTP')
  return endpoint ? `${source.name} · ${endpoint.scheme.toUpperCase()}` : source.name
}
function changeMethod(method: AccessMethod) {
  if (method === model.value.method) return
  const retained =
    selectedSource.value?.connectionCategory === 'DEVICE' &&
    !selectedSource.value.adapterType &&
    (method === 'AUTO' ||
      props.options.adapters?.some((item) => item.type === method && item.category === 'DEVICE'))
      ? selectedSource.value
      : null
  model.value.method = method
  error.value = null
  if (!retained) {
    model.value.sourceId = null
    model.value.sourceVersion = null
    selectedSource.value = null
  }
  model.value.username = ''
  model.value.password = ''
  model.value.rtspUrls = ['']
  sources.value = retained ? [retained] : []
  searchSequence++
  detailSequence++
  searching.value = false
  loadingDetail.value = false
  if (!retained && model.value.reuse) void searchSources()
}
async function searchSources(name = '') {
  if (unavailable.value) return
  const current = ++searchSequence,
    active = captureScope()
  searching.value = true
  error.value = null
  try {
    const result = await sourceApi.getSources({
      page: 1,
      size: 100,
      name: name.trim() || undefined,
      enabled: true,
      adapterType: model.value.method === 'AUTO' ? undefined : model.value.method,
    })
    if (!active() || current !== searchSequence) return
    sources.value = mergeSelected(
      result.items.filter(
        (source) =>
          ((source.adapterType &&
            props.options.methods.includes(source.adapterType as AccessMethod)) ||
            (model.value.method === 'AUTO' && source.connectionCategory === 'DEVICE')) &&
          (model.value.method !== 'AUTO' || source.adapterType !== 'RTSP'),
      ),
    )
    sourceTotal.value = result.total
  } catch (cause) {
    if (active() && current === searchSequence) {
      sources.value = mergeSelected([])
      sourceTotal.value = 0
      error.value = cause
    }
  } finally {
    if (active() && current === searchSequence) searching.value = false
  }
}
async function selectSource() {
  error.value = null
  const current = ++detailSequence,
    active = captureScope()
  model.value.sourceVersion = null
  selectedSource.value = null
  if (!model.value.sourceId) {
    loadingDetail.value = false
    return
  }
  loadingDetail.value = true
  try {
    const source = await sourceApi.getSource(model.value.sourceId)
    if (!active() || current !== detailSequence) return
    model.value.sourceVersion = source.version
    selectedSource.value = source
    sources.value = mergeSelected(sources.value)
  } catch (cause) {
    if (active() && current === detailSequence) error.value = cause
  } finally {
    if (active() && current === detailSequence) loadingDetail.value = false
  }
}
async function sourceSaved() {
  editingSource.value = false
  await selectSource()
}
onMounted(async () => {
  if (model.value.reuse) {
    await searchSources()
    if (model.value.sourceId) await selectSource()
  }
})
watch(
  () => model.value.reuse,
  (reuse) => {
    error.value = null
    model.value.username = ''
    model.value.password = ''
    model.value.sourceId = null
    model.value.sourceVersion = null
    selectedSource.value = null
    searchSequence++
    detailSequence++
    searching.value = false
    loadingDetail.value = false
    if (reuse) void searchSources()
  },
)
watch(
  () => model.value.host,
  (next, previous) => {
    if (previous.trim() && next.trim() !== previous.trim()) {
      model.value.username = ''
      model.value.password = ''
    }
  },
  { flush: 'sync' },
)
</script>

<template>
  <div class="connection-form">
    <div v-if="!editingSource" class="connection-form-centered">
      <PlatformProductSelect
        v-if="platformMode"
        :method="model.method"
        :presets="platformPresets"
        :disabled="disabled || loading"
        @select="changeMethod"
      />
      <ElForm
        v-if="!unavailable"
        label-position="right"
        label-width="var(--camera-label-width, 88px)"
        :disabled="disabled"
        @submit.prevent
      >
        <ElFormItem v-if="platformMode && platform && !model.reuse" label="已有连接">
          <ElButton link type="primary" :disabled="disabled || loading" @click="model.reuse = true"
            >使用已保存连接</ElButton
          >
          <span class="connection-help">无需重新填写平台账号和密钥</span>
        </ElFormItem>
        <RequestError :compact="addingDevice" :error="error" action="读取已保存的连接" />
        <template v-if="model.reuse">
          <ElFormItem
            label="已保存连接"
            required
            data-field="sourceId"
            :error="issue?.field === 'sourceId' ? issue.message : undefined"
          >
            <div class="saved-source-row">
              <ElSelect
                v-model="model.sourceId"
                remote
                filterable
                :remote-method="searchSources"
                :loading="loading"
                :no-data-text="error ? '未能加载连接' : '暂无已保存的连接'"
                no-match-text="没有匹配的连接"
                placeholder="输入连接名称搜索"
                @change="selectSource"
              >
                <ElOption
                  v-for="source in sources"
                  :key="source.sourceId"
                  :value="source.sourceId"
                  :label="sourceLabel(source)"
                />
              </ElSelect>
              <ElButton
                v-if="model.sourceId"
                link
                type="primary"
                class="source-action-btn"
                :disabled="disabled || loading"
                @click="editingSource = true"
                >连接设置</ElButton
              >
              <ElButton
                link
                class="source-action-btn"
                :disabled="disabled"
                @click="model.reuse = false"
                >改用新连接</ElButton
              >
            </div>
          </ElFormItem>
          <p v-if="sourceTotal > 100" class="field-note">
            匹配超过 100 项，请输入更完整的连接名称。
          </p>
        </template>
        <ElFormItem
          v-if="streamMode && options.methods.length > 1"
          label="视频流协议"
          class="protocol-item"
        >
          <ProtocolChoices
            label="视频流协议"
            :options="options"
            :selected="model.method"
            :disabled="disabled || loading"
            @select="changeMethod"
          />
        </ElFormItem>
        <StreamAddressFields v-if="streamMode" v-model="model" :disabled="disabled" />
        <ConnectionCredentials
          v-if="streamMode && !model.reuse && !passive"
          v-model="model"
          stream-mode
        />
        <LoginConnectionFields
          v-if="!streamMode"
          v-model="model"
          :is-platform="isPlatform"
          :adding-device="addingDevice"
          :issue="issue"
          :options="options"
          :disabled="disabled || loading"
          @method="changeMethod"
        >
          <template #extras><slot name="extras" /></template>
          <template #brand><slot v-if="!model.reuse" name="brand" /></template>
          <template #group><slot name="group" /></template>
        </LoginConnectionFields>
        <slot v-if="!model.reuse" />
      </ElForm>
    </div>
    <SourceEditor
      embedded
      v-if="editingSource && model.sourceId"
      :source-id="model.sourceId"
      @close="editingSource = false"
      @saved="sourceSaved"
    />
  </div>
</template>

<style scoped>
.connection-form-centered {
  width: 100%;
  max-width: 640px;
  margin: 0 auto;
}
.connection-form-centered :deep(.el-select),
.connection-form-centered :deep(.el-tree-select),
.connection-form-centered :deep(.el-input-number) {
  width: 100%;
}
.connection-form-centered :deep(.el-form-item) {
  margin-bottom: 18px;
}
.connection-form-centered :deep(.el-form-item__label) {
  color: var(--sf-text-regular);
  font-weight: 400;
  white-space: nowrap;
}
.saved-source-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
}
.saved-source-row > :first-child {
  flex: 1;
  min-width: 0;
}
.source-action-btn {
  flex-shrink: 0;
  margin-left: 0;
}
.connection-help {
  margin-left: 8px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.field-note {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  line-height: 1.6;
  margin: -8px 0 16px var(--camera-label-width, 88px);
}
@media (max-width: 640px) {
  .field-note {
    margin-left: 0;
  }
}
</style>
