import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { q } from '../../api/queries';
import type { Approval } from '../../api/types';
import {
  agentLink,
  ApprovalDetail,
  ApprovalStatus,
  argumentsText,
  DecideButtons,
  SideEffectChip,
} from '../../components/Approvals';
import { Page } from '../../components/Page';
import { Card, Chip, Empty, Loaded, Segmented, Table } from '../../components/ui';
import { plural, when } from '../../lib/format';

export function ApprovalsPage() {
  const [status, setStatus] = useState<'pending' | 'all'>('pending');
  const items = useQuery(q.approvals(status));
  const pending = useQuery(q.approvals('pending'));
  return (
    <Page
      title="Approvals"
      lede="Tool calls that change things wait here for a person. The run stays paused until someone approves or denies; anything not approved in time is denied."
      crumbs={[{ label: 'Approvals' }]}
      status={
        pending.data ? (
          <Chip tone={pending.data.length ? 'warn' : 'plain'}>{plural(pending.data.length, 'waiting', 'waiting')}</Chip>
        ) : null
      }
    >
      <div>
        <Segmented
          label="Requests to show"
          value={status}
          onChange={setStatus}
          options={[
            { value: 'pending', label: 'Waiting' },
            { value: 'all', label: 'History' },
          ]}
        />
      </div>
      <Loaded query={items} what="approvals">
        {(rows) =>
          status === 'pending' ? (
            rows.length ? (
              <div className="stack-lg">
                {rows.map((a) => (
                  <PendingCard key={a.id} a={a} />
                ))}
              </div>
            ) : (
              <Empty title="Nothing is waiting">
                When an agent wants to use a tool that needs approval, the request appears here and the run pauses.
              </Empty>
            )
          ) : rows.length ? (
            <Card flush>
              <History rows={rows} />
            </Card>
          ) : (
            <Empty title="No requests yet">Decisions on tool calls are kept here.</Empty>
          )
        }
      </Loaded>
    </Page>
  );
}

function PendingCard({ a }: { a: Approval }) {
  return (
    <Card
      title={
        <>
          <span className="mono">{a.tool}</span> for {agentLink(a)}
        </>
      }
      hint={`Asked ${when(a.requestedAt)}. Denied unless decided by ${when(a.expiresAt)}.`}
      actions={<SideEffectChip value={a.sideEffect} />}
    >
      <div className="split-even">
        <ApprovalDetail a={a} />
        <DecideButtons id={a.id} />
      </div>
    </Card>
  );
}

function History({ rows }: { rows: Approval[] }) {
  return (
    <Table
      caption="Approval requests"
      rows={rows}
      rowKey={(a) => a.id}
      columns={[
        { head: 'Asked', cell: (a) => when(a.requestedAt) },
        { head: 'Tool', cell: (a) => <span className="mono">{a.tool}</span> },
        { head: 'Agent', cell: (a) => agentLink(a) },
        { head: 'Effect', cell: (a) => <SideEffectChip value={a.sideEffect} /> },
        { head: 'Outcome', cell: (a) => <ApprovalStatus value={a.status} /> },
        { head: 'By', cell: (a) => a.decidedBy ?? (a.status === 'pending' ? 'Not yet' : 'No one') },
        {
          head: 'Arguments',
          cell: (a) => <span className="mono clip">{argumentsText(a.arguments).replace(/\s+/g, ' ')}</span>,
        },
      ]}
    />
  );
}
