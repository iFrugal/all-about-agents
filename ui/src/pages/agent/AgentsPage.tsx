import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { q } from '../../api/queries';
import type { AgentKind } from '../../api/types';
import { useSession } from '../../app/session';
import { ModePicker } from '../../components/ModePicker';
import { Page } from '../../components/Page';
import { Button, ButtonLink, Card, Chip, Empty, Loaded, Table, TextField } from '../../components/ui';
import { kindOf, NAME, newAgent } from '../../lib/agent';
import { listDrafts, readDraft, writeDraft } from '../../lib/drafts';
import { when } from '../../lib/format';

const MODE = { api: 'API mode', agentic: 'Fully agentic' } as const;

interface Line {
  name: string;
  kind: AgentKind;
  version: string | null;
  versions: number;
  savedAt: string | null;
  by: string;
  draft: boolean;
}

export function AgentsPage() {
  const { me, can } = useSession();
  const agents = useQuery(q.agents);
  return (
    <Page
      title="Agents"
      lede="Every agent your team has set up. Each save makes a new version, and saved versions never change."
      crumbs={[{ label: 'Agents' }]}
      actions={
        can('EDITOR') ? (
          <ButtonLink to="/agents/new" variant="primary">
            New agent
          </ButtonLink>
        ) : null
      }
    >
      <Loaded query={agents} what="agents">
        {(rows) => {
          const drafts = new Map(listDrafts(me.tenant).map((d) => [d.name, d.draft]));
          const lines = new Map<string, Line>();
          for (const r of rows) {
            const seen = lines.get(r.name);
            if (seen) seen.versions++;
            else
              lines.set(r.name, {
                name: r.name,
                kind: r.kind === 'agentic' ? 'agentic' : 'api',
                version: r.version,
                versions: 1,
                savedAt: r.createdAt,
                by: (r.createdBy ?? '').replace(/ \(.*\)$/, ''),
                draft: drafts.has(r.name),
              });
          }
          for (const [name, d] of drafts)
            if (!lines.has(name))
              lines.set(name, {
                name,
                kind: kindOf(d.def),
                version: null,
                versions: 0,
                savedAt: null,
                by: '',
                draft: true,
              });
          if (!lines.size)
            return (
              <Empty
                title="Set up your first agent"
                action={
                  can('EDITOR') ? (
                    <ButtonLink to="/agents/new" variant="primary">
                      New agent
                    </ButtonLink>
                  ) : null
                }
              >
                Choose how it works, write its instructions and pick a model. You can try it before anyone else uses it.
              </Empty>
            );
          return (
            <Card flush>
              <Table
                caption="Agents"
                rows={[...lines.values()].sort((a, b) => a.name.localeCompare(b.name))}
                rowKey={(l) => l.name}
                columns={[
                  {
                    head: 'Agent',
                    cell: (l) => (
                      <Link to={`/agents/${l.name}/setup`} className="strong">
                        {l.name}
                      </Link>
                    ),
                  },
                  { head: 'Mode', cell: (l) => MODE[l.kind] },
                  {
                    head: 'Newest version',
                    cell: (l) => (
                      <>
                        {l.version ?? 'None yet'} {l.draft ? <Chip tone="warn">Unsaved changes</Chip> : null}
                      </>
                    ),
                  },
                  { head: 'Versions', num: true, cell: (l) => l.versions },
                  { head: 'Last saved', cell: (l) => (l.savedAt ? when(l.savedAt) : 'Not saved') },
                  { head: 'Saved by', cell: (l) => l.by },
                ]}
              />
            </Card>
          );
        }}
      </Loaded>
    </Page>
  );
}

export function NewAgentPage() {
  const { me } = useSession();
  const agents = useQuery(q.agents);
  const navigate = useNavigate();
  const [kind, setKind] = useState<AgentKind>('api');
  const [name, setName] = useState('');
  const [tried, setTried] = useState(false);
  const taken = agents.data?.some((a) => a.name === name) || readDraft(me.tenant, name) !== null;
  const error = taken
    ? 'An agent with this name already exists. Open it to make a new version.'
    : !NAME.test(name) || name === 'new'
      ? 'Start with a letter, then use lowercase letters, digits and dashes.'
      : null;
  return (
    <Page
      title="New agent"
      lede="Choose how it works and name it. You can change the mode later, but not the name."
      crumbs={[{ label: 'Agents', to: '/agents' }, { label: 'New agent' }]}
    >
      <form
        className="stack narrow"
        onSubmit={(e) => {
          e.preventDefault();
          setTried(true);
          if (error) return;
          writeDraft(me.tenant, name, { def: newAgent(kind, name), basedOn: null });
          void navigate(`/agents/${name}/setup`);
        }}
      >
        <ModePicker value={kind} onChange={setKind} />
        <TextField
          label="Name"
          mono
          value={name}
          onChange={setName}
          placeholder="claims-intake"
          autoComplete="off"
          error={(tried || taken) && error}
          hint="Callers use this name in the API."
        />
        <div>
          <Button type="submit" variant="primary">
            Continue to setup
          </Button>
        </div>
      </form>
    </Page>
  );
}
