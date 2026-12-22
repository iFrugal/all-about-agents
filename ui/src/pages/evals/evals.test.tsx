import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type { CaseResult, Comparison, ExperimentDetail, ExperimentRow, Me, Schedule } from '../../api/types';
import { SessionProvider } from '../../app/session';
import { RunsTable } from '../../components/EvalRuns';
import { ComparePage } from './ComparePage';
import { DriftPage } from './DriftPage';
import { RunPage } from './RunPage';

/** Shows a page as an editor, with the server's answers by API path. Anything not listed is an empty list. */
function show(at: string, path: string, page: ReactNode, answers: Record<string, unknown>) {
  vi.spyOn(api, 'GET').mockImplementation(((url: string) =>
    Promise.resolve({ data: answers[url] ?? [], response: new Response('{}') })) as never);
  const me = { tenant: 'default', role: 'EDITOR', name: 'tester' } as Me;
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[at]}>
        <SessionProvider me={me} signOut={() => {}}>
          <Routes>
            <Route path={path} element={page} />
          </Routes>
        </SessionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

afterEach(() => vi.restoreAllMocks());

const row: ExperimentRow = {
  id: 'exp_1',
  name: 'triage',
  startedAt: '2026-12-22T07:00:00Z',
  passRate: 1,
  passed: true,
  agentVersion: 'triage@1',
  scorerErrors: 0,
};

const run: ExperimentDetail = {
  id: 'exp_1',
  name: 'triage',
  startedAt: '2026-12-22T07:00:00Z',
  finishedAt: '2026-12-22T07:01:00Z',
  trials: 1,
  passThreshold: 1,
  experimentThreshold: 0.8,
  passed: true,
  summary: {
    total: 10,
    passed: 10,
    failed: 0,
    errors: 0,
    passRate: 1,
    passRateCiLow: 0.7,
    passRateCiHigh: 1,
    scorerMeans: { schema: 1 },
    tagPassRates: {},
    meanLatencyMs: 100,
    totalCostUsd: 0,
    costUnknown: true,
    securityEvents: 0,
    flakyCases: [],
    scorerErrors: { summary: { errors: 10, runs: 10, example: 'scorer failed: HTTP 400 temperature' } },
  },
  stamp: {
    platformVersion: 'p',
    datasetHash: 'd',
    configHash: 'c',
    agentVersion: 'triage@1',
    scorerVersions: {},
    judgeModel: null,
    judgePromptVersion: null,
    toolVersions: {},
    observedModels: [],
  },
};

const errored: CaseResult = {
  caseId: 'c1',
  trial: 1,
  tags: [],
  outcome: 'pass',
  weightedScore: 1,
  gateFailed: null,
  scores: { summary: { value: 0, label: 'error', reason: 'scorer failed: HTTP 400 temperature', metadata: {} } },
  trace: { output: 'hello', error: null, toolCalls: [] } as unknown as CaseResult['trace'],
};

describe('an eval run whose scorer failed', () => {
  it('says which scorer failed, how often and why, and is not a clean pass', async () => {
    show('/evals/exp_1', '/evals/:id', <RunPage />, {
      '/api/v1/experiments/{id}': run,
      '/api/v1/experiments/{id}/results': [errored],
    });
    expect(await screen.findByText('The scorer summary failed on 10 of 10 cases')).toBeInTheDocument();
    expect(screen.getAllByText(/HTTP 400 temperature/).length).toBeGreaterThan(0);
    expect(screen.queryByText('Passed', { selector: '.chip' })).toBeNull();
    expect(screen.getByText('Passed, not fully checked')).toBeInTheDocument();
    expect(screen.getByText('Cost: price unknown')).toBeInTheDocument();
    // A scorer that failed gave no score, so none is shown.
    expect(await screen.findByText('Could not score')).toBeInTheDocument();
    expect(screen.queryByText('0%')).toBeNull();
  });

  it('is marked in the list of runs', () => {
    render(
      <MemoryRouter>
        <RunsTable
          caption="Runs"
          rows={[
            { ...row, scorerErrors: 10 },
            { ...row, id: 'exp_2' },
          ]}
        />
      </MemoryRouter>,
    );
    expect(screen.getAllByText('Passed, not fully checked')).toHaveLength(1);
    expect(screen.getAllByText('Passed', { selector: '.chip' })).toHaveLength(1);
  });
});

