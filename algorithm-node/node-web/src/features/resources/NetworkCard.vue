<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElCheckbox, ElTag } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import { copyValue, fmtKbps, fmtReading } from './format'
import type { NetworkInterfaceItem, NetworkSummary } from './types'

const props = defineProps<{
  summary?: NetworkSummary | null
  interfaces: NetworkInterfaceItem[]
}>()

const showExtra = ref(false)

const visibleInterfaces = computed(() =>
  showExtra.value ? props.interfaces : props.interfaces.filter((n) => n.isUp && !n.isVirtual),
)
</script>

<template>
  <section class="sf-card">
    <div class="sf-section-head">
      <h2 class="sf-section-title">网络与带宽</h2>
      <ElCheckbox v-model="showExtra" size="small">显示虚拟与未连接</ElCheckbox>
    </div>

    <div v-if="summary" class="net-summary">
      <span class="net-chip">
        入站 <strong>{{ summary.rxMbps != null ? `${summary.rxMbps} Mbps` : '—' }}</strong>
      </span>
      <span class="net-chip">
        出站 <strong>{{ summary.txMbps != null ? `${summary.txMbps} Mbps` : '—' }}</strong>
      </span>
      <span class="net-chip" :class="{ 'is-warn': summary.dropDelta || summary.errDelta }">
        丢包/错包 <strong>{{ fmtReading(summary.dropDelta) }} / {{ fmtReading(summary.errDelta) }}</strong>
      </span>
      <span v-if="summary.sockets" class="net-chip">
        TCP 活跃 <strong>{{ summary.sockets.established }}</strong> · TW
        <strong>{{ summary.sockets.timeWait }}</strong> · UDP
        <strong>{{ summary.sockets.udp }}</strong>
      </span>
    </div>

    <div v-if="visibleInterfaces.length" class="nic-list">
      <div v-for="nic in visibleInterfaces" :key="nic.name" class="nic-item">
        <div class="nic-top">
          <div class="nic-name">
            <span class="sf-dot" :class="nic.isUp ? 'is-ok' : ''" />
            <strong>{{ nic.name }}</strong>
            <ElTag v-if="nic.isVirtual" size="small" effect="plain" type="info">虚拟</ElTag>
            <ElTag v-if="nic.speed" size="small" effect="plain">{{ nic.speed }}</ElTag>
            <ElTag v-if="nic.mtu" size="small" effect="plain" type="info">MTU {{ nic.mtu }}</ElTag>
          </div>
          <span class="nic-rates sf-mono">
            <template v-if="nic.rxMbps != null">
              ↓ {{ nic.rxMbps }} Mbps · ↑ {{ nic.txMbps }} Mbps
            </template>
            <template v-else>
              ↓ {{ fmtKbps(nic.rxKbps) }} · ↑ {{ fmtKbps(nic.txKbps) }}
            </template>
          </span>
        </div>

        <div class="nic-foot">
          <div class="nic-addr">
            <code class="sf-mono">{{ fmtReading(nic.addresses) }}</code>
            <ElButton
              v-if="nic.addresses && fmtReading(nic.addresses) !== '无已分配地址' && fmtReading(nic.addresses) !== '—'"
              link
              size="small"
              :icon="CopyDocument"
              title="复制 IP 地址"
              @click="copyValue(fmtReading(nic.addresses), '已复制地址')"
            />
          </div>
          <div class="nic-meta">
            <span v-if="nic.rxPps != null">↓ {{ nic.rxPps }} / ↑ {{ nic.txPps }} pps</span>
            <span v-if="nic.bytesRecvGiB != null">
              累计 {{ nic.bytesRecvGiB }} / {{ nic.bytesSentGiB }} GiB
            </span>
          </div>
        </div>
      </div>
    </div>
    <p v-else class="empty-note">暂无可见网络接口</p>
  </section>
</template>

<style scoped>
.net-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.net-chip {
  padding: 4px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  font-size: 12px;
  color: var(--sf-text-secondary);
  font-variant-numeric: tabular-nums;
}

.net-chip strong {
  color: var(--sf-text-primary);
}

.net-chip.is-warn {
  border-color: #fde68a;
  background: var(--sf-warning-soft);
}

.nic-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.nic-item {
  padding: 10px 12px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.nic-top,
.nic-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.nic-name {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}

.nic-rates {
  color: var(--sf-text-primary);
  font-weight: 600;
}

.nic-addr {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.nic-addr code {
  color: var(--sf-text-regular);
  word-break: break-all;
}

.nic-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.empty-note {
  margin: 0;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
</style>
