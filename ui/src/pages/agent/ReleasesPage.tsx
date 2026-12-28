import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ApiError, message, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { PublishResult, ReleaseView } from '../../api/types';
import { useSession } from '../../app/session';
import {
  Button,
  Card,
  Chip,
  Empty,
  ErrorNotice,
  Facts,
  Loaded,
  Notice,
  Select,
  Table,
  TextField,
  type Tone,
} from '../../components/ui';
import { when } from '../../lib/format';
import { AgentPage, useAgent } from './workspace';

const ACTION: Record<string, { label: string; tone: Tone }> = {
  publish: { label: 'Passed the gate', tone: 'ok' },
  rollback: { label: 'Rolled back', tone: 'warn' },
  force: { label: 'Forced, gate skipped', tone: 'bad' },
};

/** Runs the suite against one version and publishes it if the gate passes. A block (409) is an answer, not an error. */
async function publish(name: string, version: string, config: string, baseline: string): Promise<PublishResult> {
  let res;
  try {
    res = await api.POST('/api/v1/agents/{name}/publish', {
      params: { path: { name } },
      body: { version, config, baseline: baseline || null },
    });
  } catch {
    throw new ApiError(0, 'Could not reach the server. Check your connection and try again.');
  }
  if (res.response.status === 409) return res.error as unknown as PublishResult;
  if (!res.response.ok) throw new ApiError(res.response.status, message(res.response.status, res.error));
  return res.data as PublishResult;
}

export function ReleasesPage() {
  const { name, saved } = useAgent();
  const releases = useQuery(q.releases(name));
  return (
    <AgentPage
      title="Releases"
      lede="Callers who name no version get the live one. A version goes live only after its eval suite passes on that exact version."
    >
      {!saved ? (
        <Empty title="Save the agent first">Only saved versions can be published.</Empty>
      ) : (
        <Loaded query={releases} what="releases">
          {(r) => (
            <>
              <Card title="Live version">
                {r.liveVersion ? (
                  <Facts
                    items={[
                      [
                        'Live',
                        <Chip key="v" tone="ok">
                          Version {r.liveVersion}
                        </Chip>,
                      ],
                      ['Since', when(r.history[0]?.createdAt)],
                      ['How', r.history[0] ? (ACTION[r.history[0].action]?.label ?? r.history[0].action) : ''],
                    ]}
                  />
                ) : (
                  <Notice tone="warn" title="Nothing is published yet">
                    Until you publish a version, callers get the newest saved one, version {saved}.
                  </Notice>
                )}
              </Card>
              <PublishCard live={r.liveVersion ?? null} />
              <ForceCard live={r.liveVersion ?? null} />
              <History rows={r.history} live={r.liveVersion ?? null} />
            </>
          )}
        </Loaded>
      )}
    </AgentPage>
  );
}

function PublishCard({ live }: { live: string | null }) {
  const { name, versions, saved } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const configs = useQuery(q.configs);
  const baselines = useQuery(q.baselines);
  const [version, setVersion] = useState(saved ?? '');
  const [config, setConfig] = useState('');
  const [baseline, setBaseline] = useState('');
  const run = useMutation({
    mutationFn: () => publish(name, version, config, baseline),
    onSettled: () => {
      void client.invalidateQueries({ queryKey: ['releases', name] });
      void client.invalidateQueries({ queryKey: ['experiments'] });
    },
  });
  if (!can('EDITOR')) return null;
  const suites = (configs.data ?? []).filter((c) => c.agent === name);
  const chosen = config || suites[0]?.path || '';
  const result = run.data;
  return (
    <Card
      title="Publish a version"
      hint="This runs the suite against the version you pick, then checks the gate: pass rate, gating scorers, no injection breach, and no significant drop against the baseline if you pick one."
    >
      {configs.isSuccess && !suites.length ? (
        <Notice tone="warn" title="This agent has no eval suite">
          Add one under <Link to={`/agents/${name}/evals`}>Evals</Link> first. A version can only go live after it
          passes one.
        </Notice>
      ) : (
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            if (!config && chosen) setConfig(chosen);
            run.mutate();
          }}
        >
          <div className="split-even">
            <Select
              label="Version"
              value={version}
              onChange={setVersion}
              options={versions.map((v) => ({
                value: v.version,
                label: v.version === live ? `${v.version} (live)` : v.version,
              }))}
            />
            <Select
              label="Eval suite"
              value={chosen}
              onChange={setConfig}
              options={suites.map((c) => ({ value: c.path, label: c.name }))}
            />
          </div>
          <Select
            label="Compare with a baseline (optional)"
            value={baseline}
            onChange={setBaseline}
            options={[
              { value: '', label: 'No baseline' },
              ...(baselines.data ?? []).map((b) => ({ value: b.name, label: b.name })),
            ]}
          />
          <div>
            <Button variant="primary" type="submit" busy={run.isPending} disabled={!version || !chosen}>
              {run.isPending ? 'Running the suite' : `Run the gate and publish ${version}`}
            </Button>
          </div>
        </form>
      )}
      <ErrorNotice error={run.error} title="The version was not published" />
      {result ? (
        result.published ? (
          <Notice tone="ok" title={`Version ${result.version} is live`}>
            It passed on <Link to={`/evals/${result.experimentId}`}>this eval run</Link>.
          </Notice>
        ) : (
          <Notice tone="bad" title={`Version ${result.version} was not published`}>
            <ul>
              {result.reasons.map((r) => (
                <li key={r}>{r}</li>
              ))}
            </ul>
            <Link to={`/evals/${result.experimentId}`}>See the eval run</Link>
          </Notice>
        )
      ) : null}
    </Card>
  );
}

