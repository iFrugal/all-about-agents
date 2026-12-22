package com.lazydevs.agents.server.canary;

/**
 * Somewhere a recorded drift alert is delivered: a webhook (built in), Slack, Teams, PagerDuty, email. Every
 * AlertChannel bean receives every alert; a channel decides for itself whether the alert's schedule uses it.
 * Contract: send ids, labels and counts only, never traces, outputs or customer data.
 */
public interface AlertChannel {

    record Alert(String id, String tenant, String schedule, String experimentId, String label, String headline, String webhook) {}

    void send(Alert alert);
}
