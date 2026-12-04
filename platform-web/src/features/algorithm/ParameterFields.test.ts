import { describe, expect, it } from 'vitest'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { ID_INJECTION_KEY, ZINDEX_INJECTION_KEY } from 'element-plus'
import ParameterFields from './ParameterFields.vue'
import ExtraParameterEditor from './ExtraParameterEditor.vue'
import Tasks from '../../views/algorithm/Tasks.vue'
import { emptyParameters, formatHitRule, resolveDefaults } from './parameters'

async function renderWithElement(vnode: ReturnType<typeof h>) {
  const app = createSSRApp({ render: () => vnode })
  app.provide(ID_INJECTION_KEY, { prefix: 1, current: 0 })
  app.provide(ZINDEX_INJECTION_KEY, { current: 0 })
  return renderToString(app)
}

describe('场景参数配置组件', () => {
  it('即使场景仅配置了部分默认参数或未配置，任务模式仍展示全部四项且直接可编辑', async () => {
    const html = await renderWithElement(
      h(ParameterFields, {
        task: true,
        defaults: {
          ...emptyParameters(),
          confidence: 0.5,
        },
        values: emptyParameters(),
      }),
    )

    expect(html).toContain('置信度')
    expect(html).toContain('持续判定（秒）')
    expect(html).toContain('告警冷却（秒）')
    expect(html).toContain('区域命中方式')
    expect(html).not.toContain('单独设置')
    expect(html).not.toContain('继承场景')
    expect(html).not.toContain('is-disabled')
  })

  it('任务覆盖参数时展示恢复默认和全部恢复默认操作', async () => {
    const html = await renderWithElement(
      h(ParameterFields, {
        task: true,
        defaults: {
          confidence: 0.7,
          holdSeconds: 2,
          cooldownSeconds: 60,
          hitRule: 'BOTTOM_CENTER',
          overlapFraction: null,
        },
        values: {
          ...emptyParameters(),
          confidence: 0.85,
        },
      }),
    )

    expect(html).toContain('恢复默认')
    expect(html).toContain('全部恢复默认')
    expect(html).toContain('is-overridden')
  })

  it('场景模式直接展示全部四项布控默认参数并区分推荐默认与已修改项', async () => {
    const html = await renderWithElement(
      h(ParameterFields, {
        defaults: resolveDefaults(null),
        values: { ...resolveDefaults(null), confidence: 0.75 },
        defaultLabel: '推荐默认',
        resetAllLabel: '恢复推荐默认',
      }),
    )
    expect(html).toContain('置信度')
    expect(html).toContain('持续判定（秒）')
    expect(html).toContain('告警冷却（秒）')
    expect(html).toContain('区域命中方式')
    expect(html).toContain('推荐默认')
    expect(html).toContain('恢复推荐默认')
    expect(html).toContain('is-overridden')
  })

  it('resolveDefaults 与 formatHitRule 正确补全默认参数并格式化', () => {
    expect(resolveDefaults(null)).toEqual({
      confidence: 0.6,
      holdSeconds: 2,
      cooldownSeconds: 60,
      hitRule: 'CENTER',
      overlapFraction: null,
    })
    expect(resolveDefaults({ ...emptyParameters(), confidence: 0.5, hitRule: 'OVERLAP' })).toEqual({
      confidence: 0.5,
      holdSeconds: 2,
      cooldownSeconds: 60,
      hitRule: 'OVERLAP',
      overlapFraction: 0.5,
    })
    expect(formatHitRule('OVERLAP', 0.4)).toBe('面积重合占比 ≥40%')
    expect(formatHitRule('BOTTOM_CENTER')).toBe('脚底中心')
  })
})

describe('算法场景与任务页初始渲染', () => {
  it('命中方式为面积重合占比时直接渲染可编辑的最小重合占比', async () => {
    const html = await renderWithElement(
      h(ParameterFields, {
        task: true,
        defaults: {
          confidence: 0.6,
          holdSeconds: 2,
          cooldownSeconds: 60,
          hitRule: 'OVERLAP',
          overlapFraction: 0.4,
        },
        values: emptyParameters(),
      }),
    )
    expect(html).toContain('最小重合占比')
    expect(html).not.toContain('is-disabled')
  })

  it('场景移除字段后，旧草稿仍提供清除该覆盖值的入口', async () => {
    const html = await renderWithElement(
      h(ExtraParameterEditor, { task: true, definitions: [], values: { oldWidth: 0 } }),
    )
    expect(html).toContain('oldWidth 已从场景移除')
    expect(html).toContain('清除旧覆盖值')
  })

  it('任务页默认渲染筛选栏、卡片/列表视图切换与操作入口', async () => {
    const html = await renderWithElement(h(Tasks))
    expect(html).toContain('新增任务')
    expect(html).toContain('检测结果')
    expect(html).toContain('卡片')
    expect(html).toContain('列表')
    expect(html).toContain('期望状态')
    expect(html).toContain('实际状态')
  })
})
