import { useMutation } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../api/client';
import type { KbMode } from '../api/types';
import { Button, Card, Empty, ErrorNotice, ListField, TextField } from './ui';

/** Shows the passages an agent would receive, with the same search settings and access groups. */
export function KbSearch({ name, topK, mode }: { name: string; topK: number; mode: KbMode }) {
  const [query, setQuery] = useState('');
  const [groups, setGroups] = useState<string[]>([]);
  const search = useMutation({
    mutationFn: () =>
      ok(
        api.POST('/api/v1/knowledge-bases/{name}/search', {
          params: { path: { name } },
          body: { query, topK, mode, groups },
        }),
      ),
  });
  return (
    <Card title="Try a question" hint="These are the passages the agent would receive, best match first.">
      <form
        className="stack"
        onSubmit={(e) => {
          e.preventDefault();
          if (query.trim()) search.mutate();
        }}
      >
        <TextField label="Question" value={query} onChange={setQuery} placeholder="How long do refunds take?" />
        <ListField
          label="Search as these groups"
          hint="Documents limited to a group appear only when you name it. Leave empty to see what everyone can see."
          value={groups}
          onChange={setGroups}
        />
        <div>
          <Button type="submit" variant="primary" busy={search.isPending} disabled={!query.trim()}>
            {search.isPending ? 'Searching' : 'Search'}
          </Button>
        </div>
      </form>
      <ErrorNotice error={search.error} title="The search did not run" />
      {search.data ? (
        search.data.length ? (
          <ol className="passages" aria-label="Passages found">
            {search.data.map((r) => (
              <li key={r.chunk.id}>
                <div>
                  <strong>{r.chunk.title}</strong> <span className="hint">{r.chunk.docId}</span>
                </div>
                <p>{r.chunk.text}</p>
                <p className="hint">
                  {[
                    r.ranks.bm25 ? `Keyword match no. ${r.ranks.bm25}` : null,
                    r.ranks.vector ? `Meaning match no. ${r.ranks.vector}` : null,
                  ]
                    .filter(Boolean)
                    .join(', ')}
                </p>
              </li>
            ))}
          </ol>
        ) : (
          <Empty title="No passages found">Try other words, another search mode, or a group that may see more.</Empty>
        )
      ) : null}
    </Card>
  );
}
