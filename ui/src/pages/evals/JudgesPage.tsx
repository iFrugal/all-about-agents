import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import {
  Button,
  Card,
  Chip,
  Empty,
  ErrorNotice,
  Loaded,
  Notice,
  NumberField,
  Select,
  Table,
  TextField,
} from '../../components/ui';
import { pct, when } from '../../lib/format';

export function JudgesPage() {
  const { can } = useSession();
  const rows = useQuery(q.calibrations);
  return (
    <Page
      title="Judges"
      lede="An LLM judge only advises until it agrees with people. Once agreement is high enough on enough labels, its verdict can block a release."
      crumbs={[{ label: 'Judges' }]}
    >
      {can('EDITOR') ? <Measure /> : null}
      <Checks />
      <Loaded query={rows} what="judge measurements">
        {(list) => (
          <Card title="Measurements" flush>
            {list.length ? (
              <Table
                caption="Judge measurements"
                rows={list}
                rowKey={(c) => c.judgeKey + c.createdAt}
                columns={[
                  { head: 'Judge', cell: (c) => <span className="mono wrap">{c.judgeKey}</span> },
                  { head: 'Labels', num: true, cell: (c) => c.n },
                  { head: 'Same verdict', num: true, cell: (c) => pct(c.accuracy) },
                  { head: 'Agreement (kappa)', num: true, cell: (c) => c.kappa.toFixed(2) },
                  {
                    head: 'Can block a release',
                    cell: (c) => (c.canGate ? <Chip tone="ok">Yes</Chip> : <Chip tone="warn">Not yet</Chip>),
                  },
                  { head: 'Measured', cell: (c) => when(c.createdAt) },
                ]}
              />
            ) : (
              <Empty title="No judge has been measured">
                Send verdicts from an eval run to review, label them, then measure the judge here.
              </Empty>
            )}
          </Card>
        )}
      </Loaded>
    </Page>
  );
}

function useJudges() {
  const configs = useQuery(q.configs);
  return (configs.data ?? []).flatMap((c) =>
    c.scorers
      .filter((s) => s.type === 'llm_judge')
      .map((s) => ({ config: c.path, scorer: s.name, label: `${s.name} in ${c.path}` })),
  );
}

