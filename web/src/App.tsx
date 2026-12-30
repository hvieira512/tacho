import { useEffect, useState } from 'react'
import type { components } from './api'

type Job = components['schemas']['Job']

type State =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'loaded'; jobs: Job[] }

const postedDate = new Intl.DateTimeFormat('pt-PT', {
  dateStyle: 'medium',
  timeZone: 'Europe/Lisbon',
})

export default function App() {
  const [state, setState] = useState<State>({ status: 'loading' })

  useEffect(() => {
    // Aborting on cleanup stops a stale response from landing after unmount
    // (React's StrictMode mounts twice in dev, so this happens every time there).
    const controller = new AbortController()
    fetch('/api/jobs', { signal: controller.signal })
      .then((response) => {
        if (!response.ok) throw new Error(`GET /api/jobs: ${response.status}`)
        return response.json()
      })
      .then((jobs: unknown) => {
        // The server is a trust boundary: a 200 with the wrong shape is an error, not a blank page.
        if (!Array.isArray(jobs)) throw new Error('GET /api/jobs: not an array')
        setState({ status: 'loaded', jobs: jobs as Job[] })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [])

  return (
    <main>
      <h1>Open jobs</h1>
      {state.status === 'loading' && <p role="status">Loading jobs…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load the jobs. Try again in a moment.</p>
      )}
      {state.status === 'loaded' &&
        (state.jobs.length === 0 ? (
          <p>No open jobs right now.</p>
        ) : (
          <ul className="jobs">
            {state.jobs.map((job) => (
              <JobItem key={job.jobId} job={job} />
            ))}
          </ul>
        ))}
    </main>
  )
}

function JobItem({ job }: { job: Job }) {
  const workMode =
    job.workMode === 'unknown' ? 'work mode unknown' : job.workMode
  return (
    <li>
      <a href={job.url} target="_blank" rel="noopener noreferrer">
        {job.title}
      </a>
      <p>
        {[job.companyName, job.locations.join(', '), workMode]
          .filter(Boolean)
          .join(' · ')}
      </p>
      <p>
        Posted{' '}
        <time dateTime={job.postedAt}>
          {postedDate.format(new Date(job.postedAt))}
        </time>
      </p>
    </li>
  )
}
