import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { useSession } from '../../app/session';
import { KbSearch } from '../../components/KbSearch';
import { Page } from '../../components/Page';
import { Button, Card, Empty, ErrorNotice, ListField, Loaded, Notice, Table, TextField } from '../../components/ui';
import { NAME } from '../../lib/agent';
import { plural } from '../../lib/format';

export function KnowledgePage() {
  const { can } = useSession();
  const kbs = useQuery(q.knowledgeBases);
  const [picked, setPicked] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  return (
    <Page
      title="Knowledge"
      lede="Documents your agents can search. Each knowledge base is a folder in the server's workspace."
      crumbs={[{ label: 'Knowledge' }]}
      actions={
        can('EDITOR') && !adding ? (
          <Button variant="primary" onClick={() => setAdding(true)}>
            Add a knowledge base
          </Button>
        ) : null
      }
    >
      {adding ? <AddForm onClose={() => setAdding(false)} /> : null}
      <Loaded query={kbs} what="knowledge bases">
        {(rows) => {
          const open = rows.find((r) => r.name === picked) ?? rows[0];
          if (!open)
            return adding ? null : (
              <Empty title="No knowledge bases yet">
                Put documents in a folder of the workspace, then add that folder here.
              </Empty>
            );
          return (
            <div className="split-even">
              <Card title="Knowledge bases" flush>
                <Table
                  caption="Knowledge bases"
                  rows={rows}
                  rowKey={(r) => r.name}
                  columns={[
                    {
                      head: 'Name',
                      cell: (r) => (
                        <button
                          type="button"
                          className="pick"
                          aria-pressed={r === open}
                          onClick={() => setPicked(r.name)}
                        >
                          {r.name}
                        </button>
                      ),
                    },
                    { head: 'Source', cell: (r) => <span className="mono">{r.folder ?? r.sourceType}</span> },
                    { head: 'Who can see it', cell: (r) => r.access.join(', ') || 'Everyone' },
                  ]}
                />
              </Card>
              {can('EDITOR') ? <KbSearch key={open.name} name={open.name} topK={5} mode="HYBRID" /> : null}
            </div>
          );
        }}
      </Loaded>
    </Page>
  );
}

function AddForm({ onClose }: { onClose: () => void }) {
  const client = useQueryClient();
  const [name, setName] = useState('');
  const [folder, setFolder] = useState('');
  const [access, setAccess] = useState<string[]>([]);
  const add = useMutation({
    mutationFn: () =>
      ok(
        api.PUT('/api/v1/knowledge-bases/{name}', {
          params: { path: { name } },
          body: { folder: folder.trim(), access },
        }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: ['knowledgeBases'] }),
  });
  return (
    <Card title="Add a knowledge base">
      {add.data ? (
        <>
          <Notice tone="ok" title={`${add.data.name} is ready`}>
            Indexed {plural(add.data.documents, 'document')} as {plural(add.data.chunks, 'passage')}.
          </Notice>
          <div>
            <Button onClick={onClose}>Close</Button>
          </div>
        </>
      ) : (
        <form
          className="stack"
          onSubmit={(e) => {
            e.preventDefault();
            add.mutate();
          }}
        >
          <div className="grid-3">
            <TextField
              label="Name"
              mono
              value={name}
              onChange={setName}
              placeholder="coverage-rules"
              error={name !== '' && !NAME.test(name) && 'Use lowercase letters, digits and dashes.'}
              hint="Using an existing name indexes it again."
            />
            <TextField
              label="Folder"
              mono
              value={folder}
              onChange={setFolder}
              placeholder="kb/coverage"
              hint="Relative to the workspace."
            />
            <ListField
              label="Limit to groups (optional)"
              value={access}
              onChange={setAccess}
              hint="Empty means everyone. Separate with commas."
            />
          </div>
          <div className="actions">
            <Button type="submit" variant="primary" busy={add.isPending} disabled={!NAME.test(name) || !folder.trim()}>
              {add.isPending ? 'Indexing' : 'Add and index'}
            </Button>
            <Button onClick={onClose}>Cancel</Button>
          </div>
          <ErrorNotice error={add.error} title="The knowledge base was not added" />
        </form>
      )}
    </Card>
  );
}
