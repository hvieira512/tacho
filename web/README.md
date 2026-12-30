# Tacho web

Five views, all reading the API described in [`../openapi.yaml`](../openapi.yaml), picked by the address with no router: the list of open jobs from `GET /api/jobs` (only those matching the profile, `?match=true`, unless "Show all" is ticked) at `#/`; one job with its timeline from `GET /api/jobs/{jobId}` at `#/jobs/<encoded id>`; Today (`#/today`), what happened to matching jobs since the last visit, which it then marks seen; Companies (`#/companies`), with a mute switch each; and Settings (`#/settings`), the profile's filters, quiet hours and merge window. The app opens on Today. A bar at the bottom links the four screens.

Needs Node 22.22.2 or newer; developed on Node 26.

```sh
npm ci
npm run dev:fixture   # no API needed: the job list and job pages answer from fixtures/ (Today, Companies and Settings need the API)
npm run dev           # against the API: /api is proxied to http://127.0.0.1:8080
```

Open the address Vite prints (usually http://localhost:5173). In fixture mode, a closed job with a full timeline is at `#/jobs/example%3Aexample-co%3A4`.

Other scripts:

- `npm test` runs the tests once.
- `npm run build` type-checks and builds into `dist/`.
- `npm run serve` builds, then serves `dist/` on http://127.0.0.1:5173 with `/api` proxied like `npm run dev`. Only this build registers the service worker.
- `npm run lint` runs oxlint.
- `npm run gen:api` regenerates `src/api.d.ts` after `openapi.yaml` changes; commit the result.
- `npm run check:api` fails if `src/api.d.ts` is out of date with `openapi.yaml`.
- `npm run vapid-keys` prints a new VAPID key pair for the repository's `.env` (see below).

## Installing it on the phone

Android installs a web app, with its own icon and push alerts, only from a secure origin. `localhost` counts as one, so the phone reaches the laptop over USB as `localhost`:

1. On the laptop: the API running, then `npm run serve` (port 5173; it stops rather than pick another).
2. Phone plugged in with USB debugging on: `adb reverse tcp:5173 tcp:5173`.
3. On the phone, Chrome: open http://localhost:5173, then menu → **Add to home screen** → **Install**.

The installed app opens on its own, without the browser bar. With the laptop unreachable it still opens, from the cached shell, but the list can't load: job data is never cached.

## Alerts on the phone

The installed app can receive a push when a matching job appears. Once, on the laptop: `npm run vapid-keys >> ../.env`, which adds `VAPID_PUBLIC_KEY` and `VAPID_PRIVATE_KEY` to the repository's `.env` (never committed). The alerts program signs pushes with the pair; the web app reads only the public half, at build time, so rebuild (`npm run serve`) after adding it. Then, in the installed app, open Settings, tap **Turn on alerts on this phone** under "Alerts on this phone" and allow notifications; **Turn off alerts on this phone** undoes it. With new keys, the app drops the phone's old subscription on its next open and offers the button again.
