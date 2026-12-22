import type { SseEvent } from './sse';

/** What a live agentic run has done so far, built from its events. */
export interface LiveStep {
  step: number;
  text: string;
  model?: string;
  tools: LiveTool[];
}

export interface LiveTool {
  tool: string;
  arguments: unknown;
  outcome?: { ok: boolean; decision: string };
  approval?: { id: string; status: 'pending' | string; reason: string; sideEffect: string };
}

export interface LiveRun {
  steps: LiveStep[];
  lastId?: string;
  finished?: { status: string; answer: string | null; traceId: string | null };
  /** Set when this server has no events for the run, only its stored state. */
  stored?: { status: string };
  /** The model was switched mid-reply; the text of that step started over. */
  restarts: number;
}

export const emptyRun = (): LiveRun => ({ steps: [], restarts: 0 });

const obj = (d: unknown): Record<string, unknown> =>
  typeof d === 'object' && d !== null ? (d as Record<string, unknown>) : {};
const str = (v: unknown, fallback = ''): string => (typeof v === 'string' ? v : fallback);

function current(run: LiveRun): LiveStep {
  const last = run.steps.at(-1);
  if (last) return last;
  const first: LiveStep = { step: 1, text: '', tools: [] };
  run.steps.push(first);
  return first;
}

/** Applies one event. Returns a new object so React sees the change. */
export function applyEvent(prev: LiveRun, e: SseEvent): LiveRun {
  const run: LiveRun = { ...prev, steps: prev.steps.map((s) => ({ ...s, tools: [...s.tools] })) };
  if (e.id) run.lastId = e.id;
  const d = obj(e.data);
  switch (e.event) {
    case 'step':
      run.steps.push({ step: typeof d.step === 'number' ? d.step : run.steps.length + 1, text: '', tools: [] });
      break;
    case 'text':
      current(run).text += str(d.text);
      break;
    case 'restart':
      current(run).text = '';
      run.restarts += 1;
      break;
    case 'model':
      current(run).model = str(d.model);
      break;
    case 'tool_call':
      current(run).tools.push({ tool: str(d.tool), arguments: d.arguments });
      break;
    case 'approval_requested': {
      const t = [...current(run).tools].reverse().find((x) => x.tool === str(d.tool) && !x.outcome);
      const approval = {
        id: str(d.approvalId),
        status: 'pending',
        reason: str(d.reason),
        sideEffect: str(d.sideEffect),
      };
      if (t) t.approval = approval;
      else current(run).tools.push({ tool: str(d.tool), arguments: null, approval });
      break;
    }
    case 'approval_decided':
      for (const s of run.steps)
        for (const t of s.tools)
          if (t.approval?.id === str(d.approvalId)) t.approval = { ...t.approval, status: str(d.status) };
      break;
    case 'tool_result': {
      const t = [...current(run).tools].reverse().find((x) => x.tool === str(d.tool) && !x.outcome);
      if (t) t.outcome = { ok: d.ok === true, decision: str(d.decision) };
      break;
    }
    case 'finished':
      run.finished = {
        status: str(d.status, 'failed'),
        answer: typeof d.answer === 'string' ? d.answer : null,
        traceId: typeof d.traceId === 'string' ? d.traceId : null,
      };
      break;
    case 'state':
      run.stored = { status: str(d.status) };
      break;
    default:
      break;
  }
  return run;
}

/** The approval a run is waiting on, if any. */
export function waitingOn(run: LiveRun): LiveTool | undefined {
  for (const s of run.steps) for (const t of s.tools) if (t.approval?.status === 'pending') return t;
  return undefined;
}
