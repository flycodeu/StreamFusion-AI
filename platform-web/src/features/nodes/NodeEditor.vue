<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
  ElSwitch,
} from 'element-plus'
import RequestError from '../../components/feedback/RequestError.vue'
import {
  createNode,
  probeNodeAddress,
  updateNode,
  type NodeProbeResult,
  type NodeProfileInput,
  type NodeProvision,
  type NodeRow,
} from './api'

const props = defineProps<{ row: NodeRow | null }>()
const emit = defineEmits<{
  close: []
  created: [provision: NodeProvision]
  updated: [node: NodeRow]
}>()

const form = ref<NodeProfileInput>({
  nodeId: props.row?.nodeId ?? '',
  name: props.row?.name ?? '',
  protocol: props.row?.protocol === 'https' ? 'https' : 'http',
  host: props.row?.host ?? '',
  port: props.row?.port ?? 8100,
  maxTasks: props.row?.maxTasks ?? null,
  schedulable:
    props.row?.schedulable === 'DRAINING' || props.row?.schedulable === 'DISABLED'
      ? props.row.schedulable
      : 'ACTIVE',
  allowCredentialedStream: props.row?.allowCredentialedStream ?? true,
  remark: props.row?.remark ?? '',
  version: props.row?.version ?? null,
})

const submitted = ref(false)
const probeSubmitted = ref(false)
const busy = ref(false)
const probing = ref(false)
const error = ref<unknown>(null)
const probeResult = ref<NodeProbeResult | null>(null)

const isEdit = computed(() => Boolean(props.row?.version))

const nodeIdError = computed(() => {
  if (props.row) return ''
  const v = form.value.nodeId.trim()
  if (!v) return '请输入节点 ID'
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(v)) {
    return '仅支持英文、数字、点、下划线和短横线，且以英文或数字开头（最多 64 位）'
  }
  return ''
})

const nameError = computed(() => {
  const v = form.value.name.trim()
  if (!v) return '请输入节点名称'
  if (v.length > 96) return '节点名称不能超过 96 个字符'
  return ''
})

const hostError = computed(() => {
  const v = form.value.host.trim()
  if (!v) return '请输入节点 IP 或主机名'
  if (v.length > 253) return '主机地址不能超过 253 个字符'
  if (v.includes('://') || v.includes('/') || /\s/.test(v)) {
    return '请直接填写 IP 或域名，勿包含协议前缀或路径'
  }
  if (!/^[A-Za-z0-9:.[\]-]+$/.test(v)) {
    return '主机地址包含不支持的字符'
  }
  return ''
})

const portError = computed(() => {
  const p = form.value.port
  if (!Number.isInteger(p) || p < 1 || p > 65535) {
    return '端口范围为 1 ～ 65535'
  }
  return ''
})

const dialogTitle = computed(() => {
  if (isEdit.value) return '编辑节点'
  if (props.row) return '补录节点'
  return '登记节点'
})

async function testConnection(): Promise<void> {
  probeSubmitted.value = true
  if (hostError.value || portError.value || probing.value) return
  probing.value = true
  error.value = null
  probeResult.value = null
  try {
    probeResult.value = await probeNodeAddress({
      protocol: form.value.protocol,
      host: form.value.host.trim(),
      port: form.value.port,
    })
  } catch (e) {
    error.value = e
  } finally {
    probing.value = false
  }
}

