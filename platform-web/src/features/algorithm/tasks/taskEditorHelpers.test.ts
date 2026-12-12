import { describe, expect, it } from 'vitest'
import { resolveDefaults } from '../parameters'
import { binding, fresh, type NodeOption, type Scene } from './model'
import { trackingLookup, trackingWarning } from './scenarioTracking'
import {
  advancedOverrideCount,
  buildPublishReview,
  hasScenarioOverrides,
  scenarioSummary,
  startupIssue,
} from './taskEditorHelpers'

function makeScene(overrides: Partial<Scene> = {}): Scene {
  return {
    id: 'sc-1',
    name: '安全帽',
    scenarioCode: 'helmet_missing',
    enabled: true,
    parameterRevision: 'rev-1',
    defaults: {
      ...resolveDefaults(null),
      extras: [{ key: 'min_count', label: '最小人数', type: 'NUMBER', defaultValue: 2 }],
    },
    ...overrides,
  }
}

describe('taskEditorHelpers', () => {
  it('computes override indicators and scenario summary cleanly', () => {
    const scene = makeScene()
    const item = binding(scene)
    expect(hasScenarioOverrides(item)).toBe(false)
    expect(advancedOverrideCount(item)).toBe(0)
    expect(scenarioSummary(item, scene)).toBe('置信度 0.60 · 持续 2s · 共用区域')

    item.confidence = 0.75
    item.trackFps = 5
    item.sampling = fresh().sampling
    item.regionMode = 'CUSTOM'
    expect(hasScenarioOverrides(item)).toBe(true)
    expect(advancedOverrideCount(item)).toBe(2)
    expect(scenarioSummary(item, scene)).toBe('置信度 0.75 · 持续 2s · 待画区')
  })

  it('builds publish change notices for inherited defaults while skipping user overrides', () => {
    const scene = makeScene()
    const b1 = binding(scene)
    b1.confidence = 0.85
    b1.extraOverrides = { min_count: 4 }

    const { notices, trackingWarning: warning } = buildPublishReview(
      [b1],
      { [scene.id]: scene },
      ['默认冷却时间调整为 90 秒'],
      [
        {
          id: b1.taskScenarioId,
          params: {
            confidence: 0.85,
            holdSeconds: 5,
            cooldownSeconds: 60,
            min_count: 10,
            new_flag: true,
          },
          hitRule: 'BOTTOM_CENTER',
          overlapFraction: null,
        },
      ],
    )

    expect(warning).toBe('')
    expect(notices).toEqual([
      { target: '相对上一发布版变更', before: '上一版配置', after: '默认冷却时间调整为 90 秒' },
      { target: '安全帽 · 持续判定（秒）', before: '2s', after: '5s' },
      { target: '安全帽 · new_flag', before: '算法默认', after: 'true' },
      { target: '安全帽 · 区域命中方式', before: '目标中心', after: '脚底中心' },
    ])
  })

  it.each(['custom_forklift', 'vehicle_recognition'])(
    'warns before publishing %s when an inherited duration requires tracking',
    (scenarioCode) => {
      const scene = makeScene({ scenarioCode })
      const tracking = trackingLookup(
        [{ id: 'n', name: '节点', online: true, scenarioTracking: { [scenarioCode]: true } }],
        'n',
      )
      const item = binding(scene)
      expect(trackingWarning(item, scene, tracking(scenarioCode))).toBe('')
      item.trackFps = 0
      expect(trackingWarning(item, scene, tracking(scenarioCode))).toContain('不会产生持续判定结果')
      item.holdSeconds = 0
      expect(trackingWarning(item, scene, tracking(scenarioCode))).toBe('')

      item.holdSeconds = null
      const review = (holdSeconds: number) =>
        buildPublishReview(
          [item],
          { [scene.id]: scene },
          [],
          [
            {
              id: item.taskScenarioId,
              params: { holdSeconds, confidence: 0.6, cooldownSeconds: 60, min_count: 2 },
              hitRule: 'CENTER',
              overlapFraction: null,
            },
          ],
          tracking,
        )
      expect(review(2).notices).toEqual([])
      expect(review(2).trackingWarning).toContain(scene.name)
      expect(review(0).trackingWarning).toBe('')
    },
  )

  it('chooses the designated node and uses conditional advice for mixed or absent metadata', () => {
    const scene = makeScene()
    const item = { ...binding(scene), trackFps: 0 }
    const node = (id: string, flag: boolean): NodeOption => ({
      id,
      name: id,
      online: true,
      schedulable: 'ACTIVE',
      scenarioTracking: { [scene.scenarioCode]: flag },
    })
    const required = node('a', true)
    const optional = node('b', false)
    const warning = (nodes: NodeOption[], target: string | null = null) =>
      trackingWarning(item, scene, trackingLookup(nodes, target)(scene.scenarioCode))
    expect(warning([required, optional], 'a')).toContain('不会产生持续判定结果')
    expect(warning([required, optional], 'b')).toBe('')
    expect(warning([required, optional])).toContain('要求不同')
    expect(warning([required, optional], 'absent')).toContain('暂时无法确认')
    expect(warning([required, { ...optional, scenarioTracking: null }])).toContain('暂时无法确认')
    expect(warning([{ ...optional, scenarioTracking: {} }])).toContain('暂时无法确认')
    expect(warning([])).toContain('暂时无法确认')
    expect(
      warning([
        optional,
        { ...required, online: false },
        { ...required, schedulable: 'DRAINING' },
        { ...required, runtimeState: 'UNAVAILABLE' },
        { ...required, scenarioTracking: { another_scene: true } },
      ]),
    ).toBe('')
  })

  it('录像授权问题定位到最终生效的取证设置', () => {
    const scene = makeScene()
    const draft = fresh()
    const item = binding(scene)
    draft.scenarios = [item]
    draft.evidence.postRecordSeconds = 300
    const destinations: [string, number | undefined][] = []
    const issue = () =>
      startupIssue('scenarios[0].evidence', draft, { [scene.id]: scene }, [], (target, index) =>
        destinations.push([target, index]),
      )
    expect(issue().message).toContain('允许告警录像')
    expect(issue().actionLabel).toBe('调整任务录像')
    issue().action?.()
    item.evidence = { ...draft.evidence, postRecordSeconds: 0, preRecordSeconds: 5 }
    expect(issue().actionLabel).toBe('调整场景录像')
    issue().action?.()
    expect(destinations).toEqual([
      ['evidence', undefined],
      ['evidence', 0],
    ])
  })

  it('guides frame validation by first-to-last span and by the next observation deadline', () => {
    const scene = makeScene()
    const draft = fresh()
    draft.scenarios = [binding(scene)]
    Object.assign(draft.schedule, { mode: 'INTERVAL', observeFrames: 3, timeoutSeconds: 15 })
    const issue = (key: string) =>
      startupIssue('scenarios[0].' + key, draft, { [scene.id]: scene }, [], () => {})
    expect(issue('holdSeconds').message).toContain('首帧到最后一帧')
    expect(issue('sampling').message).toContain('下一次观察开始前')
  })
})
