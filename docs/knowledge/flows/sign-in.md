---
type: Flow
title: "Sign-in"
description: "From the sign-in button to a role: the provider, the code exchange in the browser, and the token checks on the server."
tags: [flow, security, sign-in, oidc]
---

1. The UI reads `/config.json`. With `agents.oidc.client-id` set it holds `signIn` (issuer, client id, scopes, provider name), and `UiHeadersFilter` adds the provider's origins to `connect-src`.
2. The button, or `/sign-in?sso` from another app, calls `startSignIn` in `ui/src/lib/signin.ts`: discovery, then a full-page redirect with PKCE, state and nonce. The page to return to is kept with the state in session storage, not in the address.
3. The provider sends the browser to `/sign-in/callback`. The code and state leave the address first. `finishSignIn` exchanges the code once and checks state, nonce, issuer and audience. A state that this tab did not create is refused without calling the provider.
4. The access token goes to the API as the bearer token. `OidcJwtIdentity` checks signature, issuer, audience and times, and maps the groups claim to the highest role. No mapped role is a 403 with a sentence for the person, and any other bad token is a 401.
5. `session.token()` renews a token that is about to expire, once for all requests that wait. If the provider refuses, the tokens are dropped, the API answers 401, and the app goes to the sign-in page and back to the same page afterwards. If the provider cannot be reached, the sign-in is kept and the request fails.
6. Sign out removes the tokens of this tab. Nothing starts by itself after a sign-out or a failure, so there are no redirect loops.

# Choices
- `OidcClient` of oidc-client-ts and not its `UserManager`, whose defaults use frames, polling and local storage.
- Signing keys are read by one request at a time, at most every 10 minutes, once a minute for unknown key ids, and 10 seconds after a failure. The last keys stay in use for 24 hours while the issuer is down.
- An account at the provider is not access: `agents.oidc.group-roles` is required and there is no default role. Sign-on through a proxy (`ProxySsoIdentity`) still makes unmapped people viewers, because the proxy decides who gets through.

Settings: "Sign-in with an OpenID Connect provider" in the [README](../../../README.md).
