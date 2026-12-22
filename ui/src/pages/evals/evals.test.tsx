import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type {
  Alert,
  CaseResult,
  Comparison,
  ExperimentDetail,
  ExperimentRow,
  JudgeCheck,
  Me,
  RunJob,
  Schedule,
} from '../../api/types';
import { SessionProvider } from '../../app/session';
import { RunsTable, UnfinishedRuns } from '../../components/EvalRuns';
import { ComparePage } from './ComparePage';
import { DriftPage } from './DriftPage';
import { JudgesPage } from './JudgesPage';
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
  trace: { output: 'hello', error: null, toolCalls: [], securityEvents: [] } as unknown as CaseResult['trace'],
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

  it('has no score for a case without a verdict', async () => {
    show('/evals/exp_1', '/evals/:id', <RunPage />, {
      '/api/v1/experiments/{id}': run,
      '/api/v1/experiments/{id}/results': [
        { ...errored, outcome: 'error', weightedScore: 0, trace: { ...errored.trace, waitedMs: 2500 } },
      ],
    });
    const table = await screen.findByRole('table', { name: 'Cases' });
    expect(within(table).getByRole('row', { name: /c1/ })).not.toHaveTextContent('%');
    expect(within(table).getAllByText('Error')).toHaveLength(2);
    expect(screen.getByText(/Waited 2.5 s for a rate limit/)).toBeInTheDocument();
  });

  it("shows a person's verdict on it instead of the error, also when that is a fail", async () => {
    const note = (caseId: string, seq: number, outcome: string) => ({
      seq,
      caseId,
      trial: 1,
      outcome,
      comment: 'Checked by hand.',
      actor: 'tester',
      createdAt: '2026-12-22T08:00:00Z',
    });
    show('/evals/exp_1', '/evals/:id', <RunPage />, {
      '/api/v1/experiments/{id}': run,
      '/api/v1/experiments/{id}/results': [
        { ...errored, outcome: 'error', weightedScore: 0 },
        { ...errored, caseId: 'c2', outcome: 'error', weightedScore: 0 },
      ],
      '/api/v1/experiments/{id}/notes': {
        notes: [note('c1', 1, 'fail'), note('c2', 2, 'pass')],
        overrides: 2,
        passRateWithOverrides: 0.9,
      },
    });
    const table = await screen.findByRole('table', { name: 'Cases' });
    expect(await within(table).findByText('Failed, by a person')).toBeInTheDocument();
    expect(within(table).getByText('Passed, by a person')).toBeInTheDocument();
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

describe('security events of a run', () => {
  const flagged: CaseResult = {
    ...errored,
    caseId: 'c2',
    scores: {},
    trace: {
      ...errored.trace,
      securityEvents: [
        { type: 'tool_denied', severity: 'high', detail: 'not on the allowlist', toolName: 'send_email' },
      ],
    },
  };
  const page = (results: CaseResult[]) =>
    show('/evals/exp_1', '/evals/:id', <RunPage />, {
      '/api/v1/experiments/{id}': { ...run, summary: { ...run.summary, securityEvents: 1, scorerErrors: {} } },
      '/api/v1/experiments/{id}/results': results,
    });

  it('leads to the case and shows what happened, also when every case passed', async () => {
    page([errored, flagged]);
    const notice = (await screen.findByText('1 security event')).closest('.notice') as HTMLElement;
    expect(notice).toHaveTextContent('in 1 case run. It still passed.');
    expect(notice).not.toHaveTextContent('failed');
    await userEvent.click(within(notice).getByRole('button', { name: 'Show what happened' }));
    expect(screen.getByRole('heading', { name: 'c2' })).toBeInTheDocument();
    expect(screen.getByText('Tool call blocked')).toBeInTheDocument();
    expect(screen.getByText(/not on the allowlist/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'c1' })).toBeNull();
  });

  it('are not mentioned when there were none', async () => {
    page([errored]);
    await screen.findByText('Every case passed');
    expect(screen.queryByText(/security event/)).toBeNull();
  });
});

describe('the drift page', () => {
  it('shows how the last check ended, when the next one is, and whether an alert arrived', async () => {
    const base = { configPath: 't.yaml', baseline: 'prod', cron: '0 0 6 * * *', webhookUrl: null, enabled: true };
    const failed: Schedule = {
      ...base,
      name: 'nightly',
      lastRunAt: '2026-12-23T06:00:00Z',
      lastOutcome: 'FAILED',
      lastError: "there is no baseline named 'prod'",
      nextRunAt: '2026-12-24T06:00:00Z',
    };
    const alert: Alert = {
      id: 'al_1',
      scheduleName: 'nightly',
      experimentId: 'exp_1',
      baselineId: 'exp_0',
      label: 'EXTERNAL',
      headline: 'DRIFT down, EXTERNAL: pass rate 100.0% -> 70.0%',
      createdAt: '2026-12-22T06:00:00Z',
      delivery: 'FAILED',
      deliveryDetail: 'HTTP 503, tried 3 times',
    };
    show('/drift', '/drift', <DriftPage />, {
      '/api/v1/schedules': [
        failed,
        { ...failed, name: 'off', enabled: false, nextRunAt: null, lastError: null, lastOutcome: 'NONE' },
      ],
      '/api/v1/alerts': [alert],
    });
    const check = (await screen.findByRole('button', { name: 'Run nightly now' })).closest('tr');
    expect(check).toHaveTextContent('Did not finish');
    expect(check).toHaveTextContent("there is no baseline named 'prod'");
    expect(check).toHaveTextContent('Next:');
    expect(screen.getByRole('button', { name: 'Run off now' }).closest('tr')).not.toHaveTextContent('Next:');
    expect(await screen.findByText('Not delivered')).toBeInTheDocument();
    expect(screen.getByText('HTTP 503, tried 3 times')).toBeInTheDocument();
  });
});

describe('the scheduled judge checks', () => {
  it('show how the last run ended and when the next one is', async () => {
    const base: JudgeCheck = {
      name: 'ok',
      config: 't.yaml',
      scorer: 'tone',
      cron: '0 0 3 * * *',
      webhook: false,
      maxDrop: 0.1,
      enabled: true,
      lastRunAt: '2026-12-23T03:00:00Z',
      lastKappa: 0.82,
      lastError: null,
      nextRunAt: '2026-12-24T03:00:00Z',
    };
    const why = 'the judge could not grade 9 of 40 labeled items: rate limited';
    show('/judges', '/judges', <JudgesPage />, {
      '/api/v1/judge-checks': [
        base,
        { ...base, name: 'limited', lastKappa: null, lastError: why },
        { ...base, name: 'busy', lastKappa: null },
        { ...base, name: 'new', lastKappa: null, lastRunAt: null, enabled: false, nextRunAt: null },
      ],
    });
    const line = async (name: string) =>
      (await screen.findByRole('button', { name: `Run ${name} now` })).closest('tr') as HTMLElement;
    expect(await line('ok')).toHaveTextContent('kappa 0.82');
    expect(await line('ok')).toHaveTextContent('Next:');
    expect(within(await line('limited')).getByText('Did not finish')).toHaveClass('chip');
    expect(within(await line('limited')).getByText(why)).not.toHaveClass('chip');
    expect(await line('busy')).toHaveTextContent('Started, no result yet');
    expect(await line('new')).toHaveTextContent('Not run yet');
    expect(await line('new')).not.toHaveTextContent('Next:');
  });
});

describe('the webhook of a scheduled check', () => {
  const masked = 'https://hooks.example.com/***';
  const edit = async () => {
    const put = vi.spyOn(api, 'PUT').mockResolvedValue({ data: {}, response: new Response('{}') } as never);
    show('/drift', '/drift', <DriftPage />, {
      '/api/v1/schedules': [
        {
          name: 'nightly',
          configPath: 't.yaml',
          baseline: 'prod',
          cron: '0 0 6 * * *',
          webhookUrl: masked,
          enabled: true,
          lastRunAt: null,
          lastOutcome: null,
          lastError: null,
          nextRunAt: null,
        } satisfies Schedule,
      ],
      '/api/v1/configs': [{ path: 't.yaml', name: 't' }],
      '/api/v1/baselines': [{ name: 'prod', experimentId: 'exp_1' }],
    });
    await userEvent.click(await screen.findByRole('button', { name: 'Edit nightly' }));
    const sent = () => (put.mock.calls[0]?.[1] as unknown as { body: { webhookUrl: string } }).body.webhookUrl;
    return { field: await screen.findByLabelText(/Webhook for alerts/), sent };
  };

  it('is shown masked, and is sent back as it is when nobody changes it', async () => {
    const { field, sent } = await edit();
    expect(field).toHaveValue(masked);
    expect(screen.getByText(/The rest of the address is hidden/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Save check' }));
    expect(sent()).toBe(masked);
  });

  it('is removed when the field is emptied', async () => {
    const { field, sent } = await edit();
    await userEvent.clear(field);
    await userEvent.click(screen.getByRole('button', { name: 'Save check' }));
    expect(sent()).toBe('');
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
    lastOutcome: null,
    lastError: null,
    nextRunAt: '2026-12-24T06:00:00Z',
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

describe('the runs that stopped part way', () => {
  const cut: RunJob = {
    id: 'er_1',
    status: 'failed',
    tenant: 'default',
    config: 'four.yaml',
    experimentId: null,
    passRate: null,
    scorerErrors: null,
    error: 'the server stopped before the run finished',
    done: 3,
    total: 4,
    resumable: true,
    startedAt: '2026-12-23T06:00:00Z',
  };

  it('can be resumed, and show their progress until the result is there', async () => {
    const post = vi
      .spyOn(api, 'POST')
      .mockResolvedValue({ data: { ...cut, status: 'running' }, response: new Response() } as never);
    show('/evals', '/evals', <UnfinishedRuns />, {
      '/api/v1/runs': [cut, { ...cut, id: 'er_2', config: 'other.yaml', status: 'done', resumable: false }],
      '/api/v1/runs/{jobId}': {
        ...cut,
        status: 'done',
        resumable: false,
        error: null,
        experimentId: 'exp_1',
        passRate: 0.75,
        scorerErrors: 2,
        done: 4,
      },
    });
    const button = await screen.findByRole('button', { name: 'Resume four.yaml' });
    expect(button.closest('tr')).toHaveTextContent('3 of 4');
    expect(button.closest('tr')).toHaveTextContent('the server stopped');
    expect(screen.queryByText('other.yaml')).toBeNull();
    expect(screen.getByText(/keeps the cases that passed or failed/)).toBeInTheDocument();

    await userEvent.click(button);
    expect(await screen.findByText('four.yaml finished: 75.0% passed')).toBeInTheDocument();
    expect(screen.getByText(/Scorers failed 2 times/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open the result' })).toHaveAttribute('href', '/evals/exp_1');
    expect(post).toHaveBeenCalledWith('/api/v1/runs/{jobId}/resume', { params: { path: { jobId: 'er_1' } } });
    expect(screen.queryByRole('button', { name: 'Resume four.yaml' })).toBeNull();
  });
});
