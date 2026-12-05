<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  ElAutocomplete,
  ElButton,
  ElDrawer,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElTag,
} from 'element-plus'
import { ArrowDown, ArrowRight, CircleCheck, Lock, Plus } from '@element-plus/icons-vue'
import type { Scene } from './types'
import ExtraParameterEditor from '../ExtraParameterEditor.vue'
import ParameterFields from '../ParameterFields.vue'
import {
  emptyParameters,
  formatExtraValue,
  formatHitRule,
  numericParameters,
  resolveDefaults,
  validateExtraParameters,
  type ExtraParameter,
  type Parameters,
  type SceneContract,
} from '../parameters'
import CategorySelect from '../categories/CategorySelect.vue'
import { createScene, editScene, getScene, parameterContracts } from './api/api'
import { ApiRequestError } from '../../../lib/http/error'
import ConflictReview from './ConflictReview.vue'
import { difference, type Difference } from './compare'
import RequestError from '../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../composables/usePageScope'
import { confirmDanger } from '../../../utils/confirm'

const props = defineProps<{ scene: Scene | null }>()
const emit = defineEmits<{ close: []; saved: [Scene] }>()
const base = ref(props.scene)

function initial(scene: Scene | null) {
  return {
    name: scene?.name ?? '',
    scenarioCode: scene?.scenarioCode ?? '',
    category: scene?.category ?? '',
    defaults: scene ? resolveDefaults(scene.contract?.defaults) : emptyParameters(),
  }
}

const form = reactive(initial(base.value))
const contracts = ref<Record<string, SceneContract>>({})
const extrasExpanded = ref(Boolean(form.defaults.extras?.length))

const trimmedCode = computed(() => form.scenarioCode.trim())
const matchedContract = computed<SceneContract | null>(() =>
  trimmedCode.value ? (contracts.value[trimmedCode.value] ?? null) : null,
)
const systemDefaults = computed<Parameters>(() => resolveDefaults(matchedContract.value?.defaults))
const contractExtras = computed<ExtraParameter[]>(
  () => matchedContract.value?.defaults?.extras ?? [],
)

function editValues(change: Partial<Parameters>) {
  Object.assign(form.defaults, change)
}

function importContractExtras() {
  if (!contractExtras.value.length) return
  form.defaults.extras = contractExtras.value.map((d) => ({ ...d }))
  extrasExpanded.value = true
}

function addExtraFromHeader() {
  const next = [...(form.defaults.extras ?? [])]
  if (next.length < 32) {
    next.push({ key: '', label: '', type: 'NUMBER', defaultValue: null, min: null, max: null })
    form.defaults.extras = next
  }
  extrasExpanded.value = true
}

function suggestCodes(query: string, done: (items: { value: string }[]) => void) {
  const q = query.trim().toLowerCase()
  done(
    Object.keys(contracts.value)
      .filter((code) => code.toLowerCase().includes(q))
      .slice(0, 30)
      .map((value) => ({ value })),
  )
}

const categoryLabel = ref(base.value?.categoryName ?? '')
const remote = ref<Scene | null>(null)

function formatExtrasSummary(list: ExtraParameter[] | undefined): Map<string, string> {
  const typeText = { NUMBER: '数值', BOOLEAN: '开关', TEXT: '文本' } as const
  const map = new Map<string, string>()
  for (const item of list ?? []) {
    const parts = [
      `${item.label || item.key}（${typeText[item.type]}）`,
      `默认：${formatExtraValue(item.type, item.defaultValue)}`,
    ]
    if (item.type === 'NUMBER' && (item.min != null || item.max != null)) {
      parts.push(`范围：${item.min ?? '-∞'} ~ ${item.max ?? '+∞'}`)
    }
    map.set(item.key, parts.join(' · '))
  }
  return map
}

