---
type: Maven Module
title: "agents-store-jdbc"
description: "JDBC implementations of every store, Flyway migrations, and their auto-configuration."
resource: ../../../agents-store-jdbc/src/main
tags: [module, persistence]
---

# Holds
- `Jdbc*Store` classes using Spring's `JdbcClient`, registered by `JdbcStoresAutoConfiguration` as `@ConditionalOnMissingBean`.
- Flyway migrations `V1`..`V14` and `V20`..`V24` under `src/main/resources/db/migration` (append-only).
- `JdbcStoresContractTest` runs the contract suites on H2, or on Postgres when `AGENTS_TEST_PG_URL` is set. See [tests on H2 and Postgres](../decisions/h2-and-postgres-tests.md).

# Depends on
[agents-api](agents-api.md). This is the only module with SQL; see [stores behind interfaces](../decisions/stores-behind-interfaces.md).
