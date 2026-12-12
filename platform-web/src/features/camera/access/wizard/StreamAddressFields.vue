<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton, ElFormItem, ElInput } from 'element-plus'
import { getIngressStatus } from '../api/api'
import { usePageScope } from '../../../../composables/usePageScope'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { isIngressMethod, type ConnectionDraft } from '../model/form'
defineProps<{ disabled: boolean }>()
const model = defineModel<ConnectionDraft>({ required: true })
const passive = computed(() => isIngressMethod(model.value.method))
const captureScope = usePageScope()
const error = ref<unknown>(null)
const ingressSummary = ref(''),
  ingressLoading = ref(false)
let ingressSequence = 0
async function inspectIngress() {
  if (ingressLoading.value) return
  const active = captureScope()
  const current = ++ingressSequence
  ingressLoading.value = true
  ingressSummary.value = ''
  error.value = null
  try {
    const status = await getIngressStatus()
    if (active() && current === ingressSequence)
      ingressSummary.value = !status.enabled
        ? '主动接入尚未启用，请管理员配置。'
        : `ZLM ${status.mediaHost}:${status.rtspPort}；GB28181 ${status.gbEnabled ? `已启用，SIP 端口 ${status.sipPort}，已注册 ${status.registeredDevices} 台` : '未启用'}。`
  } catch (cause) {
    if (active() && current === ingressSequence) error.value = cause
  } finally {
    if (active() && current === ingressSequence) ingressLoading.value = false
  }
}
const urlPlaceholder = computed(
  () =>
    ({
      RTMP: 'rtmp://192.168.1.10:1935/live/camera',
      FLV: 'http://192.168.1.10/live/camera.flv',
      HLS: 'http://192.168.1.10/live/camera.m3u8',
      CRTSP: 'rtsp://ZLM地址:554/sf_ingress/32位流ID',
      GB28181: 'gb28181://ZLM地址:554/20位设备ID/20位通道ID',
    })[model.value.method] ?? 'rtsp://192.168.1.10:554/实际视频路径',
)

watch(
  () => model.value.method,
  () => {
    ingressSequence++
    ingressLoading.value = false
    ingressSummary.value = ''
    error.value = null
  },
  { flush: 'sync' },
)
</script>
<template>
  <RequestError :error="error" action="读取主动接入配置" />

  <ElFormItem label="相机名称" required
    ><ElInput v-model="model.name" maxlength="100" placeholder="例如：高炉东侧"
  /></ElFormItem>
  <ElFormItem
    v-for="(_, index) in model.rtspUrls"
    :key="index"
    :label="index ? `其他码流 ${index}` : model.method === 'RTSP' ? 'RTSP 地址' : '视频流地址'"
    required
  >
    <div class="url-row">
      <ElInput
        v-model="model.rtspUrls[index]"
        class="stream-url-input"
        type="password"
        show-password
        autocomplete="off"
        maxlength="8192"
        :placeholder="urlPlaceholder"
      /><ElButton
        v-if="index > 0"
        class="url-remove-btn"
        :disabled="disabled"
        @click="model.rtspUrls.splice(index, 1)"
        >移除</ElButton
      >
    </div>
  </ElFormItem>
  <ElFormItem class="add-stream-item">
    <ElButton
      link
      type="primary"
      class="add-stream-btn"
      :disabled="disabled || model.rtspUrls.length >= 8"
      @click="model.rtspUrls.push('')"
    >
      + 添加其他码流地址
      <span class="stream-count">（{{ model.rtspUrls.length }}/8）</span>
    </ElButton>
  </ElFormItem>
  <div v-if="passive" class="ingress-card">
    <span class="ingress-card__text">
      {{ ingressSummary || '可读取当前媒体节点（ZLM / SIP）的主动接入地址与端口。' }}
    </span>
    <ElButton size="small" :loading="ingressLoading" @click="inspectIngress"
      >读取主动接入配置</ElButton
    >
  </div>
  <p v-if="model.method === 'HLS'" class="field-note">支持未加密的 MPEG-TS HLS。</p>
</template>
<style scoped>
.url-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}
.stream-url-input {
  flex: 1;
  min-width: 0;
}
.stream-url-input :deep(.el-input__inner) {
  font-family: var(--sf-font-mono);
  font-size: var(--sf-fs-sub);
}
.url-remove-btn {
  flex-shrink: 0;
}
.add-stream-item {
  margin-top: -8px;
  margin-bottom: 18px;
}
.add-stream-btn {
  padding-inline: 0;
  font-size: var(--sf-fs-sub);
}
.stream-count {
  color: var(--sf-text-muted);
  font-weight: 400;
  font-variant-numeric: tabular-nums;
}
.ingress-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 18px var(--camera-label-width, 88px);
  padding: 10px 12px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
}
.ingress-card__text {
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
  line-height: 1.5;
  min-width: 0;
  overflow-wrap: anywhere;
}
.field-note {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-caption);
  margin: -6px 0 16px var(--camera-label-width, 88px);
  line-height: 1.5;
}
@media (max-width: 640px) {
  .ingress-card,
  .field-note {
    margin-left: 0;
  }
  .ingress-card {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
