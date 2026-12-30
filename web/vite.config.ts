import { readFileSync } from 'node:fs'
import react from '@vitejs/plugin-react'
import type { Plugin } from 'vite'
import { defineConfig } from 'vitest/config'

// `npm run dev` proxies /api to the API on :8080; `npm run dev:fixture` answers /api/jobs from a file instead.
// A few lines of dev-server middleware are enough for one GET; a mock library
// (MSW) or a fake server would be more to learn and maintain for the same result.
// `apply: 'serve'` keeps it out of the production build.
const fixtureApi: Plugin = {
  name: 'fixture-api',
  apply: 'serve',
  configureServer(server) {
    server.middlewares.use('/api/jobs', (_req, res) => {
      res.setHeader('Content-Type', 'application/json')
      res.end(readFileSync(new URL('./fixtures/jobs.json', import.meta.url)))
    })
  },
}

const useFixture = process.env.USE_FIXTURE === '1'

export default defineConfig({
  plugins: useFixture ? [react(), fixtureApi] : [react()],
  server: useFixture
    ? {}
    // 127.0.0.1, not localhost: the API listens on IPv4 loopback only, and localhost may resolve to ::1 first,
    // where something else can be listening on 8080.
    : { proxy: { '/api': 'http://127.0.0.1:8080' } },
  test: { environment: 'jsdom' },
})
