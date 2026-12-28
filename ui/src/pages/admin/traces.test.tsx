import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type { TraceRow } from '../../api/types';
import { TracesPage } from './TracesPages';

afterEach(() => vi.restoreAllMocks());

const row = (id: string, inEval: boolean): TraceRow => ({
  id,
  caseId: 'c',
  externalId: id,
  inEval,
  receivedAt: '2026-12-22T07:00:00Z',
  source: 'agent-triage',
});

it('shows real use first, and the calls of evals on request', async () => {
  const rows = [row('from-use', false), row('from-eval', true)];
  vi.spyOn(api, 'GET').mockImplementation(((_: string, o: { params: { query: { inEval?: boolean } } }) => {
    const { inEval } = o.params.query;
    return Promise.resolve({
      data: rows.filter((r) => inEval === undefined || r.inEval === inEval),
      response: new Response('{}'),
    });
  }) as never);
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <TracesPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  expect(await screen.findByText('from-use')).toBeInTheDocument();
  expect(screen.queryByText('from-eval')).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: 'Evals' }));
  expect(await screen.findByText('from-eval')).toBeInTheDocument();
  expect(screen.queryByText('from-use')).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: 'Both' }));
  expect(await screen.findByRole('cell', { name: 'Real use' })).toBeInTheDocument();
  expect(screen.getByRole('cell', { name: 'Eval' })).toBeInTheDocument();
});
