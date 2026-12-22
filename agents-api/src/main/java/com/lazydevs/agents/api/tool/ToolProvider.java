package com.lazydevs.agents.api.tool;

import java.util.List;

import com.lazydevs.agents.eval.security.Tool;

/**
 * Tools the platform offers to every agentic agent of a tenant, next to the HTTP tools an agent defines for itself.
 * An agent uses one by listing its name in {@code agent.tools}. Declare a bean of this type to plug tools in.
 *
 * <p>Calls go through the same guard as any other tool. The tenant is fixed when the tool is handed out, so a tool
 * never takes the tenant from the model.
 */
public interface ToolProvider {

    /** The tools this tenant may use. Names must be unique across providers. */
    List<Tool> tools(String tenant);
}
