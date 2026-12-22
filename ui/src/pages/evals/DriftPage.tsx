import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { Alert, Schedule } from '../../api/types';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { Verdict } from '../../components/Verdict';
import {
  Button,
  Card,
  Chip,
  Empty,
  ErrorNotice,
  Loaded,
  Select,
  Table,
  TextField,
  Toggle,
  type Tone,
} from '../../components/ui';
import { headline, plural, wasRise, when } from '../../lib/format';

const SOURCE: Record<string, { tone: Tone; label: string }> = {
  EXTERNAL: { tone: 'bad', label: 'From outside' },
  INTERNAL: { tone: 'warn', label: 'From your changes' },
  JUDGE: { tone: 'warn', label: 'From the judge' },
};

/** Spring cron: seconds first. Times are UTC. */
const TIMES = [
  { value: '0 0 * * * *', label: 'Every hour' },
  { value: '0 0 */6 * * *', label: 'Every 6 hours' },
  { value: '0 0 6 * * *', label: 'Every day at 06:00 UTC' },
  { value: '0 0 6 * * MON', label: 'Every Monday at 06:00 UTC' },
];
/** How the last check ended. */
const ENDED: Record<NonNullable<Schedule['lastOutcome']>, { tone: Tone; label: string }> = {
  STARTED: { tone: 'plain', label: 'Started, no result yet' },
  FAILED: { tone: 'bad', label: 'Did not finish' },
  NONE: { tone: 'ok', label: 'No drift' },
  IMPROVED: { tone: 'ok', label: 'Improved' },
  DROPPED: { tone: 'bad', label: 'Dropped' },
  INCONCLUSIVE: { tone: 'warn', label: 'Could not tell' },
};

const DELIVERY: Record<NonNullable<Alert['delivery']>, { tone: Tone; label: string }> = {
  SENT: { tone: 'ok', label: 'Sent' },
  REFUSED: { tone: 'bad', label: 'Not allowed' },
  FAILED: { tone: 'bad', label: 'Not delivered' },
  NONE: { tone: 'plain', label: 'No webhook' },
};

function Delivery({ a }: { a: Alert }) {
  if (!a.delivery) return <>Not recorded</>;
  const d = DELIVERY[a.delivery];
  return (
    <>
      <Chip tone={d.tone}>{d.label}</Chip>
      {a.deliveryDetail && a.delivery !== 'SENT' ? <span className="under wrap">{a.deliveryDetail}</span> : null}
    </>
  );
}

function LastRun({ s }: { s: Schedule }) {
  const end = s.lastOutcome ? ENDED[s.lastOutcome] : null;
  return (
    <>
      <span className="nowrap">{when(s.lastRunAt)}</span>
      {end ? (
        <span className="under">
          <Chip tone={end.tone}>{end.label}</Chip>
        </span>
      ) : null}
      {s.lastError ? <span className="under wrap">{s.lastError}</span> : null}
    </>
  );
}

const timeOf = (cron: string) => TIMES.find((t) => t.value === cron)?.label ?? cron;

