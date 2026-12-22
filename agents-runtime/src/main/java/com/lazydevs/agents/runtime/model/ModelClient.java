package com.lazydevs.agents.runtime.model;

/** One model at one provider, such as "anthropic:claude-sonnet-5-6". Implementations live outside this module. */
public interface ModelClient {
    String id();

    ModelReply complete(ModelRequest request) throws ModelException;

    /**
     * Like {@link #complete}, sending text to {@code sink} as it is generated. The returned reply is the whole reply,
     * tool calls included. Clients that cannot stream send the whole text once, which is the default.
     */
    default ModelReply stream(ModelRequest request, DeltaSink sink) throws ModelException {
        ModelReply reply = complete(request);
        if (reply.text() != null && !reply.text().isEmpty()) {
            sink.delta(reply.text());
        }
        return reply;
    }
}
