<script setup lang="ts">
import { ElDialog, ElButton } from 'element-plus'
import type { Difference } from './compare'
defineProps<{ rows: Difference[]; version: string }>()
const emit = defineEmits<{ cancel: []; apply: [keepLocal: boolean] }>()
</script>
<template>
  <ElDialog
    :model-value="true"
    title="比较最新版本"
    width="min(680px, 96vw)"
    append-to-body
    @close="emit('cancel')"
  >
    <p>服务器编辑版本 {{ version }}。选用本地输入后，仍需手动保存。</p>
    <dl v-if="rows.length" class="compare">
      <template v-for="row in rows" :key="row.label"
        ><dt>{{ row.label }}</dt>
        <dd><span>本地</span>{{ row.local }}</dd>
        <dd><span>服务器</span>{{ row.remote }}</dd></template
      >
    </dl>
    <p v-else>两边的编辑内容相同。</p>
    <template #footer
      ><div class="actions">
        <ElButton @click="emit('cancel')">取消</ElButton
        ><ElButton @click="emit('apply', false)">使用服务器内容</ElButton
        ><ElButton type="primary" @click="emit('apply', true)">保留本地输入</ElButton>
      </div></template
    ></ElDialog
  >
</template>
<style scoped>
.compare {
  max-height: 44vh;
  overflow: auto;
}
.compare dt {
  font-weight: 600;
  margin-top: 12px;
}
.compare dd {
  margin: 4px 0;
  display: flex;
  gap: 10px;
  overflow-wrap: anywhere;
}
.compare span {
  min-width: 45px;
  color: var(--el-text-color-secondary);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}
.actions :deep(.el-button) {
  margin: 0;
}
</style>
