import { expect, test } from '@playwright/test';
import { expectAccessible, get, signIn } from './helpers';

interface Row {
  id: string;
  name: string;
  source: string;
}

/** Every screen, with real data: it loads, fits a phone, logs nothing bad and has no detectable accessibility problem. */
const PAGES: [string, (find: (path: string) => Promise<Row[]>) => Promise<string> | string][] = [
  ['agents', () => '/agents'],
  ['new agent', () => '/agents/new'],
  ['API-mode setup', () => '/agents/claims-intake/setup'],
  ['agentic setup', () => '/agents/returns-helper/setup'],
  ['tools', () => '/agents/returns-helper/tools'],
  ['tools in API mode', () => '/agents/claims-intake/tools'],
  ['agent knowledge', () => '/agents/returns-helper/knowledge'],
  ['routing', () => '/agents/claims-intake/routing'],
  ['agent evals', () => '/agents/claims-intake/evals'],
  ['API-mode runs with a knowledge base', () => '/agents/leave-desk/runs'],
  ['eval run with events', async (find) => `/evals/${(await find('/experiments?name=leave-questions'))[0]?.id}`],
  ['releases', () => '/agents/claims-intake/releases'],
  ['API-mode runs', () => '/agents/claims-intake/runs'],
  ['live scoring', () => '/agents/claims-intake/monitor'],
  ['agentic runs', () => '/agents/returns-helper/runs'],
  ['knowledge', () => '/knowledge'],
  ['providers', () => '/providers'],
  ['eval runs', () => '/evals'],
  ['eval run', async (find) => `/evals/${(await find('/experiments?name=retail-canary'))[0]?.id}`],
  [
    'compare',
    async (find) => {
      const runs = await find('/experiments?name=retail-canary');
      return `/compare?baseline=${runs.at(-1)?.id}&current=${runs[0]?.id}`;
    },
  ],
  ['drift', () => '/drift'],
  ['reviews', () => '/reviews'],
  ['review item', async (find) => `/reviews/${(await find('/reviews'))[0]?.id}`],
  ['judges', () => '/judges'],
  ['suggested cases', () => '/suggested-cases'],
  ['suite editor', () => '/suites/edit?path=claims.yaml'],
  ['approvals', () => '/approvals'],
  ['refund runs, waiting for approval', () => '/agents/refund-helper/runs'],
  ['traces', () => '/traces'],
  ['trace', async (find) => `/traces/${(await find('/traces?source=agent-returns-helper'))[0]?.id}`],
  ['usage', () => '/usage'],
  ['MCP servers', () => '/mcp-servers'],
  ['secrets', () => '/secrets'],
  ['keys', () => '/keys'],
  ['audit', () => '/audit'],
  ['not found', () => '/no/such/page'],
];

for (const [name, path] of PAGES) {
  test(`${name} page`, async ({ page, request }) => {
    const problems: string[] = [];
    page.on('console', (m) => {
      if (m.type() === 'error' || m.type() === 'warning') problems.push(m.text());
    });
    page.on('pageerror', (e) => problems.push(e.message));
    await signIn(page, await path((p) => get<Row[]>(request, p)));
    await page.waitForLoadState('networkidle');
    await expect(page.getByRole('alert')).toHaveCount(name === 'compare' ? 1 : 0);
    await expectAccessible(page);

    await page.setViewportSize({ width: 375, height: 800 });
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
    await expectAccessible(page);
    expect(problems).toEqual([]);
  });
}
