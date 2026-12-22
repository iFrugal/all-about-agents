import type { AgentKind } from '../api/types';

const MODES: { value: AgentKind; title: string; what: string; best: string }[] = [
  {
    value: 'api',
    title: 'API mode',
    what: 'One request in, one structured answer out. The caller sends data and a prompt, and gets JSON that matches your schema.',
    best: 'Best for extraction, classification and scoring inside your own product.',
  },
  {
    value: 'agentic',
    title: 'Fully agentic',
    what: 'You give a task. The agent decides which models and tools to use, and stops when it is done or reaches a limit.',
    best: 'Best for multi-step work where the path is not known up front.',
  },
];

export function ModePicker({ value, onChange }: { value: AgentKind; onChange: (kind: AgentKind) => void }) {
  return (
    <fieldset className="modes">
      <legend className="sr-only">How the agent works</legend>
      {MODES.map((m) => (
        <label key={m.value} data-on={m.value === value}>
          <input type="radio" name="mode" checked={m.value === value} onChange={() => onChange(m.value)} />
          <span>
            <strong>{m.title}</strong>
            <span>{m.what}</span>
            <span className="ink">{m.best}</span>
          </span>
        </label>
      ))}
    </fieldset>
  );
}
