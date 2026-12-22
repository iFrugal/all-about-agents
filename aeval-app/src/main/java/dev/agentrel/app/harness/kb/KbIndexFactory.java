package dev.agentrel.app.harness.kb;

import dev.agentrel.harness.kb.KbIndex;

/** Creates the index behind a knowledge base. The default is in memory; replace this bean for Azure AI Search etc. */
public interface KbIndexFactory {
    KbIndex create(String tenant, String name);
}
