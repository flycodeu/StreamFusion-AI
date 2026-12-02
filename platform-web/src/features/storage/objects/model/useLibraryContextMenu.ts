import { nextTick, ref, type Ref } from 'vue'
import type { DropdownInstance } from 'element-plus'
import type { StorageScope } from '../../api/types'
import type { StorageBrowserEntry, StorageMenuEvent } from '../components/StorageEntryBrowser.vue'
import { folderName } from './file-browser'

/** Coordinates the virtual-anchored context menu for both folder-tree nodes and file-browser rows. */
export function useLibraryContextMenu(options: {
  entryMenu: Ref<DropdownInstance | undefined>
  scopes: () => StorageScope[]
  busy: Ref<boolean>
  mutating: Ref<boolean>
}) {
  const menuEntry = ref<StorageBrowserEntry | null>(null)
  const menuAnchor = ref({ getBoundingClientRect: () => new globalThis.DOMRect(0, 0, 0, 0) })
  let menuGeneration = 0

  function closeMenu() {
    menuGeneration++
    options.entryMenu.value?.handleClose()
    menuEntry.value = null
  }

  async function showMenu(event: StorageMenuEvent, entry: StorageBrowserEntry) {
    if (options.busy.value || options.mutating.value) return
    options.entryMenu.value?.handleClose()
    const current = ++menuGeneration
    const rect = (
      event.currentTarget as InstanceType<typeof globalThis.HTMLElement>
    ).getBoundingClientRect()
    const x = ('clientX' in event && event.clientX) || rect.right
    const y = ('clientY' in event && event.clientY) || rect.bottom
    menuAnchor.value = { getBoundingClientRect: () => new globalThis.DOMRect(x, y, 0, 0) }
    menuEntry.value = entry
    await nextTick()
    if (current === menuGeneration) options.entryMenu.value?.handleOpen()
  }

  function treeMenu(event: StorageMenuEvent, id: string, directory: string) {
    closeMenu()
    const target = options.scopes().find((row) => row.scopeId === id)
    if (!target || !directory) return
    const full = target.prefix + directory
    void showMenu(event, {
      scopeId: id,
      key: `${id}:${full}`,
      name: folderName(full),
      folder: true,
      full,
      file: null,
    })
  }

  return {
    menuEntry,
    menuAnchor,
    closeMenu,
    showMenu,
    treeMenu,
  }
}
