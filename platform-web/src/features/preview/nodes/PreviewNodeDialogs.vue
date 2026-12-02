<!-- Orchestrator assembling preview node and ZLM modal dialogs. -->
<script setup lang="ts">
import type {
  DirectZlmInput,
  DirectZlmInstance,
  PreviewMaintenance,
  PreviewNodeConnectionInput,
  PreviewNodeStatus,
} from './api/api'
import DirectZlmCreateDialog from './dialogs/DirectZlmCreateDialog.vue'
import DirectZlmManageDialogs, {
  type DirectCredentialDraft,
  type DirectEditingDraft,
} from './dialogs/DirectZlmManageDialogs.vue'
import NodeBudgetAndDiagnosticDialogs from './dialogs/NodeBudgetAndDiagnosticDialogs.vue'
import NodeConnectionDialog from './dialogs/NodeConnectionDialog.vue'
import NodeMaintenanceDialog from './dialogs/NodeMaintenanceDialog.vue'

export type { DirectCredentialDraft, DirectEditingDraft }

defineProps<{
  busy: boolean
  error: unknown
  directForm: DirectZlmInput | null
  directEditing: DirectEditingDraft | null
  directCredential: DirectCredentialDraft | null
  directRemoving: DirectZlmInstance | null
  connection: PreviewNodeConnectionInput | null
  maintaining: PreviewNodeStatus | null
  maintenance: PreviewMaintenance | null
  diagnostic: PreviewNodeStatus | null
  editing: PreviewNodeStatus | null
}>()

const emit = defineEmits<{
  closeDirectForm: []
  saveDirectForm: [draft: DirectZlmInput]
  closeDirectEditing: []
  saveDirectEditing: [draft: DirectEditingDraft]
  closeDirectCredential: []
  saveDirectCredential: [draft: DirectCredentialDraft]
  closeDirectRemoving: []
  confirmRemoveDirect: []
  closeConnection: []
  saveConnection: [draft: PreviewNodeConnectionInput]
  closeMaintaining: []
  syncMaintaining: []
  maintain: [action?: 'PREPARE' | 'RELEASE']
  closeDiagnostic: []
  closeEditing: []
  saveEditing: [draft: PreviewNodeStatus]
}>()
</script>

<template>
  <DirectZlmCreateDialog
    :busy="busy"
    :direct-form="directForm"
    @close="emit('closeDirectForm')"
    @save="emit('saveDirectForm', $event)"
  />
  <DirectZlmManageDialogs
    :busy="busy"
    :direct-editing="directEditing"
    :direct-credential="directCredential"
    :direct-removing="directRemoving"
    @close-direct-editing="emit('closeDirectEditing')"
    @save-direct-editing="emit('saveDirectEditing', $event)"
    @close-direct-credential="emit('closeDirectCredential')"
    @save-direct-credential="emit('saveDirectCredential', $event)"
    @close-direct-removing="emit('closeDirectRemoving')"
    @confirm-remove-direct="emit('confirmRemoveDirect')"
  />
  <NodeConnectionDialog
    :busy="busy"
    :connection="connection"
    @close="emit('closeConnection')"
    @save="emit('saveConnection', $event)"
  />
  <NodeMaintenanceDialog
    :busy="busy"
    :error="error"
    :maintaining="maintaining"
    :maintenance="maintenance"
    @close="emit('closeMaintaining')"
    @sync-maintaining="emit('syncMaintaining')"
    @maintain="emit('maintain', $event)"
  />
  <NodeBudgetAndDiagnosticDialogs
    :busy="busy"
    :diagnostic="diagnostic"
    :editing="editing"
    @close-diagnostic="emit('closeDiagnostic')"
    @close-editing="emit('closeEditing')"
    @save-editing="emit('saveEditing', $event)"
  />
</template>
