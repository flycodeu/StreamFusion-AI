<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElEmpty,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElMessageBox,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTabPane,
  ElTabs,
  ElTag,
} from 'element-plus'
import { ArrowDown, ArrowRight, Delete, WarningFilled } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import HelpTip from '../../../components/ui/HelpTip.vue'
import type { PreviewChannel } from '../../preview/api/types'
import * as api from './api/api'
import { numericParameters, resolveDefaults } from '../parameters'
import ExtraParameterEditor from '../ExtraParameterEditor.vue'
import ParameterFields from '../ParameterFields.vue'
import EvidenceFields from './EvidenceFields.vue'
import {
  binding,
  formatResolution,
  fresh,
  resolutionPresetKey,
  resolutionPresets,
  type Binding,
  type Draft,
  type Frame,
  type NodeOption,
  type Region,
  type Scene,
  type Task,
} from './model'
import RegionEditor, { type ScopeOption } from './RegionEditor.vue'
import ScheduleFields from './ScheduleFields.vue'
import SourcePicker from './SourcePicker.vue'

const props = defineProps<{
  initial?: { task: Task; draft: Draft; scenes: Scene[] }
  copy?: boolean
}>()

const emit = defineEmits<{ done: []; cancel: [] }>()

const draft = ref<Draft>(props.initial ? JSON.parse(JSON.stringify(props.initial.draft)) : fresh())
const key = ref(props.copy ? undefined : props.initial?.task.id)
const version = ref(props.copy ? undefined : props.initial?.task.version)
const fixed = !!props.initial && !props.copy && props.initial.task.publishedVersion !== '0'
const autoName = ref(!props.initial || !!props.copy || !!props.initial.draft.automaticName)

const sourcePickerRef = ref<InstanceType<typeof SourcePicker>>()
const currentChannel = ref<PreviewChannel | null>(null)
const cameraName = ref(props.initial?.task.cameraName ?? '')
const scope = ref('')
const activeTab = ref<'scenarios' | 'schedule' | 'more'>('scenarios')
const expandedScenarioId = ref<string | null>(draft.value.scenarios[0]?.taskScenarioId ?? null)
const advancedOpenIds = ref<Record<string, boolean>>({})
const customResolutionMode = ref(resolutionPresetKey(draft.value.inferenceResolution) === 'CUSTOM')

const options = ref<Scene[]>([])
const choices = ref<NodeOption[]>([])
const known = ref<Record<string, Scene>>({})
const word = ref('')
const page = ref(1)
const more = ref(true)
const searchingScenes = ref(false)

const busy = ref(false)
const validationIssues = ref<string[]>([])
const requestError = ref<unknown>()

const write = api.writer()
const publish = api.writer()
let savedBody = ''
let querySerial = 0

const headerTitle = computed(() => {
  if (props.copy) return '复制新建任务'
  return props.initial ? '编辑任务' : '新增任务'
})

const targetScenario = computed(() =>
  draft.value.scenarios.find((s) => s.taskScenarioId === scope.value),
)

const activeRegions = computed(() =>
  targetScenario.value ? targetScenario.value.regions : draft.value.defaultRegions,
)

const scopeOptions = computed<ScopeOption[]>(() => {
  const custom = draft.value.scenarios.filter(
    (b) => b.regionMode === 'CUSTOM' || b.taskScenarioId === scope.value,
  )
  return [
    { value: '', label: '共用区域' },
    ...custom.map((b) => ({
      value: b.taskScenarioId,
      label: `单独：${sceneName(b)}`,
    })),
  ]
})

const emptyRegionHint = computed(() => {
  if (!draft.value.cameraId) return ''
  if (targetScenario.value) {
    return targetScenario.value.regionMode === 'CUSTOM'
      ? `「${sceneName(targetScenario.value)}」未画区，请在画面中框选`
      : `「${sceneName(targetScenario.value)}」当前未单独画区`
  }
  return '未画区时默认检测全画面'
})

const defaultName = computed(() =>
  [
    cameraName.value,
    ...draft.value.scenarios.map((b) => known.value[b.scenarioId]?.name).filter(Boolean),
  ]
    .filter(Boolean)
    .join('-')
    .slice(0, 160),
)

const sourceResolution = computed(() => {
  const profile = currentChannel.value?.profiles.find(
    (p) => p.streamProfileId === draft.value.streamProfileId,
  )
  if (profile?.width && profile?.height) {
    return { width: profile.width, height: profile.height }
  }
  if (draft.value.referenceFrame?.width && draft.value.referenceFrame?.height) {
    return { width: draft.value.referenceFrame.width, height: draft.value.referenceFrame.height }
  }
  return null
})

