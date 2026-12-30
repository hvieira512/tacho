import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import type { components } from './api'
import App from './App'
import { lastToday } from './shared'

type Profile = components['schemas']['Profile']

beforeEach(() => {
  vi.stubGlobal('scrollTo', vi.fn())
})

afterEach(() => {
  cleanup()
  // As a page reload would.
  lastToday.value = null
  vi.unstubAllGlobals()
  window.location.hash = ''
})

const profile: Profile = {
  version: 3,
  titleKeywords: ['engineer', 'full stack'],
  excludedKeywords: [],
  workModes: ['remote', 'hybrid'],
  places: ['Portugal', 'Viana do Castelo'],
  mutedCompanyIds: ['sofico'],
  quietHours: { start: '23:00', end: '08:00' },
  mergeWindowMinutes: 10,
}

/** Answers each "METHOD path" with the next response queued for it, and records what was sent. */
function serve(routes: Record<string, Response[]>) {
  const fetch = vi.fn(async (path: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${path}`
    const response = routes[key]?.shift()
    if (!response) throw new Error(`unexpected ${key}`)
    return response
  })
  vi.stubGlobal('fetch', fetch)
  return fetch
}

function sent(fetch: ReturnType<typeof serve>, key: string) {
  return fetch.mock.calls
    .filter(([path, init]) => `${init?.method ?? 'GET'} ${path}` === key)
    .map(([, init]) => JSON.parse(String(init!.body)))
}

function open(hash: string) {
  window.location.hash = hash
  render(<App />)
}

test('the app opens on Today, and the bottom bar links every screen and marks the current one', async () => {
  serve({ 'GET /api/today': [Response.json({ since: null, until: null, entries: [] })] })
  open('')

  const bar = screen.getByRole('navigation', { name: 'Screens' })
  expect(within(bar).getAllByRole('link').map((link) => link.getAttribute('href'))).toEqual([
    '#/today',
    '#/',
    '#/companies',
    '#/settings',
  ])
  expect(within(bar).getByRole('link', { name: 'Today' }).getAttribute('aria-current')).toBe('page')
  expect(await screen.findByText('Nothing new for you since then.')).toBeTruthy()
})

test('Today lists the news since the last visit, then marks it seen up to the until it was given', async () => {
  const fetch = serve({
    'GET /api/today': [
      Response.json({
        since: '2026-12-29T08:00:00Z',
        until: '2026-12-30T10:00:00Z',
        entries: [
          {
            jobId: 'example:example-co:1',
            title: 'Backend Engineer (fake job)',
            companyName: 'Example Co',
            url: 'https://example.com/jobs/1',
            locations: ['Porto'],
            workMode: 'hybrid',
            postedAt: '2026-12-28T09:30:00Z',
            type: 'job.changed',
            at: '2026-12-30T09:15:00Z',
            summary: 'title changed',
          },
        ],
      }),
    ],
    'POST /api/today/seen': [new Response(null, { status: 204 })],
  })
  open('#/today')

  const title = await screen.findByRole('link', { name: 'Backend Engineer (fake job)' })
  expect(title.getAttribute('href')).toBe('#/jobs/example%3Aexample-co%3A1')
  expect(screen.getByText('Example Co · Porto · hybrid')).toBeTruthy()
  expect(screen.getByText(/title changed/).textContent).toBe('title changed · 30/12/2026, 09:15')
  expect(screen.getByText(/Since your last visit/).textContent).toContain('29/12/2026, 08:00')
  expect(screen.getByRole('link', { name: 'Today' }).getAttribute('aria-current')).toBe('page')
  await waitFor(() => expect(sent(fetch, 'POST /api/today/seen')).toEqual([{ until: '2026-12-30T10:00:00Z' }]))
})

test('coming back to Today from a job shows the same list again, without fetching or marking seen twice', async () => {
  const today = {
    since: null,
    until: '2026-12-30T10:00:00Z',
    entries: [
      {
        jobId: 'example:example-co:1',
        title: 'Backend Engineer (fake job)',
        companyName: 'Example Co',
        url: 'https://example.com/jobs/1',
        locations: [],
        workMode: 'remote',
        postedAt: '2026-12-28T09:30:00Z',
        type: 'job.posted',
        at: '2026-12-30T09:15:00Z',
        summary: 'posted',
      },
    ],
  }
  const fetch = serve({
    'GET /api/today': [Response.json(today)],
    'POST /api/today/seen': [new Response(null, { status: 204 })],
    'GET /api/jobs/example%3Aexample-co%3A1': [new Response(null, { status: 404 })],
  })
  open('#/today')
  await screen.findByRole('link', { name: 'Backend Engineer (fake job)' })
  await waitFor(() => expect(sent(fetch, 'POST /api/today/seen')).toHaveLength(1))

  window.location.hash = '#/jobs/example%3Aexample-co%3A1'
  window.dispatchEvent(new HashChangeEvent('hashchange'))
  await screen.findByRole('heading', { name: 'Job not found' })
  window.location.hash = '#/today'
  window.dispatchEvent(new HashChangeEvent('hashchange'))

  expect(await screen.findByRole('link', { name: 'Backend Engineer (fake job)' })).toBeTruthy()
  expect(fetch.mock.calls.filter(([path]) => path === '/api/today')).toHaveLength(1)
  expect(sent(fetch, 'POST /api/today/seen')).toHaveLength(1)
})

test('Today with nothing new says so, and has nothing to mark seen', async () => {
  const fetch = serve({
    'GET /api/today': [Response.json({ since: '2026-12-30T10:00:00Z', until: '2026-12-30T10:00:00Z', entries: [] })],
  })
  open('#/today')

  expect(await screen.findByText('Nothing new for you since then.')).toBeTruthy()
  expect(sent(fetch, 'POST /api/today/seen')).toEqual([])
})

test('Today shows an error when the API fails, and marks nothing seen', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {})
  const fetch = serve({ 'GET /api/today': [new Response('boom', { status: 500 })] })
  open('#/today')

  expect(await screen.findByRole('alert')).toBeTruthy()
  expect(sent(fetch, 'POST /api/today/seen')).toEqual([])
})

test('an unknown address is the job list, with Jobs marked current', async () => {
  serve({ 'GET /api/jobs?match=true': [Response.json([])] })
  open('#/nowhere')

  expect(await screen.findByText('No matching jobs right now.')).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Jobs' }).getAttribute('aria-current')).toBe('page')
})

test('#/ is the job list', async () => {
  serve({ 'GET /api/jobs?match=true': [Response.json([])] })
  open('#/')

  expect(await screen.findByText('No matching jobs right now.')).toBeTruthy()
  expect(screen.getByRole('link', { name: 'Jobs' }).getAttribute('aria-current')).toBe('page')
})

const companies = [
  { id: 'example-co', name: 'Example Co', openCount: 4, matchingCount: 1, muted: false },
  { id: 'sofico', name: 'Sofico', openCount: 2, matchingCount: 2, muted: true },
]

test('Companies lists counts, and muting saves the profile with the company added', async () => {
  const fetch = serve({
    'GET /api/companies': [Response.json(companies)],
    'GET /api/profile': [Response.json(profile)],
    'PUT /api/profile': [Response.json({ ...profile, version: 4, mutedCompanyIds: ['sofico', 'example-co'] })],
  })
  open('#/companies')

  const mute = await screen.findByRole('checkbox', { name: 'Mute Example Co' })
  expect(screen.getByText('4 open · 1 matching')).toBeTruthy()
  expect((screen.getByRole('checkbox', { name: 'Mute Sofico' }) as HTMLInputElement).checked).toBe(true)

  fireEvent.click(mute)

  await waitFor(() => expect((mute as HTMLInputElement).checked).toBe(true))
  expect(sent(fetch, 'PUT /api/profile')).toEqual([{ ...profile, mutedCompanyIds: ['sofico', 'example-co'] }])
})

test('Companies reloads and says so when the profile was saved elsewhere', async () => {
  serve({
    'GET /api/companies': [
      Response.json(companies),
      Response.json(companies.map((company) => ({ ...company, muted: company.id === 'example-co' }))),
    ],
    'GET /api/profile': [Response.json(profile), Response.json({ ...profile, version: 5, mutedCompanyIds: ['example-co'] })],
    'PUT /api/profile': [new Response(null, { status: 409 })],
  })
  open('#/companies')

  fireEvent.click(await screen.findByRole('checkbox', { name: 'Mute Sofico' }))

  expect((await screen.findByRole('alert')).textContent).toContain('changed elsewhere')
  // What was saved elsewhere shows: Example Co muted, Sofico not.
  await waitFor(() =>
    expect((screen.getByRole('checkbox', { name: 'Mute Example Co' }) as HTMLInputElement).checked).toBe(true),
  )
  expect((screen.getByRole('checkbox', { name: 'Mute Sofico' }) as HTMLInputElement).checked).toBe(false)
})

test('Settings shows the profile and saves the edited form, keeping version and muted companies', async () => {
  const fetch = serve({
    'GET /api/profile': [Response.json(profile)],
    'PUT /api/profile': [Response.json({ ...profile, version: 4, excludedKeywords: ['sales'] })],
  })
  open('#/settings')

  const titles = (await screen.findByRole('textbox', { name: /Title keywords/ })) as HTMLTextAreaElement
  expect(titles.value).toBe('engineer\nfull stack')
  expect((screen.getByRole('checkbox', { name: 'onsite' }) as HTMLInputElement).checked).toBe(false)
  expect((screen.getByLabelText('From') as HTMLInputElement).value).toBe('23:00')

  fireEvent.change(screen.getByRole('textbox', { name: /Excluded keywords/ }), { target: { value: ' sales \n\n' } })
  fireEvent.click(screen.getByRole('checkbox', { name: 'onsite' }))
  fireEvent.change(screen.getByRole('spinbutton', { name: /Merge alerts/ }), { target: { value: '30' } })
  fireEvent.click(screen.getByRole('button', { name: 'Save' }))

  expect((await screen.findByRole('status')).textContent).toBe('Saved.')
  expect(sent(fetch, 'PUT /api/profile')).toEqual([
    { ...profile, excludedKeywords: ['sales'], workModes: ['remote', 'hybrid', 'onsite'], mergeWindowMinutes: 30 },
  ])
  expect(screen.getByRole('region', { name: 'Alerts on this phone' })).toBeTruthy()
})

test('Settings reloads the latest profile and says so on a conflict', async () => {
  serve({
    'GET /api/profile': [Response.json(profile), Response.json({ ...profile, version: 9, places: ['Braga'] })],
    'PUT /api/profile': [new Response(null, { status: 409 })],
  })
  open('#/settings')

  const places = (await screen.findByRole('textbox', { name: /Places/ })) as HTMLTextAreaElement
  fireEvent.change(places, { target: { value: 'Madrid' } })
  fireEvent.click(screen.getByRole('button', { name: 'Save' }))

  expect((await screen.findByRole('alert')).textContent).toContain('changed elsewhere')
  await waitFor(() =>
    expect((screen.getByRole('textbox', { name: /Places/ }) as HTMLTextAreaElement).value).toBe('Braga'),
  )
})

test('Settings says why when the server refuses the profile', async () => {
  serve({
    'GET /api/profile': [Response.json(profile)],
    'PUT /api/profile': [new Response(null, { status: 400 })],
  })
  open('#/settings')

  fireEvent.click(await screen.findByRole('button', { name: 'Save' }))

  expect((await screen.findByRole('alert')).textContent).toBe("Couldn't save: the server refused these settings.")
})
