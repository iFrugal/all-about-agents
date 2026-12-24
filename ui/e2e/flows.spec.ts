import { expect, test } from '@playwright/test';
import { expectAccessible, get, KEY, signIn } from './helpers';

test('signs in with a key, returns to the page that was asked for, and signs out', async ({ page }) => {
  // As on a server without an identity provider. signin.spec.ts has the rest.
  await page.route('**/config.json', (r) => r.fulfill({ json: { apiBaseUrl: '' } }));
  await page.goto('/drift');
  await expect(page).toHaveURL(/sign-in/);
  await expectAccessible(page);
  await page.getByLabel('API key').fill('aag_wrong');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByText('That key was not accepted.')).toBeVisible();
  await page.getByLabel('API key').fill(KEY);
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL(/drift/);
  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/sign-in/);
  await page.goto('/agents');
  await expect(page).toHaveURL(/sign-in/);
});

test('sets up an API-mode agent, saves it and calls it', async ({ page }) => {
  await signIn(page);
  await page.getByRole('link', { name: 'New agent' }).click();
  await page.getByLabel('Name').fill('Bad Name');
  await page.getByRole('button', { name: 'Continue to setup' }).click();
  await expect(page.getByText('Start with a letter')).toBeVisible();
  await page.getByLabel('Name').fill('invoice-reader');
  await page.getByRole('button', { name: 'Continue to setup' }).click();

  await page.getByLabel('System instructions').fill('Read the invoice.');
  await page.getByRole('button', { name: 'Start from an example' }).click();
  await page.getByLabel('An example answer').fill('{"claim_id":"C-1","amount":1,"currency":"USD"}');
  await page.getByRole('button', { name: 'Create the schema' }).click();
  await expect(page.getByLabel('Output schema')).toHaveValue(/claim_id/);

  // Nothing can be saved until there is a model, and the page says where to go.
  await expect(page.getByRole('button', { name: 'Save version 1' })).toBeDisabled();
  await page.getByRole('link', { name: '1 thing to fix' }).click();
  await page.getByLabel('Add a model').fill('stub:small');
  await page.getByRole('button', { name: 'Add', exact: true }).click();

  // Edits survive a refresh.
  await page.reload();
  await expect(page.getByText('stub:small')).toBeVisible();
  await page.getByRole('button', { name: 'Save version 1' }).click();
  await expect(page.getByText('Version 1', { exact: true })).toBeVisible();

  await page.getByRole('link', { name: 'Runs', exact: true }).click();
  await page.getByLabel('Prompt').fill('Extract the claim.');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByRole('region', { name: 'Answer' })).toContainText('C-1042');
  await page.getByRole('link', { name: 'Open the trace' }).click();
  await expect(page.getByRole('region', { name: 'Final output' })).toContainText('C-1042');
});

test('shows an answer that does not match the schema instead of hiding it', async ({ page }) => {
  await signIn(page, '/agents/claims-intake/runs');
  await page.getByLabel('Prompt').fill('This one is unreadable.');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByText('The answer does not match your schema')).toBeVisible();
});

