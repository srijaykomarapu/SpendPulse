import { useEffect, useState } from 'react'
import { useSession } from '../auth/session'

export async function readJson<T>(response: Response): Promise<T> {
  if (response.ok) {
    return response.status === 204 ? undefined as T : response.json()
  }
  const problem = await response.json().catch(() => null)
  throw new Error(problem?.detail ?? `Request failed (${response.status}). Try again.`)
}

type Resource<T> = { status: 'loading' } | { status: 'error'; message: string } | { status: 'ready'; data: T }

export function useResource<T>(path: string, revision = 0): Resource<T> {
  const { apiFetch } = useSession()
  const [result, setResult] = useState<{ path: string; revision: number; resource: Resource<T> }>()

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      try {
        const data = await readJson<T>(await apiFetch(path, { signal: controller.signal }))
        if (!controller.signal.aborted) setResult({ path, revision, resource: { status: 'ready', data } })
      } catch (error) {
        if (!controller.signal.aborted) {
          const message = error instanceof Error ? error.message : 'Unable to load data.'
          setResult({ path, revision, resource: { status: 'error', message } })
        }
      }
    }
    void load()
    return () => controller.abort()
  }, [apiFetch, path, revision])

  return result?.path === path && result.revision === revision ? result.resource : { status: 'loading' }
}

export const jsonOptions = (method: string, body: object): RequestInit => ({
  method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
})
