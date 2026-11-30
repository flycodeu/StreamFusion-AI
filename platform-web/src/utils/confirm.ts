import { ElMessageBox } from 'element-plus'

/**
 * Shared danger confirmation dialog with standard warning styling and cancel/close dismissal
 * handling. Returns `true` when confirmed, `false` when cancelled/closed, and rethrows unexpected
 * errors.
 */
export async function confirmDanger(
  message: string,
  title: string,
  confirmButtonText = '确认删除',
): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, title, {
      type: 'warning',
      confirmButtonClass: 'el-button--danger',
      confirmButtonText,
      cancelButtonText: '取消',
    })
    return true
  } catch (cause) {
    if (cause === 'cancel' || cause === 'close') return false
    throw cause
  }
}
