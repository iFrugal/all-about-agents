---
type: Maven Module
title: "agents-demo"
description: "Offline retail demo environment and simulated provider; not published."
resource: ../../../agents-demo
tags: [module, demo]
---

A tau-bench-style retail workspace with tools and an end-state database, plus a simulated provider whose model can be swapped silently. `scripts/demo.sh` and `scripts/ci-self-check.sh` use it to show the [canary](../flows/canary-drift.md) catching a model swap and the gate blocking a prompt regression. Only the server's `DemoCommand` may depend on it (ArchUnit).
