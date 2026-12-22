import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { Role } from '../../api/types';
import { Page } from '../../components/Page';
import {
  Button,
  Card,
  Chip,
  Code,
  CopyButton,
  Empty,
  ErrorNotice,
  Loaded,
  Notice,
  Select,
  Table,
  TextField,
} from '../../components/ui';
import { when } from '../../lib/format';

const ROLES: { value: Role; label: string }[] = [
  { value: 'VIEWER', label: 'Viewer: see everything except keys and audit' },
  { value: 'REVIEWER', label: 'Reviewer: also label review items' },
  { value: 'EDITOR', label: 'Editor: also change and run agents and evals' },
  { value: 'ADMIN', label: 'Admin: also manage keys and data' },
];

export function KeysPage() {
  const client = useQueryClient();
  const keys = useQuery(q.keys);
  const [name, setName] = useState('');
  const [role, setRole] = useState<Role>('EDITOR');
  const [confirming, setConfirming] = useState<string | null>(null);
  const refresh = () => client.invalidateQueries({ queryKey: ['keys'] });
  const create = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/keys', { body: { name: name.trim(), role } })),
    // Held in this page only, never in the query cache or storage.
    gcTime: 0,
    onSuccess: async () => {
      setName('');
      await refresh();
    },
  });
  const revoke = useMutation({
    mutationFn: (id: string) => ok(api.DELETE('/api/v1/keys/{id}', { params: { path: { id } } })),
    onSuccess: async () => {
      setConfirming(null);
      await refresh();
    },
  });
  return (
    <Page
      title="Access keys"
      lede="Keys let people sign in here and let your services call the API. Give each one its own, with the smallest role that works."
      crumbs={[{ label: 'Access keys' }]}
    >
      <Card title="Create a key">
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            create.mutate();
          }}
        >
          <div className="grid-2">
            <TextField label="Name" value={name} onChange={setName} placeholder="claims-service" autoComplete="off" />
            <Select label="Role" value={role} onChange={(v) => setRole(v as Role)} options={ROLES} />
          </div>
          <div>
            <Button type="submit" variant="primary" busy={create.isPending} disabled={!name.trim()}>
              Create key
            </Button>
          </div>
        </form>
        <ErrorNotice error={create.error} title="The key was not created" />
        {create.data ? (
          <>
            <Notice tone="warn" title="Copy this key now">
              Only a fingerprint is stored, so it cannot be shown again.
            </Notice>
            <Code label="New key">{create.data.key}</Code>
            <div className="actions">
              <CopyButton value={create.data.key} label="Copy key" />
              <Button small onClick={() => create.reset()}>
                I have saved it
              </Button>
            </div>
          </>
        ) : null}
      </Card>
      <Loaded query={keys} what="keys">
        {(rows) => (
          <Card title="Keys" flush>
            {rows.length ? (
              <Table
                caption="Access keys"
                rows={rows}
                rowKey={(k) => k.id}
                columns={[
                  { head: 'Name', cell: (k) => <span className="strong">{k.name}</span> },
                  { head: 'Starts with', cell: (k) => <span className="mono">{k.prefix}</span> },
                  { head: 'Role', cell: (k) => k.role.toLowerCase() },
                  { head: 'Last used', cell: (k) => when(k.lastUsedAt) },
                  {
                    head: 'State',
                    cell: (k) =>
                      k.revokedAt ? <Chip>Revoked {when(k.revokedAt)}</Chip> : <Chip tone="ok">Active</Chip>,
                  },
                  {
                    head: 'Actions',
                    quiet: true,
                    cell: (k) =>
                      k.revokedAt ? null : confirming === k.id ? (
                        <span className="actions">
                          <Button small variant="danger" busy={revoke.isPending} onClick={() => revoke.mutate(k.id)}>
                            Revoke for good
                          </Button>
                          <Button small onClick={() => setConfirming(null)}>
                            Keep it
                          </Button>
                        </span>
                      ) : (
                        <Button small aria-label={`Revoke ${k.name}`} onClick={() => setConfirming(k.id)}>
                          Revoke
                        </Button>
                      ),
                  },
                ]}
              />
            ) : (
              <Empty title="No keys yet" />
            )}
            {revoke.error ? (
              <div className="card-note">
                <ErrorNotice error={revoke.error} title="The key was not revoked" />
              </div>
            ) : null}
          </Card>
        )}
      </Loaded>
    </Page>
  );
}
