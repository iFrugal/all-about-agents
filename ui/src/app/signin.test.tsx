import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { StrictMode } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, session, SIGNED_OUT } from '../api/client';
import { accessToken, browser, configureSignIn, returnPath } from '../lib/signin';
import { RequireSession } from './session';
import { SignIn, SignInCallback } from './SignIn';

const ISSUER = 'https://login.example.com/v2.0';
const CONFIG = { issuer: ISSUER, clientId: 'web', scopes: 'openid offline_access api://web/use', providerName: 'Acme' };

/** The library, without a provider behind it. The real one is used in the browser tests. */
const oidc = vi.hoisted(() => ({
  settings: {} as Record<string, unknown>,
  issuer: vi.fn(),
  request: vi.fn(),
  response: vi.fn(),
  refresh: vi.fn(),
}));
vi.mock('oidc-client-ts', () => ({
  WebStorageStateStore: class {
    constructor(readonly options: unknown) {}
  },
  OidcClient: class {
    constructor(settings: Record<string, unknown>) {
      oidc.settings = settings;
    }
    metadataService = { getIssuer: oidc.issuer };
    createSigninRequest = oidc.request;
    processSigninResponse = oidc.response;
    useRefreshToken = oidc.refresh;
  },
}));

const problem = (error: string, state?: unknown) =>
  Object.assign(new Error('<b>raw provider text</b>'), { name: 'ErrorResponse', error, state });

const answer = (n = 1, more: object = {}) => ({
  access_token: `access-${n}`,
  refresh_token: `refresh-${n}`,
  id_token: 'id',
  expires_in: 3600,
  profile: { iss: ISSUER, aud: 'web', preferred_username: 'ada@example.com' },
  userState: { to: '/drift?x=1' },
  ...more,
});

const signedIn = (more: object = {}) =>
  sessionStorage.setItem(
    'agents.sign-in',
    JSON.stringify({ accessToken: 'access-0', refreshToken: 'refresh-0', account: 'ada@example.com', ...more }),
  );
const expired = { renewAt: 1, expiresAt: 1 };

function me(status: number, body: object = {}) {
  const data = status === 200 ? { tenant: 'default', role: 'VIEWER', name: 'ada', keyId: 'oidc' } : undefined;
  return vi
    .spyOn(api, 'GET')
    .mockImplementation((() =>
      Promise.resolve({ data, error: data ? undefined : body, response: new Response(null, { status }) })) as never);
}

function open(at: string | { pathname: string; state?: unknown }) {
  const router = createMemoryRouter(
    [
      { path: '/sign-in', element: <SignIn /> },
      { path: '/sign-in/callback', element: <SignInCallback /> },
      { element: <RequireSession />, children: [{ path: '*', element: <h1>A page</h1> }] },
    ],
    { initialEntries: [at] },
  );
  render(
    <StrictMode>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  );
  return router;
}

/** Opens the address the provider sends the browser back to. Each test needs its own code: one works only once. */
function comeBack(query: string, state = 'st') {
  sessionStorage.setItem(`agents.oidc.${state}`, '{}');
  window.history.replaceState(null, '', `/sign-in/callback?${query}`);
  return open('/sign-in/callback');
}

let go: ReturnType<typeof vi.spyOn>;
beforeEach(() => {
  sessionStorage.clear();
  localStorage.clear();
  window.history.replaceState(null, '', '/');
  vi.stubGlobal('isSecureContext', true);
  Object.values(oidc).forEach((f) => typeof f === 'function' && f.mockReset());
  oidc.issuer.mockResolvedValue(ISSUER);
  oidc.request.mockResolvedValue({ url: `${ISSUER}/authorize?x` });
  configureSignIn(CONFIG);
  go = vi.spyOn(browser, 'go').mockImplementation(() => {});
});

describe('returnPath', () => {
  it('keeps pages of this app', () => {
    for (const ok of ['/agents/x', '/compare?baseline=a&current=b', '/traces/1#step-2', '/agents/a%2Fb/setup'])
      expect(returnPath(ok)).toBe(ok);
  });

  it('sends everything else to the start page', () => {
    for (const bad of [
      '//evil.example',
      '/\\evil.example',
      '/\t/evil.example',
      '/.//evil.example',
      '/x/..//evil.example',
      'https://evil.example/agents',
      'javascript:alert(1)',
      'agents',
      '',
      '/',
      '/sign-in?sso',
      '/sign-in/callback?code=1',
      '/api/v1/me',
      undefined,
      null,
      { a: 1 },
    ])
      expect(returnPath(bad), String(bad)).toBe('/agents');
  });
});

