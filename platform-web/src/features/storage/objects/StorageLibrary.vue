<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElButton,
  ElDropdown,
  ElDropdownMenu,
  ElDropdownItem,
  type DropdownInstance,
  ElDialog,
  ElEmpty,
  ElMessageBox,
  ElInput,
  ElMessage,
  vLoading,
} from 'element-plus'
import { Folder, Delete, Download, Document, Link, CopyDocument } from '@element-plus/icons-vue'
import * as api from '../api/api'
import type { StorageInstance, StorageObject, StorageTask, ObjectPage } from '../api/types'
import RequestError from '../../../components/feedback/RequestError.vue'
import HelpTip from '../../../components/ui/HelpTip.vue'
import StorageAccessState from './components/StorageAccessState.vue'
import StorageFolderTree from './components/StorageFolderTree.vue'
import StorageEntryBrowser from './components/StorageEntryBrowser.vue'
import StorageFileDetails from './components/StorageFileDetails.vue'
import StorageLibraryToolbar from './components/StorageLibraryToolbar.vue'
import type { StorageBrowserEntry } from './components/StorageEntryBrowser.vue'
import StorageUpload from './dialogs/StorageUpload.vue'
import StorageFolderDelete from './dialogs/StorageFolderDelete.vue'
import StorageFileDelete from './dialogs/StorageFileDelete.vue'
import { previewLocation } from './model/preview-link'
import { createThumbnailQueue, folderName, libraryFiles } from './model/file-browser'
import { useDirectoryResizer } from './model/useDirectoryResizer'
import { useLibraryContextMenu } from './model/useLibraryContextMenu'
import './storage-library.css'

const props = defineProps<{ instance: StorageInstance }>()
const emit = defineEmits<{ updated: []; settings: [] }>()

const route = useRoute()
const router = useRouter()

const libraryLayout = ref<InstanceType<typeof globalThis.HTMLElement>>()
const { directoryWidth, resizeStart, resizeMove, resizeEnd, resizeKey } =
  useDirectoryResizer(libraryLayout)

const fileDeletion = ref<StorageObject[] | null>(null)
const selectedKeys = ref<string[]>([])
const folderDeletion = ref<{ scopeId: string; folder: string } | null>(null)
const copiedLink = ref('')
const scopeId = ref('')
const prefix = ref('')
const layout = ref<'grid' | 'list'>('grid')
const result = ref<ObjectPage | null>(null)
const error = ref<unknown>(null)
const treeError = ref<unknown>(null)
const busy = ref(false)
const mutating = ref(false)
const uploadDialog = ref(false)
const treeRevision = ref(0)
const page = ref(0)
const pageSize = ref(20)
const cursors = ref<(string | undefined)[]>([undefined])
const detailKey = ref('')
const downloading = ref<string | null>(null)
const thumbnails = createThumbnailQueue()
let sequence = 0

const scope = computed(() => props.instance.scopes.find((row) => row.scopeId === scopeId.value))
const folderDeletionScope = computed(() =>
  props.instance.scopes.find((row) => row.scopeId === folderDeletion.value?.scopeId),
)
const accessError = computed(() => (!result.value ? error.value || treeError.value : null))
const breadcrumbs = computed(() =>
  prefix.value
    .split('/')
    .filter(Boolean)
    .map((name, index, all) => ({ name, prefix: all.slice(0, index + 1).join('/') + '/' })),
)
const entries = computed(() => [
  ...(result.value?.commonPrefixes ?? []).map((full) => ({
    scopeId: scopeId.value,
    key: full,
    name: folderName(full),
    folder: true,
    full,
    file: null as StorageObject | null,
  })),
  ...libraryFiles(result.value?.items ?? []).map((file) => ({
    scopeId: scopeId.value,
    key: file.objectKey,
    name: file.name,
    folder: false,
    full: '',
    file,
  })),
])
const pageFiles = computed(() => libraryFiles(result.value?.items ?? []))
const selectedFiles = computed(() =>
  pageFiles.value.filter((file) => selectedKeys.value.includes(file.objectKey)),
)

const entryMenu = ref<DropdownInstance>()
const { menuEntry, menuAnchor, closeMenu, showMenu, treeMenu } = useLibraryContextMenu({
  entryMenu,
  scopes: () => props.instance.scopes,
  busy,
  mutating,
})

