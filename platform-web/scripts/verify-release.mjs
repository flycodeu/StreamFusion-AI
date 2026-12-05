import { readdir, readFile } from 'node:fs/promises'
import path from 'node:path'
import { URL, fileURLToPath } from 'node:url'
import { log } from 'node:console'

const root = fileURLToPath(new URL('../dist/', import.meta.url))
const files = await readdir(root, { recursive: true, withFileTypes: true })
for (const entry of files) {
  if (!entry.isFile()) continue
  const file = path.join(entry.parentPath, entry.name)
  const relative = path.relative(root, file)
  if (
    /(^|[/\\])(?:\.git(?:[/\\]|$)|\.env(?:\.|$))|\.(?:map|vue|tsx?|java|py|pem|key|p12)$/i.test(
      relative,
    )
  )
    throw new Error('发布目录包含源码或私有配置文件：' + relative)
  if (/\.(js|css|html)$/i.test(relative)) {
    const source = await readFile(file, 'utf8')
    if (
      /(?:\/\/[#@]|\/\*[#@])\s*sourceMappingURL\s*=|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/.test(
        source,
      )
    )
      throw new Error('发布文件包含源码映射或私钥标记：' + relative)
  }
}
log('发布制品检查通过')
