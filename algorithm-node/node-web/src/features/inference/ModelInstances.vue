<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElAlert, ElButton, ElDialog, ElInputNumber, ElMessage, ElSwitch,
  ElTable, ElTableColumn, ElTag,
} from 'element-plus'
import { Setting } from '@element-plus/icons-vue'
import { sessionState } from '../../session/state'
import { errorText } from '../../api/client'
import { fmtDateTime } from '../resources/format'
import { fmtMetric, type Instance, type Policy, queueNotice, useInference } from './monitor'

const props = defineProps<{ monitor: ReturnType<typeof useInference> }>()
const { policy, snapshot, warning, applied, saving, sync } = props.monitor
const route = useRoute()
const router = useRouter()
const draft = ref<Policy | null>(null)
const dialogOpen = ref(false)
const saveError = ref('')
const models = computed(() => (snapshot.value?.instances ?? []).map((item) => ({
  ...item,
  notice: queueNotice(item.runs, warning.value ? null : snapshot.value?.sampledAt),
})))
const codes = computed(() => [...new Set([
  ...(snapshot.value?.installedModels ?? []),
  ...Object.keys(draft.value?.overrides ?? {}),
])])
const affected = computed(() => (snapshot.value?.instances ?? []).filter((item) =>
  draft.value && item.occupied > (draft.value.overrides[item.modelCode] ?? draft.value.defaultLimit),
))
const valid = computed(() => draft.value && [draft.value.defaultLimit, ...Object.values(draft.value.overrides)]
  .every((n) => Number.isInteger(n) && n >= 1 && n <= 256))

function edit() {
  if (!policy.value) return
  draft.value = { ...policy.value, overrides: { ...policy.value.overrides } }
  saveError.value = ''
  dialogOpen.value = true
}
function toggle(code: string, enabled: boolean) {
  if (!draft.value) return
  if (enabled) draft.value.overrides[code] = draft.value.defaultLimit
  else delete draft.value.overrides[code]
}
async function save() {
  if (!draft.value || !valid.value) return
  saveError.value = ''
  try {
    const data = await sync(draft.value)
    if (!data) return
    dialogOpen.value = false
    if (data.applied) ElMessage.success('推理配置已生效')
    else ElMessage.warning('已保存，等待检测服务确认')
  } catch (err) {
    saveError.value = errorText(err, '未能保存推理配置，请核对设置。', 'write')
  }
}
function rowClass({ row }: { row: Instance }) {
  return row.modelCode === route.query.model ? 'current-row' : ''
}
</script>

