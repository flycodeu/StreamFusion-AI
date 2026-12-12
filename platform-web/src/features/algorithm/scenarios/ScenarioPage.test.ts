import { describe, expect, it } from 'vitest'
import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { ID_INJECTION_KEY, ZINDEX_INJECTION_KEY } from 'element-plus'
import Scenarios from '../../../views/algorithm/Scenarios.vue'
describe('动态场景管理入口', () => {
  it('场景目录只展示查询、建档和列表', async () => {
    const app = createSSRApp(Scenarios)
    app.provide(ID_INJECTION_KEY, { prefix: 1, current: 0 })
    app.provide(ZINDEX_INJECTION_KEY, { current: 0 })
    const html = await renderToString(app)
    for (const text of ['新增场景', '名称或编码', '暂无场景']) expect(html).toContain(text)
    expect(html.match(/新增场景/g)).toHaveLength(1)
    expect(html).not.toContain('el-pagination')
    for (const text of ['模型版本', '插件版本', '发布版', '清单']) expect(html).not.toContain(text)
  })
})
