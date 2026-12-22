import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ApiError, message, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { InvokeResult, RunState } from '../../api/types';
import { useSession } from '../../app/session';
import { JsonField } from '../../components/JsonField';
import { TraceView } from '../../components/TraceView';
import {
  Button,
  Card,
  Chip,
  Code,
  Empty,
  ErrorNotice,
  Facts,
  ListField,
  Loaded,
  Notice,
  Table,
  TextArea,
  type Tone,
} from '../../components/ui';
import { kindOf } from '../../lib/agent';
import { count, money, text, when } from '../../lib/format';
import { unparsed } from '../../lib/schema';
import { AgentPage, useAgent } from './workspace';

export function RunsPage() {
  const { def, dirty, saved } = useAgent();
  const isApi = kindOf(def) === 'api';
  return (
    <AgentPage
      title="Runs"
      lede={
        isApi
          ? 'Try the agent, and see every call made to it. Personal data is removed before a trace is stored.'
          : 'Start a run, watch it, and see what it did at every step. Personal data is removed before a trace is stored.'
      }
    >
      {!saved ? (
        <Empty title="Save the agent first">Only saved versions can run.</Empty>
      ) : (
        <>
          {dirty ? (
            <Notice tone="warn" title={`Runs use version ${saved}`}>
              Your unsaved changes are not included until you save them.
            </Notice>
          ) : null}
          {isApi ? <ApiRuns /> : <AgenticRuns />}
        </>
      )}
    </AgentPage>
  );
}

/** A 422 is a real answer: the model replied, but the output did not match the schema. */
async function invoke(name: string, prompt: string, data: unknown): Promise<InvokeResult> {
  const {
    data: good,
    error,
    response,
  } = await api
    .POST('/api/v1/agents/{name}/invoke', { params: { path: { name } }, body: { prompt, data } })
    .catch(() => {
      throw new ApiError(0, 'Could not reach the server. Check your connection and try again.');
    });
  if (good) return good;
  const body = error as unknown;
  if (response.status === 422 && typeof body === 'object' && body !== null && 'requestId' in body)
    return body as InvokeResult;
  throw new ApiError(response.status, message(response.status, body));
}

function ApiRuns() {
  const { name } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const traces = useQuery(q.traces(`agent-${name}`));
  const [prompt, setPrompt] = useState('');
  const [data, setData] = useState<unknown>(undefined);
  const call = useMutation({
    mutationFn: () => invoke(name, prompt, data),
    onSettled: () => client.invalidateQueries({ queryKey: ['traces'] }),
  });
  const result = call.data;
  return (
    <>
      {can('EDITOR') ? (
        <div className="split-even">
          <Card title="Try it" hint="This makes a real model call and counts towards your usage.">
            <form
              className="stack"
              onSubmit={(e) => {
                e.preventDefault();
                call.mutate();
              }}
            >
              <TextArea
                label="Prompt"
                rows={4}
                value={prompt}
                onChange={setPrompt}
                placeholder="Extract the claim details."
              />
              <JsonField label="Data, in JSON (optional)" rows={6} value={data} onChange={setData} />
              <div>
                <Button
                  type="submit"
                  variant="primary"
                  busy={call.isPending}
                  disabled={!prompt.trim() || unparsed(data)}
                >
                  {call.isPending ? 'Waiting for the model' : 'Send'}
                </Button>
              </div>
            </form>
          </Card>
          <Card title="Answer">
            <div aria-live="polite" className="stack">
              <ErrorNotice error={call.error} title="The call failed" />
              {result ? (
                <>
                  {result.valid ? null : (
                    <Notice tone="warn" title="The answer does not match your schema">
                      <ul>
                        {result.errors.map((e) => (
                          <li key={e}>{e}</li>
                        ))}
                      </ul>
                    </Notice>
                  )}
                  <Code label="Answer">{text(result.output)}</Code>
                  <Facts
                    items={[
                      ['Schema', result.valid ? <Chip tone="ok">Valid</Chip> : <Chip tone="bad">Not valid</Chip>],
                      ['Answered by', <span className="mono">{result.model ?? 'No model'}</span>],
                      ['Tokens', count(result.usage.inputTokens + result.usage.outputTokens)],
                      ['Cost', money(result.usage.costUsd)],
                      ['Trace', <Link to={`/traces/${result.requestId}`}>Open the trace</Link>],
                    ]}
                  />
                </>
              ) : call.error || call.isPending ? null : (
                <p className="hint">The answer, the model that gave it and its cost appear here.</p>
              )}
            </div>
          </Card>
        </div>
      ) : null}
      <Loaded query={traces} what="calls">
        {(rows) => (
          <Card title="Calls" flush>
            {rows.length ? (
              <Table
                caption="Calls to this agent"
                rows={rows}
                rowKey={(t) => t.id}
                columns={[
                  { head: 'Received', cell: (t) => <Link to={`/traces/${t.id}`}>{when(t.receivedAt)}</Link> },
                  { head: 'Request id', cell: (t) => <span className="mono">{t.externalId ?? t.id}</span> },
                ]}
              />
            ) : (
              <Empty title="No calls yet">Send one above, or call the agent from your product.</Empty>
            )}
          </Card>
        )}
      </Loaded>
    </>
  );
}

