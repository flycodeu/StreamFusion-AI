<script setup lang="ts">
import type { DeviceInputIssue } from '../../device/manual'
import { computed, ref, watch } from 'vue'
import { ElFormItem, ElIcon, ElInput, ElInputNumber, ElOption, ElSelect } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import type { ConnectionDraft } from '../model/form'
import type { AccessOptions } from '../api/types'
import ConnectionCredentials from './ConnectionCredentials.vue'
import ProtocolChoices from './ProtocolChoices.vue'
import { accessMethodLabel } from '../model/presentation'

const props = defineProps<{
  options: AccessOptions
  disabled: boolean
  isPlatform: boolean
  issue?: DeviceInputIssue | null
  addingDevice?: boolean
}>()
const emit = defineEmits<{ method: [method: string] }>()
const model = defineModel<ConnectionDraft>({ required: true })
const portEdited = ref(model.value.port !== (model.value.scheme === 'https' ? 443 : 80))
const advancedOpen = ref(false)

function changeScheme(scheme: 'http' | 'https') {
  model.value.scheme = scheme
  if (!portEdited.value) model.value.port = scheme === 'https' ? 443 : 80
}

const addressError = computed(() =>
  props.issue?.field === 'host' || props.issue?.field === 'port' ? props.issue.message : '',
)

const showAdvanced = computed(
  () => !model.value.reuse || (!props.addingDevice && !props.isPlatform),
)

watch(
  () => props.issue?.field,
  (field) => {
    if (field === 'rtspPort') advancedOpen.value = true
  },
)
</script>

<template>
  <div v-if="!model.reuse" class="address-row">
    <span class="address-row__label" :class="{ 'is-required': !addingDevice }">
      {{ isPlatform ? '平台地址' : '设备IP' }}
    </span>
    <div class="address-row__body">
      <div class="address-row__controls">
        <ElFormItem
          :label="isPlatform ? '平台地址' : '设备IP'"
          :required="!addingDevice"
          data-field="host"
          :error="issue?.field === 'host' ? issue.message : undefined"
          class="address-row__host"
        >
          <ElInput
            :aria-invalid="issue?.field === 'host'"
            v-model="model.host"
            maxlength="253"
            :placeholder="isPlatform ? '平台域名或 IP，例如 10.20.1.50' : '例如 192.168.1.10'"
          >
            <template v-if="isPlatform" #prefix>{{ model.scheme.toUpperCase() }}</template>
          </ElInput>
        </ElFormItem>
        <span class="address-row__colon" aria-hidden="true">:</span>
        <ElFormItem
          :label="isPlatform ? '服务端口' : '管理端口'"
          data-field="port"
          :error="issue?.field === 'port' ? issue.message : undefined"
          class="address-row__port"
        >
          <ElInputNumber
            v-model="model.port"
            :controls="false"
            :min="1"
            :max="65535"
            :placeholder="model.scheme === 'https' ? '443' : '80'"
            @change="portEdited = true"
          />
        </ElFormItem>
      </div>
      <p v-if="addressError" class="address-row__error" role="alert">{{ addressError }}</p>
    </div>
  </div>

  <ConnectionCredentials
    v-if="!model.reuse"
    v-model="model"
    :adding-device="addingDevice"
    :issue="issue"
  />

  <template v-if="addingDevice && !model.reuse">
    <ElFormItem
      label="相机名称"
      data-field="name"
      :error="issue?.field === 'name' ? issue.message : undefined"
    >
      <ElInput
        v-model="model.name"
        :aria-invalid="issue?.field === 'name'"
        maxlength="100"
        placeholder="留空默认使用设备 IP"
      />
    </ElFormItem>
    <slot name="group" />
  </template>

  <template v-if="addingDevice && model.reuse">
    <slot name="group" />
    <ElFormItem label="识别方式">
      <ElSelect
        :model-value="model.method"
        :disabled="disabled"
        @update:model-value="emit('method', $event)"
      >
        <ElOption
          v-for="method in options.methods"
          :key="method"
          :value="method"
          :label="accessMethodLabel(method, options.adapters)"
        />
      </ElSelect>
    </ElFormItem>
  </template>

  <div v-if="showAdvanced" class="advanced-section">
    <div class="advanced-toggle-row">
      <button
        type="button"
        class="advanced-toggle"
        :class="{ 'is-open': advancedOpen }"
        :aria-expanded="advancedOpen"
        @click="advancedOpen = !advancedOpen"
      >
        <span>{{ advancedOpen ? '收起高级设置' : '展开高级设置' }}</span>
        <ElIcon class="advanced-toggle__icon" aria-hidden="true"><ArrowDown /></ElIcon>
      </button>
    </div>
    <div :hidden="!advancedOpen" class="advanced-fields">
      <ElFormItem v-if="!model.reuse" label="连接协议">
        <ElSelect :model-value="model.scheme" @update:model-value="changeScheme">
          <ElOption label="HTTP" value="http" />
          <ElOption label="HTTPS" value="https" />
        </ElSelect>
        <p v-if="isPlatform" class="address-row__hint">
          如平台使用其他端口（例如 442），请修改平台地址旁的端口号。
        </p>
      </ElFormItem>
      <ElFormItem v-if="addingDevice && !model.reuse" label="识别方式">
        <ElSelect
          :model-value="model.method"
          :disabled="disabled"
          @update:model-value="emit('method', $event)"
        >
          <ElOption
            v-for="method in options.methods"
            :key="method"
            :value="method"
            :label="accessMethodLabel(method, options.adapters)"
          />
        </ElSelect>
      </ElFormItem>
      <slot v-if="addingDevice && !model.reuse" name="brand" />
      <ElFormItem
        v-if="!addingDevice && !isPlatform && options.methods.length > 1"
        label="接入方式"
      >
        <ProtocolChoices
          :options="options"
          :selected="model.method"
          :disabled="disabled"
          @select="emit('method', $event)"
        />
      </ElFormItem>
      <template v-if="!model.reuse">
        <ElFormItem
          v-if="!isPlatform"
          label="视频端口"
          data-field="rtspPort"
          :error="issue?.field === 'rtspPort' ? issue.message : undefined"
        >
          <div class="compact-port-row">
            <ElInputNumber
              v-model="model.rtspPort"
              :controls="false"
              :min="1"
              :max="65535"
              class="compact-port-input"
            />
            <span class="compact-port-hint">RTSP 默认 554</span>
          </div>
        </ElFormItem>
        <ElFormItem v-if="!addingDevice" label="连接名称">
          <ElInput v-model="model.name" maxlength="100" placeholder="留空使用设备地址" />
        </ElFormItem>
        <slot name="extras" />
      </template>
    </div>
  </div>
