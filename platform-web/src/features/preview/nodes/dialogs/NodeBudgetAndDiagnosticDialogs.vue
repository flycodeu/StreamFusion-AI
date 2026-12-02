<!-- Modal dialogs for inspecting node JSON diagnostics and editing node budgets/priority. -->
<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import HelpTip from '../../../../components/ui/HelpTip.vue'
import type { PreviewNodeStatus } from '../api/api'
import { nodeBudgetFields as fields } from '../nodePresentation'

const props = defineProps<{
  busy: boolean
  diagnostic: PreviewNodeStatus | null
  editing: PreviewNodeStatus | null
}>()

const emit = defineEmits<{
  closeDiagnostic: []
  closeEditing: []
  saveEditing: [draft: PreviewNodeStatus]
}>()

const editingDraft = ref<PreviewNodeStatus | null>(null)

watch(
  () => props.editing,
  (value) => {
    editingDraft.value = value ? { ...value, budget: { ...value.budget } } : null
  },
  { immediate: true },
)

function submitEditing() {
  if (!editingDraft.value) return
  emit('saveEditing', { ...editingDraft.value, budget: { ...editingDraft.value.budget } })
}
</script>

<template>
  <ElDialog
    :model-value="!!diagnostic"
    class="management-dialog"
    title="预览节点诊断"
    width="min(740px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('closeDiagnostic')"
  >
    <pre class="node-json">{{ JSON.stringify(diagnostic, null, 2) }}</pre>
  </ElDialog>

  <ElDialog
    :model-value="!!editingDraft"
    class="management-dialog"
    title="节点预算与优先级"
    width="min(620px, calc(100vw - 32px))"
    align-center
    append-to-body
    destroy-on-close
    @close="emit('closeEditing')"
  >
    <template #header>
      <div class="dialog-title-with-tip">
        <span class="el-dialog__title">节点预算与优先级</span>
        <HelpTip
          content="降低预算只影响新申请。修改每路码率上界须先排空；远程预算不得超过节点已应用配置。"
          label="预算调整说明"
        />
      </div>
    </template>
    <form v-if="editingDraft" class="budget-form" @submit.prevent="submitEditing">
      <label class="field-full"
        >优先级<input
          v-model.number="editingDraft.priority"
          type="number"
          min="0"
          max="10000"
          required
      /></label>
      <label v-for="field in fields" :key="field.key"
        >{{ field.label
        }}<input
          v-model.number="editingDraft.budget[field.key]"
          type="number"
          :min="field.min"
          :max="field.max"
          required
      /></label>
      <ElButton native-type="submit" type="primary" :loading="busy">保存</ElButton>
    </form>
  </ElDialog>
</template>
