---
type: Decision
title: "Any LLM provider, Azure OpenAI first"
description: "Models are addressed as provider:model; Azure OpenAI, OpenAI-compatible servers and Anthropic work through Spring AI."
tags: [decision, llm]
---

Azure OpenAI is the first target (API key or Entra ID; the model part of an id is the deployment name). More providers come from `providers.yaml`, which names the environment variable holding a key, never the key. See [agents-providers](../modules/agents-providers.md).
