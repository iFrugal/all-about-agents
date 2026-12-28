import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { SuggestionView } from '../../api/types';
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
  NumberField,
  Select,
  TextArea,
  Table,
  TextField,
} from '../../components/ui';
import { when } from '../../lib/format';

/** A model suggests new dataset cases; each one enters the dataset only when a person approves it. */
export function SuggestedCasesPage() {
  const { can } = useSession();
  const list = useQuery(q.suggestions);
  return (
    <Page
      title="Suggested cases"
      lede="A model writes new cases modelled on a dataset's own. None of them is used until a person reads it, edits it if needed, and approves it."
      crumbs={[{ label: 'Suggested cases' }]}
    >
      {can('EDITOR') ? <Suggest /> : null}
      <Loaded query={list} what="suggested cases">
        {(rows) => {
          const pending = rows.filter((r) => r.status === 'pending');
          const decided = rows.filter((r) => r.status !== 'pending');
          return (
            <>
              <Card title="Waiting for a person" hint="Approving adds the case to its dataset, tagged synthetic.">
                {pending.length ? (
                  <div className="stack">
                    {pending.map((s) => (
                      <Proposal key={s.id} s={s} />
                    ))}
                  </div>
                ) : (
                  <Empty title="Nothing to review">
                    Suggested cases appear here until someone approves or rejects them.
                  </Empty>
                )}
              </Card>
              {decided.length ? (
                <Card title="Decided" flush>
                  <Table
                    caption="Decided suggestions"
                    rows={decided}
                    rowKey={(s) => s.id}
                    columns={[
                      { head: 'Case', cell: (s) => <span className="mono">{caseId(s)}</span> },
                      { head: 'Dataset', cell: (s) => <span className="mono">{s.dataset}</span> },
                      {
                        head: 'Decision',
                        cell: (s) =>
                          s.status === 'approved' ? <Chip tone="ok">Approved</Chip> : <Chip tone="warn">Rejected</Chip>,
                      },
                      { head: 'Note', cell: (s) => s.note ?? '' },
                      { head: 'By', cell: (s) => s.decidedBy ?? '' },
                      { head: 'When', cell: (s) => when(s.decidedAt) },
                    ]}
                  />
                </Card>
              ) : null}
            </>
          );
        }}
      </Loaded>
    </Page>
  );
}

function caseId(s: SuggestionView) {
  const c = s.proposedCase as { id?: unknown } | null;
  return typeof c?.id === 'string' ? c.id : s.id;
}

function Suggest() {
  const client = useQueryClient();
  const configs = useQuery(q.configs);
  const datasets = [...new Set((configs.data ?? []).map((c) => c.dataset).filter((d) => d.endsWith('.jsonl')))];
  const [dataset, setDataset] = useState('');
  const [count, setCount] = useState<number | null>(3);
  const [guidance, setGuidance] = useState('');
  const [provider, setProvider] = useState('');
  const [model, setModel] = useState('');
  const chosen = dataset || datasets[0] || '';
  const suggest = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/dataset-suggestions', {
          body: {
            dataset: chosen,
            count: count ?? 3,
            guidance: guidance.trim() || null,
            generator: { provider: provider.trim(), model: model.trim(), temperature: null, maxTokens: null },
          },
        }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: ['dataset-suggestions'] }),
  });
  if (!datasets.length) {
    return (
      <Notice tone="warn" title="No JSONL dataset yet">
        Suggested cases go into a JSONL dataset named by an eval suite. Add a suite with a .jsonl dataset first.
      </Notice>
    );
  }
  return (
    <Card title="Suggest cases" hint="The model sees up to five of the dataset's cases, never its holdout cases.">
      <div className="split-even">
        <Select
          label="Dataset"
          value={chosen}
          onChange={setDataset}
          options={datasets.map((d) => ({ value: d, label: d }))}
        />
        <NumberField label="How many" value={count} onChange={setCount} min={1} max={20} />
        <TextField label="Generator provider" value={provider} onChange={setProvider} placeholder="azure-openai" />
        <TextField label="Generator model" value={model} onChange={setModel} placeholder="gpt-4.1" />
      </div>
      <TextArea
        label="Guidance"
        hint="What kind of cases to write, for example refund requests with missing order numbers."
        value={guidance}
        onChange={setGuidance}
      />
      <div className="actions">
        <Button
          variant="primary"
          busy={suggest.isPending}
          disabled={!provider.trim() || !model.trim() || count == null}
          onClick={() => suggest.mutate()}
        >
          Suggest cases
        </Button>
      </div>
      {suggest.error ? <ErrorNotice error={suggest.error} title="No cases were suggested" /> : null}
      {suggest.data ? (
        <Notice
          tone={suggest.data.suggestions.length ? 'ok' : 'warn'}
          title={`${suggest.data.suggestions.length} suggested`}
        >
          {suggest.data.dropped.length
            ? `Left out ${suggest.data.dropped.length}: ${suggest.data.dropped.join('; ')}`
            : 'Review them below.'}
        </Notice>
      ) : null}
    </Card>
  );
}

function Proposal({ s }: { s: SuggestionView }) {
  const { can } = useSession();
  const client = useQueryClient();
  const [text, setText] = useState(() => JSON.stringify(s.proposedCase, null, 2));
  const [note, setNote] = useState('');
  let parsed: unknown = null;
  let invalid = false;
  try {
    parsed = JSON.parse(text);
  } catch {
    invalid = true;
  }
  const done = () => client.invalidateQueries({ queryKey: ['dataset-suggestions'] });
  const approve = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/dataset-suggestions/{id}/approve', {
          params: { path: { id: s.id } },
          body: { proposedCase: parsed },
        }),
      ),
    onSuccess: done,
  });
  const reject = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/dataset-suggestions/{id}/reject', {
          params: { path: { id: s.id } },
          body: { note: note.trim() },
        }),
      ),
    onSuccess: done,
  });
  return (
    <section className="stack" aria-label={`Suggested case ${caseId(s)}`}>
      <p className="hint">
        For <span className="mono">{s.dataset}</span> by {s.source ?? 'a model'}, asked by {s.suggestedBy},{' '}
        {when(s.createdAt)}
        {s.guidance ? `. Guidance: ${s.guidance}` : ''}
      </p>
      <TextArea
        label="Case"
        rows={10}
        value={text}
        onChange={setText}
        mono
        error={invalid ? 'This is not valid JSON' : undefined}
      />
      {can('EDITOR') ? (
        <>
          <TextField label="Why reject (optional)" value={note} onChange={setNote} />
          <div className="actions">
            <Button variant="primary" busy={approve.isPending} disabled={invalid} onClick={() => approve.mutate()}>
              Approve and add
            </Button>
            <Button busy={reject.isPending} onClick={() => reject.mutate()}>
              Reject
            </Button>
          </div>
        </>
      ) : null}
      {approve.error ? <ErrorNotice error={approve.error} title="Not added" /> : null}
      {reject.error ? <ErrorNotice error={reject.error} title="Not rejected" /> : null}
    </section>
  );
}
