<script setup lang="ts">
import { formError as validationError } from '../../model/forms'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElForm,
  ElFormItem,
  ElInput,
  ElMessage,
  ElOption,
  ElSelect,
  ElSwitch,
} from 'element-plus'
import * as api from '../api/api'
import type { Camera, CameraProfile, InitialProfile, ProfileUpdate } from '../api/types'
import CameraDialogFrame from '../../components/CameraDialogFrame.vue'
import RequestError from '../../../../components/feedback/RequestError.vue'
import { isRequestRejected, useCreateRequest } from '../../model/forms'
import { usageLabel, usageOptions, effectiveUsage, streamLabel } from '../../model/streamLabels'
import type { UsageHint } from '../api/types'
import { usePageScope } from '../../../../composables/usePageScope'

const props = defineProps<{ cameraId: string; profileId: string | null; embedded?: boolean }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const captureScope = usePageScope(),
  camera = ref<Camera | null>(null),
  profile = ref<CameraProfile | null>(null),
  error = ref<unknown>(null),
  loading = ref(true),
  saving = ref(false)
const form = reactive({
  label: '',
  usageHint: 'UNKNOWN' as UsageHint,
  enabled: true,
  replacementDefaultProfileId: null as string | null,
})
const fullUrl = ref(''),
  replaceUrl = ref(!props.profileId)
type CreateProfile = Omit<InitialProfile, 'clientKey'> & { cameraVersion: string }
const creation = useCreateRequest<CreateProfile>()
const frozen = computed(() => !!creation.pending.value)
const replacingDefault = computed(
  () =>
    !!profile.value &&
    camera.value?.defaultPreviewProfileId === profile.value.streamProfileId &&
    !form.enabled,
)
const manual = computed(
  () =>
    !profile.value ||
    (profile.value.locatorSummary.editable ?? profile.value.locatorSummary.locatorKind === 'RTSP'),
)
onMounted(async () => {
  const active = captureScope()
  try {
    const current = await api.getCamera(props.cameraId)
    if (!active()) return
    camera.value = current
    if (props.profileId) {
      const selected = current.profiles.find((row) => row.streamProfileId === props.profileId)
      if (!selected) throw validationError('码流已不存在，请刷新相机详情。')
      profile.value = selected
      Object.assign(form, {
        label: selected.label,
        usageHint: effectiveUsage(selected),
        enabled: selected.enabled,
      })
    }
  } catch (cause) {
    if (active()) error.value = cause
  } finally {
    if (active()) loading.value = false
  }
})
async function save() {
  if (saving.value || !camera.value || loading.value) return
  error.value = null
  const validation =
    props.profileId && !form.label.trim()
      ? '请填写码流标签。'
      : manual.value && replaceUrl.value && !fullUrl.value.trim()
        ? '请填写与当前协议一致的完整视频流地址。同一来源不支持变更主机、端口或协议，请另建来源。'
        : ''
  if (validation && !frozen.value) {
    error.value = validationError(validation)
    return
  }
  const active = captureScope()
  saving.value = true
  try {
    if (profile.value) {
      const input: ProfileUpdate = {
        version: profile.value.version,
        ...(form.label.trim() !== profile.value.label ? { label: form.label.trim() } : {}),
        ...(form.usageHint !== effectiveUsage(profile.value) ? { usageHint: form.usageHint } : {}),
        ...(form.enabled !== profile.value.enabled ? { enabled: form.enabled } : {}),
        ...(manual.value && replaceUrl.value
          ? { locator: { fullUrl: fullUrl.value.trim(), transport: 'TCP' as const } }
          : {}),
        ...(replacingDefault.value
          ? {
              cameraVersion: camera.value.version,
              replacementDefaultProfileId: form.replacementDefaultProfileId || null,
            }
          : {}),
      }
      await api.updateProfile(props.cameraId, profile.value.streamProfileId, input)
    } else
      await api.createProfile(
        props.cameraId,
        creation.capture({
          cameraVersion: camera.value.version,
          label:
            form.label.trim() ||
            (form.usageHint === 'UNKNOWN'
              ? `码流 ${camera.value.profiles.length + 1}`
              : usageLabel(form.usageHint)),
          usageHint: form.usageHint,
          enabled: form.enabled,
          locatorKind: 'RTSP',
          locator: { fullUrl: fullUrl.value.trim(), transport: 'TCP' },
        }),
      )
    if (!active()) return
    creation.reset()
    fullUrl.value = ''
    ElMessage.success('码流配置已保存，尚未验证媒体')
    emit('saved')
  } catch (cause) {
    if (active()) {
      if (isRequestRejected(cause)) creation.reset()
      error.value = cause
    }
  } finally {
    saving.value = false
  }
}
onBeforeUnmount(() => {
  fullUrl.value = ''
  creation.reset()
})
</script>

