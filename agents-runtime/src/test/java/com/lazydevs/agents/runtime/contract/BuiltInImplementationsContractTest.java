package com.lazydevs.agents.runtime.contract;

import org.junit.jupiter.api.Nested;

import com.lazydevs.agents.runtime.kb.Chunker;
import com.lazydevs.agents.runtime.kb.HashingEmbedder;
import com.lazydevs.agents.runtime.kb.InMemoryKbIndex;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.run.InProcessRunExecutor;
import com.lazydevs.agents.runtime.run.RunExecutor;

/** The built-in implementations against their contracts. */
class BuiltInImplementationsContractTest {

    @Nested
    class InMemoryIndex extends KbIndexContract {
        @Override protected KbIndex newIndex(String name) { return new InMemoryKbIndex(name, new Chunker(400), new HashingEmbedder(256)); }
    }

    @Nested
    class InProcessExecutor extends RunExecutorContract {
        @Override protected RunExecutor newExecutor() { return new InProcessRunExecutor(); }
    }
}
