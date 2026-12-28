import { useQuery } from '@tanstack/react-query';
import { q } from '../../api/queries';
import type { UsageDay } from '../../api/types';
import { Page } from '../../components/Page';
import { Card, Empty, Loaded, Notice, Stats, Table } from '../../components/ui';
import { cost, count, dayOf, money, plural } from '../../lib/format';

const sum = (days: UsageDay[], key: 'runs' | 'agentCalls' | 'costUsd') => days.reduce((n, d) => n + d[key], 0);

/** What the daily limit is about: every case an eval ran, and every call to an agent from outside. */
const calls = (d: UsageDay) => d.caseRuns + d.agentCalls;

export function UsagePage() {
  const usage = useQuery(q.usage);
  return (
    <Page
      title="Usage"
      lede="Eval runs, agent calls, tokens and cost over the last 30 days, by UTC day. A case run is one case of an eval; an agent call is one made outside evals."
      crumbs={[{ label: 'Usage' }]}
    >
      <Loaded query={usage} what="usage">
        {({ days, limits }) => {
          const today = days.find((d) => d.usageDay.slice(0, 10) === new Date().toISOString().slice(0, 10));
          const most = Math.max(...days.map((d) => d.caseRuns), 1);
          const limit = (n: number, show: (n: number) => string) =>
            n > 0 ? `Limit ${show(n)} a day` : 'No daily limit';
          return (
            <>
              <Stats
                items={[
                  {
                    label: 'Case runs and agent calls today',
                    value: count(today ? calls(today) : 0),
                    note: limit(limits.caseRunsPerDay, count),
                  },
                  {
                    label: 'Cost today',
                    value: cost(today?.costUsd ?? 0, today?.costUnknown ?? false),
                    note: limit(limits.costUsdPerDay, money),
                  },
                  {
                    label: 'Eval runs, 30 days',
                    value: count(sum(days, 'runs')),
                    note: `and ${plural(sum(days, 'agentCalls'), 'agent call')}`,
                  },
                  {
                    label: 'Cost, 30 days',
                    value: cost(
                      sum(days, 'costUsd'),
                      days.some((d) => d.costUnknown),
                    ),
                  },
                ]}
              />
              {limits.costUsdPerDay > 0 && today?.costUnknown ? (
                <Notice tone="warn" title="The daily cost limit does not count every call">
                  Some calls today used a model that has no price, so their cost is not known and cannot reach the
                  limit. Add the price to the provider in providers.yaml.
                </Notice>
              ) : null}
              {days.length ? (
                <Card title="By day" flush>
                  <Table
                    caption="Usage by day"
                    rows={[...days].sort((a, b) => b.usageDay.localeCompare(a.usageDay))}
                    rowKey={(d) => d.usageDay}
                    columns={[
                      { head: 'Day', cell: (d) => dayOf(d.usageDay) },
                      {
                        head: 'Case runs',
                        cell: (d) => (
                          <span className="meter">
                            <span className="num">{count(d.caseRuns)}</span>
                            <span
                              className="meter-bar"
                              style={{ width: `${(d.caseRuns / most) * 100}%` }}
                              aria-hidden
                            />
                          </span>
                        ),
                      },
                      { head: 'Eval runs', num: true, cell: (d) => count(d.runs) },
                      { head: 'Agent calls', num: true, cell: (d) => count(d.agentCalls) },
                      { head: 'Tokens in', num: true, cell: (d) => count(d.inputTokens) },
                      { head: 'Tokens out', num: true, cell: (d) => count(d.outputTokens) },
                      { head: 'Cost', num: true, cell: (d) => cost(d.costUsd, d.costUnknown) },
                    ]}
                  />
                </Card>
              ) : (
                <Empty title="Nothing used yet">Each day with an eval run or an agent call gets a line here.</Empty>
              )}
            </>
          );
        }}
      </Loaded>
    </Page>
  );
}
