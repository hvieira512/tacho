import { readFileSync } from 'node:fs'
import react from '@vitejs/plugin-react'
import type { Plugin } from 'vite'
import { defineConfig } from 'vitest/config'

// `npm run dev` proxies /api to the API on :8080; `npm run dev:fixture` answers /api/jobs and
// /api/jobs/{jobId} from files instead.
// A few lines of dev-server middleware are enough for one GET; a mock library
// (MSW) or a fake server would be more to learn and maintain for the same result.
// `apply: 'serve'` keeps it out of the production build.
const fixtureApi: Plugin = {
  name: 'fixture-api',
  apply: 'serve',
  configureServer(server) {
    // Mounted on /api/jobs, so req.url is what follows it: '/' for the list, '/<encoded id>' for one job.
    // The fixture has no profile, so ?match=true answers every fixture job.
    server.middlewares.use('/api/jobs', (req, res) => {
      if (req.url!.split('?')[0] === '/') {
        res.setHeader('Content-Type', 'application/json')
        res.end(readFileSync(new URL('./fixtures/jobs.json', import.meta.url)))
        return
      }
      const details = JSON.parse(readFileSync(new URL('./fixtures/job-details.json', import.meta.url), 'utf8'))
      let jobId = ''
      try {
        jobId = decodeURIComponent(req.url!.split('?')[0].slice(1))
      } catch {
        // A malformed id is an unknown one: 404 below.
      }
      // hasOwn, so an id like "constructor" isn't found on the object's prototype.
      if (Object.hasOwn(details, jobId)) {
        res.setHeader('Content-Type', 'application/json')
        res.end(JSON.stringify(details[jobId]))
      } else {
        res.statusCode = 404
        res.end()
      }
    })
  },
}

const useFixture = process.env.USE_FIXTURE === '1'
// 127.0.0.1, not localhost: the API listens on IPv4 loopback only, and localhost may resolve to ::1 first,
// where something else can be listening on 8080.
const proxy = { '/api': 'http://127.0.0.1:8080' }

export default defineConfig({
  plugins: useFixture ? [react(), fixtureApi] : [react()],
  // The repository's .env, the one compose reads. Only VAPID_PUBLIC_KEY reaches the page: the browser needs it to
  // subscribe to pushes, and it is public. The private key and the passwords in the same file never match a prefix.
  envDir: '..',
  envPrefix: ['VITE_', 'VAPID_PUBLIC_KEY'],
  server: useFixture ? {} : { proxy },
  // `npm run serve`: the built app on the same address as the dev server, so `adb reverse tcp:5173` reaches it.
  // strictPort, so it fails instead of moving to another port the phone isn't forwarded to.
  preview: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
  test: { environment: 'jsdom' },
})
