import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { createContext, use, useState, type ReactNode } from 'react';
import { Link, Outlet, useParams } from 'react-router';
import { api, ApiError, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { AgentDefinition, AgentRow } from '../../api/types';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { Button, Chip, Empty, ErrorNotice, Notice, Skeleton } from '../../components/ui';
import { nextVersion, patchShared, problems, shared, type Problem } from '../../lib/agent';
import { readDraft, writeDraft, type Draft } from '../../lib/drafts';

interface AgentContext {
  name: string;
  /** What the screens show: the unsaved edits when there are any, otherwise the newest saved version. */
  def: AgentDefinition;
  /** The newest saved version, or null when the agent has never been saved. */
  saved: string | null;
  versions: AgentRow[];
  dirty: boolean;
  editable: boolean;
  problems: Problem[];
  update: (change: (def: AgentDefinition) => AgentDefinition) => void;
  /** Starts new edits from an older version. */
  restore: (version: string) => Promise<void>;
  status: ReactNode;
  actions: ReactNode;
  /** Problems that belong above the content, such as a failed save. */
  notices: ReactNode;
}

const Context = createContext<AgentContext | null>(null);

export function useAgent(): AgentContext {
  const value = use(Context);
  if (!value) throw new Error('useAgent outside an agent page');
  return value;
}

export function AgentLayout() {
  const { name = '' } = useParams();
  return <Loader key={name} name={name} />;
}

function Loader({ name }: { name: string }) {
  const { me } = useSession();
  const latest = useQuery(q.agent(name));
  const list = useQuery(q.agents);
  const missing = latest.error instanceof ApiError && latest.error.status === 404;
  const crumbs = [{ label: 'Agents', to: '/agents' }, { label: name }];
  if (missing && !readDraft(me.tenant, name))
    return (
      <Page title="Agent not found" crumbs={crumbs}>
        <Empty
          title={`There is no agent called ${name}`}
          action={
            <Link to="/agents" className="btn btn-plain">
              See all agents
            </Link>
          }
        >
          It may belong to another tenant, or the address may be mistyped.
        </Empty>
      </Page>
    );
  const error = (missing ? null : latest.error) ?? list.error;
  if (error)
    return (
      <Page title={name} crumbs={crumbs}>
        <ErrorNotice
          error={error}
          title="Could not load this agent"
          retry={() => {
            void latest.refetch();
            void list.refetch();
          }}
        />
      </Page>
    );
  if ((!latest.data && !missing) || !list.data)
    return (
      <Page title={name} crumbs={crumbs}>
        <Skeleton rows={6} />
      </Page>
    );
  return <Workspace name={name} latest={latest.data ?? null} versions={list.data.filter((a) => a.name === name)} />;
}

function Workspace({ name, latest, versions }: { name: string; latest: AgentDefinition | null; versions: AgentRow[] }) {
  const { me, can } = useSession();
  const client = useQueryClient();
  const [draft, setDraft] = useState<Draft | null>(() => readDraft(me.tenant, name));
  const [stored, setStored] = useState(true);
  // Text fields keep what is being typed. Changing this remounts them when the definition is replaced as a whole.
  const [revision, setRevision] = useState(0);
  const editable = can('EDITOR');
  const def = (draft?.def ?? latest) as AgentDefinition;
  const saved = latest ? shared(latest).version : null;

  const freeVersion = (from: string) => {
    let v = nextVersion(from);
    while (versions.some((r) => r.version === v)) v = nextVersion(v);
    return v;
  };

  const put = (next: Draft | null) => {
    setDraft(next);
    setStored(writeDraft(me.tenant, name, next));
  };

  const update: AgentContext['update'] = (change) => {
    if (!editable) return;
    const start = draft ?? {
      def: patchShared(def, { version: freeVersion(shared(def).version) }),
      basedOn: saved,
    };
    put({ ...start, def: change(start.def) });
    save.reset();
  };

  const save = useMutation({
    mutationFn: () => ok(api.POST('/api/v1/agents', { body: def })),
    onSuccess: async () => {
      client.setQueryData(q.agent(name).queryKey, def);
      await client.invalidateQueries({ queryKey: ['agents'] });
      put(null);
      setRevision((r) => r + 1);
    },
  });

  const restore = async (version: string) => {
    const old = await ok(api.GET('/api/v1/agents/{name}', { params: { path: { name }, query: { version } } }));
    put({ def: patchShared(old, { version: freeVersion(saved ?? version) }), basedOn: version });
    setRevision((r) => r + 1);
  };

  const found = problems(def);
  const dirty = draft !== null;
  const target = shared(def).version;
  const stale = draft && draft.basedOn !== saved && versions[0]?.version === saved && draft.basedOn !== null;

  const value: AgentContext = {
    name,
    def,
    saved,
    versions,
    dirty,
    editable,
    problems: found,
    update,
    restore,
    status: dirty ? (
      <Chip tone="warn">{saved ? `Version ${target}, not saved` : 'New, not saved'}</Chip>
    ) : (
      <Chip tone="ok">Version {saved}</Chip>
    ),
    actions:
      dirty && editable ? (
        <>
          {found.length ? (
            <Link to={`/agents/${name}/${found[0]?.section}`} className="fix-link">
              {found.length === 1 ? '1 thing to fix' : `${found.length} things to fix`}
            </Link>
          ) : null}
          {saved ? (
            <Button
              onClick={() => {
                put(null);
                save.reset();
                setRevision((r) => r + 1);
              }}
            >
              Discard changes
            </Button>
          ) : null}
          <Button variant="primary" busy={save.isPending} disabled={found.length > 0} onClick={() => save.mutate()}>
            {save.isPending ? 'Saving' : `Save version ${target}`}
          </Button>
        </>
      ) : null,
    notices: (
      <>
        <ErrorNotice error={save.error} title="The agent was not saved" />
        {stale && !save.error ? (
          <Notice tone="warn" title={`Your changes started from version ${draft.basedOn}`}>
            Version {saved} is the newest. Saving creates version {target} from what you see here.
          </Notice>
        ) : null}
        {!stored ? (
          <Notice tone="warn" title="Changes are not being kept in this browser">
            Save before you close or refresh this page.
          </Notice>
        ) : null}
      </>
    ),
  };
  return (
    <Context value={value}>
      <Outlet key={revision} />
    </Context>
  );
}

/** The page frame for one section of an agent. */
export function AgentPage({ title, lede, children }: { title: string; lede: ReactNode; children: ReactNode }) {
  const { name, status, actions, notices, editable } = useAgent();
  return (
    <Page
      title={title}
      lede={lede}
      crumbs={[{ label: 'Agents', to: '/agents' }, { label: name, to: `/agents/${name}/setup` }, { label: title }]}
      status={status}
      actions={actions}
    >
      {notices}
      {/* A disabled fieldset turns off every control inside it, so viewers can read but not edit. */}
      {editable ? children : <fieldset disabled>{children}</fieldset>}
    </Page>
  );
}
