import { describe, expect, it } from 'vitest'
import { isShellPage, notificationUrl, pushNotification, shellAssets } from '../public/sw-rules.js'

const origin = 'http://localhost:5173'

describe('service worker rules', () => {
  it('finds the build files a page names', () => {
    const html = '<script type="module" src="/assets/index-Dq2.js"></script><link rel="stylesheet" href="/assets/index-9f.css">'
    expect(shellAssets(html)).toEqual(['/assets/index-Dq2.js', '/assets/index-9f.css'])
  })

  it('takes only a successful HTML page as the shell', () => {
    expect(isShellPage(new Response('', { headers: { 'content-type': 'text/html; charset=utf-8' } }))).toBe(true)
    expect(isShellPage(new Response('', { status: 502, headers: { 'content-type': 'text/html' } }))).toBe(false)
    expect(isShellPage(new Response('{}', { headers: { 'content-type': 'application/json' } }))).toBe(false)
  })

  it('opens only Tacho from a notification', () => {
    expect(notificationUrl('/#/jobs/a%3Ab', origin)).toBe(origin + '/#/jobs/a%3Ab')
    expect(notificationUrl('https://evil.example/', origin)).toBe(origin + '/')
    expect(notificationUrl(undefined, origin)).toBe(origin + '/')
  })

  it('shows a push even when its payload is broken or partial', () => {
    expect(pushNotification({ json: () => ({ title: 'New job', body: 'At X', url: '/#/jobs/1' }) }))
      .toEqual({ title: 'New job', options: { icon: '/icon-192.png', body: 'At X', data: { url: '/#/jobs/1' } } })
    expect(pushNotification({ json: () => { throw new SyntaxError('not JSON') } }))
      .toEqual({ title: 'Tacho', options: { icon: '/icon-192.png' } })
    expect(pushNotification(null)).toEqual({ title: 'Tacho', options: { icon: '/icon-192.png' } })
  })
})
