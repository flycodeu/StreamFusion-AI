import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ApiError, errorText, requestJson, requestJsonWithTrace, uploadFormFile } from '../../api/client'
import { failureAdvice } from './taskStates'
import {
  defaultBinding,
  defaultLocalConfig,
  hydrateLocalConfig,
  localScenarioOptions,
  nextBindingId,
  previewResolutionPresets,
  resolutionPresetKey,
  resolutionPresets,
  scenarioNameOnly,
  type CatalogResponse,
  type LocalScenarioBinding,
  type LocalTaskConfig,
  type LocalTaskItem,
  type ProbeResult,
  type Region,
  type ScheduleConfig,
} from './localTypes'

interface UploadResponse {
  filePath: string
  fileName: string
  sizeBytes: number
  videoUrl?: string | null
  probe: ProbeResult | null
  probeWarning?: string | null
}

interface FocusableInput {
  focus?: () => void
}

interface SaveResponse {
  item: LocalTaskItem
  startError?: { code: string }
}

export interface TaskNotice {
  error: unknown
  subject: string
  text: string
}

export function useLocalTaskForm(
  props: { editingTask: LocalTaskItem | null; catalog: CatalogResponse },
  emit: { (e: 'close'): void; (e: 'saved', notice?: TaskNotice): void },
) {
  const name = ref('')
  const autoName = ref(true)
  const sourceMode = ref<'RTSP' | 'UPLOAD' | 'PATH'>('RTSP')
  const sourceUrl = ref('')
  const activeVideoUrl = ref<string | null>(null)
  const uploadedInfo = ref<{ fileName: string; sizeBytes: number } | null>(null)
  const config = ref<LocalTaskConfig>(defaultLocalConfig())
  const probeResult = ref<ProbeResult | null>(null)
  const probing = ref(false)
  const probeError = ref('')
  const probeFailure = shallowRef<unknown>(null)
  const uploading = ref(false)
  const saving = ref(false)
  const formError = ref('')
  const formFailure = shallowRef<unknown>(null)
  const formNotice = ref('')
  const activeTab = ref<'scenarios' | 'schedule' | 'more'>('scenarios')
  const expandedId = ref<string | null>(null)
  const canvasScope = ref('')
  const canvasHighlight = ref(false)
  const customResolutionMode = ref(false)
  const fileInputRef = ref<HTMLInputElement | null>(null)
  const sourceInputRef = ref<FocusableInput | null>(null)

  let probeSeq = 0
  let highlightTimer: ReturnType<typeof setTimeout> | null = null

  const scenarioOptions = computed(() => localScenarioOptions(props.catalog.scenarios))

  const scenarioBindingCounts = computed<Record<string, number>>(() => {
    const counts: Record<string, number> = {}
    for (const b of config.value.scenarios) {
      counts[b.scenarioCode] = (counts[b.scenarioCode] ?? 0) + 1
    }
    return counts
  })

  const hasScenarioAlerts = computed(() =>
    config.value.scenarios.some((b) => b.regionMode === 'CUSTOM' && b.regions.length === 0),
  )

  const resolutionKey = computed<string>({
    get: () =>
      customResolutionMode.value ? 'CUSTOM' : resolutionPresetKey(config.value.inferenceResolution),
    set: (val: string) => {
      if (val === 'CUSTOM') {
        customResolutionMode.value = true
        if (!config.value.inferenceResolution) {
          const src = config.value.sourceResolution ?? config.value.referenceFrame
          config.value.inferenceResolution = {
            width: src ? Math.min(7680, Math.max(160, src.width)) : 1280,
            height: src ? Math.min(4320, Math.max(90, src.height)) : 720,
          }
        }
        return
      }
      customResolutionMode.value = false
      const preset = resolutionPresets.find((p) => p.key === val)
      config.value.inferenceResolution = preset?.resolution ? { ...preset.resolution } : null
    },
  })

  const previewResKey = computed<string>({
    get: () => {
      const matched = previewResolutionPresets.find(
        (p) => p.width === config.value.preview.width && p.height === config.value.preview.height,
      )
      return matched ? matched.key : '1280x720'
    },
    set: (val: string) => {
      const matched = previewResolutionPresets.find((p) => p.key === val)
      if (matched) {
        config.value.preview.width = matched.width
        config.value.preview.height = matched.height
      }
    },
  })

  function updateCustomWidth(val: number | null | undefined): void {
    if (val == null) return
    config.value.inferenceResolution = {
      width: Math.min(7680, Math.max(160, Math.round(val))),
      height: config.value.inferenceResolution?.height ?? 720,
    }
  }

  function updateCustomHeight(val: number | null | undefined): void {
    if (val == null) return
    config.value.inferenceResolution = {
      width: config.value.inferenceResolution?.width ?? 1280,
      height: Math.min(4320, Math.max(90, Math.round(val))),
    }
  }

  const sourceReady = computed(() => Boolean(sourceUrl.value.trim() || props.editingTask))
  const isFileSourceMode = computed(
    () =>
      sourceMode.value === 'UPLOAD' ||
      sourceMode.value === 'PATH' ||
      Boolean(props.editingTask && props.editingTask.sourceType === 'FILE' && !sourceUrl.value.trim()),
  )

  const targetScenario = computed(() =>
    config.value.scenarios.find((s) => s.taskScenarioId === canvasScope.value),
  )

  const activeRegions = computed<Region[]>({
    get: () => (targetScenario.value ? targetScenario.value.regions : config.value.defaultRegions),
    set: (next) => {
      if (targetScenario.value) {
        targetScenario.value.regions = next
      } else {
        config.value.defaultRegions = next
      }
    },
  })

  const referenceRegions = computed<Region[]>(() =>
    targetScenario.value && targetScenario.value.regionMode === 'CUSTOM'
      ? config.value.defaultRegions
      : [],
  )

  const scopeOptions = computed(() => {
    const custom = config.value.scenarios.filter(
      (b) => b.regionMode === 'CUSTOM' || b.taskScenarioId === canvasScope.value,
    )
    return [
      { value: '', label: '共用区域' },
      ...custom.map((b) => ({
        value: b.taskScenarioId,
        label: `单独：${scenarioNameOnly(b.scenarioCode)}`,
      })),
    ]
  })

  const canvasReadonlyMessage = computed(() => {
    if (!targetScenario.value) return ''
    if (targetScenario.value.regionMode === 'FULL') {
      return '该场景已设为「全画面」，如需单独框选请先在右侧切换为「单独画区」。'
    }
    if (targetScenario.value.regionMode === 'INHERIT') {
      return '该场景当前跟随「共用区域」，请切回「共用区域」编辑，或切换为「单独画区」。'
    }
    return ''
  })

  function scheduleModeLabel(mode: ScheduleConfig['mode']): string {
    if (mode === 'PATROL') return '定时轮巡'
    if (mode === 'INTERVAL') return '定点巡检'
    return '实时监控'
  }

  function suggestAutoName(): string {
    const rawSrc = sourceUrl.value.trim()
    if (rawSrc && sourceMode.value !== 'RTSP') {
      const filePart = rawSrc.split(/[/\\]/).pop() || ''
      const base = filePart.replace(/\.[^.]+$/, '').trim()
      if (base) return base.slice(0, 128)
    }
    const firstScene = config.value.scenarios[0]
    if (firstScene) {
      return scenarioNameOnly(firstScene.scenarioCode).slice(0, 128)
    }
    return '本地分析任务'
  }

  function triggerCanvasHighlight(): void {
    canvasHighlight.value = true
    if (highlightTimer) clearTimeout(highlightTimer)
    highlightTimer = setTimeout(() => {
      canvasHighlight.value = false
      highlightTimer = null
    }, 900)
  }

  async function runProbe(options?: { silentMissing?: boolean }): Promise<void> {
    const url = sourceUrl.value.trim()
    formFailure.value = null
    if (!url && !props.editingTask) {
      if (!options?.silentMissing) {
        formError.value =
          sourceMode.value === 'UPLOAD'
            ? '请先选择并上传视频文件再抓帧。'
            : '请先填写 RTSP 地址或本地视频文件路径再探测画面。'
      }
      return
    }
    const seq = ++probeSeq
    probing.value = true
    probeError.value = ''
    probeFailure.value = null
    formError.value = ''
    formNotice.value = ''
    try {
      const body = url ? { sourceUrl: url } : { taskId: props.editingTask?.id }
      const res = await requestJson<ProbeResult>('/node/api/local-tasks/probe/', {
        method: 'POST',
        body,
      })
      if (seq !== probeSeq) return
      probeResult.value = res
      if (!res.isFile || (url && !uploadedInfo.value)) {
        activeVideoUrl.value = null
      }
      config.value.referenceFrame = { width: res.width, height: res.height }
      config.value.sourceResolution = { width: res.width, height: res.height }
    } catch (err) {
      if (seq !== probeSeq) return
      probeFailure.value = err
      probeError.value = errorText(err, '无法获取画面，请检查视频源后重试。')
    } finally {
      if (seq === probeSeq) {
        probing.value = false
      }
    }
  }

  watch(
    () => props.editingTask,
    (task) => {
      probeSeq += 1
      probing.value = false
      probeError.value = ''
      probeFailure.value = null
      formError.value = ''
      formFailure.value = null
      formNotice.value = ''
      probeResult.value = null
      uploadedInfo.value = null
      activeTab.value = 'scenarios'
      canvasScope.value = ''
      if (task) {
        name.value = task.name
        autoName.value = false
        sourceMode.value = task.sourceType === 'FILE' ? 'PATH' : 'RTSP'
        sourceUrl.value = ''
        activeVideoUrl.value = task.videoUrl ?? null
        config.value = hydrateLocalConfig(task.config, scenarioOptions.value[0])
        if (!task.videoUrl) {
          void runProbe({ silentMissing: true })
        }
      } else {
        sourceMode.value = 'RTSP'
        sourceUrl.value = ''
        activeVideoUrl.value = null
        config.value = defaultLocalConfig(scenarioOptions.value[0])
        autoName.value = true
        name.value = suggestAutoName()
      }
      customResolutionMode.value = resolutionPresetKey(config.value.inferenceResolution) === 'CUSTOM'
      expandedId.value = null
    },
    { immediate: true },
  )

  watch(
    () => [autoName.value, config.value.scenarios[0]?.scenarioCode, uploadedInfo.value?.fileName] as const,
    ([isAuto]) => {
      if (isAuto) {
        name.value = suggestAutoName()
      }
    },
  )

  watch(sourceMode, (next, prev) => {
    probeError.value = ''
    probeFailure.value = null
    if (prev && next !== prev && next === 'RTSP') {
      activeVideoUrl.value = null
      uploadedInfo.value = null
    }
  })

  watch(
    () => config.value.preview.annotatedMode,
    (mode) => {
      config.value.previewPolicy = mode
    },
  )

  onBeforeUnmount(() => {
    probeSeq += 1
    if (highlightTimer) {
      clearTimeout(highlightTimer)
      highlightTimer = null
    }
  })

  function addScenarioByCode(code?: string): void {
    if (config.value.scenarios.length >= 32) return
    const targetCode = code || scenarioOptions.value[0]
    const nextId = nextBindingId(config.value.scenarios)
    const next = defaultBinding(
      targetCode,
      null,
      config.value.scenarios.length + 1,
      config.value.scenarios,
    )
    next.taskScenarioId = nextId
    config.value.scenarios.push(next)
    expandedId.value = next.taskScenarioId
  }

  function removeBinding(idx: number): void {
    const removed = config.value.scenarios[idx]
    if (!removed) return
    config.value.scenarios.splice(idx, 1)
    if (canvasScope.value === removed.taskScenarioId) {
      canvasScope.value = ''
    }
    if (expandedId.value === removed.taskScenarioId) {
      expandedId.value = null
    }
  }

  function setScenarioRegionMode(
    binding: LocalScenarioBinding,
    mode: LocalScenarioBinding['regionMode'],
  ): void {
    binding.regionMode = mode
    if (mode === 'CUSTOM') {
      canvasScope.value = binding.taskScenarioId
      triggerCanvasHighlight()
    } else if (canvasScope.value === binding.taskScenarioId) {
      canvasScope.value = ''
    }
  }

  function focusScenarioCanvas(binding: LocalScenarioBinding): void {
    canvasScope.value = binding.taskScenarioId
    triggerCanvasHighlight()
  }

  function formatBytes(bytes: number): string {
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  }

  function triggerFileSelect(): void {
    fileInputRef.value?.click()
  }

  function handlePickSource(): void {
    if (sourceMode.value === 'UPLOAD') {
      triggerFileSelect()
      return
    }
    sourceInputRef.value?.focus?.()
  }

  async function handleFilePicked(ev: { target: unknown }): Promise<void> {
    const input = ev.target as HTMLInputElement | null
    const file = input?.files?.[0]
    if (!file) return
    uploading.value = true
    formError.value = ''
    formFailure.value = null
    formNotice.value = ''
    probeError.value = ''
    probeFailure.value = null
    try {
      const res = await uploadFormFile<UploadResponse>('/node/api/local-tasks/upload/', file)
      sourceUrl.value = res.filePath
      activeVideoUrl.value = res.videoUrl ?? null
      uploadedInfo.value = { fileName: res.fileName, sizeBytes: res.sizeBytes }
      if (autoName.value || !name.value.trim()) {
        name.value = res.fileName.replace(/\.[^.]+$/, '').slice(0, 128)
      }
      if (res.probe) {
        probeResult.value = res.probe
        config.value.referenceFrame = { width: res.probe.width, height: res.probe.height }
        config.value.sourceResolution = { width: res.probe.width, height: res.probe.height }
      } else if (res.probeWarning) {
        formNotice.value = '视频已上传，但暂时无法获取参考画面。请重新获取画面或更换视频。'
      }
    } catch (err) {
      formFailure.value = err
      formError.value = errorText(err, '视频上传失败，请检查文件后重试。', 'write')
    } finally {
      uploading.value = false
      if (input) input.value = ''
    }
  }

  async function submit(startImmediately: boolean): Promise<void> {
    formError.value = ''
    formFailure.value = null
    formNotice.value = ''
    if (!name.value.trim()) {
      formError.value = '请填写任务名称。'
      return
    }
    if (!props.editingTask && !sourceUrl.value.trim()) {
      formError.value =
        sourceMode.value === 'UPLOAD' ? '请先上传视频文件。' : '请填写 RTSP 地址或本地视频文件路径。'
      return
    }
    if (!config.value.scenarios.length) {
      formError.value = '请至少添加一个检测场景。'
      return
    }
    const seenBindingIds = new Set<string>()
    for (const s of config.value.scenarios) {
      const bid = s.taskScenarioId.trim()
      if (!bid) {
        formError.value = '存在空的场景绑定编号，请检查检测场景配置。'
        return
      }
      if (seenBindingIds.has(bid)) {
        formError.value = `检测场景绑定编号重复：${bid}，请删除或修改重复场景后重试。`
        return
      }
      seenBindingIds.add(bid)
    }
    saving.value = true
    try {
      const task = props.editingTask
      const { data: res, traceId, status } = await requestJsonWithTrace<SaveResponse>(
        task ? `/node/api/local-tasks/${task.id}/` : '/node/api/local-tasks/',
        {
          method: task ? 'PUT' : 'POST',
          body: {
            ...(task ? { version: task.version } : { startImmediately }),
            name: name.value.trim(),
            sourceUrl: sourceUrl.value.trim(),
            config: config.value,
          },
        },
      )
      if (!res?.item) throw new ApiError(status, 'INVALID_RESPONSE', '', traceId)
      // Saving has succeeded. Report any separate start failure on the list to avoid creating a duplicate.
      const subject = `启动任务 ${res.item.taskId}`
      let notice: TaskNotice | undefined
      if (res.startError) {
        const code = res.startError.code
        const advice = task && code === 'RUNTIME_UNAVAILABLE'
          ? '检测服务暂时无法连接，恢复后会自动应用新设置。'
          : `未能立即启动。${failureAdvice(code)}`
        notice = { error: new ApiError(status, code, '', traceId), subject, text: `任务已保存。${advice}` }
      } else if (task && startImmediately && task.desiredState !== 'RUNNING') {
        try {
          await requestJson(`/node/api/local-tasks/${task.id}/start/`, { method: 'POST' })
        } catch (err) {
          notice = { error: err, subject, text: `任务已保存。${errorText(err, '未能启动，请刷新查看状态。', 'write')}` }
        }
      }
      emit('saved', notice)
      emit('close')
    } catch (err) {
      formFailure.value = err
      formError.value = errorText(err, '任务未能保存，请检查填写的内容。', 'write')
    } finally {
      saving.value = false
    }
  }

  return {
    name,
    autoName,
    sourceMode,
    sourceUrl,
    activeVideoUrl,
    uploadedInfo,
    config,
    probeResult,
    probing,
    probeError,
    probeFailure,
    uploading,
    saving,
    formError,
    formFailure,
    formNotice,
    activeTab,
    expandedId,
    canvasScope,
    canvasHighlight,
    customResolutionMode,
    fileInputRef,
    sourceInputRef,
    scenarioOptions,
    scenarioBindingCounts,
    hasScenarioAlerts,
    resolutionKey,
    previewResKey,
    sourceReady,
    isFileSourceMode,
    activeRegions,
    referenceRegions,
    scopeOptions,
    canvasReadonlyMessage,
    scheduleModeLabel,
    updateCustomWidth,
    updateCustomHeight,
    addScenarioByCode,
    removeBinding,
    setScenarioRegionMode,
    focusScenarioCanvas,
    formatBytes,
    triggerFileSelect,
    handlePickSource,
    handleFilePicked,
    runProbe,
    submit,
  }
}