export function DriftPage() {
  const { can } = useSession();
  const alerts = useQuery(q.alerts);
  const schedules = useQuery(q.schedules);
  const [editing, setEditing] = useState<Schedule | 'new' | null>(null);
  return (
    <Page
      title="Drift"
      lede="Models change behind the same name. Scheduled checks rerun a suite on an agent you have not touched, and alert you when results drop by more than noise, or when too many cases errored to tell."
      crumbs={[{ label: 'Drift' }]}
      actions={
        can('EDITOR') && !editing ? (
          <Button variant="primary" onClick={() => setEditing('new')}>
            Schedule a check
          </Button>
        ) : null
      }
    >
      {editing ? (
        <ScheduleForm
          key={editing === 'new' ? '' : editing.name}
          initial={editing === 'new' ? null : editing}
          onClose={() => setEditing(null)}
        />
      ) : null}
      <Loaded query={alerts} what="alerts">
        {(rows) => (
          <Card title="Alerts" flush>
            {rows.length ? (
              <Table
                caption="Alerts"
                rows={rows}
                rowKey={(a) => a.id}
                columns={[
                  {
                    head: 'What happened',
                    cell: (a) => <span className="wrap">{headline(a.headline)}</span>,
                  },
                  {
                    head: 'Cause',
                    cell: (a) => {
                      const s = SOURCE[a.label ?? ''];
                      return s ? (
                        <Chip tone={wasRise(a.headline) ? 'ok' : s.tone}>{s.label}</Chip>
                      ) : (
                        (a.label ?? 'Not known, the check could not tell')
                      );
                    },
                  },
                  { head: 'Check', cell: (a) => a.scheduleName ?? 'Run by hand' },
                  { head: 'When', cell: (a) => <span className="nowrap">{when(a.createdAt)}</span> },
                  { head: 'Webhook', cell: (a) => <Delivery a={a} /> },
                  {
                    head: 'Actions',
                    quiet: true,
                    cell: (a) =>
                      a.baselineId && a.experimentId ? (
                        <Link to={`/compare?baseline=${a.baselineId}&current=${a.experimentId}`}>See what changed</Link>
                      ) : null,
                  },
                ]}
              />
            ) : (
              <Empty title="No alerts">
                When a scheduled check finds a real drop, or cannot tell, it is listed here.
              </Empty>
            )}
          </Card>
        )}
      </Loaded>
      <Loaded query={schedules} what="scheduled checks">
        {(rows) => <Schedules rows={rows} onEdit={setEditing} />}
      </Loaded>
    </Page>
  );
}

function Schedules({ rows, onEdit }: { rows: Schedule[]; onEdit: (s: Schedule) => void }) {
  const { can } = useSession();
  const client = useQueryClient();
  const run = useMutation({
    mutationFn: (name: string) => ok(api.POST('/api/v1/schedules/{name}/run', { params: { path: { name } } })),
    onSettled: () =>
      Promise.all(
        ['alerts', 'schedules', 'experiments'].map((k) => client.invalidateQueries({ queryKey: [k], exact: true })),
      ),
  });
  return (
    <Card title="Scheduled checks" flush>
      {rows.length ? (
        <Table
          caption="Scheduled checks"
          rows={rows}
          rowKey={(s) => s.name}
          columns={[
            {
              head: 'Check',
              cell: (s) => (
                <>
                  <span className="strong">{s.name}</span>
                  <span className="mono under">{s.configPath}</span>
                </>
              ),
            },
            { head: 'Compared with', cell: (s) => s.baseline },
            {
              head: 'Runs',
              cell: (s) => (
                <>
                  {timeOf(s.cron)}
                  {s.nextRunAt ? <span className="under nowrap">Next: {when(s.nextRunAt)}</span> : null}
                </>
              ),
            },
            { head: 'Last run', cell: (s) => <LastRun s={s} /> },
            { head: 'State', cell: (s) => (s.enabled ? <Chip tone="ok">On</Chip> : <Chip>Off</Chip>) },
            {
              head: 'Actions',
              quiet: true,
              cell: (s) =>
                can('EDITOR') ? (
                  <span className="actions">
                    <Button small aria-label={`Edit ${s.name}`} onClick={() => onEdit(s)}>
                      Edit
                    </Button>
                    <Button
                      small
                      aria-label={`Run ${s.name} now`}
                      busy={run.isPending && run.variables === s.name}
                      disabled={run.isPending}
                      onClick={() => run.mutate(s.name)}
                    >
                      {run.isPending && run.variables === s.name ? 'Running' : 'Run now'}
                    </Button>
                  </span>
                ) : null,
            },
          ]}
        />
      ) : (
        <Empty title="No scheduled checks">
          Set a baseline on a run you trust, then schedule the same suite against it.
        </Empty>
      )}
      {run.error || run.data ? (
        <div className="card-note">
          <ErrorNotice error={run.error} title="The check did not finish" />
          {run.data ? (
            <Verdict c={run.data}>
              {run.data.flipped.length ? <p>{plural(run.data.flipped.length, 'case')} got worse.</p> : null}
              <Link to={`/evals/${run.data.experimentId}`}>Open the run</Link>
            </Verdict>
          ) : null}
        </div>
      ) : null}
    </Card>
  );
}

