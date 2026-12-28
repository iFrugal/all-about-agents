import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { CaseResult, ExperimentDetail, NoteView } from '../../api/types';
import { useSession } from '../../app/session';
import { PassChip } from '../../components/EvalRuns';
import { Page } from '../../components/Page';
import { SecurityEvents, ToolCalls } from '../../components/TraceView';
import {
  Button,
  ButtonLink,
  Card,
  Chip,
  Code,
  ErrorNotice,
  Facts,
  Loaded,
  Notice,
  Segmented,
  Select,
  Stats,
  Table,
  TextArea,
  TextField,
} from '../../components/ui';
import { count, duration, lower, cost, pct, plural, text, when } from '../../lib/format';

export function RunPage() {
  const { id = '' } = useParams();
  const run = useQuery(q.experiment(id));
  const crumbs = [{ label: 'Eval runs', to: '/evals' }, { label: run.data?.name ?? id }];
  return (
    <Page
      title={run.data?.name ?? 'Eval run'}
      lede={
        run.data
          ? `Ran ${when(run.data.startedAt)} against ${run.data.stamp.agentVersion ?? 'an unnamed version'}.`
          : null
      }
      crumbs={crumbs}
      status={
        run.data ? (
          <PassChip passed={run.data.passed} scorerErrors={Object.keys(run.data.summary.scorerErrors).length} />
        ) : null
      }
      actions={run.data ? <Actions run={run.data} /> : null}
    >
      <Loaded query={run} what="this eval run">
        {(r) => <Detail key={r.id} run={r} />}
      </Loaded>
    </Page>
  );
}

function Actions({ run }: { run: ExperimentDetail }) {
  const baselines = useQuery(q.baselines);
  const base = baselines.data?.find((b) => b.experimentId !== run.id);
  const report = useMutation({
    // The report needs the caller's key, so it is fetched here and saved, not opened as a plain link.
    mutationFn: async () => {
      const html = await ok(
        api.GET('/api/v1/experiments/{id}/report', { params: { path: { id: run.id } }, parseAs: 'text' }),
      );
      const url = URL.createObjectURL(new Blob([html], { type: 'text/html' }));
      const a = document.createElement('a');
      a.href = url;
      a.download = `${run.name}-${run.id}.html`;
      a.click();
      URL.revokeObjectURL(url);
    },
  });
  return (
    <>
      <Button busy={report.isPending} onClick={() => report.mutate()}>
        {report.isError ? 'Try the download again' : 'Download report'}
      </Button>
      <ButtonLink to={`/compare?current=${run.id}${base ? `&baseline=${base.experimentId}` : ''}`}>Compare</ButtonLink>
    </>
  );
}

function Detail({ run }: { run: ExperimentDetail }) {
  const { can } = useSession();
  const notes = useQuery(q.notes(run.id));
  const s = run.summary;
  const tags = Object.entries(s.tagPassRates).sort((a, b) => a[1] - b[1]);
  return (
    <>
      <Stats
        items={[
          {
            label: 'Passed',
            value: pct(s.passRate),
            note: `Needs ${pct(run.experimentThreshold, 0)}. Likely between ${pct(s.passRateCiLow)} and ${pct(s.passRateCiHigh)}.`,
          },
          ...(notes.data?.passRateWithOverrides != null
            ? [
                {
                  label: 'With overrides',
                  value: pct(notes.data.passRateWithOverrides),
                  note: `${plural(notes.data.overrides, 'case')} changed by people. The gate used the scored result.`,
                },
              ]
            : []),
          {
            label: 'Case runs',
            value: count(s.total),
            note: `${count(s.failed)} failed, ${plural(s.errors, 'error')}`,
          },
          {
            label: 'Unsteady cases',
            value: s.flakyCases.length,
            note: run.trials > 1 ? `Passed some of ${run.trials} trials` : 'Needs more than one trial',
          },
          {
            label: 'Mean time',
            value: duration(s.meanLatencyMs),
            note: `Cost: ${lower(cost(s.totalCostUsd, s.costUnknown))}`,
          },
        ]}
      />
      {Object.entries(s.scorerErrors).map(([name, e]) => (
        <Notice
          key={name}
          tone="warn"
          title={`The scorer ${name} failed on ${count(e.errors)} of ${plural(e.runs, run.trials > 1 ? 'case run' : 'case')}`}
        >
          <p>It gave no score there, so this run does not say how the agent does on it.</p>
          {e.example ? <p className="wrap">For example: {e.example}</p> : null}
        </Notice>
      ))}
      {s.failed + s.errors > 0 ? <FailureKinds id={run.id} /> : null}
      <Cases id={run.id} />
      <div className="split-even">
        <Card title="Mean score by scorer" flush>
          <Table
            caption="Mean score by scorer"
            rows={Object.entries(s.scorerMeans)}
            rowKey={([k]) => k}
            columns={[
              { head: 'Scorer', cell: ([k]) => k },
              { head: 'Mean', num: true, cell: ([, v]) => pct(v) },
            ]}
          />
        </Card>
        {tags.length ? (
          <Card title="Pass rate by tag" flush>
            <Table
              caption="Pass rate by tag, lowest first"
              rows={tags}
              rowKey={([k]) => k}
              columns={[
                { head: 'Tag', cell: ([k]) => k },
                { head: 'Passed', num: true, cell: ([, v]) => pct(v) },
              ]}
            />
          </Card>
        ) : null}
      </div>
      <Card
        title="What was tested"
        hint="Drift detection compares these to tell your changes apart from the provider's."
      >
        <Facts
          items={[
            ['Agent version', <span className="mono">{run.stamp.agentVersion ?? 'Not recorded'}</span>],
            ['Models seen', <span className="mono">{run.stamp.observedModels.join(', ') || 'None reported'}</span>],
            ['Judge', <span className="mono">{run.stamp.judgeModel ?? 'None'}</span>],
            ['Dataset', <span className="mono">{run.stamp.datasetHash?.slice(0, 12) ?? 'Not recorded'}</span>],
            ['Config', <span className="mono">{run.stamp.configHash?.slice(0, 12) ?? 'Not recorded'}</span>],
            ['Run id', <span className="mono">{run.id}</span>],
          ]}
        />
      </Card>
      {can('EDITOR') ? (
        <div className="split-even">
          <BaselineCard run={run} />
          <ReviewCard run={run} />
        </div>
      ) : null}
    </>
  );
}

