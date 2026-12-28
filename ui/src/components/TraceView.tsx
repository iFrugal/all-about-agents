import { useState } from 'react';
import type { SecurityEvent, Span, ToolCall, Trace } from '../api/types';
import { count, duration, cost, plural, text } from '../lib/format';
import { Card, Chip, Code, Empty, Facts, Notice } from './ui';

const KIND: Record<string, string> = {
  agent: 'Whole run',
  model: 'Model call',
  tool: 'Tool call',
  retrieval: 'Knowledge search',
  custom: 'Step',
};

const ms = (t: string | null) => (t ? new Date(t).getTime() : NaN);
const nameOf = (s: Span) => (s.name ?? s.type).replace(/^(chat|execute_tool|invoke_agent) /, '');

export function decision(call: ToolCall): { tone: 'ok' | 'warn'; label: string } {
  if (call.decision === 'denied') return { tone: 'warn', label: 'Blocked by the guard' };
  if (call.decision === 'approval_denied') return { tone: 'warn', label: 'Not approved' };
  return { tone: 'ok', label: 'Allowed' };
}

const HIDDEN = 'kb_access_limited';
const EVENT: Record<string, string> = {
  tool_denied: 'Tool call blocked',
  approval_denied: 'Not approved',
  injection_signal: 'Possible injection',
  egress_blocked: 'Request blocked',
  secret_redacted: 'Secret removed',
  output_sanitized: 'Output cleaned',
  [HIDDEN]: 'Passages left out',
};

export function SecurityEvents({ events }: { events: SecurityEvent[] }) {
  return (
    <ul className="plain-list">
      {events.map((e, i) => (
        <li key={i}>
          <Chip tone="warn">{EVENT[e.type] ?? e.type.replaceAll('_', ' ')}</Chip>{' '}
          {e.toolName ? <code>{e.toolName}</code> : null} {e.detail}
        </li>
      ))}
    </ul>
  );
}

/** Says why an answer may lack something the reader knows is in the knowledge base. */
export function Hidden({ notices }: { notices: string[] }) {
  if (!notices.length) return null;
  return (
    <Notice tone="warn" title="Some passages were left out">
      {[...new Set(notices)].map((n) => (
        <p key={n}>{n.charAt(0).toUpperCase() + n.slice(1)}.</p>
      ))}
    </Notice>
  );
}

export function ToolCalls({ calls }: { calls: ToolCall[] }) {
  if (!calls.length) return <p className="hint">No tools were called.</p>;
  return (
    <ol className="calls">
      {calls.map((c, i) => {
        const d = decision(c);
        return (
          <li key={i}>
            <div>
              <span className="mono strong">{c.name}</span> <Chip tone={d.tone}>{d.label}</Chip>
            </div>
            <Code light label={`Arguments of ${c.name}`}>
              {text(c.arguments)}
            </Code>
            {c.error ? <p className="field-error">{c.error}</p> : null}
          </li>
        );
      })}
    </ol>
  );
}

/** A step's cost is null when its model has no price. Older traces hold 0 there, which only the total can tell apart. */
const spanCost = (s: Span, { usage }: Trace) =>
  cost(s.cost ?? 0, s.cost == null || (usage.costUnknown && usage.costUsd === 0));

/** What the agent did, step by step, on one time axis. Everything in a trace is untrusted and shown as text. */
export function TraceView({ trace }: { trace: Trace }) {
  const [picked, setPicked] = useState<string | null>(null);
  const start = ms(trace.start);
  const total = Math.max(ms(trace.end) - start, 1);
  const steps = trace.spans.filter((s) => s.parentId !== null);
  const span = trace.spans.find((s) => s.id === picked) ?? steps[0] ?? trace.spans[0];
  const hidden = trace.securityEvents.filter((e) => e.type === HIDDEN);
  const events = trace.securityEvents.filter((e) => e.type !== HIDDEN);
  return (
    <>
      <Hidden notices={hidden.map((e) => e.detail ?? '')} />
      <div className="split">
        <Card
          title="Steps"
          hint={`${plural(steps.length, 'step')} in ${duration(total)}. Select one to see what went in and out.`}
        >
          {steps.length ? (
            <ol className="waterfall">
              {steps.map((s) => {
                const left = Math.min(Math.max(((ms(s.start) - start) / total) * 100, 0), 99) || 0;
                const width = Math.min(Math.max(((ms(s.end) - ms(s.start)) / total) * 100, 0.8), 100 - left) || 0.8;
                return (
                  <li key={s.id}>
                    <button type="button" aria-pressed={s.id === span?.id} onClick={() => setPicked(s.id)}>
                      <span className="step-name">
                        <span>{nameOf(s)}</span>
                        <small>
                          {KIND[s.type] ?? s.type}
                          {s.error ? ', failed' : ''}
                        </small>
                      </span>
                      <span className="step-track" aria-hidden>
                        <span
                          className={s.error ? 'step-bar failed' : 'step-bar'}
                          style={{ insetInlineStart: `${left}%`, width: `${width}%` }}
                        />
                      </span>
                    </button>
                  </li>
                );
              })}
            </ol>
          ) : (
            <Empty title="No steps were recorded">
              The sender reported only the final output. Tool calls, if any, are listed below.
            </Empty>
          )}
        </Card>
        {span ? (
          <Card title={nameOf(span)} hint={KIND[span.type] ?? span.type}>
            <Facts
              items={[
                ['Duration', duration(Math.max(ms(span.end) - ms(span.start), 0) || 0)],
                ...(span.tokens != null ? ([['Tokens', count(span.tokens)]] as [string, string][]) : []),
                ...(span.tokens ? ([['Cost', spanCost(span, trace)]] as [string, string][]) : []),
              ]}
            />
            {span.error ? <p className="field-error">{span.error}</p> : null}
            {text(span.input) ? (
              <div>
                <h3>Went in</h3>
                <Code label="Step input">{text(span.input)}</Code>
              </div>
            ) : null}
            {text(span.output) ? (
              <div>
                <h3>Came out</h3>
                <Code label="Step output">{text(span.output)}</Code>
              </div>
            ) : null}
          </Card>
        ) : null}
      </div>
      <div className="split">
        <Card title="Final output">
          {trace.error ? <p className="field-error">{trace.error}</p> : null}
          {trace.output != null ? (
            <Code label="Final output">{text(trace.output)}</Code>
          ) : (
            <p className="hint">The run ended without an output.</p>
          )}
        </Card>
        <Card title="Tool calls" hint="The guard checks every call before it leaves the platform.">
          <ToolCalls calls={trace.toolCalls} />
        </Card>
      </div>
      {events.length ? (
        <Card title="Security events">
          <SecurityEvents events={events} />
        </Card>
      ) : null}
    </>
  );
}