function toggleFile(key: string, checked: unknown) {
  if (checked) selectedKeys.value = [...new Set([...selectedKeys.value, key])]
  else selectedKeys.value = selectedKeys.value.filter((value) => value !== key)
}

function menuCommand(action: string) {
  const entry = menuEntry.value
  closeMenu()
  if (!entry || busy.value || mutating.value) return
  if (action === 'open') {
    if (entry.folder) {
      const target = props.instance.scopes.find((row) => row.scopeId === entry.scopeId)
      if (target) navigate(target.scopeId, entry.full.slice(target.prefix.length))
    } else void open(entry.file!)
  } else if (action === 'delete') {
    if (entry.folder) folderDeletion.value = { scopeId: entry.scopeId, folder: entry.full }
    else removeFile(entry.file!)
  } else if (entry.file && action === 'download') void download(entry.file)
  else if (entry.file && action === 'copy') void copyLink(entry.file)
  else if (entry.file && action === 'link') copiedLink.value = fileLink(entry.file)
}

watch(
  () =>
    `${props.instance.instanceId}:${props.instance.version}|${props.instance.scopes.map((s) => `${s.scopeId}:${s.version}`).join(',')}`,
  () => {
    sequence++
    thumbnails.clear()
    closeDetails()
    uploadDialog.value = false
    const location = previewLocation(route.query, props.instance.scopes)
    scopeId.value = location?.scopeId ?? props.instance.scopes[0]?.scopeId ?? ''
    prefix.value = location?.directory ?? ''
    treeRevision.value++
    void load(true).then(() => openLinkedFile())
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  sequence++
  thumbnails.clear()
  closeDetails()
})

async function load(reset = false) {
  const current = ++sequence
  selectedKeys.value = []
  closeMenu()
  thumbnails.clear()
  result.value = null
  error.value = null
  if (reset) {
    page.value = 0
    cursors.value = [undefined]
  }
  if (!scope.value) {
    busy.value = false
    return
  }
  busy.value = true
  try {
    const value = await api.listObjects(
      scopeId.value,
      prefix.value,
      cursors.value[page.value],
      pageSize.value,
    )
    if (current === sequence) result.value = value
  } catch (e) {
    if (current === sequence) error.value = e
  } finally {
    if (current === sequence) busy.value = false
  }
}

function navigate(id: string, directory: string) {
  if (mutating.value) return
  scopeId.value = id
  prefix.value = directory
  closeDetails()
  void router.replace({
    query: { instance: props.instance.instanceId, scope: id, directory: directory || undefined },
  })
  void load(true)
}

function entryClick(event: InstanceType<typeof globalThis.MouseEvent>, entry: StorageBrowserEntry) {
  if (entry.folder) {
    enter(entry.full)
    return
  }
  if (selectedKeys.value.length || event.ctrlKey || event.metaKey || event.shiftKey)
    toggleFile(entry.key, !selectedKeys.value.includes(entry.key))
  else void open(entry.file!)
}

function enter(full: string) {
  if (scope.value) navigate(scopeId.value, full.slice(scope.value.prefix.length))
}

function next() {
  if (result.value?.nextCursor) {
    cursors.value[page.value + 1] = result.value.nextCursor
    page.value++
    void load()
  }
}

function previous() {
  if (page.value > 0) {
    page.value--
    void load()
  }
}

function closeDetails() {
  detailKey.value = ''
}

function open(file: StorageObject) {
  detailKey.value = file.objectKey
}

function openLinkedFile() {
  const location = previewLocation(route.query, props.instance.scopes)
  if (location?.file) detailKey.value = location.file
}

watch(
  () => [route.query.scope, route.query.directory, route.query.file],
  () => {
    const location = previewLocation(route.query, props.instance.scopes)
    if (!location) return
    if (scopeId.value !== location.scopeId || prefix.value !== location.directory) {
      scopeId.value = location.scopeId
      prefix.value = location.directory
      closeDetails()
      void load(true).then(() => openLinkedFile())
    } else if (location.file && detailKey.value !== location.file) void openLinkedFile()
    else if (!location.file) closeDetails()
  },
)

function fileLink(file: StorageObject) {
  const href = router.resolve({
    path: route.path,
    query: { instance: props.instance.instanceId, scope: scopeId.value, file: file.objectKey },
  }).href
  return new globalThis.URL(href, globalThis.location.origin).href
}

