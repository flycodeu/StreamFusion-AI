import { parseContract, type Parameters } from '../parameters'
import { boolean, id, object, string } from '../../../api/parse'
import { isUtcTimestamp } from '../../../lib/http/error'

function timestamp(v: unknown) {
  if (!isUtcTimestamp(v)) throw new Error('timestamp')
  return v
}
export function parseScene(v: unknown) {
  const r = object(v)
  return {
    id: id(r.id),
    scenarioCode: string(r.scenarioCode),
    name: string(r.name),
    contract: r.contract ? parseContract(r.contract) : null,
    category: string(r.category),
    categoryName: string(r.categoryName),
    enabled: boolean(r.enabled),
    version: id(r.version),
    createdBy: id(r.createdBy),
    updatedBy: id(r.updatedBy),
    createdAt: timestamp(r.createdAt),
    updatedAt: timestamp(r.updatedAt),
  }
}
export type Scene = ReturnType<typeof parseScene>
export type SceneInput = Pick<Scene, 'name' | 'scenarioCode' | 'category'> & {
  defaults?: Parameters
}
