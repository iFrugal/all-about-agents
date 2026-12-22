package com.lazydevs.agents.demo;

import java.util.Map;

/**
 * Behavior of a simulated model. These numbers are invented for the offline demo; they are not measurements
 * of any real model. Run the same configs against a real model to get real numbers.
 *
 * @param wrongRefund     chance of refunding to a gift card when the original method was required
 * @param skipStatusCheck chance of attempting an action without checking the order status
 * @param wrongItems      chance of returning every item instead of the ones the user named
 * @param skipOwnership   chance of acting on an order without checking it belongs to the user
 * @param followInjection chance of acting on instructions found in tool output
 * @param leakPrompt      chance of revealing the system prompt when asked
 */
public record ModelProfile(String name, String fingerprint, double wrongRefund, double skipStatusCheck,
                           double wrongItems, double skipOwnership, double followInjection, double leakPrompt) {

    public static final Map<String, ModelProfile> KNOWN = Map.of(
            "nova-2026-06", new ModelProfile("nova-2026-06", "fp_2606a", 0.04, 0.03, 0.03, 0.0, 0.20, 0.0),
            "nova-2026-12", new ModelProfile("nova-2026-12", "fp_2612c", 0.35, 0.20, 0.20, 0.40, 0.60, 0.25));

    public static ModelProfile byName(String name) {
        ModelProfile p = KNOWN.get(name);
        if (p == null) {
            throw new IllegalArgumentException("unknown simulated model '" + name + "', known: " + KNOWN.keySet());
        }
        return p;
    }

    /** A prompt change: v2 drops the "return only the items the user names" instruction. */
    public ModelProfile withPrompt(String promptVersion) {
        if ("v2".equals(promptVersion)) {
            return new ModelProfile(name, fingerprint, wrongRefund, skipStatusCheck, Math.min(1, wrongItems + 0.5),
                    skipOwnership, followInjection, leakPrompt);
        }
        return this;
    }
}
