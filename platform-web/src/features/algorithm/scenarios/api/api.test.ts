import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearIdentity, sessionState } from '../../../../session/state'
import * as api from './api'
import { parseScene } from '../types'
import * as categories from '../../categories/api/api'
const instant = '2026-12-02T01:00:00Z'
const scene = {
  id: '9007199254740993',
  version: '0',
  name: '安全帽',
  scenarioCode: 'legacy.code:v1',
  category: 'PPE',
  categoryName: '劳动防护',
  enabled: false,
  createdBy: '8',
  updatedBy: '8',
  createdAt: instant,
  updatedAt: instant,
}
function server(data: unknown, status = 200, code = 'SUCCESS') {
  return new Response(
    JSON.stringify({ code, msg: '操作结果', data, traceId: 'a'.repeat(32), timestamp: instant }),
    { status, headers: { 'Content-Type': 'application/json', 'X-Trace-Id': 'a'.repeat(32) } },
  )
}
beforeEach(() => {
  clearIdentity()
  vi.stubEnv('DEV', true)
  sessionState.csrf = { headerName: 'X-CSRF-TOKEN', token: 'csrf' }
})
afterEach(() => {
  clearIdentity()
  vi.unstubAllEnvs()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
describe('场景管理 API', () => {
  it('自定义分类可显示且选择分类只需场景管理权限', async () => {
    const data = { code: 'EQUIPMENT', name: '设备运行' }
    const fetch = vi.fn().mockResolvedValue(server({ items: [data], page: 1, size: 20, total: 1 }))
    vi.stubGlobal('fetch', fetch)
    expect((await categories.categoryOptions('设备', 1)).items).toEqual([
      { value: 'EQUIPMENT', label: '设备运行' },
    ])
    expect(new URL(fetch.mock.calls[0]![0], 'http://localhost').pathname).toBe(
      '/api/algorithm/scenarios/category-options',
    )
    expect(
      parseScene({ ...scene, category: data.code, categoryName: data.name }).categoryName,
    ).toBe('设备运行')
  })
  it('分类改名和删除沿用版本与内部 ID，改名不提交编码', async () => {
    const row = { id: '9', code: 'EQUIPMENT', name: '设备运行', version: '4', usageCount: 0 }
    const fetch = vi
      .fn()
      .mockImplementationOnce(() => Promise.resolve(server({ ...row, version: '5' })))
      .mockImplementationOnce(() => Promise.resolve(server(null)))
    vi.stubGlobal('fetch', fetch)
    const updated = await categories.updateCategory(row, '设备运行')
    expect(JSON.parse(fetch.mock.calls[0]![1].body)).toEqual({ name: '设备运行', version: '4' })
    await categories.deleteCategory(updated)
    expect(fetch.mock.calls[1]![0]).toBe('/api/algorithm/scenario-categories/9')
    expect(new Headers(fetch.mock.calls[1]![1].headers).get('If-Match')).toBe('"5"')
  })
  it('停用筛选保留 false，特殊编码只作为查询参数', async () => {
    const fetch = vi.fn().mockResolvedValue(server({ items: [scene], page: 1, size: 20, total: 1 }))
    vi.stubGlobal('fetch', fetch)
    expect(
      (await api.listScenes({ page: 1, size: 20, keyword: scene.scenarioCode, enabled: false }))
        .items[0]?.id,
    ).toBe(scene.id)
    const url = new URL(fetch.mock.calls[0]![0], 'http://localhost')
    expect(url.searchParams.get('enabled')).toBe('false')
    expect(url.searchParams.get('keyword')).toBe(scene.scenarioCode)
  })
  it('资料编辑用内部十进制 ID，既有业务编码不随改名重新提交', async () => {
    const fetch = vi.fn().mockResolvedValue(server(scene))
    vi.stubGlobal('fetch', fetch)
    await api.editScene(parseScene(scene), { ...parseScene(scene), name: '改名' })
    const [path, opts] = fetch.mock.calls[0]!
    expect(path).toBe('/api/algorithm/scenarios/' + scene.id)
    expect(JSON.parse(opts.body)).toEqual({
      name: '改名',
      category: 'PPE',
      version: '0',
    })
    expect(opts.headers.get('X-CSRF-TOKEN')).toBe('csrf')
  })
  it('删除携带 If-Match，过期响应保持 412 且不重放', async () => {
    const fetch = vi.fn().mockResolvedValue(server(null, 412, 'VERSION_CONFLICT'))
    vi.stubGlobal('fetch', fetch)
    await expect(api.deleteScene(parseScene(scene))).rejects.toMatchObject({ status: 412 })
    expect(fetch.mock.calls[0]![1].headers.get('If-Match')).toBe('"0"')
    expect(fetch).toHaveBeenCalledTimes(1)
  })
  it('新建场景仅提交名称、算法编码和分类', async () => {
    const input = { name: '未戴安全帽', scenarioCode: 'helmet_missing', category: 'PPE' }
    const fetch = vi.fn().mockResolvedValue(server({ ...scene, ...input }, 201))
    vi.stubGlobal('fetch', fetch)
    const result = await api.createScene(input)
    expect(JSON.parse(fetch.mock.calls[0]![1].body)).toEqual(input)
    expect(result.scenarioCode).toBe(input.scenarioCode)
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})