const failed = (c: CaseResult) => lower(c.outcome) !== 'pass' && lower(c.outcome) !== 'passed';
const keyOf = (c: CaseResult) => `${c.caseId}#${c.trial}`;

type Show = 'failed' | 'events' | 'all';

/** The newest override for each case run. */
function overrides(notes: NoteView[] | undefined) {
  const out = new Map<string, string>();
  for (const n of notes ?? []) if (n.outcome) out.set(`${n.caseId}#${n.trial}`, n.outcome);
  return out;
}

function Cases({ id }: { id: string }) {
  const results = useQuery(q.results(id));
  const notes = useQuery(q.notes(id));
  const changed = overrides(notes.data?.notes);
  const [picking, setShow] = useState<Show>('failed');
  const [limit, setLimit] = useState(25);
  const [picked, setPicked] = useState<string | null>(null);
  return (
    <Loaded query={results} what="the cases" rows={8}>
      {(all) => {
        const bad = all.filter(failed);
        const flagged = all.filter((c) => c.trace.securityEvents.length);
        const events = flagged.reduce((n, c) => n + c.trace.securityEvents.length, 0);
        const groups: Record<Show, CaseResult[]> = { failed: bad, events: flagged, all };
        const show = groups[picking].length ? picking : 'all';
        const rows = groups[show];
        const options = [
          { value: 'failed' as const, label: `Failed (${bad.length})` },
          { value: 'events' as const, label: `Security (${flagged.length})` },
          { value: 'all' as const, label: `All (${all.length})` },
        ].filter((o) => groups[o.value].length);
        const open = rows.find((c) => keyOf(c) === picked) ?? rows[0];
        return (
          <>
            {events ? (
              <Notice tone="warn" title={plural(events, 'security event')}>
                <p>
                  Something was blocked, flagged or left out in {plural(flagged.length, 'case run')}.
                  {flagged.some(failed) ? '' : flagged.length === 1 ? ' It still passed.' : ' They all still passed.'}
                </p>
                {show === 'events' ? null : (
                  <Button small onClick={() => setShow('events')}>
                    Show what happened
                  </Button>
                )}
              </Notice>
            ) : null}
            <div className="split-even">
              <Card
                title="Cases"
                flush
                actions={
                  <>
                    {bad.length ? null : <Chip tone="ok">Every case passed</Chip>}
                    {options.length > 1 ? (
                      <Segmented label="Cases to show" value={show} onChange={setShow} options={options} />
                    ) : null}
                  </>
                }
              >
                <Table
                  caption="Cases"
                  rows={rows.slice(0, limit)}
                  rowKey={keyOf}
                  columns={[
                    {
                      head: 'Case',
                      cell: (c) => (
                        <button
                          type="button"
                          className="pick"
                          aria-pressed={open !== undefined && keyOf(c) === keyOf(open)}
                          onClick={() => setPicked(keyOf(c))}
                        >
                          {c.caseId}
                        </button>
                      ),
                    },
                    { head: 'Trial', num: true, cell: (c) => c.trial },
                    {
                      head: 'Score',
                      num: true,
                      cell: (c) => (lower(c.outcome) === 'error' ? 'Error' : pct(c.weightedScore, 0)),
                    },
                    { head: 'Result', cell: (c) => <Outcome c={c} override={changed.get(keyOf(c))} /> },
                  ]}
                />
                {rows.length > limit ? (
                  <div className="card-note">
                    <Button small onClick={() => setLimit(limit + 100)}>
                      Show more ({rows.length - limit} left)
                    </Button>
                  </div>
                ) : null}
              </Card>
              {open ? (
                <CaseCard
                  key={keyOf(open)}
                  c={open}
                  id={id}
                  notes={(notes.data?.notes ?? []).filter((n) => `${n.caseId}#${n.trial}` === keyOf(open))}
                />
              ) : null}
            </div>
          </>
        );
      }}
    </Loaded>
  );
}