const resolutionSelectValue = computed<string>({
  get: () =>
    customResolutionMode.value ? 'CUSTOM' : resolutionPresetKey(draft.value.inferenceResolution),
  set: (key) => {
    if (key === 'CUSTOM') {
      customResolutionMode.value = true
      if (!draft.value.inferenceResolution) {
        const src = sourceResolution.value
        draft.value.inferenceResolution = {
          width: src ? Math.min(7680, Math.max(160, src.width)) : 1280,
          height: src ? Math.min(4320, Math.max(90, src.height)) : 720,
        }
      }
      return
    }
    customResolutionMode.value = false
    const preset = resolutionPresets.find((p) => p.key === key)
    draft.value.inferenceResolution = preset?.resolution ? { ...preset.resolution } : null
  },
})

function updateCustomWidth(v: number | null | undefined) {
  if (v == null) return
  draft.value.inferenceResolution = {
    width: Math.round(v),
    height: draft.value.inferenceResolution?.height ?? 720,
  }
}

function updateCustomHeight(v: number | null | undefined) {
  if (v == null) return
  draft.value.inferenceResolution = {
    width: draft.value.inferenceResolution?.width ?? 1280,
    height: Math.round(v),
  }
}

const targetNodeValue = computed<string>({
  get: () => draft.value.targetNodeId ?? '',
  set: (v) => {
    draft.value.targetNodeId = v || null
  },
})

watch(defaultName, (v) => {
  if (autoName.value && v) draft.value.name = v
})

watch(autoName, (enabled) => {
  if (enabled && defaultName.value) draft.value.name = defaultName.value
})

function sceneName(b: Binding): string {
  return known.value[b.scenarioId]?.name || b.scenarioId
}

function sceneCode(b: Binding): string {
  return known.value[b.scenarioId]?.scenarioCode || ''
}

function regionModeLabel(b: Binding): string {
  if (b.regionMode === 'INHERIT') return '共用区域'
  if (b.regionMode === 'FULL') return '全画面'
  return b.regions.length ? `单独画区 (${b.regions.length})` : '待画区'
}

function hasScenarioOverrides(b: Binding): boolean {
  return (
    b.confidence != null ||
    b.holdSeconds != null ||
    b.cooldownSeconds != null ||
    b.hitRule != null ||
    Object.keys(b.extraOverrides ?? {}).length > 0
  )
}

function scenarioSummary(b: Binding): string {
  const defaults = resolveDefaults(known.value[b.scenarioId]?.defaults)
  const parts: string[] = []
  const conf = b.confidence ?? defaults.confidence
  const hold = b.holdSeconds ?? defaults.holdSeconds
  if (conf != null) parts.push(`置信度 ${conf.toFixed(2)}`)
  if (hold != null) parts.push(`持续 ${hold}s`)
  parts.push(regionModeLabel(b))
  return parts.join(' · ')
}

async function searchScenes(q: string, append = false) {
  const seq = ++querySerial
  word.value = q
  if (!append) page.value = 1
  searchingScenes.value = true
  try {
    const s = await api.scenes(q, page.value)
    if (seq !== querySerial) return
    options.value = append ? [...options.value, ...s] : s
    more.value = s.length === 100
    for (const row of s) known.value[row.id] = row
  } catch (e) {
    if (seq === querySerial) requestError.value = e
  } finally {
    if (seq === querySerial) searchingScenes.value = false
  }
}

async function handleSourceChange(c: PreviewChannel, profile: string | null) {
  if (c.channelId === draft.value.cameraId && profile === draft.value.streamProfileId) return
  if (draft.value.defaultRegions.length || draft.value.scenarios.some((b) => b.regions.length)) {
    try {
      await ElMessageBox.confirm('更换通道或码流将清空已画区域，是否继续？', '切换画面', {
        confirmButtonText: '确定',
        cancelButtonText: '取消',
        type: 'warning',
      })
    } catch {
      return
    }
  }
  currentChannel.value = c
  draft.value.cameraId = c.channelId
  draft.value.streamProfileId = profile
  cameraName.value = c.name
  draft.value.referenceFrame = null
  draft.value.defaultRegions = []
  for (const b of draft.value.scenarios) {
    b.regions = []
    if (b.regionMode === 'CUSTOM') b.regionMode = 'INHERIT'
  }
  scope.value = ''
}

function handleRegionsUpdate(value: Region[], frame?: Frame) {
  if (frame) draft.value.referenceFrame = frame
  if (targetScenario.value) {
    targetScenario.value.regions = value
    targetScenario.value.regionMode = value.length ? 'CUSTOM' : 'INHERIT'
  } else {
    draft.value.defaultRegions = value
  }
}

