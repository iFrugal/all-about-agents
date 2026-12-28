import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { apiOrigin } from '../../api/client';
import { q } from '../../api/queries';
import type { HttpToolDef, PlatformTool, SideEffect } from '../../api/types';
import { JsonField } from '../../components/JsonField';
import {
  Button,
  Card,
  Chip,
  Code,
  CopyButton,
  Empty,
  ErrorNotice,
  Field,
  ListField,
  NumberField,
  Select,
  Table,
  TextArea,
  TextField,
  Toggle,
} from '../../components/ui';
import {
  hostOf,
  KB_TOOL,
  kindOf,
  platformToolNames,
  SUBAGENT_PREFIX,
  subagentNames,
  toolProblems,
  usableTools,
  withPlatformTools,
  withSubagents,
  withTools,
} from '../../lib/agent';
import { plural } from '../../lib/format';
import { operations, serverUrl, type Operation } from '../../lib/openapi';
import { AgentPage, useAgent } from './workspace';

const EFFECTS: { value: SideEffect; label: string; short: string }[] = [
  { value: 'NONE', label: 'Nothing, it only computes', short: 'None' },
  { value: 'READ', label: 'Reads data', short: 'Read only' },
  { value: 'WRITE', label: 'Changes data, and can be undone', short: 'Writes' },
  { value: 'EXTERNAL', label: 'Sends data outside', short: 'Sends data out' },
  { value: 'IRREVERSIBLE', label: 'Cannot be undone, such as a payment', short: 'Cannot be undone' },
];

const approval = (t: HttpToolDef) => t.requiresApproval === true || t.sideEffect === 'IRREVERSIBLE';

function Effect({ tool }: { tool: Pick<HttpToolDef, 'sideEffect'> }) {
  const e = EFFECTS.find((x) => x.value === (tool.sideEffect ?? 'READ'));
  const safe = !tool.sideEffect || tool.sideEffect === 'NONE' || tool.sideEffect === 'READ';
  return <Chip tone={safe ? 'plain' : 'warn'}>{e?.short}</Chip>;
}

const blank = (n: number): HttpToolDef => ({
  name: `new_tool_${n}`,
  description: '',
  sideEffect: 'READ',
  method: 'GET',
  url: '',
  allowedHosts: [],
  args: { type: 'object', properties: {}, required: [], additionalProperties: false },
});

export function ToolsPage() {
  const { def } = useAgent();
  return (
    <AgentPage
      title="Tools"
      lede="Everything this agent can call. Each tool has a contract, and one guard checks every call against it before anything leaves the platform."
    >
      {kindOf(def) === 'agentic' ? <Tools /> : <ApiModeTools />}
    </AgentPage>
  );
}

function ApiModeTools() {
  const { name } = useAgent();
  const tool = `agent_${name.replaceAll('-', '_')}`;
  const config = JSON.stringify(
    {
      mcpServers: {
        agents: {
          type: 'http',
          url: `${apiOrigin}/api/v1/mcp`,
          headers: { Authorization: 'Bearer ${AGENTS_API_KEY}' },
        },
      },
    },
    null,
    2,
  );
  return (
    <>
      <Card title="API-mode agents do not call tools">
        <p>
          This agent makes one model call and returns structured output. To let it look things up and act, switch it to
          fully agentic under Setup.
        </p>
      </Card>
      <Card
        title="Use this agent as a tool"
        hint="Every saved API-mode agent is also an MCP tool, so any MCP client can call it with its own key, under the same limits and checks."
      >
        <p>
          Once saved, this agent appears as <code>{tool}</code>. Calling it needs a key with the editor role.
        </p>
        <Code label="MCP client configuration">{config}</Code>
        <div>
          <CopyButton value={config} label="Copy configuration" />
        </div>
      </Card>
    </>
  );
}

