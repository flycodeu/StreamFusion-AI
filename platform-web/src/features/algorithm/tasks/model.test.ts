import { describe, expect, it } from 'vitest'
import {
  actualStatusTag,
  binding,
  contentRect,
  desiredStatusTag,
  formatProfileSummary,
  formatResolution,
  fresh,
  isAxisAlignedRectangle,
  moveVertex,
  polygonValid,
  rectanglePoints,
  regionShapeLabel,
  regionTypeLabel,
  resizeRectangle,
  resolutionPresetKey,
  runModeLabel,
  samplingSummary,
  schedule,
  scheduleModeLabel,
  scheduleSummary,
  statusLabel,
  translatePolygon,
} from './model'

describe('任务绑定参数', () => {
  it('选中有场景默认值的编码时保留逐项继承', () => {
    const b = binding({
      id: '1001',
      name: '未戴安全帽',
      scenarioCode: 'helmet_missing',
      enabled: true,
      parameterRevision: 'standard-1',
      defaults: {
        confidence: 0.72,
        holdSeconds: 2,
        cooldownSeconds: 60,
        hitRule: 'OVERLAP',
        overlapFraction: 0.4,
      },
    })
    expect(b).toMatchObject({
      scenarioId: '1001',
      confidence: null,
      holdSeconds: null,
      cooldownSeconds: null,
      hitRule: null,
      overlapFraction: null,
    })
  })
})

describe('任务画区与几何编辑', () => {
  it('以有效画面换算坐标并拒绝自交区域', () => {
    expect(contentRect(800, 600, 1280, 720)).toEqual({ left: 0, top: 75, width: 800, height: 450 })
    const points = [
      { x: 0.1, y: 0.1 },
      { x: 0.9, y: 0.1 },
      { x: 0.9, y: 0.9 },
      { x: 0.1, y: 0.9 },
    ]
    expect(polygonValid(points)).toBe(true)
    expect(polygonValid([points[0], points[2], points[1], points[3]])).toBe(false)
  })

  it('识别轴对齐矩形并支持拖角点缩放与整体平移不越界', () => {
    const rect = rectanglePoints({ x: 0.2, y: 0.3 }, { x: 0.6, y: 0.7 })
    expect(isAxisAlignedRectangle(rect)).toBe(true)
    expect(regionShapeLabel(rect)).toBe('矩形')

    const resized = resizeRectangle(rect, 2, { x: 0.85, y: 0.9 })
    expect(isAxisAlignedRectangle(resized)).toBe(true)
    expect(resized).toEqual([
      { x: 0.2, y: 0.3 },
      { x: 0.85, y: 0.3 },
      { x: 0.85, y: 0.9 },
      { x: 0.2, y: 0.9 },
    ])

    // 平移超过 1 时自动贴边钳制，不越出画面
    const moved = translatePolygon(resized, 0.5, 0.5)
    expect(moved[1].x).toBe(1)
    expect(moved[2].y).toBe(1)
    expect(moved[0].x).toBe(0.35)
    expect(moved[0].y).toBe(0.4)
  })

  it('支持多边形单顶点拖拽并钳制在 0~1 内', () => {
    const triangle = [
      { x: 0.2, y: 0.2 },
      { x: 0.8, y: 0.3 },
      { x: 0.5, y: 0.8 },
    ]
    expect(isAxisAlignedRectangle(triangle)).toBe(false)
    expect(regionShapeLabel(triangle)).toBe('3边形')

    const moved = moveVertex(triangle, 1, { x: 1.4, y: -0.2 })
    expect(moved[1]).toEqual({ x: 1, y: 0 })
    expect(polygonValid(moved)).toBe(true)
  })
})

describe('任务展示与状态语义', () => {
  it('区分期望与实际状态语义色并输出通俗标签', () => {
    expect(statusLabel('RUNNING')).toBe('运行中')
    expect(desiredStatusTag('RUNNING')).toBe('success')
    expect(desiredStatusTag('DRAFT')).toBe('warning')
    expect(actualStatusTag('FAILED')).toBe('danger')
    expect(actualStatusTag('PENDING_SYNC')).toBe('warning')
    expect(actualStatusTag('STOPPED')).toBe('info')
    expect(regionTypeLabel('INCLUDE')).toBe('检测区')
    expect(regionTypeLabel('EXCLUDE')).toBe('屏蔽区')
  })

  it('格式化码流与巡检计划摘要', () => {
    expect(
      formatProfileSummary({
        streamProfileId: 'p1',
        label: '主码流',
        usage: 'MAIN',
        enabled: true,
        configured: true,
        videoCodec: 'H264',
        width: 1920,
        height: 1080,
        frameRate: 25,
        bitrateKbps: 2048,
      }),
    ).toBe('主码流 · 1920×1080 · 25 FPS · H264 · 2048 kbps')

    expect(scheduleSummary(schedule('CONTINUOUS'))).toBe('实时监控')
    expect(scheduleSummary(schedule('PATROL'))).toContain('定时轮巡')
    expect(samplingSummary({ mode: 'FPS', value: 1 })).toBe('每秒分析 1 帧')
    expect(samplingSummary({ mode: 'EVERY_N_SECONDS', value: 5 })).toBe('每隔 5 秒分析 1 帧')
  })

  it('明确分辨率识别预置档位、自定义尺寸并正确格式化', () => {
    expect(fresh().inferenceResolution).toBeNull()
    expect(resolutionPresetKey(null)).toBe('ORIGINAL')
    expect(resolutionPresetKey({ width: 960, height: 540 })).toBe('960x540')
    expect(resolutionPresetKey({ width: 1280, height: 720 })).toBe('1280x720')
    expect(resolutionPresetKey({ width: 1920, height: 1080 })).toBe('1920x1080')
    expect(resolutionPresetKey({ width: 960, height: 720 })).toBe('CUSTOM')

    expect(formatResolution(null)).toBe('原画质')
    expect(formatResolution(null, { width: 1920, height: 1080 })).toBe('原画质（1920 × 1080）')
    expect(formatResolution({ width: 1280, height: 720 })).toBe('1280 × 720')

    expect(scheduleModeLabel('CONTINUOUS')).toBe('实时监控')
    expect(scheduleModeLabel('PATROL')).toBe('定时轮巡')
    expect(scheduleModeLabel('INTERVAL')).toBe('定点巡检')
    expect(runModeLabel('SHADOW')).toBe('试运行')
    expect(runModeLabel('PRODUCTION')).toBe('正式运行')
  })
})