const STATUS: Record<string, { tone: Tone; label: string }> = {
  running: { tone: 'plain', label: 'Running' },
  ok: { tone: 'ok', label: 'Done' },
  step_limit: { tone: 'warn', label: 'Stopped at the step limit' },
  budget: { tone: 'warn', label: 'Stopped at the budget' },
  cancelled: { tone: 'plain', label: 'Cancelled' },
  failed: { tone: 'bad', label: 'Failed' },
};

function RunStatus({ run }: { run: RunState }) {
  const s = STATUS[run.status] ?? { tone: 'plain' as const, label: run.status };
  return <Chip tone={s.tone}>{s.label}</Chip>;
}

function AgenticRuns() {
  const { name } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const runs = useQuery(q.agentRuns(name));
  const [task, setTask] = useState('');
  const [groups, setGroups] = useState<string[]>([]);
  const [picked, setPicked] = useState<string | null>(null);
  const start = useMutation({
    mutationFn: () =>
      ok(api.POST('/api/v1/agents/{name}/runs', { params: { path: { name } }, body: { task, groups } })),
    onSuccess: async (r) => {
      setPicked(r.runId);
      setTask('');
      await client.invalidateQueries({ queryKey: ['agentRuns', name] });
    },
  });
  const selected = picked ?? runs.data?.[0]?.id;
  return (
    <>
      {can('EDITOR') ? (
        <Card title="Start a run" hint="This makes real model and tool calls, up to the limits under Setup.">
          <form
            className="stack"
            onSubmit={(e) => {
              e.preventDefault();
              start.mutate();
            }}
          >
            <TextArea
              label="Task"
              rows={3}
              value={task}
              onChange={setTask}
              placeholder="Take claim C-1042 to a decision-ready record."
            />
            <ListField
              label="Knowledge access groups"
              hint="The run can read documents limited to these groups. Leave empty for documents everyone can see."
              value={groups}
              onChange={setGroups}
            />
            <div>
              <Button type="submit" variant="primary" busy={start.isPending} disabled={!task.trim()}>
                {start.isPending ? 'Starting' : 'Start run'}
              </Button>
            </div>
          </form>
          <ErrorNotice error={start.error} title="The run did not start" />
        </Card>
      ) : null}
      <Loaded query={runs} what="runs">
        {(rows) => (
          <Card title="Runs" flush>
            {rows.length ? (
              <Table
                caption="Runs of this agent"
                rows={rows}
                rowKey={(r) => r.id}
                columns={[
                  {
                    head: 'Started',
                    cell: (r) => (
                      <button
                        type="button"
                        className="pick"
                        aria-pressed={r.id === selected}
                        onClick={() => setPicked(r.id)}
                      >
                        {when(r.createdAt)}
                      </button>
                    ),
                  },
                  { head: 'State', cell: (r) => <RunStatus run={r} /> },
                  { head: 'Finished', cell: (r) => (r.finishedAt ? when(r.finishedAt) : 'Not yet') },
                  { head: 'Run id', cell: (r) => <span className="mono">{r.id}</span> },
                ]}
              />
            ) : (
              <Empty title="No runs yet">Give the agent a task to see how it works through it.</Empty>
            )}
          </Card>
        )}
      </Loaded>
      {selected ? <RunDetail key={selected} id={selected} /> : null}
    </>
  );
}

function RunDetail({ id }: { id: string }) {
  const { can } = useSession();
  const run = useQuery(q.agentRun(id));
  const traceId = run.data?.traceId ?? '';
  const trace = useQuery({ ...q.trace(traceId), enabled: Boolean(traceId) });
  const cancel = useMutation({
    mutationFn: () => ok(api.DELETE('/api/v1/agent-runs/{id}', { params: { path: { id } } })),
  });
  return (
    <Loaded query={run} what="this run">
      {(r) => (
        <>
          <Card
            title="Selected run"
            actions={
              r.status === 'running' && can('EDITOR') ? (
                <Button small busy={cancel.isPending} disabled={cancel.isSuccess} onClick={() => cancel.mutate()}>
                  {cancel.isSuccess ? 'Stopping' : 'Stop this run'}
                </Button>
              ) : null
            }
          >
            <Facts
              items={[
                ['State', <RunStatus run={r} />],
                ['Started', when(r.createdAt)],
                ['Run id', <span className="mono">{r.id}</span>],
              ]}
            />
            <ErrorNotice error={cancel.error} title="The run was not stopped" />
            {r.status === 'running' ? (
              <p role="status" className="hint">
                Working. The steps appear when the run ends. A stop takes effect after the current step.
              </p>
            ) : traceId ? null : r.answer ? (
              <Code light label="Answer">
                {r.answer}
              </Code>
            ) : (
              <p className="hint">This run ended without an answer.</p>
            )}
          </Card>
          {traceId ? (
            <Loaded query={trace} what="the steps">
              {(t) => <TraceView trace={t} />}
            </Loaded>
          ) : null}
        </>
      )}
    </Loaded>
  );
}
