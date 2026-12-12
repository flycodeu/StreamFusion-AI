import { integer, object } from '../../../api/parse'
import type { ResultOutput } from './model'

// Match the scene output limits. Only data that passed these checks is sent to the view.
function bounded(value: unknown, depth: number): boolean {
  if (depth > 8) return false
  if (value === null || typeof value === 'string' || typeof value === 'boolean') return true
  if (typeof value === 'number') return Number.isFinite(value)
  if (typeof value !== 'object') return false
  if (Array.isArray(value)) return value.length <= 64 && value.every((v) => bounded(v, depth + 1))
  const entries = Object.entries(value)
  return (
    entries.length <= 64 &&
    entries.every(([key, v]) => key.length > 0 && [...key].length <= 64 && bounded(v, depth + 1))
  )
}

export function parseResultOutput(value: unknown): ResultOutput | null {
  if (value == null) return null
  const row = object(value)
  const schemaVersion = integer(row.schemaVersion)
  const data = object(row.data)
  if (
    schemaVersion < 1 ||
    schemaVersion > 65535 ||
    Object.keys(row).length !== 2 ||
    !Object.keys(data).length ||
    !bounded(data, 1) ||
    new TextEncoder().encode(JSON.stringify(row)).length > 8192
  )
    throw new Error('result output')
  return { schemaVersion, data }
}

const labels: Readonly<Record<string, string>> = {
  vehicleType: '车辆类型',
  plateText: '车牌号码',
  plateNumber: '车牌号码',
  licensePlate: '车牌号码',
  plateColor: '车牌颜色',
  color: '颜色',
  mark: '标识',
  segments: '分段内容',
  values: '数值',
  text: '文字',
  number: '号码',
  count: '数量',
  name: '名称',
  type: '类型',
  value: '内容',
}
const vehicles: Readonly<Record<string, string>> = {
  car: '小汽车',
  truck: '货车',
  bus: '客车',
  motorcycle: '摩托车',
  vehicle: '车辆',
}

export interface ResultField {
  label: string
  value: string
}

// Preserve order, leading zeroes, false and zero. New fields need no per-scene schema.
export function resultFields(output: ResultOutput | null): ResultField[] {
  if (!output) return []
  const fields: ResultField[] = []
  function visit(value: unknown, label: string, key: string) {
    if (Array.isArray(value) && value.length) {
      value.forEach((item, i) => visit(item, `${label} · 第 ${i + 1} 项`, key))
      return
    }
    if (value && typeof value === 'object' && Object.keys(value).length) {
      Object.entries(value).forEach(([field, item], i) => {
        const display = Object.hasOwn(labels, field)
          ? labels[field]!
          : /[\u3400-\u9fff]/u.test(field)
            ? field
            : `结果项 ${i + 1}`
        visit(item, label ? `${label} / ${display}` : display, field)
      })
      return
    }
    const text =
      value == null || value === '' || typeof value === 'object'
        ? '暂无内容'
        : typeof value === 'boolean'
          ? value
            ? '是'
            : '否'
          : key === 'vehicleType' && typeof value === 'string' && Object.hasOwn(vehicles, value)
            ? vehicles[value]!
            : String(value)
    fields.push({ label, value: text })
  }
  visit(output.data, '', '')
  return fields
}
