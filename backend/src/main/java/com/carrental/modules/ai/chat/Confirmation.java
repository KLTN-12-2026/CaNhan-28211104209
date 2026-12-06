package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.AiDiagnostics;

/**
 * RT-P1-CONFIRM3: the outcome of the second look (N2) at a loosely matched answer. REJECTED is the model's own valid
 * "khong"; UNAVAILABLE is a provider that gave no usable verdict (HTTP error, limit, timeout, capacity, missing key, a
 * reply of the wrong shape), with the cause. Either way the customer gets the approved "no information" reply; only
 * the record of why differs.
 */
public record Confirmation(Outcome outcome, AiDiagnostics.Cause cause) {
    public enum Outcome { CONFIRMED, REJECTED, UNAVAILABLE }

    public static final Confirmation CONFIRMED = new Confirmation(Outcome.CONFIRMED, null);
    public static final Confirmation REJECTED = new Confirmation(Outcome.REJECTED, null);

    public Confirmation {
        if (outcome == null) throw new IllegalArgumentException("outcome");
        if ((outcome == Outcome.UNAVAILABLE) != (cause != null))
            throw new IllegalArgumentException("a cause goes with UNAVAILABLE only");
    }

    public static Confirmation unavailable(AiDiagnostics.Cause cause) {
        return new Confirmation(Outcome.UNAVAILABLE, cause == null ? AiDiagnostics.Cause.UNKNOWN : cause);
    }

    public boolean confirmed() { return outcome == Outcome.CONFIRMED; }

    /** CONFIRMED, REJECTED or UNAVAILABLE:&lt;CAUSE&gt;; the timing log and the evaluation trace use this label. */
    public String label() { return outcome == Outcome.UNAVAILABLE ? "UNAVAILABLE:" + cause.name() : outcome.name(); }
}
