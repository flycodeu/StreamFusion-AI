import { computed, ref, watch } from 'vue'
import { errorText, requestJson, uploadFormFile } from '../../api/client'
import {
  defaultBinding,
  defaultLocalConfig,
  hydrateLocalConfig,
  nextBindingId,
  previewResolutionPresets,
  resolutionPresetKey,
  resolutionPresets,
  type CatalogResponse,
  type LocalScenarioBinding,
  type LocalTaskConfig,
  type LocalTaskItem,
  type ProbeResult,
  type Region,
} from './localTypes'

interface UploadResponse {
  filePath: string
  fileName: string
  sizeBytes: number
  videoUrl?: string | null
  probe: ProbeResult | null
  probeWarning?: string | null
}

export function useLocalTaskForm(
  props: { editingTask: LocalTaskItem | null; catalog: CatalogResponse },
  emit: { (e: 'close'): void; (e: 'saved'): void },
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
  const uploading = ref(false)
  const saving = ref(false)
  const formError = ref('')
  const formNotice = ref('')
  const activeTab = ref<'scenarios' | 'schedule' | 'more'>('scenarios')
  const expandedId = ref<string | null>(null)
  const canvasScope = ref('')
  const customResolutionMode = ref(false)
  const fileInputRef = ref<HTMLInputElement | null>(null)

  const scenarioOptions = computed(() =>
    props.catalog.scenarios.length
      ? props.catalog.scenarios
      : ['helmet_missing', 'fire_detect', 'smoke_detect', 'fire_smoke'],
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
        label: `单独：${b.scenarioName || b.scenarioCode}`,
      })),
    ]
  })

  const canvasReadonlyMessage = computed(() => {
    if (!targetScenario.value) return ''
    if (targetScenario.value.regionMode === 'FULL') {
      return '该场景已设为「全画面检测」，如需单独框选请先在右侧切换为「单独画区」。'
    }
    if (targetScenario.value.regionMode === 'INHERIT') {
      return '该场景当前跟随「共用区域」，请切回「共用区域」编辑，或切换为「单独画区」。'
    }
    return ''
  })

  function suggestAutoName(): string {
    const rawSrc = sourceUrl.value.trim()
    if (rawSrc && sourceMode.value !== 'RTSP') {
      const filePart = rawSrc.split(/[/\\]/).pop() || ''
      const base = filePart.replace(/\.[^.]+$/, '').trim()
      if (base) return base.slice(0, 128)
    }
    const firstScene = config.value.scenarios[0]
    if (firstScene) {
      return (firstScene.scenarioName || firstScene.scenarioCode).slice(0, 128)
    }
    return '本地分析任务'
  }

  watch(
    () => props.editingTask,
    (task) => {
      formError.value = ''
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
      } else {
        sourceMode.value = 'RTSP'
        sourceUrl.value = ''
        activeVideoUrl.value = null
        config.value = defaultLocalConfig(scenarioOptions.value[0])
        autoName.value = true
        name.value = suggestAutoName()
      }
      customResolutionMode.value = resolutionPresetKey(config.value.inferenceResolution) === 'CUSTOM'
      expandedId.value = config.value.scenarios[0]?.taskScenarioId ?? null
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

  watch(
    () => config.value.preview.annotatedMode,
    (mode) => {
      config.value.previewPolicy = mode
    },
  )

  function addBinding(): void {
    if (config.value.scenarios.length >= 32) return
    const nextId = nextBindingId(config.value.scenarios)
    const next = defaultBinding(
      scenarioOptions.value[0] ?? 'helmet_missing',
      null,
      config.value.scenarios.length + 1,
      config.value.scenarios,
    )
    next.taskScenarioId = nextId
    config.value.scenarios.push(next)
    expandedId.value = next.taskScenarioId
  }

  function removeBinding(idx: number): void {
    if (config.value.scenarios.length <= 1) return
    const removed = config.value.scenarios[idx]
    config.value.scenarios.splice(idx, 1)
    if (canvasScope.value === removed.taskScenarioId) {
      canvasScope.value = ''
    }
    if (expandedId.value === removed.taskScenarioId) {
      expandedId.value = config.value.scenarios[0]?.taskScenarioId ?? null
    }
  }

  function setScenarioRegionMode(
    binding: LocalScenarioBinding,
    mode: LocalScenarioBinding['regionMode'],
  ): void {
    binding.regionMode = mode
    if (mode === 'CUSTOM') {
      canvasScope.value = binding.taskScenarioId
    } else if (canvasScope.value === binding.taskScenarioId) {
      canvasScope.value = ''
    }
  }

  function formatBytes(bytes: number): string {
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  }

  function triggerFileSelect(): void {
    fileInputRef.value?.click()
  }

  async function handleFilePicked(ev: { target: unknown }): Promise<void> {
    const input = ev.target as HTMLInputElement | null
    const file = input?.files?.[0]
    if (!file) return
    uploading.value = true
    formError.value = ''
    formNotice.value = ''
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
        formNotice.value = res.probeWarning
      }
    } catch (err) {
      formError.value = errorText(err, '视频上传失败')
    } finally {
      uploading.value = false
      if (input) input.value = ''
    }
  }

  async function runProbe(): Promise<void> {
    const url = sourceUrl.value.trim()
    if (!url && !props.editingTask) {
      formError.value =
        sourceMode.value === 'UPLOAD'
          ? '请先选择并上传视频文件再抓帧。'
          : '请先填写 RTSP 地址或本地视频文件路径再测试。'
      return
    }
    probing.value = true
    formError.value = ''
    formNotice.value = ''
    try {
      const body = url ? { sourceUrl: url } : { taskId: props.editingTask?.id }
      const res = await requestJson<ProbeResult>('/node/api/local-tasks/probe/', {
        method: 'POST',
        body,
      })
      probeResult.value = res
      config.value.referenceFrame = { width: res.width, height: res.height }
      config.value.sourceResolution = { width: res.width, height: res.height }
    } catch (err) {
      formError.value = errorText(err, '视频源探测失败')
    } finally {
      probing.value = false
    }
  }

  function handleCanvasCapture(payload: { dataUrl: string; width: number; height: number }): void {
    probeResult.value = {
      width: payload.width,
      height: payload.height,
      codec: probeResult.value?.codec ?? 'video',
      fps: probeResult.value?.fps ?? null,
      isFile: true,
      imageDataUrl: payload.dataUrl,
    }
    config.value.referenceFrame = { width: payload.width, height: payload.height }
    config.value.sourceResolution = { width: payload.width, height: payload.height }
  }

  async function submit(startImmediately: boolean): Promise<void> {
    formError.value = ''
    if (!name.value.trim()) {
      formError.value = '请填写任务名称。'
      return
    }
    if (!props.editingTask && !sourceUrl.value.trim()) {
      formError.value =
        sourceMode.value === 'UPLOAD' ? '请先上传视频文件。' : '请填写 RTSP 地址或本地视频文件路径。'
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
      if (props.editingTask) {
        const res = await requestJson<{ startError?: { message: string } }>(
          `/node/api/local-tasks/${props.editingTask.id}/`,
          {
            method: 'PUT',
            body: {
              name: name.value.trim(),
              sourceUrl: sourceUrl.value.trim(),
              config: config.value,
            },
          },
        )
        if (startImmediately && props.editingTask.desiredState !== 'RUNNING') {
          await requestJson(`/node/api/local-tasks/${props.editingTask.id}/start/`, {
            method: 'POST',
          })
        } else if (res.startError) {
          formNotice.value = `配置已保存，但未能重新启动：${res.startError.message}`
          emit('saved')
          return
        }
      } else {
        const res = await requestJson<{ startError?: { message: string } }>('/node/api/local-tasks/', {
          method: 'POST',
          body: {
            name: name.value.trim(),
            sourceUrl: sourceUrl.value.trim(),
            config: config.value,
            startImmediately,
          },
        })
        if (res.startError) {
          formNotice.value = `任务已保存，但未能立即启动：${res.startError.message}`
          emit('saved')
          return
        }
      }
      emit('saved')
      emit('close')
    } catch (err) {
      formError.value = errorText(err, '保存本地任务失败')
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
    uploading,
    saving,
    formError,
    formNotice,
    activeTab,
    expandedId,
    canvasScope,
    customResolutionMode,
    fileInputRef,
    scenarioOptions,
    resolutionKey,
    previewResKey,
    sourceReady,
    isFileSourceMode,
    activeRegions,
    referenceRegions,
    scopeOptions,
    canvasReadonlyMessage,
    updateCustomWidth,
    updateCustomHeight,
    addBinding,
    removeBinding,
    setScenarioRegionMode,
    formatBytes,
    triggerFileSelect,
    handleFilePicked,
    runProbe,
    handleCanvasCapture,
    submit,
  }
}
