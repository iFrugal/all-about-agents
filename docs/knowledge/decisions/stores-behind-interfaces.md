---
type: Decision
title: "Stores behind interfaces with contract tests"
description: "All persistence goes through store interfaces in agents-api; SQL exists only in agents-store-jdbc."
tags: [decision, persistence, architecture]
---

- Any store can be replaced by declaring a bean of its interface; the default backs off (`@ConditionalOnMissingBean`).
- A replacement proves itself by running the contract suite from the test-jar.
- ArchUnit forbids `org.springframework.jdbc` and `store.jdbc` classes in the server.
- Concurrency belongs to the store: usage adds without losing updates, and the audit chain has a unique `(tenant_id, prev_hash)` index so concurrent writers cannot fork it.

See [store interfaces](../interfaces/stores.md).
