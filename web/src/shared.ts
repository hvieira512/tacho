import type { components } from './api'

export type Profile = components['schemas']['Profile']
export type Today = components['schemas']['Today']

/**
 * The last Today shown, kept for the life of the page: coming back from a job must not find it empty, since the
 * first showing already marked it seen. A page reload starts over and fetches.
 */
export const lastToday: { value: Today | null } = { value: null }
type JobFacts = components['schemas']['JobFacts']

export const day = new Intl.DateTimeFormat('pt-PT', {
  dateStyle: 'medium',
  timeZone: 'Europe/Lisbon',
})

export const dayAndTime = new Intl.DateTimeFormat('pt-PT', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'Europe/Lisbon',
})

export function jobHref(jobId: string) {
  return `#/jobs/${encodeURIComponent(jobId)}`
}

export function facts(job: JobFacts) {
  const workMode =
    job.workMode === 'unknown' ? 'work mode unknown' : job.workMode
  return [job.companyName, job.locations.join(', '), workMode]
    .filter(Boolean)
    .join(' · ')
}

/** The JSON of a 200, or an error. Callers still check its shape: the server is a trust boundary. */
export async function getJson(path: string, signal: AbortSignal): Promise<unknown> {
  const response = await fetch(path, { signal })
  if (!response.ok) throw new Error(`GET ${path}: ${response.status}`)
  return response.json()
}

export type SaveResult =
  | { status: 'saved'; profile: Profile }
  | { status: 'conflict' }
  | { status: 'invalid' }

/** Saves the whole profile; 'conflict' means someone saved since `profile.version` was read. */
export async function saveProfile(profile: Profile): Promise<SaveResult> {
  const response = await fetch('/api/profile', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(profile),
  })
  if (response.status === 409) return { status: 'conflict' }
  if (response.status === 400) return { status: 'invalid' }
  if (!response.ok) throw new Error(`PUT /api/profile: ${response.status}`)
  return { status: 'saved', profile: (await response.json()) as Profile }
}
