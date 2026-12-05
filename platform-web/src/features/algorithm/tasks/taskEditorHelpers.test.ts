import { describe, expect, it } from 'vitest'
import { resolveDefaults } from '../parameters'
import { binding, fresh, type Scene } from './model'
import {
  advancedOverrideCount,
  buildPublishChangeNotices,
  hasScenarioOverrides,
  scenarioSummary,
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

    const notices = buildPublishChangeNotices(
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

    expect(notices).toEqual([
      { target: '相对上一发布版变更', before: '上一版配置', after: '默认冷却时间调整为 90 秒' },
      { target: '安全帽 · 持续判定（秒）', before: '2s', after: '5s' },
      { target: '安全帽 · new_flag', before: '算法默认', after: 'true' },
      { target: '安全帽 · 区域命中方式', before: '目标中心', after: '脚底中心' },
    ])
  })
})
