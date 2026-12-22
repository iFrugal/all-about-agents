import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { api, ok } from '../api/client';
import type { Approval } from '../api/types';
import { useSession } from '../app/session';
import { Button, Chip, Code, ErrorNotice, Facts, TextField, type Tone } from './ui';
import { when } from '../lib/format';

const SIDE_EFFECT: Record<string, { tone: Tone; label: string }> = {
  read: { tone: 'plain', label: 'Reads data' },
  write: { tone: 'warn', label: 'Changes data' },
  external: { tone: 'warn', label: 'Reaches outside' },
  irreversible: { tone: 'bad', label: 'Cannot be undone' },
};

export function SideEffectChip({ value }: { value: string }) {
  const s = SIDE_EFFECT[value] ?? { tone: 'plain' as const, label: value };
  return <Chip tone={s.tone}>{s.label}</Chip>;
}

const STATUS: Record<string, { tone: Tone; label: string }> = {
  pending: { tone: 'warn', label: 'Waiting' },
  approved: { tone: 'ok', label: 'Approved' },
  denied: { tone: 'bad', label: 'Denied' },
  expired: { tone: 'plain', label: 'Expired' },
  cancelled: { tone: 'plain', label: 'Withdrawn' },
};

export function ApprovalStatus({ value }: { value: string }) {
  const s = STATUS[value] ?? { tone: 'plain' as const, label: value };
  return <Chip tone={s.tone}>{s.label}</Chip>;
}

/** Arguments are untrusted model output with secrets removed: shown as text, pretty when they are JSON. */
export function argumentsText(raw: string | null): string {
  if (!raw) return '{}';
  try {
    return JSON.stringify(JSON.parse(raw), null, 2);
  } catch {
    return raw;
  }
}

/** Approve or deny one request. The server decides who may; a refusal is shown as it comes back. */
export function DecideButtons({ id, onDone }: { id: string; onDone?: () => void }) {
  const { can } = useSession();
  const client = useQueryClient();
  const [note, setNote] = useState('');
  const decide = useMutation({
    mutationFn: (approve: boolean) =>
      ok(
        approve
          ? api.POST('/api/v1/approvals/{id}/approve', {
              params: { path: { id } },
              body: { note: note.trim() || null },
            })
          : api.POST('/api/v1/approvals/{id}/deny', { params: { path: { id } }, body: { note: note.trim() || null } }),
      ),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: ['approvals'] });
      await client.invalidateQueries({ queryKey: ['agentRuns'] });
      onDone?.();
    },
  });
  if (!can('EDITOR')) return <p className="hint">Someone with the editor role decides this.</p>;
  return (
    <div className="stack">
      <TextField label="Note (optional)" value={note} onChange={setNote} placeholder="Customer confirmed by phone." />
      <div className="actions">
        <Button
          variant="primary"
          busy={decide.isPending && decide.variables}
          disabled={decide.isPending || decide.isSuccess}
          onClick={() => decide.mutate(true)}
        >
          Approve
        </Button>
        <Button
          busy={decide.isPending && !decide.variables}
          disabled={decide.isPending || decide.isSuccess}
          onClick={() => decide.mutate(false)}
        >
          Deny
        </Button>
      </div>
      <ErrorNotice error={decide.error} title="The decision was not recorded" />
    </div>
  );
}

/** One request with everything a person needs to decide it. */
export function ApprovalDetail({ a }: { a: Approval }) {
  return (
    <div className="stack">
      <Facts
        items={[
          ['Tool', <span className="mono">{a.tool}</span>],
          ['Effect', <SideEffectChip value={a.sideEffect} />],
          ['Why it waits', a.reason ?? 'The tool needs approval'],
          ['Agent', a.agent ?? 'Unknown'],
          ['Run', a.runId ? <span className="mono">{a.runId}</span> : 'None'],
          ['Started by', a.requestedBy ?? 'Unknown'],
          ['Asked', when(a.requestedAt)],
          [
            a.status === 'pending' ? 'Denied unless decided by' : 'Decided',
            a.status === 'pending' ? when(a.expiresAt) : when(a.decidedAt),
          ],
          ...(a.decidedBy ? [['Decided by', a.decidedBy] as [string, string]] : []),
          ...(a.note ? [['Note', a.note] as [string, string]] : []),
        ]}
      />
      <Code light label="Arguments">
        {argumentsText(a.arguments)}
      </Code>
    </div>
  );
}

export function agentLink(a: Approval) {
  const name = a.agent?.split('@')[0];
  return name ? <Link to={`/agents/${encodeURIComponent(name)}/runs`}>{a.agent}</Link> : 'Unknown';
}
