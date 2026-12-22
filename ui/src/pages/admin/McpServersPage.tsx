import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { McpServerView, McpRefreshView, SideEffect } from '../../api/types';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import {
  Button,
  Card,
  Chip,
  Empty,
  ErrorNotice,
  Loaded,
  Notice,
  Select,
  Table,
  TextField,
  Toggle,
  type Tone,
} from '../../components/ui';
import { when } from '../../lib/format';

const STATUS: Record<string, { label: string; tone: Tone }> = {
  offered: { label: 'Offered to agents', tone: 'ok' },
  pending: { label: 'Waiting for approval', tone: 'warn' },
  blocked: { label: 'Blocked', tone: 'bad' },
};

const EFFECTS: { value: SideEffect; label: string }[] = [
  { value: 'READ', label: 'Read only' },
  { value: 'WRITE', label: 'Changes data (can be undone)' },
  { value: 'EXTERNAL', label: 'Sends data outside' },
  { value: 'IRREVERSIBLE', label: 'Cannot be undone (always needs approval)' },
];

export function McpServersPage() {
  const servers = useQuery(q.mcpServers);
  const { can } = useSession();
  return (
    <Page
      title="MCP servers"
      lede="Remote MCP servers whose tools your agents can use. Agents see a tool only after it is approved, exactly as it was approved: if the server changes it later, it waits for you again."
      crumbs={[{ label: 'MCP servers' }]}
    >
      {can('ADMIN') ? <AddServer /> : null}
      <Loaded query={servers} what="MCP servers">
        {(rows) =>
          rows.length ? (
            <>
              {rows.map((s) => (
                <Server key={s.name} server={s} />
              ))}
            </>
          ) : (
            <Card title="Servers">
              <Empty title="No MCP servers yet">
                {can('ADMIN') ? 'Add one above.' : 'An administrator can add one.'}
              </Empty>
            </Card>
          )
        }
      </Loaded>
    </Page>
  );
}

function AddServer() {
  const client = useQueryClient();
  const [name, setName] = useState('');
  const [url, setUrl] = useState('');
  const [header, setHeader] = useState('');
  const [secret, setSecret] = useState('');
  const [sideEffect, setSideEffect] = useState<SideEffect>('WRITE');
  const [approval, setApproval] = useState(false);
  const add = useMutation({
    mutationFn: () =>
      ok(
        api.PUT('/api/v1/mcp-servers/{name}', {
          params: { path: { name: name.trim() } },
          body: {
            url: url.trim(),
            headersFromEnv: header.trim() && secret.trim() ? { [header.trim()]: secret.trim() } : null,
            sideEffect,
            requiresApproval: approval,
            maxCallsPerRun: null,
            tools: null,
          },
        }),
      ),
    onSuccess: async () => {
      setName('');
      setUrl('');
      setHeader('');
      setSecret('');
      await client.invalidateQueries({ queryKey: ['mcpServers'] });
      await client.invalidateQueries({ queryKey: ['platformTools'] });
    },
  });
  return (
    <Card
      title="Add a server"
      hint="The platform connects once to list the tools. Tools whose description tries to instruct the model are blocked."
    >
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          add.mutate();
        }}
      >
        <div className="grid-2">
          <TextField
            label="Name"
            mono
            value={name}
            onChange={setName}
            placeholder="crm"
            hint="Lowercase letters and digits. Tools are named name_tool."
            autoComplete="off"
          />
          <TextField
            label="Address"
            mono
            value={url}
            onChange={setUrl}
            placeholder="https://mcp.example.com/mcp"
            hint="Streamable HTTP, HTTPS only."
          />
        </div>
        <div className="grid-2">
          <TextField
            label="Header for the key (optional)"
            mono
            value={header}
            onChange={setHeader}
            placeholder="Authorization"
          />
          <TextField
            label="Secret or environment variable that holds it"
            mono
            value={secret}
            onChange={setSecret}
            placeholder="secret://crm-token"
            hint="A secret from the Secrets page, or an environment variable name. The value never goes through this page."
          />
        </div>
        <div className="grid-2">
          <Select
            label="What its tools can do"
            value={sideEffect}
            onChange={(v) => setSideEffect(v as SideEffect)}
            options={EFFECTS}
            hint="Tools the server marks as destructive are treated as cannot be undone."
          />
          <Toggle label="Every call needs a person's approval" checked={approval} onChange={setApproval} />
        </div>
        <div>
          <Button type="submit" variant="primary" busy={add.isPending} disabled={!name.trim() || !url.trim()}>
            Connect and list tools
          </Button>
        </div>
      </form>
      <ErrorNotice error={add.error} title="The server was not added" />
    </Card>
  );
}

