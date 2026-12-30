import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import jobDetails from '../fixtures/job-details.json'
import jobs from '../fixtures/jobs.json'
import App from './App'

// jsdom doesn't implement scrolling.
beforeEach(() => {
  vi.stubGlobal('scrollTo', vi.fn())
})

// These tests are about the job list and the job page, so they start on the list's address.
beforeEach(() => {
  window.location.hash = '#/'
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  window.location.hash = ''
})

function serve(response: Response) {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response))
}

test('lists the jobs from the API', async () => {
  serve(Response.json(jobs))
  render(<App />)

  const title = await screen.findByRole('link', {
    name: 'Backend Engineer (fake job)',
  })
  // The id's ':' is encoded, so the address holds one opaque segment.
  expect(title.getAttribute('href')).toBe('#/jobs/example%3Aexample-co%3A1')
  const original = screen.getAllByRole('link', { name: 'original posting ↗' })[0]
  expect(original.getAttribute('href')).toBe('https://example.com/jobs/1')
  expect(original.getAttribute('rel')).toBe('noopener noreferrer')
  expect(screen.getAllByRole('listitem')).toHaveLength(3)
  expect(screen.getByText('Example Co · Lisboa, Porto · hybrid')).toBeTruthy()
  expect(screen.getByText('Example Co · work mode unknown')).toBeTruthy()
  // 23:30 UTC on 20 July is already the 21st in Lisbon (summer time, UTC+1).
  expect(screen.getByText('21/07/2026')).toBeTruthy()
})

test('says so when no job matches', async () => {
  serve(Response.json([]))
  render(<App />)

  expect(await screen.findByText('No matching jobs right now.')).toBeTruthy()
})

test('shows matching jobs by default, and every open job when asked', async () => {
  const fetch = vi.fn().mockResolvedValue(Response.json([jobs[0]]))
  vi.stubGlobal('fetch', fetch)
  render(<App />)

  await screen.findByRole('link', { name: 'Backend Engineer (fake job)' })
  expect(fetch.mock.calls[0][0]).toBe('/api/jobs?match=true')

  fetch.mockResolvedValue(Response.json(jobs))
  fireEvent.click(screen.getByRole('checkbox', { name: 'Show all, not only matching' }))

  await waitFor(() => expect(screen.getAllByRole('listitem')).toHaveLength(3))
  expect(fetch.mock.calls.at(-1)![0]).toBe('/api/jobs')
})

test('shows an error when the API fails', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {})
  serve(new Response('boom', { status: 500 }))
  render(<App />)

  expect(await screen.findByRole('alert')).toBeTruthy()
})

test('shows an error when the API answers with something that is not a list', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {})
  serve(new Response('{"error":"nope"}', { status: 200, headers: { 'Content-Type': 'application/json' } }))
  render(<App />)

  expect(await screen.findByRole('alert')).toBeTruthy()
})

test('shows a job and its timeline when the address names it', async () => {
  const fetch = vi.fn().mockResolvedValue(Response.json(jobDetails['example:example-co:4']))
  vi.stubGlobal('fetch', fetch)
  window.location.hash = '#/jobs/example%3Aexample-co%3A4'
  render(<App />)

  const heading = await screen.findByRole('heading', { name: 'Senior Data Engineer (fake job)' })
  // The focus comes from an effect after the render that shows the heading, so it may land a moment later.
  await waitFor(() => expect(document.activeElement).toBe(heading))
  expect(fetch.mock.calls[0][0]).toBe('/api/jobs/example%3Aexample-co%3A4')
  expect(screen.getByText(/Closed/).textContent).toContain('15/12/2026')
  expect(screen.getAllByRole('listitem').map((item) => item.textContent)).toEqual([
    '01/10/2026, 09:10 posted',
    // 23:30 UTC on 3 November is 23:30 in Lisbon (winter time, UTC+0).
    '03/11/2026, 23:30 title changed',
    '15/12/2026, 14:20 closed: vanished',
  ])
})

test('says so when the job is unknown', async () => {
  serve(new Response(null, { status: 404 }))
  window.location.hash = '#/jobs/example%3Aexample-co%3A99'
  render(<App />)

  expect(await screen.findByRole('heading', { name: 'Job not found' })).toBeTruthy()
})

test('opens the job when the address changes, as a link click or the back button does', async () => {
  serve(Response.json(jobs))
  render(<App />)
  await screen.findByRole('heading', { name: 'Open jobs' })

  serve(Response.json(jobDetails['example:example-co:1']))
  window.location.hash = '#/jobs/example%3Aexample-co%3A1'
  window.dispatchEvent(new HashChangeEvent('hashchange'))

  expect(await screen.findByRole('heading', { name: 'Backend Engineer (fake job)' })).toBeTruthy()
})
