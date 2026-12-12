import { describe, expect, it } from 'vitest'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { ID_INJECTION_KEY, ZINDEX_INJECTION_KEY } from 'element-plus'
import ParameterFields from './ParameterFields.vue'
import ExtraParameterEditor from './ExtraParameterEditor.vue'
import SceneForm from './scenarios/SceneForm.vue'
import ConflictReview from './scenarios/ConflictReview.vue'
import CategoryForm from './categories/CategoryForm.vue'
import TaskDetailDrawer from './tasks/TaskDetailDrawer.vue'
import TaskEditor from './tasks/TaskEditor.vue'
import TaskScenarioCard from './tasks/TaskScenarioCard.vue'
import ScheduleFields from './tasks/ScheduleFields.vue'
import EvidenceFields from './tasks/EvidenceFields.vue'
import Tasks from '../../views/algorithm/Tasks.vue'
import Categories from '../../views/algorithm/Categories.vue'
import {
  emptyParameters,
  formatDurationHint,
  formatExtraValue,
  formatHitRule,
  resolveDefaults,
  validateExtraParameters,
} from './parameters'
import { binding, fresh, schedule } from './tasks/model'

async function renderWithElement(vnode: ReturnType<typeof h>) {
  const app = createSSRApp({ render: () => vnode })
  app.provide(ID_INJECTION_KEY, { prefix: 1, current: 0 })
  app.provide(ZINDEX_INJECTION_KEY, { current: 0 })
  const ctx: { teleports?: Record<string, string> } = {}
  const html = await renderToString(app, ctx)
  return html + Object.values(ctx.teleports ?? {}).join('')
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

  it('场景只标记已调整项并保留单位、方向和恢复操作', async () => {
    const html = await renderWithElement(
      h(ParameterFields, {
        defaults: resolveDefaults(null),
        values: { ...resolveDefaults(null), confidence: 0.75 },
      }),
    )
    expect(html).toContain('置信度')
    expect(html).toContain('持续判定（秒）')
    expect(html).toContain('告警冷却（秒）')
    expect(html).toContain('区域命中方式')
    const unchanged = await renderWithElement(h(ParameterFields, { values: emptyParameters() }))
    expect(unchanged).not.toMatch(/推荐默认|恢复默认|已调整/)
    expect(html).not.toContain('推荐默认')
    expect(html.match(/已调整/g)).toHaveLength(1)
    expect(html).toContain('恢复默认')
    expect(html).toContain('灵敏（防漏报）')
    expect(html).toContain('严格（防误报）')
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
    expect(html).toContain('运行状态')
    expect(html).not.toContain('版本同步')
    expect(html).not.toContain('最近汇报')
  })

  it('扩展参数在场景定义态下渲染双行卡片与行内报错，在任务态下高亮自定义项', async () => {
    const defHtml = await renderWithElement(
      h(ExtraParameterEditor, {
        definitions: [
          {
            key: 'min_count',
            label: '最小人数',
            type: 'NUMBER',
            defaultValue: 2,
            min: 1,
            max: 50,
          },
        ],
        rowErrors: { 0: '最小值不能大于最大值。' },
      }),
    )
    expect(defHtml).toContain('扩展参数')
    expect(defHtml).toContain('1 / 32')
    expect(defHtml).toContain('最小人数')
    expect(defHtml).toContain('最小值不能大于最大值。')

    const taskHtml = await renderWithElement(
      h(ExtraParameterEditor, {
        task: true,
        definitions: [
          {
            key: 'min_count',
            label: '最小人数',
            type: 'NUMBER',
            defaultValue: 2,
            min: 1,
            max: 50,
          },
        ],
        values: { min_count: 5 },
      }),
    )
    expect(taskHtml).toContain('is-overridden')
    expect(taskHtml).toContain('恢复场景默认')
  })

  it('辅助函数正确格式化时长换算、扩展值并校验扩展参数', () => {
    expect(formatDurationHint(0)).toBe('立即触发')
    expect(formatDurationHint(30)).toBe('')
    expect(formatDurationHint(180)).toBe('3 分钟')
    expect(formatDurationHint(5400)).toBe('1 小时 30 分钟')

    expect(formatExtraValue('BOOLEAN', true)).toBe('开')
    expect(formatExtraValue('BOOLEAN', false)).toBe('关')
    expect(formatExtraValue('TEXT', '')).toBe('算法默认')
    expect(formatExtraValue('NUMBER', 5)).toBe('5')

    const errs = validateExtraParameters([
      { key: 'min_count', label: '最小人数', type: 'NUMBER', defaultValue: 1, min: 5, max: 10 },
      { key: 'min_count', label: '重复编码', type: 'NUMBER', defaultValue: null },
      { key: 'confidence', label: '保留字', type: 'NUMBER', defaultValue: null },
      { key: 'BadKey', label: '非法编码', type: 'TEXT', defaultValue: null },
    ])
    expect(errs[0]).toContain('不能小于最小值')
    expect(errs[1]).toContain('重复')
    expect(errs[2]).toContain('保留字段')
    expect(errs[3]).toContain('小写字母开头')
  })

  it('场景宽抽屉、冲突对比、分类表单与任务详情抽屉可正常渲染', async () => {
    const sceneHtml = await renderWithElement(h(SceneForm, { scene: null }))
    expect(sceneHtml).toContain('新增场景')
    expect(sceneHtml).toContain('scene-drawer')
    expect(sceneHtml).not.toMatch(/推荐默认|恢复默认|已调整/)

    const conflictHtml = await renderWithElement(
      h(ConflictReview, {
        version: '4',
        rows: [{ label: '置信度', local: '0.75', remote: '0.60' }],
      }),
    )
    expect(conflictHtml).toContain('比较最新版本')
    expect(conflictHtml).toContain('el-overlay-dialog')

    const categoryFormHtml = await renderWithElement(h(CategoryForm, { category: null }))
    expect(categoryFormHtml).toContain('新增分类')
    expect(categoryFormHtml).toContain('el-overlay-dialog')

    const categoriesPageHtml = await renderWithElement(h(Categories))
    expect(categoriesPageHtml).toContain('新增分类')

    const draft = fresh()
    draft.scenarios = [
      {
        taskScenarioId: 'ts-1',
        scenarioId: 'sc-1',
        sampling: { mode: 'EVERY_N_SECONDS', value: 5 },
        trackFps: 3,
        confidence: null,
        holdSeconds: null,
        cooldownSeconds: null,
        hitRule: null,
        overlapFraction: null,
        regionMode: 'INHERIT',
        regions: [],
        evidence: {
          saveRawImage: true,
          saveAnnotatedImage: false,
          preRecordSeconds: 5,
          postRecordSeconds: 10,
        },
        extraOverrides: { min_count: 6 },
      },
    ]
    const detailHtml = await renderWithElement(
      h(TaskDetailDrawer, {
        modelValue: true,
        info: {
          task: {
            id: 't-1',
            name: '测试任务',
            cameraId: 'c-1',
            cameraName: '东门相机',
            version: '1',
            publishedVersion: '1',
            appliedVersion: '1',
            desiredState: 'RUNNING',
            actualState: 'RUNNING',
            reason: null,
            observedAt: null,
          },
          draft,
          scenes: [
            {
              id: 'sc-1',
              name: '安全帽',
              scenarioCode: 'helmet_missing',
              enabled: true,
              parameterRevision: 'standard-1',
              defaults: {
                ...resolveDefaults(null),
                extras: [
                  {
                    key: 'min_count',
                    label: '最小人数',
                    type: 'NUMBER',
                    defaultValue: 2,
                  },
                ],
              },
            },
          ],
        },
      }),
    )
    expect(detailHtml).toContain('测试任务 · 任务详情')
    expect(detailHtml).toContain('management-drawer')

    const editorHtml = await renderWithElement(h(TaskEditor))
    expect(editorHtml).toContain('新增任务')
    expect(editorHtml).toContain('选择相机')
    expect(editorHtml).toContain('搜索并添加场景')
    expect(editorHtml).toContain('正式运行')
    expect(editorHtml).not.toMatch(/确认并启动|未选相机|视频画质|切换相机|请从上方选择/)
    expect(editorHtml).toContain('检测时间与频率')
    expect(editorHtml).toContain('取证与运行设置')
    expect(editorHtml).not.toContain('请先选择要检测的相机')
    expect(editorHtml).not.toContain('绘制工具')
    const unpublished = {
      task: {
        id: '1',
        name: '东门',
        cameraId: '1',
        cameraName: '东门',
        version: '1',
        publishedVersion: '0',
        appliedVersion: null,
        desiredState: 'DRAFT',
        actualState: 'STOPPED',
        reason: null,
        observedAt: null,
      },
      draft: { ...fresh(), cameraId: '1', streamProfileId: '2' },
      scenes: [],
    }
    const selected = await renderWithElement(h(TaskEditor, { initial: unpublished }))
    expect(selected).toContain('切换相机')
    expect(selected).toContain('视频画质')
    expect(selected).toContain('共用区域')
    expect(selected).toContain('检测范围为全画面')

    const scheduleHtml = await renderWithElement(h(ScheduleFields, { modelValue: fresh() }))
    expect(scheduleHtml).toContain('工作日白班')
    expect(scheduleHtml).toContain('每日晚班')

    const evidenceHtml = await renderWithElement(
      h(EvidenceFields, { modelValue: fresh().evidence }),
    )
    expect(evidenceHtml).toContain('保存原图')
    expect(evidenceHtml).toContain('告警录像已关闭')
    expect(evidenceHtml).toContain('告警前录像（秒）')
    expect(evidenceHtml).toContain('告警后录像（秒）')
    expect(evidenceHtml).toContain('0～300 秒')
    expect(evidenceHtml).not.toContain('当前仅上报检测事件')
  })

  it('定点巡检支持按帧与按时长，编辑历史设置不改帧数、超时和录像秒数', async () => {
    const draft = fresh()
    draft.schedule = schedule('INTERVAL')
    const normal = await renderWithElement(h(ScheduleFields, { modelValue: draft }))
    expect(normal).toContain('单次时长（秒）')
    expect(normal).toContain('按帧数')
    expect(normal).not.toContain('首帧超时')

    Object.assign(draft.schedule, { observeSeconds: null, observeFrames: 5, timeoutSeconds: 18 })
    Object.assign(draft.evidence, { preRecordSeconds: 2, postRecordSeconds: 7 })
    const saved = structuredClone(draft)
    const legacy = await renderWithElement(h(ScheduleFields, { modelValue: draft }))
    expect(legacy).toContain('每个场景各完成 5 帧有效分析，最长 18 秒')
    expect(legacy).toContain('仅跟踪、分析失败和过期的帧不计入')
    expect(legacy).toContain('取帧超时（秒）')
    expect(legacy).not.toContain('单次时长（秒）')
    const evidence = await renderWithElement(h(EvidenceFields, { modelValue: draft.evidence }))
    expect(evidence).toContain('告警前 2 秒、告警后 7 秒')
    expect(evidence).toContain('点位须单独授权')
    expect(evidence).toContain('已触发的后录可继续')
    expect(evidence).toContain('el-input-number')
    expect(draft).toEqual(saved)
  })

  it('场景卡收起后仍显示关闭跟踪的持续判定提示', async () => {
    const scene = {
      id: 'sc-1',
      name: '安全帽',
      scenarioCode: 'helmet_missing',
      enabled: true,
      parameterRevision: 'standard-1',
      defaults: null,
    }
    const draft = fresh()
    const html = await renderWithElement(
      h(TaskScenarioCard, {
        binding: { ...binding(scene), trackFps: 0 },
        tracking: 'required',
        scene,
        index: 0,
        expanded: false,
        canvasActive: false,
        advancedOpen: false,
        draftSampling: draft.sampling,
        draftEvidence: draft.evidence,
      }),
    )
    expect(html).toContain('不会产生持续判定结果')
  })
})
