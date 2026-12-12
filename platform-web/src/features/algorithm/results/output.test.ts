import { expect, it } from 'vitest'
import outputCases from '../../../../../contracts/tests/fixtures/result-output.json'
import { resultKindLabel } from './model'
import { parseResultOutput, resultFields } from './output'

it.each(outputCases)('matches the cross-process output contract for $name', ({ valid, output }) => {
  if (valid) expect(parseResultOutput(output)).toEqual(output)
  else expect(() => parseResultOutput(output)).toThrow()
})

it('counts the whole output in UTF-8 bytes', () => {
  const output = { schemaVersion: 1, data: { value: '中'.repeat(2700) } }
  const size = new TextEncoder().encode(JSON.stringify(output)).length
  output.data.value += 'x'.repeat(8192 - size)
  expect(parseResultOutput(output)).toEqual(output)
  output.data.value += 'x'
  expect(() => parseResultOutput(output)).toThrow()
})

it('renders typed values with ordering and neutral fallbacks for new fields', () => {
  const data = {
    vehicleType: 'truck',
    mark: '000731',
    segments: ['A07', '002'],
    extra: { 重量: 0, unknownFlag: false },
    other: null,
  }
  const fields = resultFields(parseResultOutput({ schemaVersion: 1, data }))
  expect(fields.map((f) => f.value)).toEqual([
    '货车',
    '000731',
    'A07',
    '002',
    '0',
    '否',
    '暂无内容',
  ])
  expect(fields[0]?.label).toBe('车辆类型')
  expect(fields[4]?.label).toContain('重量')
  expect(JSON.stringify(fields)).not.toContain('unknownFlag')
  expect(resultKindLabel()).toBe('检测结果')
  expect(resultKindLabel('RECOGNITION')).toBe('识别记录')
  expect(resultKindLabel('ALARM')).toBe('异常告警')
})
it('retains absent legacy output and rejects out-of-contract payloads', () => {
  expect(parseResultOutput(undefined)).toBeNull()
  for (const data of [
    {},
    [],
    { text: '字'.repeat(3000) },
    { values: Array(65).fill(0) },
    { a: { b: { c: { d: { e: { f: { g: { h: 0 } } } } } } } },
    { a: Infinity },
  ])
    expect(() => parseResultOutput({ schemaVersion: 1, data })).toThrow()
  expect(() => parseResultOutput({ schemaVersion: 0, data: { ok: true } })).toThrow()
})