<template>
  <section class="sf-card model-panel" aria-label="模型实例">
    <div class="sf-section-head">
      <div class="sf-toolbar-group">
        <h2 class="sf-section-title">模型实例</h2>
        <span class="sf-section-sub" v-if="snapshot">
          默认上限 {{ snapshot.policy.defaultLimit }} 路 · {{ fmtDateTime(snapshot.sampledAt) }}
        </span>
        <ElTag v-if="policy && !applied" type="warning" size="small">新设置待确认</ElTag>
      </div>
      <ElButton v-if="sessionState.user?.isSuperuser" size="small" :icon="Setting"
        :disabled="!policy || !snapshot" @click="edit">推理配置</ElButton>
    </div>
    <ElAlert v-if="warning" type="warning" :closable="false" show-icon
      :title="warning + (snapshot ? ' 正在显示上次采集的结果。' : '')" />
    <ElTable v-if="snapshot && models.length" :data="models" row-key="modelCode" :row-class-name="rowClass">
      <ElTableColumn label="模型" min-width="154">
        <template #default="{ row }">
          <strong>{{ row.modelCode }}</strong>
          <details>
            <summary>运行详情</summary>
            <small>{{ row.provider?.replace('ExecutionProvider', '') ?? '等待预热' }} · {{ row.sha256.slice(0,10) }}</small>
            <small>排队 P95 {{ fmtMetric(row.queueP95Ms) }} ms</small>
            <small>推理 P95 {{ fmtMetric(row.inferenceP95Ms) }} ms</small>
            <small v-if="row.loadCount != null">加载 {{ row.loadCount }} 次</small>
            <small>已生效版本 v{{ snapshot.policy.version }}</small>
          </details>
        </template>
      </ElTableColumn>
      <ElTableColumn label="占用 / 上限" min-width="144">
        <template #default="{ row }">
          <div class="capacity" :class="{ full: row.occupied >= row.limit }">
            <b>{{ row.occupied }} / {{ row.limit }}</b>
            <span v-if="row.occupied > row.limit">超出 {{ row.occupied - row.limit }}</span>
            <span v-else-if="!warning && snapshot?.availableSlots != null">名额余 {{ Math.min(row.availableSlots, snapshot.availableSlots) }}</span>
            <span v-else>名额待核</span>
            <div class="meter"><i :style="{ width: Math.min(100, row.occupied / row.limit * 100) + '%' }" /></div>
          </div>
          <small v-if="row.notice" class="pressure">{{ row.notice.summary }}。{{ row.notice.advice }}</small>
        </template>
      </ElTableColumn>
      <ElTableColumn label="等待 / 执行" min-width="99">
        <template #default="{ row }">{{ row.waiting ?? '—' }} / {{ row.inFlight ?? '—' }}</template>
      </ElTableColumn>
      <ElTableColumn label="吞吐 FPS" min-width="92">
        <template #default="{ row }">{{ fmtMetric(row.throughputFps) }}</template>
      </ElTableColumn>
      <ElTableColumn label="调用 / 失败" min-width="102">
        <template #default="{ row }">
          {{ row.calls ?? '—' }} / {{ row.failures ?? '—' }}
        </template>
      </ElTableColumn>
      <ElTableColumn label="关联任务" width="100" fixed="right">
        <template #default="{ row }">
          <ElButton link type="primary" @click="router.push({ name: 'tasks', query: { model: row.modelCode } })">
            查看 {{ row.runs.length }} 路
          </ElButton>
        </template>
      </ElTableColumn>
    </ElTable>
    <div v-else-if="!warning" class="sf-section-sub">{{ snapshot ? '当前没有使用中的模型' : '正在读取实例…' }}</div>
    <ElDialog v-model="dialogOpen" title="推理配置" width="min(560px, 95vw)" append-to-body destroy-on-close>
      <div v-if="draft" class="settings">
        <div class="entry">
          <div><strong>每个模型的默认任务上限</strong>
            <small>已保存 {{ policy?.defaultLimit }} 路 (v{{ policy?.version }}) · 生效 {{ snapshot?.policy.defaultLimit ?? '—' }} 路 (v{{ snapshot?.policy.version }})</small>
          </div>
          <ElInputNumber v-model="draft.defaultLimit" :min="1" :max="256" :step="1" step-strictly aria-label="默认任务上限" />
        </div>
        <p>每个任务在同一模型占一个名额。调整上限不改变抽帧频率，节点总上限为 {{ snapshot?.maxTasks ?? '—' }} 路。</p>
        <div class="entry" v-for="code in codes" :key="code">
          <div><strong>{{ code }}</strong>
            <small>已保存 {{ policy?.overrides[code] ?? policy?.defaultLimit ?? '—' }} 路 · 生效 {{ snapshot?.policy.overrides[code] ?? snapshot?.policy.defaultLimit ?? '—' }} 路 ·
              {{ draft.overrides[code] == null ? '跟随默认' : '单独设置' }}</small>
          </div>
          <ElSwitch :model-value="Object.hasOwn(draft.overrides, code)" :aria-label="code + ' 单独设置'"
            @change="(v) => toggle(code, Boolean(v))" />
          <ElInputNumber v-if="Object.hasOwn(draft.overrides, code)" v-model="draft.overrides[code]"
            :min="1" :max="256" step-strictly :aria-label="code + ' 任务上限'" />
        </div>
        <ElAlert v-for="m in affected" :key="m.modelCode" type="warning" :closable="false"
          :title="m.modelCode + ' 已占 ' + m.occupied + ' 路。现有任务继续运行，低于新上限后才能接新任务。'" />
        <ElAlert v-if="saveError" type="error" :title="saveError" :closable="false" />
      </div>
      <template #footer>
        <ElButton @click="dialogOpen = false">取消</ElButton>
        <ElButton type="primary" :loading="saving" :disabled="!valid" @click="save">保存并应用</ElButton>
      </template>
    </ElDialog>
  </section>
</template>

<style scoped>
summary {cursor:pointer;color:var(--sf-primary);font-size:12px}
details {overflow-wrap:anywhere}
.model-panel { padding: 16px 18px; font-variant-numeric: tabular-nums; }
.model-panel .sf-section-head { margin-bottom: 8px; }
small { display: block; color: var(--sf-text-secondary); font-size: 12px; line-height: 20px; }
.capacity { display: grid; grid-template-columns: 1fr auto; gap: 3px; max-width: 165px; color: var(--el-color-primary); }
.capacity.full { color: var(--el-color-warning-dark-2); }
.pressure { color: var(--el-color-warning-dark-2); margin-top: 6px; }
.capacity span { font-size: 12px; }
.meter { grid-column: 1/-1; background: var(--sf-surface-muted); border-radius: 3px; overflow: hidden; }
.meter i { display: block; height: 4px; background: currentColor; }
.entry { display: flex; align-items: center; gap: 14px; padding: 14px 0; border-top: 1px solid var(--sf-border); }
.entry:first-child { border-top: none; }
.entry > div:first-child { flex: 1; overflow-wrap: anywhere; }
.entry :deep(.el-input-number) { width: 132px; }
.settings p { margin-top: 0; line-height: 1.6; color: var(--sf-text-secondary); }
</style>
