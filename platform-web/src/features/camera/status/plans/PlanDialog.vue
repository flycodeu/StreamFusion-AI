<script setup lang="ts">
import { computed, onActivated, onDeactivated, onMounted, onScopeDispose, ref } from 'vue'
import { ElButton, ElDialog, ElMessageBox, ElTabPane, ElTabs } from 'element-plus'
import {
  createStatusPlan,
  deleteStatusPlan,
  getStatusPlans,
  resumeStatusPlan,
  stopStatusPlan,
  type StatusPlan,
  type StatusPlanInput,
} from '../api/plans'
import { getGroupTree } from '../../groups/api/api'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { usePageScope } from '../../../../composables/usePageScope'
import { ApiRequestError } from '../../../../lib/http/error'
import { groupTree, type GroupNode } from '../../groups/tree'
import PlanCreateWizard from './PlanCreateWizard.vue'
import PlanTaskList from './PlanTaskList.vue'
import { usePlanTargets } from './usePlanTargets'
import './patrol-dialog.css'

const props = withDefaults(defineProps<{ deviceIds?: string[] }>(), { deviceIds: () => [] })
const emit = defineEmits<{ close: []; changed: [] }>()

const capture = usePageScope()
const tab = ref('create')
const step = ref(0)
const taskName = ref(defaultTaskName())
const nameTouched = ref(false)
const taskState = ref('ALL')
const taskSearch = ref('')
const reportPlanId = ref<string | null>(null)
const pickerBusy = ref(false)
const navigationBusy = ref(false)
const groupNodes = ref<GroupNode[]>([])
const groupError = ref<unknown>(null)
const layer = ref<'CONTROL' | 'MEDIA'>('CONTROL')
const checkVideo = ref(false)
const dispatchMode = ref<'POLLING' | 'PARALLEL'>('POLLING')
const parallelism = ref(1)
const interval = ref(60)
const hours = ref(24)
const wizardRef = ref<InstanceType<typeof PlanCreateWizard> | null>(null)

const plans = ref<StatusPlan[]>([])
const busy = ref(false)
const loading = ref(false)
const error = ref<unknown>(null)
const pending = ref<StatusPlanInput | null>(null)
const errorOperation = ref<'load' | 'create' | 'stop' | 'resume' | 'delete'>('load')
const now = ref(Date.now())
const pollPaused = ref(false)
let clockOffset = 0
let nextRefresh = 0
let failures = 0
let readRevision = 0
let pageActive = true
let timer: ReturnType<typeof globalThis.setInterval> | undefined

const {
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
} = usePlanTargets({
  initialDeviceIds: props.deviceIds,
  capture,
  isLocked: () => busy.value || !!pending.value,
})

function defaultTaskName() {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date())
  return `巡检任务_${['year', 'month', 'day'].map((key) => parts.find((part) => part.type === key)?.value).join('')}`
}

function planTitle(plan: StatusPlan) {
  return plan.name?.trim() || `巡检任务 #${plan.planId.slice(-4)}`
}

const nameError = computed(() =>
  !taskName.value.trim()
    ? '请输入任务名称'
    : [...taskName.value.trim()].length > 80
      ? '任务名称不能超过 80 个字符'
      : '',
)

const canCreate = computed(
  () =>
    !nameError.value &&
    !pickerBusy.value &&
    !inspecting.value &&
    !inspectionError.value &&
    !limitExceeded.value &&
    eligibleKeys.value.length > 0 &&
    hours.value * 60 >= interval.value,
)

const planErrorAdvice = computed(() => {
  if (!(error.value instanceof ApiRequestError)) return undefined
  if (error.value.status === 429 && ['create', 'resume'].includes(errorOperation.value))
    return '巡检容量已满，请减少目标、增大检测间隔，或停止不需要的任务。'
  if (error.value.status !== 409) return undefined
  if (errorOperation.value === 'delete') return '任务状态已变化，请刷新后重试删除。'
  if (errorOperation.value === 'stop') return '任务状态已变化，请刷新任务后确认是否仍需停止。'
  if (errorOperation.value === 'resume') return '任务已到期或配置已变化，请刷新任务并核对目标。'
  if (errorOperation.value !== 'create') return undefined
  return '检测配置或授权已变化，请重新核对目标后启动。'
})

