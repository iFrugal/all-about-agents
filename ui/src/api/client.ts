import createClient, { type Middleware } from 'openapi-fetch';
import { stream, type StreamOptions } from '../lib/sse';
import { accessToken, clearSignIn, configureSignIn } from '../lib/signin';
import type { paths } from './schema';

/** The key lives in this tab only and is gone when the tab closes. */
const KEY = 'agents.token';

/** Who this tab is: an API key, or the tokens of a sign-in with the identity provider. */
export const session = {
  /** What to send as the bearer token. Renews an access token that is about to expire. */
  token: async () => sessionStorage.getItem(KEY) ?? (await accessToken()),
  setKey: (key: string) => {
    clearSignIn();
    sessionStorage.setItem(KEY, key);
  },
  /** Makes room for a sign-in with the provider. */
  clearKey: () => sessionStorage.removeItem(KEY),
  clear: () => {
    sessionStorage.removeItem(KEY);
    clearSignIn();
  },
};

export class ApiError extends Error {
  readonly status: number;
  constructor(status: number, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
  }
}

/** Dispatched when the server stops accepting the caller's identity, so the app can go back to sign-in. */
export const SIGNED_OUT = 'agents:signed-out';

const auth: Middleware = {
  async onRequest({ request }) {
    const token = await session.token();
    if (token) request.headers.set('Authorization', `Bearer ${token}`);
    return request;
  },
  onResponse({ request, response }) {
    if (response.status === 401 && !request.url.endsWith('/api/v1/me')) {
      window.dispatchEvent(new Event(SIGNED_OUT));
    }
  },
};

function create(baseUrl: string) {
  const client = createClient<paths>({ baseUrl: baseUrl || window.location.origin });
  client.use(auth);
  return client;
}

export let api = create('');

/** Where the API lives. Same origin when the server ships this UI; set in config.json when it is hosted elsewhere. */
export let apiOrigin = window.location.origin;

export async function loadConfig() {
  try {
    const res = await fetch('/config.json', { cache: 'no-store' });
    const config: unknown = res.ok ? await res.json() : {};
    configureSignIn((config as { signIn?: unknown }).signIn);
    const url = (config as { apiBaseUrl?: unknown }).apiBaseUrl;
    if (typeof url === 'string' && url) {
      apiOrigin = url.replace(/\/+$/, '');
      api = create(apiOrigin);
    }
  } catch {
    // No config file: the API is on this origin.
  }
}

/** Reads a stream of events from the API, signed in the same way as every other request. */
export async function openStream(path: string, opts: Omit<StreamOptions, 'token'>): Promise<void> {
  try {
    await stream(apiOrigin + path, { ...opts, token: await session.token() });
  } catch (e) {
    if ((e as { status?: number }).status === 401) window.dispatchEvent(new Event(SIGNED_OUT));
    throw e;
  }
}

const FALLBACK: Record<number, string> = {
  401: 'You are signed out. Sign in again to continue.',
  403: 'Your role does not allow this.',
  404: 'Not found. It may have been deleted, or it belongs to another tenant.',
  413: 'That is too large to send. The limit is 5 MB.',
  429: 'The daily limit has been reached.',
};

/** The body's own message when the server wrote one for people; otherwise a plain sentence for the status. */
export function message(status: number, body: unknown): string {
  const text = typeof body === 'object' && body !== null ? (body as { error?: unknown }).error : undefined;
  const generic = typeof text !== 'string' || (typeof body === 'object' && body !== null && 'timestamp' in body);
  if (!generic) return text;
  return FALLBACK[status] ?? `The server could not do this (error ${status}). Try again in a moment.`;
}

/** Data on success, an ApiError otherwise. */
export async function ok<T>(call: Promise<{ data?: T; error?: unknown; response: Response }>): Promise<T> {
  let result;
  try {
    result = await call;
  } catch {
    throw new ApiError(0, 'Could not reach the server. Check your connection and try again.');
  }
  if (!result.response.ok) throw new ApiError(result.response.status, message(result.response.status, result.error));
  return result.data as T;
}
