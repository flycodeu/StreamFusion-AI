import test from 'node:test'
import assert from 'node:assert/strict'
import {
  recordKind,
  resultSummary,
  platformStateLabel,
  imageStateText,
  platformStateTone,
} from '../src/features/events/eventStates.ts'

test('识别、告警和缺少类型的记录分别显示', () => {
  assert.equal(recordKind('ALARM'), '告警')
  assert.equal(recordKind('RECOGNITION'), '识别')
  for (const kind of [undefined, null, 'OTHER']) assert.equal(recordKind(kind), '检测')
})

test('识别摘要保留前导零、零和否，未识别的嵌套结构留在详情', () => {
  const data = {
    vehicleType: 'truck',
    plateText: '0012',
    count: 0,
    已装载: false,
    extension: { field: 'unknown' },
  }
  assert.deepEqual(resultSummary({ data, schemaVersion: 1 }), [
    { label: '车辆类型', value: '货车' },
    { label: '车牌号码', value: '0012' },
    { label: '数量', value: '0' },
    { label: '已装载', value: '否' },
  ])
  assert.deepEqual(resultSummary(null), [])
  assert.deepEqual(resultSummary({ data: { other: 1, values: [1, 2] } }), [])
  assert.equal(data.extension.field, 'unknown')
})

test('图片生成、上传、归档和上报独立显示，未知状态不回显原始值', () => {
  assert.equal(imageStateText(null, false), '未开启采集')
  assert.equal(imageStateText(null, true), '待生成')
  assert.equal(imageStateText({ storageState: 'FAILED' }, true), '上传失败')
  assert.equal(imageStateText({ storageState: 'VERIFIED' }, true), '已归档')
  assert.equal(platformStateLabel('ACKED'), '平台已收')
  assert.equal(platformStateLabel('PENDING_EVIDENCE'), '待图片归档')
  assert.equal(platformStateTone('CONFLICT'), 'danger')
  assert.equal(imageStateText({ storageState: 'INTERNAL_MESSAGE' }, true), '状态待确认')
  assert.equal(platformStateLabel('INTERNAL_MESSAGE'), '状态待确认')
})
