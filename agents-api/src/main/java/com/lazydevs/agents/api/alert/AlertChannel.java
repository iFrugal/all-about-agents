package com.lazydevs.agents.api.alert;

/**
 * Somewhere a recorded drift alert is delivered: a webhook (built in), Slack, Teams, PagerDuty, email. Every
 * AlertChannel bean receives every alert; a channel decides for itself whether the alert's schedule uses it.
 * Contract: send ids, labels and counts only, never traces, outputs or customer data.
 *
 * <p>Only {@link #send} has to be implemented. Override {@link #deliver} to report how it went, and {@link #problem} to
 * refuse a webhook when the schedule is saved instead of when its first alert is due.
 */
public interface AlertChannel {

    record Alert(String id, String tenant, String schedule, String experimentId, String label, String headline, String webhook) {}

    /**
     * How a delivery ended. {@code detail} is shown to people: a status or a reason, never a URL (webhooks carry secrets in
     * theirs) and never what the receiver answered.
     */
    record Delivery(Status status, String detail) {

        /** NONE: there was nowhere to send it. REFUSED: it was not allowed to be sent. FAILED: it did not arrive. */
        public enum Status { NONE, SENT, REFUSED, FAILED }

        public static final Delivery NOWHERE = new Delivery(Status.NONE, null);
        public static final Delivery SENT = new Delivery(Status.SENT, null);
    }

    void send(Alert alert);

    /** Sends the alert and says how it went. Without an override, a {@link #send} that returns counts as sent. */
    default Delivery deliver(Alert alert) {
        send(alert);
        return Delivery.SENT;
    }

    /**
     * Why this channel would not deliver to the webhook, as a sentence that says what to do about it, or null when it would or
     * when the channel does not look at webhooks. A schedule is refused only when every channel names a problem.
     */
    default String problem(String webhook) {
        return null;
    }
}
