import { validCameraHost } from '../model/address'
import type { ManualCameraCreate } from './api/types'
import type { DeviceCreate } from './api/api'

export function newManualCamera() {
  return {
    name: '',
    remark: '',
    host: '',
    port: 80,
    scheme: 'http' as 'http' | 'https',
    adapterType: '',
    vendorHint: '',
    username: '',
    password: '',
  }
}
export type ManualCameraDraft = ReturnType<typeof newManualCamera> & { rtspPort?: number }
export type DeviceInputField =
  'name' | 'host' | 'port' | 'rtspPort' | 'username' | 'password' | 'sourceId' | 'vendorHint'
export interface DeviceInputIssue {
  field: DeviceInputField
  message: string
}

export function deviceConnectionIssue(
  form: Pick<ManualCameraDraft, 'host' | 'port' | 'rtspPort' | 'username' | 'password'>,
): DeviceInputIssue | null {
  if (!form.host.trim()) return { field: 'host', message: '请填写设备IP。' }
  if (!validCameraHost(form.host.trim()))
    return { field: 'host', message: '请输入有效的 IP 或域名，例如 192.168.1.10。' }
  if (!Number.isInteger(form.port) || form.port < 1 || form.port > 65535)
    return { field: 'port', message: '管理端口应在 1～65535 之间。' }
  if (
    form.rtspPort != null &&
    (!Number.isInteger(form.rtspPort) || form.rtspPort < 1 || form.rtspPort > 65535)
  )
    return { field: 'rtspPort', message: '视频端口应在 1～65535 之间。' }
  if (!!form.username !== !!form.password)
    return {
      field: form.username ? 'password' : 'username',
      message: form.username ? '请填写此账号的密码。' : '请填写与密码对应的用户名。',
    }
  return null
}
export function manualCameraError(form: ManualCameraDraft) {
  if (!form.name.trim()) return '请填写相机名称。'
  return deviceConnectionIssue(form)?.message ?? ''
}
export function manualCameraInput(
  form: ManualCameraDraft,
): Omit<ManualCameraCreate, 'clientRequestId'> {
  return {
    name: form.name.trim(),
    remark: form.remark.trim() || null,
    connection: {
      host: form.host.trim(),
      port: form.port,
      scheme: form.scheme,
      ...(form.rtspPort != null && form.rtspPort !== 554 ? { rtspPort: form.rtspPort } : {}),
      ...(form.adapterType ? { adapterType: form.adapterType } : {}),
      ...(form.vendorHint.trim() ? { vendorHint: form.vendorHint.trim() } : {}),
      ...(form.username && form.password
        ? { username: form.username, password: form.password }
        : {}),
    },
  }
}

export function manualDeviceInput(form: ManualCameraDraft): Omit<DeviceCreate, 'clientRequestId'> {
  const firstChannel = manualCameraInput(form)
  return { localName: firstChannel.name, remark: firstChannel.remark, firstChannel }
}
