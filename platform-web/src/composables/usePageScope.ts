import { getCurrentInstance, getCurrentScope, onBeforeUnmount, onScopeDispose } from 'vue'
import { sessionState } from '../session/state'

/** A delayed confirmation or response must still belong to this page and signed-in account. */
export function usePageScope() {
  let active = true
  const deactivate = () => {
    active = false
  }
  if (getCurrentInstance()) {
    onBeforeUnmount(deactivate)
  } else if (getCurrentScope()) {
    onScopeDispose(deactivate)
  }
  return () => {
    const epoch = sessionState.epoch
    const userId = sessionState.me?.user.id
    return () => active && sessionState.epoch === epoch && sessionState.me?.user.id === userId
  }
}