function handleRegionsClear() {
  if (targetScenario.value) {
    targetScenario.value.regions = []
    if (targetScenario.value.regionMode === 'CUSTOM') {
      targetScenario.value.regionMode = 'INHERIT'
    }
  } else {
    draft.value.defaultRegions = []
  }
}

function handleScopeChange(nextScope: string) {
  scope.value = nextScope
  if (nextScope) expandedScenarioId.value = nextScope
}

function addScenario(id: string) {
  if (!id) return
  const s = known.value[id]
  if (s?.enabled && draft.value.scenarios.length < 32) {
    const next = binding(s)
    draft.value.scenarios.push(next)
    expandedScenarioId.value = next.taskScenarioId
  }
}

function removeScenario(index: number, b: Binding) {
  draft.value.scenarios.splice(index, 1)
  if (scope.value === b.taskScenarioId) scope.value = ''
  if (expandedScenarioId.value === b.taskScenarioId) {
    expandedScenarioId.value = draft.value.scenarios[0]?.taskScenarioId ?? null
  }
}

function setScenarioRegionMode(b: Binding, mode: Binding['regionMode']) {
  b.regionMode = mode
  if (mode === 'CUSTOM') {
    scope.value = b.taskScenarioId
  } else {
    b.regions = []
    if (scope.value === b.taskScenarioId) scope.value = ''
  }
}

function focusScenarioCanvas(b: Binding) {
  scope.value = b.taskScenarioId
  expandedScenarioId.value = b.taskScenarioId
}

function toggleAdvanced(id: string) {
  advancedOpenIds.value[id] = !advancedOpenIds.value[id]
}

function clientValidate(): string[] {
  const issues: string[] = []
  if (!draft.value.cameraId) issues.push('请选择监控通道')
  if (!draft.value.name.trim()) issues.push('请填写任务名称')
  const res = draft.value.inferenceResolution
  if (res && (res.width < 160 || res.width > 7680 || res.height < 90 || res.height > 4320)) {
    issues.push('分析分辨率须满足宽度 160～7680、高度 90～4320')
  }
  for (const b of draft.value.scenarios) {
    if (known.value[b.scenarioId]?.enabled === false) {
      const retained =
        !props.copy &&
        props.initial?.draft.cameraId === draft.value.cameraId &&
        props.initial.draft.scenarios.some(
          (old) => old.taskScenarioId === b.taskScenarioId && old.scenarioId === b.scenarioId,
        )
      if (!retained) issues.push(`「${sceneName(b)}」已停用，请移除后再保存`)
    }
    if (b.regionMode === 'CUSTOM' && !b.regions.length) {
      issues.push(`「${sceneName(b)}」已选单独画区，请在画面中绘制至少 1 个区域`)
    }
  }
  return issues
}

async function save(start: boolean) {
  if (busy.value) return
  validationIssues.value = []
  requestError.value = null

  const localIssues = clientValidate()
  if (localIssues.length) {
    validationIssues.value = localIssues
    const emptyCustom = draft.value.scenarios.find(
      (b) => b.regionMode === 'CUSTOM' && !b.regions.length,
    )
    if (emptyCustom) {
      activeTab.value = 'scenarios'
      focusScenarioCanvas(emptyCustom)
    }
    return
  }

  busy.value = true
  try {
    draft.value.automaticName = autoName.value
    const body = JSON.stringify(draft.value)
    if (!key.value || savedBody !== body) {
      const res = key.value
        ? await write('/' + key.value + '/draft', 'PUT', {
            version: version.value,
            draft: draft.value,
          })
        : await write('', 'POST', draft.value)
      key.value = res.taskId
      version.value = res.version
      savedBody = body
    }
    if (start) {
      const { issues, inheritedChanges, configurationDigest, scenarios } = await api.validate(
        key.value,
      )
      if (issues.length) {
        validationIssues.value = [
          '草稿已保存，以下项未通过启动校验：',
          ...issues.map((i) => (i.path ? `${i.path}：${i.message}` : i.message)),
        ]
        return
      }
      const notices = inheritedChanges.map((change) => '相对上一版：' + change)
      for (const current of scenarios) {
        const b = draft.value.scenarios.find((item) => item.taskScenarioId === current.id)
        if (!b) continue
        const shown = resolveDefaults(known.value[b.scenarioId]?.defaults)
        for (const field of numericParameters) {
          const value = current.params[field.key] ?? null
          if (b[field.key] == null && shown[field.key] !== value)
            notices.push(
              sceneName(b) +
                ' · ' +
                field.label +
                '：编辑时 ' +
                shown[field.key] +
                '，当前 ' +
                value,
            )
        }
        const extras = new Map(shown.extras?.map((d) => [d.key, d]))
        const fields = new Set([...extras.keys(), ...Object.keys(current.params)])
        for (const key of fields) {
          if (numericParameters.some((f) => f.key === key) || b.extraOverrides?.[key] != null)
            continue
          const before = extras.get(key)?.defaultValue ?? null
          const after = current.params[key] ?? null
          if (before !== after)
            notices.push(
              sceneName(b) +
                ' · ' +
                (extras.get(key)?.label ?? key) +
                '：编辑时 ' +
                (before ?? '算法默认') +
                '，当前 ' +
                (after ?? '算法默认'),
            )
        }
        const hitRule = current.hitRule
        if (
          b.hitRule == null &&
          (shown.hitRule !== hitRule || shown.overlapFraction !== current.overlapFraction)
        )
          notices.push(
            sceneName(b) +
              ' · 当前区域命中方式：' +
              (hitRule ?? '未选用') +
              (current.overlapFraction == null ? '' : ' ' + current.overlapFraction),
          )
      }
      if (notices.length) {
        try {
          await ElMessageBox.confirm(notices.join('；'), '确认场景默认参数变化', {
            confirmButtonText: '按当前值发布',
            cancelButtonText: '返回草稿',
          })
        } catch (reason) {
          if (reason === 'cancel' || reason === 'close') return
          throw reason
        }
      }
      await publish('/' + key.value + '/publish', 'POST', {
        version: version.value,
        configurationDigest,
      })
    }
    emit('done')
  } catch (e) {
    requestError.value = e
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  for (const row of props.initial?.scenes ?? []) known.value[row.id] = row
  try {
    await Promise.all([searchScenes(''), api.nodes().then((v) => (choices.value = v))])
  } catch (e) {
    requestError.value = e
  }
})
</script>

