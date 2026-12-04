import { request } from '../../../../api/client'
import { empty, id, integer, object, page, string } from '../../../../api/parse'

const categories = '/algorithm/scenario-categories'
const selection = '/algorithm/scenarios/category-options'
export const codePattern = /^[A-Z][A-Z0-9_]{0,31}$/
export function categoryCode(value: unknown) {
  const code = string(value)
  if (!codePattern.test(code)) throw new Error('category')
  return code
}
function option(value: unknown) {
  const data = object(value)
  return { code: categoryCode(data.code), name: string(data.name) }
}
function parseCategory(value: unknown) {
  const data = object(value)
  return {
    ...option(data),
    id: id(data.id),
    version: id(data.version),
    usageCount: integer(data.usageCount),
  }
}
export type ScenarioCategory = ReturnType<typeof parseCategory>
export async function categoryOptions(keyword: string, n: number) {
  return (
    await request({
      path: selection,
      method: 'GET',
      successStatus: 200,
      params: { keyword: keyword || undefined, page: n, size: 20 },
      decode: (value) =>
        page(value, (raw) => {
          const c = option(raw)
          return { value: c.code, label: c.name }
        }),
    })
  ).data
}
export async function listCategories(keyword: string, n: number, size: number) {
  return (
    await request({
      path: categories,
      method: 'GET',
      successStatus: 200,
      params: { keyword: keyword || undefined, page: n, size },
      decode: (value) => page(value, parseCategory),
    })
  ).data
}
export async function createCategory(code: string, name: string) {
  return (
    await request({
      path: categories,
      method: 'POST',
      successStatus: 201,
      body: { code, name },
      decode: parseCategory,
    })
  ).data
}
export async function updateCategory(row: ScenarioCategory, name: string) {
  return (
    await request({
      path: categories + '/' + id(row.id),
      method: 'PUT',
      successStatus: 200,
      body: { name, version: row.version },
      decode: parseCategory,
    })
  ).data
}
export async function getCategory(categoryId: string) {
  return (
    await request({
      path: categories + '/' + id(categoryId),
      method: 'GET',
      successStatus: 200,
      decode: parseCategory,
    })
  ).data
}
export async function deleteCategory(row: ScenarioCategory) {
  await request({
    path: categories + '/' + id(row.id),
    method: 'DELETE',
    ifMatch: '"' + id(row.version) + '"',
    successStatus: 200,
    decode: empty,
  })
}
