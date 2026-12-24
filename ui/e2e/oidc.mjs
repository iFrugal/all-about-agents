/**
 * A small OpenID Connect provider for the browser tests. It is as strict as a real one about the parts that matter:
 * PKCE, exact redirect addresses, codes that work once, refresh tokens that change on every use, and a token endpoint
 * that answers only the UI's origin. It has no passwords: its page asks which account to use. Keys are made at start.
 */
import { createHash, createSign, generateKeyPairSync, randomBytes } from 'node:crypto';
import { createServer } from 'node:http';

export const CLIENT_ID = 'e2e-web-client';

/** "short": the first token lasts 8 seconds, so the UI renews it after 4. "renews": whether a refresh token is honoured. */
const ACCOUNTS = {
  'ada@example.com': { roles: ['Agents.Admin'], renews: true },
  'vic@example.com': { roles: ['Agents.Viewer'], renews: true },
  'nora@example.com': { roles: [], renews: true },
  'sam@example.com': { roles: ['Agents.Admin'], short: true, renews: true },
  'rex@example.com': { roles: ['Agents.Admin'], short: true, renews: false },
};

const b64 = (v) => Buffer.from(v).toString('base64url');
const id = () => randomBytes(24).toString('base64url');

export function startProvider(port, uiOrigin) {
  const issuer = `http://127.0.0.1:${port}`;
  const redirectUri = `${uiOrigin}/sign-in/callback`;
  const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const kid = id();
  const codes = new Map();
  const refreshTokens = new Map();
  const sessions = new Map();

  const jwt = (claims) => {
    const input = `${b64(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid }))}.${b64(JSON.stringify(claims))}`;
    return `${input}.${createSign('RSA-SHA256').update(input).sign(privateKey, 'base64url')}`;
  };

  function tokens(grant) {
    const now = Math.floor(Date.now() / 1000);
    const life = grant.short ? 8 : 3600;
    const { roles } = ACCOUNTS[grant.account];
    const who = { iss: issuer, sub: createHash('sha256').update(grant.account).digest('hex').slice(0, 16) };
    const base = { ...who, aud: CLIENT_ID, iat: now, nbf: now, exp: now + life, preferred_username: grant.account };
    const refresh = id();
    refreshTokens.set(refresh, { ...grant, short: false, nonce: undefined });
    return {
      token_type: 'Bearer',
      expires_in: life,
      scope: 'openid profile offline_access',
      // Like the real ones, a token for someone without a role has no roles claim at all.
      access_token: jwt(roles.length ? { ...base, roles } : base),
      id_token: jwt(grant.nonce ? { ...base, nonce: grant.nonce } : base),
      refresh_token: refresh,
    };
  }

  /** The error a real provider would give, or the tokens. */
  function exchange(form) {
    const error = (code) => ({ status: 400, body: { error: code, error_description: '<b>not for people</b>' } });
    if (form.get('client_id') !== CLIENT_ID) return error('invalid_client');
    if (form.has('client_secret')) return error('invalid_request');
    if (form.get('grant_type') === 'refresh_token') {
      const grant = refreshTokens.get(form.get('refresh_token'));
      refreshTokens.delete(form.get('refresh_token'));
      return grant && ACCOUNTS[grant.account].renews ? { status: 200, body: tokens(grant) } : error('invalid_grant');
    }
    if (form.get('grant_type') !== 'authorization_code') return error('unsupported_grant_type');
    const grant = codes.get(form.get('code'));
    codes.delete(form.get('code'));
    const challenge = createHash('sha256')
      .update(form.get('code_verifier') ?? '')
      .digest('base64url');
    if (!grant || grant.challenge !== challenge || form.get('redirect_uri') !== redirectUri)
      return error('invalid_grant');
    return { status: 200, body: tokens(grant) };
  }

  const page = (res, body, headers = {}) =>
    res
      .writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', ...headers })
      .end(`<!doctype html><html lang="en"><title>Test provider</title><h1>Test provider</h1>${body}</html>`);

  function back(res, q, answer, headers = {}) {
    const to = new URL(redirectUri);
    for (const [k, v] of Object.entries({ ...answer, state: q.get('state') })) to.searchParams.set(k, v);
    res.writeHead(302, { Location: to.href, ...headers }).end();
  }

  function authorize(req, res, q) {
    const valid =
      q.get('client_id') === CLIENT_ID &&
      q.get('redirect_uri') === redirectUri &&
      q.get('response_type') === 'code' &&
      q.get('code_challenge_method') === 'S256' &&
      q.get('code_challenge') &&
      q.get('state') &&
      (q.get('scope') ?? '').split(' ').includes('openid');
    if (!valid) {
      res.writeHead(400).end('invalid request');
      return;
    }
    if (q.has('cancel')) {
      back(res, q, { error: 'access_denied', error_description: '<b>The user cancelled</b>' });
      return;
    }
    const known = sessions.get(/(?:^|; )idp=([^;]+)/.exec(req.headers.cookie ?? '')?.[1]);
    const picked = ACCOUNTS[q.get('account')] ? q.get('account') : null;
    const account = picked ?? (q.get('prompt') === 'select_account' ? null : known);
    if (!account) {
      const link = (extra, text) => {
        const u = new URLSearchParams([...q, extra]).toString().replaceAll('&', '&amp;');
        return `<p><a href="/authorize?${u}">${text}</a></p>`;
      };
      const accounts = Object.keys(ACCOUNTS).map((a) => link(['account', a], a));
      page(res, accounts.join('') + link(['cancel', '1'], 'Cancel'));
      return;
    }
    const code = id();
    const session = id();
    sessions.set(session, account);
    // A short token only right after the account was picked, so a test can go on working after signing in again.
    const short = Boolean(picked && ACCOUNTS[account].short);
    codes.set(code, { account, short, challenge: q.get('code_challenge'), nonce: q.get('nonce') });
    back(res, q, { code }, { 'Set-Cookie': `idp=${session}; HttpOnly; SameSite=Lax; Path=/` });
  }

  const server = createServer(async (req, res) => {
    const url = new URL(req.url, issuer);
    const json = (status, body, headers) =>
      res
        .writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers })
        .end(JSON.stringify(body));
    const anyone = { 'Access-Control-Allow-Origin': '*' };
    if (url.pathname === '/.well-known/openid-configuration') {
      json(
        200,
        {
          issuer,
          authorization_endpoint: `${issuer}/authorize`,
          token_endpoint: `${issuer}/token`,
          jwks_uri: `${issuer}/keys`,
          response_types_supported: ['code'],
          code_challenge_methods_supported: ['S256'],
        },
        anyone,
      );
    } else if (url.pathname === '/keys') {
      json(200, { keys: [{ ...publicKey.export({ format: 'jwk' }), kid, use: 'sig', alg: 'RS256' }] }, anyone);
    } else if (url.pathname === '/authorize') {
      authorize(req, res, url.searchParams);
    } else if (url.pathname === '/token' && req.method === 'POST') {
      let body = '';
      for await (const part of req) body += part;
      if (req.headers.origin !== uiOrigin) {
        json(400, { error: 'invalid_request' });
        return;
      }
      const { status, body: answer } = exchange(new URLSearchParams(body));
      json(status, answer, { 'Access-Control-Allow-Origin': uiOrigin, Vary: 'Origin' });
    } else {
      res.writeHead(404).end();
    }
  });
  return new Promise((r) => server.listen(port, '127.0.0.1', () => r(issuer)));
}
