<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import {
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTreeSelect,
} from 'element-plus'
import * as api from '../../api/user/api'
import type { DepartmentOption } from '../../api/departments/types'
import type { RoleOption } from '../../api/roles/types'
import type { UserCredentialResult, UserDetail } from '../../api/user/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import { sessionState } from '../../session/state'
import { accountHint } from '../../utils/loginValidation'
import { genderOptions } from './presentation'
import { protectedRoleSelection, roleChoices } from './roleSelection'
import UserRolesField from './UserRolesField.vue'

const open = ref(false)

const props = defineProps<{
  departmentOptions: DepartmentOption[]
  roleOptions: RoleOption[]
}>()

const emit = defineEmits<{
  saved: [payload: { created: UserCredentialResult | null; editsOwnRoles: boolean }]
}>()

const captureScope = usePageScope()
const editing = ref<UserDetail | null>(null)
const formError = ref<unknown>(null)
const saving = ref(false)
const submitted = ref(false)
const form = reactive({
  username: '',
  nickname: '',
  phone: '',
  email: '',
  gender: 0,
  avatarKey: '',
  departmentIds: [] as string[],
  roleIds: [] as string[],
})

type DepartmentTreeOption = DepartmentOption & { children: DepartmentTreeOption[] }
const departmentTree = computed(() => {
  const nodes = new Map(
    props.departmentOptions.map((department) => [
      department.id,
      { ...department, children: [] } as DepartmentTreeOption,
    ]),
  )
  const roots: DepartmentTreeOption[] = []
  for (const node of nodes.values()) {
    const parent = node.parentId ? nodes.get(node.parentId) : null
    if (parent) parent.children.push(node)
    else roots.push(node)
  }
  return roots
})

const isProtectedTarget = computed(() => {
  const u = editing.value
  if (!u) return false
  return u.id === sessionState.me?.user.id || u.roles.some((role) => role.code === 'SUPER_ADMIN')
})
const relationOnlyEdit = computed(() => !!editing.value && isProtectedTarget.value)
const canEditDepartments = computed(
  () => !relationOnlyEdit.value || !!sessionState.me?.isSuperAdmin,
)
const protectOwnSuperAdmin = computed(
  () => !!sessionState.me?.isSuperAdmin && editing.value?.id === sessionState.me?.user.id,
)

const accountError = computed(() => (editing.value ? '' : accountHint(form.username.trim())))
const phoneError = computed(() => {
  const phone = form.phone.trim()
  return phone && !/^[+]?[0-9]{7,20}$/.test(phone) ? '请输入 7～20 位号码，可在开头使用 +' : ''
})
const emailError = computed(() => {
  const email = form.email.trim()
  return email && (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254)
    ? '请输入有效的邮箱地址'
    : ''
})

function openEditor(target: UserDetail | null): void {
  editing.value = target
  formError.value = null
  submitted.value = false
  if (target) {
    Object.assign(form, {
      username: target.username,
      nickname: target.nickname || '',
      phone: target.phone || '',
      email: target.email || '',
      gender: target.gender,
      avatarKey: target.avatarKey || '',
      departmentIds: target.departments.map((d) => d.id),
      roleIds: target.roles.map((r) => r.id),
    })
  } else {
    Object.assign(form, {
      username: '',
      nickname: '',
      phone: '',
      email: '',
      gender: 0,
      avatarKey: '',
      departmentIds: [],
      roleIds: [],
    })
  }
  open.value = true
}

defineExpose({ openEditor })

async function save(): Promise<void> {
  submitted.value = true
  if (
    saving.value ||
    (!relationOnlyEdit.value && (accountError.value || phoneError.value || emailError.value))
  ) {
    return
  }
  saving.value = true
  const inScope = captureScope()
  formError.value = null
  try {
    const currentEditing = editing.value
    const fields = {
      nickname: form.nickname.trim() || null,
      phone: form.phone.trim() || null,
      email: form.email.trim() || null,
      gender: form.gender,
      avatarKey: form.avatarKey.trim() || null,
      departmentIds: canEditDepartments.value ? [...form.departmentIds] : undefined,
      roleIds: protectedRoleSelection(
        form.roleIds,
        roleChoices(props.roleOptions, currentEditing?.roles ?? [], protectOwnSuperAdmin.value),
      ),
    }
    const editsOwnRoles = currentEditing?.id === sessionState.me?.user.id
    let created: UserCredentialResult | null = null
    if (currentEditing) {
      await api.updateUser({ ...currentEditing, ...fields })
    } else {
      created = await api.createUser({ username: form.username.trim(), ...fields })
    }
    if (!inScope()) return
    open.value = false
    emit('saved', { created, editsOwnRoles })
  } catch (cause) {
    if (inScope()) formError.value = cause
  } finally {
    if (inScope()) saving.value = false
  }
}
</script>

<template>
  <ElDialog
    v-model="open"
    :title="editing ? '编辑用户' : '新建用户'"
    width="720px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <RequestError :error="formError" />
    <ElForm class="sf-form-grid" label-position="top" :disabled="saving" @submit.prevent="save">
      <ElFormItem label="账号" :required="!editing" :error="submitted ? accountError : ''"
        ><ElInput v-model="form.username" :disabled="!!editing" maxlength="32"
      /></ElFormItem>
      <ElFormItem label="昵称"
        ><ElInput v-model="form.nickname" maxlength="64" :disabled="relationOnlyEdit"
      /></ElFormItem>
      <ElFormItem label="电话" :error="submitted && !relationOnlyEdit ? phoneError : ''"
        ><ElInput
          v-model="form.phone"
          :disabled="relationOnlyEdit"
          autocomplete="tel"
          maxlength="21"
      /></ElFormItem>
      <ElFormItem label="邮箱" :error="submitted && !relationOnlyEdit ? emailError : ''"
        ><ElInput
          v-model="form.email"
          :disabled="relationOnlyEdit"
          autocomplete="email"
          maxlength="254"
      /></ElFormItem>
      <ElFormItem label="性别"
        ><ElSelect v-model="form.gender" :disabled="relationOnlyEdit"
          ><ElOption
            v-for="option in genderOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value" /></ElSelect
      ></ElFormItem>
      <ElFormItem class="sf-form-full" label="所属部门">
        <ElTreeSelect
          v-model="form.departmentIds"
          :disabled="!canEditDepartments"
          :data="departmentTree"
          :props="{ label: 'name', children: 'children' }"
          node-key="id"
          multiple
          :multiple-limit="20"
          check-strictly
          show-checkbox
          default-expand-all
          filterable
          clearable
          collapse-tags
          collapse-tags-tooltip
          placeholder="请选择部门"
        />
      </ElFormItem>
      <ElFormItem class="sf-form-full" label="角色">
        <UserRolesField
          v-model="form.roleIds"
          :options="roleOptions"
          :assigned="editing?.roles ?? []"
          :protect-own-super-admin="protectOwnSuperAdmin"
        />
      </ElFormItem>
    </ElForm>
    <template #footer
      ><ElButton :disabled="saving" @click="open = false">取消</ElButton
      ><ElButton type="primary" :loading="saving" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
