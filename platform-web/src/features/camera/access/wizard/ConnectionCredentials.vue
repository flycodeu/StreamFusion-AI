<script setup lang="ts">
import type { DeviceInputIssue } from '../../device/manual'
import { computed } from 'vue'
import { ElFormItem, ElInput } from 'element-plus'
import type { ConnectionDraft } from '../model/form'
import { getPlatformConnection } from '../../model/platformConnection'
defineProps<{ streamMode?: boolean; addingDevice?: boolean; issue?: DeviceInputIssue | null }>()
const model = defineModel<ConnectionDraft>({ required: true })
const platform = computed(() => getPlatformConnection(model.value.method))
</script>
<template>
  <div class="credential-fields">
    <ElFormItem
      data-field="username"
      :error="issue?.field === 'username' ? issue.message : undefined"
      :label="platform?.usernameLabel ?? '用户名'"
      :required="!!platform"
      ><ElInput
        v-model="model.username"
        :aria-invalid="issue?.field === 'username'"
        autocomplete="off"
        maxlength="128"
        :placeholder="
          streamMode
            ? '选填，地址未包含账号时单独填写'
            : (platform?.usernamePlaceholder ??
              (addingDevice ? '请输入设备账号' : '设备或平台提供的账号'))
        "
    /></ElFormItem>
    <ElFormItem
      data-field="password"
      :error="issue?.field === 'password' ? issue.message : undefined"
      :label="platform?.passwordLabel ?? '密码'"
      :required="!!platform"
      ><ElInput
        v-model="model.password"
        :aria-invalid="issue?.field === 'password'"
        type="password"
        show-password
        autocomplete="new-password"
        maxlength="512"
        :placeholder="
          platform?.passwordPlaceholder ?? (addingDevice ? '请输入设备密码' : '不会回显已保存密码')
        "
    /></ElFormItem>
  </div>
</template>
<style scoped>
.credential-fields {
  display: flex;
  flex-direction: column;
}
</style>
