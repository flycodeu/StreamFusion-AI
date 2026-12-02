/** 网段扫描管理端口胶囊输入、预设快捷添加及粘贴解析状态逻辑。 */
import { ref, type Ref } from 'vue'

export type ScanIssue = {
  field: 'cidr' | 'start' | 'end' | 'ports'
  message: string
}

export const COMMON_SCAN_PORTS = ['80', '443', '8000', '8080'] as const

export function useScanPorts(
  formDisabled: Ref<boolean>,
  issue: Ref<ScanIssue | null>,
  portInput: Ref<globalThis.HTMLInputElement | undefined>,
) {
  const ports = ref(['80', '443'])
  const portDraft = ref('')

  function commitPortDraft(raw = portDraft.value): boolean {
    const trimmed = raw.trim()
    if (!trimmed) {
      portDraft.value = ''
      return true
    }
    const tokens = trimmed.split(/[\s,，;；]+/).filter(Boolean)
    const parsed: string[] = []
    for (const token of tokens) {
      if (!/^\d+$/.test(token)) {
        issue.value = { field: 'ports', message: '端口应为 1～65535 的整数。' }
        return false
      }
      const num = Number(token)
      if (!Number.isInteger(num) || num < 1 || num > 65535) {
        issue.value = { field: 'ports', message: '端口应为 1～65535 的整数。' }
        return false
      }
      const normalized = String(num)
      if (!parsed.includes(normalized)) parsed.push(normalized)
    }
    const next = parsed.filter((item) => !ports.value.includes(item))
    if (!next.length) {
      if (parsed.length === 1) {
        issue.value = { field: 'ports', message: `端口 ${parsed[0]} 已添加，请勿重复输入。` }
        return false
      }
      portDraft.value = ''
      return true
    }
    if (ports.value.length + next.length > 4) {
      issue.value = { field: 'ports', message: '最多填写 4 个不同的管理端口。' }
      return false
    }
    ports.value.push(...next)
    portDraft.value = ''
    if (issue.value?.field === 'ports') issue.value = null
    return true
  }

  function addCommonPort(port: string) {
    if (formDisabled.value || ports.value.length >= 4 || ports.value.includes(port)) return
    ports.value.push(port)
    if (issue.value?.field === 'ports') issue.value = null
  }

  function removePort(index: number) {
    if (formDisabled.value) return
    ports.value.splice(index, 1)
  }

  function focusPortInput() {
    if (!formDisabled.value) portInput.value?.focus()
  }

  function onPortKeydown(event: globalThis.KeyboardEvent) {
    if (['Enter', ',', '，', ' ', ';', '；'].includes(event.key)) {
      event.preventDefault()
      commitPortDraft()
    } else if (event.key === 'Backspace' && !portDraft.value && ports.value.length) {
      ports.value.pop()
    }
  }

  function onPortPaste(event: globalThis.ClipboardEvent) {
    const text = event.clipboardData?.getData('text') ?? ''
    if (/[\s,，;；]/.test(text.trim())) {
      event.preventDefault()
      commitPortDraft(text)
    }
  }

  return {
    ports,
    portDraft,
    commitPortDraft,
    addCommonPort,
    removePort,
    focusPortInput,
    onPortKeydown,
    onPortPaste,
  }
}
