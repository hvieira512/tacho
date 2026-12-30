// The service worker's pure rules, in their own module so vitest can import them without a build.

// Build file names change with every build, so the shell's assets are the /assets/ files index.html names.
export function shellAssets(html) {
  return [...html.matchAll(/\/assets\/[^"]+/g)].map((match) => match[0])
}

// Only a page can be the shell: an error page or anything else must never replace it.
export function isShellPage(response) {
  return response.ok && (response.headers.get('content-type') ?? '').includes('text/html')
}

// A tap only ever opens Tacho itself, whatever the payload's url says; Tacho's front page when it says nothing usable.
export function notificationUrl(raw, origin) {
  try {
    const target = new URL(raw, origin)
    if (typeof raw === 'string' && target.origin === origin) return target.href
  } catch {
    // An unparseable url falls through to the front page.
  }
  return origin + '/'
}

// A push that can't be read still shows something, so a broken payload is noticed rather than lost.
export function pushNotification(data) {
  let payload = {}
  try {
    payload = data?.json() ?? {}
  } catch {
    // Not JSON: shown as a bare "Tacho".
  }
  const options = { icon: '/icon-192.png' }
  if (typeof payload.body === 'string') options.body = payload.body
  if (typeof payload.url === 'string') options.data = { url: payload.url }
  return { title: typeof payload.title === 'string' ? payload.title : 'Tacho', options }
}
