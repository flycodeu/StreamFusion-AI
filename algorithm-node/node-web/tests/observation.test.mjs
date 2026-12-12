import assert from 'node:assert/strict'
import { after, test } from 'node:test'
import { ID_INJECTION_KEY, ZINDEX_INJECTION_KEY } from 'element-plus'
import { createServer } from 'vite'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import {
  defaultLocalConfig,
  defaultSchedule,
  observationSummary,
  setObservationMode,
} from '../src/features/tasks/localTypes.ts'

const server = await createServer({
  server: { middlewareMode: true, hmr: false, watch: null },
  appType: 'custom',
  logLevel: 'error',
})
after(() => server.close())

test('未知插件也按目录声明提示跟踪，旧节点保留条件提示', async () => {
  const { default: Workbench } = await server.ssrLoadModule('/src/features/tasks/LocalTaskWorkbench.vue')
  async function render(required, hold = 2) {
    const config = defaultLocalConfig('custom')
    Object.assign(config.scenarios[0], { trackFps: 0, holdSeconds: hold })
    const catalog = { scenarios: ['custom'], models: [], runtimeOnline: true }
    if (required !== undefined) catalog.scenarioTracking = { custom: required }
    const editingTask = { id: '1', name: '巡检', sourceType: 'RTSP', config }
    const app = createSSRApp({ render: () => h(Workbench, { catalog, editingTask }) })
    app.provide(ID_INJECTION_KEY, { prefix: 10, current: 0 })
    app.provide(ZINDEX_INJECTION_KEY, { current: 0 })
    return renderToString(app)
  }
  assert.match(await render(true), /仅画框/)
  assert.match(await render(undefined), /未提供跟踪要求/)
  assert.doesNotMatch(await render(false), /仅画框|未提供跟踪要求/)
  assert.doesNotMatch(await render(true, 0), /仅画框/)
})

test('按帧计划切换保留超时，并显示跨午夜最近触发的上限', () => {
  const plan = defaultSchedule('INTERVAL')
  Object.assign(plan, { intervalSeconds: null, times: ['23:59', '00:01'], observeSeconds: 300 })
  setObservationMode(plan, 'frames')
  assert.equal(plan.observeSeconds, null)
  assert.match(observationSummary(plan), /3 帧.*120～300 秒/)
  setObservationMode(plan, 'seconds')
  assert.equal(plan.observeFrames, null)
  assert.equal(plan.observeSeconds, 300)
})

test('运行中仅提示近期采样替换和过期，历史累计、缺帧、暂停和旧快照不提示', async () => {
  const { queueNotice } = await server.ssrLoadModule('/src/features/inference/monitor.ts')
  const now = '2026-12-12T04:10:00Z'
  const legacy = { inWindow: true, noFrame: 10, replaced: 20, expired: 4 }
  const drop = { ...legacy, recentReplaced: 1, recentExpired: 2 }
  const run = { actualState: 'RUNNING', phase: 'OBSERVING', bindings: [drop], sampledAt: now }
  assert.match(queueNotice([run], now).summary, /替换 1 次，过期 2 次/)
  assert.match(queueNotice([run], now).advice, /降低采样频率/)
  const expired = { ...run, bindings: [{ ...drop, recentReplaced: 0 }] }
  assert.match(queueNotice([expired], now).advice, /核对观察时段/)
  assert.equal(queueNotice([run], null), null)
  for (const change of [
    { phase: 'IDLE_WINDOW' },
    { actualState: 'RECONNECTING' },
    { sampledAt: '2026-12-12T04:09:00Z' },
    { bindings: [legacy] },
    { bindings: [{ ...drop, inWindow: false }] },
  ]) assert.equal(queueNotice([{ ...run, ...change }], now), null)
})

test('进度按本轮有效帧计算，启动等待不计入本轮漏采', async () => {
  const metrics = await server.ssrLoadModule('/src/features/inference/monitor.ts')
  const legacy = {
    expected: 12, observed: 9, noFrame: 3, replaced: 0, expired: 0, failures: 0, inWindow: false,
  }
  const done = { ...legacy, frameObserved: 3, frameTarget: 3, targetFps: 1 }
  assert.match(metrics.observationSummary(done), /3 \/ 3 帧.*已达标/)
  assert.doesNotMatch(metrics.observationTotals(done), /漏采/)
  assert.equal(metrics.observationRatio({ ...done, frameObserved: 1 }), 1 / 3)
  assert.match(metrics.observationTotals(legacy), /漏采 3/)
})
