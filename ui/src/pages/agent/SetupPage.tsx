import { useMutation, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { apiOrigin } from '../../api/client';
import { q } from '../../api/queries';
import type { ApiAgentSpec, AgentSpec } from '../../api/types';
import { useSession } from '../../app/session';
import { JsonField } from '../../components/JsonField';
import { ModePicker } from '../../components/ModePicker';
import {
  Button,
  Card,
  Code,
  CopyButton,
  ErrorNotice,
  Notice,
  NumberField,
  Select,
  Table,
  TextArea,
  TextField,
  Toggle,
} from '../../components/ui';
import {
  kindOf,
  patchShared,
  retrievalOf,
  shared,
  switchKind,
  unpriced,
  usableTools,
  VERSION,
  type Section,
} from '../../lib/agent';
import { plural, when } from '../../lib/format';
import { inferSchema } from '../../lib/schema';
import { AgentPage, useAgent } from './workspace';

export function SetupPage() {
  const { def, update, versions, dirty } = useAgent();
  const kind = kindOf(def);
  const spec = shared(def);
  const taken = dirty && versions.some((v) => v.version === spec.version);
  return (
    <AgentPage
      title="Setup"
      lede="Choose how this agent works, then give it instructions and limits. Tools, knowledge and models have their own pages, and all of it is saved together as one version."
    >
      <ModePicker value={kind} onChange={(k) => update((d) => switchKind(d, k))} />
      <div className="split">
        <div className="stack-lg">
          <Card title="Instructions">
            <TextArea
              label={kind === 'api' ? 'System instructions' : 'Goal and procedure'}
              rows={9}
              value={spec.instructions ?? ''}
              onChange={(instructions) => update((d) => patchShared(d, { instructions }))}
              placeholder={
                kind === 'api'
                  ? 'You extract claim details from the documents provided. If a field is missing, return null.'
                  : 'Take a new claim to a decision-ready record. Look up the policy first, then check the coverage rules.'
              }
              hint={
                kind === 'api'
                  ? 'Sent with every request, ahead of anything the caller adds.'
                  : 'What the agent should achieve and how. The guard enforces tool rules in code, whatever is written here.'
              }
            />
            {kind === 'api' ? (
              <>
                <Select
                  label="How the prompt is sent"
                  value={def.api?.promptMode ?? 'guarded'}
                  onChange={(promptMode) =>
                    patchApi(update, { promptMode: promptMode === 'guarded' ? null : promptMode })
                  }
                  options={[
                    { value: 'guarded', label: 'Guarded: caller data is marked as untrusted (recommended)' },
                    {
                      value: 'raw',
                      label: 'Exactly as written: your instructions and the caller prompt, nothing added',
                    },
                  ]}
                  hint={
                    def.api?.promptMode === 'raw'
                      ? 'Nothing is added, so callers cannot send data or use a knowledge base. The answer is still checked against the schema.'
                      : 'The platform adds a short safety preamble and, with a schema, the schema text.'
                  }
                />
                {def.api?.promptMode === 'raw' ? null : (
                  <Toggle
                    label="Callers may add instructions"
                    hint="They go after yours and are labelled as coming from the caller."
                    checked={def.api?.callerInstructions === true}
                    onChange={(callerInstructions) => patchApi(update, { callerInstructions })}
                  />
                )}
                <HooksField />
              </>
            ) : null}
          </Card>
          {kind === 'api' ? <OutputCard /> : <LimitsCard />}
          <Card title="Version">
            <div className="grid-2">
              <TextField
                label="Name"
                mono
                value={spec.name}
                onChange={() => undefined}
                readOnly
                hint="Fixed once chosen."
              />
              <TextField
                label="Version"
                mono
                value={spec.version}
                onChange={(version) => update((d) => patchShared(d, { version }))}
                error={
                  taken
                    ? 'This version is already saved, and saved versions never change. Use a new one.'
                    : !VERSION.test(spec.version) && 'Use letters, digits, dots and dashes.'
                }
                hint={dirty ? 'Your edits are saved under this version.' : 'Any change you make starts a new version.'}
              />
            </div>
            <NumberField
              label="Temperature"
              min={0}
              max={2}
              step={0.1}
              value={spec.temperature}
              onChange={(temperature) => update((d) => patchShared(d, { temperature }))}
              placeholder="Model default"
              hint="Lower is steadier. Some models do not accept this, so leave it empty unless you need it."
            />
          </Card>
        </div>
        <aside className="stack-lg">
          <Checklist />
          <CallCard />
          <Versions />
        </aside>
      </div>
    </AgentPage>
  );
}

type Update = ReturnType<typeof useAgent>['update'];
const patchApi = (update: Update, patch: Partial<ApiAgentSpec>) =>
  update((d) => ({ ...d, api: { ...(d.api as ApiAgentSpec), ...patch } }));
const patchAgent = (update: Update, patch: Partial<AgentSpec>) =>
  update((d) => ({ ...d, agent: { ...(d.agent as AgentSpec), ...patch } }));

function OutputCard() {
  const { def, update } = useAgent();
  const [example, setExample] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  // Replacing the schema from outside the editor needs the editor to start over with the new text.
  const [edition, setEdition] = useState(0);
  const infer = () => {
    try {
      patchApi(update, { outputSchema: inferSchema(JSON.parse(example ?? '')) });
      setExample(null);
      setEdition((e) => e + 1);
    } catch {
      setFailed(true);
    }
  };
  return (
    <Card
      title="Structured output"
      hint="Every answer is checked against this schema before it leaves the platform. An answer that fails is sent back to the model with the errors."
      actions={
        example === null ? (
          <Button small onClick={() => setExample('')}>
            Start from an example
          </Button>
        ) : null
      }
    >
      {example !== null ? (
        <div className="inset stack">
          <TextArea
            label="An example answer, in JSON"
            mono
            rows={6}
            value={example}
            onChange={(v) => {
              setExample(v);
              setFailed(false);
            }}
            error={failed && 'This is not valid JSON. Check for a missing quote, comma or bracket.'}
            hint="The schema will require every field in the example. Edit it afterwards to make some optional."
          />
          <div className="actions">
            <Button variant="primary" disabled={!example.trim()} onClick={infer}>
              Create the schema
            </Button>
            <Button onClick={() => setExample(null)}>Cancel</Button>
          </div>
        </div>
      ) : null}
      <JsonField
        key={edition}
        label="Output schema (JSON Schema)"
        rows={14}
        value={def.api?.outputSchema}
        onChange={(outputSchema) => patchApi(update, { outputSchema })}
        hint="Leave empty to accept any text."
      />
      <div className="grid-2">
        <NumberField
          label="Repair attempts"
          min={0}
          max={5}
          value={def.api?.maxRepairs}
          onChange={(maxRepairs) => patchApi(update, { maxRepairs })}
          placeholder="1"
          hint="After these, the next model in the route is tried."
        />
        <NumberField
          label="Longest answer, in tokens"
          min={1}
          value={def.api?.maxTokens}
          onChange={(maxTokens) => patchApi(update, { maxTokens })}
          placeholder="Model default"
        />
      </div>
      {def.api?.hooks?.length ? (
        <>
          <JsonField
            label="Reply schema, when hooks reshape the answer (optional)"
            rows={8}
            value={def.api?.replySchema}
            onChange={(replySchema) => patchApi(update, { replySchema })}
            hint="What the model must reply with. Your hooks turn it into the output schema above. Leave empty when they keep its shape."
          />
          <NumberField
            label="Model calls hooks may make per request"
            min={0}
            hint="The server sets the most allowed (20 unless changed)."
            value={def.api?.maxHookCalls}
            onChange={(maxHookCalls) => patchApi(update, { maxHookCalls })}
            placeholder="2"
          />
        </>
      ) : null}
      <Toggle
        label="Use the model's own structured output"
        hint="Also sends the schema to the provider (OpenAI, Azure OpenAI, Anthropic), so the model is held to it while it writes. The answer is still checked here."
        disabled={!def.api?.outputSchema}
        checked={def.api?.structuredOutput === true && !!def.api?.outputSchema}
        onChange={(structuredOutput) =>
          patchApi(update, {
            structuredOutput: structuredOutput || null,
            jsonMode: structuredOutput ? null : def.api?.jsonMode,
          })
        }
      />
      <Select
        label="JSON mode"
        value={def.api?.jsonMode == null ? '' : def.api.jsonMode ? 'on' : 'off'}
        disabled={def.api?.structuredOutput === true}
        onChange={(v) => patchApi(update, { jsonMode: v === '' ? null : v === 'on' })}
        options={[
          { value: '', label: 'Automatic: on when there is a schema' },
          { value: 'on', label: 'On' },
          { value: 'off', label: 'Off' },
        ]}
        hint="Asks OpenAI and Azure OpenAI for valid JSON only, so a reply is never cut short or wrapped in prose. Other providers ignore it."
      />
      <Select
        label="Reasoning effort"
        value={def.api?.reasoningEffort ?? ''}
        onChange={(reasoningEffort) => patchApi(update, { reasoningEffort: reasoningEffort || null })}
        options={[
          { value: '', label: 'Model default' },
          ...['none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'].map((e) => ({ value: e, label: e })),
        ]}
        hint="For reasoning models only. Others reject it, so leave the default unless the model takes it."
      />
    </Card>
  );
}

/** Server-side code that runs around the model call. Listed only when the server has some. */
function HooksField() {
  const { def, update } = useAgent();
  const hooks = useQuery(q.agentHooks);
  const chosen = def.api?.hooks ?? [];
  if (!hooks.data?.length) return null;
  return (
    <fieldset className="stack">
      <legend>Hooks</legend>
      <p className="hint">Code on the server that runs before and after the model call, in this order.</p>
      {hooks.data.map((h) => (
        <Toggle
          key={h}
          label={h}
          checked={chosen.includes(h)}
          onChange={(on) => patchApi(update, { hooks: on ? [...chosen, h] : chosen.filter((x) => x !== h) })}
        />
      ))}
    </fieldset>
  );
}

function LimitsCard() {
  const { def, update } = useAgent();
  const { can } = useSession();
  const providers = useQuery({ ...q.providers, enabled: can('EDITOR') });
  const free = unpriced(def, providers.data);
  return (
    <Card
      title="Limits per run"
      hint="Enforced by the platform, not by asking the model. A run that reaches a limit stops, keeps its trace and says which limit it was."
    >
      <div className="grid-3">
        <NumberField
          label="Steps"
          min={1}
          value={def.agent?.maxSteps}
          onChange={(maxSteps) => patchAgent(update, { maxSteps })}
          placeholder="12"
        />
        <NumberField
          label="Tokens"
          min={1}
          value={def.agent?.maxTokens}
          onChange={(maxTokens) => patchAgent(update, { maxTokens })}
          placeholder="200000"
        />
        <NumberField
          label="Cost in dollars"
          min={0}
          step={0.1}
          value={def.agent?.maxCostUsd}
          onChange={(maxCostUsd) => patchAgent(update, { maxCostUsd })}
          placeholder="2.00"
        />
      </div>
      {free.length ? (
        <Notice tone="warn" title="The cost limit cannot stop every run">
          The price of {free.join(', ')} is not known, so what it costs is not counted. The step and token limits still
          hold. Add the price to the provider in providers.yaml.
        </Notice>
      ) : null}
    </Card>
  );
}

function Checklist() {
  const { def, name, problems } = useAgent();
  const route = shared(def).route;
  const models = new Set([...(route.fallback ?? []), ...(route.rules ?? []).flatMap((r) => r.use)]).size;
  const kb = retrievalOf(def);
  const tools = usableTools(def).length;
  const rows: { section: Section; label: string; state: string }[] = [
    { section: 'setup', label: 'Setup', state: 'Ready' },
    { section: 'routing', label: 'Models and routing', state: plural(models, 'model') },
    { section: 'knowledge', label: 'Knowledge', state: kb ? kb.knowledgeBase : 'None' },
  ];
  if (kindOf(def) === 'agentic')
    rows.push({ section: 'tools', label: 'Tools', state: tools ? plural(tools, 'tool') : 'None' });
  return (
    <Card title="Ready to save?">
      <ul className="checklist">
        {rows.map((r) => {
          const found = problems.filter((p) => p.section === r.section);
          return (
            <li key={r.section} data-problem={found.length > 0}>
              <Link to={`/agents/${name}/${r.section}`}>{r.label}</Link>
              <span>{found[0]?.message ?? r.state}</span>
            </li>
          );
        })}
      </ul>
    </Card>
  );
}

function CallCard() {
  const { def, name } = useAgent();
  const isApi = kindOf(def) === 'api';
  const snippet = isApi
    ? `curl ${apiOrigin}/api/v1/agents/${name}/invoke \\
  -H "Authorization: Bearer $AGENTS_API_KEY" \\
  -H "Content-Type: application/json" \\
  -d '{"prompt": "...", "data": {}}'`
    : `curl ${apiOrigin}/api/v1/agents/${name}/runs \\
  -H "Authorization: Bearer $AGENTS_API_KEY" \\
  -H "Content-Type: application/json" \\
  -d '{"task": "..."}'`;
  return (
    <Card
      title={isApi ? 'Call it from your product' : 'Start a run'}
      hint={
        isApi
          ? 'The response has the output, the model that answered and a request id for its trace. Needs a key with the editor role.'
          : 'Runs work in the background. The response has a run id; ask for /api/v1/agent-runs/{id} until it is done. Needs a key with the editor role.'
      }
    >
      <Code label="Example request">{snippet}</Code>
      <div>
        <CopyButton value={snippet} />
      </div>
    </Card>
  );
}

function Versions() {
  const { versions, restore, dirty, editable } = useAgent();
  const open = useMutation({ mutationFn: restore });
  if (!versions.length) return null;
  return (
    <Card title="Saved versions" flush>
      <Table
        caption="Saved versions"
        rows={versions.slice(0, 8)}
        rowKey={(v) => v.version}
        columns={[
          { head: 'Version', cell: (v) => <span className="mono">{v.version}</span> },
          { head: 'Saved', cell: (v) => when(v.createdAt) },
          {
            head: 'Actions',
            quiet: true,
            cell: (v) =>
              v === versions[0] || !editable ? null : (
                <Button
                  small
                  disabled={dirty}
                  title={dirty ? 'Save or discard your changes first' : undefined}
                  busy={open.isPending && open.variables === v.version}
                  onClick={() => open.mutate(v.version)}
                >
                  Edit from this
                </Button>
              ),
          },
        ]}
      />
      <ErrorNotice error={open.error} title="Could not open that version" />
    </Card>
  );
}
