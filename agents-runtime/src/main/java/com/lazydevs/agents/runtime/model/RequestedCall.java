package com.lazydevs.agents.runtime.model;

import tools.jackson.databind.JsonNode;

/** A tool call the model asked for. Nothing runs until the tool guard allows it. */
public record RequestedCall(String id, String name, JsonNode arguments) {}
