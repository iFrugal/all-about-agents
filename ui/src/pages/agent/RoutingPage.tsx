import { useQuery } from '@tanstack/react-query';
import { ArrowDown, ArrowUp } from 'lucide-react';
import { useId, useState } from 'react';
import { Link } from 'react-router';
import { q } from '../../api/queries';
import type { ProviderStatus, RouteRule, RouteSpec } from '../../api/types';
import { useSession } from '../../app/session';
import { Button, Card, Chip, Empty, Field, ListField, NumberField, TextField } from '../../components/ui';
import { patchShared, shared } from '../../lib/agent';
import { AgentPage, useAgent } from './workspace';

export function RoutingPage() {
  const { def, update, editable } = useAgent();
  const { can } = useSession();
  const providers = useQuery({ ...q.providers, enabled: can('EDITOR') });
  const { route, tags } = shared(def);
  const rules = route.rules ?? [];
  const patch = (p: Partial<RouteSpec>) => update((d) => patchShared(d, { route: { ...shared(d).route, ...p } }));
  const setRule = (i: number, p: Partial<RouteRule>) =>
    patch({ rules: rules.map((r, j) => (j === i ? { ...r, ...p } : r)) });
  return (
    <AgentPage
      title="Models and routing"
      lede="Which model does the work, and what happens when it is slow or down. Callers do not see a provider outage, and every fallback is recorded on the trace."
    >
      <Card
        title="Default route"
        hint="Tried from top to bottom. The next model is used after a rate limit, a timeout, an outage, or an answer that fails your schema."
      >
        <ModelList
          label="Default route"
          value={route.fallback ?? []}
          onChange={(fallback) => patch({ fallback })}
          providers={providers.data}
        />
      </Card>
      <Card
        title="Rules that override the default"
        hint="Checked from top to bottom, and the first that matches wins. The default route stays behind it as a fallback."
        actions={
          editable ? (
            <Button small onClick={() => patch({ rules: [...rules, { name: `rule-${rules.length + 1}`, use: [] }] })}>
              Add a rule
            </Button>
          ) : null
        }
      >
        {rules.length ? (
          <ol className="rules">
            {rules.map((r, i) => (
              <li key={i}>
                <div className="grid-3">
                  <TextField label="Rule name" value={r.name ?? ''} onChange={(name) => setRule(i, { name })} />
                  <ListField
                    label="When the agent has all these tags"
                    value={r.tags ?? []}
                    onChange={(t) => setRule(i, { tags: t })}
                    placeholder="Any"
                  />
                  <NumberField
                    label="And the input is at most (characters)"
                    min={1}
                    value={r.maxInputChars}
                    onChange={(maxInputChars) => setRule(i, { maxInputChars })}
                    placeholder="Any length"
                  />
                </div>
                <ModelList
                  label={`Models for ${r.name || `rule ${i + 1}`}`}
                  value={r.use}
                  onChange={(use) => setRule(i, { use })}
                  providers={providers.data}
                />
                {editable ? (
                  <div>
                    <Button small variant="danger" onClick={() => patch({ rules: rules.filter((_, j) => j !== i) })}>
                      Remove this rule
                    </Button>
                  </div>
                ) : null}
              </li>
            ))}
          </ol>
        ) : (
          <Empty title="No rules">
            Add one to send some calls elsewhere, such as short inputs to a smaller and cheaper model.
          </Empty>
        )}
        <ListField
          label="Tags on this agent"
          value={tags ?? []}
          onChange={(t) => update((d) => patchShared(d, { tags: t }))}
          hint="Rules match on these. Separate with commas."
        />
      </Card>
      <Card
        title="When a model keeps failing"
        hint="It is skipped for a while, so callers do not wait for it on every request."
      >
        <div className="grid-2">
          <NumberField
            label="Failures in a row before skipping"
            min={1}
            value={route.breakerFailures}
            onChange={(breakerFailures) => patch({ breakerFailures })}
            placeholder="3"
          />
          <NumberField
            label="Seconds to skip it for"
            min={1}
            value={route.breakerCooldownSeconds}
            onChange={(breakerCooldownSeconds) => patch({ breakerCooldownSeconds })}
            placeholder="60"
          />
        </div>
      </Card>
    </AgentPage>
  );
}

