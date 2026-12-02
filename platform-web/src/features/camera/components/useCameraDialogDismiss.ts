import { computed, inject, onScopeDispose, provide, ref, shallowReactive } from 'vue'
import type { InjectionKey } from 'vue'

interface Guard {
  busy: () => boolean
  confirm?: () => Promise<boolean>
}

// An embedded editor can be saving while the outer form is idle.
const guardKey: InjectionKey<Set<Guard>> = Symbol('camera-dialog-dismiss')

export function useCameraDialogDismiss(busy?: Guard['busy'], confirm?: Guard['confirm']) {
  const parent = inject(guardKey, null)
  const guards = parent ?? shallowReactive(new Set<Guard>())
  if (!parent) provide(guardKey, guards)
  if (busy) {
    const guard = { busy, confirm }
    guards.add(guard)
    onScopeDispose(() => guards.delete(guard))
  }
  const asking = ref(false)
  const blocked = computed(() => [...guards].some((guard) => guard.busy()))
  async function dismiss(close: () => void) {
    if (asking.value || blocked.value) return
    asking.value = true
    try {
      for (const guard of guards) {
        if (guard.confirm && !(await guard.confirm())) return
      }
      if (!blocked.value) close()
    } finally {
      asking.value = false
    }
  }
  return { blocked, dismiss }
}