function Outcome({ c, override }: { c: CaseResult; override?: string }) {
  // An errored case has no verdict of its own, so marking it either way is a change.
  const scored = !failed(c) ? 'pass' : lower(c.outcome) === 'error' ? 'error' : 'fail';
  if (override && override !== scored)
    return (
      <Chip tone={override === 'pass' ? 'ok' : 'bad'}>{override === 'pass' ? 'Passed' : 'Failed'}, by a person</Chip>
    );
  if (!failed(c)) return <Chip tone="ok">Passed</Chip>;
  return <Chip tone="bad">{lower(c.outcome) === 'error' ? 'Error' : 'Failed'}</Chip>;
}

/** Labels of a score that carry no value. Showing 0% would read as a wrong answer. */
const SCORELESS: Record<string, string> = { error: 'Could not score', skipped: 'Skipped' };

function CaseCard({ c, id, notes }: { c: CaseResult; id: string; notes: NoteView[] }) {
  return (
    <Card
      title={c.caseId}
      hint={c.gateFailed ? `Failed because ${c.gateFailed} is a scorer that must pass.` : `Trial ${c.trial}`}
    >
      <ul className="scores">
        {Object.entries(c.scores).map(([name, score]) => (
          <li key={name}>
            <div>
              <strong>{name}</strong>
              <span className="num">{SCORELESS[lower(score.label)] ?? pct(score.value, 0)}</span>
            </div>
            {score.reason ? <p>{score.reason}</p> : null}
          </li>
        ))}
      </ul>
      {c.trace.error ? <p className="field-error">{c.trace.error}</p> : null}
      {c.trace.waitedMs ? (
        <p className="hint">
          Waited {duration(c.trace.waitedMs)} for a rate limit, which its response time leaves out.
        </p>
      ) : null}
      <div>
        <h3>Reply</h3>
        <Code light label="Reply">
          {text(c.trace.output) || 'No output'}
        </Code>
      </div>
      <div>
        <h3>Tool calls</h3>
        <ToolCalls calls={c.trace.toolCalls} />
      </div>
      {c.trace.securityEvents.length ? (
        <div>
          <h3>Security events</h3>
          <SecurityEvents events={c.trace.securityEvents} />
        </div>
      ) : null}
      <Notes c={c} id={id} notes={notes} />
    </Card>
  );
}

/** Comments and outcome overrides. The scored result stays as it is; an override is shown beside it. */
function Notes({ c, id, notes }: { c: CaseResult; id: string; notes: NoteView[] }) {
  const { can } = useSession();
  const client = useQueryClient();
  const [comment, setComment] = useState('');
  const [outcome, setOutcome] = useState('');
  const add = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/experiments/{id}/notes', {
          params: { path: { id } },
          body: { caseId: c.caseId, trial: c.trial, outcome: outcome || null, comment: comment.trim() || null },
        }),
      ),
    onSuccess: (data) => {
      client.setQueryData(q.notes(id).queryKey, data);
      setComment('');
      setOutcome('');
    },
  });
  return (
    <div className="stack">
      <h3>Notes</h3>
      {notes.length ? (
        <ul className="scores">
          {notes.map((n) => (
            <li key={n.seq}>
              <div>
                <strong>{n.actor}</strong>
                <span>{when(n.createdAt)}</span>
              </div>
              {n.outcome ? (
                <p>
                  <Chip tone={n.outcome === 'pass' ? 'ok' : 'bad'}>
                    Marked {n.outcome === 'pass' ? 'passed' : 'failed'}
                  </Chip>
                </p>
              ) : null}
              {n.comment ? <p>{n.comment}</p> : null}
            </li>
          ))}
        </ul>
      ) : (
        <p className="hint">No notes on this case yet.</p>
      )}
      {can('EDITOR') ? (
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            add.mutate();
          }}
        >
          <TextArea label="Comment" rows={3} value={comment} onChange={setComment} />
          <Select
            label="Outcome"
            value={outcome}
            onChange={setOutcome}
            options={[
              { value: '', label: 'Leave as scored' },
              { value: 'pass', label: 'Mark as passed' },
              { value: 'fail', label: 'Mark as failed' },
            ]}
            hint="Changing the outcome needs a comment saying why. The scored result and the gate stay as they were."
          />
          <div>
            <Button type="submit" busy={add.isPending} disabled={!comment.trim()}>
              {outcome ? 'Save the override' : 'Add the comment'}
            </Button>
          </div>
          <ErrorNotice error={add.error} title="The note was not saved" />
        </form>
      ) : null}
    </div>
  );
}

