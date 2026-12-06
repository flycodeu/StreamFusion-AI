<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElAlert, ElButton, ElDialog, ElMessage } from 'element-plus'
import type { NodeProvision } from './api'

const props = defineProps<{ provision: NodeProvision }>()
const emit = defineEmits<{ close: [] }>()

const copiedToken = ref(false)
const copiedEnv = ref(false)

const platformApiUrl = computed(() => {
  const host = globalThis.location?.hostname
  if (!host) return 'http://127.0.0.1:8070'
  const formatted = host.includes(':') && !host.startsWith('[') ? `[${host}]` : host
  return `http://${formatted}:8070`
})

const envSnippet = computed(() =>
  [
    `SF_AGENT_PLATFORM_URL=${platformApiUrl.value}`,
    `SF_AGENT_NODE_ID=${props.provision.node.nodeId}`,
    `SF_AGENT_NODE_NAME=${props.provision.node.name}`,
    `SF_AGENT_PLATFORM_TOKEN=${props.provision.accessToken}`,
    `SF_AGENT_SCENARIOS={"helmet_missing":"standard-1"}`,
  ].join('\n'),
)

async function copyText(text: string, target: 'token' | 'env'): Promise<void> {
  let copied = false
  if (globalThis.navigator?.clipboard?.writeText) {
    try {
      await globalThis.navigator.clipboard.writeText(text)
      copied = true
    } catch {
      copied = false
    }
  }
  if (
    !copied &&
    typeof globalThis.document !== 'undefined' &&
    typeof globalThis.document.execCommand === 'function'
  ) {
    const area = globalThis.document.createElement('textarea')
    area.value = text
    area.setAttribute('readonly', '')
    area.style.position = 'fixed'
    area.style.opacity = '0'
    globalThis.document.body.appendChild(area)
    try {
      area.select()
      copied = globalThis.document.execCommand('copy')
    } catch {
      copied = false
    } finally {
      area.remove()
    }
  }
  if (copied) {
    if (target === 'token') copiedToken.value = true
    else copiedEnv.value = true
    ElMessage.success('已复制到剪贴板')
  } else {
    ElMessage.warning('当前环境不支持自动复制，请手动选择复制')
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    title="节点接入凭据"
    width="620px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="false"
    @close="emit('close')"
  >
    <ElAlert
      type="warning"
      title="请妥善保存该接入凭据"
      description="出于安全考虑，平台仅保存凭据摘要，关闭窗口后将无法再次查看完整明文；如遗失请重置凭据。"
      show-icon
      :closable="false"
      class="token-alert"
    />

    <div class="token-section">
      <div class="token-section__head">
        <span
          >节点 ID：<strong class="sf-mono">{{ provision.node.nodeId }}</strong></span
        >
        <ElButton size="small" @click="copyText(provision.accessToken, 'token')">
          {{ copiedToken ? '已复制凭据' : '复制凭据' }}
        </ElButton>
      </div>
      <pre class="token-box">{{ provision.accessToken }}</pre>
    </div>

    <div class="token-section">
      <div class="token-section__head">
        <span
          >节点端配置片段（写入 <code>algorithm-node/node-agent/.env</code> 或
          <code>.env.local</code>）</span
        >
        <ElButton size="small" type="primary" plain @click="copyText(envSnippet, 'env')">
          {{ copiedEnv ? '已复制配置' : '复制配置' }}
        </ElButton>
      </div>
      <pre class="token-box">{{ envSnippet }}</pre>
      <p class="token-hint-note">
        默认按当前主机 8070 端口生成平台后端直连地址；如平台后端部署在其他地址或端口，请按实际修改
        <code>SF_AGENT_PLATFORM_URL</code>。
      </p>
    </div>

    <template #footer>
      <ElButton type="primary" @click="emit('close')">我已保存</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.token-alert {
  margin-bottom: 16px;
}

.token-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 16px;
}

.token-section:last-child {
  margin-bottom: 0;
}

.token-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
  color: var(--sf-text-regular);
}

.token-box {
  margin: 0;
  padding: 12px 14px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
  color: var(--sf-text-primary);
  font-family: var(--sf-font-mono);
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}

.token-hint-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--sf-text-secondary);
}
</style>
