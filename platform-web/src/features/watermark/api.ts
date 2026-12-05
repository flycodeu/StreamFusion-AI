import { request } from '../../api/client'
import { boolean, id, object, string } from '../../api/parse'

function policy(value: unknown) {
  const row = object(value)
  return {
    visible: boolean(row.visible),
    fullIp: boolean(row.fullIp),
    version: id(row.version),
  }
}

export type WatermarkPolicy = ReturnType<typeof policy>

export function parseDisplay(value: unknown) {
  const row = object(value)
  return {
    text: string(row.text),
    version: id(row.version),
  }
}

export async function loadPolicy() {
  return (
    await request({ path: '/watermark/policy', method: 'GET', successStatus: 200, decode: policy })
  ).data
}

export async function savePolicy(body: WatermarkPolicy) {
  return (
    await request({
      path: '/watermark/policy',
      method: 'PUT',
      body,
      successStatus: 200,
      decode: policy,
    })
  ).data
}