function History({ rows, live }: { rows: ReleaseView[]; live: string | null }) {
  const { name } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const [note, setNote] = useState('');
  const back = useMutation({
    mutationFn: (version: string) =>
      ok(
        api.POST('/api/v1/agents/{name}/rollback', {
          params: { path: { name } },
          body: { version, note: note || null },
        }),
      ),
    onSuccess: () => setNote(''),
    onSettled: () => client.invalidateQueries({ queryKey: ['releases', name] }),
  });
  const passed = new Set(rows.filter((r) => r.action !== 'rollback').map((r) => r.version));
  return (
    <Card title="History" hint="Newest first. Rollback returns to a version that was published before.">
      {rows.length ? (
        <>
          {can('EDITOR') && passed.size > 1 ? (
            <div className="stack">
              <TextField label="Reason for a rollback (optional)" value={note} onChange={setNote} />
            </div>
          ) : null}
          <ErrorNotice error={back.error} title="The rollback did not happen" />
          <Table
            rows={rows}
            rowKey={(r) => String(r.seq)}
            caption="Release history"
            columns={[
              { head: 'Version', cell: (r) => r.version },
              {
                head: 'What happened',
                cell: (r) => (
                  <Chip tone={ACTION[r.action]?.tone ?? 'plain'}>{ACTION[r.action]?.label ?? r.action}</Chip>
                ),
              },
              {
                head: 'Eval run',
                cell: (r) => (r.experimentId ? <Link to={`/evals/${r.experimentId}`}>{r.experimentId}</Link> : 'None'),
              },
              { head: 'By', cell: (r) => r.actor },
              { head: 'When', cell: (r) => when(r.createdAt) },
              { head: 'Note', cell: (r) => r.note ?? '' },
              {
                head: 'Actions',
                quiet: true,
                cell: (r) =>
                  can('EDITOR') && r.version !== live && r.action !== 'rollback' ? (
                    <Button
                      small
                      busy={back.isPending && back.variables === r.version}
                      onClick={() => back.mutate(r.version)}
                    >
                      Roll back to {r.version}
                    </Button>
                  ) : null,
              },
            ]}
          />
        </>
      ) : (
        <Empty title="No releases yet">Publish a version to start the history.</Empty>
      )}
    </Card>
  );
}

/** Admins only: puts a version live without the gate, for an emergency. The reason is kept in the history and audit log. */
function ForceCard({ live }: { live: string | null }) {
  const { name, versions, saved } = useAgent();
  const { can } = useSession();
  const client = useQueryClient();
  const [version, setVersion] = useState(saved ?? '');
  const [note, setNote] = useState('');
  const force = useMutation({
    mutationFn: () =>
      ok(api.POST('/api/v1/agents/{name}/force-publish', { params: { path: { name } }, body: { version, note } })),
    onSuccess: () => setNote(''),
    onSettled: () => client.invalidateQueries({ queryKey: ['releases', name] }),
  });
  if (!can('ADMIN')) return null;
  return (
    <Card
      title="Publish without the gate"
      hint="For emergencies only. The reason goes into the history and the audit log."
    >
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          force.mutate();
        }}
      >
        <div className="split-even">
          <Select
            label="Version to force live"
            value={version}
            onChange={setVersion}
            options={versions.map((v) => ({
              value: v.version,
              label: v.version === live ? `${v.version} (live)` : v.version,
            }))}
          />
          <TextField label="Reason" value={note} onChange={setNote} />
        </div>
        <div>
          <Button type="submit" busy={force.isPending} disabled={!version || !note.trim()}>
            Force {version} live
          </Button>
        </div>
      </form>
      <ErrorNotice error={force.error} title="The version was not published" />
    </Card>
  );
}
