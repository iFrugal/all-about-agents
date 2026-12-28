import { useQuery } from '@tanstack/react-query';
import { useSearchParams } from 'react-router';
import { q } from '../../api/queries';
import type { CaseDelta, Comparison, ExperimentRow } from '../../api/types';
import { Page } from '../../components/Page';
import { Verdict } from '../../components/Verdict';
import { Card, Chip, Empty, Facts, Loaded, Select, Table } from '../../components/ui';
import { pct, plural, points, when } from '../../lib/format';

const CAUSE = {
  INTERNAL: 'Something on your side changed: the agent, its prompt, its tools or the test itself.',
  JUDGE: 'The judge changed, not the agent. Re-check the judge before you trust the difference.',
  EXTERNAL: 'Nothing changed on your side. The model provider or another outside service behaves differently.',
} as const;

export function ComparePage() {
  const [params, setParams] = useSearchParams();
  const experiments = useQuery(q.experiments);
  const rows = experiments.data ?? [];
  const current =
    params.get('current') ?? rows.find((r) => rows.some((o) => o !== r && o.name === r.name))?.id ?? rows[0]?.id ?? '';
  const name = rows.find((r) => r.id === current)?.name;
  const baseline = params.get('baseline') ?? rows.find((r) => r.name === name && r.id !== current)?.id ?? '';
  const result = useQuery(q.compare(baseline, current));
  const set = (key: string, value: string) =>
    setParams({ baseline, current, [key]: value }, { replace: true, preventScrollReset: true });
  const options = (chosen: string) => {
    const label = (r: ExperimentRow) => `${r.name}, ${when(r.startedAt)}, ${pct(r.passRate)}`;
    const list = rows.map((r) => ({ value: r.id, label: label(r) }));
    if (chosen && !rows.some((r) => r.id === chosen)) list.push({ value: chosen, label: chosen });
    if (!chosen) list.unshift({ value: '', label: 'Choose a run' });
    return list;
  };
  return (
    <Page
      title="Compare"
      lede="Put two runs side by side. You see which cases changed, whether the difference is more than noise, and which side it came from."
      crumbs={[{ label: 'Compare' }]}
    >
      <Loaded query={experiments} what="eval runs">
        {() =>
          rows.length < 2 ? (
            <Empty title="Two runs are needed">Run the same suite twice, then compare the results here.</Empty>
          ) : (
            <>
              <div className="grid-2">
                <Select
                  label="Before"
                  value={baseline}
                  onChange={(v) => set('baseline', v)}
                  options={options(baseline)}
                />
                <Select label="After" value={current} onChange={(v) => set('current', v)} options={options(current)} />
              </div>
              {baseline === current ? (
                <Empty title="Both sides are the same run">Choose a different run on one side.</Empty>
              ) : baseline && current ? (
                <Loaded query={result} what="the comparison">
                  {(c) => <Result c={c} />}
                </Loaded>
              ) : (
                <Empty title="Choose a run on each side">Pick two runs of the same suite for a fair comparison.</Empty>
              )}
            </>
          )
        }
      </Loaded>
    </Page>
  );
}

function Result({ c }: { c: Comparison }) {
  const cause = c.attribution;
  const evidence = [...cause.internalChanges, ...cause.judgeChanges, ...cause.externalEvidence];
  const drifted = c.dependencyDrift.filter((t) => t.changedResults > 0);
  const scorers = Object.entries(c.scorerDeltas).sort((a, b) => a[1] - b[1]);
  return (
    <>
      <Verdict c={c} />
      {c.alert || c.verdict === 'IMPROVED' || evidence.length ? (
        <Card title="Where the difference comes from">
          <p>{CAUSE[cause.label]}</p>
          {evidence.length ? (
            <ul>
              {evidence.map((e) => (
                <li key={e}>{e}</li>
              ))}
            </ul>
          ) : null}
        </Card>
      ) : null}
      <Changed title="Cases that got worse" rows={c.regressed} none="No case got worse." />
      <Changed title="Cases that got better" rows={c.improved} none="No case got better." />
      {c.errored.length ? (
        <Changed
          title="Cases that errored"
          hint="They have no result on at least one side, so they count neither as better nor as worse."
          rows={c.errored}
        />
      ) : null}
      <div className="split-even">
        <Card title="Change by scorer" flush>
          <Table
            caption="Change in mean score by scorer"
            rows={scorers}
            rowKey={([k]) => k}
            columns={[
              { head: 'Scorer', cell: ([k]) => k },
              { head: 'Change', num: true, cell: ([, v]) => points(v) },
            ]}
          />
        </Card>
        {drifted.length ? (
          <Card title="Tools that answered differently" hint="Same tool, same arguments, different result.">
            {drifted.map((t) => (
              <div key={t.tool}>
                <Facts items={[[t.tool, `${t.changedResults} of ${plural(t.comparedCalls, 'call')} changed`]]} />
                <ul>
                  {t.examples.map((e) => (
                    <li key={e}>{e}</li>
                  ))}
                </ul>
              </div>
            ))}
          </Card>
        ) : null}
      </div>
    </>
  );
}

const rate = (r: number | null) => (r === null ? 'Error' : pct(r, 0));

/** The reason that explains the row, which is on the side that failed or errored. */
const why = (r: CaseDelta) => {
  const before = r.change === 'IMPROVED' || (r.baselineRate === null && r.currentRate !== null);
  return (before ? r.baselineReason : r.currentReason) ?? r.baselineReason ?? '';
};

function Changed({ title, hint, rows, none }: { title: string; hint?: string; rows: CaseDelta[]; none?: string }) {
  return (
    <Card title={title} hint={hint} actions={<Chip>{rows.length}</Chip>} flush>
      {rows.length ? (
        <Table
          caption={title}
          rows={rows}
          rowKey={(r) => r.caseId}
          columns={[
            { head: 'Case', cell: (r) => r.caseId },
            { head: 'Before', num: true, cell: (r) => rate(r.baselineRate) },
            { head: 'After', num: true, cell: (r) => rate(r.currentRate) },
            { head: 'Why', cell: (r) => <span className="wrap">{why(r)}</span> },
          ]}
        />
      ) : (
        <p className="card-note hint">{none}</p>
      )}
    </Card>
  );
}
