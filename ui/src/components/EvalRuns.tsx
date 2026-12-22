import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { api, ok } from '../api/client';
import { q } from '../api/queries';
import type { ConfigRow, ExperimentRow } from '../api/types';
import { useSession } from '../app/session';
import { pct, plural, when } from '../lib/format';
import { Button, Card, Chip, ErrorNotice, Notice, Table } from './ui';

/** A run that passed while a scorer failed is not a clean pass: something it was meant to check was not checked. */
export function PassChip({ passed, scorerErrors }: { passed: boolean; scorerErrors: number }) {
  if (!passed) return <Chip tone="bad">Below the bar</Chip>;
  return scorerErrors ? <Chip tone="warn">Passed, not fully checked</Chip> : <Chip tone="ok">Passed</Chip>;
}

export function RunsTable({ rows, caption, oneSuite }: { rows: ExperimentRow[]; caption: string; oneSuite?: boolean }) {
  return (
    <Table
      caption={caption}
      rows={rows}
      rowKey={(r) => r.id}
      columns={[
        {
          head: 'Started',
          cell: (r) => (
            <Link to={`/evals/${r.id}`} className="strong">
              {when(r.startedAt)}
            </Link>
          ),
        },
        ...(oneSuite ? [] : [{ head: 'Suite', cell: (r: ExperimentRow) => r.name }]),
        { head: 'Agent version', cell: (r) => <span className="mono">{r.agentVersion ?? 'Not recorded'}</span> },
        { head: 'Passed', num: true, cell: (r) => pct(r.passRate) },
        { head: 'Result', cell: (r) => <PassChip passed={r.passed} scorerErrors={r.scorerErrors} /> },
      ]}
    />
  );
}

/** The eval configs in the workspace, each with a button that runs it and follows it to the result. */
export function ConfigsCard({ configs, title, hint }: { configs: ConfigRow[]; title: string; hint?: ReactNode }) {
  const { can } = useSession();
  const [job, setJob] = useState<{ id: string; path: string } | null>(null);
  const start = useMutation({
    mutationFn: (path: string) => ok(api.POST('/api/v1/runs', { body: { config: path } })),
    onSuccess: (r, path) => setJob({ id: r.id, path }),
  });
  return (
    <Card title={title} hint={hint} flush>
      <Table
        caption={title}
        rows={configs}
        rowKey={(c) => c.path}
        columns={[
          {
            head: 'Suite',
            cell: (c) => (
              <>
                <span className="strong">{c.name}</span>
                <span className="mono under">{c.path}</span>
              </>
            ),
          },
          { head: 'Tests', cell: (c) => (c.agent ? `Agent ${c.agent}` : c.targetType) },
          {
            head: 'Scored by',
            cell: (c) => (
              <span className="wrap">
                {c.scorers.map((s) => (s.gate ? `${s.name} (must pass)` : s.name)).join(', ')}
              </span>
            ),
          },
          { head: 'Trials per case', num: true, cell: (c) => c.trials },
          {
            head: 'Actions',
            quiet: true,
            cell: (c) =>
              can('EDITOR') ? (
                <Button
                  small
                  aria-label={`Run ${c.path}`}
                  busy={start.isPending && start.variables === c.path}
                  onClick={() => start.mutate(c.path)}
                >
                  Run
                </Button>
              ) : null,
          },
        ]}
      />
      {start.error || job ? (
        <div className="card-note stack">
          <ErrorNotice error={start.error} title="The eval did not start" />
          {job ? <JobStatus key={job.id} id={job.id} path={job.path} /> : null}
        </div>
      ) : null}
    </Card>
  );
}

function JobStatus({ id, path }: { id: string; path: string }) {
  const client = useQueryClient();
  const job = useQuery(q.evalRun(id));
  const status = job.data?.status;
  useEffect(() => {
    if (status === 'done') void client.invalidateQueries({ queryKey: ['experiments'], exact: true });
  }, [status, client]);
  if (job.error)
    return <ErrorNotice error={job.error} title="Lost track of the run" retry={() => void job.refetch()} />;
  if (status === 'failed' || status === 'interrupted')
    return (
      <Notice tone="bad" title={status === 'failed' ? `${path} failed to run` : `${path} stopped part way`}>
        {job.data?.error ?? 'The server stopped while it ran.'} <ResumeButton id={id} done={job.data?.done ?? 0} />
      </Notice>
    );
  if (status === 'done') {
    const broken = job.data?.scorerErrors ?? 0;
    return (
      <Notice tone={broken ? 'warn' : 'ok'} title={`${path} finished: ${pct(job.data?.passRate)} passed`}>
        {broken ? <p>Scorers failed {plural(broken, 'time')}, so the run was not fully checked.</p> : null}
        <Link to={`/evals/${job.data?.experimentId}`}>Open the result</Link>
      </Notice>
    );
  }
  return (
    <p role="status" className="hint">
      Running {path}
      {job.data ? `: ${job.data.done} of ${job.data.total} cases done` : ''}. You can leave this page; the result
      appears in the list of runs.
    </p>
  );
}

/** Resumes a run that stopped part way. The cases it finished are kept. */
export function ResumeButton({ id, done }: { id: string; done: number }) {
  const { can } = useSession();
  const client = useQueryClient();
  const resume = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/runs/{jobId}/resume', { params: { path: { jobId: id } } })),
    onSettled: () => {
      void client.invalidateQueries({ queryKey: ['evalRun', id] });
      void client.invalidateQueries({ queryKey: ['evalRuns'] });
    },
  });
  if (!can('EDITOR')) return null;
  return (
    <>
      <Button small busy={resume.isPending} onClick={() => resume.mutate()}>
        Resume, keeping {done} finished {done === 1 ? 'case' : 'cases'}
      </Button>
      <ErrorNotice error={resume.error} title="The run did not resume" />
    </>
  );
}

/** Runs started here that stopped part way, so they can be resumed after a restart. */
export function UnfinishedRuns() {
  const runs = useQuery(q.evalRuns);
  const stopped = (runs.data ?? []).filter((r) => r.resumable);
  if (!stopped.length) return null;
  return (
    <Card
      title="Runs that stopped part way"
      hint="Resuming keeps the cases a run finished and runs only the rest."
      flush
    >
      <Table
        caption="Runs that stopped part way"
        rows={stopped}
        rowKey={(r) => r.id}
        columns={[
          { head: 'Suite', cell: (r) => <span className="mono">{r.config}</span> },
          { head: 'Started', cell: (r) => when(r.startedAt) },
          { head: 'Done', num: true, cell: (r) => `${r.done} of ${r.total}` },
          { head: 'Why', cell: (r) => r.error ?? 'The server stopped while it ran' },
          { head: 'Actions', quiet: true, cell: (r) => <ResumeButton id={r.id} done={r.done} /> },
        ]}
      />
    </Card>
  );
}
