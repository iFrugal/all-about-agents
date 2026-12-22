import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { Page } from '../../components/Page';
import { Button, Card, Empty, ErrorNotice, Facts, Loaded, Notice, Table } from '../../components/ui';
import { plural, when } from '../../lib/format';

export function AuditPage() {
  const audit = useQuery(q.audit);
  return (
    <Page
      title="Audit log"
      lede="Every change to agents, keys, baselines and data. Each entry seals the one before it, so an edited or removed entry shows."
      crumbs={[{ label: 'Audit log' }]}
    >
      <Loaded query={audit} what="the audit log">
        {(a) => (
          <>
            {a.intact ? (
              <Notice tone="ok" title="The log is complete">
                No entry has been changed or removed.
              </Notice>
            ) : (
              <Notice tone="bad" title={`The log was changed at entry ${a.brokenAt}`}>
                Entries from there on cannot be trusted. Compare them with your backups.
              </Notice>
            )}
            <Card title="Entries" flush>
              {a.entries.length ? (
                <Table
                  caption="Audit entries, newest first"
                  rows={a.entries}
                  rowKey={(e) => String(e.seq)}
                  columns={[
                    { head: 'Entry', cell: (e) => e.seq },
                    { head: 'When', cell: (e) => <span className="nowrap">{when(e.createdAt)}</span> },
                    { head: 'Who', cell: (e) => <span className="nowrap">{e.actor}</span> },
                    { head: 'Action', cell: (e) => <span className="mono">{e.action}</span> },
                    { head: 'On', cell: (e) => <span className="mono">{e.target}</span> },
                    { head: 'Details', cell: (e) => <span className="mono wrap">{e.detailJson}</span> },
                  ]}
                />
              ) : (
                <Empty title="Nothing recorded yet" />
              )}
            </Card>
          </>
        )}
      </Loaded>
      <Retention />
    </Page>
  );
}

const kept = (days: number) => (days > 0 ? plural(days, 'day') : 'Forever');

function Retention() {
  const client = useQueryClient();
  const retention = useQuery(q.retention);
  const [asking, setAsking] = useState(false);
  const purge = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/retention/purge')),
    onSuccess: async () => {
      setAsking(false);
      await client.invalidateQueries();
    },
  });
  return (
    <Loaded query={retention} what="retention settings">
      {({ settings, wouldDelete: w }) => {
        const none = w.traces + w.experiments === 0;
        const what = `${plural(w.traces, 'trace')} and ${plural(w.experiments, 'eval run')}`;
        return (
          <Card title="How long data is kept" hint="Set in the server's configuration.">
            <Facts
              items={[
                ['Traces', kept(settings.traceDays)],
                ['Eval runs', kept(settings.experimentDays)],
                ['Past that age now', none ? 'Nothing' : what],
              ]}
            />
            {none ? null : asking ? (
              <>
                <p>This deletes {what} for good.</p>
                <div className="actions">
                  <Button variant="danger" busy={purge.isPending} onClick={() => purge.mutate()}>
                    Delete {what}
                  </Button>
                  <Button onClick={() => setAsking(false)}>Keep them</Button>
                </div>
              </>
            ) : (
              <div>
                <Button onClick={() => setAsking(true)}>Delete old data</Button>
              </div>
            )}
            <ErrorNotice error={purge.error} title="Nothing was deleted" />
            {purge.data ? (
              <Notice
                tone="ok"
                title={`Deleted ${plural(purge.data.traces, 'trace')} and ${plural(purge.data.experiments, 'eval run')}`}
              />
            ) : null}
          </Card>
        );
      }}
    </Loaded>
  );
}
