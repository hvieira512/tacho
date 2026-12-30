import { type FormEvent, useEffect, useState } from 'react'
import { getJson, type Profile, saveProfile } from './shared'

type State =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'loaded'; profile: Profile }

type Message = { kind: 'status' | 'alert'; text: string }

const workModes = ['remote', 'hybrid', 'onsite'] as const

/** One item per line: keywords and places may contain spaces ("Viana do Castelo") but never a line break. */
function lines(value: FormDataEntryValue | null) {
  return String(value ?? '')
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
}

export default function Settings() {
  const [state, setState] = useState<State>({ status: 'loading' })
  const [message, setMessage] = useState<Message | null>(null)
  const [saving, setSaving] = useState(false)
  const [loads, setLoads] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    getJson('/api/profile', controller.signal)
      .then((profile) => {
        if (typeof (profile as Profile | null)?.version !== 'number') throw new Error('GET /api/profile: not a profile')
        setState({ status: 'loaded', profile: profile as Profile })
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return
        console.error(error)
        setState({ status: 'error' })
      })
    return () => controller.abort()
  }, [loads])

  async function save(event: FormEvent<HTMLFormElement>, loaded: Profile) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const edit: Profile = {
      // The version this edit started from, and the muted companies, which the Companies screen edits.
      ...loaded,
      titleKeywords: lines(form.get('titleKeywords')),
      excludedKeywords: lines(form.get('excludedKeywords')),
      places: lines(form.get('places')),
      workModes: workModes.filter((mode) => form.getAll('workModes').includes(mode)),
      quietHours: { start: String(form.get('quietStart')), end: String(form.get('quietEnd')) },
      mergeWindowMinutes: Number(form.get('mergeWindowMinutes')),
    }
    setSaving(true)
    setMessage(null)
    try {
      const result = await saveProfile(edit)
      if (result.status === 'saved') {
        setState({ status: 'loaded', profile: result.profile })
        setMessage({ kind: 'status', text: 'Saved.' })
      } else if (result.status === 'conflict') {
        setMessage({
          kind: 'alert',
          text: 'These settings were changed elsewhere since you opened them, so nothing was saved. The latest are loaded below; make your change again.',
        })
        setLoads((n) => n + 1)
      } else {
        setMessage({ kind: 'alert', text: "Couldn't save: the server refused these settings. Each list takes at most 100 lines." })
      }
    } catch (error) {
      console.error(error)
      setMessage({ kind: 'alert', text: "Couldn't save. Try again in a moment." })
    } finally {
      setSaving(false)
    }
  }

  return (
    <main>
      <h1>Settings</h1>
      {message !== null && <p role={message.kind}>{message.text}</p>}
      {state.status === 'loading' && <p role="status">Loading settings…</p>}
      {state.status === 'error' && (
        <p role="alert">Couldn't load the settings. Try again in a moment.</p>
      )}
      {state.status === 'loaded' && (
        // key: a new version (saved, or reloaded after a conflict) starts the form over from what is stored.
        <form key={state.profile.version} className="settings" onSubmit={(event) => void save(event, state.profile)}>
          <ProfileFields profile={state.profile} />
          <button type="submit" disabled={saving}>
            {saving ? 'Saving…' : 'Save'}
          </button>
        </form>
      )}
      {/* PR 18 puts its "Turn on alerts" button in this section. */}
      <section aria-label="Alerts on this phone">
        <h2>Alerts on this phone</h2>
        <p className="facts">Coming soon: push alerts for new matching jobs.</p>
      </section>
    </main>
  )
}

function ProfileFields({ profile }: { profile: Profile }) {
  return (
    <>
      <h2>Filters</h2>
      <label>
        Title keywords, one per line
        <span className="hint">A job matches if its title has one. Empty for any title.</span>
        <textarea name="titleKeywords" rows={6} defaultValue={profile.titleKeywords.join('\n')} />
      </label>
      <label>
        Excluded keywords, one per line
        <span className="hint">A job whose title has one is hidden.</span>
        <textarea name="excludedKeywords" rows={3} defaultValue={profile.excludedKeywords.join('\n')} />
      </label>
      <label>
        Places, one per line
        <span className="hint">A job matches if one of its places names one. Empty for anywhere.</span>
        <textarea name="places" rows={6} defaultValue={profile.places.join('\n')} />
      </label>
      <fieldset>
        <legend>Work modes (none ticked for any)</legend>
        {workModes.map((mode) => (
          <label key={mode} className="inline">
            <input type="checkbox" name="workModes" value={mode} defaultChecked={profile.workModes.includes(mode)} />{' '}
            {mode}
          </label>
        ))}
      </fieldset>
      <h2>Alerts</h2>
      <fieldset>
        <legend>Quiet hours, Lisbon time</legend>
        <label className="inline">
          From <input type="time" name="quietStart" required defaultValue={profile.quietHours.start} />
        </label>{' '}
        <label className="inline">
          to <input type="time" name="quietEnd" required defaultValue={profile.quietHours.end} />
        </label>
      </fieldset>
      <label>
        Merge alerts this close together, in minutes
        <input
          type="number"
          name="mergeWindowMinutes"
          required
          min={0}
          max={1440}
          defaultValue={profile.mergeWindowMinutes}
        />
      </label>
    </>
  )
}