async function reuse(plan: StatusPlan) {
  if (busy.value || pending.value || pickerBusy.value) return
  taskName.value = defaultTaskName()
  nameTouched.value = false
  tab.value = 'create'
  step.value = 0
  interval.value = plan.intervalMinutes
  hours.value = Math.max(
    1,
    Math.min(168, Math.round((Date.parse(plan.endAt) - Date.parse(plan.startAt)) / 3_600_000)),
  )
  layer.value = plan.layer
  checkVideo.value = plan.checkVideo === true
  dispatchMode.value = plan.dispatchMode
  parallelism.value = plan.parallelism
  await applyPlanScope(plan)
  wizardRef.value?.scrollToTop()
}

async function nextStep() {
  if (busy.value || pending.value || navigationBusy.value || pickerBusy.value) return
  const requiresInspection = step.value === 0
  if (requiresInspection) navigationBusy.value = true
  try {
    if (requiresInspection) {
      nameTouched.value = true
      if (nameError.value) return
      if (scope.value === 'PAGE' && !selectedKeys.value.length) return
      if (scope.value === 'GROUPS' && !selectedGroups.value.length) return
      if (!(await inspectTargets())) return
    }
    step.value = Math.min(3, step.value + 1)
  } finally {
    if (requiresInspection) navigationBusy.value = false
  }
}

async function load(silent = false) {
  if (loading.value) return
  const active = capture()
  const current = ++readRevision
  loading.value = true
  if (!silent) {
    error.value = null
    failures = 0
    pollPaused.value = false
  }
  try {
    const result = await getStatusPlans()
    if (active() && current === readRevision) {
      plans.value = result
      const serverNow = result.find((plan) => plan.serverNow)?.serverNow
      clockOffset = serverNow ? Date.parse(serverNow) - Date.now() : 0
      now.value = Date.now() + clockOffset
      failures = 0
      if (errorOperation.value === 'load') error.value = null
    }
  } catch (cause) {
    if (active() && current === readRevision) {
      if (!error.value || errorOperation.value === 'load') {
        error.value = cause
        errorOperation.value = 'load'
      }
      if (++failures >= 3) pollPaused.value = true
    }
  } finally {
    if (active() && current === readRevision) {
      loading.value = false
      nextRefresh = Date.now() + 30_000
    }
  }
}

function invalidateRead() {
  ++readRevision
  loading.value = false
}

async function create() {
  if (step.value !== 3 || busy.value || !canCreate.value) return
  const active = capture()
  pending.value ??= {
    clientRequestId: `${Date.now()}-${crypto.randomUUID()}`,
    name: taskName.value.trim(),
    deviceIds: [...eligibleKeys.value],
    intervalMinutes: interval.value,
    durationHours: hours.value,
    layer: layer.value,
    checkVideo: checkVideo.value,
    dispatchMode: dispatchMode.value,
    parallelism:
      layer.value === 'MEDIA' || checkVideo.value || dispatchMode.value === 'POLLING'
        ? 1
        : parallelism.value,
    ...(targetSelections.value.length
      ? {
          targetSelections: targetSelections.value.filter((item) =>
            eligibleKeys.value.includes(item.deviceId),
          ),
        }
      : {}),
    ...(scope.value === 'GROUPS' ? { groupIds: [...selectedGroups.value] } : {}),
    ...(scope.value === 'PLAN' ? { planId: reusedPlan.value!.planId } : {}),
  }
  invalidateRead()
  busy.value = true
  error.value = null
  errorOperation.value = 'create'
  try {
    await createStatusPlan(pending.value)
    if (!active()) return
    pending.value = null
    taskState.value = 'ALL'
    taskSearch.value = ''
    emit('changed')
    await load()
    tab.value = 'tasks'
    step.value = 0
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (
        cause instanceof ApiRequestError &&
        cause.status &&
        cause.status >= 400 &&
        cause.status < 500 &&
        cause.code !== 'INVALID_RESPONSE'
      )
        pending.value = null
      if (cause instanceof ApiRequestError && cause.status === 409) await inspectTargets()
    }
  } finally {
    if (active()) busy.value = false
  }
}