<template>
  <CameraDialogFrame
    :embedded="embedded"
    :model-value="true"
    :title="profileId ? '编辑码流配置' : '增加 RTSP 码流'"
    width="660px"
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @update:model-value="emit('close')"
  >
    <RequestError v-if="!frozen" :error="error" action="处理视频设置" />
    <ElAlert
      v-if="frozen && !saving"
      type="warning"
      :closable="false"
      title="暂时无法确认设置是否保存，请继续上次保存。"
    />
    <ElForm label-position="top" :disabled="loading || saving || frozen" @submit.prevent="save">
      <div class="sf-form-grid">
        <ElFormItem label="码流标签" :required="!!profileId"
          ><ElInput
            v-model="form.label"
            maxlength="64"
            :placeholder="profileId ? '' : '留空则自动命名'"
        /></ElFormItem>
        <ElFormItem label="用途"
          ><ElSelect v-model="form.usageHint"
            ><ElOption
              v-for="option in usageOptions"
              :key="option.value"
              :value="option.value"
              :label="option.label" /></ElSelect
        ></ElFormItem>
      </div>
      <p v-if="profile?.classification?.origin === 'NAME_RULE'" class="classification-note">
        已自动识别为{{ usageLabel(effectiveUsage(profile)) }}；修改用途后将以你的选择为准。
      </p>
      <ElFormItem label="允许新使用"><ElSwitch v-model="form.enabled" /></ElFormItem>
      <ElFormItem v-if="replacingDefault" label="新的默认码流"
        ><ElSelect v-model="form.replacementDefaultProfileId" clearable placeholder="清空默认码流"
          ><ElOption
            v-for="item in camera?.profiles.filter(
              (row) => row.enabled && row.streamProfileId !== profileId,
            )"
            :key="item.streamProfileId"
            :value="item.streamProfileId"
            :label="streamLabel(item, camera?.profiles, camera?.name)" /></ElSelect
        ><span class="profile-note">当前默认码流将停用，需明确换选或清空。</span></ElFormItem
      >
      <template v-if="manual">
        <ElFormItem v-if="profileId" label="视频地址"
          ><ElSelect v-model="replaceUrl"
            ><ElOption :value="false" label="保留已保存地址" /><ElOption
              :value="true"
              label="替换视频地址" /></ElSelect
        ></ElFormItem>
        <ElFormItem
          v-if="replaceUrl"
          :label="
            !profile || profile.locatorSummary.locatorKind === 'RTSP' ? 'RTSP 地址' : '视频流地址'
          "
          required
          ><ElInput
            v-model="fullUrl"
            type="password"
            show-password
            autocomplete="off"
            maxlength="8192"
            placeholder="rtsp://192.168.1.10:554/实际视频路径"
        /></ElFormItem>
        <p class="profile-note">认证信息沿用连接设置。</p>
      </template>
      <p v-else class="profile-note">地址由设备或平台提供。</p>
    </ElForm>
    <template #footer
      ><ElButton :disabled="saving" @click="emit('close')">关闭</ElButton
      ><ElButton type="primary" :loading="saving" :disabled="loading || !camera" @click="save">{{
        frozen ? '继续上次保存' : '保存'
      }}</ElButton></template
    >
  </CameraDialogFrame>
</template>
<style scoped>
.classification-note,
.profile-note {
  margin: 0 0 14px;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  line-height: 1.6;
}
</style>