async function save(): Promise<void> {
  submitted.value = true
  if (
    busy.value ||
    probing.value ||
    nodeIdError.value ||
    nameError.value ||
    hostError.value ||
    portError.value
  ) {
    return
  }
  busy.value = true
  error.value = null
  const payload: NodeProfileInput = {
    nodeId: form.value.nodeId.trim(),
    name: form.value.name.trim(),
    protocol: form.value.protocol,
    host: form.value.host.trim(),
    port: form.value.port,
    maxTasks: form.value.maxTasks ?? null,
    schedulable: form.value.schedulable ?? 'ACTIVE',
    allowCredentialedStream: form.value.allowCredentialedStream ?? true,
    remark: form.value.remark?.trim() || null,
    version: form.value.version,
  }
  try {
    if (payload.version) {
      emit('updated', await updateNode(payload))
    } else {
      emit('created', await createNode(payload))
    }
  } catch (e) {
    error.value = e
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    :title="dialogTitle"
    width="580px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="!busy && !probing"
    :close-on-press-escape="!busy && !probing"
    :show-close="!busy && !probing"
    @close="emit('close')"
  >
    <RequestError
      v-if="error"
      :error="error"
      advice="核对节点 ID、管理地址与版本后重试。"
      class="node-dialog-alert"
    />
    <ElAlert
      v-if="probeResult"
      :type="probeResult.reachable ? 'success' : 'warning'"
      :title="probeResult.reachable ? '节点连通正常' : '节点暂不可达'"
      :description="probeResult.message"
      show-icon
      closable
      class="node-dialog-alert"
      @close="probeResult = null"
    />
    <ElForm
      class="sf-form-grid"
      label-position="top"
      :disabled="busy || probing"
      @submit.prevent="save"
    >
      <ElFormItem label="节点名称" required :error="submitted ? nameError : ''">
        <ElInput
          v-model="form.name"
          maxlength="96"
          show-word-limit
          placeholder="例如：东门边缘节点"
        />
      </ElFormItem>
      <ElFormItem label="节点 ID" required :error="submitted ? nodeIdError : ''">
        <ElInput
          v-model="form.nodeId"
          :disabled="!!row"
          maxlength="64"
          placeholder="例如：edge-01"
        />
      </ElFormItem>
      <ElFormItem label="接入协议" required>
        <ElSelect v-model="form.protocol">
          <ElOption label="HTTP（局域网 / 内网）" value="http" />
          <ElOption label="HTTPS（加密传输）" value="https" />
        </ElSelect>
      </ElFormItem>
      <ElFormItem label="管理端口" required :error="submitted || probeSubmitted ? portError : ''">
        <ElInputNumber
          v-model="form.port"
          :min="1"
          :max="65535"
          :precision="0"
          controls-position="right"
        />
      </ElFormItem>
      <ElFormItem
        class="sf-form-full"
        label="节点 IP / 主机名"
        required
        :error="submitted || probeSubmitted ? hostError : ''"
      >
        <ElInput
          v-model="form.host"
          maxlength="253"
          placeholder="例如：192.168.1.50 或 node-01.internal"
        />
      </ElFormItem>
      <ElFormItem label="调度状态">
        <ElSelect v-model="form.schedulable">
          <ElOption label="正常参与调度" value="ACTIVE" />
          <ElOption label="排空（不接新任务）" value="DRAINING" />
          <ElOption label="停用调度" value="DISABLED" />
        </ElSelect>
      </ElFormItem>
      <ElFormItem label="并发参考上限（可选）">
        <ElInputNumber
          v-model="form.maxTasks"
          :min="1"
          :max="10000"
          :precision="0"
          :value-on-clear="null"
          placeholder="留空按资源动态准入"
          controls-position="right"
        />
      </ElFormItem>
      <ElFormItem class="sf-form-full" label="允许下发含鉴权信息的 RTSP 码流">
        <ElSwitch v-model="form.allowCredentialedStream" active-text="允许" inactive-text="禁止" />
      </ElFormItem>
      <ElFormItem class="sf-form-full" label="备注">
        <ElInput
          v-model="form.remark"
          maxlength="255"
          show-word-limit
          placeholder="可选，记录节点部署位置或用途"
        />
      </ElFormItem>
    </ElForm>
    <template #footer>
      <div class="node-dialog-footer">
        <ElButton :loading="probing" :disabled="busy" @click="testConnection">测试连接</ElButton>
        <div class="node-dialog-footer__right">
          <ElButton :disabled="busy || probing" @click="emit('close')">取消</ElButton>
          <ElButton type="primary" :loading="busy" :disabled="probing" @click="save">保存</ElButton>
        </div>
      </div>
    </template>
  </ElDialog>
</template>

<style scoped>
.node-dialog-alert {
  margin-bottom: 14px;
}

.node-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.node-dialog-footer__right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.node-dialog-footer__right :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
