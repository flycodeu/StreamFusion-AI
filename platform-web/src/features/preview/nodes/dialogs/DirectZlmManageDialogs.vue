<!-- Modal dialogs for editing dedicated ZLM budgets, rotating secrets, and removal. -->
<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import HelpTip from '../../../../components/ui/HelpTip.vue'
import type { DirectZlmInstance } from '../api/api'
import { directBudgetFields as directFields } from '../nodePresentation'

export interface DirectEditingDraft {
  instance: DirectZlmInstance
  priority: number
  budget: DirectZlmInstance['budget']
  installPath: string
}

export interface DirectCredentialDraft {
  instance: DirectZlmInstance
  secret: string
}

const props = defineProps<{
  busy: boolean
  directEditing: DirectEditingDraft | null
  directCredential: DirectCredentialDraft | null
  directRemoving: DirectZlmInstance | null
}>()

const emit = defineEmits<{
  closeDirectEditing: []
  saveDirectEditing: [draft: DirectEditingDraft]
  closeDirectCredential: []
  saveDirectCredential: [draft: DirectCredentialDraft]
  closeDirectRemoving: []
  confirmRemoveDirect: []
}>()

const directEditingDraft = ref<DirectEditingDraft | null>(null)
const directCredentialDraft = ref<DirectCredentialDraft | null>(null)

watch(
  () => props.directEditing,
  (value) => {
    directEditingDraft.value = value ? { ...value, budget: { ...value.budget } } : null
  },
  { immediate: true },
)

watch(
  () => props.directCredential,
  (value) => {
    directCredentialDraft.value = value ? { ...value } : null
  },
  { immediate: true },
)

function submitDirectEditing() {
  if (!directEditingDraft.value) return
  emit('saveDirectEditing', {
    ...directEditingDraft.value,
    budget: { ...directEditingDraft.value.budget },
  })
}

function submitDirectCredential() {
  if (props.busy || !directCredentialDraft.value?.secret) return
  const payload: DirectCredentialDraft = { ...directCredentialDraft.value }
  directCredentialDraft.value.secret = ''
  emit('saveDirectCredential', payload)
}
</script>

<template>
  <ElDialog
    :model-value="!!directEditingDraft"
    class="management-dialog"
    title="ZLM 配置与预算"
    width="min(620px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('closeDirectEditing')"
  >
    <template #header>
      <div class="dialog-title-with-tip">
        <span class="el-dialog__title">ZLM 配置与预算</span>
        <HelpTip
          content="直连 ZLM 首期不支持转码，转码上限固定为 0。降低预算只影响新申请。"
          label="ZLM 预算说明"
        />
      </div>
    </template>
    <form v-if="directEditingDraft" class="budget-form" @submit.prevent="submitDirectEditing">
      <label
        >安装位置（选填）<input
          v-model.trim="directEditingDraft.installPath"
          maxlength="512"
          placeholder="例如 /opt/zlm"
        />
      </label>
      <label
        >优先级<input
          v-model.number="directEditingDraft.priority"
          type="number"
          min="0"
          max="1000"
          required
      /></label>
      <label v-for="field in directFields" :key="field.key">
        {{ field.label
        }}<input
          v-model.number="directEditingDraft.budget[field.key]"
          type="number"
          :min="field.min"
          :max="field.max"
          required
        />
      </label>
      <ElButton native-type="submit" type="primary" :loading="busy">保存</ElButton>
    </form>
  </ElDialog>

  <ElDialog
    :model-value="!!directCredentialDraft"
    class="management-dialog"
    title="更新 ZLM secret"
    width="min(520px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('closeDirectCredential')"
  >
    <template #header>
      <div class="dialog-title-with-tip">
        <span class="el-dialog__title"
          >更新 ZLM secret{{
            directCredentialDraft ? ` · ${directCredentialDraft.instance.name}` : ''
          }}</span
        >
        <HelpTip content="排空并确认资源归零后才能更新密钥。" label="密钥更新条件" />
      </div>
    </template>
    <form v-if="directCredentialDraft" class="budget-form" @submit.prevent="submitDirectCredential">
      <label class="field-full"
        >新 secret<input
          v-model="directCredentialDraft.secret"
          type="password"
          autocomplete="new-password"
          required
      /></label>
      <ElButton native-type="submit" type="primary" :loading="busy">更新密钥</ElButton>
    </form>
  </ElDialog>

  <ElDialog
    :model-value="!!directRemoving"
    class="management-dialog"
    title="移除 ZLM 实例"
    width="min(480px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('closeDirectRemoving')"
  >
    <div v-if="directRemoving" class="remove-confirm">
      <p class="maintenance-body">
        确认移除 <strong>{{ directRemoving.name }}</strong
        >？仅排空且无资源归属时允许移除。
      </p>
      <div class="node-actions">
        <ElButton type="danger" :loading="busy" @click="emit('confirmRemoveDirect')"
          >确认移除</ElButton
        >
      </div>
    </div>
  </ElDialog>
</template>