test('changes an agent as a new version and can go back to an old one', async ({ page, request }) => {
  await signIn(page, '/agents/returns-helper/setup');
  await page.getByLabel('Steps').fill('4');
  await expect(page.getByText('Version 2, not saved')).toBeVisible();
  await page.getByRole('button', { name: 'Save version 2' }).click();
  await expect(page.getByText('Version 2', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Edit from this' }).click();
  await expect(page.getByLabel('Steps')).toHaveValue('6');
  await page.getByRole('button', { name: 'Discard changes' }).click();
  await expect(page.getByLabel('Steps')).toHaveValue('4');
  const first = await get<{ agent: { maxSteps: number } }>(request, '/agents/returns-helper?version=1');
  expect(first.agent.maxSteps).toBe(6);
});

test('adds tools by hand and from an OpenAPI description', async ({ page }) => {
  await signIn(page, '/agents/new');
  await page.getByLabel('Fully agentic').check();
  await page.getByLabel('Name').fill('order-desk');
  await page.getByRole('button', { name: 'Continue to setup' }).click();
  await page.getByRole('link', { name: 'Tools', exact: true }).first().click();
  await page.getByRole('button', { name: 'Add a tool' }).click();
  await page.getByLabel('URL').fill('https://orders.example.com/orders/{{order_id}}');
  await expect(page.getByLabel('Allowed hosts')).toHaveValue('orders.example.com');
  await page.getByRole('button', { name: 'Import from OpenAPI' }).click();
  await page.getByLabel('Or paste it').fill(
    JSON.stringify({
      openapi: '3.0.0',
      servers: [{ url: 'https://shop.example.com' }],
      paths: { '/orders/{id}': { delete: { operationId: 'cancelOrder', parameters: [{ name: 'id', in: 'path' }] } } },
    }),
  );
  await page.getByLabel('DELETE /orders/{id}').check();
  await page.getByRole('button', { name: 'Add 1 tool' }).click();
  await expect(page.getByRole('row', { name: /cancel_order/ })).toContainText('Needs approval');
  await expect(page.getByText('Each call waits under Approvals until a person decides')).toBeVisible();
});

test('chooses a database tool the platform provides', async ({ page, request }) => {
  const agent = { name: 'order-finder', version: '1', tools: [], route: { fallback: ['stub:small'] } };
  const saved = await request.post('/api/v1/agents', {
    headers: { Authorization: `Bearer ${KEY}` },
    data: { kind: 'agentic', agent, tools: [] },
  });
  expect(saved.ok()).toBe(true);
  await signIn(page, '/agents/order-finder/tools');
  await page.getByLabel('search_orders').check();
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Save version 2' }).click();
  await expect
    .poll(async () => (await get<{ agent: { tools: string[] } }>(request, '/agents/order-finder')).agent.tools)
    .toEqual(['search_orders']);
  await page.reload();
  await expect(page.getByLabel('search_orders')).toBeChecked();
});

test('starts an agentic run and stops it', async ({ page }) => {
  await signIn(page, '/agents/returns-helper/runs');
  await page.getByLabel('Task').fill('take your time with the refund window');
  await page.getByRole('button', { name: 'Start run' }).click();
  await page.getByRole('button', { name: 'Stop this run' }).click();
  await expect(page.getByText('Cancelled').first()).toBeVisible({ timeout: 15_000 });
});

test('watches a run live, approves its refund in place, and sees it finish', async ({ page }) => {
  await signIn(page, '/agents/refund-helper/runs');
  await page.getByLabel('Task').fill('Refund order A-1001 please.');
  await page.getByRole('button', { name: 'Start run' }).click();
  const live = page.locator('section', { has: page.getByRole('heading', { name: 'Live', exact: true }) });
  await expect(live.getByText('Waiting for approval to run issue_refund')).toBeVisible({ timeout: 15_000 });
  await expect(live.getByRole('region', { name: 'Arguments' })).toContainText('A-1001');
  await expect(page.getByRole('link', { name: /Approvals/ })).toContainText(/\d/);
  await live.getByLabel('Note (optional)').fill('Customer confirmed by phone.');
  await live.getByRole('button', { name: 'Approve' }).click();
  // The run goes on: the tool runs (the payment host is not reachable from here), the model answers, the trace shows.
  await expect(page.getByText('Done').first()).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('issue_refund').first()).toBeVisible();
});

test('denies a waiting tool call from the approvals inbox and keeps the history', async ({ page }) => {
  await signIn(page, '/approvals');
  const card = page.locator('section', { hasText: 'refund-helper@1' }).first();
  await expect(card).toContainText('Cannot be undone');
  await expect(card).toContainText('A-1001');
  await card.getByRole('button', { name: 'Deny' }).click();
  await page.getByRole('button', { name: 'History' }).click();
  await expect(page.getByRole('row').filter({ hasText: 'Denied' }).first()).toBeVisible();
});

test('says when passages are left out, and shows them to a call that names the group', async ({ page }) => {
  await signIn(page, '/agents/leave-desk/runs');
  await page.getByLabel('Prompt').fill('What is the leave policy?');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByRole('region', { name: 'Answer' })).toContainText('I found nothing');
  await expect(page.getByText('Some passages were left out')).toBeVisible();
  await expect(page.getByText('27 days')).toHaveCount(0);
  await page.getByLabel('Knowledge access groups').fill('hr');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByRole('region', { name: 'Answer' })).toContainText('I found nothing');
  await expect(page.getByText('Some passages were left out')).toHaveCount(0);
});

