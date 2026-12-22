import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { q } from '../../api/queries';
import type { KbMode } from '../../api/types';
import { useSession } from '../../app/session';
import { KbSearch } from '../../components/KbSearch';
import { Card, Empty, Loaded, NumberField, Segmented, Select } from '../../components/ui';
import { kindOf, patchRetrieval, retrievalOf } from '../../lib/agent';
import { AgentPage, useAgent } from './workspace';

const MODES: { value: KbMode; label: string; hint: string }[] = [
  {
    value: 'HYBRID',
    label: 'Combined',
    hint: 'Finds passages with similar wording and passages that share exact terms, then merges both lists. A good default.',
  },
  {
    value: 'VECTOR',
    label: 'Meaning',
    hint: 'Ranks passages by similarity to the question. Can miss exact codes and clause numbers.',
  },
  {
    value: 'BM25',
    label: 'Keywords',
    hint: 'Matches exact words. Reliable for codes and names, weak on paraphrased questions.',
  },
];

export function KnowledgePage() {
  const { def, update } = useAgent();
  const { can } = useSession();
  const kbs = useQuery(q.knowledgeBases);
  const kb = retrievalOf(def);
  const mode: KbMode = kb?.mode ?? 'HYBRID';
  const topK = kb?.topK ?? 4;
  const patch = (p: { knowledgeBase?: string; topK?: number | null; mode?: KbMode }) =>
    update((d) => patchRetrieval(d, { ...(retrievalOf(d) ?? { knowledgeBase: '' }), ...p }));
  return (
    <AgentPage
      title="Knowledge"
      lede={
        kindOf(def) === 'api'
          ? 'Documents searched on every request. The best passages are added to the prompt, marked as reference text and not as instructions.'
          : 'Documents the agent can search while it works. Passages come back marked as reference text and not as instructions.'
      }
    >
      <Loaded query={kbs} what="knowledge bases">
        {(rows) =>
          rows.length ? (
            <div className="split">
              <Card title="How it searches">
                <Select
                  label="Knowledge base"
                  value={kb?.knowledgeBase ?? ''}
                  onChange={(v) => (v ? patch({ knowledgeBase: v }) : update((d) => patchRetrieval(d, undefined)))}
                  options={[
                    { value: '', label: 'None' },
                    ...rows.map((r) => ({ value: r.name, label: r.name })),
                    // A saved agent can point at a knowledge base that is no longer there. Show it instead of hiding it.
                    ...(kb && !rows.some((r) => r.name === kb.knowledgeBase)
                      ? [{ value: kb.knowledgeBase, label: `${kb.knowledgeBase} (missing)` }]
                      : []),
                  ]}
                />
                {kb ? (
                  <>
                    <div>
                      <Segmented
                        label="Search mode"
                        value={mode}
                        onChange={(m) => patch({ mode: m })}
                        options={MODES}
                      />
                      <p className="hint">{MODES.find((m) => m.value === mode)?.hint}</p>
                    </div>
                    <NumberField
                      label="Passages returned"
                      min={1}
                      max={50}
                      value={kb.topK}
                      onChange={(n) => patch({ topK: n })}
                      placeholder="4"
                    />
                  </>
                ) : null}
                <p className="hint">
                  <Link to="/knowledge">Manage knowledge bases</Link>
                </p>
              </Card>
              {kb && can('EDITOR') ? (
                <KbSearch key={kb.knowledgeBase} name={kb.knowledgeBase} topK={topK} mode={mode} />
              ) : null}
            </div>
          ) : (
            <Empty
              title="There are no knowledge bases yet"
              action={
                <Link to="/knowledge" className="btn btn-plain">
                  Go to knowledge bases
                </Link>
              }
            >
              Create one from a folder of documents, then choose it here.
            </Empty>
          )
        }
      </Loaded>
    </AgentPage>
  );
}