function state(model: string, providers: ProviderStatus[] | undefined) {
  if (!providers) return null;
  const [name = '', id = ''] = [model.slice(0, model.indexOf(':')), model.slice(model.indexOf(':') + 1)];
  const p = providers.find((x) => x.name === name);
  if (!p) return <Chip tone="bad">No provider called {name || model}</Chip>;
  if (!p.ready) return <Chip tone="warn">No credentials yet</Chip>;
  if (p.models.length && !p.models.includes(id)) return <Chip tone="bad">Not allowed for {name}</Chip>;
  return (
    <span>
      <Chip tone="ok">Ready</Chip> {p.pricedModels.includes(id) ? null : <Chip>Price unknown</Chip>}
    </span>
  );
}

function ModelList({
  label,
  value,
  onChange,
  providers,
}: {
  label: string;
  value: string[];
  onChange: (models: string[]) => void;
  providers: ProviderStatus[] | undefined;
}) {
  const { editable } = useAgent();
  const [text, setText] = useState('');
  const listId = useId();
  const model = text.trim();
  const error =
    model && !/^[a-z][a-z0-9-]*:\S+$/.test(model)
      ? 'Write it as provider:model, such as azure:gpt-5-mini.'
      : value.includes(model)
        ? 'This model is already in the list.'
        : null;
  const move = (i: number, by: number) => {
    const next = [...value];
    const [m] = next.splice(i, 1);
    if (m) next.splice(i + by, 0, m);
    onChange(next);
  };
  const suggestions = (providers ?? []).flatMap((p) =>
    p.models.length ? p.models.map((m) => `${p.name}:${m}`) : [`${p.name}:`],
  );
  return (
    <div className="stack">
      {value.length ? (
        <ol className="models" aria-label={label}>
          {value.map((m, i) => (
            <li key={m}>
              <span className="hint">{i === 0 ? 'First choice' : `Fallback ${i}`}</span>
              <span className="mono strong">{m}</span>
              {state(m, providers)}
              {editable ? (
                <span className="actions">
                  <Button small aria-label={`Move ${m} up`} disabled={i === 0} onClick={() => move(i, -1)}>
                    <ArrowUp size={14} aria-hidden />
                  </Button>
                  <Button
                    small
                    aria-label={`Move ${m} down`}
                    disabled={i === value.length - 1}
                    onClick={() => move(i, 1)}
                  >
                    <ArrowDown size={14} aria-hidden />
                  </Button>
                  <Button small aria-label={`Remove ${m}`} onClick={() => onChange(value.filter((x) => x !== m))}>
                    Remove
                  </Button>
                </span>
              ) : null}
            </li>
          ))}
        </ol>
      ) : null}
      {editable ? (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (!model || error) return;
            onChange([...value, model]);
            setText('');
          }}
        >
          <Field
            label="Add a model"
            error={error}
            hint={
              <>
                Written as provider:model. <Link to="/providers">See your providers</Link>
              </>
            }
          >
            {(p) => (
              <div className="inline">
                <input
                  className="input mono"
                  list={listId}
                  value={text}
                  placeholder="azure:gpt-5-mini"
                  autoComplete="off"
                  onChange={(e) => setText(e.target.value)}
                  {...p}
                />
                <Button type="submit" disabled={!model || Boolean(error)}>
                  Add
                </Button>
              </div>
            )}
          </Field>
          <datalist id={listId}>
            {suggestions.map((s) => (
              <option key={s} value={s} />
            ))}
          </datalist>
        </form>
      ) : null}
    </div>
  );
}
