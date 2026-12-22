---
type: Maven Module
title: "agents-spring-boot-starter"
description: "Starter that pulls in the default implementations; each backs off for a user bean of the same type."
resource: ../../../agents-spring-boot-starter
tags: [module, spring]
---

Brings in [agents-store-jdbc](agents-store-jdbc.md), [agents-providers](agents-providers.md) and their auto-configuration. To replace a default, declare a bean of its interface and run the matching contract suite from [agents-api](agents-api.md).
