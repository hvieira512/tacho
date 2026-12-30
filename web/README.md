# Tacho web

Two views, both described in [`../openapi.yaml`](../openapi.yaml): the list of open jobs from `GET /api/jobs` (only those matching the profile, `?match=true`, unless "Show all" is ticked), and one job with its timeline from `GET /api/jobs/{jobId}`, opened at `#/jobs/<encoded id>`.

Needs Node 22.22.2 or newer; developed on Node 26.

```sh
npm ci
npm run dev:fixture   # no API needed: answers from fixtures/jobs.json and fixtures/job-details.json
npm run dev           # against the API: /api is proxied to http://127.0.0.1:8080
```

Open the address Vite prints (usually http://localhost:5173). In fixture mode, a closed job with a full timeline is at `#/jobs/example%3Aexample-co%3A4`.

Other scripts:

- `npm test` runs the tests once.
- `npm run build` type-checks and builds into `dist/`.
- `npm run lint` runs oxlint.
- `npm run gen:api` regenerates `src/api.d.ts` after `openapi.yaml` changes; commit the result.
- `npm run check:api` fails if `src/api.d.ts` is out of date with `openapi.yaml`.