function ScheduleForm({ initial, onClose }: { initial: Schedule | null; onClose: () => void }) {
  const client = useQueryClient();
  const configs = useQuery(q.configs);
  const baselines = useQuery(q.baselines);
  const [name, setName] = useState(initial?.name ?? '');
  const [configPath, setConfig] = useState(initial?.configPath ?? '');
  const [baseline, setBaseline] = useState(initial?.baseline ?? '');
  const [cron, setCron] = useState(initial?.cron ?? '0 0 6 * * *');
  const [webhookUrl, setWebhook] = useState(initial?.webhookUrl ?? '');
  const [enabled, setEnabled] = useState(initial?.enabled ?? true);
  const save = useMutation({
    mutationFn: () =>
      ok(
        api.PUT('/api/v1/schedules/{name}', {
          params: { path: { name: name.trim() } },
          body: { configPath, baseline, cron, webhookUrl: webhookUrl.trim(), enabled },
        }),
      ),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: ['schedules'] });
      onClose();
    },
  });
  const custom = !TIMES.some((t) => t.value === cron);
  const [own, setOwn] = useState(custom);
  if (baselines.data && !baselines.data.length)
    return (
      <Card title="Schedule a check">
        <Empty
          title="Set a baseline first"
          action={
            <span className="actions">
              <Link to="/evals" className="btn btn-primary">
                Choose a run
              </Link>
              <Button onClick={onClose}>Close</Button>
            </span>
          }
        >
          A check compares new results with a run you trust. Open that run and use it as a baseline.
        </Empty>
      </Card>
    );
  const pick = { value: '', label: 'Choose one' };
  return (
    <Card title={initial ? `Edit ${initial.name}` : 'Schedule a check'}>
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate();
        }}
      >
        <div className="grid-2">
          <TextField
            label="Name"
            value={name}
            onChange={setName}
            readOnly={initial !== null}
            placeholder="nightly-retail"
          />
          <Select
            label="Suite"
            value={configPath}
            onChange={setConfig}
            options={[pick, ...(configs.data ?? []).map((c) => ({ value: c.path, label: `${c.name} (${c.path})` }))]}
          />
          <Select
            label="Compare with baseline"
            value={baseline}
            onChange={setBaseline}
            options={[pick, ...(baselines.data ?? []).map((b) => ({ value: b.name, label: b.name }))]}
          />
          <Select
            label="How often"
            value={own ? 'own' : cron}
            onChange={(v) => {
              setOwn(v === 'own');
              if (v !== 'own') setCron(v);
            }}
            options={[...TIMES, { value: 'own', label: 'Another schedule' }]}
          />
          {own ? (
            <TextField
              label="Cron expression"
              mono
              value={cron}
              onChange={setCron}
              hint="Six fields: second, minute, hour, day, month, weekday. Times are in UTC."
            />
          ) : null}
          <TextField
            label="Webhook for alerts (optional)"
            type="url"
            value={webhookUrl}
            onChange={setWebhook}
            placeholder="https://hooks.example.com/alerts"
            hint={
              initial?.webhookUrl && webhookUrl === initial.webhookUrl
                ? 'The rest of the address is hidden. Leave it to keep the webhook, clear it to remove it, or enter a new address.'
                : 'Gets a POST with each alert. The server only sends to hosts listed in AGENTS_ALERT_HOSTS.'
            }
          />
        </div>
        <Toggle label="On" checked={enabled} onChange={setEnabled} />
        <div className="actions">
          <Button
            type="submit"
            variant="primary"
            busy={save.isPending}
            disabled={!name.trim() || !configPath || !baseline || !cron.trim()}
          >
            {save.isPending ? 'Saving' : 'Save check'}
          </Button>
          <Button onClick={onClose}>Cancel</Button>
        </div>
        <ErrorNotice error={save.error} title="The check was not saved" />
      </form>
    </Card>
  );
}
