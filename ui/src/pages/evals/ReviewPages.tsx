import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { api, ok } from '../../api/client';
import { q } from '../../api/queries';
import { Page } from '../../components/Page';
import { ToolCalls } from '../../components/TraceView';
import {
  Button,
  Card,
  Chip,
  Code,
  Empty,
  ErrorNotice,
  Facts,
  Loaded,
  Segmented,
  Table,
  TextArea,
} from '../../components/ui';
import { pct, text, when } from '../../lib/format';

const verdict = (pass: boolean) => <Chip tone={pass ? 'ok' : 'bad'}>{pass ? 'Pass' : 'Fail'}</Chip>;
const WHY: Record<string, string> = {
  failed: 'The judge failed it',
  borderline: 'Close call',
  sample: 'Random sample',
};

export function ReviewsPage() {
  const [status, setStatus] = useState<'open' | 'labeled'>('open');
  const items = useQuery(q.reviews(status));
  return (
    <Page
      title="Review"
      lede="Give your own verdict on answers an LLM judge has scored. Your labels measure how far the judge can be trusted."
      crumbs={[{ label: 'Review' }]}
    >
      <div>
        <Segmented
          label="Items to show"
          value={status}
          onChange={setStatus}
          options={[
            { value: 'open', label: 'To review' },
            { value: 'labeled', label: 'Done' },
          ]}
        />
      </div>
      <Loaded query={items} what="review items">
        {(rows) =>
          rows.length ? (
            <Card flush>
              <Table
                caption="Review items"
                rows={rows}
                rowKey={(r) => r.id}
                columns={[
                  {
                    head: 'Case',
                    cell: (r) => (
                      <Link to={`/reviews/${r.id}`} className="strong">
                        {r.caseId}
                      </Link>
                    ),
                  },
                  { head: 'Judge', cell: (r) => r.scorer },
                  { head: 'Why it is here', cell: (r) => WHY[r.reason] ?? r.reason },
                  {
                    head: 'Run',
                    cell: (r) => (
                      <Link to={`/evals/${r.experimentId}`} className="mono">
                        {r.experimentId}
                      </Link>
                    ),
                  },
                ]}
              />
            </Card>
          ) : status === 'open' ? (
            <Empty title="Nothing to review">Open an eval run that uses an LLM judge and send its verdicts here.</Empty>
          ) : (
            <Empty title="Nothing reviewed yet">Items move here after someone gives a verdict.</Empty>
          )
        }
      </Loaded>
    </Page>
  );
}

export function ReviewItemPage() {
  const { id = '' } = useParams();
  return <Item key={id} id={id} />;
}

function Item({ id }: { id: string }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const detail = useQuery(q.review(id));
  const open = useQuery(q.reviews('open'));
  const [comment, setComment] = useState('');
  const label = useMutation({
    mutationFn: (pass: boolean) =>
      ok(
        api.PUT('/api/v1/reviews/{id}/label', {
          params: { path: { id } },
          body: { pass, comment: comment.trim() || null },
        }),
      ),
    onSuccess: async () => {
      const next = open.data?.find((r) => r.id !== id);
      await client.invalidateQueries({ queryKey: ['reviews'] });
      void navigate(next ? `/reviews/${next.id}` : '/reviews');
    },
  });
  return (
    <Page
      title={detail.data?.item.caseId ?? 'Review item'}
      lede="Read what the agent did and decide if it should pass. The judge's verdict stays hidden until you give yours, so it does not sway you."
      crumbs={[{ label: 'Review', to: '/reviews' }, { label: detail.data?.item.caseId ?? id }]}
      status={open.data ? <Chip>{open.data.length} to review</Chip> : null}
    >
      <Loaded query={detail} what="this item">
        {(d) => {
          const done = d.labels.length > 0;
          return (
            <div className="split">
              <div className="stack-lg">
                <Card title="Request">
                  {d.input != null ? (
                    <Code light label="Request">
                      {text(d.input)}
                    </Code>
                  ) : (
                    <p className="hint">This run did not record what the agent was asked.</p>
                  )}
                </Card>
                <Card title="Reply">
                  <Code light label="Reply">
                    {text(d.output) || 'No output'}
                  </Code>
                </Card>
                <Card title="Tool calls">
                  <ToolCalls calls={d.toolCalls} />
                </Card>
                {d.endState != null ? (
                  <Card title="End state" hint="What the agent left behind when it finished.">
                    <Code light label="End state">
                      {text(d.endState)}
                    </Code>
                  </Card>
                ) : null}
              </div>
              <aside className="stack-lg">
                <Card title={done ? 'Change your verdict' : 'Your verdict'} hint={`Scored by ${d.item.scorer}`}>
                  <TextArea label="Comment (optional)" rows={3} value={comment} onChange={setComment} />
                  <div className="actions">
                    <Button variant="primary" busy={label.isPending} onClick={() => label.mutate(true)}>
                      Pass
                    </Button>
                    <Button variant="danger" busy={label.isPending} onClick={() => label.mutate(false)}>
                      Fail
                    </Button>
                  </div>
                  <ErrorNotice error={label.error} title="Your verdict was not saved" />
                </Card>
                {done ? (
                  <Card title="The judge">
                    <Facts
                      items={[
                        ['Verdict', verdict(d.item.judgePass)],
                        ['Score', pct(d.item.judgeValue, 0)],
                      ]}
                    />
                    <p>{d.item.reasoning ?? d.judge?.reason}</p>
                  </Card>
                ) : null}
                {done ? (
                  <Card title="Verdicts from people">
                    <ul className="plain-list">
                      {d.labels.map((l) => (
                        <li key={l.actor + l.createdAt}>
                          {verdict(l.humanPass)} {l.actor}, {when(l.createdAt)}
                          {l.comment ? <p>{l.comment}</p> : null}
                        </li>
                      ))}
                    </ul>
                  </Card>
                ) : null}
              </aside>
            </div>
          );
        }}
      </Loaded>
    </Page>
  );
}