async function copyLink(file: StorageObject) {
  const url = fileLink(file)
  try {
    await globalThis.navigator.clipboard.writeText(url)
    ElMessage.success('预览链接已复制，打开时需要平台访问权限')
  } catch {
    copiedLink.value = url
  }
}

function resizePage() {
  void load(true)
}

async function download(file: StorageObject) {
  if (downloading.value) return
  const target = globalThis.open('about:blank', '_blank')
  if (target) target.opener = null
  const current = sequence
  const id = scopeId.value
  downloading.value = file.objectKey
  error.value = null
  try {
    const value = await api.getObject(id, file.objectKey)
    if (current !== sequence) {
      target?.close()
      return
    }
    const contentUrl = api.objectContentUrl(id, value.objectKey, value.objectToken!, 'attachment')
    if (target) target.location.replace(contentUrl)
    else globalThis.location.assign(contentUrl)
  } catch (e) {
    target?.close()
    if (current === sequence) error.value = e
  } finally {
    downloading.value = null
  }
}

async function filesUpdated() {
  await load(true)
  treeRevision.value++
  emit('updated')
}

function refreshFiles() {
  treeError.value = null
  treeRevision.value++
  void load(true)
}

async function folderUpdated(task: StorageTask) {
  const selected = folderDeletion.value
  const target = folderDeletionScope.value
  if (selected && target && task.status === 'SUCCEEDED' && scopeId.value === selected.scopeId) {
    const relative = selected.folder.slice(target.prefix.length)
    if (prefix.value.startsWith(relative)) {
      const withoutSlash = relative.slice(0, -1)
      prefix.value = withoutSlash.slice(0, withoutSlash.lastIndexOf('/') + 1)
      closeDetails()
      await router.replace({
        query: {
          instance: props.instance.instanceId,
          scope: scopeId.value,
          directory: prefix.value || undefined,
        },
      })
    }
  }
  await filesUpdated()
}

async function createFolder() {
  if (busy.value || mutating.value || !scope.value) return
  const current = sequence
  const selected = scope.value
  const directory = prefix.value
  try {
    const input = await ElMessageBox.prompt('文件夹名称', '新建文件夹', {
      inputPlaceholder: '请输入名称',
      inputPattern: /^(?!\.{1,2}$)[^/\\]{1,255}$/,
      inputErrorMessage: '请输入单层文件夹名称',
      confirmButtonText: '创建',
      cancelButtonText: '取消',
    })
    if (current !== sequence) return
    mutating.value = true
    error.value = null
    await api.createFolder(selected.scopeId, {
      name: input.value,
      relativePrefix: directory,
      instanceVersion: props.instance.version,
      scopeVersion: selected.version,
      idempotencyKey: crypto.randomUUID(),
    })
    await filesUpdated()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = e
  } finally {
    mutating.value = false
  }
}

function removeFile(file: StorageObject) {
  if (!busy.value && !mutating.value) fileDeletion.value = [{ ...file }]
}

function removeSelection() {
  if (!busy.value && !mutating.value && selectedFiles.value.length)
    fileDeletion.value = selectedFiles.value.map((file) => ({ ...file }))
}
</script>