function Tools() {
  const { def, update, editable } = useAgent();
  const tools = def.tools ?? [];
  const [selected, setSelected] = useState(0);
  const [importing, setImporting] = useState(false);
  const tool = tools[selected];
  const search = def.knowledgeBase ? (
    <p className="hint">
      <code>{KB_TOOL}</code> is added for the knowledge base {def.knowledgeBase.knowledgeBase}.
    </p>
  ) : null;
  const set = (next: HttpToolDef[]) => update((d) => withTools(d, next));

  const add = (more: HttpToolDef[]) => {
    const names = new Set(tools.map((t) => t.name));
    const fresh = more.map((t) => {
      let { name } = t;
      for (let i = 2; names.has(name); i++) name = `${t.name.slice(0, 37)}_${i}`;
      names.add(name);
      return { ...t, name };
    });
    set([...tools, ...fresh]);
    setSelected(tools.length);
    setImporting(false);
  };

  return (
    <>
      {editable ? (
        <div className="actions">
          <Button variant="primary" onClick={() => add([blank(tools.length + 1)])}>
            Add a tool
          </Button>
          <Button aria-expanded={importing} onClick={() => setImporting(!importing)}>
            Import from OpenAPI
          </Button>
        </div>
      ) : null}
      {importing ? <OpenApiImport onAdd={add} onCancel={() => setImporting(false)} /> : null}
      {tools.length ? (
        <div className="split-even">
          <Card flush>
            <Table
              caption="Tools"
              rows={tools.map((t, i) => ({ t, i }))}
              rowKey={(r) => String(r.i)}
              columns={[
                {
                  head: 'Tool',
                  cell: ({ t, i }) => (
                    <button
                      type="button"
                      className="pick mono"
                      aria-pressed={i === selected}
                      onClick={() => setSelected(i)}
                    >
                      {t.name || 'Unnamed tool'}
                    </button>
                  ),
                },
                {
                  head: 'Reaches',
                  cell: ({ t }) => <span className="mono">{hostOf(t.url) || 'No URL yet'}</span>,
                },
                { head: 'Effect', cell: ({ t }) => <Effect tool={t} /> },
                {
                  head: 'State',
                  cell: ({ t }) =>
                    toolProblems(t, tools).length ? (
                      <Chip tone="bad">Needs fixing</Chip>
                    ) : approval(t) ? (
                      <Chip tone="warn">Needs approval</Chip>
                    ) : (
                      <Chip tone="ok">Ready</Chip>
                    ),
                },
              ]}
            />
            {search ? <div className="card-note">{search}</div> : null}
          </Card>
          {tool ? (
            <ToolEditor
              key={selected}
              tool={tool}
              all={tools}
              onChange={(t) => set(tools.map((old, i) => (i === selected ? t : old)))}
              onRemove={() => {
                set(tools.filter((_, i) => i !== selected));
                setSelected(0);
              }}
            />
          ) : null}
        </div>
      ) : (
        <>
          <Empty
            title={usableTools(def).length ? 'This agent has no HTTP tools of its own' : 'This agent has no tools yet'}
          >
            Add one HTTP call at a time, or import the operations you need from an OpenAPI description.
          </Empty>
          {search}
        </>
      )}
      <PlatformTools />
      <Subagents />
    </>
  );
}

/** Tools an administrator set up on the server, such as database lookups. An agent only chooses which ones it may call. */
function PlatformTools() {
  const { def, update, editable } = useAgent();
  const offered = useQuery(q.platformTools);
  if (offered.error) {
    return (
      <ErrorNotice
        error={offered.error}
        title="The platform's tools could not be loaded"
        retry={() => void offered.refetch()}
      />
    );
  }
  if (!offered.data) return null;
  const chosen = platformToolNames(def);
  const known = new Set(offered.data.map((t) => t.name));
  const rows: (Partial<PlatformTool> & { name: string })[] = [
    ...offered.data,
    ...chosen.filter((name) => !known.has(name)).map((name) => ({ name })),
  ];
  if (!rows.length) return null;
  return (
    <Card
      title="Provided by the platform"
      hint="Set up by an administrator, such as database lookups. Choose the ones this agent may call."
      flush
    >
      <Table
        caption="Tools provided by the platform"
        rows={rows}
        rowKey={(t) => t.name}
        columns={[
          {
            head: 'Tool',
            cell: (t) => (
              <label className="check mono">
                <input
                  type="checkbox"
                  checked={chosen.includes(t.name)}
                  disabled={!editable}
                  onChange={(e) => {
                    const on = e.target.checked;
                    update((d) => {
                      const others = platformToolNames(d).filter((name) => name !== t.name);
                      return withPlatformTools(d, on ? [...others, t.name] : others);
                    });
                  }}
                />
                {t.name}
              </label>
            ),
          },
          { head: 'What it does', cell: (t) => t.description ?? 'Remove it to save this agent.' },
          {
            head: 'Effect',
            cell: (t) => (known.has(t.name) ? <Effect tool={t} /> : <Chip tone="bad">No longer offered</Chip>),
          },
        ]}
      />
    </Card>
  );
}

