import { nextTick } from 'vue'

export async function focusCameraField(container: globalThis.HTMLElement | undefined, key: string) {
  await nextTick()
  const field = container?.querySelector?.<globalThis.HTMLElement>(`[data-field="${key}"]`)
  if (!field) return
  const disclosure = field.closest('details')
  if (disclosure) disclosure.open = true
  field.scrollIntoView({ block: 'nearest' })
  const input =
    field.querySelector<globalThis.HTMLElement>('input[aria-invalid="true"]') ??
    field.querySelector<globalThis.HTMLElement>(
      'input:not([disabled]), textarea, button:not([disabled])',
    )
  input?.focus({ preventScroll: true })
}