const differences = computed<Difference[]>(() => {
  if (!remote.value) return []
  const localEffective = resolveDefaults({
    ...systemDefaults.value,
    ...Object.fromEntries(Object.entries(form.defaults).filter(([, v]) => v != null)),
  })
  const remoteEffective = resolveDefaults(remote.value.contract?.defaults)
  const rows: Difference[] = [
    ...difference('场景名称', form.name.trim(), remote.value.name),
    ...(form.category === remote.value.category
      ? []
      : difference('分类', categoryLabel.value || form.category, remote.value.categoryName)),
    ...numericParameters.flatMap((f) =>
      difference(
        f.label,
        f.key === 'confidence'
          ? (localEffective.confidence?.toFixed(2) ?? '—')
          : String(localEffective[f.key] ?? '—'),
        f.key === 'confidence'
          ? (remoteEffective.confidence?.toFixed(2) ?? '—')
          : String(remoteEffective[f.key] ?? '—'),
      ),
    ),
    ...difference(
      '区域命中方式',
      formatHitRule(localEffective.hitRule, localEffective.overlapFraction),
      formatHitRule(remoteEffective.hitRule, remoteEffective.overlapFraction),
    ),
  ]

  const localExtras = formatExtrasSummary(form.defaults.extras)
  const remoteExtras = formatExtrasSummary(remote.value.contract?.defaults?.extras)
  const allKeys = new Set([...localExtras.keys(), ...remoteExtras.keys()])
  for (const k of allKeys) {
    rows.push(
      ...difference(
        `扩展参数 · ${k}`,
        localExtras.get(k) ?? '（已移除）',
        remoteExtras.get(k) ?? '（未定义）',
      ),
    )
  }
  return rows
})

function resolve(keepLocal: boolean) {
  if (!remote.value) return
  base.value = remote.value
  if (!keepLocal) {
    Object.assign(form, initial(remote.value))
    categoryLabel.value = remote.value.categoryName
    extrasExpanded.value = Boolean(remote.value.contract?.defaults?.extras?.length)
  }
  remote.value = null
  error.value = null
  clearFieldErrors()
}

const dirty = computed(() => JSON.stringify(form) !== JSON.stringify(initial(base.value)))
const busy = ref(false)
const error = ref<unknown>(null)
const fieldError = ref('')
const basicErrors = reactive({
  name: '',
  category: '',
  scenarioCode: '',
})
const extraErrors = ref<Record<number, string>>({})
const capture = usePageScope()

function clearFieldErrors() {
  fieldError.value = ''
  basicErrors.name = ''
  basicErrors.category = ''
  basicErrors.scenarioCode = ''
  extraErrors.value = {}
}

watch(
  () => form.name,
  () => {
    basicErrors.name = ''
  },
)
watch(
  () => form.category,
  () => {
    basicErrors.category = ''
  },
)
watch(
  () => form.scenarioCode,
  () => {
    basicErrors.scenarioCode = ''
    fieldError.value = ''
  },
)
watch(
  () => form.defaults.extras,
  () => {
    if (Object.keys(extraErrors.value).length) {
      extraErrors.value = validateExtraParameters(form.defaults.extras ?? [])
    }
  },
  { deep: true },
)

const overrideCount = computed(() => {
  let count = numericParameters.filter(
    (f) => form.defaults[f.key] != null && form.defaults[f.key] !== systemDefaults.value[f.key],
  ).length
  if (
    form.defaults.hitRule != null &&
    (form.defaults.hitRule !== systemDefaults.value.hitRule ||
      (form.defaults.hitRule === 'OVERLAP' &&
        form.defaults.overlapFraction !== systemDefaults.value.overlapFraction))
  ) {
    count += 1
  }
  return count
})

const footerSummary = computed(() => {
  const parts: string[] = []
  if (overrideCount.value > 0) parts.push(`已自定义 ${overrideCount.value} 项默认参数`)
  else parts.push('使用推荐默认参数')
  const extraCount = form.defaults.extras?.length ?? 0
  if (extraCount > 0) parts.push(`${extraCount} 项扩展参数`)
  if (dirty.value) parts.push('有未保存修改')
  return parts.join(' · ')
})

onMounted(async () => {
  const alive = capture()
  try {
    const result = await parameterContracts()
    if (alive()) contracts.value = result
  } catch (e) {
    if (alive() && !base.value) error.value = e
  }
})

async function close() {
  const alive = capture()
  if (
    !busy.value &&
    (!dirty.value || (await confirmDanger('放弃尚未保存的场景资料？', '关闭编辑', '放弃修改'))) &&
    alive()
  )
    emit('close')
}

async function reload() {
  if (!base.value || busy.value) return
  const alive = capture()
  busy.value = true
  try {
    const latest = await getScene(base.value.id)
    if (alive()) remote.value = latest
  } catch (e) {
    if (alive()) error.value = e
  } finally {
    busy.value = false
  }
}

