import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';
import { api, ok } from '../../api/client';
import { q, type TracesFrom } from '../../api/queries';
import type { Trace, TraceRow } from '../../api/types';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { TraceView } from '../../components/TraceView';
import {
  Button,
  Card,
  Chip,
  Code,
  Empty,
  ErrorNotice,
  Facts,
  Loaded,
  Notice,
  Segmented,
  Select,
  Table,
  TextField,
} from '../../components/ui';
import { count, cost, when } from '../../lib/format';

const FROM: { value: TracesFrom; label: string }[] = [
  { value: 'use', label: 'Real use' },
  { value: 'evals', label: 'Evals' },
  { value: 'all', label: 'Both' },
];

const NONE: Record<TracesFrom, { title: string; text: string }> = {
  use: {
    title: 'No traces of real use',
    text: 'Agents on this platform record their own. Other agents can send OpenTelemetry traces to /api/v1/otlp/v1/traces with an editor key.',
  },
  evals: { title: 'No traces from evals', text: 'An eval of an agent on this platform records each call it makes.' },
  all: {
    title: 'No traces yet',
    text: 'Agents on this platform record their own. Other agents can send OpenTelemetry traces to /api/v1/otlp/v1/traces with an editor key.',
  },
};

export function TracesPage() {
  const [params, setParams] = useSearchParams();
  const source = params.get('source') ?? '';
  const from = FROM.find((f) => f.value === params.get('from'))?.value ?? 'use';
  const traces = useQuery(q.traces(source, from));
  const all = useQuery(q.traces('', from));
  const sources = [...new Set([...(all.data ?? []).map((t) => t.source), ...(source ? [source] : [])])].sort();
  const go = (next: { source?: string; from?: TracesFrom }) => {
    const to = { source, from, ...next };
    setParams(
      { ...(to.source ? { source: to.source } : {}), ...(to.from === 'use' ? {} : { from: to.from }) },
      { replace: true },
    );
  };
  return (
    <Page
      title="Traces"
      lede="What agents did, step by step: in real use, or in the calls that evals make. Personal data and secrets are removed before a trace is stored."
      crumbs={[{ label: 'Traces' }]}
    >
      <div>
        <Segmented label="Traces to show" value={from} onChange={(v) => go({ from: v })} options={FROM} />
      </div>
      {sources.length ? (
        <div className="narrow">
          <Select
            label="Source"
            value={source}
            onChange={(v) => go({ source: v })}
            options={[{ value: '', label: 'All sources' }, ...sources.map((s) => ({ value: s, label: s }))]}
          />
        </div>
      ) : null}
      <Loaded query={traces} what="traces">
        {(rows) =>
          rows.length ? (
            <Card flush>
              <Table
                caption="Traces, newest first"
                rows={rows}
                rowKey={(t) => t.id}
                columns={[
                  {
                    head: 'Received',
                    cell: (t) => (
                      <Link to={`/traces/${t.id}`} className="strong">
                        {when(t.receivedAt)}
                      </Link>
                    ),
                  },
                  { head: 'Source', cell: (t) => t.source },
                  ...(from === 'all'
                    ? [{ head: 'From', cell: (t: TraceRow) => (t.inEval ? 'Eval' : 'Real use') }]
                    : []),
                  { head: 'Sender id', cell: (t) => <span className="mono">{t.externalId ?? 'None'}</span> },
                ]}
              />
            </Card>
          ) : (
            <Empty title={NONE[from].title}>{NONE[from].text}</Empty>
          )
        }
      </Loaded>
    </Page>
  );
}

export function TracePage() {
  const { id = '' } = useParams();
  const { can } = useSession();
  const trace = useQuery(q.trace(id));
  return (
    <Page
      title="Trace"
      lede={trace.data ? `Started ${when(trace.data.start)}.` : null}
      crumbs={[{ label: 'Traces', to: '/traces' }, { label: id }]}
    >
      <Loaded query={trace} what="this trace">
        {(t) => (
          <>
            <Summary t={t} />
            <TraceView trace={t} />
            {can('EDITOR') ? <Promote id={id} trace={t} /> : null}
          </>
        )}
      </Loaded>
    </Page>
  );
}

function Summary({ t }: { t: Trace }) {
  const good = t.status.toLowerCase() === 'ok';
  return (
    <Card>
      <Facts
        items={[
          [
            'State',
            <Chip tone={good ? 'ok' : 'bad'}>{good ? 'Done' : t.status.toLowerCase().replaceAll('_', ' ')}</Chip>,
          ],
          ['Model', <span className="mono">{t.model.reported ?? t.model.requested ?? 'Not recorded'}</span>],
          ['Version', <span className="mono">{t.targetVersion ?? 'Not recorded'}</span>],
          ['Tokens', `${count(t.usage.inputTokens)} in, ${count(t.usage.outputTokens)} out`],
          ['Cost', cost(t.usage.costUsd, t.usage.costUnknown)],
        ]}
      />
    </Card>
  );
}

const EXPECT = [
  { id: 'end_state', label: 'The same end state' },
  { id: 'tool_calls', label: 'The same tool calls, in order' },
  { id: 'output', label: 'Exactly the same output' },
];

function Promote({ id, trace }: { id: string; trace: Trace }) {
  const has: Record<string, boolean> = {
    end_state: trace.endState != null,
    tool_calls: trace.toolCalls.length > 0,
    output: trace.output != null,
  };
  const [dataset, setDataset] = useState('datasets/production.jsonl');
  const [caseId, setCaseId] = useState('');
  const [expect, setExpect] = useState(() => EXPECT.filter((e) => e.id !== 'output' && has[e.id]).map((e) => e.id));
  const promote = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/traces/{id}/promote', {
          params: { path: { id } },
          body: { dataset, caseId: caseId.trim() || null, expect },
        }),
      ),
  });
  return (
    <Card
      title="Make it a test case"
      hint="Adds this input to a dataset with expectations drafted from what happened. The case is tagged needs-review: if the agent got it wrong, correct the expectations in the file."
    >
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          promote.mutate();
        }}
      >
        <div className="grid-2">
          <TextField
            label="Dataset file"
            mono
            value={dataset}
            onChange={setDataset}
            hint="A .jsonl file in the workspace."
          />
          <TextField label="Case name (optional)" value={caseId} onChange={setCaseId} />
        </div>
        <fieldset className="checks">
          <legend>Expect</legend>
          {EXPECT.map((e) => (
            <label key={e.id} className="check">
              <input
                type="checkbox"
                disabled={!has[e.id]}
                checked={expect.includes(e.id)}
                onChange={(ev) => setExpect(ev.target.checked ? [...expect, e.id] : expect.filter((x) => x !== e.id))}
              />
              {e.label}
              {has[e.id] ? '' : ' (not recorded)'}
            </label>
          ))}
        </fieldset>
        <div>
          <Button type="submit" busy={promote.isPending} disabled={!dataset.endsWith('.jsonl') || promote.isSuccess}>
            Add to dataset
          </Button>
        </div>
      </form>
      <ErrorNotice error={promote.error} title="The case was not added" />
      {promote.data ? (
        <>
          <Notice tone="ok" title={`Added to ${dataset}`} />
          <Code light label="The new case">
            {JSON.stringify(promote.data, null, 2)}
          </Code>
        </>
      ) : null}
    </Card>
  );
}
