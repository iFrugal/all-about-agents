import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { MonitorView, OnlineScoreView, OnlineSummary, ScorerSpec } from '../../api/types';
import { useSession } from '../../app/session';
import {
  Button,
  Card,
  Chip,
  Empty,
  ErrorNotice,
  Facts,
  Loaded,
  NumberField,
  Stats,
  Table,
  TextArea,
  TextField,
  Toggle,
  type Tone,
} from '../../components/ui';
import { count, pct, plural, when } from '../../lib/format';
import { AgentPage, useAgent } from './workspace';

const OUTCOME: Record<string, Tone> = { pass: 'ok', fail: 'bad', error: 'warn' };
/** The two scorers this page edits. Others set through the API are kept as they are. */
const SHAPE = 'shape';
const JUDGE = 'judge';

export function MonitorPage() {
  const { name, saved } = useAgent();
  const report = useQuery({ ...q.monitor(name), enabled: !!saved, refetchInterval: 15_000 });
  return (
    <AgentPage
      title="Live scoring"
      lede="Scores a share of this agent's real calls after the caller has its answer, with checks that need no expected answer."
    >
      {!saved ? (
        <Empty title="Save the agent first">Only saved agents take calls.</Empty>
      ) : (
        <Loaded query={report} what="live scores">
          {(r) => (
            <>
              {r.monitor ? (
                <>
                  <Stats
                    items={[
                      { label: 'Calls scored', value: count(r.summary.scored), note: 'of the newest calls' },
                      { label: 'Pass rate', value: pct(r.summary.passRate) },
                      { label: 'Mean score', value: pct(r.summary.meanScore) },
                      {
                        label: 'Could not score',
                        value: count(r.summary.errors),
                        note: 'the call or a check failed, not counted as a bad answer',
                      },
                      {
                        label: 'Skipped when busy',
                        value: count(r.summary.skippedWhenBusy),
                        note: 'since the server started',
                      },
                    ]}
                  />
                  {checks(r.summary).length ? (
                    <Card title="Mean by check">
                      <Facts items={checks(r.summary)} />
                    </Card>
                  ) : null}
                </>
              ) : null}
              <Settings key={r.monitor?.updatedAt ?? 'new'} monitor={r.monitor ?? null} />
              <Recent rows={r.recent} />
            </>
          )}
        </Loaded>
      )}
    </AgentPage>
  );
}

/** Each check with its mean, and how often it could not run. A check that never ran has no mean. */
function checks({ meanByScorer, errorsByScorer }: OnlineSummary): [string, string][] {
  const names = [...new Set([...Object.keys(meanByScorer), ...Object.keys(errorsByScorer)])].sort();
  return names.map((name) => {
    const errors = errorsByScorer[name];
    return [name, pct(meanByScorer[name]) + (errors ? ` (failed to run on ${plural(errors, 'call')})` : '')];
  });
}

