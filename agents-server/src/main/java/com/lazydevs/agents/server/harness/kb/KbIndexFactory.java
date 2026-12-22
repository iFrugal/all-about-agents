package com.lazydevs.agents.server.harness.kb;

import com.lazydevs.agents.runtime.kb.KbIndex;

/** Creates the index behind a knowledge base. The default is in memory; replace this bean for Azure AI Search etc. */
public interface KbIndexFactory {
    KbIndex create(String tenant, String name);
}
