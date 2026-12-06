<script setup lang="ts">
import { ref } from 'vue'
import { ElButton } from 'element-plus'

defineProps<{
  cores: number[]
  activeCores?: number | null
  freqMhz?: number | null
}>()

const expanded = ref(true)

function toneClass(pct: number): string {
  if (pct >= 90) return 'is-danger'
  if (pct >= 70) return 'is-warn'
  if (pct >= 20) return 'is-work'
  return 'is-idle'
}
</script>

<template>
  <section class="sf-card">
    <div class="sf-section-head">
      <div>
        <h2 class="sf-section-title">CPU 核心负载</h2>
        <span class="sf-section-sub">
          <template v-if="cores.length">
            共 {{ cores.length }} 逻辑核心 · 活跃 {{ activeCores ?? 0 }} 核
            <template v-if="freqMhz"> · 主频 {{ Math.round(freqMhz) }} MHz</template>
          </template>
          <template v-else>暂无核心负载数据</template>
        </span>
      </div>
      <ElButton link type="primary" @click="expanded = !expanded">
        {{ expanded ? '收起' : '展开' }}
      </ElButton>
    </div>

    <div v-if="expanded">
      <div v-if="cores.length" class="core-grid">
        <div
          v-for="(pct, index) in cores"
          :key="index"
          class="core-cell"
          :class="toneClass(pct)"
          :title="`逻辑核心 #${index}：${pct}%`"
        >
          <div class="core-top">
            <span>C{{ index }}</span>
            <strong>{{ Math.round(pct) }}%</strong>
          </div>
          <div class="core-bar">
            <div class="core-fill" :class="toneClass(pct)" :style="{ width: `${pct}%` }" />
          </div>
        </div>
      </div>
      <p v-else class="empty-note">暂无逻辑核心采样数据</p>
    </div>
  </section>
</template>

<style scoped>
.core-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(84px, 1fr));
  gap: 8px;
}

.core-cell {
  padding: 7px 9px;
  border-radius: var(--sf-radius-sm);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
}

.core-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  margin-bottom: 5px;
  font-variant-numeric: tabular-nums;
}

.core-top span {
  color: var(--sf-text-secondary);
}

.core-bar {
  height: 4px;
  border-radius: 999px;
  background: var(--sf-border);
  overflow: hidden;
}

.core-fill {
  height: 100%;
  border-radius: 999px;
}

.core-fill.is-idle {
  background: var(--sf-text-muted);
}

.core-fill.is-work {
  background: var(--sf-primary);
}

.core-fill.is-warn {
  background: var(--sf-warning);
}

.core-fill.is-danger {
  background: var(--sf-danger);
}

.empty-note {
  margin: 0;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
</style>
