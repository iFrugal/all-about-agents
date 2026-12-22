package dev.agentrel.harness.contract;

import org.junit.jupiter.api.Nested;

import dev.agentrel.harness.kb.Chunker;
import dev.agentrel.harness.kb.HashingEmbedder;
import dev.agentrel.harness.kb.InMemoryKbIndex;
import dev.agentrel.harness.kb.KbIndex;
import dev.agentrel.harness.run.InProcessRunExecutor;
import dev.agentrel.harness.run.RunExecutor;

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
