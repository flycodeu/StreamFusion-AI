<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElAutocomplete, ElButton, ElDialog, ElForm, ElFormItem, ElInput } from 'element-plus'
import type { Scene } from './types'
import ExtraParameterEditor from '../ExtraParameterEditor.vue'
import ParameterFields from '../ParameterFields.vue'
import {
  emptyParameters,
  numericParameters,
  resolveDefaults,
  type Parameters,
  type SceneContract,
} from '../parameters'
import CategorySelect from '../categories/CategorySelect.vue'
import { createScene, editScene, getScene, parameterContracts } from './api/api'
import { ApiRequestError } from '../../../lib/http/error'
import ConflictReview from './ConflictReview.vue'
import { difference } from './compare'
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
const systemDefaults = computed<Parameters>(() =>
  resolveDefaults(contracts.value[form.scenarioCode.trim()]?.defaults),
)
function editValues(change: Partial<Parameters>) {
  Object.assign(form.defaults, change)
}

function suggestCodes(query: string, done: (items: { value: string }[]) => void) {
  done(
    Object.keys(contracts.value)
      .filter((code) => code.includes(query.trim()))
      .slice(0, 30)
      .map((value) => ({ value })),
  )
}

const categoryLabel = ref(base.value?.categoryName ?? '')
const remote = ref<Scene | null>(null)
const differences = computed(() =>
  remote.value
    ? [
        ...[
          ...numericParameters.map((f) => [f.label, f.key] as const),
          ['区域命中方式', 'hitRule'] as const,
          ['最小重合占比', 'overlapFraction'] as const,
        ].flatMap(([label, key]) =>
          difference(
            label,
            String(form.defaults[key] ?? systemDefaults.value[key] ?? '—'),
            String(resolveDefaults(remote.value?.contract?.defaults)[key] ?? '—'),
          ),
        ),
        ...difference(
          '扩展参数',
          JSON.stringify(form.defaults.extras ?? []),
          JSON.stringify(remote.value.contract?.defaults?.extras ?? []),
        ),
        ...difference('场景名称', form.name, remote.value.name),
        ...(form.category === remote.value.category
          ? []
          : difference('分类', categoryLabel.value, remote.value.categoryName)),
      ]
    : [],
)

function resolve(keepLocal: boolean) {
  if (!remote.value) return
  base.value = remote.value
  if (!keepLocal) {
    Object.assign(form, initial(remote.value))
    categoryLabel.value = remote.value.categoryName
  }
  remote.value = null
  error.value = null
  fieldError.value = ''
}

const dirty = computed(() => JSON.stringify(form) !== JSON.stringify(initial(base.value)))
const busy = ref(false)
const error = ref<unknown>(null)
const fieldError = ref('')
const capture = usePageScope()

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
    (!dirty.value || (await confirmDanger('放弃尚未保存的基础资料？', '关闭编辑', '放弃修改'))) &&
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
  const name = form.name.trim()
  const scenarioCode = form.scenarioCode.trim()
  fieldError.value =
    !name || [...name].length > 64
      ? '名称须为 1 至 64 个字符。'
      : !base.value && !/^[a-z][a-z0-9_]{0,63}$/.test(scenarioCode)
        ? '编码须以小写字母开头，只能包含小写字母、数字或下划线，最多 64 位。'
        : !form.category
          ? '请选择场景分类。'
          : ''
  if (!fieldError.value) {
    if (form.defaults.hitRule === 'OVERLAP' && form.defaults.overlapFraction == null) {
      fieldError.value = '请填写最小重合占比'
    }
  }
  const keys = new Set([
    'confidence',
    'holdSeconds',
    'cooldownSeconds',
    'hitRule',
    'overlapFraction',
    'constructor',
    'prototype',
  ])
  for (const def of form.defaults.extras ?? []) {
    if (!/^[a-z][A-Za-z0-9_]{0,63}$/.test(def.key) || keys.has(def.key) || !def.label.trim()) {
      fieldError.value =
        '扩展参数需填写显示名称和唯一编码，编码以小写字母开头，可包含字母、数字和下划线。'
      break
    }
    keys.add(def.key)
    if (def.min != null && def.max != null && def.min > def.max) {
      fieldError.value = def.label + '的最小值不能大于最大值。'
      break
    }
  }
  if (fieldError.value) return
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
      fieldError.value = '该场景编码已存在。可编辑原场景，停用的场景也可重新启用。'
    } else {
      error.value = e
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ElDialog
    :model-value="true"
    :title="base ? '编辑场景' : '新增场景'"
    width="min(580px, 96vw)"
    class="management-dialog"
    :before-close="close"
    append-to-body
  >
    <ElForm label-position="top" :disabled="busy" @submit.prevent="save">
      <div class="sf-form-grid">
        <ElFormItem label="场景名称" required>
          <ElInput v-model="form.name" placeholder="例如：未戴安全帽" />
        </ElFormItem>
        <ElFormItem label="分类" required>
          <CategorySelect
            v-model="form.category"
            :initial-label="categoryLabel"
            placeholder="请选择分类"
            empty-text="暂无分类，请先在分类管理中添加"
            @selected="categoryLabel = $event"
          />
        </ElFormItem>
        <ElFormItem label="场景编码" required class="sf-form-full">
          <ElAutocomplete
            v-model="form.scenarioCode"
            :fetch-suggestions="suggestCodes"
            :disabled="!!base"
            placeholder="与算法平台一致，例如 helmet_missing"
            class="code-autocomplete"
          />
        </ElFormItem>
      </div>

      <section class="defaults-panel">
        <div class="defaults-panel__head">
          <h4>布控默认参数</h4>
        </div>
        <ParameterFields
          :values="form.defaults"
          :defaults="systemDefaults"
          default-label="推荐默认"
          reset-all-label="恢复推荐默认"
          @change="editValues"
        />
        <ExtraParameterEditor
          :definitions="form.defaults.extras ?? []"
          @definitions="form.defaults.extras = $event"
        />
      </section>
    </ElForm>

    <p v-if="fieldError" class="form-field-error" role="alert">{{ fieldError }}</p>
    <RequestError :error="error" />
    <ElButton
      v-if="error instanceof ApiRequestError && error.code === 'VERSION_CONFLICT' && base"
      @click="reload"
    >
      比较最新基础资料
    </ElButton>
    <ConflictReview
      v-if="remote"
      :rows="differences"
      :version="remote.version"
      @cancel="remote = null"
      @apply="resolve"
    />

    <template #footer>
      <ElButton :disabled="busy" @click="close">取消</ElButton>
      <ElButton type="primary" :loading="busy" @click="save">保存</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.code-autocomplete {
  width: 100%;
}

.defaults-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.defaults-panel__head {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.defaults-panel__head h4 {
  margin: 0;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.form-field-error {
  margin: 12px 0 0;
  color: var(--sf-danger);
  font-size: var(--sf-fs-sub);
}
</style>
