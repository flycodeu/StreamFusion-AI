<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElEmpty,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElOption,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTabPane,
  ElTabs,
  ElTag,
} from 'element-plus'
import { Check, Close } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import HelpTip from '../../../components/ui/HelpTip.vue'
import { confirmDanger } from '../../../utils/confirm'
import type { PreviewChannel } from '../../preview/api/types'
import * as api from './api/api'
import EvidenceFields from './EvidenceFields.vue'
import {
  binding,
  formatResolution,
  fresh,
  resolutionPresetKey,
  resolutionPresets,
  scheduleModeLabel,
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
import TaskPublishNoticeDialog from './TaskPublishNoticeDialog.vue'
import TaskScenarioCard from './TaskScenarioCard.vue'
import {
  buildPublishChangeNotices,
  type DefaultChangeNotice,
  type ValidationIssueItem,
} from './taskEditorHelpers'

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

const baselineSnapshot = ref(JSON.stringify({ draft: draft.value, autoName: autoName.value }))
const isDirty = computed(
  () => JSON.stringify({ draft: draft.value, autoName: autoName.value }) !== baselineSnapshot.value,
)

const sourcePickerRef = ref<InstanceType<typeof SourcePicker>>()
const currentChannel = ref<PreviewChannel | null>(null)
const cameraName = ref(props.initial?.task.cameraName ?? '')
const scope = ref('')
const activeTab = ref<'scenarios' | 'schedule' | 'more'>('scenarios')
const expandedScenarioId = ref<string | null>(draft.value.scenarios[0]?.taskScenarioId ?? null)
const advancedOpenIds = ref<Record<string, boolean>>({})
const customResolutionMode = ref(resolutionPresetKey(draft.value.inferenceResolution) === 'CUSTOM')
const canvasHighlight = ref(false)
let highlightTimer: ReturnType<typeof globalThis.setTimeout> | undefined

const options = ref<Scene[]>([])
const choices = ref<NodeOption[]>([])
const known = ref<Record<string, Scene>>({})
const word = ref('')
const page = ref(1)
const more = ref(true)
const searchingScenes = ref(false)

const busy = ref(false)
const validationIssues = ref<ValidationIssueItem[]>([])
const requestError = ref<unknown>()
const pendingPublish = ref<{
  configurationDigest: string
  notices: DefaultChangeNotice[]
} | null>(null)

const write = api.writer()
const publish = api.writer()
let savedBody = ''
let querySerial = 0

const headerTitle = computed(() => {
  if (props.copy) return '复制新建任务'
  return props.initial ? '编辑任务' : '新增任务'
})

const scenarioBindingCounts = computed(() => {
  const counts: Record<string, number> = {}
  for (const b of draft.value.scenarios) {
    counts[b.scenarioId] = (counts[b.scenarioId] ?? 0) + 1
  }
  return counts
})

const hasScenarioAlerts = computed(() =>
  draft.value.scenarios.some(
    (b) =>
      known.value[b.scenarioId]?.enabled === false ||
      (b.regionMode === 'CUSTOM' && !b.regions.length),
  ),
)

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
  set: (k) => {
    if (k === 'CUSTOM') {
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
    const preset = resolutionPresets.find((p) => p.key === k)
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
  if (autoName.value && (v || !props.initial)) draft.value.name = v
})

watch(autoName, (enabled) => {
  if (enabled && defaultName.value) draft.value.name = defaultName.value
})

function sceneName(b: Binding): string {
  return known.value[b.scenarioId]?.name || b.scenarioId
}

function triggerCanvasHighlight() {
  canvasHighlight.value = true
  globalThis.clearTimeout(highlightTimer)
  highlightTimer = globalThis.setTimeout(() => {
    canvasHighlight.value = false
  }, 900)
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
    if (seq === 1 && !props.initial && !draft.value.scenarios.length) {
      const fire = s.find((row) => row.enabled && row.scenarioCode === 'fire_detect')
      if (fire) {
        const pristine = !isDirty.value
        addScenario(fire.id)
        if (pristine) {
          draft.value.name = defaultName.value
          baselineSnapshot.value = JSON.stringify({ draft: draft.value, autoName: autoName.value })
        }
      }
    }
  } catch (e) {
    if (seq === querySerial) requestError.value = e
  } finally {
    if (seq === querySerial) searchingScenes.value = false
  }
}

