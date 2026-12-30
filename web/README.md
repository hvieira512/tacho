# Tacho web

One page that lists open jobs from `GET /api/jobs`, as described in [`../openapi.yaml`](../openapi.yaml).

Needs Node 22.22.2 or newer; developed on Node 26.

```sh
npm ci
npm run dev:fixture   # no API needed: /api/jobs answers from fixtures/jobs.json
npm run dev           # against the API: /api is proxied to http://localhost:8080
```

Open the address Vite prints (usually http://localhost:5173).

Other scripts:

- `npm test` runs the tests once.
- `npm run build` type-checks and builds into `dist/`.
- `npm run lint` runs oxlint.
- `npm run gen:api` regenerates `src/api.d.ts` after `openapi.yaml` changes; commit the result.
- `npm run check:api` fails if `src/api.d.ts` is out of date with `openapi.yaml`.
