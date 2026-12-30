import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import AlertsToggle from './AlertsToggle'

const SUBSCRIPTION = {
  endpoint: 'https://push.example.com/abc',
  expirationTime: null,
  keys: { p256dh: 'B' + 'A'.repeat(86), auth: 'A'.repeat(22) },
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
  // jsdom has neither; a test that adds them takes them away again.
  Reflect.deleteProperty(navigator, 'serviceWorker')
  Reflect.deleteProperty(window, 'PushManager')
})

// The server's public key: bytes 1, 2, 3, which are "AQID" in base64url.
const KEY = 'AQID'
const KEY_BYTES = new Uint8Array([1, 2, 3]).buffer

// A phone with the installed app: a service worker whose push manager has `existing` as its subscription.
function installedApp(existing: { key: ArrayBuffer } | null) {
  const subscription = {
    endpoint: SUBSCRIPTION.endpoint,
    toJSON: () => SUBSCRIPTION,
    options: { applicationServerKey: existing?.key ?? null },
    unsubscribe: vi.fn().mockResolvedValue(true),
  }
  const pushManager = {
    getSubscription: vi.fn().mockResolvedValue(existing && subscription),
    subscribe: vi.fn().mockResolvedValue(subscription),
  }
  Object.defineProperty(navigator, 'serviceWorker', {
    configurable: true,
    value: { getRegistration: vi.fn().mockResolvedValue({ pushManager }) },
  })
  Object.defineProperty(window, 'PushManager', { configurable: true, value: class {} })
  vi.stubEnv('VAPID_PUBLIC_KEY', KEY)
  const fetch = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))
  vi.stubGlobal('fetch', fetch)
  return { pushManager, fetch }
}

test('subscribes with the server key and saves the subscription', async () => {
  const { pushManager, fetch } = installedApp(null)
  vi.stubGlobal('Notification', { requestPermission: vi.fn().mockResolvedValue('granted') })
  render(<AlertsToggle />)

  fireEvent.click(await screen.findByRole('button', { name: 'Turn on alerts on this phone' }))

  expect(await screen.findByText('Alerts are on for this phone.')).toBeTruthy()
  expect(pushManager.subscribe).toHaveBeenCalledWith({ userVisibleOnly: true, applicationServerKey: KEY })
  expect(fetch).toHaveBeenCalledWith('/api/push-subscription', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(SUBSCRIPTION),
  })
})

test('sends an existing subscription again and says alerts are on', async () => {
  const { fetch } = installedApp({ key: KEY_BYTES })
  render(<AlertsToggle />)

  expect(await screen.findByText('Alerts are on for this phone.')).toBeTruthy()
  expect(fetch).toHaveBeenCalledTimes(1)
})

test('drops a subscription made with other keys and offers to turn alerts on again', async () => {
  const { pushManager, fetch } = installedApp({ key: new Uint8Array([9, 9, 9]).buffer })
  render(<AlertsToggle />)

  expect(await screen.findByRole('button', { name: 'Turn on alerts on this phone' })).toBeTruthy()
  const old = await pushManager.getSubscription.mock.results[0].value
  expect(old.unsubscribe).toHaveBeenCalled()
  expect(fetch).not.toHaveBeenCalled()
})

test('says so when notifications are blocked', async () => {
  const { pushManager } = installedApp(null)
  vi.stubGlobal('Notification', { requestPermission: vi.fn().mockResolvedValue('denied') })
  render(<AlertsToggle />)

  fireEvent.click(await screen.findByRole('button', { name: 'Turn on alerts on this phone' }))

  expect((await screen.findByRole('alert')).textContent).toContain('Notifications are blocked')
  expect(pushManager.subscribe).not.toHaveBeenCalled()
})

test('explains that alerts need the installed app', async () => {
  vi.stubEnv('VAPID_PUBLIC_KEY', KEY)
  render(<AlertsToggle />)

  expect(await screen.findByText('Alerts work only in the installed app.')).toBeTruthy()
})

test('explains that alerts need the key at build time', async () => {
  vi.stubEnv('VAPID_PUBLIC_KEY', '')
  render(<AlertsToggle />)

  expect(await screen.findByText('Alerts need VAPID_PUBLIC_KEY in .env when the app is built.')).toBeTruthy()
})

test('turns alerts off in the browser and on the server', async () => {
  const { pushManager, fetch } = installedApp({ key: KEY_BYTES })
  render(<AlertsToggle />)

  fireEvent.click(await screen.findByRole('button', { name: 'Turn off alerts on this phone' }))

  expect(await screen.findByRole('button', { name: 'Turn on alerts on this phone' })).toBeTruthy()
  const subscription = await pushManager.getSubscription.mock.results[0].value
  expect(subscription.unsubscribe).toHaveBeenCalled()
  expect(fetch).toHaveBeenLastCalledWith('/api/push-subscription', {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ endpoint: SUBSCRIPTION.endpoint }),
  })
})
