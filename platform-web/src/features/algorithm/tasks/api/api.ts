import { request } from '../../../../api/client'
import { id, integer, object, page, string, list } from '../../../../api/parse'
import { ApiRequestError } from '../../../../lib/http/error'
import type { RequestOptions } from '../../../../lib/http/types'
import { resultTableRow } from '../../results/api'
import type { Draft, Task, Scene, Run, Receipt, NodeOption } from '../model'

const path = '/algorithm/tasks'
const resultsPath = '/algorithm/results'
const call = async <T>(opts: RequestOptions<T>) => (await request(opts)).data

function record<T>(value: unknown, key: string): T {
  const row = object(value)
  string(row[key])
  return row as T
}

const task = (v: unknown) => record<Task>(v, 'id')

export const tasks = (filters: Record<string, string | number>) =>
  call({
    path,
    method: 'GET',
    params: filters,
    successStatus: 200,
    decode: (v) => {
      const { runningCount } = object(v)
      return { ...page(v, task), runningCount: runningCount == null ? null : integer(runningCount) }
    },
  })

export const detail = (key: string) =>
  call({
    path: path + '/' + id(key),
    method: 'GET',
    successStatus: 200,
    decode: (v) => {
      const row = object(v)
      return {
        task: task(row.task),
        draft: record<Draft>(row.draft, 'cameraId'),
        scenes: list(row.scenes, (r) => record<Scene>(r, 'scenarioCode')),
      }
    },
  })

export const scenes = (keyword: string, pageNumber = 1) =>
  call({
    path: path + '/scenario-options',
    method: 'GET',
    params: { keyword, page: pageNumber, size: 100 },
    successStatus: 200,
    decode: (v) => list(v, (r) => record<Scene>(r, 'scenarioCode')),
  })

export const nodes = () =>
  call({
    path: path + '/node-options',
    method: 'GET',
    successStatus: 200,
    decode: (v) => list(v, (r) => record<NodeOption>(r, 'id')),
  })

export const runs = (key: string) =>
  call({
    path: path + '/' + id(key) + '/runs',
    method: 'GET',
    successStatus: 200,
    decode: (v) => list(v, (r) => record<Run>(r, 'assignmentId')),
  })

export const versions = (key: string) =>
  call({
    path: path + '/' + id(key) + '/versions',
    method: 'GET',
    successStatus: 200,
    decode: (v) =>
      list(v, (r) => record<{ taskVersion: string; configuration: unknown }>(r, 'taskVersion')),
  })

export const results = (pageNumber: number, taskId?: string, size = 20) =>
  call({
    path: resultsPath,
    method: 'GET',
    params: {
      page: pageNumber,
      size,
      ...(taskId ? { taskId: id(taskId) } : {}),
    },
    successStatus: 200,
    decode: (v) => page(v, (r) => resultTableRow(r, resultsPath)),
  })

export const validate = (key: string) =>
  call({
    path: path + '/' + id(key) + '/validate',
    method: 'POST',
    successStatus: 200,
    decode: (v) => {
      const r = object(v)
      const effective = object(r.effective)
      return {
        issues: list(r.issues, (x) => record<{ path: string; message: string }>(x, 'path')),
        inheritedChanges: list(r.inheritedChanges, string),
        configurationDigest: string(r.configurationDigest),
        scenarios: list(effective.scenarios, (value) => {
          const scene = object(value)
          return {
            id: string(scene.taskScenarioId),
            params: object(scene.params),
            hitRule: scene.hitRule == null ? null : string(scene.hitRule),
            overlapFraction: scene.overlapFraction ?? null,
          }
        }),
      }
    },
  })

export const deletionStatus = (key: string) =>
  call({
    path: '/algorithm/operations/' + key,
    method: 'GET',
    successStatus: 200,
    decode: (v) => record<{ cleanupState: string }>(v, 'cleanupState'),
  })

// Keep the key when transport loses the reply. A changed payload is a new operation.
export function writer() {
  let pending: { signature: string; key: string } | undefined
  return async (
    suffix: string,
    method: 'POST' | 'PUT' | 'DELETE',
    body?: unknown,
    version?: string,
  ) => {
    const signature = JSON.stringify([suffix, method, body, version])
    if (pending?.signature !== signature) pending = { signature, key: crypto.randomUUID() }
    try {
      const result = await call({
        path: path + suffix,
        method,
        body,
        ifMatch: method === 'DELETE' ? '"' + id(version) + '"' : undefined,
        idempotencyKey: pending.key,
        successStatus: suffix === '' ? 201 : 200,
        decode: (v) => record<Receipt>(v, 'operationId'),
      })
      pending = undefined
      return result
    } catch (e) {
      if (e instanceof ApiRequestError && e.status && e.status >= 400 && e.status < 500)
        pending = undefined
      throw e
    }
  }
}
