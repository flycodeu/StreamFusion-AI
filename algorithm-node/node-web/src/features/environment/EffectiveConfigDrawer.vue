<script setup lang="ts">
import { ElDrawer, ElTable, ElTableColumn, ElTag } from 'element-plus'

export interface EffectiveConfigItem {
  key: string
  value: string
  group: string
}

defineProps<{
  visible: boolean
  items: EffectiveConfigItem[]
}>()

const emit = defineEmits<{ close: [] }>()
</script>

<template>
  <ElDrawer
    :model-value="visible"
    title="当前生效配置（敏感字段已脱敏）"
    size="min(700px, 94vw)"
    destroy-on-close
    @close="emit('close')"
  >
    <ElTable :data="items" border size="small" style="width: 100%">
      <ElTableColumn prop="group" label="分组" width="118">
        <template #default="{ row }">
          <ElTag size="small" effect="plain">{{ (row as EffectiveConfigItem).group }}</ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="配置项" min-width="210">
        <template #default="{ row }">
          <span class="sf-mono">{{ (row as EffectiveConfigItem).key }}</span>
        </template>
      </ElTableColumn>
      <ElTableColumn label="当前值" min-width="190" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="sf-mono">{{ (row as EffectiveConfigItem).value }}</span>
        </template>
      </ElTableColumn>
    </ElTable>
  </ElDrawer>
</template>
