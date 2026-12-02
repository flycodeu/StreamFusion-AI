<!-- Modal dialog for registering a dedicated ZLM HTTP instance. -->
<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import HelpTip from '../../../../components/ui/HelpTip.vue'
import type { DirectZlmInput } from '../api/api'
import { directBudgetFields as directFields } from '../nodePresentation'

const props = defineProps<{
  busy: boolean
  directForm: DirectZlmInput | null
}>()

const emit = defineEmits<{
  close: []
  save: [draft: DirectZlmInput]
}>()

const draft = ref<DirectZlmInput | null>(null)

watch(
  () => props.directForm,
  (value) => {
    draft.value = value ? { ...value, budget: { ...value.budget } } : null
  },
  { immediate: true },
)

function submit() {
  if (props.busy || !draft.value) return
  const payload: DirectZlmInput = {
    ...draft.value,
    budget: { ...draft.value.budget },
  }
  draft.value.secret = ''
  emit('save', payload)
}
</script>

<template>
  <ElDialog
    :model-value="!!draft"
    class="management-dialog"
    title="接入 ZLM"
    width="min(620px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('close')"
  >
    <template #header>
      <div class="dialog-title-with-tip">
        <span class="el-dialog__title">接入 ZLM</span>
        <HelpTip content="填写内网 HTTP API；安装位置仅用于登记。" label="接入 ZLM 说明" />
      </div>
    </template>
    <form v-if="draft" class="budget-form" @submit.prevent="submit">
      <label>实例名称<input v-model.trim="draft.name" maxlength="80" required /></label>
      <label>内网 IP<input v-model.trim="draft.apiHost" placeholder="10.0.0.10" required /></label>
      <label
        >HTTP 端口<input v-model.number="draft.apiPort" type="number" min="1" max="65535" required
      /></label>
      <label
        >安装位置（选填）<input
          v-model.trim="draft.installPath"
          maxlength="512"
          placeholder="例如 /opt/zlm"
        />
      </label>
      <label
        >ZLM secret<input
          v-model="draft.secret"
          type="password"
          autocomplete="new-password"
          required
      /></label>
      <details class="form-advanced">
        <summary>高级设置：媒体地址与预算</summary>
        <div class="budget-form form-advanced-fields">
          <label
            >浏览器可达媒体地址<input
              v-model.trim="draft.mediaAddress"
              :placeholder="draft.apiHost || '默认同内网 IP'"
          /></label>
          <label
            >优先级<input v-model.number="draft.priority" type="number" min="0" max="1000" required
          /></label>
          <label v-for="field in directFields" :key="field.key">
            {{ field.label
            }}<input
              v-model.number="draft.budget[field.key]"
              type="number"
              :min="field.min"
              :max="field.max"
              required
            />
          </label>
        </div>
      </details>
      <ElButton native-type="submit" type="primary" :loading="busy">检查并接入</ElButton>
    </form>
  </ElDialog>
</template>
