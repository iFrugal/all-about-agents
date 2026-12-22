import { useQuery } from '@tanstack/react-query';
import { q } from '../../api/queries';
import { Page } from '../../components/Page';
import { Card, Chip, Code, Loaded, Table } from '../../components/ui';

const EXAMPLE = `agents:
  providers:
    - name: my-gateway
      type: openai-compatible
      endpoint: https://llm.example.com/v1
      apiKeyEnv: MY_GATEWAY_KEY
      prices: # dollars per million tokens, from your contract
        - model: my-model
          inputPerMillion: 111
          outputPerMillion: 222
    - name: openai # prices for a built-in provider
      prices:
        - model: my-other-model
          inputPerMillion: 111
          outputPerMillion: 222`;

export function ProvidersPage() {
  const providers = useQuery(q.providers);
  return (
    <Page
      title="Model providers"
      lede="Where models can be called. Credentials live in the server's environment, so this page shows whether each one is set and never its value."
      crumbs={[{ label: 'Model providers' }]}
    >
      <Loaded query={providers} what="providers">
        {(rows) => (
          <Card flush>
            <Table
              caption="Model providers"
              rows={rows}
              rowKey={(p) => p.name}
              columns={[
                { head: 'Provider', cell: (p) => <span className="mono strong">{p.name}</span> },
                { head: 'Type', cell: (p) => p.type },
                { head: 'Endpoint', cell: (p) => <span className="mono">{p.endpoint ?? 'Provider default'}</span> },
                { head: 'Models allowed', cell: (p) => <span className="wrap">{p.models.join(', ') || 'Any'}</span> },
                {
                  head: 'Prices set',
                  cell: (p) => <span className="wrap">{p.pricedModels.join(', ') || 'None'}</span>,
                },
                {
                  head: 'State',
                  cell: (p) =>
                    p.ready ? (
                      <Chip tone="ok">Ready</Chip>
                    ) : (
                      <span className="wrap">
                        <Chip tone="warn">Not ready</Chip> {p.problem}
                      </span>
                    ),
                },
              ]}
            />
          </Card>
        )}
      </Loaded>
      <Card
        title="Add a provider"
        hint="Any server that speaks the OpenAI API works. Add it to providers.yaml on the server, set the environment variable it names, and restart. Without a price, the cost of a model is shown as unknown and cost limits cannot stop it."
      >
        <Code label="Example providers.yaml">{EXAMPLE}</Code>
      </Card>
    </Page>
  );
}