/** Scheduled rechecks: the judge grades the labeled items again, and a fall in agreement raises a drift alert. */
function Checks() {
  const { can } = useSession();
  const client = useQueryClient();
  const checks = useQuery(q.judgeChecks);
  const judges = useJudges();
  const [name, setName] = useState('nightly-judge-check');
  const [picked, setPicked] = useState('0');
  const [cron, setCron] = useState('0 0 3 * * *');
  const [drop, setDrop] = useState<number | null>(0.1);
  const judge = judges[Number(picked)];
  const save = useMutation({
    mutationFn: () =>
      ok(
        api.PUT('/api/v1/judge-checks/{name}', {
          params: { path: { name } },
          body: {
            config: judge?.config ?? '',
            scorer: judge?.scorer ?? '',
            cron,
            maxDrop: drop,
            webhookUrl: null,
            enabled: true,
          },
        }),
      ),
    onSettled: () => client.invalidateQueries({ queryKey: ['judge-checks'] }),
  });
  const run = useMutation({
    mutationFn: (check: string) =>
      ok(api.POST('/api/v1/judge-checks/{name}/run', { params: { path: { name: check } } })),
    onSettled: () => {
      void client.invalidateQueries({ queryKey: ['judge-checks'] });
      void client.invalidateQueries({ queryKey: ['calibrations'] });
      void client.invalidateQueries({ queryKey: ['alerts'] });
    },
  });
  return (
    <Card
      title="Scheduled checks"
      hint="A judge model can change behind the same name. On a schedule, the judge grades your labeled items again; if agreement falls by more than the allowed drop, a drift alert is raised."
    >
      <Loaded query={checks} what="scheduled checks">
        {(list) =>
          list.length ? (
            <Table
              caption="Scheduled judge checks"
              rows={list}
              rowKey={(c) => c.name}
              columns={[
                { head: 'Check', cell: (c) => c.name },
                { head: 'Judge', cell: (c) => `${c.scorer} in ${c.config}` },
                {
                  head: 'Schedule (UTC)',
                  cell: (c) => (
                    <>
                      <span className="mono">{c.cron}</span>
                      {c.nextRunAt ? <span className="under nowrap">Next: {when(c.nextRunAt)}</span> : null}
                    </>
                  ),
                },
                { head: 'Last run', cell: (c) => when(c.lastRunAt) },
                {
                  head: 'Result',
                  cell: (c) =>
                    c.lastError ? (
                      <>
                        <Chip tone="bad">Did not finish</Chip>
                        <span className="under wrap">{c.lastError}</span>
                      </>
                    ) : c.lastKappa != null ? (
                      `kappa ${c.lastKappa.toFixed(2)}`
                    ) : c.lastRunAt ? (
                      <Chip>Started, no result yet</Chip>
                    ) : (
                      'Not run yet'
                    ),
                },
                {
                  head: 'Actions',
                  quiet: true,
                  cell: (c) =>
                    can('EDITOR') ? (
                      <Button small busy={run.isPending && run.variables === c.name} onClick={() => run.mutate(c.name)}>
                        Run {c.name} now
                      </Button>
                    ) : null,
                },
              ]}
            />
          ) : (
            <Empty title="No scheduled checks">Add one below to recheck a judge every night.</Empty>
          )
        }
      </Loaded>
      <ErrorNotice error={run.error} title="The check did not run" />
      {run.data && run.data.n === 0 ? (
        <Notice tone="warn" title="Nothing to check yet">
          Label some of this judge&apos;s verdicts in Reviews first. The check compares the judge with those labels.
        </Notice>
      ) : run.data ? (
        <Notice tone={run.data.alert ? 'bad' : 'ok'} title={run.data.alert ? 'The judge has drifted' : 'No drift'}>
          {run.data.headline ??
            `Agreement is kappa ${run.data.kappa.toFixed(2)} on ${run.data.n} labels${
              run.data.previousKappa != null ? `, was ${run.data.previousKappa.toFixed(2)}` : ''
            }.`}
        </Notice>
      ) : null}
      {can('EDITOR') && judge ? (
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            save.mutate();
          }}
        >
          <div className="split-even">
            <TextField label="Check name" value={name} onChange={setName} />
            <Select
              label="Judge to check"
              value={picked}
              onChange={setPicked}
              options={judges.map((j, i) => ({ value: String(i), label: j.label }))}
            />
          </div>
          <div className="split-even">
            <TextField
              label="Schedule"
              mono
              value={cron}
              onChange={setCron}
              hint="Six-field cron in UTC. 0 0 3 * * * is every night at 03:00."
            />
            <NumberField
              label="Allowed drop in kappa"
              value={drop}
              onChange={setDrop}
              hint="A larger fall than this, or losing the right to block releases, raises an alert."
            />
          </div>
          <div>
            <Button type="submit" busy={save.isPending} disabled={!name.trim() || !cron.trim()}>
              Save the check
            </Button>
          </div>
          <ErrorNotice error={save.error} title="The check was not saved" />
        </form>
      ) : null}
    </Card>
  );
}

function Measure() {
  const client = useQueryClient();
  const judges = useJudges();
  const [picked, setPicked] = useState('0');
  const judge = judges[Number(picked)];
  const measure = useMutation({
    mutationFn: (recheck: boolean) =>
      ok(
        api.POST('/api/v1/calibrations', {
          body: { config: judge?.config ?? '', scorer: judge?.scorer ?? '', recheck },
        }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: ['calibrations'] }),
  });
  if (!judge) return null;
  const c = measure.data;
  return (
    <Card title="Measure a judge">
      <Select
        label="Judge"
        value={picked}
        onChange={setPicked}
        options={judges.map((j, i) => ({ value: String(i), label: j.label }))}
        hint="Measuring compares its past verdicts with your labels. Asking again runs the judge fresh on the same items, which shows whether its model has changed."
      />
      <div className="actions">
        <Button variant="primary" busy={measure.isPending} onClick={() => measure.mutate(false)}>
          Measure
        </Button>
        <Button busy={measure.isPending} onClick={() => measure.mutate(true)}>
          Ask the judge again
        </Button>
      </div>
      <ErrorNotice error={measure.error} title="The judge was not measured" />
      {c ? (
        <Notice
          tone={c.canGate ? 'ok' : 'warn'}
          title={c.canGate ? 'This judge can block a release' : 'This judge still only advises'}
        >
          It agrees with people on {pct(c.accuracy)} of {c.n} labels (kappa {c.kappa.toFixed(2)}).
        </Notice>
      ) : null}
    </Card>
  );
}
