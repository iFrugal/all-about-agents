import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type { UsageDay } from '../../api/types';
import { UsagePage } from './UsagePage';

const today: UsageDay = {
  usageDay: new Date().toISOString().slice(0, 10),
  runs: 2,
  caseRuns: 20,
  agentCalls: 5,
  inputTokens: 100,
  outputTokens: 10,
  costUsd: 0,
};

function show(days: UsageDay[], costUsdPerDay = 0) {
  vi.spyOn(api, 'GET').mockResolvedValue({
    data: { days, limits: { caseRunsPerDay: 200, costUsdPerDay } },
    response: new Response('{}'),
  } as never);
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <UsagePage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

it('counts eval runs, case runs and agent calls apart, and holds the last two to the daily limit', async () => {
  show([today]);
  const table = await screen.findByRole('table', { name: 'Usage by day' });
  const cells = within(table)
    .getAllByRole('cell')
    .map((c) => c.textContent);
  expect(cells.slice(0, 3)).toEqual(['20', '2', '5']);
  const used = screen.getByText('Case runs and agent calls today').parentElement as HTMLElement;
  expect(used).toHaveTextContent('25');
  expect(used).toHaveTextContent('Limit 200 a day');
});
