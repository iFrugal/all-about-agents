import { expect, test, type Page } from '@playwright/test';
import { expectAccessible, KEY } from './helpers';

/** Sign-in with an OpenID Connect provider (oidc.mjs), through the real server, library and content policy. */

const withProvider = (page: Page) => page.getByRole('button', { name: 'Sign in with Test ID' });
const pick = (page: Page, account: string) => page.getByRole('link', { name: `${account}@example.com` }).click();
const atProvider = (page: Page) => expect(page.getByRole('heading', { name: 'Test provider' })).toBeVisible();

/** What must never happen in any of these tests, whatever else they check. */
const watched = new WeakMap<Page, { blocked: string[]; tokenCalls: string[] }>();
const seen = (page: Page) => watched.get(page) ?? { blocked: [], tokenCalls: [] };

test.beforeEach(({ page }) => {
  const w = { blocked: [] as string[], tokenCalls: [] as string[] };
  watched.set(page, w);
  page.on('console', (m) => {
    if (/content security policy|refused to|blocked/i.test(m.text())) w.blocked.push(m.text());
  });
  page.on('pageerror', (e) => w.blocked.push(e.message));
  page.on('request', (r) => {
    if (r.url().endsWith('/token')) w.tokenCalls.push(new URLSearchParams(r.postData() ?? '').get('grant_type') ?? '');
  });
});

test.afterEach(async ({ page }) => {
  expect(seen(page).blocked).toEqual([]);
  if (!page.url().includes('/authorize'))
    expect(await page.evaluate(() => Object.keys(localStorage).filter((k) => !k.startsWith('agents.draft.')))).toEqual(
      [],
    );
});

async function signInAs(page: Page, account: string, path = '/agents') {
  await page.goto(path);
  await withProvider(page).click();
  await pick(page, account);
}

test('signs in with the provider and comes back to the page that was asked for', async ({ page }) => {
  await page.goto('/compare?baseline=a&current=b');
  await expect(page).toHaveURL(/sign-in$/);
  await withProvider(page).click();
  await atProvider(page);
  const asked = new URL(page.url()).searchParams;
  expect(asked.get('code_challenge_method')).toBe('S256');
  expect(asked.get('nonce')).toBeTruthy();
  await pick(page, 'ada');
  await expect(page).toHaveURL(/\/compare\?baseline=a&current=b$/);
  await expect(page.getByText('ada@example.com')).toBeVisible();
  await expect(page.getByText('default, admin')).toBeVisible();
  expect(seen(page).tokenCalls).toEqual(['authorization_code']);
  // The code is not left behind in the history either.
  await page.goBack();
  expect(page.url()).not.toContain('code=');
});

test('goes straight through from another app, and back on a second visit', async ({ page }) => {
  await signInAs(page, 'ada');
  await expect(page.getByText('ada@example.com')).toBeVisible();
  // A new visit: the provider still knows the person, this app does not.
  await page.evaluate(() => sessionStorage.clear());
  await page.goto('/sign-in?sso&to=/drift');
  await expect(page).toHaveURL(/\/drift$/);
  await expect(page.getByText('ada@example.com')).toBeVisible();
  // Signed in already, so there is no need to ask the provider.
  const calls = seen(page).tokenCalls.length;
  await page.goto('/sign-in?sso&to=/traces');
  await expect(page).toHaveURL(/\/traces$/);
  expect(seen(page).tokenCalls).toHaveLength(calls);
  // Never to another site.
  await page.goto('/sign-in?sso&to=//evil.example.com');
  await expect(page).toHaveURL(/127\.0\.0\.1:\d+\/agents$/);
});

test('gives a viewer the rights of a viewer', async ({ page }) => {
  await signInAs(page, 'vic', '/agents/claims-intake/runs');
  await expect(page.getByText('default, viewer')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Access keys' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Send' })).toHaveCount(0);
});

