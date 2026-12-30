// Caches the app shell so Tacho opens without the laptop; never /api, so job data is always fresh.
const CACHE = 'tacho-shell'
const STATIC = ['/manifest.webmanifest', '/icon.svg', '/icon-192.png', '/icon-512.png', '/icon-maskable-512.png']

// Build file names change with every build, so the shell is index.html plus the /assets/ files it names.
// Files from older builds are dropped, so the cache holds one build.
async function cacheShell(page) {
  const cache = await caches.open(CACHE)
  const assets = [...(await page.clone().text()).matchAll(/\/assets\/[^"]+/g)].map((match) => match[0])
  const keep = new Set(['/', ...STATIC, ...assets])
  for (const request of await cache.keys()) {
    if (!keep.has(new URL(request.url).pathname)) await cache.delete(request)
  }
  await cache.addAll([...STATIC, ...assets])
  await cache.put('/', page)
}

self.addEventListener('install', (event) => {
  event.waitUntil(fetch('/').then(cacheShell).then(() => self.skipWaiting()))
})

self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()))

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url)
  if (event.request.method !== 'GET' || url.origin !== location.origin || url.pathname.startsWith('/api/')) return
  if (event.request.mode === 'navigate') {
    // Network first: a fresh page whenever the laptop answers, the cached shell when it doesn't.
    event.respondWith(fetch(event.request)
      .then((page) => {
        if (page.ok) event.waitUntil(cacheShell(page.clone()))
        return page
      })
      .catch(() => caches.match('/')))
  } else {
    event.respondWith(caches.match(event.request).then((cached) => cached ?? fetch(event.request)))
  }
})

// The payload is {title, body, url}; url is where a tap goes, a job page in Tacho.
self.addEventListener('push', (event) => {
  const { title, body, url } = event.data.json()
  event.waitUntil(self.registration.showNotification(title, { body, icon: '/icon-192.png', data: { url } }))
})

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const target = new URL(event.notification.data.url, location.origin)
  // Only ever open Tacho itself, whatever the payload says.
  const url = target.origin === location.origin ? target.href : location.origin + '/'
  event.waitUntil(self.clients.matchAll({ type: 'window' }).then((windows) => {
    const open = windows[0]
    return open ? open.focus().then(() => open.navigate(url)) : self.clients.openWindow(url)
  }))
})