async function stop(plan: StatusPlan) {
  if (busy.value) return
  const active = capture()
  invalidateRead()
  busy.value = true
  error.value = null
  errorOperation.value = 'stop'
  try {
    await stopStatusPlan(plan)
    if (active()) {
      emit('changed')
      await load()
    }
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (cause instanceof ApiRequestError && cause.status === 409) await load(true)
    }
  } finally {
    if (active()) busy.value = false
  }
}

async function resume(plan: StatusPlan) {
  if (busy.value) return
  const active = capture()
  invalidateRead()
  busy.value = true
  error.value = null
  errorOperation.value = 'resume'
  try {
    await resumeStatusPlan(plan)
    if (active()) {
      emit('changed')
      await load()
    }
  } catch (cause) {
    if (active()) error.value = cause
  } finally {
    if (active()) busy.value = false
  }
}

async function remove(plan: StatusPlan) {
  if (busy.value || pending.value) return
  const active = capture()
  try {
    await ElMessageBox.confirm(
      `删除“${planTitle(plan)}”？删除后停止后续巡检，已产生的检测记录保留。`,
      '删除巡检任务',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  if (!active() || busy.value || pending.value) return
  invalidateRead()
  busy.value = true
  error.value = null
  errorOperation.value = 'delete'
  try {
    await deleteStatusPlan(plan)
    if (!active()) return
    if (reportPlanId.value === plan.planId) reportPlanId.value = null
    emit('changed')
    await load()
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (cause instanceof ApiRequestError && [404, 409].includes(cause.status ?? 0))
        await load(true)
    }
  } finally {
    if (active()) busy.value = false
  }
}

async function close() {
  if (busy.value) return
  if (pending.value) {
    try {
      await ElMessageBox.confirm(
        '暂时无法确认巡检任务是否创建成功。关闭后请先查看“我的任务”，避免重复创建。',
        '关闭巡检任务',
      )
    } catch {
      return
    }
  }
  emit('close')
}

async function loadGroups() {
  const active = capture()
  groupError.value = null
  try {
    const groups = await getGroupTree()
    if (active()) groupNodes.value = groupTree(groups)
  } catch (cause) {
    if (active()) groupError.value = cause
  }
}

onMounted(() => {
  void load()
  const active = capture()
  void loadGroups()
  if (scope.value === 'PAGE' && selectedKeys.value.length) void inspectTargets()
  timer = globalThis.setInterval(() => {
    if (!pageActive || !active() || globalThis.document?.hidden) return
    now.value = Date.now() + clockOffset
    if (
      !busy.value &&
      !pending.value &&
      !pollPaused.value &&
      Date.now() >= nextRefresh &&
      plans.value.some((plan) => plan.state === 'ACTIVE')
    )
      void load(true)
  }, 1000)
})
onScopeDispose(() => globalThis.clearInterval(timer))
onActivated(() => {
  pageActive = true
})
onDeactivated(() => {
  pageActive = false
})
</script>

<template>
  <ElDialog
    :model-value="true"
    title="巡检任务"
    width="1180px"
    class="management-dialog patrol-dialog"
    align-center
    append-to-body
    :before-close="close"
    :close-on-click-modal="!busy && !pending"
  >
    <RequestError
      v-if="!pending || errorOperation !== 'create' || tab !== 'create'"
      class="patrol-request-error"
      :error="error"
      action="处理巡检任务"
      :advice="planErrorAdvice"
    />
    <ElTabs v-model="tab" class="patrol-tabs">
      <ElTabPane label="新建巡检" name="create" />
      <ElTabPane :label="`我的任务（${plans.length}）`" name="tasks" />
    </ElTabs>
    <div class="patrol-content" :class="{ 'is-picking': tab === 'create' && step === 0 }">
      <PlanCreateWizard
        v-if="tab === 'create'"
        ref="wizardRef"
        v-model:task-name="taskName"
        v-model:name-touched="nameTouched"
        v-model:layer="layer"
        v-model:dispatch-mode="dispatchMode"
        v-model:parallelism="parallelism"
        v-model:check-video="checkVideo"
        v-model:interval="interval"
        v-model:hours="hours"
        :step="step"
        :scope="scope"
        :selected-keys="selectedKeys"
        :selected-groups="selectedGroups"
        :name-error="nameError"
        :group-nodes="groupNodes"
        :group-error="groupError"
        :targets="targets"
        :eligible-count="eligibleKeys.length"
        :blocked-targets="blockedTargets"
        :total-count="totalCount"
        :inspecting="inspecting"
        :inspection-error="inspectionError"
        :limit-exceeded="limitExceeded"
        :busy="busy"
        :has-pending="!!pending"
        :navigation-busy="navigationBusy"
        :picker-busy="pickerBusy"
        @submit="step === 3 ? create() : nextStep()"
        @update-selected-keys="updateSelectedKeys"
        @select-groups="selectGroups"
        @select-all="selectAll"
        @manual="selectManualKeys"
        @resolving="pickerBusy = $event"
        @reload-groups="loadGroups"
        @inspect="inspectTargets"
        @target-selection="setTargetSelection"
      />
      <PlanTaskList
        v-else
        v-model:task-state="taskState"
        v-model:task-search="taskSearch"
        v-model:report-plan-id="reportPlanId"
        :plans="plans"
        :loading="loading"
        :busy="busy"
        :has-pending="!!pending"
        :error="error"
        :poll-paused="pollPaused"
        :now="now"
        @refresh="load()"
        @stop="stop"
        @resume="resume"
        @reuse="reuse"
        @remove="remove"
      />
    </div>
    <template #footer>
      <div class="patrol-footer">
        <p v-if="tab === 'create'" class="selection-count" role="status">
          <template v-if="selectedCount !== null"
            >已选择 <strong>{{ selectedCount }}</strong> 台相机设备</template
          ><template v-else
            >已选择{{ scope === 'GROUPS' ? ` ${selectedGroups.length} 个分组` : '范围' }}</template
          >
        </p>
        <div class="footer-actions">
          <ElButton :disabled="busy" @click="close">{{
            tab === 'create' ? '取消' : '关闭'
          }}</ElButton>
          <template v-if="tab === 'create'">
            <ElButton
              v-if="step > 0"
              :disabled="busy || !!pending || inspecting || pickerBusy"
              @click="step--"
              >上一步</ElButton
            >
            <ElButton
              v-if="step < 3"
              type="primary"
              class="patrol-next-button"
              :loading="navigationBusy"
              :disabled="
                busy ||
                !!pending ||
                navigationBusy ||
                pickerBusy ||
                (step === 0 &&
                  (!!nameError ||
                    (scope === 'PAGE' && !selectedKeys.length) ||
                    (scope === 'GROUPS' && !selectedGroups.length)))
              "
              @click="nextStep"
              >下一步</ElButton
            >
            <ElButton
              v-else
              type="primary"
              :disabled="!canCreate"
              :loading="busy"
              @click="create"
              >{{ pending ? '继续上次提交' : '提交任务' }}</ElButton
            >
          </template>
        </div>
      </div>
    </template>
  </ElDialog>
</template>
