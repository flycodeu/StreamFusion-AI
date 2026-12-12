<script setup lang="ts">
import { ref } from 'vue'
import { ElButton, ElForm, ElFormItem, ElInput, ElOption, ElSelect, ElSwitch } from 'element-plus'
import { Check } from '@element-plus/icons-vue'
import type { PlanTarget, TargetSelection } from '../api/planTargets'
import RequestError from '../../../../components/feedback/RequestError.vue'
import type { GroupNode } from '../../groups/tree'
import { reasonLabel } from '../model/model'
import PlanCameraPicker from './PlanCameraPicker.vue'
import PlanTargetSettings from './PlanTargetSettings.vue'
import type { PatrolScopeMode } from './usePlanTargets'

const steps = ['选择相机', '连接检查', '视频检测', '检测周期']

defineProps<{
  step: number
  scope: PatrolScopeMode
  selectedKeys: string[]
  selectedGroups: string[]
  nameError: string
  groupNodes: GroupNode[]
  groupError: unknown
  targets: PlanTarget[]
  eligibleCount: number
  blockedTargets: PlanTarget[]
  totalCount: number | null
  inspecting: boolean
  inspectionError: unknown
  limitExceeded: boolean
  busy: boolean
  hasPending: boolean
  navigationBusy: boolean
  pickerBusy: boolean
}>()

const emit = defineEmits<{
  submit: []
  updateSelectedKeys: [keys: string[]]
  selectGroups: [keys: string[]]
  selectAll: []
  manual: [keys: string[]]
  resolving: [busy: boolean]
  reloadGroups: []
  inspect: []
  targetSelection: [selection: TargetSelection]
}>()

const taskName = defineModel<string>('taskName', { required: true })
const nameTouched = defineModel<boolean>('nameTouched', { required: true })
const layer = defineModel<'CONTROL' | 'MEDIA'>('layer', { required: true })
const dispatchMode = defineModel<'POLLING' | 'PARALLEL'>('dispatchMode', { required: true })
const parallelism = defineModel<number>('parallelism', { required: true })
const checkVideo = defineModel<boolean>('checkVideo', { required: true })
const interval = defineModel<number>('interval', { required: true })
const hours = defineModel<number>('hours', { required: true })

const panelRef = ref<globalThis.HTMLElement | null>(null)

function scrollToTop() {
  panelRef.value?.scrollIntoView?.({ behavior: 'smooth', block: 'start' })
}

defineExpose({ scrollToTop })
</script>

