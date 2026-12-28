/**
 * Sign-in with an OpenID Connect provider: the authorization code flow with PKCE, in this tab, as a public client.
 * oidc-client-ts does the protocol and is loaded only when it is needed. Only its OidcClient is used, not its
 * UserManager, so nothing runs in frames, polls the provider or renews by itself. Everything is kept in session
 * storage, like the API key: this tab only, gone when it closes.
 */
export interface SignInConfig {
  issuer: string;
  clientId: string;
  scopes: string;
  providerName: string;
}

interface Tokens {
  accessToken: string;
  refreshToken?: string;
  /** Kept to check that a renewal is for the same person. */
  idToken?: string;
  /** Milliseconds since the epoch; missing when the provider did not say how long the token lasts. */
  renewAt?: number;
  expiresAt?: number;
  /** Who signed in, for the page that says this account has no access. */
  account?: string;
}

/** Why sign-in did not work. The page has a sentence for each; what the provider wrote is never shown. */
export type SignInProblem = 'refused' | 'expired' | 'unreachable' | 'insecure' | 'rejected' | 'failed';

export class SignInError extends Error {
  readonly problem: SignInProblem;
  /** The provider's error code, such as "invalid_scope", when it looks like one. */
  readonly code?: string;
  /** The page the person asked for, when that is still known. */
  readonly to?: string;
  constructor(problem: SignInProblem, code?: unknown, to?: string) {
    super(`sign-in: ${problem}`);
    this.name = 'SignInError';
    this.problem = problem;
    this.to = to;
    if (typeof code === 'string' && /^[a-z_]{1,40}$/.test(code)) this.code = code;
  }
}

const TOKENS = 'agents.sign-in';
const HOME = '/agents';
export const CALLBACK = '/sign-in/callback';

/** The one way out of the page, so tests can watch it. */
export const browser = { go: (url: string) => window.location.assign(url) };

let config: SignInConfig | null = null;

export const signInConfig = () => config;

const text = (v: unknown, fallback = '') => (typeof v === 'string' && v.trim() ? v.trim() : fallback);

/** Takes the signIn block of config.json. Without an issuer and a client id there is no sign-in button. */
export function configureSignIn(block: unknown) {
  const b = (typeof block === 'object' && block !== null ? block : {}) as Record<string, unknown>;
  const issuer = text(b.issuer);
  const clientId = text(b.clientId);
  config =
    issuer && clientId
      ? {
          issuer,
          clientId,
          scopes: text(b.scopes, 'openid profile offline_access'),
          providerName: text(b.providerName, 'single sign-on'),
        }
      : null;
}

/**
 * Where to go after sign-in: a page of this app, or the start page. The address is read the way the browser reads it,
 * so "//evil.example", "/\evil.example" and "/.//evil.example" do not get through.
 */
export function returnPath(raw: unknown): string {
  if (typeof raw !== 'string' || !raw.startsWith('/')) return HOME;
  let url: URL;
  try {
    url = new URL(raw, window.location.origin);
  } catch {
    return HOME;
  }
  if (url.origin !== window.location.origin || url.pathname.startsWith('//')) return HOME;
  if (/^\/(sign-in|api)(\/|$)/.test(url.pathname) || url.pathname === '/') return HOME;
  return url.pathname + url.search + url.hash;
}

function read(): Tokens | null {
  try {
    const t = JSON.parse(sessionStorage.getItem(TOKENS) ?? 'null') as Tokens | null;
    return typeof t?.accessToken === 'string' ? t : null;
  } catch {
    return null;
  }
}

export const clearSignIn = () => sessionStorage.removeItem(TOKENS);

/** The name of the signed-in account, as the provider gave it. */
export const signedInAs = () => read()?.account;

interface TokenResponse {
  access_token: string;
  refresh_token?: string;
  id_token?: string;
  expires_in?: number;
  profile: Record<string, unknown>;
}

function save(r: TokenResponse, before?: Tokens) {
  const life = r.expires_in === undefined ? undefined : r.expires_in * 1000;
  const p = r.profile;
  const tokens: Tokens = {
    accessToken: r.access_token,
    // A provider that does not rotate refresh tokens sends none, and the old one stays good.
    refreshToken: r.refresh_token ?? before?.refreshToken,
    idToken: r.id_token,
    // A minute early, or halfway through the life of a very short token.
    renewAt: life === undefined ? undefined : Date.now() + Math.max(life - 60_000, life / 2),
    expiresAt: life === undefined ? undefined : Date.now() + life,
    account: text(p.preferred_username) || text(p.email) || text(p.name) || before?.account,
  };
  sessionStorage.setItem(TOKENS, JSON.stringify(tokens));
  return tokens;
}

/** The provider or the network is having a bad moment: trying again later can work. */
function passing(e: unknown): boolean {
  const { name, error } = e as { name?: string; error?: string };
  return (
    e instanceof TypeError || name === 'ErrorTimeout' || error === 'temporarily_unavailable' || error === 'server_error'
  );
}