/** Other agentic agents this one may hand a task to. Each runs with its own limits, inside this agent's budget and scopes. */
function Subagents() {
  const { def, name, update, editable } = useAgent();
  const agents = useQuery(q.agents);
  if (!agents.data) return null;
  const chosen = subagentNames(def);
  const candidates = [
    ...new Set([...agents.data.filter((a) => a.kind === 'agentic' && a.name !== name).map((a) => a.name), ...chosen]),
  ];
  if (!candidates.length) return null;
  return (
    <Card
      title="Other agents it can call"
      hint="A called agent works with its own tools and limits, but never more than this agent's remaining budget or its permissions. Calls nest at most 3 deep."
      flush
    >
      <Table
        caption="Agents this agent can call"
        rows={candidates}
        rowKey={(a) => a}
        columns={[
          {
            head: 'Agent',
            cell: (a) => (
              <label className="check mono">
                <input
                  type="checkbox"
                  checked={chosen.includes(a)}
                  disabled={!editable}
                  onChange={(e) => {
                    const on = e.target.checked;
                    update((d) => {
                      const others = subagentNames(d).filter((n) => n !== a);
                      return withSubagents(d, on ? [...others, a] : others);
                    });
                  }}
                />
                {a}
              </label>
            ),
          },
          { head: 'Called as', cell: (a) => <span className="mono">{SUBAGENT_PREFIX + a}</span> },
        ]}
      />
    </Card>
  );
}