test('keeps the calls of evals apart from real use', async ({ page }) => {
  await signIn(page, '/traces?source=agent-leave-desk');
  await page.getByRole('button', { name: 'Evals' }).click();
  await expect(page).toHaveURL(/from=evals/);
  await expect(page.getByRole('table', { name: 'Traces, newest first' })).toContainText('agent-leave-desk');
  await page.getByLabel('Source').selectOption('');
  await expect(page).toHaveURL(/traces\?from=evals$/);
});

test('refuses a check whose webhook could never get an alert', async ({ page }) => {
  await signIn(page, '/drift');
  await page.getByRole('button', { name: 'Schedule a check' }).click();
  await page.getByLabel('Name').fill('webhook-check');
  await page.getByLabel('Suite').selectOption('claims.yaml');
  await page.getByLabel('Compare with baseline').selectOption('retail-canary');
  await page.getByLabel('Webhook for alerts').fill('https://hooks.example.com/alerts');
  await page.getByRole('button', { name: 'Save check' }).click();
  await expect(page.getByRole('alert')).toContainText('AGENTS_ALERT_HOSTS');
  await page.getByLabel('Webhook for alerts').fill('');
  await page.getByRole('button', { name: 'Save check' }).click();
  const row = page.getByRole('row').filter({ hasText: 'webhook-check' });
  await expect(row).toContainText('never');
  await expect(row).toContainText('Next:');
});

test('streams an API-mode answer as the model writes it', async ({ page }) => {
  await signIn(page, '/agents/claims-intake/runs');
  await page.getByLabel('Prompt').fill('Extract the claim.');
  const streamed = page.waitForResponse((r) => r.url().includes('/invoke/stream'));
  await page.getByRole('button', { name: 'Send' }).click();
  expect((await streamed).headers()['content-type']).toContain('text/event-stream');
  await expect(page.getByRole('region', { name: 'Answer' })).toContainText('C-1042');
  await expect(page.getByText('Valid', { exact: true })).toBeVisible();
});

test('searches a knowledge base', async ({ page }) => {
  await signIn(page, '/knowledge');
  await page.getByRole('button', { name: 'hr-policy' }).click();
  await page.getByLabel('Question').fill('paid leave');
  await page.getByRole('button', { name: 'Search' }).click();
  await expect(page.getByText('Some passages were left out')).toBeVisible();
  await page.getByRole('button', { name: 'store-policy' }).click();
  await page.getByLabel('Question').fill('refund window');
  await page.getByRole('button', { name: 'Search' }).click();
  await expect(page.getByRole('list', { name: 'Passages found' })).toContainText('within 30 days');
});

test('runs a suite and opens the result', async ({ page }) => {
  await signIn(page, '/agents/claims-intake/evals');
  await page.getByRole('button', { name: 'Run claims.yaml' }).click();
  await page.getByRole('link', { name: 'Open the result' }).click({ timeout: 30_000 });
  await expect(page.getByRole('heading', { level: 1, name: 'claims-gold' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'claim-2' }).first()).toBeVisible();
});

test('follows a drift alert to its cause', async ({ page }) => {
  await signIn(page, '/drift');
  await expect(page.getByText('From outside')).toBeVisible();
  await page.getByRole('link', { name: 'See what changed' }).first().click();
  await expect(page.getByText('This is a real drop, not noise')).toBeVisible();
  await expect(page.getByText('Nothing changed on your side.')).toBeVisible();
});

