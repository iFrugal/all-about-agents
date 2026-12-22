import { useQuery } from '@tanstack/react-query';
import { q } from '../../api/queries';
import { ConfigsCard, RunsTable } from '../../components/EvalRuns';
import { Card, Code, CopyButton, Empty, Loaded } from '../../components/ui';
import { kindOf } from '../../lib/agent';
import { AgentPage, useAgent } from './workspace';

const starter = (name: string, isApi: boolean) => `name: ${name}-gold
dataset: datasets/${name}.jsonl
target:
  type: agent
  options:
    agent: ${name}
trials: 3
passThreshold: 0.8
experimentThreshold: 0.9
scorers:
${
  isApi
    ? `  - {name: exact, type: exact, weight: 1, gate: true}`
    : `  - {name: trajectory, type: tool_calls, weight: 2, gate: true}
  - {name: reply, type: contains, weight: 1}`
}`;

export function EvalsPage() {
  const { name, def, saved } = useAgent();
  const configs = useQuery(q.configs);
  const experiments = useQuery(q.experiments);
  const yaml = starter(name, kindOf(def) === 'api');
  return (
    <AgentPage
      title="Evals"
      lede="Tests that tell you whether a new version is better or worse, before anyone else uses it. They always run a saved version."
    >
      <Loaded query={configs} what="eval suites">
        {(rows) => {
          const mine = rows.filter((c) => c.agent === name);
          return mine.length ? (
            <ConfigsCard
              configs={mine}
              title="Suites for this agent"
              hint={
                saved
                  ? 'Runs use the newest saved version unless the suite names one.'
                  : 'Save the agent before you run one.'
              }
            />
          ) : (
            <Card
              title="Add the first suite"
              hint="Suites are files in the server's workspace, so they are reviewed and versioned with your code. Save this as a .yaml file there, and it appears here."
            >
              <Code label="Starter eval suite">{yaml}</Code>
              <div>
                <CopyButton value={yaml} label="Copy the file" />
              </div>
              <p className="hint">
                The dataset has one case per line: an input and what you expect. You can also build it from real
                traffic: open a trace and add it to a dataset.
              </p>
            </Card>
          );
        }}
      </Loaded>
      <Loaded query={experiments} what="eval runs">
        {(rows) => {
          const mine = rows.filter((r) => r.agentVersion?.startsWith(`${name}@`));
          return (
            <Card title="Runs of this agent" flush>
              {mine.length ? (
                <RunsTable rows={mine} caption="Runs of this agent" />
              ) : (
                <Empty title="No runs yet">Run a suite to see how this agent scores.</Empty>
              )}
            </Card>
          );
        }}
      </Loaded>
    </AgentPage>
  );
}
