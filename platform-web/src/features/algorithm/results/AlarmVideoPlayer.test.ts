// @vitest-environment vue-renderer
import { nextTick } from 'vue'
import { expect, it, vi } from 'vitest'
import { node, nodes, renderer, text } from '../../../../tests/support/renderer'
import AlarmVideoPlayer from './AlarmVideoPlayer.vue'
import type { AlarmVideo } from './model'

vi.mock('element-plus', () => ({ ElButton: 'button' }))

function render(state: AlarmVideo['state']) {
  const video: AlarmVideo = {
    evidenceId: '00000000-0000-4000-8000-000000000002',
    state,
    url:
      state === 'MISSING'
        ? null
        : '/api/algorithm/events/00000000-0000-4000-8000-000000000001/video',
    preMs: 0,
    postMs: state === 'MISSING' ? 0 : 1500,
    sizeBytes: null,
    errorCode: null,
  }
  const root = node('root')
  const onRefresh = vi.fn()
  const app = renderer.createApp(AlarmVideoPlayer, { video, onRefresh })
  app.mount(root)
  const player = nodes(root).find((item) => item.type === 'video')
  const pause = vi.fn()
  if (player) Object.assign(player, { pause })
  return { root, player, pause, onRefresh, close: () => app.unmount() }
}

it('录像按需播放，关闭详情时停止播放', () => {
  const { root, player, close, pause } = render('READY')
  expect(player?.props.preload).toBe('none')
  expect(player?.props.src).toMatch(/^\/api\/algorithm\/events\/.+\/video$/)
  expect(player?.props.autoplay).toBeUndefined()
  expect(text(root)).not.toContain('部分片段')
  close()
  expect(pause).toHaveBeenCalledOnce()
})

it('部分录像展示已取得的片段时长，播放失败时可重新加载事件', async () => {
  const { root, player, close, onRefresh } = render('PARTIAL')
  expect(text(root)).toContain('部分片段')
  expect(text(root)).toContain('告警前 0 秒 · 告警后 1.5 秒')
  const fail = player?.props.onError as () => void
  fail()
  await nextTick()
  expect(text(root)).toContain('录像播放失败')
  const refresh = nodes(root).find((i) => i.type === 'button')?.props.onClick as () => void
  refresh()
  expect(onRefresh).toHaveBeenCalledOnce()
  close()
})

it('录像缺失时保留刷新入口且不创建播放器', () => {
  const { root, player, close } = render('MISSING')
  expect(text(root)).toContain('录像缺失')
  expect(text(root)).toContain('重新查看')
  expect(player).toBeUndefined()
  close()
})
