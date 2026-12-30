import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import jobs from '../fixtures/jobs.json'
import App from './App'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

function serve(response: Response) {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response))
}

test('lists the jobs from the API', async () => {
  serve(Response.json(jobs))
  render(<App />)

  const link = await screen.findByRole('link', {
    name: 'Backend Engineer (fake job)',
  })
  expect(link.getAttribute('href')).toBe('https://example.com/jobs/1')
  expect(link.getAttribute('rel')).toBe('noopener noreferrer')
  expect(screen.getAllByRole('listitem')).toHaveLength(3)
  expect(screen.getByText('Example Co · Lisboa, Porto · hybrid')).toBeTruthy()
  expect(screen.getByText('Example Co · work mode unknown')).toBeTruthy()
  // 23:30 UTC on 20 July is already the 21st in Lisbon (summer time, UTC+1).
  expect(screen.getByText('21/07/2026')).toBeTruthy()
})

test('says so when there are no jobs', async () => {
  serve(Response.json([]))
  render(<App />)

  expect(await screen.findByText('No open jobs right now.')).toBeTruthy()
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
