import { type ComponentType, type Ref, useEffect, useRef, useState, useSyncExternalStore } from 'react'
import type { components } from './api'
import Companies from './Companies'
import Settings from './Settings'
import { day, dayAndTime, facts, jobHref } from './shared'
import Today from './Today'

type Job = components['schemas']['Job']
type JobDetail = components['schemas']['JobDetail']

type ListState =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'loaded'; jobs: Job[] }

type JobState =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'notFound' }
  | { status: 'loaded'; job: JobDetail }

// The address picks the view: the bare address opens on Today, the design's first screen; #/jobs/<encoded id> is
// one job, #/today, #/companies and #/settings their screens, and anything else (#/) is the list.
// A hash rather than a path: plain links and the browser's back and forward buttons just work,
// with no router library and nothing for a server to map back to index.html.
function onHashChange(callback: () => void) {
  window.addEventListener('hashchange', callback)
  return () => window.removeEventListener('hashchange', callback)
}

function jobIdFrom(hash: string) {
  const match = /^#\/jobs\/(.+)$/.exec(hash)
  if (!match) return null
  try {
    return decodeURIComponent(match[1])
  } catch {
    // A malformed address (a lone '%') is still an id we don't know: let the API answer 404.
    return match[1]
  }
}

const screens: Record<string, ComponentType> = {
  '': Today,
  '#/today': Today,
  '#/companies': Companies,
  '#/settings': Settings,
}

export default function App() {
  const hash = useSyncExternalStore(onHashChange, () => window.location.hash)
  const jobId = jobIdFrom(hash)
  const known = Object.hasOwn(screens, hash)
  const Screen = known ? screens[hash] : JobList
  // A job page is no tab; any address no other view claims is the job list.
  const current = jobId !== null ? null : hash === '' ? '#/today' : known ? hash : '#/'
  return (
    <>
      {/* key: a different job is a fresh page, not the previous one's state. */}
      {jobId === null ? <Screen /> : <JobPage key={jobId} jobId={jobId} />}
      <BottomBar current={current} />
    </>
  )
}

const tabs = [
  { href: '#/today', label: 'Today' },
  { href: '#/', label: 'Jobs' },
  { href: '#/companies', label: 'Companies' },
  { href: '#/settings', label: 'Settings' },
]

function BottomBar({ current }: { current: string | null }) {
  return (
    <nav className="bottom-bar" aria-label="Screens">
      {tabs.map((tab) => (
        <a key={tab.href} href={tab.href} aria-current={tab.href === current ? 'page' : undefined}>
          {tab.label}
        </a>
      ))}
    </nav>
  )
}

function JobList() {
  const [state, setState] = useState<ListState>({ status: 'loading' })
  // Matching jobs by default: the filters are what make the list worth opening.
  const [showAll, setShowAll] = useState(false)

  useEffect(() => {
    const path = showAll ? '/api/jobs' : '/api/jobs?match=true'
    // Aborting on cleanup stops a stale response from landing after unmount or after the switch flips
    // (React's StrictMode mounts twice in dev, so this happens every time there).
    const controller = new AbortController()
    fetch(path, { signal: controller.signal })
      .then((response) => {
        if (!response.ok) throw new Error(`GET ${path}: ${response.status}`)
        return response.json()
      })
      .then((jobs: unknown) => {
        // The server is a trust boundary: a 200 with the wrong shape is an error, not a blank page.
        if (!Array.isArray(jobs)) throw new Error(`GET ${path}: not an array`)
        setState({ status: 'loaded', jobs: jobs as Job[] })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [showAll])

  return (
    <main>
      <h1>Open jobs</h1>
      <label>
        <input
          type="checkbox"
          checked={showAll}
          onChange={(event) => {
            setShowAll(event.target.checked)
            setState({ status: 'loading' })
          }}
        />{' '}
        Show all, not only matching
      </label>
      {state.status === 'loading' && <p role="status">Loading jobs…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load the jobs. Try again in a moment.</p>
      )}
      {state.status === 'loaded' &&
        (state.jobs.length === 0 ? (
          <p>{showAll ? 'No open jobs right now.' : 'No matching jobs right now.'}</p>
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

function OriginalPosting({ url }: { url: string }) {
  return (
    <a href={url} target="_blank" rel="noopener noreferrer">
      original posting ↗
    </a>
  )
}

function JobItem({ job }: { job: Job }) {
  return (
    <li>
      <a className="title" href={jobHref(job.jobId)}>
        {job.title}
      </a>
      <p>{facts(job)}</p>
      <p>
        Posted{' '}
        <time dateTime={job.postedAt}>{day.format(new Date(job.postedAt))}</time>
        {' · '}
        <OriginalPosting url={job.url} />
      </p>
    </li>
  )
}

function JobPage({ jobId }: { jobId: string }) {
  const [state, setState] = useState<JobState>({ status: 'loading' })
  const heading = useRef<HTMLHeadingElement>(null)

  // A hash change keeps the list's scroll position and focus; a new page should start at its top, and
  // focusing the heading tells a screen reader user that the page changed.
  useEffect(() => window.scrollTo(0, 0), [])
  useEffect(() => heading.current?.focus(), [state.status])

  useEffect(() => {
    const controller = new AbortController()
    const path = `/api/jobs/${encodeURIComponent(jobId)}`
    fetch(path, { signal: controller.signal })
      .then((response) => {
        if (response.status === 404) return null
        if (!response.ok) throw new Error(`GET ${path}: ${response.status}`)
        return response.json()
      })
      .then((job: unknown) => {
        if (job === null) {
          setState({ status: 'notFound' })
          return
        }
        if (typeof job !== 'object' || !Array.isArray((job as JobDetail).timeline))
          throw new Error(`GET ${path}: not a job`)
        setState({ status: 'loaded', job: job as JobDetail })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [jobId])

  return (
    <main>
      <p>
        <a href="#/">← All jobs</a>
      </p>
      {state.status === 'loading' && <p role="status">Loading the job…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load this job. Try again in a moment.</p>
      )}
      {state.status === 'notFound' && (
        <>
          <h1 tabIndex={-1} ref={heading}>
            Job not found
          </h1>
          <p>Tacho has no job with this address.</p>
        </>
      )}
      {state.status === 'loaded' && <JobView job={state.job} heading={heading} />}
    </main>
  )
}

function JobView({ job, heading }: { job: JobDetail; heading: Ref<HTMLHeadingElement> }) {
  return (
    <>
      <h1 tabIndex={-1} ref={heading}>
        {job.title}
      </h1>
      <p className="facts">{facts(job)}</p>
      <p className="facts">
        Posted{' '}
        <time dateTime={job.postedAt}>{day.format(new Date(job.postedAt))}</time>
        {' · '}
        {job.status === 'open' ? 'Open' : 'Closed'}
        {job.closedAt !== null && (
          <>
            {' '}
            <time dateTime={job.closedAt}>{day.format(new Date(job.closedAt))}</time>
          </>
        )}
        {' · '}
        <OriginalPosting url={job.url} />
      </p>
      <h2>Timeline</h2>
      <ol className="timeline">
        {job.timeline.map((entry) => (
          <li key={entry.version}>
            <time dateTime={entry.at}>{dayAndTime.format(new Date(entry.at))}</time>{' '}
            {entry.summary}
          </li>
        ))}
      </ol>
    </>
  )
}