const rise: Comparison = {
  headline: 'IMPROVED, INTERNAL: pass rate 70.0% -> 100.0% (p=0.0002, n=40 vs 40)',
  verdict: 'IMPROVED',
  alert: false,
  attribution: {
    label: 'INTERNAL',
    internalChanges: ['agent version a@1 -> a@2'],
    judgeChanges: [],
    externalEvidence: [],
  },
  regressed: [],
  improved: [],
  scorerDeltas: {},
  dependencyDrift: [],
  baselineErrors: 0,
  currentErrors: 0,
  errored: [],
};

const compare = (c: Comparison) =>
  show('/compare?baseline=exp_2&current=exp_1', '/compare', <ComparePage />, {
    '/api/v1/experiments': [row, { ...row, id: 'exp_2' }],
    '/api/v1/compare': c,
  });

describe('a comparison', () => {
  it('shows a significant rise as an improvement', async () => {
    compare({
      ...rise,
      improved: [
        {
          caseId: 'c1',
          change: 'IMPROVED',
          baselineRate: 0,
          currentRate: 1,
          baselineReason: 'exact: got another answer',
          currentReason: 'pass',
        },
      ],
    });
    const title = await screen.findByText('This is a real improvement, not noise');
    expect(title.closest('.notice')).toHaveClass('notice-ok');
    expect(screen.getByText(/70.0% -> 100.0%/)).toBeInTheDocument();
    expect(screen.queryByText(/drop/i)).toBeNull();
    expect(screen.getByText('exact: got another answer')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows a significant drop as a drop', async () => {
    compare({ ...rise, verdict: 'DROPPED', alert: true, headline: 'DRIFT down, INTERNAL: pass rate 100.0% -> 70.0%' });
    expect(await screen.findByRole('alert')).toHaveTextContent('This is a real drop, not noise');
  });

  it('lists errored cases apart from the ones that got worse', async () => {
    compare({
      ...rise,
      verdict: 'INCONCLUSIVE',
      headline: 'Could not check: 20 of 40 case runs errored now, and at most 20% may.',
      currentErrors: 20,
      errored: [
        {
          caseId: 'c7',
          change: 'ERRORED',
          baselineRate: 1,
          currentRate: null,
          baselineReason: 'pass',
          currentReason: 'error: every model in the route failed',
        },
      ],
    });
    const title = await screen.findByText('Could not check for a change');
    expect(title.closest('.notice')).toHaveClass('notice-warn');
    expect(screen.getByText(/20 of 40 case runs errored now/)).toBeInTheDocument();
    expect(screen.queryByText(/No significant change/)).toBeNull();
    expect(screen.getByText('No case got worse.')).toBeInTheDocument();
    const errored = screen.getByRole('table', { name: 'Cases that errored' });
    expect(within(errored).getByText('c7')).toBeInTheDocument();
    expect(within(errored).getByText('Error')).toBeInTheDocument();
  });
});

describe('a scheduled check run by hand', () => {
  const schedule: Schedule = {
    name: 'nightly',
    configPath: 'triage.yaml',
    baseline: 'prod',
    cron: '0 0 6 * * *',
    webhookUrl: null,
    enabled: true,
    lastRunAt: null,
  };
  const check = async (outcome: object) => {
    vi.spyOn(api, 'POST').mockResolvedValue({
      data: { experimentId: 'exp_1', alertId: null, attribution: '', flipped: [], ...outcome },
      response: new Response('{}'),
    } as never);
    show('/drift', '/drift', <DriftPage />, { '/api/v1/schedules': [schedule] });
    await userEvent.click(await screen.findByRole('button', { name: 'Run nightly now' }));
  };

  it('does not call a rise a drop', async () => {
    await check(rise);
    const title = await screen.findByText('This is a real improvement, not noise');
    expect(title.closest('.notice')).toHaveClass('notice-ok');
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says when it could not tell', async () => {
    await check({
      verdict: 'INCONCLUSIVE',
      alert: false,
      headline: 'Could not check: 20 of 40 case runs errored now.',
    });
    const title = await screen.findByText('Could not check for a change');
    expect(title.closest('.notice')).toHaveClass('notice-warn');
  });
});
