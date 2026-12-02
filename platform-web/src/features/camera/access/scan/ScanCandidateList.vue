<script setup lang="ts">
/** 网段扫描可达主机候选列表：负责端口切换、键盘焦点回位及进入单机识别流程。 */
import { ref, watch } from 'vue'
import { ElButton, ElOption, ElSelect, ElTag } from 'element-plus'
import type { ScanHost } from '../api/types'

export type ScanCandidateRow = ScanHost & { port: number }

const props = defineProps<{
  rows: ScanCandidateRow[]
  selectedCandidateId?: string
}>()

const emit = defineEmits<{
  select: [row: ScanCandidateRow]
}>()

const candidateList = ref<globalThis.HTMLElement>()

function focusCandidate() {
  if (!props.selectedCandidateId) return
  const buttons =
    candidateList.value?.querySelectorAll?.<globalThis.HTMLButtonElement>('button[data-candidate]')
  Array.from(buttons ?? [])
    .find((button) => button.dataset.candidate === props.selectedCandidateId)
    ?.focus({ preventScroll: true })
}

watch(
  candidateList,
  (list) => {
    if (list) focusCandidate()
  },
  { flush: 'post' },
)
</script>

<template>
  <section v-if="rows.length" ref="candidateList" aria-label="搜索候选" class="candidate-list">
    <div class="candidate-head" aria-hidden="true">
      <span>IP 地址</span><span>管理端口</span><span>识别状态</span><span>操作</span>
    </div>
    <ul>
      <li
        v-for="row in rows"
        :key="row.candidateId"
        :class="{ current: row.candidateId === selectedCandidateId }"
      >
        <strong class="candidate-host">{{ row.host }}</strong>
        <label class="candidate-port"
          ><span>管理端口</span
          ><span v-if="row.openPorts.length === 1" class="single-port">{{ row.port }}</span>
          <ElSelect v-else v-model="row.port" size="small" :aria-label="row.host + ' 管理端口'"
            ><ElOption
              v-for="port in row.openPorts"
              :key="port"
              :value="port"
              :label="String(port)" /></ElSelect
        ></label>
        <span class="candidate-state"
          ><ElTag type="warning" size="small" effect="plain">待识别设备</ElTag></span
        >
        <ElButton link type="primary" :data-candidate="row.candidateId" @click="emit('select', row)"
          >读取设备信息</ElButton
        >
      </li>
    </ul>
  </section>
</template>

<style scoped>
.candidate-list {
  margin-top: 16px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  overflow: clip;
}
.candidate-list ul {
  list-style: none;
  padding: 0;
  margin: 0;
}
.candidate-head,
.candidate-list li {
  display: grid;
  align-items: center;
  grid-template-columns: minmax(120px, 1.3fr) minmax(90px, 0.8fr) minmax(120px, 1fr) minmax(
      110px,
      0.8fr
    );
  gap: 12px;
  padding: 10px 16px;
}
.candidate-head {
  position: sticky;
  z-index: 1;
  top: 0;
  background: var(--sf-surface-subtle);
  border-bottom: 1px solid var(--sf-border);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
  font-weight: 600;
}
.candidate-list li + li {
  border-top: 1px solid var(--sf-border-light);
}
.candidate-list li:hover {
  background: var(--sf-surface-subtle);
}
.candidate-list li.current {
  background: var(--sf-primary-soft);
}
.candidate-host,
.single-port {
  font-family: var(--sf-font-mono);
  font-variant-numeric: tabular-nums;
}
.single-port {
  display: inline-block;
  padding: 2px 8px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-muted);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
}
.candidate-list li .el-button {
  justify-self: start;
}
.candidate-state {
  display: inline-flex;
  align-items: center;
}
.candidate-port > span:first-child {
  display: none;
}
@media (max-width: 700px) {
  .candidate-head {
    display: none;
  }
  .candidate-list li {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 8px;
  }
  .candidate-list li .el-button {
    justify-self: end;
  }
  .candidate-port {
    display: flex;
    align-items: center;
    gap: 5px;
  }
  .candidate-port > span:first-child {
    display: inline;
    font-size: var(--sf-fs-sub);
  }
  .candidate-port .el-select {
    width: 82px;
  }
}
</style>
