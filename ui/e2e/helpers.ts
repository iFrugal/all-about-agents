import AxeBuilder from '@axe-core/playwright';
import { expect, type APIRequestContext, type Page } from '@playwright/test';

export const KEY = process.env.E2E_KEY ?? 'e2e-admin-token-for-this-machine-only';

export async function signIn(page: Page, path = '/agents', key = KEY) {
  await page.addInitScript((k) => sessionStorage.setItem('agents.token', k), key);
  await page.goto(path);
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
}

export async function get<T>(request: APIRequestContext, path: string): Promise<T> {
  const res = await request.get(`/api/v1${path}`, { headers: { Authorization: `Bearer ${KEY}` } });
  expect(res.ok()).toBe(true);
  return (await res.json()) as T;
}

/** No automatically detectable WCAG A or AA problems. */
export async function expectAccessible(page: Page) {
  const { violations } = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa'])
    .analyze();
  expect(violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`)).toEqual([]);
}
