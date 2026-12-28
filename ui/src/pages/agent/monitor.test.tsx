import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type { Me, MonitorReport } from '../../api/types';
import { SessionProvider } from '../../app/session';
import { MonitorPage } from './MonitorPage';
import { AgentLayout } from './workspace';

afterEach(() => vi.restoreAllMocks());

const report: MonitorReport = {
  monitor: {
    agent: 'triage',
    rate: 1,
    scorers: [{ name: 'fit', type: 'llm_judge', config: { rubric: 'Is it right?' }, gate: null, weight: null }],
    judge: { provider: 'p', model: 'm', temperature: null, maxTokens: null },
    passThreshold: 0.7,
    enabled: true,
    updatedBy: 'tester',
    updatedAt: '2026-12-23T07:00:00Z',
  },
  summary: {
    scored: 1,
    errors: 2,
    passRate: 1,
    meanScore: 0.9,
    meanByScorer: { fit: 0.9 },
    errorsByScorer: { fit: 1, tone: 2 },
    skippedWhenBusy: 0,
  },
  recent: [
    {
      seq: 2,
      version: '1',
      traceId: 'tr_2',
      outcome: 'error',
      score: null,
      gateFailed: null,
      scores: {},
      error: 'rate limited by p:m',
      createdAt: '2026-12-23T07:02:00Z',
    },
    {
      seq: 1,
      version: '1',
      traceId: 'tr_1',
      outcome: 'pass',
      score: 0.9,
      gateFailed: null,
      scores: {},
      error: null,
      createdAt: '2026-12-23T07:01:00Z',
    },
  ],
};

it('shows calls that could not be scored as errors with the reason, not as 0%', async () => {
  const agent = {
    seq: 1,
    kind: 'api',
    name: 'triage',
    version: '1',
    createdAt: '2026-12-23T07:00:00Z',
    api: { name: 'triage', version: '1', route: { rules: [], fallback: ['p:m'] } },
  };
  const answers: Record<string, unknown> = {
    '/api/v1/agents/{name}': agent,
    '/api/v1/agents/{name}/monitor': report,
  };
  vi.spyOn(api, 'GET').mockImplementation(((url: string) =>
    Promise.resolve({ data: answers[url] ?? [], response: new Response('{}') })) as never);
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/agents/triage/monitor']}>
        <SessionProvider me={{ tenant: 'default', role: 'EDITOR', name: 'tester' } as Me} signOut={() => {}}>
          <Routes>
            <Route path="/agents/:name" element={<AgentLayout />}>
              <Route path="monitor" element={<MonitorPage />} />
            </Route>
          </Routes>
        </SessionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  const table = await screen.findByRole('table', { name: 'Recent live scores' });
  const failed = within(table).getByRole('row', { name: /tr_2/ });
  expect(failed).toHaveTextContent('Error');
  expect(failed).toHaveTextContent('rate limited by p:m');
  expect(failed).not.toHaveTextContent('%');
  expect(within(table).getByRole('row', { name: /tr_1/ })).toHaveTextContent('90.0%');
  expect(screen.getByText('Could not score').nextSibling).toHaveTextContent('2');
  expect(screen.getByText('fit').nextSibling).toHaveTextContent('90.0% (failed to run on 1 call)');
  expect(screen.getByText('tone').nextSibling).toHaveTextContent('n/a (failed to run on 2 calls)');
});
