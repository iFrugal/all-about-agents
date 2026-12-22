# all-about-agents

Agent harness and eval platform. Java 25, Spring Boot 4.2, Spring AI 2.1, Maven multi-module, React UI in `ui/`.
The design (modules, interfaces, flows, decisions) is in the knowledge bundle at [docs/knowledge/](docs/knowledge/index.md).
Read the concept that matches your change before editing; keep it up to date when you change what it describes.

## Commands

```bash
./mvnw -Dgpg.skip=true install                 # full build, all tests on H2 (add -o offline, -DskipUi without the UI)
./mvnw -Dgpg.skip=true -DskipUi test -pl agents-server -Dtest=LiveHarnessTest   # one test class
AGENTS_TEST_PG_URL=jdbc:postgresql://localhost:5432/agents_test AGENTS_TEST_PG_USER=postgres \
  ./mvnw -Dgpg.skip=true -DskipUi verify -pl agents-store-jdbc,agents-tools-read-easy,agents-server -am   # on Postgres
./scripts/ci-self-check.sh                      # the platform's own gates must catch the demo regressions
java -jar agents-server/target/all-about-agents.jar serve    # UI and API on 127.0.0.1:8787
cd ui && npm run lint && npm run typecheck && npx vitest run && npx playwright test   # e2e needs the built jar
```

After changing a REST endpoint or its records, regenerate the API description and the UI types, and commit both:
`./mvnw -Dgpg.skip=true -DskipUi test -pl agents-server -Dtest=OpenApiContractTest -Dopenapi.update=true` then
`cd ui && npm run api:types`. `OpenApiContractTest` and `npm run api:check` fail when they drift.

## Architecture rules

- Layering, enforced by ArchUnit (`agents-server/src/test/.../architecture/ArchitectureTest.java`): `agents-eval`,
  `agents-runtime` and `agents-api` have no Spring; `agents-server` uses interfaces only, never `store.jdbc` or
  auto-configuration classes, and never touches `org.springframework.jdbc`. All SQL lives in `agents-store-jdbc`
  behind a store interface in `agents-api`.
- Every store has a contract suite in `agents-api`'s test-jar; a new store method gets a contract test, and
  `JdbcStoresContractTest` runs it on H2 and Postgres.
- Every implementation is a `@ConditionalOnMissingBean` default, so a user's bean of the same interface replaces it.
- Flyway migrations are append-only (`agents-store-jdbc/src/main/resources/db/migration`); never edit a released one.
  Two branches are in flight: `feature/platform-gaps` uses V10 to V19 and `fix/eval-accuracy` uses V20 and up; combine them before upgrading a real database.

## Security defaults (do not weaken)

- Keys only from the environment or a gitignored `.env`; config names the env var, never the key.
  `SecretRedactor` runs on traces, errors, logs and streamed text.
- Tool calls go through `ToolGuard`: deny by default, JSON Schema on arguments, budgets, scopes, taint tracking.
  Irreversible tools need human approval; unattended runs and evals deny.
- Tool results, retrieved passages and caller data are untrusted content (spotlighted); judges see agent output
  as untrusted data.
- Every query is scoped by tenant. The platform audit log is hash-chained.

## Gotchas

- Postgres-only failures: an untyped `? is null` parameter fails on Postgres but passes on H2. Write
  `cast(? as varchar) is null`. Run the Postgres suite for any SQL change.
- New `@SpringBootTest` classes call `TestDb.use(registry, "name")` so each class gets its own Postgres schema.
- `RedactingDeltaSink` holds back the last few words of streamed text, so streaming tests need enough words.
- The tenant of an LLM call travels in a `ScopedValue` (`LlmCallContext`); work handed to another thread must go
  through `LlmCallContext.propagate`.
- `openapi-fetch` captures `fetch` at creation: in UI tests spy on `api.POST`/`api.GET`, not the global fetch.
- UI typecheck uses `noUncheckedIndexedAccess`.
- Commits that add fake credentials to tests must add them to `.gitleaks.toml`, or the CI secret scan fails.