describe('access token', () => {
  it('is used as it is while it lasts', async () => {
    signedIn({ renewAt: Date.now() + 60_000, expiresAt: Date.now() + 120_000 });
    expect(await session.token()).toBe('access-0');
    expect(oidc.refresh).not.toHaveBeenCalled();
  });

  it('is renewed once for requests that run side by side, and the new refresh token replaces the old one', async () => {
    signedIn(expired);
    oidc.refresh.mockImplementation(async () => {
      await new Promise((r) => setTimeout(r, 20));
      return answer(1);
    });
    expect(await Promise.all([session.token(), session.token(), session.token()])).toEqual(Array(3).fill('access-1'));
    expect(oidc.refresh).toHaveBeenCalledTimes(1);
    expect(oidc.refresh.mock.calls[0]?.[0]).toMatchObject({
      state: { refresh_token: 'refresh-0', scope: CONFIG.scopes },
    });
    expect(sessionStorage.getItem('agents.sign-in')).toContain('refresh-1');
    expect(await session.token()).toBe('access-1');
    expect(oidc.refresh).toHaveBeenCalledTimes(1);
  });

  it('keeps the refresh token when the provider sends no new one', async () => {
    signedIn(expired);
    oidc.refresh.mockResolvedValue(answer(1, { refresh_token: undefined }));
    await accessToken();
    expect(sessionStorage.getItem('agents.sign-in')).toContain('refresh-0');
  });

  it('is gone when the provider ends the session', async () => {
    signedIn(expired);
    oidc.refresh.mockRejectedValue(problem('invalid_grant'));
    expect(await accessToken()).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('survives a network problem, and a token that still works is used', async () => {
    oidc.refresh.mockRejectedValue(new TypeError('Failed to fetch'));
    signedIn({ renewAt: 1, expiresAt: Date.now() + 30_000 });
    expect(await accessToken()).toBe('access-0');
    signedIn(expired);
    await expect(accessToken()).rejects.toMatchObject({ problem: 'unreachable' });
    expect(sessionStorage.getItem('agents.sign-in')).toContain('refresh-0');
  });

  it('does not sign someone back in who signed out while it was being renewed', async () => {
    signedIn(expired);
    let done: (r: unknown) => void = () => {};
    oidc.refresh.mockReturnValue(new Promise((r) => (done = r)));
    const waiting = accessToken();
    await waitFor(() => expect(oidc.refresh).toHaveBeenCalled());
    session.clear();
    done(answer(1));
    expect(await waiting).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('gives way to an API key, and a key to it', async () => {
    signedIn();
    session.setKey('aag_1');
    expect(await session.token()).toBe('aag_1');
    expect(sessionStorage.getItem('agents.sign-in')).toBeNull();
  });
});

describe('sign-in page', () => {
  it('has only the key form without a provider', () => {
    configureSignIn(undefined);
    open('/sign-in');
    expect(screen.getAllByRole('button').map((b) => b.textContent)).toEqual(['Sign in']);
    expect(screen.getByText(/No key yet/)).toBeInTheDocument();
  });

  it('needs an issuer and a client id for the button', () => {
    configureSignIn({ issuer: ISSUER });
    open('/sign-in');
    expect(screen.queryByRole('button', { name: /Sign in with/ })).toBeNull();
  });

  it('offers the provider first and the key second, and starts nothing by itself', async () => {
    open({ pathname: '/sign-in', state: { from: '/drift' } });
    expect(screen.getAllByRole('button').map((b) => b.textContent)).toEqual([
      'Sign in with Acme',
      'Sign in with a key',
    ]);
    expect(go).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Sign in with Acme' }));
    await waitFor(() => expect(go).toHaveBeenCalledWith(`${ISSUER}/authorize?x`));
    expect(oidc.request.mock.calls[0]?.[0]).toMatchObject({ state: { to: '/drift' }, nonce: expect.any(String) });
    expect(oidc.settings).toMatchObject({
      response_type: 'code',
      loadUserInfo: false,
      stateStore: { options: { store: sessionStorage } },
    });
    expect(oidc.settings).not.toHaveProperty('client_secret');
    expect(localStorage.length).toBe(0);
  });

  it('says so when the provider cannot be reached, or is not who it should be', async () => {
    oidc.issuer.mockRejectedValue(new TypeError('Failed to fetch'));
    open('/sign-in');
    const button = screen.getByRole('button', { name: 'Sign in with Acme' });
    await userEvent.click(button);
    expect(await screen.findByText(/Could not reach Acme/)).toBeInTheDocument();
    oidc.issuer.mockResolvedValue('https://evil.example');
    await userEvent.click(button);
    expect(await screen.findByText(/did not complete/)).toBeInTheDocument();
    expect(go).not.toHaveBeenCalled();
  });

  it('explains that a plain http address cannot be used', async () => {
    vi.stubGlobal('isSecureContext', false);
    open('/sign-in');
    await userEvent.click(screen.getByRole('button', { name: 'Sign in with Acme' }));
    expect(await screen.findByText(/needs a secure address/)).toBeInTheDocument();
  });

  it('goes straight to the provider from a link with ?sso, once, and forgets the parameter', async () => {
    me(401);
    const router = open('/sign-in?sso&to=/agents/x');
    await waitFor(() => expect(go).toHaveBeenCalledTimes(1));
    expect(oidc.request).toHaveBeenCalledTimes(1);
    expect(oidc.request.mock.calls[0]?.[0]).toMatchObject({ state: { to: '/agents/x' } });
    expect(router.state.location).toMatchObject({ pathname: '/sign-in', search: '' });
  });

  it('opens the page of a ?sso link when already signed in', async () => {
    signedIn();
    me(200);
    const router = open('/sign-in?sso&to=/agents/x');
    expect(await screen.findByText('A page')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/agents/x');
    expect(go).not.toHaveBeenCalled();
  });

  it('shows the normal page for a ?sso link without a provider', async () => {
    configureSignIn(undefined);
    me(401);
    const router = open('/sign-in?sso&to=//evil.example');
    await waitFor(() => expect(router.state.location.search).toBe(''));
    expect(screen.getByLabelText('API key')).toBeInTheDocument();
    expect(router.state.location.state).toEqual({ from: '/agents' });
  });
});

describe('coming back from the provider', () => {
  it('finishes once, drops the code from the address and opens the page that was asked for', async () => {
    session.setKey('aag_old');
    oidc.response.mockResolvedValue(answer());
    me(200);
    const router = comeBack('code=c1&state=st');
    expect(await screen.findByText('A page')).toBeInTheDocument();
    expect(router.state.location).toMatchObject({ pathname: '/drift', search: '?x=1' });
    expect(oidc.response).toHaveBeenCalledTimes(1);
    expect(window.location.href).not.toContain('c1');
    expect(await session.token()).toBe('access-1');
  });

  it.each([
    ['refused', problem('access_denied', { to: '/drift' }), /You cancelled, or this account is not allowed/],
    ['expired', problem('invalid_grant'), /expired or was already used/],
    ['unreachable', new TypeError('Failed to fetch'), /Could not reach Acme/],
    ['misconfigured', problem('invalid_scope'), /did not complete.*code for this is invalid_scope/],
    ['odd', problem('<img src=x>'), /did not complete. If it happens again, tell an admin.$/],
  ])('explains a sign-in that was %s, and does not try again', async (name, error, words) => {
    oidc.response.mockRejectedValue(error);
    const router = comeBack(`error=${name}&state=st`);
    expect(await screen.findByRole('alert')).toHaveTextContent(words);
    expect(screen.queryByText(/raw provider text/)).toBeNull();
    expect(go).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Back to sign-in' }));
    expect(router.state.location.pathname).toBe('/sign-in');
    if (name === 'refused') expect(router.state.location.state).toEqual({ from: '/drift' });
    expect(go).not.toHaveBeenCalled();
  });

  it('refuses an answer this tab did not ask for without telling the provider', async () => {
    comeBack('code=c2&state=other');
    expect(await screen.findByRole('alert')).toHaveTextContent(/expired or was already used/);
    expect(oidc.response).not.toHaveBeenCalled();
  });

  it('refuses an ID token for another app', async () => {
    oidc.response.mockResolvedValue(answer(1, { profile: { iss: ISSUER, aud: 'another' } }));
    comeBack('code=c3&state=st');
    expect(await screen.findByRole('alert')).toHaveTextContent(/did not complete/);
    expect(await session.token()).toBeNull();
  });

  it('explains a server that does not accept the token, and forgets it', async () => {
    oidc.response.mockResolvedValue(answer());
    me(401);
    comeBack('code=c4&state=st');
    expect(await screen.findByRole('alert')).toHaveTextContent(/this server did not accept it/);
    expect(await session.token()).toBeNull();
  });

  it('says which account has no role and lets the person choose another', async () => {
    oidc.response.mockResolvedValue(answer());
    me(403, { error: 'You are signed in, but this account has no role here.' });
    const router = comeBack('code=c5&state=st');
    expect(await screen.findByText('ada@example.com')).toBeInTheDocument();
    expect(go).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Use another account' }));
    await waitFor(() => expect(go).toHaveBeenCalled());
    expect(oidc.request.mock.calls[0]?.[0]).toMatchObject({ prompt: 'select_account', state: { to: '/drift?x=1' } });
    expect(router.state.location.pathname).toBe('/drift');
  });
});

describe('a restored session', () => {
  it('shows the same page when its account has no role, and the way back forgets it', async () => {
    signedIn();
    me(403);
    const router = open('/agents/x');
    expect(await screen.findByText('ada@example.com')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Back to sign-in' }));
    expect(await screen.findByRole('button', { name: 'Sign in with Acme' })).toBeInTheDocument();
    expect(router.state.location.state).toEqual({ from: '/agents/x' });
    expect(sessionStorage.length).toBe(0);
    expect(go).not.toHaveBeenCalled();
  });

  it('goes to sign-in when it ends, remembering the page', async () => {
    signedIn();
    const get = me(200);
    const router = open('/agents/x?tab=1');
    expect(await screen.findByText('A page')).toBeInTheDocument();
    get.mockRestore();
    me(401);
    window.dispatchEvent(new Event(SIGNED_OUT));
    expect(await screen.findByRole('button', { name: 'Sign in with Acme' })).toBeInTheDocument();
    expect(router.state.location.state).toEqual({ from: '/agents/x?tab=1' });
    expect(go).not.toHaveBeenCalled();
  });
});
