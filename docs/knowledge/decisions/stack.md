---
type: Decision
title: "Java 25, Spring Boot 4.2, Spring AI 2.1"
description: "The platform is a Java 25 Maven multi-module build on Spring Boot 4.2 and Spring AI 2.1, laid out like other iFrugal projects."
tags: [decision, stack]
---

- Java 25 for virtual threads and `ScopedValue`; Jackson 3; Flyway; JdbcClient.
- Maven parent and release setup follow iFrugal/all-about-persistence; module layout (contracts, engine, implementations, starter, server) follows iFrugal/notification-service.
- The engine modules stay free of Spring so they can be embedded anywhere; Spring appears only in auto-configuration and the server. See [modules](../modules/index.md).
