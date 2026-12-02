<script setup lang="ts">
import { ElDialog } from 'element-plus'

defineOptions({ inheritAttrs: false })
defineProps<{ embedded?: boolean }>()
</script>
<template>
  <section v-if="embedded" class="camera-inline-panel">
    <div class="camera-inline-body"><slot /></div>
    <div v-if="$slots.footer || $slots['footer-left']" class="camera-inline-actions">
      <div v-if="$slots['footer-left']" class="camera-inline-actions__left">
        <slot name="footer-left" />
      </div>
      <div class="camera-inline-actions__right"><slot name="footer" /></div>
    </div>
  </section>
  <ElDialog v-else v-bind="$attrs" class="management-dialog" align-center>
    <slot />
    <template v-if="$slots.footer || $slots['footer-left']" #footer>
      <div class="camera-dialog-footer-row">
        <div v-if="$slots['footer-left']" class="camera-inline-actions__left">
          <slot name="footer-left" />
        </div>
        <div class="camera-inline-actions__right"><slot name="footer" /></div>
      </div>
    </template>
  </ElDialog>
</template>
<style scoped>
.camera-inline-panel {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
.camera-inline-body {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
}
.camera-inline-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-shrink: 0;
  flex-wrap: wrap;
  padding-top: 12px;
  margin-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}
.camera-dialog-footer-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  width: 100%;
}
.camera-inline-actions__left {
  display: flex;
  align-items: center;
  gap: 8px;
}
.camera-inline-actions__right {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
  margin-left: auto;
}
.camera-inline-actions :deep(.el-button + .el-button),
.camera-dialog-footer-row :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
