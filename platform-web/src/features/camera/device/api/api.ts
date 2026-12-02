import { request } from '../../../../api/client'
import { boolean, empty, id, integer, object, page, string } from '../../../../api/parse'
import {
  parseCamera,
  parseProfile,
  parseDeviceChannel,
  parseDeviceGroup,
  parseDeviceInfo,
} from './types'
import type {
  Camera,
  ManualCameraCreate,
  CameraUpdate,
  InitialProfile,
  Lifecycle,
  ProfileUpdate,
} from './types'

export async function getCameraOptions(): Promise<{
  canManageShared: boolean
  manualStorageReady: boolean
}> {
  return (
    await request({
      path: '/cameras/options',
      method: 'GET',
      successStatus: 200,
      decode: (v) => ({
        canManageShared: boolean(object(v).canManageShared),
        manualStorageReady: boolean(object(v).manualStorageReady),
      }),
    })
  ).data
}
export async function getCameras(query: {
  page: number
  size: number
  name?: string
  lifecycle?: Lifecycle
  groupId?: string
  includeDescendants?: boolean
  sourceId?: string
}) {
  return (
    await request({
      path: '/cameras/page',
      method: 'GET',
      params: query,
      successStatus: 200,
      decode: (v) => page(v, parseCamera),
    })
  ).data
}
export async function getCamera(cameraId: string, signal?: AbortSignal): Promise<Camera> {
  return (
    await request({
      path: `/cameras/${id(cameraId)}`,
      method: 'GET',
      successStatus: 200,
      decode: parseCamera,
      timeoutMs: 10000,
      signal,
    })
  ).data
}
export async function createCamera(input: ManualCameraCreate): Promise<{ cameraId: string }> {
  return (
    await request({
      path: '/cameras',
      method: 'POST',
      body: input,
      successStatus: 201,
      decode: (v) => ({ cameraId: id(object(v).cameraId) }),
    })
  ).data
}

export type DeviceCreate = {
  clientRequestId: string
  localName: string
  remark?: string | null
  deviceType?: 'IPC' | 'NVR' | 'DVR' | 'ENCODER' | 'UNKNOWN'
  firstChannel?: Omit<ManualCameraCreate, 'clientRequestId'>
}

export async function createCameraDevice(input: DeviceCreate) {
  return (
    await request({
      path: '/camera-devices',
      method: 'POST',
      body: input,
      successStatus: 201,
      decode: (value) => {
        const row = object(value)
        return {
          deviceId: id(row.deviceId),
          version: id(row.version),
          channelId: row.firstChannel == null ? null : id(object(row.firstChannel).channelId),
        }
      },
    })
  ).data
}

export type DeviceChannelDraft = {
  deviceVersion: string
  name: string
  remark?: string | null
} & ({ connection: ManualCameraCreate['connection'] } | { sourceId: string; sourceVersion: string })
export type DeviceChannelCreate = DeviceChannelDraft & { clientRequestId: string }

export async function addCameraDeviceChannel(deviceId: string, input: DeviceChannelCreate) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/channels`,
      method: 'POST',
      body: input,
      successStatus: 201,
      decode: (value) => ({ channelId: id(object(value).channelId) }),
    })
  ).data
}
export async function updateCamera(cameraId: string, input: CameraUpdate): Promise<Camera> {
  return (
    await request({
      path: `/cameras/${id(cameraId)}`,
      method: 'PUT',
      body: input,
      successStatus: 200,
      decode: parseCamera,
    })
  ).data
}
export async function deleteCamera(camera: Pick<Camera, 'cameraId' | 'version'>): Promise<void> {
  await request({
    path: `/cameras/${id(camera.cameraId)}`,
    method: 'DELETE',
    ifMatch: `"${id(camera.version)}"`,
    successStatus: 200,
    decode: empty,
  })
}
export async function createProfile(
  cameraId: string,
  input: Omit<InitialProfile, 'clientKey'> & { cameraVersion: string; clientRequestId: string },
) {
  return (
    await request({
      path: `/cameras/${id(cameraId)}/profiles`,
      method: 'POST',
      body: input,
      successStatus: 201,
      decode: (v) => ({ streamProfileId: id(object(v).streamProfileId) }),
    })
  ).data
}
export async function updateProfile(
  cameraId: string,
  streamProfileId: string,
  input: ProfileUpdate,
) {
  return (
    await request({
      path: `/cameras/${id(cameraId)}/profiles/${id(streamProfileId)}`,
      method: 'PUT',
      body: input,
      successStatus: 200,
      decode: parseProfile,
    })
  ).data
}
export async function deleteProfile(cameraId: string, streamProfileId: string, version: string) {
  await request({
    path: `/cameras/${id(cameraId)}/profiles/${id(streamProfileId)}`,
    method: 'DELETE',
    ifMatch: `"${id(version)}"`,
    successStatus: 200,
    decode: empty,
  })
}

export type CameraSearch = Parameters<typeof getCameras>[0]

export async function getCameraDevices(query: CameraSearch) {
  return (
    await request({
      path: '/camera-devices/page',
      method: 'GET',
      params: query,
      successStatus: 200,
      decode: (v) => page(v, parseDeviceGroup),
    })
  ).data
}
export async function getChannelsForDevice(deviceId: string, query: CameraSearch) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/channels`,
      method: 'GET',
      params: query,
      successStatus: 200,
      decode: (value) => page(value, parseDeviceChannel),
    })
  ).data
}

const assetRevision = /^[rk]-[a-f0-9]{64}$/

export async function getDeviceDeleteImpact(deviceId: string) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/asset/delete-impact`,
      method: 'GET',
      successStatus: 200,
      decode: (value) => {
        const row = object(value)
        const revision = string(row.revision)
        const channelCount = integer(row.channelCount)
        if (
          row.deviceId !== deviceId ||
          !assetRevision.test(revision) ||
          channelCount < 1 ||
          channelCount > 10000
        )
          throw new Error('delete impact')
        return { deviceId, revision, channelCount, removesSource: boolean(row.removesSource) }
      },
    })
  ).data
}

export async function deleteCameraDeviceAsset(
  deviceId: string,
  revision: string,
): Promise<boolean> {
  if (!assetRevision.test(revision)) throw new Error('delete impact')
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/asset`,
      method: 'DELETE',
      ifMatch: `"${revision}"`,
      timeoutMs: 30000,
      successStatus: 200,
      decode: (value) => boolean(object(value).removedSource),
    })
  ).data
}
export async function getCameraDevice(deviceId: string) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}`,
      method: 'GET',
      successStatus: 200,
      decode: parseDeviceInfo,
    })
  ).data
}
export async function updateCameraDevice(
  deviceId: string,
  input: {
    version: string
    localName?: string | null
    remark?: string | null
  },
) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}`,
      method: 'PUT',
      body: input,
      successStatus: 200,
      decode: parseDeviceInfo,
    })
  ).data
}
export async function deleteCameraDevice(deviceId: string, version: string): Promise<void> {
  await request({
    path: `/camera-devices/${id(deviceId)}`,
    method: 'DELETE',
    ifMatch: `"${id(version)}"`,
    successStatus: 200,
    decode: empty,
  })
}
