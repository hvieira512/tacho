import { useEffect, useState } from 'react'
import type { components } from './api'
import { getJson, type Profile, saveProfile } from './shared'

type Company = components['schemas']['Company']

type State =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'loaded'; companies: Company[]; profile: Profile }

/** The watchlist. Muting saves the whole profile, so it needs the profile's version as well as the list. */
export default function Companies() {
  const [state, setState] = useState<State>({ status: 'loading' })
  const [message, setMessage] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  // Bumped to load again, after a conflict.
  const [loads, setLoads] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    Promise.all([getJson('/api/companies', controller.signal), getJson('/api/profile', controller.signal)])
      .then(([companies, profile]) => {
        if (!Array.isArray(companies) || !Array.isArray((profile as Profile | null)?.mutedCompanyIds))
          throw new Error('GET /api/companies or /api/profile: unexpected shape')
        setState({ status: 'loaded', companies: companies as Company[], profile: profile as Profile })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [loads])

  async function toggleMute(company: Company, profile: Profile) {
    const mutedCompanyIds = company.muted
      ? profile.mutedCompanyIds.filter((id) => id !== company.id)
      : [...profile.mutedCompanyIds, company.id]
    setSaving(true)
    setMessage(null)
    try {
      const result = await saveProfile({ ...profile, mutedCompanyIds })
      if (result.status === 'saved') {
        const muted = new Set(result.profile.mutedCompanyIds)
        setState((current) =>
          current.status !== 'loaded'
            ? current
            : {
                status: 'loaded',
                profile: result.profile,
                companies: current.companies.map((c) => ({ ...c, muted: muted.has(c.id) })),
              },
        )
      } else if (result.status === 'conflict') {
        setMessage('Your settings were changed elsewhere meanwhile, so nothing was saved. Reloaded; try again.')
        // Loading hides the stale switches, so a second click can't save on the old version.
        setState({ status: 'loading' })
        setLoads((n) => n + 1)
      } else {
        setMessage("Couldn't save: the server refused the change.")
      }
    } catch (error) {
      console.error(error)
      setMessage("Couldn't save. Try again in a moment.")
    } finally {
      setSaving(false)
    }
  }

  return (
    <main>
      <h1>Companies</h1>
      <p className="facts">A muted company's jobs still show and match; they just never send an alert.</p>
      {message !== null && <p role="alert">{message}</p>}
      {state.status === 'loading' && <p role="status">Loading companies…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load the companies. Try again in a moment.</p>
      )}
      {state.status === 'loaded' && (
        <ul className="jobs">
          {state.companies.map((company) => (
            <li key={company.id} className="company">
              <div>
                <span className="title">{company.name}</span>
                <p>
                  {company.openCount} open · {company.matchingCount} matching
                </p>
              </div>
              <label>
                <input
                  type="checkbox"
                  checked={company.muted}
                  disabled={saving}
                  aria-label={`Mute ${company.name}`}
                  onChange={() => void toggleMute(company, state.profile)}
                />{' '}
                Mute
              </label>
            </li>
          ))}
        </ul>
      )}
    </main>
  )
}
