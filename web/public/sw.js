// Caches the app shell so Tacho opens without the laptop; never /api, so job data is always fresh.
import { isShellPage, notificationUrl, pushNotification, shellAssets } from './sw-rules.js'

const CACHE = 'tacho-shell'
const STATIC = ['/manifest.webmanifest', '/icon.svg', '/icon-192.png', '/icon-512.png', '/icon-maskable-512.png']

// The new build goes in first and the old one comes out last, so the cache never holds a page without its files.
async function cacheShell(page) {
  const cache = await caches.open(CACHE)
  const assets = shellAssets(await page.clone().text())
  await cache.addAll([...STATIC, ...assets])
  await cache.put('/', page)
  const keep = new Set(['/', ...STATIC, ...assets])
  for (const request of await cache.keys()) {
    if (!keep.has(new URL(request.url).pathname)) await cache.delete(request)
  }
}

self.addEventListener('install', (event) => {
  event.waitUntil(fetch('/')
    .then((page) => {
      if (!isShellPage(page)) throw new Error(`no app shell at /: ${page.status}`)
      return cacheShell(page)
    })
    .then(() => self.skipWaiting()))
})

self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()))

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'GET' || url.origin !== location.origin || url.pathname.startsWith('/api/')) return
  if (event.request.mode === 'navigate') {
    // Network first: a fresh page whenever the laptop answers, the cached shell when it doesn't.
    event.respondWith(fetch(event.request)
      .then((page) => {
        if (isShellPage(page)) event.waitUntil(cacheShell(page.clone()))
        return page
      })
      .catch(() => caches.match('/')))
  } else {
    event.respondWith(caches.match(event.request).then((cached) => cached ?? fetch(event.request)))
  }
})

// The payload is {title, body, url}; url is where a tap goes, a job page in Tacho.
self.addEventListener('push', (event) => {
  const { title, options } = pushNotification(event.data)
  event.waitUntil(self.registration.showNotification(title, options))
})

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const url = notificationUrl(event.notification.data?.url, location.origin)
  event.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windows) => {
    const open = windows[0]
    return open ? open.focus().then(() => open.navigate(url)) : self.clients.openWindow(url)
  }))
})
