// @vitest-environment vue-renderer
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRenderer, defineComponent, h, nextTick, ref } from 'vue'
import type { OverviewChartOption } from './echarts'

const instances: Array<{
  dom: unknown
  setOption: ReturnType<typeof vi.fn>
  resize: ReturnType<typeof vi.fn>
  dispose: ReturnType<typeof vi.fn>
  getDom: () => unknown
}> = []

vi.mock('./echarts', () => ({
  echarts: {
    init: vi.fn((dom: unknown) => {
      const instance = {
        dom,
        setOption: vi.fn(),
        resize: vi.fn(),
        dispose: vi.fn(),
        getDom: () => dom,
      }
      instances.push(instance)
      return instance
    }),
  },
}))

import EChartBox from './EChartBox.vue'

interface CanvasHost {
  type: string
  text: string
  props: Record<string, unknown>
  children: CanvasHost[]
  parent: CanvasHost | null
  getBoundingClientRect: () => { width: number; height: number }
}

const makeNode = (type: string, text = ''): CanvasHost => ({
  type,
  text,
  props: {},
  children: [],
  parent: null,
  getBoundingClientRect: () => ({ width: 320, height: 220 }),
})

const testRenderer = createRenderer<CanvasHost, CanvasHost>({
  createElement: (type) => makeNode(type),
  createText: (text) => makeNode('#text', text),
  createComment: (text) => makeNode('#comment', text),
  setText: (target, text) => {
    target.text = text
  },
  setElementText: (target, text) => {
    target.text = text
    target.children = []
  },
  patchProp: (target, key, _, value) => {
    target.props[key] = value
  },
  insert(target, parent, anchor) {
    if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1)
    const position = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(position < 0 ? parent.children.length : position, 0, target)
    target.parent = parent
  },
  remove(target) {
    if (target.parent) target.parent.children.splice(target.parent.children.indexOf(target), 1)
    target.parent = null
  },
  parentNode: (target) => target.parent,
  nextSibling: (target) => {
    const siblings = target.parent?.children || []
    return siblings[siblings.indexOf(target) + 1] || null
  },
})

const collectText = (root: CanvasHost): string =>
  root.text + root.children.map(collectText).join('')

describe('EChartBox', () => {
  let resizeCallback: (() => void) | null = null
  let observedTargets: unknown[] = []
  let disconnectSpy: ReturnType<typeof vi.fn<() => void>>
  let hadDocument: boolean
  let originalDocument: unknown
  let originalResizeObserver: unknown

  beforeEach(() => {
    instances.length = 0
    resizeCallback = null
    observedTargets = []
    disconnectSpy = vi.fn<() => void>()
    const g = globalThis as Record<string, unknown>
    hadDocument = 'document' in g
    originalDocument = g.document
    originalResizeObserver = g.ResizeObserver
    g.document = {}
    class MockResizeObserver {
      constructor(cb: () => void) {
        resizeCallback = cb
      }
      observe(target: unknown) {
        observedTargets.push(target)
      }
      disconnect() {
        disconnectSpy()
      }
    }
    g.ResizeObserver = MockResizeObserver
  })

  afterEach(() => {
    const g = globalThis as Record<string, unknown>
    if (hadDocument) g.document = originalDocument
    else delete g.document
    g.ResizeObserver = originalResizeObserver
  })

  it('keeps ResizeObserver working across delayed mount and empty-state toggles', async () => {
    const sampleOption = { series: [] } as OverviewChartOption
    const option = ref<OverviewChartOption | null>(null)
    const root = makeNode('root')
    const app = testRenderer.createApp(
      defineComponent({
        setup() {
          return () => h(EChartBox, { option: option.value, emptyText: '暂无数据' })
        },
      }),
    )
    app.mount(root)
    await nextTick()

    expect(collectText(root)).toContain('暂无数据')
    expect(instances).toHaveLength(0)
    expect(observedTargets).toHaveLength(1)
    expect(observedTargets[0]).toBe(root.children[0])

    option.value = sampleOption
    await nextTick()
    expect(instances).toHaveLength(1)
    expect(instances[0]!.setOption).toHaveBeenCalledTimes(1)

    resizeCallback?.()
    expect(instances[0]!.resize).toHaveBeenCalledTimes(1)

    option.value = null
    await nextTick()
    expect(instances[0]!.dispose).toHaveBeenCalledTimes(1)

    option.value = sampleOption
    await nextTick()
    expect(instances).toHaveLength(2)
    expect(instances[1]!.dom).not.toBe(instances[0]!.dom)

    resizeCallback?.()
    expect(instances[1]!.resize).toHaveBeenCalledTimes(1)

    app.unmount()
    expect(disconnectSpy).toHaveBeenCalledTimes(1)
    expect(instances[1]!.dispose).toHaveBeenCalledTimes(1)
  })
})
