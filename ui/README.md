# Web UI

React, TypeScript and Vite. It uses only the public REST API, so anything it does, your own UI can do too.

## Work on it

```bash
agents serve                 # the API on 127.0.0.1:8787, or: node e2e/server.mjs for one with demo data
npm ci && npm run dev       # http://localhost:5173, with /api sent to the server (AGENTS_API changes where)
```

`npm run lint`, `npm run typecheck` and `npm test` need no server. `npm run e2e` starts the packaged jar with
simulated models and tests it in a browser: every page (loading, phone width, accessibility) and the main tasks.
Run `./mvnw -DskipTests -Dgpg.skip=true package` first. `E2E_BROWSER=/path/to/chrome` uses a browser you already have.

## How it ships

- **With the server (default).** The Maven module packs `ui/dist` into the app jar, one deployment on one address.
- **API only.** `AGENTS_UI_ENABLED=false` at run time, or `-DskipUi` at build time.
- **On its own host.** Run `npm run build` and serve `dist/` with [deploy/nginx.conf](deploy/nginx.conf). Set
  `{"apiBaseUrl": "https://agents-api.example.com"}` in `config.json`, which is read at startup, so one build works
  everywhere. Set `AGENTS_CORS_ORIGINS=https://ui.example.com` on the server.

`config.json` holds public values only. The server writes its own from `AGENTS_OIDC_*`; the file in `public/` is for a
UI on its own host, which can offer sign-in with an OpenID Connect provider with the same block:

```json
{
  "apiBaseUrl": "https://agents-api.example.com",
  "signIn": {
    "issuer": "https://login.example.com",
    "clientId": "public-browser-client",
    "scopes": "openid profile offline_access",
    "providerName": "Example ID"
  }
}
```

## Links from other apps

`/sign-in?sso&to=/agents/claims-intake` signs people in with the provider without a click and opens that page. Someone
who is signed in already goes straight to it. `to` takes pages of this UI only. After a failure or a sign-out nothing
starts by itself.

## Building your own UI

The contract is [docs/openapi/v1.json](../docs/openapi/v1.json), also served at `/api/v1/openapi.json`. A test
compares it with the running server and with real responses. After changing the API:

```bash
./mvnw -pl agents-server -am -DskipUi -Dgpg.skip=true test -Dtest=OpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false -Dopenapi.update=true
cd ui && npm run api:types
```

## Rules the code keeps

- Traces, tool results and judge reasons are untrusted, so they are rendered as text. Lint refuses raw HTML.
- The API key, or the tokens of a sign-in, stay in the tab's session storage and are gone when it closes. Sign out
  removes them here and leaves the person signed in to the provider. Unsaved agent edits stay in local storage until saved, discarded
  or signed out, and hold names of environment variables, never secrets.
- The server decides what a role may do. The UI only hides what would be refused.
- Every request and event stream gets its token from `session.token()`, which renews one that is about to expire.
- The server's content policy allows no inline scripts, styles or frames, so nothing may add any.
