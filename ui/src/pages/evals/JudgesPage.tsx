import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { Button, Card, Chip, Empty, ErrorNotice, Loaded, Notice, Select, Table } from '../../components/ui';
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

function Measure() {
  const client = useQueryClient();
  const configs = useQuery(q.configs);
  const judges = (configs.data ?? []).flatMap((c) =>
    c.scorers
      .filter((s) => s.type === 'llm_judge')
      .map((s) => ({ config: c.path, scorer: s.name, label: `${s.name} in ${c.path}` })),
  );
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