function ToolEditor({
  tool,
  all,
  onChange,
  onRemove,
}: {
  tool: HttpToolDef;
  all: HttpToolDef[];
  onChange: (tool: HttpToolDef) => void;
  onRemove: () => void;
}) {
  const patch = (p: Partial<HttpToolDef>) => onChange({ ...tool, ...p });
  const [hostsEdition, setHostsEdition] = useState(0);
  const found = toolProblems(tool, all);
  const headers = Object.entries(tool.headersFromEnv ?? {});
  const setHeaders = (next: [string, string][]) => patch({ headersFromEnv: Object.fromEntries(next) });
  return (
    <Card
      title={<span className="mono">{tool.name || 'Unnamed tool'}</span>}
      actions={
        <Button small variant="danger" onClick={onRemove}>
          Remove
        </Button>
      }
    >
      {found.length ? (
        <ul className="problem-list">
          {found.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      ) : null}
      <TextField
        label="Name"
        mono
        value={tool.name}
        onChange={(name) => patch({ name })}
        hint="The model sees this name."
      />
      <TextArea
        label="What it does"
        rows={2}
        value={tool.description ?? ''}
        onChange={(description) => patch({ description })}
        hint="The model decides when to use the tool from this sentence."
      />
      <div className="method-url">
        <Select
          label="Method"
          value={tool.method ?? 'GET'}
          onChange={(method) => patch({ method })}
          options={['GET', 'POST', 'PUT', 'PATCH', 'DELETE'].map((m) => ({ value: m, label: m }))}
        />
        <TextField
          label="URL"
          mono
          value={tool.url}
          placeholder="https://api.example.com/policies/{{policy_id}}"
          onChange={(url) => {
            // The host is almost always the one to allow, so follow it until someone edits the list.
            const before = hostOf(tool.url);
            const follows =
              !tool.allowedHosts.length || (tool.allowedHosts.length === 1 && tool.allowedHosts[0] === before);
            const host = hostOf(url);
            patch({ url, ...(follows ? { allowedHosts: host ? [host] : [] } : {}) });
            if (follows) setHostsEdition((e) => e + 1);
          }}
        />
      </div>
      <p className="hint">
        Put arguments in the path or query as <code>{'{{name}}'}</code>. They are encoded, so the model cannot change
        where the request goes.
      </p>
      <JsonField
        label="Arguments (JSON Schema)"
        rows={8}
        value={tool.args}
        onChange={(args) => patch({ args })}
        hint="A call whose arguments do not match is refused."
      />
      <Toggle
        label="Send the arguments as a JSON body"
        checked={tool.sendArgsAsBody === true}
        onChange={(sendArgsAsBody) => patch({ sendArgsAsBody })}
      />
      <Select
        label="What it can change"
        value={tool.sideEffect ?? 'READ'}
        onChange={(v) => patch({ sideEffect: v as SideEffect })}
        options={EFFECTS.map((e) => ({ value: e.value, label: e.label }))}
      />
      <Toggle
        label="Needs a person's approval"
        hint={
          approval(tool)
            ? 'Each call waits under Approvals until a person decides. One not approved in time is refused.'
            : 'Tools that cannot be undone always need it.'
        }
        checked={approval(tool)}
        disabled={tool.sideEffect === 'IRREVERSIBLE'}
        onChange={(requiresApproval) => patch({ requiresApproval })}
      />
      <Toggle
        label="Trust what it returns"
        hint="Leave off when results can contain text written by other people, such as emails or web pages."
        checked={tool.resultTrusted === true}
        onChange={(resultTrusted) => patch({ resultTrusted })}
      />
      <div className="grid-2">
        <ListField
          key={hostsEdition}
          label="Allowed hosts"
          mono
          value={tool.allowedHosts}
          onChange={(allowedHosts) => patch({ allowedHosts })}
          hint="Separate with commas."
        />
        <NumberField
          label="Calls per run"
          min={1}
          value={tool.maxCalls}
          onChange={(maxCalls) => patch({ maxCalls })}
          placeholder="10"
        />
      </div>
      <Field
        label="Headers with secrets"
        hint="Name the environment variable on the server that holds each value. The value itself is never stored or shown to the model."
      >
        {(p) => (
          <div className="stack" role="group" {...p}>
            {headers.map(([header, env], i) => (
              <div className="pair" key={i}>
                <input
                  className="input mono"
                  aria-label={`Header ${i + 1}`}
                  placeholder="Authorization"
                  value={header}
                  onChange={(e) => setHeaders(headers.map((h, j) => (j === i ? [e.target.value, h[1]] : h)))}
                />
                <input
                  className="input mono"
                  aria-label={`Environment variable for header ${i + 1}`}
                  placeholder="POLICY_API_TOKEN"
                  value={env}
                  onChange={(e) => setHeaders(headers.map((h, j) => (j === i ? [h[0], e.target.value] : h)))}
                />
                <Button small onClick={() => setHeaders(headers.filter((_, j) => j !== i))}>
                  Remove
                </Button>
              </div>
            ))}
            <div>
              <Button
                small
                disabled={'' in (tool.headersFromEnv ?? {})}
                onClick={() => setHeaders([...headers, ['', '']])}
              >
                Add a header
              </Button>
            </div>
          </div>
        )}
      </Field>
    </Card>
  );
}

function OpenApiImport({ onAdd, onCancel }: { onAdd: (tools: HttpToolDef[]) => void; onCancel: () => void }) {
  const [source, setSource] = useState('');
  const [base, setBase] = useState('');
  const [picked, setPicked] = useState<Set<string>>(new Set());
  let found: Operation[] = [];
  let error: string | null = null;
  if (source.trim()) {
    try {
      const spec: unknown = JSON.parse(source);
      found = operations(spec, base || serverUrl(spec));
      if (!found.length) error = 'This description has no operations.';
    } catch (e) {
      error =
        e instanceof SyntaxError
          ? 'This is not valid JSON. If the file is YAML, convert it to JSON first.'
          : (e as Error).message;
    }
  }
  const read = (text: string) => {
    setSource(text);
    setPicked(new Set());
    try {
      setBase(serverUrl(JSON.parse(text)));
    } catch {
      setBase('');
    }
  };
  const chosen = found.filter((o) => picked.has(o.tool.name));
  const baseOk = hostOf(base) !== '' && base.startsWith('https://');
  return (
    <Card title="Import from OpenAPI" hint="Pick the operations this agent needs. Each becomes a tool you can edit.">
      <Field
        label="Description file"
        hint="An OpenAPI 3 description in JSON. It is read in your browser and not uploaded."
      >
        {(p) => (
          <input
            type="file"
            accept=".json,application/json"
            className="input"
            onChange={(e) => void e.target.files?.[0]?.text().then(read)}
            {...p}
          />
        )}
      </Field>
      <TextArea label="Or paste it" mono rows={5} value={source} onChange={read} error={error} />
      {found.length ? (
        <>
          <TextField
            label="Base URL"
            mono
            value={base}
            onChange={setBase}
            placeholder="https://api.example.com"
            error={!baseOk && 'Enter the address of the API, starting with https://.'}
          />
          <Table
            caption="Operations found"
            rows={found}
            rowKey={(o) => o.tool.name}
            columns={[
              {
                head: 'Operation',
                cell: (o) => (
                  <label className="check mono">
                    <input
                      type="checkbox"
                      checked={picked.has(o.tool.name)}
                      onChange={(e) => {
                        const next = new Set(picked);
                        if (e.target.checked) next.add(o.tool.name);
                        else next.delete(o.tool.name);
                        setPicked(next);
                      }}
                    />
                    {o.method} {o.path}
                  </label>
                ),
              },
              { head: 'Becomes tool', cell: (o) => <span className="mono">{o.tool.name}</span> },
              { head: 'Effect', cell: (o) => <Effect tool={o.tool} /> },
            ]}
          />
        </>
      ) : null}
      <div className="actions">
        <Button variant="primary" disabled={!chosen.length || !baseOk} onClick={() => onAdd(chosen.map((o) => o.tool))}>
          {chosen.length ? `Add ${plural(chosen.length, 'tool')}` : 'Add tools'}
        </Button>
        <Button onClick={onCancel}>Cancel</Button>
      </div>
    </Card>
  );
}