test('hides the judge until the reviewer has decided', async ({ page, request }) => {
  const [item] = await get<{ id: string }[]>(request, '/reviews?limit=200').then((r) => r.slice(-1));
  await signIn(page, `/reviews/${item?.id}`);
  await expect(page.getByRole('heading', { name: 'The judge' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Pass', exact: true }).click();
  await expect(page).not.toHaveURL(new RegExp(`${item?.id}$`));
  await page.goto(`/reviews/${item?.id}`);
  await expect(page.getByRole('heading', { name: 'The judge' })).toBeVisible();
});

test('adds a trace to a dataset', async ({ page, request }) => {
  const [t] = await get<{ id: string }[]>(request, '/traces?source=agent-returns-helper');
  await signIn(page, `/traces/${t?.id}`);
  await page.getByRole('button', { name: 'Add to dataset' }).click();
  await expect(page.getByText('Added to datasets/production.jsonl')).toBeVisible();
  await expect(page.getByRole('region', { name: 'The new case' })).toContainText(/"input": ".*refund/i);
});

test('says that a cost is unknown when the model has no price, and that a cost limit then cannot work', async ({
  page,
}) => {
  await signIn(page, '/agents/returns-helper/setup');
  await expect(page.getByText('The cost limit cannot stop every run')).toBeVisible();
  await expect(page.getByText(/The price of stub:large is not known/)).toBeVisible();
  await expectAccessible(page);
  await page.goto('/agents/claims-intake/runs');
  await page.getByLabel('Prompt').fill('Extract the claim.');
  await page.getByRole('button', { name: 'Send' }).click();
  // stub:small answers, and has a made-up price: 210 tokens in at 100 and 24 out at 1000 dollars per million.
  await expect(page.getByText('$0.0450')).toBeVisible();
  await page.goto('/usage');
  await expect(page.getByText(/\(partial\)/).first()).toBeVisible();
  await expect(page.getByText('$0', { exact: true })).toHaveCount(0);
});

test('warns about a scorer that failed on every case of a passing run', async ({ page }) => {
  await signIn(page, '/evals');
  await page.getByRole('combobox').first().selectOption('claims-judged');
  const runs = page.getByRole('table', { name: 'Runs of claims-judged' });
  await expect(runs.getByText('Passed, not fully checked')).toBeVisible();
  await runs.getByRole('link').first().click();
  await expect(page.getByText('The scorer clear failed on 2 of 2 cases')).toBeVisible();
  await expectAccessible(page);
});

test('a viewer key can look but not change, and stops working when revoked', async ({ page, browser }) => {
  await signIn(page, '/keys');
  await page.getByLabel('Name').fill('auditor');
  await page.getByLabel('Role').selectOption('VIEWER');
  await page.getByRole('button', { name: 'Create key' }).click();
  const key = await page.getByRole('region', { name: 'New key' }).innerText();

  const other = await browser.newPage();
  await signIn(other, '/agents/claims-intake/setup', key.trim());
  await expect(other.getByLabel('System instructions')).toBeDisabled();
  await expect(other.getByRole('link', { name: 'Access keys' })).toHaveCount(0);

  await page.getByRole('button', { name: 'Revoke auditor' }).click();
  await page.getByRole('button', { name: 'Revoke for good' }).click();
  await expect(page.getByText(/^Revoked/)).toBeVisible();
  await other.goto('/agents');
  await expect(other).toHaveURL(/sign-in/);
  await other.close();
});

test('works from the keyboard and on a phone', async ({ page }) => {
  await signIn(page, '/agents');
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused();
  await page.setViewportSize({ width: 375, height: 800 });
  await page.getByRole('button', { name: 'Menu' }).click();
  await page.getByRole('link', { name: 'Usage' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Usage' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Usage' })).toBeHidden();
});

test('the gate blocks a failing version, then an admin forces it live and the history shows both', async ({ page }) => {
  await signIn(page, '/agents/claims-intake/releases');
  await expect(page.getByText('Nothing is published yet')).toBeVisible();
  // The stub always answers C-1042, so claim-2 fails its exact gate.
  await page.getByLabel('Eval suite').selectOption('claims-gold');
  await page.getByRole('button', { name: 'Run the gate and publish 1' }).click();
  await expect(page.getByText('Version 1 was not published')).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText(/pass rate|gate/i).first()).toBeVisible();

  await expect(page.getByRole('button', { name: 'Force 1 live' })).toBeDisabled();
  await page.getByLabel('Reason').fill('Known claim-2 data issue, fixing in the dataset');
  await page.getByRole('button', { name: 'Force 1 live' }).click();
  // The header of the page shows it too, once it has loaded again.
  await expect(page.locator('dl').getByText('Version 1', { exact: true })).toBeVisible();
  const history = page.getByRole('table', { name: 'Release history' });
  await expect(history).toContainText('Forced, gate skipped');
  await expect(history).toContainText('Known claim-2 data issue');
});

test('a tool changed on an MCP server waits for approval before agents can use it again', async ({ page, request }) => {
  await signIn(page, '/mcp-servers');
  const tools = page.getByRole('table', { name: 'Tools of crm' });
  await expect(tools).toContainText('Blocked');
  await expect(tools).toContainText('tries to instruct the model');
  await expect(page.getByRole('button', { name: 'Approve crm_poison' })).toHaveCount(0);

  const port = Number(process.env.E2E_PORT ?? 18787) + 2;
  expect((await request.post(`http://127.0.0.1:${port}/mcp-change`)).status()).toBe(204);
  await page.getByRole('button', { name: 'Check for changes' }).click();
  await expect(page.getByText('The server has changed')).toBeVisible();
  await expect(tools).toContainText('Waiting for approval');
  await page.getByRole('button', { name: 'Approve crm_find_customer' }).click();
  await expect(tools).toContainText('card number');
  await expect(page.getByRole('button', { name: 'Approve crm_find_customer' })).toHaveCount(0);
});

test('a secret is saved, listed by its reference and never shown again', async ({ page }) => {
  await signIn(page, '/secrets');
  await page.getByLabel('Name').fill('crm-token');
  await page.getByLabel('Value').fill('tok-e2e-41c9d2');
  await page.getByRole('button', { name: 'Save secret' }).click();
  const table = page.getByRole('table', { name: 'Secrets' });
  await expect(table).toContainText('secret://crm-token');
  await expect(table).toContainText('Ready');
  await expect(page.getByText('tok-e2e-41c9d2')).toHaveCount(0);
  await expect(page.getByLabel('Value')).toHaveValue('');
  await page.getByRole('button', { name: 'Delete crm-token' }).click();
  await page.getByRole('button', { name: 'Delete crm-token for good' }).click();
  await expect(page.getByText('No secrets yet')).toBeVisible();
});

test('live scoring scores real calls after they are answered', async ({ page, request }) => {
  await signIn(page, '/agents/claims-intake/monitor');
  await page.getByLabel('Share of calls to score (%)').fill('100');
  await page.getByRole('button', { name: 'Save live scoring' }).click();
  await expect(page.getByRole('heading', { name: 'Settings' })).toBeVisible();
  const res = await request.post('/api/v1/agents/claims-intake/invoke', {
    headers: { Authorization: `Bearer ${KEY}` },
    data: { prompt: 'Extract the claim.', data: { note: 'C-2001' } },
  });
  expect(res.ok()).toBe(true);
  const table = page.getByRole('table', { name: 'Recent live scores' });
  await expect(async () => {
    await page.reload();
    await expect(table).toContainText('pass', { timeout: 1000 });
  }).toPass({ timeout: 15_000 });
  await expect(page.getByText('Calls scored')).toBeVisible();
  await expect(page.getByText('Could not score').first()).toBeVisible();
});

test('a person overrides a case with a reason and the scored result stays', async ({ page, request }) => {
  const runs = await get<{ id: string }[]>(request, '/experiments?name=retail-canary');
  await signIn(page, `/evals/${runs.at(-1)?.id}`);
  await page.getByLabel('Comment').fill('The reference answer is out of date.');
  await page.getByLabel('Outcome').selectOption('pass');
  await page.getByRole('button', { name: 'Save the override' }).click();
  await expect(page.getByText('Marked passed')).toBeVisible();
  await expect(page.getByText('The reference answer is out of date.')).toBeVisible();
  await expect(page.getByText('With overrides')).toBeVisible();
  await expect(page.getByLabel('Comment')).toHaveValue('');
});

test('schedules a judge drift check and runs it now', async ({ page }) => {
  await signIn(page, '/judges');
  await page.getByLabel('Check name').fill('e2e-judge-check');
  await page.getByRole('button', { name: 'Save the check' }).click();
  const table = page.getByRole('table', { name: 'Scheduled judge checks' });
  await expect(table).toContainText('e2e-judge-check');
  await expect(table).toContainText('Not run yet');
  await page.getByRole('button', { name: 'Run e2e-judge-check now' }).click();
  await expect(page.getByText(/No drift|Nothing to check yet|The judge has drifted/)).toBeVisible();
  await expect(table).not.toContainText('Not run yet');
});

test('a run that stopped part way is resumed from the list of eval runs', async ({ page }) => {
  await signIn(page, '/evals');
  const card = page.locator('section', { hasText: 'Runs that stopped part way' });
  const row = card.getByRole('row', { name: /claims-phone\.yaml/ });
  await expect(row).toContainText('0 of 2');
  await expect(row).toContainText('phone-line');
  await row.getByRole('button', { name: 'Resume claims-phone.yaml' }).click();
  // The plugin is still missing, so it stops again and says why where it was resumed.
  const result = card.getByRole('alert');
  await expect(result).toContainText('claims-phone.yaml failed to run');
  await expect(result).toContainText('0 of 2 cases were done');
  await expect(result.getByRole('button', { name: 'Resume claims-phone.yaml' })).toBeVisible();
  await expect(row).toHaveCount(0);
});

test('groups the failed cases of a run by kind', async ({ page, request }) => {
  const runs = await get<{ id: string; passRate: number }[]>(request, '/experiments?name=retail-canary');
  const failing = runs.find((r) => r.passRate < 1);
  expect(failing).toBeDefined();
  await signIn(page, `/evals/${failing?.id}`);
  const kinds = page.getByRole('table', { name: 'Kinds of failure' });
  await expect(kinds).toBeVisible();
  await expect(kinds.getByRole('row')).not.toHaveCount(1);
});

test('suggests dataset cases and adds one only when a person approves it', async ({ page }) => {
  await signIn(page, '/suggested-cases');
  await page.getByLabel('Dataset').selectOption('datasets/claims.jsonl');
  await page.getByLabel('How many').fill('2');
  await page.getByLabel('Generator provider').fill('offline');
  await page.getByLabel('Generator model').fill('heuristic');
  await page.getByRole('button', { name: 'Suggest cases' }).click();
  await expect(page.getByText('2 suggested')).toBeVisible();
  const first = page.getByRole('region', { name: /Suggested case .*variant-1/ });
  await first.getByRole('button', { name: 'Approve and add' }).click();
  const second = page.getByRole('region', { name: /Suggested case .*variant-2/ });
  await second.getByLabel('Why reject (optional)').fill('Too close to the original.');
  await second.getByRole('button', { name: 'Reject' }).click();
  const decided = page.getByRole('table', { name: 'Decided suggestions' });
  await expect(decided.getByText('Approved')).toBeVisible();
  await expect(decided.getByText('Too close to the original.')).toBeVisible();
});

test('lets an agentic agent call another agent', async ({ page, request }) => {
  const agent = { name: 'team-lead', version: '1', tools: [], route: { fallback: ['stub:small'] } };
  const saved = await request.post('/api/v1/agents', {
    headers: { Authorization: `Bearer ${KEY}` },
    data: { kind: 'agentic', agent, tools: [] },
  });
  expect(saved.ok()).toBe(true);
  await signIn(page, '/agents/team-lead/tools');
  const table = page.getByRole('table', { name: 'Agents this agent can call' });
  await table.getByLabel('returns-helper').check();
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Save version 2' }).click();
  await expect
    .poll(async () => (await get<{ agent: { tools: string[] } }>(request, '/agents/team-lead')).agent.tools)
    .toEqual(['subagent_returns-helper']);
});

test('creates and edits an eval suite in the browser', async ({ page }) => {
  await signIn(page, '/evals');
  await page.getByRole('link', { name: 'New suite' }).click();
  await page.getByLabel('File').fill('greeting-suite.yaml');
  await page
    .getByLabel('Suite')
    .fill(
      'name: greeting-suite\ndataset: datasets/claims.jsonl\ntarget: {type: agent, options: {agent: claims-intake}}\nscorers:\n  - {name: has-text, type: contains}\n',
    );
  await page.getByRole('button', { name: 'Create the suite' }).click();
  await expect(page).toHaveURL(/suites\/edit\?path=greeting-suite.yaml/);
  await expectAccessible(page);
  const editor = page.getByLabel('Suite');
  await editor.fill((await editor.inputValue()).replace('name: greeting-suite', 'name: greeting-suite-v2'));
  await page.getByRole('button', { name: 'Save the suite' }).click();
  await expect(page.getByText('Runs started from now on use this version.')).toBeVisible();
  await editor.fill((await editor.inputValue()).replace('type: contains', 'type: command'));
  await page.getByRole('button', { name: 'Save the suite' }).click();
  await expect(page.getByText(/cannot use the command scorer/)).toBeVisible();
  await page.goto('/evals');
  await expect(page.getByRole('link', { name: 'Open greeting-suite.yaml' })).toBeVisible();
});

test('gives review items to several reviewers and shows their agreement', async ({ page }) => {
  await signIn(page, '/reviews');
  await page.getByLabel('Reviewers', { exact: true }).fill('reviewer-a, reviewer-b');
  await page.getByLabel('Reviewers per item').fill('2');
  await page.getByRole('button', { name: 'Give out items' }).click();
  await expect(page.getByText(/\d+ assignments/)).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Agreement between reviewers' })).toBeVisible();
  await page.getByRole('button', { name: 'Given to me' }).click();
  await expect(page.getByText('Nothing given to you')).toBeVisible();
  await expectAccessible(page);
});
