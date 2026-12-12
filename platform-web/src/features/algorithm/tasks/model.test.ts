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
  nextTimePoint,
  observationConflict,
  polygonValid,
  rectanglePoints,
  regionShapeLabel,
  regionTypeLabel,
  resizeRectangle,
  resolutionPresetKey,
  runModeLabel,
  samplingBounds,
  samplingSummary,
  schedule,
  scheduleModeLabel,
  scheduleSummary,
  setObservationMode,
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
    expect(statusLabel('LEASE_EXPIRED')).toBe('执行租约已到期')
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
    expect(samplingBounds.FPS.max).toBe(60)
    expect(samplingBounds.EVERY_N_SECONDS.max).toBe(86400)
    expect(samplingSummary({ mode: 'EVERY_N_SECONDS', value: 5 })).toBe('每隔 5 秒分析 1 帧')
  })

  it('每个场景按有效帧数截止，切换方式时保留本次最长观察时长', () => {
    const plan = schedule('INTERVAL')
    plan.observeSeconds = 21
    setObservationMode(plan, 'frames')
    expect(plan).toMatchObject({ observeFrames: 3, observeSeconds: null, timeoutSeconds: 21 })
    expect(scheduleSummary(plan)).toContain('每个场景各完成 3 帧有效分析，最长 21 秒')
    setObservationMode(plan, 'seconds')
    expect(plan).toMatchObject({ observeFrames: null, observeSeconds: 21, timeoutSeconds: 21 })
    expect(scheduleSummary(plan)).toContain('观察 21 秒')
  })

  it('短周期限制按帧的观察上限，历史超时保留，改为时刻触发后可转回时长', () => {
    const plan = schedule('INTERVAL')
    Object.assign(plan, {
      intervalSeconds: 5,
      observeFrames: 3,
      observeSeconds: null,
      timeoutSeconds: 15,
    })
    const saved = structuredClone(plan)
    expect(scheduleSummary(plan)).toContain('最长 5 秒')
    expect(observationConflict(plan)).toContain('缩短超时')
    setObservationMode(plan, 'seconds')
    expect(plan).toEqual(saved)
    plan.intervalSeconds = null
    plan.times = ['23:59', '00:01']
    expect(observationConflict(plan)).toBe('')
    expect(scheduleSummary(plan)).toContain('最长 15 秒')
    expect(scheduleSummary(plan)).toContain('最晚在下次巡检时刻结束')
    setObservationMode(plan, 'seconds')
    expect(plan).toMatchObject({
      times: ['23:59', '00:01'],
      observeFrames: null,
      observeSeconds: 15,
    })
  })

  it('轮巡时长须短于周期，定点巡检允许时长等于周期', () => {
    const patrol = schedule('PATROL')
    patrol.intervalSeconds = patrol.observeSeconds
    expect(observationConflict(patrol)).toContain('短于')
    setObservationMode(patrol, 'frames')
    expect(patrol.observeFrames).toBeNull()
    const plan = schedule('INTERVAL')
    plan.intervalSeconds = plan.observeSeconds
    expect(observationConflict(plan)).toBe('')
    plan.intervalSeconds = 29
    expect(observationConflict(plan)).toContain('不能超过')
  })

  it('新增巡检时刻避开已有时刻，最多可设置 48 个', () => {
    const times = ['09:00:00', '12:00', '15:00', '18:00', '21:00']
    for (let i = times.length; i < 48; i++) {
      const next = nextTimePoint(times) ?? ''
      expect(next).toMatch(/^([01]\d|2[0-3]):[0-5]\d$/)
      expect(times.map((time) => time.slice(0, 5))).not.toContain(next)
      times.push(next)
    }
    expect(nextTimePoint(times)).toBeUndefined()
  })

  it('按时刻触发时计算相邻和跨日窗口的上限，不重排草稿', () => {
    const plan = schedule('INTERVAL')
    setObservationMode(plan, 'frames')
    plan.intervalSeconds = null
    plan.times = ['23:59:00', '09:00', '00:00']
    plan.timeoutSeconds = 90
    expect(scheduleSummary(plan)).toContain('各时刻观察上限为 60～90 秒')
    expect(plan.times).toEqual(['23:59:00', '09:00', '00:00'])
    plan.times = ['18:00', '06:00']
    plan.timeoutSeconds = 86400
    expect(scheduleSummary(plan)).toContain('最长 43200 秒')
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
