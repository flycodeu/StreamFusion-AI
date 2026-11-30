import { request } from '../client'
import { empty, id, list, object, integer, string } from '../parse'
import { parseGroup, parseImpact } from './types'
import type { CameraGroup } from './types'
export interface GroupInput {
  name: string
  parentId: string | null
  sortOrder: number
  remark: string | null
}
function parsePlacement(value: unknown) {
  const row = object(value)
  return {
    deviceId: id(row.deviceId),
    version: id(row.version),
    lifecycle: string(row.lifecycle),
    groupIds: list(row.groupIds, id),
  }
}
export async function getDevicePlacements(deviceId: string) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/groups`,
      method: 'GET',
      successStatus: 200,
      decode: parsePlacement,
    })
  ).data
}
export async function getGroupTree(signal?: AbortSignal) {
  return (
    await request({
      path: '/camera-groups/tree',
      method: 'GET',
      successStatus: 200,
      signal,
      decode: (v) => list(v, parseGroup),
    })
  ).data
}
type DeviceGroupChange = { version: string; groupIds: string[] }
export async function previewDeviceMove(deviceId: string, input: DeviceGroupChange) {
  return (
    await request({
      path: `/camera-devices/${id(deviceId)}/groups/preview`,
      method: 'POST',
      body: input,
      successStatus: 200,
      decode: (v) => {
        const row = object(v)
        return {
          current: parsePlacement(row.current),
          groupIds: list(row.groupIds, id),
          affectedDeviceCount: integer(row.affectedDeviceCount),
          gainedUserCount: integer(row.gainedUserCount),
          lostUserCount: integer(row.lostUserCount),
          confirmation: string(row.confirmation),
        }
      },
    })
  ).data
}
export async function moveDevice(
  deviceId: string,
  input: DeviceGroupChange & { confirmation: string },
) {
  await request({
    path: `/camera-devices/${id(deviceId)}/groups`,
    method: 'PUT',
    body: input,
    successStatus: 200,
    decode: parsePlacement,
  })
}
export async function createGroup(input: GroupInput) {
  return (
    await request({
      path: '/camera-groups',
      method: 'POST',
      body: input,
      successStatus: 201,
      decode: parseGroup,
    })
  ).data
}
export async function updateGroup(
  groupId: string,
  input: GroupInput & { version: string; confirmation?: string },
) {
  return (
    await request({
      path: `/camera-groups/${id(groupId)}`,
      method: 'PUT',
      body: input,
      successStatus: 200,
      decode: parseGroup,
    })
  ).data
}
export async function previewGroupMove(
  group: Pick<CameraGroup, 'groupId' | 'version'>,
  targetParentId: string | null,
) {
  return (
    await request({
      path: `/camera-groups/${id(group.groupId)}/move-preview`,
      method: 'POST',
      body: { version: group.version, targetParentId },
      successStatus: 200,
      decode: parseImpact,
    })
  ).data
}
export async function deleteGroup(group: Pick<CameraGroup, 'groupId' | 'version'>) {
  await request({
    path: `/camera-groups/${id(group.groupId)}`,
    method: 'DELETE',
    ifMatch: `"${id(group.version)}"`,
    successStatus: 200,
    decode: empty,
  })
}
export async function previewCameraMove(
  cameraId: string,
  cameraVersion: string,
  targetGroupId: string,
) {
  return (
    await request({
      path: `/cameras/${id(cameraId)}/move-preview`,
      method: 'POST',
      body: { cameraVersion, targetGroupId },
      successStatus: 200,
      decode: parseImpact,
    })
  ).data
}
export async function previewCameraLifecycle(
  cameraId: string,
  cameraVersion: string,
  targetLifecycle: 'ENABLED' | 'DISABLED',
) {
  return (
    await request({
      path: `/cameras/${id(cameraId)}/lifecycle-preview`,
      method: 'POST',
      body: { cameraVersion, targetLifecycle },
      successStatus: 200,
      decode: parseImpact,
    })
  ).data
}