async function handleSourceChange(c: PreviewChannel, profile: string | null) {
  if (c.channelId === draft.value.cameraId && profile === draft.value.streamProfileId) return
  if (draft.value.defaultRegions.length || draft.value.scenarios.some((b) => b.regions.length)) {
    const ok = await confirmDanger(
      '更换通道或码流将清空已画区域，是否继续？',
      '切换画面',
      '继续切换',
    )
    if (!ok) return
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
  if (nextScope) {
    expandedScenarioId.value = nextScope
    activeTab.value = 'scenarios'
  }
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
    triggerCanvasHighlight()
  } else {
    b.regions = []
    if (scope.value === b.taskScenarioId) scope.value = ''
  }
}

function focusScenarioCanvas(b: Binding) {
  scope.value = b.taskScenarioId
  expandedScenarioId.value = b.taskScenarioId
  activeTab.value = 'scenarios'
  triggerCanvasHighlight()
}

function toggleAdvanced(id: string) {
  advancedOpenIds.value[id] = !advancedOpenIds.value[id]
}

async function handleClose() {
  if (busy.value) return
  if (isDirty.value) {
    const confirmed = await confirmDanger(
      '当前任务配置有未保存的修改，确定放弃修改并关闭工作台？',
      '关闭任务编辑',
      '放弃修改',
    )
    if (!confirmed) return
  }
  emit('cancel')
}

function clientValidate(): ValidationIssueItem[] {
  const issues: ValidationIssueItem[] = []
  if (!draft.value.cameraId) {
    issues.push({
      message: '请选择监控通道',
      actionLabel: '去选择',
      action: () => sourcePickerRef.value?.openPicker(),
    })
  }
  if (!draft.value.name.trim()) {
    issues.push({ message: '请填写任务名称' })
  }
  const res = draft.value.inferenceResolution
  if (res && (res.width < 160 || res.width > 7680 || res.height < 90 || res.height > 4320)) {
    issues.push({
      message: '分析分辨率须满足宽度 160～7680、高度 90～4320',
      actionLabel: '去修改',
      action: () => {
        activeTab.value = 'more'
      },
    })
  }
  for (const b of draft.value.scenarios) {
    if (known.value[b.scenarioId]?.enabled === false) {
      const retained =
        !props.copy &&
        props.initial?.draft.cameraId === draft.value.cameraId &&
        props.initial.draft.scenarios.some(
          (old) => old.taskScenarioId === b.taskScenarioId && old.scenarioId === b.scenarioId,
        )
      if (!retained) {
        issues.push({
          message: `「${sceneName(b)}」已停用，请移除后再保存`,
          actionLabel: '定位',
          action: () => {
            activeTab.value = 'scenarios'
            expandedScenarioId.value = b.taskScenarioId
          },
        })
      }
    }
    if (b.regionMode === 'CUSTOM' && !b.regions.length) {
      issues.push({
        message: `「${sceneName(b)}」已选单独画区，请在画面中绘制至少 1 个区域`,
        actionLabel: '去画区',
        action: () => focusScenarioCanvas(b),
      })
    }
  }
  return issues
}

