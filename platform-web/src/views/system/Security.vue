<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { ElButton, ElMessage, ElRadioButton, ElRadioGroup, ElSwitch } from 'element-plus'
import RequestError from '../../components/feedback/RequestError.vue'
import { loadPolicy, savePolicy, type WatermarkPolicy } from '../../features/watermark/api'
import { formatWatermarkTimestamp, watermarkTileAsset } from '../../features/watermark/tile'
import { notifyWatermarkChanged } from '../../session/monitor'

defineOptions({ name: 'SystemSecuritySettings' })

const policy = ref<WatermarkPolicy>()
const busy = ref(false)
const saved = ref('')
const error = shallowRef<unknown>()

const changed = computed(() => !!policy.value && JSON.stringify(policy.value) !== saved.value)

const sampleStyle = computed(() => {
  if (!policy.value?.visible || typeof document === 'undefined') return undefined
  const addr = policy.value.fullIp ? '192.0.2.24' : '192.0.2.xxx'
  const { canvas, width, height } = watermarkTileAsset(
    `operator01 · ${addr}`,
    formatWatermarkTimestamp(),
  )
  return {
    backgroundImage: `url("${canvas.toDataURL()}")`,
    backgroundSize: `${width}px ${height}px`,
  }
})

async function editPolicy(save = false) {
  if (busy.value) return
  busy.value = true
  error.value = null
  try {
    const value = save && policy.value ? await savePolicy(policy.value) : await loadPolicy()
    policy.value = value
    saved.value = JSON.stringify(value)
    if (save) {
      notifyWatermarkChanged()
      ElMessage.success('水印设置已保存')
    }
  } catch (cause) {
    error.value = cause
  } finally {
    busy.value = false
  }
}

onMounted(() => void editPolicy())
</script>

<template>
  <div class="content-page">
    <div class="security-wrap">
      <section class="sf-card security-card">
        <header class="security-head">
          <h2 class="security-title">淡水印设置</h2>
        </header>

        <RequestError :error="error" />

        <form v-if="policy" class="security-form" @submit.prevent="editPolicy(true)">
          <div class="setting-row">
            <div class="setting-row__info">
              <label id="visible-label" class="setting-row__title">显示淡水印</label>
              <p class="setting-row__desc">在页面与预览截图上显示账号、IP 与时间。</p>
            </div>
            <ElSwitch v-model="policy.visible" aria-labelledby="visible-label" :disabled="busy" />
          </div>

          <div v-if="policy.visible" class="setting-row">
            <div class="setting-row__info">
              <label id="address-label" class="setting-row__title">IP 显示方式</label>
            </div>
            <ElRadioGroup v-model="policy.fullIp" aria-labelledby="address-label" :disabled="busy">
              <ElRadioButton :value="false">脱敏 IP</ElRadioButton>
              <ElRadioButton :value="true">完整 IP</ElRadioButton>
            </ElRadioGroup>
          </div>

          <div v-if="policy.visible" class="preview-box" aria-label="水印效果示例">
            <div class="preview-pane preview-pane--light" :style="sampleStyle">
              <span class="preview-badge">浅色管理页面示例</span>
            </div>
            <div class="preview-pane preview-pane--dark" :style="sampleStyle">
              <span class="preview-badge">深色视频画面示例</span>
            </div>
          </div>

          <div class="form-actions">
            <ElButton
              type="primary"
              native-type="submit"
              :loading="busy"
              :disabled="!changed || busy"
            >
              保存设置
            </ElButton>
            <ElButton v-if="error" :disabled="busy" @click="editPolicy()">重新加载</ElButton>
          </div>
        </form>

        <div v-else class="loading-fallback">
          <ElButton :loading="busy" @click="editPolicy()">重新加载设置</ElButton>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.security-wrap {
  max-width: 820px;
}

.security-card {
  padding: 20px 24px;
}

.security-head {
  padding-bottom: 14px;
  border-bottom: 1px solid var(--sf-border-light);
}

.security-title {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.security-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
  margin-top: 16px;
}

.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 14px 16px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.setting-row__info {
  min-width: 0;
}

.setting-row__title {
  display: block;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.setting-row__desc {
  margin: 4px 0 0;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  line-height: 1.5;
}

.preview-box {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.preview-pane {
  height: 132px;
  padding: 10px 12px;
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background-repeat: repeat;
}

.preview-pane--light {
  background-color: var(--sf-surface);
}

.preview-pane--dark {
  background-color: #0f172a;
  border-color: #1e293b;
}

.preview-badge {
  display: inline-block;
  padding: 2px 8px;
  border-radius: var(--sf-radius-pill);
  font-size: 11px;
  font-weight: 500;
}

.preview-pane--light .preview-badge {
  background: var(--sf-surface-muted);
  color: var(--sf-text-secondary);
}

.preview-pane--dark .preview-badge {
  background: rgba(255, 255, 255, 0.12);
  color: #cbd5e1;
}

.form-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  padding-top: 4px;
}

.loading-fallback {
  margin-top: 16px;
}

@media (max-width: 640px) {
  .security-card {
    padding: 16px;
  }

  .setting-row {
    flex-wrap: wrap;
  }

  .preview-box {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
