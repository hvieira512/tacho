import { useEffect, useState } from 'react'
import type { components } from './api'

type PushSubscriptionBody = components['schemas']['PushSubscription']

type State =
  | { status: 'checking' }
  | { status: 'unavailable'; why: string }
  | { status: 'off' }
  | { status: 'working' }
  | { status: 'on' }
  | { status: 'error'; why: string }

// The server's public VAPID key, from VAPID_PUBLIC_KEY in the repository's .env (see vite.config.ts).
function vapidPublicKey(): string | undefined {
  return import.meta.env.VAPID_PUBLIC_KEY || undefined
}

function base64url(key: ArrayBuffer | null) {
  if (key === null) return ''
  return btoa(String.fromCharCode(...new Uint8Array(key))).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '')
}

async function save(subscription: PushSubscription) {
  const body: PushSubscriptionBody = subscription.toJSON() as PushSubscriptionBody
  const response = await fetch('/api/push-subscription', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (!response.ok) throw new Error(`POST /api/push-subscription: ${response.status}`)
}

// Only the installed, production build has a service worker (main.tsx), and pushes need one.
async function registration() {
  if (!('serviceWorker' in navigator) || !('PushManager' in window)) return undefined
  return navigator.serviceWorker.getRegistration()
}

// "Turn on alerts on this phone", in Settings.
export default function AlertsToggle() {
  const [state, setState] = useState<State>({ status: 'checking' })

  useEffect(() => {
    let cancelled = false
    const settle = (next: State) => {
      if (!cancelled) setState(next)
    }
    if (!vapidPublicKey()) {
      settle({ status: 'unavailable', why: 'Alerts need VAPID_PUBLIC_KEY in .env when the app is built.' })
      return
    }
    registration()
      .then(async (worker) => {
        if (!worker) {
          settle({ status: 'unavailable', why: 'Alerts work only in the installed app.' })
          return
        }
        const existing = await worker.pushManager.getSubscription()
        if (!existing) {
          settle({ status: 'off' })
          return
        }
        // Made with keys the server no longer has, so every push to it would be refused: start over.
        if (base64url(existing.options.applicationServerKey) !== vapidPublicKey()) {
          await existing.unsubscribe()
          settle({ status: 'off' })
          return
        }
        // Sent again on every visit, so the server still has it after its tables were reset.
        await save(existing)
        settle({ status: 'on' })
      })
      .catch((error: unknown) => {
        console.error(error)
        settle({ status: 'error', why: "Couldn't check the alerts on this phone." })
      })
    return () => {
      cancelled = true
    }
  }, [])

  async function turnOn() {
    setState({ status: 'working' })
    try {
      if ((await Notification.requestPermission()) !== 'granted') {
        setState({ status: 'error', why: 'Notifications are blocked for Tacho in the phone’s settings.' })
        return
      }
      const worker = await registration()
      if (!worker) throw new Error('no service worker')
      const subscription = await worker.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: vapidPublicKey(),
      })
      await save(subscription)
      setState({ status: 'on' })
    } catch (error) {
      console.error(error)
      setState({ status: 'error', why: "Couldn't turn alerts on. Try again in a moment." })
    }
  }

  async function turnOff() {
    setState({ status: 'working' })
    try {
      const subscription = await (await registration())?.pushManager.getSubscription()
      if (subscription) {
        // The browser first, so no push reaches the phone even if the server can't be told.
        await subscription.unsubscribe()
        const response = await fetch('/api/push-subscription', {
          method: 'DELETE',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ endpoint: subscription.endpoint }),
        })
        if (!response.ok) throw new Error(`DELETE /api/push-subscription: ${response.status}`)
      }
      setState({ status: 'off' })
    } catch (error) {
      console.error(error)
      setState({ status: 'error', why: "Couldn't turn alerts off. Try again in a moment." })
    }
  }

  switch (state.status) {
    case 'checking':
      return null
    case 'unavailable':
      return <p className="alerts">{state.why}</p>
    case 'on':
      return (
        <p className="alerts">
          Alerts are on for this phone.{' '}
          <button type="button" onClick={turnOff}>
            Turn off alerts on this phone
          </button>
        </p>
      )
    case 'off':
    case 'working':
    case 'error':
      return (
        <p className="alerts">
          <button type="button" onClick={turnOn} disabled={state.status === 'working'}>
            Turn on alerts on this phone
          </button>
          {state.status === 'error' && <span role="alert"> {state.why}</span>}
        </p>
      )
  }
}