async function confirmPendingPublish() {
  if (!pendingPublish.value || !key.value || busy.value) return
  const digest = pendingPublish.value.configurationDigest
  pendingPublish.value = null
  busy.value = true
  requestError.value = null
  try {
    await publish('/' + key.value + '/publish', 'POST', {
      version: version.value,
      configurationDigest: digest,
    })
    baselineSnapshot.value = JSON.stringify({ draft: draft.value, autoName: autoName.value })
    emit('done')
  } catch (e) {
    requestError.value = e
  } finally {
    busy.value = false
  }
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
      baselineSnapshot.value = JSON.stringify({ draft: draft.value, autoName: autoName.value })
    }
    if (start) {
      const { issues, inheritedChanges, configurationDigest, scenarios } = await api.validate(
        key.value,
      )
      if (issues.length) {
        validationIssues.value = [
          { message: '草稿已保存，以下项未通过启动校验：' },
          ...issues.map((i) => ({
            message: i.path ? `${i.path}：${i.message}` : i.message,
          })),
        ]
        return
      }
      const notices = buildPublishChangeNotices(
        draft.value.scenarios,
        known.value,
        inheritedChanges,
        scenarios,
      )
      if (notices.length) {
        pendingPublish.value = { configurationDigest, notices }
        return
      }
      await publish('/' + key.value + '/publish', 'POST', {
        version: version.value,
        configurationDigest,
      })
      baselineSnapshot.value = JSON.stringify({ draft: draft.value, autoName: autoName.value })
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

onBeforeUnmount(() => {
  globalThis.clearTimeout(highlightTimer)
})
</script>

<template>
  <div class="workbench">
    <header class="workbench__header">
      <div class="workbench__title-group">
        <ElButton :disabled="busy" :icon="Close" text @click="handleClose">关闭</ElButton>
        <span class="header-sep" aria-hidden="true" />
        <h2 class="workbench__title">{{ headerTitle }}</h2>
        <ElTag :type="fixed ? 'success' : 'warning'" effect="plain" size="small">
          {{ fixed ? '已发布' : '草稿' }}
        </ElTag>
        <ElTag v-if="isDirty" type="info" effect="plain" size="small">未保存</ElTag>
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
        <div class="readiness-pills">
          <span class="readiness-pill" :class="{ 'is-ready': Boolean(draft.cameraId) }">
            <ElIcon v-if="draft.cameraId"><Check /></ElIcon>
            <span>{{ draft.cameraId ? '通道已选' : '未选通道' }}</span>
          </span>
          <span class="readiness-pill" :class="{ 'is-ready': draft.scenarios.length > 0 }">
            <span>场景 {{ draft.scenarios.length }}</span>
          </span>
        </div>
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
          :highlight="canvasHighlight"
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
                  <span v-if="hasScenarioAlerts" class="tab-alert-dot" title="存在待处理项" />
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
                        <div class="scene-option__right">
                          <ElTag
                            v-if="scenarioBindingCounts[s.id]"
                            size="small"
                            type="info"
                            effect="plain"
                          >
                            已添加{{
                              scenarioBindingCounts[s.id] > 1
                                ? ` ×${scenarioBindingCounts[s.id]}`
                                : ''
                            }}
                          </ElTag>
                          <span class="scene-option__code sf-mono">{{ s.scenarioCode }}</span>
                        </div>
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

                <div v-if="!draft.scenarios.length" class="empty-scenes-guide">
                  <ElEmpty :image-size="48" description="暂未添加检测场景" />
                </div>

                <div v-else class="scenario-list">
                  <TaskScenarioCard
                    v-for="(b, i) in draft.scenarios"
                    :key="b.taskScenarioId"
                    v-model:binding="draft.scenarios[i]"
                    :index="i"
                    :scene="known[b.scenarioId]"
                    :expanded="expandedScenarioId === b.taskScenarioId"
                    :canvas-active="scope === b.taskScenarioId"
                    :advanced-open="Boolean(advancedOpenIds[b.taskScenarioId])"
                    :draft-sampling="draft.sampling"
                    :draft-evidence="draft.evidence"
                    @toggle-expand="
                      expandedScenarioId =
                        expandedScenarioId === b.taskScenarioId ? null : b.taskScenarioId
                    "
                    @remove="removeScenario(i, b)"
                    @set-region-mode="setScenarioRegionMode(b, $event)"
                    @focus-canvas="focusScenarioCanvas(b)"
                    @toggle-advanced="toggleAdvanced(b.taskScenarioId)"
                  />
                </div>
              </div>
            </ElTabPane>

            <!-- TAB 2: 巡检与抽帧 -->
            <ElTabPane name="schedule">
              <template #label>
                <span class="tab-label">
                  <span>巡检与抽帧</span>
                  <ElTag
                    v-if="draft.schedule.mode !== 'CONTINUOUS'"
                    size="small"
                    effect="plain"
                    type="info"
                  >
                    {{ scheduleModeLabel(draft.schedule.mode) }}
                  </ElTag>
                </span>
              </template>
              <div class="tab-content">
                <ScheduleFields v-model="draft" />
              </div>
            </ElTabPane>

            <!-- TAB 3: 取证与运行 -->
            <ElTabPane name="more">
              <template #label>
                <span class="tab-label">
                  <span>取证与运行</span>
                  <ElTag v-if="draft.runMode === 'SHADOW'" size="small" effect="plain" type="info">
                    试运行
                  </ElTag>
                </span>
              </template>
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
                        :label="`${n.name}${
                          !n.online
                            ? '（离线）'
                            : n.schedulable && n.schedulable !== 'ACTIVE'
                              ? n.schedulable === 'DRAINING'
                                ? '（排空）'
                                : '（禁调）'
                              : n.runtimeState === 'UNAVAILABLE' ||
                                  n.admissionStatus === 'UNAVAILABLE'
                                ? '（不可用）'
                                : n.admissionStatus === 'SATURATED' ||
                                    (n.maxTasks != null &&
                                      n.assignedTasks != null &&
                                      n.assignedTasks >= n.maxTasks)
                                  ? '（已饱和）'
                                  : ''
                        }`"
                      >
                        <div class="node-option">
                          <span
                            class="node-dot"
                            :class="{
                              'is-danger':
                                n.online &&
                                (n.schedulable === 'DISABLED' ||
                                  n.runtimeState === 'UNAVAILABLE' ||
                                  n.admissionStatus === 'UNAVAILABLE' ||
                                  n.admissionStatus === 'SATURATED' ||
                                  (n.maxTasks != null &&
                                    n.assignedTasks != null &&
                                    n.assignedTasks >= n.maxTasks)),
                              'is-warn':
                                n.online &&
                                (n.schedulable === 'DRAINING' || n.admissionStatus === 'DEGRADED'),
                              'is-online':
                                n.online &&
                                (!n.schedulable || n.schedulable === 'ACTIVE') &&
                                n.runtimeState !== 'UNAVAILABLE' &&
                                n.admissionStatus !== 'UNAVAILABLE' &&
                                n.admissionStatus !== 'SATURATED' &&
                                n.admissionStatus !== 'DEGRADED' &&
                                !(
                                  n.maxTasks != null &&
                                  n.assignedTasks != null &&
                                  n.assignedTasks >= n.maxTasks
                                ),
                            }"
                          />
                          <span>{{ n.name }}</span>
                          <span class="node-state">
                            <template v-if="n.online">
                              <template v-if="n.assignedTasks != null">
                                分配 {{ n.assignedTasks }}{{ n.maxTasks ? `/${n.maxTasks}` : '' }}
                              </template>
                              <template v-if="n.gpuPercent != null">
                                · GPU {{ Math.round(n.gpuPercent) }}%
                              </template>
                              <template v-else-if="n.cpuPercent != null">
                                · CPU {{ Math.round(n.cpuPercent) }}%
                              </template>
                              <template v-if="n.schedulable && n.schedulable !== 'ACTIVE'">
                                · {{ n.schedulable === 'DRAINING' ? '排空' : '禁调' }}
                              </template>
                              <template
                                v-else-if="
                                  n.runtimeState === 'UNAVAILABLE' ||
                                  n.admissionStatus === 'UNAVAILABLE'
                                "
                              >
                                · 不可用
                              </template>
                              <template
                                v-else-if="
                                  n.admissionStatus === 'SATURATED' ||
                                  (n.maxTasks != null &&
                                    n.assignedTasks != null &&
                                    n.assignedTasks >= n.maxTasks)
                                "
                              >
                                · 已饱和
                              </template>
                              <template v-else-if="n.admissionStatus === 'DEGRADED'">
                                · 高负载
                              </template>
                              <template v-else> · 在线</template>
                            </template>
                            <template v-else>离线</template>
                          </span>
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
              <li v-for="(item, idx) in validationIssues" :key="idx" class="issue-list__item">
                <span>{{ item.message }}</span>
                <ElButton
                  v-if="item.action && item.actionLabel"
                  link
                  type="primary"
                  size="small"
                  @click="item.action()"
                >
                  {{ item.actionLabel }}
                </ElButton>
              </li>
            </ul>
          </ElAlert>
        </div>
      </aside>
    </div>

    <TaskPublishNoticeDialog
      :notices="pendingPublish?.notices ?? null"
      :busy="busy"
      @close="pendingPublish = null"
      @confirm="confirmPendingPublish"
    />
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
  gap: 16px;
  height: 60px;
  padding: 0 20px;
  background: var(--sf-surface);
  border-bottom: 1px solid var(--sf-border);
}

.workbench__title-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.header-sep {
  width: 1px;
  height: 16px;
  background: var(--sf-border);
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
  max-width: 460px;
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
  min-width: 140px;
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

.readiness-pills {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-right: 4px;
}

.readiness-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  color: var(--sf-text-secondary);
  font-size: 11px;
  font-weight: 500;
  white-space: nowrap;
}

.readiness-pill.is-ready {
  background: var(--sf-success-soft);
  border-color: var(--sf-success-border);
  color: var(--sf-success);
}

.workbench__body {
  flex: 1 1 0;
  min-height: 0;
  overflow: hidden;
  display: grid;
  grid-template-columns: minmax(0, 1fr) clamp(420px, 32vw, 520px);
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

.tab-alert-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--sf-warning);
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

.scene-option__right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.scene-option__code {
  color: var(--sf-text-muted);
}

.empty-scenes-guide {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 20px 12px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px dashed var(--sf-border);
}

.scenario-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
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

.node-dot.is-warn {
  background: var(--el-color-warning);
}

.node-dot.is-danger {
  background: var(--el-color-danger);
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

.issue-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

@media (max-width: 1320px) {
  .workbench__header {
    gap: 12px;
    padding: 0 16px;
  }

  .workbench__name-bar {
    max-width: 380px;
  }
}

@media (max-width: 1240px) {
  .readiness-pills {
    display: none;
  }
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