function problem(e: unknown): SignInError {
  if (e instanceof SignInError) return e;
  const { name, error, state } = e as { name?: string; error?: string; state?: { to?: unknown } };
  const to = state?.to === undefined ? undefined : returnPath(state.to);
  if (passing(e)) return new SignInError('unreachable', undefined, to);
  if (name !== 'ErrorResponse') return new SignInError('failed');
  if (error === 'access_denied') return new SignInError('refused', undefined, to);
  // The code was used before, or waited too long.
  if (error === 'invalid_grant') return new SignInError('expired');
  return new SignInError('failed', error, to);
}

async function connect() {
  const c = config;
  if (!c) throw new SignInError('failed');
  const { OidcClient, WebStorageStateStore } = await import('oidc-client-ts');
  const client = new OidcClient({
    authority: c.issuer,
    client_id: c.clientId,
    redirect_uri: window.location.origin + CALLBACK,
    response_type: 'code',
    response_mode: 'query',
    scope: c.scopes,
    // The default is local storage, which every tab shares and which outlives them.
    stateStore: new WebStorageStateStore({ prefix: 'agents.oidc.', store: sessionStorage }),
    // The name in the ID token is enough, and the content policy need not allow one more host.
    loadUserInfo: false,
    fetchRequestCredentials: 'omit',
    requestTimeoutInSeconds: 10,
  });
  // OpenID Connect Discovery 4.3: a document that names another issuer is not this provider's.
  if ((await client.metadataService.getIssuer()) !== c.issuer) throw new SignInError('failed');
  return { client, config: c };
}

let leaving: Promise<void> | undefined;

/** Goes to the provider. Resolves when the browser is on its way; the page is left soon after. */
export function startSignIn(to: string, otherAccount = false): Promise<void> {
  leaving ??= (async () => {
    // PKCE needs the browser's crypto, which exists only on https and on this machine.
    if (!window.isSecureContext) throw new SignInError('insecure');
    const { client } = await connect();
    const request = await client.createSigninRequest({
      state: { to: returnPath(to) },
      nonce: crypto.randomUUID(),
      ...(otherAccount ? { prompt: 'select_account' } : {}),
    });
    browser.go(request.url);
  })()
    .catch((e: unknown) => {
      throw problem(e);
    })
    .finally(() => {
      leaving = undefined;
    });
  return leaving;
}

let finishing: { url: string; done: Promise<string> } | undefined;

/**
 * Turns the provider's answer in the address into tokens and returns the page the person asked for. A code works once,
 * so asking twice for the same address (React runs effects twice in development) gives the same answer.
 */
export function finishSignIn(url: string): Promise<string> {
  if (finishing?.url === url) return finishing.done;
  const done = (async () => {
    const params = new URL(url).searchParams;
    if (!params.get('state')) throw new SignInError('expired');
    // Read first: unlike the library's error, this says plainly that this tab did not start the sign-in.
    if (sessionStorage.getItem(`agents.oidc.${params.get('state')}`) === null) throw new SignInError('expired');
    const { client, config: c } = await connect();
    const r = await client.processSigninResponse(url);
    const aud = r.profile.aud as string | string[] | undefined;
    if (r.profile.iss !== c.issuer || !(Array.isArray(aud) ? aud : [aud]).includes(c.clientId))
      throw new SignInError('failed');
    save(r);
    return returnPath((r.userState as { to?: unknown } | undefined)?.to);
  })().catch((e: unknown) => {
    throw problem(e);
  });
  finishing = { url, done };
  return done;
}

async function renew(old: Tokens): Promise<string | null> {
  const mine = () => read()?.accessToken === old.accessToken;
  try {
    const { client, config: c } = await connect();
    const r = await client.useRefreshToken({
      state: {
        refresh_token: old.refreshToken as string,
        id_token: old.idToken,
        session_state: null,
        // Always sent: some providers cannot tell what the token is for without it.
        scope: c.scopes,
        profile: {} as never,
      },
      timeoutInSeconds: 10,
    });
    // Signed out, or in as someone else, while the provider was answering.
    if (!mine()) return read()?.accessToken ?? null;
    return save(r, old).accessToken;
  } catch (e) {
    if (!mine()) return read()?.accessToken ?? null;
    if (passing(e)) {
      if (old.expiresAt && old.expiresAt > Date.now()) return old.accessToken;
      throw new SignInError('unreachable');
    }
    // The provider ended the session. Without a token the server says 401, and the app goes to sign-in.
    clearSignIn();
    return null;
  }
}

let renewing: Promise<string | null> | undefined;

/** The access token for a request, renewed first when it is about to expire. Null when nobody signed in this way. */
export async function accessToken(): Promise<string | null> {
  const t = read();
  if (!t) return null;
  if (!t.renewAt || t.renewAt > Date.now()) return t.accessToken;
  if (!t.refreshToken || !config) {
    if (!t.expiresAt || t.expiresAt > Date.now()) return t.accessToken;
    clearSignIn();
    return null;
  }
  renewing ??= renew(t).finally(() => {
    renewing = undefined;
  });
  return renewing;
}
