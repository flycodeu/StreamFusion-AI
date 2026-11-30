import { computed, nextTick, ref, type Ref } from 'vue'
import {
  inspectPlanTargets,
  type PlanTarget,
  type TargetScope,
  type TargetSelection,
} from '../../api/camera-status/planTargets'
import type { StatusPlan } from '../../api/camera-status/plans'

export type PatrolScopeMode = 'PAGE' | 'ALL' | 'PLAN' | 'GROUPS'

export function usePlanTargets(options: {
  initialDeviceIds: string[]
  capture: () => () => boolean
  isLocked: () => boolean
}) {
  const scope = ref<PatrolScopeMode>(options.initialDeviceIds.length ? 'PAGE' : 'GROUPS')
  const selectedKeys = ref([...new Set(options.initialDeviceIds)])
  const selectedGroups = ref<string[]>([])
  const targetSelections = ref<TargetSelection[]>([])
  const reusedPlan: Ref<StatusPlan | null> = ref(null)
  const targets = ref<PlanTarget[]>([])
  const totalCount = ref<number | null>(null)
  const limitExceeded = ref(false)
  const inspecting = ref(false)
  const inspectionError = ref<unknown>(null)
  let inspectionId = 0

  const eligibleKeys = computed(() =>
    targets.value.filter((target) => !target.reasonCode).map((target) => target.deviceId),
  )
  const blockedTargets = computed(() => targets.value.filter((target) => target.reasonCode))
  const selectedCount = computed(() =>
    scope.value === 'PAGE'
      ? selectedKeys.value.length
      : scope.value === 'GROUPS' && !selectedGroups.value.length
        ? 0
        : inspecting.value || inspectionError.value || limitExceeded.value
          ? null
          : targets.value.length,
  )

  async function inspectTargets(): Promise<boolean> {
    const active = options.capture()
    const requestId = ++inspectionId
    inspecting.value = true
    inspectionError.value = null
    limitExceeded.value = false
    if (scope.value === 'GROUPS' && !selectedGroups.value.length) {
      inspecting.value = false
      return false
    }
    try {
      const query: TargetScope =
        scope.value === 'GROUPS'
          ? { scope: 'GROUPS', groupIds: [...selectedGroups.value] }
          : scope.value === 'ALL'
            ? { scope: 'ALL' }
            : scope.value === 'PLAN' && reusedPlan.value
              ? { scope: 'PLAN', planId: reusedPlan.value.planId }
              : { scope: 'PAGE', deviceIds: [...selectedKeys.value] }
      const result = await inspectPlanTargets({
        ...query,
        ...(targetSelections.value.length ? { targetSelections: [...targetSelections.value] } : {}),
      })
      if (active() && requestId === inspectionId) {
        totalCount.value = result.totalCount ?? null
        targets.value = result.targets
        limitExceeded.value = result.limitExceeded
      }
    } catch (cause) {
      if (active() && requestId === inspectionId) inspectionError.value = cause
    } finally {
      if (active() && requestId === inspectionId) inspecting.value = false
    }
    return (
      requestId === inspectionId &&
      !inspectionError.value &&
      !limitExceeded.value &&
      eligibleKeys.value.length > 0
    )
  }

  function changeScope() {
    targetSelections.value = []
    ++inspectionId
    inspectionError.value = null
    inspecting.value = false
    limitExceeded.value = false
    if (
      (scope.value === 'PAGE' && !selectedKeys.value.length) ||
      (scope.value === 'GROUPS' && !selectedGroups.value.length)
    )
      targets.value = []
  }

  async function selectedChanged() {
    changeScope()
    await nextTick()
    if (scope.value === 'PAGE' && selectedKeys.value.length) await inspectTargets()
  }

  function updateSelectedKeys(keys: string[]) {
    selectedKeys.value = keys
    void selectedChanged()
  }

  function selectManualKeys(keys: string[]) {
    selectedKeys.value = keys
    selectedGroups.value = []
    scope.value = 'PAGE'
    void selectedChanged()
  }

  async function setTargetSelection(selection: TargetSelection) {
    if (options.isLocked() || inspecting.value) return
    targetSelections.value = [
      ...targetSelections.value.filter((item) => item.deviceId !== selection.deviceId),
      selection,
    ]
    await inspectTargets()
  }

  async function selectGroups(keys: string[]) {
    if (options.isLocked()) return
    selectedGroups.value = keys
    selectedKeys.value = []
    scope.value = 'GROUPS'
    changeScope()
    if (keys.length) await inspectTargets()
  }

  async function selectAll() {
    if (options.isLocked()) return
    selectedKeys.value = []
    selectedGroups.value = []
    scope.value = 'ALL'
    changeScope()
    await inspectTargets()
  }

  async function applyPlanScope(plan: StatusPlan) {
    targetSelections.value = []
    reusedPlan.value = plan
    selectedGroups.value = []
    scope.value = 'PLAN'
    await inspectTargets()
  }

  return {
    scope,
    selectedKeys,
    selectedGroups,
    targetSelections,
    reusedPlan,
    targets,
    totalCount,
    limitExceeded,
    inspecting,
    inspectionError,
    eligibleKeys,
    blockedTargets,
    selectedCount,
    inspectTargets,
    updateSelectedKeys,
    selectManualKeys,
    setTargetSelection,
    selectGroups,
    selectAll,
    applyPlanScope,
  }
}