async function save() {
  if (busy.value) return
  clearFieldErrors()

  const name = form.name.trim()
  const scenarioCode = form.scenarioCode.trim()
  if (!name || [...name].length > 64) {
    basicErrors.name = '名称须为 1 至 64 个字符。'
  }
  if (!form.category) {
    basicErrors.category = '请选择场景分类。'
  }
  if (!base.value && !/^[a-z][a-z0-9_]{0,63}$/.test(scenarioCode)) {
    basicErrors.scenarioCode = '编码须以小写字母开头，只能包含小写字母、数字或下划线，最多 64 位。'
  }

  if (form.defaults.hitRule === 'OVERLAP' && form.defaults.overlapFraction == null) {
    fieldError.value = '请填写最小重合占比。'
  }

  const extrasMap = validateExtraParameters(form.defaults.extras ?? [])
  extraErrors.value = extrasMap
  if (Object.keys(extrasMap).length > 0) {
    extrasExpanded.value = true
  }

  if (
    basicErrors.name ||
    basicErrors.category ||
    basicErrors.scenarioCode ||
    fieldError.value ||
    Object.keys(extrasMap).length > 0
  ) {
    if (!fieldError.value && Object.keys(extrasMap).length > 0) {
      fieldError.value = '请修正扩展参数中的标红项后再保存。'
    }
    return
  }

  const alive = capture()
  busy.value = true
  error.value = null
  try {
    const input = {
      name,
      scenarioCode,
      category: form.category,
      defaults:
        base.value || Object.values(form.defaults).some((v) => v != null)
          ? { ...form.defaults }
          : undefined,
    }
    const result = base.value ? await editScene(base.value, input) : await createScene(input)
    if (alive()) emit('saved', result)
  } catch (e) {
    if (!alive()) return
    if (!base.value && e instanceof ApiRequestError && e.code === 'CONFLICT') {
      basicErrors.scenarioCode = '该场景编码已存在。可编辑原场景，停用的场景也可重新启用。'
    } else {
      error.value = e
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ElDrawer
    :model-value="true"
    :title="base ? `编辑场景 · ${base.name}` : '新增场景'"
    size="min(780px, 92vw)"
    class="management-drawer scene-drawer"
    :before-close="close"
    append-to-body
  >
    <div class="scene-drawer__body">
      <ElForm label-position="top" :disabled="busy" class="scene-form" @submit.prevent="save">
        <!-- 分区 1: 基础信息 -->
        <section class="drawer-section">
          <header class="drawer-section__head">
            <div class="drawer-section__title-row">
              <span class="section-step">1</span>
              <h4>基础信息</h4>
            </div>
            <ElTag
              v-if="base"
              :type="base.enabled ? 'success' : 'info'"
              size="small"
              effect="plain"
            >
              {{ base.enabled ? '当前启用' : '当前停用' }}
            </ElTag>
          </header>

          <div class="sf-form-grid">
            <ElFormItem label="场景名称" required :error="basicErrors.name">
              <ElInput v-model="form.name" maxlength="64" placeholder="例如：未戴安全帽" />
            </ElFormItem>
            <ElFormItem label="分类" required :error="basicErrors.category">
              <CategorySelect
                v-model="form.category"
                :initial-label="categoryLabel"
                placeholder="请选择分类"
                empty-text="暂无分类，请先在分类管理中添加"
                @selected="categoryLabel = $event"
              />
            </ElFormItem>
            <ElFormItem
              label="场景编码"
              required
              :error="basicErrors.scenarioCode"
              class="sf-form-full"
            >
              <ElAutocomplete
                v-model="form.scenarioCode"
                :fetch-suggestions="suggestCodes"
                :disabled="!!base"
                placeholder="与算法端约定一致，例如 helmet_missing"
                class="code-autocomplete"
              >
                <template v-if="base" #suffix>
                  <ElIcon title="创建后编码不可修改"><Lock /></ElIcon>
                </template>
              </ElAutocomplete>

              <div v-if="!base && matchedContract" class="code-meta-row">
                <span class="contract-badge is-matched">
                  <ElIcon><CircleCheck /></ElIcon>
                  <span>已匹配算法预设参数</span>
                </span>

                <ElButton
                  v-if="
                    contractExtras.length && !(form.defaults.extras && form.defaults.extras.length)
                  "
                  link
                  type="primary"
                  size="small"
                  @click="importContractExtras"
                >
                  导入预设扩展参数（{{ contractExtras.length }} 项）
                </ElButton>
              </div>
            </ElFormItem>
          </div>
        </section>

        <!-- 分区 2: 核心布控默认参数 -->
        <section class="drawer-section">
          <header class="drawer-section__head">
            <div class="drawer-section__title-group">
              <div class="drawer-section__title-row">
                <span class="section-step">2</span>
                <h4>核心布控默认参数</h4>
              </div>
            </div>
          </header>

          <ParameterFields
            :values="form.defaults"
            :defaults="systemDefaults"
            default-label="推荐默认"
            reset-all-label="恢复推荐默认"
            @change="editValues"
          />
        </section>

        <!-- 分区 3: 高级配置 · 扩展参数 -->
        <section class="drawer-section">
          <div class="extras-accordion-head">
            <button
              type="button"
              class="extras-accordion-trigger"
              @click="extrasExpanded = !extrasExpanded"
            >
              <ElIcon class="extras-accordion-arrow">
                <ArrowDown v-if="extrasExpanded" />
                <ArrowRight v-else />
              </ElIcon>
              <span class="section-step section-step--subtle">3</span>
              <span class="extras-accordion-title">高级配置 · 算法扩展参数</span>
              <span class="sf-count-pill">
                {{
                  form.defaults.extras?.length ? `已定义 ${form.defaults.extras.length} 项` : '可选'
                }}
              </span>
            </button>
            <ElButton
              type="primary"
              plain
              size="small"
              :icon="Plus"
              :disabled="(form.defaults.extras?.length ?? 0) >= 32"
              @click="addExtraFromHeader"
            >
              添加参数
            </ElButton>
          </div>

          <div v-if="extrasExpanded" class="extras-accordion-body">
            <ExtraParameterEditor
              hide-header
              :definitions="form.defaults.extras ?? []"
              :row-errors="extraErrors"
              @definitions="form.defaults.extras = $event"
            />
          </div>
        </section>
      </ElForm>

      <p v-if="fieldError" class="form-field-error" role="alert">{{ fieldError }}</p>
      <RequestError :error="error" />
    </div>

    <ConflictReview
      v-if="remote"
      :rows="differences"
      :version="remote.version"
      @cancel="remote = null"
      @apply="resolve"
    />

    <template #footer>
      <div class="scene-drawer__footer">
        <span class="scene-drawer__summary">{{ footerSummary }}</span>
        <div class="scene-drawer__actions">
          <ElButton
            v-if="error instanceof ApiRequestError && error.code === 'VERSION_CONFLICT' && base"
            @click="reload"
          >
            比较最新基础资料
          </ElButton>
          <ElButton :disabled="busy" @click="close">取消</ElButton>
          <ElButton type="primary" :loading="busy" @click="save">保存</ElButton>
        </div>
      </div>
    </template>
  </ElDrawer>
</template>

<style scoped>
.scene-drawer__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.scene-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drawer-section {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px 18px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.drawer-section__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.drawer-section__title-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.drawer-section__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.drawer-section__head h4 {
  margin: 0;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.section-step {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: var(--sf-primary);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  flex-shrink: 0;
}

.section-step--subtle {
  background: var(--sf-surface-muted);
  color: var(--sf-text-regular);
  border: 1px solid var(--sf-border);
}

.scene-form :deep(.el-form-item) {
  margin-bottom: 14px;
}

.scene-form :deep(.el-form-item:last-child) {
  margin-bottom: 0;
}

.scene-form :deep(.el-form-item__label) {
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  line-height: 1.4;
  margin-bottom: 6px;
}

.code-autocomplete {
  width: 100%;
}

.code-autocomplete :deep(.el-input__inner) {
  font-family: var(--sf-font-mono);
}

.code-meta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
}

.contract-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: var(--sf-fs-caption);
  font-weight: 500;
}

.contract-badge.is-matched {
  color: var(--sf-success);
}

.extras-accordion-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.extras-accordion-trigger {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding: 2px 0;
  border: 0;
  background: transparent;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-body);
  font-weight: 600;
  cursor: pointer;
}

.extras-accordion-trigger:hover .extras-accordion-title {
  color: var(--sf-primary);
}

.extras-accordion-arrow {
  color: var(--sf-text-secondary);
  flex-shrink: 0;
}

.extras-accordion-title {
  white-space: nowrap;
}

.extras-accordion-body {
  padding-top: 2px;
}

.form-field-error {
  margin: 0;
  padding: 8px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-danger-soft);
  border: 1px solid var(--sf-danger-border);
  color: var(--sf-danger);
  font-size: var(--sf-fs-sub);
}

.scene-drawer__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.scene-drawer__summary {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  font-variant-numeric: tabular-nums;
}

.scene-drawer__actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.scene-drawer__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
