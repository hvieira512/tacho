import { useEffect, useState } from 'react'
import { dayAndTime, facts, getJson, jobHref, lastToday, type Today } from './shared'

type State =
  | { status: 'loading' }
  | { status: 'error' }
  // fresh: fetched by this showing, so it still has to be marked seen.
  | { status: 'loaded'; today: Today; fresh: boolean }

/** Matching jobs' news since the last visit. Showing it is the visit: the cursor moves once the list is on screen. */
export default function TodayScreen() {
  const [state, setState] = useState<State>(() =>
    lastToday.value === null ? { status: 'loading' } : { status: 'loaded', today: lastToday.value, fresh: false },
  )

  useEffect(() => {
    if (lastToday.value !== null) return
    const controller = new AbortController()
    getJson('/api/today', controller.signal)
      .then((today) => {
        if (!Array.isArray((today as Today | null)?.entries)) throw new Error('GET /api/today: not a Today')
        lastToday.value = today as Today
        setState({ status: 'loaded', today: today as Today, fresh: true })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [])

  // After the render that showed the list. It sends the `until` the server gave, not now, so an event that
  // arrived while the list was open still shows next time. If this fails, the same news shows again: harmless.
  const until = state.status === 'loaded' && state.fresh ? state.today.until : null
  const since = state.status === 'loaded' ? state.today.since : null
  useEffect(() => {
    if (until === null || until === since) return
    fetch('/api/today/seen', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ until }),
    })
      .then((response) => {
        if (!response.ok) throw new Error(`POST /api/today/seen: ${response.status}`)
      })
      .catch(console.error)
  }, [until, since])

  return (
    <main>
      <h1>Today</h1>
      {state.status === 'loading' && <p role="status">Loading what's new…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load what's new. Try again in a moment.</p>
      )}
      {state.status === 'loaded' && <TodayList today={state.today} />}
    </main>
  )
}

function TodayList({ today }: { today: Today }) {
  return (
    <>
      <p className="facts">
        {today.since === null ? (
          'Everything so far, since this is your first visit.'
        ) : (
          <>
            Since your last visit,{' '}
            <time dateTime={today.since}>{dayAndTime.format(new Date(today.since))}</time>.
          </>
        )}
      </p>
      {today.entries.length === 0 ? (
        <p>Nothing new for you since then.</p>
      ) : (
        <ul className="jobs">
          {today.entries.map((entry) => (
            <li key={`${entry.jobId} ${entry.type} ${entry.at}`}>
              <a className="title" href={jobHref(entry.jobId)}>
                {entry.title}
              </a>
              <p>{facts(entry)}</p>
              <p>
                {entry.summary} ·{' '}
                <time dateTime={entry.at}>{dayAndTime.format(new Date(entry.at))}</time>
              </p>
            </li>
          ))}
        </ul>
      )}
    </>
  )
}
