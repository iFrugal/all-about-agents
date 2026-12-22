import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import type { SuiteSource } from '../../api/types';
import { useSession } from '../../app/session';
import { Page } from '../../components/Page';
import { Button, Card, ErrorNotice, Loaded, Notice, TextArea, TextField } from '../../components/ui';

const TEMPLATE = `name: my-suite
dataset: datasets/my-cases.jsonl
target: {type: agent, options: {agent: my-agent}}
trials: 1
scorers:
  - {name: schema, type: json_schema, gate: true, config: {schema: {type: object}}}
`;

/** Read or edit one eval suite. Saving needs an admin, and names the version it replaces. */
export function SuitePage() {
  const [params] = useSearchParams();
  const path = params.get('path');
  const source = useQuery({ ...q.suiteSource(path ?? ''), enabled: !!path });
  return (
    <Page
      title={path ? `Suite ${path}` : 'New suite'}
      lede="A suite names a dataset, the agent or endpoint to test, and how to score it. Suites that run commands, call other HTTP endpoints or read environment variables can only be changed in the workspace files."
      crumbs={[{ label: 'Eval runs', to: '/evals' }, { label: path ?? 'New suite' }]}
    >
      {path ? (
        <Loaded query={source} what="the suite">
          {(s) => <Editor key={s.path} source={s} />}
        </Loaded>
      ) : (
        <Editor source={null} />
      )}
    </Page>
  );
}

function Editor({ source }: { source: SuiteSource | null }) {
  const { can } = useSession();
  const client = useQueryClient();
  const navigate = useNavigate();
  const [path, setPath] = useState(source?.path ?? 'suites.yaml');
  const [yaml, setYaml] = useState(source?.yaml ?? TEMPLATE);
  const [base, setBase] = useState(source?.hash ?? null);
  const admin = can('ADMIN');
  const save = useMutation({
    mutationFn: () => ok(api.PUT('/api/v1/suites', { body: { path: path.trim(), yaml, baseHash: base } })),
    onSuccess: (saved) => {
      setBase(saved.hash);
      void client.invalidateQueries({ queryKey: ['configs'] });
      client.setQueryData(q.suiteSource(saved.path).queryKey, saved);
      if (!source) void navigate(`/suites/edit?path=${encodeURIComponent(saved.path)}`, { replace: true });
    },
  });
  return (
    <Card title={source ? 'YAML' : 'New suite'} hint={admin ? undefined : 'Only an administrator can change suites.'}>
      {source ? null : (
        <TextField
          label="File"
          hint="A .yaml path inside the workspace, in a folder that exists."
          value={path}
          onChange={setPath}
          mono
        />
      )}
      <TextArea label="Suite" rows={18} value={yaml} onChange={setYaml} mono />
      {admin ? (
        <div className="actions">
          <Button variant="primary" busy={save.isPending} onClick={() => save.mutate()}>
            {source ? 'Save the suite' : 'Create the suite'}
          </Button>
        </div>
      ) : null}
      {save.error ? <ErrorNotice error={save.error} title="Not saved" /> : null}
      {save.isSuccess && !save.isPending ? (
        <Notice tone="ok" title="Saved">
          Runs started from now on use this version.
        </Notice>
      ) : null}
    </Card>
  );
}
