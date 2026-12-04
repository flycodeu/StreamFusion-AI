import { parseContract } from '../../parameters'
import { request } from '../../../../api/client'
import { empty, id, page, object, boolean, string } from '../../../../api/parse'
import type { RequestOptions } from '../../../../lib/http/types'
import { parseScene, type Scene, type SceneInput } from '../types'

const scenes = '/algorithm/scenarios'
const scenePath = (sceneId: string) => scenes + '/' + id(sceneId)
async function call<T>(opts: RequestOptions<T>): Promise<T> {
  return (await request(opts)).data
}
export const listScenes = (query: {
  page: number
  size: number
  keyword?: string
  category?: string
  enabled?: boolean
}) =>
  call({
    path: scenes,
    method: 'GET',
    params: query,
    successStatus: 200,
    decode: (v) => page(v, parseScene),
  })
export const sceneUsage = (sceneId: string, pageNumber = 1) =>
  call({
    path: scenePath(sceneId) + '/usage',
    method: 'GET',
    params: { page: pageNumber, size: 20 },
    successStatus: 200,
    decode: (v) => {
      const u = object(v)
      return {
        occupied: boolean(u.occupied),
        historical: boolean(u.historical),
        tasks: page(u.tasks, (value) => {
          const row = object(value)
          return { id: id(row.id), name: string(row.name), desiredState: string(row.desiredState) }
        }),
      }
    },
  })
export const getScene = (sceneId: string) =>
  call({ path: scenePath(sceneId), method: 'GET', successStatus: 200, decode: parseScene })
export const parameterContracts = () =>
  call({
    path: scenes + '/parameter-contracts',
    method: 'GET',
    successStatus: 200,
    decode: (v) =>
      Object.fromEntries(Object.entries(object(v)).map(([k, c]) => [k, parseContract(c)])),
  })
export const createScene = (body: SceneInput) =>
  call({ path: scenes, method: 'POST', body, successStatus: 201, decode: parseScene })
export const editScene = (scene: Scene, input: SceneInput) =>
  call({
    path: scenePath(scene.id),
    method: 'PUT',
    body: {
      name: input.name,
      category: input.category,
      version: scene.version,
      defaults: input.defaults,
    },
    successStatus: 200,
    decode: parseScene,
  })
export const toggleScene = (scene: Scene) =>
  call({
    path: scenePath(scene.id) + (scene.enabled ? '/disable' : '/enable'),
    method: 'POST',
    body: { version: scene.version },
    successStatus: 200,
    decode: parseScene,
  })
export const deleteScene = (scene: Scene) =>
  call({
    path: scenePath(scene.id),
    method: 'DELETE',
    ifMatch: '"' + id(scene.version) + '"',
    successStatus: 200,
    decode: empty,
  })
