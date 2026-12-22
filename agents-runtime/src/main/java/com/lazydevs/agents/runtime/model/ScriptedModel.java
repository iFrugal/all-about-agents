package com.lazydevs.agents.runtime.model;

import java.util.function.Function;

/** A model whose answers come from code. For tests and offline demos; never presented as a real model. */
public final class ScriptedModel implements ModelClient {

    public interface Script {
        ModelReply reply(ModelRequest request) throws ModelException;
    }

    private final String id;
    private final Script script;

    public ScriptedModel(String id, Script script) {
        this.id = id;
        this.script = script;
    }

    public static ScriptedModel of(String id, Function<ModelRequest, String> text) {
        return new ScriptedModel(id, r -> ModelReply.text(text.apply(r)));
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public ModelReply complete(ModelRequest request) throws ModelException {
        return script.reply(request);
    }
}
