package com.lazydevs.agents.runtime.model;

import tools.jackson.databind.JsonNode;

/** A tool as the model sees it: name, description and JSON schema of its arguments. */
public record ToolSpec(String name, String description, JsonNode parameters) {}