<template>
  <div
    v-if="scope"
    ref="libraryLayout"
    class="library-layout"
    :style="{ '--directory-width': directoryWidth + 'px' }"
  >
    <StorageFolderTree
      :key="treeRevision"
      :instance="instance"
      :scope-id="scopeId"
      :prefix="prefix"
      :disabled="busy || mutating"
      @navigate="navigate"
      @context-menu="treeMenu"
      @access-error="treeError = $event"
      @retry="refreshFiles"
    />
    <div
      class="directory-resizer"
      role="separator"
      tabindex="0"
      aria-label="调整目录栏宽度"
      aria-orientation="vertical"
      :aria-valuenow="directoryWidth"
      :aria-valuemin="180"
      :aria-valuemax="560"
      @pointerdown="resizeStart"
      @pointermove="resizeMove"
      @pointerup="resizeEnd"
      @pointercancel="resizeEnd"
      @lostpointercapture="resizeEnd"
      @keydown="resizeKey"
    />
    <section v-loading="busy" class="file-browser" aria-label="文件库">
      <StorageLibraryToolbar
        :root-label="scope.displayName || scope.bucket"
        :breadcrumbs="breadcrumbs"
        :layout="layout"
        :busy="busy"
        :mutating="mutating"
        :has-access-error="Boolean(accessError)"
        @upload="uploadDialog = true"
        @create-folder="createFolder"
        @refresh="refreshFiles"
        @update:layout="layout = $event"
        @navigate="navigate(scopeId, $event)"
      />
      <RequestError v-if="error && result" :error="error" />
      <StorageAccessState
        v-if="accessError"
        :error="accessError"
        :busy="busy"
        @retry="refreshFiles"
        @settings="emit('settings')"
      />
      <StorageEntryBrowser
        v-else
        v-model:selected-keys="selectedKeys"
        v-model:page-size="pageSize"
        :layout="layout"
        :scope-id="scopeId"
        :entries="entries"
        :result="result"
        :busy="busy"
        :mutating="mutating"
        :error="error"
        :downloading="downloading"
        :page="page"
        :thumbnails="thumbnails"
        @resize-page="resizePage"
        @previous="previous"
        @next="next"
        @open="open"
        @enter="enter"
        @copy-link="copyLink"
        @download="download"
        @remove-selection="removeSelection"
        @entry-click="entryClick"
        @show-menu="showMenu"
      />
    </section>
    <ElDropdown
      ref="entryMenu"
      virtual-triggering
      :virtual-ref="menuAnchor"
      trigger="click"
      placement="bottom-start"
      @command="menuCommand"
    >
      <template #dropdown
        ><ElDropdownMenu v-if="menuEntry" class="file-context-menu">
          <ElDropdownItem command="open" :icon="menuEntry.folder ? Folder : Document">{{
            menuEntry.folder ? '打开文件夹' : '文件详情'
          }}</ElDropdownItem>
          <ElDropdownItem
            v-if="menuEntry.file"
            command="download"
            :icon="Download"
            :disabled="!!downloading"
            >下载</ElDropdownItem
          >
          <ElDropdownItem v-if="menuEntry.file" command="copy" :icon="CopyDocument"
            >复制预览链接</ElDropdownItem
          >
          <ElDropdownItem v-if="menuEntry.file" command="link" :icon="Link"
            >查看链接</ElDropdownItem
          >
          <ElDropdownItem command="delete" :icon="Delete" divided class="delete-menu-item">{{
            menuEntry.folder ? '删除文件夹及内容' : '删除文件'
          }}</ElDropdownItem>
        </ElDropdownMenu></template
      >
    </ElDropdown>
    <StorageFileDelete
      v-if="fileDeletion"
      :instance="instance"
      :scope="scope"
      :files="fileDeletion"
      @close="fileDeletion = null"
      @updated="filesUpdated"
    />
    <StorageFolderDelete
      v-if="folderDeletion && folderDeletionScope"
      :key="`${folderDeletion.scopeId}:${folderDeletion.folder}`"
      :instance="instance"
      :scope="folderDeletionScope"
      :folder="folderDeletion.folder"
      @close="folderDeletion = null"
      @updated="folderUpdated"
    />
    <ElDialog
      :model-value="!!copiedLink"
      class="management-dialog"
      title="预览链接"
      width="min(560px,94vw)"
      align-center
      @update:model-value="copiedLink = ''"
    >
      <template #header>
        <div class="link-dialog-header">
          <span class="el-dialog__title">预览链接</span>
          <HelpTip content="打开链接时需要登录平台并具有图床访问权限。" label="预览链接访问说明" />
        </div>
      </template>
      <ElInput
        :model-value="copiedLink"
        readonly
        aria-label="预览链接"
        @focus="($event.target as HTMLInputElement).select()"
      />
    </ElDialog>
    <StorageUpload
      v-model="uploadDialog"
      :instance="instance"
      :scope="scope"
      :prefix="prefix"
      @updated="filesUpdated"
    />
    <StorageFileDetails
      v-if="detailKey"
      :key="`${scopeId}:${detailKey}`"
      :instance="instance"
      :scope="scope"
      :object-key="detailKey"
      :downloading="!!downloading"
      @close="closeDetails"
      @download="download"
      @copy-link="copyLink"
      @show-link="copiedLink = fileLink($event)"
    />
  </div>
  <ElEmpty v-else description="尚未配置存储目录"
    ><ElButton type="primary" @click="emit('settings')">前往设置</ElButton></ElEmpty
  >
</template>