<template>
  <div class="workbench">
    <header class="workbench__header">
      <div class="workbench__title-group">
        <h2 class="workbench__title">{{ headerTitle }}</h2>
        <ElTag :type="fixed ? 'success' : 'warning'" effect="plain" size="small">
          {{ fixed ? '已发布' : '草稿' }}
        </ElTag>
      </div>

      <div class="workbench__name-bar">
        <span class="workbench__name-label">任务名称</span>
        <ElInput
          v-model="draft.name"
          maxlength="160"
          placeholder="输入任务名称"
          class="workbench__name-input"
          @input="autoName = false"
        />
        <label class="auto-name-switch">
          <ElSwitch v-model="autoName" size="small" />
          <span>自动命名</span>
        </label>
      </div>

      <div class="workbench__actions">
        <ElButton :disabled="busy" @click="emit('cancel')">关闭</ElButton>
        <ElButton :loading="busy" @click="save(false)">保存草稿</ElButton>
        <ElButton type="primary" :loading="busy" @click="save(true)">保存并启动</ElButton>
      </div>
    </header>

    <div class="workbench__body">
      <section class="workbench__canvas-pane">
        <div class="source-card">
          <SourcePicker
            ref="sourcePickerRef"
            :camera-id="draft.cameraId"
            :profile-id="draft.streamProfileId"
            :fixed="fixed"
            @source="handleSourceChange"
            @loaded="
              (c) => {
                currentChannel = c
                cameraName = c.name
              }
            "
          />
        </div>

        <RegionEditor
          :scope="scope"
          :scope-options="scopeOptions"
          :camera-id="draft.cameraId"
          :profile-id="draft.streamProfileId"
          :regions="activeRegions"
          :reference-regions="draft.defaultRegions"
          :empty-hint="emptyRegionHint"
          :can-pick-source="!fixed"
          @update="handleRegionsUpdate"
          @update:scope="handleScopeChange"
          @clear="handleRegionsClear"
          @pick-source="sourcePickerRef?.openPicker()"
        />
      </section>

      <aside class="workbench__config-pane">
        <div class="config-tabs-wrap">
          <ElTabs v-model="activeTab" class="workbench-tabs">
            <!-- TAB 1: 检测场景 -->
            <ElTabPane name="scenarios">
              <template #label>
                <span class="tab-label">
                  <span>检测场景</span>
                  <span v-if="draft.scenarios.length" class="tab-count">
                    {{ draft.scenarios.length }}
                  </span>
                </span>
              </template>

              <div class="tab-content">
                <div class="add-scene-row">
                  <ElSelect
                    :model-value="undefined"
                    placeholder="搜索并添加场景"
                    filterable
                    remote
                    :loading="searchingScenes"
                    :remote-method="(q: string) => searchScenes(q, false)"
                    class="scene-picker-select"
                    @change="addScenario"
                  >
                    <ElOption v-for="s in options" :key="s.id" :value="s.id" :label="s.name">
                      <div class="scene-option">
                        <span class="scene-option__name">{{ s.name }}</span>
                        <span class="scene-option__code sf-mono">{{ s.scenarioCode }}</span>
                      </div>
                    </ElOption>
                  </ElSelect>

                  <ElButton
                    v-if="more"
                    plain
                    :loading="searchingScenes"
                    @click="
                      () => {
                        page++
                        searchScenes(word, true)
                      }
                    "
                  >
                    更多
                  </ElButton>
                </div>

                <ElEmpty
                  v-if="!draft.scenarios.length"
                  :image-size="52"
                  description="暂未添加场景"
                  class="empty-scenes"
                />

                <div v-else class="scenario-list">
                  <article
                    v-for="(b, i) in draft.scenarios"
                    :key="b.taskScenarioId"
                    class="scenario-card"
                    :class="{ 'is-canvas-active': scope === b.taskScenarioId }"
                  >
                    <header
                      class="scenario-card__head"
                      @click="
                        expandedScenarioId =
                          expandedScenarioId === b.taskScenarioId ? null : b.taskScenarioId
                      "
                    >
                      <div class="scenario-card__title-wrap">
                        <span class="scenario-index">{{ i + 1 }}</span>
                        <div class="scenario-card__titles">
                          <div class="scenario-card__name-row">
                            <span class="scenario-card__name">{{ sceneName(b) }}</span>
                            <ElTag
                              v-if="known[b.scenarioId]?.enabled === false"
                              type="info"
                              size="small"
                              >已停用</ElTag
                            >
                            <ElTag
                              v-if="hasScenarioOverrides(b)"
                              size="small"
                              type="primary"
                              effect="plain"
                            >
                              已调参
                            </ElTag>
                            <ElTag
                              v-if="scope === b.taskScenarioId"
                              size="small"
                              type="primary"
                              effect="light"
                            >
                              画区中
                            </ElTag>
                            <ElTag
                              v-else-if="b.regionMode === 'CUSTOM' && !b.regions.length"
                              size="small"
                              type="warning"
                              effect="plain"
                            >
                              待画区
                            </ElTag>
                          </div>
                          <span
                            v-if="expandedScenarioId !== b.taskScenarioId"
                            class="scenario-card__summary"
                          >
                            {{ scenarioSummary(b) }}
                          </span>
                          <span v-else-if="sceneCode(b)" class="scenario-card__code sf-mono">
                            {{ sceneCode(b) }}
                          </span>
                        </div>
                      </div>

                      <div class="scenario-card__head-actions">
                        <ElButton
                          text
                          type="danger"
                          size="small"
                          :icon="Delete"
                          aria-label="移除场景"
                          @click.stop="removeScenario(i, b)"
                        />
                        <ElIcon class="expand-chevron">
                          <ArrowDown v-if="expandedScenarioId === b.taskScenarioId" />
                          <ArrowRight v-else />
                        </ElIcon>
                      </div>
                    </header>

                    <div v-if="expandedScenarioId === b.taskScenarioId" class="scenario-card__body">
                      <div class="scenario-block">
                        <ParameterFields
                          :defaults="known[b.scenarioId]?.defaults"
                          :values="b"
                          task
                          default-label="场景默认"
                          @change="Object.assign(b, $event)"
                        />
                        <ExtraParameterEditor
                          task
                          :definitions="known[b.scenarioId]?.defaults?.extras ?? []"
                          :values="b.extraOverrides"
                          @overrides="b.extraOverrides = $event"
                        />
                      </div>

                      <div class="form-cell scenario-divider">
                        <label class="form-cell__label">
                          <span>检测范围</span>
                        </label>
                        <ElRadioGroup
                          :model-value="b.regionMode"
                          size="small"
                          class="region-mode-group"
                          @update:model-value="
                            setScenarioRegionMode(b, $event as Binding['regionMode'])
                          "
                        >
                          <ElRadioButton value="INHERIT">共用区域</ElRadioButton>
                          <ElRadioButton value="FULL">全画面</ElRadioButton>
                          <ElRadioButton value="CUSTOM">单独画区</ElRadioButton>
                        </ElRadioGroup>

                        <div v-if="b.regionMode === 'CUSTOM'" class="custom-region-tip">
                          <template v-if="b.regions.length">
                            <span>已画 {{ b.regions.length }} 个区域</span>
                            <ElButton
                              v-if="scope !== b.taskScenarioId"
                              link
                              type="primary"
                              size="small"
                              @click="focusScenarioCanvas(b)"
                            >
                              去修改
                            </ElButton>
                          </template>
                          <template v-else>
                            <span class="is-warn">
                              <ElIcon><WarningFilled /></ElIcon>
                              请在左侧画面绘制区域
                            </span>
                            <ElButton
                              v-if="scope !== b.taskScenarioId"
                              link
                              type="primary"
                              size="small"
                              @click="focusScenarioCanvas(b)"
                            >
                              去画区
                            </ElButton>
                          </template>
                        </div>
                      </div>

                      <div class="advanced-fold">
                        <button
                          type="button"
                          class="advanced-fold__trigger"
                          @click="toggleAdvanced(b.taskScenarioId)"
                        >
                          <span>高级选项</span>
                          <ElIcon class="advanced-fold__arrow">
                            <ArrowDown v-if="advancedOpenIds[b.taskScenarioId]" />
                            <ArrowRight v-else />
                          </ElIcon>
                        </button>

                        <div v-if="advancedOpenIds[b.taskScenarioId]" class="advanced-fold__body">
                          <div class="inline-setting-row">
                            <label class="inline-setting-row__label">跟踪帧率（FPS）</label>
                            <ElInputNumber
                              v-model="b.trackFps"
                              :min="0"
                              :max="120"
                              controls-position="right"
                              class="compact-number-input"
                            />
                          </div>

                          <div class="override-block">
                            <div class="override-block__head">
                              <span>独立分析频率</span>
                              <ElSwitch
                                :model-value="!!b.sampling"
                                size="small"
                                @update:model-value="
                                  b.sampling = $event ? { ...draft.sampling } : null
                                "
                              />
                            </div>
                            <div v-if="b.sampling" class="override-sampling">
                              <ElSelect v-model="b.sampling.mode">
                                <ElOption value="FPS" label="每秒帧数" />
                                <ElOption value="EVERY_N_SECONDS" label="每 N 秒一帧" />
                              </ElSelect>
                              <ElInputNumber
                                v-model="b.sampling.value"
                                :min="0.01"
                                :max="60"
                                :step="0.5"
                                controls-position="right"
                              />
                            </div>
                          </div>

                          <div class="override-block">
                            <div class="override-block__head">
                              <span>单独取证设置</span>
                              <ElSwitch
                                :model-value="!!b.evidence"
                                size="small"
                                @update:model-value="
                                  b.evidence = $event ? { ...draft.evidence } : null
                                "
                              />
                            </div>
                            <EvidenceFields v-if="b.evidence" v-model="b.evidence" />
                          </div>
                        </div>
                      </div>
                    </div>
                  </article>
                </div>
              </div>
            </ElTabPane>

            <!-- TAB 2: 巡检计划 -->
            <ElTabPane label="巡检计划" name="schedule">
              <div class="tab-content">
                <ScheduleFields v-model="draft" />
              </div>
            </ElTabPane>

            <!-- TAB 3: 更多设置 -->
            <ElTabPane label="更多设置" name="more">
              <div class="tab-content more-stack">
                <section class="more-card">
                  <h4 class="more-card__title">证据留存</h4>
                  <EvidenceFields v-model="draft.evidence" />
                </section>

                <section class="more-card">
                  <h4 class="more-card__title">运行参数</h4>

                  <div class="runtime-pair">
                    <div class="form-cell">
                      <label class="form-cell__label">
                        <span>运行方式</span>
                        <HelpTip content="试运行仅记录结果，不按正式告警推送" />
                      </label>
                      <ElRadioGroup v-model="draft.runMode" size="small" class="run-mode-group">
                        <ElRadioButton value="PRODUCTION">正式运行</ElRadioButton>
                        <ElRadioButton value="SHADOW">试运行</ElRadioButton>
                      </ElRadioGroup>
                    </div>

                    <div class="form-cell">
                      <label class="form-cell__label">
                        <span>实时预览</span>
                        <HelpTip content="控制节点是否输出带检测框的实时画面" />
                      </label>
                      <ElSelect v-model="draft.previewPolicy">
                        <ElOption value="ON_DEMAND" label="按需开启" />
                        <ElOption value="ALWAYS" label="始终开启" />
                        <ElOption value="OFF" label="关闭" />
                      </ElSelect>
                    </div>
                  </div>

                  <div class="form-cell">
                    <label class="form-cell__label">
                      <span>分析分辨率</span>
                      <HelpTip
                        content="算法推理前将输入画面缩放至指定分辨率；选择原画质则保持所选码流原始尺寸"
                      />
                    </label>
                    <ElSelect v-model="resolutionSelectValue">
                      <ElOption
                        v-for="preset in resolutionPresets"
                        :key="preset.key"
                        :value="preset.key"
                        :label="
                          preset.key === 'ORIGINAL'
                            ? formatResolution(null, sourceResolution)
                            : preset.label
                        "
                      >
                        <div class="resolution-option">
                          <span class="resolution-option__size sf-mono">
                            {{
                              preset.key === 'ORIGINAL'
                                ? formatResolution(null, sourceResolution)
                                : preset.label
                            }}
                          </span>
                          <span class="resolution-option__desc">{{ preset.desc }}</span>
                        </div>
                      </ElOption>
                      <ElOption value="CUSTOM" label="自定义分辨率">
                        <div class="resolution-option">
                          <span class="resolution-option__size">自定义分辨率</span>
                          <span class="resolution-option__desc">手动指定宽 × 高</span>
                        </div>
                      </ElOption>
                    </ElSelect>

                    <div
                      v-if="customResolutionMode && draft.inferenceResolution"
                      class="custom-resolution"
                    >
                      <div class="custom-resolution__inputs">
                        <div class="custom-resolution__field">
                          <span class="custom-resolution__axis">宽</span>
                          <ElInputNumber
                            :model-value="draft.inferenceResolution.width"
                            :min="160"
                            :max="7680"
                            :step="16"
                            :precision="0"
                            controls-position="right"
                            aria-label="分析宽度"
                            @update:model-value="updateCustomWidth"
                          />
                        </div>
                        <span class="custom-resolution__times">×</span>
                        <div class="custom-resolution__field">
                          <span class="custom-resolution__axis">高</span>
                          <ElInputNumber
                            :model-value="draft.inferenceResolution.height"
                            :min="90"
                            :max="4320"
                            :step="16"
                            :precision="0"
                            controls-position="right"
                            aria-label="分析高度"
                            @update:model-value="updateCustomHeight"
                          />
                        </div>
                      </div>
                      <span class="custom-resolution__hint">
                        范围 160×90 ～ 7680×4320 像素
                        <template v-if="sourceResolution">
                          · 当前源流 {{ sourceResolution.width }}×{{ sourceResolution.height }}
                        </template>
                      </span>
                    </div>
                  </div>

                  <div class="form-cell">
                    <label class="form-cell__label">
                      <span>算力节点</span>
                    </label>
                    <ElSelect v-model="targetNodeValue">
                      <ElOption value="" label="自动分配" />
                      <ElOption
                        v-for="n in choices"
                        :key="n.id"
                        :value="n.id"
                        :label="`${n.name}${n.online ? '' : '（离线）'}`"
                      >
                        <div class="node-option">
                          <span class="node-dot" :class="{ 'is-online': n.online }" />
                          <span>{{ n.name }}</span>
                          <span class="node-state">{{ n.online ? '在线' : '离线' }}</span>
                        </div>
                      </ElOption>
                    </ElSelect>
                  </div>
                </section>
              </div>
            </ElTabPane>
          </ElTabs>
        </div>

        <div v-if="requestError || validationIssues.length" class="config-alerts">
          <RequestError v-if="requestError" :error="requestError" />
          <ElAlert
            v-if="validationIssues.length"
            type="warning"
            show-icon
            :closable="true"
            @close="validationIssues = []"
          >
            <template #title>配置校验未通过</template>
            <ul class="issue-list">
              <li v-for="(msg, idx) in validationIssues" :key="idx">{{ msg }}</li>
            </ul>
          </ElAlert>
        </div>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.workbench {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  overflow: hidden;
  background: var(--sf-bg-canvas);
}

