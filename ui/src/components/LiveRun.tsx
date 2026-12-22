import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { apiOrigin, session } from '../api/client';
import { applyEvent, emptyRun, waitingOn, type LiveRun } from '../lib/live';
import { stream } from '../lib/sse';
import { text } from '../lib/format';
import { DecideButtons, SideEffectChip } from './Approvals';
import { Card, Chip, Code, Notice } from './ui';

/**
 * Follows a run's events while it works. If the connection drops it reconnects from the last event it saw, and when
 * the run ends it refreshes the run so the stored trace takes over.
 */
export function useRunEvents(id: string, active: boolean): LiveRun {
  const client = useQueryClient();
  const [run, setRun] = useState<LiveRun>(emptyRun);
  useEffect(() => {
    if (!active) return;
    const abort = new AbortController();
    let lastId: string | undefined;
    let done = false;
    void (async () => {
      for (let attempt = 0; attempt < 5 && !done && !abort.signal.aborted; attempt++) {
        try {
          await stream(`${apiOrigin}/api/v1/agent-runs/${encodeURIComponent(id)}/events`, {
            token: session.get(),
            lastEventId: lastId,
            signal: abort.signal,
            onEvent: (e) => {
              if (e.id) lastId = e.id;
              if (e.event === 'finished' || e.event === 'state') done = true;
              if (e.event.startsWith('approval_')) void client.invalidateQueries({ queryKey: ['approvals'] });
              setRun((r) => applyEvent(r, e));
            },
          });
          if (done) break;
        } catch {
          if (abort.signal.aborted) return;
        }
        await new Promise((r) => setTimeout(r, 1000 * (attempt + 1)));
      }
      if (!abort.signal.aborted) await client.invalidateQueries({ queryKey: ['agentRuns'] });
    })();
    return () => abort.abort();
  }, [id, active, client]);
  return run;
}

const DECISION: Record<string, { tone: 'ok' | 'bad' | 'warn' | 'plain'; label: string }> = {
  allowed: { tone: 'ok', label: 'Ran' },
  denied: { tone: 'bad', label: 'Refused by the guard' },
  approval_denied: { tone: 'bad', label: 'Not approved' },
  error: { tone: 'bad', label: 'Failed' },
};

/** The run as it happens. Model text is a preview, shown as plain text; the stored trace replaces it at the end. */
export function LiveView({ run }: { run: LiveRun }) {
  const waiting = waitingOn(run);
  return (
    <Card title="Live" hint="What the agent is doing now. Text appears as the model writes it.">
      <div className="stack" aria-live="polite">
        {waiting?.approval ? (
          <Notice tone="warn" title={`Waiting for approval to run ${waiting.tool}`}>
            <div className="stack">
              <p>
                {waiting.approval.reason || 'This tool needs a person to approve it.'}{' '}
                <SideEffectChip value={waiting.approval.sideEffect} />
              </p>
              <Code light label="Arguments">
                {text(waiting.arguments ?? {})}
              </Code>
              <DecideButtons id={waiting.approval.id} />
            </div>
          </Notice>
        ) : null}
        {run.stored ? (
          <p className="hint">This run is working on another server. Its state updates here as it goes.</p>
        ) : null}
        {run.steps.length ? (
          <ol className="live-steps">
            {run.steps.map((s, i) => (
              <li
                key={`${s.step}-${i}`}
                className="live-step"
                data-current={i === run.steps.length - 1 && !run.finished}
              >
                <strong>
                  Step {s.step}
                  {s.model ? <span className="hint"> · {s.model}</span> : null}
                </strong>
                {s.text ? <p className="live-text">{s.text}</p> : null}
                {s.tools.map((t, j) => (
                  <div key={j} className="live-tool">
                    <span className="mono">{t.tool}</span>
                    {t.approval ? (
                      <Chip
                        tone={
                          t.approval.status === 'approved' ? 'ok' : t.approval.status === 'pending' ? 'warn' : 'bad'
                        }
                      >
                        {t.approval.status === 'pending' ? 'Waiting for approval' : `Approval ${t.approval.status}`}
                      </Chip>
                    ) : null}
                    {t.outcome ? (
                      <Chip tone={DECISION[t.outcome.decision]?.tone ?? 'plain'}>
                        {DECISION[t.outcome.decision]?.label ?? t.outcome.decision}
                      </Chip>
                    ) : t.approval?.status === 'pending' ? null : (
                      <Chip>Running</Chip>
                    )}
                  </div>
                ))}
              </li>
            ))}
          </ol>
        ) : (
          <p className="hint">Starting.</p>
        )}
      </div>
    </Card>
  );
}
