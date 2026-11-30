<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import {
  ElButton,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElInputNumber,
  ElOption,
  ElSelect,
  ElSwitch,
  ElTreeSelect,
} from 'element-plus'
import * as api from '../../api/menus/api'
import type { MenuNode } from '../../api/menus/types'
import RequestError from '../../components/feedback/RequestError.vue'
import IconPicker from '../../components/icons/IconPicker.vue'
import { usePageScope } from '../../composables/usePageScope'
import { isSecurityAlertsPage, validMenuPath } from '../../router/dynamic/routes'
import { availablePagePaths, normalizeViewPath, resolvePage } from '../../router/dynamic/views'
import { flattenTree } from '../../utils/tree'
import { editMenuForm, menuParentOptions, menuWrite, newMenuForm } from './form'
import { menuTypeLabels } from './presentation'

const emit = defineEmits<{ saved: []; loadError: [cause: unknown] }>()
const loading = defineModel<boolean>('loading', { default: false })

const open = ref(false)
const parentRows = ref<MenuNode[]>([])
const editing = ref<MenuNode | null>(null)
const submitted = ref(false)
const saving = ref(false)
const formError = ref<unknown>(null)
const form = reactive(newMenuForm())
const captureScope = usePageScope()
let editorSequence = 0

const parentOptions = computed(() =>
  menuParentOptions(
    parentRows.value,
    editing.value
      ? (flattenTree(parentRows.value).find((node) => node.id === editing.value?.id) ??
          editing.value)
      : null,
  ),
)

const pathError = computed(() => {
  if (form.type !== 'PAGE') return ''
  const payload = menuWrite(form, editing.value)
  if (!validMenuPath(payload.path || '')) return '请输入以 / 开头的页面路径，不能占用系统固定路径'
  const component = payload.componentKey || payload.path || ''
  const normalized = normalizeViewPath(component)
  if (isSecurityAlertsPage(payload.path, normalized)) return '安全告警入口由操作记录提供'
  if (!normalized || normalized.length > 64) return '页面文件路径最多 64 个字符，省略 .vue'
  if (!resolvePage(component)) return '未找到页面文件，请核对 views 下的路径'
  return ''
})

const keyError = computed(() =>
  form.type === 'PAGE' && !/^[A-Za-z][A-Za-z0-9_:-]{0,63}$/.test(form.routeName?.trim() || '')
    ? '以字母开头，支持字母、数字、下划线、冒号和短横线'
    : '',
)

async function openEditor(node: MenuNode | null, parent: MenuNode | null = null): Promise<void> {
  if (parent?.type === 'PAGE' || saving.value) return
  const current = ++editorSequence
  const inScope = captureScope()
  loading.value = true
  formError.value = null
  emit('loadError', null)
  try {
    const directories = await api.getMenus({ type: 'DIRECTORY' })
    if (current !== editorSequence || !inScope()) return
    parentRows.value = directories
    editing.value = node
    submitted.value = false
    Object.assign(form, node ? editMenuForm(node) : newMenuForm(parent?.id ?? null))
    open.value = true
  } catch (cause) {
    if (current === editorSequence && inScope()) emit('loadError', cause)
  } finally {
    if (current === editorSequence && inScope()) loading.value = false
  }
}

async function save(): Promise<void> {
  submitted.value = true
  if (!form.name.trim() || pathError.value || keyError.value || saving.value) return
  saving.value = true
  const inScope = captureScope()
  formError.value = null
  try {
    const payload = menuWrite(form, editing.value)
    if (editing.value) await api.updateMenu(editing.value.id, editing.value.version, payload)
    else await api.createMenu(payload)
    if (!inScope()) return
    open.value = false
    emit('saved')
  } catch (cause) {
    if (inScope()) formError.value = cause
  } finally {
    if (inScope()) saving.value = false
  }
}

defineExpose({ openEditor })
</script>

<template>
  <ElDialog
    v-model="open"
    :title="editing ? '编辑菜单' : '新建菜单'"
    width="640px"
    class="management-dialog"
    align-center
    destroy-on-close
    :close-on-click-modal="!saving"
    :close-on-press-escape="!saving"
    :show-close="!saving"
  >
    <RequestError :error="formError" />
    <ElForm class="sf-form-grid" label-position="top" :disabled="saving" @submit.prevent="save">
      <ElFormItem
        label="菜单名称"
        required
        :error="submitted && !form.name.trim() ? '请输入菜单名称' : ''"
        ><ElInput v-model="form.name" maxlength="64"
      /></ElFormItem>
      <ElFormItem label="菜单类型"
        ><ElSelect v-model="form.type" :disabled="!!editing"
          ><ElOption
            v-for="(label, value) in menuTypeLabels"
            :key="value"
            :label="label"
            :value="value" /></ElSelect
      ></ElFormItem>
      <ElFormItem class="sf-form-full" label="上级目录">
        <ElTreeSelect
          v-model="form.parentId"
          :data="parentOptions"
          :props="{ label: 'name', children: 'children' }"
          node-key="id"
          check-strictly
          default-expand-all
          clearable
          filterable
          placeholder="根目录"
        />
      </ElFormItem>
      <template v-if="form.type === 'PAGE'">
        <ElFormItem label="唯一标识" required :error="submitted ? keyError : ''"
          ><ElInput v-model="form.routeName" placeholder="例如 camera" maxlength="64"
        /></ElFormItem>
        <ElFormItem label="页面路径" required :error="submitted ? pathError : ''"
          ><ElSelect
            v-model="form.path"
            filterable
            allow-create
            default-first-option
            placeholder="例如 /camera/manage"
            ><ElOption
              v-for="path in availablePagePaths"
              :key="path"
              :label="path"
              :value="path" /></ElSelect
        ></ElFormItem>
      </template>
      <ElFormItem label="图标"><IconPicker v-model="form.icon" /></ElFormItem>
      <ElFormItem label="排序"
        ><ElInputNumber v-model="form.sortOrder" :min="0" :max="10000" :precision="0"
      /></ElFormItem>
      <ElFormItem label="导航显示"><ElSwitch v-model="form.visible" /></ElFormItem>
      <ElFormItem label="启用"><ElSwitch v-model="form.enabled" /></ElFormItem>
    </ElForm>
    <template #footer
      ><ElButton :disabled="saving" @click="open = false">取消</ElButton
      ><ElButton type="primary" :loading="saving" @click="save">保存</ElButton></template
    >
  </ElDialog>
</template>