.workbench__header {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  height: 60px;
  padding: 0 24px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
}

.workbench__title-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.workbench__title {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.workbench__name-bar {
  flex: 1;
  min-width: 0;
  max-width: 520px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.workbench__name-label {
  flex-shrink: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.workbench__name-input {
  flex: 1;
  min-width: 150px;
}

.auto-name-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
  white-space: nowrap;
  cursor: pointer;
}

.workbench__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.workbench__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.workbench__body {
  flex: 1 1 0;
  min-height: 0;
  overflow: hidden;
  display: grid;
  grid-template-columns: minmax(0, 1.38fr) minmax(420px, 1fr);
}

.workbench__canvas-pane {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 20px;
}

.source-card {
  flex-shrink: 0;
  padding: 10px 14px;
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
}

.workbench__config-pane {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  background: var(--sf-surface);
  border-left: 1px solid var(--sf-border);
}

.config-tabs-wrap {
  flex: 1 1 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.workbench-tabs {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.workbench-tabs :deep(.el-tabs__header) {
  flex-shrink: 0;
  margin: 0;
  padding: 4px 20px 0;
  background: var(--sf-surface);
}

.workbench-tabs :deep(.el-tabs__content) {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.tab-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
  font-size: 11px;
  font-weight: 600;
}

.tab-content {
  padding: 18px 20px 24px;
}

.add-scene-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.scene-picker-select {
  flex: 1;
  min-width: 0;
}

.scene-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.scene-option__name {
  color: var(--sf-text-primary);
}

.scene-option__code {
  color: var(--sf-text-muted);
}

.empty-scenes {
  padding: 28px 0;
}

.scenario-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.scenario-card {
  border-radius: var(--sf-radius-md);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface);
  overflow: hidden;
}

.scenario-card.is-canvas-active {
  border-color: var(--sf-primary);
}

.scenario-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  background: var(--sf-surface-subtle);
  cursor: pointer;
  user-select: none;
}

.scenario-card.is-canvas-active .scenario-card__head {
  background: var(--sf-primary-soft);
}

.scenario-card__title-wrap {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.scenario-index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 22px;
  padding: 0 6px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  font-size: 11px;
  font-weight: 600;
  color: var(--sf-text-secondary);
  flex-shrink: 0;
}

.scenario-card__titles {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.scenario-card__name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.scenario-card__name {
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.scenario-card__summary,
.scenario-card__code {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.scenario-card__head-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.expand-chevron {
  color: var(--sf-text-secondary);
}

.scenario-card__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  border-top: 1px solid var(--sf-border-light);
}

.scenario-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.scenario-divider {
  padding-top: 12px;
  border-top: 1px solid var(--sf-border-light);
}

.region-mode-group {
  display: flex;
  width: 100%;
}

.region-mode-group :deep(.el-radio-button) {
  flex: 1;
}

.region-mode-group :deep(.el-radio-button__inner) {
  width: 100%;
}

.resolution-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.resolution-option__size {
  color: var(--sf-text-primary);
  font-weight: 500;
}

.resolution-option__desc {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}

.custom-resolution {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 4px;
  padding: 10px 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
}

.custom-resolution__inputs {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
  align-items: center;
  gap: 8px;
}

.custom-resolution__field {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.custom-resolution__axis {
  flex-shrink: 0;
  font-size: var(--sf-fs-caption);
  font-weight: 500;
  color: var(--sf-text-secondary);
}

.custom-resolution__times {
  color: var(--sf-text-muted);
  font-size: var(--sf-fs-sub);
  font-weight: 600;
}

.custom-resolution__hint {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
  font-variant-numeric: tabular-nums;
}

.form-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.form-cell--full {
  grid-column: 1 / -1;
}

.form-cell__label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.form-cell :deep(.el-input-number),
.form-cell :deep(.el-select) {
  width: 100%;
}

.custom-region-tip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
  padding: 7px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.custom-region-tip .is-warn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--sf-warning);
  font-weight: 500;
}

.advanced-fold {
  border-top: 1px solid var(--sf-border-light);
  padding-top: 10px;
}

.advanced-fold__trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  cursor: pointer;
}

.advanced-fold__trigger:hover {
  color: var(--sf-primary);
}

.advanced-fold__body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 10px;
  padding: 12px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-subtle);
}