function BaselineCard({ run }: { run: ExperimentDetail }) {
  const client = useQueryClient();
  const baselines = useQuery(q.baselines);
  const current = baselines.data?.filter((b) => b.experimentId === run.id).map((b) => b.name) ?? [];
  const [name, setName] = useState(run.name);
  const replaces = baselines.data?.some((b) => b.name === name && b.experimentId !== run.id);
  const set = useMutation({
    mutationFn: () =>
      ok(api.PUT('/api/v1/baselines/{name}', { params: { path: { name } }, body: { experimentId: run.id } })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['baselines'] }),
  });
  return (
    <Card title="Baseline" hint="A run you trust. Gates and scheduled checks compare new runs with it.">
      {current.length ? <p>This run is the baseline for {current.join(', ')}.</p> : null}
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          set.mutate();
        }}
      >
        <TextField
          label="Baseline name"
          value={name}
          onChange={setName}
          hint={replaces ? 'This name points at another run now. Setting it moves it here.' : undefined}
        />
        <div>
          <Button type="submit" busy={set.isPending} disabled={!name.trim() || current.includes(name)}>
            {replaces ? 'Move the baseline here' : 'Use as baseline'}
          </Button>
        </div>
      </form>
      <ErrorNotice error={set.error} title="The baseline was not set" />
    </Card>
  );
}

function ReviewCard({ run }: { run: ExperimentDetail }) {
  const configs = useQuery(q.configs);
  const usable = (configs.data ?? []).filter((c) => c.scorers.some((s) => s.type === 'llm_judge'));
  const [picked, setPicked] = useState<string | null>(null);
  const config = picked ?? (usable.find((c) => c.name === run.name) ?? usable[0])?.path ?? '';
  const send = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/reviews', { body: { experimentId: run.id, config } })),
  });
  if (!usable.length || !run.stamp.judgeModel) return null;
  return (
    <Card
      title="Check the judge"
      hint="Sends verdicts from the LLM judge to people: all failures, all close calls and a fifth of the rest."
    >
      <Select
        label="Suite this run used"
        value={config}
        onChange={setPicked}
        options={usable.map((c) => ({ value: c.path, label: `${c.name} (${c.path})` }))}
      />
      <div>
        <Button busy={send.isPending} onClick={() => send.mutate()}>
          Send to review
        </Button>
      </div>
      <ErrorNotice error={send.error} title="Nothing was sent to review" />
      {send.data ? (
        <Notice
          tone="ok"
          title={send.data.queued ? `${plural(send.data.queued, 'item')} added to review` : 'Nothing new to review'}
        >
          <Link to="/reviews">Open the review queue</Link>
        </Notice>
      ) : null}
    </Card>
  );
}

/** The failed cases grouped by how and why they failed, so the biggest problem is read first. */
function FailureKinds({ id }: { id: string }) {
  const clusters = useQuery(q.clusters(id));
  return (
    <Loaded query={clusters} what="the kinds of failure" rows={3}>
      {(list) =>
        list.length ? (
          <Card
            title="Kinds of failure"
            hint="Cases that did not pass, grouped by the checks that failed and the words of their reasons. Those that could not be checked are apart. Largest group first."
            flush
          >
            <Table
              caption="Kinds of failure"
              rows={list}
              rowKey={(c) => c.label + c.cases.join()}
              columns={[
                { head: 'Kind', cell: (c) => <span className="strong">{c.label}</span> },
                { head: 'Cases', num: true, cell: (c) => c.size },
                { head: 'Example reason', cell: (c) => <span className="wrap">{c.reason ?? ''}</span> },
                {
                  head: 'Which',
                  cell: (c) => (
                    <span className="mono wrap">
                      {c.cases.slice(0, 8).join(', ')}
                      {c.cases.length > 8 ? ', ...' : ''}
                    </span>
                  ),
                },
              ]}
            />
          </Card>
        ) : null
      }
    </Loaded>
  );
}
