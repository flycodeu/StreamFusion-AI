<!-- Modal dialog for configuring a manual remote preview node connection. -->
<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import HelpTip from '../../../../components/ui/HelpTip.vue'
import type { PreviewNodeConnectionInput } from '../api/api'

const props = defineProps<{
  busy: boolean
  connection: PreviewNodeConnectionInput | null
}>()

const emit = defineEmits<{
  close: []
  save: [draft: PreviewNodeConnectionInput]
}>()

const draft = ref<PreviewNodeConnectionInput | null>(null)

watch(
  () => props.connection,
  (value) => {
    draft.value = value ? { ...value } : null
  },
  { immediate: true },
)

function submit() {
  if (!draft.value) return
  emit('save', { ...draft.value })
}
</script>

<template>
  <ElDialog
    :model-value="!!draft"
    class="management-dialog"
    :title="draft?.version == null ? '新增远程预览节点' : '修改节点连接'"
    width="min(680px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('close')"
  >
    <template #header>
      <div class="dialog-title-with-tip">
        <span class="el-dialog__title">{{
          draft?.version == null ? '新增远程预览节点' : '修改节点连接'
        }}</span>
        <HelpTip
          content="节点控制地址不是 ZLM HTTP API，可用内网自签名 HTTPS 控制口，无需公网证书；凭据文件须预先存放在 Platform 受保护目录，文件名为「节点 ID.token」。"
          label="远程节点连接说明"
        />
      </div>
    </template>
    <form v-if="draft" class="budget-form" @submit.prevent="submit">
      <label
        >节点 ID<input
          v-model.trim="draft.nodeId"
          :readonly="draft.version != null"
          maxlength="64"
          required
      /></label>
      <label>名称<input v-model.trim="draft.name" maxlength="80" required /></label>
      <label
        >节点控制地址（高级）<input
          v-model.trim="draft.controlUri"
          type="url"
          placeholder="https://10.0.0.10:9443"
          required
      /></label>
      <label
        >浏览器可达媒体地址<input
          v-model.trim="draft.mediaAddress"
          placeholder="10.0.0.10"
          required
      /></label>
      <label class="field-full"
        >证书 SHA-256 指纹<input
          v-model.trim="draft.certificateSha256"
          minlength="64"
          maxlength="64"
          required
      /></label>
      <ElButton native-type="submit" type="primary" :loading="busy">检查并登记</ElButton>
    </form>
  </ElDialog>
</template>
