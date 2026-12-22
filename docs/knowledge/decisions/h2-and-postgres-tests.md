---
type: Decision
title: "Tests on H2 and real Postgres"
description: "Tests use in-memory H2 in Postgres mode by default and real Postgres when AGENTS_TEST_PG_URL is set; CI runs both."
tags: [decision, testing]
---

H2 keeps the default build fast and offline. Some SQL passes on H2 and fails on Postgres (untyped null parameters), so store contracts and the whole server suite also run on Postgres 16 and 17 in CI, one fresh schema per test class (`TestDb.use`). See [agents-store-jdbc](../modules/agents-store-jdbc.md).
