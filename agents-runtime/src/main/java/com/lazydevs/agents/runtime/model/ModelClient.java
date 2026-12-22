package com.lazydevs.agents.runtime.model;

/** One model at one provider, such as "anthropic:claude-sonnet-5-6". Implementations live outside this module. */
public interface ModelClient {
    String id();

    ModelReply complete(ModelRequest request) throws ModelException;
}
