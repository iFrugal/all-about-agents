import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { Button, Card, Chip, Code, Empty, ErrorNotice, Loaded, Notice, Table, TextField } from '../../components/ui';
import { when } from '../../lib/format';

export function SecretsPage() {
  const secrets = useQuery(q.secrets);
  const { can } = useSession();
  return (
    <Page
      title="Secrets"
      lede="Keys and tokens your tools and MCP servers send. They are encrypted, and nobody can read them back here, not even administrators."
      crumbs={[{ label: 'Secrets' }]}
    >
      <Loaded query={secrets} what="secrets">
        {(s) => (
          <>
            {!s.enabled ? (
              <Notice tone="warn" title="Secrets are off on this server">
                Set AGENTS_SECRETS_KEY to 32 random bytes, base64 encoded, and restart. For example:
                <Code label="Make a key">openssl rand -base64 32</Code>
              </Notice>
            ) : can('ADMIN') ? (
              <SetSecret />
            ) : null}
            <Card
              title="Saved secrets"
              hint="Use a secret by writing its reference where a header asks for a secret or environment variable."
              flush
            >
              {s.secrets.length ? (
                <Table
                  caption="Secrets"
                  rows={s.secrets}
                  rowKey={(r) => r.name}
                  columns={[
                    { head: 'Name', cell: (r) => <span className="strong">{r.name}</span> },
                    { head: 'Reference', cell: (r) => <span className="mono">{r.reference}</span> },
                    {
                      head: 'State',
                      cell: (r) =>
                        r.readable ? (
                          <Chip tone="ok">Ready</Chip>
                        ) : (
                          <Chip tone="bad">Saved with another key: set it again</Chip>
                        ),
                    },
                    { head: 'Changed', cell: (r) => `${when(r.updatedAt)} by ${r.updatedBy}` },
                    { head: 'Actions', quiet: true, cell: (r) => (can('ADMIN') ? <Remove name={r.name} /> : null) },
                  ]}
                />
              ) : (
                <Empty title="No secrets yet">
                  {can('ADMIN') ? 'Set one above.' : 'An administrator can set one.'}
                </Empty>
              )}
            </Card>
          </>
        )}
      </Loaded>
    </Page>
  );
}

function SetSecret() {
  const client = useQueryClient();
  const [name, setName] = useState('');
  const [value, setValue] = useState('');
  const save = useMutation({
    mutationFn: () =>
      ok(api.PUT('/api/v1/secrets/{name}', { params: { path: { name: name.trim() } }, body: { value } })),
    onSuccess: async () => {
      setName('');
      setValue('');
      await client.invalidateQueries({ queryKey: ['secrets'] });
    },
  });
  return (
    <Card title="Set a secret" hint="Setting a name that exists replaces its value.">
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate();
        }}
      >
        <div className="grid-2">
          <TextField label="Name" mono value={name} onChange={setName} placeholder="crm-token" autoComplete="off" />
          <TextField label="Value" type="password" value={value} onChange={setValue} autoComplete="new-password" />
        </div>
        <div>
          <Button type="submit" variant="primary" busy={save.isPending} disabled={!name.trim() || !value}>
            Save secret
          </Button>
        </div>
      </form>
      <ErrorNotice error={save.error} title="The secret was not saved" />
    </Card>
  );
}

function Remove({ name }: { name: string }) {
  const client = useQueryClient();
  const [confirming, setConfirming] = useState(false);
  const remove = useMutation({
    mutationFn: () => ok(api.DELETE('/api/v1/secrets/{name}', { params: { path: { name } } })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['secrets'] }),
  });
  return confirming ? (
    <span className="actions">
      <Button small variant="danger" busy={remove.isPending} onClick={() => remove.mutate()}>
        Delete {name} for good
      </Button>
      <Button small onClick={() => setConfirming(false)}>
        Keep
      </Button>
    </span>
  ) : (
    <Button small onClick={() => setConfirming(true)}>
      Delete {name}
    </Button>
  );
}
