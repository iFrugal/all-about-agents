import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ApiError, apiOrigin, message, ok, session } from '../../api/client';
import { q } from '../../api/queries';
import type { InvokeResult, RunState } from '../../api/types';
import { useSession } from '../../app/session';
import { JsonField } from '../../components/JsonField';
import { LiveView, useRunEvents } from '../../components/LiveRun';
import { Hidden, TraceView } from '../../components/TraceView';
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
import { count, cost, text, when } from '../../lib/format';
import { unparsed } from '../../lib/schema';
import { stream } from '../../lib/sse';
import { AgentPage, useAgent } from './workspace';

export function RunsPage() {
  const { def, dirty, saved } = useAgent();
  const isApi = kindOf(def) === 'api';
  return (
    <AgentPage
      title="Runs"
      lede={
        isApi
          ? 'Try the agent, and see the calls made to it in real use. Personal data is removed before a trace is stored.'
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

/**
 * Calls the agent and streams the model's text while it writes. The validated answer arrives at the end, as from
 * /invoke; one that does not match the schema is a real answer too, and is shown with its errors.
 */
async function invoke(
  name: string,
  prompt: string,
  data: unknown,
  groups: string[],
  onText: (t: string) => void,
  onRestart: () => void,
): Promise<InvokeResult> {
  let result: InvokeResult | undefined;
  let failure: ApiError | undefined;
  try {
    await stream(`${apiOrigin}/api/v1/agents/${encodeURIComponent(name)}/invoke/stream`, {
      method: 'POST',
      token: session.get(),
      body: { prompt, data, groups },
      onEvent: (e) => {
        const d = (typeof e.data === 'object' && e.data !== null ? e.data : {}) as Record<string, unknown>;
        if (e.event === 'text' && typeof d.text === 'string') onText(d.text);
        else if (e.event === 'restart') onRestart();
        else if (e.event === 'result') result = e.data as InvokeResult;
        else if (e.event === 'error') {
          const status = typeof d.status === 'number' ? d.status : 500;
          failure = new ApiError(status, message(status, d));
        }
      },
    });
  } catch (e) {
    const status = (e as { status?: number }).status;
    if (status) throw new ApiError(status, message(status, (e as { body?: unknown }).body));
    throw new ApiError(0, 'Could not reach the server. Check your connection and try again.');
  }
  if (failure) throw failure;
  if (!result) throw new ApiError(0, 'The answer did not arrive. Try again in a moment.');
  return result;
}

function ApiRuns() {
  const { name, def } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const traces = useQuery(q.traces(`agent-${name}`));
  const [prompt, setPrompt] = useState('');
  const [data, setData] = useState<unknown>(undefined);
  const [groups, setGroups] = useState<string[]>([]);
  const [preview, setPreview] = useState('');
  const call = useMutation({
    mutationFn: () => {
      setPreview('');
      return invoke(
        name,
        prompt,
        data,
        groups,
        (t) => setPreview((p) => p + t),
        () => setPreview(''),
      );
    },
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
              {def.api?.retrieval ? (
                <ListField
                  label="Knowledge access groups"
                  hint="The call can read documents limited to these groups. Leave empty for documents everyone can see."
                  value={groups}
                  onChange={setGroups}
                />
              ) : null}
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
                  <Hidden notices={result.notices} />
                  <Code label="Answer">{text(result.output)}</Code>
                  <Facts
                    items={[
                      [
                        'Schema',
                        !def.api?.outputSchema ? (
                          'None, any text is accepted'
                        ) : result.valid ? (
                          <Chip tone="ok">Valid</Chip>
                        ) : (
                          <Chip tone="bad">Not valid</Chip>
                        ),
                      ],
                      ['Answered by', <span className="mono">{result.model ?? 'No model'}</span>],
                      ['Tokens', count(result.usage.inputTokens + result.usage.outputTokens)],
                      ['Cost', cost(result.usage.costUsd, result.usage.costUnknown)],
                      ['Trace', <Link to={`/traces/${result.requestId}`}>Open the trace</Link>],
                    ]}
                  />
                </>
              ) : call.isPending ? (
                preview ? (
                  <div className="stack">
                    <p className="hint">
                      The model is writing. The answer is checked against your schema when it is done.
                    </p>
                    <p className="live-text mono">{preview}</p>
                  </div>
                ) : (
                  <p className="hint">Waiting for the model.</p>
                )
              ) : call.error ? null : (
                <p className="hint">The answer, the model that gave it and its cost appear here.</p>
              )}
            </div>
          </Card>
        </div>
      ) : null}
      <Loaded query={traces} what="calls">
        {(rows) => (
          <Card
            title="Calls"
            hint={
              <>
                Calls that evals make are listed under{' '}
                <Link to={`/traces?source=agent-${name}&from=evals`}>Traces from evals</Link>.
              </>
            }
            flush
          >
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
  waiting_approval: { tone: 'warn', label: 'Waiting for approval' },
  ok: { tone: 'ok', label: 'Done' },
  step_limit: { tone: 'warn', label: 'Stopped at the step limit' },
  budget: { tone: 'warn', label: 'Stopped at the budget' },
  cancelled: { tone: 'plain', label: 'Cancelled' },
  failed: { tone: 'bad', label: 'Failed' },
  interrupted: { tone: 'warn', label: 'Interrupted' },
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
      {selected ? (
        <RunDetail
          key={selected}
          id={selected}
          onRestarted={async (id) => {
            setPicked(id);
            await client.invalidateQueries({ queryKey: ['agentRuns', name] });
          }}
        />
      ) : null}
    </>
  );
}

function RunDetail({ id, onRestarted }: { id: string; onRestarted: (id: string) => void }) {
  const { can } = useSession();
  const run = useQuery(q.agentRun(id));
  const traceId = run.data?.traceId ?? '';
  const trace = useQuery({ ...q.trace(traceId), enabled: Boolean(traceId) });
  const cancel = useMutation({
    mutationFn: () => ok(api.DELETE('/api/v1/agent-runs/{id}', { params: { path: { id } } })),
  });
  const restart = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/agent-runs/{id}/restart', { params: { path: { id } } })),
    onSuccess: (r) => onRestarted(r.runId),
  });
  const working = run.data ? ['running', 'waiting_approval'].includes(run.data.status) : false;
  const interrupted = run.data?.status === 'interrupted';
  const live = useRunEvents(id, working);
  return (
    <Loaded query={run} what="this run">
      {(r) => (
        <>
          <Card
            title="Selected run"
            actions={
              working && can('EDITOR') ? (
                <Button small busy={cancel.isPending} disabled={cancel.isSuccess} onClick={() => cancel.mutate()}>
                  {cancel.isSuccess ? 'Stopping' : 'Stop this run'}
                </Button>
              ) : interrupted && can('EDITOR') ? (
                <Button small busy={restart.isPending} onClick={() => restart.mutate()}>
                  Start it again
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
            <ErrorNotice error={restart.error} title="The run did not start again" />
            {working ? (
              <p role="status" className="hint">
                Working. A stop takes effect before the next model or tool call, and withdraws a pending approval.
              </p>
            ) : traceId ? null : r.answer ? (
              <Code light label="Answer">
                {r.answer}
              </Code>
            ) : (
              <p className="hint">This run ended without an answer.</p>
            )}
          </Card>
          {working ? <LiveView run={live} /> : null}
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