<template>
  <section ref="panelRef" class="patrol-create" aria-label="下发巡检任务">
    <div class="steps-banner">
      <ol class="patrol-steps" aria-label="创建任务步骤">
        <li
          v-for="(title, index) in steps"
          :key="title"
          :class="{ 'is-current': step === index, 'is-complete': step > index }"
          :aria-current="step === index ? 'step' : undefined"
        >
          <span class="step-number"
            ><Check v-if="step > index" aria-hidden="true" /><template v-else>{{
              index + 1
            }}</template></span
          >
          <span>{{ title }}</span>
        </li>
      </ol>
    </div>
    <ElForm
      label-position="top"
      :disabled="busy || hasPending || navigationBusy"
      @submit.prevent="emit('submit')"
    >
      <div :hidden="step !== 0" class="wizard-stage">
        <ElFormItem
          label="任务名称"
          class="task-name-field"
          required
          :error="nameTouched ? nameError : undefined"
        >
          <ElInput
            v-model="taskName"
            maxlength="80"
            show-word-limit
            placeholder="请输入任务名称"
            aria-label="任务名称"
            @blur="nameTouched = true"
          />
        </ElFormItem>
        <PlanCameraPicker
          :model-value="selectedKeys"
          :mode="scope"
          :groups="groupNodes"
          :checked-groups="selectedGroups"
          :group-error="groupError"
          :targets="targets"
          :total-count="totalCount"
          :inspecting="inspecting"
          :range-ready="!inspectionError && !limitExceeded"
          :disabled="busy || hasPending || navigationBusy"
          @update:model-value="emit('updateSelectedKeys', $event)"
          @groups="emit('selectGroups', $event)"
          @all="emit('selectAll')"
          @resolving="emit('resolving', $event)"
          @reload-groups="emit('reloadGroups')"
          @manual="emit('manual', $event)"
        />
      </div>
      <div v-if="step === 1" class="wizard-stage settings-stage">
        <header class="stage-heading">
          <h3>配置连接检查</h3>
        </header>
        <ElFormItem v-if="layer === 'MEDIA'" label="沿用原任务设置">
          <ElButton @click="layer = 'CONTROL'">改为先检测连接</ElButton>
        </ElFormItem>
        <div class="setting-list" aria-label="相机检查方式">
          <ElFormItem label="检查方式" class="setting-row">
            <div class="setting-row-copy">
              <strong>检查方式</strong>
            </div>
            <ElSelect v-model="dispatchMode" aria-label="检查方式" @change="parallelism = 1">
              <ElOption value="POLLING" label="逐台检查" />
              <ElOption value="PARALLEL" label="同时检查" />
            </ElSelect>
          </ElFormItem>
          <ElFormItem v-if="dispatchMode === 'PARALLEL'" label="同时检查数量" class="setting-row">
            <div class="setting-row-copy">
              <strong>同时检查数量</strong>
              <span v-if="layer === 'MEDIA' || checkVideo">检查视频时，每次检查 1 台</span>
            </div>
            <ElSelect
              v-model="parallelism"
              aria-label="同时检查数量"
              :disabled="layer === 'MEDIA' || checkVideo"
            >
              <ElOption
                v-for="count in layer === 'MEDIA' || checkVideo ? [1] : [1, 2, 3, 4]"
                :key="count"
                :value="count"
                :label="`${count} 台`"
              />
            </ElSelect>
          </ElFormItem>
        </div>
      </div>
      <div v-else-if="step === 2" class="wizard-stage settings-stage">
        <header class="stage-heading">
          <h3>是否检查视频接收情况</h3>
        </header>
        <div class="video-setting">
          <div>
            <strong>{{ layer === 'MEDIA' ? '检查视频接收情况' : '连接成功后检查视频' }}</strong>
          </div>
          <ElFormItem
            v-if="layer === 'CONTROL'"
            label="连接成功后检查视频"
            class="video-check-toggle"
            ><ElSwitch
              v-model="checkVideo"
              aria-label="连接成功后检查视频"
              @change="parallelism = 1"
          /></ElFormItem>
          <span v-else class="config-chip">沿用视频检测</span>
        </div>
        <PlanTargetSettings
          v-if="checkVideo || layer === 'MEDIA'"
          :targets="targets"
          :disabled="busy || hasPending || inspecting"
          @change="emit('targetSelection', $event)"
        />
      </div>
      <div v-else-if="step === 3" class="wizard-stage settings-stage">
        <header class="stage-heading">
          <h3>设置执行频率与有效期</h3>
        </header>
        <div class="setting-list period-settings" aria-label="检测周期设置">
          <ElFormItem label="检测间隔" class="setting-row">
            <div class="setting-row-copy">
              <strong>检测间隔</strong>
              <span>每台设备相邻两次检查的间隔</span>
            </div>
            <ElSelect v-model="interval" aria-label="检测间隔">
              <ElOption
                v-for="minutes in [5, 10, 15, 30, 60, 120, 1440]"
                :key="minutes"
                :value="minutes"
                :label="minutes >= 60 ? `每 ${minutes / 60} 小时` : `每 ${minutes} 分钟`"
              />
            </ElSelect>
          </ElFormItem>
          <ElFormItem label="持续时间" class="setting-row">
            <div class="setting-row-copy">
              <strong>有效时长</strong>
              <span>任务持续运行后自动结束</span>
            </div>
            <ElSelect v-model="hours" aria-label="持续时间">
              <ElOption
                v-for="value in [1, 6, 24, 72, 168]"
                :key="value"
                :value="value"
                :label="`${value} 小时`"
              />
            </ElSelect>
          </ElFormItem>
        </div>
        <div class="configuration-summary">
          <span class="config-chip">{{
            layer === 'MEDIA' ? '视频接收' : checkVideo ? '连接 → 视频' : '连接'
          }}</span>
          <span class="config-chip">{{
            dispatchMode === 'POLLING' ? '逐台检查' : `同时检查 · ${parallelism} 台`
          }}</span>
          <span class="config-chip">{{ hours }} 小时后结束</span>
        </div>
        <p v-if="hours * 60 < interval" class="patrol-warning" role="alert">
          持续时间不能小于检测间隔。
        </p>
      </div>
    </ElForm>
    <div class="patrol-feedback">
      <RequestError :error="inspectionError" action="核对巡检相机" />
      <ElButton
        v-if="inspectionError"
        link
        :disabled="busy || hasPending || inspecting || pickerBusy"
        @click="emit('inspect')"
        >重新核对目标</ElButton
      >
      <div
        v-if="
          !inspecting &&
          (step > 0 || blockedTargets.length || limitExceeded) &&
          (targets.length || limitExceeded)
        "
        class="patrol-target-summary"
        role="status"
      >
        <span v-if="limitExceeded">已选范围超过 2000 台，请减少相机数量后再提交。</span>
        <span v-else-if="!inspectionError"
          ><strong>{{ eligibleCount }}</strong> 台可检测<span>
            / {{ targets.length }} 台 · {{ blockedTargets.length }} 台跳过</span
          ></span
        >
        <ElButton
          link
          :disabled="busy || hasPending || inspecting || pickerBusy"
          @click="emit('inspect')"
          >重新核对</ElButton
        >
      </div>
      <details v-if="blockedTargets.length" class="patrol-blocked">
        <summary>查看 {{ blockedTargets.length }} 台跳过原因（不计为离线）</summary>
        <ul>
          <li v-for="target in blockedTargets" :key="target.deviceId">
            {{ target.name }}：{{ reasonLabel(target.reasonCode) }}
          </li>
        </ul>
      </details>
      <p v-if="hasPending && !busy" class="patrol-warning" role="status">
        暂时无法确认巡检任务是否创建成功，请继续上次提交。
      </p>
    </div>
  </section>
</template>
