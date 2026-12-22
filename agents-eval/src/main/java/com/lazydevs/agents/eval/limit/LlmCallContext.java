package com.lazydevs.agents.eval.limit;

import java.util.concurrent.Callable;

/**
 * Who a model call is made for. The platform binds the tenant around agent runs and evals, so per-tenant LLM rate
 * limits apply to every model call made inside, however deep. Unbound means no tenant limit.
 */
public final class LlmCallContext {

    public static final ScopedValue<String> TENANT = ScopedValue.newInstance();

    private LlmCallContext() {}

    public static String tenant() {
        return TENANT.isBound() ? TENANT.get() : null;
    }

    /** Runs {@code op} with the tenant bound (unbound when tenant is null). */
    public static <T> T call(String tenant, Callable<T> op) throws Exception {
        return tenant == null ? op.call() : ScopedValue.where(TENANT, tenant).call(op::call);
    }

    /** Carries the caller's tenant and {@link RateLimitWait} into a task on another thread (executor threads do not inherit them). */
    public static <T> Callable<T> propagate(Callable<T> task) {
        String tenant = tenant();
        Callable<T> scoped = tenant == null ? task : () -> ScopedValue.where(TENANT, tenant).call(task::call);
        if (!RateLimitWait.CURRENT.isBound()) return scoped;
        RateLimitWait wait = RateLimitWait.CURRENT.get();
        return () -> wait.call(scoped::call);
    }
}