function Settings({ monitor }: { monitor: MonitorView | null }) {
  const { name, def } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const schema = def.kind === 'api' ? (def.api?.outputSchema ?? null) : null;
  const judgeSpec = monitor?.scorers.find((s) => s.name === JUDGE);
  const others = (monitor?.scorers ?? []).filter((s) => s.name !== SHAPE && s.name !== JUDGE);
  const [enabled, setEnabled] = useState(monitor?.enabled ?? true);
  const [rate, setRate] = useState<number | null>(monitor ? Math.round(monitor.rate * 1000) / 10 : 10);
  const [shape, setShape] = useState(schema != null && (!monitor || monitor.scorers.some((s) => s.name === SHAPE)));
  const [rubric, setRubric] = useState(
    typeof judgeSpec?.config === 'object' && judgeSpec.config && 'rubric' in judgeSpec.config
      ? String((judgeSpec.config as { rubric: unknown }).rubric)
      : '',
  );
  const [provider, setProvider] = useState(monitor?.judge?.provider ?? '');
  const [model, setModel] = useState(monitor?.judge?.model ?? '');
  const [threshold, setThreshold] = useState<number | null>(
    monitor?.passThreshold != null ? Math.round(monitor.passThreshold * 100) : 70,
  );
  const save = useMutation({
    mutationFn: () => {
      const scorers: ScorerSpec[] = [...others];
      if (shape && schema != null)
        scorers.unshift({ name: SHAPE, type: 'json_schema', gate: true, config: { schema }, weight: null });
      if (rubric.trim())
        scorers.push({ name: JUDGE, type: 'llm_judge', config: { rubric: rubric.trim() }, gate: null, weight: null });
      return ok(
        api.PUT('/api/v1/agents/{name}/monitor', {
          params: { path: { name } },
          body: {
            rate: (rate ?? 0) / 100,
            scorers,
            enabled,
            passThreshold: threshold == null ? null : threshold / 100,
            judge: rubric.trim() ? { provider, model, temperature: null, maxTokens: null } : null,
          },
        }),
      );
    },
    onSettled: () => client.invalidateQueries({ queryKey: ['monitor', name] }),
  });
  if (!can('EDITOR')) {
    return monitor ? null : <Empty title="Live scoring is off">An editor can turn it on for this agent.</Empty>;
  }
  const nothing = !(shape && schema != null) && !rubric.trim() && !others.length;
  return (
    <Card
      title={monitor ? 'Settings' : 'Turn on live scoring'}
      hint="Checks that run a command are never used on live calls. Scoring happens after the reply, so it never slows a caller down."
    >
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate();
        }}
      >
        <Toggle label="Score live calls" checked={enabled} onChange={setEnabled} />
        <div className="split-even">
          <NumberField
            label="Share of calls to score (%)"
            hint="Chosen by the trace id, so the same call is always in or out."
            value={rate}
            onChange={setRate}
          />
          <NumberField label="Pass mark (%)" value={threshold} onChange={setThreshold} />
        </div>
        {schema != null ? (
          <Toggle
            label="Check the output against the output schema"
            hint="A reply that does not fit fails, whatever the other checks say."
            checked={shape}
            onChange={setShape}
          />
        ) : null}
        <TextArea
          label="Judge rubric (optional)"
          hint="A judge model reads the request and the reply and scores the reply against this."
          value={rubric}
          onChange={setRubric}
          rows={3}
        />
        {rubric.trim() ? (
          <div className="split-even">
            <TextField label="Judge provider" value={provider} onChange={setProvider} />
            <TextField label="Judge model" value={model} onChange={setModel} />
          </div>
        ) : null}
        {others.length ? (
          <p className="hint">
            Other checks set through the API stay as they are: {others.map((s) => s.name ?? s.type).join(', ')}.
          </p>
        ) : null}
        <div>
          <Button
            variant="primary"
            type="submit"
            busy={save.isPending}
            disabled={nothing || rate == null || (!!rubric.trim() && (!provider.trim() || !model.trim()))}
          >
            Save live scoring
          </Button>
        </div>
      </form>
      <ErrorNotice error={save.error} title="Live scoring was not saved" />
    </Card>
  );
}

function Recent({ rows }: { rows: OnlineScoreView[] }) {
  return (
    <Card title="Recent scores" hint="Newest first. Open the trace to see the call.">
      {rows.length ? (
        <Table
          rows={rows}
          rowKey={(r) => String(r.seq)}
          caption="Recent live scores"
          columns={[
            { head: 'When', cell: (r) => when(r.createdAt) },
            { head: 'Version', cell: (r) => r.version ?? '' },
            { head: 'Outcome', cell: (r) => <Chip tone={OUTCOME[r.outcome] ?? 'plain'}>{r.outcome}</Chip> },
            { head: 'Score', cell: (r) => (r.score == null ? 'Error' : pct(r.score)) },
            { head: 'Failed check or error', cell: (r) => r.error ?? r.gateFailed ?? '' },
            { head: 'Trace', cell: (r) => <Link to={`/traces/${r.traceId}`}>{r.traceId}</Link> },
          ]}
        />
      ) : (
        <Empty title="No scores yet">Scores appear here a moment after sampled calls finish.</Empty>
      )}
    </Card>
  );
}