.inline-setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.inline-setting-row__label {
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.compact-number-input {
  width: 132px;
  flex-shrink: 0;
}

.runtime-pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  align-items: end;
}

.run-mode-group {
  display: flex;
  width: 100%;
}

.run-mode-group :deep(.el-radio-button) {
  flex: 1;
}

.run-mode-group :deep(.el-radio-button__inner) {
  width: 100%;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.override-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

.override-block__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
}

.override-sampling {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 132px;
  gap: 10px;
}

.override-sampling :deep(.el-input-number) {
  width: 100%;
}

.more-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.more-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.more-card__title {
  margin: 0;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.node-option {
  display: flex;
  align-items: center;
  gap: 8px;
}

.node-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--sf-text-muted);
}

.node-dot.is-online {
  background: var(--sf-success);
}

.node-state {
  margin-left: auto;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.config-alerts {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 20px 14px;
  border-top: 1px solid var(--sf-border);
  background: var(--sf-surface);
}

.issue-list {
  margin: 4px 0 0;
  padding-left: 18px;
  line-height: 1.6;
}

@media (max-width: 1120px) {
  .workbench__header {
    height: auto;
    flex-wrap: wrap;
    padding: 12px 16px;
  }

  .workbench__name-bar {
    order: 3;
    max-width: none;
    width: 100%;
  }

  .workbench__body {
    grid-template-columns: minmax(0, 1fr);
    overflow-y: auto;
  }

  .workbench__canvas-pane {
    overflow: visible;
    padding: 14px 16px;
  }

  .workbench__config-pane {
    overflow: visible;
    border-left: 0;
    border-top: 1px solid var(--sf-border);
  }

  .workbench-tabs :deep(.el-tabs__content) {
    overflow: visible;
  }
}
</style>
