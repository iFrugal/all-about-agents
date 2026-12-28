import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { q } from '../../api/queries';
import { ConfigsCard, RunsTable, UnfinishedRuns } from '../../components/EvalRuns';
import { Page } from '../../components/Page';
import { TrendChart } from '../../components/TrendChart';
import { ButtonLink, Card, Empty, Loaded, Select } from '../../components/ui';
import { useSession } from '../../app/session';
import { plural } from '../../lib/format';

const RECENT = 40;

export function EvalsPage() {
  const experiments = useQuery(q.experiments);
  const configs = useQuery(q.configs);
  const { can } = useSession();
  const [suite, setSuite] = useState<string | null>(null);
  return (
    <Page
      title="Eval runs"
      lede="Each run tests an agent against a set of cases you have already judged. Open one to see which cases failed and why."
      crumbs={[{ label: 'Eval runs' }]}
      actions={
        can('ADMIN') ? (
          <ButtonLink to="/suites/new" small>
            New suite
          </ButtonLink>
        ) : null
      }
    >
      <Loaded query={experiments} what="eval runs">
        {(rows) => {
          const names = [...new Set(rows.map((r) => r.name))];
          const chosen = suite ?? names[0] ?? '';
          const runs = rows.filter((r) => r.name === chosen);
          const trend = runs.slice(0, RECENT).reverse();
          return rows.length ? (
            <Card title="Runs" hint={`The newest ${plural(rows.length, 'run')} across all suites.`} flush>
              <div className="card-note">
                <div className="narrow">
                  <Select
                    label="Suite"
                    value={chosen}
                    onChange={setSuite}
                    options={names.map((n) => ({ value: n, label: n }))}
                  />
                </div>
                {trend.length > 1 ? (
                  <TrendChart
                    key={chosen}
                    label={`Pass rate of ${chosen}`}
                    points={trend.map((r) => ({ id: r.id, at: r.startedAt, value: r.passRate, ok: r.passed }))}
                  />
                ) : null}
              </div>
              <RunsTable oneSuite rows={runs} caption={`Runs of ${chosen}`} />
            </Card>
          ) : (
            <Empty title="No eval runs yet">
              Run a suite below, or run one from CI with the command line tool. Results show up here either way.
            </Empty>
          );
        }}
      </Loaded>
      <UnfinishedRuns />
      <Loaded query={configs} what="eval suites">
        {(rows) =>
          rows.length ? (
            <ConfigsCard configs={rows} title="Suites" hint="Read from the server's workspace." />
          ) : (
            <Empty title="No suites in the workspace">
              A suite is a YAML file that names a dataset, a target and its scorers. Add one to the workspace folder and
              it appears here.
            </Empty>
          )
        }
      </Loaded>
    </Page>
  );
}