test('refuses an account without a role, and lets the person use another one', async ({ page }) => {
  await signInAs(page, 'nora', '/drift');
  await expect(page.getByRole('heading', { name: 'No access yet' })).toBeVisible();
  await expect(page.getByText('nora@example.com')).toBeVisible();
  await expect(page.getByRole('navigation')).toHaveCount(0);
  await expectAccessible(page);
  await page.setViewportSize({ width: 375, height: 800 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
  await expectAccessible(page);
  await page.setViewportSize({ width: 1280, height: 800 });
  // The same page after a reload, not a loop.
  await page.reload();
  await expect(page.getByRole('heading', { name: 'No access yet' })).toBeVisible();
  expect(seen(page).tokenCalls).toHaveLength(1);

  // The provider asks which account, although it already knows one.
  await page.getByRole('button', { name: 'Use another account' }).click();
  await atProvider(page);
  await pick(page, 'vic');
  await expect(page).toHaveURL(/\/drift$/);
  await expect(page.getByText('vic@example.com')).toBeVisible();
});

test('goes back to a sign-in page that starts nothing after no access', async ({ page }) => {
  await signInAs(page, 'nora');
  await page.getByRole('button', { name: 'Back to sign-in' }).click();
  await expect(withProvider(page)).toBeEnabled();
  await page.waitForTimeout(500);
  await expect(page).toHaveURL(/\/sign-in$/);
  expect(await page.evaluate(() => sessionStorage.length)).toBe(0);
});

test('says so when the sign-in was cancelled, and does not try again by itself', async ({ page }) => {
  await page.goto('/sign-in?sso&to=/drift');
  await page.getByRole('link', { name: 'Cancel' }).click();
  await expect(page.getByRole('alert')).toHaveText(
    'You cancelled, or this account is not allowed to sign in with Test ID.',
  );
  await expectAccessible(page);
  await page.setViewportSize({ width: 375, height: 800 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
  expect(new URL(page.url()).search).toBe('');
  await page.waitForTimeout(500);
  await page.getByRole('button', { name: 'Back to sign-in' }).click();
  await withProvider(page).click();
  await pick(page, 'ada');
  await expect(page).toHaveURL(/\/drift$/);
});

test('refuses an answer with a state it did not ask for', async ({ page }) => {
  await page.goto('/sign-in');
  await withProvider(page).click();
  await atProvider(page);
  const callback = new URL('/sign-in/callback', test.info().project.use.baseURL);
  callback.search = new URLSearchParams({ code: 'stolen', state: 'forged' }).toString();
  await page.goto(callback.href);
  await expect(page.getByRole('alert')).toContainText('expired or was already used');
  expect(new URL(page.url()).search).toBe('');
  expect(seen(page).tokenCalls).toEqual([]);
});

test('uses a callback address only once', async ({ page }) => {
  let callback = '';
  page.on('request', (r) => {
    if (r.url().includes('/sign-in/callback?')) callback = r.url();
  });
  await signInAs(page, 'ada');
  await expect(page.getByText('ada@example.com')).toBeVisible();
  await page.goto(callback);
  await expect(page.getByRole('alert')).toContainText('expired or was already used');
  await page.reload();
  await expect(page.getByRole('alert')).toContainText('expired or was already used');
  expect(seen(page).tokenCalls).toEqual(['authorization_code']);
});

test('renews an expiring sign-in in the background while the person works', async ({ page }) => {
  await signInAs(page, 'sam', '/agents/claims-intake/runs');
  await expect(page.getByText('sam@example.com')).toBeVisible();
  const before = await page.evaluate(() => sessionStorage.getItem('agents.sign-in'));
  await page.waitForTimeout(4_500);
  // The first request after that is a stream; the lists that reload after it run side by side.
  await page.getByLabel('Prompt').fill('Extract the claim.');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByRole('region', { name: 'Answer' })).toContainText('C-1042');
  await page.getByRole('link', { name: 'Traces', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Traces' })).toBeVisible();
  expect(seen(page).tokenCalls).toEqual(['authorization_code', 'refresh_token']);
  expect(await page.evaluate(() => sessionStorage.getItem('agents.sign-in'))).not.toBe(before);
});

test('asks to sign in again when renewal fails, and comes back to the same page and unsaved work', async ({ page }) => {
  await signInAs(page, 'rex', '/agents/returns-helper/setup');
  await page.getByLabel('Goal and procedure').fill('Unsaved words that must survive.');
  await expect(page.getByText(/not saved/).first()).toBeVisible();
  await page.waitForTimeout(4_500);
  // Coming back to the tab reloads what it shows, which is when the page finds out.
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange', { bubbles: true })));
  await expect(withProvider(page)).toBeVisible();
  await expect(page).toHaveURL(/\/sign-in$/);
  expect(seen(page).tokenCalls).toEqual(['authorization_code', 'refresh_token']);
  await withProvider(page).click();
  // The provider still knows the person, so there is nothing to choose.
  await expect(page).toHaveURL(/\/agents\/returns-helper\/setup$/);
  await expect(page.getByLabel('Goal and procedure')).toHaveValue('Unsaved words that must survive.');
});

test('signs out of this app only, and does not sign straight back in', async ({ page }) => {
  await signInAs(page, 'ada', '/drift');
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(withProvider(page)).toBeEnabled();
  await page.waitForTimeout(500);
  await expect(page).toHaveURL(/\/sign-in$/);
  expect(await page.evaluate(() => sessionStorage.length)).toBe(0);
  await page.goto('/drift');
  await expect(page).toHaveURL(/\/sign-in$/);
  // The provider was not signed out: one click is enough.
  await withProvider(page).click();
  await expect(page).toHaveURL(/\/drift$/);
});

test('still takes an API key next to the provider', async ({ page }) => {
  await page.goto('/drift');
  await expect(withProvider(page)).toBeVisible();
  await expectAccessible(page);
  await page.setViewportSize({ width: 375, height: 800 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
  await expectAccessible(page);
  await page.getByLabel('API key').fill(KEY);
  await page.getByRole('button', { name: 'Sign in with a key' }).click();
  await expect(page).toHaveURL(/\/drift$/);
  expect(seen(page).tokenCalls).toEqual([]);
});
