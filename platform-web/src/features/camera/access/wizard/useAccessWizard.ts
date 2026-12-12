/** 相机接入向导核心状态机：协调按 IP/平台/流地址接入任务创建、轮询取消与影响确认提交。 */
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import * as api from '../api/api'
import type {
  AccessConnection,
  AccessJob,
  AccessOptions,
  CandidateSelection,
  ImportImpact,
  ImportInput,
  ImportResult,
} from '../api/types'
import { usePageScope } from '../../../../composables/usePageScope'
import { sessionState } from '../../../../session/state'
import { formError, isRequestRejected as rejected, useCreateRequest } from '../../model/forms'
import {
  type DeviceConnectionPreset,
  connectionError,
  connectionInput,
  initialSelections,
  newConnection,
} from '../model/form'
import { getPlatformConnection, platformSourceInput } from '../../model/platformConnection'
import { createSource } from '../../source/api/api'
import type { SourceCreate } from '../../source/api/types'

export type AccessMode = 'device' | 'platform' | 'stream'
export type AccessEntry = AccessMode | 'scan'
export interface ExistingCameraTarget {
  cameraId?: string
  version?: string
  name: string
  deviceId: string
  deviceVersion: string
}
export function useAccessWizard(
  close: () => void,
  mode: AccessMode = 'device',
  initial?: { sourceId: string; sourceVersion: string; method?: string },
  target?: ExistingCameraTarget,
  preset?: DeviceConnectionPreset,
  keepDeviceDraft = false,
) {
  const captureScope = usePageScope()
  const options = ref<AccessOptions | null>(null),
    connection = ref(newConnection(mode === 'platform' ? 'https' : 'http')),
    job = ref<AccessJob | null>(null)
  const jobId = ref<string | null>(null),
    selections = ref<CandidateSelection[]>([]),
    groupId = ref<string | null>(null)
  const impact = ref<ImportImpact | null>(null),
    result = ref<ImportResult | null>(null),
    error = ref<unknown>(null)
  const confirmedInput = shallowRef<ImportInput | null>(null)
  const loading = ref(true),
    busy = ref(false),
    refreshing = ref(false),
    paused = ref(false)
  const creation = useCreateRequest<{ connection: AccessConnection }>()
  const importing = useCreateRequest<ImportInput & { confirmation: string }>()
  const saving = useCreateRequest<Omit<SourceCreate, 'clientRequestId'>>()
  const platformConnection = ref<AccessConnection | null>(null)
  const region = ref<{ indexCode: string; name: string } | null>(null)
  const includeSubRegions = ref(false)
  const createFrozen = computed(() => !!creation.pending.value || !!saving.pending.value)
  const importFrozen = computed(() => !!importing.pending.value)
  const running = computed(
    () =>
      !!jobId.value &&
      (!job.value || job.value.status === 'QUEUED' || job.value.status === 'RUNNING'),
  )
  const selectable = computed(
    () =>
      !!job.value &&
      job.value.kind !== 'BULK_IMPORT' &&
      ['SUCCEEDED', 'PARTIAL'].includes(job.value.status) &&
      !result.value,
  )
  const step = computed(() => (result.value ? 3 : impact.value ? 2 : jobId.value ? 1 : 0))
  let timer: ReturnType<typeof setTimeout> | undefined,
    reads = 0,
    sequence = 0
  const pageNumber = ref(1),
    accumulatedIds = ref<string[]>([])
  let savedConnection: AccessConnection | null = null
  let cancelBeforeRead: string | null = null
  let keepJobRunning = false
  let ownerEpoch = sessionState.epoch
  const stopPolling = () => {
    if (timer) clearTimeout(timer)
    timer = undefined
  }
  function clearJob() {
    sequence++
    stopPolling()
    refreshing.value = false
    paused.value = false
    jobId.value = null
    job.value = null
    selections.value = []
    result.value = null
    impact.value = null
    confirmedInput.value = null
  }
  function acceptImport(value: ImportResult) {
    connection.value.password = ''
    connection.value.username = ''
    result.value = value
    impact.value = null
    confirmedInput.value = null
    accumulatedIds.value = [
      ...new Set([...accumulatedIds.value, ...value.cameras.map((camera) => camera.channelId)]),
    ]
    if (value.sourceId && value.sourceVersion)
      savedConnection = {
        ...savedConnection,
        method: job.value!.method,
        sourceId: value.sourceId,
        sourceVersion: value.sourceVersion,
      }
    importing.reset()
  }
  async function loadOptions() {
    const active = captureScope()
    loading.value = true
    error.value = null
    try {
      const value = await api.getAccessOptions()
      if (!active()) return
      const allowed = value.adapters
        .filter((adapter) => {
          if (mode === 'device') return adapter.category === 'DEVICE' && adapter.discover
          if (mode === 'platform') return adapter.category === 'PLATFORM' && adapter.discover
          return (adapter.category === 'RTSP' || adapter.category === 'STREAM') && adapter.resolve
        })
        .map((adapter) => adapter.type)
      if (mode === 'device' && value.methods.includes('AUTO')) allowed.unshift('AUTO')
      options.value = { ...value, methods: allowed }
      connection.value.method =
        mode === 'stream' && allowed.includes('RTSP') ? 'RTSP' : (allowed[0] ?? '')
      if (keepDeviceDraft && !value.ready) connection.value.method = 'AUTO'
      if (preset) Object.assign(connection.value, preset)
      if (initial)
        Object.assign(connection.value, {
          reuse: true,
          sourceId: initial.sourceId,
          sourceVersion: initial.sourceVersion,
          method: initial.method ?? connection.value.method,
        })
    } catch (cause) {
      if (active()) error.value = cause
    } finally {
      if (active()) loading.value = false
    }
  }
  async function refreshJob() {
    if (!jobId.value || refreshing.value) return
    stopPolling()
    const active = captureScope(),
      current = sequence
    refreshing.value = true
    paused.value = false
    error.value = null
    try {
      const value = await api.getAccessJob(jobId.value)
      if (!active() || current !== sequence) return
      if (
        value.jobId !== jobId.value ||
        (mode === 'platform' && value.page && value.page.pageNumber !== pageNumber.value)
      )
        throw formError('返回的接入任务或目录页与请求不一致，请刷新状态。')
      const received = !job.value || ['QUEUED', 'RUNNING'].includes(job.value.status)
      job.value = value
      if (keepDeviceDraft && value.diagnostic?.reasonCode === 'AUTHENTICATION_FAILED') {
        connection.value.password = ''
      }
      if (value.result) acceptImport(value.result)
      if (received && (value.status === 'SUCCEEDED' || value.status === 'PARTIAL'))
        selections.value = target || mode === 'platform' ? [] : initialSelections(value.candidates)
      if (value.status === 'QUEUED' || value.status === 'RUNNING') {
        if (++reads < 180)
          timer = setTimeout(() => {
            if (active() && current === sequence) void refreshJob()
          }, 2000)
        else paused.value = true
      }
    } catch (cause) {
      if (active() && current === sequence) {
        error.value = cause
        paused.value = true
      }
    } finally {
      if (active() && current === sequence) refreshing.value = false
    }
  }
  async function start() {
    if (busy.value || !options.value?.ready) return
    if (mode === 'platform' && !region.value) {
      await preparePlatform()
      return
    }
    error.value = null
    if (!options.value?.methods.includes(connection.value.method)) {
      error.value = formError('此平台预设尚未适配，暂不能读取目录。')
      return
    }
    const adapter = options.value.adapters?.find((item) => item.type === connection.value.method)
    const message =
      createFrozen.value || savedConnection ? '' : connectionError(connection.value, adapter)
    if (message) {
      error.value = formError(message)
      return
    }
    const active = captureScope()
    busy.value = true
    try {
      if (cancelBeforeRead) {
        await api.cancelAccessJob(cancelBeforeRead)
        if (!active()) return
        cancelBeforeRead = null
      }
      const base = savedConnection ?? connectionInput(connection.value, adapter)
      const command = {
        ...base,
        ...(mode === 'platform'
          ? {
              pageNumber: pageNumber.value,
              pageSize: 100,
              regionIndexCode: region.value!.indexCode,
              includeSubRegions: includeSubRegions.value,
            }
          : {}),
      }
      const captured = creation.capture({ connection: command })
      const created = await api.createAccessJob(captured)
      if (!active()) return
      clearJob()
      savedConnection = mode === 'platform' ? base : null
      pageNumber.value = captured.connection.pageNumber ?? 1
      ownerEpoch = sessionState.epoch
      jobId.value = created.jobId
      keepJobRunning = false
      creation.reset()
      if (!keepDeviceDraft) {
        connection.value.password = ''
        connection.value.username = ''
      }
      connection.value.rtspUrls = ['']
      reads = 0
      await refreshJob()
    } catch (cause) {
      if (active()) {
        error.value = cause
        if (rejected(cause)) creation.reset()
      }
    } finally {
      if (active()) busy.value = false
    }
  }
  async function cancelAndReset(shouldClose = false) {
    if (busy.value || importFrozen.value) return
    const active = captureScope()
    busy.value = true
    stopPolling()
    try {
      const id = cancelBeforeRead ?? jobId.value
      if (id && !result.value) await api.cancelAccessJob(id)
      if (!active()) return
      clearJob()
      cancelBeforeRead = null
      creation.reset()
      savedConnection = null
      platformConnection.value = null
      region.value = null
      includeSubRegions.value = false
      saving.reset()
      pageNumber.value = 1
      error.value = null
      if (shouldClose) close()
    } catch (cause) {
      if (active()) {
        error.value = cause
        if (shouldClose) close()
      }
    } finally {
      if (active()) busy.value = false
    }
  }
  function input(): ImportInput {
    return {
      version: job.value!.version,
      selections: structuredClone(
        selections.value.map(({ defaultProfileId, ...selection }) => ({
          ...selection,
          profileIds: [...selection.profileIds],
          ...(defaultProfileId ? { defaultProfileId } : {}),
        })),
      ),
      ...(!target && groupId.value ? { groupId: groupId.value } : {}),
      ...(target
        ? {
            targetDeviceId: target.deviceId,
            targetDeviceVersion: target.deviceVersion,
            ...(target.cameraId
              ? { targetChannelId: target.cameraId, targetChannelVersion: target.version }
              : {}),
          }
        : {}),
    }
  }
  async function preview() {
    if (busy.value || !selectable.value || !jobId.value) return
    error.value = null
    if (target && selections.value.length !== 1) {
      error.value = formError(
        '请选择一个与当前设备对应的通道。多通道设备请分别核对，不能全部绑定到同一相机。',
      )
      return
    }
    if (
      !selections.value.length ||
      selections.value.some(
        (selection) =>
          !!selection.defaultProfileId &&
          !selection.profileIds.includes(selection.defaultProfileId),
      )
    ) {
      error.value = formError('请选择需要登记的通道；如指定默认码流，必须选择已勾选的码流。')
      return
    }
    const active = captureScope()
    busy.value = true
    try {
      const command = input()
      const value = await api.previewImport(jobId.value, command)
      if (active()) {
        if (value.unresolvedCount > 0) {
          error.value = formError(
            `有 ${value.unresolvedCount} 路通道缺少设备归属，请绑定到已有设备后重新确认。`,
          )
          return
        }
        impact.value = value
        confirmedInput.value = command
      }
    } catch (cause) {
      if (active()) error.value = cause
    } finally {
      if (active()) busy.value = false
    }
  }
  async function confirmImport() {
    if (busy.value || !impact.value || !confirmedInput.value || !jobId.value) return
    const active = captureScope()
    busy.value = true
    error.value = null
    try {
      const value = await api.importCandidates(
        jobId.value,
        importing.capture({ ...confirmedInput.value, confirmation: impact.value.confirmation }),
      )
      if (!active()) return
      acceptImport(value)
    } catch (cause) {
      if (active()) {
        error.value = cause
        if (rejected(cause)) {
          importing.reset()
          impact.value = null
          confirmedInput.value = null
        }
      }
    } finally {
      if (active()) busy.value = false
    }
  }
  async function changePage(
    next: number,
    selected = region.value,
    descendants = includeSubRegions.value,
  ) {
    if (
      busy.value ||
      running.value ||
      createFrozen.value ||
      importFrozen.value ||
      next < 1 ||
      !selected
    )
      return
    // 切换目录时先撤下旧候选和确认信息。取消超时后只保留待重试的作业 ID。
    if (jobId.value && !result.value) cancelBeforeRead = jobId.value
    clearJob()
    region.value = selected
    includeSubRegions.value = descendants
    pageNumber.value = next
    await start()
  }
  function reviseSelection() {
    if (importFrozen.value || busy.value) return
    impact.value = null
    confirmedInput.value = null
    error.value = null
  }
  async function preparePlatform() {
    const adapter = options.value?.adapters.find((item) => item.type === connection.value.method)
    const config = getPlatformConnection(connection.value.method)
    if (!config) {
      error.value = formError('此平台预设尚未适配，暂不能读取目录。')
      return
    }
    const message = saving.pending.value ? '' : connectionError(connection.value, adapter)
    if (message) {
      error.value = formError(message)
      return
    }
    const active = captureScope()
    busy.value = true
    error.value = null
    try {
      let saved: AccessConnection
      if (connection.value.reuse) saved = connectionInput(connection.value, adapter)
      else {
        const command = saving.capture(platformSourceInput(connection.value, config))
        const source = await createSource(command)
        saved = {
          method: command.adapterType,
          sourceId: source.sourceId,
          sourceVersion: source.version,
        }
      }
      if (!active()) return
      saving.reset()
      savedConnection = saved
      platformConnection.value = saved
      Object.assign(connection.value, {
        reuse: true,
        sourceId: saved.sourceId,
        sourceVersion: saved.sourceVersion,
        username: '',
        password: '',
      })
    } catch (cause) {
      if (active()) {
        error.value = cause
        if (rejected(cause)) saving.reset()
      }
    } finally {
      if (active()) busy.value = false
    }
  }
  async function selectRegion(value: { indexCode: string; name: string }) {
    await changePage(1, value)
  }
  function detachJob() {
    keepJobRunning = true
  }
  async function restartFromSource(value: AccessJob) {
    if (busy.value || !value.sourceId || !value.sourceVersion) return
    clearJob()
    creation.reset()
    importing.reset()
    saving.reset()
    savedConnection = null
    platformConnection.value = null
    region.value = null
    includeSubRegions.value = false
    pageNumber.value = 1
    groupId.value = value.bulk?.groupId ?? null
    Object.assign(connection.value, {
      method: value.method,
      reuse: true,
      sourceId: value.sourceId,
      sourceVersion: value.sourceVersion,
    })
    await start()
  }
  onMounted(loadOptions)
  onBeforeUnmount(() => {
    sequence++
    stopPolling()
    connection.value.password = ''
    connection.value.username = ''
    connection.value.rtspUrls = ['']
    savedConnection = null
    platformConnection.value = null
    creation.reset()
    importing.reset()
    saving.reset()
    const id = cancelBeforeRead ?? jobId.value
    if (
      id &&
      !keepJobRunning &&
      job.value?.kind !== 'BULK_IMPORT' &&
      !result.value &&
      sessionState.epoch === ownerEpoch
    )
      void api.cancelAccessJob(id).catch(() => {
        /* The bounded server job also expires. */
      })
  })
  return {
    pageNumber,
    platformConnection,
    region,
    includeSubRegions,
    selectRegion,
    accumulatedIds,
    changePage,
    options,
    connection,
    job,
    jobId,
    selections,
    groupId,
    impact,
    result,
    error,
    loading,
    busy,
    refreshing,
    paused,
    createFrozen,
    importFrozen,
    running,
    selectable,
    step,
    loadOptions,
    refreshJob,
    start,
    cancelAndReset,
    preview,
    confirmImport,
    reviseSelection,
    restartFromSource,
    detachJob,
  }
}