function Server({ server }: { server: McpServerView }) {
  const client = useQueryClient();
  const { can } = useSession();
  const [confirming, setConfirming] = useState(false);
  const [found, setFound] = useState<McpRefreshView | null>(null);
  const path = { params: { path: { name: server.name } } };
  const settle = async () => {
    await client.invalidateQueries({ queryKey: ['mcpServers'] });
    await client.invalidateQueries({ queryKey: ['platformTools'] });
  };
  const refresh = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/mcp-servers/{name}/refresh', path)),
    onSuccess: async (r) => {
      setFound(r);
      await settle();
    },
  });
  const approve = useMutation({
    mutationFn: (tool: string) =>
      ok(api.POST('/api/v1/mcp-servers/{name}/approve', { ...path, body: { tools: [tool] } })),
    onSuccess: settle,
  });
  const remove = useMutation({
    mutationFn: () => ok(api.DELETE('/api/v1/mcp-servers/{name}', path)),
    onSuccess: settle,
  });
  const admin = can('ADMIN');
  return (
    <Card
      title={server.name}
      hint={`${server.url}, updated by ${server.updatedBy} ${when(server.updatedAt)}`}
      flush
      actions={
        admin ? (
          <span className="actions">
            <Button small busy={refresh.isPending} onClick={() => refresh.mutate()}>
              Check for changes
            </Button>
            {confirming ? (
              <>
                <Button small variant="danger" busy={remove.isPending} onClick={() => remove.mutate()}>
                  Remove for good
                </Button>
                <Button small onClick={() => setConfirming(false)}>
                  Keep
                </Button>
              </>
            ) : (
              <Button small onClick={() => setConfirming(true)}>
                Remove
              </Button>
            )}
          </span>
        ) : null
      }
    >
      <ErrorNotice error={refresh.error ?? approve.error ?? remove.error} title="That did not work" />
      {found ? (
        <Notice
          tone={found.changed.length || found.added.length ? 'warn' : 'ok'}
          title={
            found.changed.length || found.added.length || found.removed.length
              ? 'The server has changed'
              : 'Nothing changed on the server'
          }
        >
          {[
            found.added.length ? `New: ${found.added.join(', ')}.` : '',
            found.changed.length
              ? `Changed: ${found.changed.join(', ')}. Agents stop using them until you approve.`
              : '',
            found.removed.length ? `Gone: ${found.removed.join(', ')}.` : '',
          ]
            .filter(Boolean)
            .join(' ')}
        </Notice>
      ) : null}
      <Table
        caption={`Tools of ${server.name}`}
        rows={server.tools}
        rowKey={(t) => t.name}
        columns={[
          { head: 'Tool', cell: (t) => <span className="mono">{t.name}</span> },
          { head: 'Description', cell: (t) => t.description },
          { head: 'Can', cell: (t) => EFFECTS.find((e) => e.value === t.sideEffect)?.label ?? t.sideEffect },
          {
            head: 'State',
            cell: (t) => (
              <>
                <Chip tone={STATUS[t.status]?.tone ?? 'plain'}>{STATUS[t.status]?.label ?? t.status}</Chip>
                {t.reason ? <div className="hint">{t.reason}</div> : null}
              </>
            ),
          },
          {
            head: 'Actions',
            quiet: true,
            cell: (t) =>
              admin && t.status === 'pending' ? (
                <Button
                  small
                  busy={approve.isPending && approve.variables === t.name}
                  onClick={() => approve.mutate(t.name)}
                >
                  Approve {t.name}
                </Button>
              ) : null,
          },
        ]}
      />
    </Card>
  );
}