</template>

<style scoped>
.address-row {
  display: grid;
  grid-template-columns: var(--camera-label-width, 88px) minmax(0, 1fr);
  align-items: start;
  margin-bottom: 18px;
}
.address-row__label {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  height: 32px;
  padding-right: 12px;
  color: var(--sf-text-regular);
  font-size: var(--el-form-label-font-size, 14px);
  font-weight: 400;
  white-space: nowrap;
}
.address-row__label.is-required::before {
  content: '*';
  color: var(--el-color-danger);
  margin-right: 4px;
}
.address-row__body {
  min-width: 0;
}
.address-row__controls {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.address-row__controls :deep(.el-form-item) {
  margin-bottom: 0 !important;
}
.address-row__controls :deep(.el-form-item__label),
.address-row__controls :deep(.el-form-item__label-wrap),
.address-row__controls :deep(.el-form-item__error) {
  display: none;
}
.address-row__host {
  flex: 1 1 auto;
  min-width: 0;
}
.address-row__host :deep(.el-input__inner),
.address-row__port :deep(.el-input__inner) {
  font-family: var(--sf-font-mono);
  font-variant-numeric: tabular-nums;
}
.address-row__colon {
  display: inline-flex;
  align-items: center;
  height: 32px;
  color: var(--sf-text-muted);
  font-weight: 600;
  flex-shrink: 0;
  user-select: none;
}
.address-row__port {
  width: 96px;
  flex-shrink: 0;
}
.address-row__port :deep(.el-input__inner) {
  text-align: center;
}
.address-row__error {
  margin: 4px 0 0;
  color: var(--el-color-danger);
  font-size: 12px;
  line-height: 1.4;
}
.address-row__hint {
  margin: 4px 0 0;
  color: var(--sf-text-muted);
  font-size: var(--sf-fs-caption);
  line-height: 1.45;
}
.advanced-section {
  margin-top: 2px;
}
.advanced-toggle-row {
  padding-left: var(--camera-label-width, 88px);
  margin-bottom: 6px;
}
.advanced-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 0;
  border: 0;
  background: transparent;
  color: var(--sf-primary);
  font: inherit;
  font-size: var(--sf-fs-sub);
  cursor: pointer;
}
.advanced-toggle:hover {
  color: var(--sf-primary-hover);
}
.advanced-toggle:focus-visible {
  outline: 2px solid var(--sf-primary);
  outline-offset: 2px;
  border-radius: 3px;
}
.advanced-toggle__icon {
  font-size: 13px;
  transition: transform 150ms ease;
}
.advanced-toggle.is-open .advanced-toggle__icon {
  transform: rotate(180deg);
}
.advanced-fields {
  margin-top: 14px;
  padding-top: 16px;
  border-top: 1px solid var(--sf-border-light);
}
.advanced-fields[hidden] {
  display: none;
}
.compact-port-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
}
.compact-port-input {
  width: 112px !important;
  flex-shrink: 0;
}
.compact-port-input :deep(.el-input__inner) {
  text-align: left;
  font-family: var(--sf-font-mono);
  font-variant-numeric: tabular-nums;
}
.compact-port-hint {
  color: var(--sf-text-muted);
  font-size: var(--sf-fs-caption);
  white-space: nowrap;
}
@media (max-width: 520px) {
  .advanced-toggle-row {
    padding-left: 0;
  }
}
</style>
